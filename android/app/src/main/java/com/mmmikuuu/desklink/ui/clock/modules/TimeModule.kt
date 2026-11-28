package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.ui.clock.ClockLogic
import com.mmmikuuu.desklink.ui.clock.ClockTick
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * time 模块（任务 90JL3）：按布局给的矩形画时间。
 *
 * 本期必须与样片一致的**只有 T6（日刻度）**，因为默认布局用的就是它。
 * T1（翻页卡）也从原来的写死实现搬进来了，原因是：
 * 1. 老配置 / 手工写坏的 style 会回落到默认变体，而 time 的默认变体是 T1，
 *    所以 T1 必须有真实现，否则「style 空串」会画不出东西；
 * 2. 搬迁时**一行视觉参数都没改**（卡片比例、参考字号、缩放比全沿用），
 *    这样「默认布局与改造前一致」才有可比性。
 * T2 / T5 本期只声明、不单独实现：真被选中时按 T1 的形态画，
 * 它们要等 90JL4 之后按变体清单逐个补。
 */

/**
 * 时间模块入口。
 *
 * 变体分派只认 [ModuleSlot.variant] 的短码（协议 §8v.1：不要自己 when(kind) 硬编码样式名），
 * 认不出来的短码已经在 ClockVariants.resolve 里回落成默认变体了，这里不会拿到脏字符串。
 */
@Composable
internal fun TimeModule(
    slot: ModuleSlot,
    tick: ClockTick,
    reduceMotion: Boolean,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    when (slot.variant.style) {
        // 日刻度：数字 + 48 格刻度尺 + 当前位置指针（默认布局用这个）
        "T6" -> DayDialTime(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
        // T1 翻页卡；T2 / T5 本期未单独实现，暂时共用 T1 的形态
        else -> FlipCardTime(
            slot = slot,
            hour = tick.hour,
            minute = tick.minute,
            reduceMotion = reduceMotion,
            dimAlpha = dimAlpha,
            modifier = modifier
        )
    }
}

/* ============================================================================
 * T1 翻页卡（从 ClockContent.kt 的原实现搬来，视觉参数一字未改）
 * ========================================================================== */

/**
 * 两张翻页卡拼成 HH:mm。
 *
 * 摆法由**矩形**决定，不再由「屏幕正中」决定（这是本任务的核心改动）：
 * 框宽扣掉中间那道 32dp 的缝再二等分；卡高 = 卡宽 × [CARD_ASPECT]；
 * 如果按宽度算出的卡高超出框高，就以框高为准、卡宽等比缩小
 * （协议 §4.3 第 5 条：框高不够时以框高为准）。
 */
@Composable
private fun FlipCardTime(
    slot: ModuleSlot,
    hour: Int,
    minute: Int,
    reduceMotion: Boolean,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val boxW: Dp = with(density) { slot.width.toDp() }
    val boxH: Dp = with(density) { slot.height.toDp() }
    val gap: Dp = Tokens.Space.xxl

    // 宽度口径：两卡 + 一道缝正好填满框
    val cardWByWidth: Dp = ((boxW - gap) / 2).coerceAtLeast(1.dp)
    // 高度口径：卡高不许超过框高，超了就整体缩宽（比例不变）
    val cardWByHeight: Dp = boxH / CARD_ASPECT
    val cardW: Dp = minOf(cardWByWidth, cardWByHeight)
    val cardH: Dp = cardW * CARD_ASPECT

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap)
        ) {
            FlipCard(
                value = hour,
                cardW = cardW,
                cardH = cardH,
                reduceMotion = reduceMotion,
                dimAlpha = dimAlpha
            )
            FlipCard(
                value = minute,
                cardW = cardW,
                cardH = cardH,
                reduceMotion = reduceMotion,
                dimAlpha = dimAlpha
            )
        }
    }
}

/**
 * 一张翻页卡：整块数字 + 中缝 + 翻页动画。
 *
 * 动画口径与 90JL 第三轮完全一致（整张卡面绕中缝翻转，480ms）：
 * 上盖片式的「两页折叠」在数字顶满卡片时会叠成两串数字，整面翻转任何时刻只有一张卡面。
 */
@Composable
private fun FlipCard(
    value: Int,
    cardW: Dp,
    cardH: Dp,
    reduceMotion: Boolean,
    dimAlpha: Float
) {
    val t = LocalTokens.current
    var current by remember { mutableIntStateOf(value) }
    var previous by remember { mutableIntStateOf(value) }
    // 翻页进度 0..1。0 = 旧数字完整朝上，1 = 新数字完整落下。
    val progress = remember { Animatable(1f) }

    LaunchedEffect(value) {
        if (value == current) return@LaunchedEffect
        previous = current
        current = value
        if (reduceMotion) {
            progress.snapTo(1f)
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = FLIP_MS, easing = FastOutSlowInEasing)
        )
    }

    val p = progress.value
    val shape = RoundedCornerShape(Tokens.Radius.lg)

    // 0 → 0.5：旧卡面绕中缝向上折走（rotationX 0 → -90）
    // 0.5 → 1：新卡面从后方落下（rotationX 90 → 0）
    val folding = p < 0.5f
    val shownValue = if (folding) previous else current
    val angle = if (folding) {
        -90f * (p / 0.5f)
    } else {
        90f * (1f - (p - 0.5f) / 0.5f)
    }

    Box(
        modifier = Modifier
            .size(width = cardW, height = cardH)
            .clip(shape)
            .background(t.page)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    rotationX = angle
                    // 绕卡片正中（也就是中缝）转，看起来才像一张卡对折
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                    cameraDistance = 20f * density
                }
                .background(t.surface)
        ) {
            DigitFace(value = shownValue, cardW = cardW, cardH = cardH, dimAlpha = dimAlpha)

            // 中缝：翻页卡的结构件，跟着卡面一起转
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SeamHeight)
                    .align(Alignment.Center)
                    .background(t.page)
            )
        }
    }
}

/** 画一整块数字（卡片尺寸）。 */
@Composable
private fun DigitFace(
    value: Int,
    cardW: Dp,
    cardH: Dp,
    dimAlpha: Float
) {
    Box(
        modifier = Modifier.size(width = cardW, height = cardH),
        contentAlignment = Alignment.Center
    ) {
        DigitText(value = value, cardW = cardW, cardH = cardH, dimAlpha = dimAlpha)
    }
}

/**
 * 数字本体：先用固定参考字号排一次，拿到实测宽高，再按 X / Y 分别缩放到目标框。
 *
 * 这是 90JL 第三轮定下的口径，**本期不改**：T1 的外观必须与改造前逐像素可比。
 */
@Composable
private fun DigitText(value: Int, cardW: Dp, cardH: Dp, dimAlpha: Float) {
    val t = LocalTokens.current
    var textSize by remember { mutableStateOf(IntSize.Zero) }
    val targetW = with(LocalDensity.current) { cardW.toPx() * DIGIT_WIDTH_RATIO }
    val targetH = with(LocalDensity.current) { cardH.toPx() * DIGIT_HEIGHT_RATIO }

    Text(
        text = ClockLogic.pad2(value),
        modifier = Modifier.graphicsLayer {
            if (textSize.width > 0 && textSize.height > 0) {
                scaleX = targetW / textSize.width
                scaleY = targetH / textSize.height
            }
        },
        color = t.ink.copy(alpha = dimAlpha),
        fontSize = REFERENCE_FONT_SIZE,
        lineHeight = REFERENCE_FONT_SIZE,
        style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        letterSpacing = (-0.05).em,
        textAlign = TextAlign.Center,
        maxLines = 1,
        onTextLayout = { textSize = it.size }
    )
}

/* ============================================================================
 * T6 日刻度（本期新增；与 02-时钟样片.html 的 .t6 结构一一对应）
 * ========================================================================== */

/**
 * T6「日刻度」：数字 + 48 格刻度尺 + 当前位置指针。
 *
 * 结构与样片 .t6 完全对应（三行，纵向排列）：
 * 1. 数字（吃掉剩余高度，按真实字宽贴合，**不做横向拉伸**）；
 * 2. 刻度尺：48 条竖线 = 每格 30 分钟；
 * 3. 刻度标签：00 / 06 / 12 / 18 / 24，左右两端顶格。
 *
 * 三处比例直接抄样片的 CSS 变量（都以「数字字号 df」为基准）：
 * 行间距 0.07df、刻度尺高 0.055df、标签字号 0.075df、指针帽宽 0.07df。
 * 指针位置 = 当天已过分钟数 ÷ 1440（样片里写死的 21:47 在这里变成真实时间）。
 *
 * 为什么字号要先算再量、而不是直接给一个 sp：数字必须吃满框高又不许横向拉伸，
 * 任何固定 sp 在别的分辨率上都会溢出去或被裁掉（这正是样片说明里强调的第一条）。
 */
@Composable
private fun DayDialTime(
    slot: ModuleSlot,
    tick: ClockTick,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val text = ClockLogic.formatHourMinute(tick.hour, tick.minute)

    val dfPx = rememberFitFontPx(
        measurer = measurer,
        text = text,
        areaW = slot.width,
        areaH = slot.height,
        density = density
    )

    val rowH: Dp = with(density) { (dfPx * LINE_H_RATIO).toDp() }
    val topGapH: Dp = with(density) { (dfPx * TOP_GAP_RATIO).toDp() }
    val midGapH: Dp = with(density) { (dfPx * MID_GAP_RATIO).toDp() }
    val railH: Dp = with(density) { (dfPx * RAIL_H_RATIO).toDp() }.coerceAtLeast(1.dp)
    val ticksH: Dp = with(density) { (dfPx * TICKS_RATIO).toDp() }

    val minutesOfDay = tick.hour * 60 + tick.minute
    val pointerFraction = (minutesOfDay / 1440f).coerceIn(0f, 1f)

    Column(
        modifier = modifier.fillMaxSize(),
        // 不用 Arrangement.Center：那会把"数字盒里的留白"和"盒外行距"叠在一起，
        // 结果是上面离日期老远、下面贴着刻度尺。改成显式给两段行距：
        // 上边距小（贴着日期）、下边距大（数字与刻度尺之间留出呼吸）。
        verticalArrangement = Arrangement.Top,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ① 顶部留白
        Box(modifier = Modifier.height(topGapH))

        // ② 数字：用 Canvas + drawText 直接画，**不用 Text()**。
        //
        // 为什么不用 Text()：Text 会把内容裁在自己的布局边界里，而数字要"顶满"这个格子，
        // 字形的墨迹正好压在边界上 —— 真机实测墨迹下沿 826px、行框下沿 826.4px，
        // 差不到 1px，于是底部那一条被切平（放大 3 倍能直接看到笔画被削掉）。
        // Canvas 的 drawText 不受布局边界约束，只按 baseline 落笔，字形永远完整。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(rowH)
                .drawBehind {
                    // 用同一份 style 量一次，拿到行框宽与 baseline，再按 baseline 落笔。
                    val layout = measurer.measure(
                        text = text,
                        style = digitTextStyle(dfPx, density),
                        maxLines = 1,
                        softWrap = false
                    )
                    val textW = layout.size.width.toFloat()
                    val firstBaseline = layout.firstBaseline

                    // 目标 baseline：让"字形墨迹块"在行框里垂直居中，再整体上移 rise。
                    val glyphH = dfPx * INK_HEIGHT_RATIO
                    val centerBaseline = (size.height - glyphH) / 2f + glyphH
                    val targetBaseline = centerBaseline - dfPx * DIGIT_RISE_RATIO

                    // drawText 的 topLeft 是"行框左上角"，所以要把 baseline 差补回去：
                    // topLeft.y + firstBaseline = targetBaseline
                    drawText(
                        textLayoutResult = layout,
                        color = t.ink.copy(alpha = dimAlpha),
                        topLeft = Offset(
                            x = (size.width - textW) / 2f,
                            y = targetBaseline - firstBaseline
                        )
                    )
                }
        )

        // 数字与刻度尺之间的行距（比顶部留白大）
        Box(modifier = Modifier.height(midGapH))

        // ② 刻度尺：48 格 + 指针（全部 drawBehind 画，不用图片）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(railH)
                .drawBehind {
                    val lineColor = t.lineStrong.copy(alpha = dimAlpha)
                    // 每格 1px 竖线：i / 48 是格子的左边缘，最后一格贴着右边界
                    for (i in 0 until TICK_COUNT) {
                        val x = size.width * (i.toFloat() / TICK_COUNT)
                        drawLine(
                            color = lineColor,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 1f
                        )
                    }
                    // 指针：一条贯穿刻度尺的 accent 细线 + 顶部一小段帽
                    val px = size.width * pointerFraction
                    val accent = t.accent.copy(alpha = dimAlpha)
                    drawLine(
                        color = accent,
                        start = Offset(px, -size.height * 0.6f),
                        end = Offset(px, size.height * 1.4f),
                        strokeWidth = 1f
                    )
                    drawRect(
                        color = accent,
                        topLeft = Offset(px, -size.height * 0.6f),
                        size = Size(
                            width = (dfPx * POINTER_CAP_RATIO).coerceAtLeast(1f),
                            height = 2f.coerceAtLeast(size.height * 0.06f)
                        )
                    )
                }
        )

        // ③ 刻度标签：两端顶格（spaceBetween），与样片的 justify-content:space-between 一致
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ticksH),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TICK_LABELS.forEach { label ->
                Text(
                    text = label,
                    color = t.inkTertiary.copy(alpha = dimAlpha),
                    fontSize = with(density) { (dfPx * TICK_LABEL_RATIO).toSp() },
                    lineHeight = with(density) { (dfPx * TICK_LABEL_RATIO).toSp() },
                    style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * 数字的排版样式（测量与绘制共用同一份，避免"量的是等宽、画的是比例"）。
 */
private fun digitTextStyle(fontPx: Float, density: Density): TextStyle = TextStyle(
    fontSize = with(density) { fontPx.toSp() },
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-0.02).em,
    // 等宽数字：让每个数字占同样宽度，"22:46" 的冒号才会正好落在框中线上。
    // 只用比例数字时 "1"/"4" 比 "2" 窄，实测冒号会偏 19.5px。
    fontFeatureSettings = FONT_FEATURE_TABULAR,
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)

/**
 * 量出「整列正好填满这个框」所需的数字字号（px）。
 *
 * 两步，都是闭式解，不需要迭代：
 * 1. **按高度**：整列高 = 字号 ×（行框 + 行距 + 刻度尺 + 标签）四个比例之和 → 直接解出字号；
 * 2. **按宽度**：量一次真实排布宽，超出可用宽就整号等比缩小（**只缩字号，绝不横向拉伸**）。
 *
 * 为什么第 1 步不用"按目标字形高反推"：那需要假设字形占行框的比例（约 0.723），
 * 而这个比例随字体族浮动；假设偏大就会让行框比可用高度还高，超出的部分被裁掉 ——
 * 真机实测症状就是「数字下边缘被硬切」。闭式解不依赖任何字体度量，永远装得下。
 */
@Composable
private fun rememberFitFontPx(
    measurer: TextMeasurer,
    text: String,
    areaW: Float,
    areaH: Float,
    density: Density
): Float = remember(text, areaW, areaH) {
    /**
     * 这一列的总高度 = 数字行框 + 行距 + 刻度尺 + 标签行，四者都写成「字号的倍数」，
     * 于是「让整列正好填满框高」可以直接解出来：
     *
     *     fs ×（TOP_GAP + LINE_H + MID_GAP + RAIL_H + TICKS 五个比例之和）= areaH
     *
     * **为什么不再按"目标字形高 ÷ INK_RATIO"反推**（上一版的做法）：
     * 那样算出来的字号会让行框比可用高度还高，Compose 把超出的部分裁掉，
     * 真机症状就是"数字的下边缘被硬切"（实测第 1035 行满宽 1366px、第 1036 行 0 像素）。
     * 改成"整列精确填满"之后，行框永远装得下字形，不可能再被切。
     */
    val totalRatio = TOP_GAP_RATIO + LINE_H_RATIO + MID_GAP_RATIO + RAIL_H_RATIO + TICKS_RATIO
    var fsPx = (areaH / totalRatio).coerceAtLeast(1f)

    // 宽度再收一次：字串太宽时只缩字号，绝不横向拉伸（样片说明 §三 第一条）
    val style = TextStyle(
        fontSize = with(density) { fsPx.toSp() },
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.02).em,
        // 等宽数字：**这是"冒号保持居中"的关键**。
        // 默认的比例数字里 "1" 比 "2" 窄，"22:21" 的中间就会偏左/偏右
        // （实测偏了约 30px，左边 681px、右边 640px）。tnum 让每个数字占同样宽度，
        // 冒号永远落在框的正中 —— 样片里也是 tabular-nums。
        fontFeatureSettings = FONT_FEATURE_TABULAR,
        platformStyle = PlatformTextStyle(includeFontPadding = false)
    )
    val measured = measurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
    val maxW = areaW * WIDTH_FILL_RATIO
    if (measured.size.width > 0 && measured.size.width > maxW) {
        fsPx *= maxW / measured.size.width
    }
    fsPx.coerceIn(1f, areaH * 2f)
}

/* ---- 比例与常量（全部来自 02-时钟样片.html 的 .t6 段，逐条对应） ---- */

/** 翻页卡的宽高比（高 / 宽）：照真机翻页钟 880×800。 */
private const val CARD_ASPECT: Float = 0.909f

/** 翻页卡中缝高度：结构件，不是装饰线。 */
private val SeamHeight: Dp = 2.dp

/** 翻页动画时长（毫秒）。 */
private const val FLIP_MS: Int = 480

/** 翻页卡数字排版用的参考字号（只为拿一个可缩放的底稿，大小不影响外观）。 */
private val REFERENCE_FONT_SIZE: TextUnit = 100.sp

/** 数字行框的缩放目标宽（相对卡宽）。 */
private const val DIGIT_WIDTH_RATIO: Float = 0.92f

/** 数字行框的缩放目标高（相对卡高）。 */
private const val DIGIT_HEIGHT_RATIO: Float = 1.42f

/**
 * T6：数字上方的留白 = 0.02 × 数字字号。
 *
 * 样片 .t6 是"整块垂直居中"（上下行距相同），但真机上看下来数字离日期太远、
 * 离刻度尺太近（使用者 2026-11-28 实测反馈）。这里把一段行距拆成两段：
 * 上面留很小一截贴住日期，下面留一大截托住刻度尺。
 */
private const val TOP_GAP_RATIO: Float = 0.02f

/** T6：数字与刻度尺之间的行距 = 0.16 × 数字字号（比顶部留白大 8 倍）。 */
private const val MID_GAP_RATIO: Float = 0.16f

/** T6：刻度尺高 = 0.055 × 数字字号（样片 .t6 .scale height）。 */
private const val RAIL_H_RATIO: Float = 0.055f

/** T6：刻度标签行高 = 0.075 × 数字字号（样片 .t6 .ticks font-size）。 */
private const val TICKS_RATIO: Float = 0.075f

/** T6：刻度标签字号 = 0.075 × 数字字号。 */
private const val TICK_LABEL_RATIO: Float = 0.075f

/** T6：刻度总数（每格 30 分钟，48 格 = 24 小时）。 */
private const val TICK_COUNT: Int = 48

/** T6：指针帽宽 = 0.07 × 数字字号（样片 .t6 .mark::before width）。 */
private const val POINTER_CAP_RATIO: Float = 0.07f

/**
 * T6：数字行框高 = 字号 × 这个系数。
 *
 * 取 1.00（而不是更小的 0.88）：行框必须完整装下字形，否则超出的部分会被裁掉。
 * 真机实测行框 0.88 时字形下边缘会被切平，1.00 时墨迹高度从 584px 涨到 592px 才封顶，
 * 说明 0.88 确实切掉了底部一点点。0.723 是字形占行框的比例，1.0 留足上下呼吸位。
 */
private const val LINE_H_RATIO: Float = 1.00f

/**
 * 字形墨迹高占字号的比（实测 0.72）：用来把"字形块"在行框里垂直居中。
 * 只影响 baseline 落在第几行，不影响字号。
 */
private const val INK_HEIGHT_RATIO: Float = 0.72f

/** 等宽数字的 OpenType 特性名（tabular numerals）。 */
private const val FONT_FEATURE_TABULAR: String = "tnum"

/**
 * T6：数字的视觉上移量 = 0.13 × 字号。
 *
 * 这个数是**真机实测**反推的，三次实测的读数是：
 * - rise = 0     → 数字到日期 209px、到刻度尺 213px（重心正，但数字离日期太远）
 * - rise = 0.155 → 数字到日期 96px、到刻度尺 228px（离日期近了，但**重心明显偏高**）
 * - rise = 0.10  → 当前取值，目标是「上约 130px / 下约 194px」：
 *   仍然上小下大（使用者要的方向），但整块数字不会浮到画面上半部。

 *
 * 它只改 **baseline 落点**，不改行框高度，所以"整列精确填满框高"依然成立。
 */
private const val DIGIT_RISE_RATIO: Float = 0.10f

/** T6：数字可用宽占框宽的比例（样片 data-rw=".94"）。 */
private const val WIDTH_FILL_RATIO: Float = 0.94f

/** T6：刻度标签的五个锚点（样片 .ticks 里的五个 em）。 */
private val TICK_LABELS: List<String> = listOf("00", "06", "12", "18", "24")