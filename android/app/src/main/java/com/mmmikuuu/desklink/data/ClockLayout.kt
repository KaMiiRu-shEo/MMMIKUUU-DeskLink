package com.mmmikuuu.desklink.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * 表盘模块协议（任务 90JL2）。
 *
 * 这个文件只放**纯数据与常量**：不碰 Compose、不碰 Context、不做磁盘 IO。
 * 渲染（怎么把模块画出来）是 90JL3 的事；拖动 / 缩放 / 显隐是 90JL4 的事。
 *
 * 三条坐标约定（细节见 docs/设计/03-表盘模块协议.md）：
 * 1. 坐标一律是**归一化坐标**（0.0–1.0），不是 dp、不是像素；
 *    参照系是「去掉刘海安全区之后的可用区域」，换分辨率不会变形；
 * 2. (x, y) 是模块左上角，w / h 是模块宽高；四者都相对可用区域；
 *    必须满足 0 ≤ x、0 ≤ y、x + w ≤ 1、y + h ≤ 1；
 * 3. 字号不跟着框拉伸：字号档固定在协议里，只允许用 scale 整体乘一个系数，
 *    否则字会被拉成胖瘦不一的形状。
 *
 * 为什么读的时候要 normalize：JSON 是用户（或编辑器）能改到的边界，
 * 越界值不能让界面画出屏幕外。这里沿用 `AppearanceConfig.normalized()` 的口径 ——
 * **不抛异常、只在边界钳制**，保证一份被改坏的配置不会把整份设置打成默认值。
 * 本任务不改 SettingsStore（写入范围不允许），调用方在「读出来之后、画之前」调
 * [resolveClockLayout] 或 [ClockLayout.normalized] 即可。
 */

/**
 * 表盘模块的类型清单（任务 90JL2 定死的 6 个，不许在别处再写字符串字面量）。
 *
 * [SerialName] 让 JSON 里存小写 id（`"kind":"time"`），与模块 id 保持一致，
 * 手工读配置时不会出现大小写两种写法。
 */
@Serializable
enum class ClockModuleKind {

    /** 时间：两张翻页卡拼成的 HH:mm（现有 `FlipCard`）。 */
    @SerialName("time")
    TIME,

    /** 秒：顶端中点向左右对称延伸的细线（现有 `SecondsLine`）。 */
    @SerialName("seconds")
    SECONDS,

    /** 日期：年月日 + 星期（现有 `DateLine`）。 */
    @SerialName("date")
    DATE,

    /** 连接状态：状态点 +（宽度够时）在线状态与电脑名（现有 `StatusDot`）。 */
    @SerialName("status")
    STATUS,

    /** 性能：本期只定义、不接数据，90JM 才填内容。 */
    @SerialName("perf")
    PERF,

    /** 角落标识：DeskLink 字样，低对比，不抢主视觉。 */
    @SerialName("brand")
    BRAND;

    /** 序列化用的字符串 id；与模块默认 id 相同。 */
    val id: String
        get() = when (this) {
            TIME -> "time"
            SECONDS -> "seconds"
            DATE -> "date"
            STATUS -> "status"
            PERF -> "perf"
            BRAND -> "brand"
        }
}

/**
 * 一个表盘模块的摆放与尺寸。
 *
 * 九个字段是协议的全部，不许随手加字段（新增字段必须先改协议文档）：
 *
 * | 字段 | 含义 |
 * |---|---|
 * | [id] | 模块实例 id；默认布局里就是类型 id（`"time"`），将来允许一个类型放多个实例 |
 * | [kind] | 模块类型，决定画什么 |
 * | [visible] | 是否显示；隐藏的模块仍然保留坐标，重新打开不会回到默认位置 |
 * | [x] | 左上角横坐标，0.0–1.0（相对可用区域宽） |
 * | [y] | 左上角纵坐标，0.0–1.0（相对可用区域高） |
 * | [w] | 宽，0.0–1.0 |
 * | [h] | 高，0.0–1.0 |
 * | [scale] | 字号缩放系数（只乘字号，不拉伸字形）；1.0 = 协议里的默认字号档 |
 * | [z] | 层级，数值越大越靠上 |
 *
 * 所有字段都有默认值：这样旧版本 JSON 缺字段、或手工只写了一半的模块，
 * 也能反序列化成功，不会因为少一个键让整份配置回退成默认值。
 */
@Serializable
data class ClockModule(
    val id: String = "",
    val kind: ClockModuleKind = ClockModuleKind.TIME,
    val visible: Boolean = true,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val w: Float = 0.2f,
    val h: Float = 0.1f,
    val scale: Float = 1f,
    val z: Int = 10
) {

    /**
     * 返回钳制到合法范围后的副本（**不修改自己**，也不抛异常）。
     *
     * 规则（与协议文档 §三一致）：
     * 1. w / h 先钳进 [MIN_SIZE]–1.0，再拿钳好的宽高限制 x / y，
     *    保证 `x + w ≤ 1`、`y + h ≤ 1`，模块不会有一半跑到屏幕外；
     * 2. scale 钳进 [SCALE_MIN]–[SCALE_MAX]：0 会把字画没，太大则一屏只看见几个字；
     * 3. z 钳进 [Z_MIN]–[Z_MAX]；
     * 4. id 为空时回填类型 id —— 手工写 `{"kind":"brand"}` 也能得到一个可用的模块。
     *
     * 注意：这里只做「格式合法」的钳制（最小 [MIN_SIZE]），
     * 每种模块各自的**可用最小尺寸**（例如 status 的点只有 0.0096 宽）写在协议文档里，
     * 由 90JL4 的编辑器在拖动时校验；数据层不替编辑器做产品决策。
     */
    fun normalized(): ClockModule {
        val safeW = w.coerceIn(MIN_SIZE, 1f)
        val safeH = h.coerceIn(MIN_SIZE, 1f)
        return copy(
            id = id.ifBlank { kind.id },
            x = x.coerceIn(0f, 1f - safeW),
            y = y.coerceIn(0f, 1f - safeH),
            w = safeW,
            h = safeH,
            scale = scale.coerceIn(SCALE_MIN, SCALE_MAX),
            z = z.coerceIn(Z_MIN, Z_MAX)
        )
    }

    companion object {
        /** 宽 / 高的格式下限：小于这个值就等于画不出来，但仍要保留一个可点中的框。 */
        const val MIN_SIZE: Float = 0.005f

        /** 字号缩放下限（再小就读不清了）。 */
        const val SCALE_MIN: Float = 0.5f

        /** 字号缩放上限（再大就一屏只剩几个字）。 */
        const val SCALE_MAX: Float = 3f

        /** 最低层级。 */
        const val Z_MIN: Int = 0

        /** 最高层级。 */
        const val Z_MAX: Int = 100
    }
}

/**
 * 一整套表盘布局。
 *
 * [orientation] 是给以后加竖屏留的键：**本期只有横屏**（"landscape"），
 * 但格式现在就固定下来，将来加竖屏只要多存一份 "portrait" 的 [ClockLayout]，
 * 不改任何字段名。读到不认识的方向值时按横屏处理（宁可位置偏，也不崩）。
 *
 * [modules] 默认值就是 [DEFAULT_CLOCK_MODULES]：即使 JSON 里只有
 * `{"orientation":"landscape"}`，也能得到一份完整、与现状等价的布局。
 */
@Serializable
data class ClockLayout(
    val orientation: String = ORIENTATION_LANDSCAPE,
    val modules: List<ClockModule> = DEFAULT_CLOCK_MODULES
) {

    /** 返回钳制后的副本：方向归一、每个模块逐个 [ClockModule.normalized]。 */
    fun normalized(): ClockLayout = copy(
        orientation = normalizeOrientation(orientation),
        modules = modules.map { it.normalized() }
    )

    /** 按 id 取模块；没有就返回 null（调用方自己决定要不要提示）。 */
    fun module(id: String): ClockModule? = modules.firstOrNull { it.id == id }

    companion object {
        /** 横屏（本期唯一真正会渲染的方向）。 */
        const val ORIENTATION_LANDSCAPE: String = "landscape"

        /** 竖屏：本期只留键、不渲染，90JL3 之后才能用。 */
        const val ORIENTATION_PORTRAIT: String = "portrait"

        /** 只认这两个值，其余一律按横屏（避免一份坏配置让表盘整块不显示）。 */
        fun normalizeOrientation(raw: String): String =
            if (raw == ORIENTATION_PORTRAIT) ORIENTATION_PORTRAIT else ORIENTATION_LANDSCAPE
    }
}

/** 性能模块在没有数据时显示的占位符（本期只定义，90JM 接数据后才会被真实值替换）。 */
const val CLOCK_PERF_PLACEHOLDER: String = "—"

/**
 * 默认布局（横屏）——**必须与 90JL 第三轮定稿的时钟页外观等价**。
 *
 * 参照系（真机 Redmi 23013RK75C，3200×1440 横屏、560dpi）：
 * 去掉左右各 138px 刘海安全区后，可用区域 2924×1440。
 * 下表是从 `docs/验收报告/90JL-截图/06-横屏-最终对齐翻页钟.png` 逐像素量出来再换算的，
 * 推导过程写在 `docs/设计/03-表盘模块协议.md` §四，下一张卡（90JL3）照抄即可。
 *
 * | 模块 | x | y | w | h | 对应现状 |
 * |---|---|---|---|---|---|
 * | time | 0.1207 | 0.1681 | 0.7586 | 0.6646 | 两张卡并排、整组水平垂直居中 |
 * | seconds | 0.0 | 0.0 | 1.0 | 0.02 | 贴屏幕上沿、满宽、线高 3dp |
 * | date | 0.0 | 0.0267 | 1.0 | 0.06 | 秒线下 8dp、整行居中 |
 * | status | 0.9761 | 0.0292 | 0.0096 | 0.0194 | 右上角 8dp 圆点（距右/上各 12dp） |
 * | perf | 0.0191 | 0.8908 | 0.24 | 0.08 | **默认隐藏**，本期没有数据 |
 * | brand | 0.8609 | 0.9308 | 0.12 | 0.04 | **默认隐藏**，右下角（距右 16dp、距下 12dp） |
 *
 * 为什么 perf / brand 默认隐藏：现状里这两个模块根本不存在，
 * 默认打开会改变「升级后第一眼看到的样子」，与「默认布局等价于现状」冲突。
 * 坐标已经放好，使用者在编辑器里打开就能出现在对应角落。
 */
val DEFAULT_CLOCK_MODULES: List<ClockModule> = listOf(
    // 时间：两张卡各占 (0.7586 - 0.0383 缝) / 2；缝 = 32dp / 2924px ≈ 0.0383
    ClockModule(
        id = "time",
        kind = ClockModuleKind.TIME,
        visible = true,
        x = 0.1207f,
        y = 0.1681f,
        w = 0.7586f,
        h = 0.6646f,
        scale = 1f,
        z = 30
    ),
    // 秒线：线本身固定 3dp 高、贴框顶；h 只是给编辑器留的命中区
    ClockModule(
        id = "seconds",
        kind = ClockModuleKind.SECONDS,
        visible = true,
        x = 0f,
        y = 0f,
        w = 1f,
        h = 0.02f,
        scale = 1f,
        z = 40
    ),
    // 日期：y = (秒线 3dp + 间距 8dp) / 1440px ≈ 0.0267
    ClockModule(
        id = "date",
        kind = ClockModuleKind.DATE,
        visible = true,
        x = 0f,
        y = 0.0267f,
        w = 1f,
        h = 0.06f,
        scale = 1f,
        z = 35
    ),
    // 状态点：x = (2924 - 12dp - 8dp×3.5) / 2924；w / h = 8dp×3.5px / 可用区域
    ClockModule(
        id = "status",
        kind = ClockModuleKind.STATUS,
        visible = true,
        x = 0.9761f,
        y = 0.0292f,
        w = 0.0096f,
        h = 0.0194f,
        scale = 1f,
        z = 50
    ),
    // 性能：左下角占位；默认隐藏，90JM 接数据后由使用者决定是否打开
    ClockModule(
        id = "perf",
        kind = ClockModuleKind.PERF,
        visible = false,
        x = 0.0191f,
        y = 0.8908f,
        w = 0.24f,
        h = 0.08f,
        scale = 1f,
        z = 20
    ),
    // 标识：右下角；默认隐藏，低对比，打开后也不许抢时间
    ClockModule(
        id = "brand",
        kind = ClockModuleKind.BRAND,
        visible = false,
        x = 0.8609f,
        y = 0.9308f,
        w = 0.12f,
        h = 0.04f,
        scale = 1f,
        z = 10
    )
)

/** 默认布局（横屏）：`AppSettings.clockLayout == null` 时用的就是它。 */
val DEFAULT_CLOCK_LAYOUT: ClockLayout = ClockLayout(
    orientation = ClockLayout.ORIENTATION_LANDSCAPE,
    modules = DEFAULT_CLOCK_MODULES
)

/**
 * 把「配置里存的布局」变成一个可以安全渲染的布局。
 *
 * - 存的是 null（老配置 / 从没改过）→ 返回 [DEFAULT_CLOCK_LAYOUT]；
 * - 存了值 → 逐项钳制后再返回。
 *
 * 90JL3 渲染时**只允许**通过这个入口取布局，别直接拿 `AppSettings.clockLayout`，
 * 否则一份被手工改坏的 JSON 会把模块画到屏幕外。
 */
fun resolveClockLayout(stored: ClockLayout?): ClockLayout =
    (stored ?: DEFAULT_CLOCK_LAYOUT).normalized()
