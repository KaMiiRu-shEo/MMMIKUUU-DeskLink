package com.mmmikuuu.desklink.ui.theme

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/*
 * ============================================================================
 * 系统栏（状态栏 / 导航栏）的唯一处理入口（任务 90JJ）
 * ============================================================================
 *
 * 背景：任务 25A 只给「主面板」做了 enableEdgeToEdge + insets，其它页面（设置 / 日志 /
 * Debug / 应用选择器）仍是系统默认窗口 —— 它们不铺到导航栏底下，于是三键导航时
 * 导航栏那一块露出窗口底色（清单里是 Theme.Material.Light，所以是一条白条）。
 *
 * 本文件把这件事收成一处，四个页面 + 主面板都调它，口径完全一样：
 *   1. 栏底色 **恒为透明**（不许给导航栏涂死白 / 死黑 —— 那样只能适配一种主题）；
 *   2. 图标明暗由「页面是深底还是浅底」决定：深底 → 亮图标，浅底 → 深图标；
 *   3. 关掉系统给导航栏自动加的对比蒙层（`isNavigationBarContrastEnforced = false`）。
 *      这层蒙层本身就是三键模式下那条「半透明白条」的另一个来源，必须关。
 *
 * 文件分两层：
 *   - [SystemBarsLogic]：**纯逻辑**，不碰 Android 框架，可被 JVM 单测直接跑；
 *   - [applyDeskLinkSystemBars] / [SystemBarIconsEffect] / [pageContentInsets]：
 *     Android / Compose 侧的实现，只负责把纯逻辑的结论交给系统。
 *
 * 令牌（Tokens.kt）一个字没动：这里不出现任何颜色字面量，只有「透明」与
 * 「图标亮/暗」这两个与色值无关的判断。
 */

/**
 * 一对系统栏图标的明暗。
 *
 * 名字里带 `light` 是因为系统 API 叫 `isAppearanceLightXxxBars` —— 它表示
 * 「**图标**用浅色外观（也就是深色图标）」，不是「栏用浅色」。为了不读错，这里
 * 改成 `lightXxxIcons = true` 表示「深色图标」，注释写清楚。
 */
data class SystemBarIcons(
    /** true = 状态栏用**深色图标**（浅底上用）；false = 亮色图标（深底上用）。 */
    val lightStatusIcons: Boolean,
    /** true = 导航栏用**深色图标**（浅底上用）；false = 亮色图标（深底上用）。 */
    val lightNavigationIcons: Boolean
)

/**
 * 一根系统栏的最终方案（纯数据，方便单测断言）。
 *
 * @param colorArgb 栏底色，恒为 [SystemBarsLogic.TRANSPARENT_ARGB]（全透明）
 * @param icons 图标明暗
 * @param contrastEnforced 是否让系统给栏加半透明对比蒙层；这里恒为 false
 */
data class SystemBarPlan(
    val colorArgb: Long,
    val icons: SystemBarIcons,
    val contrastEnforced: Boolean
)

/**
 * 系统栏的纯逻辑（无 Android 依赖，单测直接调用）。
 *
 * 三条规则都在这里，页面里只许调这些函数，不许各写一份 if。
 */
object SystemBarsLogic {

    /** 全透明：ARGB 的 0x00000000。栏底色只用这一个值。 */
    const val TRANSPARENT_ARGB: Long = 0x00000000L

    /**
     * 这次渲染到底是深底还是浅底。
     *
     * 与 [DeskLinkTheme] 的口径逐字一致：SYSTEM 时交给系统深色开关，
     * LIGHT / DARK 是写死的模式（**不**看系统开关，否则浅色主题 + 系统深色会算出黑图标）。
     *
     * @param mode 当前主题模式
     * @param systemNight 系统是否处于深色模式（调用方从 Configuration 读）
     */
    fun isDarkPage(mode: ThemeMode, systemNight: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemNight
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    /**
     * 底色 → 图标明暗。
     *
     * 深底要**亮**图标（`light*Icons = false`），浅底要**深**图标（`true`）。
     * 两根栏用同一口径：本 App 的页面是整屏铺满，状态栏与导航栏底下都是同一块底色。
     */
    fun iconsFor(darkPage: Boolean): SystemBarIcons =
        SystemBarIcons(lightStatusIcons = !darkPage, lightNavigationIcons = !darkPage)

    /**
     * 由「页面底色」推出一根栏的完整方案。
     *
     * 为什么不能只按 `isDarkPage` 算：主面板与设置页可能有背景图、也可能是纯令牌底色，
     * 真正压在系统栏底下的是**页面底色**。这里按 WCAG 相对亮度判断深浅，比人眼估计稳定，
     * 也让「底色 → 图标」这件事可以单测锁住。
     *
     * @param pageArgb 页面底色的 ARGB（例如 0xFF0B0B10）
     */
    fun planFor(pageArgb: Long): SystemBarPlan {
        val darkPage = relativeLuminance(pageArgb) < DARK_LUMINANCE_THRESHOLD
        return SystemBarPlan(
            colorArgb = TRANSPARENT_ARGB,
            icons = iconsFor(darkPage),
            // 栏已经透明，对比由我们选的图标明暗负责；系统再叠一层蒙层就会出现白条
            contrastEnforced = false
        )
    }

    /** 直接按「深底 / 浅底」给方案（页面没有背景图时用这个，省一次换算）。 */
    fun planFor(darkPage: Boolean): SystemBarPlan = SystemBarPlan(
        colorArgb = TRANSPARENT_ARGB,
        icons = iconsFor(darkPage),
        contrastEnforced = false
    )

    /**
     * 相对亮度阈值：0.18 左右能把本项目的深色底（#0B0B10 ≈ 0.004）与
     * 浅色底（#F7F9FC ≈ 0.94）干净分开，中间灰也不至于判反。
     */
    const val DARK_LUMINANCE_THRESHOLD: Double = 0.18

    /**
     * WCAG 2.1 相对亮度：L = 0.2126R + 0.7152G + 0.0722B（分量线性化）。
     *
     * 与 Tokens.kt 头部注释用的是同一套公式，保证「对比度」这件事全项目一个口径。
     */
    fun relativeLuminance(argb: Long): Double {
        fun channel(raw: Int): Double {
            val s = raw / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        val a = ((argb shr 24) and 0xFF).toInt()
        val r = ((argb shr 16) and 0xFF).toInt()
        val g = ((argb shr 8) and 0xFF).toInt()
        val b = (argb and 0xFF).toInt()
        // 全透明视为「没有底色」：按浅底处理（宁可给深图标，也不会出现白字压白底）
        if (a == 0) return 1.0
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }
}

/**
 * 页面入口调用一次：开边到边 + 把两根系统栏设成透明 + 定好图标明暗。
 *
 * 必须**在 setContent 之前**调用：那时窗口还没画第一帧，不会闪一下系统默认底色。
 *
 * @param mode 当前主题模式（直接来自配置里的 appearance.themeMode）
 */
fun ComponentActivity.applyDeskLinkSystemBars(mode: ThemeMode) {
    val plan = SystemBarsLogic.planFor(SystemBarsLogic.isDarkPage(mode, isSystemNight()))
    enableEdgeToEdge(
        statusBarStyle = barStyleFor(plan),
        navigationBarStyle = barStyleFor(plan)
    )
    // enableEdgeToEdge 在 API 29+ 已关掉蒙层；这里再显式关一次，防止某些 ROM 的默认值是 true
    disableNavigationBarContrast()
}

/**
 * 主题在运行中变化时重新定图标明暗（栏本身已经是透明的，不用重设）。
 *
 * 深色主题 → 亮图标；浅色主题 → 深图标。放在 Compose 里用 SideEffect，
 * 保证「主题改了、这一帧正好重排」时图标已经对上。
 *
 * @param mode 当前主题模式；SYSTEM 时现场读系统深色开关（与 DeskLinkTheme 同一口径）
 */
@Composable
fun SystemBarIconsEffect(mode: ThemeMode) {
    val darkPage = SystemBarsLogic.isDarkPage(mode, isSystemInDarkTheme())
    val view = LocalView.current
    val icons = SystemBarsLogic.iconsFor(darkPage)
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = icons.lightStatusIcons
        controller.isAppearanceLightNavigationBars = icons.lightNavigationIcons
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }
}

/**
 * 列表页根内容的内缝：顶部让开状态栏与刘海，底部让开导航栏。
 *
 * 用法：`Column(Modifier.fillMaxSize().pageContentInsets())`。
 * 底色（Surface）不加内缝 —— 它要铺到屏幕边缘，这才是「没有白条」的根本。
 *
 * 注意：只有**最外层**内容容器加这一次；子容器不要重复加，否则会叠成两倍留白。
 */
fun Modifier.pageContentInsets(): Modifier = this
    .statusBarsPadding()
    .navigationBarsPadding()
    .displayCutoutPadding()

/**
 * 只有底部的内缝：给「自己带顶部栏」的页面用，避免和顶栏重复留白。
 */
fun Modifier.pageBottomInset(): Modifier = this.navigationBarsPadding()

// ---------------------------------------------------------------------------
// 下面是 Android 侧的转换细节，页面不用关心
// ---------------------------------------------------------------------------

/** 主题模式 + 本机系统深色开关 → 是不是深底。 */
private fun ComponentActivity.isSystemNight(): Boolean =
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

/**
 * 纯逻辑方案 → androidx 的 [SystemBarStyle]。
 *
 * - 深底：`SystemBarStyle.dark(透明)`（亮图标）
 * - 浅底：`SystemBarStyle.light(透明, 透明)`（深图标，两个 scrim 都给透明）
 */
private fun barStyleFor(plan: SystemBarPlan): SystemBarStyle {
    val transparent = AndroidColor.TRANSPARENT
    return if (plan.icons.lightNavigationIcons) {
        SystemBarStyle.light(transparent, transparent)
    } else {
        SystemBarStyle.dark(transparent)
    }
}

/** API 29+ 才有「导航栏对比蒙层」这个开关；低版本没有这个概念，直接跳过。 */
private fun ComponentActivity.disableNavigationBarContrast() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isNavigationBarContrastEnforced = false
    }
}
