package com.mmmikuuu.desklink.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「上次在线时间」的写入判据单测（任务 90A）。
 *
 * 背景：v0.10 的写入点带「同一分钟只写一次」的防抖，一分钟内断开重连会被静默跳过，
 * 用户看到的现象是「上次在线永远停在第一次连上的时刻」。任务 90A 把判据改成**只看状态**：
 * 「上一次不是在线、这一次是在线」才写一次，与时间差无关。
 *
 * 这组用例把四种情况与「一次会话只写一次」的序列都锁住；
 * 真正写盘那一侧（recordLastOnlineAt 每次调用都落盘）由 SettingsStoreTest 覆盖。
 */
class LastOnlineTransitionTest {

    /** 离线 → 在线：这是一次真实的重新连上，必须写。 */
    @Test
    fun offlineToOnlineWrites() {
        assertTrue(isOnlineTransition(PcState.Offline, PcState.Online))
    }

    /** 连接中 → 在线：冷启动连上也算一次跃迁。 */
    @Test
    fun connectingToOnlineWrites() {
        assertTrue(isOnlineTransition(PcState.Connecting, PcState.Online))
    }

    /** 错误 → 在线：改对 token 之后连上，仍然是跃迁。 */
    @Test
    fun errorToOnlineWrites() {
        assertTrue(isOnlineTransition(PcState.Error(LinkError.TokenInvalid), PcState.Online))
    }

    /** 在线 → 在线：同一次在线里的重算 / 重复帧，一次都不许再写。 */
    @Test
    fun onlineToOnlineDoesNotWrite() {
        assertFalse("同一次在线里的重复事件不能重复写", isOnlineTransition(PcState.Online, PcState.Online))
    }

    /** 在线 → 离线：掉线本身不写（要等下一次连上才写）。 */
    @Test
    fun onlineToOfflineDoesNotWrite() {
        assertFalse(isOnlineTransition(PcState.Online, PcState.Offline))
    }

    /** 离线 → 错误 / 离线 → 离线 / 连接中 → 离线：都不是跃迁。 */
    @Test
    fun nonOnlineTransitionsDoNotWrite() {
        assertFalse(isOnlineTransition(PcState.Offline, PcState.Error(LinkError.HostUnreachable)))
        assertFalse(isOnlineTransition(PcState.Offline, PcState.Offline))
        assertFalse(isOnlineTransition(PcState.Connecting, PcState.Offline))
    }

    /**
     * 一整段真实的「断开 → 连上 × 3」：只写 3 次，中间那些重复的在线事件一次都不写。
     *
     * 这正是验收目标 ①「断开再连上 3 次，每次 lastOnlineAt 都变」在纯逻辑侧的复现。
     */
    @Test
    fun threeReconnectsWriteExactlyThreeTimes() {
        val timeline = listOf(
            PcState.Connecting, // 冷启动
            PcState.Online, // 第 1 次连上 → 写
            PcState.Online, // 同一会话里的重复事件 → 不写
            PcState.Offline, // 断开
            PcState.Online, // 第 2 次连上 → 写
            PcState.Error(LinkError.HostUnreachable), // 又断
            PcState.Online, // 第 3 次连上 → 写
            PcState.Online // 重复事件 → 不写
        )

        var previous = timeline.first()
        var writes = 0
        for (current in timeline.drop(1)) {
            if (isOnlineTransition(previous, current)) writes += 1
            previous = current
        }

        assertEquals("断开重连 3 次必须正好写 3 次", 3, writes)
    }
}