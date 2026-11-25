package com.mmmikuuu.desklink.debug

import android.content.Context

/**
 * 任务 90JD2 的实验入口 —— **release 变体的空壳**。
 *
 * 真正的探针代码放在 \`src/debug/java/.../OrientationAnchorProbe.kt\`，
 * release 变体根本不编译那份文件（Gradle 的源集规则：src/debug 只进 debug 包）。
 *
 * 这里保留同名同 API 的空壳，是为了让设置页那一行在两种变体下都能编译，
 * 而正式包里：
 * - [isAvailable] 恒为 false → 设置页那一行**不显示**；
 * - [start] 直接返回 false，[stop] 什么都不做 → 即使被别的代码误调也绝不会建出任何窗口。
 *
 * 所以「实验代码不参与 release 构建」不是靠注释保证的，而是靠源集 + 这个空壳两道硬保证。
 */
object OrientationAnchorProbe {

    /** 日志 tag（与 debug 版保持一致，便于对照日志格式）。 */
    const val TAG: String = "OrientationAnchorProbe"

    /** release 包里永远不可用：设置页据此隐藏整行。 */
    fun isAvailable(): Boolean = false

    /** release 包里永远没有实验在跑。 */
    fun isRunning(): Boolean = false

    /** release 包里什么都不做。 */
    fun start(context: Context): Boolean = false

    /** release 包里没有需要收尾的东西。 */
    fun stop() = Unit
}
