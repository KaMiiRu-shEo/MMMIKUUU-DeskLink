package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.mode.UiMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 控制台收尾判据的单测（任务 90A）。
 *
 * 4 号问题的两条入口（主面板的两个模式按钮 / 悬浮面板的切换键）最终都落到同一条规则上：
 * **模式离开 PANEL 就收尾，回到 PANEL 或模式没变就不收尾**。
 * 这条规则是纯函数 [shouldExitConsole]，状态机本身由 ModeControllerTest 负责驱动。
 */
class ConsoleExitTest {

    /** 面板 → 桌面模式（主面板点「桌面模式」）：必须收尾，控制台从最近任务消失。 */
    @Test
    fun panelToDesktopExits() {
        assertTrue(shouldExitConsole(UiMode.PANEL, UiMode.DESKTOP))
    }

    /** 面板 → 桌搭模式（主面板点「桌搭模式」/ 悬浮面板切换键）：同样必须收尾。 */
    @Test
    fun panelToDeskExits() {
        assertTrue(shouldExitConsole(UiMode.PANEL, UiMode.DESK))
    }

    /** 两个模式之间互切（悬浮面板连着点）：只要不是回到面板，控制台都不该留在最近任务里。 */
    @Test
    fun switchingBetweenModesKeepsExiting() {
        assertTrue(shouldExitConsole(UiMode.DESKTOP, UiMode.DESK))
        assertTrue(shouldExitConsole(UiMode.DESK, UiMode.DESKTOP))
    }

    /** 回到 PANEL（悬浮面板「回到主面板」/ 关机 / 亮屏弹面板）：控制台当然要在，不许收尾。 */
    @Test
    fun backToPanelNeverExits() {
        assertFalse(shouldExitConsole(UiMode.DESK, UiMode.PANEL))
        assertFalse(shouldExitConsole(UiMode.DESKTOP, UiMode.PANEL))
        assertFalse(shouldExitConsole(UiMode.PANEL, UiMode.PANEL))
    }

    /** 模式没变（重复点同一个按钮 / 同一模式的重复状态）：不收尾。 */
    @Test
    fun unchangedModeNeverExits() {
        assertFalse(shouldExitConsole(UiMode.DESK, UiMode.DESK))
        assertFalse(shouldExitConsole(UiMode.DESKTOP, UiMode.DESKTOP))
    }
}