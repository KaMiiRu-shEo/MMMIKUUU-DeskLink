package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockPreset
import com.mmmikuuu.desklink.data.ClockVariant
import com.mmmikuuu.desklink.data.ClockVariantNames
import com.mmmikuuu.desklink.data.ClockVariants
import kotlin.math.roundToInt

/*
 * 表盘编辑模式的**纯逻辑**（任务 90JL4，第一半：只管位置）。
 *
 * 为什么单独一个文件、而且一点 Compose 都不碰：
 * 手势本身没法在 JVM 单测里跑（要 Robolectric / 真机），但「拖完落在哪」
 * 是纯数学 —— 1/8 吸附、边界钳制、快照保存/取消，全都可以用断言锁死。
 * 界面上 "看起来偏了一点" 在 2924px 宽的屏上是几十像素，肉眼未必看得出来，
 * 只有断言靠得住（与 90JL3 的 ModuleGeometry 同一个理由）。
 *
 * 90JL4（第一半）**只做位置**：不改 w / h / scale / visible / style / z。
 *
 * 90JL5（本卡）再叠加第四件事：**右下角一个拖拽把手**（单手、比双指更精确）。
 * 把手同样只乘 [ClockModule.scale]，并且**自成一条命中通道**（先判把手、再判模块体），
 * 与拖动、双指捏合互不干扰 —— 见 [resizeHandleRect] / [scaledByDrag]。
 *
 * 90JL4A（本卡）在同一套纯函数上**叠加**三件事，位置逻辑一行没改：
 * 1. 双指缩放：只乘 [ClockModule.scale]（钳制 [ClockModule.SCALE_MIN]–[ClockModule.SCALE_MAX]），
 *    **绝不改 w / h**（硬性要求 2）；
 * 2. 显隐：只翻 [ClockModule.visible]；
 * 3. 30 秒无操作自动退出：只算「该不该退」，计时由界面层的 `LaunchedEffect` 负责。
 */

/**
 * 编辑模式的常量与纯函数集合。
 *
 * 三条口径先写清楚，后面代码照此实现：
 * 1. **拖动中**（手指没松）：原始位移，不吸附、不钳制 —— 跟手优先，手指在哪模块就在哪；
 * 2. **松手时**：先吸附到 1/8 网格，再把结果钳进 `[0, 1 - w]` / `[0, 1 - h]`；
 * 3. **钳制优先于吸附**：吸附可能把 x 推到 1.0（例如 0.97 吸附成 1.0），
 *    此时 `x + w > 1`，必须由钳制拉回 1 - w。所以顺序是「先吸附、后钳制」，
 *    最终结果**保证不出界**，但**不保证一定落在格点上**（这条有单测断言，别改顺序）。
 */
internal object ClockEditLogic {

    /**
     * 编辑态「无操作自动退出」的时长：30 秒（任务卡指定）。
     *
     * 为什么需要它：桌搭模式是**常亮屏**摆着看的，用户长按进了编辑态之后一旦走开，
     * 屏幕会一直停在「半透明遮罩 + 一堆细边框」的样子，等于把界面卡在编辑态。
     * 30 秒没有交互就自动退出，并且**不保存**（回滚到进入前快照）。
     */
    const val AUTO_EXIT_MS: Long = 30_000L

    /**
     * 「距上一次交互够不够 30 秒」→ 该不该自动退出。
     *
     * 把计时拆成两个纯值（上一次交互的开机毫秒 + 现在），是为了让这条规则能在 JVM 上被断言：
     * 真正的计时由界面层的 `LaunchedEffect(editing)` 里那个循环负责，它每次醒来都重新
     * 读一次「上一次交互时刻」—— 所以**任何一次交互都会把倒计时推后 30 秒**。
     *
     * @param startElapsedMs 这一轮计时开始时的开机毫秒（SystemClock.elapsedRealtime）
     * @param nowElapsedMs 现在（同一个时钟）
     */
    fun shouldAutoExit(startElapsedMs: Long, nowElapsedMs: Long): Boolean =
        nowElapsedMs - startElapsedMs >= AUTO_EXIT_MS

    /** 这一轮还剩下的毫秒数（给 `delay` 用；已经到点就是 0，不会是负数）。 */
    fun remainingAutoExitMs(startElapsedMs: Long, nowElapsedMs: Long): Long =
        (AUTO_EXIT_MS - (nowElapsedMs - startElapsedMs)).coerceIn(0L, AUTO_EXIT_MS)

    /**
     * 网格格数：**1/32 屏**（2026-11-29 使用者反馈「吸附格子太大，没法微调」后从 1/8 改细）。
     *
     * 换算成基准设备（可用区 2924 × 1440）就是**一横格 91px / 一竖格 45px**：
     * 上一版 1/8 是 366px × 180px，手指稍微一偏就跳过两格，根本没法微调。
     *
     * 为什么不再更细：再细（1/64）会让"吸附"几乎等于没吸附，松手后的对齐感消失；
     * 45px 的竖向步长已经小于一个手指肚，够用了。**要改就改这一个常量**（网格绘制、
     * 吸附、单测都从它派生）。
     */
    const val GRID_STEPS: Int = 32

    /** 一格（归一化宽度）：0.03125。 */
    const val GRID: Float = 1f / GRID_STEPS.toFloat()

    /**
     * 把归一化值吸附到最近的 1/8 格点。
     *
     * 正好落在两格中间（0.0625、0.1875 这种）时**向上取整** —— 这是 Kotlin
     * `roundToInt` 的既有语义（0.5 → 1），不是随手写的。写在这里是因为它可被单测观察：
     * 换个实现（例如 `floor(v + 0.5)`）在负数上结果不同，会悄悄改变手感。
     */
    fun snapToGrid(value: Float): Float =
        (value * GRID_STEPS).roundToInt().toFloat() / GRID_STEPS

    /**
     * 把某个轴的起点钳进 `[0, 1 - size]`。
     *
     * @param start 归一化起点（x 或 y）
     * @param size 该轴的长度（w 或 h）
     */
    fun clampStart(start: Float, size: Float): Float {
        // 上限先兜一次底：w / h 若被人为改成 > 1，1 - size 会是负数，
        // 直接 coerceIn(0f, 负数) 会抛 IllegalArgumentException。
        val max = (1f - size).coerceAtLeast(0f)
        return start.coerceIn(0f, max)
    }

    /**
     * 横向钳制：让**内容矩形**（而不是布局框）留在可用区域内。
     *
     * 值域推导（全部归一化）：
     * - 内容左边 = x + w × 左内缩 ≥ 0  →  x ≥ −w × 左内缩
     * - 内容右边 = x + w × (1 − 右内缩) ≤ 1  →  x ≤ 1 − w × (1 − 右内缩)
     *
     * 也就是说**布局框允许探出屏幕** —— 探出的量正好是内缩量。
     * 只有这样，time / brand 这类「框比内容大一圈」的模块，外边框才能真正贴到屏幕边
     * （使用者 2026-11-29：「为什么右下角的版本模块上下不能贴边」）。
     */
    fun clampContentStartX(start: Float, module: ClockModule): Float {
        val insets = contentInsetsOf(module)
        val min = -module.w * insets.left
        val max = 1f - module.w * (1f - insets.right)
        return start.coerceIn(min, max.coerceAtLeast(min))
    }

    /** 纵向钳制：与 [clampContentStartX] 对称。 */
    fun clampContentStartY(start: Float, module: ClockModule): Float {
        val insets = contentInsetsOf(module)
        val min = -module.h * insets.top
        val max = 1f - module.h * (1f - insets.bottom)
        return start.coerceIn(min, max.coerceAtLeast(min))
    }

    /**
     * 拖动中的实时位移：原样加减，**不吸附、不钳制**。
     *
     * 为什么不在拖动中也钳制：卡片在手指底下"贴住边缘不动"会让人以为拖丢了；
     * 允许它暂时越界、松手时再拉回来，符合「跟手优先」的直觉。
     */
    fun moved(module: ClockModule, dx: Float, dy: Float): ClockModule =
        module.copy(x = module.x + dx, y = module.y + dy)

    /**
     * 松手时的落位：**先吸附、后钳制**（顺序有单测守着）。
     *
     * 只改 x / y。w / h / scale / visible / style / z 一律原样带过去 ——
     * 本卡碰任何一个都会越界到 90JL4A 的范围。
     */
    fun settle(module: ClockModule): ClockModule {
        // 2026-11-29：吸附的基准是**内容矩形的左上边**，不是布局框的 x / y。
        //
        // 为什么必须换：使用者反馈「定位格子与外框不符合」。
        // 编辑框画的是内容矩形（居中收缩后的），而布局框比它大一圈 ——
        // 若仍按 module.x 吸附，内容矩形的左边就会比格线偏出去 (框宽 - 内容宽)/2，
        // date 上这个偏移高达 1213px，看起来就是「框永远对不上格子」。
        //
        // 换过来之后：**内容矩形的边精确落在格线上**，而它正是用户看到的框。
        // 90JL7：内缩量改成**四边各自**的比例（内容不一定在框里居中，见 [contentInsetsOf]），
        // 所以这里只用左 / 上两条边，右边 / 下边由 [resizedByHandle] 负责。
        val insets = contentInsetsOf(module)
        val insetX = module.w * insets.left
        val insetY = module.h * insets.top
        // 90JL7：钳制基准从「布局框」换成「内容矩形」—— 允许布局框出屏，只保证外边框不出屏。
        // 为什么必须换：布局框比内容大一圈时，按布局框钳制会让外边框永远离屏幕边一段距离
        // （使用者反馈「版本模块上下不能贴边」）。
        val x = clampContentStartX(snapToGrid(module.x + insetX) - insetX, module)
        val y = clampContentStartY(snapToGrid(module.y + insetY) - insetY, module)
        return module.copy(x = x, y = y)
    }

    /* ============================================================
     * 90JL4A 新增：缩放（只乘 scale）与显隐
     * ============================================================ */

    /**
     * 双指捏合：**只改字号系数 [ClockModule.scale]**，w / h 一个字节都不动。
     *
     * 为什么必须这么写（硬性要求 2）：缩放双指很容易让人顺手去改框尺寸，
     * 但框一改，模块就和「布局数据」脱节了 —— 预设、模板、渲染三处都要跟着改。
     * 把缩放定义成「字号乘一个系数」，框不变、位置不变，只有字变大变小，
     * 这也正是协议 §2.3 第 1 条「不许按框拉伸字形」的口径。
     *
     * 结果钳进 [ClockModule.SCALE_MIN]–[ClockModule.SCALE_MAX]（0.5–3.0）。
     *
     * @param factor 相对倍数（例如 1.05 表示放大 5%）；非数或 <= 0 一律当作「不变」
     */
    fun scaled(module: ClockModule, factor: Float): ClockModule {
        if (!factor.isFinite() || factor <= 0f) return module
        val next = (module.scale * factor)
            .coerceIn(ClockModule.SCALE_MIN, ClockModule.SCALE_MAX)
        return module.copy(scale = next)
    }

    /**
     * 双指捏合结束后的落位：缩放**不产生新的越界**，所以这里不吸附坐标。
     *
     * 为什么不复用 [settle]：settle 会吸附 x / y —— 双指缩放之后把模块位置
     * 吸到 1/8 格上是「用户没要求的位移」，手感上等于缩一下模块自己跳一格。
     * 这里只把 scale 钳一次（防浮点误差越界），坐标原样保留。
     */
    fun settleScale(module: ClockModule): ClockModule =
        module.copy(scale = module.scale.coerceIn(ClockModule.SCALE_MIN, ClockModule.SCALE_MAX))

    /**
     * 显隐开关：**只翻 visible**，坐标 / 尺寸 / 字号 / 变体 / 层级全部原样保留。
     *
     * 「隐藏后再打开还在原位」就是靠这条：隐藏只是不画，坐标不丢（协议 §2.2）。
     * 单测 toggleVisibleIsIdempotent 守「连点两次 = 回到原样」。
     */
    fun toggled(module: ClockModule): ClockModule = module.copy(visible = !module.visible)

    /**
     * 编辑态每个模块右上角的显隐小方块（16dp）该画在哪。
     *
     * 三条口径：
     * 1. **隐藏的模块也画**：否则关掉一个模块之后就再也点不回来（它没有框、也没有按钮）；
     * 2. 方块贴**用户看到的外边框（内容矩形）**的右上角，向外让出一点，避免正好压住内容；
     * 3. 方块整体保持在可用区域内（贴边模块的方块会被推回屏内，不然点不到）。
     *
     * **90JL7 追加（使用者 2026-11-29：「布局框应该跟随外边框」）**：
     * 这里原来按 [pixelRectOf]（布局框）算，于是 time 的方块会飘在框外上方约 90px 的空白处、
     * 看起来像个孤立的小蓝点。现在与编辑框、虚影、把手、吸附基准**全部改用内容矩形**，
     * 编辑层只剩下一套矩形：框在哪，方块就在哪。
     *
     * @param sizePx 方块边长（16dp 换算成 px）
     * @param outPx 方块相对外边框右上角向外的让位（px）
     */
    fun toggleButtons(
        layout: ClockLayout,
        areaWidth: Float,
        areaHeight: Float,
        sizePx: Float,
        outPx: Float
    ): List<ClockEditToggle> = layout.modules.map { module ->
        val box = contentRectOf(module, areaWidth, areaHeight)
        val left = (box.right - sizePx / 2f + outPx)
            .coerceIn(0f, (areaWidth - sizePx).coerceAtLeast(0f))
        val top = (box.top - sizePx / 2f - outPx)
            .coerceIn(0f, (areaHeight - sizePx).coerceAtLeast(0f))
        ClockEditToggle(
            id = module.id,
            visible = module.visible,
            rect = Rect(left, top, left + sizePx, top + sizePx)
        )
    }

    /**
     * 内容矩形左边（归一化）。**吸附 / 准星 / 网格对齐都用它，不用 module.x**。
     *
     * 为什么必须单独给：布局框左边是 `module.x`，而用户看到的框左边是
     * `x + w × 左内缩`；两者差一个内缩量。若准星还按 module.x 画，线就会落在框外。
     */
    fun contentLeftNorm(module: ClockModule): Float =
        module.x + module.w * contentInsetsOf(module).left

    /** 内容矩形上边（归一化）。与 [contentLeftNorm] 同理。 */
    fun contentTopNorm(module: ClockModule): Float =
        module.y + module.h * contentInsetsOf(module).top

    /** 显隐方块的边长：16dp。与 [com.mmmikuuu.desklink.ui.clock.edit.ClockEditOverlay] 的同名常量一值。 */
    const val TOGGLE_DP: Int = 16

    /** 显隐方块相对模块框右上角向外的让位：4dp（不压住模块内容）。 */
    const val TOGGLE_OUT_DP: Int = 4

    /** 手指按在哪个显隐方块上（没有就是 null）。**只认方块本身**，不认模块框。 */
    fun toggleAt(buttons: List<ClockEditToggle>, position: Offset): ClockEditToggle? =
        buttons.firstOrNull { it.rect.contains(position) }

    /* ============================================================
     * 90JL5 新增：右下角拖拽把手（只改 scale，只做右下角一个）
     * ============================================================ */

    /** 把手热区的边长：20dp（任务卡指定）。比显隐方块（16dp）大一点，因为它是连续拖拽。 */
    const val HANDLE_TOUCH_DP: Int = 20

    /** 把手视觉点的边长：8dp（任务卡指定的「8dp 实心点」）。 */
    const val HANDLE_DOT_DP: Int = 8

    /**
     * 把手相对模块框右下角**向内**的让位：4dp。
     *
     * 为什么往内而不是往外：往外会和右上角的显隐方块在视觉上挤到一起，
     * 更重要的是贴在屏边的模块会把把手整个推出屏幕 —— 往内缩永远在模块框里，
     * 而模块框本身一定在可用区域内（[clampStart] 保证 x + w <= 1）。
     */
    const val HANDLE_INSET_DP: Int = 4

    /**
     * 拖拽把手时：**纵向拖满一个可用区高 = 缩放系数变化 1.0**（往上拖 = 放大）。
     *
     * 为什么按「可用区高」而不是固定 dp：屏幕大小、横竖都不一样，
     * 用屏高比例做基准，手感在任何设备上都一致（从底部拖到顶部恰好 +1.0 倍）。
     * 换算里用到的像素量与屏幕密度由调用方按当前屏幕传进来，本文件不写死任何像素。
     */
    const val SCALE_PER_SCREEN_HEIGHT: Float = 1f

    /**
     * 「贴边」判定用的容差（归一化坐标）：0.5%。
     *
     * 为什么不用精确的 == 1f：拖到边上松手会被 [clampStart] 钳成 1 - w，
     * 浮点算下来是 0.99999994 这种值，用等号会漏判 —— 漏判的后果是把手有一半在屏幕外。
     */
    const val EDGE_EPSILON: Float = 0.005f

    /* ============================================================
     * 2026-11-29 新增：编辑态网格（吸附格的可见化）
     * ============================================================ */


    /**
     * 内容外接矩形相对**模块框**四边的内缩比例（左 / 上 / 右 / 下）。
     *
     * 为什么是「四边各自一个比例」而不是「宽高各一个比例」：
     * 旧口径假设内容在框里**居中**，于是只能表达"缩小一圈"。
     * 90JL7 真机上逐模块量过之后发现两条不成立：
     * ① date / time 的内容确实居中，但收得不够（旧比例把 date 框算成 430px，实际字宽 663px，
     *    字从框的左右两边各探出去 11x px ——「框比内容窄」，与"框比内容大"同样是错位）；
     * ② brand（B1）的字是**靠框右边**排的，框左边留了一整段空白；
     * 中心对称的比例怎么调都盖不住这种偏心，必须四边分开给。
     *
     * 数值来源（2026-11-29 真机，3200×1440 横屏，密度 560dpi）：
     * 逐模块在编辑态截图里量「编辑框的四条边」与「该模块墨迹的四条边」的像素差，
     * 再除以该模块的布局框宽 / 高。报告 `docs/验收报告/90JL7-报告.md` §五 有原始像素表。
     *
     * 口径说明（与 90JL6 一致）：**框仍然是布局框**（协议字段，命中区 + 可读性判定），
     * 这里给的只是"画框 / 算吸附 / 放把手"用的视觉边界，一个数据字段都不改。
     */
    data class ContentInsets(
        /** 左边内缩 / 框宽 */
        val left: Float,
        /** 上边内缩 / 框高 */
        val top: Float,
        /** 右边内缩 / 框宽（负值 = 框比布局框略宽，见 brand） */
        val right: Float,
        /** 下边内缩 / 框高 */
        val bottom: Float
    )

    /**
     * 每种模块的内容外接矩形（四边内缩比例，纯常量表）。
     *
     * 这张表就是「框贴合内容」的唯一真相：编辑框、拖动热区、右下角把手、吸附基准
     * 全部从它派生，所以四者不可能再互相错位。
     *
     * 已知边界（如实登记）：常量是按**当前默认内容**量的 ——
     * · time 的 "HH:MM" 是等宽数字，任何时刻宽度一致，表永远成立；
     * · date 的星期 / 日期位数变化会让字宽浮动 ±1 个字，误差在 30px 内；
     * · status 的电脑名、perf 的读数长度会变（90JM 接真数据后 perf 会明显变长），
     *   那时这两条要按新内容重新标定 —— 报告 §七 已登记。
     */
    fun contentInsetsOf(kind: ClockModuleKind): ContentInsets = when (kind) {
        // T6：数字由「框高 ÷ 1.31」解算后**居中绘制**。这里有一个必须说明的坑：
        // 数字用的是**等宽（tabular）排版**，所以「16:41」和「16:58」的**排版盒一样宽**，
        // 但字形墨迹不一样宽（"1" 窄、"8" 宽）—— 真机实测同一个框里，
        // 末位是 "1" 时墨迹右缘 2465，末位是 "8" 时 2573，差 108px。
        // 所以时间框**不能按某一张截图的墨迹标定**（否则末位一变就切字），
        // 要按「文字排版盒」标定：左右各收 103/2216 ≈ 0.0465（真机 594…2604），
        // 上下按墨迹上下沿（含 "8" 的圆顶外扩）收 0.2017 / 0.1933。
        // 结果：任何时刻数字都在框内，左右最多留白约 4%（"1" 的字形特性），绝不会切字。
        ClockModuleKind.TIME -> ContentInsets(left = 0.0465f, top = 0.2017f, right = 0.0465f, bottom = 0.1933f)
        // R1：框本身就是「刻度尺 + 标签」，内容 = 框，不收缩
        ClockModuleKind.RAIL -> ContentInsets(left = 0f, top = 0f, right = 0f, bottom = 0f)
        // S1：线贴框顶、长度随秒数变化，永远在框内 —— 框即内容的上界，不收缩
        ClockModuleKind.SECONDS -> ContentInsets(left = 0f, top = 0f, right = 0f, bottom = 0f)
        // D1：字 663×53 居中于 **876×180** 的框（左右各 106 / 107，上下 62 / 66）。
        // 90JL7 追加：框从「满宽 2921」收窄成 0.30 —— 满宽的框在编辑器里 x 被钳成 0，
        // 日期根本不能左右拖动（使用者实测反馈）。收窄后文字落点一像素不差，
        // 但框有了宽度，可以左右移动。
        ClockModuleKind.DATE -> ContentInsets(left = 0.1217f, top = 0.3444f, right = 0.1217f, bottom = 0.3667f)
        // C2：圆点 + 文字靠框左边排（框本身已经收窄到 0.196），上下留白 13 / 24
        ClockModuleKind.STATUS -> ContentInsets(left = 0f, top = 0.1444f, right = 0.0290f, bottom = 0.2667f)
        // P1：占位符「—」靠框左上角，右 / 下留白几乎整框（90JM 接真数据后要重标）
        ClockModuleKind.PERF -> ContentInsets(left = 0f, top = 0f, right = 0.9770f, bottom = 0.8264f)
        // B1：字**靠框右边**排，左边整段空白（124px），所以左内缩要给足；
        // 右边不再额外放宽 —— 字本身比可用区域宽 11px（渲染层既有行为，90JL7 未改），
        // 框贴到区域右边即可，剩下这 11px 属于渲染溢出，登记在报告 §七。
        ClockModuleKind.BRAND -> ContentInsets(left = 0.2288f, top = 0.4091f, right = 0f, bottom = 0.4192f)
    }

    /* ============================================================
     * 90JL7 追加：按**变体**标定内容矩形（使用者：「所有变体都按这个标准」）
     * ========================================================== */

    /** 内容块的横向摆放方式（尺寸固定的变体才有意义）。 */
    enum class AlignX { START, CENTER, END }

    /**
     * 内容矩形的两种标定方式。
     *
     * 为什么不能只用「四边内缩比例」：真机量下来内容有两种截然不同的性质 ——
     * 1. **随框缩放**：T6 的数字由框高算字号、T5/T2 两列填满框、D2 按框自动缩、C5 胶囊 ——
     *    这类用「四边内缩比例」正好；
     * 2. **尺寸固定**：D1 的日期是死字号、B1 的版本号、C1 的圆点、P1/P4 的占位符 ——
     *    字有多大由字体和字符串决定，跟框无关。同一个 D1 在「默认定稿」里框是 876×180、
     *    在「仪表读数」里框是 2921×86，用一套比例去收必然有一边对不上。
     *    这类改成「内容尺寸 = 可用区域的比例 + 对齐方式」，框多大都能摆对。
     */
    sealed interface ContentSpec {
        /** 四边内缩比例（随框缩放的变体）。 */
        data class ByInsets(val insets: ContentInsets) : ContentSpec

        /**
         * 尺寸固定的内容块：宽高按**可用区域**的比例给（换密度 / 分辨率不失真），
         * 在框内按 [alignX] 摆放、垂直居中。
         */
        data class ByAreaSize(
            val w: Float,
            val h: Float,
            val alignX: AlignX
        ) : ContentSpec
    }

    /**
     * 按 **(类型, 变体短码)** 给内容标定。空串 / 未知短码走该类型的默认口径。
     *
     * 数值来源：2026-11-29 真机（3200×1440、560dpi）分别套用当时那三套预设后逐模块量的
     * 「内容墨迹外接矩形 ÷ 模块框」，原始数据见报告 §五.6。
     */
    fun contentSpecOf(kind: ClockModuleKind, style: String): ContentSpec {
        val s = style.trim().uppercase()
        return when (kind) {
            ClockModuleKind.TIME -> when (s) {
                // T2 读数板：大数字居中 + 右下角秒数 → 墨迹偏左（左 0.257 / 右 0.014）
                "T2" -> ContentSpec.ByInsets(ContentInsets(left = 0.2573f, top = 0.2958f, right = 0.0144f, bottom = 0f))
                // T5 竖排两列：两列几乎填满框
                "T5" -> ContentSpec.ByInsets(ContentInsets(left = 0.0649f, top = 0.2056f, right = 0.0559f, bottom = 0.1996f))
                // T6 日刻度（默认）：数字按「框高 ÷ 1.31」居中
                else -> ContentSpec.ByInsets(ContentInsets(left = 0.0465f, top = 0.2017f, right = 0.0465f, bottom = 0.1933f))
            }
            // 刻度尺 / 秒线：内容就是框本身
            ClockModuleKind.RAIL, ClockModuleKind.SECONDS -> ContentSpec.ByInsets(ContentInsets(0f, 0f, 0f, 0f))
            ClockModuleKind.DATE -> when (s) {
                // D2 竖排四行：按框自动缩，填满框
                "D2" -> ContentSpec.ByInsets(ContentInsets(left = 0.0439f, top = 0.0584f, right = 0.0774f, bottom = 0.1314f))
                // D1 单行：死字号，墨迹 663×53（占可用区 0.2270 × 0.0368），居中
                else -> ContentSpec.ByAreaSize(w = 0.2270f, h = 0.0368f, alignX = AlignX.CENTER)
            }
            ClockModuleKind.STATUS -> when (s) {
                // C1 圆点：直径固定（占可用区 0.0096 × 0.0194），居中
                "C1" -> ContentSpec.ByAreaSize(w = 0.0096f, h = 0.0194f, alignX = AlignX.CENTER)
                // C5 胶囊徽标：随框，左右各收一点点
                "C5" -> ContentSpec.ByInsets(ContentInsets(left = 0.0946f, top = 0f, right = 0.0772f, bottom = 0.0194f))
                // C2 文字行（默认）：圆点 + 电脑名靠左排，宽度随电脑名变 → 仍按比例
                else -> ContentSpec.ByInsets(ContentInsets(left = 0f, top = 0.1444f, right = 0.0290f, bottom = 0.2667f))
            }
            ClockModuleKind.PERF -> when (s) {
                "P4" -> ContentSpec.ByAreaSize(w = 0.0178f, h = 0.0500f, alignX = AlignX.START)
                "P3", "P5" -> ContentSpec.ByInsets(ContentInsets(0f, 0f, 0f, 0f))
                else -> ContentSpec.ByAreaSize(w = 0.0103f, h = 0.0583f, alignX = AlignX.START)
            }
            ClockModuleKind.BRAND -> when (s) {
                // B3 竖排侧标：逐字排、按框自动缩
                "B3" -> ContentSpec.ByInsets(ContentInsets(left = 0.4331f, top = 0.0399f, right = 0.2382f, bottom = 0.0269f))
                // B1 版本号：死字号、靠框右边排；墨迹 402×33（占可用区 0.1376 × 0.0229）
                else -> ContentSpec.ByAreaSize(w = 0.1376f, h = 0.0229f, alignX = AlignX.END)
            }
        }
    }

    /**
     * 某个模块的内容外接矩形（以「框四边内缩比例」表达，供吸附 / 热区 / 把手共用）。
     *
     * [ContentSpec.ByAreaSize] 在这里换算成比例：内容宽高按可用区的比例给出，
     * 在框内居中 / 左对齐 / 右对齐，除出来的留白就是内缩比例。
     * 于是同一个变体在**不同大小的框**里都能摆对（D1 在 876×180 与 2921×86 两个预设里都成立）。
     */
    fun contentInsetsOf(module: ClockModule): ContentInsets {
        val w = module.w.coerceAtLeast(ClockModule.MIN_SIZE)
        val h = module.h.coerceAtLeast(ClockModule.MIN_SIZE)
        return when (val spec = contentSpecOf(module.kind, module.style)) {
            is ContentSpec.ByInsets -> spec.insets
            is ContentSpec.ByAreaSize -> {
                // 这类内容的字号会乘 module.scale（双指捏合），所以内容尺寸也要跟着乘 ——
                // 否则捏合放大日期之后框不会变大（字从框里跑出去）。
                val sc = module.scale.coerceAtLeast(0.1f)
                val cw = (spec.w * sc).coerceAtMost(w)
                val ch = (spec.h * sc).coerceAtMost(h)
                val lx = when (spec.alignX) {
                    AlignX.START -> 0f
                    AlignX.CENTER -> (w - cw) / 2f
                    AlignX.END -> w - cw
                }
                val ty = (h - ch) / 2f
                ContentInsets(
                    left = lx / w,
                    top = ty / h,
                    right = (w - cw - lx) / w,
                    bottom = (h - ch - ty) / h
                )
            }
        }
    }

    /**
     * 内容外接矩形：布局框按 [contentInsetsOf] 四边内缩。
     *
     * 视觉边界与吸附基准都用它，于是「框边落在格线上」与「框贴着内容」同时成立。
     */
    fun contentRectOf(
        module: ClockModule,
        areaWidth: Float,
        areaHeight: Float
    ): Rect {
        val box = pixelRectOf(module, areaWidth, areaHeight)
        val insets = contentInsetsOf(module)

        val left = box.left + box.width * insets.left
        val top = box.top + box.height * insets.top
        // 至少留 1px，避免某个模块比例填错时算出零面积矩形（把手 / 热区都要求正尺寸）
        val right = (box.right - box.width * insets.right).coerceAtLeast(left + 1f)
        val bottom = (box.bottom - box.height * insets.bottom).coerceAtLeast(top + 1f)

        return Rect(left, top, right, bottom)
    }
    /**
     * 以**内容矩形**为准的触摸热区：边长不小于 [minTouchPx]，超出时以内容为中心扩展。
     *
     * 与 [touchRect] 的区别只有一处：基准从「布局框」换成「内容矩形」。
     * 为什么必须换：布局框比内容高得多时（brand 198px 框 vs 42px 字），
     * 以布局框为中心会让热区整体偏移到内容之外 —— 手指按在字上却抓不住、
     * 按在空白处反而能拖，正是使用者反馈的「位置与实际不符」。
     */
    fun contentTouchRect(
        module: ClockModule,
        areaWidth: Float,
        areaHeight: Float,
        minTouchPx: Float
    ): Rect {
        val box = contentRectOf(module, areaWidth, areaHeight)
        val touchW = box.width.coerceAtLeast(minTouchPx)
        val touchH = box.height.coerceAtLeast(minTouchPx)
        val left = box.left + (box.width - touchW) / 2f
        val top = box.top + (box.height - touchH) / 2f
        // 贴边模块：热区放大后可能跑出可用区域，把左上角往回推，保证整个热区都在屏内
        val safeLeft = left.coerceIn(0f, (areaWidth - touchW).coerceAtLeast(0f))
        val safeTop = top.coerceIn(0f, (areaHeight - touchH).coerceAtLeast(0f))
        return Rect(safeLeft, safeTop, safeLeft + touchW, safeTop + touchH)
    }

    /** 吸附网格的竖线位置（归一化 x，**不含 0 和 1 两条边**）。
     *
     * 为什么要把它做成纯函数：网格是"用户能不能微调"的唯一视觉依据 ——
     * 吸附格子从 1/8 改成 1/32 之后，肉眼根本数不清，必须画出来才算数。
     * 位置全从 [GRID_STEPS] 派生，改格数时绘制与吸附自动同步，不会出现
     * "画的是 1/8、吸的是 1/32"这种对不上的情况。
     */
    fun gridColumns(): List<Float> = (1 until GRID_STEPS).map { it * GRID }

    /**
     * 吸附网格的横线位置（归一化 y，**不含 0 和 1 两条边**）。
     *
     * 单独的横线列表（而不是复用竖线）：以后若要改成"横竖不同密度"只改这里一处；
     * 现在两者同一个 [GRID_STEPS]，语义上仍然是独立的两个轴。
     */
    fun gridRows(): List<Float> = (1 until GRID_STEPS).map { it * GRID }

    /**
     * 离某个归一化坐标**最近的那条格线**（0 与 1 也算格线，是边界）。
     *
     * 用途：拖动时画一条贯穿的虚线，告诉用户「现在对齐到哪一格」。
     * 它和 [snapToGrid] 必须给同一个答案 —— 否则画出来的线和实际吸附位置会差一格，
     * 那比不画更糟。单测 `nearestGridLineMatchesSnap` 守这条。
     */
    fun nearestGridLine(value: Float): Float = snapToGrid(value.coerceIn(0f, 1f))

    /**
     * 算出一个模块**右下角拖拽把手**的热区矩形（任务卡第 1 条要求的纯函数）。
     *
     * 四条口径：
     * 1. **只做右下角一个**：四角把手更容易误触、视觉也更乱（硬性要求 1）；
     * 2. 热区 20dp 见方，整体**缩在模块框里侧**（右下角往内让 [HANDLE_INSET_DP]），
     *    所以它天然与右上角 16dp 的显隐方块分居两个角，热区不重叠（硬性要求 4）；
     * 3. **尺寸按屏幕 dp 算、不乘 scale**：缩小字号时把手不会跟着缩没（任务卡常见问题第 3 条）；
     * 4. 贴边时往左 / 上偏移，再把结果整体推回可用区域，
     *    保证整个热区在屏内可点（任务卡第 4 条、验收目标 4）。
     *
     * 第 5 条（实测发现、必须处理）：「满宽的薄模块」上两块热区会撞车。
     * 例如默认布局的秒线是 `1.0 × 0.0403`（基准设备只有 58px 高），
     * 显隐方块 56px、把手 70px，两块都比模块本身高，贴着同一条右边时必然重叠。
     * 所以这里额外接受自己的显隐方块矩形：**一旦重叠，就把把手整体往左挪到方块左侧**。
     * 挪的位置是确定的（方块左边再留 [HANDLE_GAP_DP]），不是"大概错开"。
     *
     * @param target 编辑目标（用它的模块坐标）
     * @param areaWidth 可用区域宽（px）
     * @param areaHeight 可用区域高（px）
     * @param density 当前屏幕密度（dp 与 px 的换算）
     * @param toggleRect 同一模块右上角显隐方块的热区；null = 不避让（只用在一明确没有方块的场合）
     */
    fun resizeHandleRect(
        target: ClockEditTarget,
        areaWidth: Float,
        areaHeight: Float,
        density: Density,
        toggleRect: Rect? = null
    ): Rect {
        val module = target.module
        // 热区边长与向内让位：都按屏幕 dp 算，与模块的 scale 无关
        val size = with(density) { HANDLE_TOUCH_DP.dp.toPx() }
        val inset = with(density) { HANDLE_INSET_DP.dp.toPx() }

        // 2026-11-29：把手贴的是**内容矩形**而不是整个框 —— 框与内容不符时（见
        // [contentHeightRatio] 的说明），把手必须出现在用户看到的那个角的角上，
        // 否则又是「手柄离内容很远」的老问题。
        val box = contentRectOf(module, areaWidth, areaHeight)

        // 贴边判断用的是归一化边界（任务卡原话「x + w 或 y + h 接近 1 时向左 / 上偏移」）。
        // 推回屏内那一步是硬保险：无论模块在哪，出来的热区一定完整落在可用区域内。
        val huggingRight = module.x + module.w >= 1f - EDGE_EPSILON
        val huggingBottom = module.y + module.h >= 1f - EDGE_EPSILON

        // 默认贴模块框右下角（向内让 inset）；贴边时改用「右下角 - 热区边长」，
        // 也就是往左 / 上偏移，让整个热区都还在屏幕里。
        val left = if (huggingRight) box.right - size else box.right - inset - size
        val top = if (huggingBottom) box.bottom - size else box.bottom - inset - size

        // 硬保险之一：整体推回可用区域（贴边、或模块框比热区还小时都会走到这一步）
        val safeTop = top.coerceIn(0f, (areaHeight - size).coerceAtLeast(0f))
        var safeLeft = left.coerceIn(0f, (areaWidth - size).coerceAtLeast(0f))
        var rect = Rect(safeLeft, safeTop, safeLeft + size, safeTop + size)

        // 硬性要求 4 的落地：与自己的显隐方块**不许重叠**。
        // 满宽的薄模块（秒线 58px 高）上两块热区都比模块本身高，贴同一条右边必然撞，
        // 所以一旦撞上就把把手整个挪到方块左侧，中间再留 4dp。
        if (toggleRect != null && rect.overlaps(toggleRect)) {
            val gap = with(density) { HANDLE_GAP_DP.dp.toPx() }
            val shiftedRight = toggleRect.left - gap
            val shiftedLeft = (shiftedRight - size).coerceAtLeast(0f)
            safeLeft = shiftedLeft
            rect = Rect(safeLeft, safeTop, safeLeft + size, safeTop + size)
        }
        return rect
    }

    /** 把手与显隐方块之间的最小间隙：4dp（撞车时用来错开，不参与别的计算）。 */
    const val HANDLE_GAP_DP: Int = 4

    /**
     * 拖拽把手时的**新 scale**（钳制在 0.5-3.0）—— 90JL5 原始换算口径，保留给纯逻辑单测与对外口径。
     *
     * 换算规则（[SCALE_PER_SCREEN_HEIGHT]）：**往上拖 = 放大**，
     * 纵向拖满一个可用区高 = 系数变化 1.0。
     * 每帧都从 startScale 重新算（不是逐帧累加），手抖也不会把误差滚成雪球。
     *
     * @param startScale 按下把手那一刻的 scale
     * @param deltaPx **累计纵向位移**（px；屏幕坐标 y 向下为正，所以往上拖是负数）
     * @param density 当前屏幕密度（dp 与 px 的换算，同时兜底"坏参数不崩"）
     * @param areaHeight 可用区域高（px），换算基准
     */
    fun scaledByDrag(
        startScale: Float,
        deltaPx: Float,
        density: Density,
        areaHeight: Float
    ): Float {
        // 换算基准不合法（负数 / 0 / 非数）就直接原样返回，不抛异常
        if (!areaHeight.isFinite() || areaHeight <= 0f) return startScale
        if (!deltaPx.isFinite()) return startScale
        if (!density.density.isFinite() || density.density <= 0f) return startScale
        val deltaDp = deltaPx / density.density
        val areaHeightDp = areaHeight / density.density
        // 往上拖时 deltaDp 是负数，而往上拖应该放大，所以这里取负号
        val delta = -deltaDp / areaHeightDp * SCALE_PER_SCREEN_HEIGHT
        return (startScale + delta).coerceIn(ClockModule.SCALE_MIN, ClockModule.SCALE_MAX)
    }

    /* ---------- 90JL5 修订（2026-11-29 使用者反馈）：把手改为「缩框 + 缩字」 ---------- */

    /**
     * 拖把手时**框的新尺寸**（归一化 w / h），以及随之得到的 scale。
     *
     * 为什么改成这个口径（使用者 2026-11-29 反馈「缩放应该随框拖动」）：
     * 上一版只改字号、框一动不动，看起来像"字在框里乱涨"，与"拖角缩放"的直觉不符。
     * 现在按住右下角把手拖动 = **从右下角把框拉大 / 缩小**，字号按框高同比跟着变。
     *
     * 四条硬约束（都对应任务卡的不可退让项）：
     * 1. **右下角固定、只动右上角那条对角**：x / y 不变，只有 w / h 变（拖角缩放的标准手感）；
     * 2. **等比**：宽高按同一个系数缩放，模块不会变形（字形因此也不会被横向拉扁）；
     * 3. **scale 与框同比例**：`scale = startScale × k`，框大一分字大一分，视觉上"整块变大了"；
     * 4. **双向钳制**：框不许小于 [ClockModule.MIN_SIZE]，scale 钳在 0.5–3.0；
     *    缩放系数取两者允许范围的**交集**，所以无论从哪一头先顶住，结果都合法且不变形。
     *
     * @param module 按下那一刻的模块（**必须是原始模块**，不是每帧的最新值 —— 否则会滚雪球）
     * @param dx 从按下到现在的累计横向位移（px，向右为正）
     * @param dy 从按下到现在的累计纵向位移（px，向下为正）
     * @param areaWidth 可用区域宽（px）
     * @param areaHeight 可用区域高（px）
     * @return 新模块；参数非法时原样返回（不抛异常）
     */
    fun resizedByHandle(
        module: ClockModule,
        dx: Float,
        dy: Float,
        areaWidth: Float,
        areaHeight: Float
    ): ClockModule {
        if (!dx.isFinite() || !dy.isFinite()) return module
        if (!areaWidth.isFinite() || areaWidth <= 0f) return module
        if (!areaHeight.isFinite() || areaHeight <= 0f) return module
        // 零位移直接返回：吸附会把边拉到格线，若按下不动也吸附，手指一碰框就会跳一下
        if (dx == 0f && dy == 0f) return module

        // ① 屏幕位移 → 归一化位移（框的宽高都是归一化量，所以必须除以可用区域）
        val dw = dx / areaWidth
        val dh = dy / areaHeight

        // ② 目标尺寸 = 按下时的尺寸 + 位移，**两个方向各自先算出来**
        val wantW = module.w + dw
        val wantH = module.h + dh

        // ③ 等比系数：横向与纵向各算一个，取**较小**的那个。
        //    （取大的那个，另一边就会超出我们想要的尺寸）。w0 / h0 为 0 时该方向不参与，避免除零。
        val kx = if (module.w > 0f) wantW / module.w else Float.POSITIVE_INFINITY
        val ky = if (module.h > 0f) wantH / module.h else Float.POSITIVE_INFINITY
        var k = minOf(kx, ky)
        if (!k.isFinite() || k <= 0f) k = 1f

        // ④ 上限一：框的右边 / 下边不许越出可用区域。
        //    x / y 不动、只长 w / h，所以最大可用尺寸就是 (1 - x) / (1 - y)。
        //
        //    **2026-11-29 修的一个变形 bug**：上一版是先算出 k、再分别对 w 和 h 做 coerceIn，
        //    于是当只有一边顶到屏幕（例如模块离右边近、离下边远）时，
        //    宽被截住、高继续长 —— 宽高比例不一致，模块被拉变形。
        //    现在把"能用多大"也算进系数上限里，保证 w / h 永远同一个比例。
        // 90JL7：上限也按**内容矩形**算（内容右边 / 下边贴到可用区边即可，布局框可以探出去）。
        // 与 settle 同一口径，否则会出现「拖能动到边、缩却缩不出去」的不一致。
        val resizeInsets = contentInsetsOf(module)
        val rightFactor = (1f - resizeInsets.right).coerceAtLeast(0.05f)
        val bottomFactor = (1f - resizeInsets.bottom).coerceAtLeast(0.05f)
        val maxW = ((1f - module.x) / rightFactor).coerceIn(ClockModule.MIN_SIZE, 1f)
        val maxH = ((1f - module.y) / bottomFactor).coerceIn(ClockModule.MIN_SIZE, 1f)
        val kMaxByScreen = minOf(
            if (module.w > 0f) maxW / module.w else Float.POSITIVE_INFINITY,
            if (module.h > 0f) maxH / module.h else Float.POSITIVE_INFINITY
        )

        // ⑤ 下限一：框不许小于协议下限（按当前框能被缩到多小换算成系数）
        val minKByBox = maxOf(
            if (module.w > 0f) ClockModule.MIN_SIZE / module.w else 0f,
            if (module.h > 0f) ClockModule.MIN_SIZE / module.h else 0f
        )

        // ⑥ 系数只受**框**的两条约束：不许小于 MIN_SIZE、不许越出屏幕。
        //
        //    **scale 的 0.5–3.0 不再参与**（2026-11-29 第三次改口径）：
        //    拖把手只改框，字号由框驱动。若还把 scale 的范围折算进来，
        //    会出现「scale 已经 3.0，所以框不许再变大」这种反直觉的限制 ——
        //    而那种情况下用户明明只是想把这个模块的视觉尺寸拉大。
        val lower = minKByBox
        val upper = maxOf(kMaxByScreen, lower)
        k = k.coerceIn(lower, upper)

        // ⑧ 一个 k 同时乘宽高 —— **这就是"等比"的保证**：
        //    两个值用同一个系数，比例天然一致，不需要事后各自再钳一次。
        //
        //    **缩放到底该改什么（2026-11-29 第三次反馈后的定论）**：
        //    拖把手**只改框（w / h）**，**不再改 scale**。
        //
        //    为什么：T6（日刻度）、T5、T2、D2 这些变体的字号是由**框尺寸**算出来的
        //    （TimeModule 的 rememberFitFontPx 吃的是 slot.width / slot.height，
        //    压根不读 scale）。上一版同时改框和 scale，等于让「框驱动」和「系数驱动」
        //    两套机制同时生效 —— 拖一次框，字号被算两遍，表现就是使用者看到的「缩放不正常」。
        //
        //    现在职责很清楚：
        //    · 拖把手 = 改框，字号由各模块按框自动算（这正是「缩放随框拖动」的本意）；
        //    · 双指捏合 = 改 scale，给那些**读 scale** 的变体做微调（S1 / C1 / C2 / B1 / P1 等）；
        //    两条通道各管一个字段，不再互相打架。
        val newW = (module.w * k).coerceIn(ClockModule.MIN_SIZE, maxW)
        val newH = (module.h * k).coerceIn(ClockModule.MIN_SIZE, maxH)

        // ⑨ 缩放也跟随格子（使用者 2026-11-29 的要求）。
        //
        //    做法：把「右边」和「下边」吸附到网格线上，再倒算 w / h。
        //    为什么吸附边而不是直接吸附 w / h：用户看到的是框的四条边，
        //    只有让边落在格线上，缩放才和拖动一样「对得上格子」。
        //
        //    吸附只改整体大小、不改宽高比：两个轴各自贴到最近格线，
        //    误差都在半个格以内，肉眼看不出变形。
        //    吸附基准同样是**内容矩形的右 / 下边**（与 settle 对称）：
        //    内容右边 = x + w × (1 + 宽比例) / 2，反解出 w 即可让右边落在格线上。
        // 90JL7：内容右边 = x + w ×（1 − 右内缩），四条内缩各自独立。
        val contentRight = snapToGrid(module.x + newW * rightFactor)
        val contentBottom = snapToGrid(module.y + newH * bottomFactor)
        val snappedW = ((contentRight - module.x) / rightFactor)
            .coerceIn(ClockModule.MIN_SIZE, maxW)
        val snappedH = ((contentBottom - module.y) / bottomFactor)
            .coerceIn(ClockModule.MIN_SIZE, maxH)

        return module.copy(w = snappedW, h = snappedH)
    }

    /**
     * 点是否落在把手上（命中分流的第一道判断）。
     *
     * 为什么单独一个函数：「**先判把手、再判模块体**，两者不许同时触发」是本卡的核心约束，
     * 写成纯函数后单测能直接断言「同一坐标只会命中一边」，不必去真机上试手感。
     */
    fun handleAt(target: ClockEditTarget, position: Offset): Boolean =
        target.handleRect?.contains(position) == true

    /* ============================================================
     * 90JL9A 新增：变体切换（点模块 → 开面板 → 只改 style）
     * ========================================================== */

    /**
     * 「样式」小按钮的**宽**：56dp。
     *
     * 为什么不是正方形：按钮上要写「样式」两个字。16dp 的显隐方块那样的正方形
     * 在 12sp 字号下只能塞下一个字，写「样」会让人猜不出是什么。56 × 20dp 刚好容纳
     * 两个字 + 左右各 8dp 内边距，与显隐方块（16dp）在视觉上也是同一档大小。
     */
    const val STYLE_BUTTON_W_DP: Int = 56

    /** 「样式」小按钮的**高**：20dp（与右下角把手的 20dp 热区同高，视觉上成一套）。 */
    const val STYLE_BUTTON_H_DP: Int = 20

    /** 「样式」按钮与模块外框 / 其它小控件之间的间隙：4dp（与显隐方块、把手的让位一致）。 */
    const val STYLE_BUTTON_GAP_DP: Int = 4

    /**
     * 「样式」按钮判定为「点击」的最大累计位移：12dp。
     *
     * 为什么不用系统的 touchSlop：按钮只有 56×20dp，系统 slop 在 560dpi 上约 8dp（28px），
     * 手指稍抖一下就会被判成拖动、面板点不开。12dp 是「自然抖动」与「明显在移动」的分界，
     * 而且这个按钮没有拖动语义 —— 拖出去本来就该什么都不发生。
     * 写成 dp 常量，由界面层按当前密度换算成 px（不许在界面里写死像素）。
     */
    const val STYLE_BUTTON_TAP_SLOP_DP: Int = 12

    /**
     * 某个类型**已登记的全部变体**（= 样式面板要列出的行）。
     *
     * 为什么直接转调 [ClockVariants.of] 而不是在这里另写一份选项数组：
     * 注册表是「有哪些变体」的唯一真相，面板多写一份就会脱节
     * （加了变体忘了加到选项里 = 永远选不到）。单测 `panelListsExactlyTheRegisteredVariants`
     * 逐类型比对「面板列出的集合」与「注册表的集合」，多一个少一个都会红。
     *
     * 返回值顺序与注册表一致，**第一个是该类型的默认变体**。
     */
    fun variantOptions(kind: ClockModuleKind): List<ClockVariant> = ClockVariants.of(kind)

    /**
     * 样式面板的**行模型**（纯数据，界面只负责画）。
     *
     * @param kind 当前选中模块的类型
     * @param currentStyle 该模块存着的原始 style（可能是空串 / `time:T2` / 拼错的字）
     *
     * 三条口径：
     * 1. **高亮哪个**由 [ClockVariants.resolve] 决定 —— 空串、拼错、这版没有的
     *    一律归一成该类型的默认变体，所以「未知 style」时面板照样正常显示、
     *    高亮落在默认变体上（验收目标 ③ 的那条单测正是测这个）；
     * 2. 显示名走 [ClockVariantNames.displayName]，查不到时回退短码；
     * 3. 默认变体打一个 `default` 标记（面板上给个小字），让用户知道「不选也是它」。
     */
    fun variantRows(kind: ClockModuleKind, currentStyle: String): List<ClockVariantOption> {
        // 先归一：空串 / 拼错 → 默认变体的短码。所以下面比字符串不会因为写法不同漏高亮。
        val current = ClockVariants.resolve(kind, currentStyle)
        val defaultStyle = ClockVariants.defaultOf(kind).style
        return variantOptions(kind).map { variant ->
            ClockVariantOption(
                style = variant.style,
                name = ClockVariantNames.displayName(kind, variant.style),
                selected = variant.style == current.style,
                isDefault = variant.style == defaultStyle
            )
        }
    }

    /**
     * 模块**当前生效**的变体短码（空串 / 拼错时给的是默认变体的短码，不是原样的脏字）。
     *
     * 面板标题、Toast 文案都用它；不要直接读 `module.style` —— 那可能是空串，
     * 显示出来就是一句「已换成「」」。
     */
    fun styleCodeOf(module: ClockModule): String = module.variant().style

    /**
     * 换样式：**只改 [ClockModule.style]**，其余字段一个字节都不动（本卡第 1 条硬性要求）。
     *
     * 两道保险：
     * 1. 传入的短码先经 [ClockVariants.find] 归一（`time:T2` / `t2` 都认），
     *    查不到（拼错 / 不属于这个 kind）→ **原样返回模块**，不把脏字写进草稿；
     * 2. 归一后写进 `style` 的是**短码**而不是原样字符串 —— 面板给的本来就是短码，
     *    这一步只是让「别的调用方」也不会写进 `time:T2` 这种带前缀的写法。
     *
     * 单测 `switchingStyleTouchesNothingButStyle` 逐字段断言 x / y / w / h / scale / z / visible 不变。
     */
    fun styled(module: ClockModule, rawStyle: String): ClockModule {
        val variant = ClockVariants.find(module.kind, rawStyle) ?: return module
        return module.copy(style = variant.style)
    }

    /**
     * 「样式」小按钮的位置（纯函数，单测覆盖）。
     *
     * 三条约束（都来自真机上已经踩过的坑）：
     * 1. **不许压住显隐方块与右下角把手** —— 那两个是 90JL4A / 90JL5 已验收的命中通道，
     *    被盖住就等于「点不到显隐」「拖不到把手」；
     * 2. **必须整个落在可用区域内**（贴边的模块上按钮会被推回屏内，否则点不中）；
     * 3. 找不到完全空闲的位置时**仍然要画出来**（宁可轻微重叠，也不能出现「这个模块没有入口」）。
     *
     * 做法不是「试一个位置、撞了就放弃」，而是按优先级试**八个候选位**：
     * 模块右侧 / 上方 / 下方 / 左侧，以及它们的靠右对齐版本。
     * 逐个小模块（例如 C1 圆点只有 28×28px）上，八个候选总有一个是空的。
     *
     * @param module 目标模块（用它的内容矩形定位，与编辑框同一套坐标）
     * @param toggleRect 同一模块的显隐方块（16dp）；null = 不避让
     * @param handleRect 同一模块的右下角把手（20dp）；null = 不避让
     */
    fun styleButtonRect(
        module: ClockModule,
        areaWidth: Float,
        areaHeight: Float,
        widthPx: Float,
        heightPx: Float,
        gapPx: Float,
        toggleRect: Rect? = null,
        handleRect: Rect? = null
    ): Rect {
        val box = contentRectOf(module, areaWidth, areaHeight)
        // 八个候选位：右 / 上 / 下 / 左，以及「贴着右边对齐」的版本。
        // 顺序 = 优先级：右侧最不容易压到内容，其次上方、下方，最后才是左侧。
        val candidates = listOf(
            Rect(box.right + gapPx, box.top, box.right + gapPx + widthPx, box.top + heightPx),
            Rect(box.right - widthPx, box.top - gapPx - heightPx, box.right, box.top - gapPx),
            Rect(box.left, box.bottom + gapPx, box.left + widthPx, box.bottom + gapPx + heightPx),
            Rect(box.right - widthPx, box.bottom + gapPx, box.right, box.bottom + gapPx + heightPx),
            Rect(box.left - gapPx - widthPx, box.top, box.left - gapPx, box.top + heightPx),
            Rect(box.right + gapPx, box.bottom - heightPx, box.right + gapPx + widthPx, box.bottom),
            Rect(box.left - gapPx - widthPx, box.bottom - heightPx, box.left - gapPx, box.bottom),
            Rect(box.left, box.top, box.left + widthPx, box.top + heightPx)
        )
        // 钳进可用区域：贴边的模块会把按钮推出屏幕，这一步保证它一定点得中。
        val clamped = candidates.map { pushInside(it, areaWidth, areaHeight) }
        // 先找「既不压显隐方块、也不压把手」的；找不到就退而求其次，只避让显隐方块。
        clamped.firstOrNull { !it.overlapsAny(toggleRect, handleRect) }?.let { return it }
        clamped.firstOrNull { !it.overlapsAny(toggleRect, null) }?.let { return it }
        // 全撞：仍返回第一个（「有入口」比「绝不重叠」更重要），报告里已登记这条边界。
        return clamped.first()
    }

    /** 把一个矩形整体推回可用区域内（宽高已经合法时一定推得回去）。 */
    private fun pushInside(rect: Rect, areaWidth: Float, areaHeight: Float): Rect {
        val left = rect.left.coerceIn(0f, (areaWidth - rect.width).coerceAtLeast(0f))
        val top = rect.top.coerceIn(0f, (areaHeight - rect.height).coerceAtLeast(0f))
        return Rect(left, top, left + rect.width, top + rect.height)
    }

    /** 矩形是否与给定的任意一个矩形相交（null 视为「不存在」，直接跳过）。 */
    private fun Rect.overlapsAny(a: Rect?, b: Rect?): Boolean =
        (a != null && overlaps(a)) || (b != null && overlaps(b))

    /* ============================================================
     * 90JL4A 新增：预设套用（只改草稿，不动快照）
     * ============================================================ */

    /**
     * 套用一套预设：把 [ClockPreset.applied] 的结果写进**草稿**。
     *
     * 三条语义（对应任务卡「可继续手动调整」）：
     * 1. 快照**一个字都不改** —— 套错了点「取消」仍然回到进入编辑那一刻；
     * 2. 方向沿用当前草稿的 orientation（[ClockPreset.applied] 内部已处理）；
     * 3. 套用后就是一份普通布局，拖动 / 缩放 / 显隐照常，不被预设锁定。
     */
    fun applyPreset(session: ClockEditSession, preset: ClockPreset): ClockEditSession =
        session.copy(draft = preset.applied(session.draft))

    /**
     * 拖动热区：以模块框**中心**对齐，边长不小于 [minTouchPx]。
     *
     * 为什么需要单独一个函数、而不是直接用框：
     * 1. 秒线模块在基准设备上只有 58px 高，手指按不准；协议 §2.3 第 5 条要求
     *    命中区换算成当前屏幕下的 48dp（**不能把 0.05 当固定触摸下限**）；
     * 2. 放宽的只是"按得住"，**视觉框仍然严格等于布局矩形**；
     * 3. 中心对齐而不是左上角对齐：这样模块不会因为热区变大而在视觉上"跳一下"。
     *
     * 纯函数，单测覆盖（含"热区不越出可用区域"这条：贴边的模块会把热区推回屏内）。
     */
    fun touchRect(
        module: ClockModule,
        areaWidth: Float,
        areaHeight: Float,
        minTouchPx: Float
    ): Rect {
        val box = pixelRectOf(module, areaWidth, areaHeight)
        val touchW = box.width.coerceAtLeast(minTouchPx)
        val touchH = box.height.coerceAtLeast(minTouchPx)
        val left = box.left + (box.width - touchW) / 2f
        val top = box.top + (box.height - touchH) / 2f
        // 贴边模块：热区放大后可能跑出可用区域，把左上角往回推，
        // 保证整个热区都在屏内（否则边上那一条永远按不到）。
        val safeLeft = left.coerceIn(0f, (areaWidth - touchW).coerceAtLeast(0f))
        val safeTop = top.coerceIn(0f, (areaHeight - touchH).coerceAtLeast(0f))
        return Rect(
            left = safeLeft,
            top = safeTop,
            right = safeLeft + touchW,
            bottom = safeTop + touchH
        )
    }

    /**
     * 归一化模块 → 像素矩形（与 [com.mmmikuuu.desklink.ui.clock.modules.ClockLayoutMath.pixelRect]
     * **同一套公式**）。
     *
     * 为什么不直接调 ClockLayoutMath：那个函数是 90JL3 的渲染成果，本卡不许动它；
     * 这里复制一份公式有重复之嫌，但换来的是"编辑层与渲染端可以分别演进"——
     * 一旦哪天渲染端改了参照系（例如加系统栏内缝），单测会通过"同一模块两份矩形相等"
     * 这条断言立刻发现不一致。`touchRectKeepsSameFrameAsRenderMath` 守着这条。
     */
    fun pixelRectOf(module: ClockModule, areaWidth: Float, areaHeight: Float): Rect {
        val left = module.x * areaWidth
        val top = module.y * areaHeight
        val right = (module.x + module.w) * areaWidth
        val bottom = (module.y + module.h) * areaHeight
        return Rect(
            left = left,
            top = top,
            right = right.coerceAtLeast(left),
            bottom = bottom.coerceAtLeast(top)
        )
    }

    /**
     * 这一帧该画几个编辑框 / 该给几个模块挂手势。
     *
     * **这是「查看态零干扰」的唯一开关**：[editing] 为 false 时返回空列表，
     * 调用方（[com.mmmikuuu.desklink.ui.clock.edit.ClockEditOverlay]）拿空列表就什么都不画、
     * 也一个 pointerInput 都不会创建。界面代码里不写 if，条件只在这里判断一次，
     * 单测可以直接断言"查看态不产生编辑层"。
     *
     * 只收 visible = true 的模块：隐藏的模块在查看态看不见，编辑态也不该冒出来。
     *
     * **90JL4A 的显隐开关改变了这件事的一个边角**：隐藏的模块必须**还能点回来**，
     * 否则关掉一个模块之后它就没有框、也没有按钮，等于永久消失。
     * 所以：
     * - 默认（`showHidden = false`）仍然是「只收可见模块」—— 90JL4 的拖动 / 热区行为一字未变；
     * - 编辑态调用方传 `showHidden = true`，额外把隐藏模块**也收进来**，但只用来画
     *   那个 16dp 的显隐小方块（[toggleButtons]），**不画框、不挂拖动热区**——
     *   这一条由 [ClockEditTarget.hidden] 表达，界面层据此跳过拖动层。
     *
     * 查看态（editing = false）永远返回空列表，这一条没有变。
     *
     * **90JL5**：每个目标多带一个 [ClockEditTarget.handleRect]（右下角 20dp 拖拽把手的热区）。
     * 只在编辑态、且模块可见、且调用方给了尺寸与密度时才有值，其余一律 null ——
     * 这样「查看态没有把手」不靠界面层的 if，而是纯数据上就没有。
     *
     * @param layout 当前布局（编辑态的草稿）
     * @param editing 是否编辑态；false 一律返回空列表
     * @param showHidden 是否把隐藏模块也收进来（只用来画显隐方块）
     * @param areaWidth 可用区域宽（px）；与 [areaHeight]、[density] 一起决定把手位置
     * @param areaHeight 可用区域高（px）
     * @param density 屏幕密度；为 null 时不计算 [ClockEditTarget.handleRect]
     */
    fun editTargets(
        layout: ClockLayout,
        editing: Boolean,
        showHidden: Boolean = false,
        areaWidth: Float = 0f,
        areaHeight: Float = 0f,
        density: Density? = null
    ): List<ClockEditTarget> =
        if (!editing) {
            emptyList()
        } else {
            // 显隐方块先算一遍：把手要**避开**同一模块的方块（硬性要求 4）。
            // 两套位置都走纯函数，所以"不重叠"这条能在单测里断言，而不是靠真机看图。
            val togglePx = if (density != null) with(density) { TOGGLE_DP.dp.toPx() } else 0f
            val toggleOutPx = if (density != null) with(density) { TOGGLE_OUT_DP.dp.toPx() } else 0f
            val toggles = if (density != null && areaWidth > 0f && areaHeight > 0f) {
                toggleButtons(layout, areaWidth, areaHeight, togglePx, toggleOutPx).associateBy { it.id }
            } else {
                emptyMap()
            }

            layout.modules
                .filter { showHidden || it.visible }
                .map { module ->
                    val target = ClockEditTarget(
                        id = module.id,
                        module = module,
                        hidden = !module.visible
                    )
                    // 90JL5：**只给可见模块**算右下角把手（隐藏模块连框都不画，更不该有把手）。
                    // 尺寸或密度没给（老调用点、单测只关心 id 与 hidden）时保持 null ——
                    // 查看态也一定走不到这里（上面已经返回空列表），所以「查看态 handleRect 为空」是结构保证。
                    val handle = if (
                        target.hidden || density == null || areaWidth <= 0f || areaHeight <= 0f
                    ) {
                        null
                    } else {
                        resizeHandleRect(
                            target = target,
                            areaWidth = areaWidth,
                            areaHeight = areaHeight,
                            density = density,
                            toggleRect = toggles[module.id]?.rect
                        )
                    }
                    target.copy(handleRect = handle)
                }
        }
}

/**
 * 一个可以拖的编辑目标。
 *
 * 单独一个类型而不是裸 [ClockModule]：将来加缩放把手 / 显隐开关时，
 * 每个目标要带自己的命中区和把手位置，届时只扩这个类型，不动签名。
 */
internal data class ClockEditTarget(
    /** 模块 id（与 [ClockModule.id] 相同，用于回调里找回是哪一个）。 */
    val id: String,
    /** 这个目标当前对应的模块数据（含 x / y / w / h / scale / visible）。 */
    val module: ClockModule,
    /**
     * 这个模块当前是**隐藏**的（90JL4A）。
     *
     * 隐藏模块只会以「一个显隐小方块」的形式出现在编辑态：画框与拖动热区都必须跳过它，
     * 否则用户会拖到一块看不见的内容（那是 90JL4 明确不做的「隐藏模块不参与编辑」）。
     */
    val hidden: Boolean = !module.visible,
    /**
     * 右下角**拖拽把手**的热区（90JL5）。null = 这个目标没有把手。
     *
     * 三种情况一定是 null：① 查看态（[ClockEditLogic.editTargets] 直接返回空列表，根本走不到这里）；
     * ② 隐藏模块（连框都不画，更不该有把手）；③ 调用方没给尺寸 / 密度。
     * 有值时它的位置由 [ClockEditLogic.resizeHandleRect] 算，尺寸恒为 20dp（**不乘 scale**）。
     */
    val handleRect: Rect? = null
)

/**
 * 编辑态每个模块右上角那个 16dp 显隐小方块的**位置与状态**（90JL4A）。
 *
 * 为什么把它算成纯数据而不是直接在 Composable 里摆：
 * ① 方块要贴模块框右上角、还要被推回屏内，这套算术必须能用断言锁死
 * （真机上 16dp 只有 56px，摆偏十几像素肉眼几乎看不出来，但手指就是点不中）；
 * ② 「可见 = 实心、隐藏 = 空心」是**状态**，不该散在绘制代码里判断。
 *
 * @property id 对应模块 id
 * @property visible 该模块当前是否可见（实心 = 可见，空心 = 隐藏）
 * @property rect 方块在可用区域里的像素矩形（16dp 见方）
 */
internal data class ClockEditToggle(
    val id: String,
    val visible: Boolean,
    val rect: Rect
)
/**
 * 样式面板里的一行：一个变体 + 它的名字 + 是否当前选中（任务 90JL9A）。
 *
 * 做成纯数据而不是在 Composable 里现算，原因与 [ClockEditToggle] 一样：
 * 「面板上到底列了哪几项、哪一项是高亮的」是这张卡的核心验收点，必须能被断言。
 *
 * @property style 变体短码（T1 / D2 …），点它 = 写进草稿的 style
 * @property name 中文显示名（来自 `ClockVariantNames`，查不到时回退短码）
 * @property selected 当前选中（**归一后**比较：空串 / 拼错的 style 也会正确落到默认变体上）
 * @property isDefault 是不是该类型的默认变体（面板上标一个「默认」小字）
 */
internal data class ClockVariantOption(
    val style: String,
    val name: String,
    val selected: Boolean,
    val isDefault: Boolean
)

/**
 * 一次编辑会话：**进入时的快照** + **正在改的草稿**。
 *
 * 这就是「保存 / 取消」的语义本体，不依赖任何 Compose 状态：
 * - [begin] 时把原布局同时存成 [snapshot] 与 [draft]（两份独立副本，草稿改动碰不到快照）；
 * - 拖动只改 [draft]；
 * - [save] 把 [draft] 归一化后交出去写盘；
 * - [cancel] 原样交回 [snapshot]，**逐字段等于进入编辑那一刻**。
 *
 * 为什么快照要存"进入时"而不是"上一次保存时"：取消的语义是「当这次编辑没发生过」，
 * 与磁盘上之前存了什么无关。
 */
internal data class ClockEditSession(
    /** 进入编辑那一刻的布局（取消时原样还原）。 */
    val snapshot: ClockLayout,
    /** 正在编辑的草稿（拖动改的是它）。 */
    val draft: ClockLayout
) {

    /** 把某个模块替换成新副本（找不到 id 就原样返回，不抛异常）。 */
    fun withModule(updated: ClockModule): ClockEditSession =
        copy(draft = draft.copy(modules = draft.modules.map { if (it.id == updated.id) updated else it }))

    /** 拖动中：按归一化位移挪一个模块（不吸附、不钳制）。 */
    fun moveBy(id: String, dx: Float, dy: Float): ClockEditSession {
        val target = draft.modules.firstOrNull { it.id == id } ?: return this
        return withModule(ClockEditLogic.moved(target, dx, dy))
    }

    /** 松手：吸附 + 钳制（见 [ClockEditLogic.settle]）。 */
    fun settle(id: String): ClockEditSession {
        val target = draft.modules.firstOrNull { it.id == id } ?: return this
        return withModule(ClockEditLogic.settle(target))
    }

    /**
     * 双指缩放：**只乘字号系数**，不改 w / h、不改 x / y（90JL4A 硬性要求 2）。
     *
     * 走 [withModule] 这唯一入口，所以「保存 / 取消」的快照语义自动继承 ——
     * 缩完点「取消」仍然逐字段回到进入编辑那一刻。
     */
    fun scaleBy(id: String, factor: Float): ClockEditSession {
        val target = draft.modules.firstOrNull { it.id == id } ?: return this
        return withModule(ClockEditLogic.scaled(target, factor))
    }

    /** 双指松开：只把 scale 钳一次，不吸附坐标（见 [ClockEditLogic.settleScale]）。 */
    fun settleScale(id: String): ClockEditSession {
        val target = draft.modules.firstOrNull { it.id == id } ?: return this
        return withModule(ClockEditLogic.settleScale(target))
    }
    /**
     * 拖拽右下角把手（2026-11-29 修订版）：从**按下时的模块快照**重算框与字号。
     *
     * 与 [resizeBy] 的区别：那个是旧口径（只改 scale），这个会同时改 w / h ——
     * 因为使用者要求「缩放应该随框拖动」，只改字号会让框纹丝不动、看起来像字在框里乱涨。
     *
     * 每帧都从 [startModule] 重算（不是拿当前值累加），所以：
     * 1. 拖到 3.0 上限后往回拖，立刻开始变小（不迟滞）；
     * 2. 中途经过的任何钳制都不会把误差留在结果里。
     *
     * @param startModule 按下把手那一刻的模块
     * @param dx 累计横向位移（px，向右为正）
     * @param dy 累计纵向位移（px，向下为正）
     */
    fun resizeTo(
        id: String,
        startModule: ClockModule,
        dx: Float,
        dy: Float,
        areaWidth: Float,
        areaHeight: Float
    ): ClockEditSession {
        // 只处理"拖动中的那个模块"：id 对不上说明手势已经换了目标，直接忽略
        if (startModule.id != id) return this
        if (draft.modules.none { it.id == id }) return this
        val resized = ClockEditLogic.resizedByHandle(startModule, dx, dy, areaWidth, areaHeight)
        return withModule(resized)
    }

    /**
     * 拖拽右下角把手（旧口径，保留）：按「按下时的 scale + 累计位移」算出新 scale，**只改 scale**（90JL5）。
     *
     * 与 [scaleBy]（双指捏合）并存、互不影响：两条通道各自算各自的，
     * 谁先按下谁接管这一次手势（界面层按「先判把手、再判模块体」分流）。
     *
     * 走 [withModule] 这唯一入口，所以「保存 / 取消」的快照语义自动继承 ——
     * 拖完点「取消」仍然逐字段回到进入编辑那一刻。
     *
     * @param startScale 按下把手那一刻的 scale（每帧都从它重算，不滚雪球）
     * @param deltaPx 累计纵向位移（px）
     * @param density 当前屏幕密度
     * @param areaHeight 可用区域高（px）
     */
    fun resizeBy(
        id: String,
        startScale: Float,
        deltaPx: Float,
        density: Density,
        areaHeight: Float
    ): ClockEditSession {
        val target = draft.modules.firstOrNull { it.id == id } ?: return this
        val next = ClockEditLogic.scaledByDrag(startScale, deltaPx, density, areaHeight)
        return withModule(target.copy(scale = next))
    }

    /** 显隐小方块被点：**只翻 visible**，其余字段一个字都不动。 */
    fun toggleVisible(id: String): ClockEditSession {
        val target = draft.modules.firstOrNull { it.id == id } ?: return this
        return withModule(ClockEditLogic.toggled(target))
    }
    /**
     * 样式面板选了某一项：**只改这个模块的 style**，其余字段一个字都不动（90JL9A）。
     *
     * 三条语义与 [applyPreset] 完全一致（这也是「取消能还原」的来源）：
     * 1. 改的是**草稿**，快照 [snapshot] 一个字都不改 → 点「取消」仍回到进入编辑那一刻；
     * 2. 走 [withModule] 这唯一入口，所以保存 / 取消的快照语义自动继承；
     * 3. 找不到 id / 短码不属于这个 kind → 原样返回，不抛异常、不写脏字。
     *
     * **不改的字段**：x / y / w / h / scale / visible / z 全部逐字保留 ——
     * 使用者要的是「换个样子」，不是「换个位置」。
     */
    fun changeStyle(id: String, style: String): ClockEditSession {
        val target = draft.modules.firstOrNull { it.id == id } ?: return this
        return withModule(ClockEditLogic.styled(target, style))
    }

    /**
     * 保存语义：交出去的必须是**归一化后的草稿**。
     *
     * 为什么还要再归一化一次：松手时已经吸附 + 钳制过，但「保存」是唯一出口，
     * 出口处的自检不能省 —— 万一日后有人在拖动路径里加了不钳制的写入口，
     * 这里兜住也还是干净的数据（90JL3 报告 §七 第 1 条的原话：
     * 写回必须走 `normalized()`）。
     */
    fun save(): ClockLayout = draft.normalized()

    /** 取消语义：原样交回快照，**一个字段都不改**。 */
    fun cancel(): ClockLayout = snapshot

    companion object {

        /**
         * 开始一次编辑。
         *
         * 传进来的一般是 `ClockLayoutMath.layoutFor(settings.clockLayout)` ——
         * 也就是**屏幕上正在显示的那一份**（而不是配置里可能为 null 的原始值），
         * 否则取消之后会从"默认布局"开始，与用户看到的对不上。
         */
        fun begin(layout: ClockLayout): ClockEditSession =
            ClockEditSession(snapshot = layout, draft = layout)
    }
}