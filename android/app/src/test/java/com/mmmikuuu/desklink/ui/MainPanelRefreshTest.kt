package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.ui.theme.DEFAULT_THEME_MODE
import com.mmmikuuu.desklink.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务 22（主面板组焕新）新增纯逻辑的单测。
 *
 * 这些规则一旦写反，界面上的表现都很「安静」，截图不容易看出来：
 * - 主题字符串解析错 → 用户选了浅色、界面还是深色；
 * - 蒙层钳位错 → 背景图全黑（看不见图）或负数把图提亮；
 * - 抽屉顺序错 → 应急被挤到设置后面，违反「打开即可见」；
 * - 连点判定错 → 点 7 下只解锁不跑自检，或者点 5 下就解锁。
 *
 * 所以这里把四条规则逐条锁住。测试文件只依赖纯 Kotlin，不需要真机 / Compose。
 */
class MainPanelRefreshTest {

    // ------------------------------------------------------------------
    // 一、主题字符串解析（themeModeOf）
    // ------------------------------------------------------------------

    /** 三个合法值分别映射到三种模式。 */
    @Test
    fun themeModeOf_mapsThreeValidValues() {
        assertEquals(ThemeMode.LIGHT, themeModeOf("light"))
        assertEquals(ThemeMode.DARK, themeModeOf("dark"))
        assertEquals(ThemeMode.SYSTEM, themeModeOf("system"))
    }

    /** 大小写与首尾空格不影响解析（数据层写盘时可能带空格，手改配置也可能写成大写）。 */
    @Test
    fun themeModeOf_ignoresCaseAndWhitespace() {
        assertEquals(ThemeMode.LIGHT, themeModeOf("  LIGHT  "))
        assertEquals(ThemeMode.SYSTEM, themeModeOf("\tSystem "))
    }

    /** null / 空串：回到默认主题（深色），不能崩、也不能变成浅色。 */
    @Test
    fun themeModeOf_nullOrBlankFallsBackToDefault() {
        assertEquals(DEFAULT_THEME_MODE, themeModeOf(null))
        assertEquals(DEFAULT_THEME_MODE, themeModeOf(""))
        assertEquals(DEFAULT_THEME_MODE, themeModeOf("   "))
    }

    /** 手改坏的未知值（例如旧版本没见过的 "auto"）也回到默认主题。 */
    @Test
    fun themeModeOf_unknownValueFallsBackToDefault() {
        assertEquals(DEFAULT_THEME_MODE, themeModeOf("auto"))
        assertEquals(DEFAULT_THEME_MODE, themeModeOf("sepia"))
    }

    // ------------------------------------------------------------------
    // 二、背景图蒙层（scrimAlpha）
    // ------------------------------------------------------------------

    /** 0 / 40 / 80 三个正常值按百分比换算。 */
    @Test
    fun scrimAlpha_convertsPercentToFraction() {
        assertEquals(0f, scrimAlpha(0), 0.0001f)
        assertEquals(0.4f, scrimAlpha(40), 0.0001f)
        assertEquals(0.8f, scrimAlpha(80), 0.0001f)
    }

    /** 超过 80：钳到 0.8，不允许把背景图盖成纯色块。 */
    @Test
    fun scrimAlpha_aboveMaxIsClamped() {
        assertEquals(0.8f, scrimAlpha(120), 0.0001f)
        assertEquals(0.8f, scrimAlpha(Int.MAX_VALUE), 0.0001f)
    }

    /** 负数：钳到 0，不允许出现「负 alpha」（在 Compose 里会被当成不合法值）。 */
    @Test
    fun scrimAlpha_negativeIsClamped() {
        assertEquals(0f, scrimAlpha(-20), 0.0001f)
        assertEquals(0f, scrimAlpha(Int.MIN_VALUE), 0.0001f)
    }

    /** 过渡页的可读性下限：用户调到 0 也至少 35%；调得更高就按用户的来。 */
    @Test
    fun scrimAlpha_floorRaisesLowValuesOnly() {
        assertEquals(0.35f, scrimAlpha(0, floorPercent = 35), 0.0001f)
        assertEquals(0.35f, scrimAlpha(20, floorPercent = 35), 0.0001f)
        assertEquals(0.6f, scrimAlpha(60, floorPercent = 35), 0.0001f)
        // 下限本身也被钳进 0–80，传 200 不会让蒙层变成完全不透明
        assertEquals(0.8f, scrimAlpha(0, floorPercent = 200), 0.0001f)
    }

    // ------------------------------------------------------------------
    // 三、三点抽屉的顺序（mainSheetItems）
    // ------------------------------------------------------------------

    /** 未解锁开发者选项：只有 设置 / 日志 两项（应急已隐藏，任务 90JO 第二轮）。 */
    @Test
    fun mainSheetItems_lockedHasTwoEntriesInFixedOrder() {
        assertEquals(
            listOf(MainSheetItem.SETTINGS, MainSheetItem.LOGS),
            mainSheetItems(debugUnlocked = false)
        )
    }

    /** 解锁之后：Debug 排在最后，前面两项顺序不变。 */
    @Test
    fun mainSheetItems_unlockedAppendsDebugLast() {
        assertEquals(
            listOf(
                MainSheetItem.SETTINGS,
                MainSheetItem.LOGS,
                MainSheetItem.DEBUG
            ),
            mainSheetItems(debugUnlocked = true)
        )
    }

    /** 应急默认隐藏：无论解锁与否，抽屉里都不再出现它（2026-11-29 使用者拍板）。 */
    @Test
    fun mainSheetItems_emergencyHiddenByDefault() {
        assertFalse(mainSheetItems(debugUnlocked = false).contains(MainSheetItem.EMERGENCY))
        assertFalse(mainSheetItems(debugUnlocked = true).contains(MainSheetItem.EMERGENCY))
    }

    /** 代码没删：显式传 showEmergency=true 时，应急仍然是第一项（将来可一键恢复）。 */
    @Test
    fun mainSheetItems_emergencyStillFirstWhenExplicitlyEnabled() {
        assertEquals(
            listOf(MainSheetItem.EMERGENCY, MainSheetItem.SETTINGS, MainSheetItem.LOGS),
            mainSheetItems(debugUnlocked = false, showEmergency = true)
        )
        assertEquals(
            MainSheetItem.EMERGENCY,
            mainSheetItems(debugUnlocked = true, showEmergency = true).first()
        )
    }

    /** 解锁不会改变前三项的相对顺序（防止以后有人把 Debug 插到中间）。 */
    @Test
    fun mainSheetItems_unlockDoesNotReorderExistingEntries() {
        val locked = mainSheetItems(debugUnlocked = false)
        val unlocked = mainSheetItems(debugUnlocked = true)
        assertEquals(locked, unlocked.take(locked.size))
    }

    /** 未解锁时抽屉里**没有** Debug 入口（任务 22：Debug 仅解锁后可见）。 */
    @Test
    fun mainSheetItems_lockedHasNoDebugEntry() {
        assertFalse(mainSheetItems(debugUnlocked = false).contains(MainSheetItem.DEBUG))
    }

    // ------------------------------------------------------------------
    // 四、版本号连点判定（versionTapAction，台账 66B）
    // ------------------------------------------------------------------

    /** 第 1 下：不提示、不动作。 */
    @Test
    fun versionTapAction_firstTapDoesNothing() {
        assertEquals(VersionTapAction.None, versionTapAction(count = 1, debugBuild = true))
    }

    /** 第 2 下：还不到提示线，什么都不做（避免点两下就弹 Toast 打扰用户）。 */
    @Test
    fun versionTapAction_secondTapDoesNothing() {
        assertEquals(VersionTapAction.None, versionTapAction(count = 2, debugBuild = true))
        assertEquals(VersionTapAction.None, versionTapAction(count = 2, debugBuild = false))
    }

    /** debug 构建第 3 下：开始提示「还差 2 次触发自检」。 */
    @Test
    fun versionTapAction_thirdTapHintsSelfTest() {
        assertEquals(
            VersionTapAction.SelfTestHint(remaining = 2),
            versionTapAction(count = 3, debugBuild = true)
        )
    }

    /** debug 构建第 4 下：提示「还差 1 次」。 */
    @Test
    fun versionTapAction_fourthTapHintsOneMore() {
        assertEquals(
            VersionTapAction.SelfTestHint(remaining = 1),
            versionTapAction(count = 4, debugBuild = true)
        )
    }

    /** debug 构建第 5 下：跑悬浮窗泄漏自检（任务 09 的手势原样保留）。 */
    @Test
    fun versionTapAction_fifthTapRunsSelfTestOnlyInDebug() {
        assertEquals(
            VersionTapAction.RunSelfTest,
            versionTapAction(count = 5, debugBuild = true)
        )
    }

    /** release 构建没有自检：第 5 下什么都不做（任务 09 的自检只对 debug 包有效）。 */
    @Test
    fun versionTapAction_releaseBuildNeverRunsSelfTest() {
        assertEquals(VersionTapAction.None, versionTapAction(count = 5, debugBuild = false))
    }

    /** 第 6 下：提示还差 1 次解锁开发者选项（此时不再提示自检）。 */
    @Test
    fun versionTapAction_sixthTapHintsUnlock() {
        assertEquals(
            VersionTapAction.UnlockHint(remaining = 1),
            versionTapAction(count = 6, debugBuild = true)
        )
        assertEquals(
            VersionTapAction.UnlockHint(remaining = 1),
            versionTapAction(count = 6, debugBuild = false)
        )
    }

    /** 第 7 下：解锁开发者选项；debug 下也必须是「解锁」而不是再跑一次自检。 */
    @Test
    fun versionTapAction_seventhTapUnlocks() {
        assertEquals(VersionTapAction.Unlock, versionTapAction(count = 7, debugBuild = true))
        assertEquals(VersionTapAction.Unlock, versionTapAction(count = 7, debugBuild = false))
    }

    /** 超过 7 次（计数器异常时）：仍然按解锁处理，不会越界崩掉。 */
    @Test
    fun versionTapAction_beyondTargetStillUnlocks() {
        assertEquals(VersionTapAction.Unlock, versionTapAction(count = 9, debugBuild = true))
        assertEquals(VersionTapAction.Unlock, versionTapAction(count = 99, debugBuild = false))
    }

    /** 「先解锁、后自检」的顺序证据：第 7 下必须解锁，第 5 下必须是自检。 */
    @Test
    fun versionTapAction_unlockIsCheckedBeforeSelfTest() {
        val actions = (1..7).map { count -> versionTapAction(count = count, debugBuild = true) }
        assertTrue(actions[4] is VersionTapAction.RunSelfTest) // 第 5 下
        assertEquals(VersionTapAction.Unlock, actions[6])      // 第 7 下
    }
}
