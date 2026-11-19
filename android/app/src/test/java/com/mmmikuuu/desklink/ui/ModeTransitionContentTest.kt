package com.mmmikuuu.desklink.ui

import androidx.compose.ui.graphics.toArgb
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.mode.ModeTransitionTarget
import com.mmmikuuu.desklink.ui.theme.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模式切换遮罩的契约测试（任务 90IA）。
 *
 * 只测**纯逻辑**，不碰窗口、不碰 Compose、不需要真机：
 * ① 三种目标模式 → 三种标题（映射唯一、资源都有效）；
 * ② 没有背景图时回退令牌底色：不白色、不透明、不压蒙层、不崩；
 * ③ 有图时蒙层下限 35%（用户调得更高按用户的，上限仍是 80%）；
 * ④ reduceMotion=true 一次都不调动画器，而且标题/背景照常显示（瞬时 ≠ 不显示）；
 * ⑤ centerCrop 的采样倍数：保住可见裁切区，又不让整张原图进内存（像素预算兜底）。
 *
 * 窗口本身（addView → preDraw 回执 → 200ms 淡出 → removeView）由 90I 的
 * TransitionLogicTest / ModeControllerTest 与真机日志覆盖，本文件不重复。
 */
class ModeTransitionContentTest {

    // ------------------------------------------------------------------
    // ① 三种模式 → 三种标题
    // ------------------------------------------------------------------

    @Test
    fun threeTargetsMapToDistinctVerbTitles() {
        val desktop = ModeTransitionStyle.titleResOf(ModeTransitionTarget.LAUNCHER)
        val desk = ModeTransitionStyle.titleResOf(ModeTransitionTarget.DESK_FOREGROUND)
        val console = ModeTransitionStyle.titleResOf(ModeTransitionTarget.CONSOLE)

        assertEquals("进桌面 = 等 Launcher", R.string.mode_transition_title_desktop, desktop)
        assertEquals("进桌搭 = 等桌搭前台应用", R.string.mode_transition_title_desk, desk)
        assertEquals("回主面板 = 等 DeskLink 自己", R.string.mode_transition_title_console, console)

        // 三个资源必须互不相同；如果以后有人把两个模式指向同一句，这里会立刻红
        assertEquals("三种模式必须是三句不同的标题", 3, setOf(desktop, desk, console).size)
        // 0 表示资源不存在（R 里没有这一条）；三句都必须是有效资源
        assertTrue("标题资源不能是 0", listOf(desktop, desk, console).all { it != 0 })
    }

    // ------------------------------------------------------------------
    // ② 没有背景图：回退令牌底色，不白闪、不崩溃
    // ------------------------------------------------------------------

    @Test
    fun noBackgroundFallsBackToOpaqueTokenColor() {
        val actual = ModeTransitionStyle.baseBackgroundArgb()
        val expected = Tokens.Dark.page.toArgb()

        assertEquals("无图时必须用令牌 page 作底", expected, actual)
        // 32 位有符号整数里 alpha 在最高 8 位；必须是全不透明（否则首帧会透出旧界面）
        assertEquals("底色必须完全不透明", 0xFF, (actual ushr 24) and 0xFF)
        // 白闪的反面证据：它不能是白色（0xFFFFFFFF）
        assertNotEquals("底色不许是白色（那正是要避免的白闪）", 0xFFFFFFFF.toInt(), actual)

        // 无图时不压蒙层：返回 0f，Compose 里那一层根本不会创建
        assertEquals("无图不压蒙层", 0f, ModeTransitionStyle.scrimAlphaFor(false, 40), 0f)
        assertEquals("无图 + 用户调到 80 也不压", 0f, ModeTransitionStyle.scrimAlphaFor(false, 80), 0f)
        assertEquals("无图 + 0 仍不压", 0f, ModeTransitionStyle.scrimAlphaFor(false, 0), 0f)
    }

    // ------------------------------------------------------------------
    // ③ 有图时蒙层下限 35%
    // ------------------------------------------------------------------

    @Test
    fun imageScrimNeverGoesBelow35Percent() {
        assertEquals("可读性下限写死 35", 35, ModeTransitionStyle.MIN_IMAGE_SCRIM_PERCENT)

        // 用户调低（含 0）也要抬到 35%
        assertEquals("0% 要抬到 35%", 0.35f, ModeTransitionStyle.scrimAlphaFor(true, 0), 0.0001f)
        assertEquals("10% 要抬到 35%", 0.35f, ModeTransitionStyle.scrimAlphaFor(true, 10), 0.0001f)
        assertEquals("34% 要抬到 35%", 0.35f, ModeTransitionStyle.scrimAlphaFor(true, 34), 0.0001f)
        // 用户调高就按用户的
        assertEquals("40% 保持 40%", 0.40f, ModeTransitionStyle.scrimAlphaFor(true, 40), 0.0001f)
        assertEquals("50% 保持 50%", 0.50f, ModeTransitionStyle.scrimAlphaFor(true, 50), 0.0001f)
        // 上限仍是数据层的 80%（不因为下限逻辑把上限顶破）
        assertEquals("95% 被钳到 80%", 0.80f, ModeTransitionStyle.scrimAlphaFor(true, 95), 0.0001f)
        assertEquals("80% 保持 80%", 0.80f, ModeTransitionStyle.scrimAlphaFor(true, 80), 0.0001f)

        // 有图时任何配置值的 alpha 都落在 [0.35, 0.80]
        for (percent in listOf(-100, 0, 20, 35, 60, 80, 200)) {
            val alpha = ModeTransitionStyle.scrimAlphaFor(true, percent)
            assertTrue("蒙层 $percent% → $alpha 低于 35% 下限", alpha >= 0.35f)
            assertTrue("蒙层 $percent% → $alpha 超过 80% 上限", alpha <= 0.80f)
        }
    }

    // ------------------------------------------------------------------
    // ⑤ centerCrop 采样：可见裁切区优先，像素预算兜底
    // ------------------------------------------------------------------

    @Test
    fun coverSampleSizeKeepsCropSharpAndRespectsPixelBudget() {
        // 4000×3000 铺 1440×3200：cover 可见裁切区约 1350×3000。
        // 采样 1 会整张解码 12MP（约 48MB，铁律禁止）；采样 4 又只剩 1000×750（糊）。
        assertEquals(
            "4:3 照片铺竖屏应取采样 2",
            2,
            ModeTransitionStyle.coverSampleSize(4000, 3000, 1440, 3200)
        )
        // 原图尺寸正好等于屏幕：不需要采样
        assertEquals(
            "原图=屏幕时采样 1",
            1,
            ModeTransitionStyle.coverSampleSize(1440, 3200, 1440, 3200)
        )
        // 8000×6000（24MP）必须降更多
        assertEquals(
            "8000×6000 应取采样 4",
            4,
            ModeTransitionStyle.coverSampleSize(8000, 6000, 1440, 3200)
        )
        // 比屏幕小的图：原图本身就不大，不采样
        assertEquals("小图不采样", 1, ModeTransitionStyle.coverSampleSize(1200, 900, 1440, 3200))
        // 非法尺寸不崩
        assertEquals("0×0 不崩", 1, ModeTransitionStyle.coverSampleSize(0, 0, 1440, 3200))
        assertEquals("View=0 不崩", 1, ModeTransitionStyle.coverSampleSize(4000, 3000, 0, 0))

        // 超大图虽然“裁切区要清晰”，也必须落在像素预算内（否则就是整图解码）
        val huge = ModeTransitionStyle.coverSampleSize(12000, 9000, 1440, 3200)
        assertTrue("采样必须是 2 的幂", huge > 0 && Integer.bitCount(huge) == 1)
        val decodedPixels = (12000 / huge).toLong() * (9000 / huge).toLong()
        assertTrue(
            "解码像素 " + decodedPixels + " 超过预算 " + ModeTransitionStyle.MAX_DECODE_PIXELS,
            decodedPixels <= ModeTransitionStyle.MAX_DECODE_PIXELS
        )

        // 所有档位都不允许“整张原图”：4000×3000 解码后必须小于原图像素
        val normal = ModeTransitionStyle.coverSampleSize(4000, 3000, 1440, 3200)
        assertTrue(
            "4000×3000 必须降采样，不许整张进内存",
            (4000 / normal).toLong() * (3000 / normal).toLong() < 4000L * 3000L
        )
    }

    // ------------------------------------------------------------------
    // ④ reduceMotion：一次都不调动画器，但标题/背景照常显示
    // ------------------------------------------------------------------

    @Test
    fun reduceMotionStillShowsTitleButNeverAnimates() {
        // 与 90I 的同一条生产路径：reduceMotion=true 必须直接 removeNow
        var fadeCalls = 0
        var removed = 0
        ModeTransitionTiming.dismissWithPolicy(
            reduceMotion = true,
            fadeOut = { _, _ -> fadeCalls += 1 },
            removeNow = { removed += 1 }
        )
        assertEquals("reduceMotion=true 时一次都不许调动画器", 0, fadeCalls)
        assertEquals("必须直接移除", 1, removed)

        // 瞬时 ≠ 不显示：三种标题仍然能查到，无图时底色仍然是不透明令牌色
        val titles = ModeTransitionTarget.entries.map { ModeTransitionStyle.titleResOf(it) }
        assertTrue("reduceMotion 下标题仍然要能查到", titles.all { it != 0 })
        assertEquals(
            "reduceMotion 下无图仍然用令牌底色",
            Tokens.Dark.page.toArgb(),
            ModeTransitionStyle.baseBackgroundArgb()
        )
    }
}
