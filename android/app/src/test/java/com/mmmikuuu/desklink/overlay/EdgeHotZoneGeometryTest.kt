package com.mmmikuuu.desklink.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 隐形热区几何与手势排除区矩形的 JVM 单测（任务 90JB 验收 ④）。
 *
 * 口径：
 * - 触摸区宽 **20dp**（真机 3.5 密度 = 70px），贴安全区左边缘、高度取安全区全高；
 * - 排除区宽 **40dp**（140px），坐标是**窗口坐标**（左上角恒为 0,0）；
 * - 旋转后安全区变了，排除区高度必须跟着重算。
 */
class EdgeHotZoneGeometryTest {

    /** 真机密度（1440×3200 @560dpi）。 */
    private val density = 3.5f

    /** 竖屏安全区：90B 报告实测 0..1440 / 138..3144。 */
    private val portraitSafe = listOf(0, 138, 1440, 3144)

    /** 横屏安全区：90B 报告实测 138..3200 / 138..1384（刘海在左）。 */
    private val landscapeSafe = listOf(138, 138, 3200, 1384)

    /** 20dp 在真机上是 70px。 */
    @Test
    fun hotZoneWidth_is20dp() {
        assertEquals(70, EdgeHotZoneGeometry.widthPx(density))
        assertEquals(20f, EdgeHotZoneGeometry.HOT_ZONE_WIDTH_DP, 0.0001f)
    }

    /** 40dp 在真机上是 140px。 */
    @Test
    fun exclusionWidth_is40dp() {
        assertEquals(140, EdgeHotZoneGeometry.exclusionWidthPx(density))
        assertEquals(40f, EdgeHotZoneGeometry.EXCLUSION_WIDTH_DP, 0.0001f)
    }

    /** 窗口贴在安全区左边缘、高度 = 安全区全高（3006px）。 */
    @Test
    fun window_fitsLeftEdgeAndFullSafeHeight() {
        val params = EdgeHotZoneGeometry.windowParams(
            safeLeftPx = portraitSafe[0],
            safeTopPx = portraitSafe[1],
            safeRightPx = portraitSafe[2],
            safeBottomPx = portraitSafe[3],
            widthPx = EdgeHotZoneGeometry.widthPx(density)
        )
        assertEquals(0, params.xPx)
        assertEquals(138, params.yPx)
        assertEquals(70, params.widthPx)
        assertEquals(3006, params.heightPx)
        // 热区必须可触摸；但它不该收到「点窗口外」（那是面板才需要的）
        assertTrue(params.touchable)
        assertFalse(params.watchOutsideTouch)
    }

    /** 排除区是窗口坐标：左上角恒为 (0,0)，宽 40dp、高跟窗口一致。 */
    @Test
    fun exclusionRect_usesWindowCoordinates() {
        val rect = EdgeHotZoneGeometry.exclusionRect(
            widthPx = EdgeHotZoneGeometry.exclusionWidthPx(density),
            heightPx = 3006
        )
        assertEquals(0, rect.left)
        assertEquals(0, rect.top)
        assertEquals(140, rect.right)
        assertEquals(3006, rect.bottom)
        assertEquals(140, rect.widthPx)
        assertEquals(3006, rect.heightPx)
    }

    /** 旋转后：安全区变了，窗口位置与排除区高度都要跟着变（不是只算一次）。 */
    @Test
    fun exclusionRect_recomputedAfterRotation() {
        val portrait = EdgeHotZoneGeometry.windowParams(
            safeLeftPx = portraitSafe[0],
            safeTopPx = portraitSafe[1],
            safeRightPx = portraitSafe[2],
            safeBottomPx = portraitSafe[3],
            widthPx = EdgeHotZoneGeometry.widthPx(density)
        )
        val landscape = EdgeHotZoneGeometry.windowParams(
            safeLeftPx = landscapeSafe[0],
            safeTopPx = landscapeSafe[1],
            safeRightPx = landscapeSafe[2],
            safeBottomPx = landscapeSafe[3],
            widthPx = EdgeHotZoneGeometry.widthPx(density)
        )
        val portraitRect = EdgeHotZoneGeometry.exclusionRect(
            EdgeHotZoneGeometry.exclusionWidthPx(density), portrait.heightPx
        )
        val landscapeRect = EdgeHotZoneGeometry.exclusionRect(
            EdgeHotZoneGeometry.exclusionWidthPx(density), landscape.heightPx
        )

        // 横屏高度 = 1384 - 138 = 1246；竖屏 3006
        assertEquals(3006, portraitRect.bottom)
        assertEquals(1246, landscapeRect.bottom)
        assertNotEquals(portraitRect, landscapeRect)
        // 横屏刘海在左：热区跟着安全区左边界走，不硬贴 x=0
        assertEquals(138, landscape.xPx)
        assertEquals(70, landscape.widthPx)
        // 两种方向下排除区都从窗口左上角开始
        assertEquals(0, landscapeRect.left)
        assertEquals(0, landscapeRect.top)
    }

    /** 40dp 远低于系统「每侧 200dp」的上限，不会被系统因总量超限丢弃。 */
    @Test
    fun exclusionWidth_isBelowSystemPerSideLimit() {
        assertTrue(EdgeHotZoneGeometry.EXCLUSION_WIDTH_DP < EdgeHotZoneGeometry.EXCLUSION_PER_SIDE_LIMIT_DP)
    }

    /** 密度非法（0）时宽度至少 1px，绝不生成 0 宽窗口（0 宽窗口会被系统当成非法参数）。 */
    @Test
    fun invalidDensity_stillProducesAtLeastOnePixel() {
        assertTrue("热区宽度必须 ≥1px，实际 " + EdgeHotZoneGeometry.widthPx(0f), EdgeHotZoneGeometry.widthPx(0f) >= 1)
        assertTrue(
            "排除区宽度必须 ≥1px，实际 " + EdgeHotZoneGeometry.exclusionWidthPx(0f),
            EdgeHotZoneGeometry.exclusionWidthPx(0f) >= 1
        )
    }

    /** 安全区高度为 0（极端异常）时窗口高度至少 1px，避免非法窗口参数。 */
    @Test
    fun emptySafeArea_stillProducesAtLeastOnePixelHeight() {
        val params = EdgeHotZoneGeometry.windowParams(0, 500, 1440, 500, 70)
        assertEquals(1, params.heightPx)
    }
}
