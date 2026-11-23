package com.mmmikuuu.desklink.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三键导航开关的纯逻辑测试（任务 90JF 第 5 条）。
 *
 * 只测**不碰 root、不碰 Android** 的部分：
 * 1. 0 / 2 与「三键 / 手势」的双向映射；
 * 2. 读值失败时的降级（不覆盖显示的值）；
 * 3. isSupported 的两种情况。
 *
 * 另外把命令字符串也锁一遍：它们与 90JE 报告的实测命令逐字一致，
 * 谁顺手改了会直接让真机失效，所以用单测钉住。
 */
class NavModeControllerTest {

    // ------------------------------------------------------------------
    // ① 双向映射：系统值 0/2 ⇄ 枚举三键/手势
    // ------------------------------------------------------------------

    @Test
    fun valueToMode() {
        assertEquals(NavMode.THREE_BUTTON, NavMode.fromValue(0))
        assertEquals(NavMode.GESTURE, NavMode.fromValue(2))
    }

    @Test
    fun modeToValue() {
        assertEquals(0, NavMode.THREE_BUTTON.value)
        assertEquals(2, NavMode.GESTURE.value)
        assertEquals(NavModeController.MODE_THREE_BUTTON, NavMode.THREE_BUTTON.value)
        assertEquals(NavModeController.MODE_GESTURE, NavMode.GESTURE.value)
    }

    /** 双向映射互逆：value → 枚举 → value 必须回到原点。 */
    @Test
    fun mappingRoundTrip() {
        for (mode in NavMode.entries) {
            assertEquals(mode, NavMode.fromValue(mode.value))
            assertEquals(mode.value, NavMode.fromValue(mode.value)?.value)
        }
    }

    /** 0 / 2 之外的任何值都不许被猜成某一种导航方式。 */
    @Test
    fun unknownValueMapsToNull() {
        assertNull(NavMode.fromValue(null))
        assertNull(NavMode.fromValue(1))
        assertNull(NavMode.fromValue(3))
        assertNull(NavMode.fromValue(-1))
    }

    @Test
    fun parseSystemOutput() {
        assertEquals(0, NavModeController.parseModeOutput("0\n"))
        assertEquals(2, NavModeController.parseModeOutput("2\n"))
        assertEquals(2, NavModeController.parseModeOutput("  2  "))
    }

    /** 没设置过是字面量 null；空输出、乱码、历史值都不算「读到了」。 */
    @Test
    fun parseInvalidOutput() {
        assertNull(NavModeController.parseModeOutput(null))
        assertNull(NavModeController.parseModeOutput(""))
        assertNull(NavModeController.parseModeOutput("null\n"))
        assertNull(NavModeController.parseModeOutput("不是数字"))
        assertNull(NavModeController.parseModeOutput("10"))
    }

    // ------------------------------------------------------------------
    // ② 读值失败的降级：不覆盖显示
    // ------------------------------------------------------------------

    @Test
    fun readFailureKeepsPreviousValue() {
        // 原来显示手势（2），重新读失败 → 仍然是 2，不许变成空白 / 未知
        assertEquals(2, NavModeController.afterRead(previous = 2, fresh = null))
        // 原来显示三键（0），同理
        assertEquals(0, NavModeController.afterRead(previous = 0, fresh = null))
        // 从来没读到过，读失败还是「没有值」（此时界面显示「未读取」，不猜）
        assertNull(NavModeController.afterRead(previous = null, fresh = null))
    }

    @Test
    fun readSuccessReplacesValue() {
        assertEquals(0, NavModeController.afterRead(previous = 2, fresh = 0))
        assertEquals(2, NavModeController.afterRead(previous = 0, fresh = 2))
        // 同一个值重复读，结果不变
        assertEquals(2, NavModeController.afterRead(previous = 2, fresh = 2))
    }

    // ------------------------------------------------------------------
    // ③ isSupported：有 root / 没 root
    // ------------------------------------------------------------------

    @Test
    fun isSupportedFollowsRoot() {
        assertTrue("有 root 时切换行可点", NavModeController.isSupported(rootAvailable = true))
        assertFalse("没有 root 时切换行必须置灰", NavModeController.isSupported(rootAvailable = false))
    }

    // ------------------------------------------------------------------
    // 附属逻辑：切换方向 / 分组显隐 / 命令字符串
    // ------------------------------------------------------------------

    /** 点一下「切换」：手势→三键，三键→手势；读不到时按「切三键」处理（本页面的目的）。 */
    @Test
    fun toggleTargetDirection() {
        assertEquals(0, NavModeController.toggleTarget(NavModeController.MODE_GESTURE))
        assertEquals(2, NavModeController.toggleTarget(NavModeController.MODE_THREE_BUTTON))
        assertEquals(0, NavModeController.toggleTarget(null))
    }

    /** 分组显隐：入口方式还没做（null）时显示；选边缘滑动显示；选悬浮球不显示。 */
    @Test
    fun sectionVisibilityFollowsEntryMode() {
        assertTrue(NavModeController.shouldShowSection(edgeSwipeEntry = null))
        assertTrue(NavModeController.shouldShowSection(edgeSwipeEntry = true))
        assertFalse(NavModeController.shouldShowSection(edgeSwipeEntry = false))
    }

    /** 命令与 90JE 报告的实测命令逐字一致，谁也不许顺手改。 */
    @Test
    fun commandsMatch90Je() {
        assertEquals("settings get secure navigation_mode", NavModeController.COMMAND_READ)
        assertEquals(
            "settings put secure navigation_mode 0",
            NavModeController.commandSet(NavModeController.MODE_THREE_BUTTON)
        )
        assertEquals(
            "settings put secure navigation_mode 2",
            NavModeController.commandSet(NavModeController.MODE_GESTURE)
        )
    }

    /** 失败描述必须是中文、且优先带上命令自己的输出（不静默）。 */
    @Test
    fun describeFailureHasChineseDetail() {
        val timeout = ShellResult("cmd", exit = -1, stdout = "", stderr = "", timedOut = true)
        assertTrue(NavModeController.describeFailure(timeout).contains("超时"))

        val skipped = ShellResult("cmd", exit = -1, stdout = "", stderr = "su 会话意外结束", skipped = true)
        assertEquals("su 会话意外结束", NavModeController.describeFailure(skipped))

        val failed = ShellResult("cmd", exit = 255, stdout = "", stderr = "Permission denial")
        assertEquals("Permission denial", NavModeController.describeFailure(failed))

        val silent = ShellResult("cmd", exit = 1, stdout = "", stderr = "")
        assertTrue(NavModeController.describeFailure(silent).contains("退出码 1"))
    }
}
