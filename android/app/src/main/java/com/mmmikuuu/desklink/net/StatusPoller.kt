package com.mmmikuuu.desklink.net

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * `/status` 轮询器（`PLAN.md` §6.3 `STATUS_POLL`，`任务书.md` §11.3）。
 *
 * 为什么要有它：WS 掉线时，手机没有任何办法知道电脑还开着没有。
 * 但 HTTP `GET /status` 也能问到同样的事，代价是每 2 秒一次请求 ——
 * 所以**只在「面板可见」或「WOL 等待中」时开**，页面一走就关，一帧都不多打。
 *
 * 退出是硬要求：条件不满足后 1 秒内必须停。这里靠两件事保证：
 * 1. [Job.cancelAndJoin] 真的等协程结束；
 * 2. HTTP 请求用 `enqueue` + `suspendCancellableCoroutine`，取消时立刻 `call.cancel()`，
 *    不会因为一次 3 秒的读超时把「停止」拖过 1 秒。
 *
 * 线程约定：轮询协程跑在传进来的 [scope] 上（生产环境是 `Dispatchers.IO`）。
 *
 * @param scope 跑轮询的作用域（必须可取消，且是 IO）
 * @param client 打 `/status` 的 OkHttpClient（超时已按 3 秒配好）
 * @param configProvider 每次请求前取一次当前连接参数；返回 null 或配置不全就不打
 * @param onResult `true`=电脑开着、`false`=电脑关着、`null`=这轮没问出结果（或已停止）
 */
class StatusPoller(
    private val scope: CoroutineScope,
    private val client: OkHttpClient,
    private val configProvider: () -> ConnectionConfig?,
    private val onResult: (Boolean?) -> Unit
) {

    private val mutex = Mutex()
    private var job: Job? = null
    private var panelVisible = false
    private var wolWaiting = false

    /** 当前是否正在轮询（报告与测试用来确认「真的停了」）。 */
    val isRunning: Boolean
        get() = job?.isActive == true

    /**
     * 面板可见性变化：可见就（在 WOL 没等待时）开始轮询，不可见就可能停掉。
     */
    suspend fun setPanelVisible(visible: Boolean) = mutex.withLock {
        panelVisible = visible
        reconcile()
    }

    /**
     * WOL 等待状态变化：唤醒电脑之后会持续轮询到端口通为止（任务 06 调用）。
     */
    suspend fun setWolWaiting(waiting: Boolean) = mutex.withLock {
        wolWaiting = waiting
        reconcile()
    }

    /**
     * 无条件停止：把两个开关都清掉并等协程真正结束。
     */
    suspend fun stop() = mutex.withLock {
        panelVisible = false
        wolWaiting = false
        stopLocked()
    }

    /** 按「面板可见 或 WOL 等待」决定该开还是该关。 */
    private suspend fun reconcile() {
        val shouldRun = (panelVisible || wolWaiting) &&
            configProvider()?.isComplete == true
        if (shouldRun) {
            startLocked()
        } else {
            stopLocked()
        }
    }

    private fun startLocked() {
        if (job?.isActive == true) return
        Log.i(TAG, "开始轮询 /status（间隔 ${Protocol.STATUS_POLL_INTERVAL.inWholeSeconds} 秒）")
        job = scope.launch { pollLoop() }
    }

    private suspend fun stopLocked() {
        val running = job ?: return
        running.cancelAndJoin()
        job = null
        // 停止后不能留着上一次的轮询结果，否则界面会以为「刚刚问过」
        onResult(null)
        Log.i(TAG, "已停止轮询 /status")
    }

    /**
     * 轮询主循环：立刻打一次，然后按 2 秒间隔继续。
     *
     * 配置在轮询期间被改掉（比如用户改了 IP）就直接退出，由上层重新决定还开不开。
     */
    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            val config = configProvider()
            if (config == null || !config.isComplete) {
                Log.i(TAG, "配置不完整，停止轮询")
                return
            }
            onResult(fetch(config))
            delay(Protocol.STATUS_POLL_INTERVAL)
        }
    }

    /**
     * 打一次 `/status`，返回电脑是否开着；任何失败都返回 null（不抛异常）。
     */
    private suspend fun fetch(config: ConnectionConfig): Boolean? {
        val request = Request.Builder()
            .url(config.statusUrl)
            .header(Protocol.AUTH_HEADER, Protocol.AUTH_HEADER_PREFIX + config.token)
            .build()
        val call = client.newCall(request)

        return suspendCancellableCoroutine { continuation ->
            // 取消 → 立刻掐断这次 HTTP，保证「面板不可见后 1 秒内停」真的成立
            continuation.invokeOnCancellation { call.cancel() }

            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        Log.d(TAG, "GET /status 失败：${e.message}")
                        continuation.resume(null)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val online = try {
                        response.use { resp ->
                            if (!resp.isSuccessful) {
                                Log.w(TAG, "GET /status 返回 HTTP ${resp.code}")
                                null
                            } else {
                                parseState(resp.body?.string().orEmpty())
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "读取 /status 响应失败", e)
                        null
                    }
                    if (continuation.isActive) {
                        continuation.resume(online)
                    }
                }
            })
        }
    }

    /**
     * 解析 `/status` 的响应体：`{ "state": "on"|"off", "agentVersion": "1.0" }`。
     *
     * 注意这是平铺在根上的（任务书 §5.4），不在 `data` 里，别套 §6.1 的信封。
     */
    private fun parseState(body: String): Boolean? {
        if (body.isBlank()) return null
        return try {
            val obj = json.parseToJsonElement(body) as? JsonObject ?: return null
            when ((obj[Protocol.Field.STATE] as? JsonPrimitive)?.contentOrNull) {
                Protocol.Value.ON -> true
                Protocol.Value.OFF -> false
                else -> null
            }
        } catch (e: Exception) {
            Log.d(TAG, "忽略无法解析的 /status 响应：${body.take(LOG_PREVIEW_CHARS)}")
            null
        }
    }

    companion object {
        private const val TAG = "StatusPoller"
        private const val LOG_PREVIEW_CHARS = 80
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * 打 `/status` 用的 OkHttpClient。
         *
         * 三个超时都取 [Protocol.STATUS_POLL_TIMEOUT]（3 秒），
         * 其中 `callTimeout` 管住「连上但一直不返回」这种最坏情况。
         */
        fun defaultHttpClient(): OkHttpClient {
            val timeoutMs = Protocol.STATUS_POLL_TIMEOUT.inWholeMilliseconds
            return OkHttpClient.Builder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
        }
    }
}
