package com.mmmikuuu.desklink.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.mmmikuuu.desklink.ui.MainActivity
import com.mmmikuuu.desklink.ui.TransitionOverlay
import com.mmmikuuu.desklink.ui.TransitionRules
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.mode.UiMode
import com.mmmikuuu.desklink.net.ConnectionConfig
import com.mmmikuuu.desklink.net.PcSignal
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.overlay.FloatingPanelOverlay
import com.mmmikuuu.desklink.overlay.SidebarOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    private lateinit var settingsStore: SettingsStore

    /** 防止 `START_STICKY` 重复回调时起两套订阅。 */
    private var started = false

    override fun onCreate() {
        super.onCreate()
        // 先建渠道再 startForeground，顺序反了在 Android 8 上会没有通知
        createNotificationChannel()
        settingsStore = SettingsStore.get(this)
        // 必须在 5 秒内进入前台，否则系统直接 ANR + 杀服务
        startForegroundCompat()
        // 亮灭屏接收器**运行时注册**（任务 08 硬性要求 3：不许写进 Manifest）
        ScreenReceiver.register(this)
        attachSidebar()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // START_STICKY 重建时 intent 为 null，这里每次都要确保仍在前台
        startForegroundCompat()

        if (!started) {
            started = true
            // 状态机接线：电脑的 power 帧与链路通断 → ModeEvent
            serviceScope.launch { wirePcSignals() }
            serviceScope.launch {
                // 先读一次盘（内部在 Dispatchers.IO），再订阅后续变更
                settingsStore.load()
                settingsStore.settings.collect { settings -> applySettings(settings) }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.i(TAG, "CoreService 销毁：断开连接并取消协程")
        started = false
        // 先断开（内部投递到 IO 作用域执行），再取消本服务的协程
        PcStateProvider.disconnect()
        // 悬浮窗必须显式移除：窗口是 WindowManager 持有的，不会跟着 Service 一起消失（任务 09 / 10）
        // 先收面板再收小条：面板的收起逻辑里会把小条放回来，顺序反了会留下一个没有主人的小条
        FloatingPanelOverlay.hide(this, "服务销毁")
        SidebarOverlay.hide(this)
        ScreenReceiver.unregister(this)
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
            Log.i(TAG, "电脑信号 $signal → ${event.name}")
            controller.dispatch(event)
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

    /**
     * 把最新配置同步给连接层。
     *
     * 配置不全（PC 地址为空 / 端口非法）时**不抛异常**，只把状态置成中文可解释的 `Error`。
     */
    private suspend fun applySettings(settings: AppSettings) {
        val debug = settings.debug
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
            // 先读一次配置：小条位置存在 SettingsStore 里，没读出来就会退到默认位置
            settingsStore.load()
            withContext(Dispatchers.Main) {
                SidebarOverlay.show(this@CoreService)
            }
            keepSidebarOnTop()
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
