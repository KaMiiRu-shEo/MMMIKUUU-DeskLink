package com.mmmikuuu.desklink.ui.clock

import com.mmmikuuu.desklink.net.PerfSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PerfLineLogic] 的单测（任务 90JM 第 6 条 ③）。
 *
 * 要守的就一句话：**缺字段不许出现多余分隔符，也不许出现假数值**。
 * 所以每条用例都断言**完整字符串**，不用 `contains` —— 多一个空格都该被抓到。
 *
 * 标签用 [fakeLabels] 这套稳定文案代替 `strings.xml`：
 * 纯逻辑层不该依赖 Android 资源，真实文案由渲染端注入（见 `PerfModule`）。
 */
class PerfLineLogicTest {

    /** 与 `strings.xml` 同义的假标签：CPU / GPU / 风扇。 */
    private val fakeLabels: (PerfLabel) -> String = { label ->
        when (label) {
            PerfLabel.CPU -> "CPU"
            PerfLabel.GPU -> "GPU"
            PerfLabel.FAN -> "风扇"
            PerfLabel.NONE -> ""
        }
    }

    /** 占位符的原文（与 `CLOCK_PERF_PLACEHOLDER` 一致；这里写死以免测试依赖数据层改动）。 */
    private val placeholder = "—"

    /** 拼一行的便捷方法。 */
    private fun render(snapshot: PerfSnapshot?): String =
        PerfLineLogic.render(PerfLineLogic.entriesOf(snapshot), fakeLabels, placeholder)

    /** 用例 ③-a：五个字段齐全 —— 逐字等于任务卡给的样张。 */
    @Test
    fun fullSnapshotMatchesTheSampleLine() {
        val snapshot = PerfSnapshot(
            cpuUsage = 37.0,
            cpuTemp = 62.0,
            gpuUsage = 12.0,
            gpuTemp = 55.0,
            fanCpu = 1200.0
        )

        assertEquals(
            "CPU 37% · 62° · GPU 12% · 55° · 风扇 1200",
            render(snapshot)
        )
    }

    /** 用例 ③-b：没有数据（null）→ 只有占位符，一个字符都不多。 */
    @Test
    fun nullSnapshotRendersPlaceholderOnly() {
        assertEquals("—", render(null))
        assertTrue("null 时条目列表必须为空", PerfLineLogic.entriesOf(null).isEmpty())
    }

    /**
     * 用例 ③-c：缺字段不出现多余分隔符（本卡的重点验收项）。
     *
     * 只推 CPU 占用与风扇：中间不该出现 ` · ` 的空档，也不该出现 ` · CPU` 这种残段。
     */
    @Test
    fun missingFieldsLeaveNoDanglingSeparator() {
        val snapshot = PerfSnapshot(cpuUsage = 37.0, fanCpu = 1200.0)

        val text = render(snapshot)

        assertEquals("CPU 37% · 风扇 1200", text)
        assertFalse("不许出现连续分隔符", text.contains(" ·  · "))
        assertFalse("不许以分隔符结尾", text.endsWith(" · "))
        assertFalse("不许以分隔符开头", text.startsWith(" · "))
    }

    /** 用例 ③-d：只剩 CPU 温度时**必须补回标签**（否则屏幕上孤零零一个 62° 认不出是谁）。 */
    @Test
    fun loneTemperatureKeepsItsLabel() {
        assertEquals("CPU 62°", render(PerfSnapshot(cpuTemp = 62.0)))
        assertEquals("GPU 48°", render(PerfSnapshot(gpuTemp = 48.0)))
    }

    /** 用例 ③-e：GPU 占用在、GPU 温度也在 → 温度不重复标签（与样张一致）。 */
    @Test
    fun temperatureAfterSameUsageDropsItsLabel() {
        assertEquals("GPU 12% · 55°", render(PerfSnapshot(gpuUsage = 12.0, gpuTemp = 55.0)))
    }

    /** 用例 ③-f：只剩风扇一项 → 不带任何多余分隔符。 */
    @Test
    fun onlyFanRendersSingleItem() {
        assertEquals("风扇 1200", render(PerfSnapshot(fanCpu = 1200.0)))
    }

    /** 用例 ③-g：空快照（全 null）等价于没有数据 → 占位符。 */
    @Test
    fun emptySnapshotRendersPlaceholder() {
        assertEquals("—", render(PerfSnapshot()))
    }

    /**
     * 用例 ③-h：数值格式化 —— 四舍五入到整数，NaN / 无穷兜成 0。
     *
     * 电脑端 mock 数据带一位小数（`37.5`），整 % 显示才不会每 1.5 秒闪一位数字。
     */
    @Test
    fun numbersAreRoundedToIntegers() {
        assertEquals("37%", PerfLineLogic.percent(37.0))
        assertEquals("38%", PerfLineLogic.percent(37.5))
        assertEquals("38%", PerfLineLogic.percent(37.6))
        assertEquals("62°", PerfLineLogic.degree(62.4))
        assertEquals("63°", PerfLineLogic.degree(62.5))
        assertEquals("1200", PerfLineLogic.rpm(1200.0))
        assertEquals("1201", PerfLineLogic.rpm(1200.6))
        assertEquals("NaN 不许显示成 NaN", "0%", PerfLineLogic.percent(Double.NaN))
        assertEquals("无穷不许显示成 Infinity", "0°", PerfLineLogic.degree(Double.POSITIVE_INFINITY))
    }

    /** 用例 ③-i：分隔符就是任务卡样张里的 ` · `（空格 + 中点 + 空格）。 */
    @Test
    fun separatorIsTheMiddleDotWithSpaces() {
        assertEquals(" · ", PerfLineLogic.SEPARATOR)
        assertEquals(
            "CPU 1% · GPU 2%",
            PerfLineLogic.render(
                PerfLineLogic.entriesOf(PerfSnapshot(cpuUsage = 1.0, gpuUsage = 2.0)),
                fakeLabels,
                placeholder
            )
        )
    }

    /**
     * 用例 ③-j：只有占用率类指标带进度（环 / 条 / 表盘用），温度与转速的 pct 恒为 0。
     *
     * 温度没法换算成 0–100 的比例，硬给一个数就是编数据。
     */
    @Test
    fun onlyUsageFieldsCarryProgress() {
        val entries = PerfLineLogic.entriesOf(
            PerfSnapshot(cpuUsage = 37.0, cpuTemp = 62.0, gpuTemp = 55.0, fanCpu = 1200.0)
        )
        val pctByField = entries.associate { it.field to it.pct }

        assertEquals(37f, pctByField[PerfField.CPU_USAGE]!!, 0.001f)
        assertEquals(0f, pctByField[PerfField.CPU_TEMP]!!, 0.001f)
        assertEquals(0f, pctByField[PerfField.GPU_TEMP]!!, 0.001f)
        assertEquals(0f, pctByField[PerfField.FAN_CPU]!!, 0.001f)
    }

    /** 用例 ③-k：进度钳在 0–100（脏数据不许把进度条画到框外）。 */
    @Test
    fun progressIsClamped() {
        assertEquals(100f, PerfLineLogic.entriesOf(PerfSnapshot(cpuUsage = 180.0))[0].pct, 0.001f)
        assertEquals(0f, PerfLineLogic.entriesOf(PerfSnapshot(cpuUsage = -5.0))[0].pct, 0.001f)
    }

    /**
     * 用例 ③-l：条目的**顺序**固定（CPU → GPU → 风扇），与任务卡样张一致。
     *
     * 顺序要是跟着 JSON 键顺序变，屏幕上每帧都会重排，看着像在跳。
     */
    @Test
    fun entryOrderIsStable() {
        val entries = PerfLineLogic.entriesOf(
            PerfSnapshot(cpuTemp = 62.0, fanCpu = 1200.0, gpuUsage = 12.0, cpuUsage = 37.0, gpuTemp = 55.0)
        )
        assertEquals(
            listOf(
                PerfField.CPU_USAGE,
                PerfField.CPU_TEMP,
                PerfField.GPU_USAGE,
                PerfField.GPU_TEMP,
                PerfField.FAN_CPU
            ),
            entries.map { it.field }
        )
    }
}
