package com.mmmikuuu.desklink.ui.qr

/**
 * 一张二维码里能导入的全部信息。
 *
 * 这个类刻意不依赖 Android（不 import android.*），原因有两个：
 * 1. 它要能在普通 JVM 单测里跑，不需要真机或 Robolectric；
 * 2. 解析规则与界面、相机完全解耦，扫到的内容能不能用只由 [parse] 决定。
 *
 * **安全约束**：[token] 是敏感信息，任何日志、提示、异常消息里都不许出现它的值；
 * 需要排查时只能打 host 与 port（见 QrScanner / SettingsActivity 的日志）。
 */
data class ConnectPayload(
    val host: String,
    val port: Int,
    val token: String
)

/**
 * 连接码解析失败时抛出的异常。
 *
 * 用异常而不是「返回 null」：失败时必须带一句能直接显示给用户的中文原因，
 * 例如「不是 DeskLink 的连接码」「端口必须在 1–65535 之间」。
 * 异常消息里只描述**哪一项**不合法，绝不回显原始二维码内容（可能含 token）。
 */
class QrPayloadException(message: String) : IllegalArgumentException(message)

/**
 * DeskLink 连接码的纯逻辑解析器。
 *
 * 电脑端生成的格式固定为：
 * ```
 * desklink://connect?host=192.168.1.2&port=8765&token=<32位>
 * ```
 *
 * 规则（任务 33 第 2 条）：
 * - 只接受 `desklink://connect?` 开头，且 `connect` 后面必须是 `?`；
 * - host 非空，必须是合法主机名或 IPv4；
 * - port 1–65535 的十进制整数；
 * - token 匹配 `^[A-Za-z0-9_-]{8,64}$`；
 * - 任何一项不合法都返回 `Result.failure` 并带中文原因，**不做任何部分接受**。
 *
 * 为什么不用 `android.net.Uri`：那是 Android 类，JVM 单测跑不了；
 * 同时手工解析可以精确控制「第几项错了」，给出的原因比笼统的「格式错误」有用。
 */
object QrPayload {

    /** 连接码前缀。注意 `connect` 后面必须紧跟 `?`，防止 `desklink://connectx` 冒充。 */
    private const val PREFIX: String = "desklink://connect"

    /** token 白名单：字母、数字、下划线、短横线，长度 8–64。 */
    private val TOKEN_PATTERN = Regex("^[A-Za-z0-9_-]{8,64}$")

    /** 主机名单个标签：字母/数字开头结尾，中间可带短横线，最长 63。 */
    private val HOST_LABEL_PATTERN = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")

    /** 端口合法范围，与 [com.mmmikuuu.desklink.net.ConnectionConfig] 保持一致。 */
    private const val MIN_PORT: Int = 1
    private const val MAX_PORT: Int = 65535

    /**
     * 解析一张二维码的原始文本。
     *
     * @param raw 扫码器解出来的原始字符串（不预设它一定是 Desklink 格式）
     * @return 成功 = 三项都合法；失败 = 带中文原因的 [QrPayloadException]
     */
    fun parse(raw: String): Result<ConnectPayload> {
        val text = raw.trim()
        if (text.isEmpty()) {
            return failure("二维码内容是空的")
        }

        // ① 先卡 scheme：不是 DeskLink 的连接码，后面什么都不用解析
        if (!text.startsWith(PREFIX)) {
            return failure("不是 DeskLink 的连接码")
        }
        val rest = text.substring(PREFIX.length)
        if (rest.isNotEmpty() && !rest.startsWith("?")) {
            // 例如 desklink://connect/、desklink://connectx —— 都算 scheme 不对
            return failure("不是 DeskLink 的连接码")
        }
        val query = if (rest.startsWith("?")) rest.substring(1) else ""

        // ② 解析 query：允许任意顺序、允许出现未知参数（忽略），重复键以最后一次为准
        val params = HashMap<String, String>()
        if (query.isNotEmpty()) {
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val index = pair.indexOf('=')
                val key = if (index < 0) pair else pair.substring(0, index)
                val value = if (index < 0) "" else pair.substring(index + 1)
                if (key.isNotEmpty()) {
                    params[key] = value
                }
            }
        }

        // ③ host：缺失、空串、格式不合法分别给不同的中文原因
        val hostRaw = params["host"]
        if (hostRaw.isNullOrBlank()) {
            return failure("连接码缺少 host")
        }
        val host = hostRaw.trim()
        if (!isValidHost(host)) {
            return failure("host 不是合法的主机名或 IPv4 地址")
        }

        // ④ port：先确认是纯数字，再看范围；两种情况分开说，用户才知道该改什么
        val portRaw = params["port"]
        if (portRaw.isNullOrBlank()) {
            return failure("连接码缺少 port")
        }
        val portText = portRaw.trim()
        if (!portText.all { it in '0'..'9' }) {
            return failure("端口必须是 1–65535 的整数")
        }
        val portValue = portText.toIntOrNull()
        if (portValue == null || portValue !in MIN_PORT..MAX_PORT) {
            return failure("端口必须在 1–65535 之间")
        }

        // ⑤ token：缺失与「含非法字符」分开说；token 本身绝不写进异常消息
        val tokenRaw = params["token"]
        if (tokenRaw.isNullOrEmpty()) {
            return failure("连接码缺少 token")
        }
        val token = tokenRaw.trim()
        if (token.isEmpty()) {
            return failure("连接码缺少 token")
        }
        if (!TOKEN_PATTERN.matches(token)) {
            return failure("token 只能包含字母、数字、下划线和短横线，长度 8–64 位")
        }

        // 三项全部校验通过后才构造返回值：调用方拿到 Result.success 时无需再校验
        return Result.success(ConnectPayload(host = host, port = portValue, token = token))
    }

    /**
     * host 是否合法：先尝试 IPv4，再按主机名规则检查。
     *
     * 为什么「四段全数字」时不再退回主机名：`999.1.1.1` 看起来像 IP，
     * 当主机名接受只会把错误拖到连接阶段；这里直接判不合法，提示更早、更准确。
     */
    private fun isValidHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        // 去掉首尾空白后不允许再有空白、斜杠、冒号、方括号等分隔符
        if (host.any { it.isWhitespace() || it == '/' || it == ':' || it == '[' || it == ']' }) {
            return false
        }
        if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return false

        val labels = host.split('.')
        if (labels.size == 4 && labels.all { label -> label.isNotEmpty() && label.all { it in '0'..'9' } }) {
            return isValidIpv4(labels)
        }

        // 主机名：总长 ≤253，每个标签 1–63，字母/数字/-，不以 - 开头或结尾
        if (labels.any { !HOST_LABEL_PATTERN.matches(it) }) return false
        return true
    }

    /** 四段十进制 IPv4；拒绝前导零（`192.168.001.2` 在不同系统里可能被当八进制）。 */
    private fun isValidIpv4(labels: List<String>): Boolean {
        for (label in labels) {
            if (label.length !in 1..3) return false
            if (label.length > 1 && label.startsWith('0')) return false
            val value = label.toIntOrNull() ?: return false
            if (value !in 0..255) return false
        }
        return true
    }

    /** 统一构造失败结果，避免调用方拿到没有原因的空异常。 */
    private fun failure(message: String): Result<ConnectPayload> =
        Result.failure(QrPayloadException(message))
}
