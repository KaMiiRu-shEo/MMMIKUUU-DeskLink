package com.mmmikuuu.desklink.ui

import android.content.Intent
import com.mmmikuuu.desklink.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 过渡页纯逻辑的契约测试（任务 13）。
 *
 * 这些规则都能在 JVM 上验，不需要真机：
 * - 动效只有 fade，其它值必须静默兜底（不能崩、不能阻止页面显示）；
 * - 采样倍数按 fitCenter 的显示尺寸算，不能把整张原图读进内存；
 * - 颜色解析失败要回退纯黑，不能抛异常；
 * - 关机时长夹紧在设置页允许的 0–60000；
 * - 「关机动画只在 autoExitDeskOnShutdown 且时长 > 0 时显示」；
 * - SAF 必须同时带 READ 与 PERSISTABLE 两个 flag 才允许持久化（F-21）。
 */
class TransitionLogicTest {

    // ------------------------------------------------------------------
    // 动效：只支持 fade，其它一律按 fade
    // ------------------------------------------------------------------

    @Test
    fun onlyFadeIsSupported_otherValuesFallBackToFade() {
        assertEquals("fade 原样返回", "fade", TransitionRules.normalizeEffect("fade"))
        assertEquals("slide 暂不支持，按 fade 处理", "fade", TransitionRules.normalizeEffect("slide"))
        assertEquals("zoom 暂不支持，按 fade 处理", "fade", TransitionRules.normalizeEffect("zoom"))
        assertEquals("空串按 fade 处理", "fade", TransitionRules.normalizeEffect(""))
        assertEquals("null 按 fade 处理", "fade", TransitionRules.normalizeEffect(null))
        assertEquals("大小写/空格不影响兜底", "fade", TransitionRules.normalizeEffect(" FADE "))
    }

    @Test
    fun isSupportedEffect_onlyAcceptsFade() {
        assertTrue(TransitionRules.isSupportedEffect("fade"))
        assertTrue("前后空格与大小写要容错", TransitionRules.isSupportedEffect(" FADE "))
        assertFalse(TransitionRules.isSupportedEffect("slide"))
        assertFalse(TransitionRules.isSupportedEffect("zoom"))
        assertFalse(TransitionRules.isSupportedEffect(null))
    }

    // ------------------------------------------------------------------
    // 采样：按 fitCenter 的显示尺寸，不许按「两边都要大于 View」
    // ------------------------------------------------------------------

    @Test
    fun sampleSizeUsesFitCenterDisplaySize() {
        // 4000×3000 横图放进 1440×3200 竖屏：显示尺寸是 1440×1080，采样 2 足够
        assertEquals(2, TransitionRules.calculateInSampleSize(4000, 3000, 1440, 3200))
        // 同一张图放进横屏 3200×1440：显示尺寸 1920×1440，采样 2
        assertEquals(2, TransitionRules.calculateInSampleSize(4000, 3000, 3200, 1440))
        // 8000×6000：显示尺寸仍是 1440×1080，可以采样到 4
        assertEquals(4, TransitionRules.calculateInSampleSize(8000, 6000, 1440, 3200))
        // 1200×900 比 View 小：不采样，原样解码（此时整张图本身就不大）
        assertEquals(1, TransitionRules.calculateInSampleSize(1200, 900, 1440, 3200))
        // 正好等于 View：采样 1
        assertEquals(1, TransitionRules.calculateInSampleSize(1440, 3200, 1440, 3200))
    }

    @Test
    fun sampleSizeHandlesBadDimensionsWithoutCrash() {
        assertEquals(1, TransitionRules.calculateInSampleSize(0, 3000, 1440, 3200))
        assertEquals(1, TransitionRules.calculateInSampleSize(4000, -1, 1440, 3200))
        assertEquals(1, TransitionRules.calculateInSampleSize(4000, 3000, 0, 3200))
        assertEquals(1, TransitionRules.calculateInSampleSize(4000, 3000, 1440, -5))
    }

    // ------------------------------------------------------------------
    // 背景色
    // ------------------------------------------------------------------

    @Test
    fun colorParserAcceptsArgbAndRgb() {
        assertEquals(0xFF000000.toInt(), TransitionRules.parseColorHex("#FF000000"))
        assertEquals(0xFF112233.toInt(), TransitionRules.parseColorHex("#112233"))
        assertEquals(0x80FF0000.toInt(), TransitionRules.parseColorHex("80FF0000"))
        assertEquals(0xFF445566.toInt(), TransitionRules.parseColorHex("  #445566  "))
    }

    @Test
    fun colorParserFallsBackToBlackOnGarbage() {
        assertNull(TransitionRules.parseColorHex(null))
        assertNull(TransitionRules.parseColorHex(""))
        assertNull(TransitionRules.parseColorHex("#12345"))
        assertNull(TransitionRules.parseColorHex("#GGGGGG"))
        assertNull(TransitionRules.parseColorHex("红色"))
        assertEquals(
            "解析失败必须回退不透明黑，不能把页面变成全透明",
            TransitionRules.DEFAULT_BACKGROUND_ARGB,
            TransitionRules.resolveBackgroundArgb("不是颜色")
        )
    }

    // ------------------------------------------------------------------
    // 关机时长与显示时机
    // ------------------------------------------------------------------

    @Test
    fun shutdownDurationIsClampedToSettingsRange() {
        assertEquals(0L, TransitionRules.resolveShutdownDuration(-1L))
        assertEquals(0L, TransitionRules.resolveShutdownDuration(0L))
        assertEquals(3000L, TransitionRules.resolveShutdownDuration(3000L))
        assertEquals(60_000L, TransitionRules.resolveShutdownDuration(99_999L))
    }

    @Test
    fun powerOffTransitionNeedsSwitchOnAndPositiveDuration() {
        assertTrue(TransitionRules.shouldShowOnPowerOff(true, 3000L))
        assertTrue(TransitionRules.shouldShowOnPowerOff(true, 60_000L))
        assertFalse(
            "关机自动退桌搭关闭时不许显示",
            TransitionRules.shouldShowOnPowerOff(false, 3000L)
        )
        assertFalse(
            "时长为 0 等于不播放，不该弹一个立刻消失的页面",
            TransitionRules.shouldShowOnPowerOff(true, 0L)
        )
        assertFalse(TransitionRules.shouldShowOnPowerOff(false, 0L))
    }

    /**
     * 任务 90JD3：模式切换遮罩全部关闭后，**只剩开机 / 关机两个过渡页**。
     *
     * 这两条不是「样式测试」（样式仍由 90IA 的截图验收），而是防止以后误删：
     * 只要 TransitionMode 里少了一个值，这里就会红。
     */
    @Test
    fun onlyWakeAndShutdownTransitionModesRemain() {
        assertEquals(TransitionMode.WAKE, TransitionMode.fromValue("wake"))
        assertEquals(TransitionMode.SHUTDOWN, TransitionMode.fromValue("shutdown"))
        assertEquals("过渡页只剩开关机两种", 2, TransitionMode.values().size)
        assertTrue("开机过渡仍要有看门狗", TransitionRules.WAKE_WATCHDOG_MS > 0)
        assertTrue("关机过渡仍要淡出", TransitionRules.EXIT_FADE_MS > 0)
    }

    // ------------------------------------------------------------------
    // 手动唤醒的前置条件
    // ------------------------------------------------------------------

    @Test
    fun manualWakeNeedsHostMacAndValidPort() {
        assertFalse("全默认（地址为空）不能弹过渡页", TransitionRules.canStartManualWake(AppSettings()))

        val hostOnly = AppSettings(pcHost = "192.168.1.2", wolMac = "")
        assertFalse("没有 WOL MAC 时唤醒不会启动，不能弹出等不到的页面", TransitionRules.canStartManualWake(hostOnly))

        val full = AppSettings(pcHost = "192.168.1.2", wolMac = "AA:BB:CC:DD:EE:FF", readyPort = 445)
        assertTrue(TransitionRules.canStartManualWake(full))

        val badPort = full.copy(readyPort = 0)
        assertFalse(TransitionRules.canStartManualWake(badPort))
    }

    // ------------------------------------------------------------------
    // SAF：两个 flag 缺一不可
    // ------------------------------------------------------------------

    @Test
    fun persistableGrantRequiresBothFlags() {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val persist = Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        assertTrue("READ + PERSISTABLE 才允许 takePersistableUriPermission", TransitionRules.hasPersistableReadGrant(read or persist))
        assertFalse("只有 READ：调用会抛 SecurityException，必须拦住", TransitionRules.hasPersistableReadGrant(read))
        assertFalse("只有 PERSISTABLE：没有读权限，同样不能持久化", TransitionRules.hasPersistableReadGrant(persist))
        assertFalse("READ + WRITE 不算持久化授权", TransitionRules.hasPersistableReadGrant(read or write))
        assertFalse(TransitionRules.hasPersistableReadGrant(0))
    }

    // ------------------------------------------------------------------
    // 任务 90I：模式切换转场的预算、减少动效与前台解析
    // ------------------------------------------------------------------

    @Test
    fun modeTransitionBudgetIs1500msIncludingFade() {
        assertEquals("遮罩从出现到移除的总预算必须是 1.5 秒", 1500L, ModeTransitionTiming.TOTAL_BUDGET_MS)
        assertEquals("有动效：1250ms 轮询 + 200ms 淡出 + 50ms 余量", 1250L, ModeTransitionTiming.pollWindowMs(reduceMotion = false))
        assertEquals("reduceMotion：1450ms 轮询 + 50ms 余量", 1450L, ModeTransitionTiming.pollWindowMs(true))
        assertTrue(
            "有动效：轮询 + 淡出必须小于 1.5 秒总预算（留出主线程余量）",
            ModeTransitionTiming.pollWindowMs(false) + ModeTransitionTiming.FADE_OUT_MS <
                ModeTransitionTiming.TOTAL_BUDGET_MS
        )
        assertTrue(
            "reduceMotion：轮询窗口必须小于 1.5 秒总预算",
            ModeTransitionTiming.pollWindowMs(true) < ModeTransitionTiming.TOTAL_BUDGET_MS
        )
        assertEquals("轮询间隔 200ms", 200L, ModeTransitionTiming.POLL_INTERVAL_MS)
    }

    @Test
    fun modeTransitionReduceMotionNeverCallsFadeAnimator() {
        var fadeCalls = 0
        var removed = 0
        ModeTransitionTiming.dismissWithPolicy(
            reduceMotion = true,
            fadeOut = { _, _ -> fadeCalls += 1 },
            removeNow = { removed += 1 }
        )
        assertEquals("reduceMotion=true 时一次都不许调动画器", 0, fadeCalls)
        assertEquals("必须直接移除", 1, removed)
    }

    @Test
    fun modeTransitionWithMotionFades200msBeforeRemoving() {
        var fadeDuration = -1L
        var removed = 0
        ModeTransitionTiming.dismissWithPolicy(
            reduceMotion = false,
            fadeOut = { durationMs, onEnd ->
                fadeDuration = durationMs
                onEnd()
            },
            removeNow = { removed += 1 }
        )
        assertEquals("有动效时淡出 200ms", 200L, fadeDuration)
        assertEquals("淡出结束后才移除", 1, removed)
    }

    @Test
    fun foregroundPackageParsesCommonDumpsysLines() {
        val resumed = "  mResumedActivity: ActivityRecord{1a2b3c u0 com.miui.home/.launcher.Launcher t42}"
        assertEquals("com.miui.home", ModeTransitionTiming.parseForegroundPackage(resumed))

        val top = "topResumedActivity=ActivityRecord{4d5e6f u0 cn.youxiao.flitik/.MainActivity t43}"
        assertEquals("cn.youxiao.flitik", ModeTransitionTiming.parseForegroundPackage(top))

        val focus = "  mCurrentFocus=Window{7a8b9c u0 com.mmmikuuu.desklink/com.mmmikuuu.desklink.ui.MainActivity}"
        assertEquals("com.mmmikuuu.desklink", ModeTransitionTiming.parseForegroundPackage(focus))

        val focusedApp = "mFocusedApp=ActivityRecord{aa u0 com.test.clock/.MainActivity t1}"
        assertEquals("com.test.clock", ModeTransitionTiming.parseForegroundPackage(focusedApp))
    }

    @Test
    fun foregroundPackageReturnsNullWhenNoComponent() {
        assertNull(ModeTransitionTiming.parseForegroundPackage(""))
        assertNull(ModeTransitionTiming.parseForegroundPackage("mResumedActivity: null"))
        assertNull(ModeTransitionTiming.parseForegroundPackage("没有 包名/Activity 的普通日志"))
    }
}
