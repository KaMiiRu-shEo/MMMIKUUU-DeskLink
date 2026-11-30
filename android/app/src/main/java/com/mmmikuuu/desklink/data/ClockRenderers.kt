package com.mmmikuuu.desklink.data

/*
 * 「变体 → 渲染器」映射表（任务 90JL9 新增）。
 *
 * 为什么需要它：本任务要求「注册表里的每个变体都有真实现，一个都不许回落到默认」。
 * 光靠人眼看代码是证明不了的 —— 只要分派里还有一个 else，删掉任何一个分支
 * 程序照样能画（只是画错），单测也发现不了。
 *
 * 所以把「谁对应谁」抽成这张**纯数据表**：
 * 1. 每个已登记变体都必须在这里有一项（ClockVariants.all 与 ClockRenderer.entries 一一对应，单测逐项断言）；
 * 2. 渲染端用 when (ClockRenderers.of(slot.variant)) 分派，每个渲染器一个分支；
 * 3. 映射不到（= 有人加了变体忘了加渲染器）时单测会红，而不是悄悄画成默认变体。
 *
 * 这个文件不碰 Compose、不碰 Android：纯 Kotlin，JVM 单测直接跑。
 */

/**
 * 一个**渲染器**：某个变体应该由哪一段绘制代码来画。
 *
 * 名字是英文常量（FLIP_CARD 之类）而不是中文，因为它是代码里的标识符；
 * 中文说明写在 ClockVariant.name 里，两边一一对应。
 *
 * @property kind 属于哪个模块类型
 * @property style 对应哪个变体短码（与注册表逐字相同）
 */
internal enum class ClockRenderer(val kind: ClockModuleKind, val style: String) {

    // ---- time：4 个变体，4 个渲染器 ----

    /** T1 翻页卡：两块卡拼 HH:mm。 */
    FLIP_CARD(ClockModuleKind.TIME, "T1"),

    /** T2 读数板：上下通栏细线 + 大号数字 + 右侧秒数。 */
    READOUT(ClockModuleKind.TIME, "T2"),

    /** T5 竖排时刻表：时 / 分各一列。 */
    STACKED_TIME(ClockModuleKind.TIME, "T5"),

    /** T6 日刻度：只画数字（刻度尺已拆成 rail）。 */
    DAY_DIAL(ClockModuleKind.TIME, "T6"),

    // ---- rail：1 个变体 ----

    /** R1 日刻度尺：48 格 + 指针 + 五个锚点。 */
    DAY_RAIL(ClockModuleKind.RAIL, "R1"),

    // ---- seconds：1 个变体 ----

    /** S1 顶线：贴框顶向两侧生长的细线。 */
    TOP_LINE(ClockModuleKind.SECONDS, "S1"),

    // ---- date：2 个变体 ----

    /** D1 单行小字。 */
    DATE_SINGLE(ClockModuleKind.DATE, "D1"),

    /** D2 竖排四行。 */
    DATE_STACKED(ClockModuleKind.DATE, "D2"),

    // ---- status：3 个变体 ----

    /** C1 圆点。 */
    STATUS_DOT(ClockModuleKind.STATUS, "C1"),

    /** C2 文字行。 */
    STATUS_TEXT(ClockModuleKind.STATUS, "C2"),

    /** C5 胶囊徽标。 */
    STATUS_CAPSULE(ClockModuleKind.STATUS, "C5"),

    // ---- perf：4 个变体 ----

    /** P1 单行。 */
    PERF_LINE(ClockModuleKind.PERF, "P1"),

    /** P3 双环仪表。 */
    PERF_DUAL_GAUGE(ClockModuleKind.PERF, "P3"),

    /** P4 横向条。 */
    PERF_BARS(ClockModuleKind.PERF, "P4"),

    /** P5 单表盘。 */
    PERF_DIAL(ClockModuleKind.PERF, "P5"),

    // ---- brand：2 个变体 ----

    /** B1 角落小字。 */
    BRAND_CORNER(ClockModuleKind.BRAND, "B1"),

    /** B3 竖排侧标。 */
    BRAND_VERTICAL(ClockModuleKind.BRAND, "B3");

    /** 这一项对应的变体 id（time:T1 这种写法），日志与单测都用它。 */
    val variantId: String get() = kind.id + ":" + style
}

/** 变体 ↔ 渲染器的纯查询（无状态、无副作用）。 */
internal object ClockRenderers {

    /**
     * 按 (类型, 短码) 查渲染器；**查不到返回 null**（这里刻意不兜底）。
     *
     * 不兜底的理由：这张表的存在意义就是「登记了就必须有实现」。
     * 兜底会让「忘记加渲染器」这件事变成静默的画错，而那正是本任务要消灭的东西。
     * 渲染端拿到 null 时自己决定画什么（各模块都写了防御分支），
     * 但单测 everyRegisteredVariantHasItsOwnRenderer 会先把这条路堵死。
     */
    fun of(kind: ClockModuleKind, rawStyle: String): ClockRenderer? {
        // 与 ClockVariants.find 同一套宽容口径：先去 "time:" / "time/" 前缀再比，
        // 否则手工改过的配置（写成 time:T2）会在这里查不到，白白触发兜底。
        val raw = rawStyle.trim()
        val withoutPrefix = when {
            raw.contains(':') -> raw.substringAfter(':')
            raw.contains('/') -> raw.substringAfter('/')
            else -> raw
        }
        val style = withoutPrefix.trim().uppercase()
        if (style.isEmpty()) return null
        return ClockRenderer.entries.firstOrNull { it.kind == kind && it.style == style }
    }

    /** 按变体查渲染器（变体一定是 resolve 过的，正常情况下必然能查到）。 */
    fun of(variant: ClockVariant): ClockRenderer? = of(variant.kind, variant.style)

    /** 某个类型登记的全部渲染器（顺序 = 枚举声明顺序 = 注册表顺序）。 */
    fun of(kind: ClockModuleKind): List<ClockRenderer> = ClockRenderer.entries.filter { it.kind == kind }
}
