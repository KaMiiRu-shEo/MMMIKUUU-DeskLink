package com.mmmikuuu.desklink.core

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.mmmikuuu.desklink.data.PACKAGE_LIVE2D
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * 桌宠悬浮窗开关（任务 90JO）。
 *
 * 背景：设置页把「前台应用 / 后台应用」整组隐藏之后，同一位置改成「桌宠应用 + 显示桌宠」。
 * 桌宠的语义只有一条：**让选中的那个应用能显示悬浮窗**。所以本类只做四件事：
 * 1. 判断桌宠应用有没有装（没装就置灰，不去执行任何 root 命令）；
 * 2. 判断它此刻在不在运行（一次 ps，绝不逐包起 su）；
 * 3. 没运行 → 先启动，再 `appops set <pkg> SYSTEM_ALERT_WINDOW allow`；
 * 4. 已在运行 → **只**切 appops，绝不重启（重启会把桌宠摆好的位置与状态全丢掉）。
 *
 * 硬性约束：
 * - 所有函数内部都切到 Dispatchers.IO，界面线程只调用、不执行命令（任务铁律 4）；
 * - 任何失败都返回中文原因，由界面把开关弹回去并显示，绝不允许静默失败；
 * - 本文件里的纯逻辑（planPetEnable / petTargetState / parseAppOpsMode）故意不碰 Android API，
 *   这样可以在 JVM 单测里直接验证「未运行 / 已运行」两条分支和 appops 输出解析。
 */

/** 打开桌宠时实际要走的路径：先启动再放权，还是只放权。 */
enum class PetEnablePlan {
    /** 应用当前没在运行：先 launch，再 appops allow。 */
    LAUNCH_THEN_ALLOW,

    /** 应用已经在运行：只改 appops，绝不重启。 */
    ALLOW_ONLY
}

/** 当前选中的桌宠应用处于哪种状态。 */
enum class PetTargetState {
    /** 还没选应用（包名为空）。 */
    NOT_SELECTED,

    /** 选了，但设备上没装（被卸载 / 换了手机）。 */
    NOT_INSTALLED,

    /** 可以正常开关。 */
    READY
}

/** appops 里本任务唯一关心的操作名。 */
const val PET_APP_OPS_OP: String = "SYSTEM_ALERT_WINDOW"

/** 默认桌宠应用（与老配置里的后台应用是同一个包，见 Models.kt 的 PACKAGE_LIVE2D）。 */
const val PET_DEFAULT_PACKAGE: String = PACKAGE_LIVE2D

/**
 * 选择「打开桌宠」时的路径。
 *
 * @param running [PackageOps.queryRunning] 的结果；null 表示查不出来 —— 查不出来按**没运行**处理，
 *   宁可多启动一次界面，也不能出现「开关打开了、桌宠却没出现」。
 */
fun planPetEnable(running: Boolean?): PetEnablePlan =
    if (running == true) PetEnablePlan.ALLOW_ONLY else PetEnablePlan.LAUNCH_THEN_ALLOW

/** 判断当前配置能不能当桌宠用（空包名 / 未安装都要降级成界面上的置灰）。 */
fun petTargetState(petPackage: String, installed: Boolean): PetTargetState = when {
    petPackage.isBlank() -> PetTargetState.NOT_SELECTED
    !installed -> PetTargetState.NOT_INSTALLED
    else -> PetTargetState.READY
}

/**
 * 解析 `appops get <pkg> SYSTEM_ALERT_WINDOW` 的输出。
 *
 * 实测输出形如：
 * - `SYSTEM_ALERT_WINDOW: allow; time=+1m2s ago`
 * - `SYSTEM_ALERT_WINDOW: ignore`
 * - `No operations.`（这个操作从没被设置过）
 *
 * @return 小写的模式名（allow / ignore / deny / default / foreground）；解析不出来返回 null
 */
fun parseAppOpsMode(stdout: String): String? {
    val line = stdout.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith(PET_APP_OPS_OP + ":") || it.startsWith(PET_APP_OPS_OP + " ") }
        ?: return null
    val raw = line.substringAfter(':', "").trim()
    if (raw.isEmpty()) return null
    val mode = raw.substringBefore(';').trim().lowercase()
    return mode.ifEmpty { null }
}

/** 只有 allow / foreground 才算「悬浮窗已放开」；default 仍按未放开处理。 */
fun isOverlayAllowed(mode: String?): Boolean =
    mode == "allow" || mode == "foreground"

/** 一次开关操作的结果。界面据此决定开关停在哪个位置、显示哪句中文。 */
data class PetToggleResult(
    /** 命令是否全部成功。 */
    val success: Boolean,
    /** 成功时悬浮窗权限的最终状态（开 = true）。 */
    val overlayEnabled: Boolean,
    /** 这次是否真的启动了应用（只在「未运行」分支可能为 true）。 */
    val launched: Boolean,
    /** 成功说明或失败原因，一定是中文，可直接显示。 */
    val message: String
)

/** 桌宠开关控制器；所有耗时操作都切到 IO 线程。 */
class PetOverlayController(
    context: Context,
    /** 包操作；单测可以注入假实现，生产就是 PackageRepo。 */
    private val packages: PackageOps = PackageRepo(context),
    /** root 命令执行器；生产就是 RootShell.execBatch。 */
    private val runner: suspend (List<String>) -> List<ShellResult> = { commands ->
        RootShell.execBatch(commands)
    }
) {

    private val appContext: Context = context.applicationContext

    /** root 探测结果缓存：一次会话只探一次，避免每点一下开关都重跑 id。 */
    @Volatile
    private var rootChecked: Boolean? = null

    /** 应用是否已安装（纯 PackageManager 查询，必须在 IO 上调用）。 */
    fun isInstalled(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return try {
            appContext.packageManager.getApplicationInfo(pkg, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        } catch (e: Exception) {
            Log.w(TAG, "查询桌宠应用是否安装失败：${e.message}")
            false
        }
    }

    /** 读应用名；查不到就返回包名（界面永远有字可显示）。 */
    fun appLabel(pkg: String): String {
        if (pkg.isBlank()) return pkg
        return try {
            val info = appContext.packageManager.getApplicationInfo(pkg, 0)
            appContext.packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (e: Exception) {
            pkg
        }
    }

    /**
     * root 是否可用：跑一次 `id`，退出码 0 且输出含 uid=0 才算。
     *
     * 必须走 RootShell（自带 su 三种形式自检与超时），绝不自己 ProcessBuilder("su")。
     */
    suspend fun isRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        rootChecked?.let { return@withContext it }
        val result = try {
            runner(listOf("id")).firstOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "root 探测异常：${e.message}")
            null
        }
        val available = result != null && result.success && result.stdout.contains("uid=0")
        rootChecked = available
        Log.i(TAG, "root 探测：${if (available) "可用" else "不可用"}")
        available
    }

    /**
     * 读当前悬浮窗权限状态。
     *
     * @return true = 已放开；false = 未放开；null = 查不出（命令失败 / 没有 root）
     */
    suspend fun queryOverlayAllowed(pkg: String): Boolean? = withContext(Dispatchers.IO) {
        val name = pkg.trim()
        if (name.isEmpty()) return@withContext null
        val result = try {
            runner(listOf("appops get $name $PET_APP_OPS_OP")).firstOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "读取悬浮窗权限异常：${e.message}")
            null
        }
        if (result == null || !result.success) {
            Log.w(TAG, "读取悬浮窗权限失败：${describeShell(result)}")
            return@withContext null
        }
        parseAppOpsMode(result.stdout)?.let(::isOverlayAllowed)
    }

    /**
     * 打开 / 关闭桌宠。
     *
     * 打开时严格按 [planPetEnable] 分支：未运行才 launch，已运行只切权限。
     * 失败时不做任何补救动作（不杀进程、不强行再启动），把中文原因交给界面。
     */
    suspend fun setEnabled(petPackage: String, enabled: Boolean): PetToggleResult =
        withContext(Dispatchers.IO) {
            val name = petPackage.trim()
            if (name.isEmpty()) {
                return@withContext fail("还没有选择桌宠应用")
            }
            if (!isInstalled(name)) {
                return@withContext fail("桌宠应用未安装或已被卸载：$name")
            }
            if (!isRootAvailable()) {
                return@withContext fail("没有 root 权限，无法切换悬浮窗权限")
            }

            if (!enabled) {
                val result = runAppOps(name, "ignore")
                return@withContext if (result.success) {
                    Log.i(TAG, "已关闭桌宠：$name 的悬浮窗权限改为 ignore（不杀进程）")
                    PetToggleResult(
                        success = true,
                        overlayEnabled = false,
                        launched = false,
                        message = "已关闭桌宠：悬浮窗权限已收回，应用进程保持运行"
                    )
                } else {
                    fail("关闭悬浮窗权限失败：" + describeShell(result.result))
                }
            }

            val running = try {
                packages.queryRunning(listOf(name))[name]
            } catch (e: Exception) {
                Log.w(TAG, "查询桌宠是否在运行失败，按未运行处理：${e.message}")
                null
            }
            val plan = planPetEnable(running)
            var launched = false
            if (plan == PetEnablePlan.LAUNCH_THEN_ALLOW) {
                val launch = packages.launch(name)
                if (!launch.success) {
                    val reason = launch.reason?.takeIf { it.isNotBlank() } ?: "没有给出原因"
                    return@withContext fail("启动桌宠应用失败：$reason")
                }
                launched = true
                Log.i(TAG, "桌宠未运行 → 已启动 $name（${launch.method}）")
            } else {
                Log.i(TAG, "桌宠已在运行 → 只切换悬浮窗权限，不重启 $name")
            }

            val result = runAppOps(name, "allow")
            if (!result.success) {
                return@withContext fail("放开悬浮窗权限失败：" + describeShell(result.result))
            }
            val message = if (launched) {
                "已开启桌宠：应用未运行，已启动并放开悬浮窗权限"
            } else {
                "已开启桌宠：应用本来就在运行，这次只放开权限，没有重启"
            }
            Log.i(TAG, message)
            PetToggleResult(
                success = true,
                overlayEnabled = true,
                launched = launched,
                message = message
            )
        }

    /** 执行一条 appops 命令。 */
    private suspend fun runAppOps(pkg: String, mode: String): AppOpsRun {
        val command = "appops set $pkg $PET_APP_OPS_OP $mode"
        val result = try {
            runner(listOf(command)).firstOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "执行 $command 异常：${e.message}")
            null
        }
        val ok = result != null && result.success
        return AppOpsRun(success = ok, result = result)
    }

    /** 一条 appops 命令的结果（内部用）。 */
    private data class AppOpsRun(val success: Boolean, val result: ShellResult?)

    private fun fail(message: String): PetToggleResult {
        Log.w(TAG, message)
        return PetToggleResult(
            success = false,
            overlayEnabled = false,
            launched = false,
            message = message
        )
    }

    /** 把 ShellResult 翻成一句中文原因（超时 / 没执行 / 退出码 + stderr 摘要）。 */
    private fun describeShell(result: ShellResult?): String {
        if (result == null) return "没有拿到命令结果"
        if (result.timedOut) return "命令超时（${RootShell.COMMAND_TIMEOUT_MS / 1000} 秒）"
        if (result.skipped) return "命令没有执行（前一条命令超时或会话中断）"
        val stderr = result.stderr.trim().take(120)
        return if (stderr.isEmpty()) "退出码=${result.exit}" else "退出码=${result.exit}：$stderr"
    }

    companion object {
        /** 日志 tag：adb logcat -s PetOverlayController。 */
        const val TAG: String = "PetOverlayController"
    }
}


/**
 * 桌搭模式切换时要同步的桌宠动作（任务 90JO 第二轮）。
 *
 * 为什么抽接口：状态机（ModeController）不持有 Context，也不该认识 appops；
 * 它只需要在「进桌搭 / 离桌搭」时喊一声。生产实现是 [AndroidPetModeActions]，
 * 单测注入假实现即可断言「有没有跟着模式走」。
 */
interface PetModeActions {
    /**
     * 把桌宠同步到目标状态。
     *
     * @param petPackage 当前选中的桌宠包名（空 = 没选）
     * @param deskMode true = 进入桌搭（显示）；false = 离开桌搭（隐藏）
     * @return 是否真的成功执行；失败不抛异常，由调用方只记日志
     */
    suspend fun sync(petPackage: String, deskMode: Boolean): Boolean
}

/**
 * 生产实现：直接复用 [PetOverlayController]。
 *
 * 语义与手动开关完全一致：未运行先启动，已运行只切权限；隐藏只收权限、不杀进程。
 * 失败（没选 / 没装 / 没 root / 命令失败）只写日志，**绝不阻塞模式切换**。
 */
class AndroidPetModeActions(
    context: Context,
    private val controller: PetOverlayController = PetOverlayController(context)
) : PetModeActions {

    override suspend fun sync(petPackage: String, deskMode: Boolean): Boolean {
        val pkg = petPackage.trim()
        if (pkg.isEmpty()) {
            Log.i(TAG, "桌搭模式同步桌宠：还没有选择应用，跳过")
            return false
        }
        if (!controller.isInstalled(pkg)) {
            Log.w(TAG, "桌搭模式同步桌宠：$pkg 未安装，跳过")
            return false
        }
        val result = controller.setEnabled(pkg, deskMode)
        if (result.success) {
            Log.i(
                TAG,
                "桌搭模式同步桌宠：$pkg → " + (if (deskMode) "显示" else "隐藏") +
                    "（" + result.message + "）"
            )
        } else {
            Log.w(TAG, "桌搭模式同步桌宠失败（不影响模式切换）：" + result.message)
        }
        return result.success
    }

    private companion object {
        const val TAG: String = "AndroidPetModeActions"
    }
}

/** 单测 / 极端降级用的空实现：永远返回「没做」。 */
object NoopPetModeActions : PetModeActions {
    override suspend fun sync(petPackage: String, deskMode: Boolean): Boolean = false
}
