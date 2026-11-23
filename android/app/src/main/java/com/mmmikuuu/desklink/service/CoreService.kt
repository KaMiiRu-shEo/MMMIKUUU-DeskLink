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
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.mmmikuuu.desklink.core.RootShell
import com.mmmikuuu.desklink.ui.MainActivity
import com.mmmikuuu.desklink.ui.ModeTransitionOverlay
import com.mmmikuuu.desklink.ui.ModeTransitionTiming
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
import com.mmmikuuu.desklink.mode.ModeTransitionTarget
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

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

        // ⑤ 保活心跳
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
        // 任务 90I：转场遮罩也必须显式移除，否则服务销毁后全屏纯色会一直挂在屏幕上。
        transitionSession?.let { session ->
            session.dismissed.set(true)
            session.poller?.cancel()
            session.watchdog?.cancel()
            transitionSession = null
        }
        ModeTransitionOverlay.hideNow(this, "服务销毁")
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
    private suspend fun wireModeTransitions() {
        val controller = ModeController.get(this)
        Log.i(TAG, "开始监听模式切换转场信号（全屏遮罩）")
        controller.transition.collect { transition ->
            try {
                if (transition == null) {
                    // 动作完成只代表状态机不再阻塞；遮罩何时收起由前台命中 / 1.5 秒预算决定。
                    Log.i(TAG, "转场结束信号：状态机动作已完成，遮罩继续等前台命中或预算到期")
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
     * 收到「转场开始」：先挂全屏遮罩，再启动前台轮询 / 1.5 秒看门狗。
     *
     * 本方法运行在主线程；addView 与首帧确认都在这里发起。
     */
    private fun startModeTransition(transition: ModeTransition) {
        Log.i(
            TAG,
            "收到转场开始信号：id=${transition.id}，事件=${transition.eventName}，目标=${transition.target}"
        )
        transitionSession?.let { previous ->
            previous.dismissed.set(true)
            previous.poller?.cancel()
            previous.watchdog?.cancel()
            transitionSession = null
            Log.i(TAG, "旧的转场会话被新信号顶替：id=${previous.transition.id}")
        }

        val reduceMotion = settingsStore.settings.value.appearance.reduceMotion
        val targetPackage = resolveTransitionTarget(transition.target)
        val controller = ModeController.get(this)
        val shown = try {
            // 任务 90IA：目标模式显式传进去（标题按它选），遮罩内部不再反查状态机
            ModeTransitionOverlay.show(this, transition.target) {
                // 首帧已绘制才回执；状态机收到后才执行 startActivity / goHome
                controller.notifyTransitionReady(transition.id, true)
            }
        } catch (e: Exception) {
            Log.e(TAG, "显示模式转场遮罩失败（改走无遮罩路径）", e)
            false
        }
        if (!shown) {
            // 没有悬浮窗权限 / addView 被拒：立即放行，不让状态机白等 500ms
            controller.notifyTransitionReady(transition.id, false)
            return
        }

        val session = TransitionSession(
            transition = transition,
            targetPackage = targetPackage,
            reduceMotion = reduceMotion,
            shownAtElapsed = SystemClock.elapsedRealtime()
        )
        transitionSession = session
        val pollWindow = ModeTransitionTiming.pollWindowMs(reduceMotion)
        val fadeMs = if (reduceMotion) 0L else ModeTransitionTiming.FADE_OUT_MS
        Log.i(
            TAG,
            "转场遮罩已显示：目标=${targetPackage ?: "未解析到（只等超时）"}，" +
                "reduceMotion=$reduceMotion，轮询窗口=${pollWindow}ms + 淡出=${fadeMs}ms = " +
                "${pollWindow + fadeMs}ms"
        )

        // 看门狗与轮询拆成两个协程：即使某次 dumpsys 卡住，看门狗仍能按时开始淡出。
        session.watchdog = serviceScope.launch {
            delay(pollWindow)
            dismissModeTransition(session, "前台轮询窗口到期（${pollWindow}ms）")
        }
        session.poller = serviceScope.launch { pollForeground(session) }
    }

    /** 把「等谁」翻译成包名；解析不到时返回 null（只等超时，不猜）。 */
    private fun resolveTransitionTarget(target: ModeTransitionTarget): String? {
        val settings = settingsStore.settings.value
        return when (target) {
            ModeTransitionTarget.CONSOLE -> packageName

            ModeTransitionTarget.LAUNCHER -> resolveLauncherPackage()

            ModeTransitionTarget.DESK_FOREGROUND -> {
                val setup = settings.deskSetup
                val foreground = setup.foregroundApp?.trim()?.takeIf { it.isNotEmpty() }
                val background = setup.backgroundApps.firstOrNull { it.isNotBlank() }?.trim()
                val resolved = foreground ?: background ?: packageName
                Log.i(
                    TAG,
                    "转场目标：桌搭前台=$resolved（配置前台=${foreground ?: "无"}，" +
                        "后台候选=${background ?: "无"}）"
                )
                resolved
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
     * 轮询前台，直到命中目标应用或轮询窗口到期。
     *
     * 每次探测本身可能要几百毫秒，所以 [ModeTransitionTiming.POLL_INTERVAL_MS] 是
     * 「两次探测之间的最小间隔」而不是硬节拍；真正的 1.5 秒上限由看门狗保证。
     */
    private suspend fun pollForeground(session: TransitionSession) {
        var attempts = 0
        val window = ModeTransitionTiming.pollWindowMs(session.reduceMotion)
        while (!session.dismissed.get() && transitionSession === session) {
            val elapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
            if (elapsed >= window) return

            attempts += 1
            val probeStarted = SystemClock.elapsedRealtime()
            val foreground = probeForegroundPackage()
            val probeMs = SystemClock.elapsedRealtime() - probeStarted
            Log.i(
                TAG,
                "转场前台探测 #$attempts：${foreground ?: "未识别"}" +
                    "（用时 ${probeMs}ms，遮罩已显示 ${SystemClock.elapsedRealtime() - session.shownAtElapsed}ms）"
            )
            if (foreground != null && foreground == session.targetPackage) {
                dismissModeTransition(session, "目标 ${session.targetPackage} 已到前台（第 $attempts 次探测）")
                return
            }

            val remaining = window - (SystemClock.elapsedRealtime() - session.shownAtElapsed)
            if (remaining <= 0L) return
            delay(min(ModeTransitionTiming.POLL_INTERVAL_MS, remaining))
        }
    }

    /**
     * 读当前前台包名：先 `dumpsys activity activities`，命令成功但没解析到再退回 window。
     *
     * 两次都失败返回 null；调用方会一直轮询到超时，不会因为一次读不到就提前收起。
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

        val window = try {
            RootShell.exec("dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' | head -n 2")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "转场前台探测（window）异常：${e.message}")
            return null
        }
        return ModeTransitionTiming.parseForegroundPackage(window.stdout)
    }

    /**
     * 开始收起遮罩：同一个会话只执行一次；先取消轮询/看门狗，再按 reduceMotion 决定淡出还是直除。
     */
    private fun dismissModeTransition(session: TransitionSession, reason: String) {
        if (transitionSession !== session) return
        if (!session.dismissed.compareAndSet(false, true)) return
        session.poller?.cancel()
        session.watchdog?.cancel()

        val elapsed = SystemClock.elapsedRealtime() - session.shownAtElapsed
        Log.i(
            TAG,
            "转场遮罩开始收起：$reason；已显示 ${elapsed}ms，目标=${session.targetPackage ?: "未解析"}"
        )
        serviceScope.launch(Dispatchers.Main.immediate) {
            try {
                ModeTransitionOverlay.dismiss(session.reduceMotion) {
                    val total = SystemClock.elapsedRealtime() - session.shownAtElapsed
                    Log.i(
                        TAG,
                        "转场遮罩已移除：从显示到移除 ${total}ms（预算 " +
                            "${ModeTransitionTiming.TOTAL_BUDGET_MS}ms，reduceMotion=${session.reduceMotion}）"
                    )
                    if (total > ModeTransitionTiming.TOTAL_BUDGET_MS) {
                        Log.w(
                            TAG,
                            "转场遮罩超过 1.5 秒预算：${total}ms（主线程繁忙或 root 探测过慢；请查上面的探测日志）"
                        )
                    }
                    if (transitionSession === session) transitionSession = null
                }
            } catch (e: Exception) {
                Log.e(TAG, "收起模式转场遮罩失败，强制移除", e)
                ModeTransitionOverlay.hideNow(this@CoreService, "收起异常兜底")
                if (transitionSession === session) transitionSession = null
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
        /** 是否已经开始收起（看门狗与命中可能同时到达）。 */
        val dismissed: AtomicBoolean = AtomicBoolean(false)

        /** 前台轮询协程。 */
        @Volatile
        var poller: Job? = null

        /** 1.5 秒预算看门狗。 */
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
