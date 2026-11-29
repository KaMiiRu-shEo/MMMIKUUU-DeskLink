package com.mmmikuuu.desklink.ui

/**
 * 页面过渡的**纯逻辑**（任务 90JL8）。
 *
 * 为什么单独抽一个文件：过渡时长和「减少动效」的降级规则是**可以被 JVM 单测锁住**的，
 * 一旦把它们写成 Activity 里的私有字段，就只能靠真机肉眼看。这里不 import 任何 Android 类，
 * 因此 `gradlew test` 里能直接断言（见 `ui/ClockPageTransitionTest`）。
 *
 * 口径（与任务书一致；风格按使用者 2026-11-29 的拍板）：
 * 1. 进入时钟页：**220ms 淡入 + 8dp 上滑**（纯淡入容易被看成"闪一下"，加一点位移更像个页面）；
 * 2. 退出时钟页：**180ms 淡出 + 8dp 下滑** —— 就是进入动画的**倒放**
 *    （使用者 2026-11-29 追加要求：从桌搭回主面板时按进入倒放）。距离与进入相同、方向相反，
 *    两段才像同一页在"推进 / 退回"；
 * 3. `appearance.reduceMotion=true` 时两个方向都**瞬时**（0ms），不做任何动画 ——
 *    这是「减少动效」开关的既有语义，时钟页内部的翻页 / 漂移动画也走同一套判断。
 *
 * 真正的动画资源绑定（`overrideActivityTransition` / `overridePendingTransition`）
 * 在 [ClockActivity] 里，本文件只负责「该不该动、动多久」。
 */
object PageTransition {

    /** 进入时钟页的时长（毫秒）。必须与 `res/anim/clock_page_enter.xml` 的 `android:duration` 一致。 */
    const val ENTER_MS: Int = 220

    /** 退出时钟页的时长（毫秒）。必须与 `res/anim/clock_page_exit.xml` 的 `android:duration` 一致。 */
    const val EXIT_MS: Int = 180

    /**
     * 进入时向上滑动的距离（dp）。必须与 `res/anim/clock_page_enter.xml` 的 `android:fromYDelta` 一致。
     *
     * 起点在下方 8dp、终点归位 = 视觉上的"上滑 8dp"。只改窗口整体位移，不改页面内部布局。
     */
    const val ENTER_OFFSET_DP: Int = 8

    /**
     * 退出时向下滑动的距离（dp）。必须与 `res/anim/clock_page_exit.xml` 的 `android:toYDelta` 一致。
     *
     * **倒放**：与 [ENTER_OFFSET_DP] 取同一个值（8dp），只是方向相反。
     * 两个常量分开写是为了让"改了一边忘另一边"能被单测抓住；它们的值必须相等。
     */
    const val EXIT_OFFSET_DP: Int = 8

    /** 「瞬时」的时长：reduceMotion 打开时两个方向都用它，目标状态直达、不播动画。 */
    const val NONE_MS: Int = 0

    /**
     * 一次过渡的时长计划。
     *
     * @property enterMs 该方向的进入时长（毫秒）
     * @property exitMs 该方向的退场时长（毫秒）
     * @property animated false = 不播动画（reduceMotion 打开）；调用方据此选「0 时长」的动画资源，
     *   而不是「随便选一个短动画」—— 少一个分支就少一种「明明关了动效还在闪」的可能。
     */
    data class Plan(
        val enterMs: Int,
        val exitMs: Int,
        val animated: Boolean
    )

    /**
     * 按「减少动效」开关算出本次过渡的时长。
     *
     * 纯函数：同样的输入永远得到同样的结果，没有状态、没有 IO，不需要 Context。
     *
     * @param reduceMotion `AppearanceConfig.reduceMotion`；true 时进入/退出都是 0ms
     */
    fun plan(reduceMotion: Boolean): Plan =
        if (reduceMotion) {
            // 目标直达：两个方向都不许有动画帧
            Plan(enterMs = NONE_MS, exitMs = NONE_MS, animated = false)
        } else {
            Plan(enterMs = ENTER_MS, exitMs = EXIT_MS, animated = true)
        }
}
