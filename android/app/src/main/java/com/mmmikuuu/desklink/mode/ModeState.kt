package com.mmmikuuu.desklink.mode

import com.mmmikuuu.desklink.core.LaunchMethod

/**
 * 一次模式动作里**单个包**的结果（界面按顺序逐行显示，失败绝不静默）。
 *
 * 任务 07 的 `PackageResult` 只覆盖「冻结/解冻」，而桌搭模式还要报告「启动/跳过启动」，
 * 所以这里用一个统一的步骤模型把两类结果放进同一个列表，界面只认 [ModeStep]。
 */
data class ModeStep(
    /** 包名。 */
    val pkg: String,
    /** 这一步做了什么。 */
    val kind: ModeStepKind,
    /** 是否达到目标状态。 */
    val success: Boolean,
    /** 中文补充说明（成功原因 / 失败原因），可直接显示。 */
    val detail: String? = null,
    /** 启动成功时走通的是哪一级策略（F-02）；非启动步骤为 null。 */
    val method: LaunchMethod? = null
)

/** [ModeStep] 的类型。 */
enum class ModeStepKind {
    /** 解冻（`pm unsuspend`）。 */
    UNFREEZE,

    /** 冻结（`pm suspend`）。 */
    SUSPEND,

    /** 启动应用（`am start` / `monkey`）。 */
    LAUNCH,

    /** 后台应用进程还在运行，只解冻、不启动界面（任务 07 的实测修正）。 */
    SKIP_LAUNCH
}

/**
 * 状态机对外的完整状态（界面与悬浮窗**只读**它）。
 *
 * @param uiMode 当前界面模式；只有 [ModeController] 能改
 * @param busy 是否正在执行动作（界面据此禁用按钮；应急解冻按钮永远可点）
 * @param lastEvent 最近处理的事件名（与 [ModeEvent.name] 一致，方便对日志）
 * @param reason 最近一次 `UiMode` 变化的中文原因（写进 `DebugEvent.StateChange` 的同一个字符串）
 * @param message 最近一次动作的一句话结论（给界面状态行显示）
 * @param steps 最近一次动作的逐包结果
 * @param updatedAt 最后一次状态变化的时间戳（毫秒）
 */
data class ModeState(
    val uiMode: UiMode = UiMode.PANEL,
    val busy: Boolean = false,
    val lastEvent: String? = null,
    val reason: String? = null,
    val message: String? = null,
    val steps: List<ModeStep> = emptyList(),
    val updatedAt: Long = 0L
)
