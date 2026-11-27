package com.mmmikuuu.desklink.ui.clock

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlinx.coroutines.delay
import java.time.LocalDateTime

/**
 * 时钟页的主体（任务 90JL；2026-11-27 视觉改版）。
 *
 * ### 这一版为什么长这样
 * 使用者要求「整体布局类似原来的翻页时钟」。所以先量了真机上那个第三方翻页钟
 * （cn.youxiao.flitik，3200x1440 横屏），实测：
 *
 * - 日期行 y 110..229（高 120px），顶端居中；
 * - 两张翻页卡 x 544..2655、y 320..1119（每张 880x800），卡宽 = 屏宽的 27.5%；
 * - 两卡之间的缝 261px，卡面圆角 56px，卡面底色 RGB(33,33,34)。
 *
 * 关键发现：那个翻页钟并没有给桌宠留空白 —— 桌宠站在两卡之间那条缝上，
 * 直接压在卡片前面。所以本页也不留专门的桌宠区域。
 *
 * ### 秒怎么放（使用者要求「融合进表面」「保证视觉平衡」）
 * 秒做成**顶端中点向左右对称延伸的一根线**（[SecondsLine]），长度随秒数增长。
 *
 * 试过两种更"实体"的做法都不行：
 * 1. 印在右侧分卡的表面 —— 真机实测卡片区中心 1599.5、屏中心 1600，几何完全居中，
 *    但右侧多出一块小读数，**视觉重量**被拉过去，使用者两次反馈「中心偏右」；
 * 2. 放进两卡之间的缝里 —— 对称了，但它是画面正中一个小小的异物，仍然跳出构图。
 * 最终改成一条从中心生长的线：左右永远等长，走到第几秒都不会让画面偏一边。
 *
 * ### 三条硬约束
 * 1. 颜色只从 [LocalTokens] 取：本文件与 ui/clock 目录不许出现 Color(0x…) 字面量；
 * 2. 字号只用令牌：除翻页卡数字外，全部走 [Tokens.Font] 的五档；
 * 3. 不做发光 / 渐变 / 背景图：只有纯色底、卡片、文字。
 *
 * ### 动画与「减少动效」
 * 翻页（[FlipDigit]）与防烧屏漂移（[rememberDriftOffset]）都受 reduceMotion 控制：
 * 开关打开时一律瞬时到位、不发生位移，最终长相与关闭时完全一致。
 */
@Composable
internal fun ClockScreen(reduceMotion: Boolean) {
    val t = LocalTokens.current
    val clock = rememberSecondTick()
    val pcState by PcStateProvider.state.collectAsState()
    val pcName by PcStateProvider.pcName.collectAsState()
    val status = ClockLogic.statusLineOf(pcState, pcName)
    val dim = rememberNightDim()
    val drift = rememberDriftOffset(reduceMotion)

    // 布局口径：**时钟永远在屏幕正中央**。
    //
    // 为什么用 Box + 三层对齐，而不是 Column + weight：
    // 试过 Column（秒线 / 日期 / 卡片区 weight(1f) / 状态行），结果卡片重心被
    // 上方两块内容往下推，实测卡片中心 y=788、屏中心 720，整整低了 68px ——
    // 使用者反馈「中心不对」有一半来自这里。
    // 现在卡片单独 align(Center)，日期与状态各自贴边，三者互不挤压。
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(t.page)
            .symmetricSafePadding()
    ) {
        val landscape = maxWidth > maxHeight
        val screenW: Dp = maxWidth

        // 顶端：秒线**贴到最上沿**（不留内边距），日期紧跟在它下面
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            SecondsLine(second = clock.second, dimAlpha = dim)
            Spacer(modifier = Modifier.height(Tokens.Space.sm))
            DateLine(clock = clock, dimAlpha = dim)
        }

        // 右上角：在线状态只留一个点。
        //
        // 使用者说「在线状态可以用点表示放在更合适的位置」——
        // 原来底部居中的「● 在线 <PC_NAME>」占了整行、还把重心往下拽。
        // 现在只留一个 8dp 的圆点，贴在右上角，不参与构图；
        // 电脑名与文字状态退到无障碍语义里（读屏仍然念得出来）。
        StatusDot(
            status = status,
            dimAlpha = dim,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = Tokens.Space.md, end = Tokens.Space.md)
        )

        // 正中：翻页卡（整组参与防烧屏漂移）
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(x = drift.x, y = drift.y)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            if (landscape) {
                // 0.36 是按真机实测反推的：真机翻页钟单卡宽 880px（屏宽 3200 的 27.5%），
                // 但本页两侧要扣掉刘海安全区，可用宽度只有约 2435px，
                // 所以相对「可用宽度」的系数是 880/2435 ≈ 0.36，而不是 0.275。
                val cardW: Dp = screenW * 0.36f
                val cardH: Dp = cardW * CARD_ASPECT
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xxl)
                ) {
                    FlipCard(value = clock.hour, cardW = cardW, cardH = cardH,
                        reduceMotion = reduceMotion, dimAlpha = dim)
                    FlipCard(value = clock.minute, cardW = cardW, cardH = cardH,
                        reduceMotion = reduceMotion, dimAlpha = dim)
                }
            } else {
                val cardW: Dp = screenW * 0.62f
                val cardH: Dp = cardW * CARD_ASPECT
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Tokens.Space.xl)
                ) {
                    FlipCard(value = clock.hour, cardW = cardW, cardH = cardH,
                        reduceMotion = reduceMotion, dimAlpha = dim)
                    FlipCard(value = clock.minute, cardW = cardW, cardH = cardH,
                        reduceMotion = reduceMotion, dimAlpha = dim)
                }
            }
        }
    }
}

/**
 * 对称的安全区内缝（**这是「画面看起来偏右」的修复**）。
 *
 * 为什么不能直接用 displayCutoutPadding()：
 * 横屏时刘海在左侧，displayCutoutPadding 只给 left 加内缝（本机实测 138px），
 * 于是整块内容整体右移了半个刘海宽 —— 使用者第一次反馈「中心偏右」就是这一条。
 *
 * 这里改成：取左右两侧的较大值、同时加到左右两边，上下同理。
 * 既让开了刘海（内容不会压到挖孔），又保证内容仍然居中。
 */
@Composable
private fun Modifier.symmetricSafePadding(): Modifier {
    val cutout = WindowInsets.displayCutout
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    // WindowInsets.getXxx 返回的是像素 Int，必须转成 dp
    val left: Dp = with(density) { cutout.getLeft(density, layoutDirection).toDp() }
    val right: Dp = with(density) { cutout.getRight(density, layoutDirection).toDp() }
    val top: Dp = with(density) { cutout.getTop(density).toDp() }
    val bottom: Dp = with(density) { cutout.getBottom(density).toDp() }

    val horizontal: Dp = maxOf(left, right)
    val vertical: Dp = maxOf(top, bottom)
    return padding(start = horizontal, end = horizontal, top = vertical, bottom = vertical)
}
/**
 * 一张翻页卡：整块数字 + 中缝 + 翻页动画 + （可选）融合在表面上的秒。
 *
 * 动画怎么做的（不引第三方库、不用图片）：
 * 1. 目标是「上半页向下翻落」——用一个与卡片同宽、半卡高的上盖片表现；
 * 2. 数字变化时，上盖片绕中缝从 0 度转到 -90 度，同时渐隐；
 * 3. 时长 [FLIP_MS]，reduceMotion=true 时直接跳过。
 *
 * 为什么不做「两半各画一半数字」：那需要把同一段文字拆到两个裁剪区里精确对位，
 * 不同字体 / 字号下很容易差半像素，看起来像数字断了。上盖片在任何字号下都不会错位。
 *
 * @param second 非 null 时，把秒融合在这张卡的表面上（只有分卡传）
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

    // 动画口径：**整张卡面绕中缝翻转**，而不是「上半页翻、下半页不动」。
    //
    // 为什么放弃真正的两页折叠：数字在这个尺寸下几乎顶满卡片，上半页转起来时
    // 旧的上半会和新数字的上半叠在一块，看起来是两串数字糊在一起（真机截图已验证）。
    // 改成整面翻转之后画面里任何时刻只有一张卡面，不会有叠影。
    //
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

/**
 * 画一整块数字（卡片尺寸）。要「半个」时由父容器裁掉另一半 —— 父容器只设高度为半卡、
 * 并用 TopCenter / BottomCenter 对齐，露出来的自然就是上半或下半。
 *
 * 为什么不把数字拆成两段文字去排版：那样两次排版的基线可能差半个像素，
 * 上下两半拼起来会看到一条错位的缝。这里是同一份字形画两遍、只裁不同的半边，
 * 对齐永远精确。
 */
@Composable
private fun DigitFace(
    value: Int,
    cardW: Dp,
    cardH: Dp,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = Modifier
            .size(width = cardW, height = cardH)
            .then(modifier),
        contentAlignment = Alignment.Center
    ) {
        DigitText(value = value, cardW = cardW, cardH = cardH, dimAlpha = dimAlpha)
    }
}

/**
 * 只画卡片的上半边或下半边。
 *
 * 用**绘制裁剪**（clipRect）而不是「把容器高度设成半卡再让子内容溢出」：
 * 后者会被 Compose 的布局约束把子内容压成半高（试过 requiredSize 也没用，
 * 真机截图上就是「每一半里各画了一个完整的小数字」，上下拼不上）。
 * 绘制裁剪不改布局，永远不会被压。
 */
private fun Modifier.clipHalf(top: Boolean): Modifier = drawWithContent {
    val half = size.height / 2f
    clipRect(
        top = if (top) 0f else half,
        bottom = if (top) half else size.height
    ) {
        this@drawWithContent.drawContent()
    }
}

/**
 * 数字本体：先用固定参考字号排一次，拿到实测宽高，再按 X / Y 分别缩放到目标框。
 *
 * 为什么不用「按字号系数反推」：不同字体族字形在行框里高低不同，算出来要么偏小、
 * 要么溢出被圆角裁掉。先排版再缩放与字体、字号、系统字号缩放全都无关。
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
        style = TextStyle(
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        ),
        // 字体：系统无衬线 **Black**（比 Bold 更厚）。翻页钟的数字是实心的块面，
        // Bold 在这个尺寸下笔画还是偏细，看着发飘。
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Black,
        // 字距收紧：两位数字要贴成一个整体，而不是两个孤立字符
        letterSpacing = (-0.05).em,
        textAlign = TextAlign.Center,
        maxLines = 1,
        onTextLayout = { textSize = it.size }
    )
}

/**
 * 翻页卡的宽高比（高 / 宽）。
 *
 * **直接照真机那个翻页钟来**：卡 880x800，高/宽 = 0.909。
 * （使用者 2026-11-27：「比例可以参考之前翻页时钟的比例」。）
 *
 * 中间走过弯路：一度为了迁就系统等宽字体的字形，把卡压扁到 0.65，
 * 结果整体就不像翻页钟了。现在数字是「先排版再缩放」，可以自由拉伸、
 * 不再受字体字形限制，所以卡片比例可以老老实实回到真机的 0.909。
 */
private const val CARD_ASPECT: Float = 0.909f

/** 中缝高度：翻页卡的结构件（那道横向折缝），不是装饰线。 */
private val SeamHeight: Dp = 2.dp

/** 翻页动画时长（毫秒）：上盖片从 0 度转到 -90 度用这么久。 */
private const val FLIP_MS: Int = 480

/**
 * 数字排版用的参考字号。
 *
 * 只是为了拿到一个可缩放的底稿：最终尺寸由 [DIGIT_WIDTH_RATIO] / [DIGIT_HEIGHT_RATIO]
 * 决定，参考字号取多大都不影响外观（取 100sp 是为了排版精度够）。
 */
private val REFERENCE_FONT_SIZE = 100.sp

/**
 * 数字「行框」的缩放目标宽度（相对卡片宽度）。
 *
 * 注意：这里缩放的是**文字的行框**，不是字形本身。真机实测行框里字形只占
 * 约 85% 宽、62% 高，所以要让字形占到卡宽 85%，行框就得放到 85 / 0.85 = 1.0 卡宽。
 */
private const val DIGIT_WIDTH_RATIO: Float = 0.92f

/**
 * 数字「行框」的缩放目标高度（相对卡片高度）。
 *
 * 字形只占行框约 62% 高，所以要让字形占到卡高 87%（真机翻页钟的数字就是 87%），
 * 行框得放到 87 / 0.62 ≈ 1.40 卡高 —— 行框比卡片高没关系，空白会被卡片裁掉，
 * 字形本身正好落在卡内，而且纵向被拉长，正是翻页钟那种瘦高形。
 */
private const val DIGIT_HEIGHT_RATIO: Float = 1.42f

/** 秒线的高度：一根 2dp 的细线，不是装饰。 */
private val SecondsLineHeight: Dp = 3.dp

/**
 * 秒线：从**顶端中点**向左右两侧对称延伸，长度随秒数增长（0 秒 → 几乎无，60 秒 → 全长）。
 *
 * ### 为什么用一根线而不是一个数字
 * 使用者要的是「秒从顶端中点向两边按秒数延伸出直线」——秒因此不再是画面里的
 * 一个独立物件（那会破坏对称），而变成**一条从中心对称生长的线**：
 * 它天然居中，左右永远等长，无论走到第几秒都不会让画面偏一边。
 *
 * 长度口径：满一分钟时两侧各伸出屏宽的 26%（合计 52%），
 * 这样它看起来是「顶部的一条标尺」，而不是把整屏横着切开。
 */
@Composable
private fun SecondsLine(second: Int, dimAlpha: Float) {
    val t = LocalTokens.current
    // 0..59 秒 → 0..1；加 1 是为了「第 0 秒」也有一小段，不然整分钟开头看着像坏了
    val progress = (second.coerceIn(0, 59) + 1) / 60f
    val fraction = progress * MAX_LINE_FRACTION

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(SecondsLineHeight),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .height(SecondsLineHeight)
                .background(t.inkSecondary.copy(alpha = dimAlpha * 0.72f))
        )
    }
}

/** 秒线满一分钟时的总长度占屏宽的比例。 */
private const val MAX_LINE_FRACTION: Float = 1.0f
/**
 * 日期行：月日 + 星期，顶端居中。
 *
 * 秒不放在这里 —— 它是顶端那根从中心向两侧生长的线（见 [SecondsLine]）。
 * 日期行的字号走 [Tokens.Font.clockMedium]（40sp 那一档）。
 */
@Composable
private fun DateLine(clock: ClockTick, dimAlpha: Float, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Text(
        // 使用者要求「日期的字数可以多一些」：补上年份，整行变成
        // 「2026 年 11 月 28 日 星期六」，一眼能看全日期。
        text = stringResource(
            R.string.clock_date_full,
            clock.year,
            clock.month,
            clock.dayOfMonth
        ) + "  " + stringResource(weekdayResOf(ClockLogic.weekdayIndex(clock.dayOfWeek))),
        modifier = modifier.fillMaxWidth(),
        color = t.inkTertiary.copy(alpha = dimAlpha),
        // 日期缩小到 bodyLarge 一档：原来用 display（28sp）压在两张卡上方太抢，
        // 使用者的原话是「日期也缩小并往上贴一些」。日期是辅助信息，不该和时钟争。
        fontSize = Tokens.Font.bodyLarge,
        // 字距收紧（使用者要求「字间距调小」）：日期是一句短语，字要连成气
        letterSpacing = (-0.2).sp,
        textAlign = TextAlign.Center,
        maxLines = 1
    )
}

/**
 * 在线状态：**只有一个圆点**，贴在右上角。
 *
 * 为什么从「一行文字」退化成一个点：使用者说「在线状态可以用点表示放在更合适的位置」。
 * 原来底部那条「● 在线 <PC_NAME>」横跨整行，既是唯一的非对称元素，
 * 又把视觉重心往下拽。现在只留 8dp 的点，颜色表示状态：
 * 绿=在线、青=连接中、灰=离线、红=出错。
 *
 * 文字信息没丢：挂在 contentDescription 上，读屏仍然会念「在线 · <PC_NAME>」。
 */
@Composable
private fun StatusDot(status: ClockLogic.StatusLine, dimAlpha: Float, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    val color: Color = when (status.kind) {
        ClockStatus.ONLINE -> t.success
        ClockStatus.CONNECTING -> t.accent
        ClockStatus.OFFLINE -> t.inkTertiary
        ClockStatus.ERROR -> t.danger
    }
    val label = stringResource(statusTextResOf(status.kind))
    val spoken = if (status.showPcName) label + " · " + status.pcName else label

    Box(
        modifier = modifier
            .size(Tokens.Space.sm)
            .clip(CircleShape)
            .background(color.copy(alpha = dimAlpha))
            .semantics { contentDescription = spoken }
    )
}
/** 漂移偏移（防烧屏用）。 */
private data class DriftOffset(val x: Dp, val y: Dp)

/**
 * 防烧屏漂移：每 4 分钟换一个位置，在 ±12dp 内走四个角。
 *
 * **说清楚它到底有没有用**：这台手机的屏幕是 LCD（mMaxLuminance=420、
 * hdrCapabilities 只有 4 类、无 allmSupported），不是 OLED。烧屏是 OLED 的
 * 有机发光材料老化问题，LCD 不会烧屏，最多有轻微、可恢复的图像残留。
 * 所以这条的收益接近于零，真正的作用是「让画面看起来不是一直钉死在原地」。
 *
 * 使用者若觉得没必要，把「减少动效」打开即可完全关掉漂移。
 */
@Composable
private fun rememberDriftOffset(reduceMotion: Boolean): DriftOffset {
    val offsets = remember {
        listOf(
            DriftOffset(0.dp, 0.dp),
            DriftOffset(DriftMax, DriftMax),
            DriftOffset(-DriftMax, DriftMax),
            DriftOffset(-DriftMax, -DriftMax)
        )
    }
    val index by produceState(initialValue = 0) {
        if (reduceMotion) return@produceState
        while (true) {
            delay(DriftIntervalMs)
            value = (value + 1) % offsets.size
        }
    }
    return if (reduceMotion) offsets[0] else offsets[index]
}

/** 漂移幅度：±12dp（补偿量，不是间距，所以不走 Tokens.Space）。 */
private val DriftMax: Dp = 12.dp

/** 漂移换位间隔：4 分钟。 */
private const val DriftIntervalMs: Long = 4L * 60L * 1000L

/**
 * 夜间降亮：22:00–07:00 把文字压到 62% 不透明度。
 *
 * 为什么用 alpha 而不是改颜色：颜色必须来自令牌，copy(alpha=…) 不改色相、
 * 只降亮度，仍然落在同一套令牌上（不会新造一个「夜景绿」）。
 */
@Composable
private fun rememberNightDim(): Float {
    val hour by produceState(initialValue = LocalDateTime.now().hour) {
        while (true) {
            value = LocalDateTime.now().hour
            delay(60_000L)
        }
    }
    return if (hour >= 22 || hour < 7) NIGHT_ALPHA else 1f
}

/** 夜间亮度系数。 */
private const val NIGHT_ALPHA: Float = 0.62f

/** 时钟需要的时间字段。 */
internal data class ClockTick(
    val year: Int,
    val hour: Int,
    val minute: Int,
    val second: Int,
    val month: Int,
    val dayOfMonth: Int,
    /** ISO 星期：周一 = 1 … 周日 = 7。 */
    val dayOfWeek: Int
)

/**
 * 每秒刷新一次的时间源。
 *
 * 这一版要显示秒，所以从「每分钟」改成「每秒」。仍然用 produceState：
 * 界面离开组合时协程自动取消，不会在后台留一个每秒醒的循环。
 *
 * 醒来时刻对齐到下一个整秒（1000 − 当前毫秒），秒跳不会比真实时间晚。
 */
@Composable
private fun rememberSecondTick(): ClockTick {
    val tick by produceState(initialValue = readClockTick()) {
        while (true) {
            val now = LocalDateTime.now()
            value = ClockTick(
                year = now.year,
                hour = now.hour,
                minute = now.minute,
                second = now.second,
                month = now.monthValue,
                dayOfMonth = now.dayOfMonth,
                dayOfWeek = now.dayOfWeek.value
            )
            delay(ClockLogic.millisUntilNextSecond(now.nano / 1_000_000))
        }
    }
    return tick
}

/** 首次组合时立刻算一次，避免第一帧空着。 */
private fun readClockTick(): ClockTick {
    val now = LocalDateTime.now()
    return ClockTick(
        year = now.year,
        hour = now.hour,
        minute = now.minute,
        second = now.second,
        month = now.monthValue,
        dayOfMonth = now.dayOfMonth,
        dayOfWeek = now.dayOfWeek.value
    )
}

/** 星期下标（0 = 周一 … 6 = 周日）→ 文案资源；越界按周一。 */
private fun weekdayResOf(index: Int): Int = when (index) {
    0 -> R.string.clock_weekday_mon
    1 -> R.string.clock_weekday_tue
    2 -> R.string.clock_weekday_wed
    3 -> R.string.clock_weekday_thu
    4 -> R.string.clock_weekday_fri
    5 -> R.string.clock_weekday_sat
    else -> R.string.clock_weekday_sun
}

/** 连接状态 → 文案资源。 */
private fun statusTextResOf(kind: ClockStatus): Int = when (kind) {
    ClockStatus.ONLINE -> R.string.clock_status_online
    ClockStatus.CONNECTING -> R.string.clock_status_connecting
    ClockStatus.OFFLINE -> R.string.clock_status_offline
    ClockStatus.ERROR -> R.string.clock_status_error
}