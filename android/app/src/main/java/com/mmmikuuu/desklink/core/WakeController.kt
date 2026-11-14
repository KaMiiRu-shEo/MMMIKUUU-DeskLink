package com.mmmikuuu.desklink.core

import android.util.Log
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.net.PcStateProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 「开机」按钮背后的一整条链路：发一包 → 等端口通 → 给结论（任务 06）。
 *
 * 状态全部收在 [state] 里，界面只读它、只负责显示（硬性要求 4：UI 只读状态）。
 * 真正的工作全在构造时传进来的 [scope]（生产环境是 `Dispatchers.IO`）里做。
 *
 * ### 一次点击只做这几件事
 * 1. Debug 的 `skipWolProbe` 为 true（且总开关打开）→ **跳过发送与轮询，直接判定成功**
 *    （`FEASIBILITY.md` F-14 明确采用 §8.3 的语义）；
 * 2. 校验配置（PC 地址、就绪端口），不合法立刻给中文结论，不白白等 60 秒；
 * 3. 调 [WolSender.wake] 发**一包**（一次一包，不重发）；
 * 4. 调 [PortProbe.waitReady] 等就绪；等待期间把 [PcStateProvider.setWolWaiting] 打开，
 *    让 `/status` 轮询在后台继续（不自己再起一个轮询器）；
 * 5. 成功 → [WakeState.Ready]；60 秒不通 → [WakeState.Timeout]；发不出去 → [WakeState.Failed]。
 *
 * 等待期间 [PcStateProvider] 只是被打开开关，不参与「成功还是失败」的判断 ——
 * 判断就绪的**唯一**依据是 `host:readyPort` 这个 TCP 端口能不能连上（§8.4）。
 *
 * @param scope 干活的作用域，生产环境是 IO；测试里传测试作用域，用虚拟时间跑 60 秒
 * @param sendPacket 发一包；测试里换成记录调用的假实现（**绝不能**在单测里真发广播包）
 * @param createProbe 造一个探测者；测试里换成注入假连接的 [PortProbe]
 */
class WakeController(
    private val scope: CoroutineScope,
    private val sendPacket: suspend (mac: String, broadcast: String, port: Int) -> Unit = { mac, broadcast, port ->
        WolSender.wake(mac, broadcast, port)
    },
    private val createProbe: (onAttempt: (Int) -> Unit) -> PortProbe = { onAttempt ->
        PortProbe(onAttempt = onAttempt)
    }
) {

    private val _state = MutableStateFlow<WakeState>(WakeState.Idle)

    /** 界面订阅的唯一状态。 */
    val state: StateFlow<WakeState> = _state.asStateFlow()

    /** 会话号自增器：每真正开始一轮唤醒就 +1（任务 13 的过渡页靠它区分「这一轮」的结果）。 */
    private val sessionSeq = AtomicLong(0L)

    /**
     * 最近一次**真正开始**的唤醒会话号。
     *
     * 只在一轮唤醒启动时更新；过渡页弹出来之前先记下它，之后只接受
     * [lastResultSessionId] 比它大的终态，避免把上一轮留下的「成功 / 超时」当成这一次的结论。
     */
    @Volatile
    var lastSessionId: Long = 0L
        private set

    /**
     * 最近一次**终态**（Ready / Timeout / Failed / Cancelled）所属的会话号。
     *
     * 写入顺序固定为「先写会话号、再改 [state]」；读方以 [state] 的发射为准，
     * 就能读到这一条终态对应的会话号（两个字段都是 volatile）。
     */
    @Volatile
    var lastResultSessionId: Long = 0L
        private set

    /** 当前这一次点击对应的协程；用来挡住「连点」（界面按钮也会禁用，这是第二道保险）。 */
    private var job: Job? = null

    /** 正在跑的探针，取消时要用。 */
    @Volatile
    private var activeProbe: PortProbe? = null

    /** 当前是否正在等待（按钮据此禁用）。 */
    val isBusy: Boolean
        get() = job?.isActive == true

    /**
     * 点「开机」。立即返回，所有工作转到 [scope] 里做，主线程不会被网络操作卡住。
     *
     * 上一次还没结束时重复调用会被忽略（不会发出第二个包）。
     */
    fun wake(settings: AppSettings) {
        if (job?.isActive == true) {
            Log.i(TAG, "上一次唤醒还没结束，忽略这次点击")
            return
        }
        val session = sessionSeq.incrementAndGet()
        lastSessionId = session
        // 新一轮开始：先把状态收回 Idle。
        // 这样重试时即使「失败原因和上一次完全相同」，StateFlow 也会重新发射终态，
        // 过渡页（任务 13）才能收到本次结果，而不是停在等待态。
        _state.value = WakeState.Idle
        job = scope.launch {
            try {
                runWake(settings, session)
            } catch (e: CancellationException) {
                // 作用域被整体取消（服务/测试结束）：把状态留在 Waiting 没有意义，回到 Idle
                throw e
            } catch (e: Exception) {
                // 兜底：不让任何异常把界面留在「发送中」这种状态上
                fail("唤醒过程中出现未预期的错误：${e.message}", e, session)
            }
        }
    }

    /**
     * 等累了，不 waiting 了：立刻中断探测，状态回到「已取消」。
     *
     * 只是取消探测，**不会**再发一包；也不会把 60 秒的计时继续跑完。
     */
    fun cancel() {
        activeProbe?.cancel()
    }

    /**
     * 一次唤醒的完整流程（跑在 IO 作用域里）。
     */
    private suspend fun runWake(settings: AppSettings, session: Long) {
        val debug = settings.debug

        // ── 第 1 步：Debug 的 skipWolProbe（全工程唯一一处判断，F-14）──────────────
        // §17.5：Debug 总开关关掉时子开关一律失效，所以这里是 `enabled && skipWolProbe`。
        // 语义按 §8.3（F-14 明确采用它）：**跳过发送与轮询，直接返回成功**。
        // 这样调试时点「开机」不会真的去唤醒真机。
        if (debug.enabled && debug.skipWolProbe) {
            Log.i(TAG, "Debug 的 skipWolProbe=true：跳过发送与轮询，直接判定成功")
            DebugBus.emit {
                DebugEvent.StateChange("Idle", "Ready", "skipWolProbe=true，跳过发送与轮询")
            }
            publishTerminal(session, WakeState.Ready(skipped = true))
            return
        }

        // ── 第 2 步：先看配置够不够，不够就立刻给结论（不白等 60 秒）──────────────
        val host = settings.pcHost.trim()
        if (host.isEmpty()) {
            fail("还没填 PC 地址：请先在下面「配置区」填写电脑的 IPv4 地址并点保存", null, session)
            return
        }
        val readyPort = settings.readyPort
        if (readyPort !in 1..65535) {
            fail("就绪端口「$readyPort」不合法：必须是 1–65535（本机那台电脑建议填 445）", null, session)
            return
        }

        // ── 第 3 步：发一包（一次一包，失败给结论，不重发）──────────────────────
        _state.value = WakeState.Sending
        try {
            sendPacket(
                settings.wolMac.trim(),
                settings.wolBroadcast.trim(),
                WolSender.DEFAULT_PORT
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(e.message ?: "发送唤醒包时发生未知错误", e, session)
            return
        }

        // ── 第 4 步：等端口通，最多 60 秒 ─────────────────────────────────────
        _state.value = WakeState.Waiting(1)
        val probe = createProbe { attempt -> _state.value = WakeState.Waiting(attempt) }
        activeProbe = probe
        // 告诉状态源「正在等 WOL」：面板不可见时也允许 /status 轮询（台账第 15 条）
        PcStateProvider.setWolWaiting(true)
        val ready = try {
            probe.waitReady(host, readyPort)
        } finally {
            PcStateProvider.setWolWaiting(false)
            activeProbe = null
        }

        // ── 第 5 步：给结论 ───────────────────────────────────────────────────
        when {
            ready -> {
                publishTerminal(session, WakeState.Ready(skipped = false))
                Log.i(TAG, "电脑已就绪：$host:$readyPort 在 ${probe.attempts} 次探测内连上了")
                DebugBus.emit {
                    DebugEvent.StateChange("Waiting", "Ready", "第 ${probe.attempts} 次探测连上 $host:$readyPort")
                }
            }

            probe.isCancelled -> {
                publishTerminal(session, WakeState.Cancelled)
                Log.i(TAG, "用户取消等待，已停止探测（共探测 ${probe.attempts} 次）")
            }

            else -> {
                publishTerminal(session, WakeState.Timeout)
                Log.w(TAG, "60 秒内 $host:$readyPort 一直没通，判定唤醒超时（共探测 ${probe.attempts} 次）")
                DebugBus.emit {
                    DebugEvent.Error(
                        TAG,
                        "唤醒超时：60 秒内 $host:$readyPort 未就绪，共探测 ${probe.attempts} 次后已停止"
                    )
                }
            }
        }
    }

    /**
     * 发布终态：先记会话号，再改 StateFlow。
     *
     * 顺序不能反：过渡页收到 StateFlow 后要读 [lastResultSessionId] 判断
     * 「这是不是这次点击的结果」；先写会话号能保证它读到的是这一条终态对应的值。
     */
    private fun publishTerminal(session: Long, state: WakeState) {
        lastResultSessionId = session
        _state.value = state
    }

    /**
     * 统一的失败出口：写日志、进 DebugBus、把中文原因交给界面（不抛异常、不弹窗）。
     */
    private fun fail(reason: String, error: Throwable?, session: Long) {
        Log.e(TAG, "唤醒失败：$reason", error)
        DebugBus.emit { DebugEvent.Error(TAG, reason) }
        publishTerminal(session, WakeState.Failed(reason))
    }

    companion object {
        /** 日志 tag：`adb logcat -s WakeController`。 */
        const val TAG: String = "WakeController"

        /**
         * 全进程共用的实例。
         *
         * 用 IO 作用域而不是界面的协程作用域，是为了让 60 秒的等待不受转屏、切页面影响：
         * 界面重建后仍然能订阅到同一条状态。
         */
        val instance: WakeController by lazy {
            WakeController(scope = CoroutineScope(SupervisorJob() + Dispatchers.IO))
        }
    }
}
