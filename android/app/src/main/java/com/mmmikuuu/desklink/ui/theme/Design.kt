package com.mmmikuuu.desklink.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf

/*
 * 主题装配层（任务 18）。
 *
 * 两个职责：
 * 1. 决定这一刻用深色还是浅色（ThemeMode），
 * 2. 把选中的那套令牌同时铺给两条路：
 *    - MaterialTheme.colorScheme：给 Material 组件（Button / Switch / TextField / Card）用；
 *    - LocalTokens：给「不经过 Material」的自绘界面用（悬浮面板、面板里的自绘色块）。
 *
 * 唯一的颜色来源是 Tokens.kt，这里只做映射，不出现任何颜色字面量。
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
        MaterialTheme(colorScheme = scheme, content = content)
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
