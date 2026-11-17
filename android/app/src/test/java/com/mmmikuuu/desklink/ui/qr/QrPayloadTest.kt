package com.mmmikuuu.desklink.ui.qr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QrPayload 的纯 JVM 单测（任务 33 第 7 条）。
 *
 * 这里不碰 Android / 相机 / Compose：解析规则一旦写歪，先在这 10 来条用例里炸，
 * 不用装到真机上去扫。任务要求的 5 条都在：
 * 正常、缺 token、端口越界、scheme 不对、token 含非法字符。
 */
class QrPayloadTest {

    /** 正常连接码：host / port / token 三项都应原样解析出来。 */
    @Test
    fun parsesNormalPayload() {
        val result = QrPayload.parse(
            "desklink://connect?host=192.168.1.2&port=8765&token=AbCd_123-xyz"
        )

        assertTrue("正常连接码应解析成功，实际：${result.exceptionOrNull()?.message}", result.isSuccess)
        val payload = result.getOrThrow()
        assertEquals("192.168.1.2", payload.host)
        assertEquals(8765, payload.port)
        assertEquals("AbCd_123-xyz", payload.token)
    }

    /** 缺 token：必须失败，且原因里明确说缺的是 token。 */
    @Test
    fun rejectsMissingToken() {
        val message = failureMessage("desklink://connect?host=192.168.1.2&port=8765")

        assertTrue("原因应提到 token，实际：$message", message.contains("token"))
    }

    /** 端口越界：70000 超出 1–65535，必须失败并给范围原因。 */
    @Test
    fun rejectsPortOutOfRange() {
        val message = failureMessage(
            "desklink://connect?host=192.168.1.2&port=70000&token=AbCd_123-xyz"
        )

        assertEquals("端口必须在 1–65535 之间", message)
    }

    /** scheme 不对：普通网址不能当连接码，提示文案必须能直接显示给用户。 */
    @Test
    fun rejectsWrongScheme() {
        val message = failureMessage(
            "https://example.com/connect?host=192.168.1.2&port=8765&token=AbCd_123-xyz"
        )

        assertEquals("不是 DeskLink 的连接码", message)
    }

    /** token 含非法字符：点号不在白名单里，必须失败且不回显 token。 */
    @Test
    fun rejectsTokenWithIllegalCharacters() {
        val message = failureMessage(
            "desklink://connect?host=192.168.1.2&port=8765&token=abcdefgh.123"
        )

        assertTrue("原因应提到 token，实际：$message", message.contains("token"))
        assertTrue("异常消息里不许回显 token，实际：$message", !message.contains("abcdefgh.123"))
    }

    /** 缺 host：与「host 格式错」分开提示，用户才知道是漏填还是填错。 */
    @Test
    fun rejectsMissingHost() {
        val message = failureMessage(
            "desklink://connect?port=8765&token=AbCd_123-xyz"
        )

        assertEquals("连接码缺少 host", message)
    }

    /** IPv4 段越界：999 不是合法段，不能被当成主机名放过去。 */
    @Test
    fun rejectsInvalidIpv4() {
        val message = failureMessage(
            "desklink://connect?host=192.168.1.999&port=8765&token=AbCd_123-xyz"
        )

        assertEquals("host 不是合法的主机名或 IPv4 地址", message)
    }

    /** 端口不是数字：与「越界」分开提示。 */
    @Test
    fun rejectsNonNumericPort() {
        val message = failureMessage(
            "desklink://connect?host=192.168.1.2&port=87a5&token=AbCd_123-xyz"
        )

        assertEquals("端口必须是 1–65535 的整数", message)
    }

    /** token 太短：长度不在 8–64 之间也是失败。 */
    @Test
    fun rejectsShortToken() {
        val message = failureMessage(
            "desklink://connect?host=192.168.1.2&port=8765&token=abc123"
        )

        assertTrue("原因应提到 8–64，实际：$message", message.contains("8–64"))
    }

    /** 主机名（非 IPv4）也应接受，例如 mDNS 名字；参数顺序任意。 */
    @Test
    fun acceptsHostnameAndAnyParameterOrder() {
        val result = QrPayload.parse(
            "desklink://connect?token=AbCd_123-xyz&port=8765&host=desktop.local&extra=ignored"
        )

        assertTrue("主机名应解析成功，实际：${result.exceptionOrNull()?.message}", result.isSuccess)
        assertEquals("desktop.local", result.getOrThrow().host)
    }

    /** 取失败原因；成功时直接让断言炸掉，避免测试假绿。 */
    private fun failureMessage(raw: String): String {
        val result = QrPayload.parse(raw)
        assertTrue("这条内容本应解析失败：$raw", result.isFailure)
        return result.exceptionOrNull()?.message.orEmpty()
    }
}
