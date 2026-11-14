package com.mmmikuuu.desklink.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 一条日志的级别。
 *
 * 只保留三档，是因为日志页的筛选就是「全部 / 信息 / 警告 / 错误」三种（任务书 §17.3、任务 12）。
 * 不设 DEBUG 档：Debug 模式下的详细日志仍然写 [LogLevel.INFO]，通过**扩容**（300 → 1000）体现，
 * 这样筛选按钮不用多一个，界面上也不会出现「一条都筛不到」的空档。
 */
enum class LogLevel(val label: String) {
    /** 正常事件：保存成功、冻结成功、页面动作等。 */
    INFO("信息"),

    /** 可以继续运行、但需要留意的事件：校验未通过、跳过某项操作等。 */
    WARN("警告"),

    /** 失败事件：写入失败、冻结失败、导出失败等。 */
    ERROR("错误")
}

/**
 * 环形日志里的一条记录。
 *
 * @param ts 时间戳（毫秒，[System.currentTimeMillis]）
 * @param level 级别，决定日志页的颜色与筛选
 * @param module 产生这条日志的模块名（例如 SettingsStore / PackageRepo / 应用选择器）
 * @param message 正文，已经是中文，可以直接给人看
 */
data class LogEntry(
    val ts: Long,
    val level: LogLevel,
    val module: String,
    val message: String
)

/**
 * 内存环形日志（任务书 §16.7：固定容量、仅内存、不写文件）。
 *
 * 三条硬性约束，改代码前先看：
 * 1. **只在内存里**：本类没有任何文件读写，也不碰 DataStore。
 *    日志页因此只能读它，导出（ACTION_CREATE_DOCUMENT）是唯一的落地途径；
 * 2. **容量固定**：默认 300 条（§12「日志缓冲条数」），Debug 的「详细日志」打开后扩到至少 1000 条
 *    （§17.3）；写满后丢最旧的一条，内存占用不会无限增长；
 * 3. **线程安全**：日志会从 IO 线程（root 命令、DataStore）与主线程（界面动作）同时写入，
 *    所有读写都在同一把锁里完成，不会丢条目、不会并发修改 ArrayDeque。
 *
 * 界面通过 [entries] 这个 StateFlow 订阅；它是「当前全部条目」的快照，天然按时间升序
 * （先写入的在前，因为新条目永远 addLast 到队尾）。
 */
object RingLog {

    /** §12 的默认容量：日志缓冲条数默认 300。 */
    const val DEFAULT_CAPACITY: Int = 300

    /**
     * 允许的最小容量。
     *
     * 设下限是为了防止把「日志缓冲条数」填成 0 或 1：那样日志页永远是空的，
     * 排查问题时等于没有日志。50 条足够看清一次操作的前后因果。
     */
    const val MIN_CAPACITY: Int = 50

    /**
     * 允许的最大容量。
     *
     * 上限 2000 与 DebugBus 的默认容量一致（§16.10）；再大就谈不上「环形小缓冲」了，
     * 一台常用手机连续跑一天也到不了这个量级。
     */
    const val MAX_CAPACITY: Int = 2000

    /** §17.3「详细日志」打开后，RingLog 至少扩到这个容量。 */
    const val DEBUG_CAPACITY: Int = 1000

    /** 保护 buffer 的锁；所有读写都必须进来。 */
    private val lock = Any()

    /** 真正的环形缓冲：队首最旧、队尾最新。 */
    private val buffer = ArrayDeque<LogEntry>()

    /** 当前容量；@Volatile 让并发读到的容量立刻生效。 */
    @Volatile
    private var capacity: Int = DEFAULT_CAPACITY

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())

    /** 界面唯一的数据来源：当前全部日志（按时间升序的快照）。 */
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    /** 当前生效的容量，日志页顶部会显示「最多 N 条」。 */
    val currentCapacity: Int
        get() = capacity

    /**
     * 按配置调整容量（设置页「日志缓冲条数」与 Debug「详细日志」的唯一入口）。
     *
     * @param logBufferSize 设置里的日志缓冲条数（会被夹到 [MIN_CAPACITY]..[MAX_CAPACITY]）
     * @param verboseLog Debug 的「详细日志」是否打开；打开后至少 1000 条
     */
    fun configure(logBufferSize: Int, verboseLog: Boolean) {
        val wanted = if (verboseLog) maxOf(logBufferSize, DEBUG_CAPACITY) else logBufferSize
        applyCapacity(wanted)
    }

    /**
     * 直接设置容量：调小会把最旧的条目丢掉，调大不会凭空产生旧日志。
     *
     * 注意：这里**不清空**已有日志。用户把容量从 300 调到 100 再调回 300 时，
     * 中间被裁掉的那部分确实找不回来了，但没被裁掉的仍然留着。
     */
    fun applyCapacity(newCapacity: Int) {
        val safe = newCapacity.coerceIn(MIN_CAPACITY, MAX_CAPACITY)
        synchronized(lock) {
            capacity = safe
            var changed = false
            while (buffer.size > safe) {
                buffer.removeFirst()
                changed = true
            }
            // 只有真的裁掉了条目才刷新界面，避免无意义的重组
            if (changed) {
                _entries.value = buffer.toList()
            }
        }
    }

    /** 记一条「信息」；参数默认值让调用点可以只传模块与正文。 */
    fun info(module: String, message: String, now: Long = System.currentTimeMillis()) {
        add(LogLevel.INFO, module, message, now)
    }

    /** 记一条「警告」。 */
    fun warn(module: String, message: String, now: Long = System.currentTimeMillis()) {
        add(LogLevel.WARN, module, message, now)
    }

    /** 记一条「错误」。 */
    fun error(module: String, message: String, now: Long = System.currentTimeMillis()) {
        add(LogLevel.ERROR, module, message, now)
    }

    /**
     * 写入一条日志。
     *
     * 写满后先丢最旧的一条再写新的：容量永远不超过 [capacity]，内存占用是常数级。
     */
    fun add(level: LogLevel, module: String, message: String, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            if (buffer.size >= capacity) {
                buffer.removeFirst()
            }
            buffer.addLast(LogEntry(ts = now, level = level, module = module, message = message))
            _eventsPublishLocked()
        }
    }

    /** 取一份当前快照（按时间升序）。导出、复制都用它，避免界面上拿到半截数据。 */
    fun snapshot(): List<LogEntry> = synchronized(lock) { buffer.toList() }

    /** 清空（日志页的「清空」按钮）。清空后状态流立刻变成空列表。 */
    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    /**
     * 把当前缓冲发布给界面。
     *
     * 拆成独立函数只是为了让所有写入点都走同一行，避免某处忘了同步 StateFlow。
     * 调用方必须已经持有 [lock]。
     */
    private fun _eventsPublishLocked() {
        _entries.value = buffer.toList()
    }

    /**
     * 单元测试专用：把单例恢复到出厂状态（容量 300、没有条目）。
     *
     * 生产代码不许调用；因为 RingLog 是单例，测试之间不重置就会互相影响。
     */
    internal fun resetForTest() {
        synchronized(lock) {
            buffer.clear()
            capacity = DEFAULT_CAPACITY
            _entries.value = emptyList()
        }
    }
}
