package com.mmmikuuu.desklink.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 系统栏纯逻辑单测（任务 90JJ）。
 *
 * 覆盖两组映射，两组都是「改了会影响六个页面」的口径，必须锁住：
 * ① 主题（深/浅/跟随系统）→ 系统栏图标的明暗；
 * ② 页面底色 → 导航栏方案（透明 + 图标明暗 + 关掉的对比蒙层）。
 *
 * 这里全部是纯函数，不碰 Android 框架、不启动 Activity，跑在 JVM 单测里。
 */
class SystemBarsLogicTest {

    // ------------------------------------------------------------------
    // ① 主题 → 图标明暗
    // ------------------------------------------------------------------

    /** 深色主题：深底 → 亮图标（`light*Icons = false`），两根栏一致。 */
    @Test
    fun `深色主题给亮图标`() {
        val icons = SystemBarsLogic.iconsFor(darkPage = true)
        assertFalse("深底上必须用亮色状态栏图标", icons.lightStatusIcons)
        assertFalse("深底上必须用亮色导航栏图标", icons.lightNavigationIcons)
    }

    /** 浅色主题：浅底 → 深图标（`light*Icons = true`）。 */
    @Test
    fun `浅色主题给深图标`() {
        val icons = SystemBarsLogic.iconsFor(darkPage = false)
        assertTrue("浅底上必须用深色状态栏图标", icons.lightStatusIcons)
        assertTrue("浅底上必须用深色导航栏图标", icons.lightNavigationIcons)
    }

    /** DARK / LIGHT 是写死的模式，不看系统深色开关（否则浅色主题 + 系统深色会算反）。 */
    @Test
    fun `写死的主题模式不受系统深色开关影响`() {
        assertTrue("LIGHT 在系统深色下仍是浅底", !SystemBarsLogic.isDarkPage(ThemeMode.LIGHT, true))
        assertTrue("DARK 在系统浅色下仍是深底", SystemBarsLogic.isDarkPage(ThemeMode.DARK, false))
    }

    /** SYSTEM 才算跟随系统深色开关。 */
    @Test
    fun `跟随系统时按系统深色开关算`() {
        assertTrue("系统深色 → 深底", SystemBarsLogic.isDarkPage(ThemeMode.SYSTEM, true))
        assertFalse("系统浅色 → 浅底", SystemBarsLogic.isDarkPage(ThemeMode.SYSTEM, false))
        assertEquals(
            "SYSTEM 走系统开关，结果应与直接给 darkPage 完全一致",
            SystemBarsLogic.iconsFor(darkPage = true),
            SystemBarsLogic.iconsFor(SystemBarsLogic.isDarkPage(ThemeMode.SYSTEM, true))
        )
    }

    // ------------------------------------------------------------------
    // ② 页面底色 → 导航栏方案
    // ------------------------------------------------------------------

    /** 深色页面底（Tokens.Dark.page = #0B0B10）：透明 + 亮图标 + 不要系统蒙层。 */
    @Test
    fun `深色页面底选透明导航栏加亮图标`() {
        val plan = SystemBarsLogic.planFor(0xFF0B0B10L)
        assertEquals("导航栏底色必须是全透明", SystemBarsLogic.TRANSPARENT_ARGB, plan.colorArgb)
        assertFalse("深底上必须用亮色图标", plan.icons.lightNavigationIcons)
        assertFalse("透明栏不许再让系统叠对比蒙层（那正是白条的来源）", plan.contrastEnforced)
    }

    /** 浅色页面底（Tokens.Light.page = #EDF1F6）：透明 + 深图标 + 不要系统蒙层。 */
    @Test
    fun `浅色页面底选透明导航栏加深图标`() {
        val plan = SystemBarsLogic.planFor(0xFFEDF1F6L)
        assertEquals("导航栏底色必须是全透明", SystemBarsLogic.TRANSPARENT_ARGB, plan.colorArgb)
        assertTrue("浅底上必须用深色图标", plan.icons.lightNavigationIcons)
        assertFalse("透明栏不许再让系统叠对比蒙层", plan.contrastEnforced)
    }

    /** 状态栏与导航栏用同一套判断，不会出现「状态栏亮图标、导航栏深图标」的割裂。 */
    @Test
    fun `两根栏的图标明暗永远一致`() {
        listOf(0xFF0B0B10L, 0xFFEDF1F6L, 0xFF7F7F7FL).forEach { argb ->
            val plan = SystemBarsLogic.planFor(argb)
            assertEquals(
                "同一个页面底色下，状态栏与导航栏的图标明暗必须一样（argb=$argb）",
                plan.icons.lightStatusIcons,
                plan.icons.lightNavigationIcons
            )
        }
    }

    /** 全透明（还没有底色时）按浅底处理：宁可给深图标，也不会出现白图标压白底。 */
    @Test
    fun `全透明底色按浅底处理`() {
        val plan = SystemBarsLogic.planFor(SystemBarsLogic.TRANSPARENT_ARGB)
        assertTrue("没有底色时给深图标更安全", plan.icons.lightNavigationIcons)
    }

    /** 直接按深浅给方案的那条路，与按底色算出来的结论必须一致（防止两条路各说各话）。 */
    @Test
    fun `按深浅直接给方案与按底色算出来一致`() {
        assertEquals(
            "深色：两条路结果必须相同",
            SystemBarsLogic.planFor(0xFF0B0B10L),
            SystemBarsLogic.planFor(darkPage = true)
        )
        assertEquals(
            "浅色：两条路结果必须相同",
            SystemBarsLogic.planFor(0xFFEDF1F6L),
            SystemBarsLogic.planFor(darkPage = false)
        )
    }

    /** WCAG 相对亮度：纯黑 0、纯白 1，深色令牌低于阈值、浅色令牌高于阈值。 */
    @Test
    fun `相对亮度算得对`() {
        assertEquals(0.0, SystemBarsLogic.relativeLuminance(0xFF000000L), 0.0001)
        assertEquals(1.0, SystemBarsLogic.relativeLuminance(0xFFFFFFFFL), 0.0001)
        assertTrue(
            "深色页面底必须低于阈值",
            SystemBarsLogic.relativeLuminance(0xFF0B0B10L) < SystemBarsLogic.DARK_LUMINANCE_THRESHOLD
        )
        assertTrue(
            "浅色页面底必须高于阈值",
            SystemBarsLogic.relativeLuminance(0xFFEDF1F6L) > SystemBarsLogic.DARK_LUMINANCE_THRESHOLD
        )
    }
}
