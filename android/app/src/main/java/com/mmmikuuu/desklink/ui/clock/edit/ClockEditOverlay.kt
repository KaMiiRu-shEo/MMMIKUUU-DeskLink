package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.ui.clock.modules.ClockLayoutMath
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlin.math.roundToInt

/*
 * 表盘编辑层（任务 90JL4 第一半：**只做位置**）。
 *
 * 三条硬约束，改代码前先看：
 * 1. **查看态一个像素都不画、一个手势都不注册**：编辑层对外只有
 *    [ClockEditOverlay] 一个入口，它第一步就取 ClockEditLogic.editTargets(layout, false)
 *    → 空列表 → 直接 return。空列表时下面那些 pointerInput 根本不会被创建，
 *    所以"查看态点划无任何反应"不是靠肉眼保证的，是结构上就不可能发生。
 * 2. **不碰 ClockBoard.kt**：90JL3 的渲染成果是"零 pointerInput"，
 *    编辑手势全部封在本文件里，靠 offset 摆框、靠 pointerInput 收拖动。
 * 3. **不做碰撞检测、不自动推开**：三个顶部模块重叠是设计（协议 §4.4），
 *    拖谁就是谁，模块之间互不干涉。
 */

/**
 * 编辑层：每个模块一个 1dp 细边框 + 8% 遮罩 + 一个拖动热区。
 *
 * @param layout 当前草稿布局（拖动时由上层逐步替换成新副本）
 * @param editing 是否在编辑态；**false 时本函数不产生任何内容**
 * @param areaWidthPx 可用区域宽（px，与 [ClockLayoutMath] 同一参照系）
 * @param areaHeightPx 可用区域高（px）
 * @param onDrag 拖动中：给的是**归一化位移**（已除以可用区域宽高）
 * @param onDragEnd 松手：上层据此吸附 + 钳制
 */
@Composable
internal fun ClockEditOverlay(
    layout: ClockLayout,
    editing: Boolean,
    areaWidthPx: Float,
    areaHeightPx: Float,
    onDrag: (id: String, dxNormalized: Float, dyNormalized: Float) -> Unit,
    onDragEnd: (id: String) -> Unit,
    modifier: Modifier = Modifier
) {
    // 唯一的开关：查看态在这里就结束，后面一行代码都不执行。
    // 这不是"画了但透明"——是**根本没进入组合**，因此不存在任何触摸副作用。
    val targets = ClockEditLogic.editTargets(layout, editing)
    if (targets.isEmpty()) return
    if (areaWidthPx <= 0f || areaHeightPx <= 0f) return

    val t = LocalTokens.current
    val density = LocalDensity.current
    val minTouchPx = with(density) { EDIT_MIN_TOUCH_DP.toPx() }

    Box(modifier = modifier.fillMaxSize()) {
        targets.forEach { target ->
            // ① 视觉框：严格等于布局矩形（1dp 细边框 + 半透明遮罩）
            val rect = ClockLayoutMath.pixelRect(target.module, areaWidthPx, areaHeightPx)
            Box(
                modifier = Modifier
                    .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                    .size(
                        width = with(density) { rect.width.coerceAtLeast(1f).toDp() },
                        height = with(density) { rect.height.coerceAtLeast(1f).toDp() }
                    )
                    .background(t.accent.copy(alpha = EDIT_MASK_ALPHA))
                    .border(
                        width = EDIT_BORDER_DP,
                        color = t.line,
                        shape = RoundedCornerShape(0.dp)
                    )
            )

            // ② 拖动热区：至少 48dp（协议 §2.3 第 5 条），以框中心对齐；
            //    视觉框仍是布局框本身，这里放宽的只是"按得住"这件事。
            val touch = ClockEditLogic.touchRect(
                module = target.module,
                areaWidth = areaWidthPx,
                areaHeight = areaHeightPx,
                minTouchPx = minTouchPx
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(touch.left.roundToInt(), touch.top.roundToInt()) }
                    .size(
                        width = with(density) { touch.width.toDp() },
                        height = with(density) { touch.height.toDp() }
                    )
                    .pointerInput(target.id, areaWidthPx, areaHeightPx) {
                        detectDragGestures(
                            onDragEnd = { onDragEnd(target.id) },
                            // 拖动中**实时**移动：像素增量换算成归一化增量。
                            // 这里不吸附、不钳制（跟手优先），吸附与钳制只发生在松手那一下。
                            onDrag = { change, dragAmount ->
                                change.consume()
                                onDrag(
                                    target.id,
                                    dragAmount.x / areaWidthPx,
                                    dragAmount.y / areaHeightPx
                                )
                            }
                        )
                    }
            )
        }
    }
}

/** 编辑态边框粗细：1dp（任务卡明确要求「每个模块显示 1dp 细边框」）。 */
private val EDIT_BORDER_DP = 1.dp

/**
 * 编辑态遮罩透明度：8%。
 *
 * 为什么这么淡：六个模块同时盖一层，遮罩一浓整块表盘就发灰，
 * 用户反而看不清自己把模块挪到了哪儿。8% 只用来标记"这块可编辑"。
 * 颜色用 accent + alpha，不新造色值（铁律：颜色只从 LocalTokens 取）。
 */
private const val EDIT_MASK_ALPHA = 0.08f

/**
 * 拖动热区的最小边长：48dp（协议 §2.3 第 5 条）。
 *
 * 为什么需要它：秒线模块只有 0.0403 × 可用高，基准设备上是 58px 高，
 * 手指直接按框会有相当一部分按不中。热区放宽到 48dp 后"总能按到东西"，
 * 而视觉框仍然严格等于布局矩形 —— 看得见的边界与用户设定的坐标一像素不差。
 */
private val EDIT_MIN_TOUCH_DP = 48.dp

/**
 * 顶部提示条：「拖动摆放 · 保存 / 取消」+ 两个文字按钮。
 *
 * 极简口径（任务卡原话）：一条半透明底 + 一行小字 + 两个按钮；
 * 不放图标、不放返回箭头 —— **系统返回键就是取消**。
 */
@Composable
internal fun ClockEditHintBar(
    onSave: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    // 时钟页是沉浸式的（系统栏被隐藏），但 inset 依然有效，用它避开刘海 / 挖孔。
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(statusBarPadding)
            .padding(horizontal = Tokens.Space.md, vertical = Tokens.Space.sm)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    color = t.page.copy(alpha = HINT_BAR_BG_ALPHA),
                    shape = RoundedCornerShape(Tokens.Radius.sm)
                )
                .border(
                    width = 1.dp,
                    color = t.line,
                    shape = RoundedCornerShape(Tokens.Radius.sm)
                )
                .padding(start = Tokens.Space.md, end = Tokens.Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.clock_edit_hint),
                color = t.inkSecondary,
                fontSize = Tokens.Font.body,
                maxLines = 1
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs)
            ) {
                TextButton(onClick = onCancel) {
                    Text(
                        text = stringResource(R.string.clock_edit_cancel),
                        color = t.inkSecondary,
                        fontSize = Tokens.Font.body
                    )
                }
                TextButton(onClick = onSave) {
                    Text(
                        text = stringResource(R.string.clock_edit_save),
                        color = t.accent,
                        fontSize = Tokens.Font.body
                    )
                }
            }
        }
    }
}

/**
 * 提示条底色透明度：90%。
 *
 * 再透就会让下面的时间数字干扰文字；再实就会把表盘切掉一条。
 * 90% 下深底 + 次文字（inkSecondary）的对比度仍远高于 4.5:1。
 */
private const val HINT_BAR_BG_ALPHA = 0.9f
