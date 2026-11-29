package com.mmmikuuu.desklink.ui

/**
 * 页面过渡的**纯逻辑**（任务 90JL8）。
 *
 * 为什么单独抽一个文件：过渡时长和「减少动效」的降级规则是**可以被 JVM 单测锁住**的，
 * 一旦把它们写成 Activity 里的私有字段，就只能靠真机肉眼看。这里不 import 任何 Android 类，
 * 因此 `gradlew test` 里能直接断言（见 `ui/ClockPageTransitionTest`）。
 *
 * 口径（与任务书一致）：
 * 1. 进入时钟页：**220ms 淡入**；
 * 2. 退出时钟页：**180ms 淡出**；
 * 3. `appearance.reduceMotion=true` 时两个方向都**瞬时**（0ms），不做任何动画 ——
 *    这是「减少动效」开关的既有语义，时钟页内部的翻页 / 漂移动画也走同一套判断。
 *
 * 真正的动画资源绑定（`overrideActivityTransition` / `overridePendingTransition`）
 * 在 [ClockActivity] 里，本文件只负责「该不该动、动多久」。
 */
object PageTransition {

    /** 进入时钟页的淡入时长（毫秒）。必须与 `res/anim/clock_page_fade_in.xml` 的 duration 一致。 */
    const val ENTER_MS: Int = 220

    /** 退出时钟页的淡出时长（毫秒）。必须与 `res/anim/clock_page_fade_out.xml` 的 duration 一致。 */
    const val EXIT_MS: Int = 180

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
