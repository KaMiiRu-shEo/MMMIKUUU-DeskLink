package com.mmmikuuu.desklink.overlay

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import com.mmmikuuu.desklink.util.Dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 日志 tag：adb logcat -s EdgeHotZone。 */
private const val TAG = "EdgeHotZone"

/** 旋转瞬间系统指标可能还停在旧方向，400ms 后再校一次（与 90B 的小条同一个经验值）。 */
private const val GEOMETRY_SETTLE_MS = 400L

/** 密度非法时的兜底值：只用来防止除零，正常设备不会走到。 */
private const val MIN_DENSITY = 0.1f

/**
 * 一个**不依赖 android.graphics.Rect**的矩形（像素）。
 *
 * 为什么不用 Rect 直接做纯逻辑：JVM 单测里 android.jar 的方法默认是桩，
 * Rect 的字段读出来全是 0，测不出真值。这里用普通 data class 承载计算，
 * 真正交给系统时再由 [toAndroidRect] 转一次（只在 View 里调用）。
 */
internal data class HotZoneRect(
    /** 左边界（窗口坐标，px）。 */
    val left: Int,
    /** 上边界（窗口坐标，px）。 */
    val top: Int,
    /** 右边界（窗口坐标，px）。 */
    val right: Int,
    /** 下边界（窗口坐标，px）。 */
    val bottom: Int
) {
    /** 宽度（px）。 */
    val widthPx: Int get() = right - left

    /** 高度（px）。 */
    val heightPx: Int get() = bottom - top

    /** 转成系统要的 Rect（只在 View 层调用，单测不碰它）。 */
    fun toAndroidRect(): Rect = Rect(left, top, right, bottom)
}

/**
 * 一次热区几何计算的结果（纯逻辑，可 JVM 单测）。
 *
 * 为什么不直接返回 [WindowParams]：任务 90JB1 要求「挖孔 / 安全区只做内容提示、
 * 绝不作为触摸区原点」。把两者分开返回，单测才能同时钉住两件事：
 * - [contentLeftPx] 仍然报告安全区左边界（横屏就是挖孔内边 138px，只写日志）；
 * - [WindowParams.xPx] 必须是物理边缘（左侧恒为 0）。
 */
internal data class HotZoneLayout(
    /** 真正交给系统的窗口参数。 */
    val params: WindowParams,
    /** 内容 / 日志提示：安全区左边界（px）。**不参与**触摸区 x。 */
    val contentLeftPx: Int,
    /** 本次计算使用的物理屏宽（px，已按当前方向摆正）。 */
    val physicalWidthPx: Int
)

/**
 * 隐形热区的几何计算（纯逻辑，可 JVM 单测）。
 *
 * 三条硬性口径（任务 90JB1 修正第 2 条）：
 * 1. 触摸区宽 [HOT_ZONE_WIDTH_DP] = 20dp，**只有 20dp**，别为了好滑偷偷加宽（会多吞滚动）；
 * 2. 触摸区 x 一律按**物理屏幕边缘**算：左侧 = 0，右侧 = 屏宽 − 宽；
 *    挖孔 / 安全区**只**用于纵向范围与内容提示，**绝不再当触摸区原点**
 *    （90JB 横屏 x=138 的根因就是拿了安全区左边界）；
 * 3. 手势排除区宽 [EXCLUSION_WIDTH_DP] = 40dp，坐标是**窗口坐标**（左上角恒为 0,0），
 *    高度跟窗口一样，所以旋转后必须重算。
 */
internal object EdgeHotZoneGeometry {

    /** 热区（真正接收触摸的窗口）宽度，单位 dp。 */
    const val HOT_ZONE_WIDTH_DP: Float = 20f

    /** 手势排除区宽度，单位 dp；比热区宽，用来"劝"系统别把这块当返回手势区。 */
    const val EXCLUSION_WIDTH_DP: Float = 40f

    /** 系统对「每侧边缘」的排除区总高度上限，单位 dp（超过会被系统丢弃或裁剪）。 */
    const val EXCLUSION_PER_SIDE_LIMIT_DP: Float = 200f

    /** 20dp 对应的像素宽度（四舍五入，至少 1px）。 */
    fun widthPx(density: Float): Int = dpToPx(HOT_ZONE_WIDTH_DP, density)

    /** 40dp 对应的像素宽度（四舍五入，至少 1px）。 */
    fun exclusionWidthPx(density: Float): Int = dpToPx(EXCLUSION_WIDTH_DP, density)

    /**
     * 物理屏宽（px）：把 WindowMetrics 的 bounds 按当前方向摆正后取宽度。
     *
     * 旋转瞬间 WindowMetrics 可能还停在旧方向（已经是横屏，读到的仍是 1440×3200），
     * 直接取 bounds.width() 会得到 1440。这里按方向取长边 / 短边：
     * 竖屏取短边（1440）、横屏取长边（3200），旋转过程中也能拿到正确宽度。
     *
     * @param boundsWidthPx WindowMetrics.bounds 的宽（px，可能是旧方向）
     * @param boundsHeightPx WindowMetrics.bounds 的高（px，可能是旧方向）
     * @param portrait 当前是不是竖屏（来自 resources.configuration）
     */
    fun physicalWidthPx(boundsWidthPx: Int, boundsHeightPx: Int, portrait: Boolean): Int {
        val width = boundsWidthPx.coerceAtLeast(1)
        val height = boundsHeightPx.coerceAtLeast(1)
        return if (portrait) minOf(width, height) else maxOf(width, height)
    }

    /**
     * 计算热区布局（任务 90JB1）。
     *
     * 触摸区 x **只由物理屏幕边缘决定**：
     * - 左侧：[anchorRight] = false，x = 0；
     * - 右侧：[anchorRight] = true，x = 物理屏宽 − 热区宽（当前生产路径只用左侧）。
     *
     * 挖孔 / 安全区只剩两个用途：
     * 1. 纵向范围：y = 安全区上边界、高 = 安全区高（不压状态栏 / 导航栏）；
     * 2. 内容提示：[HotZoneLayout.contentLeftPx]（横屏就是挖孔内边，只写日志）。
     *
     * @param screenWidthPx 物理屏宽（px，来自 [physicalWidthPx]）
     * @param safeLeftPx 安全区左边界（px）——仅内容提示，**不参与 x**
     * @param safeTopPx 安全区上边界（px）
     * @param safeBottomPx 安全区下边界（px）
     * @param widthPx 热区宽度（px，来自 [widthPx]）
     * @param anchorRight true = 贴右侧物理边缘
     */
    fun layout(
        screenWidthPx: Int,
        safeLeftPx: Int,
        safeTopPx: Int,
        safeBottomPx: Int,
        widthPx: Int,
        anchorRight: Boolean = false
    ): HotZoneLayout {
        // 宽度至少 1px：0 宽窗口会被系统当成非法参数
        val width = widthPx.coerceAtLeast(1)
        // 高度至少 1px：窗口高度传 0 会被系统当成非法参数
        val height = (safeBottomPx - safeTopPx).coerceAtLeast(1)
        val x = if (anchorRight) {
            // 右侧：屏宽 − 宽；屏宽异常小（< 宽）时钳回 0，绝不出现负 x
            (screenWidthPx - width).coerceAtLeast(0)
        } else {
            // 左侧：物理边缘就是 0，**完全不看 safeLeftPx**
            0
        }
        return HotZoneLayout(
            params = WindowParams(
                widthPx = width,
                heightPx = height,
                xPx = x,
                yPx = safeTopPx,
                gravity = Gravity.TOP or Gravity.START,
                // 热区只收手势，不需要「点窗口外」回调
                touchable = true,
                watchOutsideTouch = false
            ),
            contentLeftPx = safeLeftPx.coerceAtLeast(0),
            physicalWidthPx = screenWidthPx.coerceAtLeast(1)
        )
    }

    /**
     * 手势排除区矩形（**窗口坐标**）。
     *
     * 左上角恒为 (0,0)：系统要求传「视图自己的坐标」，不是屏幕坐标；
     * 窗口本身已经贴在屏幕左边缘，所以窗口坐标就等于屏幕边缘的那一条。
     *
     * @param widthPx 排除区宽度（px，来自 [exclusionWidthPx]）
     * @param heightPx 热区当前高度（px），旋转后要跟着换
     */
    fun exclusionRect(widthPx: Int, heightPx: Int): HotZoneRect =
        HotZoneRect(
            left = 0,
            top = 0,
            right = widthPx.coerceAtLeast(1),
            bottom = heightPx.coerceAtLeast(1)
        )

    /** dp → px：与 [Dp] 相同口径（四舍五入），这里单独一份是为了让纯逻辑不依赖 Context。 */
    private fun dpToPx(dp: Float, density: Float): Int =
        (dp * density.coerceAtLeast(MIN_DENSITY)).roundToInt().coerceAtLeast(1)
}

/**
 * 热区手势的判定规则（纯逻辑，可 JVM 单测）。
 *
 * 口径来自任务 90JB：
 * - 轻点 = 位移 **< 8dp**（含边界：正好 8dp 不算轻点，算滑动的开始）；
 * - 按住向右（向屏内）拉 = 横向位移占主导且超过 8dp；
 * - 松手吸附 = 位移 **≥ 25% 屏宽**，或者向右速度 **≥ 800dp/s**（甩一下也算）。
 *
 * 阈值全部是常量，真机手感不对时只改这里，单测会跟着锁住边界。
 */
internal object EdgeHotZoneGesture {

    /** 轻点判定阈值：累计位移小于它算轻点。 */
    const val TAP_SLOP_DP: Float = 8f

    /** 松手吸附阈值：位移达到屏宽的多少比例就算「拉出来了」。 */
    const val SNAP_FRACTION: Float = 0.25f

    /** 速度阈值（dp/秒）：快速一甩即使没到 25% 也吸附居中。 */
    const val FLING_VELOCITY_DP_PER_SEC: Float = 800f

    /** 是不是轻点：位移严格小于 8dp（8.0dp 不算轻点）。 */
    fun isTap(distanceDp: Float): Boolean = distanceDp < TAP_SLOP_DP

    /**
     * 是否开始「向右拉」。
     *
     * 要求：向右（dx > 0）、横向占主导（|dx| > |dy|）、累计位移 ≥ 8dp。
     * 竖向滚动起手（dy 占主导）不会被误判成拉面板——虽然这块触摸仍会被热区吞掉，
     * 但至少不会莫名其妙弹出一个面板。
     *
     * @param dxPx 从按下点到当前点的横向位移（px，右为正）
     * @param dyPx 纵向位移（px）
     * @param density 屏幕密度
     */
    fun isPullStart(dxPx: Float, dyPx: Float, density: Float): Boolean {
        if (dxPx <= 0f) return false
        if (abs(dxPx) <= abs(dyPx)) return false
        val distanceDp = hypot(dxPx, dyPx) / density.coerceAtLeast(MIN_DENSITY)
        return distanceDp >= TAP_SLOP_DP
    }

    /**
     * 松手时是否吸附居中。
     *
     * @param dragDp 本次拖动累计的横向位移（dp，右为正）
     * @param screenWidthDp 当前方向屏幕宽度（dp）
     * @param velocityDpPerSec 松手瞬间的横向速度（dp/秒，右为正）
     */
    fun shouldSnapOpen(dragDp: Float, screenWidthDp: Float, velocityDpPerSec: Float): Boolean {
        // 屏幕宽度拿不到（极端异常）时：只要往右拖过就吸附，绝不把面板丢在半路
        if (screenWidthDp <= 0f) return dragDp > 0f
        // 两个条件是「或」：拖够距离，或者甩得够快
        return dragDp >= screenWidthDp * SNAP_FRACTION ||
            velocityDpPerSec >= FLING_VELOCITY_DP_PER_SEC
    }
}

/**
 * 热区把手势结果交给生产层（面板）的接口。
 *
 * 抽成接口是为了让 [EdgeHotZoneView] 只关心「什么时候算轻点 / 拖动」，
 * 不直接依赖 [FloatingPanelOverlay]（那样单测与阅读都会变重）。
 */
internal interface EdgeHotZoneCallbacks {

    /** 轻点：打开面板（兜底入口，任何情况下都不许删）。 */
    fun onTap()

    /**
     * 开始向右拉。
     *
     * @return 面板起始 translationX（px）；null = 这次拉不起来（比如没有悬浮窗权限），
     *         后续 move / up 都不再回调
     */
    fun onPullStart(): Float?

    /** 拖动中：把累积的横向位移（px）交给生产层换算成面板的 translationX。 */
    fun onPull(dragXPx: Float)

    /**
     * 松手。
     *
     * @param commit true = 吸附居中；false = 退回左边缘（生产层负责先播回程再移除）
     */
    fun onPullEnd(commit: Boolean)

    /** 拖动被系统打断（来电、切换应用等）：按「没拉成」处理。 */
    fun onPullCancel()
}

/**
 * 左边缘的**隐形**热区（任务 90JB，取代 90G 的可见小条）。
 *
 * ### 它是什么
 * 一个宽 20dp、高 = 安全区全高、贴着**物理屏幕左边缘（x = 0）**的**完全透明**窗口。
 * 它**不绘制任何东西**（alpha = 0、onDraw 留空、无背景、无子 View），
 * 只做两件事：收手势 + 申报手势排除区。
 *
 * ### 手势
 * 1. 轻点（位移 < 8dp）→ [EdgeHotZoneCallbacks.onTap]，打开面板；
 * 2. 按住向右拖 → 第一次超过 8dp 时 [EdgeHotZoneCallbacks.onPullStart] 把面板以「屏幕外」状态挂上，
 *    之后每次 MOVE 只改面板的 translationX（不重建布局、不 updateViewLayout）；
 * 3. 松手 → 按 25% 屏宽或 800dp/s 速度决定吸附 / 退回；
 * 4. 竖向滚动起手不弹面板，但**触摸仍会被吞**——这是取消可见小条后保留边缘入口的必然代价，
 *    报告里必须如实写。
 *
 * ### 手势排除区（R2）
 * attach 之后、每次尺寸变化后调用 setSystemGestureExclusionRects，
 * 申报 **40dp 宽 × 当前热区高** 的矩形（窗口坐标）。这是本卡唯一"让系统让路"的手段：
 * 不用 root、不用 RRO、不用 getevent 嗅探。
 *
 * 线程：所有方法都只在主线程调用（窗口、View 都只能在主线程操作）。
 */
internal class EdgeHotZoneView(
    /** 只留 applicationContext：热区是进程级窗口内容，不能持有 Activity。 */
    private val appContext: Context
) : View(appContext), ComponentCallbacks {

    /** 手势回调；由 [EdgeHotZoneOverlay] 在 addView 之前挂上。 */
    var callbacks: EdgeHotZoneCallbacks? = null

    /** 是否已经注册了配置回调（防止 attach 两次重复注册）。 */
    private var componentCallbacksRegistered = false

    /** 按下点的窗口坐标（px）。 */
    private var downX = 0f
    private var downY = 0f

    /** 本次手势的累计最大位移（px，直线距离），只用来判断轻点。 */
    private var maxDistancePx = 0f

    /** 是否已经进入「向右拉」状态。 */
    private var pulling = false

    /** 是否已经尝试过拉起面板；失败（返回 null）后不再重试，避免每次 MOVE 都弹窗口。 */
    private var pullAttempted = false

    /** 本次拉动的面板起始 translationX（px）。 */
    private var pullStartTranslationPx = 0f

    /** 速度追踪器：只在一次手势内存在，抬手/取消立刻回收。 */
    private var velocityTracker: VelocityTracker? = null

    /**
     * 上一次算出的物理屏宽（px）。
     *
     * 任务 90JB1 要求「旋转 / 窗口尺寸变化后重算」，但 updateViewLayout 自身也会触发
     * onSizeChanged；用物理屏宽做闸门，只有屏幕真的变了（转屏、改分辨率、折叠展开）
     * 才重排窗口，避免 updateViewLayout → onSizeChanged 的自我循环。
     */
    private var lastPhysicalWidthPx = 0

    /** 主线程 Handler：热区被移除时如果正拖着面板，用它把「取消」排到下一帧。 */
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        // 硬性要求 1：完全透明、不绘制任何内容。alpha=0 只影响绘制，不影响 touch 命中。
        alpha = 0f
        // 无障碍不要读到它：它没有内容，也不该被当作可点击控件播报
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // View 默认 willNotDraw=true；这里再明确一次，避免以后有人加背景
        setWillNotDraw(true)
    }

    // ------------------------------------------------------------------
    // 窗口参数 / 几何
    // ------------------------------------------------------------------

    /**
     * 计算热区第一次出现时的窗口参数（px）。
     *
     * **任务 90JB1**：x 只按物理屏幕边缘算（左侧 = 0），挖孔 / 安全区不再参与 x；
     * 纵向仍取安全区（不压状态栏 / 导航栏），那只是位置提示。
     * 安全区统一走 [OverlayGeometryHelper]（全工程唯一入口），不在这里另写一套 WindowMetrics。
     */
    fun windowParams(): WindowParams {
        val portrait = currentPortrait()
        val area = OverlayGeometryHelper.safeAreaPx(appContext, portrait)
        val bounds = OverlayGeometryHelper.screenBoundsPx(appContext)
        val layout = buildLayout(area, bounds, portrait)
        lastPhysicalWidthPx = layout.physicalWidthPx
        Log.i(TAG, "隐形热区初始参数：" + describeLayout(layout, portrait) + " 完全透明、不绘制")
        return layout.params
    }

    /**
     * 按当前物理屏幕与安全区算一次布局。
     *
     * 90JB1 的关键：物理屏宽来自整屏 bounds，并交给 [EdgeHotZoneGeometry.physicalWidthPx]
     * 按方向摆正（旋转瞬间 WindowMetrics 可能停在旧方向）；安全区只提供 y / 高度 / 内容提示。
     */
    private fun buildLayout(area: Rect, bounds: Rect, portrait: Boolean): HotZoneLayout {
        val screenWidth = EdgeHotZoneGeometry.physicalWidthPx(
            boundsWidthPx = bounds.width(),
            boundsHeightPx = bounds.height(),
            portrait = portrait
        )
        val width = Dp.px(appContext, EdgeHotZoneGeometry.HOT_ZONE_WIDTH_DP)
        return EdgeHotZoneGeometry.layout(
            screenWidthPx = screenWidth,
            safeLeftPx = area.left,
            safeTopPx = area.top,
            safeBottomPx = area.bottom,
            widthPx = width
        )
    }

    /** 一条中文日志：把「物理屏宽 / 安全区提示 / 窗口矩形」写在一起，真机核对时直接抄。 */
    private fun describeLayout(layout: HotZoneLayout, portrait: Boolean): String {
        val params = layout.params
        return "portrait=" + portrait +
            " 物理屏宽=" + layout.physicalWidthPx + "px" +
            " 安全区左=" + layout.contentLeftPx + "px（仅内容提示，不参与 x）" +
            " 窗口=(x=" + params.xPx + ",y=" + params.yPx +
            ",w=" + params.widthPx + ",h=" + params.heightPx + ")"
    }

    /**
     * 按当前安全区重排窗口（旋转 / insets 变化后调用），然后重算排除区。
     *
     * 窗口更新统一走 [OverlayHost.updateWindowParams]（它用的是当初 addView 的那个窗口上下文），
     * 避免从 Application 取 WindowManager 触发 StrictMode。
     */
    private fun recomputeWindowGeometry(reason: String) {
        val portrait = currentPortrait()
        val area = OverlayGeometryHelper.safeAreaPx(appContext, this, portrait)
        val bounds = OverlayGeometryHelper.screenBoundsPx(appContext, this)
        val layout = buildLayout(area, bounds, portrait)
        lastPhysicalWidthPx = layout.physicalWidthPx
        val updated = OverlayHost.get(appContext).updateWindowParams(EdgeHotZoneOverlay.ID, layout.params)
        Log.i(TAG, "热区重排（" + reason + "）：" + describeLayout(layout, portrait) + " 已更新=" + updated)
        applyGestureExclusion(reason + "（重排后重算）")
    }

    /**
     * 申报手势排除区（R2）。
     *
     * 必须在 attach 之后、尺寸变化之后调用；坐标是**窗口坐标**（0,0 起），
     * 左侧上限按系统 200dp 计算，本卡只申报 40dp，远低于上限。
     *
     * 日志同时打印「请求的矩形」和「系统读回的矩形」：前者是代码意图，后者是 View 侧实际状态，
     * 真机若被裁剪，报告里要按读回值如实写。
     */
    private fun applyGestureExclusion(reason: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Log.i(
                TAG,
                "手势排除区需要 Android 10（API 29）以上，当前 API=" + Build.VERSION.SDK_INT +
                    "：本机不申报（热区仍可轻点打开面板）"
            )
            return
        }
        val density = resources.displayMetrics.density
        val exclusionWidth = EdgeHotZoneGeometry.exclusionWidthPx(density)
        val height = height.coerceAtLeast(1)
        val rect = EdgeHotZoneGeometry.exclusionRect(exclusionWidth, height).toAndroidRect()
        setSystemGestureExclusionRects(listOf(rect))
        val accepted = systemGestureExclusionRects
        Log.i(
            TAG,
            "已申报手势排除区（" + reason + "）：请求=" + rect.toShortString() +
                "（窗口坐标，宽 40dp=" + exclusionWidth + "px，高 " + height + "px）" +
                " 系统读回=" + accepted.joinToString(prefix = "[", postfix = "]") { it.toShortString() } +
                " 本侧上限=200dp"
        )
    }

    // ------------------------------------------------------------------
    // View 生命周期
    // ------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!componentCallbacksRegistered) {
            appContext.registerComponentCallbacks(this)
            componentCallbacksRegistered = true
        }
        // addView 之后 layoutParams 才是窗口参数，rootWindowInsets 也才可用：
        // 排到下一帧再校准一次，避免在窗口 attach 的过程中改自己的窗口参数。
        post {
            if (isAttachedToWindow) {
                recomputeWindowGeometry("attach 后校准")
                applyGestureExclusion("attach 后")
            }
        }
    }

    override fun onDetachedFromWindow() {
        if (componentCallbacksRegistered) {
            appContext.unregisterComponentCallbacks(this)
            componentCallbacksRegistered = false
        }
        velocityTracker?.recycle()
        velocityTracker = null
        // 正在拖着面板时热区被移除（模式切回 PANEL、服务销毁等）：
        // 把「取消」排到下一帧，让面板回到边缘并移除，避免半路悬空。
        if (pulling) {
            pulling = false
            mainHandler.post { callbacks?.onPullCancel() }
        }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isAttachedToWindow) return
        applyGestureExclusion("尺寸变化 " + oldw + "x" + oldh + " → " + w + "x" + h)
        // 任务 90JB1「窗口尺寸变化后重算」：x 恒为 0，但物理屏宽 / 安全区可能真的变了
        // （转屏、wm size、折叠屏展开）。只有物理屏宽变化时才重排，避免自我循环。
        val portrait = currentPortrait()
        val bounds = OverlayGeometryHelper.screenBoundsPx(appContext, this)
        val physicalWidth = EdgeHotZoneGeometry.physicalWidthPx(
            boundsWidthPx = bounds.width(),
            boundsHeightPx = bounds.height(),
            portrait = portrait
        )
        if (physicalWidth != lastPhysicalWidthPx) {
            Log.i(
                TAG,
                "窗口尺寸变化：物理屏宽 " + lastPhysicalWidthPx + "px → " + physicalWidth +
                    "px，按物理边缘重算热区"
            )
            recomputeWindowGeometry("窗口尺寸变化")
        }
    }

    /** 屏幕方向变化：重排窗口 + 重算排除区，并在 400ms 后再校一次（系统指标可能滞后）。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        post {
            if (!isAttachedToWindow) return@post
            recomputeWindowGeometry("屏幕方向变化 portrait=" + currentPortrait())
            postDelayed({
                if (isAttachedToWindow) {
                    recomputeWindowGeometry("方向变化 " + GEOMETRY_SETTLE_MS + "ms 后校正")
                }
            }, GEOMETRY_SETTLE_MS)
        }
    }

    override fun onLowMemory() {
        // 热区不持有图片、不持有 Bitmap：无需响应低内存
    }

    /** 硬性要求 1：这里**什么都不画**。 */
    override fun onDraw(canvas: Canvas) {
        // 故意留空：隐形热区不允许出现任何可见内容
    }

    // ------------------------------------------------------------------
    // 手势
    // ------------------------------------------------------------------

    /**
     * 唯一的触摸入口（不挂 OnTouchListener，避免与 View 自身的事件分发打架）。
     *
     * 状态只有三种：没动（等判定）/ 正在拉 / 已结束。
     * 抬手只结算一次，不存在「轻点 + 拖动」同时触发。
     */
    // lint 的 ClickableViewAccessibility 在这里是误报：热区是无障碍忽略的透明窗口，
    // 不提供「点击」语义（importantForAccessibility=NO），轻点由这里自己结算并开面板。
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density.coerceAtLeast(MIN_DENSITY)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                maxDistancePx = 0f
                pulling = false
                pullAttempted = false
                pullStartTranslationPx = 0f
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                maxDistancePx = maxOf(maxDistancePx, hypot(dx, dy))

                if (!pulling && !pullAttempted && EdgeHotZoneGesture.isPullStart(dx, dy, density)) {
                    pullAttempted = true
                    val start = callbacks?.onPullStart()
                    if (start != null) {
                        pulling = true
                        pullStartTranslationPx = start
                        Log.i(
                            TAG,
                            "按住向右拖 " + (dx / density) + "dp（阈值 8dp）→ 面板开始跟手，起始平移=" +
                                start + "px"
                        )
                    } else {
                        Log.w(TAG, "本次拉不起面板（面板已在显示或没有悬浮窗权限），继续只收手势")
                    }
                }
                if (pulling) {
                    callbacks?.onPull(dx)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val tracker = velocityTracker
                tracker?.addMovement(event)
                tracker?.computeCurrentVelocity(1000)
                val velocityDpPerSec = if (tracker != null) tracker.xVelocity / density else 0f
                velocityTracker?.recycle()
                velocityTracker = null

                val dx = event.x - downX
                if (pulling) {
                    val dragDp = dx / density
                    val screenWidthDp = resources.displayMetrics.widthPixels / density
                    val commit = EdgeHotZoneGesture.shouldSnapOpen(
                        dragDp = dragDp,
                        screenWidthDp = screenWidthDp,
                        velocityDpPerSec = velocityDpPerSec
                    )
                    Log.i(
                        TAG,
                        "松手：位移=" + dragDp + "dp（屏宽 " + screenWidthDp + "dp 的 25% = " +
                            (screenWidthDp * EdgeHotZoneGesture.SNAP_FRACTION) + "dp），速度=" +
                            velocityDpPerSec + "dp/s（阈值 " +
                            EdgeHotZoneGesture.FLING_VELOCITY_DP_PER_SEC + "）→ " +
                            (if (commit) "吸附居中" else "退回左边缘")
                    )
                    pulling = false
                    callbacks?.onPullEnd(commit)
                } else if (EdgeHotZoneGesture.isTap(maxDistancePx / density)) {
                    Log.i(
                        TAG,
                        "左边缘轻点（位移 " + (maxDistancePx / density) + "dp < " +
                            EdgeHotZoneGesture.TAP_SLOP_DP + "dp）→ 打开面板"
                    )
                    // 推迟到下一帧：弹面板要 addView，不在自己这次事件分发里改窗口
                    val cb = callbacks
                    post { cb?.onTap() }
                } else {
                    Log.d(
                        TAG,
                        "左边缘滑动 " + (maxDistancePx / density) + "dp 但未形成横向拖动（或竖向滚动），本次不触发"
                    )
                }
                pullAttempted = false
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                if (pulling) {
                    pulling = false
                    Log.i(TAG, "手势被系统取消 → 面板按「没拉成」处理，回左边缘并移除")
                    callbacks?.onPullCancel()
                }
                pullAttempted = false
                return true
            }

            else -> return true
        }
    }

    /** 当前方向是不是竖屏。直接从资源读，保证旋转后立即正确。 */
    private fun currentPortrait(): Boolean =
        resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
}

/**
 * 隐形热区的生产入口（任务 90JB）。
 *
 * 它替代了 90B 的小条窗口：窗口 id 仍然复用 [SidebarGeometry.INSTANCE_ID]（"sidebar"），
 * 这样 CoreService 的 SidebarOverlay.show/hide/isShowing 与任务 90B 的显隐订阅
 * **一行都不用改**，窗口的创建/移除仍然全部经过 [OverlayHost]。
 */
internal object EdgeHotZoneOverlay {

    /** 窗口 id：继续沿用 "sidebar"，避免改 OverlayInstance 与 CoreService。 */
    val ID: String = SidebarGeometry.INSTANCE_ID

    /** 显示（或重建）隐形热区。重复调用 = 先把旧窗口压到最上层（与小条原语义一致）。 */
    fun show(appContext: Context, reason: String) {
        val host = OverlayHost.get(appContext)
        val view = EdgeHotZoneView(appContext)
        view.callbacks = HotZoneCallbacks(appContext)
        val params = view.windowParams()
        host.showView(ID, view, params)
        Log.i(
            TAG,
            "请求显示隐形热区（" + reason + "）：id=" + ID +
                " 窗口=(x=" + params.xPx + ",y=" + params.yPx +
                ",w=" + params.widthPx + ",h=" + params.heightPx + ") 完全透明"
        )
    }

    /**
     * 生产回调：把热区手势接到悬浮面板。
     *
     * 所有方法都在主线程被调用（View 的触摸与 OverlayHost 都在主线程）。
     */
    private class HotZoneCallbacks(private val appContext: Context) : EdgeHotZoneCallbacks {

        override fun onTap() {
            FloatingPanelOverlay.show(appContext, "轻点左边缘热区")
        }

        override fun onPullStart(): Float? =
            FloatingPanelOverlay.beginPull(appContext, "按住左边缘向右拖")

        override fun onPull(dragXPx: Float) {
            FloatingPanelOverlay.updatePull(appContext, dragXPx)
        }

        override fun onPullEnd(commit: Boolean) {
            FloatingPanelOverlay.endPull(appContext, commit)
        }

        override fun onPullCancel() {
            FloatingPanelOverlay.cancelPull(appContext)
        }
    }
}
