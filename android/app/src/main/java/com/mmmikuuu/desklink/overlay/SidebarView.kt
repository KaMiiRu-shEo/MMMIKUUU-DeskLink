package com.mmmikuuu.desklink.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeState
import com.mmmikuuu.desklink.mode.UiMode
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.util.Dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 小条宽度（dp）：12dp 很窄，不会挡住下面的按钮。 */
private const val STRIP_WIDTH_DP = 12

/** 小条高度（dp）：竖着的一条，方便按住上下拖。 */
private const val STRIP_HEIGHT_DP = 96

/** 小条背景不透明度：0.35，远低于 Android 12+ 的 0.8 遮挡上限（F-05）。 */
private const val STRIP_ALPHA = 0.35f

/** 旋转后补一次重排的延迟（毫秒）：等系统栏 insets 稳定，避免把导航栏当成可用区域。 */
private const val RELAYOUT_SETTLE_MS = 400L

/** 长按进入挪位置模式时的放大比例（任务 90G 收尾拍板：1.06 倍）。 */
private const val LONG_PRESS_SCALE = 1.06f

/** 放大 / 恢复原大小的动画时长（毫秒）；只是手感反馈，不参与任何阈值判定。 */
private const val LONG_PRESS_SCALE_MS = 120

/** 日志 tag：adb logcat -s SidebarView。 */
private const val TAG = "SidebarView"

/**
 * 小条手势的纯逻辑（任务 90G）。
 *
 * 三条路径与三个阈值：
 * 1. **长按挪位置**：按住满 [LONG_PRESS_MS] 毫秒后进入拖动模式；
 * 2. **快速拖出面板**：没等长按就开始拖，累计位移 ≥ [PANEL_PULL_DP] dp 时抬手弹面板；
 * 3. **轻点**：累计位移 < [TAP_SLOP_DP] dp（触摸阈值）时抬手，仍按老行为弹面板。
 *
 * 为什么把判定抽成纯函数：长按时长与 24dp 都是验收里要卡的硬指标，
 * 放在 View 的事件循环里只能靠真机手感验；抽出来之后 JVM 单测能直接锁住
 * 「399ms 不算长按 / 400ms 算」「23.9dp 不弹 / 24.1dp 弹」「轻点仍弹面板」。
 *
 * 口径说明（任务书两处文字互相矛盾，这里按**单测与 §四验收**的口径实现）：
 * 快速拖动在 [TAP_SLOP_DP] 与 [PANEL_PULL_DP] 之间松手 → 什么都不做；
 * 任务书 §一.1 那句「未超过 24dp 松手仍按轻点处理」如果按字面实现，
 * 23.9dp 就会弹面板，与 §一.4 的「23.9 不弹 / 24.1 弹」冲突。
 * 本实现选择后者，并在 90G 报告与收尾决策里请人工拍板。
 */
internal object SidebarGestureLogic {

    /** 长按判定阈值（毫秒）：按住满 400ms 才进入「挪位置」模式。 */
    const val LONG_PRESS_MS: Long = 400L

    /** 拖拽弹出面板的位移阈值（dp）：抬手时累计位移达到 24dp 才算「拖出」。 */
    const val PANEL_PULL_DP: Float = 24f

    /** 轻点判定阈值（dp）：按下到抬起的累计位移小于 8dp 算轻点（约等于系统触摸阈值）。 */
    const val TAP_SLOP_DP: Float = 8f

    /** 正在走哪条路径。 */
    enum class Mode {
        /** 还没决定：手指还按着，既没满长按也没拖出触摸阈值。 */
        UNDECIDED,

        /** 轻点（抬手时才确定）。 */
        TAP,

        /** 没等长按就开始拖：只可能在抬手时弹面板，不移动小条。 */
        QUICK_DRAG,

        /** 长按后拖动：移动小条，抬手落盘。 */
        LONG_PRESS
    }

    /** 抬手后要执行的动作；View 层只做 switch，不再自己判断阈值。 */
    enum class ReleaseAction {
        /** 轻点 → 弹面板（老行为）。 */
        OPEN_PANEL_TAP,

        /** 快速拖出 ≥ 24dp → 弹面板（面板从这一侧飞入）。 */
        OPEN_PANEL_PULL,

        /** 长按拖动结束 → 落盘小条位置。 */
        MOVE_END,

        /** 快速拖动但没到 24dp → 本次不弹面板。 */
        NOTHING
    }

    /** 按住时长是否已经达到长按阈值（含边界：正好 400ms 算长按）。 */
    fun isLongPressHeld(elapsedMs: Long): Boolean = elapsedMs >= LONG_PRESS_MS

    /** 累计位移是否达到「拖出面板」阈值（含边界：正好 24dp 算拖出）。 */
    fun isPanelPull(accumulatedDp: Float): Boolean = accumulatedDp >= PANEL_PULL_DP

    /** 累计位移是否还在轻点阈值内。 */
    fun isTap(accumulatedDp: Float): Boolean = accumulatedDp < TAP_SLOP_DP

    /**
     * 手势进行中：按「时长优先、位移其次」决定是否锁定某条路径。
     *
     * 时长优先与系统长按语义一致：手指按住 400ms 才动，应该进挪位置模式，
     * 而不是被第一帧的位移抢成快速拖动。
     * 一旦锁定就不允许再换路径（View 层只在 UNDECIDED 时调用本函数）。
     */
    fun resolveMode(elapsedMs: Long, accumulatedDp: Float): Mode = when {
        isLongPressHeld(elapsedMs) -> Mode.LONG_PRESS
        accumulatedDp >= TAP_SLOP_DP -> Mode.QUICK_DRAG
        else -> Mode.UNDECIDED
    }

    /** 抬手时对「还没锁定」的手势补一次判定：够 400ms 算长按，否则算轻点。 */
    fun resolveOnRelease(accumulatedDp: Float, elapsedMs: Long): Mode = when {
        isLongPressHeld(elapsedMs) -> Mode.LONG_PRESS
        isTap(accumulatedDp) -> Mode.TAP
        else -> Mode.QUICK_DRAG
    }

    /** 抬手后的动作：所有「弹面板 / 落盘 / 不做事」的判断都集中在这里。 */
    fun releaseAction(mode: Mode, accumulatedDp: Float): ReleaseAction = when (mode) {
        Mode.TAP -> ReleaseAction.OPEN_PANEL_TAP
        Mode.QUICK_DRAG -> if (isPanelPull(accumulatedDp)) {
            ReleaseAction.OPEN_PANEL_PULL
        } else {
            ReleaseAction.NOTHING
        }
        Mode.LONG_PRESS -> ReleaseAction.MOVE_END
        Mode.UNDECIDED -> ReleaseAction.NOTHING
    }
}

/**
 * 安全区（px）：屏幕去掉状态栏、导航栏、刘海之后能安全摆放小条的区域。
 *
 * 用 FLAG_LAYOUT_IN_SCREEN 之后，窗口坐标就是「整屏坐标」，
 * 所以这里的值可以直接当窗口的 x/y 用。
 */
internal data class SidebarSafeArea(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/**
 * 第一个悬浮窗消费者：右侧边缘的半透明小条（任务 09）。
 *
 * 行为（任务 90G 把两条手势彻底分开）：
 * - 贴右边缘、垂直居中起步；宽 12dp、不透明度 0.35；
 * - **长按 400ms 后上下拖** → 移动小条（进入拖动时小条放大到 1.06 倍作为反馈）；
 *   横向不动、不越安全区、不进状态栏与导航栏；
 * - 拖动时每帧最多算一次位置（Choreographer 帧回调里合并），只改 params.y 再 updateViewLayout；
 * - 松手才写一次位置，dp 存储，横竖屏各存一份（OverlayInstance.portrait / landscape 的 y）；
 * - **没等长按就快速拖出 ≥ 24dp** → 松手弹面板（面板从小条所在的边飞入）；
 * - **轻点**（位移 < 8dp）→ 弹面板，保持任务 10 的老行为；
 * - 快速拖动但没到 24dp → 本次什么都不做（按任务书单测口径：23.9dp 不弹）；
 * - 旋转后按新方向重算并钳回合法范围。
 *
 * 明确**不做**：四角手柄、吸附参考线、网格吸附、双击缩放（这些是任务 14 的预留骨架）。
 */
class SidebarView(
    private val appContext: Context,
    private val settingsStore: SettingsStore,
    /**
     * 点一下小条要做的事（任务 10：弹出悬浮控制面板）。
     *
     * 默认 null：任务 09 的泄漏自检（OverlaySelfTest）只关心 show/hide，
     * 不需要点击行为，所以那边仍然是两参数构造。
     */
    private val onTap: (() -> Unit)? = null,

    /**
     * 快速拖出（≥ 24dp）松手要做的事（任务 90G）。
     *
     * 与 [onTap] 一样都是「弹面板」，分开是为了日志能区分两条入口；
     * 没传时退回 [onTap]，保证只关心「弹面板」的调用方不用改。
     */
    private val onPullOut: (() -> Unit)? = null
) : OverlayContent {

    /** 宿主加进 WindowManager 的那个视图；拖动时改它的 layoutParams。 */
    private var composeView: ComposeView? = null

    /** 帧回调：拖动位置合并到每帧最多一次。 */
    private var choreographer: Choreographer? = null

    private var safeArea = SidebarSafeArea(0, 0, 0, 0)

    /**
     * 当前方向。
     *
     * 必须在构造时就按真实配置初始化：windowParams() 会先于 onCreate() 被调用
     * （宿主还没建视图就要先算初始位置），如果那时还写死 true，
     * 横屏启动就会去读竖屏的保存值。
     */
    private var portrait: Boolean =
        appContext.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

    /** 当前窗口的 y（px，整屏坐标），只在主线程读写。 */
    private var currentYPx = 0

    /** 本帧待处理的目标 y；null 表示这一帧没有待处理的移动。 */
    private var pendingYPx: Int? = null

    private var frameScheduled = false

    /**
     * 「按新安全区重排」是否已经排进下一帧。
     *
     * 旋转与系统栏 insets 变化会连续来好几个回调；这里合并成一次，
     * 也避免在 inset 分发过程中直接 updateViewLayout 造成递归布局。
     */
    private var geometryRecomputePosted = false

    /**
     * 已经排队等待写回磁盘的 y（dp，当前方向）；null 表示没有待写值。
     *
     * 用途：inset 连续变化时可能多次触发「钳回后写回」，但同一个值只该写一次盘。
     */
    private var pendingWriteBackDp: Int? = null

    /** 正在写「钳制结果」的协程；开始拖动时取消，避免旧值后写覆盖用户刚拖的位置。 */
    private var writeBackJob: Job? = null

    /** 本次拖动开始时的窗口 y（px）。 */
    private var dragStartYPx = 0

    /** 本次拖动累计的位移（px，浮点，避免低密度屏上丢精度）。 */
    private var dragAccumulatedPx = 0f

    /** 写位置用的协程作用域，onDestroy 时整体取消。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        flushPendingMove()
    }

    // ------------------------------------------------------------------
    // OverlayContent
    // ------------------------------------------------------------------

    /**
     * 建内容视图。此时视图还没 attach，宿主会在 attach 之前补三个 owner。
     */
    override fun onCreate(ctx: Context): ComposeView {
        // 任务 90G：这里**不再**从 ctx（Application）取 WindowManager。
        // 拖动时的 updateViewLayout 统一走 OverlayHost（它用的是加窗口的那个窗口上下文），
        // 避免 Android 12+ 的 IncorrectContextUseViolation。
        choreographer = Choreographer.getInstance()
        // 方向仍从 applicationContext 读（与 90B 一致）；ctx 是窗口上下文，只用来建视图
        portrait = appContext.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        safeArea = readSafeArea()

        val view = ComposeView(ctx)
        // 任务 90B：系统栏显隐、手势条切换、刘海变化都会回调这里。
        // 只安排一次「下一帧重排」，不在这里直接改窗口参数（否则会在 inset 分发过程中再次触发布局）。
        view.setOnApplyWindowInsetsListener { v, insets ->
            requestGeometryRecompute(v, "窗口 insets 变化")
            insets
        }
        view.setContent {
            SidebarStrip(
                onMoveStart = { handleDragStart() },
                onMove = { dragAmountPx -> handleDrag(dragAmountPx) },
                onMoveEnd = { handleDragEnd() },
                onMoveCancel = { handleDragCancel() },
                onTap = {
                    // 推迟到下一帧再回调：弹面板会先把小条自己隐藏（removeView），
                    // 不能在自家指针事件的分发过程中拆掉自己的窗口
                    composeView?.post { onTap?.invoke() }
                },
                onPullOut = {
                    // 拖出与轻点走同一个出口；没单独接 onPullOut 的调用方（自检）退回 onTap
                    composeView?.post { (onPullOut ?: onTap)?.invoke() }
                }
            )
        }
        composeView = view

        // addView 之后 layoutParams 才是窗口参数，而且此时才拿得到「这个窗口真实的 insets」。
        // 很多 ROM（含本机 HyperOS）在旋转瞬间用 WindowMetrics 读到的 bounds / insets 还是旧方向的，
        // 所以这里用 OverlayGeometryHelper 的窗口版安全区（唯一入口）重新校准一次，再把位置钳回合法范围。
        view.post {
            val lp = view.layoutParams as? WindowManager.LayoutParams
            if (lp != null) {
                currentYPx = lp.y
            }
            recomputeGeometry(view, "attach 后校准")
        }
        return view
    }

    /**
     * 横竖屏切换：按新方向重新取「这个方向保存过的 y」，钳进新的安全区。
     *
     * 配置回调触发时系统窗口指标可能还停在旧方向，所以放到下一帧再算，
     * 避免拿旧安全区把小条顶进状态栏或导航栏。
     */
    override fun onOrientationChanged(portrait: Boolean) {
        this.portrait = portrait
        // 方向变了，待写回的旧方向值作废（否则可能把竖屏的钳制结果写进横屏槽位）
        writeBackJob?.cancel()
        writeBackJob = null
        pendingWriteBackDp = null
        val view = composeView ?: return
        // 先按当前能读到的值排一次，避免这一帧停在越界位置
        requestGeometryRecompute(view, "屏幕方向变化 portrait=$portrait")
        // 旋转瞬间系统栏 insets 可能还没稳定（实测会短暂变成 0 或停在旧方向），400ms 后再校一次
        view.postDelayed({
            if (composeView === view) {
                recomputeGeometry(view, "方向变化 400ms 后校正")
            }
        }, RELAYOUT_SETTLE_MS)
    }

    /**
     * 安排一次「按当前安全区重排」，同一帧内多个 insets / 配置回调只算一次。
     *
     * 必须 post 到下一帧：inset 分发过程中直接 updateViewLayout 可能再次触发 insets，
     * 形成递归布局；post 之后回调已经结束，改窗口参数是安全的。
     */
    private fun requestGeometryRecompute(view: View, reason: String) {
        if (geometryRecomputePosted) return
        geometryRecomputePosted = true
        view.post {
            geometryRecomputePosted = false
            if (composeView === view) {
                recomputeGeometry(view, reason)
            }
        }
    }

    /**
     * 按当前方向重排小条：重新取安全区 → 取**当前方向**槽位保存的 y → 钳制 → 更新窗口。
     *
     * 任务 90B 的两条关键语义：
     * 1. 读取和写回都用**当前方向**的槽位（portrait / landscape 各一份），绝不拿竖屏的值去横屏用；
     * 2. y 超出当前方向安全区时钳回边界，并把钳制后的值写回**当前方向**的槽位，
     *    这样下次旋转回来不会又跳回一个越界值。
     */
    private fun recomputeGeometry(view: View, reason: String) {
        safeArea = readSafeArea(view)
        val height = stripHeightPx()
        val max = SidebarGeometry.maxY(safeArea.top, safeArea.bottom, height)
        val storedDp = SidebarGeometry.readStoredYDp(settingsStore.settings.value, portrait)
        val requestedPx = storedDp?.let { dp -> Dp.px(appContext, dp) }
        val y = SidebarGeometry.resolveY(requestedPx, safeArea.top, safeArea.bottom, height)
        applyWindowLayout(y)
        persistWriteBackIfNeeded(storedDp, y, reason)
        Log.i(
            TAG,
            "安全区重排（$reason）：portrait=$portrait 安全区=${safeArea.left}..${safeArea.right} / " +
                "${safeArea.top}..${safeArea.bottom} 小条 x=${SidebarGeometry.rightEdgeX(safeArea.right, Dp.px(appContext, STRIP_WIDTH_DP))} " +
                "y=$currentYPx（最大值 $max，保存值=${storedDp ?: "无，居中"}dp）"
        )
    }

    /** 窗口已被宿主移除，收尾协程与帧回调。 */
    override fun onDestroy() {
        choreographer?.removeFrameCallback(frameCallback)
        frameScheduled = false
        pendingYPx = null
        composeView = null
        scope.cancel()
    }

    // ------------------------------------------------------------------
    // 给宿主用的初始窗口参数
    // ------------------------------------------------------------------

    /**
     * 计算小条第一次出现时的窗口参数（px）。
     *
     * 位置来源：§6 的 OverlayInstance.portrait/landscape.y（dp）。
     * 从没保存过 → 垂直居中；保存过但换了方向/安全区变了 → 钳制到合法范围。
     */
    fun windowParams(): WindowParams {
        val area = readSafeArea()
        safeArea = area
        val width = Dp.px(appContext, STRIP_WIDTH_DP)
        val height = stripHeightPx()
        val storedDp = SidebarGeometry.readStoredYDp(settingsStore.settings.value, portrait)
        val requestedPx = storedDp?.let { dp -> Dp.px(appContext, dp) }
        val y = SidebarGeometry.resolveY(requestedPx, area.top, area.bottom, height)
        currentYPx = y
        Log.i(
            TAG,
            "小条初始位置：portrait=$portrait y=${y}px（保存值=${storedDp ?: "无，居中"}dp）" +
                " 安全区=${area.top}..${area.bottom}"
        )
        return WindowParams(
            widthPx = width,
            heightPx = height,
            xPx = SidebarGeometry.rightEdgeX(area.right, width),
            yPx = y,
            gravity = Gravity.TOP or Gravity.START,
            touchable = true
        )
    }

    // ------------------------------------------------------------------
    // 拖动
    // ------------------------------------------------------------------

    /** 按下：记下起点 y，并刷新一次安全区（状态栏可能刚显隐过）。 */
    private fun handleDragStart() {
        val lp = composeView?.layoutParams as? WindowManager.LayoutParams
        dragStartYPx = lp?.y ?: currentYPx
        dragAccumulatedPx = 0f
        safeArea = readSafeArea()
        // 用户开始拖了：取消尚未完成的「旋转后写回」，否则旧值可能晚一步落盘，把新位置盖掉
        writeBackJob?.cancel()
        writeBackJob = null
        pendingWriteBackDp = null
    }

    /**
     * 拖动中：只算目标 y，不直接改窗口。
     *
     * 真正的 updateViewLayout 交给 [requestMove] 合并到下一帧，
     * 所以一帧内来多少个 ACTION_MOVE 都只做一次位置计算与一次窗口更新。
     */
    private fun handleDrag(dragAmountPx: Float) {
        dragAccumulatedPx += dragAmountPx
        val height = stripHeightPx()
        val max = SidebarGeometry.maxY(safeArea.top, safeArea.bottom, height)
        val requested = (dragStartYPx + dragAccumulatedPx).roundToInt()
        val clamped = SidebarGeometry.clampY(requested, safeArea.top, max)
        // 顶到边界后不再让累计位移继续变大，否则往回拖要空拖一段才有反应
        dragAccumulatedPx = (clamped - dragStartYPx).toFloat()
        requestMove(clamped)
    }

    /** 松手：把当前 y 写回 SettingsStore（只写一次）。 */
    private fun handleDragEnd() {
        persistCurrentPosition("拖动结束")
    }

    /** 手势被打断：位置已经变了，也按当前值落盘，保证「看到的」和「存下的」一致。 */
    private fun handleDragCancel() {
        persistCurrentPosition("拖动被打断")
    }

    /**
     * 请求把窗口移到 y（px）。
     *
     * 同一帧内多次请求只保留最后一次，帧回调里才真正 updateViewLayout。
     */
    private fun requestMove(yPx: Int) {
        pendingYPx = yPx
        if (frameScheduled) return
        val choreographer = choreographer
        if (choreographer == null) {
            // 极端情况（Choreographer 取不到）：直接算一次，保证还能拖
            applyWindowLayout(yPx)
            return
        }
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    /** 帧回调：处理本帧最后一次拖动请求。 */
    private fun flushPendingMove() {
        val y = pendingYPx ?: return
        pendingYPx = null
        applyWindowLayout(y)
    }

    /**
     * 真正改窗口：只动 layoutParams 的宽高与 x/y，再 updateViewLayout。
     *
     * 不重建视图、不重新 addView（拖动一顿一顿的常见原因就是那样写）。
     */
    private fun applyWindowLayout(requestedY: Int) {
        val view = composeView ?: return
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return

        val width = Dp.px(appContext, STRIP_WIDTH_DP)
        val height = stripHeightPx()
        val max = SidebarGeometry.maxY(safeArea.top, safeArea.bottom, height)
        val y = SidebarGeometry.clampY(requestedY, safeArea.top, max)

        lp.width = width
        lp.height = height
        lp.x = SidebarGeometry.rightEdgeX(safeArea.right, width)
        lp.y = y
        lp.gravity = Gravity.TOP or Gravity.START
        // 任务 90G：updateViewLayout 交给宿主。宿主用的 WindowManager 是加窗口的那一个
        // （由窗口上下文创建），内容层不再从 Application 上下文取 WindowManager。
        val updated = OverlayHost.get(appContext).updateViewLayout(SidebarGeometry.INSTANCE_ID, lp)
        if (!updated) {
            Log.w(TAG, "更新小条位置失败：窗口已不存在或不在主线程，本次忽略")
            return
        }
        currentYPx = y
    }

    /**
     * 把当前 y 写进 SettingsStore（dp、当前方向、只写这一次）。
     */
    private fun persistCurrentPosition(reason: String) {
        val yPx = currentYPx
        val yDp = Dp.toDp(appContext, yPx)
        val portraitSnapshot = portrait
        scope.launch {
            val updated = SidebarGeometry.withStoredYDp(
                settings = settingsStore.settings.value,
                portrait = portraitSnapshot,
                yDp = yDp
            )
            val saved = settingsStore.save(updated)
            Log.i(
                TAG,
                "小条位置已保存（$reason）：portrait=$portraitSnapshot y=${yDp}dp，" +
                    "写入${if (saved) "成功" else "失败"}"
            )
        }
    }

    /**
     * 安全区变化把 y 钳回边界后，把结果写回**当前方向**的槽位（任务 90B）。
     *
     * 只写「本来有保存值、且钳制后变了」的情况：
     * - 从没拖过（storedDp=null）：保持 null，下次显示仍按新安全区居中；
     * - 没越界：不写盘，避免系统栏每显隐一次就写一次 DataStore。
     */
    private fun persistWriteBackIfNeeded(storedDp: Int?, resolvedYPx: Int, reason: String) {
        val resolvedDp = Dp.toDp(appContext, resolvedYPx)
        val writeBackDp = SidebarGeometry.writeBackYDp(storedDp, resolvedDp) ?: return
        if (pendingWriteBackDp == writeBackDp) {
            Log.d(TAG, "钳制结果 ${writeBackDp}dp 已在写盘队列里，本次不重复写")
            return
        }
        pendingWriteBackDp = writeBackDp
        val portraitSnapshot = portrait
        // 上一次写回还没结束就取消它：只保留最新一次，避免旧值后写覆盖
        writeBackJob?.cancel()
        writeBackJob = scope.launch {
            val updated = SidebarGeometry.withStoredYDp(
                settings = settingsStore.settings.value,
                portrait = portraitSnapshot,
                yDp = writeBackDp
            )
            val saved = settingsStore.save(updated)
            if (pendingWriteBackDp == writeBackDp) pendingWriteBackDp = null
            Log.i(
                TAG,
                "安全区变化后写回当前方向：portrait=$portraitSnapshot ${storedDp}dp → ${writeBackDp}dp" +
                    "（$reason），写入${if (saved) "成功" else "失败"}"
            )
        }
    }

    // ------------------------------------------------------------------
    // 几何
    // ------------------------------------------------------------------

    /** 小条高度（px）：不超过安全区高度，横屏时也不会顶出屏幕。 */
    private fun stripHeightPx(): Int {
        val wanted = Dp.px(appContext, STRIP_HEIGHT_DP)
        val available = (safeArea.bottom - safeArea.top).coerceAtLeast(1)
        return wanted.coerceAtMost(available)
    }

    /**
     * 读安全区（窗口还没 attach 时用）。
     *
     * **任务 16 / 90B 去重**：这里原来自己写了一遍 WindowMetrics + displayMetrics 兜底，
     * 与 OverlayGeometryHelper.safeAreaPx 是两份实现；后来又在 SidebarView 留了一份
     * mergeSafeArea + readSafeAreaFromWindow。现在两种读法都收进 OverlayGeometryHelper，
     * 小条只负责把 Rect 换成自己的 SidebarSafeArea（单位仍是 px，语义完全不变）。
     */
    private fun readSafeArea(): SidebarSafeArea {
        // 传当前方向：旋转瞬间 WindowMetrics 可能还是旧方向，helper 会先摆正再返回
        return toSidebarSafeArea(OverlayGeometryHelper.safeAreaPx(appContext, portrait))
    }

    /**
     * 读「已经 attach 的窗口」在当前方向下的安全区。
     *
     * 算法（含方向校正与两路取保守边）全在 OverlayGeometryHelper.safeAreaPx(context, view, portrait)，
     * 本方法只做类型转换；这里传 [portrait] 而不是让 helper 自己读配置，
     * 是为了避开旋转瞬间 applicationContext 配置滞后的坑。
     */
    private fun readSafeArea(view: View): SidebarSafeArea {
        return toSidebarSafeArea(
            OverlayGeometryHelper.safeAreaPx(appContext, view, portrait)
        )
    }

    /** Rect → SidebarSafeArea（同一个东西的两种类型，纯转换）。 */
    private fun toSidebarSafeArea(area: Rect): SidebarSafeArea {
        return SidebarSafeArea(
            left = area.left,
            top = area.top,
            right = area.right,
            bottom = area.bottom
        )
    }
}

/**
 * 侧边小条的“入口”：让服务/界面用一行代码就能显示它。
 *
 * 这里不做任何窗口操作，只负责准备内容与参数，真正的 addView/removeView 全在 [OverlayHost]。
 *
 * 注意（硬性要求 1）：调用 [show] 的地方必须处于前台
 * （前台服务上下文，或 Activity 在前台），**不要**在 BroadcastReceiver 里调。
 */
object SidebarOverlay {

    /** 侧边小条的业务 id，同时也是 §6 里 OverlayInstance 的 id。 */
    val ID: String = SidebarGeometry.INSTANCE_ID

    /**
     * 显示（或重新显示）侧边小条。
     *
     * 任务 90B 起多了两道判断：
     * 1. 第一次调用时绑定状态机（**只读**）；之后「PANEL 隐藏、离开 PANEL 显示」由订阅负责；
     * 2. 当前是 [UiMode.PANEL] 时直接保持隐藏：用户已经在主面板里了，再放一条小条没有意义。
     *
     * 重复调用仍是安全的：宿主对同 id 是「先隐后显」，可用于把窗口压回最上层
     * （任务 09 的 Live2D 场景，CoreService.keepSidebarOnTop 依赖这个行为）。
     *
     * 面板显示期间调用会被忽略（面板收起后会自动把小条放回来），
     * 否则 CoreService 的「进桌搭后把小条压回最上层」会在面板打开时把小条也拉到面板上面。
     */
    fun show(context: Context) {
        val appContext = context.applicationContext
        // 先确保显隐订阅已经挂上：冷启动时 CoreService 只调一次 show，这里就是唯一挂载点
        SidebarVisibilityBinding.bind(appContext)
        val mode = ModeController.get(appContext).uiMode
        if (mode == UiMode.PANEL) {
            // 主面板是「小条要打开的地方」本身：把可能残留的窗口收掉，保持隐藏
            OverlayHost.get(appContext).hide(ID)
            Log.i(TAG, "当前是主面板（PANEL）：小条保持隐藏")
            return
        }
        showNow(appContext, "调用方 show")
    }

    /**
     * 状态机离开 PANEL 时由 [SidebarVisibilityBinding] 调用。
     *
     * 小条已经在显示时不重复 show：重复 show 对同 id 是先隐后显，会白重建一次窗口
     * （位置也要重新读盘）。真正需要「压到最上层」的是 CoreService.keepSidebarOnTop，
     * 它仍直接调用 [show]，行为不变。
     */
    internal fun showFromMode(appContext: Context, mode: UiMode) {
        if (OverlayHost.get(appContext).isShowing(ID)) {
            Log.i(TAG, "离开主面板（${mode.displayName}）：小条已在显示，本次不重建")
            return
        }
        showNow(appContext, "离开主面板（${mode.displayName}）")
    }

    /** 真正的建窗入口；只有 [show] 与 [showFromMode] 能到这里。 */
    private fun showNow(appContext: Context, reason: String) {
        if (FloatingPanelOverlay.isShowing(appContext)) {
            Log.i(TAG, "悬浮控制面板正在显示：本次不显示小条（收起面板时会自动恢复）")
            return
        }
        val host = OverlayHost.get(appContext)
        val store = SettingsStore.get(appContext)
        // 点小条 / 拖出小条 → 弹面板；面板收起时 FloatingPanelOverlay.hide 会再调回本方法恢复小条。
        // 两条入口都走同一个 show，只是 reason 不同，便于在 logcat 里区分（任务 90G）。
        val content = SidebarView(
            appContext = appContext,
            settingsStore = store,
            onTap = { FloatingPanelOverlay.show(appContext, "点侧边小条") },
            onPullOut = { FloatingPanelOverlay.show(appContext, "从侧边小条拖出") }
        )
        host.show(ID, content, content.windowParams())
        Log.i(TAG, "请求显示侧边小条：id=$ID（$reason）")
    }

    /** 隐藏侧边小条（服务停止、进主面板、或需要临时收起时调用）。 */
    fun hide(context: Context) {
        OverlayHost.get(context.applicationContext).hide(ID)
        Log.i(TAG, "请求隐藏侧边小条：id=$ID")
    }

    /** 侧边小条当前是否挂着窗口。 */
    fun isShowing(context: Context): Boolean {
        return OverlayHost.get(context.applicationContext).isShowing(ID)
    }

    /**
     * 主面板回到前台（任务 90C 追加，2026-11-19）。
     *
     * 90B 的显隐只看 `UiMode`：PANEL 隐藏、DESK/DESKTOP 显示。但主面板被 Home / 其他 App 顶走时
     * `UiMode` 仍然是 PANEL，小条就会一直隐藏——用户点完主面板的「桌面模式」还没切过去、
     * 或直接按 Home 离开时，就再也找不到小条入口。
     *
     * 现在补一条「主面板可见性」信号：
     * - 主面板可见：按原规则（PANEL 隐藏，DESK/DESKTOP 保持显示）；
     * - 主面板不可见（[onMainPanelHidden]）：无论 UiMode 是什么，都把入口小条放回来。
     *
     * 这条信号只影响「入口在不在」，不改 UiMode，也不改冻结。
     */
    fun onMainPanelVisible(context: Context) {
        val appContext = context.applicationContext
        val mode = ModeController.get(appContext).uiMode
        if (mode == UiMode.PANEL) {
            hide(appContext)
        } else {
            // 用 showFromMode：已在显示就跳过，避免主面板每次 onStart 都白重建一次小条
            showFromMode(appContext, mode)
        }
    }

    /**
     * 主面板离开前台（任务 90C 追加，2026-11-19）：把入口小条放回来。
     *
     * 直接走 [showNow]（绕过 [show] 的 PANEL 守卫）：主面板已经看不见了，
     * 即使状态机还停在 PANEL，用户也需要一个能重新打开面板的入口。
     * 悬浮面板正在显示时不抢（收起面板时它会自己把小条放回来）。
     */
    fun onMainPanelHidden(context: Context) {
        val appContext = context.applicationContext
        if (FloatingPanelOverlay.isShowing(appContext)) {
            Log.i(TAG, "主面板不可见：悬浮面板正在显示，本次不恢复小条")
            return
        }
        if (isShowing(appContext)) {
            Log.i(TAG, "主面板不可见：小条已在显示，本次不重建")
            return
        }
        showNow(appContext, "主面板不可见，恢复小条")
    }
}

/**
 * 小条显隐的宿主抽象（任务 90B）。
 *
 * 生产实现把两个方法接到 [SidebarOverlay] → [OverlayHost]；单测用假实现记录调用顺序。
 * 抽出来是为了让「PANEL 隐藏、非 PANEL 显示」这条策略能用 JVM 单测覆盖，
 * 不必启动 Android 或真的建窗口。
 */
internal interface SidebarVisibilityHost {
    /** 让小条出现。 */
    fun showSidebar()

    /** 让小条消失（交给 OverlayHost.hide，按固定顺序 disposeComposition → removeView）。 */
    fun hideSidebar()
}

/**
 * 小条显隐控制器（任务 90B）。
 *
 * 只读 [ModeState.uiMode]，规则只有一条：
 * - [UiMode.PANEL] → [SidebarVisibilityHost.hideSidebar]；
 * - [UiMode.DESK] / [UiMode.DESKTOP] → [SidebarVisibilityHost.showSidebar]。
 *
 * 用 distinctUntilChanged：状态里 busy / message / steps 的刷新不会反复触发 show/hide。
 * 它**不改** UiMode，也不碰冻结链路，只是状态的消费者。
 */
internal class SidebarVisibilityController(
    private val host: SidebarVisibilityHost,
    private val scope: CoroutineScope
) {

    private var job: Job? = null

    /** 订阅模式流；重复调用会先取消上一份订阅，保证只有一条。 */
    fun bind(state: StateFlow<ModeState>) {
        job?.cancel()
        job = scope.launch {
            state
                .map { it.uiMode }
                .distinctUntilChanged()
                .collect { mode -> apply(mode) }
        }
    }

    /** 停止订阅（服务停止时调用；窗口本身由调用方负责收）。 */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** 单条模式对应的动作；单测直接调用它也能验证策略。 */
    fun apply(mode: UiMode) {
        if (mode == UiMode.PANEL) {
            host.hideSidebar()
        } else {
            host.showSidebar()
        }
    }
}

/**
 * 生产环境的小条显隐绑定（任务 90B）。
 *
 * 为什么放在 overlay 层而不是 CoreService：任务 90B 的写入范围只到 overlay 四个文件，
 * 而 CoreService 已经有一条「进桌搭后重新 show」的订阅；这里再加一条**只读**的模式订阅，
 * 两个订阅互不改状态，也不会有第二个真相。
 *
 * 生命周期：进程级单例，服务停止时不会主动解绑（下次服务启动再 show 时复用同一份订阅）；
 * 窗口的创建与移除仍全部走 OverlayHost。
 */
private object SidebarVisibilityBinding {

    private var controller: SidebarVisibilityController? = null

    /** 幂等：只创建一次订阅。 */
    fun bind(context: Context) {
        if (controller != null) return
        synchronized(this) {
            if (controller != null) return
            val appContext = context.applicationContext
            val host = object : SidebarVisibilityHost {
                override fun showSidebar() {
                    // 再读一次模式：订阅值与真正执行之间可能刚好又切回 PANEL
                    val mode = ModeController.get(appContext).uiMode
                    if (mode == UiMode.PANEL) return
                    SidebarOverlay.showFromMode(appContext, mode)
                }

                override fun hideSidebar() {
                    SidebarOverlay.hide(appContext)
                }
            }
            // 用 Dispatchers.Main（非 immediate）：让首次状态回调排在当前 show 之后，
            // 避免冷启动时「订阅先 show 一次、show() 又 show 一次」重复建窗。
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            controller = SidebarVisibilityController(host, scope).also {
                it.bind(ModeController.get(appContext).state)
            }
            Log.i(TAG, "小条显隐订阅已挂上：PANEL 隐藏，DESK/DESKTOP 显示")
        }
    }
}

/**
 * 小条本体（任务 24 新视觉）：一条 **12dp 宽**、0.35 不透明度的**切角信号条**。
 *
 * ### 外观（任务 24 定的视觉，任务 90G 一行没动）
 * - 形状：左侧上下各 4dp 切角（令牌 Radius.sm），右侧贴屏幕边缘保持直角；
 * - 底：令牌 Tokens.Dark.page 按 STRIP_ALPHA（0.35）铺一层，保住「不挡住桌面」；
 * - **双色边**：外侧 1dp 近黑描边 + 内侧 1dp 冷白描边（0.85 alpha）。
 *   深色壁纸上靠冷白边被看见，浅色壁纸上靠近黑边被看见，两边都不会「消失」；
 * - 中间 2dp 青色竖线（Tokens.Dark.accent）是方向 A 的信号语言，纯装饰、不是手柄。
 *
 * **明确不做**：不画圆角胶囊、不做渐变、不做发光边（DESIGN.md §七 明确不做高光边）。
 *
 * ### 交互（任务 90G 改成单状态机，两条路径彻底分开）
 * 只用一个 pointerInput + awaitEachGesture，按下后按「时长 / 位移」锁定一条路径，
 * 抬手时只结算一次（详见 [SidebarGestureLogic]）：
 * - 长按满 400ms 后上下拖 = 移动小条（放大到 1.06 倍作为反馈，松手 / 取消后恢复）；
 * - 没等长按就快速拖出 ≥ 24dp 松手 = [onPullOut]（弹面板）；
 * - 轻点 = [onTap]（弹面板，老行为）；
 * - 快速拖动但没到 24dp = 什么都不做。
 *
 * 画布本身不接收任何其它手势，也不存在「点击检测器 + 拖动检测器」互相抢事件的问题。
 */
@Composable
private fun SidebarStrip(
    onMoveStart: () -> Unit,
    onMove: (Float) -> Unit,
    onMoveEnd: () -> Unit,
    onMoveCancel: () -> Unit,
    onTap: () -> Unit,
    onPullOut: () -> Unit
) {
    // 任务 90G 收尾拍板：长按进入挪位置模式时，小条放大到 1.06 倍作为「已经进入拖动」的反馈。
    // 只缩放绘制内容（pivot 在右边缘，向屏幕内侧长），窗口仍是 12dp 宽、0.35 不透明度与双色描边不变。
    var longPressMoving by remember { mutableStateOf(false) }
    val feedbackScale by animateFloatAsState(
        targetValue = if (longPressMoving) LONG_PRESS_SCALE else 1f,
        animationSpec = tween(durationMillis = LONG_PRESS_SCALE_MS),
        label = "小条长按放大"
    )
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = feedbackScale
                scaleY = feedbackScale
                // 以右边缘为轴放大：小条贴屏幕右边缘，向内侧长不会把自身顶出窗口
                transformOrigin = TransformOrigin(1f, 0.5f)
            }
            // 任务 90G：三条路径共用一个手势状态机。
            // 不用 detectDragGesturesAfterLongPress 的原因：
            // ① 它的长按时长来自 ViewConfiguration（本机 500ms），满足不了 400ms 这个硬指标；
            // ② 再叠一个 detectDragGestures 做「快速拖出」时，两个拖动检测器会争着 consume，
            //    谁先收到事件取决于 modifier 顺序 —— 正是任务书 FAQ 里「两者混用会点一下弹两次」的根因。
            // 单状态机只有一处抬手结算，不存在抢事件与重复触发。
            .pointerInput(Unit) {
                val densityScale = density
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var mode = SidebarGestureLogic.Mode.UNDECIDED
                    var totalPx = 0f
                    var lastX = down.position.x
                    var lastY = down.position.y
                    var elapsedMs = 0L
                    var moveStarted = false

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val dx = change.position.x - lastX
                            val dy = change.position.y - lastY
                            lastX = change.position.x
                            lastY = change.position.y
                            // 累计路径长度：来回蹭也算位移，不会因为回到原点就当作没动
                            totalPx += sqrt(dx * dx + dy * dy)
                            elapsedMs = change.uptimeMillis - down.uptimeMillis

                            // 只在还没锁定路径时判定；一旦锁定就不允许换路径
                            if (mode == SidebarGestureLogic.Mode.UNDECIDED) {
                                mode = SidebarGestureLogic.resolveMode(elapsedMs, totalPx / densityScale)
                                if (mode == SidebarGestureLogic.Mode.LONG_PRESS) {
                                    longPressMoving = true
                                    Log.i(
                                        TAG,
                                        "长按 " + SidebarGestureLogic.LONG_PRESS_MS + "ms → 进入挪位置模式" +
                                            "（小条放大到 " + LONG_PRESS_SCALE + " 倍）"
                                    )
                                    moveStarted = true
                                    onMoveStart()
                                }
                            }

                            if (!change.pressed) break

                            when (mode) {
                                SidebarGestureLogic.Mode.LONG_PRESS -> {
                                    // 只有长按后的拖动才移动小条；横向位移直接忽略
                                    onMove(dy)
                                    change.consume()
                                }
                                SidebarGestureLogic.Mode.QUICK_DRAG -> change.consume()
                                else -> Unit
                            }
                        }
                    } catch (e: CancellationException) {
                        // 窗口被移除 / 系统抢走手势：恢复大小，已经挪过的位置也要落盘
                        longPressMoving = false
                        if (moveStarted) onMoveCancel()
                        throw e
                    }

                    // 抬手时还没锁定（没满 400ms 且位移没到触摸阈值）→ 按轻点处理
                    if (mode == SidebarGestureLogic.Mode.UNDECIDED) {
                        mode = SidebarGestureLogic.resolveOnRelease(totalPx / densityScale, elapsedMs)
                        if (mode == SidebarGestureLogic.Mode.LONG_PRESS) {
                            longPressMoving = true
                            moveStarted = true
                            onMoveStart()
                        }
                    }

                    val totalDp = totalPx / densityScale
                    when (SidebarGestureLogic.releaseAction(mode, totalDp)) {
                        SidebarGestureLogic.ReleaseAction.OPEN_PANEL_TAP -> onTap()
                        SidebarGestureLogic.ReleaseAction.OPEN_PANEL_PULL -> {
                            Log.i(TAG, "快速拖出 " + totalDp + "dp（阈值 " + SidebarGestureLogic.PANEL_PULL_DP + "dp）→ 弹出面板")
                            onPullOut()
                        }
                        SidebarGestureLogic.ReleaseAction.MOVE_END -> {
                            longPressMoving = false
                            onMoveEnd()
                        }
                        SidebarGestureLogic.ReleaseAction.NOTHING -> Log.d(
                            TAG,
                            "快速拖动 " + totalDp + "dp 未到 " + SidebarGestureLogic.PANEL_PULL_DP + "dp 阈值，本次不弹面板"
                        )
                    }
                }
            }
    ) {
        val widthPx = size.width
        val heightPx = size.height
        // 切角边长直接取令牌 Radius.sm（4dp），不在这里写第二份数值
        val cutPx = Tokens.Radius.sm.toPx()
        val outlinePx = 1.dp.toPx()

        // 外侧路径：左侧上下切角，右侧贴边保持直角
        val bodyPath = Path().apply {
            moveTo(cutPx, 0f)
            lineTo(widthPx, 0f)
            lineTo(widthPx, heightPx)
            lineTo(cutPx, heightPx)
            lineTo(0f, heightPx - cutPx)
            lineTo(0f, cutPx)
            close()
        }

        // 底：令牌近黑，0.35 不透明度（沿用 STRIP_ALPHA，不改口径）
        drawPath(bodyPath, Tokens.Dark.page.copy(alpha = STRIP_ALPHA))
        // 双色边的外层：近黑，浅色壁纸上负责「看得见」
        drawPath(bodyPath, Tokens.Dark.page, style = Stroke(width = outlinePx))

        // 双色边的内层：冷白，深色壁纸上负责「看得见」；右侧同样内缩 1px，给外描边让位
        val innerPath = Path().apply {
            val inset = outlinePx
            moveTo(cutPx + inset, inset)
            lineTo(widthPx - inset, inset)
            lineTo(widthPx - inset, heightPx - inset)
            lineTo(cutPx + inset, heightPx - inset)
            lineTo(inset, heightPx - cutPx - inset)
            lineTo(inset, cutPx + inset)
            close()
        }
        drawPath(
            innerPath,
            Tokens.Dark.ink.copy(alpha = 0.85f),
            style = Stroke(width = outlinePx)
        )

        // 中间青色信号线：纯装饰，不参与命中判定
        val signalHalf = 14.dp.toPx()
        drawLine(
            color = Tokens.Dark.accent,
            start = Offset(widthPx / 2f, heightPx / 2f - signalHalf),
            end = Offset(widthPx / 2f, heightPx / 2f + signalHalf),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}
