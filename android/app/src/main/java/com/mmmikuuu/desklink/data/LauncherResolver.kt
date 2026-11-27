package com.mmmikuuu.desklink.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * 当前默认桌面探测（任务 90JK）。
 *
 * 背景：以前把桌面写死成 MIUI 桌面，结果换了第三方桌面后，新桌面不在保护名单里，
 * 桌搭模式冻结时可能把它冻掉 → 黑屏。这里改成**运行时用系统 API 解析**。
 *
 * 三条纪律：
 * 1. 全工程唯一允许出现的桌面包名，是回退常量 [PACKAGE_LAUNCHER_FALLBACK]；
 *    绝不去"猜一组常见桌面"；
 * 2. 解析一律走 `PackageManager.resolveActivity(ACTION_MAIN + CATEGORY_HOME, MATCH_DEFAULT_ONLY)`，
 *    由系统告诉我们当前默认桌面是谁；
 * 3. **不许在主线程调用**——碰 [PackageManager] 的两个入口都写明了调用线程要求，
 *    推荐一律走挂起版 [currentLauncherPackage]（内部强制 `Dispatchers.IO`）。
 *
 * 为什么把逻辑拆成"纯函数 + 碰系统的一层"：
 * 纯函数可以在电脑上的 JVM 单测里直接跑（不需要真机、不需要 PackageManager 实例），
 * 这样"解析失败回退""换桌面后保护名单跟着变"这两条才有可验证的证据。
 */

/** 日志 tag：`adb logcat -s LauncherResolver`。 */
const val TAG_LAUNCHER: String = "LauncherResolver"

/**
 * 纯函数 ①：把「解析结果」变成「最终要用的桌面包名」。
 *
 * 解析结果为空 / 全是空白时，退回 [PACKAGE_LAUNCHER_FALLBACK]，并写一条中文日志说明原因。
 * 不允许因为探测失败就"不保护任何桌面"——那等于把黑屏风险重新放回来。
 *
 * @param resolved 系统解析出来的包名；null 或空白表示没解析到
 * @param source 解析来源（只进日志，方便排查是哪条路径失败的）
 */
fun resolveLauncherOrFallback(resolved: String?, source: String = "系统解析"): String {
    val trimmed = resolved?.trim().orEmpty()
    if (trimmed.isNotEmpty()) return trimmed
    Log.w(TAG_LAUNCHER, "当前默认桌面探测失败，已退回默认：$PACKAGE_LAUNCHER_FALLBACK（来源：$source）")
    return PACKAGE_LAUNCHER_FALLBACK
}

/**
 * 纯函数 ②：默认保护名单 = 本 App + 系统 UI + **当前默认桌面**。
 *
 * 顺序固定（本 App、SystemUI、桌面），因为应用选择器的「保护名单」分组按这个顺序展示；
 * 去空白、去重，避免同一个包重复出现。
 */
fun buildDefaultProtected(launcherPackage: String): List<String> =
    listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI, launcherPackage)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

/**
 * 纯函数 ③：合并「默认保护名单」与「用户配置的保护名单」。
 *
 * 两边的语义没有变化：默认名单是硬保护（永远拒冻），用户配置是额外保护。
 * 合并规则：去空白、去重、保留先出现的顺序。
 */
fun mergeProtected(defaults: List<String>, configured: List<String>): Set<String> =
    (defaults + configured)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toSet()

/**
 * 纯函数 ④：**注入一个探测函数**，算出当前的默认保护名单。
 *
 * 用途有两个：单测里注入假探测函数模拟"换了桌面"；极端场景（拿不到 Context 又确实需要
 * 一份默认名单）可以传 `{ null }` 明确拿到回退名单。
 * 探测函数抛异常时按"探测失败"处理，绝不把异常抛给调用方。
 */
fun defaultProtectedFrom(resolve: () -> String?): List<String> {
    val resolved = try {
        resolve()
    } catch (e: Exception) {
        Log.e(TAG_LAUNCHER, "当前默认桌面探测抛出异常，按探测失败处理：${e.message}", e)
        null
    }
    return buildDefaultProtected(resolveLauncherOrFallback(resolved, "注入的探测函数"))
}

/**
 * 真正碰 [PackageManager] 的一层：返回解析到的包名，解析不到返回 null。
 *
 * 用的是系统 API，不是包名猜测：
 * `Intent(ACTION_MAIN).addCategory(CATEGORY_HOME)` + `MATCH_DEFAULT_ONLY` 拿到的就是
 * 用户当前设置的默认桌面（换桌面后立刻生效）。
 *
 * **只允许在 IO 线程 / 协程里调用**（`resolveActivity` 会跨进程查系统服务）。
 */
fun queryLauncherPackage(packageManager: PackageManager): String? {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    return try {
        packageManager
            .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo
            ?.packageName
            ?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        Log.e(TAG_LAUNCHER, "解析默认桌面时出错：${e.message}", e)
        null
    }
}

/**
 * 阻塞解析一次当前默认桌面（失败时回退）。
 *
 * **只允许在 IO 线程 / 协程里调用**。界面与状态机请优先用挂起版 [currentLauncherPackage]。
 */
fun resolveLauncherPackage(context: Context): String =
    resolveLauncherOrFallback(
        queryLauncherPackage(context.packageManager),
        "PackageManager.resolveActivity"
    )

/**
 * 挂起版：**推荐入口**，内部强制跑在 `Dispatchers.IO`，不可能在主线程碰 PackageManager。
 */
suspend fun currentLauncherPackage(context: Context): String =
    withContext(Dispatchers.IO) { resolveLauncherPackage(context) }

/**
 * 进程级探测缓存。
 *
 * 为什么需要缓存：保护名单在"每次合并"时都要算一次，但拿不到 Context 的地方（迁移函数、
 * 应用选择器的纯逻辑层）没法现场解析。这里存一份最近一次成功解析的结果。
 *
 * 规则：
 * - [current] / [currentBlocking] 每次都会**重新解析**（换桌面立刻生效），并顺手刷新缓存；
 * - [cachedOrFallback] 只给拿不到 Context 的极端场景用：有缓存用缓存，没有就回退并写日志。
 */
object LauncherProbe {

    /** 最近一次解析到的桌面包名；null 表示还没成功解析过。 */
    @Volatile
    private var cached: String? = null

    /** 上一次打过日志的值，避免每次合并名单都刷一条一样的日志。 */
    @Volatile
    private var lastLogged: String? = null

    /** 只读缓存（可能为 null）。 */
    fun cachedOrNull(): String? = cached

    /** 挂起版：强制 IO 解析并刷新缓存。 */
    suspend fun current(context: Context): String = withContext(Dispatchers.IO) { refresh(context) }

    /** 阻塞版：**只允许在 IO 线程 / 协程里调用**，解析并刷新缓存。 */
    fun currentBlocking(context: Context): String = refresh(context)

    /** 拿不到 Context 时的兜底：有缓存用缓存，没有就回退并写中文日志。 */
    fun cachedOrFallback(): String {
        cached?.let { return it }
        Log.w(TAG_LAUNCHER, "当前默认桌面探测失败，已退回默认：$PACKAGE_LAUNCHER_FALLBACK（来源：缓存未就绪）")
        return PACKAGE_LAUNCHER_FALLBACK
    }

    /** 手动写入缓存（单测 / 调试用）。 */
    fun update(value: String?) {
        cached = value
    }

    /** 清掉缓存（例如桌面刚被切换时）。 */
    fun invalidate() {
        cached = null
    }

    private fun refresh(context: Context): String {
        val value = resolveLauncherPackage(context)
        cached = value
        if (lastLogged != value) {
            Log.i(TAG_LAUNCHER, "当前默认桌面：$value")
            lastLogged = value
        }
        return value
    }
}
