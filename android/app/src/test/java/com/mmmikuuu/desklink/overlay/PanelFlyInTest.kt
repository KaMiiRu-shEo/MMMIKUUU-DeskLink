package com.mmmikuuu.desklink.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 面板飞入方向的 JVM 单测（任务 90G 验收 ③）。
 *
 * 用本机真机像素做样例（屏幕 1440 宽、小条 42px 宽、面板 1120px 宽），
 * 锁住「小条在最左 → 从左飞入、最右 → 从右飞入」，以及起点确实在屏幕外。
 */
class PanelFlyInTest {

    /** 竖屏真机宽度（px）。 */
    private val screenWidthPx = 1440

    /** 小条窗口宽度（12dp × 3.5）。 */
    private val sidebarWidthPx = 42

    /** 竖屏面板宽度（320dp × 3.5）。 */
    private val panelWidthPx = 1120

    /** 面板居中时的左边界：(1440 - 1120) / 2。 */
    private val panelLeftPx = 160

    /** 验收 ③：小条贴左边缘 → 从左侧飞入。 */
    @Test
    fun sidebarAtLeftmost_flyInFromLeft() {
        assertEquals(
            PanelFlyIn.Edge.LEFT,
            PanelFlyIn.edgeForSidebar(0, sidebarWidthPx, screenWidthPx)
        )
    }

    /** 验收 ③：小条贴右边缘（当前生产的唯一形态）→ 从右侧飞入。 */
    @Test
    fun sidebarAtRightmost_flyInFromRight() {
        assertEquals(
            PanelFlyIn.Edge.RIGHT,
            PanelFlyIn.edgeForSidebar(
                screenWidthPx - sidebarWidthPx,
                sidebarWidthPx,
                screenWidthPx
            )
        )
    }

    /** 小条中心正好压在屏幕中线时按右侧处理（避免左右抖动）。 */
    @Test
    fun sidebarExactlyAtCenter_tiesToRight() {
        // 中心 x = 720：720 * 2 == 1440，不小于屏幕宽 → 右
        assertEquals(
            PanelFlyIn.Edge.RIGHT,
            PanelFlyIn.edgeForSidebar(720, 0, screenWidthPx)
        )
    }

    /** 小条中心偏左一点点 → 左；偏右 → 右。 */
    @Test
    fun sidebarAroundCenter_followsCenter() {
        assertEquals(PanelFlyIn.Edge.LEFT, PanelFlyIn.edgeForSidebar(100, 42, screenWidthPx))
        assertEquals(PanelFlyIn.Edge.RIGHT, PanelFlyIn.edgeForSidebar(1300, 42, screenWidthPx))
    }

    /** 从左飞入：起始平移是负值，且面板整块在屏幕左边界之外。 */
    @Test
    fun leftPlan_startsFullyOffScreenLeft() {
        val plan = PanelFlyIn.planFor(
            edge = PanelFlyIn.Edge.LEFT,
            panelLeftPx = panelLeftPx,
            panelWidthPx = panelWidthPx,
            screenWidthPx = screenWidthPx
        )
        assertTrue("起始平移应为负数，实际 " + plan.startTranslationXPx, plan.startTranslationXPx < 0f)
        // 面板右边界 = 最终左边界 + 平移 + 宽度，必须 ≤ 0（完全在屏幕左侧之外）
        val rightEdge = panelLeftPx + plan.startTranslationXPx + panelWidthPx
        assertTrue("面板右边界应 ≤ 0，实际 " + rightEdge, rightEdge <= 0f)
    }

    /** 从右飞入：起始平移是正值，且面板整块在屏幕右边界之外。 */
    @Test
    fun rightPlan_startsFullyOffScreenRight() {
        val plan = PanelFlyIn.planFor(
            edge = PanelFlyIn.Edge.RIGHT,
            panelLeftPx = panelLeftPx,
            panelWidthPx = panelWidthPx,
            screenWidthPx = screenWidthPx
        )
        assertTrue("起始平移应为正数，实际 " + plan.startTranslationXPx, plan.startTranslationXPx > 0f)
        // 面板左边界 = 最终左边界 + 平移，必须 ≥ 屏幕宽（完全在屏幕右侧之外）
        val leftEdge = panelLeftPx + plan.startTranslationXPx
        assertTrue("面板左边界应 ≥ 屏幕宽，实际 " + leftEdge, leftEdge >= screenWidthPx.toFloat())
    }

    /**
     * 拿不到入口位置（热区没显示）时按**左侧**兜底，不能崩、也不能算出 NaN。
     *
     * 任务 90JB：入口从 90G 的右侧小条改成左边缘热区，兜底方向同步改成 LEFT，
     * 保证面板永远不会再从右边飞出来。
     */
    @Test
    fun planForSidebar_withoutAnchor_defaultsToLeft() {
        val plan = PanelFlyIn.planForSidebar(
            sidebarLeftPx = null,
            sidebarWidthPx = null,
            panelLeftPx = panelLeftPx,
            panelWidthPx = panelWidthPx,
            screenWidthPx = screenWidthPx
        )
        assertEquals(PanelFlyIn.Edge.LEFT, plan.edge)
    }

    /** 传入小条真实矩形时走左/右判定。 */
    @Test
    fun planForSidebar_usesGivenAnchor() {
        val leftPlan = PanelFlyIn.planForSidebar(
            sidebarLeftPx = 0,
            sidebarWidthPx = sidebarWidthPx,
            panelLeftPx = panelLeftPx,
            panelWidthPx = panelWidthPx,
            screenWidthPx = screenWidthPx
        )
        val rightPlan = PanelFlyIn.planForSidebar(
            sidebarLeftPx = screenWidthPx - sidebarWidthPx,
            sidebarWidthPx = sidebarWidthPx,
            panelLeftPx = panelLeftPx,
            panelWidthPx = panelWidthPx,
            screenWidthPx = screenWidthPx
        )
        assertEquals(PanelFlyIn.Edge.LEFT, leftPlan.edge)
        assertEquals(PanelFlyIn.Edge.RIGHT, rightPlan.edge)
    }

    /** 时长是验收硬指标：约 300ms，改它必须同时改报告。 */
    @Test
    fun duration_is300ms() {
        assertEquals(300L, PanelFlyIn.DURATION_MS)
    }
}
