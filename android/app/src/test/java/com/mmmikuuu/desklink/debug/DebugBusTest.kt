package com.mmmikuuu.desklink.debug

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * DebugBus 的三条核心契约测试：
 * 1. 关闭时 emit 不构造事件、events 恒为空；
 * 2. 开启时容量上限生效，超出后丢弃最旧事件；
 * 3. 多线程并发 emit 不丢条目。
 */
class DebugBusTest {

    @Before
    fun setUp() {
        // 每个用例都从“关闭”状态开始，避免单例互相污染
        DebugBus.stop()
    }

    @After
    fun tearDown() {
        DebugBus.stop()
    }

    @Test
    fun disabledEmitDoesNotConstructEvent() {
        val constructedCount = AtomicInteger(0)

        repeat(100) {
            DebugBus.emit {
                // 只要 Debug 关闭，下面两行都不应该被执行
                constructedCount.incrementAndGet()
                DebugEvent.Error("test", "这条事件不应该被构造")
            }
        }

        assertEquals(0, constructedCount.get())
        assertTrue(DebugBus.events.value.isEmpty())
        assertNull(DebugBus.sink)
    }

    @Test
    fun enabledCapacityDropsOldestEvent() {
        DebugBus.start(capacity = 3)

        repeat(5) { index ->
            DebugBus.emit {
                DebugEvent.Error("test", "第${index}条")
            }
        }

        val events = DebugBus.events.value
        assertEquals(3, events.size)
        // 容量为 3 时，最后三条应保留，最早的两条被丢弃
        assertEquals(
            listOf("第2条", "第3条", "第4条"),
            events.map { (it as DebugEvent.Error).msg }
        )
    }

    @Test
    fun concurrentEmitDoesNotLoseEvents() {
        val threadCount = 8
        val eventsPerThread = 250
        val total = threadCount * eventsPerThread
        DebugBus.start(capacity = total)

        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)
        val executor = Executors.newFixedThreadPool(threadCount)

        try {
            repeat(threadCount) { threadIndex ->
                executor.execute {
                    // 等所有线程就位后一起开始，制造并发入队
                    startLatch.await()
                    repeat(eventsPerThread) { eventIndex ->
                        DebugBus.emit {
                            DebugEvent.RootCmd(
                                cmd = "cmd-$threadIndex-$eventIndex",
                                exit = 0,
                                stdout = "ok",
                                stderr = ""
                            )
                        }
                    }
                    doneLatch.countDown()
                }
            }

            startLatch.countDown()
            assertTrue(
                "并发 emit 在 30 秒内没有全部完成",
                doneLatch.await(30, TimeUnit.SECONDS)
            )
        } finally {
            executor.shutdownNow()
        }

        val events = DebugBus.events.value
        assertEquals(total, events.size)

        // 每条命令名唯一，用集合大小反证没有丢条
        val uniqueCommands = events
            .filterIsInstance<DebugEvent.RootCmd>()
            .map { it.cmd }
            .toSet()
        assertEquals(total, uniqueCommands.size)
    }
}
