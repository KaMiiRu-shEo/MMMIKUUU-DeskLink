package com.mmmikuuu.desklink.overlay

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager
import com.mmmikuuu.desklink.util.Dp
import kotlin.math.roundToInt

/**
 * 悬浮窗几何工具（任务书 §9.3，任务 14 的骨架）。
 *
 * 这个文件只做三件事，全部是纯计算，**不创建任何窗口、不注册任何监听**：
 * 1. 安全区：用 WindowManager.currentWindowMetrics 的窗口矩形扣掉状态栏 / 导航栏 / 刘海；
 * 2. dp 与 px 互相换算：生产环境一律走 util/Dp.kt 这个唯一入口，另外提供不依赖 Context 的纯函数给单测；
 * 3. 边界钳制：最小 80×48dp，最大不超安全区。
 *
 * 为什么要把「安全区」和「钳制」单独抽出来：
 * 侧边小条（任务 09）只关心一条竖条的 y；将来的性能悬浮窗是四边可拖的矩形，
 * 两者都需要同一份「屏幕哪里能放窗口」的答案。放在这里，以后换实现不用改调用方。
 */
// 预留：默认关闭，启用见 README
object OverlayGeometryHelper {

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
    // 安全区
    // ------------------------------------------------------------------

    /**
     * 读当前屏幕的安全区（像素）。
     *
     * Android 11（API 30）起用 WindowManager.currentWindowMetrics：
     * - WindowMetrics.bounds 是整块窗口矩形；
     * - getInsetsIgnoringVisibility 把「暂时隐藏的系统栏」也算进来，
     *   这样下拉通知栏 / 全屏手势临时隐藏导航栏时安全区不会跳来跳去。
     *
     * API 30 以下没有 WindowMetrics，退回 DisplayMetrics + 系统资源里的栏高度。
     * 最低支持 API 26，所以这条兜底路径必须真实可用，不能只写 TODO。
     */
    fun safeAreaPx(context: Context): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = context.getSystemService(WindowManager::class.java)
            if (wm != null) {
                try {
                    val metrics = wm.currentWindowMetrics
                    val bounds = Rect(metrics.bounds)
                    val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                    )
                    bounds.left += insets.left
                    bounds.top += insets.top
                    bounds.right -= insets.right
                    bounds.bottom -= insets.bottom
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        return bounds
                    }
                } catch (e: Exception) {
                    // 个别 ROM 的 WindowMetrics 会抛异常：不能因此让悬浮窗整块不可用，走旧接口兜底
                }
            }
        }
        return legacySafeAreaPx(context)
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
