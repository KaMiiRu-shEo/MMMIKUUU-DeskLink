package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.mode.ModeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主面板排版的纯逻辑单测（任务 11）。
 *
 * 这些规则一旦写反（比如把「宽 > 高」写成「高 > 宽」），真机表现就是
 * 「竖屏用了左右分栏、按钮被挤扁」，肉眼很难第一时间归因，所以用测试锁住。
 */
class MainPanelLogicTest {

    /** 411 x 914 dp：任务 10 报告里的真机竖屏可用区域。 */
    @Test
    fun portrait_whenHeightGreaterThanWidth() {
        assertEquals(MainPanelOrientation.PORTRAIT, mainPanelOrientation(411f, 914f))
    }

    /** 914 x 411 dp：同一台机器横屏。 */
    @Test
    fun landscape_whenWidthGreaterThanHeight() {
        assertEquals(MainPanelOrientation.LANDSCAPE, mainPanelOrientation(914f, 411f))
    }

    /** 相等时不能来回抖：固定成竖屏。 */
    @Test
    fun portrait_whenSquare() {
        assertEquals(MainPanelOrientation.PORTRAIT, mainPanelOrientation(600f, 600f))
    }

    /** 应急解冻后，结果区标题要切到「全部解冻结果」。 */
    @Test
    fun emergencyResult_whenEventIsEmergency() {
        assertTrue(isEmergencyResult(ModeController.EVENT_EMERGENCY))
    }

    /** 首次打开（null）与其它事件都不算应急结果。 */
    @Test
    fun notEmergencyResult_forOtherEvents() {
        assertFalse(isEmergencyResult(null))
        assertFalse(isEmergencyResult("PowerOn"))
        assertFalse(isEmergencyResult("ToggleManualFreeze"))
    }
}
