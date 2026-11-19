package com.mmmikuuu.desklink.net

import com.mmmikuuu.desklink.core.ShellResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 电脑在线探针的 JVM 单测（任务 90H 验收目标 ③④）。
 *
 * 三组口径，全部在 JVM 上跑，不需要真机、不需要 root、不连网：
 * 1. **退出码映射**：0 = 通、1 / 2 = 不通、127 = 设备上没有 ping、超时与「没执行」= 探测失败；
 * 2. **5 秒缓存**：同一台电脑在同一秒内连着问两次，只执行一次 ping；
 * 3. **可见性闸门**：面板不可见时一次都不探；关掉之后计时器里不再有新的探测。
 *
 * 注意（沿用任务 90B 的坑）：探测循环的作用域**不能**用 runTest 的 backgroundScope，
 * 因为 advanceTimeBy() 不推进它。这里统一用「独立 SupervisorJob + UnconfinedTestDispatcher
 * （共用测试调度器）」，用例结束统一取消。
 */
class PcPingTest {

    /** 每个用例创建的探测作用域，结束时统一取消。 */
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        scopes.clear()
    }

    /** 创建一个与 runTest 共用虚拟时钟的作用域（delay 能被 advanceTimeBy 推进）。 */
    private fun TestScope.probeScope(): CoroutineScope {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        scopes += scope
        return scope
    }

    // ------------------------------------------------------------------
    // ① 退出码 → 结论（纯函数）
    // ------------------------------------------------------------------

    /** ping 退出码 0 = 通（至少收到一个回包）。 */
    @Test
    fun exitZeroIsReachable() {
        assertEquals(PingResult.Reachable, mapPingExit(0))
    }

    /** ping 退出码 1 = 不通（没有回包，电脑关着就是这个）。 */
    @Test
    fun exitOneIsUnreachable() {
        assertEquals(PingResult.Unreachable, mapPingExit(1))
    }

    /** 退出码 2（主机 / 网络不可达）对用户也是「电脑不在线」，不许算成探测失败。 */
    @Test
    fun exitTwoIsUnreachableToo() {
        assertEquals(PingResult.Unreachable, mapPingExit(2))
    }

    /** 127 = 设备上根本没有 ping：这是探测失败，跟电脑开没开无关。 */
    @Test
    fun exit127IsProbeFailure() {
        val result = mapPingExit(127)
        assertTrue("127 必须是 Failed，实际是 " + result, result is PingResult.Failed)
    }

    /** root 命令超时：探测失败，**不许**变成「电脑不在线」。 */
    @Test
    fun timeoutIsProbeFailure() {
        val result = pingResultOf(
            ShellResult(
                cmd = "ping -c 1 -W 1 192.168.1.2",
                exit = -1,
                stdout = "",
                stderr = "命令超过 10 秒未返回，已终止整条 su 会话",
                timedOut = true
            )
        )
        assertTrue("超时必须映射成 Failed，实际是 " + result, result is PingResult.Failed)
        assertTrue((result as PingResult.Failed).reason.contains("超时"))
    }

    /** 没有可用的 su（Magisk 拒绝 / 未授权）：同样只是探测失败。 */
    @Test
    fun skippedIsProbeFailure() {
        val result = pingResultOf(
            ShellResult(
                cmd = "ping -c 1 -W 1 192.168.1.2",
                exit = -1,
                stdout = "",
                stderr = "设备上没有可用的 su：请确认 Magisk 里已允许本应用获取 root",
                skipped = true
            )
        )
        assertTrue("没执行必须是 Failed，实际是 " + result, result is PingResult.Failed)
        assertTrue((result as PingResult.Failed).reason.contains("su"))
    }

    /** 命令正常跑完时，退出码从 stdout 的标记行里读出来（0 / 1 各一例）。 */
    @Test
    fun readsExitCodeFromStdout() {
        assertEquals(PingResult.Reachable, pingResultOf(shellOk("DSL_PING_EXIT=0")))
        assertEquals(PingResult.Unreachable, pingResultOf(shellOk("DSL_PING_EXIT=1")))
    }

    /** 标记行没出来（会话半路断了）：算探测失败，不许猜成「不通」。 */
    @Test
    fun missingMarkerIsProbeFailure() {
        val result = pingResultOf(shellOk("some noise\nno marker here"))
        assertTrue(result is PingResult.Failed)
    }

    /** 命令行必须带 -c 1 -W 1 与退出码回传标记：这是「1 秒内必出结论」的根据。 */
    @Test
    fun commandLineCarriesSinglePingAndExitMarker() {
        val cmd = pingCommandOf("192.168.1.2")
        assertTrue(cmd, cmd.contains("ping -c 1 -W 1 192.168.1.2"))
        assertTrue(cmd, cmd.contains("DSL_PING_EXIT="))
    }

    /** 地址里有 shell 元字符：直接拒绝，绝不拼进命令（防注入）。 */
    @Test
    fun unsafeHostIsRejected() = runTest {
        var calls = 0
        val ping = PcPing(
            scope = probeScope(),
            hostProvider = { "192.168.1.2" },
            runner = { calls += 1; PingResult.Reachable },
            clock = { 0L }
        )
        val result = ping.pingOnce("192.168.1.2;reboot")
        assertTrue(result is PingResult.Failed)
        assertEquals("不安全的地址不许执行任何命令", 0, calls)
        // 合法地址照常放行（顺便证明拒绝的是字符集、不是「一律拒绝」）
        assertEquals(PingResult.Reachable, ping.pingOnce("192.168.1.2"))
        assertEquals(1, calls)
    }

    /** 还没配置地址：不开 su，直接给失败原因。 */
    @Test
    fun blankHostIsNotProbed() = runTest {
        var calls = 0
        val ping = PcPing(
            scope = probeScope(),
            hostProvider = { "" },
            runner = { calls += 1; PingResult.Reachable },
            clock = { 0L }
        )
        assertTrue(ping.pingOnce("   ") is PingResult.Failed)
        assertEquals(0, calls)
    }

    // ------------------------------------------------------------------
    // ② 5 秒缓存
    // ------------------------------------------------------------------

    /** 同一秒内问两次：只执行一次 ping，第二次直接复用结论。 */
    @Test
    fun cacheHitsWithinFiveSeconds() = runTest {
        var calls = 0
        var now = 1_000L
        val ping = PcPing(
            scope = probeScope(),
            hostProvider = { "192.168.1.2" },
            runner = { calls += 1; PingResult.Unreachable },
            clock = { now }
        )

        assertEquals(PingResult.Unreachable, ping.pingOnce("192.168.1.2"))
        assertEquals(PingResult.Unreachable, ping.pingOnce("192.168.1.2"))
        assertEquals("5 秒内不许重复执行", 1, calls)
        assertEquals(1, ping.executions)

        // 4.999 秒：还在窗口内
        now += 4_999L
        ping.pingOnce("192.168.1.2")
        assertEquals("4.999 秒仍是缓存窗口内", 1, calls)

        // 正好 5 秒：窗口到期，必须重新执行
        now += 1L
        ping.pingOnce("192.168.1.2")
        assertEquals("满 5 秒必须重新执行", 2, calls)
        assertEquals(2, ping.executions)
    }

    /** 换了电脑（host 变了）就不能用上一台的结论。 */
    @Test
    fun cacheIsKeyedByHost() = runTest {
        var calls = 0
        val ping = PcPing(
            scope = probeScope(),
            hostProvider = { "192.168.1.2" },
            runner = { calls += 1; PingResult.Reachable },
            clock = { 0L }
        )
        ping.pingOnce("192.168.1.2")
        ping.pingOnce("192.168.1.43")
        assertEquals("换了地址必须重新探", 2, calls)
    }

    // ------------------------------------------------------------------
    // ③ 可见性闸门
    // ------------------------------------------------------------------

    /** 面板不可见：一次都不探（验收目标 ④「面板关闭时不再探测」）。 */
    @Test
    fun noProbeWhenPanelHidden() = runTest {
        var calls = 0
        val ping = PcPing(
            scope = probeScope(),
            hostProvider = { "192.168.1.2" },
            runner = { calls += 1; PingResult.Reachable },
            clock = { testScheduler.currentTime }
        )

        ping.setPanelVisible(false)
        advanceTimeBy(60_000L)
        assertEquals("不可见时不许探测", 0, calls)
        assertEquals(0, ping.rounds)
    }

    /** 面板可见：立刻探一次，之后每 5 秒一次；收起后计数冻结，再等 60 秒也不增加。 */
    @Test
    fun probesEveryFiveSecondsWhileVisibleAndStopsWhenHidden() = runTest {
        var calls = 0
        val ping = PcPing(
            scope = probeScope(),
            hostProvider = { "192.168.1.2" },
            runner = { calls += 1; PingResult.Reachable },
            clock = { testScheduler.currentTime }
        )

        ping.setPanelVisible(true)
        runCurrent()
        assertEquals("面板一打开就先探一次", 1, calls)

        advanceTimeBy(5_001L)
        assertEquals("5 秒后第二次", 2, calls)

        advanceTimeBy(5_000L)
        assertEquals("再 5 秒第三次", 3, calls)

        ping.setPanelVisible(false)
        val frozen = calls
        advanceTimeBy(60_000L)
        assertEquals("收起面板之后一次都不许再探", frozen, calls)
        assertFalse("收起后 isRunning 必须是 false", ping.isRunning)
    }

    /** 可见性开关重复调用是幂等的：反复开关不会叠出两个循环（探测次数不会翻倍）。 */
    @Test
    fun repeatedVisibilityCallsDoNotStackLoops() = runTest {
        var calls = 0
        val ping = PcPing(
            scope = probeScope(),
            hostProvider = { "192.168.1.2" },
            runner = { calls += 1; PingResult.Reachable },
            clock = { testScheduler.currentTime }
        )

        ping.setPanelVisible(true)
        ping.setPanelVisible(true)
        ping.setPanelVisible(true)
        runCurrent()
        assertEquals("三次打开只该有一个循环", 1, calls)

        ping.setPanelVisible(false)
        ping.setPanelVisible(false)
        assertFalse(ping.isRunning)
    }

    // ------------------------------------------------------------------
    // ④ 失败不许变成「电脑不在线」
    // ------------------------------------------------------------------

    /** 上一次「通」之后 root 被拒：结论保留、只把「探测失败」立起来。 */
    @Test
    fun failedProbeKeepsLastKnownAlive() {
        val next = nextAlive(PcAlive(online = true, probeFailed = false), PingResult.Failed("root 被拒"))
        assertEquals(true, next.online)
        assertEquals(true, next.probeFailed)
    }

    /** 通 / 不通都会清掉「探测失败」，界面立刻回到「电脑在线 / 电脑不在线」。 */
    @Test
    fun successClearsProbeFailure() {
        val failed = PcAlive(online = null, probeFailed = true)
        assertEquals(PcAlive(online = true, probeFailed = false), nextAlive(failed, PingResult.Reachable))
        assertEquals(PcAlive(online = false, probeFailed = false), nextAlive(failed, PingResult.Unreachable))
    }

    /** 一次完整的「在线 → root 被拒 → 恢复」序列。 */
    @Test
    fun aliveSequence() {
        var state = PcAlive()
        state = nextAlive(state, PingResult.Reachable)
        assertEquals(PcAlive(true, false), state)
        state = nextAlive(state, PingResult.Failed("探测超时"))
        assertEquals("root 失联时不许把事实改写成离线", PcAlive(true, true), state)
        state = nextAlive(state, PingResult.Unreachable)
        assertEquals(PcAlive(false, false), state)
    }

    /** 造一条「命令正常跑完」的 root 结果（退出码恒为 0，ping 的退出码在 stdout 里）。 */
    private fun shellOk(stdout: String): ShellResult = ShellResult(
        cmd = "ping -c 1 -W 1 192.168.1.2",
        exit = 0,
        stdout = stdout,
        stderr = ""
    )
}
