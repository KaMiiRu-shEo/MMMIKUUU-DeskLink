package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.ui.geometry.Rect
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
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
 * 本卡**只做位置**：不改 w / h / scale / visible / style / z。
 * 缩放、显隐、预设是 90JL4A 的事（拆卡时使用者拍板的分界）。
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

    /** 网格格数：1/8 屏。使用者定的是「1/8 网格」，不是 8 格像素。 */
    const val GRID_STEPS: Int = 8

    /** 一格（归一化宽度）：0.125。 */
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
        val x = clampStart(snapToGrid(module.x), module.w)
        val y = clampStart(snapToGrid(module.y), module.h)
        return module.copy(x = x, y = y)
    }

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
     * 只收 visible = true 的模块：隐藏的模块在查看态看不见，编辑态也不该冒出来
     * （改显隐是 90JL4A 的事）。
     */
    fun editTargets(layout: ClockLayout, editing: Boolean): List<ClockEditTarget> =
        if (!editing) {
            emptyList()
        } else {
            layout.modules.filter { it.visible }.map { ClockEditTarget(id = it.id, module = it) }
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
    /** 这个目标当前对应的模块数据（含 x / y / w / h）。 */
    val module: ClockModule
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
