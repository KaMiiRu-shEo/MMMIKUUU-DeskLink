package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.ui.clock.ClockLogic
import com.mmmikuuu.desklink.ui.clock.ClockTick
import kotlin.math.roundToInt

/*
 * 表盘总装（任务 90JL3）：把一份 ClockLayout 画成屏幕上的时钟。
 *
 * 分工写清楚，别在这一层塞业务：
 * 1. [ClockLayoutMath] 算顺序 / 像素框 / 字号系数（纯函数，单测覆盖）；
 * 2. 本文件只负责「按顺序、按矩形，把六个模块摆上去」；
 * 3. 每个模块自己的样子在各自的 *Module.kt 里。
 *
 * 三条不许做的事（对应任务卡的硬性要求）：
 * - 不做拖拽 / 缩放手势（90JL4 才做），这一层**一个 pointerInput 都没有**；
 * - 不修正默认布局里的重叠（协议 §4.4：那是使用者拍板的构图）；
 * - 不按框拉伸字形（字号只走 slot.scale，框只决定位置与裁切）。
 */

/**
 * 表盘本体。
 *
 * @param storedLayout 配置里存的布局；null = 用默认布局（老配置走这条）
 * @param tick 当前时间
 * @param status 连接状态行（点 + 是否拼电脑名）
 * @param reduceMotion 「减少动效」开关
 * @param dimAlpha 夜间降亮系数
 * @param driftX time 模块的防烧屏横向补偿（dp）
 * @param driftY time 模块的防烧屏纵向补偿（dp）
 * @param modifier 外层修饰符
 */
@Composable
internal fun ClockBoard(
    storedLayout: ClockLayout?,
    tick: ClockTick,
    status: ClockLogic.StatusLine,
    reduceMotion: Boolean,
    dimAlpha: Float,
    driftX: Dp = 0.dp,
    driftY: Dp = 0.dp,
    /** 是否铺网格 + 扫描线底纹（来自 AppearanceConfig.clockBackdrop，默认开启）。 */
    backdropOn: Boolean = true,
    modifier: Modifier = Modifier
) {
    // 只允许走这一个入口拿布局（协议 §5.3：别直接读配置字段）
    val layout = ClockLayoutMath.layoutFor(storedLayout)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val areaW = with(density) { maxWidth.toPx() }
        val areaH = with(density) { maxHeight.toPx() }
        val slots = ClockLayoutMath.slots(layout, areaW, areaH)

        // 底纹在模块下面；关掉时是一个直接 return 的 Composable，不产生任何绘制
        ClockBackdrop(enabled = backdropOn)

        // 按 z 升序铺开：后面的自然压在前面的上面（= 先画的在下层）
        slots.forEach { slot ->
            // 防烧屏漂移只作用在 time 上（与改造前一致：日期 / 秒线 / 状态点是钉死的）
            val isTime = slot.module.kind == ClockModuleKind.TIME
            ModuleLayer(
                slot = slot,
                driftX = if (isTime) driftX else 0.dp,
                driftY = if (isTime) driftY else 0.dp
            ) {
                when (slot.module.kind) {
                    ClockModuleKind.TIME -> TimeModule(
                        slot = slot,
                        tick = tick,
                        reduceMotion = reduceMotion,
                        dimAlpha = dimAlpha
                    )
                    // 刻度尺：独立模块（90JL6 从 time:T6 拆出），所以拖 time 时刻度不跟着走
                    ClockModuleKind.RAIL -> RailModule(
                        slot = slot,
                        tick = tick,
                        dimAlpha = dimAlpha
                    )
                    ClockModuleKind.SECONDS -> SecondsModule(
                        slot = slot,
                        second = tick.second,
                        dimAlpha = dimAlpha
                    )
                    ClockModuleKind.DATE -> DateModule(
                        slot = slot,
                        tick = tick,
                        dimAlpha = dimAlpha
                    )
                    ClockModuleKind.STATUS -> StatusModule(
                        slot = slot,
                        status = status,
                        dimAlpha = dimAlpha
                    )
                    ClockModuleKind.PERF -> PerfModule(slot = slot, dimAlpha = dimAlpha)
                    ClockModuleKind.BRAND -> BrandModule(slot = slot, dimAlpha = dimAlpha)
                }
            }
        }
    }
}

/**
 * 把一个模块摆到它的矩形里。
 *
 * 为什么用 offset + size 而不是自定义 Layout：
 * 模块之间没有任何相互依赖的排布（都只是绝对定位），自定义 Layout 只会多一层
 * measure 逻辑，反而让「框就是协议里那个框」这句话变得难以核对。
 * 这里 offset 用的就是 [ModuleSlot.rect] 的左上角像素，**没有额外内缝**，
 * 所以「改布局常量能改外观」是字面意义上的成立。
 */
@Composable
private fun ModuleLayer(
    slot: ModuleSlot,
    driftX: Dp,
    driftY: Dp,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val w = with(density) { slot.width.toDp() }
    val h = with(density) { slot.height.toDp() }
    val driftXPx = with(density) { driftX.roundToPx() }
    val driftYPx = with(density) { driftY.roundToPx() }

    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    x = slot.rect.left.roundToInt() + driftXPx,
                    y = slot.rect.top.roundToInt() + driftYPx
                )
            }
            .size(width = w.coerceAtLeast(1.dp), height = h.coerceAtLeast(1.dp))
    ) {
        content()
    }
}

/*
 * 说明：BoxWithConstraints 的 maxWidth / maxHeight 就是「可用区域」——
 * 上层 ClockScreen 已经用对称的刘海内缝把这块区域裁好了（协议 §2.1），
 * 所以这里量到的 px 直接就是 W_u / H_u，不需要再减一次系统栏。
 */