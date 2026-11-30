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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
import com.mmmikuuu.desklink.data.CLOCK_PERF_PLACEHOLDER
import com.mmmikuuu.desklink.net.PerfState
import com.mmmikuuu.desklink.ui.clock.PerfField
import com.mmmikuuu.desklink.ui.clock.PerfLineLogic
import com.mmmikuuu.desklink.ui.clock.rememberPerfLabels
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlin.math.cos
import kotlin.math.sin

/*
 * perf 模块（任务 90JL3 起；P3 / P4 / P5 于任务 90JL9 补齐真实现）。
 *
 * 本文件负责**怎么排**，不负责**排什么**：四种排法共用同一份读数来源
 * （[perfReadings] / [perfLineText]，都从 `net/PerfState` 读，**不在这里做任何网络请求**）。
 * 任务 90JM 起读数是真的：PC 端推 `perf` 帧 → WsClient → PerfState → 这里；断连即清空。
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
 * 读数来源在内部取（[perfReadings] / [perfLineText]，都读 `net/PerfState`，见 `PerfModule` 文件头）。
 * **刻意不把读数做成带默认值的参数**：Compose 的约定是「modifier 必须是第一个可选参数」，
 * 在它前面塞一个可选参数会让 lint 报 ModifierParameter（90JL9 实测多出 1 条 warning）。
 * 90JM 接数据时也是从内部取，没有把 readings 提成参数，这条约定原样成立。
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
        // P1 单行：所有指标连成一行（默认变体）。
        // 它是**一句话**，标签会折叠（GPU 温度跟在 GPU 占用后面时只写 `62°`），
        // 所以不传 readings，自己取 perfLineText() 的成品文本。
        ClockRenderer.PERF_LINE -> PerfSingleLine(slot = slot, dimAlpha = dimAlpha, modifier = modifier)
        // P3 双环仪表：前 2 条作环，其余小列
        ClockRenderer.PERF_DUAL_GAUGE -> PerfDualGauge(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
        // P4 横向条：每条一行「标签 + 进度条 + 读数」
        ClockRenderer.PERF_BARS -> PerfBars(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
        // P5 单表盘：第 1 条当表盘，其余小列
        ClockRenderer.PERF_DIAL -> PerfDial(slot = slot, readings = readings, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：正常路径走不到（resolve 之后一定是登记过的短码），画 P1 保证不空白
        else -> PerfSingleLine(slot = slot, dimAlpha = dimAlpha, modifier = modifier)
    }
}

/**
 * 本帧实际传给渲染层的读数（**任务 90JM 起有真数据**）。
 *
 * 数据只从 [PerfState] 读 —— 时钟页**不做任何网络请求**，也不持有连接
 * （WS 由 PcStateProvider 那一路维护，收到 perf 帧就写进 PerfState）。
 *
 * 三层降级，一个都不许跳：
 * 1. 没数据 / 刚断连（`PerfState.snapshot == null`）→ 空列表 → 各排法画占位符 `—`；
 * 2. 帧里只带部分字段 → [PerfLineLogic.entriesOf] 只给出有值的那几项，缺的整项消失；
 * 3. 字段值非法（NaN 之类）→ 上游 PerfState 已经把它当成「没有这一项」。
 *
 * 每一项的标签按**字段**取（CPU / GPU / 风扇），不用「折叠后的标签」：
 * 环、条、表盘这些排法里每一条都独立成行，没有「上一条已经写了 CPU」这个上下文，
 * 折叠只发生在 P1 单行里（见 [perfLineText]）。
 */
@Composable
internal fun perfReadings(): List<PerfReading> {
    val snapshot by PerfState.snapshot.collectAsState()
    val entries = PerfLineLogic.entriesOf(snapshot)
    // 三条文案先在**组合上下文里**取好，再进 map：
    // stringResource 是 @Composable，不能写在普通 lambda（map 的入参）里面，
    // 90JM 编译时实测报「@Composable invocations can only happen from the context of a @Composable function」。
    val cpuLabel = stringResource(R.string.clock_perf_cpu)
    val gpuLabel = stringResource(R.string.clock_perf_gpu)
    val fanLabel = stringResource(R.string.clock_perf_fan)
    if (entries.isEmpty()) return emptyList()
    return entries.map { entry ->
        PerfReading(
            label = when (entry.field) {
                PerfField.CPU_USAGE, PerfField.CPU_TEMP -> cpuLabel
                PerfField.GPU_USAGE, PerfField.GPU_TEMP -> gpuLabel
                PerfField.FAN_CPU -> fanLabel
            },
            // PerfEntry.value 已经是「数值 + 单位」的成品文本（37% / 62° / 1200），
            // 所以这里 unit 留空，避免 PerfReading.reading 再拼一次单位
            value = entry.value,
            unit = "",
            pct = entry.pct
        )
    }
}

/**
 * P1 单行那一句的成品文本（`CPU 37% · 62° · GPU 12% · 风扇 1200`）。
 *
 * 为什么 P1 不用 [perfReadings] 拼：单行是**连贯的一句话**，CPU 温度紧跟 CPU 占用时
 * 只写 `62°` 才不啰嗦（任务卡样张就是这个写法）；而环 / 条 / 表盘每一条都独立，
 * 必须带全标签。两种口径的判定都在 [PerfLineLogic.entriesOf] 里，这里只负责取文案。
 *
 * 没有数据时返回占位符 `—`（`CLOCK_PERF_PLACEHOLDER`），**绝不编造读数**。
 */
@Composable
internal fun perfLineText(): String {
    val snapshot by PerfState.snapshot.collectAsState()
    val entries = PerfLineLogic.entriesOf(snapshot)
    val labels = rememberPerfLabels()
    return PerfLineLogic.render(
        entries = entries,
        labelOf = labels,
        placeholder = CLOCK_PERF_PLACEHOLDER
    )
}

/* ============================================================================
 * P1 单行
 * ========================================================================== */

/**
 * P1 单行：所有指标连成一行。
 *
 * 口径（协议 §1.5）：Font.body（14sp）× scale、等宽数字、颜色 inkSecondary、
 * 左上对齐（它是个方块，内容不该浮在正中）。
 *
 * 任务 90JM 起文本来自 [perfLineText]：有数据就是
 * `CPU 37% · 62° · GPU 12% · 风扇 1200`（缺字段自动跳过），
 * 没数据就是占位符 `—`。
 */
@Composable
private fun PerfSingleLine(
    slot: ModuleSlot,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val fontPx = with(density) { Tokens.Font.body.toPx() } * slot.scale
    val font = with(density) { fontPx.toSp() }

    // 有数据就「CPU 37% · 62° · GPU 12% · 风扇 1200」连成一行；没数据就是那一个占位符。
    // 拼接与「缺字段不留残存分隔符」的判定全在 PerfLineLogic（纯函数，有单测）。
    val text = perfLineText()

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
