package com.mmmikuuu.desklink.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper.BoxDp
import com.mmmikuuu.desklink.overlay.OverlayGeometryHelper.SafeAreaDp
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlin.math.abs

/**
 * 吸附目标计算与参考线绘制（任务书 §9.3，任务 14 的骨架）。
 *
 * 吸附目标：
 * 1. 安全区四边（左 / 上 / 右 / 下）；
 * 2. 水平中心线、垂直中心线；
 * 3. 网格线（间距取设置里的 gridSizeDp，默认 16dp）。
 *
 * 触发条件：窗口的「左 / 中 / 右」三条边与目标线的距离都小于阈值（默认 12dp）时，
 * 取最近的那条并吸附；同时返回一条参考线，交给 UI 画出来。
 *
 * 绘制约束：**整个参考线层只有一个 Canvas**。这里用 Compose 的 Canvas 实现，
 * 不允许多个目标各建一个 View（200 条网格线就会变成 200 个 View，必卡）。
 *
 * 本文件是纯计算 + 一个可选的绘制 Composable，默认不被任何生产路径调用。
 */
// 预留：默认关闭，启用见 README
object AlignGuide {

    /** 吸附阈值（dp），任务书 §9.3 写死 12。 */
    const val THRESHOLD_DP: Int = 12

    /** 网格间距的安全下限：设置页允许 8dp 起，这里再兜一层，避免 0 或负数导致死循环。 */
    private const val MIN_GRID_DP: Int = 4

    /** 网格间距的安全上限：超过 240dp 的网格在手机上没有意义，还白算很多条线。 */
    private const val MAX_GRID_DP: Int = 240

    /** 参考线方向。 */
    enum class Axis {
        /** 竖线：用来对齐左 / 中 / 右。 */
        VERTICAL,

        /** 横线：用来对齐上 / 中 / 下。 */
        HORIZONTAL
    }

    /** 参考线的来源，UI 可以据此用不同颜色区分（目前只用一种颜色也合法）。 */
    enum class Kind {
        /** 安全区四边。 */
        SAFE_EDGE,

        /** 中心线。 */
        CENTER,

        /** 网格线。 */
        GRID
    }

    /**
     * 一条参考线（单位 dp，屏幕绝对坐标）。
     *
     * @param axis 竖线还是横线
     * @param positionDp 竖线的 x / 横线的 y
     * @param kind 来源（边 / 中心 / 网格）
     */
    data class Line(
        val axis: Axis,
        val positionDp: Int,
        val kind: Kind
    )

    /**
     * 一次吸附的结果。
     *
     * @param box 吸附并钳制后的矩形（dp）
     * @param lines 需要绘制的参考线；没有吸附上时为空列表
     */
    data class Snap(
        val box: BoxDp,
        val lines: List<Line>
    )

    /**
     * 计算吸附。
     *
     * 顺序：**先钳制，再吸附**。
     * 先钳制保证窗口已经完整落在安全区里，吸附时算出来的目标点不会把窗口带出屏幕；
     * 吸附候选点如果会让窗口越界，会被直接跳过。
     *
     * @param box 手指当前的提议位置（dp）
     * @param safe 当前方向的安全区（dp）
     * @param gridStepDp 网格间距（dp），来自 settings.gridSizeDp
     * @param thresholdDp 吸附阈值（dp），默认 12
     * @return 永远不会返回 null；没有吸附上时 lines 为空、box 就是钳制后的输入
     */
    fun snap(
        box: BoxDp,
        safe: SafeAreaDp,
        gridStepDp: Int,
        thresholdDp: Int = THRESHOLD_DP
    ): Snap {
        val base = OverlayGeometryHelper.clampDp(box, safe)
        val threshold = thresholdDp.coerceAtLeast(0)
        val step = gridStepDp.coerceIn(MIN_GRID_DP, MAX_GRID_DP)

        val bestX = nearest(base, isX = true, safe = safe, step = step, threshold = threshold)
        val bestY = nearest(base, isX = false, safe = safe, step = step, threshold = threshold)

        val lines = ArrayList<Line>(2)
        if (bestX.line != null) lines += bestX.line
        if (bestY.line != null) lines += bestY.line

        return Snap(
            box = BoxDp(
                x = bestX.value,
                y = bestY.value,
                width = base.width,
                height = base.height
            ),
            lines = lines
        )
    }

    /**
     * 只算一条轴上的吸附。
     *
     * @param isX true 处理 x（竖线），false 处理 y（横线）
     * @return 最佳候选；没有候选时 value 保持原值、line 为 null
     */
    private fun nearest(
        base: BoxDp,
        isX: Boolean,
        safe: SafeAreaDp,
        step: Int,
        threshold: Int
    ): Candidate {
        val targets = if (isX) targetsX(safe, step) else targetsY(safe, step)
        val anchors = if (isX) {
            intArrayOf(base.x, base.x + base.width / 2, base.x + base.width)
        } else {
            intArrayOf(base.y, base.y + base.height / 2, base.y + base.height)
        }
        val origin = if (isX) base.x else base.y
        val size = if (isX) base.width else base.height
        val min = if (isX) safe.left else safe.top
        val max = if (isX) safe.right else safe.bottom

        var best: Candidate? = null
        for ((target, kind) in targets) {
            for (anchor in anchors) {
                val delta = target - anchor
                val distance = abs(delta)
                if (distance > threshold) continue
                val value = origin + delta
                // 吸附后的窗口必须仍然完整落在安全区里，否则宁可放弃这条线
                if (value < min || value + size > max) continue

                val candidate = Candidate(
                    value = value,
                    line = Line(
                        axis = if (isX) Axis.VERTICAL else Axis.HORIZONTAL,
                        positionDp = target,
                        kind = kind
                    ),
                    distance = distance,
                    priority = priority(kind)
                )
                if (best == null || candidate.isBetterThan(best)) {
                    best = candidate
                }
            }
        }
        return best ?: Candidate(value = origin, line = null, distance = Int.MAX_VALUE, priority = Int.MAX_VALUE)
    }

    /** 横向目标：左边、中心、右边，加整条网格。 */
    private fun targetsX(safe: SafeAreaDp, step: Int): List<Pair<Int, Kind>> {
        val targets = ArrayList<Pair<Int, Kind>>(8)
        targets += safe.left to Kind.SAFE_EDGE
        targets += safe.centerX to Kind.CENTER
        targets += safe.right to Kind.SAFE_EDGE
        var position = safe.left
        while (position <= safe.right) {
            targets += position to Kind.GRID
            position += step
        }
        return targets
    }

    /** 纵向目标：上边、中心、下边，加整条网格。 */
    private fun targetsY(safe: SafeAreaDp, step: Int): List<Pair<Int, Kind>> {
        val targets = ArrayList<Pair<Int, Kind>>(8)
        targets += safe.top to Kind.SAFE_EDGE
        targets += safe.centerY to Kind.CENTER
        targets += safe.bottom to Kind.SAFE_EDGE
        var position = safe.top
        while (position <= safe.bottom) {
            targets += position to Kind.GRID
            position += step
        }
        return targets
    }

    /**
     * 优先级：同样是 0 距离时，边 > 中心 > 网格。
     *
     * 为什么边优先：边是「贴住屏幕」这种明确意图，中心与网格只是辅助对齐；
     * 三条线重合时（例如网格正好画在安全区边上）应该显示「贴边」而不是「网格」。
     */
    private fun priority(kind: Kind): Int = when (kind) {
        Kind.SAFE_EDGE -> 0
        Kind.CENTER -> 1
        Kind.GRID -> 2
    }

    /** 一条轴上的候选。 */
    private data class Candidate(
        val value: Int,
        val line: Line?,
        val distance: Int,
        val priority: Int
    ) {
        /** 距离更近优先；距离相同看来源优先级；再相同就取更靠左上角的那个，保证结果稳定。 */
        fun isBetterThan(other: Candidate): Boolean {
            if (distance != other.distance) return distance < other.distance
            if (priority != other.priority) return priority < other.priority
            return value < other.value
        }
    }
}

/**
 * 参考线的线宽（dp）：按 DESIGN.md「六、图标规范」的线条口径 1.5dp。
 *
 * 参考线不是图标，但它与图标一样是「细线 + 圆头」的同一套描边语言；
 * 颜色仍然固定取 [Tokens.guide]（辅助线红，不是 danger），任务 24 只调粗细与端点。
 */
private const val GUIDE_STROKE_WIDTH_DP: Float = 1.5f

/**
 * 参考线画布：**一个 Canvas 画完全部参考线**。
 *
 * 默认没有任何调用点。将来性能悬浮窗进入编辑模式时，把它铺满屏幕、
 * 把 [AlignGuide.Snap.lines] 传进来即可。
 *
 * @param guides 要画的线（dp）
 * @param modifier 外部布局修饰符，通常用 fillMaxSize()
 * @param color 线色，默认 Tokens.guide（#FF4D4F 辅助线红，不是错误色）
 * @param strokeWidthDp 线宽（dp），默认 1.5dp（DESIGN.md 的描边口径）
 */
@Composable
fun AlignGuideCanvas(
    guides: List<AlignGuide.Line>,
    modifier: Modifier = Modifier,
    color: Color = Tokens.guide,
    strokeWidthDp: Float = GUIDE_STROKE_WIDTH_DP
) {
    Canvas(modifier = modifier) {
        drawAlignGuides(guides, color, strokeWidthDp)
    }
}

/**
 * 真正画线的逻辑（DrawScope 扩展，方便单测或预览时复用）。
 *
 * 全部线只走一个 DrawScope，不创建子 View。
 *
 * 端点：**圆头**（StrokeCap.Round），与 DESIGN.md「端点 / 拐角：圆头、圆角」一致——
 * 参考线两端不做方角，避免在屏幕边缘出现「被切断」的硬角。
 * 吸附阈值 [AlignGuide.THRESHOLD_DP] 仍是 12dp，本文件这次只动线宽与端点，不动任何计算。
 */
fun DrawScope.drawAlignGuides(
    guides: List<AlignGuide.Line>,
    color: Color = Tokens.guide,
    strokeWidthDp: Float = GUIDE_STROKE_WIDTH_DP
) {
    if (guides.isEmpty()) return
    val stroke = strokeWidthDp.dp.toPx()
    for (line in guides) {
        val position = line.positionDp.dp.toPx()
        when (line.axis) {
            AlignGuide.Axis.VERTICAL ->
                drawLine(
                    color = color,
                    start = Offset(position, 0f),
                    end = Offset(position, size.height),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )

            AlignGuide.Axis.HORIZONTAL ->
                drawLine(
                    color = color,
                    start = Offset(0f, position),
                    end = Offset(size.width, position),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )
        }
    }
}
