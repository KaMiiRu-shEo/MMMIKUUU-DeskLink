package com.mmmikuuu.desklink.ui

/**
 * 「开发者选项」的解锁状态（任务书 §11.1 / §17.1）。
 *
 * ### 为什么只放内存、不持久化
 * 任务 12 的硬性要求 2 明确「不许为预留项新增数据模型字段」，而给 DebugConfig 加一个
 * `devOptionsUnlocked` 同样要动 schema（AppSettings.schemaVersion +1 + 迁移函数），
 * 会破坏持久化兼容。权衡后选择：
 * - **默认关闭**（进程一起就是关的，§17.1 的「默认关闭」字面成立）；
 * - 解锁后**在本次运行内一直有效**，杀掉进程重开又回到隐藏状态；
 * - 这样既不需要新字段，也不会出现「用户看不到但配置里是开着的」这种脏状态。
 *
 * 状态用 `object` 保存，设置页转屏、来回进出都不会丢；只在进程死亡时失效。
 */
internal object DevOptions {

    /** 任务书 §11.1：连点版本号 7 次解锁。 */
    const val UNLOCK_TAPS: Int = 7

    /** 任务 12：连点计数 3 秒内累计（两次点击间隔超过 3 秒就重新数）。 */
    const val TAP_WINDOW_MS: Long = 3_000L

    /** 距离解锁还差这么多次时，界面开始给「再点 N 次」的提示。 */
    const val HINT_FROM_REMAINING: Int = 3

    /** 当前是否已解锁（进程内有效）。 */
    @Volatile
    var unlocked: Boolean = false
        private set

    /**
     * 标记为已解锁。
     *
     * @return true 表示「这次才刚解锁」（界面据此只弹一次中文提示），false 表示之前就解锁了
     */
    fun unlock(): Boolean {
        val firstTime = !unlocked
        unlocked = true
        return firstTime
    }

    /** 单元测试专用：把状态复位。生产代码不许调用。 */
    fun resetForTest() {
        unlocked = false
    }
}

/**
 * 一次点击版本号之后的判定结果。
 *
 * 界面只关心两件事：要不要显示「再点 N 次」，以及**这次是不是刚好凑够 7 下**。
 */
internal sealed class TapResult {

    /** 还在累计；[remaining] 是距离解锁还差几次。 */
    data class Counting(val count: Int, val remaining: Int) : TapResult()

    /** 凑够了 7 次（计数已清零，下一次从头数）。 */
    object Reached : TapResult()
}

/**
 * 版本号连点计数器（纯逻辑，可单测）。
 *
 * 规则（任务 12）：
 * - 两次点击间隔 **超过 [windowMs]** 就从头数（3 秒内累计）；
 * - 累计到 [target] 次报告一次 [TapResult.Reached]，并把计数清零，
 *   这样解锁之后再点 7 下不会重复触发；
 * - 计数不依赖任何 Android API，时间由调用方传入（`SystemClock.elapsedRealtime()` 或当前毫秒），
 *   单测可以随便造时间。
 */
internal class VersionTapCounter(
    private val target: Int = DevOptions.UNLOCK_TAPS,
    private val windowMs: Long = DevOptions.TAP_WINDOW_MS
) {

    private var count: Int = 0
    private var lastTapAt: Long = Long.MIN_VALUE

    /** 当前累计次数（界面上不显示，单测用）。 */
    val currentCount: Int
        get() = count

    /**
     * 记录一次点击。
     *
     * @param now 本次点击的时刻（毫秒，必须单调递增；第一次调用传什么都行）
     */
    fun onTap(now: Long): TapResult {
        // 第一次点击（lastTapAt 是哨兵）或间隔超窗：重新开始数
        if (lastTapAt == Long.MIN_VALUE || now - lastTapAt > windowMs || now < lastTapAt) {
            count = 0
        }
        lastTapAt = now
        count += 1
        if (count >= target) {
            count = 0
            return TapResult.Reached
        }
        return TapResult.Counting(count = count, remaining = target - count)
    }

    /** 清零（例如界面离开再回来）。 */
    fun reset() {
        count = 0
        lastTapAt = Long.MIN_VALUE
    }
}
