package com.mmmikuuu.desklink.core

import android.util.Log
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent

/**
 * 系统导航方式（三键 / 手势）的读写（任务 90JF）。
 *
 * 为什么需要它：90JE 实测证明，「边缘滑动」入口在手势导航下永远抢不过系统的返回手势，
 * 只有把系统导航切成**三键**（`navigation_mode = 0`）才能稳定生效。本类把这件事做成
 * **纯手动**的一个开关：只负责「读系统值」「写系统值」「判断能不能写」，
 * **绝不**在启动、开机、进出桌搭时自动改系统导航（硬性要求 1）。
 *
 * 三条实现约束：
 * 1. 一律走 [RootShell]（全工程唯一的 root 入口）：不自己 `Runtime.exec`，不自己拼 su；
 * 2. 所有命令都在 [RootShell] 内部的 IO 线程执行，界面调用方只写 `suspend` 调用；
 * 3. 失败不静默：[setMode] 返回失败原因（中文），调用方必须弹出一句并把显示回滚到系统读数。
 *
 * 命令行与 90JE 报告逐字一致（别再改）：
 * - 读：`settings get secure navigation_mode`
 * - 写：`settings put secure navigation_mode 0`（三键）/ `… 2`（手势）
 *
 * 本机 `force_fsg_nav_bar` 为 null（90JE 实测），所以**不许**改用它判断当前导航方式。
 */
object NavModeController {

    /** 日志 tag：`adb logcat -s NavModeController`。 */
    const val TAG: String = "NavModeController"

    /** 三键导航：`navigation_mode = 0`（90JE 实测：此模式下边缘滑动不再被系统返回抢走）。 */
    const val MODE_THREE_BUTTON: Int = 0

    /** 手势导航：`navigation_mode = 2`（系统默认；此模式下边缘滑动会被返回手势吞掉）。 */
    const val MODE_GESTURE: Int = 2

    /** 读当前导航方式的原样命令；90JE 报告里贴过它的输出。 */
    const val COMMAND_READ: String = "settings get secure navigation_mode"

    /** 判断 root 是否可用的命令：输出里必须有 `uid=0`。 */
    internal const val COMMAND_ID: String = "id"

    /** 写导航方式的命令；取值只允许 0 / 2（见 [NavMode]）。 */
    fun commandSet(value: Int): String = "settings put secure navigation_mode $value"

    /** 一次探测的结果：能不能改 + 当前系统值。 */
    data class Snapshot(
        /** 系统当前的 `navigation_mode`；读失败或没 root 时是 null。 */
        val mode: Int?,
        /** root 是否可用（决定切换行是置灰还是可点）。 */
        val rootAvailable: Boolean
    )

    /**
     * 读一次系统导航方式。
     *
     * @return 0 / 2；读不到（没 root、命令失败、输出无法识别）返回 null，
     *   调用方必须「保留上一次显示的值」而不是把界面清空（见 [afterRead]）。
     */
    suspend fun readMode(): Int? {
        val result = RootShell.exec(COMMAND_READ)
        if (!result.success) {
            val reason = describeFailure(result)
            Log.w(TAG, "读取系统导航方式失败：$reason")
            return null
        }
        val mode = parseModeOutput(result.stdout)
        if (mode == null) {
            Log.w(
                TAG,
                "读取系统导航方式失败：命令成功但输出无法识别（原文=" +
                    result.stdout.trim().take(40) + "）"
            )
            return null
        }
        Log.i(TAG, "系统导航方式当前值：$mode")
        return mode
    }

    /**
     * 把系统导航方式写成 [value]（只允许 [MODE_THREE_BUTTON] / [MODE_GESTURE]）。
     *
     * 失败时返回 [Result.failure]，异常 message 就是给人看的中文原因
     * （命令超时 / 没有 root / stderr 原文）。**不抛异常、不崩界面**（硬性要求 4）。
     */
    suspend fun setMode(value: Int): Result<Unit> {
        val target = NavMode.fromValue(value)
            ?: return failure("不支持的导航方式取值：$value（只允许 0 三键 / 2 手势）")

        val command = commandSet(target.value)
        val result = RootShell.exec(command)
        if (!result.success) {
            val reason = describeFailure(result)
            val line = "切换系统导航方式为${target.labelForLog}（${target.value}）失败：$reason"
            Log.e(TAG, line)
            RingLog.error(TAG, line)
            DebugBus.emit { DebugEvent.Error(TAG, line) }
            return failure(reason)
        }

        val line = "切换系统导航方式为${target.labelForLog}（${target.value}）成功"
        Log.i(TAG, line)
        RingLog.info(TAG, line)
        return Result.success(Unit)
    }

    /**
     * 能不能改系统导航方式。
     *
     * 目前只有一个条件：本机 root 可用（`su` 能起来、能执行 `settings put`）。
     * 单独抽成函数是为了让界面与单测共用同一个判据，而不是各自写一遍 `if (root)`。
     */
    fun isSupported(rootAvailable: Boolean): Boolean = rootAvailable

    /**
     * 打开设置页时的一次性探测：**一个 su 会话**同时问「root 可用吗」与「当前是什么模式」。
     *
     * 为什么合并：分两次执行会多起一次 su 会话（每次几十毫秒到几百毫秒），
     * 而且 Magisk 的授权记录会被问两遍。批量执行是 [RootShell] 的设计初衷。
     */
    suspend fun probe(): Snapshot {
        val results = RootShell.execBatch(listOf(COMMAND_ID, COMMAND_READ))
        val idResult = results.getOrNull(0)
        val readResult = results.getOrNull(1)

        val root = idResult != null && idResult.success && idResult.stdout.contains("uid=0")
        val mode = if (readResult != null && readResult.success) {
            parseModeOutput(readResult.stdout)
        } else {
            null
        }
        Log.i(TAG, "探测导航方式：root=$root，navigation_mode=$mode")
        return Snapshot(mode = mode, rootAvailable = root)
    }

    /**
     * 「边缘滑动入口」分组要不要显示（任务 90JF 第 2 条）。
     *
     * 参数用可空的布尔而不是引用「入口方式」的枚举：入口二选一属于 90JG，
     * 那张卡还没做，这里不提前定死它的类型。约定：
     * - `true`  = 入口方式已经选了「边缘滑动」→ 显示；
     * - `false` = 入口方式选了「悬浮球」→ **不显示**（本卡验收目标 ①）；
     * - `null`  = 还没有入口方式可选项（90JG 之前，唯一入口就是边缘滑动）→ 显示。
     *
     * 90JG 落地后，设置页只要把真实选择传进来，显隐就自动成立，不用再改这里的判断。
     */
    fun shouldShowSection(edgeSwipeEntry: Boolean?): Boolean = edgeSwipeEntry != false

    /**
     * 解析 `settings get secure navigation_mode` 的输出（纯函数，可单测）。
     *
     * 真实输出形态：正常一行数字（可能带换行 / 空格）；没设置过时是字面量 `null`；
     * 失败时可能为空。除 0 / 2 之外一律判为「读不到」，**不许**把 1 之类的历史值猜成三键。
     */
    internal fun parseModeOutput(raw: String?): Int? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val value = text.toIntOrNull() ?: return null
        return NavMode.fromValue(value)?.value
    }

    /**
     * 点一下「切换」时的目标值（纯函数，可单测）。
     *
     * - 当前是手势（2）→ 切三键（0）；
     * - 当前是三键（0）→ 切手势（2）；
     * - 当前读不到（null）→ 目标三键（0）：本页面的存在意义就是让边缘滑动能用，
     *   读不到时按「先切到三键」处理，切完立刻回读系统值，以系统为准。
     */
    internal fun toggleTarget(current: Int?): Int = when (current) {
        MODE_THREE_BUTTON -> MODE_GESTURE
        else -> MODE_THREE_BUTTON
    }

    /**
     * 重新读值后怎么显示（纯函数，可单测）。
     *
     * 硬性要求：**读值失败不许覆盖显示**。重新读拿到 null 时保留上一次显示的值，
     * 避免出现「切完变空白 / 变未知」这种更让人困惑的状态；真正的新值永远来自系统。
     */
    internal fun afterRead(previous: Int?, fresh: Int?): Int? = fresh ?: previous

    /** 统一的命令失败描述：超时 → 跳过 → stderr → stdout → 退出码，全部中文。 */
    internal fun describeFailure(result: ShellResult): String = when {
        result.timedOut -> "命令超时（${RootShell.COMMAND_TIMEOUT_MS / 1000} 秒没有返回），已终止 root 会话"
        result.skipped -> result.stderr.ifBlank { "命令未执行（root 会话不可用）" }
        else -> result.stderr.trim().ifBlank { result.stdout.trim() }
            .ifBlank { "退出码 ${result.exit}，没有输出" }
    }

    /** 造一个带中文原因的失败结果；不让 Result.failure 的调用点自己记日志。 */
    private fun failure(reason: String): Result<Unit> = Result.failure(NavModeException(reason))
}

/**
 * 导航方式的两种取值。
 *
 * 只放数字与判断，**界面文案不在这里**：中文一律进 `strings.xml`（铁律 16）。
 */
enum class NavMode(val value: Int) {
    /** 三键导航：底部出现三键栏，边缘滑动不再被系统返回抢走（90JE 实测）。 */
    THREE_BUTTON(NavModeController.MODE_THREE_BUTTON),

    /** 手势导航：系统默认，边缘滑动会被返回手势吞掉。 */
    GESTURE(NavModeController.MODE_GESTURE);

    /** 写日志用的中文名（日志页与 logcat 都是中文，与全工程一致）。 */
    internal val labelForLog: String
        get() = when (this) {
            THREE_BUTTON -> "三键"
            GESTURE -> "手势"
        }

    companion object {
        /** 由系统值反查枚举；0 / 2 之外的任何值（含 null）都返回 null。 */
        fun fromValue(value: Int?): NavMode? = entries.firstOrNull { it.value == value }
    }
}

/** [NavModeController.setMode] 的失败载体：message 就是给用户看的中文原因。 */
class NavModeException(message: String) : Exception(message)
