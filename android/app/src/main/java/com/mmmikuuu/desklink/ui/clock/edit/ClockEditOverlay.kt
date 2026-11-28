package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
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
 * 表盘编辑层（任务 90JL4 创建：位置；任务 90JL4A 叠加：缩放 + 显隐开关）。
 *
 * 四条硬约束，改代码前先看：
 * 1. **查看态一个像素都不画、一个手势都不注册**：编辑层对外只有
 *    [ClockEditOverlay] 一个入口，它第一步就取 ClockEditLogic.editTargets(layout, false)
 *    → 空列表 → 直接 return。空列表时下面那些 pointerInput 根本不会被创建，
 *    所以"查看态点划无任何反应"不是靠肉眼保证的，是结构上就不可能发生。
 * 2. **不碰 ClockBoard.kt**：90JL3 的渲染成果是"零 pointerInput"，
 *    编辑手势全部封在本文件里，靠 offset 摆框、靠 pointerInput 收手势。
 * 3. **不做碰撞检测、不自动推开**：三个顶部模块重叠是设计（协议 §4.4），
 *    拖谁就是谁，模块之间互不干涉。
 * 4. **缩放只乘字号系数**：本文件调的是 ClockEditSession.scaleBy → ClockEditLogic.scaled，
 *    w / h 一个字节都不会动（90JL4A 硬性要求 2）。这里不写任何尺寸换算逻辑。
 */

/**
 * 编辑层：每个可见模块一个 1dp 细边框 + 8% 遮罩 + 一个手势热区，
 * 外加每个模块（含隐藏的）右上角一个 16dp 显隐小方块。
 *
 * @param layout 当前草稿布局（拖动 / 缩放时由上层逐步替换成新副本）
 * @param editing 是否在编辑态；**false 时本函数不产生任何内容**
 * @param areaWidthPx 可用区域宽（px，与 [ClockLayoutMath] 同一参照系）
 * @param areaHeightPx 可用区域高（px）
 * @param onDrag 单指拖动中：给的是**归一化位移**（已除以可用区域宽高）
 * @param onDragEnd 单指松手：上层据此吸附 + 钳制
 * @param onScale 双指捏合：给的是**相对倍数**（1.02 = 放大 2%），只看 zoom、不看位移
 * @param onScaleEnd 双指松开：上层据此把 scale 钳一次（不吸附坐标）
 * @param onToggleVisible 点了某个模块的显隐小方块
 */
@Composable
internal fun ClockEditOverlay(
    layout: ClockLayout,
    editing: Boolean,
    areaWidthPx: Float,
    areaHeightPx: Float,
    onDrag: (id: String, dxNormalized: Float, dyNormalized: Float) -> Unit,
    onDragEnd: (id: String) -> Unit,
    onScale: (id: String, factor: Float) -> Unit,
    onScaleEnd: (id: String) -> Unit,
    onToggleVisible: (id: String) -> Unit,
    modifier: Modifier = Modifier
) {
    // 唯一的开关：查看态在这里就结束，后面一行代码都不执行。
    // 这不是"画了但透明"——是**根本没进入组合**，因此不存在任何触摸副作用。
    //
    // 90JL4A：编辑态多收一份「隐藏模块」，只为给它们画显隐小方块（否则关掉就点不回来）。
    val targets = ClockEditLogic.editTargets(layout, editing, showHidden = true)
    if (targets.isEmpty()) return
    if (areaWidthPx <= 0f || areaHeightPx <= 0f) return

    val t = LocalTokens.current
    val density = LocalDensity.current
    val minTouchPx = with(density) { EDIT_MIN_TOUCH_DP.toPx() }
    val togglePx = with(density) { EDIT_TOGGLE_DP.toPx() }
    val toggleOutPx = with(density) { EDIT_TOGGLE_OUT_DP.toPx() }
    val toggles = ClockEditLogic.toggleButtons(
        layout = layout,
        areaWidth = areaWidthPx,
        areaHeight = areaHeightPx,
        sizePx = togglePx,
        outPx = toggleOutPx
    )

    Box(modifier = modifier.fillMaxSize()) {
        targets.forEach { target ->
            // 隐藏的模块只留一个显隐小方块：不画框、不挂手势。
            // 否则用户会拖到一块看不见的内容（90JL4 明确不做「隐藏模块参与编辑」）。
            if (target.hidden) return@forEach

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

            // ② 手势热区：至少 48dp（协议 §2.3 第 5 条），以框中心对齐；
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
                    // ③ 单指拖动 + 双指缩放：**同一个手势检测器**，靠指针数自动分流。
                    //
                    // 为什么不用「外层缩放 + 内层拖动」两层监听：两层会互相抢事件 ——
                    // 拖动先把位移消费掉，缩放就收不到；反过来缩放先收敛，拖动又永远不动。
                    // 所以用同一个循环：Compose 按当前指针数给出 pan（单指 = 位移）
                    // 与 zoom（双指 = 捏合），两者天然共存（见 detectTransformWithEnd 的注释）。
                    .pointerInput(target.id, areaWidthPx, areaHeightPx) {
                        detectTransformWithEnd(
                            onGesture = { pan, zoom ->
                                // 双指：zoom 才是我们要的；单指时 zoom 恒为 1f。
                                // **只动 scale**（→ ClockEditSession.scaleBy），不改 w / h。
                                if (zoom != 1f) onScale(target.id, zoom)
                                // 单指：pan 就是位移，换算成归一化增量。
                                // 这里不吸附、不钳制（跟手优先），吸附只发生在松手那一下。
                                if (pan != Offset.Zero) {
                                    onDrag(
                                        target.id,
                                        pan.x / areaWidthPx,
                                        pan.y / areaHeightPx
                                    )
                                }
                            },
                            onEnd = { zoomed ->
                                // 手势结束（松手 / 被打断）都要收尾，两条路互不干扰：
                                // 缩放过 → 只钳 scale（不吸附坐标，缩一下不该跳一格）；
                                // 纯拖动过 → 吸附 1/8 网格 + 钳制出界。
                                if (zoomed) onScaleEnd(target.id) else onDragEnd(target.id)
                            }
                        )
                    }
            )
        }

        // ④ 显隐小方块：**每个模块都有**（含隐藏的），画在框与热区之上，最后绘制所以在最上层。
        //    可见 = 实心（accent 填充）；隐藏 = 空心（只有描边）。
        toggles.forEach { toggle ->
            Box(
                modifier = Modifier
                    .offset { IntOffset(toggle.rect.left.roundToInt(), toggle.rect.top.roundToInt()) }
                    .size(EDIT_TOGGLE_DP)
                    .background(if (toggle.visible) t.accent else Color.Transparent)
                    .border(
                        width = EDIT_BORDER_DP,
                        color = if (toggle.visible) t.accent else t.lineStrong,
                        shape = RoundedCornerShape(0.dp)
                    )
                    .pointerInput(toggle.id, toggle.visible) {
                        detectTapGestures(onTap = { onToggleVisible(toggle.id) })
                    }
            )
        }
    }
}

/**
 * 「单指拖 + 双指缩放」共用的手势循环（任务 90JL4A）。
 *
 * 它算的就是 `detectTransformGestures` 的那一套（`calculatePan` / `calculateZoom`），
 * **唯一多的东西是 [onEnd]** —— 官方 `detectTransformGestures` 没有结束回调，
 * 而拖动必须在**松手那一下**才吸附到 1/8 网格（90JL4 的手感口径）。
 * 若直接调官方版，就只能"边拖边吸附"，手指底下会一格一格地跳，与已交付的手感冲突。
 *
 * 三个要点：
 * 1. `awaitFirstDown(requireUnconsumed = false)`：编辑层是唯一的手势持有者，不需要抢消费权；
 * 2. 只有**真的发生位移或捏合**时才 `consume`，避免把"按一下不动"也吃掉；
 * 3. [onEnd] 的参数 `zoomed` 表示本次手势里发生过捏合 —— 决定收尾走缩放还是拖动。
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detectTransformWithEnd(
    onGesture: (pan: Offset, zoom: Float) -> Unit,
    onEnd: (zoomed: Boolean) -> Unit
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var zoomed = false
        var pressed: Boolean
        do {
            val event = awaitPointerEvent()
            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            if (zoom != 1f) zoomed = true
            if (zoom != 1f || pan != Offset.Zero) {
                onGesture(pan, zoom)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            pressed = event.changes.any { it.pressed }
        } while (pressed)
        onEnd(zoomed)
    }
}

/** 编辑态边框粗细：1dp（任务卡明确要求「每个模块显示 1dp 细边框」）。 */
private val EDIT_BORDER_DP = 1.dp

/**
 * 显隐小方块的边长：16dp（90JL4A 任务卡指定）。
 *
 * 为什么这么小还敢让用户点：它只在编辑态出现、且是"开关"而不是主要操作；
 * 16dp 在 560dpi 上是 56px，比系统最小触摸尺寸小，但它贴着模块右上角、
 * 不与拖动热区重叠（方块在框外），实际误触率可接受。
 */
private val EDIT_TOGGLE_DP = 16.dp

/** 显隐方块相对模块框右上角向外的让位：4dp（不压住模块内容）。 */
private val EDIT_TOGGLE_OUT_DP = 4.dp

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
 * 顶部提示条：「拖动 / 双指缩放 · 预设 · 保存 / 取消」+ 三个文字按钮。
 *
 * 极简口径（任务卡原话）：一条半透明底 + 一行小字 + 几个按钮；
 * 不放图标、不放返回箭头 —— **系统返回键就是取消**。
 *
 * @param onPreset 点「预设」：打开预设面板（套用 / 另存为 / 删除）
 */
@Composable
internal fun ClockEditHintBar(
    onPreset: () -> Unit,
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
            // 提示语与按钮同排会把横屏宽度吃满（基准设备 2924px 只够一行），
            // 所以给文字 weight(1f) + 单行 + 省略，按钮永远完整可见。
            Text(
                text = stringResource(R.string.clock_edit_hint),
                color = t.inkSecondary,
                fontSize = Tokens.Font.body,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs)
            ) {
                TextButton(onClick = onPreset) {
                    Text(
                        text = stringResource(R.string.clock_edit_preset),
                        color = t.inkSecondary,
                        fontSize = Tokens.Font.body
                    )
                }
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
