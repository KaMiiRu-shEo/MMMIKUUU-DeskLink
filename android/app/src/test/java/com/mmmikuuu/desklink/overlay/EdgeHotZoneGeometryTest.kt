package com.mmmikuuu.desklink.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 隐形热区几何与手势排除区矩形的 JVM 单测（任务 90JB1 返工）。
 *
 * 口径（与任务卡「本段验收目标 ①」逐条对应）：
 * - 触摸区宽 **20dp**（真机 3.5 密度 = 70px），x **只按物理屏幕边缘**算（左侧恒为 0）；
 * - 挖孔 / 安全区（横屏左侧 138px）只用于纵向范围与内容提示，**不许**再当触摸区原点；
 * - 排除区宽 **40dp**（140px），坐标是**窗口坐标**（左上角恒为 0,0），横屏也从 0 起算；
 * - 旋转后窗口高度 / 排除区高度必须重算，且 x 仍是 0。
 */
class EdgeHotZoneGeometryTest {

    /** 真机密度（1440×3200 @560dpi）。 */
    private val density = 3.5f

    /** 竖屏安全区：0..1440 / 138..3144（90B 报告实测）。 */
    private val portraitSafe = listOf(0, 138, 1440, 3144)

    /** 横屏安全区：138..3200 / 138..1384（刘海在左，所以 safeLeft = 138）。 */
    private val landscapeSafe = listOf(138, 138, 3200, 1384)

    /** 竖屏物理屏宽（1440×3200 摆正后取短边）。 */
    private val portraitWidth = 1440

    /** 横屏物理屏宽（1440×3200 摆正后取长边）。 */
    private val landscapeWidth = 3200

    /** 统一构造：安全区只传 left / top / bottom，避免每个用例重复写 widthPx。 */
    private fun layout(
        screenWidthPx: Int,
        safeLeftPx: Int,
        safeTopPx: Int,
        safeBottomPx: Int
    ): HotZoneLayout = EdgeHotZoneGeometry.layout(
        screenWidthPx = screenWidthPx,
        safeLeftPx = safeLeftPx,
        safeTopPx = safeTopPx,
        safeBottomPx = safeBottomPx,
        widthPx = EdgeHotZoneGeometry.widthPx(density)
    )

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

    /** 竖屏：贴物理左边缘（x=0）、高度 = 安全区全高（3006px）。 */
    @Test
    fun window_fitsPhysicalLeftEdgeAndFullSafeHeight() {
        val l = layout(portraitWidth, portraitSafe[0], portraitSafe[1], portraitSafe[3])
        val params = l.params
        assertEquals("竖屏热区必须贴物理左边缘 x=0", 0, params.xPx)
        assertEquals(138, params.yPx)
        assertEquals(70, params.widthPx)
        assertEquals(3006, params.heightPx)
        // 热区必须可触摸；但它不该收到「点窗口外」（那是面板才需要的）
        assertTrue(params.touchable)
        assertFalse(params.watchOutsideTouch)
        // 竖屏安全区左边本来就是 0，内容提示与触摸原点刚好重合
        assertEquals(0, l.contentLeftPx)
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

    /**
     * 横屏 + 挖孔 inset：这是 90JB 真机失败的原样输入。
     *
     * 横屏安全区左边界是 138（挖孔内边），旧实现直接把 138 当 x，所以「从最边缘起手」落在热区外。
     * 现在 138 只能出现在 contentLeftPx（日志提示），触摸区 x 必须是 0。
     */
    @Test
    fun landscapeWithCutout_stillStartsAtPhysicalZero() {
        val l = layout(landscapeWidth, landscapeSafe[0], landscapeSafe[1], landscapeSafe[3])
        assertEquals("横屏挖孔 inset=138px 时热区 x 仍必须是物理边缘 0", 0, l.params.xPx)
        // 提示没有被丢掉：它仍然报告安全区/挖孔内边，只是不参与触摸区
        assertEquals(138, l.contentLeftPx)
        assertEquals(70, l.params.widthPx)
        assertEquals(1246, l.params.heightPx)
        assertNotEquals("内容提示不能等于触摸区原点（90JB 的 bug 就是两者混用）", l.params.xPx, l.contentLeftPx)
    }

    /** 旋转一轮（竖 → 横 → 竖）：每次都贴物理边缘，且高度确实跟着重算。 */
    @Test
    fun rotation_recomputesToPhysicalZeroEveryTime() {
        val before = layout(portraitWidth, portraitSafe[0], portraitSafe[1], portraitSafe[3])
        val landscape = layout(landscapeWidth, landscapeSafe[0], landscapeSafe[1], landscapeSafe[3])
        val after = layout(portraitWidth, portraitSafe[0], portraitSafe[1], portraitSafe[3])

        assertEquals("竖屏 x 必须是 0", 0, before.params.xPx)
        assertEquals("转横屏后 x 必须仍是 0（不能回到 138）", 0, landscape.params.xPx)
        assertEquals("再转回竖屏 x 必须仍是 0", 0, after.params.xPx)
        // 高度不同，证明是「重算过」而不是把第一次结果缓存下来
        assertEquals(3006, before.params.heightPx)
        assertEquals(1246, landscape.params.heightPx)
        assertEquals(3006, after.params.heightPx)
    }

    /** 旋转后：安全区变了，排除区高度跟着变；横屏排除区也从窗口坐标 0 起算。 */
    @Test
    fun exclusionRect_recomputedAfterRotation() {
        val portrait = layout(portraitWidth, portraitSafe[0], portraitSafe[1], portraitSafe[3])
        val landscape = layout(landscapeWidth, landscapeSafe[0], landscapeSafe[1], landscapeSafe[3])
        val portraitRect = EdgeHotZoneGeometry.exclusionRect(
            EdgeHotZoneGeometry.exclusionWidthPx(density), portrait.params.heightPx
        )
        val landscapeRect = EdgeHotZoneGeometry.exclusionRect(
            EdgeHotZoneGeometry.exclusionWidthPx(density), landscape.params.heightPx
        )

        // 横屏高度 = 1384 - 138 = 1246；竖屏 3006
        assertEquals(3006, portraitRect.bottom)
        assertEquals(1246, landscapeRect.bottom)
        assertNotEquals(portraitRect, landscapeRect)
        // 90JB1：横屏也贴物理边缘，不再是 138
        assertEquals(0, landscape.params.xPx)
        assertEquals(70, landscape.params.widthPx)
        // 两种方向下排除区都从窗口左上角开始（窗口本身就在 x=0）
        assertEquals(0, landscapeRect.left)
        assertEquals(0, landscapeRect.top)
    }

    /** 旋转瞬间 WindowMetrics 可能停在旧方向：物理屏宽必须按当前方向摆正。 */
    @Test
    fun physicalWidth_orientsStaleMetrics() {
        // 横屏但读到的还是竖屏 bounds（1440×3200）→ 取长边 3200
        assertEquals(3200, EdgeHotZoneGeometry.physicalWidthPx(1440, 3200, portrait = false))
        // 竖屏时读到横屏 bounds → 取短边 1440
        assertEquals(1440, EdgeHotZoneGeometry.physicalWidthPx(3200, 1440, portrait = true))
        // 方向本来就正确时不能变
        assertEquals(1440, EdgeHotZoneGeometry.physicalWidthPx(1440, 3200, portrait = true))
        assertEquals(3200, EdgeHotZoneGeometry.physicalWidthPx(3200, 1440, portrait = false))
    }

    /** 物理屏宽异常（0）时至少 1px，绝不返回 0 让上层算出负 x。 */
    @Test
    fun physicalWidth_neverZero() {
        assertTrue(EdgeHotZoneGeometry.physicalWidthPx(0, 0, true) >= 1)
        assertTrue(EdgeHotZoneGeometry.physicalWidthPx(0, 0, false) >= 1)
    }

    /** 右侧公式（预留能力）：x = 物理屏宽 − 热区宽；当前生产路径只用左侧，但公式要有单测钉住。 */
    @Test
    fun rightAnchor_usesScreenWidthMinusWidth() {
        val right = EdgeHotZoneGeometry.layout(
            screenWidthPx = 3200,
            safeLeftPx = 138,
            safeTopPx = 138,
            safeBottomPx = 1384,
            widthPx = 70,
            anchorRight = true
        )
        assertEquals(3130, right.params.xPx)
        // 屏宽比热区还小（异常）时钳回 0，绝不出现负 x
        val tooNarrow = EdgeHotZoneGeometry.layout(10, 0, 0, 100, 70, anchorRight = true)
        assertEquals(0, tooNarrow.params.xPx)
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

    /** 安全区高度为 0（极端异常）时窗口高度至少 1px，x 仍是 0。 */
    @Test
    fun emptySafeArea_stillProducesAtLeastOnePixelHeight() {
        val l = layout(portraitWidth, 0, 500, 500)
        assertEquals(1, l.params.heightPx)
        assertEquals(0, l.params.xPx)
    }
}
