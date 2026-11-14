package com.mmmikuuu.desklink.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 「版本号连点 7 次解锁开发者选项」的测试（任务 12 第 6 条）。
 *
 * 三条规则：
 * 1. 3 秒内累计，累计到 7 次返回 Reached；
 * 2. 两次点击间隔超过 3 秒就从头数（6 次 + 停顿 + 1 次不等于 7 次）；
 * 3. 解锁后再点 7 下不会重复触发（计数在 Reached 时清零）。
 */
class DevOptionsTest {

    @Before
    fun setUp() {
        DevOptions.resetForTest()
    }

    @After
    fun tearDown() {
        DevOptions.resetForTest()
    }

    @Test
    fun sevenTapsUnlock() {
        val counter = VersionTapCounter()
        // 前 6 次都只是累计
        for (index in 1..6) {
            val result = counter.onTap(now = index * 100L)
            assertTrue(result is TapResult.Counting)
            assertEquals(7 - index, (result as TapResult.Counting).remaining)
        }
        // 第 7 次凑够
        assertTrue(counter.onTap(now = 700L) is TapResult.Reached)
        // 计数已清零，再点一下从 1 开始数
        val afterUnlock = counter.onTap(now = 800L)
        assertTrue(afterUnlock is TapResult.Counting)
        assertEquals(1, (afterUnlock as TapResult.Counting).count)
    }

    @Test
    fun longPauseResetsCounter() {
        val counter = VersionTapCounter()
        counter.onTap(now = 0L)
        counter.onTap(now = 1_000L)
        counter.onTap(now = 2_000L)
        // 停了 3.5 秒：超过 3 秒窗口，重新从 1 开始
        val result = counter.onTap(now = 5_500L)
        assertTrue(result is TapResult.Counting)
        assertEquals(1, (result as TapResult.Counting).count)
        assertEquals(6, (result as TapResult.Counting).remaining)
    }

    /** 窗口边界：正好 3000ms 仍算同一次连点；3001ms 就重来。 */
    @Test
    fun windowBoundary() {
        val counter = VersionTapCounter()
        counter.onTap(now = 0L)
        counter.onTap(now = 3_000L)
        assertEquals(2, counter.currentCount)

        val counter2 = VersionTapCounter()
        counter2.onTap(now = 0L)
        counter2.onTap(now = 3_001L)
        assertEquals(1, counter2.currentCount)
    }

    @Test
    fun unlockFlagOnlyReportsFirstTime() {
        assertFalse(DevOptions.unlocked)
        assertTrue("第一次解锁要返回 true（界面据此只提示一次）", DevOptions.unlock())
        assertTrue(DevOptions.unlocked)
        assertFalse("已经解锁过时返回 false", DevOptions.unlock())
    }

    /** 任务要求 7 次、3 秒：常量本身也锁一下，防止有人顺手改掉。 */
    @Test
    fun constantsMatchTask() {
        assertEquals(7, DevOptions.UNLOCK_TAPS)
        assertEquals(3_000L, DevOptions.TAP_WINDOW_MS)
    }
}
