package com.mmmikuuu.desklink.net

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * 电脑的四态（`任务书.md` §11.3、任务 05 要求）。
 *
 * 这是界面唯一该看的「电脑状态」；`power` 帧、`/status` 轮询、Debug 覆盖
 * 全都汇总到这里，界面不再自己判断。
 */
sealed interface PcState {
    /** 在线：WS 已连上，且没有收到 `power.off`。 */
    data object Online : PcState

    /** 离线：8 秒无入站帧、对端关闭、或电脑发过 `power.off`。 */
    data object Offline : PcState

    /** 正在建立第一次连接（不会在每次重试时来回闪）。 */
    data object Connecting : PcState

    /** 需要用户处理才能恢复的错误，[reason] 决定界面显示哪条中文排错提示。 */
    data class Error(val reason: LinkError) : PcState
}

/**
 * 「这一次是不是从非在线跃迁到在线」—— 写「上次在线时间」的**唯一判据**（任务 90A）。
 *
 * 为什么单独抽成纯函数：这个判断原来直接写死在 [PcStateProvider] 的 init 里，
 * 没法单测；抽出来之后「同一次在线只写第一次、掉线再连上才写第二次」这条规则
 * 就能在 JVM 单测里锁住（见 `net/LastOnlineTransitionTest`）。
 *
 * 判据只看**状态**，与时间差无关：绝不能因为「距上次不到 1 分钟」就跳过 ——
 * 那正是 v0.10「上次在线永远不更新」的根因（任务 26 的写盘防抖）。
 *
 * @param previous 上一次的电脑四态（状态源里保存的旧值）
 * @param current 这一次重算出来的四态
 * @return true = 该写一次「上次在线时间」
 */
internal fun isOnlineTransition(previous: PcState, current: PcState): Boolean =
    previous != PcState.Online && current == PcState.Online

/**
 * 电脑侧发生的**一次性信号**（任务 08 使用）。
 *
 * 为什么不能只看 [PcState]：`PcState.Offline` 既可能是「收到 `power.off`」，
 * 也可能是「8 秒没收到帧」，而这两种情况要触发完全不同的动作
 * （前者立刻冻结 + 熄屏，后者只是置自动冻结标记）。
 * 所以这里额外把「电源帧」与「链路通断」这两类**边沿信号**单独发出来。
 *
 * 订阅者是 `ModeController` 的接线（`CoreService` 里），它负责翻译成
 * `ModeEvent.PowerOn / PowerOff / WsUp / WsDown`。
 */
sealed interface PcSignal {
    /** 收到 `power.on`（电脑开机 / 登录成功 / 重连后 requestStatus 的回包）。 */
    data object PowerOn : PcSignal

    /** 收到 `power.off`（电脑端 1074 关机事件；睡眠与硬断电不会发，F-07/F-08）。 */
    data object PowerOff : PcSignal

    /** WS 链路从「不在线」变成「已连接」。 */
    data object LinkUp : PcSignal

    /** WS 链路从「已连接」掉下去（8 秒无帧 / 对端关闭 / 连接失败）。 */
    data object LinkDown : PcSignal
}

/**
 * 电脑状态的唯一来源（`任务书.md` §11.3、`PLAN.md` §6.3）。
 *
 * 它把三路信息合成一个 [state]：
 * 1. [WsClient] 的链路状态（Open / Offline / Error / Connecting）；
 * 2. `power` 帧（WS 在线时以它为准）；
 * 3. [StatusPoller] 的 `/status` 轮询结果（只在面板可见 / WOL 等待时才有值）。
 *
 * Debug 的 `mockPcState` 覆盖判断**只允许出现在本文件**（[applyMockState] + [deriveState]），
 * 任务 05 只留接口，Debug 页到 v0.5 才接。
 *
 * 线程模型：
 * - 对外的方法都是「发一条指令」，真正干活在 [scope]（`Dispatchers.IO`）里按顺序执行，
 *   所以从主线程（Compose / Activity）调用不会碰网络；
 * - 所有状态都是 `StateFlow`，界面随便订阅，读到的永远是最新值。
 */
object PcStateProvider {

    private const val TAG = "PcStateProvider"

    /** 信号缓冲区容量：16 条足够覆盖任何一次重连风暴，又不会无限堆积。 */
    private const val SIGNAL_BUFFER = 16

    /**
     * 手动点「连接」后的观察窗（毫秒）：这么久还没到「在线」，就认为这次手动连接失败了。
     *
     * 取 12 秒 = 握手超时 8 秒（[Protocol.WS_DEAD_AFTER]）+ 一次退避与收尾的余量；
     * 太短会在慢网络下误报，太长用户点了按钮半天看不到反馈。
     */
    private const val MANUAL_CONNECT_GRACE_MS: Long = 12_000L

    /** 全局 IO 作用域：所有连接、轮询、状态汇总都跑在这里。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** WS 专用 OkHttpClient（8 秒超时、无 pingInterval），用到时才创建。 */
    private val wsHttpClient: OkHttpClient by lazy { WsClient.defaultHttpClient() }

    /** `/status` 专用 OkHttpClient（3 秒超时）。 */
    private val statusHttpClient: OkHttpClient by lazy { StatusPoller.defaultHttpClient() }

    /**
     * 「上次在线时间」的写入钩子（任务 26）。
     *
     * 为什么用回调而不是直接依赖 [com.mmmikuuu.desklink.data.SettingsStore]：
     * net 层不该知道存储长什么样；由 `CoreService` 在服务启动时把
     * `settingsStore::recordLastOnlineAt` 挂上来。没挂上（例如纯单测）就是空操作。
     */
    @Volatile
    private var lastOnlineRecorder: (suspend (Long) -> Unit)? = null

    private val _state = MutableStateFlow<PcState>(PcState.Connecting)

    /** 界面订阅的四态。 */
    val state: StateFlow<PcState> = _state.asStateFlow()

    private val _pcName = MutableStateFlow("")

    /** 电脑名（`hello.pcName`）；没收到过就是空串。 */
    val pcName: StateFlow<String> = _pcName.asStateFlow()

    private val _lastActiveAt = MutableStateFlow(0L)

    /** 最后一次收到入站帧的时间（毫秒时间戳）；0 表示还没收到过。 */
    val lastActiveAt: StateFlow<Long> = _lastActiveAt.asStateFlow()

    /**
     * 电脑侧的一次性信号流（`power` 帧与链路通断的**边沿**）。
     *
     * 没有订阅者时 `tryEmit` 仍然会写进缓冲区（容量 16），所以订阅晚一点也不会丢；
     * 缓冲区满了会记一条警告 —— 电源信号丢失必须能在日志里看见，不许静默。
     */
    private val _signals = MutableSharedFlow<PcSignal>(extraBufferCapacity = SIGNAL_BUFFER)

    /** 状态机接线用的信号流（唯一订阅者是 `CoreService`）。 */
    val signals: SharedFlow<PcSignal> = _signals.asSharedFlow()

    /** 发一条信号；缓冲区满 / 流已关闭时写警告日志。 */
    private fun emitSignal(signal: PcSignal) {
        val ok = _signals.tryEmit(signal)
        if (!ok) {
            Log.w(TAG, "信号缓冲区已满，丢弃：$signal（状态机可能卡住了）")
        }
    }

    // ---------------- 参与状态汇总的输入 ----------------
    private val link = MutableStateFlow<WsLinkState>(WsLinkState.Connecting)
    private val power = MutableStateFlow<String?>(null)
    private val polledOnline = MutableStateFlow<Boolean?>(null)
    private val mockState = MutableStateFlow<PcState?>(null)

    /**
     * 这台电脑以前连上过没有（任务 26，来自持久化的 lastOnlineAt）。
     *
     * 用途只有一个：把「以前能连上、现在连不上」判成 **离线**（电脑关机 / 电脑端没启动是常态），
     * 而不是「错误」。token 错、配置不全这类要用户动手的问题仍然是错误。
     */
    private val hadOnlineBefore = MutableStateFlow(false)

    /**
     * 手动点「连接」之后还没连上的标记（任务 26：点过了还连不上，才把错误原因摆出来）。
     *
     * 为什么声明在 init 之前：init 里启动的状态收集协程会读写它，
     * 声明在 init 之后的话，收集器可能在初始化完成前就撞上 null。
     */
    private val _manualConnectFailed = MutableStateFlow(false)

    /** 手动连接是否失败（true = 可以把错误原因摆出来了）。界面只读它，不自己计时。 */
    val manualConnectFailed: StateFlow<Boolean> = _manualConnectFailed.asStateFlow()

    // ---------------- 任务 90H：电脑在线（root ping） ----------------

    /**
     * 「电脑在不在线」的结论（任务 90H）。
     *
     * null = 还没测过（刚启动 / 刚换了一台电脑）；true = root ping 通了；false = ping 不通。
     * **与 [state] 完全独立**：四态仍然是 WebSocket 那一路的语义，这里只是多了一个事实。
     */
    private val _pcAlive = MutableStateFlow<Boolean?>(null)

    /** 界面订阅：电脑在线态（null = 还没测出结果，界面显示「检测中」）。 */
    val pcAlive: StateFlow<Boolean?> = _pcAlive.asStateFlow()

    /**
     * 探测本身失败过（root 被拒 / su 超时 / 地址没配或非法）。
     *
     * 界面据此显示「检测不可用」而不是「电脑不在线」：把权限问题显示成电脑关机，
     * 用户会白按一次开机键（任务书 §五 第一条要避免的正是这个）。
     */
    private val _pcProbeFailed = MutableStateFlow(false)

    /** 界面订阅：探测是否失败。 */
    val pcProbeFailed: StateFlow<Boolean> = _pcProbeFailed.asStateFlow()

    /**
     * 电脑在线探针：**只在面板可见时**按 5 秒节拍打 ping，结果写回上面两个 StateFlow。
     *
     * host 取「当前连接配置里的地址」：WS 连不上时 [config] 仍然在（配置是用户填的），
     * 所以「电脑开着、只是电脑端没启动」这种情况照样能 ping 通 —— 这正是本任务要区分的那件事。
     * su 一律走 [com.mmmikuuu.desklink.core.RootShell]，界面层不碰任何命令。
     */
    private val pinger = PcPing(
        scope = scope,
        hostProvider = { config?.host },
        onResult = { result -> applyPingResult(result) }
    )

    /** 把一次探测结论并进两个 StateFlow（判定逻辑是纯函数 [nextAlive]，有单测）。 */
    private fun applyPingResult(result: PingResult) {
        val next = nextAlive(PcAlive(_pcAlive.value, _pcProbeFailed.value), result)
        if (next.online != _pcAlive.value || next.probeFailed != _pcProbeFailed.value) {
            Log.i(
                TAG,
                "电脑在线态：" + (next.online?.toString() ?: "未测出") +
                    "（探测失败=" + next.probeFailed + "）"
            )
        }
        _pcAlive.value = next.online
        _pcProbeFailed.value = next.probeFailed
    }

    // ---------------- 当前连接 ----------------
    private var wsClient: WsClient? = null
    private var poller: StatusPoller? = null
    private var connectionScope: CoroutineScope? = null
    private var config: ConnectionConfig? = null
    private var panelVisible = false
    private var wolWaiting = false

    /** 指令队列：保证「连接 → 断开 → 再连接」按调用顺序执行。 */
    private val commands = Channel<Command>(Channel.UNLIMITED)

    init {
        // 汇总：任何一路变化都重算一次四态
        scope.launch {
            combine(link, power, polledOnline, mockState, hadOnlineBefore) {
                linkState, powerState, polled, mock, hadOnline ->
                deriveState(linkState, powerState, polled, mock, hadOnline)
            }.collect { newState ->
                val previous = _state.value
                // 四态的写入口只在这里（判定逻辑见 [deriveState]）
                _state.value = newState
                // 任务 90JM（硬性要求 5）：只要不是「在线」，性能读数立刻作废。
                // 放在这里而不是界面里：时钟页没打开时也要清，否则下次打开会先闪一下旧数字。
                PerfState.onPcStateChanged(newState)
                // 任务 26 / 90A：只在「没在线 → 在线」的那一下记一次上次在线时间
                // （在线 → 在线 的重算、其它三态之间的切换都不记，避免每次帧刷新都写盘）。
                // 判据是纯函数 [isOnlineTransition]：看状态、不看时间差。
                if (isOnlineTransition(previous, newState)) {
                    // 先在本进程里记下「曾经连上过」，这样紧接着掉线也能立刻判成离线
                    hadOnlineBefore.value = true
                    // 连上了：手动连接不再算失败，错误横幅随之收起
                    _manualConnectFailed.value = false
                    recordLastOnline()
                }
            }
        }
        // 指令串行执行器
        scope.launch {
            for (command in commands) {
                try {
                    handle(command)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 单条指令失败不能让整个状态源停摆
                    Log.e(TAG, "处理指令失败：$command", e)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 对外接口（全部非挂起，内部切 IO）
    // ------------------------------------------------------------------

    /**
     * 按最新配置建立连接。配置没变就不动，避免用户改个 WOL MAC 也把连接踢掉。
     */
    fun connect(config: ConnectionConfig) {
        commands.trySend(Command.Connect(config))
    }

    /** 断开并停止一切连接与轮询（服务销毁时调用）。 */
    fun disconnect() {
        commands.trySend(Command.Disconnect)
    }

    /** 配置不全：不连，直接把状态置成「配置不全」的错误（不抛异常）。 */
    fun reportConfigMissing() {
        commands.trySend(Command.ConfigMissing)
    }

    /**
     * 面板可见性变化。只有面板可见时才会开 `/status` 轮询（§11.3）。
     */
    fun setPanelVisible(visible: Boolean) {
        commands.trySend(Command.PanelVisible(visible))
    }

    /** WOL 等待中：允许在面板不可见时也轮询（任务 06 用，本任务先留接口）。 */
    fun setWolWaiting(waiting: Boolean) {
        commands.trySend(Command.WolWaiting(waiting))
    }

    /**
     * Debug 的 `mockPcState` 覆盖接口（v0.5 Debug 页接）。
     *
     * 传 `"on"` 覆盖为在线，`"off"` / `"offline"` 覆盖为离线，其他值（含 null）= 不覆盖。
     * **全工程只有这里做这个判断**。
     */
    fun applyMockState(mockPcState: String?) {
        commands.trySend(Command.MockState(parseMockState(mockPcState)))
    }

    /**
     * 挂上 / 摘掉「上次在线时间」的写入钩子（任务 26）。
     *
     * 传 null 就是不再记录。钩子必须是挂起的：真正的写盘在调用方那边切到 IO，
     * 本对象只负责「跃迁到在线」这一件事，不关心它怎么存。
     */
    fun setLastOnlineRecorder(recorder: (suspend (Long) -> Unit)?) {
        lastOnlineRecorder = recorder
    }

    /**
     * 告诉状态源「这台电脑以前连上过没有」（任务 26）。
     *
     * 由 `CoreService` 在每次读到配置时调用（`lastOnlineAt != null` 即 true）。
     * 它只影响 [deriveState] 里「错误 / 离线」的归类：以前连上过 + 电脑不在线 → 离线。
     */
    fun setHadOnlineBefore(hadOnline: Boolean) {
        hadOnlineBefore.value = hadOnline
    }


    /**
     * 用户主动点「连接」：按当前配置立刻重连一次（不等退避，也不改配置）。
     *
     * 配置不全时没有可连的地址，只把标记清零：那种错误要用户去设置页改，不该等他点按钮。
     */
    fun connectNow() {
        commands.trySend(Command.ConnectNow)
    }

    // ------------------------------------------------------------------
    // 指令执行（全部跑在 IO 作用域里）
    // ------------------------------------------------------------------

    private suspend fun handle(command: Command) {
        when (command) {
            is Command.Connect -> connectInternal(command.config)

            Command.Disconnect -> disconnectInternal()

            Command.ConfigMissing -> {
                disconnectInternal()
                link.value = WsLinkState.Error(LinkError.ConfigMissing)
                Log.w(TAG, "配置不完整（PC 地址为空或端口非法），状态置为「配置不全」")
            }

            is Command.PanelVisible -> {
                panelVisible = command.visible
                poller?.setPanelVisible(command.visible)
                // 任务 90H：面板可见才探测电脑在线；面板一收起就 cancelAndJoin，绝不留空转
                pinger.setPanelVisible(command.visible)
                // §6.1：面板可见时顺带要一次最新状态
                if (command.visible) wsClient?.requestStatus()
            }

            is Command.WolWaiting -> {
                wolWaiting = command.waiting
                poller?.setWolWaiting(command.waiting)
            }

            is Command.MockState -> mockState.value = command.state

            Command.ConnectNow -> connectNowInternal()
        }
    }

    /**
     * 手动连接的实现（任务 26）：清零标记 → 按当前配置重连 → 开一个观察窗计时。
     *
     * 为什么要先断开再连：`connectInternal` 在「配置没变且已有客户端」时会短路，
     * 那是为了避免改 MAC 之类把连接踢掉；用户主动点「连接」时必须真的重来一遍。
     */
    private suspend fun connectNowInternal() {
        _manualConnectFailed.value = false
        val current = config
        if (current == null) {
            // 配置不全：没有可连的地址，这里只清标记，错误横幅照常立即显示
            Log.i(TAG, "手动连接：当前没有可用配置，跳过重连")
            return
        }
        Log.i(TAG, "手动连接：按当前配置重连 ${'$'}{current.host}:${'$'}{current.port}")
        disconnectInternal()
        connectInternal(current)
        // 观察窗：到点还没连上就把「手动连接失败」亮出来（界面据此显示错误横幅）
        scope.launch {
            delay(MANUAL_CONNECT_GRACE_MS)
            if (_state.value != PcState.Online) {
                _manualConnectFailed.value = true
                Log.w(TAG, "手动连接在 ${'$'}{MANUAL_CONNECT_GRACE_MS}ms 内没有连上，放行错误横幅")
            }
        }
    }

    private suspend fun connectInternal(newConfig: ConnectionConfig) {
        if (config == newConfig && wsClient != null) return

        // 任务 90H：配置里的地址换了，上一台电脑的 ping 结论就不能再算数
        val hostChanged = config?.host != newConfig.host

        Log.i(TAG, "开始连接 ${newConfig.host}:${newConfig.port}")
        disconnectInternal()
        config = newConfig
        // 任务 90H：换了一台电脑就把在线结论清回「检测中」，免得指着一台电脑说另一台在线
        if (hostChanged) {
            _pcAlive.value = null
            _pcProbeFailed.value = false
            Log.i(TAG, "电脑地址变了，电脑在线态重置为「未测出」")
        }

        // 每次连接一个子作用域：换配置时整个取消，旧的心跳 / 收集器一个不留
        val sessionScope = CoroutineScope(
            SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.IO
        )
        connectionScope = sessionScope

        val client = WsClient(
            config = newConfig,
            scope = sessionScope,
            socketFactory = WsSocketFactory { request, listener ->
                wsHttpClient.newWebSocket(request, listener)
            },
            logWsMessages = newConfig.logWsMessages
        )
        wsClient = client

        // 把链路状态、电脑名、活跃时间、power 帧都转到本对象上
        sessionScope.launch {
            client.link.collect { newLink ->
                val previous = link.value
                link.value = newLink
                if (previous == newLink) return@collect
                // 只发「边沿」：进入已连接 → LinkUp；从已连接掉下去 → LinkDown
                when (newLink) {
                    WsLinkState.Open -> {
                        Log.i(TAG, "链路信号：LinkUp")
                        emitSignal(PcSignal.LinkUp)
                    }

                    WsLinkState.Offline, is WsLinkState.Error -> {
                        if (previous == WsLinkState.Open) {
                            Log.i(TAG, "链路信号：LinkDown（上一个状态=已连接）")
                            emitSignal(PcSignal.LinkDown)
                        }
                    }

                    WsLinkState.Connecting -> Unit
                }
            }
        }
        sessionScope.launch {
            client.pcName.collect { name -> if (name.isNotBlank()) _pcName.value = name }
        }
        sessionScope.launch {
            client.lastActiveAt.collect { at -> if (at > 0L) _lastActiveAt.value = at }
        }
        sessionScope.launch {
            client.powerState.collect { state ->
                power.value = state
                // StateFlow 会自己去重，所以「电脑重复发同一个 power 帧」不会再触发一次信号
                when (state) {
                    Protocol.Value.ON -> {
                        Log.i(TAG, "电源信号：PowerOn")
                        emitSignal(PcSignal.PowerOn)
                    }

                    Protocol.Value.OFF -> {
                        Log.i(TAG, "电源信号：PowerOff")
                        emitSignal(PcSignal.PowerOff)
                    }

                    else -> Unit
                }
            }
        }

        val statusPoller = StatusPoller(
            scope = sessionScope,
            client = statusHttpClient,
            configProvider = { config },
            onResult = { polledOnline.value = it }
        )
        poller = statusPoller
        // 恢复两个开关（配置变更会重建 poller，不恢复的话轮询就悄悄没了）
        if (panelVisible) statusPoller.setPanelVisible(true)
        if (wolWaiting) statusPoller.setWolWaiting(true)

        client.start()
    }

    private suspend fun disconnectInternal() {
        poller?.stop()
        poller = null
        wsClient?.stop()
        wsClient = null
        connectionScope?.cancel()
        connectionScope = null
        config = null
        power.value = null
        polledOnline.value = null
    }

    // ------------------------------------------------------------------
    // 状态汇总
    // ------------------------------------------------------------------

    /**
     * 合成四态。
     *
     * 优先级：Debug 覆盖 > 链路状态 > 轮询结果。
     *
     * ### 任务 26 的口径调整（使用者在收尾时明确拍板）
     * 「电脑关机 / 电脑端没启动」是日常常态，不是要让用户排错的错误。
     * 所以：**以前连上过这台电脑 + 现在的错误原因是「电脑不在线」那一类 → 判成「离线」**；
     * `TokenInvalid` / `ConfigMissing` 仍然判成「错误」——那两种确实要用户动手改配置。
     * `power.off → Offline` 的语义、以及其它三个分支一个字都没动。
     */
    private fun deriveState(
        linkState: WsLinkState,
        powerState: String?,
        polled: Boolean?,
        mock: PcState?,
        hadOnline: Boolean
    ): PcState {
        // Debug 的 mockPcState 覆盖点：全工程只有这一处判断（任务 05 只留接口）
        if (mock != null) return mock

        return when (linkState) {
            WsLinkState.Connecting -> PcState.Connecting

            // WS 在线时由 power 帧驱动：电脑已经关机但连接还没断的瞬间，也要立刻显示离线
            WsLinkState.Open -> if (powerState == Protocol.Value.OFF) {
                PcState.Offline
            } else {
                PcState.Online
            }

            // WS 掉线时，如果面板可见期间问出过「电脑开着」，就显示在线（PC 开着但 WS 还没恢复）
            WsLinkState.Offline -> if (polled == true) PcState.Online else PcState.Offline

            // 任务 26：以前能连上、现在连不上（主机不通 / 端口没开 / 其它链路问题）→ 离线
            is WsLinkState.Error -> if (hadOnline && linkState.reason.isComputerStandby()) {
                PcState.Offline
            } else {
                PcState.Error(linkState.reason)
            }
        }
    }

    /**
     * 这个错误原因是不是「电脑不在线」这一类常态（任务 26）。
     *
     * - [LinkError.HostUnreachable]：电脑关机 / 不在同一网段 / 防火墙；
     * - [LinkError.AgentDown]：电脑开着，但 DeskLink 电脑端没启动；
     * - [LinkError.Unknown]：连上了却异常断开之类，同样不需要用户改配置。
     *
     * token 错与配置不全是**配置问题**，必须继续显示成「错误」并给出排错提示。
     */
    private fun LinkError.isComputerStandby(): Boolean = when (this) {
        LinkError.HostUnreachable, LinkError.AgentDown, LinkError.Unknown -> true
        LinkError.TokenInvalid, LinkError.ConfigMissing -> false
    }

    /**
     * 记录一次「跃迁到在线」（任务 26）。
     *
     * 三条约束：
     * 1. 调用点只有上面 `collect` 里的那一处，条件是「上一个状态不是在线、新状态是在线」；
     * 2. 写盘跑在 [scope]（`Dispatchers.IO`）里，主线程不碰磁盘；
     * 3. 失败只记日志：异常在这里就被吃掉，**绝不影响状态流**——状态值在上面已经写完了，
     *    哪怕磁盘满、权限异常，界面该显示什么还是显示什么。
     */
    private fun recordLastOnline() {
        val recorder = lastOnlineRecorder ?: return
        val at = System.currentTimeMillis()
        scope.launch {
            try {
                recorder(at)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "记录上次在线时间失败（不影响连接状态）", e)
            }
        }
    }

    /**
     * 把 `DebugConfig.mockPcState` 的字符串翻成四态；null 表示不覆盖。
     */
    private fun parseMockState(raw: String?): PcState? = when (raw?.trim()?.lowercase()) {
        "on" -> PcState.Online
        "off", "offline" -> PcState.Offline
        else -> null
    }

    /** 指令类型。 */
    private sealed interface Command {
        data class Connect(val config: ConnectionConfig) : Command
        data object Disconnect : Command
        data object ConfigMissing : Command
        data class PanelVisible(val visible: Boolean) : Command
        data class WolWaiting(val waiting: Boolean) : Command
        data class MockState(val state: PcState?) : Command

        /** 用户点了「连接」：按当前配置立刻重连（任务 26）。 */
        data object ConnectNow : Command
    }
}
