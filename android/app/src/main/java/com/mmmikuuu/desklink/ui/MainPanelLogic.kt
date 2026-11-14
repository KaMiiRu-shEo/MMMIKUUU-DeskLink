package com.mmmikuuu.desklink.ui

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
