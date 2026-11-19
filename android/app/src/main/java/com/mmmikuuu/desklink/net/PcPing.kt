package com.mmmikuuu.desklink.net

import android.os.SystemClock
import android.util.Log
import com.mmmikuuu.desklink.core.RootShell
import com.mmmikuuu.desklink.core.ShellResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/*
 * ============================================================================
 * 任务 90H：把「电脑在线」从「服务在线」里拆出来
 * ============================================================================
 *
 * 为什么要多这一个文件：以前只有一个 WebSocket 连接状态，连不上就是「离线」，
 * 用户分不清「电脑关了」还是「电脑开着、只是 DeskLink 电脑端没启动」。
 * 现在「电脑在不在线」用 **root 发一次 ICMP ping** 单独判断，与 WS 无关：
 *   · ping 通 + WS 没连上  → 电脑开着、服务没启动（用户该去电脑上双击启动脚本）；
 *   · ping 不通            → 电脑真的关着（用户该点「开机」）。
 *
 * 三条硬性约束（都在本文件里落地，其它文件不许自己执行 su）：
 * 1. **一律走 [RootShell]**：不许在界面层直接 Runtime.exec("su")；
 * 2. **结果缓存 5 秒**：面板每次刷新都打一遍 ping 会白烧电，同一次结论 5 秒内直接复用；
 * 3. **只在面板可见时探测**：[PcPing.setPanelVisible] 是唯一开关，面板一收起就把协程停掉，绝不留空转。
 *
 * 关于「探测失败」与「不通」的区别（任务书 §五 常见问题第一条）：
 * - [PingResult.Unreachable] 是**事实**：电脑真的没回包（关机 / 不在同一网段）；
 * - [PingResult.Failed] 是**没测出来**：root 被 Magisk 拒绝、su 卡住 10 秒、设备上没有 ping。
 *   这一种**绝不能**显示成「电脑不在线」，否则用户会以为电脑关机而去按开机键。
 */

/**
 * 一次「电脑在不在线」探测的结论。
 *
 * 只做三分类，不做四态：四态是 WebSocket 那一路的事（[PcState]，语义一个字都没动）。
 */
sealed interface PingResult {

    /** 通了：ping 退出码 0，至少收到一个回包。 */
    data object Reachable : PingResult

    /** 不通：ping 退出码非 0（典型是 1「没有回包」、2「主机 / 网络不可达」）。 */
    data object Unreachable : PingResult

    /**
     * 探测本身失败：root 被拒、su 超时、命令没执行、地址不合法……
     *
     * [reason] 是给日志页看的中文原因，**不直接显示**成「电脑不在线」。
     */
    data class Failed(val reason: String) : PingResult
}

/** 日志用的中文结论（只给 Log 用，界面文案在 strings.xml）。 */
internal fun PingResult.text(): String = when (this) {
    PingResult.Reachable -> "通（电脑在线）"
    PingResult.Unreachable -> "不通（电脑不在线）"
    is PingResult.Failed -> "探测失败：" + reason
}

/**
 * ping 退出码的标记前缀。
 *
 * 为什么把退出码 echo 出来、而不是直接看 [ShellResult.exit]：见 [pingCommandOf] 的注释。
 */
internal const val PING_EXIT_PREFIX: String = "DSL_PING_EXIT="

/** ping 退出码 127：设备上根本没有 ping 命令（toybox 被裁过的 ROM 才会出现）。 */
internal const val PING_EXIT_NOT_FOUND: Int = 127

/**
 * 拼出要在 root shell 里执行的 ping 命令。
 *
 * ### 为什么不是光秃秃一条 ping -c 1 -W 1 host
 * [RootShell] 有一个既有的、**本任务不许改**的行为：一批命令里只要有一条退出码非 0，
 * 就弹一条「root 命令失败（退出码=1）」的 Toast（RootShell.notifyFailure）。
 * 而「电脑关着」正是 ping 退出码 1 的**正常结论**——那样每 5 秒一次探测就会在面板上
 * 每 30 秒弹一次「root 命令失败」，把「电脑关机」误报成「root 坏了」，
 * 正好是任务书 §五 第一条要避免的那种张冠李戴。
 *
 * 所以这里用「把 ping 的退出码用 stdout 带回来」的写法：
 * 结尾的 echo 让**整个 shell 批次的退出码恒为 0**，真正的 ping 退出码
 * 由 [parsePingExit] 从标准输出里读。解析口径与任务书完全一致（0 = 通），
 * 只是不再借 [ShellResult.exit] 这条会触发 Toast 的通道。
 *
 * 重定向 >/dev/null 2>&1 把 ping 自己的输出丢掉：结论只看退出码，日志里不需要一屏统计行。
 */
internal fun pingCommandOf(host: String): String =
    "ping -c 1 -W 1 $host >/dev/null 2>&1; echo $PING_EXIT_PREFIX\$?"

/**
 * 从标准输出里取 ping 的退出码；取不到返回 null（说明命令没跑完 / 没执行）。
 *
 * 允许前后有别的输出：root shell 的标记行不会进 stdout，但防御一下没坏处。
 */
internal fun parsePingExit(stdout: String): Int? {
    val line = stdout.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith(PING_EXIT_PREFIX) }
        ?: return null
    return line.removePrefix(PING_EXIT_PREFIX).trim().toIntOrNull()
}

/**
 * 退出码 → 结论（**纯函数**，PcPingTest 用它锁住 0 / 1 / 2 / 127 四种口径）。
 *
 * - 0 → 通；
 * - 1 / 2 / 其它非零 → 不通（1 = 没有回包；2 = 主机或网络不可达，两者对用户是同一件事）；
 * - 127 → 探测失败（设备上没有 ping，跟电脑开没开无关）。
 */
internal fun mapPingExit(exit: Int): PingResult = when (exit) {
    0 -> PingResult.Reachable
    PING_EXIT_NOT_FOUND -> PingResult.Failed("设备上没有 ping 命令（退出码 127）")
    else -> PingResult.Unreachable
}

/**
 * 一条 root 命令的结果 → 探测结论（**纯函数**，单测直接构造 [ShellResult] 喂进来）。
 *
 * 三种「没测出来」必须先判掉，再去看退出码：
 * 1. [ShellResult.timedOut]：10 秒没返回（root 授权框没点 / su 卡住）；
 * 2. [ShellResult.skipped]：根本没执行（没有可用的 su）；
 * 3. 读不到退出码标记：命令跑到一半会话断了。
 */
internal fun pingResultOf(result: ShellResult): PingResult {
    if (result.timedOut) {
        return PingResult.Failed("探测超时：root 命令 10 秒没有返回（可能 root 授权框没点）")
    }
    if (result.skipped) {
        return PingResult.Failed(result.stderr.trim().ifBlank { "root 不可用，命令没有执行" })
    }
    val exit = parsePingExit(result.stdout)
        ?: return PingResult.Failed("没读到 ping 的退出码（输出：" + result.stdout.trim().take(60) + "）")
    return mapPingExit(exit)
}

/**
 * 电脑地址能不能安全地拼进 shell 命令（**纯函数**）。
 *
 * 地址来自用户设置（AppSettings.pcHost），直接拼进 shell 就有命令注入的风险
 * （例如填成 1.2.3.4; rm -rf /sdcard）。这里只放行「字母、数字、点、连字符」，
 * 覆盖 IPv4 与局域网主机名，其它一律拒绝并给出中文原因。
 */
internal fun isSafeHost(host: String): Boolean = HOST_PATTERN.matches(host)

/** 主机名 / IPv4 的合法字符集：不允许空格、分号、引号、$() 等一切 shell 元字符。 */
private val HOST_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9.-]{0,62}$")

/**
 * 「电脑在线」在界面上的完整状态（任务 90H）。
 *
 * @param online true = 通、false = 不通、null = 还没测出结果（从没探过 / 刚换了电脑）
 * @param probeFailed 探测本身失败（root 被拒 / 超时）：此时界面显示「检测不可用」，
 *   **不许**退化成「电脑不在线」
 */
data class PcAlive(
    val online: Boolean? = null,
    val probeFailed: Boolean = false
)

/**
 * 把一次探测结论并进上一个状态（**纯函数**，PcPingTest 锁住「失败不许变成离线」）。
 *
 * 探测失败时保留上一次的结论（[PcAlive.online] 不动），只把 [PcAlive.probeFailed] 立起来：
 * 这样 root 临时被拒不会让第一行从「电脑在线」突然跌成「电脑不在线」。
 */
internal fun nextAlive(previous: PcAlive, result: PingResult): PcAlive = when (result) {
    PingResult.Reachable -> PcAlive(online = true, probeFailed = false)
    PingResult.Unreachable -> PcAlive(online = false, probeFailed = false)
    is PingResult.Failed -> previous.copy(probeFailed = true)
}

/**
 * 电脑在不在线的探针（任务 90H）。
 *
 * ### 它管三件事，界面一件都不用管
 * 1. **探测**：[pingOnce] 执行一次 ping -c 1 -W 1 host，解析退出码；
 * 2. **缓存**：同一个 host 的结论 5 秒内直接复用，不重复开 su（[CACHE_WINDOW_MS]）；
 * 3. **可见性闸门**：[setPanelVisible] 打开就每隔 [PROBE_INTERVAL_MS] 探一次，
 *    关掉就 cancelAndJoin，**面板收起后一次都不再探**（验收目标 ④）。
 *
 * ### 为什么构造参数里有 [clock] 与 [runner]
 * 这个类是 JVM 单测的对象：时钟换成手摇的、执行器换成计数器，
 * 就能在不起 su、不开网络的条件下证明「5 秒缓存生效」「不可见时不探测」。
 * 生产路径由 [PcStateProvider] 用默认参数构造。
 *
 * @param scope 跑探测循环的作用域（生产环境是 Dispatchers.IO）
 * @param hostProvider 每次探测前取一次电脑地址；null / 空白表示还没配置
 * @param onResult 每次探测（含缓存命中）后回调一次结论
 * @param clock 单调时钟（毫秒），默认 SystemClock.elapsedRealtime()
 * @param runner 真正执行一次探测；单测里换成假实现
 */
class PcPing(
    private val scope: CoroutineScope,
    private val hostProvider: () -> String?,
    private val onResult: (PingResult) -> Unit = {},
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val runner: suspend (String) -> PingResult = { host -> runPingOnDevice(host) }
) {

    /** 保护缓存与「真正执行」的互斥：两个调用方同时进来时只跑一次 ping。 */
    private val pingMutex = Mutex()

    /** 保护可见性开关与循环协程的互斥（与 [pingMutex] 分开，避免自己锁死自己）。 */
    private val loopMutex = Mutex()

    private var loopJob: Job? = null

    /** 上一次的结论；null 表示还没探过。 */
    private var cached: PingResult? = null

    /** 上一次结论对应的 host：换了电脑就必须重新探。 */
    private var cachedHost: String = ""

    /** 上一次结论的时间（[clock] 的读数）。 */
    private var cachedAt: Long = 0L

    /** 真正执行过几次 ping（缓存命中不算）；报告与单测用它举证「5 秒内没重复执行」。 */
    @Volatile
    var executions: Int = 0
        private set

    /** 探测循环一共跑了几轮（含未配置地址的轮次）。 */
    @Volatile
    var rounds: Int = 0
        private set

    /** 当前是否正在按 5 秒节拍探测（报告与单测用来确认「真的停了」）。 */
    val isRunning: Boolean
        get() = loopJob?.isActive == true

    /**
     * 探一次「电脑在不在线」，**带 5 秒缓存**。
     *
     * 缓存命中时不执行任何命令（[executions] 不增加），直接返回上次结论。
     * 地址为空 / 不合法时不开 su，直接给失败原因。
     */
    suspend fun pingOnce(host: String): PingResult {
        val target = host.trim()
        if (target.isEmpty()) {
            Log.d(TAG, "没有电脑地址，跳过探测")
            return PingResult.Failed("还没有配置电脑地址")
        }
        if (!isSafeHost(target)) {
            Log.w(TAG, "电脑地址含有不允许的字符，拒绝拼进 shell：" + target)
            return PingResult.Failed("电脑地址不合法（只允许字母、数字、点与连字符）")
        }

        return pingMutex.withLock {
            val previous = cached
            val age = clock() - cachedAt
            if (previous != null && cachedHost == target && age in 0 until CACHE_WINDOW_MS) {
                Log.d(
                    TAG,
                    "命中 " + CACHE_WINDOW_MS + "ms 缓存（距上次 " + age + "ms），不重复执行：" +
                        target + " → " + previous.text()
                )
                return@withLock previous
            }

            val startedAt = clock()
            val result = runner(target)
            executions += 1
            cached = result
            cachedHost = target
            cachedAt = clock()
            Log.i(
                TAG,
                "ping 完成：host=" + target + " → " + result.text() +
                    "（耗时 " + (cachedAt - startedAt) + "ms，第 " + executions + " 次执行）"
            )
            result
        }
    }

    /**
     * 面板可见性变化：可见就按 5 秒节拍探测，不可见就把循环停掉并等它真的结束。
     *
     * 允许重复调用（悬浮面板反复开合）：已经在跑时再打开是空操作，已经停了再关也是空操作。
     */
    suspend fun setPanelVisible(visible: Boolean) {
        loopMutex.withLock {
            if (visible) {
                startLocked()
            } else {
                stopLocked()
            }
        }
    }

    private fun startLocked() {
        if (loopJob?.isActive == true) return
        Log.i(
            TAG,
            "面板可见 → 开始探测电脑在线（间隔 " + PROBE_INTERVAL_MS + "ms、结果缓存 " +
                CACHE_WINDOW_MS + "ms）"
        )
        loopJob = scope.launch { probeLoop() }
    }

    private suspend fun stopLocked() {
        val running = loopJob ?: return
        running.cancelAndJoin()
        loopJob = null
        Log.i(TAG, "面板不可见 → 已停止探测电脑在线（之后不会再发 ping）")
    }

    /**
     * 探测主循环：探一次 → 等 5 秒 → 再探，直到被 [setPanelVisible] 取消。
     *
     * 没有「自己停下来」的分支：循环的生命周期完全由面板可见性决定。
     * 通知界面只通过 [onResult] 回调，不动任何 UI 状态（界面自己决定怎么画）。
     */
    private suspend fun probeLoop() {
        while (currentCoroutineContext().isActive) {
            val host = hostProvider()?.trim().orEmpty()
            val result = if (host.isEmpty()) {
                // 没配置地址：不开 su，直接给原因（界面显示「检测不可用」，错误横幅另有说明）
                PingResult.Failed("还没有配置电脑地址")
            } else {
                pingOnce(host)
            }
            rounds += 1
            onResult(result)
            Log.i(
                TAG,
                "探测结果 #" + rounds + "：host=" + host.ifEmpty { "（未配置）" } + " → " + result.text()
            )
            if (!currentCoroutineContext().isActive) return
            delay(PROBE_INTERVAL_MS)
        }
    }

    companion object {

        /** 日志 tag：adb logcat -s PcPing。 */
        const val TAG: String = "PcPing"

        /** 结论缓存窗口：5 秒（任务 90H 的规定值，别处不许再写字面量）。 */
        const val CACHE_WINDOW_MS: Long = 5_000L

        /**
         * 探测节拍：5 秒一次。
         *
         * 与 [CACHE_WINDOW_MS] 取同一个值，是为了让「面板可见时每 5 秒一条日志」与
         * 「5 秒内不重复执行」这两条互相对得上：节拍走满 5 秒时缓存刚好过期，正好该再探。
         */
        const val PROBE_INTERVAL_MS: Long = 5_000L

        /**
         * 真正在设备上执行一次探测（生产路径）。
         *
         * 一律走 [RootShell]：它内部 withContext(Dispatchers.IO)，所以本函数本身就是挂起函数，
         * 调用方从主线程调也不会阻塞。
         */
        private suspend fun runPingOnDevice(host: String): PingResult {
            val cmd = pingCommandOf(host)
            val result = RootShell.exec(cmd)
            return pingResultOf(result)
        }
    }
}
