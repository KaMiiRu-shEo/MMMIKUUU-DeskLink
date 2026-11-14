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
 * 所以判定方式是「等一小会儿再看主界面有没有真的到前台」：
 * 用 [MainActivity] 在 `onResume` / `onPause` 里维护的进程内标志，等到
 * [Protocol.PANEL_LAUNCH_TIMEOUT] 还没到前台，就认定被系统拦了。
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
     * 弹面板：先试 `startActivity`，失败 / 被拦就发全屏 Intent 通知。
     *
     * 调用方是 [com.mmmikuuu.desklink.mode.ModeController]，运行在 IO 线程上；
     * 只有 `startActivity` 那一下切到主线程。
     */
    suspend fun showPanel(context: Context): PanelOutcome {
        val app = context.applicationContext

        if (MainActivity.isForeground) {
            Log.i(TAG, "主界面已经在前台，不需要再启动一次")
            return PanelOutcome(PanelMethod.ACTIVITY, "主界面已在前台")
        }

        val timeoutMs = Protocol.PANEL_LAUNCH_TIMEOUT.inWholeMilliseconds
        val startError = startActivity(app)
        if (startError == null) {
            // 给系统一点时间把 Activity 拉起来，再判断是不是被「后台启动限制」静默拦掉了
            delay(Protocol.PANEL_LAUNCH_TIMEOUT)
            if (MainActivity.isForeground) {
                Log.i(TAG, "启动主界面成功：${timeoutMs}ms 内已进入前台")
                return PanelOutcome(PanelMethod.ACTIVITY, "startActivity 成功")
            }
            Log.w(TAG, "startActivity 没有抛异常，但 ${timeoutMs}ms 内主界面没到前台 → 判定被后台启动限制拦截")
        }

        val reason = startError
            ?: "startActivity 被系统静默拦截（${timeoutMs}ms 内主界面没有到前台）"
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
