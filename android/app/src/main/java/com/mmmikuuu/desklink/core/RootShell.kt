package com.mmmikuuu.desklink.core

import android.util.Log
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.service.ToastGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.Writer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 一条 root 命令的执行结果。
 *
 * 契约（任务书 §8.1）：每条命令都要能拿到 **退出码 / 标准输出 / 标准错误**，
 * 失败不许吞掉，界面与日志都要能看见原因。
 *
 * @param cmd 原样执行的命令
 * @param exit 退出码；-1 表示没能拿到（超时、会话中断、没执行）
 * @param stdout 标准输出（已去掉内部标记行）
 * @param stderr 标准错误（已去掉内部标记行）
 * @param timedOut 是否因为超过 [RootShell.COMMAND_TIMEOUT_MS] 被强制终止
 * @param skipped 是否根本没执行（前一条超时导致整条会话被终止时，后面的命令都是 true）
 */
data class ShellResult(
    val cmd: String,
    val exit: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
    val skipped: Boolean = false
) {
    /** 只有「真的执行了、正常结束、退出码为 0」才算成功。 */
    val success: Boolean
        get() = !timedOut && !skipped && exit == 0
}

/**
 * 全工程唯一的 root 命令入口（任务书 §8.1）。
 *
 * 本任务的三条硬性设计：
 * 1. **单 su 会话批量执行**：`execBatch` 只启动 **一个** `su` 进程，把多条命令依次写进它的标准输入；
 *    绝对不为每个包各起一次 `su`（又慢又容易卡）。
 * 2. **逐条 10 秒超时、可中断**：某条命令超过 [COMMAND_TIMEOUT_MS] 没结果，就立刻杀掉整条 su 会话，
 *    后面的命令标记为「未执行」；协程被取消时也会走同一条清理路径。
 * 3. **启动时自检三种 su 调用形式**：依次尝试 `su -c`、`su 0 -c`、`su root -c`，
 *    把第一个可用的缓存下来；三种都不行就明确记日志，不静默失败。
 *
 * 命令与结果的分离靠「标记行」实现：每条命令执行前后由 shell 打印唯一标记
 * （标记里带本次批次的随机串，避免和命令自身的输出撞车），标准错误先落到应用缓存目录里的
 * 临时文件，再由 shell 打印出来。这样标准输出和标准错误不会混在一起。
 *
 * 典型用法：
 * ```
 * // 一次 su 会话执行三条命令
 * val results = RootShell.execBatch(listOf("id", "pm list packages", "echo hi"))
 * // 单条命令（内部仍然走同一个批量实现）
 * val one = RootShell.exec("id")
 * ```
 */
object RootShell {

    /** 单条命令的硬超时：10 秒（任务书 §8.1）。超时后杀掉整条会话。 */
    const val COMMAND_TIMEOUT_MS: Long = 10_000L

    /** 探测某种 su 调用形式是否可用时的超时。 */
    private const val DETECT_TIMEOUT_MS: Long = 10_000L

    /** 等 root shell 打印「我准备好了」的超时。** */
    private const val STARTUP_TIMEOUT_MS: Long = 5_000L

    /** 轮询标记行的间隔；20ms 足够快，又不会把 CPU 打满。 */
    private const val POLL_INTERVAL_MS: Long = 20L

    /** 日志 tag：`adb logcat -s RootShell`。 */
    private const val TAG: String = "RootShell"

    /**
     * root 命令等 RootShell 初始化完成的最长时间（秒）。
     *
     * 初始化（算 cacheDir + 建 rootshell 子目录）现在由 Application 放到后台线程做，
     * 目的就是不让主线程碰磁盘；真正执行命令时在 IO 线程上等它，通常 10ms 内就绪。
     */
    private const val INIT_WAIT_SECONDS: Long = 3L

    /** 三种 su 调用形式，按任务书要求的顺序尝试。 */
    private enum class SuForm(val displayName: String, private val prefix: List<String>) {
        /** 最常见：`su -c <cmd>`。 */
        SU_C("su -c", listOf("su", "-c")),

        /** 某些 ROM 要求显式写 uid：`su 0 -c <cmd>`。 */
        SU_0_C("su 0 -c", listOf("su", "0", "-c")),

        /** 某些 ROM 要求显式写 root 用户：`su root -c <cmd>`。 */
        SU_ROOT_C("su root -c", listOf("su", "root", "-c"));

        /** 启动一个可交互的 root shell（用 `sh` 读标准输入），整批命令共用它。 */
        fun shellCommand(): List<String> = prefix + "sh"

        /** 探测某种形式是否可用的命令：`id` 输出里必须有 uid=0。 */
        fun probeCommand(): List<String> = prefix + "id"

        /** 切换成「执行一条命令」的形式，只用于超时后清理残留 shell。 */
        fun command(cmd: String): List<String> = prefix + cmd
    }

    /** 探测结果缓存；`null` + [formResolved]=true 表示「三种都不可用」。 */
    @Volatile
    private var cachedForm: SuForm? = null

    /** 是否已经探测过；避免每次执行都重新试三种形式。 */
    @Volatile
    private var formResolved: Boolean = false

    /** 同一个时刻只允许一个探测流程，防止并发重复探测。 */
    private val detectMutex = Mutex()

    /** 临时文件目录（shell 以 root 写入标准错误文件，App 再读回来）。 */
    @Volatile
    private var workDir: File = File(
        System.getProperty("java.io.tmpdir") ?: "/data/local/tmp",
        "rootshell"
    )

    /** 启动时预热用的作用域；与进程同生命周期，不需要取消。 */
    private val warmUpScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 初始化完成信号。
     *
     * 任务 11 的 StrictMode 验收发现：算 cacheDir 与建 rootshell 子目录都会碰磁盘，
     * 放在 Application.onCreate（主线程）会报 DiskReadViolation。现在这两步挪到后台线程，
     * 真正执行 root 命令前在这里等它最多 3 秒；等不到就退回默认临时目录继续，不阻塞业务。
     */
    private val initLatch = CountDownLatch(1)

    /**
     * 由 [com.mmmikuuu.desklink.DeskLinkApplication] 在后台线程调用。
     *
     * 传应用缓存目录而不是外部存储：root shell 能写、App 也能读，不需要申请任何存储权限。
     */
    fun init(cacheDir: File) {
        try {
            workDir = File(cacheDir, "rootshell").apply { mkdirs() }
        } finally {
            initLatch.countDown()
        }
    }

    /** 等初始化完成；已经完成就立刻返回。只会在 IO 线程上阻塞，最多 3 秒。 */
    private fun awaitInit() {
        if (initLatch.count == 0L) return
        try {
            if (!initLatch.await(INIT_WAIT_SECONDS, TimeUnit.SECONDS)) {
                Log.w(TAG, "RootShell 初始化还没完成，先用默认临时目录继续（最多等 ${INIT_WAIT_SECONDS} 秒）")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Log.w(TAG, "等待 RootShell 初始化被中断，先用默认临时目录继续")
        }
    }

    /**
     * 启动时在后台自检 su 形式（任务书 §8.1）。
     *
     * 不阻塞主线程；结果会被 [ensureForm] 缓存，第一次真正执行命令时直接复用。
     */
    fun warmUp() {
        warmUpScope.launch {
            try {
                ensureForm()
            } catch (e: Exception) {
                Log.e(TAG, "预热 su 自检失败（不影响后续重试）", e)
            }
        }
    }

    /**
     * 执行一条命令。内部仍然走「单会话批量」实现，只是列表里只有一条。
     */
    suspend fun exec(cmd: String): ShellResult = execBatch(listOf(cmd)).first()

    /**
     * 用 **一个** root shell 会话依次执行多条命令。
     *
     * 行为约定：
     * - 返回列表与 [cmds] 等长、顺序一致；
     * - 某条命令失败（非 0 退出码）**不会**影响后面的命令；
     * - 某条命令超时 / 会话意外结束，则整条会话被清理，后面的命令返回 [ShellResult.skipped]=true；
     * - 协程被取消时不会返回「假成功」，而是清理会话后把取消继续抛出去。
     */
    suspend fun execBatch(cmds: List<String>): List<ShellResult> = withContext(Dispatchers.IO) {
        if (cmds.isEmpty()) return@withContext emptyList()

        // 初始化在后台线程做（Application 里），这里等它就绪再建 su 会话
        awaitInit()

        val form = ensureForm()
        if (form == null) {
            val reason = "设备上没有可用的 su：已依次尝试 su -c / su 0 -c / su root -c，" +
                "请确认 Magisk 里已允许本应用获取 root"
            Log.e(TAG, reason)
            val failed = cmds.map { cmd ->
                ShellResult(cmd, exit = -1, stdout = "", stderr = reason, skipped = true)
                    .also(::emitRootCmd)
            }
            notifyFailure(failed)
            return@withContext failed
        }

        // 每次批量执行用一个随机标记前缀：即使命令输出里恰好有 "OUT_B" 也不会误判
        val token = "DSL" + java.lang.Long.toHexString(Random.nextLong())
        val session = SuSession(form, token, workDir)
        val results = ArrayList<ShellResult>(cmds.size)

        try {
            val started = session.start()
            if (started != null) {
                // 连 shell 都没起来：整批都算失败，但原因要逐条带到界面上
                val failed = cmds.map { cmd ->
                    ShellResult(cmd, exit = -1, stdout = "", stderr = started, skipped = true)
                        .also(::emitRootCmd)
                }
                notifyFailure(failed)
                return@withContext failed
            }

            for (index in cmds.indices) {
                val cmd = cmds[index]
                val parsed = session.runCommand(index, cmd)

                if (parsed == null) {
                    // 超时：先杀掉整条会话，后面的命令不执行，避免「一条卡死拖死整批」
                    val timeoutResult = ShellResult(
                        cmd = cmd,
                        exit = -1,
                        stdout = "",
                        stderr = "命令超过 ${COMMAND_TIMEOUT_MS / 1000} 秒未返回，已终止整条 su 会话",
                        timedOut = true
                    )
                    results.add(timeoutResult)
                    emitRootCmd(timeoutResult)
                    session.kill()
                    for (rest in index + 1 until cmds.size) {
                        val skipped = ShellResult(
                            cmd = cmds[rest],
                            exit = -1,
                            stdout = "",
                            stderr = "前一条命令超时，整条 su 会话已终止；本条未执行",
                            skipped = true
                        )
                        results.add(skipped)
                        emitRootCmd(skipped)
                    }
                    break
                }

                results.add(parsed.result)
                emitRootCmd(parsed.result)

                if (parsed.sessionDead) {
                    // shell 自己退了（例如 su 权限被撤销）：后面的命令不可能执行
                    for (rest in index + 1 until cmds.size) {
                        val skipped = ShellResult(
                            cmd = cmds[rest],
                            exit = -1,
                            stdout = "",
                            stderr = "su 会话意外结束，本条未执行",
                            skipped = true
                        )
                        results.add(skipped)
                        emitRootCmd(skipped)
                    }
                    break
                }
            }
        } finally {
            // 正常结束、超时、协程取消都会走到这里：确保不留 su 子进程
            session.close()
        }

        // 任务 15：失败要能被用户看见（三条提前返回的失败路径也各自调用了一次）
        notifyFailure(results)

        results
    }

    /**
     * root 失败的用户提示（任务 15）。
     *
     * 三条失败出口都要调用它：**没 su**、**shell 起不来**、**命令跑完但有失败**。
     * 一开始只写在最后一条路径上，真机注入「Magisk 拒绝授权」时发现前两条根本走不到 ——
     * 那正是最需要提示的场景，所以单独抽成方法。
     *
     * RootShell 没有 Context，提示走 ToastGuard 的进程级上下文（CoreService 初始化）。
     * 同一个原因 30 秒内只弹一次：解冻一次会跑 3 个批次，不会连弹 3 条。
     */
    private fun notifyFailure(results: List<ShellResult>) {
        val firstFailure = results.firstOrNull { !it.success } ?: return
        ToastGuard.showApp(
            "root_cmd",
            "root 命令失败（退出码=" + firstFailure.exit + "）：" +
                firstFailure.stderr.trim().take(80).ifBlank { firstFailure.cmd.take(60) } +
                "。详见日志页"
        )
    }

    /**
     * 自检并缓存可用的 su 形式。
     *
     * 返回 `null` 表示三种形式都不行；这时不会每次执行都重新探测，避免反复弹 root 授权框。
     */
    private suspend fun ensureForm(): SuForm? {
        cachedForm?.let { return it }
        if (formResolved) return null

        return detectMutex.withLock {
            cachedForm?.let { return@withLock it }
            if (formResolved) return@withLock null

            var found: SuForm? = null
            for (candidate in SuForm.values()) {
                if (probe(candidate)) {
                    found = candidate
                    break
                }
            }

            cachedForm = found
            formResolved = true
            if (found == null) {
                Log.e(TAG, "三种 su 调用形式都不可用：su -c / su 0 -c / su root -c")
            } else {
                Log.i(TAG, "su 自检通过，使用形式：${found.displayName}（已缓存）")
            }
            found
        }
    }

    /**
     * 试一种 su 形式：执行 `id`，退出码 0 且输出含 `uid=0` 才算可用。
     */
    private fun probe(candidate: SuForm): Boolean {
        val process = try {
            ProcessBuilder(candidate.probeCommand())
                .redirectErrorStream(true)
                .start()
        } catch (e: IOException) {
            Log.w(TAG, "启动 ${candidate.displayName} 失败：${e.message}")
            return false
        }

        return try {
            if (!process.waitFor(DETECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                val result = ShellResult(
                    cmd = candidate.probeCommand().joinToString(" "),
                    exit = -1,
                    stdout = "",
                    stderr = "${candidate.displayName} 自检超时",
                    timedOut = true
                )
                emitRootCmd(result)
                Log.w(TAG, "${candidate.displayName} 自检超时")
                return false
            }

            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val exit = process.exitValue()
            val ok = exit == 0 && output.contains("uid=0")
            emitRootCmd(
                ShellResult(
                    cmd = candidate.probeCommand().joinToString(" "),
                    exit = exit,
                    stdout = output,
                    stderr = ""
                )
            )
            Log.i(TAG, "${candidate.displayName} 自检：exit=$exit，${if (ok) "可用" else "不可用"}")
            ok
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: IOException) {
            Log.w(TAG, "读取 ${candidate.displayName} 自检结果失败：${e.message}")
            false
        } finally {
            process.destroy()
        }
    }

    /** 按契约把每条命令写进 DebugBus；Debug 关闭时 emit 内部会直接返回，不构造对象。 */
    private fun emitRootCmd(result: ShellResult) {
        DebugBus.emit {
            DebugEvent.RootCmd(
                cmd = result.cmd,
                exit = result.exit,
                stdout = result.stdout,
                stderr = result.stderr
            )
        }
    }

    /** 解析结果：除了公开字段，还告诉调用方「会话是不是死了」。 */
    private data class Parsed(
        val result: ShellResult,
        val sessionDead: Boolean
    )

    /**
     * 一个 root shell 会话：负责启动、写入命令、解析标记、清理。
     *
     * 只允许在 [RootShell.execBatch] 的 IO 上下文里使用，内部用 [lock] 保护共享缓冲区。
     */
    private class SuSession(
        private val form: SuForm,
        private val token: String,
        private val dir: File
    ) {
        private var process: Process? = null
        private var writer: Writer? = null
        private var readerThread: Thread? = null
        private var stderrFile: File? = null
        private var shellPid: Long? = null
        private var closed = false

        private val lock = Object()
        private val output = StringBuilder()
        private var eof = false

        private val readyMarker = "__${token}_READY__="

        /**
         * 启动 root shell，并等它打印 READY 标记。
         *
         * @return null 表示成功；非 null 是中文失败原因（会带到每条命令的结果里）
         */
        suspend fun start(): String? {
            try {
                dir.mkdirs()
                val errFile = File(dir, "stderr-$token.txt")
                stderrFile = errFile
                val started = ProcessBuilder(form.shellCommand())
                    .redirectErrorStream(true)
                    .start()
                process = started
                writer = started.outputStream.bufferedWriter(Charsets.UTF_8)

                // 后台线程持续读 shell 输出；命令执行方只轮询共享缓冲区
                readerThread = Thread({ readLoop(started) }, "RootShell-reader").apply {
                    isDaemon = true
                    start()
                }

                // 让 shell 报一次自己的 pid：超时清理时用得上
                // 注意 \$ 和 \$\$ 都是「给 shell 的美元符号」，不能让 Kotlin 当字符串模板插值
                write("printf '$readyMarker%s\\n' \"\$\$\"\n")

                val ready = withTimeoutOrNull(STARTUP_TIMEOUT_MS) {
                    var line: String? = null
                    while (line == null) {
                        line = takeReadyLine()
                        if (line == null) {
                            if (isEof()) return@withTimeoutOrNull "__EOF__"
                            delay(POLL_INTERVAL_MS)
                        }
                    }
                    line
                }

                if (ready == null) {
                    return "root shell 在 ${STARTUP_TIMEOUT_MS / 1000} 秒内没有就绪（su 可能被拒绝或卡住）"
                }
                if (ready == "__EOF__") {
                    val detail = synchronized(lock) { output.toString() }.trim()
                    return "root shell 启动后立刻结束（${detail.ifBlank { "没有任何输出" }}）"
                }

                shellPid = ready.substringAfter(readyMarker).trim().toLongOrNull()
                Log.i(TAG, "root shell 已就绪（pid=${shellPid ?: "未知"}，形式=${form.displayName}）")
                return null
            } catch (e: IOException) {
                return "启动 root shell 失败：${e.message}"
            } catch (e: SecurityException) {
                return "启动 root shell 被拒绝：${e.message}"
            }
        }

        /**
         * 执行第 [index] 条命令。
         *
         * @return null 表示超时；否则返回解析结果（[Parsed.sessionDead]=true 表示 shell 已退出）
         */
        suspend fun runCommand(index: Int, cmd: String): Parsed? {
            val errPath = stderrFile?.absolutePath
                ?: return Parsed(
                    ShellResult(cmd, -1, "", "内部错误：标准错误临时文件未初始化", skipped = true),
                    sessionDead = true
                )

            // 标记行里的序号保证每条命令的输出互不串台
            val outBegin = "__${token}_OUT_B_${index}__"
            val outEnd = "__${token}_OUT_E_${index}__"
            val errBegin = "__${token}_ERR_B_${index}__"
            val errEnd = "__${token}_ERR_E_${index}__"
            val exitMarker = "__${token}_EXIT_${index}__="

            val script = buildString {
                append("printf '\\n$outBegin\\n'\n")
                append("{ ").append(cmd).append(" ; } 2> ").append(errPath).append('\n')
                // 必须紧接着命令取 \$?，否则会被后面的 printf 覆盖；
                // __dsl_rc 前的 \$ 是给 shell 的，不能让 Kotlin 当字符串模板插值
                append("__dsl_rc=\$?\n")
                append("printf '$outEnd\\n'\n")
                append("printf '$errBegin\\n'\n")
                append("cat ").append(errPath).append(" 2>/dev/null\n")
                append("printf '\\n$errEnd\\n'\n")
                append("printf '$exitMarker%s\\n' \"\$__dsl_rc\"\n")
            }

            try {
                write(script)
            } catch (e: IOException) {
                return Parsed(
                    ShellResult(cmd, -1, "", "写入 root shell 失败：${e.message}", skipped = true),
                    sessionDead = true
                )
            }

            val parsed = withTimeoutOrNull(COMMAND_TIMEOUT_MS) {
                var value: Parsed? = null
                while (value == null) {
                    value = takeParsed(index, cmd, outBegin, outEnd, errBegin, errEnd, exitMarker)
                    if (value == null) {
                        if (isEof()) {
                            value = Parsed(
                                ShellResult(
                                    cmd = cmd,
                                    exit = -1,
                                    stdout = "",
                                    stderr = "su 会话意外结束（可能 root 权限被撤销）",
                                    skipped = true
                                ),
                                sessionDead = true
                            )
                        } else {
                            delay(POLL_INTERVAL_MS)
                        }
                    }
                }
                value
            }
            return parsed
        }

        /** 从共享缓冲区里取 READY 行；取到后把这一行从缓冲区删除。 */
        private fun takeReadyLine(): String? = synchronized(lock) {
            val idx = output.indexOf(readyMarker)
            if (idx < 0) return null
            val lineEnd = output.indexOf("\n", idx)
            if (lineEnd < 0) return null
            val line = output.substring(idx, lineEnd)
            output.delete(0, lineEnd + 1)
            line
        }

        /**
         * 尝试解析第 [index] 条命令的输出。
         *
         * 只有「退出码标记行完整出现」才返回结果；否则返回 null 继续等。
         */
        private fun takeParsed(
            index: Int,
            cmd: String,
            outBegin: String,
            outEnd: String,
            errBegin: String,
            errEnd: String,
            exitMarker: String
        ): Parsed? = synchronized(lock) {
            val text = output.toString()
            val exitIdx = text.indexOf(exitMarker)
            if (exitIdx < 0) return null
            val lineEnd = text.indexOf("\n", exitIdx)
            if (lineEnd < 0) {
                // 标记值还没写完，等下一次轮询
                return null
            }

            val exitValue = text.substring(exitIdx + exitMarker.length, lineEnd)
                .trim()
                .toIntOrNull()
                ?: -1

            val stdout = extract(text, outBegin, outEnd)
            val stderr = extract(text, errBegin, errEnd)

            // 这一条已完整消费掉，从缓冲区删除，给下一条命令腾空间
            output.delete(0, lineEnd + 1)

            Parsed(
                result = ShellResult(
                    cmd = cmd,
                    exit = exitValue,
                    stdout = stdout,
                    stderr = stderr
                ),
                sessionDead = false
            )
        }

        /** 取两个标记之间的内容，并去掉标记行自身带来的首尾换行。 */
        private fun extract(text: String, beginMarker: String, endMarker: String): String {
            val begin = text.indexOf(beginMarker)
            if (begin < 0) return ""
            val contentStart = begin + beginMarker.length
            val end = text.indexOf(endMarker, contentStart)
            if (end < 0) return ""
            var content = text.substring(contentStart, end)
            if (content.startsWith("\n")) content = content.substring(1)
            if (content.startsWith("\r\n")) content = content.substring(2)
            return content.trimEnd('\r', '\n')
        }

        /** 写一段脚本给 root shell，并立刻 flush（不 flush 的话 shell 永远收不到）。 */
        private fun write(script: String) {
            val current = writer ?: throw IOException("root shell 未启动")
            current.write(script)
            current.flush()
        }

        private fun isEof(): Boolean = synchronized(lock) { eof }

        /** 读线程：把 shell 的字节流持续追加到共享缓冲区。 */
        private fun readLoop(started: Process) {
            try {
                val reader: BufferedReader = started.inputStream.bufferedReader(Charsets.UTF_8)
                val buffer = CharArray(8 * 1024)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    synchronized(lock) {
                        output.append(buffer, 0, count)
                    }
                }
            } catch (e: IOException) {
                Log.w(TAG, "读取 root shell 输出结束：${e.message}")
            } finally {
                synchronized(lock) {
                    eof = true
                }
            }
        }

        /**
         * 超时专用：杀掉整条会话，并尽量把 root shell 本体也干掉，避免留下僵尸 su。
         */
        fun kill() {
            val pid = shellPid
            if (pid != null && pid > 0) {
                killProcess(pid)
            }
            close()
            Log.w(TAG, "已终止超时的 root shell 会话（pid=${pid ?: "未知"}）")
        }

        /** 正常收尾：发 exit → 等一会儿 → 强制杀 → 关流 → 等读线程退出。 */
        fun close() {
            if (closed) return
            closed = true

            try {
                writer?.write("exit\n")
                writer?.flush()
            } catch (e: IOException) {
                // shell 已经死了，忽略
            }
            closeQuietly(writer)
            writer = null

            val current = process
            if (current != null) {
                try {
                    if (!current.waitFor(600, TimeUnit.MILLISECONDS)) {
                        current.destroy()
                    }
                    if (!current.waitFor(600, TimeUnit.MILLISECONDS)) {
                        current.destroyForcibly()
                    }
                    current.waitFor(2, TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                    current.destroyForcibly()
                    Thread.currentThread().interrupt()
                }
                closeQuietly(current.inputStream)
                closeQuietly(current.outputStream)
                closeQuietly(current.errorStream)
            }
            process = null

            readerThread?.let { thread ->
                try {
                    thread.join(1_000)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            readerThread = null

            stderrFile?.delete()
            stderrFile = null
        }

        /** 用一次短命的 su 杀掉卡住的 root shell 本体（只在超时清理时调用）。 */
        private fun killProcess(pid: Long) {
            val killer = try {
                ProcessBuilder(form.command("kill -9 $pid"))
                    .redirectErrorStream(true)
                    .start()
            } catch (e: IOException) {
                Log.w(TAG, "清理残留 shell（pid=$pid）失败：${e.message}")
                return
            }
            try {
                if (!killer.waitFor(3, TimeUnit.SECONDS)) {
                    killer.destroyForcibly()
                }
            } catch (e: InterruptedException) {
                killer.destroyForcibly()
                Thread.currentThread().interrupt()
            } finally {
                killer.destroy()
            }
        }

        private fun closeQuietly(closeable: java.io.Closeable?) {
            try {
                closeable?.close()
            } catch (e: IOException) {
                // 关闭失败不影响主流程
            }
        }
    }
}
