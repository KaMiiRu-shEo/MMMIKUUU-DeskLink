package com.mmmikuuu.desklink.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * RingLog 的契约测试（任务 12）。
 *
 * 五条必须锁死的规则：
 * 1. 容量固定，写满后丢最旧的一条；
 * 2. 容量按「日志缓冲条数」配置，Debug 的详细日志至少扩到 1000；
 * 3. 快照按时间升序（先写的在前）；
 * 4. 清空后状态流立刻变空；
 * 5. 带级别的写入不会互相覆盖。
 *
 * RingLog 是进程内单例，每个用例前后都要 resetForTest，否则用例之间互相污染。
 */
class RingLogTest {

    @Before
    fun setUp() {
        RingLog.resetForTest()
    }

    @After
    fun tearDown() {
        RingLog.resetForTest()
    }

    /** 写满容量后只保留最新的 capacity 条，且顺序不乱。 */
    @Test
    fun dropsOldestWhenFull() {
        RingLog.applyCapacity(RingLog.MIN_CAPACITY) // 50
        repeat(60) { index ->
            RingLog.info("测试", "第 " + index + " 条", now = index.toLong())
        }

        val snapshot = RingLog.snapshot()
        assertEquals(RingLog.MIN_CAPACITY, snapshot.size)
        // 最旧的 10 条（0..9）被丢掉，队首是第 10 条
        assertEquals("第 10 条", snapshot.first().message)
        assertEquals("第 59 条", snapshot.last().message)
    }

    /** 默认容量 300；Debug 详细日志打开后至少 1000。 */
    @Test
    fun capacityFollowsSettings() {
        RingLog.configure(logBufferSize = 300, verboseLog = false)
        assertEquals(300, RingLog.currentCapacity)

        RingLog.configure(logBufferSize = 1200, verboseLog = false)
        assertEquals(1200, RingLog.currentCapacity)

        // 详细日志：至少 1000，比设置里的 300 大
        RingLog.configure(logBufferSize = 300, verboseLog = true)
        assertEquals(RingLog.DEBUG_CAPACITY, RingLog.currentCapacity)

        // 超出上下限会被夹住，不会出现容量 0 这种「永远没日志」的状态
        RingLog.configure(logBufferSize = 1, verboseLog = false)
        assertEquals(RingLog.MIN_CAPACITY, RingLog.currentCapacity)
        RingLog.configure(logBufferSize = 99_999, verboseLog = false)
        assertEquals(RingLog.MAX_CAPACITY, RingLog.currentCapacity)
    }

    /** 容量调小时裁掉最旧的，但不清空；调大不会凭空产生日志。 */
    @Test
    fun shrinkingCapacityTrimsButKeepsNewest() {
        RingLog.applyCapacity(200)
        repeat(150) { index -> RingLog.info("测试", "第 " + index + " 条", now = index.toLong()) }
        assertEquals(150, RingLog.snapshot().size)

        RingLog.applyCapacity(RingLog.MIN_CAPACITY)
        val after = RingLog.snapshot()
        assertEquals(RingLog.MIN_CAPACITY, after.size)
        assertEquals("第 100 条", after.first().message)
        assertEquals("第 149 条", after.last().message)
    }

    /** 三种级别都写得进去，且各自保留自己的级别与模块名。 */
    @Test
    fun keepsLevelAndModule() {
        RingLog.info("SettingsStore", "保存成功", now = 1L)
        RingLog.warn("应用选择器", "没有可选项", now = 2L)
        RingLog.error("PackageRepo", "冻结失败", now = 3L)

        val snapshot = RingLog.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals(LogLevel.INFO, snapshot[0].level)
        assertEquals("SettingsStore", snapshot[0].module)
        assertEquals(LogLevel.WARN, snapshot[1].level)
        assertEquals(LogLevel.ERROR, snapshot[2].level)
        assertEquals("PackageRepo", snapshot[2].module)
        // 时间升序
        assertTrue(snapshot[0].ts < snapshot[1].ts)
        assertTrue(snapshot[1].ts < snapshot[2].ts)
    }

    /** 清空后快照为空，状态流也同步为空。 */
    @Test
    fun clearEmptiesBuffer() {
        repeat(5) { index -> RingLog.info("测试", "第 " + index + " 条") }
        assertEquals(5, RingLog.entries.value.size)

        RingLog.clear()
        assertEquals(0, RingLog.snapshot().size)
        assertEquals(0, RingLog.entries.value.size)
    }
}
