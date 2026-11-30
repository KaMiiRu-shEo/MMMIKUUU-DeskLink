package com.mmmikuuu.desklink.ui.clock.modules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * perf 几何纯函数的单测（任务 90JL9）。
 *
 * 为什么这批函数值得单测：P3 / P4 / P5 三个变体是**新画的**，
 * 而「环多大、条多长、指针指哪」这些数字在真机上只能靠肉眼看；
 * 抽成纯函数之后，比例算错、负宽、除零这类问题在 JVM 上就能先兜住。
 */
class PerfGeometryTest {

    /** 基准字号：Font.body 14sp × 560dpi 换算回来约 49px（这里取整数方便断言）。 */
    private val fontPx = 49f

    /** 基准框：默认布局里 perf 的框约 1207 × 484 px（90JL7 实测值）。 */
    private val boxW = 1207f
    private val boxH = 484f

    // ---------------------------------------------------------------- 数值钳制

    /** 比例必须钳到 0–1：负数 / 超 100 / NaN 都不许画出负宽或超长。 */
    @Test
    fun fractionIsAlwaysWithinZeroToOne() {
        assertEquals(0f, PerfReading("CPU", "37", "%", -20f).fraction, 0.0001f)
        assertEquals(1f, PerfReading("CPU", "37", "%", 180f).fraction, 0.0001f)
        assertEquals(0f, PerfReading("CPU", "37", "%", Float.NaN).fraction, 0.0001f)
        assertEquals(0.37f, PerfReading("CPU", "37", "%", 37f).fraction, 0.0001f)
    }

    /** 「值 + 单位」的拼法：有单位才带尾巴，空单位不多出一个空格。 */
    @Test
    fun readingJoinsUnitOnlyWhenPresent() {
        assertEquals("37%", PerfReading("CPU", "37", "%").reading)
        assertEquals("62", PerfReading("内存", "62").reading)
        assertEquals("空白单位按无单位处理", "62", PerfReading("内存", "62", "  ").reading)
    }

    // ---------------------------------------------------------------- P4 横条

    /** 进度条宽 = 框宽 − 标签列 − 读数列 − 两处列间距；窄框时不画负宽。 */
    @Test
    fun trackWidthSubtractsLabelAndReadingColumns() {
        val expected = boxW - PerfGeometry.labelWidth(fontPx) - PerfGeometry.readingWidth(fontPx) -
            PerfGeometry.columnGap(fontPx) * 2f
        assertEquals(expected, PerfGeometry.trackWidth(boxW, fontPx), 0.01f)
        assertTrue("进度条宽必须为正（默认框下）", PerfGeometry.trackWidth(boxW, fontPx) > 0f)
    }

    /** 框窄到装不下标签与读数时，进度条宽按 0 处理，不许是负数。 */
    @Test
    fun trackWidthNeverGoesNegative() {
        assertEquals(0f, PerfGeometry.trackWidth(10f, fontPx), 0.0001f)
        assertEquals(0f, PerfGeometry.trackWidth(0f, fontPx), 0.0001f)
    }

    /** 填充宽 = 可用宽 × 比例，两端都钳住。 */
    @Test
    fun trackFillScalesWithFraction() {
        val full = PerfGeometry.trackWidth(boxW, fontPx)
        assertEquals(full * 0.5f, PerfGeometry.trackFillWidth(boxW, fontPx, 0.5f), 0.01f)
        assertEquals(0f, PerfGeometry.trackFillWidth(boxW, fontPx, -1f), 0.0001f)
        assertEquals(full, PerfGeometry.trackFillWidth(boxW, fontPx, 2f), 0.01f)
    }

    /** 行高 / 条高 / 列宽都按字号的比例走（协议写明的那些数）。 */
    @Test
    fun rowMetricsFollowTheFontSize() {
        assertEquals(fontPx * 1.6f, PerfGeometry.rowHeight(fontPx), 0.01f)
        assertEquals(fontPx * 0.5f, PerfGeometry.trackHeight(fontPx), 0.01f)
        assertEquals(fontPx * 2.4f, PerfGeometry.labelWidth(fontPx), 0.01f)
        assertEquals(fontPx * 3f, PerfGeometry.readingWidth(fontPx), 0.01f)
        assertEquals(fontPx * 0.6f, PerfGeometry.columnGap(fontPx), 0.01f)
    }

    /** 行高 / 条高再小也不为 0（0 高矩形画不出来，看起来就像「这个变体坏了」）。 */
    @Test
    fun metricsHaveAOnePixelFloor() {
        listOf(0f, -10f, Float.NaN).forEach { tiny ->
            assertTrue("rowHeight 必须有 1px 下限", PerfGeometry.rowHeight(tiny) >= 1f)
            assertTrue("trackHeight 必须有 1px 下限", PerfGeometry.trackHeight(tiny) >= 1f)
            assertTrue("labelWidth 必须有 1px 下限", PerfGeometry.labelWidth(tiny) >= 1f)
            assertTrue("readingWidth 必须有 1px 下限", PerfGeometry.readingWidth(tiny) >= 1f)
        }
    }

    /** 整块读数垂直居中：第一行的顶边 ≥ 0，最后一行不超出框底。 */
    @Test
    fun rowsAreVerticallyCenteredInsideTheBox() {
        val count = 3
        val first = PerfGeometry.rowTop(0, count, boxH, fontPx)
        val last = PerfGeometry.rowTop(count - 1, count, boxH, fontPx)
        assertTrue("第一行不许被顶出框外", first >= 0f)
        assertTrue("最后一行不许探出框底", last + PerfGeometry.rowHeight(fontPx) <= boxH + 0.01f)
        // 居中：上下留白应当相等
        val topGap = first
        val bottomGap = boxH - (last + PerfGeometry.rowHeight(fontPx))
        assertEquals("上下留白必须相等（垂直居中）", topGap, bottomGap, 0.5f)
    }

    /** 框比内容还矮时，第一行顶边钳在 0（不从框外开始画）。 */
    @Test
    fun rowsStartAtZeroWhenTheBoxIsTooShort() {
        assertEquals(0f, PerfGeometry.rowTop(0, 6, 20f, fontPx), 0.0001f)
    }

    /** 没有数据时的占位行数：3 行，且落在 1–6 之间。 */
    @Test
    fun placeholderRowsAreThreeByDefault() {
        assertEquals(3, PerfGeometry.placeholderRows())
        assertEquals("至少 1 行", 1, PerfGeometry.placeholderRows(0))
        assertEquals("最多 6 行", 6, PerfGeometry.placeholderRows(99))
    }

    // ---------------------------------------------------------------- P3 / P5 环与表盘

    /** 环直径同时受框高与框宽约束，且永远为正。 */
    @Test
    fun gaugeDiameterRespectsBothBoxSides() {
        val d = PerfGeometry.gaugeDiameter(boxW, boxH, count = 1)
        assertTrue("直径必须为正", d > 0f)
        assertTrue("直径不许超过框高", d <= boxH)
        assertTrue("直径不许超过框宽", d <= boxW)
        // 双环：两个环并排时每个更小
        val d2 = PerfGeometry.gaugeDiameter(boxW / 2f, boxH, count = 1)
        assertTrue("框变窄时环也要变小", d2 < d)
    }

    /** 框极小时环直径仍 ≥ 1px（否则 Canvas 画 0 尺寸会抛异常或什么都不显示）。 */
    @Test
    fun gaugeDiameterHasAOnePixelFloor() {
        assertTrue(PerfGeometry.gaugeDiameter(0f, 0f) >= 1f)
        assertTrue(PerfGeometry.gaugeDiameter(-5f, -5f) >= 1f)
    }

    /** 描边粗细随字号，且有 1px 下限。 */
    @Test
    fun ringStrokeScalesAndHasAFloor() {
        assertEquals(fontPx * 0.28f, PerfGeometry.ringStroke(fontPx), 0.01f)
        assertTrue(PerfGeometry.ringStroke(0f) >= 1f)
    }

    /** 进度弧：比例 × 360°，且钳在 0–360。 */
    @Test
    fun sweepDegreesMapsFractionToFullCircle() {
        assertEquals(0f, PerfGeometry.sweepDegrees(0f), 0.0001f)
        assertEquals(180f, PerfGeometry.sweepDegrees(0.5f), 0.0001f)
        assertEquals(360f, PerfGeometry.sweepDegrees(1f), 0.0001f)
        assertEquals("越界要钳住", 360f, PerfGeometry.sweepDegrees(5f), 0.0001f)
    }

    /** P5 指针：半圆表口径 —— 0% 指左、50% 指上、100% 指右。 */
    @Test
    fun needleAngleIsAHalfDial() {
        assertEquals("0% 指左（180°）", 180f, PerfGeometry.needleAngleDegrees(0f), 0.0001f)
        assertEquals("50% 指上（270°）", 270f, PerfGeometry.needleAngleDegrees(0.5f), 0.0001f)
        assertEquals("100% 指右（360°）", 360f, PerfGeometry.needleAngleDegrees(1f), 0.0001f)
        assertEquals("越界要钳住", 180f, PerfGeometry.needleAngleDegrees(-3f), 0.0001f)
    }

    /** 指针长度必须短于半径（否则会探出圆盘外，看起来像条划痕）。 */
    @Test
    fun needleStaysInsideTheDial() {
        val d = 200f
        val len = PerfGeometry.needleLength(d)
        assertTrue("指针必须为正", len > 0f)
        assertTrue("指针不许长过半径", len < d / 2f)
    }
}
