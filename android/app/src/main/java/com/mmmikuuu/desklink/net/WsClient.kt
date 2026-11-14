package com.mmmikuuu.desklink.net

import android.util.Log
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.service.ToastGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 链路错误原因。
 *
 * 这里只给「原因」，具体中文文案由界面从 `strings.xml` 取 —— 协议层不拼文案，
 * 这样以后改提示语不用碰网络代码。
 */
enum class LinkError {
    /** 配置不全：host 为空或端口非法，根本没法连。 */
    ConfigMissing,

    /** 握手返回 401/403：token 不对。 */
    TokenInvalid,

    /** 连不上主机：IP 错、不在同一网段、防火墙拦了、connect 超时。 */
    HostUnreachable,

    /** 主机通，但 8765 端口没人监听：电脑端没启动。 */
    AgentDown,

    /** 其他错误（异常关闭、协议异常等），正在自动重试。 */
    Unknown
}

/**
 * WS 链路本身的状态。
 *
 * 注意这是「连接」的状态，不是「电脑开关机」的状态：
 * 连接开着但电脑已经发来 `power.off` 这种情况，由 [PcStateProvider] 汇总成 `PcState.Offline`。
 */
sealed interface WsLinkState {
    /** 第一次连接进行中（重试期间不会回到这个状态，避免界面来回闪）。 */
    data object Connecting : WsLinkState

    /** 连接已建立（是否收到 hello 不影响这里）。 */
    data object Open : WsLinkState

    /** 掉线了，正在按 1/2/5/10s 退避自动重连。 */
    data object Offline : WsLinkState

    /** 需要用户处理才能恢复的错误（token 错、连不上主机、电脑端没启动）。 */
    data class Error(val reason: LinkError) : WsLinkState
}

/**
 * 造一个 WebSocket 连接。
 *
 * 生产环境用 OkHttp；单元测试换成「本地假 WS」，这样 8 秒判死可以用虚拟时间跑，
 * 不用真的等 8 秒，也不依赖网络。
 */
fun interface WsSocketFactory {
    fun connect(request: Request, listener: WebSocketListener): WebSocket
}

/**
 * 手机 → 电脑 的 WebSocket 客户端（`PLAN.md` §6.1–§6.3）。
 *
 * 它只做四件事：
 * 1. 带 `Authorization: Bearer <token>` 握手，连 `ws://<host>:<port>/ws`；
 * 2. 连上后每 3 秒发协议 `ping`（保活），收到任何入站帧刷新「最后活跃时间」；
 * 3. 8 秒没有任何入站帧 → 判 `Offline` → 关闭 socket → 按 1/2/5/10s 退避无限重连；
 * 4. 解析 `hello` 拿电脑名、解析 `power` 拿开关机状态；未知 type 静默忽略。
 *
 * 线程约定：所有协程跑在 [scope] 上。生产环境传 `Dispatchers.IO` 的作用域；
 * 单元测试传 `runTest` 的 `backgroundScope`，用虚拟时间验证 8 秒判死。
 *
 * @param config 连接参数（host / port / token / 是否记录 WS 原始消息）
 * @param scope 跑心跳与重连的作用域（必须是 IO，由调用方保证）
 * @param socketFactory 造 socket 的方式（生产用 OkHttp，测试用假 WS）
 * @param logWsMessages 是否把收发原始 JSON 写进 [DebugBus]（默认 false）
 */
class WsClient(
    private val config: ConnectionConfig,
    private val scope: CoroutineScope,
    private val socketFactory: WsSocketFactory,
    private val logWsMessages: Boolean = false
) {

    /** 链路状态，界面与 [PcStateProvider] 都订阅它。 */
    private val _link = MutableStateFlow<WsLinkState>(WsLinkState.Connecting)
    val link: StateFlow<WsLinkState> = _link.asStateFlow()

    /** 电脑名，来自 `hello.pcName`；没收到之前是空串。 */
    private val _pcName = MutableStateFlow("")
    val pcName: StateFlow<String> = _pcName.asStateFlow()

    /** 最后一次收到**入站帧**的时间戳（毫秒）；0 表示一条都没收到过。 */
    private val _lastActiveAt = MutableStateFlow(0L)
    val lastActiveAt: StateFlow<Long> = _lastActiveAt.asStateFlow()

    /** 电脑开关机状态（`on` / `off`），来自 `power` 帧；null 表示还没收到。 */
    private val _powerState = MutableStateFlow<String?>(null)
    val powerState: StateFlow<String?> = _powerState.asStateFlow()

    /** 整个「连接 + 重连」循环的协程，start/stop 时替换。 */
    @Volatile
    private var sessionJob: Job? = null

    /** 当前 socket，只用于发 ping / requestStatus 与主动断开。 */
    @Volatile
    private var socket: WebSocket? = null

    /** 连续失败次数，用来取退避档位；连接成功会清零。 */
    private var attempt = 0

    /** 本次 WsClient 生命周期内是否成功连上过（决定错误显示「错误」还是「离线」）。 */
    private var everOpened = false

    /** 帧解析器：宽松一点，多出来的字段不报错。 */
    private val frameJson = Json { ignoreUnknownKeys = true }

    /**
     * 启动连接与自动重连。重复调用是安全的（已经在跑就直接返回）。
     */
    fun start() {
        if (sessionJob?.isActive == true) return
        sessionJob = scope.launch { runReconnectLoop() }
    }

    /**
     * 停止连接并关闭 socket。不阻塞等待：真正清理在会话协程的 `finally` 里做。
     */
    fun stop() {
        sessionJob?.cancel()
        sessionJob = null
        socket?.cancel()
        socket = null
    }

    /**
     * 主动要一次当前开关机状态（§6.1：连接建立时、面板可见时）。
     *
     * 电脑端会回一帧 `power`；连不上时什么都不做。
     */
    fun requestStatus() {
        sendControl(Protocol.Msg.REQUEST_STATUS)
    }

    // ------------------------------------------------------------------
    // 连接 / 重连
    // ------------------------------------------------------------------

    /**
     * 无限重连循环：一次会话结束 → 决定状态 → 按退避等一会 → 再来。
     *
     * 只有 [stop] 让协程被取消时才会退出。
     */
    private suspend fun runReconnectLoop() {
        while (currentCoroutineContext().isActive) {
            val end = try {
                runSession()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 连 URL 都拼不出来之类的意外：不让整个重连循环死掉
                Log.e(TAG, "WS 会话异常结束", e)
                SessionEnd.Failed(e, null)
            }

            when (end) {
                SessionEnd.Stopped -> return

                SessionEnd.Dead -> {
                    if (everOpened) {
                        Log.w(TAG, "超过 ${Protocol.WS_DEAD_AFTER.inWholeSeconds} 秒没有任何入站帧，判定离线")
                        // 连上过以后掉线：正在自动重连，界面显示「离线」就够了
                        _link.value = WsLinkState.Offline
                    } else {
                        Log.w(TAG, "握手 ${Protocol.WS_DEAD_AFTER.inWholeSeconds} 秒仍未完成，判定「连不上主机」")
                        // 一次都没连上、连握手都等不到 8 秒：多半是 IP 不通 / 防火墙 / 不在同一网段
                        _link.value = WsLinkState.Error(LinkError.HostUnreachable)
                        reportLinkError(LinkError.HostUnreachable)
                    }
                }

                SessionEnd.Closed -> {
                    Log.w(TAG, "WS 已被电脑端关闭，判定离线")
                    _link.value = WsLinkState.Offline
                }

                is SessionEnd.Failed -> {
                    val state = failureState(end)
                    _link.value = state
                    Log.w(
                        TAG,
                        "WS 连接失败（HTTP ${end.code ?: "无状态码"}）：${end.error.message}"
                    )
                    // 任务 15：「端口拒连 / token 错 / 连不上主机」这三类要用户动手，
                    // 给一次中文提示（同一原因 30 秒内只弹一次）；连上过之后的掉线只算离线，不打扰。
                    if (state is WsLinkState.Error) {
                        reportLinkError(state.reason)
                    }
                }
            }

            val wait = Protocol.RECONNECT_BACKOFF[
                minOf(attempt, Protocol.RECONNECT_BACKOFF.lastIndex)
            ]
            attempt += 1
            Log.i(TAG, "${wait.inWholeMilliseconds}ms 后重连（第 $attempt 次）")
            delay(wait)
        }
    }

    /**
     * 跑一次连接，直到它结束（掉线 / 8 秒无帧 / 对端关闭 / 出错）。
     *
     * 返回本次会话的结束原因，由 [runReconnectLoop] 决定下一步。
     */
    private suspend fun runSession(): SessionEnd {
        // 所有 WebSocket 回调都转成事件塞进 channel，由单个协程顺序消费：
        // 这样状态机只有一条线程在改，不会出现 onOpen 与 onMessage 抢着写的乱序
        val events = Channel<SocketEvent>(Channel.UNLIMITED)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                events.trySend(SocketEvent.Opened)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                events.trySend(SocketEvent.Text(text))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                events.trySend(SocketEvent.Failed(t, response?.code))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                events.trySend(SocketEvent.Closed)
            }
        }

        var pingJob: Job? = null
        var webSocket: WebSocket? = null
        try {
            val request = Request.Builder()
                .url(config.wsUrl)
                .header(Protocol.AUTH_HEADER, Protocol.AUTH_HEADER_PREFIX + config.token)
                .build()

            val connectedSocket = socketFactory.connect(request, listener)
            webSocket = connectedSocket
            socket = connectedSocket

            while (currentCoroutineContext().isActive) {
                // F-03 的核心：计时只看「有没有入站帧」，自己发的 ping 不算活跃。
                // 每次收到任何事件都会重新开始这 8 秒，所以正常在线时永远不会判死。
                val event = withTimeoutOrNull(Protocol.WS_DEAD_AFTER) { events.receive() }
                    ?: return SessionEnd.Dead

                when (event) {
                    SocketEvent.Opened -> {
                        attempt = 0
                        everOpened = true
                        _link.value = WsLinkState.Open
                        Log.i(TAG, "WS 已连接：${config.host}:${config.port}")
                        // §6.1：连接建立时拉一次当前状态，避免错过连接前的 power 帧
                        sendControl(Protocol.Msg.REQUEST_STATUS)
                        pingJob = scope.launch { pingLoop(connectedSocket) }
                    }

                    is SocketEvent.Text -> {
                        // 任何入站帧（哪怕是看不懂的 type）都刷新活跃时间
                        _lastActiveAt.value = System.currentTimeMillis()
                        handleFrame(event.raw)
                    }

                    is SocketEvent.Failed -> return SessionEnd.Failed(event.error, event.code)

                    SocketEvent.Closed -> return SessionEnd.Closed
                }
            }
            return SessionEnd.Stopped
        } finally {
            pingJob?.cancel()
            webSocket?.cancel()
            if (socket === webSocket) socket = null
            // 会话结束：电源状态属于「这一次连接」，断开之后就是「未知」。
            //
            // 为什么必须清掉：`_powerState` 是 StateFlow，值不变就不会再发射。
            // 如果不清，重连成功后电脑再发一帧同样的 `power.on` 会被去重掉，
            // `PcStateProvider` 也就不会再发 `PowerOn` 信号 —— 表现就是
            // 「拔网线自动冻结后，插回网线永远不解冻」（任务 08 真机实测踩到过）。
            _powerState.value = null
            events.close()
        }
    }

    /**
     * 心跳循环：每 [Protocol.WS_PING_INTERVAL] 发一帧协议 `ping`。
     *
     * 这里发的是 JSON 帧（不是 WebSocket 控制帧）：电脑端只认 JSON `ping`，
     * 收到才回 `pong`，aiohttp 的 30 秒空闲关闭也靠它续命。
     */
    private suspend fun pingLoop(webSocket: WebSocket) {
        while (currentCoroutineContext().isActive) {
            delay(Protocol.WS_PING_INTERVAL)
            val raw = encodeFrame(Protocol.Msg.PING)
            val queued = webSocket.send(raw)
            if (logWsMessages) {
                DebugBus.emit { DebugEvent.WsOut(raw) }
            }
            if (!queued) {
                // 发送队列满了或连接已经关了：主动掐断，让会话走重连流程
                Log.w(TAG, "心跳 ping 发送失败，主动断开重连")
                webSocket.cancel()
                return
            }
        }
    }

    /**
     * 连接类错误的中文提示（任务 15）。
     *
     * 复用的是 strings.xml 里已有的 connection_hint_* 文案，不在代码里抄第二份。
     * 去重 key 按错误类型分开：token 错和电脑端没启动是两件事，不该互相吃掉提示。
     *
     * 只在"确实需要用户动手"的路径上调用；已经连上过、只是掉线的情况不打扰（界面显示「离线」即可）。
     */
    private fun reportLinkError(reason: LinkError) {
        val key = "ws_" + reason.name
        when (reason) {
            LinkError.ConfigMissing -> ToastGuard.showAppRes(key, R.string.connection_hint_config)
            LinkError.TokenInvalid -> ToastGuard.showAppRes(key, R.string.connection_hint_token)
            LinkError.HostUnreachable -> ToastGuard.showAppRes(key, R.string.connection_hint_host)
            LinkError.AgentDown -> ToastGuard.showAppRes(key, R.string.connection_hint_agent)
            LinkError.Unknown -> ToastGuard.showAppRes(key, R.string.connection_hint_unknown)
        }
    }

    /**
     * 把一次失败的握手/连接翻译成界面要显示的状态。
     *
     * 规则：
     * - 401/403 永远是「token 错」；
     * - 曾经连上过的话，之后的断线只算「离线」（正在自动重连，不用吓用户）；
     * - 从没连上过时，按异常类型区分「连不上主机」与「电脑端没启动」。
     */
    private fun failureState(end: SessionEnd.Failed): WsLinkState {
        if (end.code == HttpURLConnection.HTTP_UNAUTHORIZED ||
            end.code == HttpURLConnection.HTTP_FORBIDDEN
        ) {
            return WsLinkState.Error(LinkError.TokenInvalid)
        }
        if (everOpened) {
            return WsLinkState.Offline
        }
        val reason = when (end.error) {
            // 域名/解析失败、连接超时 → 主机根本摸不到
            is UnknownHostException -> LinkError.HostUnreachable
            is SocketTimeoutException -> LinkError.HostUnreachable
            // 「端口拒连」说明主机是通的、只是 8765 上没人监听 → 电脑端没启动
            // 其他 ConnectException（Network is unreachable / No route to host）还是主机不通
            is ConnectException -> if (end.error.isConnectionRefused()) {
                LinkError.AgentDown
            } else {
                LinkError.HostUnreachable
            }

            is IOException -> if (end.error.message.orEmpty().contains("timeout", ignoreCase = true)) {
                LinkError.HostUnreachable
            } else {
                LinkError.Unknown
            }

            else -> LinkError.Unknown
        }
        return WsLinkState.Error(reason)
    }

    /**
     * ConnectException 是不是「端口拒连」（电脑开着但 8765 没服务）。
     *
     * OkHttp 会把底层 errno 拼进 message，所以只能看文案：
     * - 拒连：`... isConnected failed: ECONNREFUSED (Connection refused)`；
     * - 主机不通：`ENETUNREACH (Network is unreachable)` / `ETIMEDOUT (Connection timed out)`。
     */
    private fun Throwable.isConnectionRefused(): Boolean {
        val text = message.orEmpty()
        return text.contains("ECONNREFUSED", ignoreCase = true) ||
            text.contains("Connection refused", ignoreCase = true)
    }

    // ------------------------------------------------------------------
    // 发送
    // ------------------------------------------------------------------

    /**
     * 发一帧只有 type 与 ts 的控制帧（ping / requestStatus）。
     */
    private fun sendControl(type: String) {
        val webSocket = socket ?: return
        val raw = encodeFrame(type)
        val queued = webSocket.send(raw)
        if (logWsMessages) {
            DebugBus.emit { DebugEvent.WsOut(raw) }
        }
        if (!queued) {
            Log.w(TAG, "发送 $type 失败（连接已关闭或发送队列已满），主动断开重连")
            webSocket.cancel()
        }
    }

    /**
     * 按 §6.1 的信封编码：`{"type":"...","ts":<毫秒>,"data":{}}`。
     */
    private fun encodeFrame(type: String): String = buildJsonObject {
        put(Protocol.Field.TYPE, type)
        put(Protocol.Field.TS, System.currentTimeMillis())
        put(Protocol.Field.DATA, EMPTY_DATA)
    }.toString()

    // ------------------------------------------------------------------
    // 收帧
    // ------------------------------------------------------------------

    /**
     * 处理一帧入站文本。
     *
     * 规矩（§6.1）：非法 JSON 忽略、`data` 缺失当空对象、未知 `type` 静默忽略。
     * 这个方法**绝不抛异常**：解析失败最多打一条 debug 日志。
     */
    private fun handleFrame(raw: String) {
        if (logWsMessages) {
            DebugBus.emit { DebugEvent.WsIn(raw) }
        }

        val element = try {
            frameJson.parseToJsonElement(raw)
        } catch (e: Exception) {
            Log.d(TAG, "忽略非 JSON 帧：${raw.take(LOG_PREVIEW_CHARS)}")
            return
        }
        val frame = element as? JsonObject ?: run {
            Log.d(TAG, "忽略非对象帧：${raw.take(LOG_PREVIEW_CHARS)}")
            return
        }

        val type = (frame[Protocol.Field.TYPE] as? JsonPrimitive)?.contentOrNull
        if (type.isNullOrEmpty()) {
            Log.d(TAG, "忽略没有 type 的帧：${raw.take(LOG_PREVIEW_CHARS)}")
            return
        }
        // data 缺失或为 null 时按空对象处理（§6.1）
        val data = frame[Protocol.Field.DATA] as? JsonObject ?: EMPTY_DATA

        when (type) {
            Protocol.Msg.HELLO -> {
                val name = (data[Protocol.Field.PC_NAME] as? JsonPrimitive)?.contentOrNull
                if (!name.isNullOrBlank()) {
                    _pcName.value = name
                    Log.i(TAG, "电脑名：$name")
                }
            }

            Protocol.Msg.POWER -> {
                val state = (data[Protocol.Field.STATE] as? JsonPrimitive)?.contentOrNull
                when (state) {
                    Protocol.Value.ON, Protocol.Value.OFF -> _powerState.value = state
                    else -> Log.d(TAG, "忽略无法识别的 power.state：$state")
                }
            }

            // 保活帧：活跃时间上面已经刷新过，这里不需要额外动作
            Protocol.Msg.PONG -> Unit

            // 预留：性能帧首版不处理（§6.1 备注「仅 collector 启用」）
            Protocol.Msg.PERF -> Unit

            // 未知 type 静默忽略：不回复、不改状态、不抛异常
            else -> Log.d(TAG, "忽略未知消息类型：$type")
        }
    }

    // ------------------------------------------------------------------
    // 内部类型与常量
    // ------------------------------------------------------------------

    /** WebSocket 回调转成的事件，保证状态机单线程消费。 */
    private sealed interface SocketEvent {
        data object Opened : SocketEvent
        data class Text(val raw: String) : SocketEvent
        data class Failed(val error: Throwable, val code: Int?) : SocketEvent
        data object Closed : SocketEvent
    }

    /** 一次会话的结束原因。 */
    private sealed interface SessionEnd {
        /** 协程被取消（[stop] 调用），整个重连循环随之退出。 */
        data object Stopped : SessionEnd

        /** 8 秒没有任何入站帧。 */
        data object Dead : SessionEnd

        /** 对端主动关闭。 */
        data object Closed : SessionEnd

        /** 连接/握手失败，带 HTTP 状态码（如果有）。 */
        data class Failed(val error: Throwable, val code: Int?) : SessionEnd
    }

    companion object {
        private const val TAG = "WsClient"

        /** 日志里截断原始帧，避免一屏 logcat 被打满。 */
        private const val LOG_PREVIEW_CHARS = 80

        /** `data` 缺失时的空对象；复用同一个实例，少一次分配。 */
        private val EMPTY_DATA: JsonObject = JsonObject(emptyMap())

        /**
         * 生产环境用的 OkHttpClient。
         *
         * 只给 WebSocket 用，所以超时统一取 [Protocol.WS_DEAD_AFTER]：
         * - 握手最多等 8 秒（主机不可达时不会卡在「连接中」无限久）；
         * - 连上之后的判活由 [WsClient] 自己的 8 秒计时负责，不依赖 OkHttp。
         *
         * 不设 `pingInterval`：协议要求的是应用层 JSON `ping`，不是 WebSocket 控制帧。
         */
        fun defaultHttpClient(): OkHttpClient {
            val timeoutMs = Protocol.WS_DEAD_AFTER.inWholeMilliseconds
            return OkHttpClient.Builder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
