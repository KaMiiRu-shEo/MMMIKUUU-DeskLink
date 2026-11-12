package com.mmmikuuu.desklink.core

import android.util.Log
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.net.Protocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.time.Duration

/**
 * 就绪探针：反复尝试 TCP 连接 `host:port`，通了就说明电脑开机完成
 * （《任务书.md》§8.4、`PLAN.md` §6.3 的 `WOL_PROBE`）。
 *
 * ### 三个时间参数（全部来自 `Protocol.kt`，不许在别处写魔法数）
 * - 单次连接超时 **1500ms**：[Protocol.WOL_PROBE_TIMEOUT]
 * - 两次探测的间隔 **2s**：[Protocol.WOL_PROBE_INTERVAL]
 * - 总时长 **60s**：[Protocol.WOL_PROBE_TOTAL]
 *
 * ### 60 秒是真的会停（省电红线）
 * 整个循环被 [withTimeoutOrNull] 包住：到 60 秒整，协程被取消，循环结束、函数返回 `false`。
 * 不存在「一直轮询下去」的分支，也不需要调用方自己掐表。
 * `PortProbeTest` 用虚拟时间证明「60 秒整停、之后一次都不再探」。
 *
 * ### 可取消
 * [cancel] 会立刻取消内部协程，[waitReady] 随即返回 `false`（[isCancelled] 为 `true`）。
 * 正在阻塞的 TCP 连接也会被关 socket 打断，不会拖满 1500ms。
 *
 * ### 不刷屏
 * 每次探测**只**往 `DebugBus` 写一条事件（Debug 关闭时连对象都不会构造），
 * 不打 `Log` 刷 logcat，也不直接改界面 —— 界面通过 [onAttempt] 拿到「第几次探测」自己更新一行字。
 *
 * @param attemptTimeout 单次连接超时
 * @param interval 两次探测之间的等待
 * @param total 一次唤醒最多等多久
 * @param onAttempt 每次探测开始时回调一次，参数是「第几次」（从 1 开始）
 * @param connect 真正做一次 TCP 连接；单测里换成假实现，避免真的连网
 */
class PortProbe(
    private val attemptTimeout: Duration = Protocol.WOL_PROBE_TIMEOUT,
    private val interval: Duration = Protocol.WOL_PROBE_INTERVAL,
    private val total: Duration = Protocol.WOL_PROBE_TOTAL,
    private val onAttempt: (Int) -> Unit = {},
    private val connect: suspend (host: String, port: Int, timeoutMs: Int) -> Boolean = { host, port, timeoutMs ->
        tcpConnectOnce(host, port, timeoutMs)
    }
) {

    /** 正在执行 [waitReady] 的协程；[cancel] 靠它立刻中断。 */
    @Volatile
    private var worker: Job? = null

    /** 是否被 [cancel] 主动取消过（调用方据此区分「超时」与「用户取消」）。 */
    @Volatile
    var isCancelled: Boolean = false
        private set

    /** 本次等待一共探测了几次；超时或成功后都不再变化（报告里用来给「探测次数上限」举证）。 */
    @Volatile
    var attempts: Int = 0
        private set

    /**
     * 等电脑就绪：TCP 连上 `host:port` 就返回 `true`，否则最多等 [total] 后返回 `false`。
     *
     * 本函数不抛网络异常，所有连接失败都只是「还没就绪」。
     */
    suspend fun waitReady(host: String, port: Int): Boolean {
        val targetHost = host.trim()
        // 参数不合法时直接给结论，不要白白等满 60 秒
        if (targetHost.isEmpty() || port !in 1..65535) {
            DebugBus.emit {
                DebugEvent.Error(TAG, "探测参数不合法，直接返回未就绪：host=「$host」port=$port")
            }
            return false
        }

        isCancelled = false
        attempts = 0
        Log.i(
            TAG,
            "开始探测 $targetHost:$port（单次 ${attemptTimeout.inWholeMilliseconds}ms、" +
                "间隔 ${interval.inWholeMilliseconds}ms、总时长 ${total.inWholeMilliseconds}ms）"
        )

        val ready = coroutineScope {
            // 单独起一个子协程：cancel() 只取消它，不会把调用方（界面的协程）一起带走
            val probeJob = async { probeLoop(targetHost, port) }
            worker = probeJob
            try {
                probeJob.await()
            } catch (e: CancellationException) {
                // 只有两种可能：cancel() 取消了 probeJob（此时调用方的协程还活着），
                // 或者调用方自己被取消了（下面 coroutineScope 会把取消继续抛出去）。
                false
            } finally {
                worker = null
            }
        }

        val conclusion = when {
            ready -> "已就绪"
            isCancelled -> "被取消"
            else -> "60 秒到，未就绪"
        }
        Log.i(TAG, "探测结束：$conclusion（共探测 $attempts 次）")
        return ready
    }

    /**
     * 立刻中断等待：[waitReady] 会在几毫秒内返回 `false`。
     *
     * 允许从任意线程调用（界面按钮、服务销毁都可以），所以只做「取消协程」这一件事，不阻塞。
     */
    fun cancel() {
        if (isCancelled) return
        isCancelled = true
        Log.i(TAG, "收到取消请求，立刻停止探测")
        worker?.cancel()
    }

    /**
     * 探测主循环：探一次 → 不通就等 2 秒 → 再来，直到通 or 总时长用完。
     *
     * [withTimeoutOrNull] 是「60 秒真的会停」的唯一保证：时间一到整个块被取消，
     * 返回 null，外面翻译成 `false`。循环里没有别的出口。
     */
    private suspend fun probeLoop(host: String, port: Int): Boolean {
        val timeoutMs = attemptTimeout.inWholeMilliseconds.toInt()
        val result = withTimeoutOrNull(total.inWholeMilliseconds) {
            while (currentCoroutineContext().isActive) {
                attempts += 1
                val attempt = attempts
                // 先通知界面「第 N 次探测」——界面只改一行文字，不弹窗、不 Toast
                onAttempt(attempt)

                if (connect(host, port, timeoutMs)) {
                    return@withTimeoutOrNull true
                }

                // 每次尝试只写一条 DebugBus；Debug 关闭时 lambda 不会执行，零分配
                DebugBus.emit {
                    DebugEvent.Error(
                        TAG,
                        "第 $attempt 次探测 $host:$port 未就绪，" +
                            "${interval.inWholeMilliseconds}ms 后再试"
                    )
                }
                delay(interval)
            }
            false
        }
        return result ?: false
    }

    companion object {
        /** 日志 tag：`adb logcat -s PortProbe`。 */
        const val TAG: String = "PortProbe"

        /**
         * 真正连一次 TCP。
         *
         * - [Socket.connect] 自带超时参数，1500ms 后自己抛 `SocketTimeoutException`，不用再包一层；
         * - 取消时主动关 socket（`invokeOnCompletion`），让阻塞中的 connect 立刻抛异常返回，
         *   这样 [PortProbe.cancel] 才是「立刻」而不是「最多等 1500ms」；
         * - 任何失败都返回 `false`，不向上抛。
         */
        private suspend fun tcpConnectOnce(host: String, port: Int, timeoutMs: Int): Boolean =
            withContext(Dispatchers.IO) {
                val socket = Socket()
                val job = currentCoroutineContext()[Job]
                val closeOnCancel = job?.invokeOnCompletion {
                    runCatching { socket.close() }
                }
                try {
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    true
                } catch (e: IOException) {
                    false
                } catch (e: SecurityException) {
                    // 极少数 ROM 会因权限策略拒绝 socket；同样只是「没就绪」
                    false
                } finally {
                    closeOnCancel?.dispose()
                    runCatching { socket.close() }
                }
            }
    }
}
