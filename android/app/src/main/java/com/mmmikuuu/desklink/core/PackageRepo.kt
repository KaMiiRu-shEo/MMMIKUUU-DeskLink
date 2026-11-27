package com.mmmikuuu.desklink.core

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.mmmikuuu.desklink.data.LauncherProbe
import com.mmmikuuu.desklink.data.buildDefaultProtected
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent

/**
 * 一个包在执行冻结 / 解冻后的结果。
 *
 * 界面必须逐包显示这个对象（硬性要求：失败不许静默）：
 * ```
 * 翻页时钟：成功
 * Live2D：失败（Unknown target package: xxx）
 * ```
 *
 * @param pkg 包名
 * @param success 是否达到目标状态
 * @param reason 成功时的补充说明（例如「已是挂起状态，未重复执行」）或失败原因
 * @param skipped true 表示没有真的执行命令（因为当前状态已经是目标状态）
 */
data class PackageResult(
    val pkg: String,
    val success: Boolean,
    val reason: String? = null,
    val skipped: Boolean = false
) {
    companion object {
        /** 当前状态已经正确，不需要执行命令。 */
        fun already(pkg: String, message: String): PackageResult =
            PackageResult(pkg = pkg, success = true, reason = message, skipped = true)

        /** 失败结果；原因必填，绝不允许空着。 */
        fun failed(pkg: String, reason: String): PackageResult =
            PackageResult(pkg = pkg, success = false, reason = reason)
    }
}

/** 启动一个第三方应用时实际走通的那一级策略（FEASIBILITY.md F-02）。 */
enum class LaunchMethod {
    /** 第一级：`cmd package resolve-activity --brief` 解析出组件名后 `am start -n`。 */
    RESOLVE_ACTIVITY,

    /** 第二级：回退 `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`。 */
    MONKEY
}

/**
 * 启动应用的结果。
 *
 * @param method 走通的是哪一级；失败时为 null
 * @param component 第一级解析到的组件名（例如 `cn.youxiao.flitik/.MainActivity`）
 * @param reason 失败原因（中文，可直接显示）
 */
data class LaunchResult(
    val pkg: String,
    val success: Boolean,
    val method: LaunchMethod? = null,
    val component: String? = null,
    val reason: String? = null
)

/**
 * 冻结链路真正依赖的「包操作」接口。
 *
 * 抽出接口只为一件事：`FreezeArbiter` 的 6 条单测可以在 JVM 上跑，
 * 不需要真机、不需要 root、更不能真的去冻结应用。生产实现是 [PackageRepo]。
 */
interface PackageOps {

    /** 查询单个包当前是否被挂起；`null` 表示查不出来（命令失败 / 超时）。 */
    suspend fun isSuspended(pkg: String): Boolean?

    /**
     * 一次查询多个包的挂起状态。
     *
     * 这是「单 su 会话」的关键：仲裁器绝不能对每个包各调一次 [isSuspended]，
     * 否则 N 个包就是 N 次 `su`。
     */
    suspend fun querySuspended(pkgs: List<String>): Map<String, Boolean?>

    /** 批量冻结；逐包返回结果，某个包失败不影响其余包。 */
    suspend fun suspendAll(pkgs: List<String>): List<PackageResult>

    /** 批量解冻；逐包返回结果，某个包失败不影响其余包。 */
    suspend fun unsuspendAll(pkgs: List<String>): List<PackageResult>

    /** 按 F-02 的三级策略启动一个应用。 */
    suspend fun launch(pkg: String): LaunchResult

    /**
     * 一次查询多个包当前**是否在运行**（有没有对应进程）。
     *
     * 任务 07 的「桌搭模式」用它决定「已在运行的后台只解冻、不 `am start`」；
     * 任务 08 的自动进桌搭复用同一套流程（台账第 50 条）。
     *
     * 默认实现返回「全都查不出来」（值是 `null`），调用方会按冷启动处理 ——
     * 这样单测里的假实现不必为它写代码，行为也依然安全（最多多启动一次界面）。
     */
    suspend fun queryRunning(pkgs: List<String>): Map<String, Boolean?> =
        pkgs.distinct().associateWith { null }
}

/**
 * 包管理与启动（任务书 §8.2 + FEASIBILITY.md F-02 / C-5）。
 *
 * ### 冻结 / 解冻
 * - 命令固定为 `pm suspend --user 0 <pkg>` / `pm unsuspend --user 0 <pkg>`；
 * - 一次批量只开 **一个** su 会话（交给 [RootShell.execBatch]），绝不逐包起 `su`；
 * - 命令返回成功还不算数，会再批量 `dumpsys package <pkg> | grep suspended` 复核一次，
 *   避免「命令说成功、实际没生效」；
 * - **绝不用 `am force-stop` 代替**：force-stop 会杀进程并可能丢数据，语义完全不同。
 *
 * ### 启动应用的 F-02 三级策略
 * 1. `cmd package resolve-activity --brief <pkg>` 取组件 → `am start -n <component>`；
 * 2. 失败 → `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`；
 * 3. 再失败 → 返回中文失败原因 + 写 `DebugEvent.FreezeAction` / `DebugEvent.Error`，界面逐包显示。
 *
 * @param context 只用 applicationContext 取 PackageManager 与查询应用名，不会泄漏界面
 * @param runner 执行批量 root 命令；单测可注入假实现，生产环境就是 [RootShell.execBatch]
 */
class PackageRepo(
    context: Context,
    private val runner: suspend (List<String>) -> List<ShellResult> = { commands ->
        RootShell.execBatch(commands)
    }
) : PackageOps {

    private val appContext: Context = context.applicationContext

    // ------------------------------------------------------------------
    // 状态查询
    // ------------------------------------------------------------------

    /** 查询单个包；内部仍然走批量接口，保证命令形式与复核完全一致。 */
    override suspend fun isSuspended(pkg: String): Boolean? =
        querySuspended(listOf(pkg))[pkg]

    /**
     * 一次 su 会话查询多个包：命令是 `dumpsys package <pkg> | grep suspended`。
     *
     * 解析规则：
     * - 输出里出现 `suspended=true` → 已挂起；
     * - `grep` 没匹配到时退出码为 1 且输出为空 → 未挂起；
     * - 超时 / 会话中断 / 其他异常 → `null`（查不出来，不代表未挂起）。
     */
    override suspend fun querySuspended(pkgs: List<String>): Map<String, Boolean?> {
        val distinct = pkgs.distinct()
        if (distinct.isEmpty()) return emptyMap()

        val valid = distinct.filter(::isValidPackageName)
        val commands = valid.map { "dumpsys package $it | grep suspended" }
        val shellResults = if (commands.isEmpty()) emptyList() else runner(commands)

        val result = LinkedHashMap<String, Boolean?>()
        valid.forEachIndexed { index, pkg ->
            result[pkg] = parseSuspended(shellResults.getOrNull(index))
        }
        // 包名不合法的也放进结果里，值是 null；调用方会把它当「查不出」处理
        distinct.forEach { pkg ->
            if (!result.containsKey(pkg)) result[pkg] = null
        }
        return result
    }

    /**
     * 解析 `dumpsys package ... | grep suspended` 的结果。
     *
     * 注意：包不存在时 `dumpsys` 什么都不输出、`grep` 退出码为 1，
     * 和「包存在但未挂起」长得一模一样，所以这里只能判成「未挂起」；
     * 真正确认包是否存在，会在随后执行 `pm suspend` 时由它的错误输出来说明。
     */
    private fun parseSuspended(result: ShellResult?): Boolean? {
        if (result == null || result.timedOut || result.skipped) return null
        if (result.stdout.contains("suspended=true", ignoreCase = true)) return true
        // grep 的 1 是「没匹配」，0 是「匹配到但可能全是 false」
        if (result.exit == 0 || result.exit == 1) return false
        return null
    }

    /**
     * 查询多个包当前**是否在运行**（有没有对应进程）。
     *
     * 为什么需要它：`pm suspend` 只暂停应用，不一定会杀掉进程/服务；`pm unsuspend` 之后，
     * 仍然活着的后台应用不需要也不应该再启动一次。只有进程没了（手机重启后的冷启动、
     * 被系统杀进程）才需要 `am start` 兜底。
     *
     * 实现：一次 `ps -A -o PID,NAME` 拿全进程列表，在 Kotlin 里按包名匹配。
     * 同时匹配主进程 `<pkg>` 和子进程 `<pkg>:xxx`，但不匹配 `com.foo.bar2` 这种前缀相同的包。
     *
     * 一次查询只开 **一个** su 会话，不会逐包起 su。
     *
     * @return 包名 → 是否在运行；`null` 表示查不出来，调用方应按冷启动处理
     */
    override suspend fun queryRunning(pkgs: List<String>): Map<String, Boolean?> {
        val distinct = pkgs.distinct()
        if (distinct.isEmpty()) return emptyMap()

        val valid = distinct.filter(::isValidPackageName)
        if (valid.isEmpty()) return distinct.associateWith { false }

        val psResult = runner(listOf("ps -A -o PID,NAME")).firstOrNull()
        if (psResult == null || psResult.timedOut || psResult.skipped || psResult.exit != 0) {
            Log.w(TAG, "查询进程失败（ps -A -o PID,NAME 没有成功返回），后台按冷启动处理")
            return distinct.associateWith { null }
        }

        val runningPackages = parseRunningPackages(psResult.stdout, valid)
        val result = distinct.associateWith { pkg -> pkg in runningPackages }
        val summary = result.entries.joinToString { "${it.key}=${if (it.value) "运行中" else "未运行"}" }
        Log.i(TAG, "进程检查：$summary")
        return result
    }

    // ------------------------------------------------------------------
    // 冻结 / 解冻
    // ------------------------------------------------------------------

    /**
     * 批量冻结。
     *
     * 顺序保证：返回值与入参去重后的顺序一致，界面可以按桌搭清单稳定展示。
     * 某个包失败（不存在、被保护、命令报错）只写进它自己的结果，**不影响其余包**。
     */
    override suspend fun suspendAll(pkgs: List<String>): List<PackageResult> {
        val distinct = pkgs.distinct()
        if (distinct.isEmpty()) return emptyList()

        val pending = ArrayList<String>()
        val results = LinkedHashMap<String, PackageResult>()

        // 任务 90JK：每次冻结前现解析一次「当前默认桌面」，换桌面后保护名单立刻跟着变。
        // 解析跑在 IO 上（LauncherProbe.current 内部强制 Dispatchers.IO），不会卡主线程。
        val launcherNow = LauncherProbe.current(appContext)
        val protectedNow = buildDefaultProtected(launcherNow)
        Log.i(TAG, "本次冻结的保护名单：$protectedNow（当前桌面=$launcherNow）")

        for (pkg in distinct) {
            when {
                !isValidPackageName(pkg) -> {
                    val failed = PackageResult.failed(pkg, "包名不合法，已跳过（未执行任何命令）")
                    results[pkg] = failed
                    emitFreezeAction(pkg, ACTION_SUSPEND, success = false)
                    Log.e(TAG, "拒绝冻结：$pkg 包名不合法")
                }

                // 硬防线：即使上层过滤漏了，也绝不对**当前默认桌面** / 系统 UI / 本 App 执行 suspend
                // （任务 90JK：桌面取运行时探测结果，换桌面后这里自动跟着变）
                pkg in protectedNow -> {
                    val failed = PackageResult.failed(pkg, "在保护名单中，拒绝冻结")
                    results[pkg] = failed
                    emitFreezeAction(pkg, ACTION_SUSPEND, success = false)
                    Log.e(TAG, "拒绝冻结：$pkg 在当前默认保护名单中（当前桌面=$launcherNow）")
                }

                else -> pending.add(pkg)
            }
        }

        if (pending.isNotEmpty()) {
            val commands = pending.map { "pm suspend --user 0 $it" }
            val shellResults = runner(commands)

            // 复核：命令成功不代表真的挂起了，必须再用 dumpsys 批量确认一次
            val states = querySuspended(pending)

            pending.forEachIndexed { index, pkg ->
                val commandResult = shellResults.getOrNull(index)
                val commandOk = commandResult?.success == true
                val state = states[pkg]

                val packageResult = when {
                    !commandOk -> PackageResult.failed(
                        pkg,
                        "pm suspend 执行失败：${describeShellFailure(commandResult)}"
                    )

                    state == true -> PackageResult(pkg, success = true)

                    state == false -> PackageResult.failed(
                        pkg,
                        "pm suspend 返回成功，但复核显示仍未挂起（suspended=false）"
                    )

                    else -> PackageResult(
                        pkg = pkg,
                        success = true,
                        reason = "pm suspend 返回成功；状态复核没有输出，无法二次确认"
                    )
                }

                results[pkg] = packageResult
                emitFreezeAction(pkg, ACTION_SUSPEND, packageResult.success)
                logPackageResult(ACTION_SUSPEND, packageResult)
            }
        }

        // 按输入顺序输出（去重后）
        return distinct.map { results.getValue(it) }
    }

    /**
     * 批量解冻。语义与 [suspendAll] 对称，但**不做保护名单过滤**：
     * 解冻是恢复性操作，即使某个包在保护名单里，解冻它也只有好处。
     */
    override suspend fun unsuspendAll(pkgs: List<String>): List<PackageResult> {
        val distinct = pkgs.distinct()
        if (distinct.isEmpty()) return emptyList()

        val pending = ArrayList<String>()
        val results = LinkedHashMap<String, PackageResult>()

        for (pkg in distinct) {
            if (!isValidPackageName(pkg)) {
                val failed = PackageResult.failed(pkg, "包名不合法，已跳过（未执行任何命令）")
                results[pkg] = failed
                emitFreezeAction(pkg, ACTION_UNSUSPEND, success = false)
                Log.e(TAG, "拒绝解冻：$pkg 包名不合法")
            } else {
                pending.add(pkg)
            }
        }

        if (pending.isNotEmpty()) {
            val commands = pending.map { "pm unsuspend --user 0 $it" }
            val shellResults = runner(commands)
            val states = querySuspended(pending)

            pending.forEachIndexed { index, pkg ->
                val commandResult = shellResults.getOrNull(index)
                val commandOk = commandResult?.success == true
                val state = states[pkg]

                val packageResult = when {
                    !commandOk -> PackageResult.failed(
                        pkg,
                        "pm unsuspend 执行失败：${describeShellFailure(commandResult)}"
                    )

                    state == false -> PackageResult(pkg, success = true)

                    state == true -> PackageResult.failed(
                        pkg,
                        "pm unsuspend 返回成功，但复核显示仍处于挂起状态（suspended=true）"
                    )

                    else -> PackageResult(
                        pkg = pkg,
                        success = true,
                        reason = "pm unsuspend 返回成功；状态复核没有输出，无法二次确认"
                    )
                }

                results[pkg] = packageResult
                emitFreezeAction(pkg, ACTION_UNSUSPEND, packageResult.success)
                logPackageResult(ACTION_UNSUSPEND, packageResult)
            }
        }

        return distinct.map { results.getValue(it) }
    }

    // ------------------------------------------------------------------
    // 启动应用（F-02 三级策略）
    // ------------------------------------------------------------------

    /**
     * 启动一个应用。
     *
     * 配置里只有包名，而 `am start -n` 必须给组件名，所以：
     * 1. `cmd package resolve-activity --brief <pkg>` 解析组件；
     * 2. `am start -n <组件>`；
     * 3. 任一步失败 → `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`；
     * 4. 仍失败 → 中文原因 + `DebugEvent.FreezeAction` + `DebugEvent.Error`。
     */
    override suspend fun launch(pkg: String): LaunchResult {
        if (!isValidPackageName(pkg)) {
            return launchFailed(pkg, "包名不合法，无法启动")
        }

        var lastFailure = "没有拿到任何命令结果"

        // ── 第一级：解析组件名 → am start -n ──────────────────────────────
        val resolveCommand = "cmd package resolve-activity --brief $pkg"
        val resolveResult = runner(listOf(resolveCommand)).firstOrNull()
        val component = resolveResult
            ?.takeIf { it.success }
            ?.stdout
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.lastOrNull { it.contains("/") && !it.startsWith("priority=") }

        if (component != null) {
            val startCommand = "am start -n $component"
            val startResult = runner(listOf(startCommand)).firstOrNull()
            if (startResult != null && startResult.success && !looksLikeAmError(startResult.stdout)) {
                Log.i(TAG, "启动 $pkg 成功：$component（第一级 resolve-activity）")
                RingLog.info(TAG, "launch $pkg：成功（$component）")
                emitFreezeAction(pkg, ACTION_LAUNCH, success = true)
                return LaunchResult(
                    pkg = pkg,
                    success = true,
                    method = LaunchMethod.RESOLVE_ACTIVITY,
                    component = component
                )
            }
            lastFailure = "am start -n $component 失败：${describeShellFailure(startResult)}"
            Log.w(TAG, "启动 $pkg 的第一级失败：$lastFailure")
        } else {
            lastFailure = "resolve-activity 没解析出组件：${describeShellFailure(resolveResult)}"
            Log.w(TAG, "启动 $pkg 的第一级失败：$lastFailure")
        }

        // ── 第二级：monkey 回退 ─────────────────────────────────────────
        val monkeyCommand = "monkey -p $pkg -c android.intent.category.LAUNCHER 1"
        val monkeyResult = runner(listOf(monkeyCommand)).firstOrNull()
        val monkeyOk = monkeyResult != null &&
            monkeyResult.success &&
            monkeyResult.stdout.contains("Events injected", ignoreCase = true)
        if (monkeyOk) {
            Log.i(TAG, "启动 $pkg 成功：monkey 回退（第一级失败原因：$lastFailure）")
            RingLog.info(TAG, "launch $pkg：成功（monkey 回退）")
            emitFreezeAction(pkg, ACTION_LAUNCH, success = true)
            return LaunchResult(
                pkg = pkg,
                success = true,
                method = LaunchMethod.MONKEY,
                component = null
            )
        }

        // ── 第三级：明确失败，绝不静默 ────────────────────────────────
        val monkeyFailure = "monkey 回退也失败：${describeShellFailure(monkeyResult)}"
        val reason = "$lastFailure；$monkeyFailure"
        Log.e(TAG, "启动 $pkg 失败：$reason")
        RingLog.error(TAG, "launch $pkg：失败（$reason）")
        return launchFailed(pkg, reason)
    }

    /** 启动失败的统一出口：写日志 + DebugBus，然后把中文原因交给界面。 */
    private fun launchFailed(pkg: String, reason: String): LaunchResult {
        emitFreezeAction(pkg, ACTION_LAUNCH, success = false)
        DebugBus.emit { DebugEvent.Error(TAG, "启动 $pkg 失败：$reason") }
        return LaunchResult(pkg = pkg, success = false, reason = reason)
    }

    /**
     * `am start` 有时退出码是 0，但输出里写了 Error/Exception。
     * 只看退出码会误判成「启动成功」，所以这里再扫一遍输出。
     */
    private fun looksLikeAmError(stdout: String): Boolean {
        val text = stdout.lowercase()
        return text.contains("error:") ||
            text.contains("exception") ||
            text.contains("unable to resolve intent") ||
            text.contains("activity not started")
    }

    // ------------------------------------------------------------------
    // 应用名 / 包名校验
    // ------------------------------------------------------------------

    /**
     * 取应用在桌面上显示的名字；取不到就返回包名本身（界面绝不能因此崩溃）。
     *
     * 这是给界面显示 `<应用名>：成功/失败（原因）` 用的。
     */
    fun appLabel(pkg: String): String {
        return try {
            val info = appContext.packageManager.getApplicationInfo(pkg, 0)
            appContext.packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (e: PackageManager.NameNotFoundException) {
            pkg
        } catch (e: Exception) {
            pkg
        }
    }

    /** 包名是否合法：防止把用户输入的任意文本拼进 root 命令（命令注入）。 */
    fun isValidPackageName(pkg: String): Boolean = PACKAGE_NAME_PATTERN.matches(pkg)

    /** 统一的命令失败描述：stderr 优先，其次 stdout，最后才是退出码。 */
    private fun describeShellFailure(result: ShellResult?): String {
        if (result == null) return "没有拿到命令结果"
        if (result.timedOut) return "命令超时（${RootShell.COMMAND_TIMEOUT_MS / 1000} 秒）"
        if (result.skipped) return result.stderr.ifBlank { "命令未执行" }
        val detail = result.stderr.trim().ifBlank { result.stdout.trim() }
        if (detail.isNotBlank()) return detail
        return "退出码 ${result.exit}，没有输出"
    }

    /** 逐包写一条 FreezeAction（Debug 关闭时 emit 内部直接返回，不构造对象）。 */
    private fun emitFreezeAction(pkg: String, action: String, success: Boolean) {
        DebugBus.emit {
            DebugEvent.FreezeAction(pkg = pkg, action = action, success = success)
        }
    }

    /** 逐包写日志：`adb logcat -s PackageRepo` 能看到每一次动作。 */
    private fun logPackageResult(action: String, result: PackageResult) {
        val text = if (result.success) {
            "成功${result.reason?.let { "（$it）" } ?: ""}"
        } else {
            "失败（${result.reason.orEmpty()}）"
        }
        val line = "$action ${result.pkg}：$text"
        // 任务 12 起同步一份到 RingLog：日志页能直接看到「点一次桌面模式冻结了哪几个包」，
        // 不用连电脑看 logcat。
        if (result.success) {
            Log.i(TAG, line)
            RingLog.info(TAG, line)
        } else {
            Log.e(TAG, line)
            RingLog.error(TAG, line)
        }
    }

    companion object {
        /** 日志 tag：`adb logcat -s PackageRepo`。 */
        const val TAG: String = "PackageRepo"

        /** 冻结动作名，写进 `DebugEvent.FreezeAction.action`。 */
        const val ACTION_SUSPEND: String = "suspend"

        /** 解冻动作名。 */
        const val ACTION_UNSUSPEND: String = "unsuspend"

        /** 启动动作名。 */
        const val ACTION_LAUNCH: String = "launch"

        /** Android 包名：至少两段，每段字母开头，只允许字母数字下划线。 */
        private val PACKAGE_NAME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    }
}

/**
 * 从 `ps -A -o PID,NAME` 的输出里解析出 [pkgs] 中哪些包在运行。
 *
 * 匹配规则：
 * - 主进程名等于包名（`com.example.app`）；
 * - 或子进程以「包名 + 冒号」开头（`com.example.app:remote`）；
 * - **不**匹配前缀相同的另一个包（`com.example.app2` 不算 `com.example.app`）。
 *
 * 单独抽成顶层函数是为了能在 JVM 单测里直接验证，不需要真机。
 */
internal fun parseRunningPackages(psOutput: String, pkgs: Collection<String>): Set<String> {
    val candidates = pkgs.toSet()
    val result = linkedSetOf<String>()
    for (line in psOutput.lineSequence()) {
        val columns = line.trim().split(WHITESPACE)
        if (columns.size < 2) continue
        val name = columns.last()
        if (name == "NAME" || name.isBlank()) continue
        for (pkg in candidates) {
            if (name == pkg || name.startsWith("$pkg:")) {
                result += pkg
            }
        }
    }
    return result
}

/** `ps` 输出的列分隔符（可能是多个空格或制表符）。 */
private val WHITESPACE = Regex("\\s+")

