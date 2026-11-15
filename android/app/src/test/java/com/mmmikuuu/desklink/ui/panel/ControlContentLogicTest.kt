package com.mmmikuuu.desklink.ui.panel

import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「开机」按钮禁用规则的 JVM 单测（任务 10）。
 *
 * 规则只有一条：**没配置 PC 地址**（四态为 Error(ConfigMissing)）时禁用，其余一律可点。
 * 这五个用例把「离线也必须能点开机」这条最容易写反的地方锁住了。
 */
class ControlContentLogicTest {

    /** 配置不全（host 为空 / 端口非法）：开机必须禁用。 */
    @Test
    fun wakeDisabled_whenConfigMissing() {
        assertTrue(isWakeDisabled(PcState.Error(LinkError.ConfigMissing)))
    }

    /** 电脑离线：这正是要开机的场景，按钮必须可点。 */
    @Test
    fun wakeEnabled_whenOffline() {
        assertFalse(isWakeDisabled(PcState.Offline))
    }

    /** 在线：按钮可点（用户可能想重启电脑，行为由状态机决定）。 */
    @Test
    fun wakeEnabled_whenOnline() {
        assertFalse(isWakeDisabled(PcState.Online))
    }

    /** 正在连接：还看不出配置对不对，不禁用（真按下去时状态机自己会校验）。 */
    @Test
    fun wakeEnabled_whenConnecting() {
        assertFalse(isWakeDisabled(PcState.Connecting))
    }

    /** token 错 / 连不上主机 / 电脑端没启动 / 未知错误：都算「配置过」，不禁用。 */
    @Test
    fun wakeEnabled_whenOtherErrors() {
        listOf(
            LinkError.TokenInvalid,
            LinkError.HostUnreachable,
            LinkError.AgentDown,
            LinkError.Unknown
        ).forEach { reason ->
            assertFalse("LinkError=$reason 不该禁用开机", isWakeDisabled(PcState.Error(reason)))
        }
    }

    // ------------------------------------------------------------------
    // 任务 25A：满屏构图的排法判定
    // ------------------------------------------------------------------

    /** 竖屏主面板（411 x 800 左右）：竖长 → 状态区在上、网格排两行。 */
    @Test
    fun layoutIsTall_whenHeightDominates() {
        assertEquals(ControlLayout.TALL, controlLayoutOf(379f, 800f))
    }

    /** 横屏主面板左栏（约 540 x 330）与悬浮窗（320 x 280 / 380 x 220）：宽扁 → 按钮排一行。 */
    @Test
    fun layoutIsWide_whenWidthDominates() {
        assertEquals(ControlLayout.WIDE, controlLayoutOf(540f, 330f))
        assertEquals(ControlLayout.WIDE, controlLayoutOf(320f, 280f))
        assertEquals(ControlLayout.WIDE, controlLayoutOf(380f, 220f))
    }

    /** 正方形按竖长处理：两行网格比一行四格更不容易把中文短标签挤成两行。 */
    @Test
    fun layoutIsTall_whenSquare() {
        assertEquals(ControlLayout.TALL, controlLayoutOf(300f, 300f))
    }
}
