package com.mmmikuuu.desklink.mode

import android.content.Context
import android.util.Log
import com.mmmikuuu.desklink.core.LaunchResult
import com.mmmikuuu.desklink.core.PackageOps
import com.mmmikuuu.desklink.core.PackageRepo
import com.mmmikuuu.desklink.core.PackageResult
import com.mmmikuuu.desklink.core.WakeController
import com.mmmikuuu.desklink.core.WakeState
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.DEFAULT_PROTECTED_FALLBACK
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.data.currentProtectedPackages
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.Protocol
import com.mmmikuuu.desklink.service.AndroidModeActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 转场遮罩要等哪个目标到前台（任务 90I）。
 *
 * 这里只描述「等谁」，**不描述怎么显示**：包名解析、`dumpsys` 轮询、窗口显示
 * 全部在 `CoreService` / `ModeTransitionOverlay` 里，状态机本身不碰 Android 界面。
 */
enum class ModeTransitionTarget {
    /** 桌搭模式：等桌搭前台应用（没配置就退到第一个后台应用）到前台。 */
    DESK_FOREGROUND,

    /** 桌面模式：等系统桌面（Launcher）到前台。 */
    LAUNCHER,

    /** 回到主面板：等 DeskLink 自己的 MainActivity 到前台。 */
    CONSOLE
}

/**
 * 遮罩**等什么才算可以收**（任务 90JD；2026-11-23 真机反馈后修订）。
 *
 * 三次修订的来龙去脉：
 * 1. 90I：三条事件一律「动作前铺、最多 1450ms 收」——EnterDesk 动作 4.7–5.4 秒，最后一跳露出来；
 * 2. 90JD 第一版：EnterDesk 改成「解冻完成后、启动前才铺」+「等首帧」——**真机观感失败**：
 *    解冻那 2–3 秒里主面板已经关闭，屏幕回到系统桌面，这一下是裸的（使用者 2026-11-23 反馈）；
 * 3. 本版（反馈后）：**三条事件一律「从 dispatch 那一刻就铺」**，区别只在「收」的判据：
 *    - [FOREGROUND]：目标到前台 **且** 状态机动作完成（冻结 / 解冻 / 启动全做完）才收；
 *    - [FIRST_FRAME]：目标到前台 **且首帧绘制完成** **且** 动作完成才收（桌搭要等时钟真画出来）。
 *
 * 换句话说：`wait` 只决定**收**的条件，不再决定**铺**的时刻 —— 铺的时刻统一是「用户点下去的那一帧」。
 */
enum class ModeTransitionWait {
    /**
     * 段一：等「目标**到前台且窗口画出首帧** + 动作完成 + 显示方向稳定」
     * （进桌面 / 回主面板 / 关机；动作 0.5–1.8 秒）。
     *
     * 2026-11-24（任务 90JD1）加了两条：
     * - 「窗口画出首帧」：只凭 `mResumedActivity` 会在屏幕上还显示旧界面的那一瞬就算命中，
     *   回主面板时表现就是「面板还没真的画出来，遮罩先没了」；
     * - 「显示方向稳定」：launcher 是竖屏、时钟是横屏，切桌面时屏幕会转一次；
     *   只等首帧有可能收在转屏中途，用户看到的就是「遮罩断开」。
     */
    FOREGROUND,

    /** 段二：等「目标首帧 + 动作完成」（进桌搭；动作 4.7–5.4 秒，必须等时钟真画出来）。 */
    FIRST_FRAME
}

/**
 * 一次「转场开始」信号（任务 90I；90JD 增加 [wait]）。
 *
 * 状态机只把这张「票据」发出去，`CoreService` 拿着它去显示遮罩、轮询前台、收起遮罩；
 * 状态机不持有 View、不创建窗口、也不播放任何动画。
 *
 * @param id 本次转场的唯一编号（同一进程内递增，用来丢弃过期的确认）
 * @param eventName 触发转场的状态机事件名（日志对拍用）
 * @param target 等哪个目标到前台
 * @param wait 收遮罩要等什么（[ModeTransitionWait]）
 * @param startedAt 发出信号时的墙钟毫秒（只用于日志与测试）
 */
data class ModeTransition(
    val id: Long,
    val eventName: String,
    val target: ModeTransitionTarget,
    val wait: ModeTransitionWait,
    val startedAt: Long
)

/**
 * 一次「请立刻收起当前遮罩」的请求（任务 90JD 兜底②）。
 *
 * 只在**用户再次触发模式事件**、而上一张遮罩还挂着时发出：那条新事件仍然按 90I 的口径
 * 「忽略」（避免连跳两下），但遮罩必须马上收掉 —— 90JD 起遮罩**没有固定上限**，
 * 靠"忽略"把一张永远不会收的遮罩留在屏幕上就是死锁。
 *
 * @param at 发出请求的墙钟毫秒（日志用）
 * @param eventName 被忽略的那个模式事件名
 * @param activeId 当时正在等待的转场编号；null 表示没有活动转场
 */
data class ModeTransitionAbort(
    val at: Long,
    val eventName: String,
    val activeId: Long?
)

/**
 * 转场门的纯规则（任务 90I）：哪些事件要转场、等遮罩确认最多多久。
 *
 * 放在状态机文件里是因为「哪些事件算用户主动切模式」属于状态机语义；
 * 它**不包含**任何显示逻辑，单测可以在 JVM 上直接覆盖。
 */
object ModeTransitionGate {

    /** 等 `CoreService` 回「遮罩已显示」的最长时间；超时也必须放行，绝不能让状态机卡死。 */
    const val ACK_TIMEOUT_MS: Long = 1200L

    /**
     * 只有用户主动切「桌面 / 桌搭 / 面板」的事件才铺遮罩。
     *
     * 刻意**不包含** `WsDown` 这类自动冻结：断链冻结是电脑端/网络触发的，
     * 用户没有在切模式，铺一层全屏遮罩只会让人以为误触（台账 V13-2）。
     * 也不包含 `PowerOn` / `WakeSuccess`：它们虽然可能间接改模式，
     * 但属于自动链路，铺遮罩反而会盖住「正在唤醒电脑」的过渡页。
     *
     * 2026-11-24（任务 90JD1 返工）：**`PowerOff` 也不在这里**。
     * 使用者要求「关机回主面板的对应操作改为直接复用桌面模式、桌搭模式对应的返回主面板操作」，
     * 所以关机不再自己铺一张遮罩，而是直接投递 [ModeEvent.ReturnToConsole] ——
     * 遮罩、冻结、落点全部由那条事件自己的动作完成（见 [handlePowerOff]）。
     * 这样既没有两套实现，也不会出现「PowerOff 一张遮罩 + ReturnToConsole 又一张」打架。
     */
    private val TRIGGER_EVENTS: Set<ModeEvent> = setOf(
        ModeEvent.EnterDesktop,
        ModeEvent.EnterDesk,
        ModeEvent.ReturnToConsole,
        // 2026-11-24 使用者要求：悬浮面板的「模式切换」（桌面 / 桌搭来回切）也要有遮罩，
        // 否则在桌面上切桌搭时会直接看到 launcher → 时钟 的裸切换。
        // 这是对 90I「开闸事件表只 3 条」的有意扩展，已在 90JD 报告 §十五 登记。
        ModeEvent.ToggleManualFreeze
    )

    /** 这个事件要不要先铺遮罩。 */
    fun shouldTransition(event: ModeEvent): Boolean = event in TRIGGER_EVENTS

    /**
     * 这个事件对应的前台目标；不触发转场的事件返回 null。
     *
     * 注意 [ModeEvent.PowerOff] 返回 null：它本身不铺遮罩（见 [TRIGGER_EVENTS] 的说明），
     * 关机要的那张遮罩来自它投递的 [ModeEvent.ReturnToConsole]（目标 = [ModeTransitionTarget.CONSOLE]）。
     */
    fun targetOf(event: ModeEvent): ModeTransitionTarget? = when (event) {
        ModeEvent.EnterDesktop -> ModeTransitionTarget.LAUNCHER
        ModeEvent.EnterDesk -> ModeTransitionTarget.DESK_FOREGROUND
        ModeEvent.ReturnToConsole -> ModeTransitionTarget.CONSOLE
        // 悬浮面板的切换要看「当前冻不冻」才知道往哪边切，见 [targetFor]
        else -> null
    }

    /**
     * 求一个事件的**真正**目标：`ToggleManualFreeze` 要看当前策略往哪边切。
     *
     * [shouldFreeze] 是投递那一刻 `FreezeArbiter.shouldFreeze` 的值：
     * - true（当前是冻结态）→ 这次会 `enterDesk`（解冻并起时钟），目标是桌搭前台；
     * - false → 这次会 `enterDesktop`（冻结并回桌面），目标是系统桌面。
     *
     * 口径与 [handleToggleManualFreeze] 完全一致：`if (shouldFreeze) enterDesk else enterDesktop`。
     */
    fun targetFor(event: ModeEvent, shouldFreeze: Boolean): ModeTransitionTarget? = when (event) {
        ModeEvent.ToggleManualFreeze ->
            if (shouldFreeze) ModeTransitionTarget.DESK_FOREGROUND else ModeTransitionTarget.LAUNCHER

        else -> targetOf(event)
    }

    /** 目标决定「收的判据」：桌搭前台要等首帧，其余等到前台即可。 */
    fun waitFor(target: ModeTransitionTarget): ModeTransitionWait =
        if (target == ModeTransitionTarget.DESK_FOREGROUND) {
            ModeTransitionWait.FIRST_FRAME
        } else {
            ModeTransitionWait.FOREGROUND
        }


}

/**
 * 状态机（`PLAN.md` §6.4 的 13 行表，`任务书.md` §7.2）。
 *
 * ### 它是什么
 * 整个 App 里**唯一**能改 [UiMode] 的地方。所有输入都收敛成 [ModeEvent]，由本类串行处理：
 *
 * ```
 * 亮灭屏 / power 帧 / WS 断链 / 按钮 / 开机广播
 *              ↓  翻译成 ModeEvent
 *        ModeController（单队列 + 单 Mutex）
 *              ↓  动作 + 结果
 *      StateFlow<ModeState>  →  UI / 悬浮窗只读
 * ```
 *
 * ### 三条不可退让的规矩（任务 08 硬性要求）
 * 1. **状态变更只在这里产生**：界面与悬浮窗只读 [state]，不许自己判断「该不该冻结」；
 * 2. **所有动作串行**：事件进队列，由**一个**消费者协程按顺序取出，每一条都在
 *    [actionMutex] 里执行，绝不允许两路 suspend/unsuspend 并发；
 * 3. **同类事件 300ms 内合并**：见 [dispatch] 与 [Protocol.MODE_EVENT_MERGE]。
 *
 * ### 13 行表的实现位置
 * 每个事件一个 `handleXxx()` 方法，方法头注释里写明它在表里的「前置 / 动作 / 结果」，
 * 方便逐行验收（`docs/验收报告/08-报告.md` 每行给一条证据）。
 *
 * ### 线程模型
 * - [dispatch] 可以在任意线程调用（主线程、广播接收器、IO 协程），它只入队、不等结果；
 * - 消费者固定跑 [Dispatchers.IO]（root 命令、`am start` 都是阻塞 IO）；
 * - 需要主线程的动作（例如 `startActivity`）由 [ModeDeviceActions] 的实现自己切回 Main；
 * - [state] 是 `StateFlow`，界面随便订阅，读到的永远是最新值。
 *
 * @param scope 跑状态机的作用域（生产环境：进程级 IO 作用域；单测：`runTest` 的作用域）
 * @param arbiter 冻结仲裁器（唯一入口 `FreezeArbiter.get(context)`，见台账第 46 条）
 * @param packages 包操作（生产环境就是 `PackageRepo`；单测注入假实现）
 * @param settingsProvider 读当前配置（生产环境读 `SettingsStore.settings`；首次会读一次盘）
 * @param actions 亮屏 / 熄屏 / 弹面板（生产环境是 `AndroidModeActions`）
 * @param pcStateProvider 电脑四态的当前值（只用来判断「电脑是否离线」这个前置条件）
 * @param wakeState 开机链路的状态流（由 [start] 桥接成 [ModeEvent.WakeSuccess] / [ModeEvent.WakeFailed]）
 * @param startWake 真正发起唤醒（生产环境就是 `WakeController.instance.wake`）
 * @param clock 时间源（单测里换成可控时钟，用来验证 120 秒冷却）
 * @param protectedDefaults 默认硬保护名单的来源（任务 90JK：基础两项 + **当前默认桌面**）。
 *   生产环境每次现解析，换桌面后「全部解冻（应急）」的名单自动跟着变；单测可以不传。
 */
class ModeController(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val arbiter: FreezeArbiter,
    private val packages: PackageOps,
    private val settingsProvider: suspend () -> AppSettings,
    private val actions: ModeDeviceActions,
    private val pcStateProvider: () -> PcState,
    private val wakeState: StateFlow<WakeState>,
    private val startWake: (AppSettings) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val protectedDefaults: suspend () -> List<String> = { DEFAULT_PROTECTED_FALLBACK }
) {

    private val _state = MutableStateFlow(ModeState(updatedAt = clock()))

    /** 界面与悬浮窗**唯一**该读的状态（任务 08 硬性要求 1）。 */
    val state: StateFlow<ModeState> = _state.asStateFlow()
    private val _transition = MutableStateFlow<ModeTransition?>(null)

    /**
     * 转场门对外发的唯一信号（任务 90I）：非 null = 转场开始，null = 动作已完成、转场结束。
     *
     * **状态机只发信号**：谁显示遮罩、显示多久、什么时候淡出，全部由 `CoreService` 决定。
     * 界面与悬浮窗也可以订阅它做只读展示，但不许拿它改模式。
     */
    val transition: StateFlow<ModeTransition?> = _transition.asStateFlow()

    private val _transitionAbort = MutableStateFlow<ModeTransitionAbort?>(null)

    /**
     * 「请立刻收起当前遮罩」的唯一信号（任务 90JD 兜底②）。
     *
     * 非 null 的每一次赋值都代表一次新请求（带 [ModeTransitionAbort.at] 与事件名）。
     * 状态机依旧不碰任何窗口：谁收、怎么收，全在 `CoreService` 里。
     */
    val transitionAbort: StateFlow<ModeTransitionAbort?> = _transitionAbort.asStateFlow()

    /** 转场编号：进程内单调递增，用来丢弃过期的「遮罩已显示」确认。 */
    private val transitionSequence = AtomicLong(0L)

    /** 当前正在走的转场（含一个等待 CoreService 确认显示的 Deferred）。 */
    @Volatile
    private var activeTransition: ActiveTransition? = null

    /** 保护 activeTransition 的建/拆；不能让它和 dispatch 的忽略判断打架。 */
    private val transitionLock = Any()

    /** 当前模式的快捷读法（只需要模式的场景用它）。 */
    val uiMode: UiMode get() = _state.value.uiMode

    // ------------------------------------------------------------------
    // 串行化
    // ------------------------------------------------------------------

    /** 事件队列：保证「谁先到谁先处理」，与协程调度顺序无关。 */
    private val queue = Channel<QueuedEvent>(Channel.UNLIMITED)

    /** 唯一把动作串起来的锁：任何时刻只有一个动作在跑（硬性要求 2）。 */
    private val actionMutex = Mutex()

    /** 当前正在执行的动作（「全部解冻（应急）」要能打断它）。 */
    @Volatile
    private var currentAction: Job? = null

    /** 同类事件合并窗口用的「上次接受时间」。 */
    private val lastAcceptedAt = HashMap<String, Long>()

    /** 合并窗口的锁（[dispatch] 可能被多线程同时调用）。 */
    private val mergeLock = Any()

    /** 进程内上一次「成功弹出面板」的时间，用来实现 120 秒冷却（`PLAN.md` §6.3）。 */
    @Volatile
    private var lastPanelShownAt: Long = 0L

    private val started = AtomicBoolean(false)

    init {
        // 唯一的消费者：按入队顺序逐个执行，每条都在 actionMutex 里
        scope.launch {
            for (item in queue) {
                val job = launch {
                    actionMutex.withLock { handle(item) }
                }
                currentAction = job
                job.join()
                if (currentAction === job) currentAction = null
            }
        }
    }

    // ------------------------------------------------------------------
    // 对外入口
    // ------------------------------------------------------------------

    /**
     * 启动过程级的两个桥接（幂等）：
     * 1. 预热配置（读一次盘，避免第一条事件等磁盘）；
     * 2. 把 [wakeState] 的成功 / 失败翻译成 [ModeEvent.WakeSuccess] / [ModeEvent.WakeFailed]。
     *
     * 为什么唤醒结果是「桥接」而不是在 [handleWakeClicked] 里等：
     * `WakeController` 最多要等 60 秒（任务 06），如果在状态机里等，会把 [actionMutex] 占 60 秒，
     * 期间 `power.off` 这种要命的事件就排队了。唤醒链路只发包 + 探测端口、不碰冻结，
     * 所以它自己串行，结果再以事件形式回到状态机。
     */
    fun start() {
        if (!started.compareAndSet(false, true)) {
            Log.i(TAG, "状态机已经启动过，本次忽略重复调用")
            return
        }
        Log.i(TAG, "状态机启动：当前模式=${_state.value.uiMode.displayName}")
        scope.launch {
            try {
                settingsProvider()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "启动时预热配置失败（后续事件仍会重试读取）", e)
            }
        }
        scope.launch { bridgeWakeState() }
    }

    /**
     * 投递一个事件。
     *
     * 合并规则（`PLAN.md` §6.4）：同一类事件在 [Protocol.MODE_EVENT_MERGE] 内重复到达时，
     * 只处理第一条，后面的丢弃并记日志 —— 典型场景是亮屏瞬间系统连发两次 `SCREEN_ON`。
     *
     * @param extraPackages 验收辅助：任务 07 界面上的「追加测试包名」输入框用它把一个
     *   故意写错的包名并进本次动作，验证「单包失败不影响其余包」。正式路径不传。
     */
    fun dispatch(event: ModeEvent, extraPackages: List<String> = emptyList()) {
        val now = clock()
        val window = Protocol.MODE_EVENT_MERGE.inWholeMilliseconds
        synchronized(mergeLock) {
            val last = lastAcceptedAt[event.name]
            if (last != null && now - last < window) {
                Log.i(TAG, "同类事件 ${event.name} 距上次 ${now - last}ms（<$window" + "ms）→ 合并丢弃")
                return
            }
            lastAcceptedAt[event.name] = now
        }

        // 任务 90I：用户主动切模式时，**先**把「转场开始」信号发出去，再入队。
        // 顺序很关键：dispatch 的调用方（主面板 / 悬浮面板）紧接着会 finish / startActivity，
        // 如果等队列消费者处理到这里才发信号，遮罩就会晚一帧，系统的应用切换动画会先露出来。
        // 这里只发信号，不显示任何东西；真正的窗口由 CoreService 订阅后加。
        val transition = if (ModeTransitionGate.shouldTransition(event)) {
            val started = beginTransition(event)
            if (started == null) {
                Log.i(TAG, "转场进行中，忽略 ${event.name}（避免连点造成连跳两下）")
                // 任务 90JD 兜底②：这条事件仍然"忽略"（不连跳两下），但遮罩必须立刻收。
                // 90JD 起遮罩没有固定上限，如果只忽略不通知，一张永远等不到前台的遮罩会挂在屏幕上。
                requestTransitionAbort(event)
                return
            }
            started
        } else {
            null
        }

        val extras = extraPackages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val extraText = if (extras.isEmpty()) "" else "（追加验收包 $extras）"
        Log.i(TAG, "事件入队：${event.name}$extraText")
        val result = queue.trySend(QueuedEvent(event, extras, transition))
        if (result.isFailure) {
            // 只有队列被关闭 / 取消时才会走到这里；不许静默
            val reason = result.exceptionOrNull()?.message ?: "队列已关闭"
            Log.e(TAG, "事件 ${event.name} 入队失败：$reason")
            DebugBus.emit { DebugEvent.Error(TAG, "事件 ${event.name} 入队失败：$reason") }
            if (transition != null) finishTransition(transition, "事件入队失败")
        }
    }

    // ------------------------------------------------------------------
    // 转场门（任务 90I）：只发信号，不碰 View / Overlay / 动画
    // ------------------------------------------------------------------

    /**
     * CoreService 在遮罩真正显示（首帧已绘制）后调用；也可以在显示失败时立刻调用 false 放行。
     *
     * 这是一个**确认回执**，不是动作入口：它不改模式、不触发任何界面代码。
     *
     * @param id [ModeTransition.id]；过期的回执会被忽略
     * @param overlayShown true = 遮罩已显示；false = 没有悬浮窗权限 / addView 失败，状态机立即放行
     */
    fun notifyTransitionReady(id: Long, overlayShown: Boolean) {
        val active = activeTransition
        if (active == null || active.token.id != id) {
            Log.i(TAG, "忽略过期的遮罩就绪通知：id=$id（当前=" + (active?.token?.id?.toString() ?: "无") + "）")
            return
        }
        val first = active.ready.complete(overlayShown)
        if (overlayShown) {
            Log.i(TAG, "遮罩已确认显示：id=$id，开始执行 ${active.token.eventName}")
        } else {
            Log.w(TAG, "遮罩显示失败：id=$id；立即放行 ${active.token.eventName}，不白等 500ms")
        }
        if (!first) Log.i(TAG, "重复的遮罩就绪通知：id=$id（已忽略）")
    }

    /**
     * 建一次转场：占用转场门、发信号、准备「等确认」的 Deferred。
     *
     * 返回 null 表示已经有一次转场在走（连点），调用方应当丢弃本次事件。
     */
    private fun beginTransition(event: ModeEvent): ModeTransition? {
        val token: ModeTransition
        synchronized(transitionLock) {
            if (activeTransition != null) return null
            val target = ModeTransitionGate.targetFor(event, arbiter.shouldFreeze.value)
                ?: return null
            val wait = ModeTransitionGate.waitFor(target)
            token = ModeTransition(
                id = transitionSequence.incrementAndGet(),
                eventName = event.name,
                target = target,
                wait = wait,
                startedAt = clock()
            )
            activeTransition = ActiveTransition(token, CompletableDeferred())
        }
        // 先记 active 再发信号：万一 CoreService 是同步订阅（Main.immediate），
        // 它回调 notifyTransitionReady 时能立刻找到这张票据。
        //
        // 2026-11-23 真机反馈后定的口径：**三条事件一律在 dispatch 这一帧就发信号**。
        // 原因是「解冻阶段不铺」会让主面板先关掉、屏幕回到系统桌面，那一下是裸的 ——
        // 遮罩必须从用户点下去的那一刻就盖住，收的时候再按 wait 去等目标 / 首帧 / 动作完成。
        _transition.value = token
        Log.i(
            TAG,
            "转场开始：id=${token.id}，事件=${token.eventName}，目标=${token.target}，" +
                "收的判据=${token.wait}，从这一刻起铺遮罩"
        )
        return token
    }

    /**
     * 兜底②：用户再次触发模式事件时，请 `CoreService` 立刻收起当前遮罩（任务 90JD）。
     *
     * 为什么让状态机发这条请求而不是让 CoreService 自己观察模式事件：
     * 「哪些事件被忽略」只有这里知道（合并窗口、转场门都在本类），让遮罩层去猜会重复实现一遍规则。
     */
    private fun requestTransitionAbort(event: ModeEvent) {
        val activeId = activeTransition?.token?.id
        val signal = ModeTransitionAbort(at = clock(), eventName = event.name, activeId = activeId)
        _transitionAbort.value = signal
        Log.w(
            TAG,
            "兜底②：用户再次触发模式事件 ${event.name} → 请求立即收起当前遮罩" +
                "（转场 id=${activeId?.toString() ?: "无"}）"
        )
    }

    /** 等 CoreService 确认遮罩已显示；超时/失败都继续执行原动作，绝不让转场卡死状态机。 */
    private suspend fun awaitTransitionReady(token: ModeTransition) {
        val active = activeTransition
        if (active == null || active.token.id != token.id) return
        val result = withTimeoutOrNull(ModeTransitionGate.ACK_TIMEOUT_MS) { active.ready.await() }
        when (result) {
            true -> Log.i(TAG, "遮罩确认完成，开始执行 ${token.eventName}（id=${token.id}）")
            false -> Log.w(TAG, "遮罩明确显示失败，继续执行 ${token.eventName}（不阻塞）")
            null -> Log.w(
                TAG,
                "等待遮罩确认超过 ${ModeTransitionGate.ACK_TIMEOUT_MS}ms，继续执行 ${token.eventName}（" +
                    "遮罩可能被系统拦掉；转场预算由 CoreService 兜底）"
            )
        }
    }

    /**
     * 转场结束（动作已完成）：发出 null 信号，并释放转场门。
     *
     * 段二（EnterDesk）有一种正常情况是「信号从来没发出去」——比如配置里一个桌搭应用都没有，
     * 压根不会 startActivity。这时 compareAndSet 会失败，不是错误，只是没有遮罩要收；
     * 日志里写清楚，免得排查时以为丢了信号。
     */
    private fun finishTransition(token: ModeTransition, reason: String) {
        synchronized(transitionLock) {
            val active = activeTransition
            if (active?.token?.id != token.id) return
            activeTransition = null
        }
        val emitted = _transition.compareAndSet(token, null)
        val elapsed = clock() - token.startedAt
        if (emitted) {
            Log.i(TAG, "转场结束：id=${token.id}，事件=${token.eventName}，动作耗时=${elapsed}ms，$reason")
        } else {
            Log.i(
                TAG,
                "转场结束（段二未铺过遮罩）：id=${token.id}，事件=${token.eventName}，" +
                    "动作耗时=${elapsed}ms，$reason"
            )
        }
    }

    /**
     * 「全部解冻（应急）」—— 整个项目唯一的安全绳（台账第 49 条）。
     *
     * 它**故意不走事件队列**：排队意味着要等前面那个可能卡住的冻结动作跑完，
     * 而安全绳的定义是「立刻生效」。执行顺序：
     * 1. 打断当前动作（`cancelAndJoin`，等它把 su 会话清理干净再往下走）；
     * 2. 让仲裁器清掉 auto / manual 并无条件 `pm unsuspend`（仲裁器内部自己串行）；
     * 3. 模式回到 [UiMode.PANEL]，逐包结果交给界面。
     *
     * 注意：这里仍然由本类改 [UiMode]，符合「状态变更只能由 ModeController 产生」。
     */
    fun emergencyUnsuspend(extraPackages: List<String> = emptyList()) {
        scope.launch {
            Log.w(TAG, "收到「全部解冻（应急）」：先打断当前动作，再清 auto/manual 并无条件解冻")
            try {
                currentAction?.cancelAndJoin()
                currentAction = null

                // 任务 90JL：应急解冻的落点是主面板，时钟页必须一起收掉（否则钟还在走）。
                actions.hideClock()

                val settings = settingsProvider()
                // 任务 90JK：默认硬保护名单每次现算（基础两项 + 当前默认桌面），不写死桌面包名
                val defaults = protectedDefaults()
                Log.i(TAG, "应急解冻使用的默认保护名单：$defaults")
                val all = (deskPackages(settings, extraPackages) + defaults + settings.protectedPackages)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()

                _state.update { it.copy(busy = true, lastEvent = EVENT_EMERGENCY) }
                val outcome = arbiter.emergencyUnsuspend(all)
                val steps = stepsOf(outcome, ModeStepKind.UNFREEZE)
                _state.update {
                    it.copy(busy = false, lastEvent = EVENT_EMERGENCY, steps = steps, message = outcome.message)
                }
                logFailures("应急解冻", steps)
                setUiMode(
                    UiMode.PANEL,
                    "用户点了「全部解冻（应急）」：已清除自动/手动冻结标记，并按真实状态解冻 ${steps.size} 个应用"
                )
            } catch (e: CancellationException) {
                Log.w(TAG, "应急解冻被取消")
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "应急解冻失败（这是安全绳，必须看清楚原因）", e)
                DebugBus.emit { DebugEvent.Error(TAG, "应急解冻失败：${e.message}") }
                _state.update {
                    it.copy(busy = false, message = "应急解冻失败：${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 事件分发（13 行表）
    // ------------------------------------------------------------------

    /** 单条事件的处理入口：统一加日志、统一兜异常、统一维护 busy。 */
    private suspend fun handle(item: QueuedEvent) {
        val event = item.event
        _state.update { it.copy(busy = true, lastEvent = event.name) }
        Log.i(TAG, "处理事件 ${event.name}（当前模式=${_state.value.uiMode.displayName}）")
        try {
            // 任务 90I / 90JD：转场事件先等遮罩确认显示（首帧 preDraw 回执），再执行原有动作。
            // 等待最多 500ms；超时或显示失败都继续，绝不让一个遮罩把状态机卡住。
            // 三条事件都走这条 —— 遮罩在 dispatch 时就已经挂上，动作必须等它真的上屏再开始。
            item.transition?.let { awaitTransitionReady(it) }
            when (event) {
                ModeEvent.ScreenOn -> handleScreenOn()
                ModeEvent.PowerOn -> handlePowerOn(SOURCE_POWER_ON, item.extras)
                ModeEvent.PowerOff -> handlePowerOff(item.extras)
                ModeEvent.WsDown -> handleWsDown()
                ModeEvent.WsUp -> handleWsUp()
                ModeEvent.WakeClicked -> handleWakeClicked()
                ModeEvent.WakeSuccess -> handleWakeSuccess(item.extras)
                ModeEvent.WakeFailed -> handleWakeFailed()
                ModeEvent.ToggleManualFreeze -> handleToggleManualFreeze(item.extras)
                ModeEvent.EnterDesk -> enterDesk(item.extras, "用户点「桌搭模式」")
                ModeEvent.EnterDesktop -> enterDesktop(item.extras, "用户点「桌面模式」")
                ModeEvent.ReturnToConsole -> enterConsole(item.extras)
                ModeEvent.BootCompleted -> handleBootCompleted()
                ModeEvent.OrientationChanged -> handleOrientationChanged()
            }
        } catch (e: CancellationException) {
            // 应急解冻会打断正在跑的动作：这不是错误，把取消继续抛出去
            Log.w(TAG, "事件 ${event.name} 被取消（多半是点了「全部解冻（应急）」）")
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "处理事件 ${event.name} 时出现未预期的异常", e)
            DebugBus.emit { DebugEvent.Error(TAG, "处理事件 ${event.name} 失败：${e.message}") }
            _state.update {
                it.copy(message = "处理 ${event.name} 失败：${e.message ?: e.javaClass.simpleName}")
            }
        } finally {
            // 动作完成（或取消）后才发「转场结束」；遮罩本身何时收起由 CoreService 按
            // 前台命中 / 1.5 秒预算决定，状态机不替它做动画判断。
            item.transition?.let { finishTransition(it, "动作完成") }
            // 取消路径也要把 busy 清掉；这里不挂起，所以在已取消的协程里也能执行
            _state.update { it.copy(busy = false) }
        }
    }

    // ------------------------------------------------------------------
    // 第 1 行：ScreenOn
    // ------------------------------------------------------------------

    /**
     * 表第 1 行 —— `ScreenOn`
     *
     * - 前置：距上次弹面板 > [Protocol.SCREEN_ON_COOLDOWN]（120 秒）**且** 电脑离线；
     * - 动作：启动 `MainActivity`（失败 → 全屏 Intent 通知兜底，F-04 / F-20）；
     * - 结果：[UiMode.PANEL]。
     *
     * 两个额外前置（都来自任务书，不属于 13 行表但会影响行为）：
     * 1. `autoShowPanelOnScreenOn=false` 时按设置不弹（T3.4 的验收要求）；
     * 2. 电脑「离线」的判定包括 `Error`（连不上主机 / token 错 / 配置不全）——
     *    这些状态下用户更需要面板，所以按离线处理，日志里会写明具体是哪一种。
     */
    private suspend fun handleScreenOn() {
        val cooldown = Protocol.SCREEN_ON_COOLDOWN.inWholeMilliseconds
        val elapsed = clock() - lastPanelShownAt
        if (lastPanelShownAt > 0L && elapsed < cooldown) {
            Log.i(TAG, "ScreenOn：距上次弹面板 ${elapsed}ms < 冷却 ${cooldown}ms，本次不弹")
            return
        }

        val pcState = pcStateProvider()
        if (!isPcOffline(pcState)) {
            Log.i(TAG, "ScreenOn：电脑状态是「${describePcState(pcState)}」，不是离线，按表不弹面板")
            return
        }

        val settings = settingsProvider()
        if (!settings.autoShowPanelOnScreenOn) {
            Log.i(TAG, "ScreenOn：设置里 autoShowPanelOnScreenOn=false，按设置不启动面板")
            return
        }

        val outcome = actions.showPanel()
        when (outcome.method) {
            PanelMethod.ACTIVITY -> {
                lastPanelShownAt = clock()
                setUiMode(UiMode.PANEL, "亮屏且电脑离线（${describePcState(pcState)}）→ 已启动主面板")
            }

            PanelMethod.FULL_SCREEN_NOTIFICATION -> {
                lastPanelShownAt = clock()
                Log.w(TAG, "ScreenOn：后台启动 Activity 被系统拦掉，已改发全屏 Intent 通知兜底")
                DebugBus.emit {
                    DebugEvent.Error(TAG, "亮屏弹面板失败，已降级为全屏通知：${outcome.detail ?: "原因未知"}")
                }
                setUiMode(UiMode.PANEL, "亮屏且电脑离线 → 主面板被拦，已发全屏通知（${outcome.detail}）")
            }

            PanelMethod.FAILED -> {
                // 两条路都不通：不改模式、不更新冷却（下次亮屏还要再试），但必须留痕
                val detail = outcome.detail ?: "原因未知"
                Log.e(TAG, "ScreenOn：面板没弹出来，全屏通知也失败：$detail")
                DebugBus.emit { DebugEvent.Error(TAG, "亮屏弹面板彻底失败：$detail") }
                _state.update { it.copy(message = "亮屏要弹面板，但主界面与全屏通知都失败了：$detail") }
            }
        }
    }

    // ------------------------------------------------------------------
    // 第 2、3 行：PowerOff
    // ------------------------------------------------------------------

    /**
     * 表第 2 行 —— `PowerOff` 且 `autoExitDeskOnShutdown=true`
     *
     * - 动作：关机动画（任务 13，本任务只记日志）→ 冻结 → 面板 → `keyevent 223` 熄屏；
     * - 结果：[UiMode.PANEL]。
     *
     * 表第 3 行 —— `PowerOff` 且开关关闭：**无动作**，模式不变（靠日志与单测证明）。
     *
     * 说明：冻结失败也继续走「面板 + 熄屏」—— 用户能看见的最后反馈不能因为一个包失败就没了，
     * 失败原因会逐包写进 [ModeState.steps] 与日志。
     *
     * ### 2026-11-24（任务 90JD1 返工）改「直接复用返回主面板操作」
     *
     * 使用者原话：「关机回主面板的对应操作改为直接复用桌面模式、桌搭模式对应的返回主面板操作」。
     * 所以这里**不再自己拼一套**（以前是 `enterConsole()` + `showPanel()` 直接调），而是与
     * 悬浮面板点「回到主面板」**完全一致**的两步：
     *
     * ```text
     * dispatch(ModeEvent.ReturnToConsole)   // 遮罩（标题「正在回到主面板」）+ 冻结 + 落点 PANEL
     * actions.showPanel()                   // 紧接着拉起主面板（服务侧多一层重试/通知兜底）
     * ```
     *
     * 好处：只有一套「回主面板」实现，观感、日志、落点与手动返回**逐字一致**；
     * 关机也不会再出现「PowerOff 自己一张遮罩 + ReturnToConsole 又一张」的打架
     * （所以 [ModeTransitionGate.TRIGGER_EVENTS] 里已经把 `PowerOff` 拿掉了）。
     *
     * 代价（如实登记）：`extras`（验收用的追加包名）不会传给那条事件 —— 关机路径本来就没人用它。
     *
     * 落点仍然是 [UiMode.PANEL]（由 `ReturnToConsole` 的 `enterConsole()` 写入），
     * 并且**等它真的落到 PANEL 之后才熄屏**（见 [scheduleSleepAfterConsoleSettled]）。
     */
    private suspend fun handlePowerOff(extras: List<String>) {
        val settings = settingsProvider()
        if (!settings.autoExitDeskOnShutdown) {
            Log.i(
                TAG,
                "PowerOff：autoExitDeskOnShutdown=false → 按表不动作，模式保持 ${_state.value.uiMode.displayName}"
            )
            _state.update { it.copy(message = "电脑关机，但「关机自动退桌搭」已关闭，本次不动作") }
            return
        }

        Log.i(
            TAG,
            "PowerOff：电脑已关机（1074）→ **复用「回到主面板」操作**" +
                "（与悬浮面板点「回到主面板」是同一条事件 ReturnToConsole + 同样的拉起方式）" +
                (if (extras.isEmpty()) "" else "；注意：追加验收包 $extras 不会传给那条事件")
        )

        // ① 与桌面 / 桌搭模式的「回到主面板」完全一致：投递同一条事件。
        //    遮罩、冻结、setUiMode(PANEL) 全在 ReturnToConsole 自己的动作里，这里不再重复实现。
        dispatch(ModeEvent.ReturnToConsole)

        // ② 与悬浮面板一致：紧接着拉起主面板；服务侧多一层「重试一次 → 全屏通知」兜底。
        var attempt = 1
        var panel = tryShowPanelOnce(attempt)
        if (panel == null || panel.method == PanelMethod.FAILED) {
            Log.w(
                TAG,
                "PowerOff：第 $attempt 次拉起主面板失败（${describePanel(panel)}）→ " +
                    "${POWER_OFF_PANEL_RETRY_DELAY_MS}ms 后重试一次（兜底第 1 步）"
            )
            delay(POWER_OFF_PANEL_RETRY_DELAY_MS)
            attempt += 1
            panel = tryShowPanelOnce(attempt)
        }

        when (panel?.method) {
            PanelMethod.ACTIVITY -> {
                Log.i(
                    TAG,
                    "PowerOff：第 $attempt 次已把主面板拉到前台（方式=ACTIVITY）→ 等状态机落到 PANEL 再熄屏"
                )
                scheduleSleepAfterConsoleSettled()
            }

            PanelMethod.FULL_SCREEN_NOTIFICATION -> {
                // 任务要求 4 的兜底第 2 步：用全屏 Intent 通知唤起面板。
                Log.w(
                    TAG,
                    "PowerOff：第 $attempt 次主界面被拦，已改发**全屏 Intent 通知**唤起面板（${panel.detail ?: "原因未知"}）；" +
                        "落点仍是主面板"
                )
                DebugBus.emit {
                    DebugEvent.Error(TAG, "关机弹面板降级为全屏通知：${panel.detail ?: "原因未知"}")
                }
                scheduleSleepAfterConsoleSettled()
            }

            PanelMethod.FAILED, null -> {
                // 任务要求 4 的兜底第 3 步：**不要熄屏**，把当前界面留给用户看。
                val detail = panel?.detail ?: "showPanel() 抛异常（详见上一条日志）"
                Log.e(
                    TAG,
                    "PowerOff：主面板与全屏通知都没成功（$detail）→ **不熄屏**，" +
                        "保留当前界面让用户看到发生了什么；模式仍是 ${_state.value.uiMode.displayName}"
                )
                DebugBus.emit { DebugEvent.Error(TAG, "关机回主面板彻底失败，已取消熄屏：$detail") }
                announcePowerOffPanelFailure(detail)
            }
        }
        Log.i(
            TAG,
            "PowerOff 收尾：已投递 ReturnToConsole 并拉起主面板（方式=${panel?.method ?: "失败"}）；" +
                "熄屏由独立协程在模式落到 PANEL 后执行"
        )
    }

    /**
     * 把「面板没拉起来、已取消熄屏」这条原因写回状态栏（给界面显示）。
     *
     * 为什么要延后写：`handlePowerOff` 里投递的 `ReturnToConsole` 会在本方法返回后才执行，
     * 它的 `enterConsole()` 会用「已冻结 N 个应用」覆盖 `message` —— 立刻写会被立刻冲掉。
     * 所以等模式落到 PANEL（或最多 [POWER_OFF_WAIT_PANEL_MS]）之后再写一次，
     * 保证用户最终看到的是「为什么屏没灭」。
     */
    private fun announcePowerOffPanelFailure(detail: String) {
        scope.launch {
            var waited = 0L
            while (waited < POWER_OFF_WAIT_PANEL_MS && _state.value.uiMode != UiMode.PANEL) {
                delay(POWER_OFF_PANEL_POLL_MS)
                waited += POWER_OFF_PANEL_POLL_MS
            }
            // 再让一拍，确保那条事件的 message 已经写完
            delay(POWER_OFF_PANEL_POLL_MS)
            _state.update {
                it.copy(
                    message = "电脑关机了，但主面板没能拉起来（$detail）；已取消熄屏，请手动打开 DeskLink"
                )
            }
            Log.e(TAG, "PowerOff：已把「未熄屏」的原因写回状态栏（等了 ${waited}ms）：$detail")
        }
    }

    /**
     * 等状态机**真的**落到 [UiMode.PANEL] 之后再熄屏（最多等 [POWER_OFF_WAIT_PANEL_MS]）。
     * 为什么放到独立协程里而不是在 [handlePowerOff] 里 `delay`：
     * `handlePowerOff` 持有 [actionMutex]，而 `ReturnToConsole` 的动作要拿**同一把锁** ——
     * 在这里等就是「自己等自己」，会死锁。独立协程不占锁，事件能正常跑完。
     *
     * 这一步也是「关机落点必须是 PANEL」的最后一道保证：只有看到模式变成面板（或超时），
     * 才发熄屏命令；最差情况超时后照样熄屏，并把当时的模式写进日志。
     */
    private fun scheduleSleepAfterConsoleSettled() {
        scope.launch {
            var waited = 0L
            while (waited < POWER_OFF_WAIT_PANEL_MS && _state.value.uiMode != UiMode.PANEL) {
                delay(POWER_OFF_PANEL_POLL_MS)
                waited += POWER_OFF_PANEL_POLL_MS
            }
            val mode = _state.value.uiMode
            if (mode == UiMode.PANEL) {
                Log.i(TAG, "PowerOff：状态机已落到 PANEL（等了 ${waited}ms）→ ${SHUTDOWN_PANEL_SETTLE_MS}ms 后熄屏")
            } else {
                Log.w(
                    TAG,
                    "PowerOff：等了 ${POWER_OFF_WAIT_PANEL_MS}ms 模式仍是 ${mode.displayName}（没落到 PANEL）→ " +
                        "仍然熄屏，现场见上面的探测日志"
                )
            }
            delay(SHUTDOWN_PANEL_SETTLE_MS)
            if (!actions.sleepScreen()) {
                Log.e(TAG, "PowerOff：熄屏命令（keyevent 223）没有执行成功，屏幕可能还亮着")
            }
            Log.i(TAG, "PowerOff 结束：模式=${_state.value.uiMode.displayName}（落点=主面板）")
        }
    }

    /**
     * 拉起主面板一次，异常也翻成 null（**绝不静默**：异常原因一定写日志）。
     *
     * @param attempt 第几次（只用于日志）
     */
    private suspend fun tryShowPanelOnce(attempt: Int): PanelOutcome? = try {
        actions.showPanel()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "PowerOff：第 $attempt 次拉起主面板抛异常：${e.message}")
        null
    }

    /** 面板结果的日志写法（给失败分支用）。 */
    private fun describePanel(outcome: PanelOutcome?): String = when {
        outcome == null -> "抛异常"
        outcome.method == PanelMethod.FAILED -> "FAILED：${outcome.detail ?: "原因未知"}"
        else -> "${outcome.method}：${outcome.detail ?: "无附加说明"}"
    }

    // ------------------------------------------------------------------
    // 第 4、5、6 行：PowerOn / BootCompleted
    // ------------------------------------------------------------------

    /**
     * 表第 4 行 —— `PowerOn` 且 `autoEnterDeskOnBoot=true`
     *
     * - 动作：解冻 → 桌搭动作（解冻全部 → 等 1 秒 → 先启动后台、再启动前台）→ 亮屏；
     * - 结果：[UiMode.DESK]。
     *
     * 表第 5 行 —— `PowerOn` 且开关关闭：只亮屏，模式不变。
     *
     * 两条都先做同一件事：**清掉 `autoFreeze`**。这是 `PLAN.md` §6.4 约束里
     * 「`autoFreeze` 清除必须由 `power.on`」的唯一实现点；清完之后调一次 [FreezeArbiter.apply]，
     * 让真实状态（有没有真的挂着）与策略保持一致 —— 否则会出现「策略说不冻、应用却还挂着」。
     */
    private suspend fun handlePowerOn(source: String, extras: List<String>) {
        val settings = settingsProvider()

        if (arbiter.autoFreeze.value) {
            Log.i(TAG, "$source：按「autoFreeze 只能由 power.on 清除」的约定清掉自动冻结标记")
        }
        arbiter.setAuto(false)

        if (!settings.autoEnterDeskOnBoot) {
            Log.i(TAG, "$source：autoEnterDeskOnBoot=false → 只清冻结标记 + 亮屏，不启动桌搭")
            val outcome = arbiter.apply(deskPackages(settings, extras))
            val steps = stepsOf(outcome, ModeStepKind.UNFREEZE)
            _state.update { it.copy(steps = steps, message = outcome.message) }
            logFailures("开机解冻", steps)
            wakeScreenOrLog("$source（只亮屏）")
            return
        }

        enterDesk(extras, "$source → 自动进桌搭模式（autoEnterDeskOnBoot=true）")
        // 表：解冻 → 桌搭动作 → 亮屏。放在最后，保证亮屏时翻页时钟已经在前台
        wakeScreenOrLog(source)
    }

    /**
     * 表第 6 行 —— `BootCompleted`：手机开机完成。
     *
     * 2026-11-18 按使用者拍板改：这里**不再**等价于 [ModeEvent.PowerOn]，也不看
     * `autoEnterDeskOnBoot`。原因有两条：
     * 1. `autoEnterDeskOnBoot` 的语义是「**电脑**开机（power.on）时自动进桌搭」，
     *    设置文案也是这么写的，手机启动不该套用它；
     * 2. 这台 HyperOS 每次应用进程冷启动都会补发一次 `BOOT_COMPLETED`；套用后会把
     *    刚打开的主面板顶进桌搭，再被 90A 的收尾观察者当成「用户离开控制台」关掉
     *    （2026-11-18 23:07:07 实测）。
     *
     * 所以这里只记日志：常驻服务已由 [com.mmmikuuu.desklink.service.BootReceiver] 拉起，
     * 模式保持启动时的 [UiMode.PANEL]；也不清 `autoFreeze`——约定的清除点仍然只有 `power.on`。
     */
    private suspend fun handleBootCompleted() {
        Log.i(
            TAG,
            "BootCompleted：手机开机完成 → 只启动常驻服务，不自动进桌搭" +
                "（autoEnterDeskOnBoot 只对电脑 power.on 生效）"
        )
    }

    // ------------------------------------------------------------------
    // 第 7、8 行：WsDown / WsUp
    // ------------------------------------------------------------------

    /**
     * 表第 7 行 —— `WsDown`（8 秒没有入站帧）
     *
     * - 前置：「持续 8 秒」由 `WsClient` 的 `Protocol.WS_DEAD_AFTER` 保证，事件到达时已经成立；
     * - 动作：`autoFreeze=true` → 若当前是 [UiMode.DESK] 则冻结；
     * - 结果：[UiMode.PANEL]（2026-11-19 修订：断连后回主面板，不再落 [UiMode.DESKTOP]）。
     *
     * 为什么落主面板：断链时用户最需要的是「状态显示离线、就地重试连接」，
     * 而不是把手机留在桌面模式。自动冻结链路一步没少（仍交给 [FreezeArbiter]），
     * 只改了冻结完成后的落点。
     *
     * 不在 DESK 时只置标记、不执行冻结：表里写的是「若 DESK 则冻结」，
     * 面板模式下（用户正在看面板）贸然冻结会让用户莫名其妙。日志会写清当前模式。
     * 这条分支的落点**不变**：已经在 PANEL 就保持，已经是 DESKTOP（手动冻结）也保持；
     * 本卡只改「DESK 断链 → 冻结 → 落哪里」这一条路径。
     */
    private suspend fun handleWsDown() {
        arbiter.setAuto(true)
        val mode = _state.value.uiMode
        if (mode != UiMode.DESK) {
            Log.i(TAG, "WsDown：已置 autoFreeze=true；当前模式 ${mode.displayName} 不是 DESK，按表不执行冻结")
            _state.update { it.copy(message = "与电脑断开超过 8 秒，已置自动冻结标记（当前不是桌搭模式，未执行冻结）") }
            return
        }

        // 任务 90JL：断链也要把时钟页收掉 —— 落点是 PANEL，时钟页不能留在屏幕上。
        actions.hideClock()
        Log.i(TAG, "WsDown：已收掉内部时钟页（落点是主面板，时钟页不该继续显示）")

        val settings = settingsProvider()
        val outcome = arbiter.apply(deskPackages(settings, emptyList()))
        val steps = stepsOf(outcome, ModeStepKind.SUSPEND)
        _state.update { it.copy(steps = steps, message = outcome.message) }
        logFailures("断链自动冻结", steps)
        setUiMode(UiMode.PANEL, "8 秒没有收到电脑消息（WsDown）→ 自动冻结 ${steps.size} 个应用 → 回主面板")
    }

    /**
     * 表第 8 行 —— `WsUp`
     *
     * 表里这一行的「动作」写的是 `autoFreeze=false`，但 `PLAN.md` §6.4 的约束与
     * `任务书.md` §7.1 都明确：**`autoFreeze` 的清除必须由 `power.on` 触发**，
     * 不能因为「WS 连上了」就清除（电脑可能还关着，只是 Agent 重启或网络抖动）。
     * 两者冲突时按后者实现 —— 本次任务书【已知现场】也是这么要求的。
     *
     * 所以这里只记日志：真正的解冻发生在紧随其后的 `power.on`
     * （连接建立时 `WsClient` 会自动发 `requestStatus`，电脑端回一帧 `power`）。
     */
    private suspend fun handleWsUp() {
        Log.i(
            TAG,
            "WsUp：WS 链路已恢复；按「autoFreeze 只能由 power.on 清除」的约定这里不解冻" +
                "（autoFreeze=${arbiter.autoFreeze.value}，manualFreeze=${arbiter.manualFreeze.value}，" +
                "模式=${_state.value.uiMode.displayName}）"
        )
        _state.update { it.copy(message = "与电脑的连接已恢复，等电脑回 power.on 后再自动解冻") }
    }

    // ------------------------------------------------------------------
    // 第 9 行：WakeClicked
    // ------------------------------------------------------------------

    /**
     * 表第 9 行 —— `WakeClicked`
     *
     * - 前置：已配置 PC 地址 + WOL MAC；
     * - 动作：开机动画（任务 13）→ `WolSender.wake()` → `PortProbe`；
     * - 结果：动画（`UiMode` 不变；成功 / 失败由 [bridgeWakeState] 转成
     *   [ModeEvent.WakeSuccess] / [ModeEvent.WakeFailed] 再回来）。
     */
    private suspend fun handleWakeClicked() {
        val settings = settingsProvider()
        if (settings.pcHost.isBlank()) {
            failWith("点「开机」失败：配置里还没有 PC 地址", "WakeClicked 前置不成立：pcHost 为空")
            return
        }
        if (settings.wolMac.isBlank()) {
            failWith("点「开机」失败：配置里还没有 WOL MAC", "WakeClicked 前置不成立：wolMac 为空")
            return
        }

        startWake(settings)
        Log.i(TAG, "WakeClicked：已交给 WakeController 发包并轮询（动画留给任务 13）；本次不改 UiMode")
        _state.update { it.copy(message = "正在给电脑发唤醒包，等待就绪端口…") }
    }

    // ------------------------------------------------------------------
    // 第 10、11 行：WakeSuccess / WakeFailed
    // ------------------------------------------------------------------

    /**
     * 表第 10 行 —— `WakeSuccess`
     *
     * - 前置：开机动画在（任务 13 之前没有动画，这一条恒成立）；
     * - 动作：`finish()`（动画）→ 按 `enterDeskAfterManualWake` 决定进哪个模式；
     * - 结果：[UiMode.DESK]（开关为 true）或 [UiMode.DESKTOP]（开关为 false）。
     */
    private suspend fun handleWakeSuccess(extras: List<String>) {
        val settings = settingsProvider()
        if (settings.enterDeskAfterManualWake) {
            enterDesk(extras, "手动唤醒成功 → 进桌搭模式（enterDeskAfterManualWake=true）")
        } else {
            Log.i(TAG, "WakeSuccess：enterDeskAfterManualWake=false → 只切桌面模式，不启动桌搭应用")
            enterDesktop(extras, "手动唤醒成功 → 进桌面模式（enterDeskAfterManualWake=false）")
        }
    }

    /**
     * 表第 11 行 —— `WakeFailed`
     *
     * - 动作：动画失败态（重试 / 取消，任务 13）；本任务只把原因写进状态与日志；
     * - 结果：**不变**。
     */
    private suspend fun handleWakeFailed() {
        val reason = (wakeState.value as? WakeState.Failed)?.reason
            ?: "唤醒超时（60 秒内就绪端口一直没通）"
        Log.e(TAG, "WakeFailed：$reason；动画失败态留给任务 13，本次不改 UiMode")
        DebugBus.emit { DebugEvent.Error(TAG, "唤醒失败：$reason") }
        _state.update { it.copy(message = "唤醒失败：$reason") }
    }

    // ------------------------------------------------------------------
    // 第 12、13 行：ToggleManualFreeze / EnterDesk / EnterDesktop
    // ------------------------------------------------------------------

    /**
     * 表第 12 行 —— `ToggleManualFreeze`
     *
     * - 动作：`manualFreeze` 取反；
     * - 结果：取反后为 true → [UiMode.DESKTOP]；为 false → [UiMode.DESK]。
     *
     * 判断「现在冻不冻」看的是策略目标（`shouldFreeze`），不是模式名：
     * 模式可能停在 PANEL，而策略已经被别的路径改过。
     */
    private suspend fun handleToggleManualFreeze(extras: List<String>) {
        if (arbiter.shouldFreeze.value) {
            enterDesk(extras, "手动切换冻结开关 → 解除冻结，回桌搭模式")
        } else {
            enterDesktop(extras, "手动切换冻结开关 → 冻结，进桌面模式")
        }
    }

    /**
     * 表第 13 行 —— `EnterDesk`
     *
     * - 动作：`unsuspend` 全部 → 切 DESK → `delay 1s` → **先启动前台 → 后台 → 再置顶前台**；
     * - 结果：[UiMode.DESK]。
     *
     * 2026-11-19 按使用者反馈改了两处：
     * 1. **先切模式、再启动应用**：启动第三方应用可能耗时（am start 超时 + monkey 回退），
     *    原顺序会把模式一直停在 PANEL，小条因此不显示；
     * 2. **先前台、后后台**：后台的 `am start` 一旦超时/卡住，前台就永远轮不到，
     *    表现成「只启动了后台、没启动前台」；先前台能保证主画面一定出现。
     *
     * **已在运行的后台应用仍然只解冻、不 `am start`**（台账第 50 条），避免 Live2D
     * 弹出软件界面而不是保留桌面悬浮形态；这一条没有改。
     *
     * **2026-11-27（任务 90JL）桌搭前台换人**：这里不再 `packages.launch(foregroundApp)`
     * 去拉起第三方翻页时钟 `cn.youxiao.flitik`，改成 `actions.showClock()` 拉起**本应用自己的**
     * `ui/ClockActivity`（横屏全屏常亮：时间 + 日期 + 连接状态）。收益是每次进桌搭少一次
     * 「跳到别人 App」的切换，也不再依赖那个第三方应用是否还装着。
     *
     * `deskSetup.foregroundApp` 字段**原样保留**（不删、不升 schema）：它仍然是用户偏好记录、
     * 仍然参与解冻名单，只是**不再用于启动**。日志里会明确写「已改由内部时钟页承担」。
     * Live2D（后台应用）照旧启动 —— 「完全不启动第三方应用」做不到，本卡只消掉翻页时钟那一次。
     *
     * 2026-11-23（任务 90JD + 真机反馈）：遮罩**从用户点「桌搭模式」那一刻就已经铺好**
     * （dispatch 时发信号、首帧回执后才允许进到这里），所以解冻 / 1 秒等待 / 启动的全过程
     * 屏幕上都是遮罩，看不到「回到桌面」「切进时钟」的裸切换。
     * 解冻 / 等待 / 启动的**顺序一个字都没动**（仍是 90C 定的：先解冻 → delay 1s → 先前台后后台）。
     */
    private suspend fun enterDesk(extras: List<String>, reason: String) {
        val settings = settingsProvider()
        val setup = settings.deskSetup
        val foreground = setup.foregroundApp?.trim()?.takeIf { it.isNotEmpty() }
        val backgrounds = setup.backgroundApps
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != foreground }
            .distinct()
        val extra = extras.map { it.trim() }.filter { it.isNotEmpty() }

        // 步骤 1：先清手动冻结标记，再无条件解冻（桌搭模式的语义是「我要用这些应用」）
        arbiter.setManual(false)
        val all = (listOfNotNull(foreground) + backgrounds + extra).distinct()
        val outcome = arbiter.ensureUnsuspended(all)
        val steps = mutableListOf<ModeStep>()
        outcome.results.forEach { result ->
            steps += ModeStep(
                pkg = result.pkg,
                kind = ModeStepKind.UNFREEZE,
                success = result.success,
                detail = result.reason
            )
        }
        logFailures("桌搭模式解冻", steps)
        _state.update {
            it.copy(
                steps = steps.toList(),
                message = "已解冻 ${outcome.results.size} 个应用，等待 " +
                    "${Protocol.FREEZE_CMD_DELAY.inWholeMilliseconds}ms 后启动桌搭"
            )
        }

        // 2026-11-19 按使用者反馈改：**先切模式，再启动应用**。
        // 原因：启动第三方应用可能耗时（am start 超时 + monkey 回退），原先模式要等全部启动完才切，
        // 小条会一直按 PANEL 隐藏，看起来像「桌搭模式下小条不显示」。模式先到 DESK，小条立刻出现，
        // 应用随后起来不影响状态机语义（解冻已经完成，DESK 本来就是本次事件的结果）。
        setUiMode(UiMode.DESK, reason)

        // 步骤 2：等 1 秒（FREEZE_CMD_DELAY，全工程唯一来源）
        delay(Protocol.FREEZE_CMD_DELAY)

        // 步骤 3：一次 ps 查后台是否还在运行（绝不逐包起 su）
        val running = if (backgrounds.isEmpty()) emptyMap() else packages.queryRunning(backgrounds)
        val alreadyRunning = backgrounds.filter { running[it] == true }
        val needLaunch = backgrounds.filter { running[it] != true }
        alreadyRunning.forEach { pkg ->
            steps += ModeStep(
                pkg = pkg,
                kind = ModeStepKind.SKIP_LAUNCH,
                success = true,
                detail = "解冻后进程仍在运行，未重复启动界面"
            )
        }

        // 步骤 4：先起**内部时钟页**，再启动没在运行的后台，最后再把时钟页拉回最上层。
        // 2026-11-19 的顺序原因仍然成立（后台的 am start 一旦超时/卡住，前台就永远轮不到），
        // 只是 2026-11-27（任务 90JL）把「前台」从第三方翻页时钟换成了自己的 ClockActivity：
        // 这里**不再调用 packages.launch(foreground)**，前台包名只作为用户偏好记录保留。
        var launchFailures = 0
        if (!actions.showClock()) {
            launchFailures += 1
            Log.e(TAG, "enterDesk：内部时钟页没有起来（后台照常启动，屏幕上可能停在桌面）")
            DebugBus.emit { DebugEvent.Error(TAG, "enterDesk：内部时钟页启动失败") }
        } else {
            Log.i(
                TAG,
                "enterDesk：已拉起内部时钟页承担桌搭前台（已改由内部时钟页承担；" +
                    "deskSetup.foregroundApp=$foreground 仍保留在配置里但不再用于启动，" +
                    "本次没有 am start 任何第三方翻页时钟）"
            )
        }
        needLaunch.forEach { pkg ->
            val launched = packages.launch(pkg)
            if (!launched.success) launchFailures += 1
            steps += launchToStep(launched)
        }

        // 再置顶一次：后台应用（尤其 Live2D 的 FloatingViewerActivity）启动后可能抢走焦点，
        // 只按「先前台、后后台」会变成「后台盖住前台」。这里再拉起一次时钟页 ——
        // ClockActivity 是 singleTop + CLEAR_TOP，所以只是把它拉到最上层，不会开出第二个。
        if (!actions.showClock()) {
            Log.w(TAG, "enterDesk：内部时钟页再次置顶失败（后台应用可能盖住了它）")
        } else if (foreground != null) {
            steps += ModeStep(
                pkg = foreground,
                kind = ModeStepKind.SKIP_LAUNCH,
                success = true,
                detail = "已改由内部时钟页承担前台，本次不再启动该应用"
            )
        }

        val message = when {
            all.isEmpty() -> "配置里没有桌搭应用，只切到了桌搭模式"
            launchFailures > 0 -> "桌搭模式完成，但有 $launchFailures 个应用启动失败（见逐包结果）"
            foreground == null ->
                "桌搭模式完成：后台已在运行 ${alreadyRunning.size} 个、新启动 ${needLaunch.size} 个；前台是内部时钟页（配置里没有前台应用偏好）"

            else -> "桌搭模式完成：后台已在运行 ${alreadyRunning.size} 个、新启动 ${needLaunch.size} 个；前台是内部时钟页"
        }
        _state.update { it.copy(steps = steps.toList(), message = message) }
    }

    /**
     * 表第 13 行（桌面）—— `EnterDesktop`
     *
     * - 动作：`manualFreeze=true` → `suspend` 全部；
     * - 结果：[UiMode.DESKTOP]。
     */
    private suspend fun enterDesktop(extras: List<String>, reason: String) {
        // 第 0 步（任务 90JL）：先把内部时钟页收掉。
        // 为什么放在最前面：时钟页是我们自己的 Activity，不先 finish 的话它会一直占着
        // 「最近任务 + 前台」两个位置，冻结桌搭应用时也不会消失（它不在桌搭应用清单里）。
        // 顺序上也不许挪到冻结之后：冻结要跑 su（0.5–2 秒），这期间时钟页还亮着，
        // 用户看到的就是「点了桌面模式，钟还在走」。
        actions.hideClock()
        Log.i(TAG, "桌面模式：已收掉内部时钟页（避免它留在后台被再次拉起）")

        // 第一步：先回系统桌面，再在后台冻结。
        // 顺序反了（先冻结、后 Home）真机上会出现「旧应用还留在屏幕上、冻结命令跑了一两秒才回桌面」，
        // 看起来像点了没反应（2026-11-14 用户反馈）。HOME 只是一条 input 命令，几十毫秒就能生效。
        if (actions.goHome()) {
            Log.i(TAG, "桌面模式：已先回到系统桌面，随后在后台冻结")
        } else {
            // 不是致命错误：Home 失败也照常冻结，用户自己按 Home 也一样
            Log.w(TAG, "桌面模式：回到桌面失败（input keyevent 3 没有成功），继续执行冻结")
            DebugBus.emit { DebugEvent.Error(TAG, "桌面模式：回到桌面失败（input keyevent 3）") }
        }

        val settings = settingsProvider()
        arbiter.setManual(true)
        val outcome = arbiter.apply(deskPackages(settings, extras))
        val steps = stepsOf(outcome, ModeStepKind.SUSPEND)
        _state.update { it.copy(steps = steps, message = outcome.message) }
        logFailures("桌面模式冻结", steps)
        setUiMode(UiMode.DESKTOP, reason)
    }

    /**
     * 悬浮面板「回到主面板」——冻结桌搭应用，并把模式记为 [UiMode.PANEL]。
     *
     * 不按 Home：调用方（[com.mmmikuuu.desklink.overlay.FloatingPanelView]）紧接着自己拉起 MainActivity。
     * 冻结失败也照样切回 PANEL：控制台必须能打开，失败原因会显示在结果区 / 日志页。
     */
    private suspend fun enterConsole(extras: List<String>) {
        // 任务 90JL：回主面板同样先收掉时钟页（它此刻可能还画在屏幕上）。
        // 放在冻结之前，理由与 enterDesktop 相同：冻结要跑 su，时钟页不能在这期间还亮着。
        actions.hideClock()
        Log.i(TAG, "回到主面板：已收掉内部时钟页（避免它留在后台被再次拉起）")

        val settings = settingsProvider()
        arbiter.setManual(true)
        val outcome = arbiter.apply(deskPackages(settings, extras))
        val steps = stepsOf(outcome, ModeStepKind.SUSPEND)
        _state.update { it.copy(steps = steps, message = outcome.message) }
        logFailures("回到控制台前冻结", steps)
        setUiMode(UiMode.PANEL, "从悬浮面板回到主面板 → 冻结桌搭应用，回到控制台")
    }

    /**
     * 表第 13 行（转屏）—— `OrientationChanged`
     *
     * - 动作：只触发几何重算与面板收起（悬浮窗是任务 09 / 10，本任务只记日志）；
     * - 结果：**不改** `UiMode`（`任务书.md` §7.3）。
     */
    private suspend fun handleOrientationChanged() {
        Log.i(TAG, "OrientationChanged：几何重算与面板收起留给任务 09 / 10，本次不改 UiMode")
    }

    // ------------------------------------------------------------------
    // 状态写入（全工程唯一改 UiMode 的地方）
    // ------------------------------------------------------------------

    /**
     * 改模式、写日志、写 `DebugEvent.StateChange(from,to,reason)`。
     *
     * **调用点只允许出现在本类里**（任务 08 硬性要求 1，验收时用 grep 校对）。
     */
    private fun setUiMode(to: UiMode, reason: String) {
        val from = _state.value.uiMode
        if (from == to) {
            _state.update { it.copy(reason = reason, updatedAt = clock()) }
            Log.i(TAG, "模式保持 ${from.displayName}：$reason")
            return
        }
        _state.update { it.copy(uiMode = to, reason = reason, updatedAt = clock()) }
        Log.i(TAG, "模式变化 ${from.displayName} → ${to.displayName}：$reason")
        DebugBus.emit { DebugEvent.StateChange(from.displayName, to.displayName, reason) }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 桌搭应用清单 = 前台 + 后台 + 验收追加包（去重、去空、保序）。 */
    private fun deskPackages(settings: AppSettings, extras: List<String>): List<String> {
        val setup = settings.deskSetup
        return (listOfNotNull(setup.foregroundApp) + setup.backgroundApps + extras)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    /** 把 `PackageResult` 列表翻成界面用的步骤列表。 */
    private fun stepsOf(outcome: FreezeOutcome, kind: ModeStepKind): List<ModeStep> =
        outcome.results.map { result: PackageResult ->
            ModeStep(pkg = result.pkg, kind = kind, success = result.success, detail = result.reason)
        }

    /** 启动结果 → 步骤结果（失败原因必填，绝不留空）。 */
    private fun launchToStep(result: LaunchResult): ModeStep = ModeStep(
        pkg = result.pkg,
        kind = ModeStepKind.LAUNCH,
        success = result.success,
        detail = result.reason ?: result.component,
        method = result.method
    )

    /** 失败逐包写日志 + Debug 事件；全部成功时只写一行汇总。 */
    private fun logFailures(action: String, steps: List<ModeStep>) {
        val failures = steps.filter { !it.success }
        if (failures.isEmpty()) {
            Log.i(TAG, "$action：${steps.size} 个全部成功")
            return
        }
        failures.forEach { step ->
            val detail = step.detail ?: "没有给出原因"
            Log.e(TAG, "$action ${step.pkg} 失败：$detail")
            DebugBus.emit { DebugEvent.Error(TAG, "$action ${step.pkg} 失败：$detail") }
        }
        Log.e(TAG, "$action：${steps.size} 个里有 ${failures.size} 个失败（其余不受影响）")
    }

    /** 统一失败出口：日志 + Debug 事件 + 一句给界面的中文说明（模式不变）。 */
    private fun failWith(message: String, logMessage: String) {
        Log.e(TAG, logMessage)
        DebugBus.emit { DebugEvent.Error(TAG, logMessage) }
        _state.update { it.copy(message = message) }
    }

    /** 亮屏命令失败要留痕（这条不改变模式，只影响用户看到的画面）。 */
    private suspend fun wakeScreenOrLog(source: String) {
        if (!actions.wakeScreen()) {
            Log.e(TAG, "$source：亮屏命令（keyevent 224）没有执行成功，屏幕可能还是灭的")
        }
    }

    /**
     * 把开机链路的状态翻译成状态机事件（[start] 里挂上的桥）。
     *
     * 只有终态才翻译：`Ready` → 成功，`Timeout` / `Failed` → 失败；
     * `Idle / Sending / Waiting / Cancelled` 是过程态或用户主动取消，不产生事件。
     */
    private suspend fun bridgeWakeState() {
        // StateFlow 自身就会去重（值没变不会重新发射），这里不需要再 distinctUntilChanged
        wakeState.collect { wake ->
            when (wake) {
                is WakeState.Ready -> {
                    Log.i(TAG, "开机链路成功（skipped=${wake.skipped}）→ WakeSuccess")
                    dispatch(ModeEvent.WakeSuccess)
                }

                WakeState.Timeout, is WakeState.Failed -> {
                    Log.w(TAG, "开机链路失败（$wake）→ WakeFailed")
                    dispatch(ModeEvent.WakeFailed)
                }

                WakeState.Cancelled -> Log.i(TAG, "用户取消了开机等待，不产生状态机事件")

                WakeState.Idle, WakeState.Sending, is WakeState.Waiting -> Unit
            }
        }
    }

    /** 「电脑离线」判定：离线、或需要用户处理的错误（token 错 / 连不上主机 / 配置不全）。 */
    private fun isPcOffline(state: PcState): Boolean = when (state) {
        PcState.Offline -> true
        is PcState.Error -> true
        PcState.Online, PcState.Connecting -> false
    }

    /** 电脑四态的中文描述（只用于日志与原因串）。 */
    private fun describePcState(state: PcState): String = when (state) {
        PcState.Online -> "在线"
        PcState.Offline -> "离线"
        PcState.Connecting -> "连接中"
        is PcState.Error -> "错误（${state.reason}）"
    }

    /** 队列里的一条事件；[transition] 非 null 表示处理前必须先等遮罩确认。 */
    private data class QueuedEvent(
        val event: ModeEvent,
        val extras: List<String>,
        val transition: ModeTransition? = null
    )

    /** 一次进行中的转场：票据 + 等 CoreService 回执的 Deferred。 */
    private class ActiveTransition(
        val token: ModeTransition,
        val ready: CompletableDeferred<Boolean>
    )

    companion object {
        /** 关机时拉起主面板后、熄屏前留给 Activity 起来的时间（毫秒）。 */
        private const val SHUTDOWN_PANEL_SETTLE_MS: Long = 800L

        /** 关机时第 1 次拉面板失败后、重试前停一下（毫秒）；给系统一点时间放开后台启动限制。 */
        private const val POWER_OFF_PANEL_RETRY_DELAY_MS: Long = 400L

        /** 关机时等「状态机落到 PANEL」的上限（毫秒）；超时也熄屏，但把当时的模式写进日志。 */
        private const val POWER_OFF_WAIT_PANEL_MS: Long = 6_000L

        /** 等 PANEL 的轮询间隔（毫秒）。 */
        private const val POWER_OFF_PANEL_POLL_MS: Long = 100L

        /** 日志 tag：`adb logcat -s ModeController`。 */
        const val TAG: String = "ModeController"

        /** [ModeState.lastEvent] 里表示「应急解冻」的值（它不是 13 行表里的事件）。 */
        const val EVENT_EMERGENCY: String = "EmergencyUnsuspend"

        /** `power.on` 的来源标注。 */
        private const val SOURCE_POWER_ON = "PowerOn"

        /** 进程内单例（`start()` 幂等；重复调用不会起第二套队列）。 */
        @Volatile
        private var instance: ModeController? = null

        /**
         * 取全进程共用的状态机。
         *
         * 依赖全部在这里装配，任何一处都不许再 `new` 第二个 `ModeController` ——
         * 有两个状态机就等于有两个真相，那正是这个任务要消灭的东西。
         *
         * 配置读取只读 `SettingsStore.settings` 这个内存 `StateFlow`：进程刚启动时读一次盘，
         * 之后事件处理不再碰磁盘。
         *
         * 装配点（`build`）是全文件唯一引用 `service` 层的地方：状态机本身不认识 Android 界面，
         * 只认 [ModeDeviceActions] 接口；界面动作的实现和装配放在这里，`ui` 层就只剩 `get()` 一句。
         */
        fun get(context: Context): ModeController {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: build(context.applicationContext).also {
                    instance = it
                    Log.i(TAG, "ModeController 单例已创建")
                }
            }
        }

        /** 装配生产环境依赖。 */
        private fun build(appContext: Context): ModeController {
            val settingsStore = SettingsStore.get(appContext)
            val loaded = AtomicBoolean(false)
            return ModeController(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                arbiter = FreezeArbiter.get(appContext),
                packages = PackageRepo(appContext),
                settingsProvider = {
                    // 首次读一次盘；之后直接读内存里的 StateFlow（不碰磁盘，主线程也安全）
                    if (loaded.compareAndSet(false, true)) {
                        settingsStore.load()
                    }
                    settingsStore.settings.value
                },
                actions = AndroidModeActions(appContext),
                pcStateProvider = { PcStateProvider.state.value },
                wakeState = WakeController.instance.state,
                startWake = { settings -> WakeController.instance.wake(settings) },
                // 每次调用现解析「当前默认桌面」，换桌面后不用改任何配置
                protectedDefaults = { currentProtectedPackages(appContext) }
            )
        }
    }
}
