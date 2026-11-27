package com.mmmikuuu.desklink.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.Display
import com.mmmikuuu.desklink.core.RootShell
import com.mmmikuuu.desklink.ui.GravityRotation
import com.mmmikuuu.desklink.ui.GravityRotationRules
import com.mmmikuuu.desklink.ui.GravityRotationTracker
import com.mmmikuuu.desklink.ui.MainActivity
import com.mmmikuuu.desklink.ui.ModeTransitionEnd
import com.mmmikuuu.desklink.ui.ModeTransitionEndLatch
import com.mmmikuuu.desklink.ui.ModeTransitionOverlay
import com.mmmikuuu.desklink.ui.ModeTransitionTiming
import com.mmmikuuu.desklink.ui.ModeTransitionVerdict
import com.mmmikuuu.desklink.ui.ModeTransitionWaitLogic
import com.mmmikuuu.desklink.ui.RotationStabilitySampler
import com.mmmikuuu.desklink.ui.TransitionOverlay
import com.mmmikuuu.desklink.ui.TransitionRules
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.mode.ModeTransition
import com.mmmikuuu.desklink.mode.ModeTransitionAbort
import com.mmmikuuu.desklink.mode.ModeTransitionTarget
import com.mmmikuuu.desklink.mode.ModeTransitionWait
import com.mmmikuuu.desklink.mode.UiMode
import com.mmmikuuu.desklink.net.ConnectionConfig
import com.mmmikuuu.desklink.net.PcSignal
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.overlay.FloatingPanelOverlay
import com.mmmikuuu.desklink.overlay.SidebarOverlay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 全应用**唯一**的常驻前台服务（`MANIFEST` 里 `foregroundServiceType="dataSync"`）。
 *
 * 它的职责很窄：
 * 1. 把通知栏那条「DeskLink 正在运行」撑起来，让系统别在后台把进程回收掉；
 * 2. 从 [SettingsStore] 读 host / port / token，交给 [PcStateProvider] 去连；
 * 3. 配置一改（用户在配置区点保存）就自动按新配置重连，不需要手动重启 App。
 *
 * 两条硬要求：
 * - `POST_NOTIFICATIONS` 被拒时**服务照常启动**，通知静默降级，不许因此崩或退出；
 * - 任何异常都不许从 [onStartCommand] / [onCreate] 抛出去（那会直接崩 App）。
 *
 * 之所以用 `START_STICKY`：万一被系统杀掉，系统会尝试重建服务并回调 [onStartCommand]，
 * 连接就能自己恢复。真正的「杀不死」是任务 15 的事，本任务只保证被杀后能自愈。
 */
class CoreService : Service() {

    /** 服务自己的协程作用域；`onDestroy` 时整体取消。 */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 当前正在显示的模式切换遮罩会话（任务 90I）。
     *
     * 收到转场信号时在主线程建；轮询/超时看门狗在 IO 里跑。
     * 服务销毁、新的转场顶替、或遮罩移除后置空。
     */
    @Volatile
    private var transitionSession: TransitionSession? = null

    /**
     * 重力方向监听（任务 90JD1）。
     *
     * 转场期间「遮罩摆成横的还是竖的」只认它，**不认**前台应用的方向：
     * 进桌面时 launcher 竖屏、进桌搭时时钟横屏，跟着应用走就会在转场里转屏，
     * 用户看到的就是「遮罩断开 + 遮罩变成竖屏」。
     *
     * 服务启动时在主线程挂上（`SENSOR_DELAY_NORMAL`，约 5Hz），销毁时摘掉。
     */
    @Volatile
    private var gravityTracker: GravityRotationTracker? = null

    private lateinit var settingsStore: SettingsStore

    /** 防止 `START_STICKY` 重复回调时起两套订阅。 */
    private var started = false

    /**
     * 初始化代际（任务 15）。
     *
     * 服务可能被系统回收后重新拉起，甚至在同一个进程里被 stop 再 start。
     * 每初始化一次 +1，日志里带上"第几代"，排查"到底重建过几次、有没有重复订阅"时一眼能看出来。
     */
    private var initGeneration: Int = 0

    /** 本代初始化完成时的时间（开机毫秒），只给保活心跳日志算"已运行多久"用。 */
    private var startedAtElapsed: Long = 0L

    override fun onCreate() {
        super.onCreate()
        // 任务 15：没有 Context 的模块（RootShell / WsClient）也要能弹一次性提示，
        // 它们的 Context 从这里拿；重复初始化只是覆盖同一个 applicationContext，安全。
        ToastGuard.init(this)
        // 先建渠道再 startForeground，顺序反了在 Android 8 上会没有通知
        createNotificationChannel()
        settingsStore = SettingsStore.get(this)
        // 任务 26：把「上次在线时间」的写入钩子挂到状态源上。
        // 状态源只在「跃迁到在线」那一下调它；钩子内部是 SettingsStore.recordLastOnlineAt
        // （1 分钟防抖 + 写盘在 IO + 失败只记日志），所以挂在这里不会影响连接与四态。
        PcStateProvider.setLastOnlineRecorder { at -> settingsStore.recordLastOnlineAt(at) }
        // 必须在 5 秒内进入前台，否则系统直接 ANR + 杀服务
        startForegroundCompat()
        // 任务 90JC：常驻「面板入口」通知。它与上面那条保活通知是**两个 id**（1001 / 1004），
        // 两条同时存在、各自取消；服务被系统回收后重建时 onCreate 会再走一遍，通知自己回来。
        PanelNotification.show(this)
        // 通知权限（Android 13+）：首次启动且没授权时问一次。
        // 必须放到 IO 协程里：读 SharedPreferences 是磁盘 IO，主线程不许碰。
        // 拒绝只写日志，服务照常跑、热区照常能开面板（见 PanelNotification.requestPermissionIfNeeded）。
        serviceScope.launch { PanelNotification.requestPermissionIfNeeded(this@CoreService) }
        // 亮灭屏接收器**运行时注册**（任务 08 硬性要求 3：不许写进 Manifest）
        ScreenReceiver.register(this)
        attachSidebar()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // START_STICKY 重建时 intent 为 null，这里每次都要确保仍在前台
        startForegroundCompat()
        // 任务 90JC：重复回调 / 系统重建时把常驻面板入口通知补回来（同 id 幂等，不会多出一条）
        PanelNotification.show(this)

        // 任务 15：被系统回收后重新拉起时，intent 一定是 null。
        // 这条路径要把 WS 连接、状态机接线、配置订阅重新接好，否则会出现
        // "服务在、通知在，但永远收不到 power 帧"这种最难查的半死状态。
        val rebuiltBySystem = intent == null
        if (!started) {
            initializeCore(if (rebuiltBySystem) "系统回收后重建（intent=null）" else "首次启动")
        } else {
            // 重复回调（部分 ROM 会连着发两次 START_STICKY）：只补前台通知，绝不重复订阅，
            // 否则会出现两套 wirePcSignals 抢同一个事件队列。
            Log.i(TAG, "重复 onStartCommand（系统重建=" + rebuiltBySystem + "）：已初始化过，不重复订阅")
            markAlive("重复 onStartCommand")
        }

        // 任务 90JC：点通知栏那条常驻通知 → 打开悬浮面板。
        // 必须放在初始化之后：面板内容会读状态机与配置，先让核心链路接上。
        // onStartCommand 保证在主线程执行，而 OverlayHost 加窗口也只能在主线程。
        if (PanelNotification.isOpenPanelAction(intent)) {
            openPanelFromNotification()
        }
        return START_STICKY
    }

    /**
     * 核心链路的唯一初始化入口（任务 15 新增）。
     *
     * 做四件事，顺序不能反：
     * 1. **先断开**上一轮可能残留的连接：同进程内服务被重建时 `PcStateProvider` 单例还活着，
     *    而它的 `WsClient` 已经跟着旧作用域一起取消了。不断开的话 `connect()` 会命中
     *    "配置没变 + wsClient 非空" 的短路，连着一个死连接，永远不再重连。
     * 2. 启动状态机（幂等：Application 已经启动过，这里只是兜底，重复调用只会留一条日志）；
     * 3. 重新挂上"电脑信号 → 事件"和"配置变更 → 连接"两路订阅；
     * 4. 起一条保活心跳日志（10 分钟一条），给"灭屏 30 分钟后还在不在"留证据。
     *
     * 注意：本方法可以被调用多次（每次服务重建一次），内部靠 [started] 与代际号保证只生效一次。
     */
    private fun initializeCore(reason: String) {
        started = true
        initGeneration += 1
        startedAtElapsed = SystemClock.elapsedRealtime()
        val generation = initGeneration
        Log.i(TAG, "初始化核心链路（原因=" + reason + "，第 " + generation + " 代）")
        RingLog.info(TAG, "前台服务第 " + generation + " 代初始化：原因=" + reason)

        // ⓪ 重力方向监听（任务 90JD1）：必须在主线程注册；这里是 onStartCommand 的调用栈，已在主线程。
        //    只存一个整数角度，不做任何计算，转场时才读一次快照。
        try {
            gravityTracker?.stop()
            gravityTracker = GravityRotationTracker(this).also { it.start() }
        } catch (e: Exception) {
            // 传感器不可用只是「转场不锁方向」，绝不能让服务起不来
            Log.e(TAG, "初始化重力方向监听失败（转场将不锁方向，遮罩仍会显示）", e)
        }

        // ① 先断旧连接（见方法注释第 1 条）
        try {
            PcStateProvider.disconnect()
        } catch (e: Exception) {
            Log.e(TAG, "断开上一轮连接失败（继续初始化）", e)
        }

        // ② 状态机的启动是幂等的；失败也不能拖住连接
        try {
            ModeController.get(this).start()
        } catch (e: Exception) {
            Log.e(TAG, "启动状态机失败（连接与界面仍可用）", e)
        }

        // ③ 状态机接线：电脑的 power 帧与链路通断 → ModeEvent
        serviceScope.launch {
            try {
                wirePcSignals()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 订阅断了可以下次重建再接，但绝不能让异常冒到线程默认处理器（那会直接崩 App）
                Log.e(TAG, "电脑信号接线异常退出（下次服务重建时会重新接上）", e)
            }
        }

        // ③.5 模式切换转场：状态机只发「转场开始/结束」信号，窗口与轮询全部在这里接线（任务 90I）。
        // 必须用 Main.immediate：dispatch 是在主线程点击里调用的，同步订阅才能让遮罩在
        // 调用方 finish / startActivity **之前**就挂上窗口，否则系统那一下硬切会先露出来。
        serviceScope.launch(Dispatchers.Main.immediate) {
            try {
                wireModeTransitions()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "模式转场接线异常退出（模式切换仍可用，只是没有遮罩）", e)
            }
        }

        // ④ 先读一次盘（内部在 Dispatchers.IO），再订阅后续变更
        serviceScope.launch {
            try {
                settingsStore.load()
                settingsStore.settings.collect { settings ->
                    try {
                        applySettings(settings)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // 一份坏配置不该炸掉整个连接层：记日志，保持上一次的连接状态
                        Log.e(TAG, "应用配置失败，连接层保持上一次状态", e)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "配置订阅异常退出（服务仍在，等下次重建）", e)
            }
        }

        // ⑤ 上次若死在转场中途，动画缩放可能停在 0 —— 这里负责还原（拍板 A 的安全网）
        serviceScope.launch {
            try {
                restorePendingAnimationBackup()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "还原上次残留的动画缩放失败：${e.message}")
            }
        }

        // ⑥ 保活心跳
        startKeepAliveHeartbeat()
    }

    /**
     * 保活心跳日志（任务 15）：每 10 分钟一条，只写内存环形日志 + logcat。
     *
     * 为什么需要它：灭屏 30 分钟回来时，光看"进程还在"无法证明中间没被杀过。
     * 有了每 10 分钟一条的心跳，只要数一下心跳条数就知道服务有没有断过。
     *
     * 注意：**不是** AlarmManager 定时、不加 WakeLock、不唤醒屏幕 —— 只是一个协程 delay，
     * 进程被冻结时它也跟着停，冻结结束自动继续。这样既留了证据，又一点额外电都不费。
     */
    private fun startKeepAliveHeartbeat() {
        serviceScope.launch {
            while (isActive) {
                delay(KEEP_ALIVE_HEARTBEAT_MS)
                markAlive("保活心跳")
            }
        }
    }

    /** 写一条带"已运行多久 + 当前连接状态"的日志，心跳与重复 onStartCommand 共用。 */
    private fun markAlive(what: String) {
        val minutes = (SystemClock.elapsedRealtime() - startedAtElapsed) / 60_000L
        val text = what + "：前台服务存活 " + minutes + " 分钟（第 " + initGeneration +
            " 代），电脑状态=" + PcStateProvider.state.value
        Log.i(TAG, text)
        RingLog.info(TAG, text)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.i(TAG, "CoreService 销毁：断开连接并取消协程")
        RingLog.warn(TAG, "前台服务被销毁（第 " + initGeneration + " 代）；START_STICKY 会让系统尝试重建")
        started = false
        // 先断开（内部投递到 IO 作用域执行），再取消本服务的协程
        PcStateProvider.disconnect()
        // 悬浮窗必须显式移除：窗口是 WindowManager 持有的，不会跟着 Service 一起消失（任务 09 / 10）
        // 先收面板再收小条：面板的收起逻辑里会把小条放回来，顺序反了会留下一个没有主人的小条
        FloatingPanelOverlay.hide(this, "服务销毁")
        SidebarOverlay.hide(this)
        // 任务 90I / 90JD：转场遮罩也必须显式移除，否则服务销毁后全屏遮罩会一直挂在屏幕上。
        // 90JD 起遮罩没有固定上限，所以「服务停止」是兜底②的一条显式命中路径，日志要写清。
        transitionSession?.let { session ->
            if (session.latch.stop(ModeTransitionEnd.FALLBACK_SERVICE_STOPPED)) {
                val shown = SystemClock.elapsedRealtime() - session.shownAtElapsed
                Log.w(
                    TAG,
                    "兜底②命中：前台服务停止 → 立即收起转场遮罩" +
                        "（id=${session.transition.id}，已显示 ${shown}ms，目标=" +
                        "${session.targetPackage ?: "未解析"}）"
                )
            }
            session.poller?.cancel()
            session.watchdog?.cancel()
            transitionSession = null
        }
        ModeTransitionOverlay.hideNow(this, "服务销毁")
        // 任务 90JD1：重力方向监听也要摘掉（服务可能被重建多次，不摘会叠加监听器）
        try {
            gravityTracker?.stop()
            gravityTracker = null
        } catch (e: Exception) {
            Log.w(TAG, "销毁重力方向监听失败（不影响功能）：${e.message}")
        }
        ScreenReceiver.unregister(this)
        // 任务 90JC：服务不再运行 → 收起「面板入口」常驻通知。
        // 只取消 1004，**不许**碰前台服务的 1001（那一条由 stopForeground / 服务自身生命周期处理）。
        PanelNotification.hide(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    /**
     * 把 [PcStateProvider.signals] 翻译成状态机事件（任务 08 唯一的「接线」处）。
     *
     * 这里只做「信号 → 事件」的翻译，**不做任何判断**：
     * 该不该冻结、该不该进桌搭，全部由 `ModeController` 按 13 行表决定。
     */
    private suspend fun wirePcSignals() {
        Log.i(TAG, "开始监听电脑信号（power / 链路通断）→ ModeController")
        PcStateProvider.signals.collect { signal ->
            // 任务 15：单条信号处理失败（过渡页打不开、状态机内部异常）不许把整条接线打死，
            // 更不许冒到线程默认异常处理器 —— 协程里未捕获的异常会直接把 App 崩掉。
            try {
                val controller = ModeController.get(this)

                // 任务 13：收到 power.off 且「关机自动退桌搭」打开时，先显示关机过渡页，
                // 等动画放完再投递 PowerOff，保证用户真的看得到这 3 秒（顺序：动画 → 冻结 → 熄屏）。
                //
                // 注意：这里会挂起最多 shutdownDurationMs（默认 3000ms）。这是有意的 ——
                // 如果立刻投递 PowerOff，冻结约 1.6 秒后就会熄屏，用户根本看不到完整的过渡页。
                // 动画期间到达的 LinkDown 等信号会排在缓冲区里（容量 16），动画结束后按顺序处理。
                if (signal == PcSignal.PowerOff) {
                    playShutdownTransitionIfNeeded()
                }

                val event = when (signal) {
                    PcSignal.PowerOn -> ModeEvent.PowerOn
                    PcSignal.PowerOff -> ModeEvent.PowerOff
                    PcSignal.LinkUp -> ModeEvent.WsUp
                    PcSignal.LinkDown -> ModeEvent.WsDown
                }
                Log.i(TAG, "电脑信号 ${signal} → ${event.name}")
                controller.dispatch(event)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "处理电脑信号 $signal 失败，已跳过本条（接线继续等待下一条）", e)
            }
        }
    }

    /**
     * 关机过渡页（任务 13）。
     *
     * 只在「收到 `power.off`」这条路径上调用；电脑自行开机走 [PcSignal.PowerOn]，
     * 永远不会问到这里（任务 13 第 4 条）。
     *
     * 动画时长取设置里的 `TransitionConfig.shutdownDurationMs`（默认 3000ms，设置页允许 0–60000）。
     * 时长小于等于 0 等于不播放，不弹一个立刻消失的页面。
     */
    private suspend fun playShutdownTransitionIfNeeded() {
        val settings = settingsStore.settings.value
        val duration = TransitionRules.resolveShutdownDuration(settings.transition.shutdownDurationMs)
        if (!TransitionRules.shouldShowOnPowerOff(settings.autoExitDeskOnShutdown, duration)) {
            Log.i(
                TAG,
                "PowerOff：不显示关机过渡页（autoExitDeskOnShutdown=${settings.autoExitDeskOnShutdown}，" +
                    "时长=${duration}ms）"
            )
            return
        }

        val shown = try {
            TransitionOverlay.showForShutdown(this, settings.autoExitDeskOnShutdown, duration)
        } catch (e: Exception) {
            // 后台启动 Activity 可能被系统拦掉；拦掉就退回「立即冻结 + 熄屏」，不许把服务卡死
            Log.e(TAG, "显示关机过渡页失败，PowerOff 立即交给状态机", e)
            false
        }
        if (!shown) {
            Log.w(TAG, "关机过渡页没有启动成功，PowerOff 立即交给状态机")
            return
        }

        val waitMs = duration + TransitionRules.EXIT_FADE_MS + SHUTDOWN_TRANSITION_MARGIN_MS
        Log.i(TAG, "关机过渡页已显示，${waitMs}ms 后再投递 PowerOff（先动画、再冻结、最后熄屏）")
        delay(waitMs)
    }

    // ------------------------------------------------------------------
    // 模式切换转场（任务 90I）
    // ------------------------------------------------------------------

    /**
     * 订阅状态机的「转场开始 / 结束」信号，并在**主线程**同步处理。
     *
     * 为什么不用 `Dispatchers.IO` 收：`dispatch` 是在主线程的点击回调里调用的，
     * 主面板紧接着会 finishAndRemoveTask、悬浮面板紧接着会 startActivity。
     * 只有在这个订阅里同步 addView，遮罩才能赶在那些动作之前上屏。
     */
    private suspend fun wireModeTransitions(): Unit = coroutineScope {
        val controller = ModeController.get(this@CoreService)
        Log.i(TAG, "开始监听模式切换转场信号（全屏遮罩）")

        // 任务 90JD 兜底②：状态机发现「用户又触发了模式事件」时会发这条请求。
        // 单独起一个收集器，不挡主信号；收起动作仍然只在 [dismissModeTransition] 一处执行。
        launch(Dispatchers.Main.immediate) {
            try {
                controller.transitionAbort.collect { abort ->
                    if (abort != null) handleTransitionAbort(abort)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "转场兜底②接线异常退出（遮罩仍会等首帧或 20 秒兜底）", e)
            }
        }

        controller.transition.collect { transition ->
            try {
                if (transition == null) {
                    // 90JD 拍板②：段二除了「目标首帧」还要等这段动作全部做完（后台 Live2D +
                    // 前台置顶），否则时钟刚画完就收、后面 Live2D 启动那一下会露出来。
                    val session = transitionSession
                    if (session != null && session.actionFinished.compareAndSet(false, true)) {
                        session.actionFinishedElapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
                        Log.i(
                            TAG,
                            "转场动作已完成信号：id=${session.transition.id}，" +
                                "已显示 ${session.actionFinishedElapsed}ms；" +
                                "还要等目标确认（已确认=${session.targetSeen.get()}）才淡出"
                        )
                    } else if (session == null) {
                        Log.i(TAG, "转场结束信号：当前没有遮罩会话（动作已完成）")
                    }
                } else {
                    startModeTransition(transition)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "处理模式转场信号失败（本条跳过）", e)
            }
        }
    }

    /**
     * 兜底②之一：用户再次触发模式事件（任务 90JD）。
     *
     * 状态机仍然按 90I 的口径「忽略」那条事件（不连跳两下），但遮罩必须马上收：
     * 90JD 起遮罩没有固定上限，用户连点两下却看着一张不动的遮罩，就是死锁。
     */
    private fun handleTransitionAbort(abort: ModeTransitionAbort) {
        val session = transitionSession
        if (session == null) {
            Log.i(TAG, "兜底②请求：当前没有遮罩（事件=${abort.eventName}），无需收起")
            return
        }
        dismissModeTransition(
            session,
            ModeTransitionEnd.FALLBACK_USER_EVENT,
            "用户又触发了模式事件 ${abort.eventName}（转场 id=${abort.activeId}）",
            immediate = true
        )
    }

    /**
     * 收到「转场开始」：先挂全屏遮罩，再启动收尾条件（任务 90JD 修订版）。
     *
     * 2026-11-23 真机反馈后统一成一条策略：**遮罩从 dispatch 起就盖住，直到「动作完成」且
     * 「目标确认」（段一等前台、段二等首帧）才淡出；不设固定上限，只留三条死锁兜底**。
     * 旧版「段一 1250ms 轮询窗口」会冻结还没跑完就收，旧版「段二启动前才铺」会让屏幕先回到桌面 ——
     * 两个问题都是使用者真机看出来的，这里一并改掉。
     *
     * 本方法运行在主线程；addView 与首帧确认都在这里发起。
     */
    private fun startModeTransition(transition: ModeTransition) {
        Log.i(
            TAG,
            "收到转场开始信号：id=${transition.id}，事件=${transition.eventName}，" +
                "目标=${transition.target}，收的判据=${transition.wait}"
        )
        transitionSession?.let { previous ->
            // 兜底②的另一条：动作已经走完（转场门已释放），用户又点了一次模式按钮 →
            // 上一张遮罩先收，再由新信号铺下一张，绝不能两张叠着。
            if (previous.latch.stop(ModeTransitionEnd.FALLBACK_USER_EVENT)) {
                val shown = SystemClock.elapsedRealtime() - previous.shownAtElapsed
                Log.w(
                    TAG,
                    "兜底②命中：用户再次触发模式事件 → 旧遮罩立即收起" +
                        "（id=${previous.transition.id}，已显示 ${shown}ms，新事件=${transition.eventName}）"
                )
            }
            previous.poller?.cancel()
            previous.watchdog?.cancel()
            transitionSession = null
        }

        val reduceMotion = settingsStore.settings.value.appearance.reduceMotion
        val targetPackage = resolveTransitionTarget(transition.target)
        val controller = ModeController.get(this)

        // 2026-11-24（任务 90JD1）**方向跟重力**：转场开始这一帧取一次重力快照，
        // 整段转场都用这一个值（显示期间不再采样、不再变）。
        // 拿不到样本时宁可不锁方向，也**绝不**退回 `configuration.orientation` 或前台应用方向。
        val gravity = gravityTracker?.snapshot()
        // 没有重力样本时的兜底方向：**在这一帧**读当前的显示旋转。
        // 为什么必须现在读、不能等 su 守卫去读（2026-11-24 21:37 真机踩到）：
        // 主面板点下去后调用方会立刻 finish，屏幕随即按 launcher 的要求转成竖屏 ——
        // 等 0.9 秒后守卫里的 `dumpsys` 读到的是「已经翻成竖屏」的值，冻住的也就是竖屏，
        // 遮罩照样翻一次（就是「没变化」）。此刻（动作还没开始、面板还在）读到的才是
        // 「用户点下去那一瞬间看到的方向」。
        val freezeRotation = if (gravity == null) currentDisplayRotation() else null
        if (gravity == null) {
            Log.w(
                TAG,
                "转场方向：没有重力方向样本（手机平放 / 传感器给不出方向）→ 本次**冻结点下去那一瞬间的显示方向**" +
                    "（user_rotation=${freezeRotation ?: "读不到"}，" +
                    (freezeRotation?.let { GravityRotationRules.degreesOf(it).toString() + "°" } ?: "未知") +
                    "；不猜方向、也不跟随前台应用）"
            )
        } else {
            val age = SystemClock.elapsedRealtime() - gravity.sampledAtElapsed
            Log.i(
                TAG,
                "转场方向：${gravity.describe()}；样本年龄 ${age}ms（本次转场期间不再变化）"
            )
        }

        // 2026-11-24 拍板 A：转场期间临时关掉系统窗口动画（「关闭/打开应用」与转屏动画都在
        // WindowManager 的转场层，层级高于悬浮窗，不关就一定会从遮罩上掠过）。
        // **必须在放行动作之前关完** —— 否则动作一起，转屏动画就来不及挡了。
        val frameDrawn = AtomicBoolean(false)
        val animGuardDone = AtomicBoolean(false)
        val acked = AtomicBoolean(false)
        val session = TransitionSession(
            transition = transition,
            targetPackage = targetPackage,
            reduceMotion = reduceMotion,
            shownAtElapsed = SystemClock.elapsedRealtime()
        )
        session.gravity = gravity
        session.freezeRotation = freezeRotation
        fun ackIfReady() {
            if (!frameDrawn.get() || !animGuardDone.get()) return
            if (!acked.compareAndSet(false, true)) return
            Log.i(
                TAG,
                "遮罩首帧已绘制且系统动画已关 → 放行 ${transition.eventName}（id=${transition.id}）"
            )
            controller.notifyTransitionReady(transition.id, true)
        }
        session.animGuardJob = serviceScope.launch {
            try {
                session.animGuard = disableSystemAnimations(
                    gravityRotation = session.gravity?.surfaceRotation,
                    freezeRotation = session.freezeRotation
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 2026-11-24：这条协程是后加的，任何异常都不许把前台服务带走
                Log.e(TAG, "关系统动画/锁方向时出现未预期异常（继续放行动作）", e)
            }
            animGuardDone.set(true)
            withContext(Dispatchers.Main.immediate) { ackIfReady() }
        }
        // 兜底：最多等 ANIM_GUARD_TIMEOUT_MS，不能因为 root 卡住就把状态机拖死
        serviceScope.launch {
            delay(ANIM_GUARD_TIMEOUT_MS)
            if (animGuardDone.compareAndSet(false, true)) {
                Log.w(TAG, "等系统动画关闭超过 ${ANIM_GUARD_TIMEOUT_MS}ms，先放行动作（动画可能仍会掠过遮罩）")
                withContext(Dispatchers.Main.immediate) { ackIfReady() }
            }
        }

        val shown = try {
            // 任务 90IA：目标模式显式传进去（标题按它选），遮罩内部不再反查状态机
            // 方向：优先重力；没有重力样本就用「点下去那一刻的方向」；都读不到就退回当前显示方向
            val targetRotation = gravity?.surfaceRotation
                ?: freezeRotation
                ?: currentDisplayRotation()
                ?: 0
            ModeTransitionOverlay.show(this, transition.target, targetRotation) {
                // 首帧已绘制，再等动画关完才回执；状态机收到后才执行 startActivity / goHome
                frameDrawn.set(true)
                ackIfReady()
            }
        } catch (e: Exception) {
            Log.e(TAG, "显示模式转场遮罩失败（改走无遮罩路径）", e)
            false
        }
        if (!shown) {
            // 没有悬浮窗权限 / addView 被拒：立即放行，不让状态机白等 500ms
            acked.set(true)
            controller.notifyTransitionReady(transition.id, false)
            return
        }

        transitionSession = session
        val fadeMs = if (reduceMotion) 0L else ModeTransitionTiming.FADE_OUT_MS
        Log.i(
            TAG,
            "转场遮罩已显示：目标=${targetPackage ?: "未解析到（只等 20 秒兜底）"}，" +
                "reduceMotion=$reduceMotion，收的判据=${transition.wait}；" +
                "不设固定上限 → 等「动作完成 + 目标确认」后再淡出 ${fadeMs}ms"
        )
        // 任务 90JD1「先铺后现」的现场证据：这一行一定早于调用方（悬浮面板 / 主面板）
        // 发起的 startActivity。收遮罩时还会再等「面板窗口 HAS_DRAWN」，两头都堵死。
        Log.i(
            TAG,
            "先铺后现：遮罩窗口先于目标界面启动（事件=${transition.eventName}，" +
                "此刻调用方的 startActivity 还没发生）；收起时机=目标窗口首帧 + 动作完成"
        )
        if (targetPackage == null) {
            Log.e(
                TAG,
                "转场没有解析到目标包，本次只能等 ${ModeTransitionWaitLogic.DEADLOCK_MS}ms 死锁兜底"
            )
        }
        // 看门狗只做死锁兜底（20 秒），不参与正常判定；轮询负责「目标确认 + 动作完成」
        session.watchdog = serviceScope.launch { armDeadlockWatchdog(session) }
        session.poller = serviceScope.launch {
            if (transition.wait == ModeTransitionWait.FIRST_FRAME) {
                pollLaunchTarget(session)
            } else {
                pollForeground(session)
            }
        }
    }

    /** 把「等谁」翻译成包名；解析不到时返回 null（只等超时，不猜）。 */
    private fun resolveTransitionTarget(target: ModeTransitionTarget): String? {
        val settings = settingsStore.settings.value
        return when (target) {
            ModeTransitionTarget.CONSOLE -> packageName

            ModeTransitionTarget.LAUNCHER -> resolveLauncherPackage()

            ModeTransitionTarget.DESK_FOREGROUND -> {
                // 2026-11-27（任务 90JL）：桌搭前台已经不是第三方翻页时钟，而是**我们自己的
                // ClockActivity**。所以「等谁到前台」必须改成等本应用的包名 —— 仍按配置里的
                // foregroundApp 等，会一直等不到（那个包这一次根本不会被启动），
                // 遮罩只能靠「动作完成 + 1.5 秒宽限」收，观感就是「遮罩多挂了一下又断开」。
                val setup = settings.deskSetup
                val foreground = setup.foregroundApp?.trim()?.takeIf { it.isNotEmpty() }
                Log.i(
                    TAG,
                    "转场目标：桌搭前台=$packageName（内部时钟页；" +
                        "配置里的前台偏好=${foreground ?: "无"} 本次不启动，仅作记录）"
                )
                packageName
            }
        }
    }

    /** 读系统桌面包名；解析失败返回 null，由超时兜底。 */
    @Suppress("DEPRECATION")
    private fun resolveLauncherPackage(): String? = try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.resolveActivity(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            )
        } else {
            packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        resolved?.activityInfo?.packageName.also { pkg ->
            Log.i(TAG, "转场目标：系统桌面=$pkg")
        }
    } catch (e: Exception) {
        Log.w(TAG, "解析系统桌面包名失败，本次转场只等超时：${e.message}")
        null
    }

    /**
     * **段一**的轮询（进桌面 / 回主面板 / 关机）。
     *
     * 2026-11-24（任务 90JD1）把「收」的条件从「到前台 + 动作完成」加到了**三条**，
     * 三条都满足才收（任务要求 2）：
     * 1. **目标窗口已画出首帧** —— `mHasSurface=true` + `mDrawState=HAS_DRAWN`
     *    （窗口 dump 读不到时退到「前台连续两次都是目标」，见
     *    [ModeTransitionWaitLogic.confirmTarget]）；
     * 2. **显示方向已稳定** —— [RotationStabilitySampler]「连续两次采样一致」；
     * 3. **动作已完成** —— 状态机发的「转场结束」信号（冻结 / Home 全做完）。
     *
     * 只按第 3 条 + `mResumedActivity` 收会踩两个坑（都是真机现象）：
     * - `mResumedActivity` 比屏幕早一步，回主面板时「面板还没画出来遮罩就没了」；
     * - 切桌面时 launcher 是竖屏、时钟是横屏，屏幕正在转的那一帧收掉 = 用户看到「断开」。
     *
     * 三条死锁兜底原样保留（进程消失 / 服务停止或用户再次触发 / 20 秒）。
     */
    private suspend fun pollForeground(session: TransitionSession) {
        var attempts = 0
        while (!session.latch.isStopped && transitionSession === session) {
            attempts += 1
            val probeStarted = SystemClock.elapsedRealtime()
            val probe = probeForegroundAndRotation()
            val probeMs = SystemClock.elapsedRealtime() - probeStarted
            val foreground = probe.foreground
            val hit = foreground != null && foreground == session.targetPackage

            // ① 连续命中计数：窗口 dump 读不到时用它兜底确认（读得到就按 HAS_DRAWN 判）
            val hits = if (hit) {
                session.foregroundHits.incrementAndGet()
            } else {
                session.foregroundHits.set(0)
                0
            }

            // ② 方向稳定：连续两次采样一致才算（读到 null 时不改变原有结论）
            val rotationStable = session.rotationSampler.sample(probe.rotation)

            // hit == true 时编译器已证明 targetPackage 非空（它就是被比较的那一侧）
            if (hit && !session.targetSeen.get()) {
                val target = session.targetPackage
                val windowStarted = SystemClock.elapsedRealtime()
                val window = probeTargetWindow(target)
                val windowMs = SystemClock.elapsedRealtime() - windowStarted
                val confirmed = ModeTransitionWaitLogic.confirmTarget(window.targetDrawn, hits)
                if (confirmed && session.targetSeen.compareAndSet(false, true)) {
                    val isPanel = session.targetPackage == packageName
                    Log.i(
                        TAG,
                        (if (isPanel) "面板首帧已确认（此时才开始准备收起遮罩）：" else "转场目标已确认：") +
                            session.targetPackage + " " +
                            (if (window.targetDrawn == true) {
                                "窗口 HAS_DRAWN"
                            } else {
                                "窗口 dump 读不到，按「前台连续 ${hits} 次命中」确认"
                            }) +
                            "（第 $attempts 次探测，窗口探测 ${windowMs}ms，" +
                            "遮罩已显示 ${SystemClock.elapsedRealtime() - session.shownAtElapsed}ms）"
                    )
                }
                Log.i(
                    TAG,
                    "转场前台命中 #$attempts：${session.targetPackage}（窗口首帧=" +
                        describeFrame(window.targetDrawn) + "，最上层应用=${window.topApp ?: "未识别"}，" +
                        "连续命中=$hits 次，用时 ${windowMs}ms，" +
                        "动作已完成=${session.actionFinished.get()}，" +
                        "遮罩已显示 ${SystemClock.elapsedRealtime() - session.shownAtElapsed}ms）"
                )
            } else if (!hit) {
                Log.i(
                    TAG,
                    "转场前台探测 #$attempts：${foreground ?: "未识别"}" +
                        "（目标 ${session.targetPackage ?: "未解析"}，方向=" +
                        describeRotation(probe.rotation, rotationStable) +
                        "，用时 ${probeMs}ms，遮罩已显示 " +
                        "${SystemClock.elapsedRealtime() - session.shownAtElapsed}ms）"
                )
            }

            val elapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
            when (
                val verdict = ModeTransitionWaitLogic.decide(
                    wait = ModeTransitionWait.FOREGROUND,
                    targetSeen = session.targetSeen.get(),
                    actionFinished = session.actionFinished.get(),
                    actionFinishedElapsedMs = session.actionFinishedElapsed,
                    elapsedMs = elapsed,
                    targetProcessSeen = session.processSeen.get(),
                    targetProcessAlive = null,
                    rotationStable = rotationStable
                )
            ) {
                ModeTransitionVerdict.DONE -> {
                    dismissModeTransition(
                        session,
                        ModeTransitionEnd.FOREGROUND_AND_ACTION,
                        "第 $attempts 次探测：目标窗口首帧已确认、动作已完成、方向已稳定" +
                            "（第 $attempts 次采样，方向=" + describeRotation(probe.rotation, true) +
                            "，遮罩已显示 ${elapsed}ms）"
                    )
                    return
                }

                ModeTransitionVerdict.ACTION_DONE_NO_TARGET -> {
                    dismissModeTransition(
                        session,
                        ModeTransitionEnd.ACTION_DONE_TARGET_MISSING,
                        "动作已完成，但目标 ${session.targetPackage ?: "未解析"} 还没确认上屏" +
                            "（等了 ${elapsed}ms，前台=${foreground ?: "未识别"}）"
                    )
                    return
                }

                ModeTransitionVerdict.DEADLOCK_TIMEOUT -> {
                    dismissModeTransition(
                        session,
                        ModeTransitionEnd.FALLBACK_DEADLOCK,
                        "已显示 ${elapsed}ms（阈值 ${ModeTransitionWaitLogic.DEADLOCK_MS}ms），" +
                            "前台=${foreground ?: "未识别"}（目标=${session.targetPackage ?: "未解析"}）",
                        immediate = true
                    )
                    return
                }

                ModeTransitionVerdict.TARGET_PROCESS_GONE, ModeTransitionVerdict.KEEP_WAITING -> {
                    if (session.targetSeen.get() && !rotationStable) {
                        // 目标已经上屏、只差方向稳定：这条日志能直接回答「遮罩为什么还不收」
                        Log.i(
                            TAG,
                            "转场等待方向稳定：目标已确认，但显示方向还在变（最近一次=" +
                                describeRotation(probe.rotation, false) + "），等连续两次一致再收"
                        )
                    }
                    delay(ModeTransitionWaitLogic.LAUNCH_POLL_INTERVAL_MS)
                }
            }
        }
    }

    /** 窗口首帧探测结果的日志写法。 */
    private fun describeFrame(drawn: Boolean?): String = when (drawn) {
        true -> "HAS_DRAWN（已画出）"
        false -> "还没画完"
        null -> "读不到窗口（走连续命中兜底）"
    }

    /** 显示方向的日志写法。 */
    private fun describeRotation(rotation: Int?, stable: Boolean): String {
        if (rotation == null) return "未读到（稳定=${if (stable) "是（沿用上次结论）" else "否"}）"
        return "ROTATION_${GravityRotationRules.degreesOf(rotation)}" +
            (if (GravityRotationRules.isLandscape(rotation)) "（横屏）" else "（竖屏）") +
            "，稳定=${if (stable) "是" else "否"}"
    }

    /**
     * **段二**的轮询（任务 90JD）：不设固定上限，只在三种情况下收。
     *
     * 1. 目标应用**画出首帧**（`mDrawState=HAS_DRAWN`）**且此刻最上层应用窗口就是它**
     *    → 200ms 淡出（reduceMotion 直接移除）；
     * 2. 兜底①：目标进程**曾经活着、现在查不到** → 立即收；
     * 3. 兜底③：超过 20 秒（[ModeTransitionWaitLogic.DEADLOCK_MS]）→ 立即收。
     *
     * 整个循环跑在 [serviceScope]（Dispatchers.IO）里，遮罩显示期间主线程一下都不阻塞。
     * 判定规则本身是纯函数 [ModeTransitionWaitLogic.decide]，JVM 单测直接覆盖。
     */
    private suspend fun pollLaunchTarget(session: TransitionSession) {
        val target = session.targetPackage ?: return
        if (!ModeTransitionTiming.isSafePackageName(target)) {
            Log.e(TAG, "段二转场目标包名不合法，拒绝拼进 shell：$target")
            return
        }
        var attempts = 0
        while (transitionSession === session && !session.latch.isStopped) {
            attempts += 1
            val probeStarted = SystemClock.elapsedRealtime()
            val probe = probeForegroundAndProcess(target)
            val probeMs = SystemClock.elapsedRealtime() - probeStarted
            if (probe.processAlive == true) session.processSeen.set(true)

            if (probe.foreground == target) {
                val windowStarted = SystemClock.elapsedRealtime()
                val window = probeTargetWindow(target)
                val windowMs = SystemClock.elapsedRealtime() - windowStarted
                // 2026-11-23 真机反馈：mResumedActivity 会比屏幕早一步变成目标应用，
                // 所以「确认」必须同时满足「画完首帧」+「此刻最上层应用窗口就是它」。
                //
                // 2026-11-27（任务 90JL）：目标可能就是**本应用自己**（内部时钟页）。这时不能用
                // 「最上层应用 == 目标」判定 —— parseTopAppPackage 按设计会跳过自己的包名
                // （遮罩 / 热区 / 面板都是我们的窗口，跳过它们才找得到底下真正的前台应用），
                // 于是 topApp 恒不等于 target。对自家目标只认「窗口 HAS_DRAWN」。
                val ownTarget = target == packageName
                val confirmed = window.targetDrawn && (ownTarget || window.topApp == target)
                if (ownTarget) {
                    Log.i(
                        TAG,
                        "转场目标是自己（内部时钟页）：只按窗口 HAS_DRAWN 判定，跳过「最上层应用」这一条"
                    )
                }
                if (confirmed && session.firstFrameSeen.compareAndSet(false, true)) {
                    session.targetSeen.set(true)
                    Log.i(
                        TAG,
                        "转场首帧确认：$target 窗口 HAS_DRAWN 且在最上层（第 $attempts 次探测，" +
                            "用时 ${windowMs}ms，遮罩已显示 ${SystemClock.elapsedRealtime() - session.shownAtElapsed}ms）→ " +
                            "等动作完成后再淡出"
                    )
                }
                Log.i(
                    TAG,
                    "转场前台命中 #$attempts：$target 已到前台；首帧探测=" +
                        (if (window.targetDrawn) "HAS_DRAWN（已画出）" else "还没画完") +
                        "，最上层应用=${window.topApp ?: "未识别"}（用时 ${windowMs}ms，" +
                        "动作已完成=${session.actionFinished.get()}，" +
                        "遮罩已显示 ${SystemClock.elapsedRealtime() - session.shownAtElapsed}ms）"
                )
                raiseMaskIfCoveredByDeskApp(session, window.topApp, target)
            } else {
                Log.i(
                    TAG,
                    "转场前台探测 #$attempts：${probe.foreground ?: "未识别"}" +
                        "（目标 $target，进程=${describeProcess(probe.processAlive)}，用时 ${probeMs}ms，" +
                        "遮罩已显示 ${SystemClock.elapsedRealtime() - session.shownAtElapsed}ms）"
                )
            }

            val elapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
            when (
                val verdict = ModeTransitionWaitLogic.decide(
                    wait = ModeTransitionWait.FIRST_FRAME,
                    targetSeen = session.firstFrameSeen.get(),
                    actionFinished = session.actionFinished.get(),
                    actionFinishedElapsedMs = session.actionFinishedElapsed,
                    elapsedMs = elapsed,
                    targetProcessSeen = session.processSeen.get(),
                    targetProcessAlive = probe.processAlive
                )
            ) {
                ModeTransitionVerdict.DONE -> {
                    dismissModeTransition(
                        session,
                        ModeTransitionEnd.FIRST_FRAME,
                        "第 $attempts 次探测命中，首帧已绘制且动作已完成（遮罩已显示 ${elapsed}ms）"
                    )
                    return
                }

                ModeTransitionVerdict.ACTION_DONE_NO_TARGET -> {
                    dismissModeTransition(
                        session,
                        ModeTransitionEnd.ACTION_DONE_TARGET_MISSING,
                        "动作已完成，但 ${target} 还没确认到首帧（等了 ${elapsed}ms，" +
                            "前台=${probe.foreground ?: "未识别"}）"
                    )
                    return
                }

                ModeTransitionVerdict.TARGET_PROCESS_GONE -> {
                    dismissModeTransition(
                        session,
                        ModeTransitionEnd.FALLBACK_TARGET_GONE,
                        "第 $attempts 次探测：$target 之前还在运行，现在 pidof 已经查不到进程",
                        immediate = true
                    )
                    return
                }

                ModeTransitionVerdict.DEADLOCK_TIMEOUT -> {
                    dismissModeTransition(
                        session,
                        ModeTransitionEnd.FALLBACK_DEADLOCK,
                        "已显示 ${elapsed}ms（阈值 ${ModeTransitionWaitLogic.DEADLOCK_MS}ms），" +
                            "前台=${probe.foreground ?: "未识别"}（目标=$target）",
                        immediate = true
                    )
                    return
                }

                ModeTransitionVerdict.KEEP_WAITING ->
                    delay(ModeTransitionWaitLogic.LAUNCH_POLL_INTERVAL_MS)
            }
        }
    }

    /**
     * 兜底③的独立看门狗（任务 90JD）：满 20 秒再看一眼前台，然后立即收起。
     *
     * 用独立协程而不是塞进轮询循环：万一某次 `dumpsys` 卡住几十秒，循环停了看门狗照样能收遮罩。
     * 正常路径下轮询早在首帧那一刻就收掉了，这个协程会被 [dismissModeTransition] 取消。
     */
    private suspend fun armDeadlockWatchdog(session: TransitionSession) {
        delay(ModeTransitionWaitLogic.DEADLOCK_MS)
        if (session.latch.isStopped) return
        val foreground = probeForegroundPackage()
        val elapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
        val verdict = ModeTransitionWaitLogic.decide(
            wait = session.transition.wait,
            targetSeen = session.targetSeen.get(),
            actionFinished = session.actionFinished.get(),
            actionFinishedElapsedMs = session.actionFinishedElapsed,
            elapsedMs = elapsed,
            targetProcessSeen = session.processSeen.get(),
            targetProcessAlive = null,
            deadlockMs = ModeTransitionWaitLogic.DEADLOCK_MS
        )
        if (verdict != ModeTransitionVerdict.DEADLOCK_TIMEOUT) return
        val detail = if (foreground != null && foreground == session.targetPackage) {
            "目标已在前台，但 ${elapsed}ms 内没确认到${if (session.transition.wait == ModeTransitionWait.FIRST_FRAME) "首帧" else "动作完成"}（前台=$foreground）"
        } else {
            "前台仍是 ${foreground ?: "未识别"}（目标=${session.targetPackage ?: "未解析"}）"
        }
        dismissModeTransition(
            session,
            ModeTransitionEnd.FALLBACK_DEADLOCK,
            detail,
            immediate = true
        )
    }

    /** 一次探针的结果：当前前台包名 + 目标进程是否活着（null = 查不出来）。 */
    private data class TransitionProbe(val foreground: String?, val processAlive: Boolean?)

    /**
     * 一次 su 会话同时问两件事：当前前台包名、目标进程还在不在。
     *
     * 合成一批是为了少开一次 su（真机 100–300ms），段二的「首帧 → 收起」间隔对这点延迟很敏感。
     */
    private suspend fun probeForegroundAndProcess(target: String): TransitionProbe {
        val batch = try {
            RootShell.execBatch(
                listOf(
                    "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -n 2",
                    "pidof $target"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "段二转场探针异常：${e.message}")
            return TransitionProbe(null, null)
        }
        val activity = batch.getOrNull(0)
        var foreground = ModeTransitionTiming.parseForegroundPackage(activity?.stdout.orEmpty())
        if (foreground == null && activity?.success == true) {
            // 命令成功但解析不到（ROM 换字段名）→ 退回焦点窗口再问一次
            foreground = probeForegroundFromWindow()
        }
        val pid = batch.getOrNull(1)
        val processAlive = ModeTransitionTiming.parsePidAlive(
            raw = pid?.stdout.orEmpty(),
            exit = pid?.exit ?: -1,
            timedOut = pid?.timedOut ?: true,
            skipped = pid?.skipped ?: true
        )
        return TransitionProbe(foreground, processAlive)
    }

    // ------------------------------------------------------------------
    // 转场期间临时关闭系统窗口动画（2026-11-24 使用者拍板 A）
    // ------------------------------------------------------------------

    /**
     * 一次「临时关动画 + 收起状态栏」的原值备份（同时写进缓存文件，进程被杀也能还原）。
     *
     * @param policyControl 原 `policy_control`（`immersive.status=*` 用来把状态栏收起来）
     */
    private class AnimationGuard(
        val windowScale: String,
        val transitionScale: String,
        /** 原 `accelerometer_rotation`；遮罩期间置 0 = 关掉自动旋转。 */
        val accelerometerRotation: String,
        /** 原 `user_rotation`；遮罩期间锁到「手上怎么拿」。 */
        val userRotation: String,
        /** 本次锁到的旋转值（0–3）；null = 没锁（没有重力样本，绝不拿前台应用方向兜底）。 */
        val lockedRotation: Int?,
        /**
         * 原 `wm fixed-to-user-rotation` 的读数（`enabled` / `disabled`）；`""` = 读不到，本次没动它。
         *
         * 2026-11-24 真机教训：只写 `user_rotation` + `accelerometer_rotation=0` **挡不住
         * 应用强制方向** —— 系统桌面强制竖屏，转场中途照样把显示掰回竖屏（遮罩跟着变、窗口重挂一次）。
         * 必须把这个设备级开关临时置 `enabled`，显示才会真的钉在「手上怎么拿」上。
         */
        val fixedToUserRotation: String
    )

    /** 备份文件名（放缓存目录，不改 DataStore、不升 schema）。 */
    private val animBackupFile: File by lazy { File(cacheDir, "transition_anim_backup.txt") }

    /** `settings get` 的返回值只可能是数字或 null；别的值一律不拼进命令。 */
    private val animValueRegex = Regex("""^[0-9]+(\.[0-9]+)?$""")

    /**
     * 同步读「当前显示的旋转值」（0–3）；读不到返回 null。
     *
     * 走公开 API（`DisplayManager` + `Display.rotation`），**不需要 root、不碰磁盘、不阻塞**，
     * 所以可以在转场开始的那一帧立刻拿到「用户点下去时看到的方向」。
     *
     * 只在**没有重力样本**时用于「冻结当前方向」；方向判定本身仍然只认重力（见
     * [disableSystemAnimations] 的口径说明）。
     */
    private fun currentDisplayRotation(): Int? = try {
        val manager = getSystemService(DisplayManager::class.java)
        manager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
    } catch (e: Exception) {
        Log.w(TAG, "读取当前显示方向失败（本次不冻结点下去那一刻的方向）：${e.message}")
        null
    }

    /**
     * 遮罩出现时做三件事（**一个 su 会话**做完，真机约 0.4–1.3 秒）：
     * 1. `window_animation_scale` / `transition_animation_scale` 置 0 —— 系统的「关闭/打开应用」
     *    与转屏动画画在 WindowManager 的转场层，层级比 `TYPE_APPLICATION_OVERLAY` 高；
     * 2. `accelerometer_rotation=0` + `user_rotation=<方向>` —— 方案 A 的登记动作；
     * 3. 把五件原值回传，收遮罩时**逐条还原**。
     *
     * ### 2026-11-24 21:55 撤掉 `wm fixed-to-user-rotation`
     * 加它确实能不让屏幕翻，但代价是**整块屏幕被钉死**：竖屏应用（系统桌面）被压成中间一条，
     * 使用者反馈「非常难看」。已撤掉。方向问题改由**遮罩内容反向旋转**解决
     * （见 `ModeTransitionOriented`），屏幕该转就转、应用该是什么方向就是什么方向。
     *
     * ### 方向的来源（口径，两段）
     * - **有重力样本** → 用**重力方向**（`GRAVITY`）：这是本卡的主路径，设备怎么拿就怎么摆；
     * - **没有重力样本**（手机平放在桌上，系统层面 `ORIENTATION_UNKNOWN`）→ `FREEZE`：
     *   **不猜、也不跟随**，只把「此刻的显示方向」原样钉住，让它在整段转场里不变。
     *   为什么这不是「拿应用方向当方向」：方向判定仍然只认重力；`FREEZE` 分支的语义是「不动」，
     *   等价于把当前画面冻结 3 秒，前台应用再怎么请求也掰不动它。
     *
     * ### 为什么还要 `wm fixed-to-user-rotation`
     * 2026-11-24 真机实测：只写 `user_rotation` + `accelerometer_rotation=0`，系统桌面（强制竖屏）
     * 一上来仍然把显示转回竖屏 —— 遮罩跟着变竖屏、窗口重挂一次，用户看到的就是「没变化 / 断开」。
     * 加上这个设备级开关才是真的钉住。**它必须在收遮罩时还原成 `disabled`**（原值写进备份文件，
     * 服务启动时也会补偿一次），否则手机会被锁死在一个方向上（铁律 18）。
     *
     * @param lockedRotation 本次要锁的旋转值（0–3，来自重力方向快照）；null = 没有重力样本 → `FREEZE`
     */
    private suspend fun disableSystemAnimations(gravityRotation: Int?, freezeRotation: Int?): AnimationGuard? {
        // 先清理上一轮可能残留的（崩溃/被杀）
        restorePendingAnimationBackup()
        // 2026-11-24 第二轮性能修正：**一个 su 会话做完「读原值 + 写新值」**。
        // 上一版是 3 个会话（读 / 写 / 备份各一次），实测 2.5–3 秒才生效，
        // 而状态机等回执只有 500–1200ms —— 守卫永远来不及，等于没做。
        // 注意：这里刻意用普通字符串 + \$ 转义，而不是 raw string（raw string 里 $ 会被 Kotlin 当插值）。
        //
        // ⚠️ 真机坑（2026-11-24 本卡实测）：多行命令**末尾绝不能带换行**。
        // `RootShell` 会把命令包成 `{ <cmd> ; } 2> errfile`，如果 cmd 以 `\n` 结尾，
        // 拼出来就是 `{ ...\n ; }` —— sh 直接报 `syntax error: unexpected ';'` 并**整条会话退出**，
        // 日志表现为 `转场守卫命令失败（exit=-1）：su 会话意外结束`。
        // 所以这里用 `lines.joinToString("\n")`（不带尾部换行）。
        val guardLines = mutableListOf(
            "W=\$(settings get global window_animation_scale)",
            "T=\$(settings get global transition_animation_scale)",
            "A=\$(settings get system accelerometer_rotation)",
            "U=\$(settings get system user_rotation)",
            "F=\$(wm fixed-to-user-rotation)",
            "settings put global window_animation_scale 0",
            "settings put global transition_animation_scale 0"
        )
        if (gravityRotation != null) {
            // 有重力样本：方向只认它（本卡的主路径）
            guardLines += "N=$gravityRotation"
            guardLines += "SRC=GRAVITY"
        } else if (freezeRotation != null) {
            // 没有重力样本（手机平放在桌上 / 传感器给不出方向）：
            // **不猜方向，也不跟随前台应用** —— 把「用户点下去那一瞬间的显示方向」原样钉住，
            // 让它在整段转场里保持不变。这样前台应用（launcher 竖屏 / 时钟横屏）
            // 就没法在遮罩期间把屏幕掰走，遮罩也就不会「变竖屏 / 重挂一次」。
            // 注意：这不是「拿应用方向当方向」—— 方向判定仍然只认重力，
            // 这里只是「不动」，等价于把点下去那一刻的画面冻结 3 秒。
            guardLines += "N=$freezeRotation"
            guardLines += "SRC=FREEZE"
        } else {
            // 连当前方向都读不到（极罕见）：退回「什么都不动」，只关动画
            guardLines += "N=0"
            guardLines += "SRC=NONE"
        }
        if (gravityRotation == null && freezeRotation == null) {
            // 读不到方向就只关动画，不碰 user_rotation / accelerometer_rotation
            guardLines += "echo \"DSL_GUARD=\$W|\$T|\$A|\$U|\$F|\$SRC|\""
        } else {
            // ⚠️ 2026-11-24 21:55 使用者反馈「遮罩会让竖屏桌面强制显示在横屏里，非常难看」：
            // **不再动 `wm fixed-to-user-rotation`**（那会把整块屏幕钉住 → 竖屏应用被压成中间一条）。
            // 现在只保留方案 A 的两个 setting（本机实测对显示方向无影响，纯登记），
            // 真正的「方向不乱」交给遮罩内容的**反向旋转补偿**（方案 B，见 ModeTransitionOriented）。
            guardLines += "settings put system accelerometer_rotation 0"
            guardLines += "settings put system user_rotation \$N"
            guardLines += "echo \"DSL_GUARD=\$W|\$T|\$A|\$U|\$F|\$SRC|\$N\""
        }
        val command = guardLines.joinToString("\n")
        val result = try {
            RootShell.exec(command)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "转场守卫命令异常，本次不做守卫（遮罩仍会显示）：${e.message}")
            return null
        }
        if (!result.success) {
            Log.w(TAG, "转场守卫命令失败（exit=${result.exit}），本次不锁方向：${result.stderr.take(80)}")
            return null
        }
        val payload = result.stdout.lineSequence()
            .firstOrNull { it.trim().startsWith("DSL_GUARD=") }
            ?.trim()
            ?.removePrefix("DSL_GUARD=")
            ?.split("|")
        if (payload == null || payload.size < 4) {
            Log.w(TAG, "转场守卫输出解析失败（原值没拿到），本次不锁方向：${result.stdout.take(120)}")
            return null
        }
        val windowScale = normalizeAnimValue(payload[0])
        val transitionScale = normalizeAnimValue(payload[1])
        val accelerometerRotation = normalizeAnimValue(payload[2])
        val userRotation = normalizeAnimValue(payload[3])
        // 第 5 段是 fixed-to-user-rotation 的原值；老备份文件只有 4 段，这时按「读不到」处理
        val fixedToUserRotation = payload.getOrNull(4)?.trim()
            ?.takeIf { it == "enabled" || it == "disabled" }
            ?: ""
        // 第 6/7 段：方向来源（GRAVITY / FREEZE）与最终钉住的值
        val source = payload.getOrNull(5)?.trim().orEmpty()
        val pinned = payload.getOrNull(6)?.trim()?.toIntOrNull()
        writeAnimationBackup(windowScale, transitionScale, accelerometerRotation, userRotation, fixedToUserRotation)
        val directionText = when {
            source == "GRAVITY" && pinned != null ->
                "锁方向 user_rotation=$pinned（**重力方向**，" +
                    GravityRotationRules.degreesOf(pinned) + "°）"

            pinned != null ->
                "**冻结当前方向** user_rotation=$pinned（没有重力样本，不猜也不跟随 —— " +
                    GravityRotationRules.degreesOf(pinned) + "°）"

            else -> "**未锁方向**（读数失败）"
        }
        Log.i(
            TAG,
            "转场守卫已生效（单会话）：关系统动画（原 window=$windowScale，transition=$transitionScale）；" +
                directionText + "（显示方向不做钉住，遮罩内容按屏幕方向反向补偿；" +
                "fixed-to-user-rotation 原=" + (if (fixedToUserRotation.isEmpty()) "读不到" else fixedToUserRotation) + " 未动），" +
                "原 accelerometer_rotation=$accelerometerRotation，原 user_rotation=$userRotation"
        )
        return AnimationGuard(
            windowScale,
            transitionScale,
            accelerometerRotation,
            userRotation,
            pinned,
            fixedToUserRotation
        )
    }

    /**
     * 把原值还回去（成功后会删掉备份文件）。
     *
     * 90JD1 起**一次会话里连同「还原后回读」一起做完**：脚本最后回读四个键的当前值，
     * 日志里就有了「原值 → 还原后实测值」的前后对比（任务硬性要求 5 的现场证据），
     * 而不是只写一句「已还原」。
     */
    private suspend fun restoreSystemAnimations(guard: AnimationGuard, reason: String) {
        val lines = mutableListOf<String>()
        // ① 先把「固定显示方向」关掉 —— 顺序很重要：如果先还 user_rotation 再解钉，
        //    屏幕会在钉住状态下按旧值转一次，白闪一下。
        if (guard.fixedToUserRotation == "enabled" || guard.fixedToUserRotation == "disabled") {
            lines += "wm fixed-to-user-rotation ${guard.fixedToUserRotation}"
        }
        // ② 动画缩放：原值可能是 null（从没设过）→ 删掉键，回到系统默认
        lines += if (guard.windowScale != "null") {
            "settings put global window_animation_scale ${guard.windowScale}"
        } else {
            "settings delete global window_animation_scale"
        }
        lines += if (guard.transitionScale != "null") {
            "settings put global transition_animation_scale ${guard.transitionScale}"
        } else {
            "settings delete global transition_animation_scale"
        }
        // ③ 方向两项：原值是 null（没设过）时**什么都不做** —— 删掉会改变设备的实际行为
        if (guard.accelerometerRotation != "null") {
            lines += "settings put system accelerometer_rotation ${guard.accelerometerRotation}"
        }
        if (guard.userRotation != "null") {
            lines += "settings put system user_rotation ${guard.userRotation}"
        }
        if (guard.lockedRotation != null) {
            // 锁方向期间如果系统自己把 user_rotation 改成了别的值（个别 ROM 会），
            // 上面那条 put 已经把原值写回去了；这里不需要额外动作，只做回读。
            Log.i(
                TAG,
                "转场锁方向结束：把 user_rotation 还原成调用前的 ${guard.userRotation}（锁定时用的 ${guard.lockedRotation}），" +
                    "wm fixed-to-user-rotation 还原成=" +
                    (if (guard.fixedToUserRotation.isEmpty()) "（读不到，未动）" else guard.fixedToUserRotation)
            )
        }
        lines += "echo \"DSL_RESTORED=\$(settings get system accelerometer_rotation)|\$(settings get system user_rotation)|\$(settings get global window_animation_scale)|\$(settings get global transition_animation_scale)|\$(wm fixed-to-user-rotation)\""
        val command = lines.joinToString("\n")
        try {
            val result = RootShell.exec(command)
            if (!result.success) {
                Log.w(
                    TAG,
                    "系统动画/方向还原失败（exit=${result.exit}，备份文件保留，下次服务启动会再试一次）：" +
                        result.stderr.take(80)
                )
                return
            }
            val readBack = result.stdout.lineSequence()
                .firstOrNull { it.trim().startsWith("DSL_RESTORED=") }
                ?.trim()
                ?.removePrefix("DSL_RESTORED=")
            Log.i(
                TAG,
                "转场守卫已还原（$reason）：原值 window=${guard.windowScale}，transition=${guard.transitionScale}，" +
                    "accelerometer_rotation=${guard.accelerometerRotation}，user_rotation=${guard.userRotation}，" +
                    "fixed-to-user-rotation=" +
                    (if (guard.fixedToUserRotation.isEmpty()) "（未动）" else guard.fixedToUserRotation) +
                    "；还原后回读=$readBack（顺序：accelerometer|user_rotation|window|transition|fixed-to-user）"
            )
            deleteAnimationBackup()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "系统动画/方向还原异常（备份文件保留）：${e.message}")
        }
    }

    /**
     * 服务启动时调用：上一轮如果死在转场中途，动画缩放会停在 0、显示方向可能还钉着，
     * 这里负责还原（**这是「进程被杀也不会把手机锁死」的唯一保险**）。
     */
    private suspend fun restorePendingAnimationBackup() {
        val file = animBackupFile
        if (!file.exists()) return
        val parts = try {
            file.readText().trim().split("|")
        } catch (e: Exception) {
            Log.w(TAG, "读取动画备份失败，删除脏文件：${e.message}")
            deleteAnimationBackup()
            return
        }
        if (parts.size < 2) {
            Log.w(TAG, "动画备份格式不对，删除：$parts")
            deleteAnimationBackup()
            return
        }
        val accel = if (parts.size >= 3) parts[2] else "null"
        val userRotation = if (parts.size >= 4) parts[3] else "null"
        val fixed = if (parts.size >= 5) parts[4] else ""
        Log.w(
            TAG,
            "发现上次转场留下的备份（进程可能被杀过），先还原：window=${parts[0]}，" +
                "transition=${parts[1]}，accelerometer_rotation=$accel，user_rotation=$userRotation，" +
                "fixed-to-user-rotation=" + (if (fixed.isEmpty()) "（未记录）" else fixed)
        )
        restoreSystemAnimations(
            AnimationGuard(
                parts[0],
                parts[1],
                accel,
                userRotation,
                lockedRotation = null,
                fixedToUserRotation = fixed
            ),
            "上次异常退出后的补偿"
        )
    }

    /** `settings get` 的原始输出 → 可安全拼进命令的值（默认 null = 删除该键）。 */
    private fun normalizeAnimValue(raw: String?): String {
        val value = raw?.trim().orEmpty()
        return if (animValueRegex.matches(value)) value else "null"
    }

    private fun writeAnimationBackup(
        windowScale: String,
        transitionScale: String,
        accelerometerRotation: String,
        userRotation: String,
        fixedToUserRotation: String
    ) {
        try {
            animBackupFile.writeText(
                "$windowScale|$transitionScale|$accelerometerRotation|$userRotation|$fixedToUserRotation"
            )
        } catch (e: Exception) {
            Log.w(TAG, "写动画备份失败（崩溃时就无法自动还原）：${e.message}")
        }
    }



    private fun deleteAnimationBackup() {
        try {
            if (animBackupFile.exists()) animBackupFile.delete()
        } catch (e: Exception) {
            Log.w(TAG, "删除动画备份失败：${e.message}")
        }
    }

    /**
     * 桌搭后台应用（Live2D 桌宠）自己的悬浮窗会压在我们的遮罩上面 —— 真机逐帧里它直接挡到了标题。
     * 系统没有公开的置顶 API，只能按同一个 id 再 show 一次（先隐后显）；所以**每个包只做一次**，
     * 避免反复闪。判定用当前配置里的后台应用清单，纯内存读取，不碰磁盘。
     */
    private fun raiseMaskIfCoveredByDeskApp(session: TransitionSession, topApp: String?, target: String) {
        if (topApp == null || topApp == target) return
        if (topApp == session.lastRaisedFor) return
        val backgrounds = settingsStore.settings.value.deskSetup.backgroundApps.map { it.trim() }
        if (topApp !in backgrounds) return
        session.lastRaisedFor = topApp
        Log.i(TAG, "检测到桌搭后台应用 $topApp 的悬浮窗压在遮罩上 → 把遮罩重新压到最上层（每个包只做一次）")
        serviceScope.launch(Dispatchers.Main.immediate) {
            ModeTransitionOverlay.raise(this@CoreService)
        }
    }

    /** 一次窗口探测的结果：目标是否画出首帧 + 此刻最上层的应用窗口是谁。 */
    private data class WindowProbe(val targetDrawn: Boolean, val topApp: String?)

    /**
     * 一次 `dumpsys window windows` 同时判断两件事（任务 90JD 第二轮）：
     *
     * 1. 目标应用的窗口有没有画出首帧（`mHasSurface=true` 且 `mDrawState=HAS_DRAWN`）；
     * 2. **此刻真正压在最上面**的应用窗口是不是目标。
     *
     * 第 2 条是这一轮真机反馈补的：`mResumedActivity` 会比屏幕早一步变成目标应用，
     * 只看它会出现「日志说时钟已在前台，屏幕上却还是桌面」的假命中。
     */
    private suspend fun probeTargetWindow(target: String): WindowProbe {
        val result = try {
            RootShell.exec("dumpsys window windows | grep -E 'Window #|mDrawState=|mHasSurface='")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "转场窗口探测异常：${e.message}")
            return WindowProbe(false, null)
        }
        if (!result.success) {
            Log.w(TAG, "转场窗口探测命令失败：exit=${result.exit}（本轮按「还没画完」处理）")
            return WindowProbe(false, null)
        }
        val drawn = ModeTransitionTiming.parseWindowFirstFrame(result.stdout, target) == true
        val topApp = ModeTransitionTiming.parseTopAppPackage(result.stdout, packageName)
        return WindowProbe(drawn, topApp)
    }

    /** 段一探针的结果：当前前台包名 + 当前显示方向（null = 读不到）。 */
    private data class ForegroundProbe(val foreground: String?, val rotation: Int?)

    /**
     * 段一的一次探针：**同一个 su 会话**里问两件事 —— 前台包名、当前显示方向。
     *
     * 为什么把方向也一起问：任务要求「方向稳定（连续两次采样一致）」是收遮罩的第 ② 个条件，
     * 每轮都要采一次；单独起一次 su 会让轮询慢 200–300ms（真机实测）。
     * 方向只用于**判定「转屏结束没有」**，不参与「该锁哪个方向」（那个只认重力快照）。
     */
    private suspend fun probeForegroundAndRotation(): ForegroundProbe {
        val batch = try {
            RootShell.execBatch(
                listOf(
                    "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -n 2",
                    "dumpsys window displays | grep -m1 -oE 'ROTATION_[0-9]+'"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "转场探针（前台 + 方向）异常：${e.message}")
            return ForegroundProbe(null, null)
        }
        val activity = batch.getOrNull(0)
        var foreground = ModeTransitionTiming.parseForegroundPackage(activity?.stdout.orEmpty())
        if (foreground == null && activity?.success == true) {
            // 命令成功但解析不到（ROM 换字段名）→ 退回焦点窗口再问一次
            foreground = probeForegroundFromWindow()
        }
        val rotation = ModeTransitionTiming.parseRotationWord(batch.getOrNull(1)?.stdout.orEmpty())
        return ForegroundProbe(foreground, rotation)
    }

    /**
     * 读当前前台包名：先 `dumpsys activity activities`，命令成功但没解析到再退回焦点窗口。
     *
     * 兜底③的看门狗用它；两次都失败返回 null，调用方继续等，不会因为一次读不到就提前收。
     */
    private suspend fun probeForegroundPackage(): String? {
        val activity = try {
            RootShell.exec("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -n 2")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "转场前台探测（activity）异常：${e.message}")
            return null
        }
        ModeTransitionTiming.parseForegroundPackage(activity.stdout)?.let { return it }
        if (!activity.success) {
            Log.w(
                TAG,
                "转场前台探测（activity）失败：exit=${activity.exit}，" +
                    activity.stderr.trim().take(80).ifBlank { "没有 stderr" }
            )
            return null
        }
        return probeForegroundFromWindow()
    }

    /**
     * 焦点窗口兜底：`dumpsys window`（不是 `window windows`）里才有 `mCurrentFocus`。
     *
     * 2026-11-23 真机核对：`dumpsys window windows` 输出里没有 mCurrentFocus/mFocusedApp 两行，
     * 旧写法在这个兜底分支上永远解析不到；改用 `dumpsys window`（90JD 报告 §偏离 有登记）。
     */
    private suspend fun probeForegroundFromWindow(): String? {
        val window = try {
            RootShell.exec("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "转场前台探测（window）异常：${e.message}")
            return null
        }
        if (!window.success) {
            Log.w(TAG, "转场前台探测（window）失败：exit=${window.exit}")
            return null
        }
        return ModeTransitionTiming.parseForegroundPackage(window.stdout)
    }

    /** 进程状态的日志写法。 */
    private fun describeProcess(alive: Boolean?): String = when (alive) {
        true -> "运行中"
        false -> "已退出"
        null -> "查不出"
    }

    /**
     * 开始收起遮罩：同一个会话只执行一次；先取消轮询/看门狗，再按 reduceMotion / 兜底 决定淡出还是直除。
     *
     * @param end 命中的结束原因（中文标签直接进日志，写清是正常命中还是哪一条兜底）
     * @param detail 附加说明（前台是谁、已显示多久等）
     * @param immediate 兜底路径为 true：**立即**移除，不播 200ms 淡出
     */
    private fun dismissModeTransition(
        session: TransitionSession,
        end: ModeTransitionEnd,
        detail: String? = null,
        immediate: Boolean = false
    ) {
        if (transitionSession !== session) return
        if (!session.latch.stop(end)) return
        session.poller?.cancel()
        session.watchdog?.cancel()

        val elapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
        // 2026-11-24 真机反馈：从桌面切回主面板时，悬浮面板自己会先 startActivity，
        // 遮罩的 addView 被排在后面，等它真的上屏时动作早就做完了 —— 用户只看到「一闪」。
        // 所以正常收起前先保证「至少显示 MIN_VISIBLE_MS」，让遮罩真的能被看见。
        val minVisible = ModeTransitionWaitLogic.MIN_VISIBLE_MS
        if (!immediate && elapsed < minVisible) {
            val waitMs = minVisible - elapsed
            Log.i(
                TAG,
                "转场遮罩出现得晚（已显示 ${elapsed}ms < 最短 ${minVisible}ms），" +
                    "再显示 ${waitMs}ms 后收起（${end.label}）"
            )
            serviceScope.launch {
                delay(waitMs)
                performDismiss(session, end, detail, immediate = false)
            }
            return
        }
        performDismiss(session, end, detail, immediate)
    }

    /** 真正执行收起（[dismissModeTransition] 已经抢到闩、取消了轮询/看门狗）。 */
    private fun performDismiss(
        session: TransitionSession,
        end: ModeTransitionEnd,
        detail: String?,
        immediate: Boolean
    ) {
        // 等待「最短可见时间」的这段时间里，可能已经有一次新的转场把会话顶替掉；
        // 那种情况下绝不能去收新遮罩。
        if (transitionSession !== session) {
            Log.i(TAG, "推迟收起期间会话已被新的转场顶替，本次不再移除遮罩（${end.label}）")
            return
        }
        val elapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
        val suffix = if (detail.isNullOrBlank()) "" else "；$detail"
        Log.i(
            TAG,
            "转场遮罩开始收起：${end.label}$suffix；已显示 ${elapsed}ms，" +
                "目标=${session.targetPackage ?: "未解析"}"
        )
        val direct = immediate || session.reduceMotion
        if (immediate) {
            Log.i(TAG, "兜底路径：不播淡出动画，直接移除遮罩（${end.label}）")
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            try {
                ModeTransitionOverlay.dismiss(direct) {
                    val total = SystemClock.elapsedRealtime() - session.shownAtElapsed
                    Log.i(
                        TAG,
                        "转场遮罩已移除：从显示到移除 ${total}ms（原因=${end.label}，" +
                            "reduceMotion=${session.reduceMotion}，直接移除=$direct）"
                    )
                    // 遮罩没有固定预算（90JD 起），只在「明显异常」时提示一句，方便排查
                    if (end == ModeTransitionEnd.FALLBACK_DEADLOCK) {
                        Log.w(
                            TAG,
                            "遮罩走了 20 秒兜底才收起：${total}ms（看上面的探测日志，目标一直没确认）"
                        )
                    }
                    if (transitionSession === session) transitionSession = null
                    // 遮罩已经移除，立刻把系统窗口动画还回去（无论这次是正常收还是兜底收）
                    session.animGuardJob?.cancel()
                    val guard = session.animGuard
                    if (guard != null) {
                        serviceScope.launch { restoreSystemAnimations(guard, "遮罩已移除") }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "收起模式转场遮罩失败，强制移除", e)
                ModeTransitionOverlay.hideNow(this@CoreService, "收起异常兜底")
                if (transitionSession === session) transitionSession = null
                val guard = session.animGuard
                if (guard != null) {
                    serviceScope.launch { restoreSystemAnimations(guard, "收起异常兜底") }
                }
            }
        }
    }

    /** 一次遮罩会话的全部状态（跨主线程 / IO 线程读写，字段都是不可变或线程安全的）。 */
    private class TransitionSession(
        val transition: ModeTransition,
        val targetPackage: String?,
        val reduceMotion: Boolean,
        val shownAtElapsed: Long
    ) {
        /** 「只收一次」的闩；同时记录命中的结束原因（任务 90JD）。 */
        val latch: ModeTransitionEndLatch = ModeTransitionEndLatch()

        /** 是否曾经看到目标进程活着（兜底①只认「曾经活着 → 现在没了」）。 */
        val processSeen: AtomicBoolean = AtomicBoolean(false)

        /** 目标确认：段一 = 已到前台；段二 = 首帧已绘制（HAS_DRAWN）。 */
        val targetSeen: AtomicBoolean = AtomicBoolean(false)

        /** 段二的「首帧确认过没有」，与 [targetSeen] 同步置位，日志里分开写。 */
        val firstFrameSeen: AtomicBoolean = AtomicBoolean(false)

        /** 状态机是否已发「转场结束」（整段动作做完了：冻结 / 解冻 / 启动全结束）。 */
        val actionFinished: AtomicBoolean = AtomicBoolean(false)

        /**
         * 段一里「前台连续几次是目标」（中途变过就清零）。
         *
         * 只用于窗口 dump 读不到目标窗口时的兜底确认（[ModeTransitionWaitLogic.confirmTarget]）。
         */
        val foregroundHits: AtomicInteger = AtomicInteger(0)

        /** 「显示方向连续两次采样一致」的判定器（任务 90JD1，段一专用）。 */
        val rotationSampler: RotationStabilitySampler = RotationStabilitySampler()

        /** 本次转场的重力方向快照；null = 没拿到（不锁方向）。 */
        @Volatile
        var gravity: GravityRotation? = null

        /**
         * 没有重力样本时「冻结」用的方向（0–3，来自转场开始那一帧的 `Display.rotation`）。
         * null = 有重力样本（走 GRAVITY）或当时读不到。
         */
        @Volatile
        var freezeRotation: Int? = null

        /** 动作完成那一刻「遮罩已显示多少毫秒」；null = 还没完成。用于「动作完成但目标没来」的宽限判定。 */
        @Volatile
        var actionFinishedElapsed: Long? = null

        /** 已经为哪个「压在遮罩上面的应用包」重新抬过一次层（每个包只做一次，避免反复闪）。 */
        @Volatile
        var lastRaisedFor: String? = null

        /** 临时关闭系统窗口动画的守卫；null = 没动过系统设置。 */
        @Volatile
        var animGuard: AnimationGuard? = null

        /** 关动画的协程（收遮罩时要等它跑完再还原）。 */
        @Volatile
        var animGuardJob: Job? = null

        /** 前台轮询协程。 */
        @Volatile
        var poller: Job? = null

        /** 段一是 1.5 秒预算看门狗；段二是 20 秒死锁兜底看门狗。 */
        @Volatile
        var watchdog: Job? = null
    }

    /**
     * 把最新配置同步给连接层。
     *
     * 配置不全（PC 地址为空 / 端口非法）时**不抛异常**，只把状态置成中文可解释的 `Error`。
     */
    private suspend fun applySettings(settings: AppSettings) {
        val debug = settings.debug
        // 任务 26：告诉状态源「这台电脑以前连上过没有」。
        // 以前连上过 + 现在连不上（主机不通 / 电脑端没启动）→ 判「离线」而不是「错误」，
        // 这样「电脑关机」这种常态就不会被摆成一条要排错的错误横幅。
        PcStateProvider.setHadOnlineBefore(settings.lastOnlineAt != null)
        // Debug 的覆盖判断只在 PcStateProvider 里做，这里只负责把值递过去
        PcStateProvider.applyMockState(if (debug.enabled) debug.mockPcState else null)

        val config = ConnectionConfig(
            host = settings.pcHost.trim(),
            port = settings.pcWsPort,
            token = settings.authToken.trim(),
            // 总开关关掉时，子开关一律失效（任务书 §17.5）
            logWsMessages = debug.enabled && debug.logWsMessages
        )

        if (!config.isComplete) {
            PcStateProvider.reportConfigMissing()
            return
        }
        PcStateProvider.connect(config)
    }

    // ------------------------------------------------------------------
    // 侧边小条（任务 09：悬浮窗宿主的第一个消费者）
    // ------------------------------------------------------------------

    /**
     * 把侧边小条挂上去（只在前台服务里做）。
     *
     * 硬性要求 1：addView 只能在前台服务上下文或 Activity 前景期间触发。
     * [onCreate] 里已经调用过 startForegroundCompat()，服务处于前台，可以加窗口；
     * 绝不允许改到 BroadcastReceiver 或后台回调里。
     *
     * 顺序也是硬要求（台账第 55 条）：Live2D 是悬浮窗应用，它的窗口会跟小条抢层级。
     * 这里先加小条（早于桌搭启动），再由 [keepSidebarOnTop] 在进桌搭后把小条压回最上层。
     */
    private fun attachSidebar() {
        serviceScope.launch {
            // 任务 15：服务被重建时这条路径会**再走一遍**（同一个 id 的 show 是"先隐后显"，幂等）。
            // 但悬浮窗权限可能在这期间被用户收回，addView 会抛异常，所以整段必须兜住 ——
            // 小条挂不上只是少一个入口，绝不能让服务跟着崩。
            try {
                // 先读一次配置：小条位置存在 SettingsStore 里，没读出来就会退到默认位置
                settingsStore.load()
                withContext(Dispatchers.Main) {
                    SidebarOverlay.show(this@CoreService)
                }
                keepSidebarOnTop()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "挂侧边小条失败（服务继续运行，连接与状态机不受影响）", e)
                RingLog.warn(TAG, "侧边小条挂载失败：" + e.message)
            }
        }
    }

    /**
     * 进桌搭模式后把侧边小条重新压回最上层。
     *
     * 为什么需要：Live2D 的 FloatingViewerActivity 本身是悬浮窗应用，它 addView 比我们晚时
     * 会盖住小条；系统对同类型窗口就是按添加顺序叠放，没有公开的「置顶」API。
     * 做法是只读状态机（不改模式），看到进入 DESK 后延迟一小会儿（等 Live2D 的窗口真正出现），
     * 再 show 一次 —— 宿主的 show 对同 id 是「先隐后显」，等于把小条重新加到最上层。
     */
    private suspend fun keepSidebarOnTop() {
        ModeController.get(this).state
            .map { it.uiMode }
            .distinctUntilChanged()
            .collect { mode ->
                if (mode != UiMode.DESK) return@collect
                delay(SIDEBAR_RAISE_DELAY_MS)
                withContext(Dispatchers.Main) {
                    if (SidebarOverlay.isShowing(this@CoreService)) {
                        Log.i(TAG, "进入桌搭模式：重新把小条加到最上层（Live2D 的悬浮窗可能刚出现）")
                        SidebarOverlay.show(this@CoreService)
                    }
                }
            }
    }

    // ------------------------------------------------------------------
    // 常驻面板入口通知（任务 90JC）
    // ------------------------------------------------------------------

    /**
     * 服务收到「打开悬浮面板」动作（= 用户点了通知栏那条常驻通知）。
     *
     * 三条口径：
     * 1. **同一条路径**：这里只调 [FloatingPanelOverlay.show]，与左边缘热区轻点是同一个入口，
     *    再往下一层就是 `OverlayHost.show(面板 id, ...)`——**没有第二套窗口逻辑**；
     * 2. **不重复打开**：面板已经在显示时由 [PanelEntryLogic.openIfNeeded] 拦掉，
     *    连 `FloatingPanelOverlay.show` 都不会调（它内部也有一次 isShowing 短路，双保险）；
     * 3. **不崩**：show 内部对"没有悬浮窗权限 / addView 被拒"已经全部兜住，这里不加 try-catch
     *    只是为了不让异常被静默吞掉——真出问题要在日志里看得见。
     */
    private fun openPanelFromNotification() {
        val showing = FloatingPanelOverlay.isShowing(this)
        val decision = PanelEntryLogic.openIfNeeded(showing) {
            FloatingPanelOverlay.show(this, "点通知栏常驻通知")
        }
        Log.i(
            TAG,
            "通知点击：${decision.label}（面板 id=${FloatingPanelOverlay.ID}，点击前面板显示=$showing）"
        )
        DebugBus.emit { DebugEvent.OverlayEvent(FloatingPanelOverlay.ID, "通知点击 → ${decision.label}") }
    }

    // ------------------------------------------------------------------
    // 通知
    // ------------------------------------------------------------------

    /**
     * 建通知渠道。渠道已存在时重复创建不会报错，也不会重置用户改过的设置。
     */
    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * 进入前台。
     *
     * `POST_NOTIFICATIONS` 被拒时 `startForeground` 本身不会抛异常，只是通知不显示；
     * 但厂商 ROM / 后台限制有可能抛别的异常，这里全部兜住 —— 服务必须活着。
     */
    private fun startForegroundCompat() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground 失败，通知降级为静默（服务继续运行）", e)
        }
    }

    /**
     * 组装通知：文案全中文、来自 `strings.xml`，点一下回到主界面。
     */
    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            // 从通知进来复用已有页面，不叠新的 Activity
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_running_title))
            .setContentText(getString(R.string.notification_running_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setShowWhen(false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ 默认会为了省电延后显示前台通知，这里要求立刻显示
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    companion object {
        /** 日志 tag，排查时 `adb logcat -s CoreService WsClient`。 */
        const val TAG: String = "CoreService"

        /** 通知渠道 id，任务要求固定为 `desklink_core`。 */
        const val CHANNEL_ID: String = "desklink_core"

        /** 通知 id：只有一个常驻通知，固定值即可。 */
        const val NOTIFICATION_ID: Int = 1001

        /** 关机过渡页淡出结束后再多等的余量（毫秒），确保窗口真的消失再开始冻结。 */
        private const val SHUTDOWN_TRANSITION_MARGIN_MS: Long = 80L

        /** 等「系统窗口动画关闭 + 状态栏收起」的最长时间（毫秒）：root 卡住也不能把状态机拖死。 */
        private const val ANIM_GUARD_TIMEOUT_MS: Long = 2_500L



        /**
         * 进桌搭模式后等多久再重排小条（毫秒）。
         *
         * 500ms 取的是任务 07 实测「Live2D 悬浮窗出现」的量级；
         * 太早重排会被 Live2D 紧接着的 addView 再次盖住。
         */
        private const val SIDEBAR_RAISE_DELAY_MS: Long = 500L

        /**
         * 保活心跳日志的间隔（毫秒）：10 分钟一条（任务 15）。
         *
         * 灭屏 30 分钟回来时，数一下心跳条数就能判断中间有没有被杀过；
         * 它只是协程 delay，不拉起 CPU、不加 WakeLock、不是闹钟轮询。
         */
        private const val KEEP_ALIVE_HEARTBEAT_MS: Long = 10 * 60 * 1000L

        /**
         * 启动服务（幂等）。从 Activity 里调用即可，不需要 `bindService`。
         *
         * 用 `startForegroundService` 是因为 Android 8 以后后台服务必须在 5 秒内转前台；
         * minSdk 是 26，所以不需要再判断版本。
         */
        fun start(context: Context) {
            val intent = Intent(context, CoreService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                // 极少数 ROM 会在后台禁止启动前台服务；不让它把 App 带崩
                Log.e(TAG, "启动 CoreService 失败", e)
            }
        }
    }
}
