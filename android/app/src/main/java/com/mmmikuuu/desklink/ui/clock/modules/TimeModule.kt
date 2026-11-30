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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringResource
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
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
import com.mmmikuuu.desklink.R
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
    // 分派口径（任务 90JL9 收紧）：**每个已登记变体都有独立分支**，一个都不许共用 else。
    //
    // 两件事一起做：
    // ① 分派键从裸字符串改成映射表 ClockRenderers —— 每个已登记变体在表里都有一项，
    //    单测逐项断言「表 ↔ 注册表」一一对应，多一个少一个都红；
    // ② T1 原先挤在 else 里（else 的语义是「认不出来的脏短码」），现在它有独立分支。
    //    否则删掉 T1 的分支也不会有任何报错 —— 它照样能画出来，只是「没有实现证据」。
    when (ClockRenderers.of(slot.variant)) {
        // T1 翻页卡：两块卡拼 HH:mm
        ClockRenderer.FLIP_CARD -> FlipCardTime(
            slot = slot,
            hour = tick.hour,
            minute = tick.minute,
            reduceMotion = reduceMotion,
            dimAlpha = dimAlpha,
            modifier = modifier
        )
        // T6 日刻度：**只画数字**（默认布局用它）。刻度尺已拆成独立的 rail 模块（90JL6），
        // 这样拖 time 时刻度不会跟着走，编辑框也只框住数字。
        ClockRenderer.DAY_DIAL -> DayDialTime(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
        // T5 竖排时刻表：时 / 分各一列
        ClockRenderer.STACKED_TIME -> StackedTime(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
        // T2 读数板：上下通栏细线 + 大号数字 + 右侧秒数
        ClockRenderer.READOUT -> ReadoutTime(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：只有「映射表里查不到」才会走到这里 —— 正常路径不可能，
        // 因为单测把「注册表 ↔ 渲染器表」一一对应钉死了（多一个少一个都红）。
        // 保持与 T1 相同的形态，保证任何异常输入都不会画出一片空白。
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
 * T5 竖排时刻表（2026-11-29 新增：修「预设3 布局异常」）
 *
 * 为什么必须补这个实现：`ClockPresets.VERTICAL`（竖构时刻表）给 time 的是
 * 0.22 × 0.62 的**窄高框**，而 T5 之前没有实现、回落到了 T1 的双翻页卡 ——
 * 两张卡在 0.22 宽的框里每张只剩 0.11，卡宽按高度反算又远超框宽，
 * 结果就是溢出 / 重叠 / 糊成一团，用户看到的就是「预设3 布局异常」。
 *
 * 结构照协议 §4.3 与样片 .t5：「时」「分」各一列，列头是小字，中间一道细线。
 * 字号按**列宽与行高两者取小**来定，所以窄框里不会溢出去。
 * ========================================================================== */

@Composable
private fun StackedTime(
    slot: ModuleSlot,
    tick: ClockTick,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()

    // 两列 + 中间一道分割线；列宽 = 框宽扣掉分割线再二等分
    val divider: Dp = 1.dp
    val colWidthPx = ((slot.width - with(density) { divider.toPx() }) / 2f)
        .coerceAtLeast(1f)

    // 字号：既要能被列宽装下（两位数字），也不许高过一半框高太多
    val hourText = ClockLogic.pad2(tick.hour)
    val minuteText = ClockLogic.pad2(tick.minute)
    val labelSizePx = with(density) { Tokens.Font.caption.toPx() } * slot.scale

    // 每列可用高 = 框高 - 列头（上下各一条） - 间距；数字字号取列宽与列高的较小值。
    //
    // 2026-11-29 真机修正：上一版把 numberAreaH 当成"数字行框高"传给按高度收字号，
    // 但列头占掉的高度算重复了（labelH 只该扣一次，不是两次），而且没有把
    // 「数字本身的行高」和「列头」分开算 —— 结果 1503 的 "3" 被切在框外。
    // 现在改为：列头各占一行、数字独占剩下的全部高度，且宽高都只收一次。
    val labelH = labelSizePx * 1.6f
    val gap = slot.height * 0.03f
    val numberAreaH = (slot.height - labelH - gap * 2f).coerceAtLeast(1f)

    val fontPx = remember(hourText, colWidthPx, numberAreaH) {
        measureFittingFont(
            measurer = measurer,
            text = hourText,
            maxWidthPx = colWidthPx * 0.88f,
            density = density,
            maxHeightPx = numberAreaH
        ).coerceAtLeast(1f)
    }

    Row(
        modifier = modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 时
        StackedColumn(
            label = stringResource(R.string.clock_t5_hour),
            value = hourText,
            fontPx = fontPx,
            labelSizePx = labelSizePx,
            colWidth = with(density) { colWidthPx.toDp() },
            dimAlpha = dimAlpha,
            modifier = Modifier.weight(1f)
        )
        // 中间分割线：竖排时刻表的结构件，不是装饰
        Box(
            modifier = Modifier
                .width(divider)
                .fillMaxHeight()
                .padding(vertical = Tokens.Space.lg)
                .background(t.line.copy(alpha = dimAlpha))
        )
        // 分
        StackedColumn(
            label = stringResource(R.string.clock_t5_minute),
            value = minuteText,
            fontPx = fontPx,
            labelSizePx = labelSizePx,
            colWidth = with(density) { colWidthPx.toDp() },
            dimAlpha = dimAlpha,
            modifier = Modifier.weight(1f)
        )
    }
}

/** T5 的一列：小字列头 + 大号数字。 */
@Composable
private fun StackedColumn(
    label: String,
    value: String,
    fontPx: Float,
    labelSizePx: Float,
    colWidth: Dp,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    Column(
        modifier = modifier.fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = label,
            color = t.inkTertiary.copy(alpha = dimAlpha),
            fontSize = with(density) { labelSizePx.toSp() },
            maxLines = 1
        )
        // fontFeatureSettings 不是 Text 的参数，必须走 style（TextStyle 才有这个字段）
        Text(
            text = value,
            color = t.ink.copy(alpha = dimAlpha),
            style = TextStyle(
                fontSize = with(density) { fontPx.toSp() },
                lineHeight = with(density) { fontPx.toSp() },
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = FONT_FEATURE_TABULAR,
                platformStyle = PlatformTextStyle(includeFontPadding = false)
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

/* ============================================================================
 * T2 读数板（2026-11-29 新增：「仪表读数」预设用）
 * ========================================================================== */

@Composable
private fun ReadoutTime(
    slot: ModuleSlot,
    tick: ClockTick,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val text = ClockLogic.formatHourMinute(tick.hour, tick.minute)

    // 上下通栏细线占掉一小截，剩给数字
    val ruleGap = slot.height * 0.14f
    val numberAreaH = (slot.height - ruleGap * 2).coerceAtLeast(1f)
    val fontPx = remember(text, slot.width, numberAreaH) {
        measureFittingFont(measurer, text, slot.width * 0.86f, density, numberAreaH)
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 上细线
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(1.dp)
                .background(t.line.copy(alpha = dimAlpha))
        )
        // 数字
        Text(
            text = text,
            modifier = Modifier.align(Alignment.Center),
            color = t.ink.copy(alpha = dimAlpha),
            style = TextStyle(
                fontSize = with(density) { fontPx.toSp() },
                lineHeight = with(density) { fontPx.toSp() },
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = FONT_FEATURE_TABULAR,
                letterSpacing = (-0.02).em,
                platformStyle = PlatformTextStyle(includeFontPadding = false)
            ),
            maxLines = 1,
            softWrap = false
        )
        // 下细线
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(1.dp)
                .background(t.line.copy(alpha = dimAlpha))
        )
        // 右侧秒数（T2 的特征：秒并入读数板，所以秒线模块在预设里是隐藏的）
        Text(
            text = ClockLogic.pad2(tick.second),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = Tokens.Space.sm, bottom = Tokens.Space.xs),
            color = t.accent.copy(alpha = dimAlpha),
            fontSize = with(density) { (fontPx * 0.16f).toSp() },
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
    }
}

/**
 * 量出「这段文字能在给定宽高里放下」的最大字号（px）。
 *
 * 两步闭式解，不迭代：先按**宽**量一次真实的排版宽度，再按**高**收一次，取较小者。
 * 为什么不假设字形占行框的比例：那个比例随字体族浮动，估偏就会溢出或被裁。
 */
private fun measureFittingFont(
    measurer: TextMeasurer,
    text: String,
    maxWidthPx: Float,
    density: Density,
    maxHeightPx: Float
): Float {
    if (maxWidthPx <= 0f || maxHeightPx <= 0f) return 1f
    // 先用一个基准字号量出"单位字号的宽高"，再按比例缩到目标框
    val probePx = 100f
    val probe = measurer.measure(
        text = text,
        style = TextStyle(
            fontSize = with(density) { probePx.toSp() },
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = FONT_FEATURE_TABULAR,
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        ),
        maxLines = 1,
        softWrap = false
    )
    val w = probe.size.width.toFloat()
    val h = probe.size.height.toFloat()
    if (w <= 0f || h <= 0f) return 1f
    return minOf(maxWidthPx / w, maxHeightPx / h) * probePx
}


/* ============================================================================
 * T6 日刻度（本期新增；与 02-时钟样片.html 的 .t6 结构一一对应）
 * ========================================================================== */

/**
 * T6「日刻度」：**只画数字**（刻度尺 / 标签 / 指针已经拆到 RailModule，见 90JL6）。
 *
 * 为什么要拆：原来数字和刻度画在同一个框里，拖 time 时刻度被迫跟着走，
 * 编辑框也只能把两块一起框住（框比数字大很多）。拆分之后两者互不牵连。
 *
 * 拆开之后这里必须守住三件事，否则「视觉与改造前一致」就不成立：
 * 1. **字号口径不变**：仍然按原来的整列总比例 [DayDialSpec.DIGIT_TOTAL_RATIO] 解算 ——
 *    不是"只剩数字了就按数字高算"，否则数字会顺带被放大一圈；
 * 2. **默认布局里 time 的框一个坐标都没改**（依旧 0.1207 / 0.1681 / 0.7585 / 0.6646），
 *    数字仍然按自己的墨迹中心对准框中心；
 * 3. **不再画任何刻度**：48 格、指针、00/06/12/18/24 标签全部只由 RailModule 输出。
 *
 * 原来刻度"往下落 0.13 × 数字字号"的量，现在体现在默认布局里 rail 的 y 坐标上：
 * 下落量恰好等于刻度区域自身高度，所以 rail 的顶边 = time 的底边，视觉位置不变。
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

    // **为什么是"数字自己居中"而不是"整列居中"**（使用者 2026-11-28 的要求）：
    // 整列居中是「数字 + 刻度尺 + 标签」三块作为一个整体居中，
    // 结果这一列的重心被下面两块往下拉，数字本身落到了画面上半部
    // （实测数字墨迹中心 534.5px，而屏幕中心是 720px，偏上了 186px）。
    // 现在把数字按**自己的墨迹中心**对到框中心（框中心 = 屏中心 720px）。
    // 刻度拆走之后这条仍然成立：数字的落点只由 time 的框决定，与 rail 在哪无关。
    Box(modifier = modifier.fillMaxSize()) {

        // ① 数字：墨迹的中心正好落在框的正中。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val layout = measurer.measure(
                        text = text,
                        style = digitTextStyle(dfPx, density),
                        maxLines = 1,
                        softWrap = false
                    )
                    val textW = layout.size.width.toFloat()
                    val firstBaseline = layout.firstBaseline

                    // 字形墨迹在行框里不是垂直居中的（上方留白比下方大），
                    // 所以要按"墨迹中心"来算，而不是按"行框中心"。
                    // 实测占位：墨迹顶 ≈ baseline − 0.86×字号，墨迹高 ≈ 0.72×字号。
                    val glyphH = dfPx * DayDialSpec.INK_HEIGHT_RATIO
                    // 让墨迹中心 = 框中心（size.height / 2），再补一个实测小偏差。
                    //
                    // 为什么要补：INK_HEIGHT_RATIO（0.72）是"字形墨迹占字号"的近似值，
                    // 用它的**一半**去反推中心，估算误差会被放大到位置误差上。
                    // 真机实测：不补时数字中心 705.5px、屏幕中心 720px（偏上 14.5px）；
                    // 14.5 / 字号(≈792) ≈ 0.018，所以往下补 0.018 × 字号 正好对中。
                    val targetBaseline = size.height / 2f + glyphH / 2f +
                        dfPx * DayDialSpec.DIGIT_CENTER_FIX_RATIO

                    drawText(
                        textLayoutResult = layout,
                        color = t.ink.copy(alpha = dimAlpha),
                        topLeft = Offset(
                            x = (size.width - textW) / 2f,
                            // drawText 的 topLeft 是"行框左上角"，补回 baseline 差
                            y = targetBaseline - firstBaseline
                        )
                    )
                }
        )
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
    fontFeatureSettings = DayDialSpec.FONT_FEATURE_TABULAR,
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
    val totalRatio = DayDialSpec.DIGIT_TOTAL_RATIO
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
        fontFeatureSettings = DayDialSpec.FONT_FEATURE_TABULAR,
        platformStyle = PlatformTextStyle(includeFontPadding = false)
    )
    val measured = measurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
    val maxW = areaW * DayDialSpec.WIDTH_FILL_RATIO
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
 * 等宽数字的 OpenType 特性名（tabular numerals）。
 *
 * T2 / T5 这两个不用 T6 口径的变体也用同一串；T6 与 rail 共用的一份在
 * [DayDialSpec.FONT_FEATURE_TABULAR]，两处值保持一致（都是 "tnum"）。
 */
private const val FONT_FEATURE_TABULAR: String = "tnum"

