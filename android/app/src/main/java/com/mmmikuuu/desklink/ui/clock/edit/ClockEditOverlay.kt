package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.wrapContentWidth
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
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
 * 5. **90JL5 的把手自成一条通道**：每个可见模块右下角一个 20dp 热区 / 8dp 视觉点的拖拽把手。
 *    命中分流是「**先判把手、再判模块体**」，落在把手上走缩放、其余走拖动，两者不许同时触发。
 *    把手尺寸按屏幕 dp 算、**不乘 scale**（缩小字号时把手不会跟着缩没），
 *    位置由 ClockEditLogic.resizeHandleRect 算（贴边时会被推回屏内、可测）。
 */

/**
 * 编辑层：每个可见模块一个 1dp 细边框 + 8% 遮罩 + 一个手势热区，
 * 外加每个模块（含隐藏的）右上角一个 16dp 显隐小方块。
 *
 * @param layout 当前草稿布局（拖动 / 缩放时由上层逐步替换成新副本）
 * @param editing 是否在编辑态；**false 时本函数不产生任何内容**
 * @param areaWidthPx 可用区域宽（px，与 [ClockLayoutMath] 同一参照系）
 * @param areaHeightPx 可用区域高（px）
 * @param onDragStart 单指按下、**第一帧位移之前**（90JL6）：上层据此记下原位置画虚影
 * @param onDrag 单指拖动中：给的是**归一化位移**（已除以可用区域宽高）
 * @param onDragEnd 单指松手：上层据此吸附 + 钳制
 * @param onScale 双指捏合：给的是**相对倍数**（1.02 = 放大 2%），只看 zoom、不看位移
 * @param onScaleEnd 双指松开：上层据此把 scale 钳一次（不吸附坐标）
 * @param onToggleVisible 点了某个模块的显隐小方块
 * @param onResizeStart 90JL5：把手按下那一刻。上层在这里记下「起手 scale」——
 *   为什么不在本文件里记：pointerInput 的代码块只在 key 变化时重建，会一直持有
 *   创建那一刻的 target 快照；而 scale 是会变的，拿旧快照当起点会算错。
 * @param onResize 拖右下角把手：给的是**累计屏幕位移 dx / dy（px，从按下那一刻算起）**。
 *   上层配合按下时记下的模块快照，算「框的新尺寸 + 新字号」
 *   （换算与钳制都在 ClockEditLogic.resizedByHandle 里，可单测）。
 *   注意这不是"倍数"——倍数那是 [onScale] 的口径，两者不要混。
 * @param onResizeEnd 松手：**只做收尾，不吸附**（把手缩放不引入吸附，任务卡原话）
 * @param dragOrigins 90JL6：正在被拖动的模块在**按下那一刻**的矩形（id → 像素框，已按可用区域换算好）。
 *   有值时在那个位置画一个虚线虚影，用来对照"原来在哪、现在挪到哪"。
 *   **空 Map = 没在拖**，所以查看态与静止编辑态都不会多画任何东西。
 */
@Composable
internal fun ClockEditOverlay(
    layout: ClockLayout,
    editing: Boolean,
    areaWidthPx: Float,
    areaHeightPx: Float,
    // 90JL9A：modifier 挪到**第一个可选参数**的位置（lint 的 ModifierParameter 规则）。
    // 上面那 4 个是必传参数，下面紧跟的 onDragStart 也带默认值 ——
    // 以前 modifier 排在最后，于是 lint 认为「第一个可选参数不是 modifier」。
    // 参数顺序变了，但**所有调用点都用命名参数**（全工程只有 ClockEditHost 一处调用），
    // 所以这次调整对调用方零影响。
    modifier: Modifier = Modifier,
    onDragStart: (id: String) -> Unit = {},
    onDrag: (id: String, dxNormalized: Float, dyNormalized: Float) -> Unit,
    onDragEnd: (id: String) -> Unit,
    onScale: (id: String, factor: Float) -> Unit,
    onScaleEnd: (id: String) -> Unit,
    onToggleVisible: (id: String) -> Unit,
    onResizeStart: (id: String) -> Unit,
    onResize: (id: String, dx: Float, dy: Float) -> Unit,
    onResizeEnd: (id: String) -> Unit,
    /**
     * 90JL9A：当前**选中**的模块 id（null = 没有选中）。
     *
     * 2026-11-30 使用者拍板：样式按钮只在选中的模块上显示（比「每个模块都挂一个」干净）。
     * 选中 = 在模块上**轻点一下**（没有位移、没有捏合）；再点一下取消选中。
     */
    selectedId: String? = null,
    /** 90JL9A：轻点某个模块 → 选中它（再点同一个 = 取消选中）。 */
    onSelect: (id: String) -> Unit = {},
    /**
     * 90JL9A：点了某个模块的「样式」小按钮。上层据此打开变体面板、记下选中的模块。
     *
     * 为什么不在这里直接把面板也画出来：面板是**整屏**的一层，要盖在提示条之上；
     * 而本层画在提示条之下。交给上层统一管「谁在最上面」，层级与返回键就只有一个地方要改。
     */
    onOpenStyle: (id: String) -> Unit = {},
    /**
     * 90JL10：点了选中模块左上角的**删除小叉**。上层据此从草稿里删掉这个模块
     * （删最后一个会被拒绝，提示由上层给 —— 本层只负责"点了"，不做产品判断）。
     *
     * 为什么放在 [onOpenStyle] 之后、同样带默认值：与新增参数同一套路，
     * 所有调用点都用命名参数，所以插在中间对调用方零影响。
     */
    onDelete: (id: String) -> Unit = {},
    dragOrigins: Map<String, Rect> = emptyMap(),
    /** 正在拖把手缩放的模块 id（null = 没在缩放）。只用于画十字准星。 */
    resizingId: String? = null
) {
    // 唯一的开关：查看态在这里就结束，后面一行代码都不执行。
    // 这不是"画了但透明"——是**根本没进入组合**，因此不存在任何触摸副作用。
    //
    // 唯一的开关先判一次：查看态 / 尺寸没量到时什么都不做（后面连密度都不用取）。
    if (!editing) return
    if (areaWidthPx <= 0f || areaHeightPx <= 0f) return

    val t = LocalTokens.current
    val density = LocalDensity.current

    // 90JL4A：编辑态多收一份「隐藏模块」，只为给它们画显隐小方块（否则关掉就点不回来）。
    // 90JL5：顺带把尺寸与密度传下去，让每个可见目标自带右下角把手热区（handleRect）。
    val targets = ClockEditLogic.editTargets(
        layout = layout,
        editing = true,
        showHidden = true,
        areaWidth = areaWidthPx,
        areaHeight = areaHeightPx,
        density = density
    )
    if (targets.isEmpty()) return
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

    // 90JL9A：「样式」小按钮的尺寸（按屏幕 dp 算、**不乘 scale**，理由同把手 ——
    // 字号缩到 0.5 倍时按钮不会跟着缩没，入口永远点得中）。
    val styleBtnW = with(density) { ClockEditLogic.STYLE_BUTTON_W_DP.dp.toPx() }
    val styleBtnH = with(density) { ClockEditLogic.STYLE_BUTTON_H_DP.dp.toPx() }
    val styleGapPx = with(density) { ClockEditLogic.STYLE_BUTTON_GAP_DP.dp.toPx() }
    val styleTapSlopPx = with(density) { ClockEditLogic.STYLE_BUTTON_TAP_SLOP_DP.dp.toPx() }

    Box(modifier = modifier.fillMaxSize()) {
        // ⓪ 吸附网格（2026-11-29 新增）：把「松手后会落到哪」画出来。
        //    为什么必须画：吸附从 1/8 改成 1/32 后，一横格只有 91px、一竖格 45px，
        //    肉眼数不出来 —— 不画网格的话用户根本不知道自己为什么停在那个位置。
        //    画在最底层（其它东西都压在它上面），且只是细线，不影响判读模块。
        //    位置全部来自 ClockEditLogic.gridColumns / gridRows，与吸附共用同一个 GRID_STEPS。
        // 正在拖 / 缩的那个模块，用它当前对齐的格线位置画十字准星；静止时为 null。
        // 「对齐的格线」= **用户看到的外边框左上角**落在哪一条格线上 —— 那正是松手会吸附到的位置。
        // 90JL7 追加：原来取的是 module.x / module.y（布局框左边），比外边框偏出一个内缩量，
        // 准星线因此总落在框外面（使用者反馈「布局框应该跟随外边框」）。
        val guideModule = (dragOrigins.keys.firstOrNull() ?: resizingId)
            ?.let { id -> targets.firstOrNull { it.id == id }?.module }
        val guideX = guideModule?.let { ClockEditLogic.nearestGridLine(ClockEditLogic.contentLeftNorm(it)) }
        val guideY = guideModule?.let { ClockEditLogic.nearestGridLine(ClockEditLogic.contentTopNorm(it)) }

        EditGridLines(
            areaWidthPx = areaWidthPx,
            areaHeightPx = areaHeightPx,
            // 主刻度用 accent：与背景那种极暗的 line 网格一眼分得开
            tickColor = t.accent.copy(alpha = GRID_TICK_ALPHA),
            guideColor = t.accent.copy(alpha = GRID_GUIDE_ALPHA),
            guideX = guideX,
            guideY = guideY
        )

        targets.forEach { target ->
            // 隐藏的模块只留一个显隐小方块：不画框、不挂手势。
            // 否则用户会拖到一块看不见的内容（90JL4 明确不做「隐藏模块参与编辑」）。
            if (target.hidden) return@forEach

            // ① 视觉框：画的是**内容外接矩形**，不是整个布局框。
            //
            // 为什么：使用者反复反馈「各部件的外框大小与实际内容大小不符」。
            // 根因是布局里的 w/h 是**命中区**，不是视觉边界 —— 例如 brand 的框
            // 530 × 198 px，而字只有 42px 高，编辑框画出来就是一大块空地。
            // 90JL7 起 contentRectOf 按**四边独立的内缩常量**（ClockEditLogic.contentInsetsOf）
            // 把框收到墨迹上：date / time 收一圈、brand 只收左边（它的字靠右排）。
            // 这一层只画框，一个渲染参数都不碰。
            val rect = ClockEditLogic.contentRectOf(target.module, areaWidthPx, areaHeightPx)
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

            // ② 手势热区：至少 48dp（协议 §2.3 第 5 条），**以内容矩形为中心**对齐。
            //    为什么不用布局框：框比内容高得多时，热区会被撑到框上，
            //    手指按在字上却落在热区之外（或反过来），手感与看到的位置对不上。
            val touch = ClockEditLogic.contentTouchRect(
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
                    // 90JL5 命中分流的**第一道**：按下点若落在右下角把手上，本层直接让位。
                    // 把手 Box 画在这一层**之上**并自己消费事件，本来就不会漏下来；
                    // 这里再判一次是「先判把手、再判模块体」在代码里的明文表达 ——
                    // 两道加起来保证两者不可能同时触发（任务卡硬性要求）。
                    // ⚠ 这里的 key **不许**包含任何随手指变化的值（例如 handleRect）。
                    // pointerInput 的 key 一变，整个手势协程会被重启 —— 表现就是拖动一顿一顿、
                    // 手指底下模块跟不上（2026-11-29 实测反馈「位置拖动卡顿不跟手」就是这个）。
                    // 所以只用「谁的、多大区域」这两类稳定值做 key。
                    .pointerInput(target.id, areaWidthPx, areaHeightPx) {
                        // 手势给的坐标是相对"本热区左上角"的，先换成可用区域坐标再判。
                        // handleRect 在按下那一刻读一次即可：它只用来判断"这次是不是按在把手上"，
                        // 而把手层自己消费了事件，本来也走不到这里。
                        val toArea: (Offset) -> Offset = { local ->
                            Offset(touch.left + local.x, touch.top + local.y)
                        }
                        detectTransformWithEnd(
                            shouldIgnoreAt = { local ->
                                ClockEditLogic.handleAt(target, toArea(local))
                            },
                            // 90JL9A：**轻点一下 = 选中 / 取消选中**这个模块。
                            // 只有真的「点了没动」（位移 < TAP_SLOP_DP、没有捏合）才算，
                            // 所以「拖动模块」永远不会顺手把它选中。
                            onTap = { onSelect(target.id) },
                            // 按下就通知上层：记下"原来在哪"（拖动虚影用）。
                            // 双指捏合也会走到这里，但那种情况下不会产生 `pan`，
                            // 松手走的是 onScaleEnd 分支，虚影也就不会留在屏幕上。
                            onStart = { onDragStart(target.id) },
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
                                // 纯拖动过 → 吸附到网格 + 钳制出界。
                                if (zoomed) onScaleEnd(target.id) else onDragEnd(target.id)
                            }
                        )
                    }
            )
        }

        // ④ 90JL5 拖拽把手：**只给可见模块**画，右下角 20dp 热区里放一个 8dp 实心点。
        //    只有 handleRect 非空的才画 —— 隐藏模块没有 handleRect，所以天然不会出现在这里。
        //    画在拖动热区**之后**（后绘制的在上），且自己消费事件 ——
        //    于是「落在把手上」永远不会同时触发模块拖动（硬性要求 4：两者不许同时触发）。
        targets.forEach { target ->
            val handle: Rect = target.handleRect ?: return@forEach
            val dotSizePx = with(density) { ClockEditLogic.HANDLE_DOT_DP.dp.toPx() }
            // 视觉点在热区里居中：热区比点大，是为了"点得中"，不是为了"看着大"
            val dotOffsetX = ((handle.width - dotSizePx) / 2f).roundToInt()
            val dotOffsetY = ((handle.height - dotSizePx) / 2f).roundToInt()
            Box(
                modifier = Modifier
                    .offset { IntOffset(handle.left.roundToInt(), handle.top.roundToInt()) }
                    .size(ClockEditLogic.HANDLE_TOUCH_DP.dp)
                    // ⚠ 同样不许把 handle（每帧都会变）放进 key，否则拖动中手势协程被反复重启。
                    .pointerInput(target.id) {
                        // 这里只负责两件事：告诉上层"按下了"、以及每帧报"累计位移"。
                        // 起手状态由上层记（原因见函数头 @param onResizeStart 的说明）；
                        // 位移换算的活全在纯函数里（可单测）。
                        detectHandleDrag(
                            onStart = { onResizeStart(target.id) },
                            onDelta = { dx, dy -> onResize(target.id, dx, dy) },
                            onEnd = { onResizeEnd(target.id) }
                        )
                    }
            ) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(dotOffsetX, dotOffsetY) }
                        .size(ClockEditLogic.HANDLE_DOT_DP.dp)
                        .background(t.accent)
                        .border(
                            width = EDIT_BORDER_DP,
                            color = t.lineStrong,
                            shape = RoundedCornerShape(0.dp)
                        )
                )
            }
        }

        // ④-2 拖动虚影（2026-11-29 新增）：正在拖的模块，在**按下那一刻的位置**留一个虚线框。
        //     为什么需要它：1/32 网格下模块动得很细，没有参照就分不清"我挪了多少"。
        //     虚影只是视觉层 —— 不挂任何 pointerInput，不吃事件、不影响命中分流。
        //     dragOrigins 为空（没在拖）时这一段一个 Box 都不会创建。
        dragOrigins.forEach { (id, origin) ->
            Box(
                modifier = Modifier
                    .offset { IntOffset(origin.left.roundToInt(), origin.top.roundToInt()) }
                    .size(
                        width = with(density) { origin.width.coerceAtLeast(1f).toDp() },
                        height = with(density) { origin.height.coerceAtLeast(1f).toDp() }
                    )
                    // 虚线框：用 drawBehind 画短线段，不额外起一个 Composable
                    .drawBehind {
                        val dash = EDIT_GHOST_DASH_PX
                        val stroke = EDIT_BORDER_DP.toPx()
                        val c = t.lineStrong.copy(alpha = EDIT_GHOST_ALPHA)
                        // 四条边各画一串短线段（横向边短线段沿 x、纵向边沿 y）
                        var x = 0f
                        while (x < size.width) {
                            val end = (x + dash).coerceAtMost(size.width)
                            drawLine(c, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(end, 0f), stroke)
                            drawLine(c, androidx.compose.ui.geometry.Offset(x, size.height), androidx.compose.ui.geometry.Offset(end, size.height), stroke)
                            x += dash * 2f
                        }
                        var y = 0f
                        while (y < size.height) {
                            val end = (y + dash).coerceAtMost(size.height)
                            drawLine(c, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(0f, end), stroke)
                            drawLine(c, androidx.compose.ui.geometry.Offset(size.width, y), androidx.compose.ui.geometry.Offset(size.width, end), stroke)
                            y += dash * 2f
                        }
                    }
            )
        }

        // ④-2.5 选中态（90JL9A，2026-11-30 使用者拍板）：被选中的模块画一圈**加粗的 accent 外框**。
        //
        //      为什么必须有它：样式按钮只在选中的模块上出现，用户点一下之后若只多出一个
        //      小按钮、被点的那个模块本身毫无变化，就分不清「我选中的是哪一个」。
        //      外框画在内容矩形上（与编辑框同一套坐标），加粗 2dp、用 accent，一眼能分出来。
        //      它只是画，不挂任何 pointerInput —— 点它等于点底下的模块热区（继续选 / 取消）。
        val selectedTarget = targets.firstOrNull { it.id == selectedId && !it.hidden }
        if (selectedTarget != null) {
            val selRect = ClockEditLogic.contentRectOf(selectedTarget.module, areaWidthPx, areaHeightPx)
            Box(
                modifier = Modifier
                    .offset { IntOffset(selRect.left.roundToInt(), selRect.top.roundToInt()) }
                    .size(
                        width = with(density) { selRect.width.coerceAtLeast(1f).toDp() },
                        height = with(density) { selRect.height.coerceAtLeast(1f).toDp() }
                    )
                    .border(
                        width = SELECTED_BORDER_DP,
                        color = t.accent,
                        shape = RoundedCornerShape(0.dp)
                    )
            )
        }

        // ④-3 「样式」小按钮（90JL9A）：**只给当前选中的模块**画，点了打开变体面板。
        //
        //      为什么只给可见模块：隐藏的模块在编辑态只剩下一个显隐方块（框都不画），
        //      给它再挂一个「样式」按钮会让屏幕上飘着一堆来历不明的小方块。
        //      要换隐藏模块的样式，先把它打开即可（一次点击的事）。
        //
        //      2026-11-30 使用者拍板：不选中的模块**一个按钮都不画** —— 屏幕上 7 个模块
        //      各挂一个小方块太碎，而「先点选中、再出现按钮」只多一步、画面干净得多。
        //
        //      位置由 ClockEditLogic.styleButtonRect 算（纯函数、单测覆盖）：
        //      优先模块右侧，撞到显隐方块或把手就换下一个候选位，最后一定被推回屏内。
        //      画在把手**之后**（后绘制在上），但排在显隐方块**之前** —— 方块与把手是
        //      已验收的命中通道，层级永远高于这个新入口（本卡硬性要求：不许动它们）。
        targets.forEach { target ->
            if (target.hidden) return@forEach
            // 只有选中的那个模块才有「样式」按钮
            if (target.id != selectedId) return@forEach
            val btn = ClockEditLogic.styleButtonRect(
                module = target.module,
                areaWidth = areaWidthPx,
                areaHeight = areaHeightPx,
                widthPx = styleBtnW,
                heightPx = styleBtnH,
                gapPx = styleGapPx,
                toggleRect = toggles.firstOrNull { it.id == target.id }?.rect,
                handleRect = target.handleRect
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(btn.left.roundToInt(), btn.top.roundToInt()) }
                    .size(
                        width = with(density) { btn.width.toDp() },
                        height = with(density) { btn.height.toDp() }
                    )
                    // ⚠ 与拖动热区同理：key 里不许出现每帧都会变的值（btn），只用模块 id。
                    .pointerInput(target.id) {
                        // 按下就吃掉，避免漏到底下的拖动热区（与把手同一套处理）。
                        // 抬手时才判「点」：累计位移小于 12dp 才算点击，拖出去就不算 ——
                        // 否则用户想拖动模块、手指从按钮上划过，会意外弹出面板。
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            var moved = 0f
                            var pressed = true
                            var tapped = false
                            while (pressed) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull()
                                if (change != null) {
                                    moved += change.positionChange().getDistance()
                                    if (!change.pressed) tapped = moved < styleTapSlopPx
                                    change.consume()
                                }
                                pressed = event.changes.any { it.pressed }
                            }
                            if (tapped) onOpenStyle(target.id)
                        }
                    }
                    .background(
                        color = t.page.copy(alpha = STYLE_BUTTON_BG_ALPHA),
                        shape = RoundedCornerShape(Tokens.Radius.sm)
                    )
                    .border(
                        width = EDIT_BORDER_DP,
                        color = t.lineStrong,
                        shape = RoundedCornerShape(Tokens.Radius.sm)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.clock_edit_variant_button),
                    color = t.inkSecondary,
                    fontSize = Tokens.Font.caption,
                    maxLines = 1
                )
            }
        }

        // ④-4 「删除」小叉（90JL10）：**只给当前选中的模块**画，点了把这个模块从草稿里删掉。
        //
        //      为什么也挂在"选中"上（与「样式」按钮同一入口）：屏幕上同时出现 7 个 ✕
        //      会把表盘铺满小红叉，而"删东西"本来就是个低频、需要确认对象的操作 ——
        //      「先点选中、再点 ✕」多一步，但绝不会误删（选中态还有一圈 2dp accent 外框帮你确认）。
        //
        //      位置由 ClockModulePool.deleteButtonRect 算（纯函数、单测覆盖）：
        //      优先**左上角**（显隐方块在右上、把手在右下、样式按钮默认在右侧，左上角天生空着），
        //      撞到已占用矩形就依次换候选位，最后一定被推回可用区域内。
        //      候选里把显隐方块、把手、【样式按钮】三块都当成障碍物传进去 —— 它们是
        //      已验收的命中通道，层级永远高于这个新入口。
        //
        //      提示（"最后一个不能删"）由上层给：本层只负责"点了"，不做产品判断，
        //      这样规则只有一处真相（ClockModulePool.removeModule）。
        targets.forEach { target ->
            if (target.hidden) return@forEach
            if (target.id != selectedId) return@forEach

            // 样式按钮此刻在哪：删除叉必须避开它（两块按钮同时挂在一个模块上）
            val styleRect = ClockEditLogic.styleButtonRect(
                module = target.module,
                areaWidth = areaWidthPx,
                areaHeight = areaHeightPx,
                widthPx = styleBtnW,
                heightPx = styleBtnH,
                gapPx = styleGapPx,
                toggleRect = toggles.firstOrNull { it.id == target.id }?.rect,
                handleRect = target.handleRect
            )
            val delSize = with(density) { ClockModulePool.DELETE_BUTTON_DP.dp.toPx() }
            val delGap = with(density) { ClockModulePool.DELETE_BUTTON_GAP_DP.dp.toPx() }
            val del = ClockModulePool.deleteButtonRect(
                module = target.module,
                areaWidth = areaWidthPx,
                areaHeight = areaHeightPx,
                sizePx = delSize,
                gapPx = delGap,
                avoid = listOfNotNull(styleRect, toggles.firstOrNull { it.id == target.id }?.rect, target.handleRect)
            )
            Box(
                modifier = Modifier
                    .offset { IntOffset(del.left.roundToInt(), del.top.roundToInt()) }
                    .size(
                        width = with(density) { del.width.toDp() },
                        height = with(density) { del.height.toDp() }
                    )
                    // ⚠ 与拖动热区、把手、"样式"按钮同理：key 里不许出现每帧都会变的值（del）。
                    .pointerInput(target.id) {
                        // 与「样式」按钮同一套点击判定：按下就吃掉（不漏到底下的拖动热区），
                        // 抬手时累计位移小于 12dp 才算点击 —— 想把模块拖走时手指从 ✕ 上划过，
                        // 不会顺手把模块删掉（这是本卡最不能出错的一条）。
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            var moved = 0f
                            var pressed = true
                            var tapped = false
                            while (pressed) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull()
                                if (change != null) {
                                    moved += change.positionChange().getDistance()
                                    if (!change.pressed) tapped = moved < styleTapSlopPx
                                    change.consume()
                                }
                                pressed = event.changes.any { it.pressed }
                            }
                            if (tapped) onDelete(target.id)
                        }
                    }
                    .background(
                        color = t.page.copy(alpha = STYLE_BUTTON_BG_ALPHA),
                        shape = RoundedCornerShape(Tokens.Radius.sm)
                    )
                    .border(
                        width = EDIT_BORDER_DP,
                        // 删除是"破坏性"操作：描边与 ✕ 都用 accent，与「样式」按钮的 lineStrong 分开
                        color = t.accent,
                        shape = RoundedCornerShape(Tokens.Radius.sm)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.clock_edit_delete),
                    color = t.accent,
                    fontSize = Tokens.Font.caption,
                    maxLines = 1
                )
            }
        }

        // ⑤ 显隐小方块：**每个模块都有**（含隐藏的），画在框与热区之上，最后绘制所以在最上层。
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
    shouldIgnoreAt: (local: Offset) -> Boolean = { false },
    onStart: () -> Unit = {},
    onGesture: (pan: Offset, zoom: Float) -> Unit,
    onEnd: (zoomed: Boolean) -> Unit,
    /**
     * 90JL9A：**轻点**（点了没动、也没捏合）。
     *
     * 判定口径：整轮手势的累计位移 < [TAP_SLOP_PX] 且从未发生捏合。
     * 用累计位移而不是「按下与抬起的直线距离」：手指画个小圈再回到原点时，
     * 直线距离是 0，但那明显不是一次点击。累计位移对这种情况更保守。
     */
    onTap: () -> Unit = {}
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // 90JL5：按在把手上就让位（90JL4A 的拖动 / 双指行为一点没动 —— 默认参数恒为 false）。
        // 这里**不消费**事件：让上面的把手层照常接管，本层这一轮什么都不做。
        if (shouldIgnoreAt(down.position)) return@awaitEachGesture
        // 90JL6：按下就回调一次"开始了"，上层据此记下原位置（虚影）与起手状态。
        // 放在这里而不是第一帧位移里：只要手指按下去、上层就能拿到"原来在哪"，
        // 哪怕用户只是按住不动，也不影响后续任何一帧的判断。
        onStart()
        var zoomed = false
        // 90JL9A：累计位移，用来区分「轻点选中」与「拖动」
        var travelled = 0f
        var pressed: Boolean
        do {
            val event = awaitPointerEvent()
            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            if (zoom != 1f) zoomed = true
            // calculatePan 给的是「本次事件的位移」，它的模长就是这一帧走了多远
            travelled += kotlin.math.hypot(pan.x, pan.y)
            if (zoom != 1f || pan != Offset.Zero) {
                onGesture(pan, zoom)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            pressed = event.changes.any { it.pressed }
        } while (pressed)
        // 先收尾、再判点击：收尾里会把 scale 钳一次，点击里可能要开面板，
        // 两者互不依赖，这个顺序只是让「先落定、后响应」这条更直白。
        onEnd(zoomed)
        // 没捏合、也没走出 slop → 算一次轻点
        if (!zoomed && travelled < TAP_SLOP_PX.toPx()) onTap()
    }
}

/**
 * 拖拽把手的手势循环（任务 90JL5；2026-11-29 改为双轴）。
 *
 * 三条要点：
 * 1. **双轴都报**：把手现在是把框从右下角拉开 / 收拢（使用者要求「缩放应该随框拖动」），
 *    所以横向纵向都要给；换算成"框放大多少"的逻辑全在 ClockEditLogic.resizedByHandle。
 * 2. **独占这次手势**：每个事件都 `consume()`，于是底下的拖动热区收不到任何位移，
 *    「拖把手」与「拖模块」在事件层面就不可能同时发生
 *    （任务卡硬性要求 4 的落地方式，不是靠判断顺序"尽量"错开）。
 * 3. 累计位移是**从按下那一刻算起的总和**，不是每帧增量 ——
 *    配合 resizedByHandle 的"从快照重算"，越界后回拖不会迟滞。
 *
 * 三个回调：
 * - [onStart]：手按下的那一刻（上层据此记下模块快照）；
 * - [onDelta]：手在动（给的是**累计位移 dx / dy（px）**，右 / 下为正）；
 * - [onEnd]：松手（**只收尾，不吸附** —— 把手缩放不引入吸附）。
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detectHandleDrag(
    onStart: () -> Unit,
    onDelta: (dx: Float, dy: Float) -> Unit,
    onEnd: () -> Unit
) {
    awaitEachGesture {
        // 把手在拖动热区**之上**，按下就必须吃掉，否则事件会漏到底下的拖动层
        val down = awaitFirstDown(requireUnconsumed = false)
        down.consume()
        onStart()

        var accX = 0f
        var accY = 0f
        var pressed: Boolean
        do {
            val event = awaitPointerEvent()
            // 只取第一根手指：只有一个把手，多指同时落在同一个把手上的情况不该出现，
            // 真出现也只认第一根，避免两指位移叠加成两倍速。
            val change = event.changes.firstOrNull()
            if (change != null) {
                val d = change.positionChange()
                if (d.x != 0f || d.y != 0f) {
                    accX += d.x
                    accY += d.y
                    onDelta(accX, accY)
                }
                // 无论有没有动都消费：这次手势归把手所有，下面那层一个像素都不许拿
                change.consume()
            }
            pressed = event.changes.any { it.pressed }
        } while (pressed)

        onEnd()
    }
}

/**
 * 吸附网格：把「松手会落到哪」画成可见的刻度（2026-11-29 新增，同日重做）。
 *
 * **为什么不画成满屏格线**（使用者反馈「格子与背景格子重合不好分辨」）：
 * 表盘本来就有底纹（`ClockBackdrop`：32dp 一格的暗网格），再加一层 91×45px 的吸附格线，
 * 两套互不整除的网格叠在一起，屏幕上就是一片密密麻麻的乱纹 —— 既看不清哪条是吸附线，
 * 也分不清哪些是背景装饰。上一版就是这么画失败的。
 *
 * **现在改成「边尺 + 十字准星」**：
 * 1. 只在可用区域的**四条边**上画短刻度条（像尺子），不在画面上铺满线条；
 * 2. 每条刻度用**实心短条**（而不是 1px 细线），长度 8dp、颜色用 `accent`，
 *    与背景那种极暗的 `line` 网格一眼就能分开；
 * 3. 拖动 / 缩放某个模块时，额外画两条**贯穿的虚线**标出它当前对齐的格线位置；
 * 4. 静止时不画十字准星，只留边尺 —— 画面始终干净。
 *
 * 位置全部来自 `ClockEditLogic.gridColumns()` / `gridRows()`，与吸附共用同一个 GRID_STEPS。
 *
 * @param guideX / guideY 需要画贯穿虚线的归一化坐标（null = 不画）。
 *   由调用方在拖动时传入「最近的那条格线」，于是用户能直接看到"我现在对齐到哪一格"。
 */
@Composable
private fun EditGridLines(
    areaWidthPx: Float,
    areaHeightPx: Float,
    tickColor: Color,
    guideColor: Color,
    guideX: Float? = null,
    guideY: Float? = null
) {
    val cols = remember { ClockEditLogic.gridColumns() }
    val rows = remember { ClockEditLogic.gridRows() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val barLong = 8.dp.toPx()      // 主刻度
                val barShort = 4.dp.toPx()     // 次刻度（每 4 格一条长的）
                val barThick = 2.dp.toPx()

                // ① 上 / 下两条边尺：横向每一格一条竖着的短条
                cols.forEachIndexed { i, fx ->
                    val x = fx * areaWidthPx
                    // 每 4 格（即 1/8 屏）加长一档，便于数格
                    val len = if ((i + 1) % 4 == 0) barLong else barShort
                    drawRect(tickColor, topLeft = Offset(x - barThick / 2f, 0f), size = Size(barThick, len))
                    drawRect(tickColor, topLeft = Offset(x - barThick / 2f, areaHeightPx - len), size = Size(barThick, len))
                }

                // ② 左 / 右两条边尺：纵向每一格一条横着的短条
                rows.forEachIndexed { i, fy ->
                    val y = fy * areaHeightPx
                    val len = if ((i + 1) % 4 == 0) barLong else barShort
                    drawRect(tickColor, topLeft = Offset(0f, y - barThick / 2f), size = Size(len, barThick))
                    drawRect(tickColor, topLeft = Offset(areaWidthPx - len, y - barThick / 2f), size = Size(len, barThick))
                }

                // ③ 当前对齐的格线：贯穿全屏的虚线（只在拖动 / 缩放时出现）
                val dash = 6.dp.toPx()
                guideX?.let { fx ->
                    val x = fx * areaWidthPx
                    var yy = 0f
                    while (yy < areaHeightPx) {
                        drawRect(guideColor, topLeft = Offset(x - 1f, yy), size = Size(2f, (yy + dash).coerceAtMost(areaHeightPx) - yy))
                        yy += dash * 2f
                    }
                }
                guideY?.let { fy ->
                    val y = fy * areaHeightPx
                    var xx = 0f
                    while (xx < areaWidthPx) {
                        drawRect(guideColor, topLeft = Offset(xx, y - 1f), size = Size((xx + dash).coerceAtMost(areaWidthPx) - xx, 2f))
                        xx += dash * 2f
                    }
                }
            }
    )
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
 * 吸附刻度（边尺）的不透明度：60%。
 *
 * 为什么从 28% 提上来、并且换成 accent 色（使用者反馈「格子与背景格子重合不好分辨」）：
 * 底纹是 line 色 55% 的 32dp 网格；如果吸附刻度也用 line 色，两者在深底上几乎同亮度，
 * 屏幕上就是一片分不清来源的乱纹。换成 accent（青色）后一眼可辨，60% 又不盖过内容。
 */
private const val GRID_TICK_ALPHA = 0.60f

/**
 * 十字准星（贯穿虚线）的不透明度：50%。
 *
 * 比边尺（60%）略淡：它是辅助参考线，不该比刻度更抢眼。
 */
private const val GRID_GUIDE_ALPHA = 0.50f

/**
 * 拖动虚影的不透明度：45%。
 *
 * 比网格线（28%）明显，因为它是"我刚才在哪"的唯一线索；
 * 又不像实线框（模块框 100%）那样抢注意力，一眼能分出哪个是当前的、哪个是原位的。
 */
private const val EDIT_GHOST_ALPHA = 0.45f

/**
 * 选中框的线宽：2dp（2026-11-30 新增）。
 *
 * 比普通编辑框（1dp `line` 色）粗一倍、并且用 `accent`，所以在满屏 1dp 细框里
 * 一眼就能认出「现在选中的是这一个」。再粗就会盖住模块自己的内容。
 */
private val SELECTED_BORDER_DP = 2.dp

/**
 * 判定为「轻点」的最大累计位移：10dp。
 *
 * 与「样式」按钮的 12dp 分开写：模块热区的判定更严格一点，因为选中会改变画面
 * （多出一圈框 + 一个按钮），误触的代价比「按钮没点开」大。10dp 在 560dpi 上是 35px，
 * 手指按下去不动时自然抖动通常只有几 px，够用且不会把「想拖 1px」误判成点击。
 */
private val TAP_SLOP_PX = 10.dp

/**
 * 「样式」小按钮的底色不透明度：85%。
 *
 * 比工具条（72%）更实一点：它只有 56×20dp，压在表盘内容上时若太透会看不清字；
 * 85% 既能让背景透出一点点（看得出是「浮在上面的一层」），又保证 caption 字号的
 * 「样式」两个字在深底上清楚。
 */
private const val STYLE_BUTTON_BG_ALPHA = 0.85f

/** 虚影虚线的每段长度（px）：约 8dp 一短划。 */
private const val EDIT_GHOST_DASH_PX = 28f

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
 * 编辑态的操作条（2026-11-29 重做：**不再横贯整屏、不再遮挡表盘**）。
 *
 * 上一版的问题（使用者反馈「编辑模式的提示框遮挡画面」）：
 * 它是一条满宽、90% 不透明、还带一段说明文字的横条，压在画面最上沿 ——
 * 而表盘的日期 / 秒线 / 状态三个模块恰好都在顶部，等于把要编辑的东西盖住了。
 *
 * 这一版的三条改法：
 * 1. **只占右侧一小块**（`wrapContentWidth` + 右对齐），把左侧的日期 / 状态让出来；
 * 2. **不再放说明文字**，只留三个按钮（预设 / 取消 / 保存）——
 *    说明文字在首次进入时用一次 Toast 说清就够了，不该常驻挡住画面；
 * 3. **底色降到 72%**，透出一点表盘，视觉上更像一层浮在画面上的工具条。
 *
 * 2026-11-29 第三次调整：整条可拖动（使用者反馈「编辑模式菜单栏需要可移动」）。
 *
 * 为什么必须能拖：时钟页是沉浸式全屏，屏幕不同方向上哪块地方是空的完全取决于
 * 当前布局 —— 用户可能把模块挪到了右上角，那时工具条正好压在自己要编辑的东西上。
 * 固定位置永远会挡到某一种布局，所以让它跟着手指走。
 *
 * 实现口径：
 * 1. 拖动的是整条工具条的偏移量（dx / dy，跟着手指累计），不是绝对坐标；
 * 2. 偏移量按可用区域钳制，拖不出屏幕；
 * 3. 只在不落在按钮上的位置起拖（按钮自己优先响应点击，不会被拖走）；
 * 4. 位置在一次编辑会话内保留，退出编辑后回到默认位置（不写盘、不新增设置项）。
 *
 * @param onAdd 90JL10：点「＋ 添加」：打开模块池面板（列出 7 种模块，点一行加一个）
 * @param onPreset 点「预设」：打开预设面板（套用 / 另存为 / 删除）
 * @param onSave 点「保存」：写盘退出编辑
 * @param onCancel 点「取消」：丢弃草稿退出编辑
 */
@Composable
internal fun ClockEditHintBar(
    onAdd: () -> Unit,
    onPreset: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    // 时钟页是沉浸式的（系统栏被隐藏），但 inset 依然有效，用它避开刘海 / 挖孔。
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues()

    // 拖动偏移量（px）。remember 住，所以一次编辑会话内位置不丢；
    // 退出编辑后本 Composable 离开组合，下次进来回到默认位置。
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(statusBarPadding)
            // 右侧留出呼吸位；左侧**不铺底色**，让状态与日期露出来
            .padding(horizontal = Tokens.Space.md, vertical = Tokens.Space.sm),
        contentAlignment = Alignment.TopEnd
    ) {
        // 可用区域尺寸，用来把偏移量钳在屏幕内
        val areaWpx = with(density) { maxWidth.toPx() }
        val areaHpx = with(density) { maxHeight.toPx() }

        Row(
            modifier = Modifier
                // 只包住按钮本身：wrapContentWidth 让这条工具条尽可能窄
                .wrapContentWidth()
                // 拖动偏移：先把工具条摆在右上角，再叠加用户拖出来的位移
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                // 拖动条本身：手指落在按钮上时按钮优先响应，其余位置可以拖着走
                .pointerInput(areaWpx, areaHpx) {
                    // **必须按下就 consume**，不能用 detectDragGestures：
                    // 那个要等手指移动超过 touchSlop 才开始消费，而这段时间里
                    // 事件会先落到下面编辑层的拖动热区上 —— 实测表现就是
                    // 「想拖菜单栏，结果把表盘模块拖走了、菜单栏纹丝不动」。
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        var pressed: Boolean
                        do {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull()
                            if (change != null) {
                                val d = change.positionChange()
                                if (d.x != 0f || d.y != 0f) {
                                    // 钳制：偏移量不许把工具条拖出可用区域。
                                    // 上限取 0（只能往左 / 上拖），下限取负的区域尺寸。
                                    offsetX = (offsetX + d.x).coerceIn(-areaWpx, 0f)
                                    offsetY = (offsetY + d.y).coerceIn(-areaHpx, 0f)
                                }
                                change.consume()
                            }
                            pressed = event.changes.any { it.pressed }
                        } while (pressed)
                    }
                }
                .background(
                    color = t.page.copy(alpha = HINT_BAR_BG_ALPHA),
                    shape = RoundedCornerShape(Tokens.Radius.sm)
                )
                .border(
                    width = 1.dp,
                    color = t.line,
                    shape = RoundedCornerShape(Tokens.Radius.sm)
                )
                .padding(horizontal = Tokens.Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            // 90JL10：第一个按钮是「＋ 添加」—— 摆在最左是因为它是进入编辑后
            // 最常用的入口（拖 / 缩 / 换样式都是对"已有模块"的操作，加减模块才是新能力）。
            // 用 accent 色，与右侧的「保存」同色，一眼能看出这两个是"改数据"的动作。
            TextButton(onClick = onAdd, contentPadding = HINT_BUTTON_PADDING) {
                Text(
                    text = stringResource(R.string.clock_edit_add),
                    color = t.accent,
                    fontSize = Tokens.Font.body
                )
            }
            TextButton(onClick = onPreset, contentPadding = HINT_BUTTON_PADDING) {
                Text(
                    text = stringResource(R.string.clock_edit_preset),
                    color = t.inkSecondary,
                    fontSize = Tokens.Font.body
                )
            }
            TextButton(onClick = onCancel, contentPadding = HINT_BUTTON_PADDING) {
                Text(
                    text = stringResource(R.string.clock_edit_cancel),
                    color = t.inkSecondary,
                    fontSize = Tokens.Font.body
                )
            }
            TextButton(onClick = onSave, contentPadding = HINT_BUTTON_PADDING) {
                Text(
                    text = stringResource(R.string.clock_edit_save),
                    color = t.accent,
                    fontSize = Tokens.Font.body
                )
            }
        }
    }
}

/**
 * 操作条按钮的内边距：比 Material 默认值小一圈。
 *
 * 默认 TextButton 左右各 24dp，三个按钮加起来能占掉大半个屏幕宽度，
 * 那正是"遮挡画面"的来源之一。收到 12dp 后整条工具条只有约 240dp 宽。
 */
private val HINT_BUTTON_PADDING = PaddingValues(horizontal = Tokens.Space.sm)

/** 编辑态是否已经提示过「怎么用」（进程内只提示一次，避免每次进编辑都弹）。 */
private var hintToastShown: Boolean = false

/**
 * 首次进入编辑态时用 Toast 说一次操作方式（替代原来常驻的说明文字）。
 *
 * 为什么用 Toast 而不是常驻文字：说明文字只在**第一次**有用，
 * 之后它每一帧都在挡着表盘 —— 这正是使用者反馈的「提示框遮挡画面」。
 * Toast 不占布局、几秒后自己消失，信息传达到了，画面也保住了。
 *
 * @return true = 这次调用把提示弹出来了（调用方不用再做什么）
 */
internal fun showEditHintOnce(context: android.content.Context) {
    if (hintToastShown) return
    hintToastShown = true
    android.widget.Toast.makeText(
        context,
        context.getString(R.string.clock_edit_hint),
        android.widget.Toast.LENGTH_LONG
    ).show()
}
/**
 * 工具条底色透明度：72%（2026-11-29 从 90% 降下来）。
 *
 * 上一版 90% 几乎是一块实心板子，压在表盘上很抢眼。72% 仍能保证按钮文字
 * （inkSecondary / accent）在深底上的对比度，同时透出一点底下的画面，
 * 让人一眼看出"这是一层浮在表盘上的工具条"，而不是画面的一部分。
 */
private const val HINT_BAR_BG_ALPHA = 0.72f
