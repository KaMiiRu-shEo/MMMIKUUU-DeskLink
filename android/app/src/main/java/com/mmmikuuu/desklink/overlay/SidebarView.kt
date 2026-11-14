package com.mmmikuuu.desklink.overlay

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.util.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 小条宽度（dp）：12dp 很窄，不会挡住下面的按钮。 */
private const val STRIP_WIDTH_DP = 12

/** 小条高度（dp）：竖着的一条，方便按住上下拖。 */
private const val STRIP_HEIGHT_DP = 96

/** 小条背景不透明度：0.35，远低于 Android 12+ 的 0.8 遮挡上限（F-05）。 */
private const val STRIP_ALPHA = 0.35f

/** 小条左侧圆角（dp）；右侧贴边，所以右边不圆。 */
private const val STRIP_CORNER_DP = 6

/** 旋转后补一次重排的延迟（毫秒）：等系统栏 insets 稳定，避免把导航栏当成可用区域。 */
private const val RELAYOUT_SETTLE_MS = 400L

/** 日志 tag：adb logcat -s SidebarView。 */
private const val TAG = "SidebarView"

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
 * 行为：
 * - 贴右边缘、垂直居中起步；宽 12dp、不透明度 0.35；
 * - 按住只能**上下**拖，横向不动；不越安全区、不进状态栏与导航栏；
 * - 拖动时每帧最多算一次位置（Choreographer 帧回调里合并），只改 params.y 再 updateViewLayout；
 * - 松手才写一次位置，dp 存储，横竖屏各存一份（OverlayInstance.portrait / landscape 的 y）；
 * - 旋转后按新方向重算并钳回合法范围；
 * - **点一下**（不拖动）触发 [onTap]：任务 10 用它弹出悬浮控制面板。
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
    private val onTap: (() -> Unit)? = null
) : OverlayContent {

    /** 宿主加进 WindowManager 的那个视图；拖动时改它的 layoutParams。 */
    private var composeView: ComposeView? = null

    private var windowManager: WindowManager? = null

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
        windowManager = ctx.getSystemService(WindowManager::class.java)
        choreographer = Choreographer.getInstance()
        portrait = ctx.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        safeArea = readSafeArea()

        val view = ComposeView(ctx)
        view.setContent {
            SidebarStrip(
                onDragStart = { handleDragStart() },
                onDrag = { dragAmountPx -> handleDrag(dragAmountPx) },
                onDragEnd = { handleDragEnd() },
                onDragCancel = { handleDragCancel() },
                onTap = {
                    // 推迟到下一帧再回调：弹面板会先把小条自己隐藏（removeView），
                    // 不能在自家指针事件的分发过程中拆掉自己的窗口
                    composeView?.post { onTap?.invoke() }
                }
            )
        }
        composeView = view

        // addView 之后 layoutParams 才是窗口参数，而且此时才拿得到「真实的窗口 insets」。
        // 很多 ROM（含本机 HyperOS）在旋转瞬间用 WindowMetrics 读到的 insets 还是旧方向的，
        // 所以这里再用 attach 之后的 rootWindowInsets 校准一次安全区，最后把位置钳回合法范围。
        view.post {
            val lp = view.layoutParams as? WindowManager.LayoutParams
            if (lp != null) {
                currentYPx = lp.y
            }
            safeArea = mergeSafeArea(view)
            applyWindowLayout(currentYPx)
            Log.i(
                TAG,
                "小条 attach 后校准：安全区 left=${safeArea.left} top=${safeArea.top} " +
                    "right=${safeArea.right} bottom=${safeArea.bottom} y=$currentYPx"
            )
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
        val view = composeView ?: return
        // 先按当前能读到的值排一次，避免这一帧停在越界位置
        view.post { relayoutForOrientation(view) }
        // 旋转瞬间系统栏 insets 可能还没稳定（实测会短暂变成 0），400ms 后再校一次
        view.postDelayed({ relayoutForOrientation(view) }, RELAYOUT_SETTLE_MS)
    }

    /**
     * 按当前方向重排小条：重新取安全区 → 取该方向保存的 y → 钳制 → 更新窗口。
     */
    private fun relayoutForOrientation(view: View) {
        safeArea = mergeSafeArea(view)
        val height = stripHeightPx()
        val max = SidebarGeometry.maxY(safeArea.top, safeArea.bottom, height)
        val storedDp = SidebarGeometry.readStoredYDp(settingsStore.settings.value, portrait)
        val requested = storedDp?.let { Dp.px(appContext, it) }
            ?: SidebarGeometry.centeredY(safeArea.top, max)
        applyWindowLayout(requested)
        Log.i(
            TAG,
            "旋转后重排：portrait=$portrait 安全区=${safeArea.top}..${safeArea.bottom} " +
                "小条 y=$currentYPx（最大值 $max）"
        )
    }

    /** 窗口已被宿主移除，收尾协程与帧回调。 */
    override fun onDestroy() {
        choreographer?.removeFrameCallback(frameCallback)
        frameScheduled = false
        pendingYPx = null
        composeView = null
        windowManager = null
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
        val max = SidebarGeometry.maxY(area.top, area.bottom, height)
        val storedDp = SidebarGeometry.readStoredYDp(settingsStore.settings.value, portrait)
        val requested = storedDp?.let { Dp.px(appContext, it) }
            ?: SidebarGeometry.centeredY(area.top, max)
        val y = SidebarGeometry.clampY(requested, area.top, max)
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
        val wm = windowManager ?: return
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
        try {
            wm.updateViewLayout(view, lp)
        } catch (e: IllegalArgumentException) {
            // 窗口已经被移除（比如宿主正在 hide），此时更新参数没有意义，忽略即可
            Log.w(TAG, "更新小条位置时窗口已不存在：${e.message}")
            return
        } catch (e: Exception) {
            Log.e(TAG, "更新小条位置失败", e)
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
     * 读安全区。
     *
     * Android 11+ 用 WindowMetrics + 忽略瞬时隐藏的系统栏（这样全屏应用里也能拿到稳定值）；
     * 更低版本用 displayMetrics 减系统栏高度兜底（本项目 minSdk 26）。
     */
    private fun readSafeArea(): SidebarSafeArea {
        val wm = windowManager ?: appContext.getSystemService(WindowManager::class.java).also {
            windowManager = it
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val metrics = wm.currentWindowMetrics
                val bounds = metrics.bounds
                val types = WindowInsets.Type.statusBars() or
                    WindowInsets.Type.navigationBars() or
                    WindowInsets.Type.displayCutout()
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(types)
                return SidebarSafeArea(
                    left = bounds.left + insets.left,
                    top = bounds.top + insets.top,
                    right = bounds.right - insets.right,
                    bottom = bounds.bottom - insets.bottom
                )
            } catch (e: Exception) {
                Log.e(TAG, "读取 WindowMetrics 失败，退回 displayMetrics", e)
            }
        }
        return readLegacySafeArea()
    }

    /**
     * 合并两路安全区，取**更保守**的一边。
     *
     * 为什么需要两路：
     * - WindowMetrics 的 insets 用 getInsetsIgnoringVisibility（不受瞬时隐藏影响），
     *   但本机 HyperOS 在旋转瞬间会给出上一个方向的 top inset；
     * - 窗口的 rootWindowInsets 是系统按当前方向派发的，旋转后准，
     *   但全屏应用把系统栏藏起来时可能暂时是 0（于是底部会算到 3200，把导航栏也算进去）。
     *
     * 取「上/左取较大、下/右取较小」，宁可留白，也绝不让小条压进状态栏或导航栏。
     */
    private fun mergeSafeArea(view: View): SidebarSafeArea {
        val metricsArea = readSafeArea()
        val windowArea = readSafeAreaFromWindow(view) ?: return metricsArea
        return SidebarSafeArea(
            left = maxOf(metricsArea.left, windowArea.left),
            top = maxOf(metricsArea.top, windowArea.top),
            right = minOf(metricsArea.right, windowArea.right),
            bottom = minOf(metricsArea.bottom, windowArea.bottom)
        )
    }

    /**
     * 从「已经 attach 的窗口」读 insets，换算安全区。
     *
     * 为什么不能只信 WindowMetrics：本机 HyperOS 上，旋转瞬间从 applicationContext 读到的
     * insets 可能还是上一个方向（实测横屏时 statusBars 仍报在 top=138），
     * 而 rootWindowInsets 是系统按当前方向直接派发给这个窗口的，最可靠。
     *
     * 读不到（未 attach / 版本过低 / insets 全 0）时返回 null，让调用方退回 WindowMetrics 估算。
     */
    @Suppress("DEPRECATION")
    private fun readSafeAreaFromWindow(view: View): SidebarSafeArea? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val insets = view.rootWindowInsets ?: return null
        val wm = windowManager ?: return null
        val bounds = try {
            wm.currentWindowMetrics.bounds
        } catch (e: Exception) {
            Log.w(TAG, "读取 currentWindowMetrics 失败：${e.message}")
            return null
        }
        val left = insets.systemWindowInsetLeft
        val top = insets.systemWindowInsetTop
        val right = insets.systemWindowInsetRight
        val bottom = insets.systemWindowInsetBottom
        if (left == 0 && top == 0 && right == 0 && bottom == 0) {
            // 全是 0 说明窗口还没真正布局，这时用它会把状态栏也算进安全区
            return null
        }
        return SidebarSafeArea(
            left = bounds.left + left,
            top = bounds.top + top,
            right = bounds.right - right,
            bottom = bounds.bottom - bottom
        )
    }

    /** 低版本兜底：屏幕尺寸减状态栏/导航栏高度（从系统资源里取）。 */
    private fun readLegacySafeArea(): SidebarSafeArea {
        val metrics = appContext.resources.displayMetrics
        val statusBar = systemDimenPx("status_bar_height")
        val navigationBar = systemDimenPx("navigation_bar_height")
        return SidebarSafeArea(
            left = 0,
            top = statusBar,
            right = metrics.widthPixels,
            bottom = (metrics.heightPixels - navigationBar).coerceAtLeast(statusBar)
        )
    }

    /**
     * 读系统资源里的尺寸（px）；读不到返回 0。
     *
     * 只有 Android 10 及以下的兜底分支会走到这里（11+ 用 WindowMetrics），
     * 系统栏高度没有公开的稳定 API，只能用资源名反射，故忽略 lint 的 DiscouragedApi。
     */
    @Suppress("DiscouragedApi")
    private fun systemDimenPx(name: String): Int {
        val resources = appContext.resources
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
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
     * 重复调用是安全的：宿主会先隐后显，可用于「Live2D 重新显示后把小条压回最上层」。
     *
     * 任务 10 起，点一下小条会弹出悬浮控制面板 [FloatingPanelOverlay]；
     * 面板显示期间小条是收起的，这时调用本方法会被直接忽略（面板收起后会自动把小条放回来），
     * 否则 CoreService 的「进桌搭后把小条压回最上层」会在面板打开时把小条也拉到面板上面。
     */
    fun show(context: Context) {
        val appContext = context.applicationContext
        if (FloatingPanelOverlay.isShowing(appContext)) {
            Log.i(TAG, "悬浮控制面板正在显示：本次不显示小条（收起面板时会自动恢复）")
            return
        }
        val host = OverlayHost.get(appContext)
        val store = SettingsStore.get(appContext)
        // 点小条 → 弹面板；面板收起时 FloatingPanelOverlay.hide 会再调回本方法恢复小条
        val content = SidebarView(appContext, store) {
            FloatingPanelOverlay.show(appContext)
        }
        host.show(ID, content, content.windowParams())
        Log.i(TAG, "请求显示侧边小条：id=$ID")
    }

    /** 隐藏侧边小条（服务停止、或需要临时收起时调用）。 */
    fun hide(context: Context) {
        OverlayHost.get(context.applicationContext).hide(ID)
        Log.i(TAG, "请求隐藏侧边小条：id=$ID")
    }

    /** 侧边小条当前是否挂着窗口。 */
    fun isShowing(context: Context): Boolean {
        return OverlayHost.get(context.applicationContext).isShowing(ID)
    }
}

/**
 * 小条本体：一条 12dp 宽、0.35 不透明度的黑色竖条，左侧圆角。
 *
 * 中间那道很细的白色高光只是「能看见」用的装饰，不是手柄，也不参与任何吸附逻辑。
 *
 * 两种手势并存，互不抢：
 * - 按住上下拖 = 移动小条（超过触摸阈值才被当成拖动，拖动会吃掉后续事件，点击随之取消）；
 * - 原位轻点（没有超过阈值就松手）= [onTap]（任务 10：弹出悬浮控制面板）。
 */
@Composable
private fun SidebarStrip(
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onTap: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(
                RoundedCornerShape(
                    topStart = STRIP_CORNER_DP.dp,
                    topEnd = 0.dp,
                    bottomEnd = 0.dp,
                    bottomStart = STRIP_CORNER_DP.dp
                )
            )
            .background(Color.Black.copy(alpha = STRIP_ALPHA))
            // 点击与拖动用两个独立的 pointerInput：拖动一旦超过触摸阈值并 consume 事件，
            // detectTapGestures 会因为「事件已被消费」自动判定为取消，所以不会一次手势触发两件事
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onTap() })
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { onDragStart() },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragCancel() },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(28.dp)
                .background(
                    color = Color.White.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(1.dp)
                )
        )
    }
}
