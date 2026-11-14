package com.mmmikuuu.desklink.mode

/**
 * 状态机的全部输入事件（`PLAN.md` §6.4 的 13 个事件，名字逐字一致）。
 *
 * 规矩只有一条：**任何地方都不许绕过 [ModeController] 自己判断状态**
 * （任务 08 硬性要求 1）。UI 按钮、广播接收器、WS 状态桥接都只做一件事 ——
 * 把「发生了什么」翻译成下面这些事件，然后 `dispatch` 给状态机。
 *
 * 每个事件都带一个 [name]：日志、Debug 事件、同类事件合并都以它为键，
 * 这样 `adb logcat -s ModeController` 里能直接用事件名搜到一整条链路。
 */
sealed class ModeEvent(
    /** 事件名，与 `PLAN.md` §6.4 表格第一列的写法一致。 */
    val name: String
) {

    // ------------------------------------------------------------------
    // 亮灭屏（任务书 §7.2：SCREEN_ON 且电脑离线 且冷却期外 → 弹面板）
    // ------------------------------------------------------------------

    /** 屏幕亮起（`ACTION_SCREEN_ON`，运行时注册的 [com.mmmikuuu.desklink.service.ScreenReceiver] 发出）。 */
    data object ScreenOn : ModeEvent("ScreenOn")

    /** 电脑开机：WS 收到 `power.on`（进程启动、电脑登录成功都算）。 */
    data object PowerOn : ModeEvent("PowerOn")

    /** 电脑关机：WS 收到 `power.off`（电脑端 1074 事件，F-08 唯一可靠通道）。 */
    data object PowerOff : ModeEvent("PowerOff")

    /** WS 断链：手机端 8 秒没有收到任何入站帧（F-03/F-07，硬断电与睡眠都靠它兜底）。 */
    data object WsDown : ModeEvent("WsDown")

    /** WS 复连：链路重新建立。注意它**不**负责解冻（清除 `autoFreeze` 只能靠 `power.on`）。 */
    data object WsUp : ModeEvent("WsUp")

    // ------------------------------------------------------------------
    // 手动唤醒链路（任务 06 的 WakeController）
    // ------------------------------------------------------------------

    /** 用户点了「开机」（界面只发这个事件，发包与轮询都在 `WakeController` 里）。 */
    data object WakeClicked : ModeEvent("WakeClicked")

    /** 唤醒成功：就绪端口已连通（或 Debug 的 `skipWolProbe` 直接判定成功）。 */
    data object WakeSuccess : ModeEvent("WakeSuccess")

    /** 唤醒失败：60 秒不通 / 包发不出去。 */
    data object WakeFailed : ModeEvent("WakeFailed")

    // ------------------------------------------------------------------
    // 手动切换与开关机联动
    // ------------------------------------------------------------------

    /** 手动冻结开关取反（悬浮面板 / 主面板上的「冻结」按钮）。 */
    data object ToggleManualFreeze : ModeEvent("ToggleManualFreeze")

    /** 进桌搭模式（解冻全部 → 等 1 秒 → 先启动后台、再启动前台）。 */
    data object EnterDesk : ModeEvent("EnterDesk")

    /** 进桌面模式（`manualFreeze=true` → 冻结全部 → 回系统桌面）。 */
    data object EnterDesktop : ModeEvent("EnterDesktop")

    /**
     * 从悬浮面板「回到主面板」：冻结桌搭应用 + 回到控制台（面板模式）。
     *
     * 与 [EnterDesktop] 的区别：本事件**不按 Home**，因为紧接着要由悬浮面板拉起 MainActivity；
     * 与 [EnterDesk] 的区别：不解冻、不启动桌搭应用。
     *
     * 语义上它就是「控制台 = 手机恢复正常（桌搭应用都冻结）」那把钥匙，
     * 所以从控制台进桌面/桌搭、再用悬浮面板回来，状态始终收得住。
     */
    data object ReturnToConsole : ModeEvent("ReturnToConsole")

    /** 手机开机完成（`BOOT_COMPLETED`），语义等价于 [PowerOn]（按 `autoEnterDeskOnBoot`）。 */
    data object BootCompleted : ModeEvent("BootCompleted")

    /** 转屏：只触发几何重算与面板收起，**不改** `UiMode`（任务 09/10 才接悬浮窗）。 */
    data object OrientationChanged : ModeEvent("OrientationChanged")
}
