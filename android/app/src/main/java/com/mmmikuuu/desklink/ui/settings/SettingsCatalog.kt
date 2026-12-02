package com.mmmikuuu.desklink.ui.settings

import com.mmmikuuu.desklink.R

/**
 * 设置页的五个二级页（任务 90JI）。
 *
 * 为什么要有这个枚举：一级页只放 5 张入口卡，二级页靠它决定标题、顺序与归属。
 * 枚举顺序就是一级页从上到下的顺序（常用在最前，高级在最后）。
 *
 * 注意：这里的 [titleRes] 只是「页面标题用哪条文案」，不参与任何持久化；
 * 页面本身不进 DataStore、不升 schemaVersion（硬性要求 6）。
 */
internal enum class SettingsPage(val titleRes: Int) {

    /** 常用：日常最常动的几项（边缘滑动入口、桌宠、过渡动画）。 */
    COMMON(R.string.settings_page_common),

    /** 连接：电脑地址、端口、token 与两条导入通道。 */
    CONNECTION(R.string.settings_group_connection),

    /** 桌搭：自动进 / 退桌搭、手动唤醒、亮屏，以及不常改的 WOL 参数。 */
    DESK(R.string.settings_group_desk),

    /** 外观：主题、动效、底纹、三处背景图、蒙层与悬浮窗网格。 */
    APPEARANCE(R.string.settings_group_appearance),

    /** 高级：日志、保活诊断、Debug（折叠）与方向锚点实验。 */
    ADVANCED(R.string.settings_page_advanced);

    companion object {

        /**
         * 按名字找回页面（转屏 / 进程恢复时用 rememberSaveable 存的是名字）。
         *
         * 找不到就返回 null = 回到一级页，不崩。
         */
        fun fromName(name: String?): SettingsPage? = entries.firstOrNull { it.name == name }
    }
}

/**
 * 设置页里每一个「项」的唯一编号（任务 90JI）。
 *
 * **一个项 = 一个可操作的控件，或一行只读信息**；分组里的说明文字（note）不算项，
 * 因为它们不承载任何设置值。
 *
 * [order] 是该页内部的排序（从 0 开始、连续、越小越靠上），按使用频率排：
 * 常改的在上、不常改的（就绪端口、WOL 参数、Debug 子项）压到页底。
 *
 * 这份枚举的价值是「不多不少」：单测会断言总数正好等于改造前的真实项数（43 项，
 * 已扣除删掉的「预留」2 行占位），并且每页的 order 从 0 连续到 n-1、无重复。
 * 以后谁想加一项，必须先在这里登记，否则单测会红。
 */
internal enum class SettingsItem(val page: SettingsPage, val order: Int) {

    // ---------------- 常用（6 项）----------------

    /** 系统导航方式：点「切换」写系统设置（不落 AppSettings）。 */
    NAV_MODE(SettingsPage.COMMON, 0),

    /** 桌宠应用：打开应用选择器（MODE_PET），写 petPackage。 */
    PET_APP(SettingsPage.COMMON, 1),

    /** 过渡动画标题：写 transition.title。 */
    TRANSITION_TITLE(SettingsPage.COMMON, 2),

    /** 过渡动画副标题：写 transition.subtitle。 */
    TRANSITION_SUBTITLE(SettingsPage.COMMON, 3),

    /** 过渡动效三选一：写 transition.effect（fade / slide / zoom）。 */
    TRANSITION_EFFECT(SettingsPage.COMMON, 4),

    /** 关机动画时长：写 transition.shutdownDurationMs（0–60000）。 */
    TRANSITION_DURATION(SettingsPage.COMMON, 5),

    // ---------------- 连接（5 项）----------------

    /** PC 地址：写 pcHost（IPv4，可空）。 */
    PC_HOST(SettingsPage.CONNECTION, 0),

    /** WS 端口：写 pcWsPort（1–65535）。 */
    WS_PORT(SettingsPage.CONNECTION, 1),

    /** 鉴权 token：写 authToken。 */
    AUTH_TOKEN(SettingsPage.CONNECTION, 2),

    /** 扫码导入：相机扫码后一次写 host / port / token。 */
    SCAN_IMPORT(SettingsPage.CONNECTION, 3),

    /** 相册导入：从相册选图识别二维码，写同样三个字段。 */
    GALLERY_IMPORT(SettingsPage.CONNECTION, 4),

    // ---------------- 桌搭（7 项）----------------

    /** 开机自动进入桌搭：写 autoEnterDeskOnBoot。 */
    AUTO_ENTER(SettingsPage.DESK, 0),

    /** 关机自动退出桌搭：写 autoExitDeskOnShutdown。 */
    AUTO_EXIT(SettingsPage.DESK, 1),

    /** 手动唤醒后进入桌搭：写 enterDeskAfterManualWake。 */
    MANUAL_WAKE(SettingsPage.DESK, 2),

    /** 亮屏自动显示面板：写 autoShowPanelOnScreenOn。 */
    SCREEN_ON(SettingsPage.DESK, 3),

    /** 就绪端口：写 readyPort（1–65535）；不常改，放页中偏下。 */
    READY_PORT(SettingsPage.DESK, 4),

    /** WOL MAC：写 wolMac（三种写法归一成 AA:BB:…）；不常改。 */
    WOL_MAC(SettingsPage.DESK, 5),

    /** WOL 广播地址：写 wolBroadcast；不常改，压到页底。 */
    WOL_BROADCAST(SettingsPage.DESK, 6),

    // ---------------- 外观（8 项）----------------

    /** 主题三选一：写 appearance.themeMode。 */
    THEME(SettingsPage.APPEARANCE, 0),

    /** 减少动效：写 appearance.reduceMotion。 */
    REDUCE_MOTION(SettingsPage.APPEARANCE, 1),

    /** 时钟页底纹：写 appearance.clockBackdrop。 */
    CLOCK_BACKDROP(SettingsPage.APPEARANCE, 2),

    /** 主面板背景图：写 appearance.mainBackgroundUri。 */
    MAIN_BACKGROUND(SettingsPage.APPEARANCE, 3),

    /** 悬浮面板背景图：写 appearance.panelBackgroundUri。 */
    PANEL_BACKGROUND(SettingsPage.APPEARANCE, 4),

    /** 过渡页背景图：写 appearance.transitionBackgroundUri（并镜像 transition.imageUri）。 */
    TRANSITION_BACKGROUND(SettingsPage.APPEARANCE, 5),

    /** 蒙层强度：写 appearance.scrimPercent（0–80、步进 5）。 */
    SCRIM(SettingsPage.APPEARANCE, 6),

    /** 悬浮窗网格：写 gridSizeDp（4–48）；从原「悬浮窗几何」组搬来。 */
    GRID_SIZE(SettingsPage.APPEARANCE, 7),

    // ---------------- 高级（17 项）----------------

    /** 日志缓冲条数：写 logBufferSize（50–2000）。 */
    LOG_BUFFER(SettingsPage.ADVANCED, 0),

    /** 打开日志页：跳转 LogActivity（只读内存环形日志）。 */
    OPEN_LOG_PAGE(SettingsPage.ADVANCED, 1),

    /** 保活①：电池优化白名单（读系统状态 + 点按钮拉系统对话框）。 */
    KEEP_ALIVE_BATTERY(SettingsPage.ADVANCED, 2),

    /** 保活②：自启动管理（跳厂商页）。 */
    KEEP_ALIVE_AUTOSTART(SettingsPage.ADVANCED, 3),

    /** 保活③：后台弹出界面（跳权限编辑页）。 */
    KEEP_ALIVE_BG_POPUP(SettingsPage.ADVANCED, 4),

    /** 保活④：省电策略 = 无限制（跳应用信息页）。 */
    KEEP_ALIVE_POWER(SettingsPage.ADVANCED, 5),

    /** 保活复核：前台服务类型 = dataSync（只读）。 */
    KEEP_ALIVE_SERVICE_TYPE(SettingsPage.ADVANCED, 6),

    /** 保活复核：被杀后重建 = START_STICKY（只读）。 */
    KEEP_ALIVE_STICKY(SettingsPage.ADVANCED, 7),

    /** Debug 总开关：写 debug.enabled（默认关）。 */
    DEBUG_MASTER(SettingsPage.ADVANCED, 8),

    /** 打开 Debug 面板：跳 DebugActivity（总开关关闭时置灰）。 */
    DEBUG_OPEN_PANEL(SettingsPage.ADVANCED, 9),

    /** Debug 子项：详细日志，写 debug.verboseLog。 */
    DEBUG_VERBOSE(SettingsPage.ADVANCED, 10),

    /** Debug 子项：状态浮层，写 debug.showDebugOverlay。 */
    DEBUG_OVERLAY(SettingsPage.ADVANCED, 11),

    /** Debug 子项：模拟 perf 数据，写 debug.mockPerfData。 */
    DEBUG_MOCK_PERF(SettingsPage.ADVANCED, 12),

    /** Debug 子项：覆盖 PC 状态三选一，写 debug.mockPcState。 */
    DEBUG_MOCK_STATE(SettingsPage.ADVANCED, 13),

    /** Debug 子项：跳过 WOL 探测，写 debug.skipWolProbe。 */
    DEBUG_SKIP_WOL(SettingsPage.ADVANCED, 14),

    /** Debug 子项：记录 WS 原文，写 debug.logWsMessages。 */
    DEBUG_WS_RAW(SettingsPage.ADVANCED, 15),

    /** 方向锚点实验：只读入口，只在 debug 包 + 已解锁时出现（90JD2）。 */
    ORIENTATION_PROBE(SettingsPage.ADVANCED, 16);

    companion object {

        /** 某一页的全部项，已按 [order] 升序排好。 */
        fun of(page: SettingsPage): List<SettingsItem> =
            entries.filter { it.page == page }.sortedBy { it.order }
    }
}

/**
 * 一级页每张入口卡下面那行摘要（任务 90JI，纯逻辑，可单测）。
 *
 * 设计原则：**这里不出现任何中文文案**。所有给人看的词（「未配置」「开」「关」）
 * 都由调用方从 `strings.xml` 取好再传进来，这样：
 * 1. 文案仍然只有一个来源（硬性要求：文案进 strings.xml）；
 * 2. 本文件是纯 Kotlin，不碰 Android API，JVM 单测能直接跑。
 */
internal object SettingsSummary {

    /** 常用页：「桌宠名 · 过渡动效名」；桌宠没选显示「未选择」。 */
    fun common(petLabel: String?, effectLabel: String, unset: String, separator: String): String {
        val pet = petLabel?.takeIf { it.isNotBlank() } ?: unset
        return pet + separator + effectLabel
    }

    /** 连接页：「IP:端口」；没填地址就给「未配置」。 */
    fun connection(host: String, port: Int, unset: String): String =
        if (host.isBlank()) unset else "$host:$port"

    /** 桌搭页：「自动进桌搭 开 · 自动退桌搭 关」。 */
    fun desk(
        autoEnter: Boolean,
        autoExit: Boolean,
        enterLabel: String,
        exitLabel: String,
        on: String,
        off: String,
        separator: String
    ): String {
        val enter = enterLabel + " " + if (autoEnter) on else off
        val exit = exitLabel + " " + if (autoExit) on else off
        return enter + separator + exit
    }

    /** 外观页：「深色 · 已减少动效」；没开减少动效时不加后半句。 */
    fun appearance(
        themeLabel: String,
        reduceMotion: Boolean,
        reduceTag: String,
        separator: String
    ): String = if (reduceMotion) themeLabel + separator + reduceTag else themeLabel

    /** 高级页：「日志 600 条 · Debug 已开启 / 未解锁」。 */
    fun advanced(
        logBufferSize: Int,
        debugUnlocked: Boolean,
        logPrefix: String,
        unit: String,
        debugOn: String,
        debugOff: String,
        separator: String
    ): String {
        val log = logPrefix + " " + logBufferSize + " " + unit
        return log + separator + if (debugUnlocked) debugOn else debugOff
    }
}
