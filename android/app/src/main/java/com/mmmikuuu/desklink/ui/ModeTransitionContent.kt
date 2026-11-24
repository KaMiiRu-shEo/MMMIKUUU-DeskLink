package com.mmmikuuu.desklink.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.mode.ModeTransitionTarget
import com.mmmikuuu.desklink.ui.theme.DisplayTextStyle
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlin.math.ceil

/*
 * 模式切换遮罩的「一整屏内容」（任务 90IA）。
 *
 * 90I 交付的是纯色遮罩；本文件把它升级成**标题 + 背景图**的过渡页，
 * 但只负责「画什么」：窗口怎么加、什么时候收、首帧怎么回执，全部还留在
 * ui/TransitionOverlay.kt 的 ModeTransitionOverlay / ModeTransitionWindow 里 ——
 * 不新建第二套全屏窗口，也不碰 core/ModeController.kt 的转场门。
 *
 * 两条不能破的视觉口径：
 * 1. **出现即不透明**：底色从第一帧就是令牌 page，没有淡入（加了淡入会先露出系统硬切）；
 * 2. **无图也要好看**：背景图为空时只铺令牌底色 + 标题，不空白、不白闪、不崩。
 */

/**
 * 模式切换遮罩的**纯规则**（JVM 单测直接覆盖，不依赖 Android 视图）。
 *
 * 这里只做三件事：目标模式 → 标题资源、蒙层比例 → 实际透明度、无图时的回退色。
 * Compose 只按这些结果画，不许在 Composable 里另写一套判断。
 */
internal object ModeTransitionStyle {

    /**
     * 有背景图时，蒙层强度的可读性下限（%）。
     *
     * 与任务 13 的过渡页同一条判据（见 13-报告.md）：设置页允许把 scrimPercent 调到 0，
     * 但白字压在浅色照片上会直接看不见，所以**有图**时至少 35%。
     * 无图时不压蒙层：令牌底色本身就是近黑（#0B0B10），已经够深。
     */
    const val MIN_IMAGE_SCRIM_PERCENT: Int = 35

    /**
     * 目标模式 → 标题文案资源。
     *
     * 三种切换各一句，全部动词开头（与「正在唤醒电脑…」同一口径）：
     * - 进桌面（等 Launcher 到前台）；
     * - 进桌搭（等桌搭前台应用）；
     * - 回主面板（等 DeskLink 自己的 MainActivity）。
     *
     * 映射只此一份：界面、日志、单测都从这里取，避免「日志说进桌面、画面写回面板」。
     */
    fun titleResOf(target: ModeTransitionTarget): Int = when (target) {
        ModeTransitionTarget.LAUNCHER -> R.string.mode_transition_title_desktop
        ModeTransitionTarget.DESK_FOREGROUND -> R.string.mode_transition_title_desk
        ModeTransitionTarget.CONSOLE -> R.string.mode_transition_title_console
    }

    /**
     * 背景图上压多厚的蒙层（0f–0.8f）。
     *
     * 复用了主面板 / 悬浮面板 / 过渡页共用的 [scrimAlpha]（全 App 唯一钳位实现）：
     * - 有图：[MIN_IMAGE_SCRIM_PERCENT] 是下限，用户调得更高就按用户的（上限仍是 80%）；
     * - 无图：返回 0f，连这层蒙层都不画（令牌底色已经是不透明近黑）。
     */
    fun scrimAlphaFor(hasBackground: Boolean, scrimPercent: Int): Float =
        if (hasBackground) {
            scrimAlpha(scrimPercent, floorPercent = MIN_IMAGE_SCRIM_PERCENT)
        } else {
            0f
        }

    /**
     * 无背景图时的底色（ARGB）。
     *
     * 直接用令牌 page，**不许**退回平台白 / 透明：窗口 View 在 onCreate 里先把它铺满，
     * Compose 首帧之前屏幕就已经是不透明的，这正是「不许白闪」的底层保障。
     */
    fun baseBackgroundArgb(): Int = Tokens.Dark.page.toArgb()

    /** 采样倍数的上限：防止超大图 + 异常尺寸导致 `sample * 2` 溢出。 */
    private const val MAX_SAMPLE: Int = 1 shl 16

    /**
     * 解码后的像素预算（最多约 6MP，ARGB_8888 约 24MB）。
     *
     * centerCrop 要铺满屏幕，理论上需要「整张图按 cover 放大后的尺寸」，
     * 一张 4000×3000 的照片会因此被要求解码 48MB —— 这正是铁律禁止的。
     * 所以先用 [coverSampleSize] 保住**可见裁切区**，再用这个预算兜底。
     */
    const val MAX_DECODE_PIXELS: Long = 6_000_000L

    /**
     * **centerCrop** 模式下的采样倍数（2 的幂）。
     *
     * 与 fitCenter 的 [TransitionRules.calculateInSampleSize] 不同：铺满屏幕时图片会被放大到
     * 「宽高至少覆盖 View」，真正显示的是中间裁切出来的那一块，不是整张图。
     * 因此这里的目标是「裁切后剩下的那块仍达到屏幕分辨率」，而不是「整张图塞进 View」。
     *
     * 例：4000×3000 铺进 1440×3200（竖屏）
     * - cover 缩放 1.067 → 可见裁切区 = 1350×3000；
     * - 采样 2 后解码 2000×1500：宽度够、高度不够（1500 < 3000），但整张解码是 12MP（48MB）；
     * - 由 [MAX_DECODE_PIXELS] 兜底，最终取 **2**（2000×1500，约 12MB），不会整张进内存。
     *
     * @return 1 表示原图不大、不需要采样；任何情况下解码像素数都受 [MAX_DECODE_PIXELS] 约束
     */
    fun coverSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        viewWidth: Int,
        viewHeight: Int
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return 1

        // cover 缩放：宽高各自能盖住 View 时取更大的那个
        val coverScale = maxOf(
            viewWidth.toDouble() / srcWidth.toDouble(),
            viewHeight.toDouble() / srcHeight.toDouble()
        )
        // 真正会显示的那块（中心裁切）在原图坐标系里的尺寸
        val cropWidth = ceil(viewWidth / coverScale).toInt().coerceAtLeast(1)
        val cropHeight = ceil(viewHeight / coverScale).toInt().coerceAtLeast(1)

        var sample = 1
        while (sample < MAX_SAMPLE) {
            val next = sample * 2
            // 再翻一倍后，裁切区还够不够清晰
            val stillSharp = srcWidth / next >= cropWidth && srcHeight / next >= cropHeight
            // 当前这一档有没有超过像素预算
            val overBudget =
                (srcWidth / sample).toLong() * (srcHeight / sample).toLong() > MAX_DECODE_PIXELS
            // 又不够清晰、又没超预算 → 已经是最合适的档位
            if (!stillSharp && !overBudget) break
            sample = next
        }
        return sample
    }
}

/**
 * 模式切换遮罩的一整屏内容：背景图（centerCrop 铺满）+ 蒙层 + 居中偏上的标题。
 *
 * 缩放方式由使用者在 90IA 收尾时拍板为 `centerCrop`（任务文件 §六 决策 2 的选项）：
 * 图片铺满全屏、按中心裁切，不留令牌底色边；没有背景图时仍然是整屏令牌底色 + 标题。
 *
 * @param target 目标模式；只在 [title] 为空时用来回退查标题，保证映射仍然只有一处
 * @param title 标题文案（由调用方按 [ModeTransitionStyle.titleResOf] 查好，便于一起写日志）
 * @param background 已经**降采样解码好**的背景图；null = 没有图 / 读图失败，只铺令牌底色
 * @param scrimPercent 设置里的蒙层强度（%），有图时实际不会低于 35%
 * @param modifier 只有测试 / 预览需要改尺寸时才传；正常运行不用管
 * @param reduceMotion 设置里的「减少动效」：true 时标题下的加载点不再跳动（静态三点）
 */
@Composable
internal fun ModeTransitionContent(
    target: ModeTransitionTarget,
    title: String,
    background: ImageBitmap?,
    scrimPercent: Int,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = false
) {
    // 标题：调用方给的就用；空串才回退到「按目标模式查资源」，两种来源不会打架
    val resolvedTitle = if (title.isBlank()) {
        stringResource(ModeTransitionStyle.titleResOf(target))
    } else {
        title
    }
    val scrimAlpha = ModeTransitionStyle.scrimAlphaFor(background != null, scrimPercent)

    Box(
        modifier = modifier
            .fillMaxSize()
            // 令牌底色：既是「没有背景图」时的回退，也是背景图解码完成之前的底色。
            // 它和窗口 View 的 setBackgroundColor 是同一个色，所以首帧之前也不会白闪。
            .background(Tokens.Dark.page)
            // 转场期间吞掉点击：不把触摸传给被盖住的旧界面（90I 的既有行为）
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
        if (background != null) {
            Image(
                bitmap = background,
                // 纯背景图，没有任何信息含义，读屏时跳过
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                // centerCrop：铺满全屏、按中心裁切（90IA 收尾拍板）；留白不再出现，
                // 底色只在「图还没解码完 / 没有图」时露出来
                contentScale = ContentScale.Crop
            )
            // 蒙层在图片之上、文字之下；无图时 scrimAlpha 是 0，这一层根本不存在
            if (scrimAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Tokens.Dark.page.copy(alpha = scrimAlpha))
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                // 左右留白用令牌 Space.xl（24dp），长标题也不会贴到屏幕边缘
                .padding(horizontal = Tokens.Space.xl),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 「居中偏上」：标题中心大约落在屏幕高度的 38% 处（比正中高 12%）。
            // 用两个 weight 而不是写死 offset，横竖屏与不同分辨率都按比例跟随。
            Spacer(Modifier.weight(0.38f))
            Text(
                text = resolvedTitle,
                modifier = Modifier.fillMaxWidth(),
                style = DisplayTextStyle.copy(
                    // 主文字色：令牌 ink（深色侧 #F2F6FA），与过渡页 / 主面板同一口径
                    color = Tokens.Dark.ink,
                    textAlign = TextAlign.Center,
                    // 图片可能是浅色：文字阴影保证白字始终能看清（不额外再加一层黑罩）
                    shadow = Shadow(
                        color = Tokens.Legacy.textShadow,
                        offset = Offset(0f, 3f),
                        blurRadius = 8f
                    )
                )
            )
            // 标题下方的「加载中」小动画（2026-11-24 使用者要求）：
            // 三点依次呼吸，告诉用户「还在动、没卡死」；减少动效时三点静态。
            ModeTransitionLoadingDots(reduceMotion = reduceMotion)
            Spacer(Modifier.weight(0.62f))
        }
    }
}

/**
 * 标题下方的三个小圆点（加载指示）。
 *
 * 刻意不引入第三方库、也不做转圈：三点透明度依次呼吸（700ms 一轮、错开 180ms），
 * 和「过渡页」的气质一致；[reduceMotion] 为 true 时固定为 0.6 透明度，不再动画。
 */
@Composable
private fun ModeTransitionLoadingDots(reduceMotion: Boolean) {
    val alphas: List<Float> = if (reduceMotion) {
        listOf(0.6f, 0.6f, 0.6f)
    } else {
        val transition = rememberInfiniteTransition()
        (0 until 3).map { index ->
            transition.animateFloat(
                initialValue = 0.2f,
                targetValue = 0.95f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 700, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(index * 180)
                )
            ).value
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Tokens.Space.lg),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        alphas.forEach { alpha ->
            Box(
                modifier = Modifier
                    .padding(horizontal = Tokens.Space.xs)
                    .size(LOADING_DOT_SIZE_DP.dp)
                    .background(Tokens.Dark.ink.copy(alpha = alpha), CircleShape)
            )
        }
    }
}

    /** 加载点直径（dp）：8dp 在 3200px 宽的真机上是 28px，远看也清楚。 */
private const val LOADING_DOT_SIZE_DP = 8

// ----------------------------------------------------------------------
// 方向补偿（任务 90JD1 方案 B）
// ----------------------------------------------------------------------

/**
 * 「目标方向」与「当前显示方向」差几个 90°（0–3，顺时针为正）。
 *
 * @param targetRotation 本次转场要摆成的方向（重力方向；或没重力时冻结点下去那一刻的方向）
 * @param displayRotation 此刻屏幕实际的旋转值（`Display.rotation`）
 * @return 0/1/2/3 个四分之一圈
 */
internal fun compensationQuarterTurns(targetRotation: Int, displayRotation: Int): Int =
    (((targetRotation - displayRotation) % 4) + 4) % 4

/**
 * 遮罩内容要**补偿旋转**多少度（正数 = 顺时针，Compose `graphicsLayer.rotationZ` 的口径）。
 *
 * 为什么要补偿（任务 90JD1 方案 B）：遮罩是 `TYPE_APPLICATION_OVERLAY` 全屏窗口，它没有
 * 「自己的方向」—— 屏幕被前台应用（launcher 竖屏 / 时钟横屏）掰过去，遮罩就跟着转，
 * 用户看到的就是「遮罩翻了一下」。锁 `user_rotation` 挡不住「应用强制方向」（真机已证），
 * 所以这里改成：**屏幕你随便转，我把内容反着转回来**，用户眼里遮罩始终是同一个姿态。
 *
 * 推导（按 `OrientationEventListener` 的官方角度约定，一步不跳）：
 * 1. 官方口径：`orientation=90°` 表示「设备左侧朝上」= 设备顺时针转了 90°，它对应
 *    `Surface.ROTATION_270`；反过来 `ROTATION_90`(1) = 设备**逆时针**转 90°；
 * 2. 遮罩画在「显示坐标系」里，所以它在 `displayRotation` 的持握姿态下看起来是正的；
 * 3. 你实际是怎么拿的 = `targetRotation`。从 `display` 转到 `target` 等于把手机转了
 *    `(target − display) × 90°`（逆时针为正），屏幕上的画面**跟着手机同向转**，
 *    于是内容在你眼里偏了 `(target − display) × 90°`；
 * 4. 要补回来就反着转：`rotationZ = (target − display) × 90°`（`rotationZ` 正数 = 顺时针）。
 *
 * 例：横着拿（target=3）、屏幕被掰回竖屏（display=0）→ 补 **−90°**（逆时针），
 * 你在手里看到的仍然是正的；反过来（target=0、display=1）→ 也补 −90°。相等时补 0°。
 */
internal fun compensationDegrees(targetRotation: Int, displayRotation: Int): Float =
    when (compensationQuarterTurns(targetRotation, displayRotation)) {
        1 -> 90f
        2 -> 180f
        3 -> -90f
        else -> 0f
    }

/**
 * 按「目标方向」把 [content] 摆正：内容先按目标方向的尺寸排版，再整体反向旋转。
 *
 * 尺寸为什么要交换：屏幕横过来了（宽 > 高），而目标方向是竖的，内容必须按「竖屏的宽高」
 * 排版（否则标题会被压扁），再把这块竖屏画布转 90° 贴到横屏上。
 *
 * 触摸不用管：遮罩本来就是整屏吞触摸的，没有交互。
 */
@Composable
internal fun ModeTransitionOriented(
    targetRotation: Int,
    displayRotation: Int,
    content: @Composable () -> Unit
) {
    val quarter = compensationQuarterTurns(targetRotation, displayRotation)
    val degrees = compensationDegrees(targetRotation, displayRotation)
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val oddQuarter = quarter % 2 == 1
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(
                    width = if (oddQuarter) maxHeight else maxWidth,
                    height = if (oddQuarter) maxWidth else maxHeight
                )
                .graphicsLayer { rotationZ = degrees }
        ) {
            content()
        }
    }
}
