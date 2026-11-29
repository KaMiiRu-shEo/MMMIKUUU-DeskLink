package com.mmmikuuu.desklink.data

import kotlinx.serialization.Serializable

/*
 * 手机端数据模型（对应《任务书.md》§6）。
 *
 * 硬性约束（改一个字母后面联调就会炸）：
 * 1. 下面八个 @Serializable 类的字段名、类型、默认值与《任务书.md》§6 逐字一致；
 * 2. 不许新增 §6 没有的字段 —— 「perf 推送间隔」「性能悬浮窗列表」是预留项，
 *    见 FEASIBILITY.md F-17，首版不加。唯一例外是任务 26 的 lastOnlineAt
 *    （「这条电脑以前连上过没有」的唯一依据，只用来改错误提示语，不参与任何判定）；
 * 3. 所有字段都必须有默认值，这样旧版本 JSON 缺字段时也能反序列化成功。
 *
 * 本文件唯一的「约定补充」是文件末尾的两组定义（默认保护名单 / DEFAULT_DESK_SETUP）：
 * - 默认保护名单：§6 的 AppSettings.protectedPackages 引用了它却从未定义（FEASIBILITY.md F-10）；
 *   任务 90JK 起改成「基础两项 + **运行时探测到的当前默认桌面**」（见 LauncherResolver.kt），
 *   不再写死任何一个桌面包名；
 * - DEFAULT_DESK_SETUP：任务 04 要求把实测确认的桌搭应用清单写死成默认值。
 */

/**
 * 桌搭模式要用的应用清单。
 *
 * @param foregroundApp 前台应用包名（同时只显示一个），null 表示还没配置。
 * @param backgroundApps 后台悬浮窗应用包名列表，可以多个。
 */
@Serializable
data class DeskSetup(
    val foregroundApp: String? = null,
    val backgroundApps: List<String> = emptyList()
)

/**
 * 悬浮窗几何，单位是 dp。
 *
 * 注意：§20.3 规定几何以 dp 存储、渲染时再转 px，所以这里存的是 dp，不是像素。
 */
@Serializable
data class OverlayGeometry(
    val x: Int = 0, val y: Int = 0,
    val width: Int = 160, val height: Int = 96
)

/**
 * 悬浮窗外观样式，颜色统一用 #AARRGGBB 十六进制字符串。
 */
@Serializable
data class OverlayStyle(
    val backgroundHex: String = "#CC000000",
    val textColorHex: String = "#FFFFFFFF",
    val accentHex: String = "#FF4CAF50",
    val fontSizeSp: Int = 14
)

/**
 * 一个悬浮窗实例的完整描述。
 *
 * 预留：首版不创建实例（overlays 恒为空），性能悬浮窗接进来时才用。
 */
@Serializable
data class OverlayInstance(
    val id: String = "",
    val metrics: List<String> = emptyList(),
    val style: OverlayStyle = OverlayStyle(),
    val portrait: OverlayGeometry = OverlayGeometry(),
    val landscape: OverlayGeometry = OverlayGeometry(),
    val locked: Boolean = false
)

/**
 * 过渡动画配置（开机等待动画、关机动画共用）。
 */
@Serializable
data class TransitionConfig(
    val imageUri: String? = null,
    val title: String = "正在唤醒电脑…",
    val subtitle: String = "",
    val backgroundColorHex: String = "#FF000000",
    val effect: String = "fade",
    val shutdownDurationMs: Long = 3000
)

/**
 * Debug 模式配置。总开关关闭时，下面所有子项一律失效（§17.5）。
 */
@Serializable
data class DebugConfig(
    val enabled: Boolean = false,
    val verboseLog: Boolean = false,          // 提升日志级别，RingLog 扩容至 1000
    val showDebugOverlay: Boolean = false,    // 屏幕角落状态浮层
    val mockPerfData: Boolean = false,        // 用本地随机数据填充预留 PerfOverlay
    val mockPcState: String? = null,          // "on"/"off"/"offline"，覆盖真实状态
    val skipWolProbe: Boolean = false,        // 跳过端口轮询，直接判定成功（调试用）
    val logWsMessages: Boolean = false        // 记录所有 WS 收发原始 JSON
)

/**
 * 外观配置（v2 新增，任务 21）。
 *
 * 六个字段全部带默认值：旧版 JSON 没有 appearance 时也能直接反序列化，
 * 不会因为缺字段抛异常（这是 @Serializable 类的硬性要求）。
 *
 * 三处背景图都存 SAF 持久化 URI 字符串，null 表示不设图、走纯色底；
 * 真正读图/渲染是任务 22–24 的事，本类只负责把选择存下来。
 */
@Serializable
data class AppearanceConfig(
    /** 主题模式：system / light / dark。默认深色是任务 17 的选型。 */
    val themeMode: String = "dark",
    /** 关闭动效（过渡动画、悬浮面板动画统一降级，规则见 DESIGN.md §五）。 */
    val reduceMotion: Boolean = false,
    /** 主面板背景图 URI；null = 纯色底。 */
    val mainBackgroundUri: String? = null,
    /** 悬浮面板背景图 URI；null = 纯色底。 */
    val panelBackgroundUri: String? = null,
    /** 过渡页背景图 URI；v1 迁移时会自动接上 TransitionConfig.imageUri。 */
    val transitionBackgroundUri: String? = null,
    /** 背景图上的蒙层强度，百分比 0–80；默认 40（用户在任务 21 收尾时拍板）。 */
    val scrimPercent: Int = 40,
    /**
     * 时钟页是否显示网格 + 扫描线底纹（任务 90JL3；使用者 2026-11-28 拍板**默认开启**）。
     *
     * 为什么放在 appearance 而不是 clockLayout 里：它**不是布局数据**——
     * 布局协议（docs/设计/03-表盘模块协议.md）只描述模块的摆放，
     * 加一个视觉开关进去会破坏「布局可导出、可在样片工作台里复现」这条性质。
     * 它和主题、减少动效是同一类东西。
     *
     * 默认 true：新装与老配置都会看到底纹（老配置没有这个键，读出默认值即 true），
     * 不需要迁移、也不升 schemaVersion（理由同 90JL2A：新字段可空 / 有默认值）。
     */
    val clockBackdrop: Boolean = true
) {

    /**
     * 把蒙层强度钳进合法范围。
     *
     * 为什么不写在 init 里：init 抛异常会让「读到一份 200 的 JSON」直接反序列化失败，
     * 反而把整份配置打成默认值；钳位应该发生在读盘/写盘边界上，见 SettingsStore。
     */
    fun normalized(): AppearanceConfig =
        if (scrimPercent in SCRIM_PERCENT_MIN..SCRIM_PERCENT_MAX) {
            this
        } else {
            copy(scrimPercent = scrimPercent.coerceIn(SCRIM_PERCENT_MIN, SCRIM_PERCENT_MAX))
        }

    companion object {
        /** 蒙层强度下限（%）。 */
        const val SCRIM_PERCENT_MIN: Int = 0

        /** 蒙层强度上限（%）。 */
        const val SCRIM_PERCENT_MAX: Int = 80
    }
}

/**
 * 全部配置的根对象：整块 JSON 存进 DataStore 的单个 key（settings_json）。
 *
 * schemaVersion 是迁移依据：读到比自己旧的版本要走迁移函数，比自己新的版本拒绝写入，
 * 防止旧版 App 把新版配置覆盖成残缺结构（见 PLAN.md §6.6）。
 */
@Serializable
data class AppSettings(
    val schemaVersion: Int = 3,
    val pcHost: String = "",
    val pcWsPort: Int = 8765,
    val authToken: String = "",
    val readyPort: Int = 3389,
    val wolMac: String = "",
    val wolBroadcast: String = "192.168.1.255",
    // 与 §6 相比这里只换了默认值表达式（= DEFAULT_DESK_SETUP），字段名与类型未动。
    // 原因：任务 04 要求把实测确认的「前台翻页时钟 + 后台 Live2D」写死成默认值，
    // 详情见本文件顶部说明与 docs/验收报告/04-报告.md。
    val deskSetup: DeskSetup = DEFAULT_DESK_SETUP,
    // v3 新增（任务 90JO，**不升 schemaVersion**）：桌宠应用包名。
    // 默认值就是老配置里的后台应用 Live2D 悬浮版；空字符串表示「用户还没选」。
    // 为什么保留 deskSetup：删字段要升 schema 并写迁移，而「隐藏前后台应用」是临时决定，
    // 将来可能恢复。本字段只记录桌面偏好，不再参与任何启动 / 冻结逻辑（见 ModeController.enterDesk）。
    val petPackage: String = PACKAGE_LIVE2D,
    val overlays: List<OverlayInstance> = emptyList(), // 预留：首版恒为空
    val transition: TransitionConfig = TransitionConfig(),
    val autoEnterDeskOnBoot: Boolean = true,
    val autoExitDeskOnShutdown: Boolean = true,
    val enterDeskAfterManualWake: Boolean = true,
    val autoShowPanelOnScreenOn: Boolean = true,
    val gridSizeDp: Int = 16,
    val logBufferSize: Int = 300,
    // 任务 90JK：这里的默认值只是「把本 App + 系统 UI + 探测失败时的回退桌面」写进新装用户的第一份配置，
    // 真正的保护名单在每次冻结前由 LauncherResolver 实时合并（换桌面后不需要改这份历史值）。
    val protectedPackages: List<String> = baseProtectedPackages(),
    // v2 新增：外观配置。默认深色 + 40% 蒙层，是用户在任务 21 收尾问题里拍板的。
    val appearance: AppearanceConfig = AppearanceConfig(),
    // v3 新增（任务 26）：最后一次连上电脑的毫秒时间戳。
    // null = 从未连上过（全新安装、或这台电脑一次都没握手成功）；0 也按 null 处理，避免显示「1970 年前」。
    // 只给错误横幅的第二行提示语用，不参与四态判定，也不显示在「在线」状态里。
    val lastOnlineAt: Long? = null,
    val debug: DebugConfig = DebugConfig(),
    // v3 新增（任务 90JL2，**不升 schemaVersion**，理由见 docs/设计/03-表盘模块协议.md §五）：
    // 表盘模块布局。null = 使用 DEFAULT_CLOCK_LAYOUT（= 90JL 第三轮定稿的现状外观）。
    // 老配置里没有这个键，靠「可空 + 默认 null」反序列化成 null，不崩、不报错。
    val clockLayout: ClockLayout? = null,
    // v3 新增（任务 90JL4A，**同样不升 schemaVersion**）：
    // 用户「另存为」出来的表盘模板（本质是一份 ClockPreset：id + 名字 + 完整布局）。
    // 默认 emptyList()：老配置里没有这个键 → 反序列化成空列表，不崩、不需要迁移。
    // 内置的三套预设（classic / instrument / vertical）不在这里，它们是代码常量（ClockPresets）。
    val clockTemplates: List<ClockPreset> = emptyList()
)

/**
 * 基础保护名单：不管当前用的是什么桌面，这两项都必须保护。
 *
 * 误冻它们会让手机黑屏且极难恢复（任务 07 的「开工前必读」第 11 条）：
 * - [PACKAGE_SELF]：本 App 自己，冻结了就再也没法解冻别人；
 * - [PACKAGE_SYSTEM_UI]：系统 UI，冻结后状态栏、导航栏全部消失。
 *
 * 第三项「当前默认桌面」不在这里写死，由 [currentProtectedPackages] 在运行时解析后拼上。
 */
fun baseProtectedPackages(): List<String> = listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI)

/**
 * 无法拿到 Context / 探测失败时的兜底保护名单（任务 90JK）。
 *
 * **只给极端场景用**：拿不到 Context 又不能现场解析时，保护一个"可能已经不是桌面"的包，
 * 也比"一个桌面都不保护"安全 —— 后者会直接黑屏。正常路径请用 [currentProtectedPackages]。
 */
val DEFAULT_PROTECTED_FALLBACK: List<String> =
    buildDefaultProtected(PACKAGE_LAUNCHER_FALLBACK)

/**
 * 兼容用的默认保护名单：基础两项 + 回退桌面。
 *
 * 任务 90JK 起它**只表达"拿不到 Context 时的兜底值"**，语义与改造前的 [DEFAULT_PROTECTED] 一致，
 * 因为单测与迁移逻辑在 JVM 上没有 PackageManager 可用。冻结 / 合并保护名单的地方一律改用
 * [currentProtectedPackages]（每次实时解析，换桌面立刻生效）。
 */
val DEFAULT_PROTECTED: List<String> = DEFAULT_PROTECTED_FALLBACK

/**
 * 当前生效的默认保护名单：基础两项 + **当前默认桌面**。
 *
 * 任务 90JK：桌面不再写死。解析失败会回退到 [PACKAGE_LAUNCHER_FALLBACK] 并写中文日志，
 * **不许在主线程调用**（内部走 `Dispatchers.IO`）。
 */
suspend fun currentProtectedPackages(context: android.content.Context): List<String> =
    buildDefaultProtected(currentLauncherPackage(context))

/**
 * 拿不到 Context 时的默认保护名单：有探测缓存用缓存，没有就回退并写日志。
 *
 * 纯内存操作，任何线程都可以调；它不会碰 PackageManager。
 */
fun cachedProtectedPackages(): List<String> = buildDefaultProtected(LauncherProbe.cachedOrFallback())

/**
 * 桌搭应用默认清单（任务 04 实测确认，不再询问用户）。
 *
 * - 前台：翻页时钟 `cn.youxiao.flitik`（v1.2.16）
 * - 后台：Live2DViewerEX 悬浮版 `com.pavostudio.live2dviewerex.floatingviewer`（v26.6.250）
 *
 * 两个包名都用 `adb shell pm list packages -3` + `dumpsys package` 复核过真实存在，
 * 复核结果见 docs/验收报告/04-报告.md 的清单表。
 */
val DEFAULT_DESK_SETUP: DeskSetup = DeskSetup(
    foregroundApp = PACKAGE_FLIP_CLOCK,
    backgroundApps = listOf(PACKAGE_LIVE2D)
)

/** 本 App 自己的包名，绝不能被冻结。 */
const val PACKAGE_SELF: String = "com.mmmikuuu.desklink"

/** 系统 UI 包名，绝不能被冻结。 */
const val PACKAGE_SYSTEM_UI: String = "com.android.systemui"

/**
 * 探测失败时的回退桌面（任务 90JK）。
 *
 * **全工程唯一允许出现的桌面包名**：只有在 `PackageManager` 解析不到当前默认桌面时才会用到，
 * 正常路径一律走 [currentLauncherPackage] 的运行时探测结果。
 */
const val PACKAGE_LAUNCHER_FALLBACK: String = "com.miui.home"

/** 翻页时钟（桌搭前台应用）。 */
const val PACKAGE_FLIP_CLOCK: String = "cn.youxiao.flitik"

/** Live2DViewerEX 悬浮版（桌搭后台应用）。 */
const val PACKAGE_LIVE2D: String = "com.pavostudio.live2dviewerex.floatingviewer"
