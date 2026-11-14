package com.mmmikuuu.desklink.ui.panel

import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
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
}
