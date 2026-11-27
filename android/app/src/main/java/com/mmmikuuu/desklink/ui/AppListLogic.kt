package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.data.LauncherProbe
import com.mmmikuuu.desklink.data.PACKAGE_SELF
import com.mmmikuuu.desklink.data.buildDefaultProtected
import java.text.Collator
import java.util.Locale

/**
 * 应用选择器的纯逻辑层（任务 12）。
 *
 * 这里**不碰 PackageManager**：Activity 负责把「包名 + 应用名 + flags」读出来，
 * 筛选与排序放在这里，才能在 JVM 单测里验证「系统应用一个都不许进列表」这条硬性要求。
 */

/** `ApplicationInfo.FLAG_SYSTEM` 的值：预装在系统分区里的应用。 */
internal const val APP_FLAG_SYSTEM: Int = 0x00000001

/**
 * `ApplicationInfo.FLAG_UPDATED_SYSTEM_APP` 的值：系统应用被用户从商店更新过。
 *
 * 这种包既带 FLAG_SYSTEM 也可能单独带这个标记；一起判掉，免得「更新过的系统应用」混进列表。
 */
internal const val APP_FLAG_UPDATED_SYSTEM: Int = 0x00000080

/**
 * 列表里一个可选的应用。
 *
 * @param pkg 包名（真正写进 DeskSetup 的东西）
 * @param label 桌面显示的名字，取不到时就是包名
 */
internal data class SelectableApp(val pkg: String, val label: String)

/**
 * 保护名单里的一行：只用于「灰色不可选」的展示，永远不会被写进 DeskSetup。
 *
 * @param pkg 包名
 * @param label 应用名；取不到就是包名
 */
internal data class ProtectedApp(val pkg: String, val label: String)

/**
 * 是不是系统应用。
 *
 * 硬性要求 3：应用选择器**不许**把系统应用列出来。判断用 flags 位，
 * 不靠包名前缀猜（`com.android.*` 只是巧合，第三方也可能用）。
 */
internal fun isSystemApp(flags: Int): Boolean =
    (flags and APP_FLAG_SYSTEM) != 0 || (flags and APP_FLAG_UPDATED_SYSTEM) != 0

/**
 * 这个包能不能出现在可选列表里。
 *
 * 两个条件缺一不可：不是系统应用、且不是本 App 自己。
 * 本 App 自己必须排除，是因为「冻结自己」等于把解冻别人的工具也冻结了。
 */
internal fun isSelectableApp(pkg: String, flags: Int, selfPackage: String = PACKAGE_SELF): Boolean =
    !isSystemApp(flags) && pkg != selfPackage

/**
 * 搜索：按应用名或包名做**不区分大小写**的包含匹配。
 *
 * 空关键字返回原列表（不复制，省一次分配）；同时输入中文名或包名片段都能搜到。
 */
internal fun filterApps(apps: List<SelectableApp>, query: String): List<SelectableApp> {
    val keyword = query.trim()
    if (keyword.isEmpty()) return apps
    return apps.filter { app ->
        app.label.contains(keyword, ignoreCase = true) || app.pkg.contains(keyword, ignoreCase = true)
    }
}

/**
 * 按应用名排序（中文用拼音序）。
 *
 * 用 [Collator] 而不是默认的字典序：默认序会把「微信」「支付宝」按 Unicode 码点乱排，
 * 中文用户找应用时是按拼音找的。排序失败（极端语言环境）就退回字典序，绝不抛异常。
 */
internal fun sortApps(apps: List<SelectableApp>): List<SelectableApp> {
    val collator = try {
        Collator.getInstance(Locale.CHINA)
    } catch (e: Exception) {
        null
    }
    return if (collator == null) {
        apps.sortedBy { it.label }
    } else {
        apps.sortedWith { left, right -> collator.compare(left.label, right.label) }
    }
}

/**
 * 保护名单的展示行（本 App / 系统 UI / **当前默认桌面**）。
 *
 * 这三项是系统应用，本来就被 [isSelectableApp] 挡在可选列表之外；
 * 这里单独列出来是给用户一个明确交代 —— 「它们不可选」比「列表里找不到」更让人放心。
 *
 * 任务 90JK：第三项不再写死旧桌面包名，改为运行时探测到的当前默认桌面
 * （调用方在 IO 上探测好之后传进来；不传则用探测缓存，缓存没有就回退并写中文日志）。
 *
 * @param labelOf 取应用名；查不到返回 null 时用包名兜底
 * @param launcherPackage 当前默认桌面包名；由调用方在 IO 线程解析后传入
 */
internal fun protectedAppRows(
    labelOf: (String) -> String?,
    launcherPackage: String = LauncherProbe.cachedOrFallback()
): List<ProtectedApp> =
    buildDefaultProtected(launcherPackage)
        .map { pkg -> ProtectedApp(pkg = pkg, label = labelOf(pkg) ?: pkg) }

/**
 * 勾选/取消勾选一个应用之后的「前台集合」。
 *
 * 规则（任务 12）：前台**单选**。点已选中的那个 = 取消选择（允许「暂时不配前台」）。
 */
internal fun toggleForeground(current: String?, pkg: String): String? =
    if (current == pkg) null else pkg

/**
 * 勾选/取消勾选一个应用之后的「后台集合」。
 *
 * 规则（任务 12）：后台**多选**，用 List 保存是为了让 JSON 里的顺序稳定（用户勾选顺序即启动顺序）。
 * 同一个包只留一份；如果它刚好是前台应用，勾进后台时会把前台清掉（一个应用不能同时占两个位置）。
 */
internal fun toggleBackground(current: List<String>, pkg: String): List<String> =
    if (current.contains(pkg)) current.filterNot { it == pkg } else current + pkg

/**
 * 前台/后台互斥的收尾处理。
 *
 * 典型场景：A 原本是前台，用户又把 A 勾进后台 —— 此时前台必须让位，否则同一个包会
 * 既被当「前台置顶」又被当「后台悬浮」，桌搭模式会出现两次启动。
 *
 * @return 处理好互斥的 DeskSetup 两份列表（前台可能被清成 null）
 */
internal fun resolveDeskSelection(
    foreground: String?,
    background: List<String>
): Pair<String?, List<String>> {
    val dedupedBackground = background.distinct()
    val fixedForeground = foreground?.takeIf { it.isNotBlank() && it !in dedupedBackground }
    return fixedForeground to dedupedBackground
}
