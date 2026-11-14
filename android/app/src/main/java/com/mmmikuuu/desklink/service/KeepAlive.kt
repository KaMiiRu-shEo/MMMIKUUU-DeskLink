package com.mmmikuuu.desklink.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * 保活四道门的检测与入口（任务 15 第 1 条）。
 *
 * ### 为什么是四道门
 * 标准 Android 只有「电池优化白名单」一道；本机是 Xiaomi HyperOS / Android 15，
 * 厂商在上面又加了三道（台账第 54 条）：
 *
 * | 门 | Android 标准 | HyperOS | 不开的典型症状 |
 * |---|---|---|---|
 * | 电池优化白名单 | 有（Doze 白名单） | 有 | 灭屏一段时间后被判空闲，网络被掐 |
 * | 自启动管理 | 无 | 有 | 重启手机后服务不自启 |
 * | 后台弹出界面 | 无（后台启动 Activity 限制是系统级） | **有独立开关** | 亮屏不弹主面板、悬浮条不出现 |
 * | 省电策略 = 无限制 | 无 | 有 | 熄屏几分钟后整个进程被冻结 |
 *
 * ### 本类的边界（重要）
 * - **只做入口，不做黑科技**：不加隐藏 API、不写 `dumpsys deviceidle whitelist`、
 *   不循环弹系统对话框。Doze 白名单只走 [Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS]
 *   这一个官方入口（任务 15 硬性要求 4）。
 * - **探测失败要有退路**：厂商自启页的组件名各 ROM 不同、有的升级后就改，
 *   所以每个候选都用 `PackageManager.getActivityInfo` 探一次；探不到就退回
 *   「应用信息页 + 一段中文路径说明」，绝不硬编码"一定能跳"。
 * - **状态可读就显示，不可读就如实写"需手动确认"**：HyperOS 的「后台弹出界面」与「省电策略」
 *   没有公开的读取 API（10021 这类 appop 不是公开常量），所以界面不假装知道，
 *   只给路径与入口，避免"显示已开启但其实没开"的假安全感。
 */
object KeepAlive {

    /** 日志 tag：adb logcat -s KeepAlive。 */
    const val TAG: String = "KeepAlive"

    /** 厂商自启页候选：按「小米 → 华为 → OPPO → vivo → 其它」的顺序探测，命中第一个就用它。 */
    private val AUTOSTART_CANDIDATES: List<VendorEntry> = listOf(
        VendorEntry(
            "小米 / HyperOS",
            ComponentName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            )
        ),
        VendorEntry(
            "华为 / 荣耀",
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            )
        ),
        VendorEntry(
            "华为（旧版）",
            ComponentName(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.optimize.process.ProtectActivity"
            )
        ),
        VendorEntry(
            "OPPO / 一加 / realme",
            ComponentName(
                "com.coloros.safecenter",
                "com.coloros.safecenter.permission.startup.StartupAppListActivity"
            )
        ),
        VendorEntry(
            "OPPO（旧版）",
            ComponentName(
                "com.oppo.safe",
                "com.oppo.safe.permission.startup.StartupAppListActivity"
            )
        ),
        VendorEntry(
            "vivo / iQOO",
            ComponentName(
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
            )
        ),
        VendorEntry(
            "vivo（旧版）",
            ComponentName(
                "com.iqoo.secure",
                "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
            )
        ),
        VendorEntry(
            "魅族",
            ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")
        ),
        VendorEntry(
            "三星",
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity")
        )
    )

    /** 小米「应用权限编辑页」：HyperOS 的「后台弹出界面」「省电策略」都在这个页面里。 */
    private val MIUI_PERMISSION_EDITOR = ComponentName(
        "com.miui.securitycenter",
        "com.miui.permcenter.permissions.PermissionsEditorActivity"
    )

    /** 一个厂商自启页候选。 */
    data class VendorEntry(val label: String, val component: ComponentName)

    /**
     * 设置页要显示的四道门状态快照。
     *
     * 只包含**能真实读到**的东西：
     * - [batteryWhitelisted]：PowerManager 的官方判断，可信；
     * - [autoStartLabel]：探测到的厂商页（null = 没探到，界面显示手动说明）；
     * - [miuiEditorAvailable]：HyperOS 权限编辑页能不能跳；
     * - [romLabel]：机型 + ROM 版本，写进报告与日志用。
     */
    data class Status(
        val batteryWhitelisted: Boolean,
        val autoStartLabel: String?,
        val miuiEditorAvailable: Boolean,
        val romLabel: String
    )

    // ------------------------------------------------------------------
    // 状态读取
    // ------------------------------------------------------------------

    /**
     * 读一次四道门状态（设置页进入 / 从系统页面返回时各读一次）。
     *
     * 内部有 PackageManager 查询，放在 Dispatchers.IO 上调用，别在主线程跑。
     */
    fun snapshot(context: Context): Status {
        val app = context.applicationContext
        val vendor = findVendorEntry(app)
        val miui = componentAvailable(app, MIUI_PERMISSION_EDITOR)
        val status = Status(
            batteryWhitelisted = isBatteryWhitelisted(app),
            autoStartLabel = vendor?.label,
            miuiEditorAvailable = miui,
            romLabel = romLabel()
        )
        Log.i(
            TAG,
            "保活状态：白名单=" + status.batteryWhitelisted +
                " 自启页=" + (status.autoStartLabel ?: "未探到") +
                " 小米权限页=" + miui +
                " ROM=" + status.romLabel
        )
        return status
    }

    /**
     * 是否已在电池优化白名单里（等价于 `dumpsys deviceidle whitelist` 里有本应用）。
     *
     * 读不到就按"未加入"处理：宁可多给一次入口，也不要假装已加入。
     */
    fun isBatteryWhitelisted(context: Context): Boolean {
        val manager = context.getSystemService(PowerManager::class.java) ?: return false
        return try {
            manager.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            Log.e(TAG, "读取电池优化白名单状态失败，按「未加入」处理", e)
            false
        }
    }

    /**
     * 机型 + ROM 版本，例如「小米 HyperOS OS3.0 · 23013RK75C · Android 15」。
     *
     * HyperOS 的版本号在系统属性 `ro.mi.os.version.name` 里；反射读不到就退回 Build 字段。
     */
    fun romLabel(): String {
        val model = Build.MODEL.orEmpty().ifBlank { "未知机型" }
        val android = "Android " + Build.VERSION.RELEASE
        val hyper = readSystemProperty("ro.mi.os.version.name")
        return if (!hyper.isNullOrBlank()) {
            "小米 HyperOS " + hyper + " · " + model + " · " + android
        } else {
            Build.MANUFACTURER.orEmpty().ifBlank { "未知厂商" } + " " + model + " · " + android
        }
    }

    // ------------------------------------------------------------------
    // 四道门的入口
    // ------------------------------------------------------------------

    /**
     * 第一道门：申请加入电池优化白名单。
     *
     * **只在用户点按钮时调用**，绝不自动弹（任务 15 硬性要求：不许反复弹系统对话框）。
     * 已经是"已加入"时连对话框都不弹，只回一条提示。
     *
     * @return true 表示成功拉起了某个系统页面
     */
    @SuppressLint("BatteryLife")
    // 上面这条 @SuppressLint 是有意的（不是误报）：
    // lint 认为 ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 违反 Google Play 的内容政策。
    // 本项目是自用侧载 App（不上架 Play，README 已写明），任务 15 也明确要求用这个官方入口，
    // 所以只在这一个方法上抑制，不做全局关闭。
    fun requestBatteryWhitelist(context: Context): Boolean {
        val app = context.applicationContext
        if (isBatteryWhitelisted(app)) {
            Log.i(TAG, "已经在电池优化白名单里，本次不弹系统对话框")
            ToastGuard.show(app, "keepalive_battery_done", TEXT_BATTERY_ALREADY)
            return false
        }

        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:" + app.packageName)
        }
        if (startSafely(app, direct)) {
            Log.i(TAG, "已拉出「忽略电池优化」系统对话框")
            return true
        }

        // 部分 ROM 没有这个对话框，或者厂商把入口藏起来了：退回电池优化列表页
        ToastGuard.show(app, "keepalive_battery_fallback", TEXT_BATTERY_FALLBACK)
        return startSafely(app, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    /**
     * 第二道门：打开厂商自启动管理页；探不到就退到应用信息页并给手动路径说明。
     */
    fun openAutoStartSettings(context: Context): Boolean {
        val app = context.applicationContext
        val entry = findVendorEntry(app)
        if (entry != null) {
            Log.i(TAG, "探测到厂商自启页：" + entry.label + "（" + entry.component.flattenToShortString() + "）")
            if (startSafely(app, Intent().setComponent(entry.component))) return true
        } else {
            Log.w(TAG, "没有探到任何厂商自启页，退到应用信息页 + 手动说明")
        }
        ToastGuard.show(app, "keepalive_autostart", TEXT_AUTOSTART_FALLBACK)
        return startSafely(app, appDetailsIntent(app))
    }

    /**
     * 第三、四道门（HyperOS 特有）：打开「应用权限编辑页」。
     *
     * 这个页面里同时有「后台弹出界面」与「自启动」；「省电策略」在同级的应用详情页里。
     * 跳不过去就退到应用信息页，并给一段中文路径（界面里也会常驻显示）。
     */
    fun openPermissionEditor(context: Context): Boolean {
        val app = context.applicationContext
        val editor = miuiEditorIntent(app)
        if (editor != null && startSafely(app, editor)) {
            Log.i(TAG, "已跳转小米应用权限编辑页（后台弹出界面 / 自启动都在里面）")
            return true
        }
        ToastGuard.show(app, "keepalive_editor", TEXT_EDITOR_FALLBACK)
        return startSafely(app, appDetailsIntent(app))
    }

    /** 打开「应用信息」页（所有 ROM 都有这一页，是最后的退路）。 */
    fun openAppDetails(context: Context): Boolean {
        val app = context.applicationContext
        return startSafely(app, appDetailsIntent(app))
    }

    /** 组装「应用信息」页的 Intent。 */
    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:" + context.packageName)
        }

    /**
     * 小米权限编辑页的 Intent；组件不存在时返回 null。
     *
     * 用 `miui.intent.action.APP_PERM_EDITOR` + `extra_pkgname` 是小米官方给的口子，
     * 在 HyperOS 3 上仍然可用（本任务真机实测）。
     */
    private fun miuiEditorIntent(context: Context): Intent? {
        if (!componentAvailable(context, MIUI_PERMISSION_EDITOR)) return null
        return Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            component = MIUI_PERMISSION_EDITOR
            putExtra("extra_pkgname", context.packageName)
        }
    }

    /** 按顺序探测第一个存在的厂商自启页。 */
    fun findVendorEntry(context: Context): VendorEntry? =
        AUTOSTART_CANDIDATES.firstOrNull { componentAvailable(context, it.component) }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /**
     * 某个组件是否可跳转：必须存在、启用、且 exported。
     *
     * 少了 exported 判断会在跳转时抛 SecurityException（厂商把组件设成私有），
     * 那种情况宁可当作"没探到"，直接给手动说明。
     */
    private fun componentAvailable(context: Context, component: ComponentName): Boolean {
        return try {
            val info = context.packageManager.getActivityInfo(component, 0)
            info.exported && info.enabled
        } catch (e: PackageManager.NameNotFoundException) {
            false
        } catch (e: Exception) {
            Log.w(TAG, "探测组件失败：" + component.flattenToShortString() + "（" + e.message + "）")
            false
        }
    }

    /** 拉起一个系统页面；任何异常都吞掉并返回 false（由调用方决定退路）。 */
    private fun startSafely(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            Log.w(
                TAG,
                "打不开系统页面 action=" + intent.action +
                    " component=" + intent.component + "：" + e.message
            )
            false
        }
    }

    /**
     * 反射读系统属性；隐藏 API 被限制时返回 null（不抛）。
     *
     * @SuppressLint("PrivateApi") 是有意的：HyperOS 的版本号只在 `ro.mi.os.version.name` 里，
     * 没有公开 API 可读。读不到就退回 Build 字段，不影响任何功能。
     */
    @SuppressLint("PrivateApi")
    private fun readSystemProperty(key: String): String? {
        return try {
            val clazz = Class.forName("android.os.SystemProperties")
            val getter = clazz.getMethod("get", String::class.java)
            (getter.invoke(null, key) as? String)?.trim()?.ifBlank { null }
        } catch (e: Throwable) {
            null
        }
    }

    // ------------------------------------------------------------------
    // 界面文案（全中文；故意写在 Kotlin 里而不是 strings.xml）
    // ------------------------------------------------------------------

    /*
     * 为什么文案不放进 strings.xml：任务 15 的写入范围红线只允许改 service 目录、
     * ui/SettingsActivity.kt、ui/MainActivity.kt 与既有 try-catch 降级；
     * res/values/strings.xml 不在范围内。放这里既不越界，也保证文案只有一份。
     */

    /** 第一道门：已加入时的状态与提示。 */
    const val TEXT_BATTERY_DONE: String = "已加入"

    /** 第一道门：未加入时的状态。 */
    const val TEXT_BATTERY_MISSING: String = "未加入"

    /** 第一道门的按钮。 */
    const val TEXT_BATTERY_ACTION: String = "加入白名单"

    /**
     * 主面板顶部提示条的一句话（任务 15：主面板只加白名单提示条）。
     *
     * 只在「没加电池优化白名单」时出现；说完原因给一个入口，不自己弹系统对话框。
     */
    const val TEXT_MAIN_BANNER: String =
        "电池优化白名单没加：灭屏久了系统可能冻结后台，回来会显示「离线」。点「去设置」把四道门开齐。"

    /** 第一道门的说明。 */
    const val TEXT_BATTERY_WHY: String =
        "加入后系统不会在熄屏后把这套 App 当成「可随时冻结」的应用；不加入的话，灭屏一段时间后连接可能被掐断，" +
            "回来时收不到 power 帧。"

    /** 已经加入时再点按钮的提示（不弹系统对话框）。 */
    const val TEXT_BATTERY_ALREADY: String = "已经在电池优化白名单里，不需要重复加入"

    /** 没有「直接加入」对话框时的退路提示。 */
    const val TEXT_BATTERY_FALLBACK: String =
        "这个 ROM 没有提供「直接加入」的对话框，已跳到电池优化列表：请找到 MMMIKUUU，选择「不限制 / 允许后台活动」。"

    /** 第二道门：探测到厂商页时的状态前缀。 */
    const val TEXT_AUTOSTART_FOUND: String = "可跳转："

    /** 第二道门：没探到时的状态。 */
    const val TEXT_AUTOSTART_NOT_FOUND: String = "未找到厂商自启页（按下方路径手动找）"

    /** 第二道门的按钮。 */
    const val TEXT_AUTOSTART_ACTION: String = "打开自启动管理"

    /** 第二道门：跳不过去时的提示。 */
    const val TEXT_AUTOSTART_FALLBACK: String =
        "打不开厂商自启页，已跳到应用信息页；请按设置页里的中文路径手动找。"

    /**
     * 第二道门的手动路径说明（跳不过去时显示在设置页里，不是一闪而过的 Toast）。
     */
    const val TEXT_AUTOSTART_MANUAL: String =
        "手动路径（找不到就用系统设置里的搜索框搜「自启动」）：\n" +
            "· 小米 / HyperOS：手机管家 → 应用管理 → 权限 → 自启动；或 设置 → 应用设置 → 授权管理 → 自启动\n" +
            "· 华为 / 荣耀：手机管家 → 应用启动管理 → MMMIKUUU → 关掉「自动管理」→ 允许自启动 / 关联启动 / 后台活动\n" +
            "· OPPO / 一加 / realme：设置 → 应用 → 自启动管理 → 允许\n" +
            "· vivo / iQOO：i 管家 → 应用管理 → 权限管理 → 自启动 → 允许\n" +
            "打开后把 MMMIKUUU 的开关全部打开，再回本页确认。"

    /** 第三道门的标题。 */
    const val TEXT_BG_POPUP_TITLE: String = "后台弹出界面（HyperOS 特有）"

    /** 第三道门的说明（任务原话：不引导的话亮屏弹面板与悬浮条必然失败）。 */
    const val TEXT_BG_POPUP_DESC: String =
        "这道门不开，亮屏时「自动弹出主面板」和悬浮小条会必然失败（系统会静默拦掉后台启动界面）。"

    /** 第三道门的路径。 */
    const val TEXT_BG_POPUP_PATH: String =
        "路径：设置 → 应用设置 → 应用管理 → MMMIKUUU → 其他权限 → 后台弹出界面 → 选「始终允许」。"

    /** 第三、四道门共用的按钮。 */
    const val TEXT_EDITOR_ACTION: String = "打开权限编辑页"

    /** 权限编辑页跳不过去时的提示。 */
    const val TEXT_EDITOR_FALLBACK: String =
        "打不开权限编辑页，已跳到应用信息页；请按设置页里的中文路径手动找。"

    /** 第四道门的标题。 */
    const val TEXT_POWER_TITLE: String = "省电策略 = 无限制"

    /** 第四道门的说明。 */
    const val TEXT_POWER_DESC: String =
        "省电策略停在「智能省电 / 限制后台」时，系统会在熄屏几分钟后冻结本应用：WS 会断、亮屏也不会弹面板。"

    /** 第四道门的路径。 */
    const val TEXT_POWER_PATH: String =
        "路径：设置 → 应用设置 → 应用管理 → MMMIKUUU → 省电策略 → 无限制。" +
            "（HyperOS 3 也可能在 设置 → 电池 → 应用耗电管理 里）"

    /** 第五块：前台服务复查的结论（代码里可自证，不用用户操作）。 */
    const val TEXT_SERVICE_CHECK: String =
        "前台服务已复查：Manifest 里是 foregroundServiceType=dataSync + FOREGROUND_SERVICE_DATA_SYNC 权限，" +
            "onStartCommand 返回 START_STICKY；服务被系统回收后重新拉起时会重建 WS 连接与状态机，" +
            "有代际保护，不会因为重复初始化而崩。"
}
