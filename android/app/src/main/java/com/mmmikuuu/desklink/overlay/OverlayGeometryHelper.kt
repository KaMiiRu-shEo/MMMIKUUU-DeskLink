package com.mmmikuuu.desklink.overlay

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import com.mmmikuuu.desklink.util.Dp
import kotlin.math.roundToInt

/**
 * 悬浮窗几何工具（任务书 §9.3，任务 14 的骨架）。
 *
 * 这个文件只做三件事，全部是纯计算，**不创建任何窗口、不注册任何监听**：
 * 1. 安全区 / 整屏矩形：用 WindowManager.currentWindowMetrics 读窗口矩形，
 *    安全区再扣掉状态栏 / 导航栏 / 刘海；
 * 2. dp 与 px 互相换算：生产环境一律走 util/Dp.kt 这个唯一入口，另外提供不依赖 Context 的纯函数给单测；
 * 3. 边界钳制：最小 80×48dp，最大不超安全区。
 *
 * ### 任务 16 / 90B 去重结论（这里是**唯一**入口）
 * 合并前「读屏幕尺寸」这件事有三份代码：
 * - 本文件的 [safeAreaPx] / [safeAreaDp]（任务 14 新建）；
 * - SidebarView.readSafeArea + readLegacySafeArea（任务 09）；
 * - FloatingPanelView.readScreenBounds（任务 10）。
 *
 * 合并后的分工：
 * - [safeAreaPx(context)]：唯一的安全区实现（含 API 30 以下的 displayMetrics 兜底）。
 *   SidebarView 的安全区读数已经改为转调本方法，不再自己写一遍 WindowMetrics；
 * - [safeAreaPx(context, view, portrait)]：任务 90B 把「窗口 attach 之后用 rootWindowInsets 校准」
 *   也收进了本文件。原来 SidebarView 自己留了一份 mergeSafeArea，虽然语义是「真机补偿」，
 *   但本质上仍是同一套安全区算法的第二个实现；现在全工程只有本文件算安全区；
 * - [screenBoundsPx]：唯一的「整屏矩形」实现。FloatingPanelView 要「屏幕居中」，
 *   用的是整屏矩形（面板居中天然避开系统栏），不是安全区，所以是另一个语义、但共用同一套读取代码。
 *
 * 为什么要按方向校正：本机 HyperOS 在旋转瞬间会从 applicationContext 读到**上一个方向**的
 * bounds 与 insets（任务 09 实测：横屏时 statusBars 仍报在 top=138）。如果横屏时还拿竖屏的
 * 1440 宽当右边缘，小条 x 就会算到 3200 宽屏幕的正中间 —— 这正是任务 90B 要修的「横屏一块砖」。
 * 校正办法见 [safeAreaPx(context, view, portrait)] 的注释。
 */
// 预留：默认关闭，启用见 README
// StaticFieldLeak：缓存的窗口上下文由 Application 派生、进程级存活，不持有 Activity；
// 缓存它只是避免每次几何计算都做一次 createWindowContext 的 binder 调用。
@SuppressLint("StaticFieldLeak")
object OverlayGeometryHelper {

    /** 日志 tag：adb logcat -s OverlayGeometry。 */
    private const val TAG: String = "OverlayGeometry"

    /**
     * 「窗口上下文」缓存（任务 90G）。
     *
     * 为什么需要它：Android 12+ 起，在**非视觉上下文**（Application / Service / displayContext）上
     * 调 getSystemService(WINDOW_SERVICE) 会触发 StrictMode 的 IncorrectContextUseViolation
     * （AOSP ContextImpl.getSystemService 里 WINDOW_SERVICE 且 !isUiContext() 的那条判断）。
     * WindowMetrics 只有用 Activity 或 createWindowContext(...) 得到的 WindowManager 读才不违规。
     *
     * 缓存按 displayId 区分：悬浮窗都绑在默认显示器上，正常情况下只会建一次；
     * 外接显示器切换时才重建。窗口上下文由 Application 派生，进程级存活，不会泄漏 Activity。
     */
    private val windowContextLock = Any()
    private var cachedWindowContext: Context? = null
    private var cachedWindowContextDisplayId: Int = -1

    /** 窗口最小宽度（dp），任务书 §9.3。 */
    const val MIN_WIDTH_DP: Int = 80

    /** 窗口最小高度（dp），任务书 §9.3。 */
    const val MIN_HEIGHT_DP: Int = 48

    /**
     * 一个矩形（单位 **dp**，左上角为原点）。
     *
     * 用 dp 是因为这个类只参与「布局计算」与「持久化」；
     * 真正交给 WindowManager 之前，调用方必须用 dpToPx 换成像素。
     */
    data class BoxDp(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    )

    /**
     * 安全区（单位 **dp**），四条边都是「屏幕绝对坐标」。
     *
     * 例：状态栏高 24dp 时，top 就是 24，而不是 0。
     */
    data class SafeAreaDp(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        /** 安全区宽度（dp），保证不为负。 */
        val width: Int get() = (right - left).coerceAtLeast(0)

        /** 安全区高度（dp），保证不为负。 */
        val height: Int get() = (bottom - top).coerceAtLeast(0)

        /** 水平中心线（dp）。 */
        val centerX: Int get() = left + width / 2

        /** 垂直中心线（dp）。 */
        val centerY: Int get() = top + height / 2
    }

    // ------------------------------------------------------------------
    // 整屏矩形 / 安全区
    // ------------------------------------------------------------------

    /**
     * 读「整块屏幕」的矩形（像素），**不扣任何系统栏**。
     *
     * 这是任务 16 去重后的唯一「整屏尺寸」入口：任务 10 的悬浮控制面板要「屏幕居中」，
     * 用的是整屏矩形（面板居中天然避开状态栏与导航栏），不是安全区。
     *
     * Android 11（API 30）起用 WindowManager.currentWindowMetrics.bounds；
     * 取不到（低版本 / 个别 ROM 抛异常 / 返回 0×0）时退回 displayMetrics。
     */
    fun screenBoundsPx(context: Context): Rect = screenBoundsPx(context, null)

    /**
     * 读整屏矩形，并显式指定「从哪个视图的窗口读」。
     *
     * 任务 90G：WindowMetrics 必须用视觉上下文的 WindowManager 读（见 [metricsContext]）。
     * 已经 attach 的视图传 [view]；还没建视图（例如窗口参数计算阶段）传 null，
     * helper 会自动创建 / 复用默认显示器上的窗口上下文。
     */
    fun screenBoundsPx(context: Context, view: View?): Rect {
        val snapshot = readMetricsSnapshot(context, view)
        if (snapshot != null) return Rect(snapshot.bounds)
        return displayBoundsPx(context)
    }

    /**
     * 读当前屏幕的安全区（像素）。
     *
     * Android 11（API 30）起用 WindowManager.currentWindowMetrics：
     * - WindowMetrics.bounds 是整块窗口矩形；
     * - getInsetsIgnoringVisibility 把「暂时隐藏的系统栏」也算进来，
     *   这样下拉通知栏 / 全屏手势临时隐藏导航栏时安全区不会跳来跳去。
     *
     * 扣的是 statusBars + navigationBars + displayCutout（与任务 09 原来的口径逐项一致；
     * 这里不用 systemBars()，因为它还包含 captionBar，多窗口/自由窗口下会让安全区凭空缩一截）。
     *
     * API 30 以下没有 WindowMetrics，退回 DisplayMetrics + 系统资源里的栏高度。
     * 最低支持 API 26，所以这条兜底路径必须真实可用，不能只写 TODO。
     */
    fun safeAreaPx(context: Context): Rect = safeAreaPxFromMetrics(context, null)

    /**
     * 安全区的实际读取（任务 90G 抽出）：把「视图窗口」透传给 WindowMetrics 读取。
     *
     * 除 WindowManager 的来源之外，扣 insets 的算法与 90B 逐字一致，
     * 所以小条 / 面板的几何数值不会因为这次 StrictMode 修复而改变。
     */
    private fun safeAreaPxFromMetrics(context: Context, view: View?): Rect {
        val snapshot = readMetricsSnapshot(context, view)
        if (snapshot != null) {
            val bounds = Rect(snapshot.bounds)
            bounds.left += snapshot.insetLeft
            bounds.top += snapshot.insetTop
            bounds.right -= snapshot.insetRight
            bounds.bottom -= snapshot.insetBottom
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds
            }
        }
        return legacySafeAreaPx(context)
    }

    /**
     * 读指定方向的安全区（像素），**还没有窗口**时用。
     *
     * 如果 [safeAreaPx] 算出来的形状和 [portrait] 不一致（旋转瞬间 WindowMetrics 还停在旧方向），
     * 这里先把整屏矩形摆正，返回**整屏可用区**（不扣 insets），绝不返回旧方向的右边；
     * 等窗口 attach 后由 [safeAreaPx(context, view, portrait)] 再按真实 insets 校准。
     *
     * 这样即使第一次拿到的是旧方向数据，小条也不会被摆到 3200 宽屏幕的正中间，
     * 最多是暂时贴着屏幕最右边一帧（随后被 attach 校准）。
     */
    fun safeAreaPx(context: Context, portrait: Boolean): Rect {
        val metricsArea = safeAreaPxFromMetrics(context, null)
        if (matchesOrientation(metricsArea, portrait)) return metricsArea
        return orientBounds(screenBoundsPx(context, null), portrait)
    }

    /**
     * 读「已经 attach 的悬浮窗」当前方向的安全区（像素）。
     *
     * 任务 90B：把原来 SidebarView 里的「attach 后用 rootWindowInsets 再校准一次」收进本文件，
     * 这样全工程只有一套安全区算法。两道校正都是为了修「横屏小条跑到屏幕中间」：
     *
     * 1. **整屏矩形按当前方向摆正**：WindowMetrics 在旋转瞬间可能还是上一个方向的 1440×3200；
     *    如果当前是横屏（portrait=false），先把矩形交换成 3200×1440，再扣 insets。
     * 2. **形状不一致就丢弃 WindowMetrics 的安全区**：如果 [safeAreaPx] 算出来的区域
     *    仍然是竖屏形状（高 > 宽），说明它读到的是旧方向，此时只用「摆正后的整屏矩形扣窗口 insets」，
     *    绝不把旧方向的右边（1440）并进来 —— 并进来就会得到 x=1398 的屏幕中间位置。
     *
     * 方向一致时仍按任务 09 的老口径「两路取更保守的一边」（上/左取大、下/右取小），
     * 因为 HyperOS 横屏时可能把刘海 inset 报在 top=138 而不是 left=138；宁可留白，也不越界。
     *
     * @param view 已 attach 的悬浮窗根视图；null（还没 attach）时退回 [safeAreaPx]
     * @param portrait 当前方向，由配置回调给出，比 applicationContext 的配置更及时
     */
    fun safeAreaPx(context: Context, view: View?, portrait: Boolean): Rect {
        // 任务 90G：有视图时用视图所在的窗口上下文读 WindowMetrics（不触发 StrictMode）
        val metricsArea = safeAreaPxFromMetrics(context, view)
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return safeAreaPx(context, portrait)
        }
        val windowInsets = view.rootWindowInsets ?: return safeAreaPx(context, portrait)
        val insets = windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or
                WindowInsets.Type.navigationBars() or
                WindowInsets.Type.displayCutout()
        )
        if (insets.left == 0 && insets.top == 0 && insets.right == 0 && insets.bottom == 0) {
            // 窗口还没真正布局：insets 全 0 时用它会把状态栏也算进安全区。
            // 如果 WindowMetrics 还是旧方向，至少把整屏矩形摆正（见 safeAreaPx(context, portrait)），
            // 绝不拿旧方向的右边当右边缘。
            return safeAreaPx(context, portrait)
        }

        val bounds = orientBounds(screenBoundsPx(context, view), portrait)
        val fromWindow = Rect(
            bounds.left + insets.left,
            bounds.top + insets.top,
            bounds.right - insets.right,
            bounds.bottom - insets.bottom
        )
        if (fromWindow.width() <= 0 || fromWindow.height() <= 0) {
            return safeAreaPx(context, portrait)
        }

        if (!matchesOrientation(metricsArea, portrait)) {
            // WindowMetrics 还是旧方向：整屏矩形已经摆正、窗口 insets 也是当前方向的，直接采用
            return fromWindow
        }
        return Rect(
            maxOf(metricsArea.left, fromWindow.left),
            maxOf(metricsArea.top, fromWindow.top),
            minOf(metricsArea.right, fromWindow.right),
            minOf(metricsArea.bottom, fromWindow.bottom)
        )
    }

    /**
     * 把整屏矩形摆正到指定方向：方向不一致时交换宽高（左上角保持不变）。
     *
     * 只处理「整块屏幕」这种从 (0,0) 开始的矩形；本工程的悬浮窗都绑在默认显示器上，
     * 不会出现分屏偏移，所以这样交换是安全的。
     */
    private fun orientBounds(bounds: Rect, portrait: Boolean): Rect {
        val boundsPortrait = bounds.height() >= bounds.width()
        if (boundsPortrait == portrait) return Rect(bounds)
        return Rect(
            bounds.left,
            bounds.top,
            bounds.left + bounds.height(),
            bounds.top + bounds.width()
        )
    }

    /** 这个矩形是不是指定方向的形状（高 >= 宽 = 竖屏）。 */
    private fun matchesOrientation(area: Rect, portrait: Boolean): Boolean {
        return portrait == (area.height() >= area.width())
    }

    /**
     * 一次 WindowMetrics 读取的结果（像素）。
     *
     * 为什么不直接把 WindowMetrics 返回出去：WindowMetrics 是 API 30 才有的类，
     * 出现在方法签名里会让 lint 的 NewApi 在 API 26 的最低版本上直接报错。
     * 这里只把要用的四个 insets 与矩形搬出来，类型不越过版本判断。
     */
    private class MetricsSnapshot(
        val bounds: Rect,
        val insetLeft: Int,
        val insetTop: Int,
        val insetRight: Int,
        val insetBottom: Int
    )

    /**
     * 读 WindowMetrics（整屏矩形 + 忽略可见性的系统栏 insets）。
     *
     * **只有**「API 30+ 且真的读到了非空矩形」才返回非 null。必须区分「读到 WindowMetrics」
     * 和「退回 displayMetrics」：displayMetrics 在 API 30 以下本身就是去掉系统栏之后的可用区域，
     * 如果再减一次 insets 就会减两遍，安全区会莫名少一整条状态栏。所以调用方要先确认
     * 拿到的是真正的 WindowMetrics，再决定要不要扣 insets。
     */
    private fun readMetricsSnapshot(context: Context, view: View?): MetricsSnapshot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val wm = windowManagerForMetrics(context, view) ?: return null
        return try {
            val metrics = wm.currentWindowMetrics
            val bounds = Rect(metrics.bounds)
            if (bounds.width() <= 0 || bounds.height() <= 0) {
                null
            } else {
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.navigationBars() or
                        WindowInsets.Type.displayCutout()
                )
                MetricsSnapshot(
                    bounds = bounds,
                    insetLeft = insets.left,
                    insetTop = insets.top,
                    insetRight = insets.right,
                    insetBottom = insets.bottom
                )
            }
        } catch (e: Exception) {
            // 个别 ROM 的 WindowMetrics 会抛异常：不能因此让悬浮窗整块不可用，交给调用方兜底
            Log.w(TAG, "读取 WindowMetrics 失败，退回 displayMetrics：${e.message}")
            null
        }
    }

    /**
     * 取一个**视觉上下文**的 WindowManager，专门用来读 WindowMetrics（任务 90G）。
     *
     * 优先级（与任务书一致）：
     * 1. 视图自己的上下文是 Activity → 直接用它（最标准的视觉上下文）；
     * 2. 其它情况 → 用 createWindowContext(display, TYPE_APPLICATION_OVERLAY, null) 新建 / 复用；
     * 3. API 30 以下没有窗口上下文，也没有 Android 12+ 的这条 StrictMode 检查 → 原样退回。
     *
     * 为什么不能直接用 view.context：本工程的 ComposeView 是 ComposeOverlayHost 用
     * applicationContext 创建的（见 ComposeOverlayHost.attach），view.context 本身仍是
     * Application 上下文，拿它取 WindowManager 依然会触发同一条违规。
     * 这里只换 WindowManager 的来源，不改 insets / bounds 的算法。
     */
    private fun windowManagerForMetrics(context: Context, view: View?): WindowManager? {
        val visualContext = metricsContext(context, view)
        return try {
            visualContext.getSystemService(WindowManager::class.java)
        } catch (e: Exception) {
            Log.w(TAG, "取 WindowManager 失败（上下文=${visualContext.javaClass.simpleName}）：${e.message}")
            null
        }
    }

    /** 解析「读 WindowMetrics 用的视觉上下文」；同一显示器只建一次窗口上下文。 */
    private fun metricsContext(context: Context, view: View?): Context {
        // ① 视图上下文本身是 Activity 时直接使用（常见于以后把内容挂在 Activity 上的场景）
        val anchor = view?.context ?: context
        if (anchor is Activity) return anchor

        // ② API 30 以下没有窗口上下文；Android 12+ 的 StrictMode 检查也不会出现，退回原上下文
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return anchor

        val display = displayOf(anchor, view) ?: return anchor
        synchronized(windowContextLock) {
            val cached = cachedWindowContext
            if (cached != null && cachedWindowContextDisplayId == display.displayId) {
                return cached
            }
            val created = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // API 31+：直接按显示器建窗口上下文
                    anchor.createWindowContext(
                        display,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        null
                    )
                } else {
                    // API 30：没有「显示器版」重载，先建 displayContext 再建窗口上下文
                    anchor.createDisplayContext(display).createWindowContext(
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        null
                    )
                }
            } catch (e: Exception) {
                // 个别 ROM 可能不允许这里建窗口上下文：退回原上下文，功能不能因此整块不可用
                Log.w(TAG, "创建窗口上下文失败，退回原上下文：${e.message}")
                null
            }
            if (created != null) {
                cachedWindowContext = created
                cachedWindowContextDisplayId = display.displayId
                return created
            }
            return anchor
        }
    }

    /** 取视图所在显示器；视图还没 attach（或没有视图）时用默认显示器。 */
    private fun displayOf(context: Context, view: View?): Display? {
        val fromView = view?.display
        if (fromView != null) return fromView
        val displayManager = context.getSystemService(DisplayManager::class.java) ?: return null
        return displayManager.getDisplay(Display.DEFAULT_DISPLAY)
    }

    /** displayMetrics 兜底：整屏像素（API 30 以下，或 WindowMetrics 不可用）。 */
    private fun displayBoundsPx(context: Context): Rect {
        val metrics = context.resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    /** API 30 以下的安全区兜底：屏幕尺寸减去从系统资源读到的状态栏 / 导航栏高度。 */
    @Suppress("DEPRECATION")
    private fun legacySafeAreaPx(context: Context): Rect {
        val metrics = context.resources.displayMetrics
        val rect = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        val statusBar = systemDimen(context, "status_bar_height")
        val navBar = systemDimen(context, "navigation_bar_height")
        rect.top += statusBar
        rect.bottom -= navBar
        if (rect.bottom <= rect.top) {
            // 竖屏/分屏极端情况下算出来是负的：退回整屏，至少能显示
            return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        return rect
    }

    /** 读 Android 系统自带的尺寸资源；读不到返回 0。 */
    private fun systemDimen(context: Context, name: String): Int {
        val id = context.resources.getIdentifier(name, "dimen", "android")
        if (id <= 0) return 0
        return try {
            context.resources.getDimensionPixelSize(id)
        } catch (e: Exception) {
            0
        }
    }

    /** 读当前屏幕的安全区（dp）。 */
    fun safeAreaDp(context: Context): SafeAreaDp {
        val px = safeAreaPx(context)
        val density = context.resources.displayMetrics.density
        return SafeAreaDp(
            left = pxToDp(px.left, density),
            top = pxToDp(px.top, density),
            right = pxToDp(px.right, density),
            bottom = pxToDp(px.bottom, density)
        )
    }

    // ------------------------------------------------------------------
    // dp 与 px
    // ------------------------------------------------------------------

    /**
     * dp → px（生产入口，走 util/Dp.kt）。
     *
     * 全工程只允许 Dp.kt 碰密度值；这里只是转调，不重复实现。
     */
    fun dpToPx(context: Context, dp: Int): Int = Dp.px(context, dp)

    /** px → dp（生产入口，走 util/Dp.kt）。 */
    fun pxToDp(context: Context, px: Int): Int = Dp.toDp(context, px)

    /**
     * dp → px 的纯函数版本（不依赖 Context，供几何单测使用）。
     *
     * 取整规则与 Dp.px 一致（四舍五入）；生产界面仍应优先用带 Context 的重载。
     */
    fun dpToPx(dp: Int, density: Float): Int {
        if (density <= 0f) return dp
        return (dp * density).roundToInt()
    }

    /** px → dp 的纯函数版本（不依赖 Context，供几何单测使用）。 */
    fun pxToDp(px: Int, density: Float): Int {
        if (density <= 0f) return px
        return (px / density).roundToInt()
    }

    // ------------------------------------------------------------------
    // 钳制
    // ------------------------------------------------------------------

    /**
     * 把一个矩形钳进安全区，并保证不小于 MIN_WIDTH_DP × MIN_HEIGHT_DP。
     *
     * 两条规则谁优先：
     * 1. **最小尺寸优先**。如果安全区本身比 80×48dp 还小（分屏、折叠屏内屏等极端情况），
     *    窗口保持最小尺寸并贴住安全区左上角，不做二次缩小（否则内容会被裁成一条线）；
     * 2. 其余情况左上角必须落在安全区里，右下角不能超出安全区。
     *
     * @return 新的矩形；原对象不会被修改（data class 的 copy）
     */
    fun clampDp(box: BoxDp, safe: SafeAreaDp): BoxDp {
        // 安全区比最小尺寸还小时，上限就按最小尺寸算，保证 coerceIn 的上下界合法
        val maxWidth = safe.width.coerceAtLeast(MIN_WIDTH_DP)
        val maxHeight = safe.height.coerceAtLeast(MIN_HEIGHT_DP)

        val width = box.width.coerceIn(MIN_WIDTH_DP, maxWidth)
        val height = box.height.coerceIn(MIN_HEIGHT_DP, maxHeight)

        val maxX = (safe.right - width).coerceAtLeast(safe.left)
        val maxY = (safe.bottom - height).coerceAtLeast(safe.top)

        return BoxDp(
            x = box.x.coerceIn(safe.left, maxX),
            y = box.y.coerceIn(safe.top, maxY),
            width = width,
            height = height
        )
    }

    /** 把 BoxDp 换成像素坐标，方便直接填 WindowParams。 */
    fun toPx(box: BoxDp, density: Float): BoxDpPx = BoxDpPx(
        x = dpToPx(box.x, density),
        y = dpToPx(box.y, density),
        width = dpToPx(box.width, density),
        height = dpToPx(box.height, density)
    )

    /** 像素版矩形，只用于「算完几何、交给窗口」这一步。 */
    data class BoxDpPx(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    )
}
