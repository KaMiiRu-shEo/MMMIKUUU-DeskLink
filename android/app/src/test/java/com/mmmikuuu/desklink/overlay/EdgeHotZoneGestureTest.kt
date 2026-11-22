package com.mmmikuuu.desklink.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 左边缘热区「轻点 / 拖动」判定的 JVM 单测（任务 90JB 验收 ①）。
 *
 * 锁住三件事：
 * 1. 轻点阈值是 **8dp**：7.9dp 算轻点，8.0dp 不算；
 * 2. 只有「向右 + 横向占主导 + 超过 8dp」才算拉面板，竖向滚动起手不会被误判；
 * 3. 松手吸附的两条判据：**≥25% 屏宽** 或 **≥800dp/s**，边界都取「含临界值」。
 */
class EdgeHotZoneGestureTest {

    /** 真机密度（1440×3200 @560dpi）。 */
    private val density = 3.5f

    /** 竖屏屏宽（dp）：1440 / 3.5 ≈ 411.4dp。 */
    private val screenWidthDp = 1440f / density

    /** 轻点：0 与 7.9dp 都算。 */
    @Test
    fun tap_below8dp_isTap() {
        assertTrue(EdgeHotZoneGesture.isTap(0f))
        assertTrue(EdgeHotZoneGesture.isTap(7.9f))
    }

    /** 8.0dp 起就不算轻点（边界取严格小于）。 */
    @Test
    fun tap_exactly8dp_isNotTap() {
        assertFalse(EdgeHotZoneGesture.isTap(8f))
        assertFalse(EdgeHotZoneGesture.isTap(8.1f))
    }

    /** 向右超过 8dp、且横向占主导 → 开始拉面板。 */
    @Test
    fun pullStart_rightwardBeyond8dp() {
        assertTrue(EdgeHotZoneGesture.isPullStart(8f * density, 0f, density))
        assertTrue(EdgeHotZoneGesture.isPullStart(40f * density, 5f * density, density))
    }

    /** 向左拖不是「拉出」。 */
    @Test
    fun pullStart_leftwardIsNotPull() {
        assertFalse(EdgeHotZoneGesture.isPullStart(-30f * density, 0f, density))
    }

    /** 竖向滚动起手（dy 占主导）不弹面板；虽然触摸仍会被热区吞掉（已知代价）。 */
    @Test
    fun pullStart_verticalScrollIsNotPull() {
        assertFalse(EdgeHotZoneGesture.isPullStart(10f, 60f, density))
        assertFalse(EdgeHotZoneGesture.isPullStart(0f, 60f, density))
    }

    /** 7.9dp 还不到拖动阈值。 */
    @Test
    fun pullStart_belowSlopIsNotPull() {
        assertFalse(EdgeHotZoneGesture.isPullStart(7.9f * density, 0f, density))
    }

    /** 松手吸附：位移正好等于 25% 屏宽就算开（含边界）。 */
    @Test
    fun snapOpen_at25PercentScreenWidth() {
        val threshold = screenWidthDp * 0.25f
        assertTrue(
            "位移 = 25% 屏宽必须吸附，实际阈值=" + threshold,
            EdgeHotZoneGesture.shouldSnapOpen(threshold, screenWidthDp, 0f)
        )
        assertFalse(
            "比 25% 少 0.1dp 不应吸附",
            EdgeHotZoneGesture.shouldSnapOpen(threshold - 0.1f, screenWidthDp, 0f)
        )
    }

    /** 松手吸附：速度达到 800dp/s 就算开（含边界），不够就退回。 */
    @Test
    fun snapOpen_byFlingVelocity() {
        assertTrue(
            "800dp/s 必须吸附",
            EdgeHotZoneGesture.shouldSnapOpen(10f, screenWidthDp, 800f)
        )
        assertFalse(
            "799.9dp/s 不应吸附",
            EdgeHotZoneGesture.shouldSnapOpen(10f, screenWidthDp, 799.9f)
        )
    }

    /** 向左甩（负速度、负位移）永远不会把面板吸附出来。 */
    @Test
    fun snapOpen_leftwardNeverSnaps() {
        assertFalse(EdgeHotZoneGesture.shouldSnapOpen(-200f, screenWidthDp, -2000f))
        assertFalse(EdgeHotZoneGesture.shouldSnapOpen(0f, screenWidthDp, 0f))
    }

    /** 屏幕宽度异常（<=0）时：向右拖过就吸附，绝不把面板丢在半路。 */
    @Test
    fun snapOpen_withInvalidScreenWidth_fallsBackToPositiveDrag() {
        assertTrue(EdgeHotZoneGesture.shouldSnapOpen(1f, 0f, 0f))
        assertFalse(EdgeHotZoneGesture.shouldSnapOpen(0f, 0f, 0f))
    }

    /** 三个常量是验收口径，改它们必须同步改报告与单测。 */
    @Test
    fun constants_areTheDocumentedValues() {
        assertEquals(8f, EdgeHotZoneGesture.TAP_SLOP_DP, 0.0001f)
        assertEquals(0.25f, EdgeHotZoneGesture.SNAP_FRACTION, 0.0001f)
        assertEquals(800f, EdgeHotZoneGesture.FLING_VELOCITY_DP_PER_SEC, 0.0001f)
    }
}
