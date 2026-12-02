package com.mmmikuuu.desklink.mode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务 90JP 的纯逻辑单测：主面板 `onStop` 守卫的判定 + 关机收尾豁免窗口。
 *
 * 为什么单独测这两块：它们是 90JL8（退出时钟不许翻出主面板）与 90JP（关机后亮屏必须是主面板）
 * 两条相反语义的**唯一交汇点**。逻辑一旦写反，两个 bug 必然回来一个，而真机验证要关机，
 * 成本很高 —— 所以先把判定表钉死在这里。
 */
class ShutdownGuardTest {

    // ------------------------------------------------------------------
    // 一、守卫判定表
    // ------------------------------------------------------------------

    /** 90JL8 的原始语义：桌搭模式下时钟页盖住主面板 → 必须收尾。 */
    @Test
    fun t90jp_deskWithoutShutdown_stillFinishesConsole() {
        assertEquals(
            ConsoleStopAction.FINISH,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = false, shutdownReturning = false)
        )
    }

    /** 90JP 的修法：关机收尾中，模式虽然还是桌搭，但必须**留住**主面板。 */
    @Test
    fun t90jp_shutdownReturning_keepsConsole() {
        assertEquals(
            ConsoleStopAction.SHUTDOWN_RETURNING,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = false, shutdownReturning = true)
        )
    }

    /** 已经收过尾：绝不重复（幂等）。 */
    @Test
    fun t90jp_alreadyFinished_doesNothingEvenDuringShutdown() {
        assertEquals(
            ConsoleStopAction.ALREADY_FINISHED,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = true, shutdownReturning = true)
        )
        assertEquals(
            ConsoleStopAction.ALREADY_FINISHED,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = true, shutdownReturning = false)
        )
    }

    /** 模式不是桌搭：这条守卫本来就不该触发（面板 / 桌面模式都不受影响）。 */
    @Test
    fun t90jp_notDesk_neverTriggersGuard() {
        assertEquals(
            ConsoleStopAction.NOT_DESK,
            consoleStopAction(uiMode = UiMode.PANEL, consoleFinished = false, shutdownReturning = true)
        )
        assertEquals(
            ConsoleStopAction.NOT_DESK,
            consoleStopAction(uiMode = UiMode.DESKTOP, consoleFinished = false, shutdownReturning = false)
        )
    }

    // ------------------------------------------------------------------
    // 二、豁免窗口
    // ------------------------------------------------------------------

    /** 没开过窗口 → 任何时候都不豁免（默认就是 90JL8 的保守行为）。 */
    @Test
    fun t90jp_window_closedByDefault() {
        val window = ShutdownGuardWindow()
        assertFalse(window.isOpen(0L))
        assertFalse(window.isOpen(9_999_999L))
    }

    /** 窗口期内豁免，到点立刻失效；关掉之后也立刻失效。 */
    @Test
    fun t90jp_window_opensThenExpires() {
        val window = ShutdownGuardWindow(windowMs = 1_000L)
        window.open(5_000L)

        assertTrue("刚开就在窗口里", window.isOpen(5_000L))
        assertTrue("窗口内最后一毫秒仍豁免", window.isOpen(5_999L))
        assertFalse("到点必须恢复守卫", window.isOpen(6_000L))

        window.open(8_000L)
        assertTrue(window.isOpen(8_100L))
        window.close()
        assertFalse("显式关闭后不再豁免", window.isOpen(8_100L))
    }

    /** 系统时间被往回调过（时区 / 手动改）：不豁免，宁可退回保守行为。 */
    @Test
    fun t90jp_window_ignoresClockGoingBackwards() {
        val window = ShutdownGuardWindow(windowMs = 6_000L)
        window.open(10_000L)
        assertFalse("时间倒退时不许豁免", window.isOpen(9_000L))
    }

    /** 默认窗口长度要与 `handlePowerOff` 注释里的数字一致（防止有人只改一处）。 */
    @Test
    fun t90jp_windowLengthIsSixSeconds() {
        assertEquals(6_000L, ShutdownGuardWindow.WINDOW_MS)
        assertTrue("窗口必须长于「两次 showPanel（1.2s×2）+ 800ms 落定」", ShutdownGuardWindow.WINDOW_MS > 3_200L)
    }
}
