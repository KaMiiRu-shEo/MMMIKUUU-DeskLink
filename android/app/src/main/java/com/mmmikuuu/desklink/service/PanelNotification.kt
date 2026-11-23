package com.mmmikuuu.desklink.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「面板入口」常驻通知（任务 90JC）。
 *
 * ### 为什么要有它
 * 90JB 把**可见小条**取消后，入口只剩一条看不见的左边缘热区。90JB / 90JB1 的真机记录里，
 * 手势导航下热区滑动会被系统的返回手势抢走（只到三键导航才好用）。也就是说：只要那套边缘手势
 * 失灵，用户就**没有任何入口**。这条通知是**不依赖任何手势**的保底入口——点一下就开悬浮面板。
 *
 * ### 三条硬约束（违反任何一条都算返工）
 * 1. **id 绝不复用**：前台服务保活通知是 [CoreService.NOTIFICATION_ID]（1001），本通知是
 *    [NOTIFICATION_ID]（1004）。两条同时存在、各自取消，[hide] 永远不碰 1001；
 * 2. **低优先级 + 静默**：渠道 [CHANNEL_IMPORTANCE]（= `IMPORTANCE_LOW`）+ `setSilent(true)`，
 *    不响、不振动、不横幅；开机也不会"叮"一下；
 * 3. **没有通知权限也不许出事**：`POST_NOTIFICATIONS` 被拒时 [show] 直接返回 false 并记日志，
 *    服务照常跑、热区照常能开面板——**不崩、不循环弹权限框、不关服务**。
 *
 * ### 点击行为
 * 通知的 `PendingIntent` 打回 [CoreService] 并处一条 [ACTION_OPEN_PANEL] 动作；
 * 服务收到后走 [com.mmmikuuu.desklink.overlay.FloatingPanelOverlay.show]（与热区轻点**同一条路径**），
 * 面板已经在显示时**不重复打开**（判定见 [PanelEntryLogic.decideOpen]）。
 */
object PanelNotification {

    /** 日志 tag：`adb logcat -s PanelNotification`。 */
    const val TAG: String = "PanelNotification"

    /**
     * 通知渠道 id。
     *
     * 刻意与前台服务的 `desklink_core`、亮屏兜底通知的 `desklink_panel` 都不同：
     * 三个渠道各自独立，用户单独关掉哪一个都不影响另外两个。
     */
    const val CHANNEL_ID: String = "desklink_panel_entry"

    /**
     * 常驻面板入口通知的 id。
     *
     * **必须**与 [CoreService.NOTIFICATION_ID]（1001）不同：同 id 会把前台服务的保活通知顶掉，
     * 服务就"没有前台通知"了。1002 / 1003 已被 `PanelLauncher` 占用（亮屏兜底 + 全屏通知引导）。
     */
    const val NOTIFICATION_ID: Int = 1004

    /** 点击通知时发给服务的动作：打开悬浮面板。 */
    const val ACTION_OPEN_PANEL: String = "com.mmmikuuu.desklink.service.action.OPEN_PANEL"

    /** 点击通知的 `PendingIntent` 请求码（与前台服务那条通知的请求码 0 不同，互不覆盖）。 */
    private const val REQUEST_OPEN_PANEL: Int = 3001

    /**
     * 渠道重要性 = `NotificationManager.IMPORTANCE_LOW`（无声、不横幅）。
     *
     * 用 [NotificationManager.IMPORTANCE_LOW] 而不是写字面量 2：以后要复核"到底是不是 LOW"
     * 只需要看这一行；单测 `channelImportance_isLow` 会断言它等于系统常量且低于 DEFAULT。
     */
    val CHANNEL_IMPORTANCE: Int = NotificationManager.IMPORTANCE_LOW

    /**
     * 「权限问过没有」的落盘位置（独立 SharedPreferences，**不进** AppSettings、不改 schema）。
     *
     * 与 `PanelLauncher` 共用同一个文件，只是 key 不同；读写在 IO 线程完成。
     */
    private const val FLAGS_PREFS: String = "desklink_flags"
    private const val KEY_PERMISSION_ASKED: String = "panel_notification_permission_asked"

    /** 渠道只需要建一次；建过就跳过（重复创建不会重置用户设置，但没必要每次都走 binder）。 */
    @Volatile
    private var channelReady: Boolean = false

    // ------------------------------------------------------------------
    // 通知的发布 / 取消
    // ------------------------------------------------------------------

    /**
     * 发布（或刷新）常驻面板入口通知。
     *
     * 幂等：同一个 id 反复调用只会更新同一条通知，不会出现两条。
     * 服务每次 `onCreate` / `onStartCommand` 都会调它，所以"服务被系统重建后通知还在"。
     *
     * @return true = 已交给通知栏；false = 没权限 / 拿不到 NotificationManager / 发送异常（**都不崩**）
     */
    @SuppressLint("MissingPermission")
    fun show(context: Context): Boolean {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            Log.e(TAG, "拿不到 NotificationManager，常驻通知发不出去（服务继续运行）")
            return false
        }
        // 渠道先建：Android 8+ 没有渠道的通知会被系统直接丢掉
        ensureChannel(app, manager)

        // ① 三道闸门：运行时权限 / 应用级通知总开关 / 渠道是否被关。
        //    任务 90JC 补强（2026-11-23 使用者反馈"通知设置里可以把这个渠道关掉"）：
        //    光判权限不够——权限在、但用户在设置里把通知或这个渠道关了时，
        //    notify() 不报错也不显示，日志却会说"已发布"，查起来会以为是自己没发。
        //    渠道 importance=NONE 就是"用户关掉了这个渠道"的权威标志。
        val channel = manager.getNotificationChannel(CHANNEL_ID)
        val channelDisabled = channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE
        val block = PanelEntryLogic.blockReason(
            hasPermission = hasNotificationPermission(app),
            notificationsEnabled = manager.areNotificationsEnabled(),
            channelDisabled = channelDisabled
        )
        if (block != null) {
            val hint = app.getString(R.string.panel_entry_permission_denied)
            Log.w(TAG, "本次不发常驻通知：${block.label}；$hint")
            DebugBus.emit { DebugEvent.Error(TAG, block.label) }
            return false
        }

        // ② 发送：postSafely 内部 try-catch，SecurityException / 厂商 ROM 的怪异常都不许冒出来
        val posted = PanelEntryLogic.postSafely(true) {
            manager.notify(NOTIFICATION_ID, buildNotification(app))
            true
        }
        if (posted) {
            Log.i(
                TAG,
                "常驻面板入口通知已发布：id=$NOTIFICATION_ID（前台服务保活通知是 " +
                    CoreService.NOTIFICATION_ID + "，两条互不影响）"
            )
        } else {
            Log.e(TAG, "常驻通知发送失败（服务继续运行，热区入口仍然可用）")
            DebugBus.emit { DebugEvent.Error(TAG, "常驻通知发送失败") }
        }
        return posted
    }

    /**
     * 取消常驻面板入口通知。
     *
     * **只**取消 [NOTIFICATION_ID]：前台服务那条保活通知（[CoreService.NOTIFICATION_ID]）
     * 由 `stopForeground` / 服务自身生命周期管，这里**一个字都不许碰**。
     */
    fun hide(context: Context) {
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            Log.e(TAG, "拿不到 NotificationManager，常驻通知取消不了（服务销毁流程继续）")
            return
        }
        try {
            manager.cancel(NOTIFICATION_ID)
            Log.i(
                TAG,
                "常驻面板入口通知已取消：id=$NOTIFICATION_ID（未动前台服务的 " +
                    CoreService.NOTIFICATION_ID + "）"
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "取消常驻通知被拒：${e.message}", e)
        } catch (e: Exception) {
            Log.e(TAG, "取消常驻通知失败：${e.message}", e)
        }
    }

    // ------------------------------------------------------------------
    // 服务收到的动作
    // ------------------------------------------------------------------

    /** 这个 Intent 是不是"点通知开面板"——服务用它区分**普通启动**与**点击通知**。 */
    fun isOpenPanelAction(intent: Intent?): Boolean = intent?.action == ACTION_OPEN_PANEL

    /** 当前是否已拿到 `POST_NOTIFICATIONS`（Android 13 以下安装即有）。 */
    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    // ------------------------------------------------------------------
    // 权限申请（Android 13+）
    // ------------------------------------------------------------------

    /**
     * 首次启动且没授权时，问一次通知权限。**只问一次**（落盘标记）。
     *
     * 为什么需要额外一个 Activity：`requestPermissions` 只有 Activity 能调，Service 调不了。
     * 所以这里拉起一个**完全透明、没有任何界面、请求完立刻 finish** 的
     * [PanelNotificationPermissionActivity]；拒绝时它只写日志，App 不崩、服务不退出。
     *
     * 读 SharedPreferences 是磁盘 IO，所以本函数**只能在 IO 线程调用**（调用方是
     * `CoreService.serviceScope`）；拉起 Activity 的那一下切回主线程。
     */
    suspend fun requestPermissionIfNeeded(context: Context) {
        val app = context.applicationContext
        try {
            if (hasNotificationPermission(app)) {
                Log.i(TAG, "通知权限已授予，不需要再申请")
                return
            }
            val askedBefore = withContext(Dispatchers.IO) {
                flagsPrefs(app).getBoolean(KEY_PERMISSION_ASKED, false)
            }
            if (askedBefore) {
                Log.i(TAG, "通知权限以前问过一次且没给：本次不再打扰（热区入口仍然可用）")
                return
            }

            val launched = withContext(Dispatchers.Main.immediate) { startPermissionActivity(app) }
            if (!launched) {
                // 启动不了（后台启动 Activity 被拦）：**不写标记**，下次服务重建再试一次。
                // 注意：这里没有任何弹窗，所以"再试"不会变成反复弹权限框。
                Log.w(TAG, "通知权限的申请页没能拉起（多半被后台启动限制拦住）；本次不写'已问过'标记")
                return
            }
            val saved = withContext(Dispatchers.IO) {
                flagsPrefs(app).edit().putBoolean(KEY_PERMISSION_ASKED, true).commit()
            }
            if (saved) {
                Log.i(TAG, "已拉起通知权限申请页，并记下'问过一次'（此后不再主动弹）")
            } else {
                Log.w(TAG, "'问过一次'的标记没写成功（下次服务重建可能再问一次，不影响功能）")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 服务是常驻进程：这里漏出去的异常会让整个 App 崩掉，所以必须兜住
            Log.e(TAG, "申请通知权限的流程异常（服务与热区入口不受影响）：${e.message}", e)
        }
    }

    /** 临时 SharedPreferences（只存"问过没有"一个布尔值）。 */
    private fun flagsPrefs(app: Context) = app.getSharedPreferences(FLAGS_PREFS, Context.MODE_PRIVATE)

    /** 拉起那个只在申请权限时存在一秒的透明 Activity。返回 true = 调用没抛异常。 */
    private fun startPermissionActivity(app: Context): Boolean {
        return try {
            val intent = Intent(app, PanelNotificationPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            app.startActivity(intent)
            Log.i(TAG, "已请求通知权限（POST_NOTIFICATIONS）：拒绝也不影响服务与左边缘热区入口")
            true
        } catch (e: Exception) {
            Log.e(TAG, "拉起通知权限申请页失败：${e.message}", e)
            false
        }
    }

    // ------------------------------------------------------------------
    // 通知的构造
    // ------------------------------------------------------------------

    /**
     * 渠道：**低优先级**（无声、不横幅），名字与说明都是中文、进 `strings.xml`。
     *
     * 说明一句：渠道一旦创建，系统只允许改"名字/说明"，重要性由用户自己改。
     * 所以这里的重要性必须一次就对。
     */
    private fun ensureChannel(app: Context, manager: NotificationManager) {
        if (channelReady) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            app.getString(R.string.panel_entry_channel_name),
            CHANNEL_IMPORTANCE
        ).apply {
            description = app.getString(R.string.panel_entry_channel_description)
            // 三重保险：低优先级本身就不响，这里再把声音/振动/呼吸灯明确关掉
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        channelReady = true
    }

    /**
     * 组装常驻通知：`setOngoing(true)`（滑不掉）、`setSilent(true)`（静默），
     * 点一下把 [ACTION_OPEN_PANEL] 发给 [CoreService]。
     *
     * 为什么用 [NotificationCompat.Builder] 而不是 framework 的 `Notification.Builder`：
     * **`setSilent(true)` 只有 NotificationCompat 有**（已用 javap 核对 android-34 的
     * `android.app.Notification$Builder`：它只有 setSound / setVibrate / setDefaults，没有 setSilent）。
     * androidx.core 本来就在依赖树里（`MainActivity` 已在用 `androidx.core.view.WindowCompat`），
     * 这里没有新增任何依赖。
     */
    private fun buildNotification(app: Context): Notification {
        val openIntent = Intent(app, CoreService::class.java).apply {
            action = ACTION_OPEN_PANEL
        }
        // Android 12+ 必须显式指定可变性：这里内容和目标都固定，用 IMMUTABLE 最安全。
        //
        // 用 getForegroundService 而不是 getService：目标服务本来就是**前台服务**
        // （dataSync 类型的 CoreService）。Android 12 起对"从通知直接 startService"有后台启动限制，
        // 走前台服务通道既符合系统要求，也不会在极端情况（服务被系统杀掉、通知还挂着）下抛
        // BackgroundServiceStartNotAllowedException。它要求服务在被拉起后 5 秒内 startForeground——
        // CoreService.onStartCommand 第一行就是 startForegroundCompat()，满足。
        val pending = PendingIntent.getForegroundService(
            app,
            REQUEST_OPEN_PANEL,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(app, CHANNEL_ID)
            .setContentTitle(app.getString(R.string.panel_entry_title))
            .setContentText(app.getString(R.string.panel_entry_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pending)
            // 常驻：用户滑不掉；服务停止时由 hide() 主动取消
            .setOngoing(true)
            // 静默：不响、不振动、不亮呼吸灯（与渠道的 IMPORTANCE_LOW 一起构成双保险）
            .setSilent(true)
            // 同一条通知反复发布（服务重建/重复回调）时不重新响一遍
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            // 兼容层：Android 8 以下没有渠道，优先级就是"不响"的依据（本工程 minSdk 26，纯兜底）
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }
}

/**
 * 常驻通知发不出去的原因（纯逻辑，可 JVM 单测）。
 *
 * 前两种由系统权限/总开关决定，第三种是使用者单独关掉「面板入口」渠道——
 * 三种都**不会抛异常**，只能靠日志说清楚。
 */
internal enum class PanelNotifyBlock(val label: String) {

    /** Android 13+ 没给 `POST_NOTIFICATIONS`。 */
    NO_PERMISSION("通知权限未授予"),

    /** 应用级"允许通知"被关掉。 */
    NOTIFICATIONS_DISABLED("本应用的通知总开关被关掉"),

    /** 单独把「面板入口」这个渠道关掉了（设置里那个开关）。 */
    CHANNEL_DISABLED("渠道「面板入口」被关掉")
}

/**
 * 点击常驻通知之后，服务该怎么处理（纯逻辑，可 JVM 单测）。
 *
 * 之所以把判定单独拎出来：这是本任务唯一"值得测"的行为——
 * **面板已经在显示时再点通知，不许再 show 一次**（那会重建窗口、闪一下、还多一次轮询）。
 */
internal enum class PanelOpenDecision(val label: String) {

    /** 面板没在显示：可以打开。 */
    OPEN("打开面板"),

    /** 面板已经在显示：忽略本次点击。 */
    SKIP_ALREADY_SHOWING("面板已在显示，不重复打开")
}

/**
 * 面板入口的纯逻辑（不碰 Android API，JVM 单测直接调）。
 *
 * 覆盖任务卡验收第 ③④ 条：
 * - [openIfNeeded] —— 面板已显示时**不调用** open，保证"重复点击不重复 show"；
 * - [notificationAllowed] / [postSafely] —— 权限被拒时返回 false 而不是抛异常，
 *   也就是"权限被拒的分支不崩"。
 */
internal object PanelEntryLogic {

    /** 面板在显示吗？在 → 跳过；不在 → 打开。 */
    fun decideOpen(panelShowing: Boolean): PanelOpenDecision =
        if (panelShowing) PanelOpenDecision.SKIP_ALREADY_SHOWING else PanelOpenDecision.OPEN

    /**
     * 生产代码走这一条：只有判定为 [PanelOpenDecision.OPEN] 时才真正调 open。
     *
     * @return 本次的判定结果（调用方用它写日志 / Debug 事件）
     */
    fun openIfNeeded(panelShowing: Boolean, open: () -> Unit): PanelOpenDecision {
        val decision = decideOpen(panelShowing)
        if (decision == PanelOpenDecision.OPEN) {
            open()
        }
        return decision
    }

    /** 通知能不能发：只有"有权限"这一种情况为 true。 */
    fun notificationAllowed(hasPermission: Boolean): Boolean = hasPermission

    /**
     * 为什么发不出去（纯逻辑，JVM 单测直接调）。
     *
     * 三种原因**互相独立**，判断顺序也是用户排查的顺序：
     * 1. 运行时权限没给（Android 13+）；
     * 2. 应用级通知总开关被关（设置 → 通知 → 允许通知）；
     * 3. 单独把「面板入口」这个渠道关了（设置 → 通知 → MMMIKUUU → 面板入口）。
     *
     * 第 2、3 种**系统不会报错、也不会显示**，所以必须由我们自己说清楚，
     * 否则日志里那句"已发布"会误导排查（2026-11-23 反馈）。
     *
     * @return null = 可以发；否则是第一条拦路的原因
     */
    fun blockReason(
        hasPermission: Boolean,
        notificationsEnabled: Boolean,
        channelDisabled: Boolean
    ): PanelNotifyBlock? {
        if (!hasPermission) return PanelNotifyBlock.NO_PERMISSION
        if (!notificationsEnabled) return PanelNotifyBlock.NOTIFICATIONS_DISABLED
        if (channelDisabled) return PanelNotifyBlock.CHANNEL_DISABLED
        return null
    }

    /**
     * 安全发送：没权限直接 false；发送过程抛任何异常也**吞掉并返回 false**。
     *
     * 这就是"权限被拒 / 厂商 ROM 抛 SecurityException 时不崩"的可测分支：
     * 服务拿到 false 只会记日志，不会中断任何其它逻辑。
     */
    fun postSafely(hasPermission: Boolean, post: () -> Boolean): Boolean {
        if (!notificationAllowed(hasPermission)) return false
        return try {
            post()
        } catch (e: Exception) {
            false
        }
    }

    /** 要不要弹权限框：没授权**且**以前没问过，才问（避免反复弹）。 */
    fun shouldRequestPermission(hasPermission: Boolean, askedBefore: Boolean): Boolean =
        !hasPermission && !askedBefore
}

/**
 * 只用来申请 `POST_NOTIFICATIONS` 的**无界面** Activity（任务 90JC）。
 *
 * - Service 里调不了 `requestPermissions`，所以必须借一个 Activity；
 * - 主题是透明的（`Theme.Translucent.NoTitleBar`），屏幕上只会出现系统权限框，看不到本应用页面；
 * - 不管授予、拒绝、还是系统根本不给弹，都**立刻 finish()**，不留在最近任务里；
 * - 拒绝只写日志（+ 一条 Debug 事件），**不阻塞服务、不影响热区入口、不再弹第二次**。
 */
class PanelNotificationPermissionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Android 13 以下：安装即授予，不需要运行时权限
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Log.i(PanelNotification.TAG, "系统低于 Android 13，通知不需要运行时权限，直接结束权限页")
            finish()
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            Log.i(PanelNotification.TAG, "通知权限已授予，直接结束权限页")
            finish()
            return
        }

        try {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                PERMISSION_REQUEST_CODE
            )
        } catch (e: Exception) {
            // 弹不出来（ROM 限制）也不能崩：退出权限页，让服务照常跑
            Log.e(PanelNotification.TAG, "弹出通知权限请求失败：${e.message}", e)
            finish()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_REQUEST_CODE) {
            finish()
            return
        }

        val granted = grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (granted) {
            Log.i(PanelNotification.TAG, "通知权限已授予：常驻面板入口通知会正常显示")
            // 立刻补发一次（渠道已经在 show() 里建好；这里只补 notify）
            PanelNotification.show(applicationContext)
        } else {
            val hint = getString(R.string.panel_entry_permission_denied)
            Log.w(PanelNotification.TAG, "通知权限被拒：$hint")
            // 控制台 /ui 目前没有"手机端提示"字段（见 90JC 报告 §五），
            // 所以除了日志，只发一条 Debug 事件，供 Debug 页查看。
            DebugBus.emit { DebugEvent.Error(PanelNotification.TAG, hint) }
        }
        finish()
    }

    private companion object {
        /** 权限请求码（只在本 Activity 内使用，不会与别的模块冲突）。 */
        const val PERMISSION_REQUEST_CODE: Int = 41
    }
}
