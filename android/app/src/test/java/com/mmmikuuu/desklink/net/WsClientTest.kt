package com.mmmikuuu.desklink.net

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Protocol as OkHttpProtocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `WsClient` 的三个契约测试（任务 05 第 7 条）。
 *
 * 这里用「本地假 WS」而不是 MockWebServer：
 * - 判 8 秒死靠的是协程 `delay`，用 `runTest` 的虚拟时间可以在毫秒内跑完 8 秒，
 *   换成真 socket 就得真的等 8 秒，而且时序不稳定；
 * - 假 WS 还能顺手断言「握手头确实带了 Bearer」（`PLAN.md` §6.2）。
 *
 * 三个用例：
 * 1. 未知 `type` 不崩、状态不变（并且后面的帧还能正常解析，证明会话没死）；
 * 2. `hello` 能正确解析出 `pcName`；
 * 3. 8 秒没有任何入站帧 → 判定 `Offline`（7.999 秒时仍为在线）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WsClientTest {

    /** 每个用例前清空性能读数：PerfState 是进程级单例，不清理会让用例互相影响。 */
    @Before
    fun resetPerfState() {
        PerfState.clear()
    }

    /** 被测用的连接参数；token 故意给一个能看出差别的值。 */
    private fun config(): ConnectionConfig = ConnectionConfig(
        host = "192.168.1.2",
        port = 8765,
        token = "secret-token"
    )

    /** 用例 1：未知 type 静默忽略，不崩、状态不变、会话仍然活着。 */
    @Test
    fun unknownTypeIsIgnoredAndLinkStaysOpen() = runTest {
        val server = FakeWsServer()
        val client = WsClient(config(), backgroundScope, server.factory)
        client.start()
        runCurrent()

        val socket = server.last
        socket.open()
        runCurrent()
        assertEquals("握手成功后应进入 Open", WsLinkState.Open, client.link.value)

        // 协议里没有的类型：电脑端与手机端都要求静默忽略（§6.1）
        socket.receive("""{"type":"noSuchType","ts":1,"data":{"foo":"bar"}}""")
        runCurrent()
        assertEquals("未知 type 不许改状态", WsLinkState.Open, client.link.value)
        assertEquals("未知 type 不许改电脑名", "", client.pcName.value)

        // 再收一帧正常 hello：能解析说明会话没有被上一帧搞崩
        socket.receive("""{"type":"hello","ts":2,"data":{"agentVersion":"1.0","pcName":"存活证明"}}""")
        runCurrent()
        assertEquals("存活证明", client.pcName.value)
    }

    /** 用例 2：hello 里的 pcName 能正确解析，并且握手头带 Bearer。 */
    @Test
    fun helloFrameUpdatesPcName() = runTest {
        val server = FakeWsServer()
        val client = WsClient(config(), backgroundScope, server.factory)
        client.start()
        runCurrent()

        server.last.open()
        runCurrent()

        server.last.receive(
            """{"type":"hello","ts":1699999999999,"data":{"agentVersion":"1.0","pcName":"书房的台式机"}}"""
        )
        runCurrent()

        assertEquals("书房的台式机", client.pcName.value)
        // §6.2：握手必须带 Authorization: Bearer <token>
        assertEquals(
            "Bearer secret-token",
            server.requests.last().header(Protocol.AUTH_HEADER)
        )
    }

    /** 用例 3：8 秒没有任何入站帧 → Offline；不足 8 秒不许误判。 */
    @Test
    fun noInboundFrameForEightSecondsBecomesOffline() = runTest {
        val server = FakeWsServer()
        val client = WsClient(config(), backgroundScope, server.factory)
        client.start()
        runCurrent()

        val socket = server.last
        socket.open()
        socket.receive("""{"type":"hello","ts":1,"data":{"agentVersion":"1.0","pcName":"PC-A"}}""")
        socket.receive("""{"type":"power","ts":2,"data":{"state":"on"}}""")
        runCurrent()
        assertEquals(WsLinkState.Open, client.link.value)

        // 3 秒：手机必须已经发出协议 ping（F-03：不靠电脑端心跳保活）
        advanceTimeBy(Protocol.WS_PING_INTERVAL.inWholeMilliseconds)
        runCurrent()
        assertTrue(
            "3 秒内必须发出协议 ping，实际发出：${socket.sent}",
            socket.sent.any { it.contains("\"${Protocol.Msg.PING}\"") }
        )

        // 7.999 秒：还没到 8 秒，不许误判离线
        advanceTimeBy(Protocol.WS_DEAD_AFTER.inWholeMilliseconds - Protocol.WS_PING_INTERVAL.inWholeMilliseconds - 1)
        runCurrent()
        assertEquals(
            "不足 8 秒不许判离线",
            WsLinkState.Open,
            client.link.value
        )

        // 跨过 8 秒：判 Offline
        advanceTimeBy(2)
        runCurrent()
        assertEquals(
            "8 秒没有任何入站帧必须判离线",
            WsLinkState.Offline,
            client.link.value
        )
    }

    // ------------------------------------------------------------------
    // 任务 90JM：perf 帧不再丢弃
    // ------------------------------------------------------------------

    /**
     * 用例 4：收到 `perf` 帧 → 写进 [PerfState]（本任务的核心链路）。
     *
     * 这一条验的是「WsClient 的 PERF 分支真的接上了」，而不只是 PerfState 自己能解析 ——
     * 任务卡的起点正是 `Protocol.Msg.PERF -> Unit` 这一行把帧丢掉了。
     */
    @Test
    fun perfFrameUpdatesPerfState() = runTest {
        PerfState.clear()
        val server = FakeWsServer()
        val client = WsClient(config(), backgroundScope, server.factory)
        client.start()
        runCurrent()

        val socket = server.last
        socket.open()
        runCurrent()

        socket.receive(
            """{"type":"perf","ts":3,"data":{"metrics":{"cpu_usage":37.5,"cpu_temp":62,
               "gpu_usage":12.1,"gpu_temp":55,"fan_cpu":1200}}}"""
        )
        runCurrent()

        val snapshot = PerfState.snapshot.value
        assertTrue("收到 perf 帧后 PerfState 必须有值（不再是 Unit 丢弃）", snapshot != null)
        assertEquals(37.5, snapshot!!.cpuUsage!!, 0.0001)
        assertEquals(1200.0, snapshot.fanCpu!!, 0.0001)

        // 会话结束（stop → finally 里的清理）→ 读数必须清空
        client.stop()
        runCurrent()
        assertNull("断开后性能读数必须清空（界面显示 —）", PerfState.snapshot.value)
    }

    /** 用例 5：非法 perf 帧只记日志，链路照常（后面的帧还能解析）。 */
    @Test
    fun brokenPerfFrameDoesNotKillSession() = runTest {
        PerfState.clear()
        val server = FakeWsServer()
        val client = WsClient(config(), backgroundScope, server.factory)
        client.start()
        runCurrent()

        val socket = server.last
        socket.open()
        runCurrent()

        socket.receive("""{"type":"perf","data":{"metrics":""")
        runCurrent()
        assertEquals("非法帧不许改状态", WsLinkState.Open, client.link.value)
        assertNull("非法帧不许写读数", PerfState.snapshot.value)

        // 会话还活着：再来一帧好的照样能解析
        socket.receive("""{"type":"perf","data":{"metrics":{"cpu_usage":9.9}}}""")
        runCurrent()
        assertEquals(9.9, PerfState.snapshot.value!!.cpuUsage!!, 0.0001)
    }

    // ------------------------------------------------------------------
    // 本地假 WebSocket：只实现 WsClient 真正用到的部分
    // ------------------------------------------------------------------

    /** 记录造过的 socket 与握手请求，测试用来「手动」推帧。 */
    private class FakeWsServer {
        val sockets = mutableListOf<FakeWebSocket>()
        val requests = mutableListOf<Request>()

        val factory = WsSocketFactory { request, listener ->
            FakeWebSocket(request, listener).also {
                requests += request
                sockets += it
            }
        }

        val last: FakeWebSocket
            get() = sockets.last()
    }

    /**
     * 假 WebSocket：不会真的连网，帧由测试调用 [open] / [receive] 推进来。
     */
    private class FakeWebSocket(
        private val handshakeRequest: Request,
        private val listener: WebSocketListener
    ) : WebSocket {

        /** 手机发出去的每一帧原文，用来断言 ping 与 requestStatus。 */
        val sent = mutableListOf<String>()

        private var canceled = false

        override fun request(): Request = handshakeRequest

        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            if (canceled) return false
            sent += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = !canceled

        override fun close(code: Int, reason: String?): Boolean {
            listener.onClosed(this, code, reason.orEmpty())
            return true
        }

        override fun cancel() {
            canceled = true
        }

        /** 模拟电脑端接受握手。 */
        fun open() {
            listener.onOpen(this, switchingProtocolsResponse(handshakeRequest))
        }

        /** 模拟电脑端推来一帧文本。 */
        fun receive(text: String) {
            listener.onMessage(this, text)
        }
    }

    companion object {
        /** 造一个 101 Switching Protocols 响应，给 `onOpen` 用。 */
        private fun switchingProtocolsResponse(request: Request): Response = Response.Builder()
            .request(request)
            .protocol(OkHttpProtocol.HTTP_1_1)
            .code(101)
            .message("Switching Protocols")
            .build()
    }
}
