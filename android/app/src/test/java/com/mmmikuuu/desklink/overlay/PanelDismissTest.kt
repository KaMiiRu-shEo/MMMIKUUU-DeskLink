package com.mmmikuuu.desklink.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板关闭策略与跟手/回程的 JVM 单测（任务 90JB 验收 ②③⑤）。
 *
 * 三条关闭路径（点外 / 10 秒自收 / 向左滑）必须**同一条**「先回程、再移除」；
 * reduceMotion=true 时任何一条都**不许调动画器**（直接移除）。
 */
class PanelDismissTest {

    /** 竖屏面板最终左边界（(1440 - 1120) / 2）。 */
    private val panelLeftPx = 160

    /** 竖屏面板宽度（320dp × 3.5）。 */
    private val panelWidthPx = 1120

    /** 面板整块藏在左侧时的 translationX：-(160 + 1120)。 */
    private val exitTranslationPx = -1280f

    /** 真机密度。 */
    private val density = 3.5f

    /** 三条用户关闭路径都必须「先动画、再移除」，且时长 ≤250ms。 */
    @Test
    fun threeUserClosePaths_allFlyBackBeforeRemove() {
        val triggers = listOf(
            PanelCloseTrigger.OUTSIDE,
            PanelCloseTrigger.AUTO_HIDE,
            PanelCloseTrigger.SWIPE_LEFT
        )
        for (trigger in triggers) {
            val plan = PanelDismissLogic.plan(
                trigger = trigger,
                currentTranslationPx = 0f,
                exitTranslationPx = exitTranslationPx,
                reduceMotion = false
            )
            assertTrue(trigger.label + " 必须先播回程动画", plan.animate)
            assertTrue(trigger.label + " 必须动画结束后才移除", plan.removeAfterAnimation)
            assertTrue(
                trigger.label + " 回程时长必须在 1..250ms，实际 " + plan.durationMs,
                plan.durationMs in 1L..250L
            )
            assertEquals(exitTranslationPx, plan.endTranslationPx, 0.0001f)
        }
    }

    /** 三条路径 + 其余路径，reduceMotion=true 时一律不播动画、时长为 0。 */
    @Test
    fun reduceMotion_neverAnimatesForAnyPath() {
        for (trigger in PanelCloseTrigger.values()) {
            val plan = PanelDismissLogic.plan(trigger, 0f, exitTranslationPx, reduceMotion = true)
            assertFalse(trigger.label + " 在 reduceMotion 下不许调动画器", plan.animate)
            assertEquals(0L, plan.durationMs)
        }
    }

    /** 服务销毁类「直接收起」不交给用户等待：没有动画，立即移除。 */
    @Test
    fun otherTrigger_removesImmediately() {
        val plan = PanelDismissLogic.plan(
            trigger = PanelCloseTrigger.OTHER,
            currentTranslationPx = 0f,
            exitTranslationPx = exitTranslationPx,
            reduceMotion = false
        )
        assertFalse(plan.animate)
        assertEquals(0L, plan.durationMs)
    }

    /** 已经贴到回程终点时不需要再播一次空动画。 */
    @Test
    fun alreadyAtExit_noAnimation() {
        val plan = PanelDismissLogic.plan(
            trigger = PanelCloseTrigger.OUTSIDE,
            currentTranslationPx = exitTranslationPx,
            exitTranslationPx = exitTranslationPx,
            reduceMotion = false
        )
        assertFalse(plan.animate)
        assertEquals(0L, plan.durationMs)
    }

    /** 回程时长随距离缩放，但任何情况下都不超过 250ms。 */
    @Test
    fun returnDuration_scalesWithinBudget() {
        // 从居中位置（0）飞回整块出屏：距离最远，用满 250ms
        assertEquals(250L, PanelFlyIn.returnDurationMs(0f, exitTranslationPx))
        // 已经在终点：不需要动画
        assertEquals(0L, PanelFlyIn.returnDurationMs(exitTranslationPx, exitTranslationPx))
        // 拖到一半再关：时长落在 [120, 250]
        val half = PanelFlyIn.returnDurationMs(exitTranslationPx / 2f, exitTranslationPx)
        assertTrue("半程时长应在 120..250，实际 " + half, half in 120L..250L)
        // 离终点很近：仍不小于 120ms（避免看起来像瞬移）
        val near = PanelFlyIn.returnDurationMs(exitTranslationPx + 1f, exitTranslationPx)
        assertTrue("接近终点也应 ≥120ms，实际 " + near, near >= 120L)
        assertTrue(near <= 250L)
    }

    /** 回程终点必须让面板整块出屏：左边界 + 平移 + 宽度 = 0。 */
    @Test
    fun exitTranslation_putsPanelFullyOffLeft() {
        val exit = PanelFlyIn.exitTranslationPx(panelLeftPx, panelWidthPx)
        assertEquals(exitTranslationPx, exit, 0.0001f)
        assertEquals(0f, panelLeftPx + exit + panelWidthPx, 0.0001f)
    }

    /** 跟手平移：不越过最终位置 0，也不比「整块藏在左侧」更左。 */
    @Test
    fun followTranslation_clampsBetweenOffscreenAndOpen() {
        val start = PanelFlyIn.exitTranslationPx(panelLeftPx, panelWidthPx)
        // 手指往左拉：平移不会比起点更左
        assertEquals(start, PanelFlyIn.followTranslation(start, -50f), 0.0001f)
        // 手指往右 200px：平移 +200
        assertEquals(start + 200f, PanelFlyIn.followTranslation(start, 200f), 0.0001f)
        // 手指拖到底：最多到 0
        assertEquals(0f, PanelFlyIn.followTranslation(start, 99999f), 0.0001f)
    }

    /** 面板上「向外（左）滑」的关闭阈值是 64dp（含边界）。 */
    @Test
    fun swipeClose_threshold64dp() {
        assertTrue(PanelFlyIn.shouldCloseBySwipe(-64f * density, density))
        assertFalse(PanelFlyIn.shouldCloseBySwipe(-63.9f * density, density))
        // 向右滑不是关闭
        assertFalse(PanelFlyIn.shouldCloseBySwipe(64f * density, density))
    }

    /** 面板刚出现的前 350ms 忽略 ACTION_OUTSIDE（跟手中途挂窗口时不被系统补发事件误关）。 */
    @Test
    fun outsideGrace_ignoresEarlyOutsideTouch() {
        assertTrue(PanelFlyIn.shouldIgnoreOutsideTouch(0L))
        assertTrue(PanelFlyIn.shouldIgnoreOutsideTouch(349L))
        assertFalse(PanelFlyIn.shouldIgnoreOutsideTouch(350L))
        assertFalse(PanelFlyIn.shouldIgnoreOutsideTouch(1000L))
    }

    /** 入场：reduceMotion=true 时 plan 明确为「不调动画器、时长 0」。 */
    @Test
    fun entryReduceMotion_neverCreatesAnimator() {
        val reduced = PanelFlyIn.entryPlan(reduceMotion = true)
        assertFalse(reduced.animate)
        assertEquals(0L, reduced.durationMs)

        val normal = PanelFlyIn.entryPlan(reduceMotion = false)
        assertTrue(normal.animate)
        assertEquals(300L, normal.durationMs)
    }
}
