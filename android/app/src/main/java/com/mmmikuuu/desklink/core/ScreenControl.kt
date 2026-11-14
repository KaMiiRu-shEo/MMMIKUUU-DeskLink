package com.mmmikuuu.desklink.core

import android.util.Log
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent

/**
 * 亮屏 / 熄屏（任务 08 的 `PowerOn` / `PowerOff` 动作序列要用）。
 *
 * 只用两个**指定方向**的 keycode：
 * - 熄屏 [KEYCODE_SLEEP] = `input keyevent 223`；
 * - 亮屏 [KEYCODE_WAKEUP] = `input keyevent 224`。
 *
 * **绝对不用 `keyevent 26`**：26 是电源键 toggle，亮着的按下去会灭、灭着的按下去会亮，
 * 状态不可控（FEASIBILITY F-06，任务 07 的报告里也踩过）。
 *
 * 命令走 [RootShell]（单 `su` 会话）：HyperOS 上非 root 的 `input` 会被 `INJECT_EVENTS` 拒掉，
 * 只有 root 会话里才稳定可用（台账第 19 条）。
 */
object ScreenControl {

    /** 日志 tag：`adb logcat -s ScreenControl`。 */
    const val TAG: String = "ScreenControl"

    /** `KEYCODE_SLEEP`：熄屏（不是 toggle）。 */
    const val KEYCODE_SLEEP: Int = 223

    /** `KEYCODE_WAKEUP`：亮屏（不是 toggle）。 */
    const val KEYCODE_WAKEUP: Int = 224

    /**
     * `KEYCODE_HOME`：回到系统桌面。
     *
     * 进入「桌面模式」后要把系统的桌面露出来（冻结完的应用都消失了，用户应该看到空桌面，
     * 而不是停在 DeskLink 的控制台）。用 HOME 键而不是 `am start` 桌面 Intent：
     * 后者在装了多个桌面时会弹选择框，HOME 键的行为与用户按 Home 完全一致。
     */
    const val KEYCODE_HOME: Int = 3

    /** 熄屏；返回命令是否执行成功（失败一定有中文日志，绝不静默）。 */
    suspend fun sleep(): Boolean = keyEvent(KEYCODE_SLEEP)

    /** 亮屏；返回命令是否执行成功。 */
    suspend fun wake(): Boolean = keyEvent(KEYCODE_WAKEUP)

    /** 回到系统桌面（桌面模式冻结完成后调用）；返回命令是否执行成功。 */
    suspend fun home(): Boolean = keyEvent(KEYCODE_HOME)

    /**
     * 执行一次 `input keyevent <code>`。
     *
     * @return true 只有「真的执行了、退出码 0」才算；失败会把 stderr / stdout 写进日志
     */
    private suspend fun keyEvent(code: Int): Boolean {
        val command = "input keyevent $code"
        val result = RootShell.exec(command)
        if (result.success) {
            Log.i(TAG, "$command 执行成功")
            return true
        }

        val reason = when {
            result.timedOut -> "命令超时（${RootShell.COMMAND_TIMEOUT_MS / 1000} 秒）"
            result.skipped -> result.stderr.ifBlank { "命令未执行（root 会话不可用）" }
            else -> result.stderr.trim().ifBlank { result.stdout.trim() }
                .ifBlank { "退出码 ${result.exit}，没有输出" }
        }
        Log.e(TAG, "$command 执行失败：$reason")
        DebugBus.emit { DebugEvent.Error(TAG, "$command 执行失败：$reason") }
        return false
    }
}
