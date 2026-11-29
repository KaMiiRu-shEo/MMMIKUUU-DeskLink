package com.mmmikuuu.desklink.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * 表盘模块协议（任务 90JL2 定 v1；任务 90JL2A 升级到 v2）。
 *
 * 这个文件只放**纯数据与常量**：不碰 Compose、不碰 Context、不做磁盘 IO。
 * 渲染（怎么把模块画出来）是 90JL3 的事；拖动 / 缩放 / 显隐是 90JL4 的事。
 *
 * v2 相对 v1 只加了两样东西，**没有改任何既有字段的含义或默认值**：
 * 1. [ClockModule.style]：模块的「样式变体」短码（T1 / D2 …），空串 = 该类型的默认变体；
 * 2. [ClockVariant] / [ClockPresets]：变体注册表与排版预设（剧本），见本文件末尾。
 * 之所以把变体表放在数据层而不是界面层：协议文档（docs/设计/04-模块变体清单.md）
 * 与代码必须是同一份真相，否则渲染端会各写一套。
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
 * 表盘模块的类型清单（任务 90JL2 定死 6 个，任务 90JL6 增加 [RAIL] 共 7 个；
 * 不许在别处再写字符串字面量）。
 *
 * [SerialName] 让 JSON 里存小写 id（`"kind":"time"`），与模块 id 保持一致，
 * 手工读配置时不会出现大小写两种写法。
 */
@Serializable
enum class ClockModuleKind {

    /** 时间：T6 只画 HH:mm 数字；T1/T2/T5 各自的排版也由它负责。 */
    @SerialName("time")
    TIME,

    /**
     * 刻度尺（任务 90JL6 从 time:T6 里拆出来的独立模块）。
     *
     * 一根 48 格横刻度 + 一个 accent 指针 + 00/06/12/18/24 五个标签。
     * 参数与拆分前 T6 内部的刻度**完全一致**，所以升级后视觉位置不变；
     * 拆开的意义是它可以单独拖动 / 缩放 / 显隐，编辑框也不再和数字绑在一起。
     */
    @SerialName("rail")
    RAIL,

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
            RAIL -> "rail"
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
 * 十个字段是协议的全部（v1 的九个 + v2 新增的 [style]），不许随手加字段
 * （新增字段必须先改协议文档）：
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
 * | [style] | 样式变体短码（v2 新增）；**空串 = 该类型的默认变体**，老数据读出来就是空串 |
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
    val z: Int = 10,
    /**
     * 样式变体短码（协议 v2）：T1 / S1 / D1 / C1 / P1 / B1 …
     *
     * **空串 = 该类型（[kind]）的默认变体**，所以 v1 的老 JSON（没有这个键）读出来是空串，
     * 渲染结果与升级前完全一致。未知变体不写回磁盘、也不会崩：
     * 取值一律走 [ClockVariants.resolve]，它会回落到默认变体。
     */
    val style: String = ""
) {

    /**
     * 返回钳制到合法范围后的副本（**不修改自己**，也不抛异常）。
     *
     * 规则（与协议文档 §三一致）：
     * 1. w / h 先钳进 [MIN_SIZE]–1.0，再拿钳好的宽高限制 x / y，
     *    保证 `x + w ≤ 1`、`y + h ≤ 1`，模块不会有一半跑到屏幕外；
     * 2. scale 钳进 [SCALE_MIN]–[SCALE_MAX]：0 会把字画没，太大则一屏只看见几个字；
     * 3. z 钳进 [Z_MIN]–[Z_MAX]；
     * 4. id 为空时回填类型 id —— 手工写只有 kind 的 JSON 也能得到一个可用的模块；
     * 5. style 只去首尾空白（不认识的变体留原样，由 [ClockVariants.resolve] 兜底），
     *    保证归一化幂等、且不会把用户的写法悄悄改成别的样子。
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
            // **2026-11-29 放宽（90JL7）**：原来是 [0, 1-w]（布局框必须整个在屏内）。
            // 但用户看到的是**内容矩形**（框的一个内缩子矩形）—— 布局框比内容大一圈时，
            // 这条契约会把框钉死在中间，内容永远贴不到屏幕边（使用者反馈「版本模块上下不能贴边」）。
            // 现在允许多出「一个自身尺寸」：框至少还有一部分在屏内即可（不会彻底找不到）；
            // 「内容不出屏」由编辑器（ClockEditLogic.settle / resizedByHandle）保证。
            x = x.coerceIn(-safeW, 1f),
            y = y.coerceIn(-safeH, 1f),
            w = safeW,
            h = safeH,
            scale = scale.coerceIn(SCALE_MIN, SCALE_MAX),
            z = z.coerceIn(Z_MIN, Z_MAX),
            style = style.trim()
        )
    }

    /**
     * 取这个模块**实际生效**的变体（协议 v2）。
     *
     * 空白 style、拼错的 style、不存在的 style 一律回落到 [kind] 的默认变体，
     * 所以渲染端**不需要**自己写判断，也永远不会因为一个脏字符串画不出来。
     * 三种等价写法都认：`T1`、`time:T1`、`time/T1`（英文大小写不敏感）。
     */
    fun variant(): ClockVariant = ClockVariants.resolve(kind, style)

    /** 当前框尺寸下这个模块的可读性（[ClockReadability]），供渲染端决定要不要降级。 */
    fun readability(): ClockReadability = ClockVariants.readability(variant(), w, h)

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
 * 默认布局（横屏）。
 *
 * **数据来源变更（任务 90JL2A）**：本表原先由 90JL2 从真机截图逐像素换算得出
 * （参照系 Redmi 23013RK75C，3200×1440 横屏、左右各 138px 刘海 → 可用区域 2924×1440）；
 * 使用者 2026-11-28 在 `docs/设计/02-时钟样片.html` 工作台里重新摆过一版并导出 JSON，
 * **现在这份表就是那份 JSON 原样落地的结果**。不再是「与 90JL 第三轮截图等价」，
 * 而是「与使用者亲自确认的布局等价」——这两个口径在 90JL2A 之后以前者为准。
 *
 * | 模块 | 变体 | x | y | w | h | 对应基准设备像素（2924×1440 可用区） |
 * |---|---|---|---|---|---|---|
 * | time | **T6 日刻度** | 0.1207 | 0.1681 | 0.7585 | 0.6646 | 左 491、上 242、2218×957（主视觉；**只画数字**） |
 * | rail | **R1 刻度尺** | 0.1207 | 0.8327 | 0.7585 | 0.06595 | 与 time 同宽、紧接其下；48 格刻度 + 指针 + 标签（90JL6 拆出） |
 * | seconds | **S1 顶线** | 0.0 | 0.0 | 1.0 | 0.0403 | 贴顶满宽；h 只是命中区，线本身 3dp |
 * | date | **D1 单行** | 0.0 | 0.0 | 1.0 | 0.125 | 贴顶满宽 |
 * | status | **C2 文字行** | 0.0 | 0.0 | **0.196** | 0.0625 | **左上角**；宽度为容纳电脑名而加宽 |
 * | perf | **P1 单行** | 0.0 | 0.6639 | 0.4152 | 0.3361 | 左下方块；**默认隐藏**（本期无数据） |
 * | brand | **B1 角落小字** | 0.8187 | 0.8625 | 0.1813 | 0.1375 | 右下角；**默认显示**（90JL2 时隐藏） |
 *
 * **三处与 90JL2 不同的产品决定**（使用者 2026-11-28 拍板，均已写进协议 §四.4）：
 * 1. `status` 从右上角搬到左上角，框也比原来的 8dp 大很多；
 * 2. `brand` 改为默认显示（原文案 MMMIKUUU + 版本号，低对比 50%）；
 * 3. 六个模块全部指定了变体（**T6 / S1 / D1 / C2 / P1 / B1**）；其中 `status` 的 C2 需要
 *    完整显示电脑名，按 §四.4 的实测把框宽从 0.0961 加宽到 **0.196**。
 *
 * **90JL6 增加 `rail`（刻度尺）**：原来 T6 把数字与刻度画在同一个框里，拖动 time 时刻度
 * 被迫跟着走、编辑框也只能把两块一起框住。现在刻度成为独立模块：
 * - 宽度 = time 的框宽（0.7585），左边 = time 的左边（0.1207）；
 * - 高度 = 原 T6 刻度区域的精确高度 = `0.6646 × 0.13 ÷ 1.31 ≈ 0.06595`
 *   （0.13 = 刻度尺 0.055 + 标签 0.075；1.31 = T6 整列总比例）；
 * - 顶边 = time 的底边（0.1681 + 0.6646 = **0.8327**）——
 *   因为原刻度"下落 0.13 × 字号"恰好等于刻度区域自身高度，所以这条顶边可以精确复现，
 *   升级前后的视觉位置一致（单测 `railBoxMatchesTheOldT6RailRegion` 守住）；
 * - z = **25**（在 time 30 之下、perf 20 之上，使用者 2026-11-29 拍板）。
 *
 * **已知重叠（不是 bug，是数据本身如此）**：`seconds`、`date`、`status` 三者都以 y = 0 起框，
 * 在归一化坐标里互相重叠；层级（z）决定谁在上：`status 50 > seconds 40 > date 35`。
 * 渲染端（90JL3）按 z 顺序画即可，不需要额外处理。
 * `status` 加宽到 0.196 之后，它与 `date` 的重叠从 281×90px 变成 **573×90px**（仍然按 z 处理）。
 */
val DEFAULT_CLOCK_MODULES: List<ClockModule> = listOf(
    // 时间：**T6 日刻度**（使用者 2026-11-28 选定变体）；坐标来自其导出的样片 JSON
    ClockModule(
        id = "time",
        kind = ClockModuleKind.TIME,
        visible = true,
        x = 0.1207f,
        y = 0.1681f,
        w = 0.7585f,
        h = 0.6646f,
        scale = 1f,
        z = 30,
        style = "T6"
    ),
    // 刻度尺：**R1 日刻度**（90JL6 从 time:T6 拆出的独立模块）。
    //
    // 位置与尺寸是**独立值**，不跟随 time 的框：
    // - x / w 与 time 相同（刻度原来就横贯数字所在的宽度）；
    // - y = time 的底边 0.8327（原刻度"下落 0.13df"恰好等于刻度区域自身高度）；
    // - h = 0.6646 × 0.13 ÷ 1.31 ≈ 0.06595（刻度尺 0.055df + 标签 0.075df）。
    //
    // 于是拆分前后的像素位置完全一致；而它现在是一个普通模块，可以单独拖动 / 缩放 / 隐藏。
    ClockModule(
        id = "rail",
        kind = ClockModuleKind.RAIL,
        visible = true,
        x = 0.1207f,
        y = 0.8327f,
        w = 0.7585f,
        h = 0.06595f,
        scale = 1f,
        z = 25,
        style = "R1"
    ),
    // 秒线：**S1 顶线**；贴框顶、满宽（h 只是给编辑器留的命中区，线本身固定 3dp）
    ClockModule(
        id = "seconds",
        kind = ClockModuleKind.SECONDS,
        visible = true,
        x = 0f,
        y = 0f,
        w = 1f,
        h = 0.0403f,
        scale = 1f,
        z = 40,
        style = "S1"
    ),
    // 日期：**D1 单行小字**；贴可用区域顶部、居中。
    //
    // **90JL7 追加修复（2026-11-29，使用者反馈「日期根本不能左右拖动」）**：
    // 原来这里是 x=0 / w=1（满宽框）。满宽的框在编辑器里是**钉死的**：
    // settle() 用 clampStart(x, w) 把 x 钳进 [0, 1-w] = [0, 0]，
    // 而且 ClockModule.normalized() 也强制 x + w <= 1 —— 两处都让 x 只能是 0，
    // 于是日期只能上下动、左右怎么拖都不动（真机实测：拖 300px 后框纹丝不动）。
    //
    // 现在把框收紧到「内容 + 一点余量」：w = 0.30（约 876px，字宽实测 663px），
    // x = 0.35 使框中心仍在 0.50 —— **文字落点与改前一像素不差**（D1 是框内居中绘制），
    // 但框有了宽度，就可以左右拖到 [0, 0.70] 的任意位置。
    ClockModule(
        id = "date",
        kind = ClockModuleKind.DATE,
        visible = true,
        x = 0.35f,
        y = 0f,
        w = 0.30f,
        h = 0.125f,
        scale = 1f,
        z = 35,
        style = "D1"
    ),
    // 状态：**C2 文字行**；左上角。
    // 宽度 0.0961 → **0.196**：C2 完整显示「● 在线 <PC_NAME>」需要约 572px（基准设备），
    // 即 0.1957 归一化宽，原框只有 281px 会被截断，使用者 2026-11-28 拍板加宽。
    ClockModule(
        id = "status",
        kind = ClockModuleKind.STATUS,
        visible = true,
        x = 0f,
        y = 0f,
        w = 0.196f,
        h = 0.0625f,
        scale = 1f,
        z = 50,
        style = "C2"
    ),
    // 性能：**P1 单行**；左下方块，默认隐藏（本期没有数据，90JM 接完再由使用者打开）
    ClockModule(
        id = "perf",
        kind = ClockModuleKind.PERF,
        visible = false,
        x = 0f,
        y = 0.6639f,
        w = 0.4152f,
        h = 0.3361f,
        scale = 1f,
        z = 20,
        style = "P1"
    ),
    // 标识：**B1 角落小字**；右下角，默认显示
    ClockModule(
        id = "brand",
        kind = ClockModuleKind.BRAND,
        visible = true,
        // 90JL7：这一格**保持 530 × 198px 的布局框不变**（下面的尝试已回滚，结论见报告 §七.8）：
        // 曾试过把框收到 438 × 57px 让字贴边，但 B1 的字在**变矮的框里会贴到框底部**（不是垂直居中），
        // 真机实测文字整体下移 12px、且框与字的相对位置随框高变化 —— 属于渲染层行为，
        // 不在本卡可改范围。所以回到原值：框比字大，`y` 只能到 0.8625（字离底边约 82px）。
        // 要让它能贴边，正确做法是让编辑器的 clamp 按**内容矩形**算（允许布局框出屏），
        // 那会动到 `x + w ≤ 1` 这条数据层契约，需要单开一张卡。
        x = 0.8187f,
        y = 0.8625f,
        w = 0.1813f,
        h = 0.1375f,
        scale = 1f,
        z = 10,
        style = "B1"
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

/* ============================================================================
 * 协议 v2：样式变体注册表 + 排版预设（任务 90JL2A）
 *
 * 变体 id 全部从 `docs/设计/02-时钟样片.html` 抄，**不自己发明**：
 * time 用 T1–T8、seconds 用 S1–S5、date 用 D1–D5、status 用 C1–C5、
 * perf 用 P1–P5、brand 用 B1–B5。本文件只收使用者已选定的那些（见
 * `docs/设计/04-模块变体清单.md`），没选的不进表 —— 渲染端不该为没人要的样式付成本。
 * ========================================================================== */

/**
 * 一个模块在当前框尺寸下的可读性档位（协议 v2 §自由度规则）。
 *
 * 只有三档，够用且好判断：
 * - [FULL]：达到变体推荐的最小尺寸，按完整形态画；
 * - [COMPACT]：低于推荐尺寸但仍在**可读性下限**之上，可以画（渲染端可自行收紧间距）；
 * - [HIDDEN]：跌破可读性下限。**怎么处置由 [ClockDegradePolicy] 决定**——
 *   使用者 2026-11-28 拍板取「只缩小、不换变体」（见 [ClockDegradePolicy.SHRINK_ONLY]）。
 */
enum class ClockReadability {

    /** 完整形态：达到推荐最小尺寸。 */
    FULL,

    /** 简化形态：偏小但仍可读（渲染端可收紧留白，但字不许再缩）。 */
    COMPACT,

    /**
     * 跌破可读性下限。
     *
     * 注意：这**只表示"框已经比推荐值小很多"**，不表示"一定不能画"。
     * 到底换变体、等比缩字号还是不显示，由 [ClockDegradePolicy] 决定（调用方传入）。
     */
    HIDDEN
}

/**
 * 跌破可读性下限时（[ClockReadability.HIDDEN]）的处置策略。
 *
 * 三种都实现好了、单测都覆盖了，切换只改 [ClockDegradePolicy.ACTIVE] 一个常量，
 * 渲染端（90JL3）不需要写分支——这也是当初把它做成策略而不是写死的原因：
 * 使用者在 90JL2A 收尾时拍板「只缩小、不换变体」，但同一件事在不同设备上可能想要不同答案。
 */
enum class ClockDegradeMode {

    /**
     * **只缩小、不换变体**（使用者 2026-11-28 拍板，当前默认）。
     *
     * 保持使用者选的变体，按 [ClockVariants.fitScale] 等比缩字号让内容塞进框；
     * 不换样式、也不会突然消失。代价是极小框里字会看不清——这是使用者明确接受的取舍。
     */
    SHRINK_ONLY,

    /** 自动换更简的同类变体（[ClockVariant.fallbackStyle]）；更简的也放不下就不显示。 */
    SWAP_VARIANT,

    /** 跌破下限就不显示内容（不换变体、也不缩字号）。 */
    HIDE
}

/**
 * 降级策略的当前取值（唯一切换点）。
 *
 * 改这里 = 改全局行为；单测对三种模式都有用例，所以改完重跑 test 就知道有没有破。
 */
object ClockDegradePolicy {

    /** 当前生效的策略：使用者在 90JL2A 收尾时选定「只缩小、不换变体」。 */
    val ACTIVE: ClockDegradeMode = ClockDegradeMode.SHRINK_ONLY
}

/**
 * 一个**样式变体**的登记项（协议 v2）。
 *
 * 字段口径与 `docs/设计/04-模块变体清单.md` 一一对应，改任何数字都要同步改文档与单测。
 *
 * @property kind 属于哪个模块类型
 * @property style 样式短码（`T1` / `S1` …），与 JSON 里 [ClockModule.style] 同一个写法
 * @property name 中文名（给编辑器与文档用，不参与渲染）
 * @property minW 推荐最小宽（归一化，相对可用区域宽）
 * @property minH 推荐最小高（归一化）
 * @property floorW **可读性下限**宽：低于它就属于 [ClockReadability.HIDDEN]
 * @property floorH 可读性下限高
 * @property font 字号口径（一句话写清用哪个令牌 / 是否自绘缩放）
 * @property fallbackStyle 跌到下限时换成的更简变体短码；空串 = 没有更简的，直接不显示
 */
data class ClockVariant(
    val kind: ClockModuleKind,
    val style: String,
    val name: String,
    val minW: Float,
    val minH: Float,
    val floorW: Float,
    val floorH: Float,
    val font: String,
    val fallbackStyle: String = ""
) {

    /** 完整的变体 id，形如 `time:T1`（文档、日志、导出一律用这个写法）。 */
    val id: String
        get() = "${kind.id}:$style"

    /** 有没有「更简的兜底变体」。 */
    val hasFallback: Boolean
        get() = fallbackStyle.isNotBlank()
}

/**
 * 变体注册表（协议 v2 的唯一真相）。
 *
 * **取值只许走这里**：渲染 / 编辑器 / 测试都调 [resolve]，不要自己 switch kind 硬编码样式名，
 * 否则加一个变体要改四五个地方。
 *
 * 每个 kind 的**第一个登记项就是默认变体**（顺序即约定，单测会校验），
 * 所以老数据 `style = ""` 落到的一定是「与升级前外观等价」的那个。
 */
object ClockVariants {

    // ---- time：使用者选定的 4 种排版（T1 默认 / T2 读数板 / T5 竖排时刻表 / T6 日刻度）----

    /** T1 翻页卡：现状形态，两块卡拼 HH:mm。 */
    val TIME_T1 = ClockVariant(
        kind = ClockModuleKind.TIME,
        style = "T1",
        name = "翻页卡",
        minW = 0.30f,
        minH = 0.20f,
        floorW = 0.14f,
        floorH = 0.10f,
        font = "自绘缩放：先按 100sp 参考字号排版，再把行框等比缩到卡内目标框；不走 Tokens.Font 档",
        fallbackStyle = ""
    )

    /** T2 读数板：上下通栏细线 + 方点冒号 + 右侧秒数。 */
    val TIME_T2 = ClockVariant(
        kind = ClockModuleKind.TIME,
        style = "T2",
        name = "读数板",
        minW = 0.36f,
        minH = 0.22f,
        floorW = 0.24f,
        floorH = 0.14f,
        font = "自绘缩放（同 T1 口径）；「时 / 分 / 秒」小注 Font.caption 12sp × scale",
        fallbackStyle = "T1"
    )

    /** T5 竖排时刻表：时 / 分各一列，竖构图用。 */
    val TIME_T5 = ClockVariant(
        kind = ClockModuleKind.TIME,
        style = "T5",
        name = "竖排时刻表",
        minW = 0.18f,
        minH = 0.40f,
        floorW = 0.12f,
        floorH = 0.26f,
        font = "自绘缩放（按列宽算目标框）；列头「时 / 分」Font.caption 12sp × scale",
        fallbackStyle = "T1"
    )

    /** T6 日刻度：数字 + 48 格刻度尺 + 指针。 */
    val TIME_T6 = ClockVariant(
        kind = ClockModuleKind.TIME,
        style = "T6",
        name = "日刻度",
        minW = 0.34f,
        minH = 0.24f,
        floorW = 0.22f,
        floorH = 0.16f,
        font = "自绘缩放（同 T1 口径）；刻度标签 Font.caption 12sp × scale",
        fallbackStyle = "T1"
    )

    // ---- rail：只收 R1（任务 90JL6 从 T6 拆出的刻度尺，本期唯一变体）----

    /**
     * R1 日刻度尺：48 格横刻度 + accent 指针 + 00/06/12/18/24 五个标签。
     *
     * 参数从 T6 内部**原样照搬**（线宽 1px、48 格、刻度尺 0.055df、标签 0.075df、
     * 指针帽 0.07df、下落量 0.13df），所以拆分后观感与改造前一致。
     *
     * 尺寸口径：默认布局 0.7585 × 0.06595，基准设备（2924×1440）约 2218×95px；
     * 推荐最小高 0.06（≈86px）—— 低于它刻度与标签会明显挤在一起。
     */
    val RAIL_R1 = ClockVariant(
        kind = ClockModuleKind.RAIL,
        style = "R1",
        name = "日刻度尺",
        minW = 0.34f,
        minH = 0.06f,
        floorW = 0.22f,
        floorH = 0.04f,
        font = "自绘缩放：字号 = 框高 ÷ 0.13（沿用 T6 口径）；标签 Monospace 0.075 × 字号",
        fallbackStyle = ""
    )

    // ---- seconds：只收 S1（现状的顶线；其它 4 种未被选定）----

    /** S1 顶线：现状形态，贴框顶向两侧生长。 */
    val SECONDS_S1 = ClockVariant(
        kind = ClockModuleKind.SECONDS,
        style = "S1",
        name = "顶线",
        minW = 0.10f,
        minH = 0.02f,
        floorW = 0.06f,
        floorH = 0.02f,
        font = "无字号：线高固定 3dp × scale，长度只由 w 决定",
        fallbackStyle = ""
    )

    // ---- date：D1（默认单行）/ D2（竖排，竖构图剧本用）----

    /** D1 单行小字：现状形态。 */
    val DATE_D1 = ClockVariant(
        kind = ClockModuleKind.DATE,
        style = "D1",
        name = "单行小字",
        minW = 0.20f,
        minH = 0.04f,
        floorW = 0.12f,
        floorH = 0.03f,
        font = "Font.bodyLarge 16sp × scale（不是 clockMedium 40sp）",
        fallbackStyle = ""
    )

    /** D2 竖排：年 / 月 / 日 / 星期各一行。 */
    val DATE_D2 = ClockVariant(
        kind = ClockModuleKind.DATE,
        style = "D2",
        name = "竖排",
        minW = 0.08f,
        minH = 0.14f,
        floorW = 0.05f,
        floorH = 0.09f,
        font = "Font.bodyLarge 16sp × scale，四行、行距 lineHeightNormal",
        fallbackStyle = "D1"
    )

    // ---- status：C1（默认圆点）/ C2（文字行）/ C5（胶囊徽标）----

    /** C1 圆点：现状形态，8dp 点。 */
    val STATUS_C1 = ClockVariant(
        kind = ClockModuleKind.STATUS,
        style = "C1",
        name = "圆点",
        minW = 0.0096f,
        minH = 0.0194f,
        floorW = 0.005f,
        floorH = 0.01f,
        font = "无字号：点径 Tokens.Space.sm 8dp × scale；文字进 contentDescription",
        fallbackStyle = ""
    )

    /**
     * C2 文字行：圆点 + 在线 / 离线 + 电脑名，一行排开（使用者 2026-11-28 追加选定）。
     *
     * 尺寸口径来自实测：基准设备可用区 2924px 宽，8dp 点(28px) + 间隙 21px + 「在线」98px
     * + 间隙 21px + `<PC_NAME>`(15 字符 ×14sp，约 404px) ≈ **572px ≈ 0.1957 归一化宽**。
     * 所以推荐最小宽定 0.196；低于 0.196 时电脑名会被省略号截断（这是该变体的固有代价）。
     */
    val STATUS_C2 = ClockVariant(
        kind = ClockModuleKind.STATUS,
        style = "C2",
        name = "文字行",
        minW = 0.196f,
        minH = 0.04f,
        floorW = 0.12f,
        floorH = 0.03f,
        font = "Font.body 14sp × scale；圆点同 C1（8dp × scale）；电脑名超宽走省略号",
        fallbackStyle = "C1"
    )

    /** C5 胶囊徽标：点 + 在线态 + 电脑名，装在胶囊里。 */
    val STATUS_C5 = ClockVariant(
        kind = ClockModuleKind.STATUS,
        style = "C5",
        name = "胶囊徽标",
        minW = 0.16f,
        minH = 0.04f,
        floorW = 0.10f,
        floorH = 0.03f,
        font = "Font.body 14sp × scale（胶囊内行高 1.2），状态点同 C1",
        fallbackStyle = "C1"
    )

    // ---- perf：P1 单行 / P3 双环 / P4 横条 / P5 单表盘（P2 未被选定）----

    /** P1 单行：所有指标连成一行，条目数不固定时最稳的兜底。 */
    val PERF_P1 = ClockVariant(
        kind = ClockModuleKind.PERF,
        style = "P1",
        name = "单行",
        minW = 0.15f,
        minH = 0.05f,
        floorW = 0.10f,
        floorH = 0.035f,
        font = "Font.body 14sp × scale，等宽数字；单位小一号同档",
        fallbackStyle = ""
    )

    /** P3 双环仪表：前 2 条作环，其余小列。 */
    val PERF_P3 = ClockVariant(
        kind = ClockModuleKind.PERF,
        style = "P3",
        name = "双环仪表",
        minW = 0.30f,
        minH = 0.14f,
        floorW = 0.20f,
        floorH = 0.10f,
        font = "环内读数 Font.body 14sp × scale；标签 Font.caption 12sp × scale",
        fallbackStyle = "P1"
    )

    /** P4 横向条：每条一行「标签 + 进度条 + 读数」。 */
    val PERF_P4 = ClockVariant(
        kind = ClockModuleKind.PERF,
        style = "P4",
        name = "横向条",
        minW = 0.20f,
        minH = 0.10f,
        floorW = 0.14f,
        floorH = 0.06f,
        font = "Font.body 14sp × scale（标签同字号、弱色）；进度条高 = 字号 × 0.5",
        fallbackStyle = "P1"
    )

    /** P5 单表盘：第 1 条当表盘，其余小列。 */
    val PERF_P5 = ClockVariant(
        kind = ClockModuleKind.PERF,
        style = "P5",
        name = "单表盘",
        minW = 0.26f,
        minH = 0.13f,
        floorW = 0.18f,
        floorH = 0.09f,
        font = "表盘中心读数 Font.body 14sp × scale；小列标签 Font.caption 12sp × scale",
        fallbackStyle = "P1"
    )

    // ---- brand：B1（默认角落小字）/ B3（竖排侧标）----

    /** B1 角落小字：现状口径，低对比、50% 不透明度。 */
    val BRAND_B1 = ClockVariant(
        kind = ClockModuleKind.BRAND,
        style = "B1",
        name = "角落小字",
        minW = 0.08f,
        minH = 0.03f,
        floorW = 0.06f,
        floorH = 0.025f,
        font = "Font.caption 12sp × scale，不透明度 50%",
        fallbackStyle = ""
    )

    /** B3 竖排侧标：产品名与版本竖着排在侧边。 */
    val BRAND_B3 = ClockVariant(
        kind = ClockModuleKind.BRAND,
        style = "B3",
        name = "竖排侧标",
        minW = 0.03f,
        minH = 0.10f,
        floorW = 0.025f,
        floorH = 0.07f,
        font = "Font.caption 12sp × scale，逐字竖排，不透明度 50%",
        fallbackStyle = "B1"
    )

    /**
     * 全部已登记的变体（顺序 = 文档顺序；每类的**第一个是默认变体**）。
     *
     * 只收使用者选定的：time 4 种、rail 1 种（90JL6 新增）、seconds 1 种、date 2 种、
     * status 3 种、perf 4 种、brand 2 种，共 17 个。
     */
    val all: List<ClockVariant> = listOf(
        TIME_T1, TIME_T2, TIME_T5, TIME_T6,
        RAIL_R1,
        SECONDS_S1,
        DATE_D1, DATE_D2,
        STATUS_C1, STATUS_C2, STATUS_C5,
        PERF_P1, PERF_P3, PERF_P4, PERF_P5,
        BRAND_B1, BRAND_B3
    )

    /** 按 kind 取全部变体（第一个是默认变体）；一定有值，单测保证。 */
    fun of(kind: ClockModuleKind): List<ClockVariant> = all.filter { it.kind == kind }

    /** 某个 kind 的默认变体。 */
    fun defaultOf(kind: ClockModuleKind): ClockVariant = of(kind).first()

    /**
     * 按「类型 + 任意写法的短码」查变体；查不到就返回 null（调用方用 [resolve] 兜底）。
     *
     * 认这三种写法（大小写不敏感、去首尾空白）：`T1`、`time:T1`、`time/T1`。
     * 为什么这么宽容：手工改配置 / 老样片导出 JSON / 编辑器回写，三种来源的写法不一样，
     * 全都在这里归一，就不会有哪种写法「看起来对但读不出来」。
     */
    fun find(kind: ClockModuleKind, rawStyle: String): ClockVariant? {
        // 统一成「短码」再比：去掉可能的 "time:" / "time/" 前缀，再压成大写
        val raw = rawStyle.trim()
        val withoutPrefix = when {
            raw.contains(':') -> raw.substringAfter(':')
            raw.contains('/') -> raw.substringAfter('/')
            else -> raw
        }
        val code = withoutPrefix.trim().uppercase()
        if (code.isEmpty()) return null
        return of(kind).firstOrNull { it.style.uppercase() == code }
    }

    /**
     * 取「实际生效」的变体：查不到（空串 / 拼错 / 这版没有）一律回落该 kind 的默认变体。
     *
     * **这是协议 v2 的唯一入口**，保证未知 style 不会崩、也不会让模块凭空消失。
     */
    fun resolve(kind: ClockModuleKind, rawStyle: String): ClockVariant =
        find(kind, rawStyle) ?: defaultOf(kind)

    /** 判定一个变体在给定框尺寸下的可读性档位（归一化宽高，0–1）。 */
    fun readability(variant: ClockVariant, w: Float, h: Float): ClockReadability = when {
        w >= variant.minW && h >= variant.minH -> ClockReadability.FULL
        w >= variant.floorW && h >= variant.floorH -> ClockReadability.COMPACT
        else -> ClockReadability.HIDDEN
    }

    /**
     * 框太小时**等比缩字号**的系数（只在 [ClockDegradeMode.SHRINK_ONLY] 下使用）。
     *
     * 口径：框相对推荐最小尺寸「有多大」，就缩多少，**封顶到 [SHRINK_FLOOR]**：
     * 例如 `time:T2` 框 0.18 × 0.11（推荐 0.36 × 0.22），宽高都只有一半 → 返回 0.5；
     * 再小也不会低于 0.5（再小就不是"看不清"而是"看不见"，那时暴露给编辑器更合适）。
     *
     * 渲染端用法：`fontSize = 令牌档 × module.scale × ClockVariants.fitScale(...)`。
     */
    fun fitScale(variant: ClockVariant, w: Float, h: Float): Float {
        val kx = if (variant.minW > 0f) w / variant.minW else 1f
        val ky = if (variant.minH > 0f) h / variant.minH else 1f
        return minOf(1f, kx, ky).coerceAtLeast(SHRINK_FLOOR)
    }

    /** 等比缩字号的最低系数：再小就不是可读性问题了，交回编辑器提示用户。 */
    const val SHRINK_FLOOR: Float = 0.5f

    /**
     * 跌到可读性下限时该画什么（协议 v2 §自由度规则的核心函数）。
     *
     * **行为完全由 [ClockDegradePolicy.ACTIVE] 决定**（使用者 2026-11-28 拍板取「只缩小、不换变体」）：
     *
     * - `SHRINK_ONLY`（当前）：**永远原样返回这个变体**，不换样式、也不返回 null；
     *   框小就靠 [fitScale] 缩字号，渲染端照常画。
     * - `SWAP_VARIANT`：沿 [ClockVariant.fallbackStyle] 换成更简的同类变体；
     *   更简的也放不下 → 返回 null（这段内容不显示）。
     * - `HIDE`：跌到 HIDDEN 直接返回 null。
     *
     * 任何模式都**不抛异常**；[ClockDegradeMode.SWAP_VARIANT] 的递归上限 4 层，注册表里不存在环。
     */
    fun effective(
        variant: ClockVariant,
        w: Float,
        h: Float,
        policy: ClockDegradeMode = ClockDegradePolicy.ACTIVE
    ): ClockVariant? = when (policy) {
        // 只缩小、不换变体：样式永远不变，框小由 fitScale 负责
        ClockDegradeMode.SHRINK_ONLY -> variant

        // 跌破下限就不显示
        ClockDegradeMode.HIDE ->
            if (readability(variant, w, h) == ClockReadability.HIDDEN) null else variant

        // 换更简的同类变体；更简的也放不下就不显示
        ClockDegradeMode.SWAP_VARIANT -> swapOrHide(variant, w, h)
    }

    /** [ClockDegradeMode.SWAP_VARIANT] 的实现：沿兜底链往下找，找不到能画的就返回 null。 */
    private fun swapOrHide(variant: ClockVariant, w: Float, h: Float): ClockVariant? {
        var current: ClockVariant? = variant
        var guard = 0
        while (current != null && guard < 4) {
            if (readability(current, w, h) != ClockReadability.HIDDEN) return current
            current = find(current.kind, current.fallbackStyle)
            guard++
        }
        return null
    }

    /**
     * 模块级快捷入口：按模块自己的 [ClockModule.kind] / [ClockModule.style] / 框尺寸，
     * 返回「实际该画哪个变体」，null = 不显示内容。
     */
    fun effective(
        module: ClockModule,
        policy: ClockDegradeMode = ClockDegradePolicy.ACTIVE
    ): ClockVariant? = effective(module.variant(), module.w, module.h, policy)
}

/**
 * 一套**排版预设**（剧本）：一份完整布局 + 一个名字。
 *
 * 设计要点（对应任务卡的「预设套用后仍可继续手动改」）：
 * 1. 预设**只是常量**，套用 = 把 [layout] 写进配置（`store.save(settings.copy(clockLayout = preset.applied()))`）；
 * 2. 套用之后它就是一份普通布局，拖动 / 缩放 / 换变体照常，不会被「预设」锁定；
 * 3. 预设里写的是**显式短码**或空串（空串 = 默认变体），两种都能被 [ClockVariants.resolve] 读懂。
 */
@Serializable
data class ClockPreset(
    val id: String,
    val name: String,
    val layout: ClockLayout
) {

    /**
     * 套用后的布局（钳制过；方向沿用 [base]，默认沿用预设自己的）。
     *
     * 之所以保留 base 的方向：将来加竖屏时，「套用预设」不该把用户的横/竖选择改掉。
     */
    fun applied(base: ClockLayout = layout): ClockLayout = ClockLayout(
        orientation = ClockLayout.normalizeOrientation(base.orientation),
        modules = layout.modules
    ).normalized()
}

/** 把任意布局包成一份预设（往返用；内部会先归一化，保证幂等）。 */
fun ClockLayout.asPreset(id: String, name: String): ClockPreset =
    ClockPreset(id = id, name = name, layout = normalized())

/**
 * 使用者选定的几套排版剧本（2026-11-28 依据 `docs/设计/08-时钟样片说明.md` §五 推荐）。
 *
 * 三套覆盖三种使用场景：床头一台钟 / 仪表读数 / 竖构图侧栏。
 * 套用任何一套都不会改 `schemaVersion`，也不会碰其它设置字段。
 */
object ClockPresets {

    /** 默认定稿：与 [DEFAULT_CLOCK_LAYOUT] **逐字段相同**，套用它 = 恢复默认外观。 */
    const val ID_CLASSIC: String = "classic"

    /** 仪表读数：T2 读数板当主视觉。 */
    const val ID_INSTRUMENT: String = "instrument"

    /** 竖构时刻表：T5 竖排 + D2 竖排日期 + C5 胶囊 + B3 竖排标识。 */
    const val ID_VERTICAL: String = "vertical"

    /**
     * 默认定稿（原「经典翻页」）：**直接引用 [DEFAULT_CLOCK_MODULES]**，套用它 = 一键回到默认外观。
     *
     * 名字在 2026-11-28 改过一次：默认布局不再全是各类型的默认变体，
     * 而是使用者逐个指定的 T6 / S1 / D1 / C2 / P1 / B1，
     * 所以再叫「经典翻页」会误导（它现在演的是「日刻度」）。
     * **id 保持 `classic` 不变**，避免已经存过 `classic` 的地方失效。
     */
    val CLASSIC: ClockPreset = ClockPreset(
        id = ID_CLASSIC,
        name = "默认定稿",
        layout = ClockLayout(
            orientation = ClockLayout.ORIENTATION_LANDSCAPE,
            modules = DEFAULT_CLOCK_MODULES
        )
    )

    /** 仪表读数：时间用 T2 撑满，秒数并入 T2 右侧所以秒线隐藏，性能用 P4 横向条打开。 */
    val INSTRUMENT: ClockPreset = ClockPreset(
        id = ID_INSTRUMENT,
        name = "仪表读数",
        layout = ClockLayout(
            orientation = ClockLayout.ORIENTATION_LANDSCAPE,
            modules = listOf(
                // 时间：T2 读数板，左右各留 8% 呼吸位
                ClockModule(
                    id = "time",
                    kind = ClockModuleKind.TIME,
                    visible = true,
                    x = 0.08f,
                    y = 0.16f,
                    w = 0.84f,
                    h = 0.60f,
                    scale = 1f,
                    z = 30,
                    style = "T2"
                ),
                // 秒线：T2 右侧已有秒数，这里隐藏避免重复读数
                ClockModule(
                    id = "seconds",
                    kind = ClockModuleKind.SECONDS,
                    visible = false,
                    x = 0f,
                    y = 0f,
                    w = 1f,
                    h = 0.02f,
                    scale = 1f,
                    z = 40,
                    style = "S1"
                ),
                // 日期：仍在秒线下方那一行
                ClockModule(
                    id = "date",
                    kind = ClockModuleKind.DATE,
                    visible = true,
                    x = 0f,
                    y = 0.0267f,
                    w = 1f,
                    h = 0.06f,
                    scale = 1f,
                    z = 35,
                    style = "D1"
                ),
                // 状态：右上角圆点，与现状一致
                ClockModule(
                    id = "status",
                    kind = ClockModuleKind.STATUS,
                    visible = true,
                    x = 0.9761f,
                    y = 0.0292f,
                    w = 0.0096f,
                    h = 0.0194f,
                    scale = 1f,
                    z = 50,
                    style = "C1"
                ),
                // 性能：左下角 P4 横向条，这套剧本里打开
                ClockModule(
                    id = "perf",
                    kind = ClockModuleKind.PERF,
                    visible = true,
                    x = 0.0191f,
                    y = 0.8708f,
                    w = 0.30f,
                    h = 0.10f,
                    scale = 1f,
                    z = 20,
                    style = "P4"
                ),
                // 标识：右下角小字（这套剧本里打开，压住右下角空白）
                ClockModule(
                    id = "brand",
                    kind = ClockModuleKind.BRAND,
                    visible = true,
                    x = 0.8609f,
                    y = 0.9308f,
                    w = 0.12f,
                    h = 0.04f,
                    scale = 1f,
                    z = 10,
                    style = "B1"
                )
            )
        )
    )

    /** 竖构时刻表：窄高的时间列 + 右侧竖排日期 + 底部胶囊 + 右边缘竖排标识。 */
    val VERTICAL: ClockPreset = ClockPreset(
        id = ID_VERTICAL,
        name = "竖构时刻表",
        layout = ClockLayout(
            orientation = ClockLayout.ORIENTATION_LANDSCAPE,
            modules = listOf(
                // 时间：T5 竖排两列，居中偏左，给右侧留信息位
                ClockModule(
                    id = "time",
                    kind = ClockModuleKind.TIME,
                    visible = true,
                    x = 0.30f,
                    y = 0.16f,
                    w = 0.22f,
                    h = 0.62f,
                    scale = 1f,
                    z = 30,
                    style = "T5"
                ),
                // 秒线：竖构图里不用（T5 不带秒），隐藏
                ClockModule(
                    id = "seconds",
                    kind = ClockModuleKind.SECONDS,
                    visible = false,
                    x = 0f,
                    y = 0f,
                    w = 1f,
                    h = 0.02f,
                    scale = 1f,
                    z = 40,
                    style = "S1"
                ),
                // 日期：D2 四行竖排，贴在时间列右侧
                ClockModule(
                    id = "date",
                    kind = ClockModuleKind.DATE,
                    visible = true,
                    x = 0.60f,
                    y = 0.22f,
                    w = 0.12f,
                    h = 0.24f,
                    scale = 1f,
                    z = 35,
                    style = "D2"
                ),
                // 状态：C5 胶囊徽标，底部居中
                ClockModule(
                    id = "status",
                    kind = ClockModuleKind.STATUS,
                    visible = true,
                    x = 0.34f,
                    y = 0.86f,
                    w = 0.26f,
                    h = 0.05f,
                    scale = 1f,
                    z = 50,
                    style = "C5"
                ),
                // 性能：竖构图不放性能
                ClockModule(
                    id = "perf",
                    kind = ClockModuleKind.PERF,
                    visible = false,
                    x = 0.0191f,
                    y = 0.8908f,
                    w = 0.24f,
                    h = 0.08f,
                    scale = 1f,
                    z = 20,
                    style = "P1"
                ),
                // 标识：B3 竖排侧标贴右边缘
                ClockModule(
                    id = "brand",
                    kind = ClockModuleKind.BRAND,
                    visible = true,
                    x = 0.94f,
                    y = 0.42f,
                    w = 0.05f,
                    h = 0.16f,
                    scale = 1f,
                    z = 10,
                    style = "B3"
                )
            )
        )
    )

    /** 全部预设（第一套是「恢复默认」用的默认定稿）。 */
    val all: List<ClockPreset> = listOf(CLASSIC, INSTRUMENT, VERTICAL)

    /** 按 id 取预设；没有就返回 null（调用方自己决定要不要提示）。 */
    fun byId(id: String): ClockPreset? = all.firstOrNull { it.id == id }
}

