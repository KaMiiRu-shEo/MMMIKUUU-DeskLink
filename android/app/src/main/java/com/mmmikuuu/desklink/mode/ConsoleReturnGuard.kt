package com.mmmikuuu.desklink.mode

import java.util.concurrent.atomic.AtomicLong

/**
 * 「正在回主面板」的豁免窗口（任务 90JP，**纯逻辑、零 Android 依赖**，可在 JVM 上直接单测）。
 *
 * ## 它解决什么问题
 *
 * 有两条路径会在 `uiMode` 还是 `DESK` 的时候就把主面板拉起来：
 *
 * | 路径 | 顺序 | 窗口长度 |
 * |---|---|---|
 * | **电脑关机**（`PowerOff`） | `dispatch(ReturnToConsole)` → `showPanel()` | [SHUTDOWN_WINDOW_MS] |
 * | **电脑端消失 / 断链**（`WsDown`） | `showPanel()` → `hideClock(removeTask=false)` → `setUiMode(PANEL)` | [WS_DOWN_WINDOW_MS] |
 *
 * 两条路都有一段「主面板已经拉起、模式却还是 `DESK`」的时间（关机那条真机实测 0.3–1.7 秒）。
 * 90JL8 给主面板 `onStop` 加的是「模式是 `DESK` 就 finish」——屏幕**亮着**时主面板会真的跑到前台，
 * 守卫不会误伤；但屏幕**已熄灭**时主面板一起来就 `onStop`（窗口不可见），
 * 守卫就把这块「正要留给用户看的主面板」当成「被时钟页盖住的主面板」收掉，
 * 结果亮屏只剩系统桌面（2026-12-02 真机复现，见 `docs/验收报告/90JP-报告.md`）。
 *
 * 另外 90A 的 `ModeController.state` 观察者（「桌搭动作已完成（模式=DESK）」）是**同一根因的第二个出口**，
 * 所以豁免必须放在唯一收尾入口上，而不是只堵 `onStop`。
 *
 * ## 为什么是「自过期的时间窗」而不是一个布尔开关
 *
 * 一个没有上限的布尔值一旦漏关（异常、协程被取消、分支提前 return），
 * 就会**永久**把 90JL8 的守卫关掉 —— 那个守卫解决的是另一个真问题（退出时钟时被翻出主面板）。
 * 这里改成「开到某个时刻为止」，时间一到自动恢复守卫，漏关的最坏后果只是多豁免几秒。
 */
class ConsoleReturnGuardWindow(private val defaultWindowMs: Long = SHUTDOWN_WINDOW_MS) {

    /** 窗口开启时刻（毫秒）；[NOT_OPEN] 表示当前没有窗口。 */
    private val openedAt = AtomicLong(NOT_OPEN)

    /** 本次窗口长度（毫秒）；配合 [openedAt] 一起读，避免两次原子读之间窗口被改。 */
    @Volatile
    private var lengthMs: Long = defaultWindowMs

    /**
     * 开一个从现在起 [durationMs] 的豁免窗口（回主面板动作开始时调一次）。
     *
     * @param nowMs 当前时刻（与 [isOpen] 用同一个时钟）
     * @param durationMs 窗口长度；断链那条链更短，传 [WS_DOWN_WINDOW_MS] 即可
     */
    fun open(nowMs: Long, durationMs: Long = defaultWindowMs) {
        lengthMs = durationMs
        openedAt.set(nowMs)
    }

    /** 立刻关掉窗口（正常收尾结束时可以调；不调也会自然过期）。 */
    fun close() {
        openedAt.set(NOT_OPEN)
    }

    /**
     * 现在是否还在豁免窗口里。
     *
     * @param nowMs 当前时刻（与 [open] 用同一个时钟）
     */
    fun isOpen(nowMs: Long): Boolean {
        val start = openedAt.get()
        if (start == NOT_OPEN) return false
        val elapsed = nowMs - start
        // elapsed < 0 说明时钟被改过（时区 / 手动改时间）：不豁免，宁可退回 90JL8 的保守行为
        return elapsed >= 0 && elapsed < lengthMs
    }

    companion object {
        /**
         * 关机那条链的窗口：要盖住「拉起主面板（最多 2 次 × 1.2s）+ 等模式落到 PANEL + 800ms 落定 + 熄屏」。
         * 真机实测这条链最长约 4.5 秒，留 1.5 秒余量。
         */
        const val SHUTDOWN_WINDOW_MS: Long = 6_000L

        /**
         * 断链那条链的窗口：`showPanel()`（≤1.2s）+ 收时钟页 + 冻结 + `setUiMode(PANEL)`，都在**同一个动作**里，
         * 真机实测 0.4–1.5 秒。窗口没必要和关机一样长 —— 越短，越不容易挡住正常收尾语义。
         */
        const val WS_DOWN_WINDOW_MS: Long = 2_500L

        /** 「没有窗口」的哨兵值。 */
        private const val NOT_OPEN = Long.MIN_VALUE
    }
}

/**
 * 主面板 `onStop` 时到底该不该收尾（任务 90JP，纯函数、有 JVM 单测）。
 *
 * 把判断从 `MainActivity.onStop` 里抽出来，是为了让 90JL8 与 90JP 两条语义同时被测试钉住：
 * - **90JL8**：桌搭模式下「时钟页盖住主面板」，必须收尾（否则退出时钟会翻出主面板）；
 * - **90JP**：正在回主面板（关机 / 断链），`uiMode` 暂时还是 `DESK`，但这块主面板是自己拉起的，**必须留住**。
 *
 * @param uiMode 当前界面模式
 * @param consoleFinished 本块主面板是否已经收过尾（幂等）
 * @param consoleReturning 是否处在「正在回主面板」的豁免窗口里
 */
internal fun consoleStopAction(
    uiMode: UiMode,
    consoleFinished: Boolean,
    consoleReturning: Boolean
): ConsoleStopAction = when {
    consoleFinished -> ConsoleStopAction.ALREADY_FINISHED
    uiMode != UiMode.DESK -> ConsoleStopAction.NOT_DESK
    consoleReturning -> ConsoleStopAction.CONSOLE_RETURNING
    else -> ConsoleStopAction.FINISH
}

/** 主面板 `onStop` 的处理方式，见 [consoleStopAction]。 */
internal enum class ConsoleStopAction {
    /** 收尾（90JL8 的原始语义：时钟页盖住了主面板）。 */
    FINISH,

    /** 正在回主面板（关机 / 断链）：豁免一次，主面板留着给用户看到（90JP）。 */
    CONSOLE_RETURNING,

    /** 已经收过尾，什么都不做。 */
    ALREADY_FINISHED,

    /** 模式不是桌搭，这条守卫本来就不该触发。 */
    NOT_DESK
}
