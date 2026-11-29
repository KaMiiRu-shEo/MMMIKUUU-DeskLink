package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.data.AppearanceConfig
import com.mmmikuuu.desklink.mode.ModeController

/**
 * 主面板的排版方向。
 *
 * 只看**实际可用区域的宽高**，不看 Configuration.orientation：
 * 分屏 / 折叠屏 / 强制旋转时，可用区域才决定内容怎么摆。
 */
internal enum class MainPanelOrientation {
    /** 竖屏：一条 Column 从上到下。 */
    PORTRAIT,

    /** 横屏：Row 左右分栏。 */
    LANDSCAPE
}

/**
 * 根据可用宽高选排版。
 *
 * 相等时按竖屏处理：正方形区域里竖排比左右分栏更不容易把中文按钮挤成两行。
 * 抽成纯函数是为了能在 JVM 单测里把三种情况（高、宽、相等）全部锁住，
 * 不用为了验证一个布尔值去真机转屏。
 */
internal fun mainPanelOrientation(widthDp: Float, heightDp: Float): MainPanelOrientation =
    if (widthDp > heightDp) MainPanelOrientation.LANDSCAPE else MainPanelOrientation.PORTRAIT

/**
 * 最近一次操作是不是「全部解冻（应急）」。
 *
 * 应急按钮点下去后，状态机会把 lastEvent 写成
 * [ModeController.EVENT_EMERGENCY]；主面板据此把结果区标题从
 * 「最近一次操作结果」切换成「全部解冻结果」。
 */
internal fun isEmergencyResult(lastEvent: String?): Boolean =
    lastEvent == ModeController.EVENT_EMERGENCY

// ---------------------------------------------------------------------------
// 任务 22：主面板焕新要用到的三条纯逻辑
// ---------------------------------------------------------------------------
//
// 为什么放在这个文件、而不是直接写在 Composable 里：
// 这里的三条规则都是「写反了很难靠截图发现」的（主题解析、抽屉顺序、连点判定），
// 放在纯函数里就能被 JVM 单测逐条锁住；Composable 里只能靠真机点。
// 这也符合台账 66D：主面板的逻辑放进 MainPanelLogic.kt，不塞进 Composable。

/**
 * 背景图蒙层的不透明度：0–80 的百分比 → 0f–0.8f（全 App 唯一实现）。
 *
 * 并行开发时这里被写了三份：主面板、悬浮面板各自把百分比除以 100，过渡页还多一个
 * 「白字压图至少 35%」的下限。任务 25 收口成这一处，通过 [floorPercent] 表达过渡页的
 * 可读性下限，其它两处直接调默认参数。
 *
 * 数据层在读写时已经把 scrimPercent 钳进 0–80（见 AppearanceConfig.sanitized），
 * 这里再钳一次是为了防御「绕过数据层直接构造」的调用：多钳一次不会出错，
 * 少钳一次就可能出现「蒙层全黑、背景图完全看不见」或者「负数让图片反而被提亮」。
 *
 * @param scrimPercent 设置里的蒙层强度（%），越界会被钳进 0–80
 * @param floorPercent 可读性下限（%），0 表示不抬升；过渡页传 35
 */
internal fun scrimAlpha(scrimPercent: Int, floorPercent: Int = 0): Float {
    val clamped = scrimPercent.coerceIn(
        AppearanceConfig.SCRIM_PERCENT_MIN,
        AppearanceConfig.SCRIM_PERCENT_MAX
    )
    val floor = floorPercent.coerceIn(
        AppearanceConfig.SCRIM_PERCENT_MIN,
        AppearanceConfig.SCRIM_PERCENT_MAX
    )
    return maxOf(clamped, floor) / 100f
}

/**
 * 底部抽屉里的一项，**声明顺序就是显示顺序**（任务 22 要求顺序固定）。
 *
 * 顺序：① 应急（红色、最上面、不许被滚动挤下去）② 设置 ③ 日志 ④ Debug（仅解锁后可见）。
 * 抽成枚举是为了让「顺序」只有一处定义：界面照着 [mainSheetItems] 的返回值渲染，
 * 想改顺序只能改这里，不会出现「代码里一个顺序、实际渲染另一个顺序」。
 */
internal enum class MainSheetItem {
    /** ① 全部解冻（应急）：红色、最上面、复用 ModeController.emergencyUnsuspend()。 */
    EMERGENCY,

    /** ② 设置页入口。 */
    SETTINGS,

    /** ③ 日志页入口。 */
    LOGS,

    /** ④ Debug 页入口：只有连点版本号解锁开发者选项后才出现。 */
    DEBUG
}

/**
 * 按「是否已解锁开发者选项」给出抽屉里的条目列表（顺序固定）。
 *
 * 2026-11-29（任务 90JO 第二轮）：使用者拍板**把「全部解冻（应急）」也隐藏**——
 * 前后台应用整组隐藏之后，已经没有需要用户自己救的冻结了。
 * 逻辑没删：[MainSheetItem.EMERGENCY] 与 `ModeController.emergencyUnsuspend()` 都还在，
 * 只是默认不再出现在抽屉里；将来若要恢复，把这个参数传 true 即可。
 *
 * @param debugUnlocked 开发者选项是否已解锁（DevOptions.unlocked）
 * @param showEmergency 是否显示应急入口；默认 false（隐藏）
 */
internal fun mainSheetItems(
    debugUnlocked: Boolean,
    showEmergency: Boolean = false
): List<MainSheetItem> {
    val items = ArrayList<MainSheetItem>(4)
    if (showEmergency) items += MainSheetItem.EMERGENCY
    items += MainSheetItem.SETTINGS
    items += MainSheetItem.LOGS
    if (debugUnlocked) items += MainSheetItem.DEBUG
    return items
}

/** 版本号连点里「触发 debug 悬浮窗泄漏自检」需要的次数（任务 09，仅 debug 构建）。 */
internal const val MAIN_SELFTEST_TAPS: Int = 5

/**
 * 一次版本号连点之后，界面该做什么。
 *
 * 做成密封类的目的：把「点第 5 下」和「点第 7 下」的判定**从 Composable 里挪出来**，
 * 单测可以逐下验证，不用真的在手机上点 7 次。
 */
internal sealed class VersionTapAction {

    /** 还差 [remaining] 次到 5 连点：可以提示「再点 N 次触发悬浮窗泄漏自检」。 */
    data class SelfTestHint(val remaining: Int) : VersionTapAction()

    /** 正好第 5 下且是 debug 构建：跑悬浮窗泄漏自检。 */
    object RunSelfTest : VersionTapAction()

    /** 还差 [remaining] 次到 7 连点：提示「再点 N 次解锁开发者选项」。 */
    data class UnlockHint(val remaining: Int) : VersionTapAction()

    /** 凑够 7 下：解锁开发者选项（Debug 分组 / 抽屉里的 Debug 入口出现）。 */
    object Unlock : VersionTapAction()

    /** 什么都不做。 */
    object None : VersionTapAction()
}

/**
 * 版本号连点的判定顺序（台账 66B 要求写清，避免点 7 下同时触发两件事）。
 *
 * 判定顺序固定为：
 * 1. **先判 7 次解锁**：count >= 7 → [VersionTapAction.Unlock]。
 *    放在最前面，是因为它是两个手势里「更重」的那个：解锁代表用户明确要开发者选项。
 * 2. **再判第 6 下**：只给一句「再点 1 次解锁开发者选项」，不触发自检。
 * 3. **再判 5 次自检**：count == 5 且是 debug 构建 → [VersionTapAction.RunSelfTest]。
 *    release 构建没有自检（任务 09 的泄漏自检只对 debug 包有效），所以这一步必须带 debugBuild。
 * 4. **最后给自检提示**：debug 构建下 count 在 3~4 时提示还差几次。
 *
 * 也就是说：连点 7 下的过程中，第 5 下会先跑一次自检、第 7 下再解锁 —— 两件事都会发生，
 * 但**顺序固定、互不覆盖**，不会出现「点了 7 下却只解锁、自检没跑」或反过来。
 *
 * @param count 当前累计点击次数（1~7；7 由调用方在计数器 Reached 时传）
 * @param debugBuild 当前是不是 debug 包（[com.mmmikuuu.desklink.BuildConfig.DEBUG]）
 */
internal fun versionTapAction(count: Int, debugBuild: Boolean): VersionTapAction = when {
    // ① 7 次：解锁开发者选项（release 也允许，它只是界面上的隐藏开关，不是安全边界）
    count >= DevOptions.UNLOCK_TAPS -> VersionTapAction.Unlock

    // ② 第 6 下：只提示还差 1 次，不在这一下触发任何动作
    count == DevOptions.UNLOCK_TAPS - 1 -> VersionTapAction.UnlockHint(remaining = 1)

    // ③ 第 5 下 + debug 构建：跑悬浮窗泄漏自检（任务 09 的隐藏手势，原样保留）
    debugBuild && count == MAIN_SELFTEST_TAPS -> VersionTapAction.RunSelfTest

    // ④ 第 3、4 下：提示再点几次触发自检（与旧版「剩 2 次开始提示」的口径一致）
    debugBuild && count >= MAIN_SELFTEST_TAPS - 2 && count < MAIN_SELFTEST_TAPS ->
        VersionTapAction.SelfTestHint(remaining = MAIN_SELFTEST_TAPS - count)

    else -> VersionTapAction.None
}
