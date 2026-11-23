package com.mmmikuuu.desklink.service

import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板入口常驻通知的 JVM 单测（任务 90JC 验收第 ⑤ 条）。
 *
 * 四组判据（与任务卡「补单测」四条一一对应）：
 * 1. [notificationId_doesNotClashWithForegroundService] —— 通知 id 与前台服务 id 不冲突；
 * 2. [channelImportance_isLow] —— 渠道重要性是 LOW（无声、不横幅）；
 * 3. [panelAlreadyShowing_repeatedNotificationClick_doesNotShowAgain] —— 面板已显示时重复点击不重复 show；
 * 4. [permissionDenied_showPathReturnsFalseAndNeverThrows] —— 权限被拒的分支返回 false 且**不抛异常**。
 *
 * 这些用例全部只碰纯逻辑（[PanelEntryLogic]）与常量，不启动 Android、不建通知、不建窗口。
 */
class PanelNotificationTest {

    // ------------------------------------------------------------------
    // ① 通知 id：不许和前台服务保活通知撞车
    // ------------------------------------------------------------------

    /** 两条通知必须能**同时存在、各自取消**，所以 id 一个都不能相同。 */
    @Test
    fun notificationId_doesNotClashWithForegroundService() {
        assertNotEquals(
            "面板入口通知不能复用前台服务的保活通知 id",
            CoreService.NOTIFICATION_ID,
            PanelNotification.NOTIFICATION_ID
        )
        assertEquals("前台服务保活通知 id 是本任务的基准线，不许改", 1001, CoreService.NOTIFICATION_ID)
        assertEquals("面板入口通知 id", 1004, PanelNotification.NOTIFICATION_ID)

        // 顺带把亮屏兜底（1002）与全屏通知引导（1003）也核对一遍：
        // 4 条通知的 id 必须两两不同，否则会互相顶掉。
        assertNotEquals(PanelLauncher.PANEL_NOTIFICATION_ID, PanelNotification.NOTIFICATION_ID)
        assertNotEquals(PanelLauncher.GUIDE_NOTIFICATION_ID, PanelNotification.NOTIFICATION_ID)
        val ids = setOf(
            CoreService.NOTIFICATION_ID,
            PanelNotification.NOTIFICATION_ID,
            PanelLauncher.PANEL_NOTIFICATION_ID,
            PanelLauncher.GUIDE_NOTIFICATION_ID
        )
        assertEquals("4 条通知的 id 必须两两不同", 4, ids.size)
    }

    /** 渠道也要独立：关掉面板入口的渠道不能连累连接服务那条。 */
    @Test
    fun channelId_isDistinctFromOtherChannels() {
        assertEquals("desklink_panel_entry", PanelNotification.CHANNEL_ID)
        assertNotEquals(CoreService.CHANNEL_ID, PanelNotification.CHANNEL_ID)
        assertNotEquals(PanelLauncher.PANEL_CHANNEL_ID, PanelNotification.CHANNEL_ID)
    }

    /** 点击动作是固定的字符串：改了它就等于改了通知与服务的约定。 */
    @Test
    fun actionOpenPanel_isStable() {
        assertEquals(
            "com.mmmikuuu.desklink.service.action.OPEN_PANEL",
            PanelNotification.ACTION_OPEN_PANEL
        )
    }

    // ------------------------------------------------------------------
    // ② 渠道重要性：必须是 LOW
    // ------------------------------------------------------------------

    /** 低优先级 = 无声、不横幅；比 DEFAULT 高就不合格了。 */
    @Test
    fun channelImportance_isLow() {
        assertEquals(
            "渠道重要性必须正好是 IMPORTANCE_LOW",
            NotificationManager.IMPORTANCE_LOW,
            PanelNotification.CHANNEL_IMPORTANCE
        )
        assertTrue(
            "必须低于 DEFAULT（否则会响、会横幅）",
            PanelNotification.CHANNEL_IMPORTANCE < NotificationManager.IMPORTANCE_DEFAULT
        )
        assertNotEquals(
            "绝不能是 HIGH",
            NotificationManager.IMPORTANCE_HIGH,
            PanelNotification.CHANNEL_IMPORTANCE
        )
        assertNotEquals(
            "也不能是 MIN（MIN 在状态栏连图标都不给，用户会找不到入口）",
            NotificationManager.IMPORTANCE_MIN,
            PanelNotification.CHANNEL_IMPORTANCE
        )
    }

    // ------------------------------------------------------------------
    // ③ 面板已显示时重复点击：不重复 show
    // ------------------------------------------------------------------

    /** 假面板：只记录"被 show 了几次"和当前是否在显示。 */
    private class FakePanel {
        var showing = false
        var showCalls = 0

        fun show() {
            showCalls += 1
            showing = true
        }

        /** 一次"点通知"：走的就是生产代码里那条判定。 */
        fun click(): PanelOpenDecision = PanelEntryLogic.openIfNeeded(showing) { show() }
    }

    /** 面板没显示 → 第一次点击打开，且只打开一次。 */
    @Test
    fun panelNotShowing_clickOpensPanel() {
        val panel = FakePanel()
        assertEquals(PanelOpenDecision.OPEN, panel.click())
        assertEquals(1, panel.showCalls)
        assertTrue(panel.showing)
    }

    /** 面板已经显示 → 后面的每一次点击都必须被拦掉（这就是"重复点击不重复 show"）。 */
    @Test
    fun panelAlreadyShowing_repeatedNotificationClick_doesNotShowAgain() {
        val panel = FakePanel()

        assertEquals(PanelOpenDecision.OPEN, panel.click())
        assertEquals(1, panel.showCalls)

        repeat(3) {
            assertEquals(
                "面板在显示时，点击判定必须是忽略",
                PanelOpenDecision.SKIP_ALREADY_SHOWING,
                panel.click()
            )
        }
        assertEquals("重复点击不许再 show 第二次", 1, panel.showCalls)
    }

    /** 面板收起之后再点通知，应该能重新打开（别把"忽略"做成永久失效）。 */
    @Test
    fun afterPanelClosed_clickOpensAgain() {
        val panel = FakePanel()
        panel.click()
        panel.showing = false

        assertEquals(PanelOpenDecision.OPEN, panel.click())
        assertEquals(2, panel.showCalls)
    }

    // ------------------------------------------------------------------
    // ④ 权限被拒：返回"不崩"
    // ------------------------------------------------------------------

    /** 没权限 → 不发通知，也不抛异常；服务拿到 false 只会记一条日志。 */
    @Test
    fun permissionDenied_showPathReturnsFalseAndNeverThrows() {
        assertFalse("没权限就不能发", PanelEntryLogic.notificationAllowed(false))

        var notifyCalled = false
        val posted = PanelEntryLogic.postSafely(hasPermission = false) {
            notifyCalled = true
            true
        }
        assertFalse("权限被拒时 show 必须返回 false", posted)
        assertFalse("权限被拒时连 notify 都不该调", notifyCalled)
    }

    /** 有权限但系统抛异常（SecurityException / 厂商 ROM 怪异常）→ 吞掉并返回 false，绝不外泄。 */
    @Test
    fun notifyThrowing_isSwallowedAndReturnsFalse() {
        var escaped: Throwable? = null
        val posted = try {
            PanelEntryLogic.postSafely(hasPermission = true) {
                throw SecurityException("模拟：系统拒绝 notify")
            }
        } catch (t: Throwable) {
            escaped = t
            false
        }
        assertNull("异常绝不能冒出去（冒出去就是 App 崩）", escaped)
        assertFalse("发送失败按 false 返回", posted)
    }

    /** 正常路径：有权限 + 不抛 → true。 */
    @Test
    fun notifySucceeds_returnsTrue() {
        var notifyCalled = false
        val posted = PanelEntryLogic.postSafely(hasPermission = true) {
            notifyCalled = true
            true
        }
        assertTrue(posted)
        assertTrue(notifyCalled)
    }

    /** 权限框只问一次：没授权且没问过才问，问过就不许再弹。 */
    @Test
    fun permissionRequest_asksAtMostOnce() {
        assertTrue(
            "首次启动且未授权 → 问一次",
            PanelEntryLogic.shouldRequestPermission(hasPermission = false, askedBefore = false)
        )
        assertFalse(
            "问过了 → 不许反复弹",
            PanelEntryLogic.shouldRequestPermission(hasPermission = false, askedBefore = true)
        )
        assertFalse(
            "已授权 → 不需要问",
            PanelEntryLogic.shouldRequestPermission(hasPermission = true, askedBefore = false)
        )
        assertFalse(
            "已授权且问过 → 什么都不做",
            PanelEntryLogic.shouldRequestPermission(hasPermission = true, askedBefore = true)
        )
    }

    // ------------------------------------------------------------------
    // ⑤ 「通知被关掉」时要说清楚原因（2026-11-23 使用者反馈）
    // ------------------------------------------------------------------

    /** 没权限 → 报权限；即使总开关/渠道也坏，也先报权限。 */
    @Test
    fun blockReason_permissionFirst() {
        assertEquals(
            PanelNotifyBlock.NO_PERMISSION,
            PanelEntryLogic.blockReason(
                hasPermission = false,
                notificationsEnabled = false,
                channelDisabled = true
            )
        )
    }

    /** 权限在、但应用级"允许通知"被关 → 报总开关。 */
    @Test
    fun blockReason_notificationsTurnedOff() {
        assertEquals(
            PanelNotifyBlock.NOTIFICATIONS_DISABLED,
            PanelEntryLogic.blockReason(
                hasPermission = true,
                notificationsEnabled = false,
                channelDisabled = false
            )
        )
    }

    /** 权限和总开关都在、只把「面板入口」渠道关掉 → 报渠道（这就是设置里那个开关）。 */
    @Test
    fun blockReason_channelTurnedOff() {
        assertEquals(
            PanelNotifyBlock.CHANNEL_DISABLED,
            PanelEntryLogic.blockReason(
                hasPermission = true,
                notificationsEnabled = true,
                channelDisabled = true
            )
        )
    }

    /** 三项都正常 → null（可以发）。 */
    @Test
    fun blockReason_nothingBlocked() {
        assertNull(
            PanelEntryLogic.blockReason(
                hasPermission = true,
                notificationsEnabled = true,
                channelDisabled = false
            )
        )
    }

    /** 渠道可能还没建出来（null）：那不算被关，照常发。 */
    @Test
    fun blockReason_channelUnknown_countsAsNotBlocked() {
        assertNull(
            PanelEntryLogic.blockReason(
                hasPermission = true,
                notificationsEnabled = true,
                channelDisabled = false
            )
        )
    }

    /** 三种原因的文案必须各不相同（Debug 页要能一眼分清）。 */
    @Test
    fun blockReason_labelsAreDistinct() {
        val labels = PanelNotifyBlock.values().map { it.label }
        assertEquals("文案不能重复", labels.size, labels.toSet().size)
        assertTrue("必须含「权限」", labels.any { it.contains("权限") })
        assertTrue("必须含「开关」", labels.any { it.contains("开关") })
        assertTrue("必须含「渠道」", labels.any { it.contains("渠道") })
    }
}
