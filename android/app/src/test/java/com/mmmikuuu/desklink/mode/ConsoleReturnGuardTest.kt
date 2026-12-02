package com.mmmikuuu.desklink.mode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务 90JP 的纯逻辑单测：主面板收尾守卫的判定 + 「正在回主面板」的豁免窗口。
 *
 * 为什么单独测这两块：它们是 90JL8（退出时钟不许翻出主面板）与 90JP（关机 / 断链后必须停在主面板）
 * 两条相反语义的**唯一交汇点**。逻辑一旦写反，两个 bug 必然回来一个，而真机验证要关机 / 拔网线，
 * 成本很高 —— 所以先把判定表钉死在这里。
 */
class ConsoleReturnGuardTest {

    // ------------------------------------------------------------------
    // 一、守卫判定表
    // ------------------------------------------------------------------

    /** 90JL8 的原始语义：桌搭模式下时钟页盖住主面板 → 必须收尾。 */
    @Test
    fun t90jp_deskWithoutConsoleReturn_stillFinishesConsole() {
        assertEquals(
            ConsoleStopAction.FINISH,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = false, consoleReturning = false)
        )
    }

    /** 90JP 的修法：正在回主面板（关机 / 断链），模式虽然还是桌搭，但必须**留住**主面板。 */
    @Test
    fun t90jp_consoleReturning_keepsConsole() {
        assertEquals(
            ConsoleStopAction.CONSOLE_RETURNING,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = false, consoleReturning = true)
        )
    }

    /** 已经收过尾：绝不重复（幂等）。 */
    @Test
    fun t90jp_alreadyFinished_doesNothingEvenWhileReturning() {
        assertEquals(
            ConsoleStopAction.ALREADY_FINISHED,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = true, consoleReturning = true)
        )
        assertEquals(
            ConsoleStopAction.ALREADY_FINISHED,
            consoleStopAction(uiMode = UiMode.DESK, consoleFinished = true, consoleReturning = false)
        )
    }

    /** 模式不是桌搭：这条守卫本来就不该触发（面板 / 桌面模式都不受影响）。 */
    @Test
    fun t90jp_notDesk_neverTriggersGuard() {
        assertEquals(
            ConsoleStopAction.NOT_DESK,
            consoleStopAction(uiMode = UiMode.PANEL, consoleFinished = false, consoleReturning = true)
        )
        assertEquals(
            ConsoleStopAction.NOT_DESK,
            consoleStopAction(uiMode = UiMode.DESKTOP, consoleFinished = false, consoleReturning = false)
        )
    }

    // ------------------------------------------------------------------
    // 二、豁免窗口
    // ------------------------------------------------------------------

    /** 没开过窗口 → 任何时候都不豁免（默认就是 90JL8 的保守行为）。 */
    @Test
    fun t90jp_window_closedByDefault() {
        val window = ConsoleReturnGuardWindow()
        assertFalse(window.isOpen(0L))
        assertFalse(window.isOpen(9_999_999L))
    }

    /** 窗口期内豁免，到点立刻失效；关掉之后也立刻失效。 */
    @Test
    fun t90jp_window_opensThenExpires() {
        val window = ConsoleReturnGuardWindow(defaultWindowMs = 1_000L)
        window.open(5_000L)

        assertTrue("刚开就在窗口里", window.isOpen(5_000L))
        assertTrue("窗口内最后一毫秒仍豁免", window.isOpen(5_999L))
        assertFalse("到点必须恢复守卫", window.isOpen(6_000L))

        window.open(8_000L)
        assertTrue(window.isOpen(8_100L))
        window.close()
        assertFalse("显式关闭后不再豁免", window.isOpen(8_100L))
    }

    /** 同一条链可以每次给不同长度：断链那条比关机短，**不许**串窗（关机的 6 秒不能漏到断链上）。 */
    @Test
    fun t90jp_window_respectsPerOpenDuration() {
        val window = ConsoleReturnGuardWindow()
        window.open(10_000L, ConsoleReturnGuardWindow.WS_DOWN_WINDOW_MS)
        assertTrue(window.isOpen(12_400L))
        assertFalse("断链窗口 2.5 秒，到点就关", window.isOpen(12_500L))

        window.open(20_000L, ConsoleReturnGuardWindow.SHUTDOWN_WINDOW_MS)
        assertTrue(window.isOpen(25_900L))
        assertFalse(window.isOpen(26_000L))
    }

    /** 系统时间被往回调过（时区 / 手动改）：不豁免，宁可退回保守行为。 */
    @Test
    fun t90jp_window_ignoresClockGoingBackwards() {
        val window = ConsoleReturnGuardWindow(defaultWindowMs = 6_000L)
        window.open(10_000L)
        assertFalse("时间倒退时不许豁免", window.isOpen(9_000L))
    }

    /** 窗口长度必须与两条链的真实耗时匹配（防止有人只改一处）。 */
    @Test
    fun t90jp_windowLengths() {
        assertEquals(6_000L, ConsoleReturnGuardWindow.SHUTDOWN_WINDOW_MS)
        assertEquals(2_500L, ConsoleReturnGuardWindow.WS_DOWN_WINDOW_MS)
        assertTrue(
            "关机窗口必须长于「两次 showPanel（1.2s×2）+ 800ms 落定」",
            ConsoleReturnGuardWindow.SHUTDOWN_WINDOW_MS > 3_200L
        )
        assertTrue(
            "断链窗口必须长于一次 showPanel（1.2s）+ 收尾余量",
            ConsoleReturnGuardWindow.WS_DOWN_WINDOW_MS > 1_200L
        )
        assertTrue(
            "断链链比关机链短，窗口也必须更短（否则会无谓挡住正常收尾）",
            ConsoleReturnGuardWindow.WS_DOWN_WINDOW_MS < ConsoleReturnGuardWindow.SHUTDOWN_WINDOW_MS
        )
    }
}
