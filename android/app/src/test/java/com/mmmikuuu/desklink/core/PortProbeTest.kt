package com.mmmikuuu.desklink.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 就绪探针的时间契约测试（任务 06 硬性要求 3：60 秒必须是真的会停，不许无限轮询）。
 *
 * 这里用 `runTest` 的**虚拟时间**：60 秒的等待在测试里几十毫秒就跑完，
 * 而且时间点是精确的，不受机器快慢、网络抖动影响。
 *
 * 三条契约：
 * 1. 一直不通 → 恰好 60 秒后返回 `false`，探测次数封顶（不是「一直探下去」）；
 * 2. 一跳就通 → 第 1 次探测就返回 `true`，不空转；
 * 3. 中途取消 → 立刻返回 `false`，之后一次都不再探（`cancel()` 的「立刻」）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PortProbeTest {

    /** 用例 1：一直连不上时，60 秒整停住，之后一次都不再探测。 */
    @Test
    fun failingProbeStopsAtSixtySecondsAndNeverLoopsForever() = runTest {
        var connectCalls = 0
        // 假连接：永远失败，且立即返回（模拟「电脑还没开机、端口直接拒绝」的最快路径）
        val probe = PortProbe(connect = { _, _, _ ->
            connectCalls += 1
            false
        })

        val startedAt = testScheduler.currentTime
        val ready = probe.waitReady("192.168.1.2", 3389)
        val elapsed = testScheduler.currentTime - startedAt

        assertFalse("60 秒不通必须返回 false", ready)
        assertEquals("总时长必须恰好 60 秒（不能提前放弃，也不能超时）", 60_000L, elapsed)
        // 探测发生在 0s、2s、…、58s，共 30 次：60 秒 / 2 秒间隔
        assertEquals("探测次数必须有上限：60 秒 / 2 秒 = 30 次", 30, connectCalls)
        assertEquals("对外暴露的 attempts 要和实际连接次数一致", 30, probe.attempts)

        // 关键一步：函数返回之后再推进 2 分钟虚拟时间，一次都不许再探（省电红线）
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals("返回之后绝不允许继续轮询", 30, connectCalls)
    }

    /** 用例 2：端口已经开着时，第 1 次探测就成功，不空转。 */
    @Test
    fun successfulProbeReturnsTrueOnFirstAttempt() = runTest {
        var connectCalls = 0
        val attemptNumbers = mutableListOf<Int>()
        val probe = PortProbe(
            onAttempt = { attemptNumbers += it },
            connect = { _, _, _ ->
                connectCalls += 1
                true
            }
        )

        val ready = probe.waitReady("192.168.1.2", 8765)

        assertTrue("端口一通就必须返回 true", ready)
        assertEquals("第 1 次探测成功就不该再探第 2 次", 1, connectCalls)
        assertEquals("界面拿到的探测序号从 1 开始", listOf(1), attemptNumbers)
    }

    /** 用例 3：等待中途 cancel() → 立刻返回 false，并且不再探测。 */
    @Test
    fun cancelInterruptsWaitingImmediately() = runTest {
        var connectCalls = 0
        val probe = PortProbe(connect = { _, _, _ ->
            connectCalls += 1
            false
        })

        var result: Boolean? = null
        val job = launch { result = probe.waitReady("192.168.1.2", 3389) }

        // 推进到 t=4 秒：此时应该已经探过 t=0、2、4 三次
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals("t=4s 时应已探测 3 次", 3, connectCalls)

        val beforeCancel = testScheduler.currentTime
        probe.cancel()
        job.join()

        assertFalse("取消后必须返回 false", result!!)
        assertTrue("isCancelled 应为 true", probe.isCancelled)
        assertEquals("取消后一次都不许再探", 3, connectCalls)
        assertEquals(
            "取消必须立刻生效，不能等满 60 秒",
            beforeCancel,
            testScheduler.currentTime
        )
    }
}
