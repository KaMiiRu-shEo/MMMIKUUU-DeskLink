package com.mmmikuuu.desklink.debug

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全局调试事件总线。
 *
 * 关键契约：
 * 1. [sink] 为 null 表示 Debug 关闭，此时 [emit] 直接返回；
 * 2. [emit] 是 inline + lambda 参数，Debug 关闭时连 lambda 都不会执行，
 *    因此不会构造 [DebugEvent] 对象，也不会分配入队；
 * 3. Debug 开启后事件写入固定容量环形队列，超过容量丢弃最旧的一条；
 * 4. 所有入队与快照都在锁内完成，并发 emit 不会丢条目。
 */
object DebugBus {

    /**
     * 默认容量：任务书 §16.10 规定 Debug 队列默认 2000 条。
     */
    const val DEFAULT_CAPACITY: Int = 2000

    /**
     * 当前事件接收器。
     * 为 null 代表 Debug 关闭；@Volatile 保证多线程立即看到开关状态。
     */
    @Volatile
    var sink: ((DebugEvent) -> Unit)? = null
        private set

    /**
     * 当前是否处于开启状态。
     */
    val isEnabled: Boolean
        get() = sink != null

    private val lock = Any()
    private val buffer = ArrayDeque<DebugEvent>()
    private var capacity: Int = DEFAULT_CAPACITY

    /**
     * 是否允许入队。stop() 时在锁内置为 false，
     * 用来挡住已经拿到旧 sink 的并发 emit，保证关闭后 events 恒为空。
     */
    private var accepting: Boolean = false

    private val _events = MutableStateFlow<List<DebugEvent>>(emptyList())

    /**
     * 对外只读事件流，UI 可订阅；关闭时会被清空。
     */
    val events: StateFlow<List<DebugEvent>> = _events.asStateFlow()

    /**
     * 发送一条调试事件。
     *
     * 调用方必须写成 `DebugBus.emit { DebugEvent.Xxx(...) }`。
     * Debug 关闭时，[sink] 为 null，lambda 参数不会被求值，
     * 所以不会发生任何事件对象分配。
     */
    inline fun emit(eventFactory: () -> DebugEvent) {
        val currentSink = sink ?: return
        currentSink(eventFactory())
    }

    /**
     * 开启 Debug 并重置容量与已有事件。
     *
     * @param capacity 环形队列容量，必须大于 0。
     */
    fun start(capacity: Int = DEFAULT_CAPACITY) {
        require(capacity > 0) { "Debug 队列容量必须大于 0" }

        synchronized(lock) {
            this.capacity = capacity
            buffer.clear()
            _events.value = emptyList()
            accepting = true

            sink = { event ->
                synchronized(lock) {
                    // 已经关闭时，丢弃并发调用里晚到的事件
                    if (!accepting) {
                        return@synchronized
                    }
                    // 容量满时丢弃最旧的一条，保证内存占用固定
                    if (buffer.size >= capacity) {
                        buffer.removeFirst()
                    }
                    buffer.addLast(event)
                    _events.value = buffer.toList()
                }
            }
        }
    }

    /**
     * 关闭 Debug：先断开 sink，再清空队列。
     * 关闭后 [events] 恒为空，且不会再有新的分配或入队。
     */
    fun stop() {
        sink = null
        synchronized(lock) {
            accepting = false
            buffer.clear()
            _events.value = emptyList()
        }
    }

    /**
     * 只清空已经记录的事件，**不改变开关状态**。
     *
     * Debug 页的「清空事件」按钮用它：清空后总线仍然开启，后续事件继续进队。
     * Debug 关闭时队列本来就是空的，调用它是无害的空操作。
     */
    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _events.value = emptyList()
        }
    }
}
