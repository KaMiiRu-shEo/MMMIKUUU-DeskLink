package com.mmmikuuu.desklink.core

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * 魔术包（Magic Packet）发送器（《任务书.md》§8.3、`FEASIBILITY.md` C-12）。
 *
 * 这个文件只干一件事：把一串 MAC 地址变成 **102 个字节**，用 UDP 广播出去。
 *
 * ### 102 字节是怎么排的
 * ```
 * 下标 0   … 5     6 个 0xFF            ← 网卡靠这 6 个字节认出「这是魔术包」
 * 下标 6   … 101   MAC 原样重复 16 遍   ← 6 × 16 = 96 字节
 * 合计             6 + 96 = 102 字节
 * ```
 * 字节错一位，网卡就不认、电脑就永远不醒，而且**不会报任何错**。
 * 所以字节构造被单独抽成 [buildMagicPacket] 这个纯函数，由 `WolSenderTest` 逐字节锁死。
 *
 * ### 为什么必须 setsockopt(SO_BROADCAST, 1)
 * 往广播地址（如 `192.168.1.255`）发包时，操作系统要求 socket 显式声明「我要广播」。
 * 不声明的话 Windows 上 `sendto` 直接返回 `WSAEACCES 10013`（权限不足），
 * 一个字节都发不出去，而且看起来像防火墙问题。Kotlin 里的写法就是
 * `socket.broadcast = true`，见 [newBroadcastSocket]。
 */
object WolSender {

    /** 日志 tag：`adb logcat -s WolSender`。 */
    const val TAG: String = "WolSender"

    /** 包头长度：6 个 0xFF。 */
    const val MAGIC_HEADER_BYTES: Int = 6

    /** MAC 重复次数：16 遍。 */
    const val MAC_REPEAT: Int = 16

    /** 一个 MAC 占几个字节。 */
    const val MAC_BYTES: Int = 6

    /** 魔术包总长 = 6 + 6 × 16 = 102（任务书 §8.3 写死的数字）。 */
    const val PACKET_BYTES: Int = MAGIC_HEADER_BYTES + MAC_BYTES * MAC_REPEAT

    /** WOL 标准端口（UDP）。 */
    const val DEFAULT_PORT: Int = 9

    /** 包头填充值：0xFF（写成 `0xFF.toByte()` 是因为 Kotlin 的 Byte 是有符号的）。 */
    private val MAGIC_FILL: Byte = 0xFF.toByte()

    /** MAC 写法一：`AA:BB:CC:DD:EE:FF`。 */
    private val MAC_COLON_PATTERN = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

    /** MAC 写法二：`AA-BB-CC-DD-EE-FF`。 */
    private val MAC_DASH_PATTERN = Regex("^([0-9A-Fa-f]{2}-){5}[0-9A-Fa-f]{2}$")

    /** MAC 写法三：`AABBCCDDEEFF`（没有分隔符）。 */
    private val MAC_PLAIN_PATTERN = Regex("^[0-9A-Fa-f]{12}$")

    /** 广播地址只接受点分十进制的 IPv4，避免把主机名丢进 getByName 触发 DNS 查询。 */
    private val IPV4_PATTERN = Regex(
        "^((25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])$"
    )

    /**
     * 发一个魔术包把电脑叫醒。
     *
     * **一次只发一包**：不重发、不「发三次保险一点」——那种做法只会掩盖真正的配置问题
     * （端口错、广播地址错、MAC 写错），而且会让「到底哪一包叫醒的」永远说不清。
     * 如果叫不醒，由调用方在 60 秒后给出结论（见 [PortProbe] / `WakeController`）。
     *
     * 线程约定：字节构造（纯 CPU 计算）可以在调用线程做，**所有碰网络的操作都在
     * `Dispatchers.IO` 上**，主线程不会因为一次 UDP 发送卡住。
     *
     * @param mac MAC 地址，支持 `AA:BB:CC:DD:EE:FF`、`AA-BB-CC-DD-EE-FF`、`AABBCCDDEEFF`
     *            （大小写不限，前后空格自动去掉）
     * @param broadcast 广播地址，例如 `192.168.1.255`；**必须是本网段的广播地址**
     * @param port UDP 端口，WOL 标准是 9
     * @throws IllegalArgumentException MAC / 广播地址 / 端口不合法时抛出，消息是中文，可直接显示给用户
     */
    suspend fun wake(mac: String, broadcast: String, port: Int = DEFAULT_PORT) {
        // 1) 先把 102 个字节构造出来。MAC 非法会在这一行就抛异常（中文说明），
        //    此时一个网络包都还没发出去，用户看到的错误也最准确。
        val packet = buildMagicPacket(mac)
        requireValidPort(port)

        // 2) 所有网络动作（解析广播地址、建 socket、send）都在 IO 线程上做
        withContext(Dispatchers.IO) {
            val address = parseBroadcastAddress(broadcast)
            // 3) SO_BROADCAST 必须在 send 之前设置，见类注释
            newBroadcastSocket().use { socket ->
                socket.send(DatagramPacket(packet, packet.size, address, port))
            }
        }

        Log.i(TAG, "魔术包已发出：$PACKET_BYTES 字节 → $broadcast:$port（MAC=${mac.trim()}）")
    }

    /**
     * 把 MAC 字符串构造成完整的 102 字节魔术包。
     *
     * 这是整个唤醒链路里最不能出错的一段，被单元测试逐字节锁死：
     * 1. 前 [MAGIC_HEADER_BYTES] 个字节全部填 `0xFF`；
     * 2. 从第 7 个字节开始，把 MAC 的 6 个字节**原样重复 [MAC_REPEAT] 遍**，顺序不能乱；
     * 3. 结果长度必须恰好是 [PACKET_BYTES]（102）。
     *
     * @throws IllegalArgumentException MAC 不合法（长度不对、含非十六进制字符等）
     */
    fun buildMagicPacket(mac: String): ByteArray {
        val macBytes = parseMac(mac)
        val packet = ByteArray(PACKET_BYTES)

        // 第 1 段：6 个 0xFF
        for (index in 0 until MAGIC_HEADER_BYTES) {
            packet[index] = MAGIC_FILL
        }

        // 第 2 段：MAC 原样重复 16 遍（每遍 6 字节，排在包头之后）
        for (repeat in 0 until MAC_REPEAT) {
            val offset = MAGIC_HEADER_BYTES + repeat * MAC_BYTES
            for (byteIndex in 0 until MAC_BYTES) {
                packet[offset + byteIndex] = macBytes[byteIndex]
            }
        }
        return packet
    }

    /**
     * 把 MAC 字符串解析成 6 个字节。
     *
     * 三种写法都收：`AA:BB:CC:DD:EE:FF`、`AA-BB-CC-DD-EE-FF`、`AABBCCDDEEFF`；
     * 大小写不敏感，前后空格会被去掉。
     *
     * @throws IllegalArgumentException 空串、长度不对、含非十六进制字符、分隔符混用（如 `AA:BB-CC:...`）
     */
    fun parseMac(mac: String): ByteArray {
        val raw = mac.trim()
        if (raw.isEmpty()) {
            throw IllegalArgumentException(
                "MAC 地址不能为空：应形如 AA:BB:CC:DD:EE:FF（也可以写 AA-BB-CC-DD-EE-FF 或 AABBCCDDEEFF）"
            )
        }

        val matched = MAC_COLON_PATTERN.matches(raw) ||
            MAC_DASH_PATTERN.matches(raw) ||
            MAC_PLAIN_PATTERN.matches(raw)
        if (!matched) {
            // 一条消息里同时说清「哪里错」和「正确写法」，界面可以直接显示
            throw IllegalArgumentException(
                "MAC 地址「$raw」不合法：必须是 6 段十六进制（0-9、A-F），" +
                    "支持 AA:BB:CC:DD:EE:FF、AA-BB-CC-DD-EE-FF、AABBCCDDEEFF 三种写法"
            )
        }

        // 三种写法剥掉分隔符后都是 12 个十六进制字符，两位一个字节
        val hex = raw.replace(":", "").replace("-", "")
        return ByteArray(MAC_BYTES) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    /**
     * 建一个「允许广播」的 UDP socket。
     *
     * `broadcast = true` 就是 `setsockopt(SO_BROADCAST, 1)`（`FEASIBILITY.md` C-12 的红线）。
     * 单独抽成一个函数，一是让 [wake] 只有一个发送路径，二是让单元测试能直接断言
     * 「这个 socket 确实是开着广播的」，防止以后被人顺手改成单播。
     */
    fun newBroadcastSocket(): DatagramSocket = DatagramSocket().apply {
        broadcast = true
    }

    /** 校验端口：UDP 端口只能是 1–65535。 */
    private fun requireValidPort(port: Int) {
        if (port !in 1..65535) {
            throw IllegalArgumentException("WOL 端口「$port」不合法：必须是 1–65535 之间的整数（标准端口是 9）")
        }
    }

    /**
     * 校验并解析广播地址。
     *
     * 只接受点分十进制 IPv4：这里故意不解析主机名，免得 `getByName` 悄悄做一次 DNS 查询
     * 把「地址写错」变成「等 5 秒然后超时」。
     */
    private fun parseBroadcastAddress(broadcast: String): InetAddress {
        val trimmed = broadcast.trim()
        if (!IPV4_PATTERN.matches(trimmed)) {
            throw IllegalArgumentException(
                "广播地址「$broadcast」不合法：应形如 192.168.1.255（四段十进制，每段 0–255）；" +
                    "不知道就按电脑 IP 的前三段 + .255 填"
            )
        }
        return InetAddress.getByName(trimmed)
    }
}
