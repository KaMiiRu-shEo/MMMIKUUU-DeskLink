package com.mmmikuuu.desklink.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 悬浮控制面板尺寸的 JVM 单测（任务 10）。
 *
 * 面板尺寸是验收里要量的硬指标（竖屏 320x280dp、横屏 380x220dp），
 * 抽成 [FloatingPanelGeometry] 之后就能在 JVM 上直接锁住，不用每次都上真机量。
 */
class FloatingPanelGeometryTest {

    /** 竖屏：320 x 280dp（任务 10 的硬性要求）。 */
    @Test
    fun portraitSize_is320x280() {
        assertEquals(320 to 280, FloatingPanelGeometry.sizeDp(portrait = true))
    }

    /** 横屏：380 x 220dp。 */
    @Test
    fun landscapeSize_is380x220() {
        assertEquals(380 to 220, FloatingPanelGeometry.sizeDp(portrait = false))
    }

    /**
     * 两个方向的尺寸都不能退化成 0 或负数。
     *
     * 窗口宽高传 0 给 WindowManager 会得到「0 像素的窗口」，面板看起来就是没弹出来，
     * 这种错误在真机上很难一眼看出来，所以用单测兜住。
     */
    @Test
    fun sizes_arePositiveInBothOrientations() {
        listOf(true, false).forEach { portrait ->
            val (width, height) = FloatingPanelGeometry.sizeDp(portrait)
            assertTrue("portrait=$portrait 宽必须大于 0，实际 $width", width > 0)
            assertTrue("portrait=$portrait 高必须大于 0，实际 $height", height > 0)
        }
    }

    /**
     * 横屏比竖屏更宽更矮：这正是「按方向取尺寸」想要的效果
     * （竖屏窄高、横屏宽扁），也能挡住把两个方向写反的错误。
     */
    @Test
    fun landscape_isWiderAndShorterThanPortrait() {
        val (portraitWidth, portraitHeight) = FloatingPanelGeometry.sizeDp(portrait = true)
        val (landscapeWidth, landscapeHeight) = FloatingPanelGeometry.sizeDp(portrait = false)

        assertTrue(landscapeWidth > portraitWidth)
        assertTrue(landscapeHeight < portraitHeight)
    }
}
