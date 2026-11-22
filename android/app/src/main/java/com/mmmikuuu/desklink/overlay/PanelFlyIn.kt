package com.mmmikuuu.desklink.overlay

import android.util.Log
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 悬浮面板的「从边缘飞入 / 跟手 / 回程」动画规则（任务 90G 创建，任务 90JB 扩展）。
 *
 * ### 为什么单独一个文件
 * 1. **方向与时长都是纯计算**：面板从哪条边飞入、跟手时平移多少、松手回程多久，
 *    全部只跟像素和阈值有关。抽成纯函数后，JVM 单测可以直接锁住边界，
 *    不用上真机量像素；
 * 2. **动画只用平台 API**：ViewPropertyAnimator（translationX + alpha），
 *    没有引入任何动画库，也没有在 Compose 里手写插值；
 * 3. **窗口最终位置不变**：动画只改 View 的 translationX / alpha，窗口本身仍然在
 *    FloatingPanelView.windowParams() 算好的「屏幕居中」位置，
 *    不存在「先 hide 再重建窗口换位置」。
 *
 * 任务 90JB 的口径：
 * - 入口在**左边缘**，面板从左侧飞入，关闭时**飞回左边缘**再 removeView；
 * - 按住向右拖时面板跟手（只改 translationX），松手按 25% 屏宽或速度阈值吸附；
 * - reduceMotion=true 时**不调动画器**（入场瞬时、回程直接移除）。
 *
 * 时间常数是验收硬指标，改它要同步改报告与人工验收口径：
 * - 入场 [DURATION_MS] = 300ms（沿用 90G，轻点打开面板）；
 * - 跟手松手吸附 [SETTLE_MS] = 200ms；
 * - 回程最强 [RETURN_MAX_MS] = 250ms（任务卡上限）。
 */
internal object PanelFlyIn {

    /** 日志 tag：adb logcat -s PanelFlyIn。 */
    private const val TAG = "PanelFlyIn"

    /** 入场动画时长（毫秒）：轻点打开面板时从边缘飞入。 */
    const val DURATION_MS: Long = 300L

    /** 跟手松手后吸附到居中的时长（毫秒）。 */
    const val SETTLE_MS: Long = 200L

    /** 回程动画的**上限**（毫秒）：任务 90JB 要求 ≤250ms。 */
    const val RETURN_MAX_MS: Long = 250L

    /** 回程动画的**下限**（毫秒）：距离再短也留一点过程，避免看起来像瞬移。 */
    const val RETURN_MIN_MS: Long = 120L

    /** 向左滑关闭的位移阈值（dp）：从面板上向左滑超过它就算「向外滑」。 */
    const val SWIPE_CLOSE_DP: Float = 64f

    /**
     * 面板刚出现时的「点外忽略窗口」（毫秒）。
     *
     * 为什么需要：按住拖出时面板是在手指按下之后才挂上窗口的，
     * 个别 ROM 会给刚创建的窗口补发一个 ACTION_OUTSIDE；不加这个窗口，
     * 面板会在跟手刚开始的一瞬间被自己关上。
     */
    const val OUTSIDE_GRACE_MS: Long = 350L

    /**
     * 面板出现后的前 [OUTSIDE_GRACE_MS] 毫秒内，点外事件一律忽略。
     *
     * @param elapsedSinceCreateMs 从面板 oncreate 到收到 ACTION_OUTSIDE 的毫秒数
     */
    fun shouldIgnoreOutsideTouch(elapsedSinceCreateMs: Long): Boolean =
        elapsedSinceCreateMs < OUTSIDE_GRACE_MS

    /** 小条 / 热区所在的边：面板从这一侧平移进来。 */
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
     * 入场动画的「要不要动、动多久」（纯数据）。
     *
     * 单独抽出来是为了让 reduceMotion 的降级可以被 JVM 单测锁住：
     * 不开动效时 [animate] 必须为 false、[durationMs] 必须为 0，**不许调动画器**。
     */
    data class EntryPlan(
        val animate: Boolean,
        val durationMs: Long
    )

    /**
     * 根据入口窗口判断飞入方向。
     *
     * 用窗口**中心**与屏幕中心比较，而不是拖动方向：用户可能只是原地轻点，
     * 方向都应该跟着「入口在哪」走。任务 90JB 的入口固定在左边缘。
     *
     * @param sidebarLeftPx 入口窗口左边界（px，整屏坐标）
     * @param sidebarWidthPx 入口窗口宽度（px）
     * @param screenWidthPx 屏幕宽度（px）
     * @return 中心在屏幕左半边 → [Edge.LEFT]；否则 [Edge.RIGHT]（正中间按右侧处理）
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
     * 面板显示入口用的重载：入口窗口可能不在显示（拿不到窗口位置）。
     *
     * 任务 90JB 起入口固定在**左边缘**，所以拿不到锚点时按 [Edge.LEFT] 兜底
     * （90G 的小条常驻右边缘，当时的兜底是 RIGHT；本卡已按新口径改掉）。
     */
    fun planForSidebar(
        sidebarLeftPx: Int?,
        sidebarWidthPx: Int?,
        panelLeftPx: Int,
        panelWidthPx: Int,
        screenWidthPx: Int
    ): Plan {
        val edge = if (sidebarLeftPx == null) {
            Edge.LEFT
        } else {
            edgeForSidebar(sidebarLeftPx, sidebarWidthPx ?: 0, screenWidthPx)
        }
        return planFor(edge, panelLeftPx, panelWidthPx, screenWidthPx)
    }

    /**
     * 在窗口 attach **之前**把视图摆到动画起点（轻点入场用）。
     *
     * 先摆好再 addView，第一帧就是「透明 + 屏幕外」，不会出现「先闪一下完整面板再飞入」。
     */
    fun applyStart(view: View, plan: Plan) {
        view.alpha = 0f
        view.translationX = plan.startTranslationXPx
    }

    /**
     * 在窗口 attach **之前**把视图摆到「跟手起点」（按住拖出用）。
     *
     * 与 [applyStart] 的区别：alpha 保持 1。跟手是用户手指在拉，面板应该按手指露出来，
     * 而不是先透明再淡入（那样会看到一半是空的）。
     */
    fun applyFollowStart(view: View, plan: Plan) {
        view.alpha = 1f
        view.translationX = plan.startTranslationXPx
    }

    /** 入场要不要动、动多久：reduceMotion=true 时不许调动画器。 */
    fun entryPlan(reduceMotion: Boolean): EntryPlan =
        if (reduceMotion) {
            EntryPlan(animate = false, durationMs = 0L)
        } else {
            EntryPlan(animate = true, durationMs = DURATION_MS)
        }

    /**
     * 播放入场动画（必须在窗口 attach 之后调用）。
     *
     * @param reduceMotion 设置里的「减少动效」；true 时直接摆到最终状态，**不创建动画器**
     */
    fun play(view: View, plan: Plan, reduceMotion: Boolean = false) {
        if (!view.isAttachedToWindow) {
            // 视图在动画开始前就被移除了（例如面板刚弹出就被收起）：直接放弃，不改任何状态
            Log.w(TAG, "面板还没 attach 就要求播放入场动画，本次跳过")
            return
        }
        val entry = entryPlan(reduceMotion)
        view.animate().cancel()
        if (!entry.animate) {
            view.alpha = 1f
            view.translationX = 0f
            Log.i(TAG, "面板入场：reduceMotion=true，瞬时显示（不调动画器）")
            return
        }
        applyStart(view, plan)
        view.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(entry.durationMs)
            .setInterpolator(DecelerateInterpolator())
            .start()
        Log.i(
            TAG,
            "面板入场：从" + plan.edge.displayName() + "侧飞入，起始平移=" +
                plan.startTranslationXPx + "px → 0，时长=" + entry.durationMs + "ms，alpha 0 → 1"
        )
    }

    /**
     * 跟手时面板的 translationX（纯函数）。
     *
     * 起点是「整块在屏幕外」[startTranslationPx]，手指往右移多少，面板就跟着往右移多少；
     * 上限是 0（最终居中位置），下限是起点（手指往回拖也不会把面板拖得更远）。
     *
     * @param startTranslationPx 面板完全藏到左边时的 translationX（负值）
     * @param dragXPx 从按下点开始累计的横向位移（px，右为正）
     */
    fun followTranslation(startTranslationPx: Float, dragXPx: Float): Float {
        val lower = minOf(startTranslationPx, 0f)
        return (startTranslationPx + dragXPx).coerceIn(lower, 0f)
    }

    /**
     * 面板「整块藏到屏幕左侧」时的 translationX（px）。
     *
     * 面板最终左边界是 panelLeftPx，要让它完全出屏，需要往左挪「左边界 + 宽度」。
     * 入场起点与关闭回程的终点都用这个值。
     */
    fun exitTranslationPx(panelLeftPx: Int, panelWidthPx: Int): Float =
        -(panelLeftPx + panelWidthPx).toFloat()

    /**
     * 回程动画时长（≤250ms，纯函数）。
     *
     * 按「离目标还有多远」线性缩放：从居中位置飞回左侧最远，用满 250ms；
     * 已经滑到一半关闭时用一半时间；已经贴到边界时返回 0（不需要动画）。
     */
    fun returnDurationMs(currentTranslationPx: Float, exitTranslationPx: Float): Long {
        val total = abs(exitTranslationPx)
        if (total <= 0f) return 0L
        val distance = abs(currentTranslationPx - exitTranslationPx).coerceAtMost(total)
        val fraction = distance / total
        if (fraction <= 0f) return 0L
        val duration = RETURN_MIN_MS + (RETURN_MAX_MS - RETURN_MIN_MS) * fraction
        return duration.roundToLong().coerceIn(RETURN_MIN_MS, RETURN_MAX_MS)
    }

    /** 跟手松手后吸附到居中（reduceMotion 时直接归位，不调动画器）。 */
    fun playSettle(view: View, reduceMotion: Boolean = false) {
        if (!view.isAttachedToWindow) return
        view.animate().cancel()
        if (reduceMotion) {
            view.translationX = 0f
            Log.i(TAG, "跟手吸附：reduceMotion=true，瞬时归位（不调动画器）")
            return
        }
        view.animate()
            .translationX(0f)
            .setDuration(SETTLE_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        Log.i(TAG, "跟手吸附：面板平移 " + view.translationX + "px → 0，时长=" + SETTLE_MS + "ms")
    }

    /** 从某段平移状态回到「完全打开」（0）；用于面板上向左滑但没到关闭阈值时弹回。 */
    fun animateBackToOpen(view: View, reduceMotion: Boolean = false) {
        if (!view.isAttachedToWindow) return
        view.animate().cancel()
        if (reduceMotion) {
            view.translationX = 0f
            return
        }
        view.animate()
            .translationX(0f)
            .setDuration(SETTLE_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /**
     * 面板上「向外（左）滑」是否达到关闭阈值。
     *
     * @param dragXPx 累计横向位移（px，左为负）
     * @param density 屏幕密度
     */
    fun shouldCloseBySwipe(dragXPx: Float, density: Float): Boolean {
        val d = density.coerceAtLeast(0.1f)
        return dragXPx <= -SWIPE_CLOSE_DP * d
    }
}

/**
 * 面板的关闭触发来源。
 *
 * 任务 90JB 要求三条关闭路径（点外 / 10 秒自收 / 向左滑）都走**同一条**「先播回程再移除」；
 * 这个枚举让「哪条路径」在日志与单测里可见，而不是靠字符串猜。
 *
 * [OTHER] 表示服务销毁等「没有用户等待」的直接收起：不播动画，立即 removeView。
 */
enum class PanelCloseTrigger(
    /** 日志里的中文来源名。 */
    val label: String
) {
    /** 点面板外。 */
    OUTSIDE("点面板外"),

    /** 10 秒无操作自动收起。 */
    AUTO_HIDE("10 秒无操作"),

    /** 在面板上向左滑。 */
    SWIPE_LEFT("向左滑"),

    /** 点了面板里的按钮（按钮自己会请求收起）。 */
    BUTTON("点了面板按钮"),

    /** 屏幕旋转。 */
    ROTATION("屏幕旋转"),

    /** 按住拖出后松手没到阈值，退回左边缘。 */
    PULL_RETURN("拖动未过半"),

    /** 服务销毁 / 宿主强制收起：不交给用户等待，直接移除。 */
    OTHER("直接收起")
}

/**
 * 一次收起的执行方案（纯数据，可单测）。
 *
 * @param animate true = 先播 [durationMs] 的回程动画，动画结束后才 removeView
 * @param durationMs 回程动画时长（0 表示不播）
 * @param startTranslationPx 收起开始时面板的 translationX
 * @param endTranslationPx 回程终点（面板整块出屏的 translationX）
 */
internal data class PanelDismissPlan(
    val trigger: PanelCloseTrigger,
    val animate: Boolean,
    val durationMs: Long,
    val startTranslationPx: Float,
    val endTranslationPx: Float
) {
    /** 是否「先动画再移除」：三条用户路径都必须为 true（reduceMotion 除外）。 */
    val removeAfterAnimation: Boolean get() = animate
}

/**
 * 收起策略（纯逻辑，可 JVM 单测）。
 *
 * 规则只有三条：
 * 1. reduceMotion=true → 不调动画器，直接移除；
 * 2. 触发来源是 [PanelCloseTrigger.OTHER]（服务销毁）→ 直接移除，不让即将结束的服务等动画；
 * 3. 其余情况（点外 / 10 秒 / 向左滑 / 按钮 / 旋转 / 拖回）→ **先播回程（≤250ms）再移除**。
 */
internal object PanelDismissLogic {

    fun plan(
        trigger: PanelCloseTrigger,
        currentTranslationPx: Float,
        exitTranslationPx: Float,
        reduceMotion: Boolean
    ): PanelDismissPlan {
        val needsMove = currentTranslationPx != exitTranslationPx
        val animate = !reduceMotion && trigger != PanelCloseTrigger.OTHER && needsMove
        val duration = if (animate) {
            PanelFlyIn.returnDurationMs(currentTranslationPx, exitTranslationPx)
        } else {
            0L
        }
        val animateWithDuration = animate && duration > 0L
        return PanelDismissPlan(
            trigger = trigger,
            animate = animateWithDuration,
            durationMs = if (animateWithDuration) duration else 0L,
            startTranslationPx = currentTranslationPx,
            endTranslationPx = exitTranslationPx
        )
    }
}
