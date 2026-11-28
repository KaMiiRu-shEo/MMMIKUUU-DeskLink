package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.ui.geometry.Rect
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockVariant
import com.mmmikuuu.desklink.data.ClockVariants
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_LAYOUT
import com.mmmikuuu.desklink.data.resolveClockLayout

/*
 * 表盘模块的「摆放计算」层（任务 90JL3）。
 *
 * 这个文件是渲染引擎里**唯一允许做坐标换算**的地方，而且刻意保持纯函数：
 * 只吃 Float / 布局数据，吐 Rect 与系数，不碰 Composable、不碰 Context、不读磁盘。
 * 这样做的好处是单测能在 JVM 上直接跑 —— 归一化坐标算错没有一眼能看出来的反馈，
 * 只能靠断言（协议 §二 第 3 条：调试时不能直接读 dp）。
 *
 * 四件事在这里定死：
 * 1. 归一化 (x, y, w, h) × 可用区域 (W, H) → 像素矩形；
 * 2. 画谁、按什么顺序画（z 升序、同 z 保持列表顺序、visible=false 直接跳过）；
 * 3. 字号系数 = module.scale × 变体的 fitScale（**只乘字号，不乘框**，协议 §4.3 第 4 条）；
 * 4. 布局兜底：null / 空列表 / 竖屏 → 一律回退默认横屏布局（协议 §2.5）。
 */

/**
 * 一个模块**这一次**要画的全部信息。
 *
 * 为什么要这样一个「入参包」而不是给每个模块各传一堆参数：
 * 1. 六个模块的绘制口径完全不同（有的自绘刻度、有的就是一行字），但「画在哪、多大字号、
 *    画哪个变体」这三件事对所有模块都一样，抽出来之后每个模块 Composable 的签名才能统一；
 * 2. [scale] 是**已经乘好的**最终字号系数（module.scale × fitScale），
 *    模块内部只管乘令牌档，不用再关心降级策略 —— 策略改了
 *    （ClockDegradePolicy.ACTIVE）也只有 [ClockLayoutMath.fontScaleOf] 一处要动。
 *
 * @property rect 这个模块在**可用区域**里的像素矩形（左上角 + 宽高）
 * @property scale 字号 / 线粗 / 点径的最终系数（已含 module.scale 与 fitScale）
 * @property module 协议里的原始模块数据（z / style / visible 等）
 * @property variant 实际生效的变体（ClockVariants.resolve 之后的结果，永远不会是 null）
 */
internal data class ModuleSlot(
    val rect: Rect,
    val scale: Float,
    val module: ClockModule,
    val variant: ClockVariant = module.variant()
) {

    /** 框宽（px）。 */
    val width: Float get() = rect.width

    /** 框高（px）。 */
    val height: Float get() = rect.height
}

/** 摆放与层级的纯函数集合（无状态、无副作用、零 Android 依赖）。 */
internal object ClockLayoutMath {

    /**
     * 取「这一帧真正要用的布局」。
     *
     * 四个兜底分支，全部对应协议里写死的口径：
     * 1. 存的是 null（老配置 / 从没改过）→ 默认布局；
     * 2. 存了但 modules 是空列表（编辑器把模块全删了、或 JSON 被手工改坏）→ 默认布局，
     *    **不是**「空表盘」：一块什么都没有的黑屏，用户会以为 App 坏了；
     * 3. 方向是 portrait（竖屏坐标还没设计）→ 回落默认横屏布局；
     * 4. 其余情况：逐项钳制后的布局（越界坐标不许画出屏幕外）。
     */
    fun layoutFor(stored: ClockLayout?): ClockLayout {
        val resolved = resolveClockLayout(stored)
        if (resolved.modules.isEmpty()) return DEFAULT_CLOCK_LAYOUT
        if (resolved.orientation != ClockLayout.ORIENTATION_LANDSCAPE) return DEFAULT_CLOCK_LAYOUT
        return resolved
    }

    /**
     * 本帧的绘制顺序：**先按 z 升序，同 z 保持 modules 里的先后**，并丢掉 visible = false 的。
     *
     * 为什么不能只写一句 sortedBy { z }：Kotlin 的 sortedBy 是**稳定排序**，
     * 同 z 时确实保持原顺序，正好是协议 §2.4「同 z 按 modules 列表顺序（后面的压前面的）」的要求。
     * 这条不是随手写的，单测 drawOrderIsStableWhenZIsEqual 守着它。
     *
     * 默认布局里 status 50 > seconds 40 > date 35 是**故意重叠**的（协议 §4.4），
     * 这里只负责顺序，不做任何「避让 / 挪开」的事 —— 改了就等于改使用者拍板的构图。
     */
    fun drawOrder(layout: ClockLayout): List<ClockModule> =
        layout.modules.filter { it.visible }.sortedBy { it.z }

    /**
     * 归一化模块 → 像素矩形。
     *
     * 公式就是协议 §2.1 的三行：
     * left = x × W、top = y × H、right = (x + w) × W、bottom = (y + h) × H。
     *
     * 为什么用 (x + w) 算右边界，而不是 left + w × W：
     * 两者在数学上等价，但前者少一次乘法误差累积，边界 0 / 1 上算出来是精确值
     * （x = 0、w = 1 → 左右正好 0 与 W，单测对这一点有断言）。
     *
     * @param areaWidth 可用区域宽（px，已扣掉刘海安全区）
     * @param areaHeight 可用区域高（px）
     */
    fun pixelRect(module: ClockModule, areaWidth: Float, areaHeight: Float): Rect {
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
     * 字号 / 线粗 / 点径的最终系数：module.scale × fitScale。
     *
     * fitScale 来自 [ClockVariants.fitScale]（当前策略「只缩小、不换变体」，下限 0.5）：
     * 框比变体推荐尺寸小时，字号跟着缩小，样式不变。
     *
     * **注意这不是框的缩放**：框永远按 [pixelRect] 给的矩形画，字形绝不按框拉伸
     * （协议 §2.3 第 1 条、§9.4 第 3 条）。
     */
    fun fontScaleOf(module: ClockModule, variant: ClockVariant = module.variant()): Float =
        module.scale * ClockVariants.fitScale(variant, module.w, module.h)

    /**
     * 把一份布局算成「可以按顺序画」的槽位列表。
     *
     * 渲染端只调这一个函数：顺序、可见性、像素框、字号系数一次算完，
     * 免得 Composable 里散落三四处容易写错的换算。
     */
    fun slots(layout: ClockLayout, areaWidth: Float, areaHeight: Float): List<ModuleSlot> =
        drawOrder(layout).map { module ->
            val variant = module.variant()
            ModuleSlot(
                rect = pixelRect(module, areaWidth, areaHeight),
                scale = fontScaleOf(module, variant),
                module = module,
                variant = variant
            )
        }
}
