package com.mmmikuuu.desklink.core

import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.DebugConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「开机」整条链路的契约测试（任务 06 第 5 条：`skipWolProbe` 必须在此生效）。
 *
 * 为什么这条要单测：`skipWolProbe` 是「调试时点开机**不会真的唤醒真机**」的保险。
 * 如果它失效，调试期间会莫名其妙把家里的电脑开机 —— 但在界面上完全看不出来，
 * 所以只能靠测试锁住「没发包、没探测、直接成功」。
 *
 * 四个用例：
 * 1. [skipWolProbeSucceedsWithoutSendingOrProbing] —— 跳过发送与轮询，直接成功（§8.3 / F-14）；
 * 2. [debugSwitchOffMakesSkipWolProbeIneffective] —— Debug 总开关关掉时子开关失效（§17.5）；
 * 3. [wakeSendsExactlyOnePacketThenBecomesReady] —— 正常路径只发一包、端口通即成功；
 * 4. [timeoutWhenPortNeverOpens] —— 60 秒不通 → 超时态（界面据此显示「唤醒超时」+ 重试）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeControllerTest {

    /** 造一份「配置齐全」的设置；Debug 默认关闭。 */
    private fun settings(debug: DebugConfig = DebugConfig()): AppSettings = AppSettings(
        pcHost = "192.168.1.2",
        readyPort = 3389,
        wolMac = "AA:BB:CC:DD:EE:FF",
        wolBroadcast = "192.168.1.255",
        debug = debug
    )

    /** 用例 1：skipWolProbe=true 时，不发包、不探测，直接 Ready(skipped=true)。 */
    @Test
    fun skipWolProbeSucceedsWithoutSendingOrProbing() = runTest {
        var sends = 0
        var probes = 0
        val controller = WakeController(
            scope = this,
            sendPacket = { _, _, _ -> sends += 1 },
            createProbe = {
                probes += 1
                PortProbe(connect = { _, _, _ -> false })
            }
        )

        controller.wake(settings(DebugConfig(enabled = true, skipWolProbe = true)))
        advanceUntilIdle()

        assertEquals("skipWolProbe 不许真的发唤醒包（会误唤醒真机）", 0, sends)
        assertEquals("skipWolProbe 不许启动端口轮询", 0, probes)
        assertEquals(
            "skipWolProbe 必须直接判定成功",
            WakeState.Ready(skipped = true),
            controller.state.value
        )
    }

    /** 用例 2：总开关关掉时，skipWolProbe 只是一块没接线的开关（§17.5）。 */
    @Test
    fun debugSwitchOffMakesSkipWolProbeIneffective() = runTest {
        var sends = 0
        val controller = WakeController(
            scope = this,
            sendPacket = { _, _, _ -> sends += 1 },
            createProbe = { PortProbe(connect = { _, _, _ -> true }) }
        )

        // enabled=false + skipWolProbe=true：子开关必须失效，该发的包还得发
        controller.wake(settings(DebugConfig(enabled = false, skipWolProbe = true)))
        advanceUntilIdle()

        assertEquals("Debug 总开关关闭时，skipWolProbe 不许生效", 1, sends)
        assertEquals(
            "走正常路径成功时 skipped 必须是 false",
            WakeState.Ready(skipped = false),
            controller.state.value
        )
    }

    /** 用例 3：正常路径 —— 一次点击只发一包，MAC/广播/端口都传对，端口通即显示就绪。 */
    @Test
    fun wakeSendsExactlyOnePacketThenBecomesReady() = runTest {
        var sends = 0
        var sentMac = ""
        var sentBroadcast = ""
        var sentPort = -1
        var connectCalls = 0
        val controller = WakeController(
            scope = this,
            sendPacket = { mac, broadcast, port ->
                sends += 1
                sentMac = mac
                sentBroadcast = broadcast
                sentPort = port
            },
            createProbe = { onAttempt ->
                PortProbe(
                    onAttempt = onAttempt,
                    connect = { _, _, _ ->
                        connectCalls += 1
                        true
                    }
                )
            }
        )

        controller.wake(settings())
        advanceUntilIdle()

        assertEquals("一次点击只许发一包（不许「发三次保险」）", 1, sends)
        assertEquals("MAC 要原样传给发送器", "AA:BB:CC:DD:EE:FF", sentMac)
        assertEquals("广播地址要原样传给发送器", "192.168.1.255", sentBroadcast)
        assertEquals("端口必须是 WOL 标准端口 9", 9, sentPort)
        assertEquals("端口一通就只探一次", 1, connectCalls)
        assertEquals(WakeState.Ready(skipped = false), controller.state.value)
    }

    /** 用例 4：60 秒一直不通 → Timeout（界面显示「唤醒超时，请检查 WOL 设置」）。 */
    @Test
    fun timeoutWhenPortNeverOpens() = runTest {
        val controller = WakeController(
            scope = this,
            sendPacket = { _, _, _ -> },
            createProbe = { PortProbe(connect = { _, _, _ -> false }) }
        )

        controller.wake(settings())
        // 虚拟时间一路推进到 60 秒上限
        advanceUntilIdle()

        assertEquals(
            "60 秒不通必须给超时结论，而不是一直等待",
            WakeState.Timeout,
            controller.state.value
        )
    }

    /** 附加用例：等待中途取消 → Cancelled（不是超时，也不是失败）。 */
    @Test
    fun cancelWhileWaitingEndsInCancelledState() = runTest {
        val controller = WakeController(
            scope = this,
            sendPacket = { _, _, _ -> },
            createProbe = { PortProbe(connect = { _, _, _ -> false }) }
        )

        controller.wake(settings())
        advanceTimeBy(4_000L)
        runCurrent()
        controller.cancel()
        advanceUntilIdle()

        assertEquals(WakeState.Cancelled, controller.state.value)
    }
}
