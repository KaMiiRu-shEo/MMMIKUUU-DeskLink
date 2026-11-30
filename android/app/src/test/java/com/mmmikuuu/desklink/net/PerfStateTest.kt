package com.mmmikuuu.desklink.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [PerfState] 的单测（任务 90JM 第 6 条 ①）：帧解析的三种边界。
 *
 * 只用真实 JSON 字符串走 [PerfState.updateRaw]，不复刻解析逻辑 ——
 * 这样「电脑端字段名改了」「`data.metrics` 少了一层」这类协议漂移能直接被抓到。
 *
 * 字段名以 `pc_agent/debug.py` 的 `random_metrics()` 为准：
 * `cpu_usage` / `cpu_temp` / `gpu_usage` / `gpu_temp` / `fan_cpu`（全下划线）。
 */
class PerfStateTest {

    /** 每个用例前清空：PerfState 是进程级单例，不清理会让用例互相影响。 */
    @Before
    fun reset() {
        PerfState.clear()
    }

    /**
     * 用例 ①-a：完整帧（电脑端真实形状）五个字段全都解析出来，数值逐项对得上。
     *
     * 帧形状照 `ws_server.frame()`：`{"type":"perf","ts":…,"data":{…}}`。
     */
    @Test
    fun completeFrameFillsEveryField() {
        val raw = """
            {"type":"perf","ts":1699999999999,
             "data":{"metrics":{"cpu_usage":37.5,"cpu_temp":62.0,"gpu_usage":12.4,
                                "gpu_temp":55.5,"fan_cpu":1200}}}
        """.trimIndent()

        val snapshot = PerfState.updateRaw(raw, atMs = 1000L)

        assertNotNull("完整帧必须解析出快照", snapshot)
        snapshot!!
        assertEquals("cpu_usage", 37.5, snapshot.cpuUsage!!, 0.0001)
        assertEquals("cpu_temp", 62.0, snapshot.cpuTemp!!, 0.0001)
        assertEquals("gpu_usage", 12.4, snapshot.gpuUsage!!, 0.0001)
        assertEquals("gpu_temp", 55.5, snapshot.gpuTemp!!, 0.0001)
        assertEquals("fan_cpu 在 JSON 里是整数，也要能读成 1200", 1200.0, snapshot.fanCpu!!, 0.0001)
        assertEquals("atMs 原样写回", 1000L, snapshot.atMs)
        assertTrue("五个字段齐全，hasAny 必须为 true", snapshot.hasAny)
        assertEquals("StateFlow 里必须是刚解析出来的这一份", snapshot, PerfState.snapshot.value)
    }

    /**
     * 用例 ①-b：缺字段。
     *
     * 电脑端开没开「风扇」采集器决定有没有 `fan_cpu`，所以缺字段是常态而不是错误：
     * 缺的字段必须是 null（不是 0 —— 0 就是「假数据」），其余照常解析。
     */
    @Test
    fun missingFieldsBecomeNullNotZero() {
        val raw = """{"type":"perf","ts":1,"data":{"metrics":{"cpu_usage":9.6,"fan_cpu":1800}}}"""

        val snapshot = PerfState.updateRaw(raw)

        assertNotNull(snapshot)
        snapshot!!
        assertEquals(9.6, snapshot.cpuUsage!!, 0.0001)
        assertEquals(1800.0, snapshot.fanCpu!!, 0.0001)
        assertNull("没推 cpu_temp 就必须是 null，不许补 0", snapshot.cpuTemp)
        assertNull("没推 gpu_usage 就必须是 null", snapshot.gpuUsage)
        assertNull("没推 gpu_temp 就必须是 null", snapshot.gpuTemp)
    }

    /**
     * 用例 ①-c：非法 JSON。
     *
     * 网络回调上崩一下就是整条链路断掉，所以这里要求「返回 null + 不改旧值」，
     * 而不是抛异常。
     */
    @Test
    fun invalidJsonKeepsPreviousValue() {
        // 先放一份有效读数
        val good = PerfState.updateRaw("""{"type":"perf","data":{"metrics":{"cpu_usage":50}}}""")
        assertNotNull(good)

        // 各种非法输入：半截 JSON、根本不是 JSON、JSON 但不是对象、空串
        assertNull("半截 JSON", PerfState.updateRaw("""{"type":"perf","data":{"metrics":{"""))
        assertNull("纯文本", PerfState.updateRaw("这不是 JSON"))
        assertNull("JSON 数组不是合法帧", PerfState.updateRaw("""[1,2,3]"""))
        assertNull("空串", PerfState.updateRaw(""))
        assertNull("JSON null", PerfState.updateRaw("null"))

        assertEquals(
            "解析失败绝不许清掉或覆盖上一次的有效读数",
            50.0,
            PerfState.snapshot.value!!.cpuUsage!!,
            0.0001
        )
    }

    /**
     * 用例 ①-d：字段类型不对 / 是 NaN 字符串。
     *
     * 这些都属于「这一项读不出来」，处理成 null（跳过该项），而不是让它变成 `CPU NaN%`。
     */
    @Test
    fun badFieldTypesAreSkipped() {
        val raw = """
            {"type":"perf","data":{"metrics":{
              "cpu_usage":"37.5",
              "cpu_temp":"NaN",
              "gpu_usage":true,
              "gpu_temp":null,
              "fan_cpu":" 1200 "
            }}}
        """.trimIndent()

        val snapshot = PerfState.updateRaw(raw)

        assertNotNull("至少还有两项是好的，必须给出快照", snapshot)
        snapshot!!
        assertEquals("数字字符串要能读（Afterburner 的 XML 全是文本）", 37.5, snapshot.cpuUsage!!, 0.0001)
        assertNull("NaN 字符串当「没有这一项」", snapshot.cpuTemp)
        assertNull("布尔值不是数字", snapshot.gpuUsage)
        assertNull("null 不是数字", snapshot.gpuTemp)
        assertEquals("带空格的数字字符串要 trim 后读", 1200.0, snapshot.fanCpu!!, 0.0001)
    }

    /**
     * 用例 ①-e：一个认识的字段都没有 → 不覆盖旧值。
     *
     * 电脑端的 `metrics` 里还有很多本任务不显示的字段（`mem_used` / `fps` 之类），
     * 如果某一帧只有这些，界面该保持上一帧，而不是变成 `—`。
     */
    @Test
    fun frameWithNoKnownFieldDoesNotOverwrite() {
        PerfState.updateRaw("""{"type":"perf","data":{"metrics":{"cpu_usage":42}}}""")

        val ignored = PerfState.updateRaw(
            """{"type":"perf","data":{"metrics":{"mem_used":4096,"fps":144}}}"""
        )

        assertNull("没有认识的字段就返回 null", ignored)
        assertEquals("旧读数必须原样保留", 42.0, PerfState.snapshot.value!!.cpuUsage!!, 0.0001)
    }

    /** 用例 ①-f：两种「少一层包装」的形状也要认（任务卡写的帧形与仓库实现不一致时的兜底）。 */
    @Test
    fun acceptsBothFrameShapes() {
        // 任务卡写的：{"type":"perf","metrics":{...}}
        val cardShape = PerfState.updateRaw("""{"type":"perf","metrics":{"cpu_usage":11}}""")
        assertEquals(11.0, cardShape!!.cpuUsage!!, 0.0001)

        // 直接是 metrics 对象
        val bareMetrics = PerfState.updateRaw("""{"cpu_usage":22}""")
        assertEquals(22.0, bareMetrics!!.cpuUsage!!, 0.0001)
    }

    /** 用例 ②：断连清空 —— [PerfState.clear] 之后必须是 null，**不许留旧值**。 */
    @Test
    fun clearDropsEveryValue() {
        PerfState.updateRaw(
            """{"type":"perf","data":{"metrics":{"cpu_usage":77,"cpu_temp":80,"fan_cpu":2000}}}"""
        )
        assertNotNull("前置：必须有数据", PerfState.snapshot.value)

        PerfState.clear()

        assertNull("断连后读数必须是 null（界面显示 —），不许留着上一帧", PerfState.snapshot.value)
    }

    /** 用例 ②-b：连续 clear 不发散、不抛异常（重连风暴里会被反复调用）。 */
    @Test
    fun clearIsIdempotent() {
        PerfState.clear()
        PerfState.clear()
        assertNull(PerfState.snapshot.value)
    }

    /**
     * 用例 ②-d：**断连清空**的第二个入口 —— 电脑四态一变（离线 / 错误 / 连接中）就清。
     *
     * 这条对应硬性要求 5 的落点：`PcStateProvider` 每次重算四态都会调一次
     * [PerfState.onPcStateChanged]，只要不是「在线」就不许留读数。
     */
    @Test
    fun nonOnlineStateClearsSnapshot() {
        PerfState.updateRaw("""{"data":{"metrics":{"cpu_usage":88,"cpu_temp":70}}}""")
        assertNotNull(PerfState.snapshot.value)

        PerfState.onPcStateChanged(PcState.Offline)
        assertNull("离线必须清空（显示 —）", PerfState.snapshot.value)

        // 错误态同样清（token 错 / 地址没填时根本没有可信连接）
        PerfState.updateRaw("""{"data":{"metrics":{"cpu_usage":50}}}""")
        PerfState.onPcStateChanged(PcState.Error(LinkError.TokenInvalid))
        assertNull("错误态必须清空", PerfState.snapshot.value)

        // 重连中也要清：上一轮的读数已经过期
        PerfState.updateRaw("""{"data":{"metrics":{"cpu_usage":51}}}""")
        PerfState.onPcStateChanged(PcState.Connecting)
        assertNull("连接中不许留着上一轮的值", PerfState.snapshot.value)
    }

    /** 用例 ②-e：**在线态不清空** —— 否则每帧都会被自己的状态覆盖成 `—`。 */
    @Test
    fun onlineStateKeepsSnapshot() {
        PerfState.updateRaw("""{"data":{"metrics":{"cpu_usage":88}}}""")
        PerfState.onPcStateChanged(PcState.Online)
        assertEquals(
            "在线态必须保留读数（新帧由 update 负责更新）",
            88.0,
            PerfState.snapshot.value!!.cpuUsage!!,
            0.0001
        )
    }

    /** 用例 ②-c：clear 之后再来一帧，照样能恢复（断连只是清空，不是把管道关了）。 */
    @Test
    fun updateAfterClearWorks() {
        PerfState.updateRaw("""{"data":{"metrics":{"cpu_usage":30}}}""")
        PerfState.clear()
        PerfState.updateRaw("""{"data":{"metrics":{"cpu_usage":60}}}""")
        assertEquals(60.0, PerfState.snapshot.value!!.cpuUsage!!, 0.0001)
    }

    /**
     * 用例 ①-g：`update(JsonObject)` 入口与 `updateRaw` 等价。
     *
     * 生产路径上 `WsClient` 传的是已经解析好的 JsonObject（它要先用 type 分派），
     * 所以这条入口必须自己也能正确挖出 metrics。
     */
    @Test
    fun updateWithJsonObjectMatchesRaw() {
        val frame = Json.parseToJsonElement(
            """{"type":"perf","data":{"metrics":{"cpu_usage":12.5,"gpu_temp":48}}}"""
        ) as JsonObject

        val snapshot = PerfState.update(frame, atMs = 7L)

        assertEquals(12.5, snapshot!!.cpuUsage!!, 0.0001)
        assertEquals(48.0, snapshot.gpuTemp!!, 0.0001)
        assertEquals(7L, snapshot.atMs)
    }
}
