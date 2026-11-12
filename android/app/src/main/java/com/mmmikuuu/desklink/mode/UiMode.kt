package com.mmmikuuu.desklink.mode

/**
 * 界面模式（`任务书.md` §7.2）。
 *
 * **全工程只有 [ModeController] 能改这个值**（任务 08 硬性要求 1）：
 * 界面、悬浮窗、广播接收器都只能读 [ModeController.state]，
 * 不许任何地方自己 `if (电脑离线) 冻结()` —— 两处同时动作会把应用冻结成莫名其妙的状态。
 *
 * 三种模式的语义：
 * - [PANEL]：面板（自检页 / 主面板）在前台，不做任何冻结动作；
 * - [DESK]：桌搭模式，桌搭应用已解冻并（按需）启动，翻页时钟在前台；
 * - [DESKTOP]：桌面模式，桌搭应用全部被 `pm suspend` 冻结，屏幕上只剩手机自己的桌面。
 */
enum class UiMode(
    /** 写进日志 / Debug 事件的名字（与 `PLAN.md` §6.4 的 `UiMode` 枚举逐字一致）。 */
    val displayName: String
) {
    /** 面板：`MainActivity` 自己。 */
    PANEL("PANEL"),

    /** 桌搭模式：时钟 + Live2D 都在。 */
    DESK("DESK"),

    /** 桌面模式：桌搭应用全部挂起。 */
    DESKTOP("DESKTOP")
}
