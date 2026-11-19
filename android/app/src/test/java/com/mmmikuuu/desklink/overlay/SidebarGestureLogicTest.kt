package com.mmmikuuu.desklink.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 小条手势判定的 JVM 单测（任务 90G）。
 *
 * 验收要求四个硬指标，全部在这里锁住：
 * ① 长按时长（399ms 不算 / 400ms 算）；
 * ② 24dp 位移阈值（23.9dp 不弹 / 24.1dp 弹）；
 * ③ 飞入方向（在 [PanelFlyInTest] 里）；
 * ④ 轻点仍走「弹面板」。
 *
 * 这些函数不碰 Android API，所以不需要真机 / Robolectric，`gradlew test` 里直接跑。
 */
class SidebarGestureLogicTest {

    /** 验收 ①：按住 399ms 不算长按（差 1ms 都不行）。 */
    @Test
    fun longPress_399ms_isNotLongPress() {
        assertFalse(SidebarGestureLogic.isLongPressHeld(0L))
        assertFalse(SidebarGestureLogic.isLongPressHeld(399L))
    }

    /** 验收 ①：正好 400ms 及以后算长按（含边界）。 */
    @Test
    fun longPress_400msAndBeyond_isLongPress() {
        assertTrue(SidebarGestureLogic.isLongPressHeld(400L))
        assertTrue(SidebarGestureLogic.isLongPressHeld(401L))
        assertTrue(SidebarGestureLogic.isLongPressHeld(5_000L))
    }

    /** 验收 ①：原地按住不动时，399ms 仍是「未决定」，400ms 锁定为长按。 */
    @Test
    fun resolveMode_holdWithoutMove_becomesLongPressAt400ms() {
        assertEquals(
            SidebarGestureLogic.Mode.UNDECIDED,
            SidebarGestureLogic.resolveMode(399L, 2f)
        )
        assertEquals(
            SidebarGestureLogic.Mode.LONG_PRESS,
            SidebarGestureLogic.resolveMode(400L, 2f)
        )
    }

    /** 验收 ①：没等长按就开始拖 → 锁成快速拖动，不会在中途翻成挪位置。 */
    @Test
    fun resolveMode_moveBeforeLongPress_locksQuickDrag() {
        // 200ms 时已经拖出触摸阈值：快速拖动
        assertEquals(
            SidebarGestureLogic.Mode.QUICK_DRAG,
            SidebarGestureLogic.resolveMode(200L, 8.1f)
        )
        // 399ms 时已经拖了 30dp：仍然是快速拖动（时间还没到）
        assertEquals(
            SidebarGestureLogic.Mode.QUICK_DRAG,
            SidebarGestureLogic.resolveMode(399L, 30f)
        )
    }

    /**
     * 验收 ①：第一帧同时满足「已满 400ms」和「已过触摸阈值」时，时长优先。
     *
     * 与系统长按语义一致：按住 400ms 再动，应该是挪位置，而不是被第一帧位移抢成快速拖动。
     */
    @Test
    fun resolveMode_whenBothTrue_timeWins() {
        assertEquals(
            SidebarGestureLogic.Mode.LONG_PRESS,
            SidebarGestureLogic.resolveMode(400L, 30f)
        )
    }

    /** 验收 ②：23.9dp 没到阈值 → 不弹面板。 */
    @Test
    fun pullThreshold_23_9_doesNotOpenPanel() {
        assertFalse(SidebarGestureLogic.isPanelPull(23.9f))
        assertEquals(
            SidebarGestureLogic.ReleaseAction.NOTHING,
            SidebarGestureLogic.releaseAction(SidebarGestureLogic.Mode.QUICK_DRAG, 23.9f)
        )
    }

    /** 验收 ②：24.1dp 超过阈值 → 弹面板（拖出路径）。 */
    @Test
    fun pullThreshold_24_1_opensPanel() {
        assertTrue(SidebarGestureLogic.isPanelPull(24.1f))
        assertEquals(
            SidebarGestureLogic.ReleaseAction.OPEN_PANEL_PULL,
            SidebarGestureLogic.releaseAction(SidebarGestureLogic.Mode.QUICK_DRAG, 24.1f)
        )
    }

    /** 验收 ②：正好 24dp 算达到阈值（含边界），与「≥」口径一致。 */
    @Test
    fun pullThreshold_exactly24_opensPanel() {
        assertTrue(SidebarGestureLogic.isPanelPull(24f))
        assertEquals(
            SidebarGestureLogic.ReleaseAction.OPEN_PANEL_PULL,
            SidebarGestureLogic.releaseAction(SidebarGestureLogic.Mode.QUICK_DRAG, 24f)
        )
    }

    /** 验收 ④：轻点仍然走「弹面板」，老行为没坏。 */
    @Test
    fun tap_stillOpensPanel() {
        assertEquals(
            SidebarGestureLogic.ReleaseAction.OPEN_PANEL_TAP,
            SidebarGestureLogic.releaseAction(SidebarGestureLogic.Mode.TAP, 0f)
        )
        // 位移还在轻点阈值内（7.9dp）也按轻点算
        assertEquals(
            SidebarGestureLogic.ReleaseAction.OPEN_PANEL_TAP,
            SidebarGestureLogic.releaseAction(SidebarGestureLogic.Mode.TAP, 7.9f)
        )
    }

    /** 验收 ④：按下 150ms、位移 2dp 就抬手 → 判定为轻点，而不是长按或拖动。 */
    @Test
    fun releaseWithoutLock_shortHold_isTap() {
        assertEquals(
            SidebarGestureLogic.Mode.TAP,
            SidebarGestureLogic.resolveOnRelease(accumulatedDp = 2f, elapsedMs = 150L)
        )
    }

    /** 验收 ①：按住 450ms、位移 2dp 就抬手 → 判定为长按结束（落盘，不弹面板）。 */
    @Test
    fun releaseWithoutLock_longHold_isMoveEnd() {
        assertEquals(
            SidebarGestureLogic.Mode.LONG_PRESS,
            SidebarGestureLogic.resolveOnRelease(accumulatedDp = 2f, elapsedMs = 450L)
        )
        assertEquals(
            SidebarGestureLogic.ReleaseAction.MOVE_END,
            SidebarGestureLogic.releaseAction(SidebarGestureLogic.Mode.LONG_PRESS, 2f)
        )
    }

    /** 触摸阈值边界：7.9dp 算轻点，8dp 起就不再算轻点。 */
    @Test
    fun tapSlopBoundary_isEightDp() {
        assertTrue(SidebarGestureLogic.isTap(7.9f))
        assertFalse(SidebarGestureLogic.isTap(8f))
        // 8dp 是「快速拖动」的起点，不是轻点
        assertEquals(
            SidebarGestureLogic.Mode.QUICK_DRAG,
            SidebarGestureLogic.resolveMode(100L, 8f)
        )
    }

    /** 未锁定的手势如果位移已经过了阈值（理论上不会发生），也必须按快速拖动结算，不能误判成轻点。 */
    @Test
    fun releaseWithoutLock_pastSlop_isQuickDrag() {
        assertEquals(
            SidebarGestureLogic.Mode.QUICK_DRAG,
            SidebarGestureLogic.resolveOnRelease(accumulatedDp = 12f, elapsedMs = 100L)
        )
    }
}
