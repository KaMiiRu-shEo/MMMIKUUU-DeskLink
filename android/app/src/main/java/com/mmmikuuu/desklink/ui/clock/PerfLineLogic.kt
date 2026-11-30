package com.mmmikuuu.desklink.ui.clock

import com.mmmikuuu.desklink.net.PerfSnapshot
import kotlin.math.roundToInt

/**
 * 时钟页性能读数的**纯逻辑**（任务 90JM）。
 *
 * 为什么单独拆出来（与 [ClockLogic] 同一个理由）：
 * 「哪几项该出现、缺字段时会不会多出一个分隔符、数值怎么格式化」全是输入到输出的问题，
 * 放进 Composable 里就只能靠真机截图看，放进这里就能在 JVM 单测里一条条断言。
 * 所以本文件**不许** import 任何 Android / Compose 类，也**不含中文字面量**
 * （标签从 `strings.xml` 取，见 [PerfLabel]）。
 *
 * 三条口径（对应任务卡的「不许显示假数据」）：
 * 1. **有哪项显示哪项**：字段为 null 就整项跳过，不补 0、不补 `—`；
 * 2. **分隔符不残留**：拼接用 `joinToString`，只有真正存在的项之间才出现 ` · `；
 * 3. **一项都没有 = 占位符**：由调用方传入（`CLOCK_PERF_PLACEHOLDER` = `—`），
 *    本文件不自己写那个字符，也不编造读数。
 */

/**
 * 一项读数属于哪个指标。
 *
 * 之所以是枚举而不是直接存中文字符串：标签文案必须进 `strings.xml`（铁律 16），
 * 而「这一项是什么」是纯逻辑问题 —— 渲染端拿枚举去查资源，逻辑层保持零中文。
 */
internal enum class PerfField {
    /** CPU 占用（%）。 */
    CPU_USAGE,

    /** CPU 温度（°C）。 */
    CPU_TEMP,

    /** GPU 占用（%）。 */
    GPU_USAGE,

    /** GPU 温度（°C）。 */
    GPU_TEMP,

    /** CPU 风扇转速（rpm）。 */
    FAN_CPU
}

/**
 * 单行里用的标签档位。
 *
 * [NONE] 是**故意留的**：一行里 CPU 占用与 CPU 温度挨在一起时，温度只写 `62°` 就够读，
 * 再写一遍「CPU」会让这一行变长一倍（任务卡给的样张就是 `CPU 37% · 62° · GPU 12% · 风扇 1200`）。
 * 但**CPU 占用缺失、只剩温度**时就必须把标签补回来，否则屏幕上孤零零一个 `62°`
 * 分不清是 CPU 还是 GPU —— 这个判断写在 [PerfLineLogic.entriesOf] 里，渲染端不需要知道。
 */
internal enum class PerfLabel {
    /** CPU。 */
    CPU,

    /** GPU。 */
    GPU,

    /** 风扇。 */
    FAN,

    /** 不带标签（紧跟在上一条同名指标后面的温度）。 */
    NONE
}

/**
 * 一项待显示的读数。
 *
 * @property field 属于哪个指标（环 / 条 / 表盘要按字段取**完整**标签时用它）
 * @property label 单行里的标签档位（CPU 温度可能是 [PerfLabel.NONE]）
 * @property value 已经格式化好的文本（`37%` / `62°` / `1200`），渲染端不再做数字格式化
 * @property pct 进度，0–100；只决定环 / 条的长度，**不参与显示**。
 *                只有占用率类指标有值（温度与转速没法换算成比例，一律 0）
 */
internal data class PerfEntry(
    val field: PerfField,
    val label: PerfLabel,
    val value: String,
    val pct: Float = 0f
)

/**
 * 性能读数的拼接与格式化。
 *
 * 全部函数都是纯的：同样输入永远同样输出，不读配置、不碰磁盘、不依赖当前时间。
 */
internal object PerfLineLogic {

    /** 分隔符：任务卡样张用的就是 ` · `（空格 + 中点 + 空格）。 */
    const val SEPARATOR: String = " · "

    /** 百分比后缀。 */
    private const val SUFFIX_PERCENT = "%"

    /** 摄氏度后缀：任务卡样张写的是 `62°`，不带 C。 */
    private const val SUFFIX_DEGREE = "°"

    /**
     * 由一帧快照算出「该显示哪几项」。
     *
     * 顺序固定为 CPU 占用 → CPU 温度 → GPU 占用 → GPU 温度 → 风扇，
     * 与任务卡样张一致；**缺哪项就整项不出现在列表里**（不会留下空槽，也不会多出分隔符）。
     *
     * @param snapshot null（没数据 / 刚断连）→ 返回空列表
     */
    fun entriesOf(snapshot: PerfSnapshot?): List<PerfEntry> {
        if (snapshot == null) return emptyList()
        val entries = ArrayList<PerfEntry>(5)

        snapshot.cpuUsage?.let {
            entries += PerfEntry(PerfField.CPU_USAGE, PerfLabel.CPU, percent(it), it.toPct())
        }
        snapshot.cpuTemp?.let {
            // CPU 占用已经带了标签，温度就只写 62°；占用缺失时补回标签，避免孤立的 62° 认不出是谁
            val label = if (snapshot.cpuUsage == null) PerfLabel.CPU else PerfLabel.NONE
            entries += PerfEntry(PerfField.CPU_TEMP, label, degree(it))
        }
        snapshot.gpuUsage?.let {
            entries += PerfEntry(PerfField.GPU_USAGE, PerfLabel.GPU, percent(it), it.toPct())
        }
        snapshot.gpuTemp?.let {
            val label = if (snapshot.gpuUsage == null) PerfLabel.GPU else PerfLabel.NONE
            entries += PerfEntry(PerfField.GPU_TEMP, label, degree(it))
        }
        snapshot.fanCpu?.let { entries += PerfEntry(PerfField.FAN_CPU, PerfLabel.FAN, rpm(it)) }
        return entries
    }

    /**
     * 拼成一行；一项都没有时返回 [placeholder]。
     *
     * @param entries [entriesOf] 的结果
     * @param labelOf 标签档位 → 本地化文案（渲染端传 `stringResource(...)`；[PerfLabel.NONE] 返回空串）
     * @param placeholder 没有数据时显示的占位符（`—`）
     */
    fun render(
        entries: List<PerfEntry>,
        labelOf: (PerfLabel) -> String,
        placeholder: String
    ): String {
        if (entries.isEmpty()) return placeholder
        return entries.joinToString(SEPARATOR) { entry ->
            val label = labelOf(entry.label).trim()
            if (label.isEmpty()) entry.value else label + " " + entry.value
        }
    }

    /**
     * 百分比：四舍五入到整 %。
     *
     * 为什么不留一位小数：电脑端 mock 数据带一位小数（`37.5`），照原样显示会让
     * 这一行每 1.5 秒多跳一位数字，看着像在闪；整 % 的跳变恰好就是「数值在动」的证据。
     * 非法值（NaN / 无穷）按 0 处理 —— 走到这里说明上游已经筛过一遍，这里只兜底不崩。
     *
     * @param value 取值（0–100 之外不钳制：真出现 105% 那是有事，应该被看见）
     */
    fun percent(value: Double): String = numberText(value) + SUFFIX_PERCENT

    /** 摄氏度：四舍五入到整度，后缀 `°`（不带 C，与样张一致）。 */
    fun degree(value: Double): String = numberText(value) + SUFFIX_DEGREE

    /** 风扇转速：四舍五入到整 rpm，不带单位（样张就是 `1200`）。 */
    fun rpm(value: Double): String = numberText(value)

    /** 数字统一走这里：NaN / 无穷 → `0`，其余四舍五入到整数。 */
    private fun numberText(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "0"
        return value.roundToInt().toString()
    }

    /** 占用率 → 进度（0–100，超范围钳回）；只给环 / 条 / 表盘用。 */
    private fun Double.toPct(): Float =
        if (isNaN() || isInfinite()) 0f else coerceIn(0.0, 100.0).toFloat()
}
