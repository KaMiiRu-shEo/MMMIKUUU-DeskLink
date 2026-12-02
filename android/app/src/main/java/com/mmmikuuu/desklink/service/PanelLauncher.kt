package com.mmmikuuu.desklink.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.mmmikuuu.desklink.ui.MainActivity
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.mode.PanelMethod
import com.mmmikuuu.desklink.mode.PanelOutcome
import com.mmmikuuu.desklink.net.Protocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 「亮屏弹面板」的两条路径（任务 08 第 3 条、FEASIBILITY F-04 / F-20）。
 *
 * ### 为什么需要两条
 * Android 10+ 限制**后台启动 Activity**：服务（哪怕在前台）里 `startActivity` 也常常被拦。
 * 而且被拦时**不抛异常**（静默失败），只看返回值根本发现不了。
 *
 * 所以判定方式是「等一小会儿，再看这块主面板还在不在」：
 * 用 [MainActivity.presence]（弱引用 + `isFinishing` / `isDestroyed`）判断实例是否还活着，
 * 再由纯函数 [classifyLaunch] 给出三态结论（任务 90JQ 修正了旧判据的熄屏误判）。
 *
 * 历史（任务 08 的旧判据，**已废弃**）：以前只看 [MainActivity.isForeground]——
 * 等 [Protocol.PANEL_LAUNCH_TIMEOUT] 还没到前台就认定被系统拦。屏幕熄着时主面板永远不会
 * `onResume`，这条判据**必然误判**，而且会把「自己的收尾逻辑刚把面板放行」也写成「系统拦了」。
 *
 * 兜底路径是**全屏 Intent 通知**（`setFullScreenIntent`）：
 * - Android 14 起 `USE_FULL_SCREEN_INTENT` 不再默认授予非通话/闹钟类应用，
 *   `NotificationManager.canUseFullScreenIntent()` 会返回 false；
 * - 这时系统只显示一条普通通知（点一下仍能进面板），同时给用户**一次性中文引导**。
 */
object PanelLauncher {

    /** 日志 tag：`adb logcat -s PanelLauncher`。 */
    const val TAG: String = "PanelLauncher"

    /** 面板兜底通知的渠道 id。 */
    const val PANEL_CHANNEL_ID: String = "desklink_panel"

    /** 面板兜底通知的 id。 */
    const val PANEL_NOTIFICATION_ID: Int = 1002

    /** 「全屏通知未授权」一次性引导的 id。 */
    const val GUIDE_NOTIFICATION_ID: Int = 1003

    /** `PendingIntent` 的 requestCode（两个通知要不同，否则会互相覆盖）。 */
    private const val REQUEST_PANEL = 2001
    private const val REQUEST_GUIDE = 2002

    /** 「一次性引导是否已给过」的落盘位置（独立 SharedPreferences，不进 AppSettings，不改 schema）。 */
    private const val FLAGS_PREFS: String = "desklink_flags"
    private const val KEY_FULL_SCREEN_GUIDE_SHOWN: String = "full_screen_intent_guide_shown"

    /**
     * 弹面板：先试 `startActivity`，真的没拉起来才发全屏 Intent 通知。
     *
     * 调用方是 [com.mmmikuuu.desklink.mode.ModeController]，运行在 IO 线程上；
     * 只有 `startActivity` 那一下切到主线程。
     *
     * ### 任务 90JQ：判据从「到前台了吗」改成三态
     *
     * 旧判据是「等 1200ms，看 [MainActivity.isForeground] 有没有变 true」，屏幕熄着时**必然误判**
     * （熄屏时主面板一起就 `onStop`，永远不会 `onResume` 到前台），而且会被我们自己的收尾逻辑触发。
     * 现在改看「这块 Activity 还活着没有」，三态见 [classifyLaunch]：
     *
     * - [LaunchVerdict.SHOWN]：到前台了 → 成功；
     * - [LaunchVerdict.ALIVE_NOT_VISIBLE]：实例在、没在收尾，只是当前不可见（屏幕熄着 / 刚被自己的
     *   收尾逻辑放行）→ **不发通知**，只记日志。返回的仍是 [PanelMethod.ACTIVITY]，
     *   因为「面板确实起来了」，下游的落点与熄屏语义**一个字都不改**；
     * - [LaunchVerdict.BLOCKED]：实例不存在 / 已 finish / 系统明确拒绝 → 才发兜底通知。
     */
    suspend fun showPanel(context: Context): PanelOutcome {
        val app = context.applicationContext

        // 探针：启动前把当时能拿到的信号原样写进日志（量测与现场排查都靠这一行）。
        val presenceBefore = MainActivity.presence()
        Log.i(
            TAG,
            "探针（启动前）：isForeground=${MainActivity.isForeground}；${presenceBefore.describe()}"
        )

        // 已经在真前台、且实例确实还活着 → 不需要再启动一次。
        // 任务 90JQ：这里不能只看 isForeground —— 它是进程内静态标志，可能残留（屏幕熄着时尤其不可信），
        // 必须同时确认「实例在、没在收尾」，否则会把一块已经不存在/正在退场的面板当成「已在前台」。
        if (MainActivity.isForeground && presenceBefore.alive) {
            Log.i(TAG, "主界面已经在前台（实例在、未收尾），不需要再启动一次")
            return PanelOutcome(PanelMethod.ACTIVITY, "主界面已在前台")
        }

        val timeoutMs = Protocol.PANEL_LAUNCH_TIMEOUT.inWholeMilliseconds
        val startError = startActivity(app)
        if (startError == null) {
            // 给系统一点时间把 Activity 拉起来，再判断这块面板到底还在不在
            delay(Protocol.PANEL_LAUNCH_TIMEOUT)
            val presenceAfter = MainActivity.presence()
            Log.i(
                TAG,
                "探针（${timeoutMs}ms 后）：isForeground=${MainActivity.isForeground}；${presenceAfter.describe()}"
            )
            val verdict = classifyLaunch(
                startRejected = false,
                foreground = MainActivity.isForeground,
                instanceExists = presenceAfter.exists,
                instanceFinishing = presenceAfter.finishing,
                instanceDestroyed = presenceAfter.destroyed
            )
            if (verdict == LaunchVerdict.SHOWN) {
                Log.i(TAG, "启动主界面成功：${timeoutMs}ms 内已进入前台")
                return PanelOutcome(PanelMethod.ACTIVITY, "startActivity 成功，${timeoutMs}ms 内已到前台")
            }
            if (!shouldPostFallbackNotification(verdict)) {
                // 屏幕熄着时就是这一态：系统放行了、Activity 也起来了，只是没有可见窗口 → 不会 onResume。
                // 这条**绝不能**再写成「被系统拦」——它是 90JP 排查时最大的误导源。
                Log.i(
                    TAG,
                    "面板已拉起但当前不可见（屏幕熄灭或已被本应用收尾），不发兜底通知：" +
                        "isForeground=${MainActivity.isForeground}；${presenceAfter.describe()}"
                )
                return PanelOutcome(
                    PanelMethod.ACTIVITY,
                    "面板已拉起但当前不可见（屏幕熄灭或已被本应用收尾），不发兜底通知"
                )
            }
            Log.w(
                TAG,
                "startActivity 没有抛异常，但 ${timeoutMs}ms 后主面板实例已不在（已收尾/已销毁）" +
                    "→ 判定被后台启动限制拦截；${presenceAfter.describe()}"
            )
        }

        val reason = startError
            ?: "startActivity 被系统静默拦截（${timeoutMs}ms 后主面板实例已不在）"
        return postFullScreenNotification(app, reason)
    }

    /**
     * 给「全屏通知未授权」的一次性中文引导（F-20：设置页给一次性引导）。
     *
     * 设置页要到任务 12 才有，这里先把引导做成一条通知：
     * 点一下直接跳到本应用的**通知设置页**，把「全屏通知」打开即可。
     * 用独立 SharedPreferences 记「已经给过」，保证只打扰一次。
     */
    fun showFullScreenIntentGuide(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(FLAGS_PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_FULL_SCREEN_GUIDE_SHOWN, false)) {
            Log.i(TAG, "全屏通知的一次性引导已经给过，本次不再打扰")
            return
        }

        val manager = app.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            Log.e(TAG, "拿不到 NotificationManager，全屏通知引导发不出去")
            return
        }
        prefs.edit().putBoolean(KEY_FULL_SCREEN_GUIDE_SHOWN, true).apply()
        ensureChannel(app, manager)

        // 引导的点击目标：本应用的通知设置页（Android 8+ 都用 ACTION_APP_NOTIFICATION_SETTINGS）
        val settingsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = PendingIntent.getActivity(
            app,
            REQUEST_GUIDE,
            settingsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(app, PANEL_CHANNEL_ID)
            .setContentTitle(app.getString(R.string.full_screen_guide_title))
            .setContentText(app.getString(R.string.full_screen_guide_text))
            .setStyle(Notification.BigTextStyle().bigText(app.getString(R.string.full_screen_guide_text)))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()

        notifySafely(app, manager, GUIDE_NOTIFICATION_ID, notification, "全屏通知一次性引导")
        Log.w(TAG, "已给出一次性中文引导：允许「全屏通知」后，亮屏才能自动弹出面板")
        DebugBus.emit { DebugEvent.Error(TAG, "全屏通知权限未授予，已给出一次性引导（设置 → 通知 → 全屏通知）") }
    }

    // ------------------------------------------------------------------
    // 主路径
    // ------------------------------------------------------------------

    /**
     * 启动 `MainActivity`。
     *
     * @return null 表示「没抛异常」（是否真的到前台由调用方等一会儿再看）；
     *   非 null 是中文错误原因
     */
    private suspend fun startActivity(app: Context): String? = withContext(Dispatchers.Main.immediate) {
        try {
            // SYSTEM_ALERT_WINDOW 是 F-04 的主路径豁免：有它系统才允许后台启动 Activity。
            // 没有也照试一次 —— 部分 ROM 会放行，试不亏。
            if (!Settings.canDrawOverlays(app)) {
                Log.w(
                    TAG,
                    "没有「显示在其他应用上层」权限：Android 10+ 很可能把后台启动 Activity 拦掉，" +
                        "请到 设置 → 应用 → MMMIKUUU → 其他权限 里授权"
                )
            }
            val intent = Intent(app, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            app.startActivity(intent)
            Log.i(TAG, "已发出启动主界面的请求")
            null
        } catch (e: ActivityNotFoundException) {
            val reason = "找不到 MainActivity：${e.message}"
            Log.e(TAG, reason, e)
            reason
        } catch (e: SecurityException) {
            val reason = "启动主界面被系统拒绝（SecurityException）：${e.message}"
            Log.e(TAG, reason, e)
            reason
        } catch (e: Exception) {
            val reason = "启动主界面出现未预期的异常：${e.message}"
            Log.e(TAG, reason, e)
            reason
        }
    }

    // ------------------------------------------------------------------
    // 兜底路径
    // ------------------------------------------------------------------

    /**
     * 发一条「全屏 Intent 通知」：锁屏 / 息屏状态下系统会直接把面板铺满屏幕；
     * 不允许全屏时它就是一条普通通知，点一下照样能进面板。
     */
    private fun postFullScreenNotification(app: Context, reason: String): PanelOutcome {
        val manager = app.getSystemService(NotificationManager::class.java)
            ?: return PanelOutcome(PanelMethod.FAILED, "$reason；且拿不到 NotificationManager")

        ensureChannel(app, manager)

        val openIntent = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pending = PendingIntent.getActivity(
            app,
            REQUEST_PANEL,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val canFullScreen = canUseFullScreenIntent(manager)
        val text = app.getString(
            if (canFullScreen) R.string.panel_notification_text else R.string.panel_notification_text_no_fullscreen
        )
        val builder = Notification.Builder(app, PANEL_CHANNEL_ID)
            .setContentTitle(app.getString(R.string.panel_notification_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setFullScreenIntent(pending, true)

        val notification = builder.build()
        val posted = notifySafely(app, manager, PANEL_NOTIFICATION_ID, notification, "亮屏面板兜底通知")
        if (!posted) {
            Log.e(TAG, "全屏通知也发出去了失败：$reason")
            return PanelOutcome(PanelMethod.FAILED, "$reason；且通知发送失败")
        }

        if (!canFullScreen) {
            Log.w(TAG, "canUseFullScreenIntent()=false（Android 14 起非通话/闹钟类默认不给）→ 只能显示普通通知")
            showFullScreenIntentGuide(app)
        }

        Log.i(TAG, "已发全屏 Intent 通知兜底（canUseFullScreenIntent=$canFullScreen）：$reason")
        return PanelOutcome(
            method = PanelMethod.FULL_SCREEN_NOTIFICATION,
            detail = if (canFullScreen) {
                "已发全屏通知：$reason"
            } else {
                "已发普通通知（未授予全屏通知权限）：$reason"
            }
        )
    }

    /** Android 14+ 才有 `canUseFullScreenIntent()`；更低版本安装即授予。 */
    private fun canUseFullScreenIntent(manager: NotificationManager): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.canUseFullScreenIntent()
        } else {
            true
        }
    }

    /** 通知渠道只建一次（重复创建不会重置用户设置，但没必要每次都建）。 */
    @Volatile
    private var channelReady = false

    private fun ensureChannel(app: Context, manager: NotificationManager) {
        if (channelReady) return
        val channel = NotificationChannel(
            PANEL_CHANNEL_ID,
            app.getString(R.string.panel_channel_name),
            // 全屏 Intent 通知必须走 IMPORTANCE_HIGH，否则系统不会在息屏时铺开
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = app.getString(R.string.panel_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        channelReady = true
    }

    /**
     * `notify` 的安全封装：通知权限被拒 / 渠道被关闭时系统不会抛异常，但我们仍然要留日志。
     */
    private fun notifySafely(
        app: Context,
        manager: NotificationManager,
        id: Int,
        notification: Notification,
        what: String
    ): Boolean {
        return try {
            manager.notify(id, notification)
            Log.i(TAG, "$what 已交给通知栏（id=$id）")
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "$what 发送被拒（多半是没有 POST_NOTIFICATIONS 权限）：${e.message}", e)
            DebugBus.emit { DebugEvent.Error(TAG, "$what 发送被拒：${e.message}") }
            false
        } catch (e: Exception) {
            Log.e(TAG, "$what 发送失败：${e.message}", e)
            DebugBus.emit { DebugEvent.Error(TAG, "$what 发送失败：${e.message}") }
            false
        }
    }
}

/**
 * 「后台启动到底成没成」的三态结论（任务 90JQ，纯逻辑，有 JVM 单测）。
 *
 * 为什么需要三态而不是「是 / 否」：屏幕熄着时主面板**必然**到不了前台（没有可见窗口就不会 `onResume`），
 * 但它其实**已经起来了**（`onCreate/onStart` 都走过）。旧判据只有「到没到前台」两个答案，
 * 于是把「已拉起但不可见」错判成「被系统拦」，发了一条多余的通知，还把自家 bug 写成了系统限制。
 */
internal enum class LaunchVerdict {
    /** 到前台了：主面板真的在用户眼前（屏幕亮着、窗口可见）。 */
    SHOWN,

    /** 实例还在、没在收尾 —— 面板拉起来了，但当前不可见（屏幕熄着 / 刚被自己的收尾逻辑放行）。**不发通知**。 */
    ALIVE_NOT_VISIBLE,

    /** 实例不存在 / 已 finish / 已销毁 / 系统明确拒绝 → 才需要发兜底通知。 */
    BLOCKED
}

/**
 * 三态判据的唯一实现（任务 90JQ，纯函数：只有布尔入参，不碰 Activity、不碰系统）。
 *
 * 判定顺序（**顺序本身就是语义**，改之前先看单测 `PanelLaunchVerdictTest`）：
 * 1. [startRejected] = true（`startActivity` 抛了异常 / 系统明确拒绝）→ [LaunchVerdict.BLOCKED]，
 *    这一条优先于一切：拒绝就是拒绝，跟实例在不在无关；
 * 2. `foreground` 为真**且**实例还活着 → [LaunchVerdict.SHOWN]。
 *    为什么还要加实例条件：`isForeground` 是进程内静态标志，可能残留（上一块面板留下的 true），
 *    单看它会误判「已在前台」；
 * 3. 实例在、且没在 finish/销毁 → [LaunchVerdict.ALIVE_NOT_VISIBLE]（屏幕熄着就是这一态）；
 * 4. 其余（实例不在 / 正在收尾 / 已销毁）→ [LaunchVerdict.BLOCKED]。
 *
 * @param startRejected `startActivity` 是否被系统明确拒绝（抛了 SecurityException / 找不到 Activity）
 * @param foreground 进程内 `MainActivity.isForeground`（onResume~onPause；**单独不可信**）
 * @param instanceExists 弱引用还能取到 MainActivity 实例
 * @param instanceFinishing `isFinishing()`（已经调过 finish）
 * @param instanceDestroyed `isDestroyed()`（onDestroy 已走完）
 */
internal fun classifyLaunch(
    startRejected: Boolean,
    foreground: Boolean,
    instanceExists: Boolean,
    instanceFinishing: Boolean,
    instanceDestroyed: Boolean
): LaunchVerdict {
    val alive = instanceExists && !instanceFinishing && !instanceDestroyed
    return when {
        startRejected -> LaunchVerdict.BLOCKED
        foreground && alive -> LaunchVerdict.SHOWN
        alive -> LaunchVerdict.ALIVE_NOT_VISIBLE
        else -> LaunchVerdict.BLOCKED
    }
}

/**
 * 这一态要不要发兜底通知（任务 90JQ）。
 *
 * **只有 [LaunchVerdict.BLOCKED] 要发**：这是硬性要求 4 的落点 —— 修误报时不许把真兜底一起关掉。
 * 生产代码也走这个函数（见 `showPanel`），所以单测断言它，就等于断言「生产里发不发通知」。
 */
internal fun shouldPostFallbackNotification(verdict: LaunchVerdict): Boolean =
    verdict == LaunchVerdict.BLOCKED
