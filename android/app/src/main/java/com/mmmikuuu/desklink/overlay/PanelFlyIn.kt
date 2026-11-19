package com.mmmikuuu.desklink.overlay

import android.util.Log
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * 悬浮面板的「从边缘飞入中央」入场动画（任务 90G）。
 *
 * ### 为什么单独一个文件
 * 1. **方向判定是纯计算**：面板从小条所在的边（左 / 右）飞进来，方向只由小条窗口的中心 x
 *    与屏幕宽度决定。把它抽成纯函数后，JVM 单测可以直接锁住「小条在最左 → 从左飞入、
 *    最右 → 从右飞入」，不用上真机量像素；
 * 2. **动画只用平台 API**：ViewPropertyAnimator（translationX + alpha，300ms，
 *    DecelerateInterpolator），没有引入任何动画库，也没有在 Compose 里手写插值；
 * 3. **窗口最终位置不变**：动画只改 View 的 translationX / alpha，窗口本身仍然在
 *    FloatingPanelView.windowParams() 算好的「屏幕居中」位置，不存在「先 hide 再重建窗口换位置」。
 *
 * 时间常数 [DURATION_MS] 是验收硬指标（300ms），改它要同步改报告与人工验收口径。
 */
internal object PanelFlyIn {

    /** 日志 tag：adb logcat -s PanelFlyIn。 */
    private const val TAG = "PanelFlyIn"

    /** 入场动画时长（毫秒）：任务书要求约 300ms。 */
    const val DURATION_MS: Long = 300L

    /** 小条所在的边：面板从这一侧平移进来。 */
    enum class Edge {
        /** 屏幕左侧。 */
        LEFT,

        /** 屏幕右侧。 */
        RIGHT;

        /** 日志里的中文方向名。 */
        fun displayName(): String = if (this == LEFT) "左" else "右"
    }

    /**
     * 一次入场动画的方案（纯数据，可直接单测）。
     *
     * @param edge 从哪条边飞入
     * @param startTranslationXPx 起始 translationX（px）；负值 = 面板在最终位置左侧，
     *                            正值 = 右侧；动画结束时统一回到 0
     */
    data class Plan(
        val edge: Edge,
        val startTranslationXPx: Float
    )

    /**
     * 根据小条窗口判断飞入方向。
     *
     * 用小条**窗口中心**与屏幕中心比较，而不是拖动方向：用户可能只是原地轻点，
     * 也可能从右边缘往左拖一点再松手，方向都应该跟着「小条在哪」走。
     *
     * @param sidebarLeftPx 小条窗口左边界（px，整屏坐标）
     * @param sidebarWidthPx 小条窗口宽度（px）
     * @param screenWidthPx 屏幕宽度（px）
     * @return 小条中心在屏幕左半边 → [Edge.LEFT]；否则 [Edge.RIGHT]（正中间按右侧处理）
     */
    fun edgeForSidebar(sidebarLeftPx: Int, sidebarWidthPx: Int, screenWidthPx: Int): Edge {
        if (screenWidthPx <= 0) return Edge.RIGHT
        val center = sidebarLeftPx + sidebarWidthPx / 2
        // 用乘法比较，避免整数除法在奇偶宽度上产生偏差
        return if (center * 2 < screenWidthPx) Edge.LEFT else Edge.RIGHT
    }

    /**
     * 算出场方案的起点：让面板**完全在屏幕外**，再平移到最终位置。
     *
     * - 从左飞入：面板最终的左边界是 panelLeftPx，往左再挪「自身宽度 + 左边距」就整块出屏；
     * - 从右飞入：面板最终的左边界是 panelLeftPx，往右挪「屏幕宽 - 左边界」就整块出屏。
     *
     * @param panelLeftPx 面板最终位置（窗口参数里的 x，px）
     * @param panelWidthPx 面板宽度（px）
     * @param screenWidthPx 屏幕宽度（px）
     */
    fun planFor(
        edge: Edge,
        panelLeftPx: Int,
        panelWidthPx: Int,
        screenWidthPx: Int
    ): Plan {
        val start = when (edge) {
            Edge.LEFT -> -(panelLeftPx + panelWidthPx).toFloat()
            Edge.RIGHT -> (screenWidthPx - panelLeftPx).toFloat()
        }
        return Plan(edge = edge, startTranslationXPx = start)
    }

    /**
     * 面板显示入口用的重载：小条可能不在显示（拿不到窗口位置）。
     *
     * 拿不到小条位置时按右侧处理：小条本来就常驻右边缘，这是最不容易猜错方向的兜底；
     * 同时会写一条日志，方便以后真出现「左侧小条」时排查。
     */
    fun planForSidebar(
        sidebarLeftPx: Int?,
        sidebarWidthPx: Int?,
        panelLeftPx: Int,
        panelWidthPx: Int,
        screenWidthPx: Int
    ): Plan {
        val edge = if (sidebarLeftPx == null) {
            Edge.RIGHT
        } else {
            edgeForSidebar(sidebarLeftPx, sidebarWidthPx ?: 0, screenWidthPx)
        }
        return planFor(edge, panelLeftPx, panelWidthPx, screenWidthPx)
    }

    /**
     * 在窗口 attach **之前**把视图摆到动画起点。
     *
     * 先摆好再 addView，第一帧就是「透明 + 屏幕外」，不会出现「先闪一下完整面板再飞入」。
     */
    fun applyStart(view: View, plan: Plan) {
        view.alpha = 0f
        view.translationX = plan.startTranslationXPx
    }

    /**
     * 播放 300ms 的平移 + 淡入（必须在窗口 attach 之后调用）。
     *
     * 用 ViewPropertyAnimator 而不是 ObjectAnimator：这里是「一次性、不循环」的入场，
     * 平台自带的属性动画就够了，也不需要额外的动画库。
     */
    fun play(view: View, plan: Plan) {
        if (!view.isAttachedToWindow) {
            // 视图在动画开始前就被移除了（例如面板刚弹出就被收起）：直接放弃，不改任何状态
            Log.w(TAG, "面板还没 attach 就要求播放入场动画，本次跳过")
            return
        }
        view.animate().cancel()
        applyStart(view, plan)
        view.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        Log.i(
            TAG,
            "面板入场：从" + plan.edge.displayName() + "侧飞入，起始平移=" +
                plan.startTranslationXPx + "px → 0，时长=" + DURATION_MS + "ms，alpha 0 → 1"
        )
    }
}
