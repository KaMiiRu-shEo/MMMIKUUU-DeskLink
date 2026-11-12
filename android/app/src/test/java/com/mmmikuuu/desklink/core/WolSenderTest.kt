package com.mmmikuuu.desklink.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 魔术包字节契约测试（任务 06 硬性要求 1：字节必须有单测，而且要把构造过程写清楚）。
 *
 * 为什么这个测试比别的测试都重要：WOL 是**纯 UDP 广播**，电脑没醒不会有任何报错，
 * 只会「没反应」。包长对、内容错一位，现象和「网线没插」完全一样，人眼无法分辨。
 * 所以这里不依赖 `WolSender` 内部实现，而是把 102 个字节**手工再排一遍**去比对：
 *
 * ```
 * 下标 0   … 5     FF FF FF FF FF FF         ← 6 个 0xFF
 * 下标 6   … 11    01 23 45 67 89 AB         ← 第 1 遍 MAC
 * 下标 12  … 17    01 23 45 67 89 AB         ← 第 2 遍 MAC
 * …
 * 下标 96  … 101   01 23 45 67 89 AB         ← 第 16 遍 MAC
 * ```
 *
 * 用例（对应任务书要求的前四个）：
 * 1. [packetIsExactlyOneHundredTwoBytes] 包长恰好 102；
 * 2. [firstSixBytesAreAllOnes] 前 6 字节全是 `0xFF`；
 * 3. [macIsRepeatedSixteenTimesInOrder] MAC 重复 16 次且顺序正确（三种写法必须等价）；
 * 4. [invalidMacThrowsWithChineseMessage] 非法 MAC 抛带中文说明的异常。
 *
 * 另加一个回归锁：[socketEnablesBroadcastBeforeSend] 保证 `SO_BROADCAST` 一直是开着的
 * （`FEASIBILITY.md` C-12：关掉它 Windows 会直接报 `WSAEACCES 10013`）。
 */
class WolSenderTest {

    /** 用例 1：包长恰好 102 字节。 */
    @Test
    fun packetIsExactlyOneHundredTwoBytes() {
        val packet = WolSender.buildMagicPacket(MAC_TEXT)

        // 102 = 6（包头）+ 6 × 16（MAC 重复 16 遍）。7×16=112 或 6+15×6=96 都是常见错法，
        // 所以「恰好等于」比「不小于」更严格。
        assertEquals("魔术包必须恰好 102 字节", 102, packet.size)
        assertEquals("102 必须由 6 + 6×16 算出来", 102, WolSender.PACKET_BYTES)
    }

    /** 用例 2：前 6 个字节全是 0xFF。 */
    @Test
    fun firstSixBytesAreAllOnes() {
        val packet = WolSender.buildMagicPacket(MAC_TEXT)

        // 逐字节断言，而不是只看第一个：少填一个 0xFF 网卡同样不认。
        for (index in 0 until 6) {
            assertEquals(
                "第 ${index + 1} 个字节必须是 0xFF，实际是 0x${(packet[index].toInt() and 0xFF).toString(16)}",
                0xFF,
                packet[index].toInt() and 0xFF
            )
        }
        assertArrayEquals(
            "前 6 字节整体应为 FF FF FF FF FF FF",
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            packet.copyOfRange(0, 6)
        )
    }

    /** 用例 3：MAC 重复 16 次、顺序正确；四种写法（含小写）必须得到同一份字节。 */
    @Test
    fun macIsRepeatedSixteenTimesInOrder() {
        val packet = WolSender.buildMagicPacket(MAC_TEXT)

        // 期望的 MAC：01 23 45 67 89 AB —— 故意选每个字节都不相同，顺序错了立刻能看出来
        val expectedMac = byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte())

        // (1) 逐遍比对：第 n 遍必须从 6 + n×6 开始，且 6 个字节与 MAC 完全一致
        for (repeat in 0 until 16) {
            val offset = 6 + repeat * 6
            assertArrayEquals(
                "第 ${repeat + 1} 遍 MAC 应从第 $offset 字节开始且顺序不变",
                expectedMac,
                packet.copyOfRange(offset, offset + 6)
            )
        }

        // (2) 整体比对：把整包转成十六进制，跟手写的期望值逐字比对。
        //     这一步能抓到「重复次数对但中间混进别的字节」这类逐遍比对看不见的错误。
        assertEquals("102 字节的完整十六进制内容不对", EXPECTED_HEX, packet.toHex())

        // (3) 三种写法（外加小写）必须构出完全相同的包，否则「支持三种写法」就是空话
        assertArrayEquals("横杠写法应等价", packet, WolSender.buildMagicPacket("01-23-45-67-89-AB"))
        assertArrayEquals("无分隔符写法应等价", packet, WolSender.buildMagicPacket("0123456789AB"))
        assertArrayEquals("小写写法应等价", packet, WolSender.buildMagicPacket("01:23:45:67:89:ab"))
        assertArrayEquals("前后空格应被忽略", packet, WolSender.buildMagicPacket("  01:23:45:67:89:AB  "))
    }

    /** 用例 4：非法 MAC（长度不对、含非十六进制字符等）必须抛异常，且消息是中文说明。 */
    @Test
    fun invalidMacThrowsWithChineseMessage() {
        val invalidMacs = listOf(
            "",                      // 空串
            "AA:BB:CC:DD:EE",        // 只有 5 段 → 长度不对
            "AA:BB:CC:DD:EE:FF:00",  // 7 段 → 长度不对
            "AABBCCDDEEFF00",        // 14 位 → 长度不对
            "AA:BB:CC:DD:EE:GG",     // G 不是十六进制字符
            "AA:BB:CC:DD:EE:F",      // 最后一段只有 1 位
            "AA:BB-CC:DD:EE:FF",     // 分隔符混用
            "GG:HH:II:JJ:KK:LL",     // 全不是十六进制
            "AA BB CC DD EE FF"      // 空格分隔：三种写法之外的第四种，不收
        )

        for (mac in invalidMacs) {
            val error = assertThrows(
                "非法 MAC「$mac」必须抛异常",
                IllegalArgumentException::class.java
            ) { WolSender.buildMagicPacket(mac) }

            val message = error.message.orEmpty()
            assertTrue("异常里要写清是 MAC 的问题，实际：$message", message.contains("MAC"))
            assertTrue("异常消息必须是中文说明，实际：$message", message.containsChinese())
        }

        // 端口非法也要给中文说明（防止界面拿到的是一句英文 NPE）
        val portError = assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { WolSender.wake(MAC_TEXT, "192.168.1.255", port = 0) }
        }
        assertTrue("端口非法的消息必须是中文", portError.message.orEmpty().containsChinese())
    }

    /**
     * 回归锁： [WolSender.newBroadcastSocket] 建出来的 socket 必须是「允许广播」的。
     *
     * 这条不是任务书要求的那四条之一，但它锁的是硬性要求 2（必须开 SO_BROADCAST）。
     * 单测里不真发广播包（会打扰同网段的电脑），只检查这个开关。
     */
    @Test
    fun socketEnablesBroadcastBeforeSend() {
        WolSender.newBroadcastSocket().use { socket ->
            assertTrue("socket.broadcast 必须是 true（= setsockopt(SO_BROADCAST,1)）", socket.broadcast)
        }
    }

    /**
     * 完整的 102 字节期望值，**逐字写出来**（不是用循环算出来的）。
     *
     * 这样任何人改动 `buildMagicPacket` 里的一个字节，这个常量就会和实际值对不上，测试立刻红。
     * 结构：`FFFFFFFFFFFF` + `0123456789AB` × 16。
     */
    private val EXPECTED_HEX: String =
        "FFFFFFFFFFFF" +          // 6 个 0xFF 包头
            "0123456789AB" +      // 第 1 遍 MAC
            "0123456789AB" +      // 第 2 遍
            "0123456789AB" +      // 第 3 遍
            "0123456789AB" +      // 第 4 遍
            "0123456789AB" +      // 第 5 遍
            "0123456789AB" +      // 第 6 遍
            "0123456789AB" +      // 第 7 遍
            "0123456789AB" +      // 第 8 遍
            "0123456789AB" +      // 第 9 遍
            "0123456789AB" +      // 第 10 遍
            "0123456789AB" +      // 第 11 遍
            "0123456789AB" +      // 第 12 遍
            "0123456789AB" +      // 第 13 遍
            "0123456789AB" +      // 第 14 遍
            "0123456789AB" +      // 第 15 遍
            "0123456789AB"        // 第 16 遍

    companion object {
        /** 测试用的 MAC：每个字节都不同，重复顺序错了肉眼一看就知道。 */
        private const val MAC_TEXT = "01:23:45:67:89:AB"

        /** 把字节数组转成大写十六进制字符串，方便「整体逐字比对」。 */
        private fun ByteArray.toHex(): String = joinToString(separator = "") { byte ->
            "%02X".format(byte.toInt() and 0xFF)
        }

        /** 是否含中文字符（用来断言错误消息是给用户看的中文，而不是英文堆栈）。 */
        private fun String.containsChinese(): Boolean = any { it.code in 0x4E00..0x9FFF }
    }
}
