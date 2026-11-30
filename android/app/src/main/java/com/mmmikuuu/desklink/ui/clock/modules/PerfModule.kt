package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
import com.mmmikuuu.desklink.data.CLOCK_PERF_PLACEHOLDER
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlin.math.cos
import kotlin.math.sin

/*
 * perf 模块（任务 90JL3 起；P3 / P4 / P5 于任务 90JL9 补齐真实现）。
 *
 * 本文件负责**怎么排**，不负责**排什么**：四种排法共用同一份读数来源，
 * 而这份来源本期永远是空的（数据要等 90JM 从 PC 推过来）。
 *
 * 三条口径写死在这里（对应协议 §1.5）：
 * 1. **不许显示假数据**：没有数据时一律画占位符 `—`（[CLOCK_PERF_PLACEHOLDER]），
 *    绝不编一个「CPU 12%」出来；
 * 2. **颜色只取 LocalTokens**：读数 ink、标签 inkTertiary、进度 accent / warning，
 *    本文件没有一处 `Color(0x`；
 * 3. **字号只用现有档**：读数 Font.body（14sp）、标签 Font.caption（12sp），都乘 slot.scale。
 *
 * 分派口径（任务 90JL9）：P1 / P3 / P4 / P5 四个已登记变体**各自一个分支**，
 * else 只负责「认不出来的脏短码」，正常路径永远走不到。
 */

/**
 * perf 模块入口。
 *
 * 读数来源在内部取 [perfReadings]（本期恒为空 = 只画占位符）。
 * **刻意不把读数做成带默认值的参数**：Compose 的约定是「modifier 必须是第一个可选参数」，
 * 在它前面塞一个可选参数会让 lint 报 ModifierParameter（90JL9 实测多出 1 条 warning）。
 * 等 90JM 真的要外部传数据时，再把 readings 加成**必填**参数即可，同样不破坏这条约定。
 *
 * @param dimAlpha 夜间降亮系数
 */
@Composable
internal fun PerfModule(
    slot: ModuleSlot,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val readings = perfReadings()
    when (ClockRenderers.of(slot.variant)) {
        // P1 单行：所有指标连成一行（默认变体）
        ClockRenderer.PERF_LINE -> PerfSingleLine(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
        // P3 双环仪表：前 2 条作环，其余小列
        ClockRenderer.PERF_DUAL_GAUGE -> PerfDualGauge(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
        // P4 横向条：每条一行「标签 + 进度条 + 读数」
        ClockRenderer.PERF_BARS -> PerfBars(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
        // P5 单表盘：第 1 条当表盘，其余小列
        ClockRenderer.PERF_DIAL -> PerfDial(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：正常路径走不到（resolve 之后一定是登记过的短码），画 P1 保证不空白
        else -> PerfSingleLine(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
    }
}

/**
 * 本期实际传给渲染层的读数：**永远是空列表**。
 *
 * 单独写成函数是为了让「为什么是空的」只有一处答案，也让 90JM 接数据时
 * 只需要改这一个地方（把返回值换成上游推来的列表），四个排法一行都不用动。
 */
internal fun perfReadings(): List<PerfReading> = emptyList()

/* ============================================================================
 * P1 单行
 * ========================================================================== */

/**
 * P1 单行：所有指标连成一行。
 *
 * 口径（协议 §1.5）：Font.body（14sp）× scale、等宽数字、颜色 inkSecondary、
 * 左上对齐（它是个方块，内容不该浮在正中）。本期没有数据，画的是占位符 `—`。
 */
@Composable
private fun PerfSingleLine(
    slot: ModuleSlot,
    readings: List<PerfReading>,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val fontPx = with(density) { Tokens.Font.body.toPx() } * slot.scale
    val font = with(density) { fontPx.toSp() }

    // 有数据就「CPU 37% · 内存 62%」连成一行；没数据就是那一个占位符
    val text = if (readings.isEmpty()) {
        CLOCK_PERF_PLACEHOLDER
    } else {
        readings.joinToString(" · ") { it.label + " " + it.reading }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopStart
    ) {
        Text(
            text = text,
            color = t.inkSecondary.copy(alpha = dimAlpha),
            fontSize = font,
            // 等宽数字：接真数据后各位数才会对齐
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/* ============================================================================
 * P3 双环仪表
 * ========================================================================== */

/**
 * P3 双环仪表：前 2 条做成环，其余进右侧小列。
 *
 * 形态取自 `02-时钟样片.html` 的 `.p3`：环是 conic-gradient 式的进度环（底色一圈 line、
 * 进度一段 accent） + 环内读数 + 环下标签；其余指标在右侧竖排小列。
 *
 * 没有数据时：照画 2 个空环（环内是 `—`），小列不画 —— 结构与样片一致，
 * 只是读数位全部是占位符。
 */
@Composable
private fun PerfDualGauge(
    slot: ModuleSlot,
    readings: List<PerfReading>,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val bodyPx = with(density) { Tokens.Font.body.toPx() } * slot.scale
    val captionPx = with(density) { Tokens.Font.caption.toPx() } * slot.scale

    // 环：最多取前两条；没有数据时给两条空槽，让「双环」这个结构仍然读得出来
    val gauges: List<PerfReading?> = if (readings.isEmpty()) {
        List(PerfGeometry.RING_COUNT) { null }
    } else {
        readings.take(PerfGeometry.RING_COUNT).map { it }
    }
    // 小列：第 3 条往后（没有数据时为空）
    val rest = readings.drop(PerfGeometry.RING_COUNT)

    // 小列存在时，环的可用宽要让出一部分给小列
    val minisShare = if (rest.isEmpty()) 0f else slot.width * 0.34f
    val gaugeBoxW = (slot.width - minisShare).coerceAtLeast(1f)
    val diameter = PerfGeometry.gaugeDiameter(
        boxWidth = gaugeBoxW / PerfGeometry.RING_COUNT,
        boxHeight = slot.height,
        count = 1
    )
    val stroke = PerfGeometry.ringStroke(bodyPx * 2f)

    Row(
        modifier = modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        gauges.forEach { reading ->
            Gauge(
                reading = reading,
                diameter = diameter,
                strokeWidth = stroke,
                readingFontPx = bodyPx,
                labelFontPx = captionPx,
                dimAlpha = dimAlpha
            )
        }
        if (rest.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .padding(start = with(density) { (bodyPx * 0.6f).toDp() })
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.Center
            ) {
                rest.take(PerfGeometry.MAX_ITEMS - PerfGeometry.RING_COUNT).forEach { item ->
                    MiniReading(item = item, valueFontPx = bodyPx, labelFontPx = captionPx, dimAlpha = dimAlpha)
                }
            }
        }
    }
}

/**
 * 一个仪表环：底色整圈 + 进度弧 + 环内读数 + 环下标签。
 *
 * @param reading null = 没有数据，环内画占位符（结构照旧）
 */
@Composable
private fun Gauge(
    reading: PerfReading?,
    diameter: Float,
    strokeWidth: Float,
    readingFontPx: Float,
    labelFontPx: Float,
    dimAlpha: Float
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val fraction = reading?.fraction ?: 0f

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(with(density) { diameter.toDp() }),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = strokeWidth
                val inset = stroke / 2f
                val arcSize = Size(
                    width = (size.width - stroke).coerceAtLeast(1f),
                    height = (size.height - stroke).coerceAtLeast(1f)
                )
                // 底色整圈：进度为 0 时也能看出「这里有个环」
                drawArc(
                    color = t.line.copy(alpha = dimAlpha),
                    startAngle = PerfGeometry.ARC_START_DEGREES,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke)
                )
                // 进度弧：没有数据就不画（不编一个进度出来）
                if (fraction > 0f) {
                    drawArc(
                        color = t.accent.copy(alpha = dimAlpha),
                        startAngle = PerfGeometry.ARC_START_DEGREES,
                        sweepAngle = PerfGeometry.sweepDegrees(fraction),
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Butt)
                    )
                }
            }
            Text(
                text = reading?.reading ?: CLOCK_PERF_PLACEHOLDER,
                color = t.ink.copy(alpha = dimAlpha),
                fontSize = with(density) { readingFontPx.toSp() },
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }
        Text(
            text = reading?.label ?: CLOCK_PERF_PLACEHOLDER,
            color = t.inkTertiary.copy(alpha = dimAlpha),
            fontSize = with(density) { labelFontPx.toSp() },
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
    }
}

/** 小列的一条：上面是读数，下面是名称。 */
@Composable
private fun MiniReading(
    item: PerfReading?,
    valueFontPx: Float,
    labelFontPx: Float,
    dimAlpha: Float
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    Column(modifier = Modifier.padding(vertical = 1.dp)) {
        Text(
            text = item?.reading ?: CLOCK_PERF_PLACEHOLDER,
            color = t.ink.copy(alpha = dimAlpha),
            fontSize = with(density) { valueFontPx.toSp() },
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
        Text(
            text = item?.label ?: CLOCK_PERF_PLACEHOLDER,
            color = t.inkTertiary.copy(alpha = dimAlpha),
            fontSize = with(density) { labelFontPx.toSp() },
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
    }
}

/* ============================================================================
 * P4 横向条
 * ========================================================================== */

/**
 * P4 横向条：每条一行「标签 + 进度条 + 读数」。
 *
 * 形态取自样片 `.p4`：标签列固定宽、进度条吃满剩余宽、读数右对齐等宽。
 * 高度口径全部走 [PerfGeometry]（进度条高 = 字号 × 0.5，协议写明的那个数）。
 *
 * 没有数据时画 3 行空槽（标签与读数都是 `—`、进度条只有底色），
 * 这样「横条」这个结构一眼能认出来，又没有一个假数值。
 */
@Composable
private fun PerfBars(
    slot: ModuleSlot,
    readings: List<PerfReading>,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val fontPx = with(density) { Tokens.Font.body.toPx() } * slot.scale

    val rows: List<PerfReading?> = if (readings.isEmpty()) {
        List(PerfGeometry.placeholderRows()) { null }
    } else {
        readings.take(PerfGeometry.MAX_ITEMS).map { it }
    }

    val rowH = with(density) { PerfGeometry.rowHeight(fontPx).toDp() }
    val gap = with(density) { PerfGeometry.rowGap(fontPx).toDp() }
    val trackH = with(density) { PerfGeometry.trackHeight(fontPx).toDp() }
    val labelW = with(density) { PerfGeometry.labelWidth(fontPx).toDp() }
    val readingW = with(density) { PerfGeometry.readingWidth(fontPx).toDp() }
    val colGap = with(density) { PerfGeometry.columnGap(fontPx).toDp() }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center
    ) {
        rows.forEachIndexed { index, item ->
            if (index > 0) Box(modifier = Modifier.height(gap))
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .height(rowH),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(colGap)
            ) {
                // 标签列
                Text(
                    text = item?.label ?: CLOCK_PERF_PLACEHOLDER,
                    modifier = Modifier.width(labelW),
                    color = t.inkTertiary.copy(alpha = dimAlpha),
                    fontSize = with(density) { fontPx.toSp() },
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // 进度条：底色整条 + 比例填充（没数据就只有底色）
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(trackH),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRect(color = t.line.copy(alpha = dimAlpha))
                        val f = item?.fraction ?: 0f
                        if (f > 0f) {
                            drawRect(
                                color = t.accent.copy(alpha = dimAlpha),
                                size = Size(width = size.width * f, height = size.height)
                            )
                        }
                    }
                }
                // 读数列（右对齐等宽）
                Text(
                    text = item?.reading ?: CLOCK_PERF_PLACEHOLDER,
                    modifier = Modifier.width(readingW),
                    color = t.ink.copy(alpha = dimAlpha),
                    fontSize = with(density) { fontPx.toSp() },
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/* ============================================================================
 * P5 单表盘
 * ========================================================================== */

/**
 * P5 单表盘：第 1 条当表盘（带指针），其余进小列。
 *
 * 形态取自样片 `.p5`：一个圆盘 + 进度弧 + 指针 + 中心读数，右侧小列。
 * **有意偏离样片的一处**：样片的指针 `180° + pct × 3.6°` 会转满一整圈，
 * 满圈指针在圆盘里读不出「当前在多少」；这里按半圆表走（0% 指左、50% 指上、100% 指右），
 * 指针位置本身就是读数，口径集中在 [PerfGeometry.needleAngleDegrees]。
 */
@Composable
private fun PerfDial(
    slot: ModuleSlot,
    readings: List<PerfReading>,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val bodyPx = with(density) { Tokens.Font.body.toPx() } * slot.scale
    val captionPx = with(density) { Tokens.Font.caption.toPx() } * slot.scale

    val top: PerfReading? = readings.firstOrNull()
    val rest = readings.drop(1)
    val fraction = top?.fraction ?: 0f

    val minisShare = if (rest.isEmpty()) 0f else slot.width * 0.36f
    val dialBoxW = (slot.width - minisShare).coerceAtLeast(1f)
    val diameter = PerfGeometry.gaugeDiameter(dialBoxW, slot.height, count = 1)
    val stroke = PerfGeometry.ringStroke(bodyPx * 2f)

    Row(
        modifier = modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(with(density) { diameter.toDp() }),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val inset = stroke / 2f
                val arcSize = Size(
                    width = (size.width - stroke).coerceAtLeast(1f),
                    height = (size.height - stroke).coerceAtLeast(1f)
                )
                // 底色整圈
                drawArc(
                    color = t.line.copy(alpha = dimAlpha),
                    startAngle = PerfGeometry.ARC_START_DEGREES,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke)
                )
                // 进度弧
                if (fraction > 0f) {
                    drawArc(
                        color = t.accent.copy(alpha = dimAlpha),
                        startAngle = PerfGeometry.ARC_START_DEGREES,
                        sweepAngle = PerfGeometry.sweepDegrees(fraction),
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Butt)
                    )
                }
                // 指针：从圆心出发的一条短粗线（半圆表口径）
                val cx = size.width / 2f
                val cy = size.height / 2f
                val angle = PerfGeometry.needleAngleDegrees(fraction)
                val rad = Math.toRadians(angle.toDouble())
                val len = PerfGeometry.needleLength(diameter)
                drawLine(
                    color = t.warning.copy(alpha = dimAlpha),
                    start = Offset(cx, cy),
                    end = Offset(
                        x = cx + (len * cos(rad)).toFloat(),
                        y = cy + (len * sin(rad)).toFloat()
                    ),
                    strokeWidth = PerfGeometry.ringStroke(bodyPx * 0.8f),
                    cap = StrokeCap.Round
                )
                // 指针轴心
                drawCircle(
                    color = t.warning.copy(alpha = dimAlpha),
                    radius = PerfGeometry.ringStroke(bodyPx * 0.8f) * 1.6f,
                    center = Offset(cx, cy)
                )
            }
            // 中心读数
            Text(
                text = top?.reading ?: CLOCK_PERF_PLACEHOLDER,
                color = t.ink.copy(alpha = dimAlpha),
                fontSize = with(density) { bodyPx.toSp() },
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }
        // 表盘下方没有标签位（中心读数已占用），名称放右侧小列第一行的位置更省地方
        if (rest.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .padding(start = with(density) { (bodyPx * 0.8f).toDp() })
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.Center
            ) {
                rest.take(PerfGeometry.MAX_ITEMS - 1).forEach { item ->
                    MiniReading(item = item, valueFontPx = bodyPx, labelFontPx = captionPx, dimAlpha = dimAlpha)
                }
            }
        }
    }
}
