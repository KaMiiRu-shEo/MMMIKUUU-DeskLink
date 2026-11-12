package com.mmmikuuu.desklink.net

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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

    /** 全局 IO 作用域：所有连接、轮询、状态汇总都跑在这里。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** WS 专用 OkHttpClient（8 秒超时、无 pingInterval），用到时才创建。 */
    private val wsHttpClient: OkHttpClient by lazy { WsClient.defaultHttpClient() }

    /** `/status` 专用 OkHttpClient（3 秒超时）。 */
    private val statusHttpClient: OkHttpClient by lazy { StatusPoller.defaultHttpClient() }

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

    // ---------------- 参与状态汇总的四路输入 ----------------
    private val link = MutableStateFlow<WsLinkState>(WsLinkState.Connecting)
    private val power = MutableStateFlow<String?>(null)
    private val polledOnline = MutableStateFlow<Boolean?>(null)
    private val mockState = MutableStateFlow<PcState?>(null)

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
            combine(link, power, polledOnline, mockState) { linkState, powerState, polled, mock ->
                deriveState(linkState, powerState, polled, mock)
            }.collect { _state.value = it }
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
                // §6.1：面板可见时顺带要一次最新状态
                if (command.visible) wsClient?.requestStatus()
            }

            is Command.WolWaiting -> {
                wolWaiting = command.waiting
                poller?.setWolWaiting(command.waiting)
            }

            is Command.MockState -> mockState.value = command.state
        }
    }

    private suspend fun connectInternal(newConfig: ConnectionConfig) {
        if (config == newConfig && wsClient != null) return

        Log.i(TAG, "开始连接 ${newConfig.host}:${newConfig.port}")
        disconnectInternal()
        config = newConfig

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
     */
    private fun deriveState(
        linkState: WsLinkState,
        powerState: String?,
        polled: Boolean?,
        mock: PcState?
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

            is WsLinkState.Error -> PcState.Error(linkState.reason)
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
    }
}
