package com.mmmikuuu.desklink.net

/**
 * 一次连接需要的全部参数（从 `AppSettings` 里抽出来的最小集合）。
 *
 * 单独抽出来是为了让 [WsClient] / [StatusPoller] 不依赖 `data` 包：
 * 换配置以后谁也不需要知道 DataStore 长什么样。
 *
 * @param host 电脑 IP（已 trim，不含端口）
 * @param port WS 端口，默认 8765
 * @param token 握手 token；**允许为空**（§6.2：token 为空时仍发送空 Bearer）
 * @param logWsMessages 是否把每一帧原始 JSON 写进 `DebugBus`（受 Debug 总开关与子开关双重约束）
 */
data class ConnectionConfig(
    val host: String,
    val port: Int,
    val token: String = "",
    val logWsMessages: Boolean = false
) {

    /**
     * 配置是否够连：host 不能是空白，端口必须在 1–65535。
     *
     * token 为空**不算**配置不全 —— 电脑端允许不校验 token（仅限局域网调试）。
     */
    val isComplete: Boolean
        get() = host.isNotBlank() && port in MIN_PORT..MAX_PORT

    /** WebSocket 地址，形如 `ws://192.168.1.2:8765/ws`。 */
    val wsUrl: String
        get() = "ws://$host:$port${Protocol.WS_PATH}"

    /** 状态轮询地址，形如 `http://192.168.1.2:8765/status`。 */
    val statusUrl: String
        get() = "http://$host:$port${Protocol.STATUS_PATH}"

    companion object {
        /** 合法端口下界。 */
        const val MIN_PORT: Int = 1

        /** 合法端口上界。 */
        const val MAX_PORT: Int = 65535
    }
}
