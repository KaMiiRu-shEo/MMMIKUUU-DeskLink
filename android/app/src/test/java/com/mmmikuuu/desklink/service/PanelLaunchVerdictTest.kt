package com.mmmikuuu.desklink.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「弹面板有没有被系统拦」三态判据的 JVM 单测（任务 90JQ 验收第 ③ 条）。
 *
 * 被测的是纯函数 [classifyLaunch] 与 [shouldPostFallbackNotification]：只有布尔入参，
 * **不碰 Android、不启 Activity、不发通知**，所以在 JVM 上能毫秒级跑完。
 *
 * 四组判据（与任务卡「补单测」四条一一对应）：
 * 1. 三态各自成立（[classifyLaunch_*]）；
 * 2. 屏幕熄着（实例活着、未到前台）判 ALIVE_NOT_VISIBLE 且**不发通知**；
 * 3. 真被拦（实例不存在 / 已 finish / 已销毁 / 系统拒绝）判 BLOCKED 且**要发通知**；
 * 4. 阳性用例：正常可见判 SHOWN 且**不发通知**。
 */
class PanelLaunchVerdictTest {

    // ------------------------------------------------------------------
    // ① 三态各自的判定
    // ------------------------------------------------------------------

    /** 到前台 + 实例活着 = SHOWN（屏幕亮着、面板就在眼前）。 */
    @Test
    fun classifyLaunch_foregroundAndAlive_isShown() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = true,
            instanceExists = true,
            instanceFinishing = false,
            instanceDestroyed = false
        )
        assertEquals(LaunchVerdict.SHOWN, verdict)
    }

    /** 没到前台、但实例活着且没在收尾 = ALIVE_NOT_VISIBLE（这就是熄屏那一态）。 */
    @Test
    fun classifyLaunch_aliveButNotForeground_isAliveNotVisible() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = false,
            instanceExists = true,
            instanceFinishing = false,
            instanceDestroyed = false
        )
        assertEquals(LaunchVerdict.ALIVE_NOT_VISIBLE, verdict)
    }

    /** 实例根本不存在（系统真的没拉起 / 已经彻底销毁）= BLOCKED。 */
    @Test
    fun classifyLaunch_noInstance_isBlocked() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = false,
            instanceExists = false,
            instanceFinishing = false,
            instanceDestroyed = false
        )
        assertEquals(LaunchVerdict.BLOCKED, verdict)
    }

    // ------------------------------------------------------------------
    // ② 屏幕熄灭场景：实例活着、未前台 → ALIVE_NOT_VISIBLE，且不发通知
    // ------------------------------------------------------------------

    /**
     * 屏幕熄着的**真实取值组合**（真机量测见 `docs/验收报告/90JQ-报告.md` §二）：
     * `isForeground=false`、`实例在=true`、`正在收尾=false`、`已销毁=false`。
     *
     * 旧判据在这一态会判「被系统拦」并发通知 —— 这就是本任务要修的误报。
     */
    @Test
    fun t90jq_screenOff_panelAlive_isAliveNotVisible_andNoNotification() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = false,
            instanceExists = true,
            instanceFinishing = false,
            instanceDestroyed = false
        )
        assertEquals(
            "屏幕熄着时面板已拉起但不可见，必须判 ALIVE_NOT_VISIBLE（不许再判被拦）",
            LaunchVerdict.ALIVE_NOT_VISIBLE,
            verdict
        )
        assertFalse(
            "ALIVE_NOT_VISIBLE 绝不能发兜底通知（误报的根源）",
            shouldPostFallbackNotification(verdict)
        )
    }

    /**
     * 90JP 现场的另一半：面板被**自己的收尾逻辑** finish 掉了，但 `isForeground` 残留为 true。
     * 这种「flag 说前台、实例却在收尾」必须按不可见处理，不许发通知。
     */
    @Test
    fun t90jq_staleForegroundButFinishing_isNotShown() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = true,
            instanceExists = true,
            instanceFinishing = true,
            instanceDestroyed = false
        )
        assertEquals(
            "isForeground 残留为 true、实例正在收尾 → 不算 SHOWN",
            LaunchVerdict.BLOCKED,
            verdict
        )
    }

    // ------------------------------------------------------------------
    // ③ 真被拦：实例不存在 / 已 finish / 已销毁 / 系统拒绝 → BLOCKED 且要发通知
    // ------------------------------------------------------------------

    /** 系统把启动静默拦掉：1200ms 后压根没有实例 → BLOCKED。 */
    @Test
    fun t90jq_reallyBlocked_noInstance_isBlocked_andNotifies() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = false,
            instanceExists = false,
            instanceFinishing = false,
            instanceDestroyed = false
        )
        assertEquals(LaunchVerdict.BLOCKED, verdict)
        assertTrue(
            "真被拦时必须仍然发兜底通知（硬性要求 4：不许为了消误报把兜底关掉）",
            shouldPostFallbackNotification(verdict)
        )
    }

    /** 实例在、但已经调过 finish()：等于「拉起来又被收掉」，仍然算被拦（通知兜底不能丢）。 */
    @Test
    fun t90jq_instanceFinishing_isBlocked_andNotifies() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = false,
            instanceExists = true,
            instanceFinishing = true,
            instanceDestroyed = false
        )
        assertEquals(LaunchVerdict.BLOCKED, verdict)
        assertTrue(shouldPostFallbackNotification(verdict))
    }

    /** 实例在、但 onDestroy 已走完：同上，必须兜底。 */
    @Test
    fun t90jq_instanceDestroyed_isBlocked_andNotifies() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = false,
            instanceExists = true,
            instanceFinishing = false,
            instanceDestroyed = true
        )
        assertEquals(LaunchVerdict.BLOCKED, verdict)
        assertTrue(shouldPostFallbackNotification(verdict))
    }

    /** 系统明确拒绝（SecurityException / 找不到 Activity）：优先级最高，即使实例活着也要兜底。 */
    @Test
    fun t90jq_startRejected_winsOverEverything() {
        val verdict = classifyLaunch(
            startRejected = true,
            foreground = true,
            instanceExists = true,
            instanceFinishing = false,
            instanceDestroyed = false
        )
        assertEquals("系统明确拒绝时不许被「实例还活着」盖过去", LaunchVerdict.BLOCKED, verdict)
        assertTrue(shouldPostFallbackNotification(verdict))
    }

    // ------------------------------------------------------------------
    // ④ 阳性用例：正常可见 → SHOWN，且不发通知
    // ------------------------------------------------------------------

    /**
     * 屏幕亮着、面板真的到前台：判 SHOWN，并且**绝不**发通知。
     *
     * 这条同时守住两个方向：既证明「修误报没有把成功路径改坏」，
     * 也证明「SHOWN 不会被误当成 BLOCKED 去发通知」。
     */
    @Test
    fun t90jq_normalVisible_isShown_andNoNotification() {
        val verdict = classifyLaunch(
            startRejected = false,
            foreground = true,
            instanceExists = true,
            instanceFinishing = false,
            instanceDestroyed = false
        )
        assertEquals(LaunchVerdict.SHOWN, verdict)
        assertFalse("正常可见时不许发兜底通知", shouldPostFallbackNotification(verdict))
    }

    /** 三态的通知口径必须互补：只有 BLOCKED 发，另外两态都不发。 */
    @Test
    fun t90jq_onlyBlockedNotifies() {
        LaunchVerdict.values().forEach { verdict ->
            assertEquals(
                "只有 BLOCKED 该发通知，$verdict 判错了",
                verdict == LaunchVerdict.BLOCKED,
                shouldPostFallbackNotification(verdict)
            )
        }
    }

    /**
     * 判据必须覆盖「屏幕熄着」与「真被拦」的**全部组合**，一张表锁死语义：
     * 只要实例活着且没在收尾，就不许发通知；只要实例没了或正在收尾，就必须发。
     */
    @Test
    fun t90jq_fullTruthTable_isPinned() {
        data class Case(
            val name: String,
            val foreground: Boolean,
            val exists: Boolean,
            val finishing: Boolean,
            val destroyed: Boolean,
            val expected: LaunchVerdict
        )

        val cases = listOf(
            Case("亮屏到前台", foreground = true, exists = true, finishing = false, destroyed = false, LaunchVerdict.SHOWN),
            Case("熄屏·实例活着", foreground = false, exists = true, finishing = false, destroyed = false, LaunchVerdict.ALIVE_NOT_VISIBLE),
            Case("熄屏·正在收尾", foreground = false, exists = true, finishing = true, destroyed = false, LaunchVerdict.BLOCKED),
            Case("熄屏·已销毁", foreground = false, exists = true, finishing = false, destroyed = true, LaunchVerdict.BLOCKED),
            Case("真被拦·无实例", foreground = false, exists = false, finishing = false, destroyed = false, LaunchVerdict.BLOCKED),
            Case("标志残留·前台但已销毁", foreground = true, exists = true, finishing = false, destroyed = true, LaunchVerdict.BLOCKED)
        )

        cases.forEach { case ->
            val actual = classifyLaunch(
                startRejected = false,
                foreground = case.foreground,
                instanceExists = case.exists,
                instanceFinishing = case.finishing,
                instanceDestroyed = case.destroyed
            )
            assertEquals("用例「${case.name}」判错了", case.expected, actual)
        }
    }
}
