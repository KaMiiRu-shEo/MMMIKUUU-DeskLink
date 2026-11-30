package com.mmmikuuu.desklink.net

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 一帧性能读数（任务 90JM）。
 *
 * 字段口径**照抄电脑端** `pc_agent/debug.py` 的 `random_metrics()` 与
 * `pc_agent/collectors/afterburner.py` 的字段映射，一个名字都不许改：
 *
 * | 本类字段 | 电脑端 JSON 键 | 单位 | 来源 |
 * |---|---|---|---|
 * | [cpuUsage] | `cpu_usage` | % | Afterburner `CPU usage` |
 * | [cpuTemp] | `cpu_temp` | °C | `CPU temperature` |
 * | [gpuUsage] | `gpu_usage` | % | `GPU usage` |
 * | [gpuTemp] | `gpu_temp` | °C | `GPU temperature` |
 * | [fanCpu] | `fan_cpu` | rpm | `Fan speed` / `Fan tachometer` |
 *
 * 为什么五个字段都可空：电脑端推来的 `metrics` 是**按采集器是否可用**拼出来的，
 * Afterburner 没勾「Fan speed」时就没有 `fan_cpu`。缺字段不是错误，
 * 界面按「有哪项显示哪项」拼接（见 `PerfLineLogic`），**绝不补 0 假装有数据**。
 *
 * @param atMs 这一帧的接收时间（毫秒时间戳），只用于排查「数值是不是卡住了」
 */
data class PerfSnapshot(
    val cpuUsage: Double? = null,
    val cpuTemp: Double? = null,
    val gpuUsage: Double? = null,
    val gpuTemp: Double? = null,
    val fanCpu: Double? = null,
    val atMs: Long = 0L
) {

    /** 有没有任何一项可用；全空等于「这帧没有读数」，界面显示占位符 `—`。 */
    val hasAny: Boolean
        get() = cpuUsage != null || cpuTemp != null ||
            gpuUsage != null || gpuTemp != null || fanCpu != null
}

/**
 * 性能读数的**唯一内存来源**（任务 90JM）。
 *
 * 三条硬约束（改动前先看）：
 * 1. **只在内存里**：不写 DataStore、不进 `AppSettings`、不升 `schemaVersion`。
 *    理由：性能是「此刻的电脑状态」，落盘之后重启还是旧值，等于假装电脑还活着；
 * 2. **断连即清空**：WS 会话一结束（8 秒无帧 / 对端关闭 / 连接失败）就 [clear]，
 *    不留旧值（`WsClient` 的会话收尾里调用，见那里的注释）；
 * 3. **解析失败只记日志**：非法 JSON、字段类型不对、全空帧都返回 null，绝不抛异常 ——
 *    这是网络回调路径，崩一下就是整个链路断掉。
 *
 * 线程模型：写入发生在 [WsClient] 的协程里（IO 作用域），读取发生在 Compose 主线程；
 * `MutableStateFlow` 本身线程安全，所以两边都不需要额外加锁。
 */
object PerfState {

    private const val TAG = "PerfState"

    /** 宽松解析：允许数字是字符串（`"37.5"`）、多余字段一律忽略。 */
    private val json = Json { ignoreUnknownKeys = true }

    private val _snapshot = MutableStateFlow<PerfSnapshot?>(null)

    /** 界面订阅的当前读数；null = 没有数据（显示 `—`）。 */
    val snapshot: StateFlow<PerfSnapshot?> = _snapshot.asStateFlow()

    /**
     * 用一帧 JSON 更新读数。
     *
     * 三种入参都认（电脑端实际发的是第一种）：
     * 1. **完整帧**：`{"type":"perf","ts":…,"data":{"metrics":{…}}}` —— `WsClient` 传的就是这个；
     * 2. 只有 data 段：`{"metrics":{…}}`；
     * 3. 直接是 metrics 对象：`{"cpu_usage":37.5,…}`。
     *
     * 为什么宽容到这种程度：任务卡上写的帧形状是 `{"type":"perf","metrics":{…}}`，
     * 而电脑端 `ws_server.frame()` 实际把数据包在 `data` 里 —— 两种写法都在仓库里出现过，
     * 与其赌一种，不如都接住；多认一种形状的代价只有几行，猜错的代价是「一直显示 —」。
     *
     * @param frame 上述任意一种形状的 JSON 对象
     * @param atMs 接收时间（单测里可以指定，生产环境不用管）
     * @return 解析出来的快照；**没有任何可用字段**或解析失败时返回 null（不改旧值）
     */
    fun update(frame: JsonObject, atMs: Long = System.currentTimeMillis()): PerfSnapshot? {
        val metrics = metricsOf(frame) ?: run {
            Log.d(TAG, "perf 帧里没有 metrics，忽略")
            return null
        }
        return apply(metrics, atMs)
    }

    /**
     * 用一帧**原始文本**更新读数（给「帧本身不是合法 JSON」这种边界用）。
     *
     * @return 解析出来的快照；非法 JSON 返回 null，**不抛异常**。
     */
    fun updateRaw(raw: String, atMs: Long = System.currentTimeMillis()): PerfSnapshot? {
        val frame = try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (e: Exception) {
            Log.d(TAG, "perf 帧不是合法 JSON，忽略：${raw.take(PREVIEW_CHARS)}")
            return null
        } ?: run {
            Log.d(TAG, "perf 帧不是 JSON 对象，忽略：${raw.take(PREVIEW_CHARS)}")
            return null
        }
        return update(frame, atMs)
    }

    /**
     * 电脑四态变化时的清空钩子（**硬性要求 5 的落点**）。
     *
     * 规则只有一条：**只要不是「在线」，就不许留着性能读数**。
     * - `Offline`：电脑关机 / 8 秒无帧 / 对端关闭 → 读数立刻作废（显示 `—`）；
     * - `Error`：token 错 / 地址没填 → 根本没有可信连接，读数同样作废；
     * - `Connecting`：重连过程中上一轮的读数已经过期，先清掉，等新帧来了再显示；
     * - `Online`：什么都不做（新帧会自己更新）。
     *
     * 为什么还要这一层、`WsClient` 会话收尾里不是已经清过了：
     * 两者覆盖的**入口不同**。`WsClient` 只在自己的会话结束时清，
     * 而 `power.off` 这种「连接还在、电脑已经关机」的情况是由四态判出来的；
     * 另外 Debug 的 `mockPcState` 覆盖、配置不全等路径根本不经过 WS 会话。
     * 两层一起才叫「不许假装还活着」。
     *
     * @param state 刚刚重算出来的电脑四态
     */
    fun onPcStateChanged(state: PcState) {
        if (state == PcState.Online) return
        if (_snapshot.value != null) {
            Log.i(TAG, "电脑状态变为 $state，性能读数作废（界面显示 —）")
        }
        _snapshot.value = null
    }

    /**
     * 清空读数（断连、服务停止时调用）。
     *
     * **必须真的清掉**：`StateFlow` 值不变就不会再发射，留着旧值等于让时钟页
     * 永远显示电脑关掉前的最后一个数字 —— 那是「假装还活着」，本任务明令禁止。
     */
    fun clear() {
        if (_snapshot.value != null) {
            Log.i(TAG, "性能读数已清空（断连 / 无数据）")
        }
        _snapshot.value = null
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    /**
     * 从任意形状的入参里挖出 metrics 对象。
     *
     * 顺序：`data.metrics` → 顶层 `metrics` → **整个对象自身**（调用方直接传 metrics 时）。
     */
    private fun metricsOf(frame: JsonObject): JsonObject? {
        val data = frame["data"] as? JsonObject
        val nested = data?.get("metrics") as? JsonObject
        if (nested != null) return nested
        val direct = frame["metrics"] as? JsonObject
        if (direct != null) return direct
        // 没有 data / metrics 两层包装：把入参当成 metrics 本身
        return frame
    }

    /** 把 metrics 对象翻成快照并写进 StateFlow；一项都取不到就不覆盖旧值。 */
    private fun apply(metrics: JsonObject, atMs: Long): PerfSnapshot? {
        val snapshot = PerfSnapshot(
            cpuUsage = numberOrNull(metrics, KEY_CPU_USAGE),
            cpuTemp = numberOrNull(metrics, KEY_CPU_TEMP),
            gpuUsage = numberOrNull(metrics, KEY_GPU_USAGE),
            gpuTemp = numberOrNull(metrics, KEY_GPU_TEMP),
            fanCpu = numberOrNull(metrics, KEY_FAN_CPU),
            atMs = atMs
        )
        if (!snapshot.hasAny) {
            Log.d(TAG, "perf 帧里没有任何本任务认识的字段，忽略：${metrics.keys.joinToString()}")
            return null
        }
        _snapshot.value = snapshot
        Log.d(TAG, "性能读数已更新：CPU ${snapshot.cpuUsage}% / GPU ${snapshot.gpuUsage}%")
        return snapshot
    }

    /**
     * 取一个数字字段。
     *
     * - 数字与数字字符串都认（Afterburner 的 XML 里全是字符串，电脑端可能原样透传）；
     * - `null` / 布尔 / 乱七八糟的文本一律当「没有这一项」；
     * - **NaN / 无穷也当没有**：JSON 里写不出它们，但字符串 `"NaN"` 能被 toDouble 读出来，
     *   一旦流进界面就会变成 `CPU NaN%`，这种「假数据」比缺字段更糟。
     */
    private fun numberOrNull(metrics: JsonObject, key: String): Double? {
        val raw = (metrics[key] as? JsonPrimitive)?.contentOrNull ?: return null
        val value = raw.trim().toDoubleOrNull() ?: return null
        return if (value.isFinite()) value else null
    }

    /** 日志里截断原始帧，避免把 logcat 打满。 */
    private const val PREVIEW_CHARS = 80

    /** 电脑端字段名（`pc_agent/debug.py` 的 `random_metrics()`，逐字一致）。 */
    private const val KEY_CPU_USAGE = "cpu_usage"
    private const val KEY_CPU_TEMP = "cpu_temp"
    private const val KEY_GPU_USAGE = "gpu_usage"
    private const val KEY_GPU_TEMP = "gpu_temp"
    private const val KEY_FAN_CPU = "fan_cpu"
}
