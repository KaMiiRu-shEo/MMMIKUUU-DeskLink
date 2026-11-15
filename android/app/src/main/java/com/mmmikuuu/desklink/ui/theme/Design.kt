package com.mmmikuuu.desklink.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.mmmikuuu.desklink.R

/*
 * 主题装配层（任务 18 建立；任务 19 在这里接入标题字体）。
 *
 * 三个职责：
 * 1. 决定这一刻用深色还是浅色（ThemeMode），
 * 2. 把选中的那套令牌同时铺给两条路：
 *    - MaterialTheme.colorScheme：给 Material 组件（Button / Switch / TextField / Card）用；
 *    - LocalTokens：给「不经过 Material」的自绘界面用（悬浮面板、面板里的自绘色块）。
 * 3. 把霞鹜文楷子集交给「20sp / 28sp 两档标题」（TitleFont / TitleTextStyle / DisplayTextStyle）：
 *    正文 12 / 14 / 16 三档继续用系统字体，这是任务 19 的硬性要求。
 *
 * 唯一的颜色来源是 Tokens.kt，这里只做映射，不出现任何颜色字面量；
 * 唯一的字号来源也是 Tokens.Font，这里不写死 sp 数值。
 */

/**
 * 主题模式（接口先留好，数据字段在任务 21 才加进 AppSettings）。
 *
 * - [SYSTEM]：跟随系统深色设置；
 * - [LIGHT]：强制浅色；
 * - [DARK]：强制深色。
 */
enum class ThemeMode {
    /** 跟随系统（用 isSystemInDarkTheme 解析）。 */
    SYSTEM,

    /** 强制浅色：冷白工作台。 */
    LIGHT,

    /** 强制深色：深夜霓虹（方向 A 的默认主题）。 */
    DARK
}

/**
 * 本任务的默认主题：**深色**（docs/设计/01-选型说明.md 的决策记录）。
 *
 * 任务 21 会把 ThemeMode 写进 AppSettings；在那之前，这里就是全应用唯一的口径。
 * 人工要看浅色版本，只改这一行即可（改成 ThemeMode.SYSTEM 后还能靠手机的深色开关来回切，
 * 不必每次重装）。
 */
val DEFAULT_THEME_MODE: ThemeMode = ThemeMode.DARK

/**
 * 标题字体：霞鹜文楷**子集**（内部家族名 DeskLink WenKai Subset，任务 19 产出）。
 *
 * 三个要点，改动前先看：
 * 1. 打进包里的**不是** 20MB 全量字体，而是 `scripts/subset-font.ps1` 生成的子集
 *    （只含 strings.xml 用到的 532 个字 + ASCII + 常用中文标点，约 248KB）；
 * 2. 只给 20sp / 28sp 两档标题用。12 / 14 / 16px 的正文**不许**用楷体——楷体小字在手机上发虚，
 *    这是任务 19 的硬性要求 3；
 * 3. 字体来源、版本、许可证见 docs/设计/DESIGN.md 的「六之二、字体与许可」。
 */
val TitleFont: FontFamily = FontFamily(Font(R.font.lxgw_title, weight = FontWeight.Normal))

/**
 * 标题档（20sp）的文字样式：字体 / 字号 / 行高一次给全。
 *
 * 字号与行高都来自令牌（Tokens.Font.title 与 lineHeightTight），这里不写死数值——
 * 将来调字阶只改 Tokens.kt 一处。
 */
val TitleTextStyle: TextStyle = TextStyle(
    fontFamily = TitleFont,
    fontSize = Tokens.Font.title,
    lineHeight = Tokens.Font.title * Tokens.Font.lineHeightTight,
    fontWeight = FontWeight.Bold
)

/** 展示档（28sp）的文字样式。规则与 [TitleTextStyle] 相同，只是换成 Tokens.Font.display。 */
val DisplayTextStyle: TextStyle = TextStyle(
    fontFamily = TitleFont,
    fontSize = Tokens.Font.display,
    lineHeight = Tokens.Font.display * Tokens.Font.lineHeightTight,
    fontWeight = FontWeight.Bold
)

/**
 * 全应用排版表：**只有标题两档换字体**。
 *
 * Material 角色 ←→ 我们的字阶：
 * - `titleLarge`（M3 默认 22sp）→ Font.title 20sp，霞鹜文楷；
 * - `headlineMedium`（M3 默认 28sp）→ Font.display 28sp，霞鹜文楷；
 * - 其余角色一律不覆盖，沿用 Material 默认（系统字体），也就是 12 / 14 / 16 三档正文。
 *
 * 这样后面任务 22–24 写 `MaterialTheme.typography.titleLarge` 就自动拿到标题字体，
 * 不需要每个界面各自 import 字体文件。
 */
val DeskLinkTypography: Typography = Typography(
    titleLarge = TitleTextStyle,
    headlineMedium = DisplayTextStyle
)

/**
 * 令牌的 CompositionLocal 入口。
 *
 * 默认值是**深色令牌**：悬浮面板（WindowManager 里的 ComposeView）没有外层 DeskLinkTheme，
 * 读到的就是默认值，所以它在任何场景下都不会因为「没套主题」而变白或变透明。
 */
object LocalTokens {

    /** 真正承载数据的 CompositionLocal；只在 DeskLinkTheme 里被 provides 一次。 */
    internal val provider = staticCompositionLocalOf<Tokens.Palette> { Tokens.Dark }

    /** 当前这套界面应该用的令牌集合。 */
    val current: Tokens.Palette
        @Composable
        @ReadOnlyComposable
        get() = provider.current
}

/**
 * 全应用的主题外壳。
 *
 * @param mode 用哪套主题；[ThemeMode.SYSTEM] 会现场解析系统深色设置
 * @param content 被包住的界面
 */
@Composable
fun DeskLinkTheme(
    mode: ThemeMode,
    content: @Composable () -> Unit
) {
    // SYSTEM 是「现场解析」，其余两种是写死的模式；解析结果只决定取哪一套令牌
    val useDark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val palette: Tokens.Palette = if (useDark) Tokens.Dark else Tokens.Light
    val scheme: ColorScheme = if (useDark) darkScheme(palette) else lightScheme(palette)

    CompositionLocalProvider(LocalTokens.provider provides palette) {
        MaterialTheme(colorScheme = scheme, typography = DeskLinkTypography, content = content)
    }
}

/**
 * 把深色令牌映射成 Material 的深色配色。
 *
 * 映射原则（v0.7 三个组都要守）：
 * - 文字只落在 ink / inkSecondary / onAccent / onDanger 上，不让 Material 去猜；
 * - 所有 surfaceContainer* 一起铺满，否则没显式指定颜色的 Card / FilterChip
 *   会退回 Material 默认的紫灰，一眼看出是「没配完」。
 */
private fun darkScheme(t: Tokens.Palette): ColorScheme = darkColorScheme(
    primary = t.accent,
    onPrimary = t.onAccent,
    primaryContainer = t.surfaceAlt,
    onPrimaryContainer = t.ink,
    inversePrimary = t.accentSecondary,
    secondary = t.accentSecondary,
    onSecondary = t.onDanger,
    secondaryContainer = t.surfaceAlt,
    onSecondaryContainer = t.ink,
    tertiary = t.accentSecondary,
    onTertiary = t.onDanger,
    tertiaryContainer = t.surfaceAlt,
    onTertiaryContainer = t.ink,
    background = t.page,
    onBackground = t.ink,
    surface = t.surface,
    onSurface = t.ink,
    surfaceVariant = t.surfaceAlt,
    onSurfaceVariant = t.inkSecondary,
    surfaceTint = t.accent,
    inverseSurface = t.ink,
    inverseOnSurface = t.page,
    error = t.danger,
    onError = t.onDanger,
    errorContainer = t.dangerSoft,
    onErrorContainer = t.danger,
    outline = t.lineStrong,
    outlineVariant = t.line,
    surfaceBright = t.surfaceAlt,
    surfaceDim = t.page,
    surfaceContainerLowest = t.page,
    surfaceContainerLow = t.surface,
    surfaceContainer = t.surface,
    surfaceContainerHigh = t.surfaceAlt,
    surfaceContainerHighest = t.surfaceAlt
)

/**
 * 把浅色令牌映射成 Material 的浅色配色。
 *
 * 与深色侧一一对应，只是令牌集合换成 Tokens.Light；不许在这里另配一套「浅色专用的灰」。
 */
private fun lightScheme(t: Tokens.Palette): ColorScheme = lightColorScheme(
    primary = t.accent,
    onPrimary = t.onAccent,
    primaryContainer = t.surfaceAlt,
    onPrimaryContainer = t.ink,
    inversePrimary = t.accentSecondary,
    secondary = t.accentSecondary,
    onSecondary = t.onDanger,
    secondaryContainer = t.surfaceAlt,
    onSecondaryContainer = t.ink,
    tertiary = t.accentSecondary,
    onTertiary = t.onDanger,
    tertiaryContainer = t.surfaceAlt,
    onTertiaryContainer = t.ink,
    background = t.page,
    onBackground = t.ink,
    surface = t.surface,
    onSurface = t.ink,
    surfaceVariant = t.surfaceAlt,
    onSurfaceVariant = t.inkSecondary,
    surfaceTint = t.accent,
    inverseSurface = t.ink,
    inverseOnSurface = t.page,
    error = t.danger,
    onError = t.onDanger,
    errorContainer = t.dangerSoft,
    onErrorContainer = t.danger,
    outline = t.lineStrong,
    outlineVariant = t.line,
    surfaceBright = t.surfaceAlt,
    surfaceDim = t.page,
    surfaceContainerLowest = t.page,
    surfaceContainerLow = t.surface,
    surfaceContainer = t.surface,
    surfaceContainerHigh = t.surfaceAlt,
    surfaceContainerHighest = t.surfaceAlt
)
