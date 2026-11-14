package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页输入校验的测试（任务 12）。
 *
 * 这就是验收里「端口填 99999、MAC 填 ZZ:ZZ → 行内红字且不保存」的自动化版本：
 * 校验不通过时 applyTextField 必须返回 Invalid，并且把原来的配置原样带回来。
 */
class SettingsInputTest {

    /** IP：四段 0–255；空串表示还没配置，不算错。 */
    @Test
    fun parsesIpv4() {
        assertEquals(ParseResult.Ok("192.168.1.2"), parseIpv4("192.168.1.2"))
        assertEquals(ParseResult.Ok("0.0.0.0"), parseIpv4("0.0.0.0"))
        assertEquals(ParseResult.Ok(""), parseIpv4("   "))

        assertTrue(parseIpv4("256.1.1.1") is ParseResult.Err)
        assertTrue(parseIpv4("1.2.3") is ParseResult.Err)
        assertTrue(parseIpv4("1.2.3.4.5") is ParseResult.Err)
        assertTrue(parseIpv4("a.b.c.d") is ParseResult.Err)
        assertTrue(parseIpv4("192.168.1.") is ParseResult.Err)
    }

    /** 端口：1–65535 的纯数字。 */
    @Test
    fun parsesPortRange() {
        assertEquals(ParseResult.Ok(8765), parseIntInRange("8765", 1, 65_535, ERROR_PORT))
        assertEquals(ParseResult.Ok(1), parseIntInRange("1", 1, 65_535, ERROR_PORT))
        assertEquals(ParseResult.Ok(65_535), parseIntInRange("65535", 1, 65_535, ERROR_PORT))

        assertTrue(parseIntInRange("0", 1, 65_535, ERROR_PORT) is ParseResult.Err)
        assertTrue(parseIntInRange("65536", 1, 65_535, ERROR_PORT) is ParseResult.Err)
        // 验收要求：99999 必须被拒
        assertTrue(parseIntInRange("99999", 1, 65_535, ERROR_PORT) is ParseResult.Err)
        assertTrue(parseIntInRange("80a", 1, 65_535, ERROR_PORT) is ParseResult.Err)
        assertTrue(parseIntInRange("", 1, 65_535, ERROR_PORT) is ParseResult.Err)
    }

    /** MAC：三种写法都接受，统一成大写冒号格式；ZZ:ZZ 必须被拒。 */
    @Test
    fun normalizesThreeMacForms() {
        assertEquals(ParseResult.Ok("AA:BB:CC:DD:EE:FF"), normalizeMac("AA:BB:CC:DD:EE:FF"))
        assertEquals(ParseResult.Ok("AA:BB:CC:DD:EE:FF"), normalizeMac("AA-BB-CC-DD-EE-FF"))
        assertEquals(ParseResult.Ok("AA:BB:CC:DD:EE:FF"), normalizeMac("AABBCCDDEEFF"))
        assertEquals(ParseResult.Ok("AA:BB:CC:DD:EE:FF"), normalizeMac("aabbccddeeff"))
        assertEquals(ParseResult.Ok(""), normalizeMac(""))

        // 验收要求：ZZ:ZZ 必须被拒
        assertTrue(normalizeMac("ZZ:ZZ") is ParseResult.Err)
        assertTrue(normalizeMac("AA:BB:CC") is ParseResult.Err)
        assertTrue(normalizeMac("GG:BB:CC:DD:EE:FF") is ParseResult.Err)
    }

    /** 合法输入：写进对应的字段，其它字段一个字都不动。 */
    @Test
    fun validInputUpdatesOnlyItsField() {
        val base = AppSettings()

        val host = applyTextField(TextFieldId.PC_HOST, "192.168.1.2", base)
        assertTrue(host is FieldUpdate.Ok)
        assertEquals("192.168.1.2", host.settings.pcHost)
        assertEquals(base.pcWsPort, host.settings.pcWsPort)

        val mac = applyTextField(TextFieldId.WOL_MAC, "aabbccddeeff", base)
        assertTrue(mac is FieldUpdate.Ok)
        assertEquals("AA:BB:CC:DD:EE:FF", mac.settings.wolMac)

        val port = applyTextField(TextFieldId.READY_PORT, "445", base)
        assertTrue(port is FieldUpdate.Ok)
        assertEquals(445, port.settings.readyPort)

        val grid = applyTextField(TextFieldId.GRID_SIZE, "24", base)
        assertTrue(grid is FieldUpdate.Ok)
        assertEquals(24, grid.settings.gridSizeDp)

        val logBuffer = applyTextField(TextFieldId.LOG_BUFFER_SIZE, "500", base)
        assertTrue(logBuffer is FieldUpdate.Ok)
        assertEquals(500, logBuffer.settings.logBufferSize)

        val duration = applyTextField(TextFieldId.TRANSITION_DURATION_MS, "5000", base)
        assertTrue(duration is FieldUpdate.Ok)
        assertEquals(5_000L, duration.settings.transition.shutdownDurationMs)

        val title = applyTextField(TextFieldId.TRANSITION_TITLE, "开机中", base)
        assertTrue(title is FieldUpdate.Ok)
        assertEquals("开机中", title.settings.transition.title)
    }

    /** 非法输入：返回 Invalid，并且原配置原样返回（界面据此不落盘）。 */
    @Test
    fun invalidInputKeepsSettingsUnchanged() {
        val base = AppSettings(pcHost = "192.168.1.2", pcWsPort = 8765)

        val badPort = applyTextField(TextFieldId.WS_PORT, "99999", base)
        assertTrue(badPort is FieldUpdate.Invalid)
        assertEquals(base, badPort.settings)
        assertEquals(ERROR_PORT, (badPort as FieldUpdate.Invalid).error)

        val badHost = applyTextField(TextFieldId.PC_HOST, "300.1.1.1", base)
        assertTrue(badHost is FieldUpdate.Invalid)
        assertEquals(base, badHost.settings)

        val badMac = applyTextField(TextFieldId.WOL_MAC, "ZZ:ZZ", base)
        assertTrue(badMac is FieldUpdate.Invalid)
        assertEquals(base, badMac.settings)
    }

    /** 字段回显：从已保存配置读出来的文本，必须能原样再解析回去。 */
    @Test
    fun readFromRoundTrips() {
        val settings = AppSettings(
            pcHost = "10.0.0.8",
            pcWsPort = 9000,
            wolMac = "AA:BB:CC:DD:EE:FF",
            gridSizeDp = 20,
            logBufferSize = 800
        )
        assertEquals("10.0.0.8", TextFieldId.PC_HOST.readFrom(settings))
        assertEquals("9000", TextFieldId.WS_PORT.readFrom(settings))
        assertEquals("AA:BB:CC:DD:EE:FF", TextFieldId.WOL_MAC.readFrom(settings))
        assertEquals("20", TextFieldId.GRID_SIZE.readFrom(settings))
        assertEquals("800", TextFieldId.LOG_BUFFER_SIZE.readFrom(settings))
    }

    /**
     * 非法输入的回滚：只回滚出问题的那个字段，其它字段（包括编辑期间改的开关）不受影响。
     *
     * 场景：端口从 8766 开始输入 99999，中途 9999 是合法的、已经被写进磁盘；
     * 到 99999 时变成非法，界面要用 copyFieldValue 把端口退回 8766。
     */
    @Test
    fun rollbackRestoresOnlyOneField() {
        val baseline = AppSettings(pcWsPort = 8766, autoEnterDeskOnBoot = true)
        val during = baseline.copy(
            pcWsPort = 9999,          // 中间被写进去的合法前缀
            autoEnterDeskOnBoot = false // 编辑期间用户拨了一个开关，这个改动必须保留
        )
        val restored = copyFieldValue(TextFieldId.WS_PORT, baseline, during)
        assertEquals(8766, restored.pcWsPort)
        assertEquals(false, restored.autoEnterDeskOnBoot)
        // 其它字段一个都不能被基线覆盖
        assertEquals(baseline.gridSizeDp, restored.gridSizeDp)
    }

    /** 动效与「覆盖 PC 状态」的候选值：认不出来就退回默认值，不崩。 */
    @Test
    fun unknownEffectAndMockStateFallBack() {
        assertEquals(TransitionEffect.FADE, TransitionEffect.fromValue("fade"))
        assertEquals(TransitionEffect.SLIDE, TransitionEffect.fromValue("slide"))
        assertEquals(TransitionEffect.FADE, TransitionEffect.fromValue("不认识"))
        assertNull(MockPcState.NONE.value)
        assertEquals(MockPcState.NONE, MockPcState.fromValue(null))
        assertEquals(MockPcState.ON, MockPcState.fromValue("on"))
        assertEquals(MockPcState.OFF, MockPcState.fromValue("off"))
    }
}
