package com.mmmikuuu.desklink.mode

import java.util.concurrent.atomic.AtomicLong

/**
 * 「关机收尾中」的豁免窗口（任务 90JP，**纯逻辑、零 Android 依赖**，可在 JVM 上直接单测）。
 *
 * ## 它解决什么问题
 *
 * 电脑关机时，[ModeController.handlePowerOff] 的顺序是「先投递 `ReturnToConsole`，紧接着拉起主面板」。
 * 投递是**异步入队**的，真正把模式改成 `PANEL` 的 `enterConsole()` 要排在当前动作之后 ——
 * 也就是说「主面板已经被拉起，但模式还是 `DESK`」这段时间是真实存在的（真机实测 300–1700ms）。
 *
 * 而 90JL8 给主面板 `onStop` 加的守卫是「模式是 `DESK` 就 finish」。
 * 屏幕**亮着**时主面板会真的跑到前台，`onStop` 不会发生，所以这条守卫不会误伤；
 * 但屏幕**已经熄灭**时，主面板一起来就立刻 `onStop`（窗口不可见）——
 * 守卫把这块「关机流程自己拉起的、正要留给用户看的主面板」当成「被时钟页盖住的主面板」收掉了。
 * 结果：亮屏看到的是系统桌面（2026-12-02 真机复现，见 `docs/验收报告/90JP-报告.md`）。
 *
 * ## 为什么是「自过期的时间窗」而不是一个布尔开关
 *
 * 一个没有上限的布尔值一旦漏关（异常、协程被取消、分支提前 return），
 * 就会**永久**把 90JL8 的守卫关掉 —— 那个守卫解决的是另一个真问题（退出时钟时被翻出主面板）。
 * 这里改成「开到某个时刻为止」，时间一到自动恢复守卫，漏关的最坏后果只是多豁免了几秒。
 */
class ShutdownGuardWindow(private val windowMs: Long = WINDOW_MS) {

    /** 窗口开启时刻（毫秒）；[NOT_OPEN] 表示当前没有窗口。 */
    private val openedAt = AtomicLong(NOT_OPEN)

    /** 开一个从现在起 [windowMs] 的豁免窗口（关机收尾开始时调一次）。 */
    fun open(nowMs: Long) {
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
        return elapsed >= 0 && elapsed < windowMs
    }

    companion object {
        /**
         * 窗口长度：要盖住「拉起主面板（最多 2 次 × 1.2s）+ 等模式落到 PANEL + 800ms 落定 + 熄屏」。
         * 真机实测这条链最长约 4.5 秒，留 1.5 秒余量。
         */
        const val WINDOW_MS: Long = 6_000L

        /** 「没有窗口」的哨兵值。 */
        private const val NOT_OPEN = Long.MIN_VALUE
    }
}

/**
 * 主面板 `onStop` 时到底该不该收尾（任务 90JP，纯函数、有 JVM 单测）。
 *
 * 把判断从 `MainActivity.onStop` 里抽出来，是为了让 90JL8 与 90JP 两条语义同时被测试钉住：
 * - **90JL8**：桌搭模式下「时钟页盖住主面板」，必须收尾（否则退出时钟会翻出主面板）；
 * - **90JP**：关机收尾中，`uiMode` 暂时还是 `DESK`，但这块主面板是关机流程自己拉起的，**必须留住**。
 *
 * @param uiMode 当前界面模式
 * @param consoleFinished 本块主面板是否已经收过尾（幂等）
 * @param shutdownReturning 是否处在「关机收尾中」的豁免窗口里
 */
internal fun consoleStopAction(
    uiMode: UiMode,
    consoleFinished: Boolean,
    shutdownReturning: Boolean
): ConsoleStopAction = when {
    consoleFinished -> ConsoleStopAction.ALREADY_FINISHED
    uiMode != UiMode.DESK -> ConsoleStopAction.NOT_DESK
    shutdownReturning -> ConsoleStopAction.SHUTDOWN_RETURNING
    else -> ConsoleStopAction.FINISH
}

/** 主面板 `onStop` 的处理方式，见 [consoleStopAction]。 */
internal enum class ConsoleStopAction {
    /** 收尾（90JL8 的原始语义：时钟页盖住了主面板）。 */
    FINISH,

    /** 关机收尾中：豁免一次，主面板留着给用户亮屏看到（90JP）。 */
    SHUTDOWN_RETURNING,

    /** 已经收过尾，什么都不做。 */
    ALREADY_FINISHED,

    /** 模式不是桌搭，这条守卫本来就不该触发。 */
    NOT_DESK
}
