package com.mmmikuuu.desklink.mode

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 冻结策略（任务书 §7.1）。
 *
 * `FreezeArbiter` 只认这个接口，不关心某个布尔值是谁改的；
 * 当前实现只有两个：[AutoPolicy]（电脑离线等自动条件，任务 08 接线）与
 * [ManualPolicy]（用户在界面上点「桌面模式 / 桌搭模式」）。
 *
 * `enabled` 是 `StateFlow`：界面与后续状态机都能**观测**到它什么时候变，
 * 而不是去轮询一个普通字段。
 */
interface FreezePolicy {

    /** 策略名，写日志与调试事件时用（`auto` / `manual`）。 */
    val id: String

    /** 当前是否要求冻结；可被界面订阅。 */
    val enabled: StateFlow<Boolean>
}

/**
 * 自动冻结策略（任务书 §7.1）。
 *
 * 语义：电脑离线、或 WS 断开超过 8 秒时置 true；收到 `power.on` 时清除。
 * **本任务（07）只把开关和可观测性做出来，不接线** —— 真正的断链判定在任务 08 的
 * `ModeController` 里；本任务不碰 `WsClient`，也不自己起网络轮询。
 */
class AutoPolicy(initial: Boolean = false) : FreezePolicy {

    override val id: String = ID

    private val _enabled = MutableStateFlow(initial)

    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** 改自动策略；只改值，不直接执行任何命令（动作统一由 FreezeArbiter 做）。 */
    fun set(value: Boolean) {
        _enabled.value = value
    }

    companion object {
        const val ID: String = "auto"
    }
}

/**
 * 手动冻结策略（任务书 §7.1）。
 *
 * 界面点「桌面模式」→ true；点「桌搭模式」→ false；「全部解冻（应急）」也强制置 false。
 * 手动策略不会被 `power.on` 或网络恢复自动清掉（PLAN.md §6.4 的约束）。
 */
class ManualPolicy(initial: Boolean = false) : FreezePolicy {

    override val id: String = ID

    private val _enabled = MutableStateFlow(initial)

    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** 改手动策略；只改值，不直接执行任何命令（动作统一由 FreezeArbiter 做）。 */
    fun set(value: Boolean) {
        _enabled.value = value
    }

    companion object {
        const val ID: String = "manual"
    }
}
