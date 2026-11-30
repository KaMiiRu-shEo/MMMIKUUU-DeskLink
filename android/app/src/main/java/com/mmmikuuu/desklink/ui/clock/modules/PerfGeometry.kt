package com.mmmikuuu.desklink.ui.clock.modules

import kotlin.math.max
import kotlin.math.min

/*
 * perf 模块的**几何纯函数**（任务 90JL9：P3 / P4 / P5 补齐实现时新增）。
 *
 * 为什么单独一个文件、而且一行 Android / Compose 都不 import：
 * 环的直径、进度条的填充比例、指针的角度这些数字，是「画得对不对」的**唯一可断言部分**。
 * 放进 Composable 里就只能靠真机截图看，放进这里就能在 JVM 单测里断言
 * （与 ClockLayoutMath 同一个理由：归一化 / 比例算错没有一眼能看出来的反馈）。
 *
 * 所有函数都是纯的：同样输入永远同样输出，不改外部状态、不读配置、不碰磁盘。
 */

/**
 * 一条性能读数。
 *
 * **本期不会有人构造它**（数据要等 90JM 从 PC 推），但渲染端的四个排法都得先有
 * 「一条读数长什么样」这个形状，否则 P3 的环、P4 的条、P5 的表盘都无处可画。
 *
 * @property label 名称（CPU / 内存 / 网络……）
 * @property value 数值（已格式化成字符串，渲染端不再做数字格式化）
 * @property unit 单位（`%` / `°C` / `MB/s`），可空
 * @property pct 进度，0–100；只决定环 / 条的长度，**不参与显示**
 */
internal data class PerfReading(
    val label: String,
    val value: String,
    val unit: String = "",
    val pct: Float = 0f
) {

    /** 值 + 单位拼成一串（单位空时不带尾巴）。 */
    val reading: String get() = if (unit.isBlank()) value else value + unit

    /** 进度钳到 0–1；非法输入（NaN / 负数 / 超 100）一律压回合法区间。 */
    val fraction: Float
        get() = if (pct.isNaN()) 0f else (pct / 100f).coerceIn(0f, 1f)
}

object PerfGeometry {

    /**
     * 1px 下限，**并且把 NaN / 无穷兜成 1**。
     *
     * 为什么不能直接写 `max(1f, x)`：Kotlin 的 `Float.max` 遇到 NaN 返回的是 NaN
     * （IEEE 754 的 maxNum 语义在这里没被套用），而 Canvas 拿到 NaN 尺寸会直接抛异常。
     * 上游的 slot.height / slot.scale 理论上是有限值，但「理论上」正是要兜的那种情况。
     */
    private fun atLeastOnePixel(value: Float): Float =
        if (value.isNaN() || value < 1f) 1f else value

    /** 0 下限，同样把 NaN 兜成 0。 */
    private fun atLeastZero(value: Float): Float =
        if (value.isNaN() || value < 0f) 0f else value

    /** 最多画几条（协议 §1.5 与样片一致：1–6 条）。 */
    const val MAX_ITEMS: Int = 6

    /** P3 双环：前几条做成环（其余进小列）。 */
    const val RING_COUNT: Int = 2

    /** P4 横条：一条都没有时画几条占位行（见 [placeholderRows]）。 */
    const val PLACEHOLDER_ROWS: Int = 3

    /**
     * 没有数据时的占位读数条数。
     *
     * 为什么不是 0：P3 / P4 / P5 是**结构性排法**，一条都没有时整块模块是空的，
     * 使用者会以为「这个变体坏了」。给 3 个空槽（每格都画占位符 `—`），
     * 画出来的是「这里将来会有读数」，而不是编造的数值 —— 协议 §1.5「不许显示假数据」守住了。
     */
    fun placeholderRows(count: Int = PLACEHOLDER_ROWS): Int = count.coerceIn(1, MAX_ITEMS)

    /** 读数行的行高：字号 × 1.6（与协议 lineHeightNormal 同一口径）。 */
    fun rowHeight(fontPx: Float): Float = atLeastOnePixel(fontPx * 1.6f)

    /** 行间距：字号 × 0.34（照样片 `.p4 .row` 的 gap 比例）。 */
    fun rowGap(fontPx: Float): Float = atLeastZero(fontPx * 0.34f)

    /** 进度条高度：字号 × 0.5（协议 P4 口径）。 */
    fun trackHeight(fontPx: Float): Float = atLeastOnePixel(fontPx * 0.5f)

    /** 标签列宽：字号 × 2.4（照样片 `.p4 .row em` 的 width: 2.4em）。 */
    fun labelWidth(fontPx: Float): Float = atLeastOnePixel(fontPx * 2.4f)

    /** 读数列宽：字号 × 3（照样片 `.p4 .row i` 的 width: 3em）。 */
    fun readingWidth(fontPx: Float): Float = atLeastOnePixel(fontPx * 3f)

    /** 列间距：字号 × 0.6（照样片 `.p4 .row` 的 gap: .6em）。 */
    fun columnGap(fontPx: Float): Float = atLeastOnePixel(fontPx * 0.6f)

    /**
     * 进度条可用宽 = 框宽 − 标签列 − 读数列 − 两处列间距；负数按 0 处理（窄框不画负宽矩形）。
     */
    fun trackWidth(boxWidth: Float, fontPx: Float): Float {
        val used = labelWidth(fontPx) + readingWidth(fontPx) + columnGap(fontPx) * 2f
        return atLeastZero(if (boxWidth.isNaN()) 0f else boxWidth - used)
    }

    /** 进度条填充宽 = 可用宽 × 比例。 */
    fun trackFillWidth(boxWidth: Float, fontPx: Float, fraction: Float): Float =
        trackWidth(boxWidth, fontPx) * fraction.coerceIn(0f, 1f)

    /** n 行的总高（含行间距）。 */
    fun rowsTotalHeight(count: Int, fontPx: Float): Float {
        if (count <= 0) return 0f
        return count * rowHeight(fontPx) + (count - 1) * rowGap(fontPx)
    }

    /**
     * 第 index 行的顶边 y（整块在框内**垂直居中**）。
     *
     * 居中而不是顶对齐：P4 是一组读数，贴在框顶会让下方留一大片空，
     * 而框本身是使用者拖出来的 —— 内容居中才与「框就是这块内容」对得上。
     */
    fun rowTop(index: Int, count: Int, boxHeight: Float, fontPx: Float): Float {
        if (count <= 0) return 0f
        val total = rowsTotalHeight(count, fontPx)
        val start = max(0f, (boxHeight - total) / 2f)
        return start + index * (rowHeight(fontPx) + rowGap(fontPx))
    }

    /**
     * 仪表环 / 表盘的直径：按框高取一个比例，同时不许超过框宽可容纳的尺寸。
     *
     * 0.62 的来源：样片里环直径 4.4em、整块变体高约 7em，环占七成左右；
     * 这里把「环 + 下方标签」压进框高，环取 62%，剩下 38% 留给标签与边距。
     */
    fun gaugeDiameter(boxWidth: Float, boxHeight: Float, count: Int = 1): Float {
        val n = count.coerceAtLeast(1)
        val byHeight = if (boxHeight.isNaN()) 0f else boxHeight * GAUGE_HEIGHT_RATIO
        // 横向：n 个环 + (n-1) 道间距 + 留给右侧小列的余量，都要塞进框宽
        val byWidth = if (boxWidth.isNaN()) 0f else boxWidth / (n.toFloat() + GAUGE_SIDE_RESERVE)
        return max(1f, min(byHeight, byWidth))
    }

    /** 环直径占框高的比例（环 + 下方标签一起放进框里）。 */
    const val GAUGE_HEIGHT_RATIO: Float = 0.62f

    /** 横向余量：除了 n 个环之外还要占掉的「框宽份数」（间距 + 小列）。 */
    const val GAUGE_SIDE_RESERVE: Float = 1.2f

    /** 环的描边粗细：字号 × 0.28，且至少 1px（再细在高密度屏上会消失）。 */
    fun ringStroke(fontPx: Float): Float = atLeastOnePixel(fontPx * 0.28f)

    /** 进度弧的扫过角度（度）：比例 × 360。 */
    fun sweepDegrees(fraction: Float): Float = fraction.coerceIn(0f, 1f) * 360f

    /** 进度弧的起点角度：-90°（12 点方向），与样片 conic-gradient 的 from -90deg 一致。 */
    const val ARC_START_DEGREES: Float = -90f

    /**
     * P5 指针角度（度，屏幕坐标系 y 向下，从 +x 轴量起）。
     *
     * 半圆表盘：0% 指左（180°）、50% 指上（270°）、100% 指右（360°）。
     * 为什么不用样片的 `180° + pct × 3.6°`（那会转满一整圈）：满圈指针在圆盘里
     * 读不出「当前在多少」，而半圆表的指针位置本身就是读数 —— 这一点在报告里登记为有意偏离。
     */
    fun needleAngleDegrees(fraction: Float): Float = 180f + fraction.coerceIn(0f, 1f) * 180f

    /** 指针长度：直径的 0.36 倍（不超过半径，避免探出圆盘外）。 */
    fun needleLength(diameter: Float): Float = diameter * 0.36f

    /** 表盘内圈留白（外圈描边内侧的暗底半径系数）。 */
    const val DIAL_INNER_RATIO: Float = 0.82f

    /**
     * 小列（P3 / P5 右侧那几行「值 + 名称」）每条的高度。
     *
     * 与 P4 的行高同一口径，只是更紧（0.55 倍），因为小列是次要信息。
     */
    fun miniRowHeight(fontPx: Float): Float = atLeastOnePixel(fontPx * 1.5f)

    /** 小列的行间距。 */
    fun miniRowGap(fontPx: Float): Float = atLeastZero(fontPx * 0.35f)
}
