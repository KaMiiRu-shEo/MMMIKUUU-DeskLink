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

    val gapH: Dp = with(density) { (dfPx * GAP_RATIO).toDp() }
    val railH: Dp = with(density) { (dfPx * RAIL_H_RATIO).toDp() }.coerceAtLeast(1.dp)
    val ticksH: Dp = with(density) { (dfPx * TICKS_RATIO).toDp() }

    val minutesOfDay = tick.hour * 60 + tick.minute
    val pointerFraction = (minutesOfDay / 1440f).coerceIn(0f, 1f)

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ① 数字：字号已经算好，这里只用它排版（不缩放、不拉伸）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                color = t.ink.copy(alpha = dimAlpha),
                fontSize = with(density) { dfPx.toSp() },
                lineHeight = with(density) { dfPx.toSp() },
                style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.02).em,
                maxLines = 1,
                softWrap = false
            )
        }

        // 数字与刻度尺之间那一段行距（样片 .t6 的 gap）
        Box(modifier = Modifier.height(gapH))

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
 * 量出「数字吃满这个框」所需的字号（px）。
 *
 * 口径与样片 fitOne 一致，只是把「按高度定字号 → 量宽 → 太宽就整号收小」重复四轮：
 * 1. 先假定字号，量出真实排布宽高；
 * 2. 按高度回算字号（让字形高吃到 headH 的 [HEAD_FILL_RATIO]）；
 * 3. 再按可用宽收一次（**只缩字号，不缩字形**）；
 * 4. 重复 4 轮收敛。
 *
 * 为什么必须实测而不是算：不同厂商字体的度量差得很远，
 * 「0.72 倍字号 ≈ 字形高」只是个起点，不能当公式用。
 */
@Composable
private fun rememberFitFontPx(
    measurer: TextMeasurer,
    text: String,
    areaW: Float,
    areaH: Float,
    density: Density
): Float = remember(text, areaW, areaH) {
    // 数字之外占掉的高度（以字号 df 为基准的倍数）：两段行距 + 刻度尺 + 标签行。
    // **注意单位**：df 本身已经是 px，所以这一项算出来就是 px，不能再乘 density
    // （第一版在这里多乘了一次 density=3.5，数字被压到框高的三分之一）。
    val reserved = GAP_RATIO * 2f + RAIL_H_RATIO + TICKS_RATIO

    /**
     * 字号从「想要的字形高」反推，而不是直接拿行框高当字号：
     * 行框里字形只占约 [INK_RATIO]（样片实测 0.723），
     * 直接给行框高，最后落在屏幕上的字会比预期小近三成 —— 第一版就是这么错的。
     */
    var fsPx = (areaH * 0.5f).coerceAtLeast(1f)

    repeat(4) {
        // 数字可用高 = 框高 − 下面那三行（都跟着 df 走）
        val headH = (areaH - fsPx * reserved).coerceAtLeast(areaH * 0.2f)
        // 先按高度反推字号：目标字形高 = headH × HEAD_FILL_RATIO
        fsPx = (headH * HEAD_FILL_RATIO) / INK_RATIO
        // 再按可用宽收一次（**只缩字号，不缩字形**）
        val style = TextStyle(
            fontSize = with(density) { fsPx.toSp() },
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.02).em,
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        )
        val measured = measurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
        val maxW = areaW * WIDTH_FILL_RATIO
        if (measured.size.width > 0 && measured.size.width > maxW) {
            fsPx *= maxW / measured.size.width
        }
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

/** T6：行间距 = 0.07 × 数字字号（样片 .t6 gap）。 */
private const val GAP_RATIO: Float = 0.07f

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

/** T6：目标字形高占「数字可用高」的比例（样片 data-rh=".8"）。 */
private const val HEAD_FILL_RATIO: Float = 0.80f

/**
 * 字形在行框里大约占多高（样片 fitOne 的 INK_H = 0.723）。
 *
 * 这个数不是拍脑袋来的：样片作者用真机同款字体量过，行框里上下各有一段留白。
 * 换字体会有几个百分点的偏差，但「行框高 ≠ 字形高」这件事在任何字体上都成立，
 * 所以按比例反推永远比「把行框高当字号」准。
 */
private const val INK_RATIO: Float = 0.723f

/** T6：数字可用宽占框宽的比例（样片 data-rw=".94"）。 */
private const val WIDTH_FILL_RATIO: Float = 0.94f

/** T6：刻度标签的五个锚点（样片 .ticks 里的五个 em）。 */
private val TICK_LABELS: List<String> = listOf("00", "06", "12", "18", "24")