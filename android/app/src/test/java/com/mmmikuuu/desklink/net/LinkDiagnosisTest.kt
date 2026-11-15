package com.mmmikuuu.desklink.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/**
 * 任务 26：「上次在线」诊断函数的三档边界（纯 JVM，不依赖 Android，也不碰系统时钟）。
 *
 * 覆盖任务书点名的四种输入：null / 9 分钟 / 2 小时 / 30 小时；
 * 另外锁住使用者拍板的口径 B（10 分钟内「刚刚」、1 小时内按分钟、24 小时内按小时、再久按天）、
 * 日期时刻格式，以及「错误横幅什么时候该出现」。
 */
class LinkDiagnosisTest {

    /** 固定的「现在」；所有用例都从这里往前推，结果不随真实时钟漂移。 */
    private val now = 1_700_000_000_000L

    /** 一分钟 / 一小时的毫秒数（测试里只用来算输入，不参与被测逻辑）。 */
    private val minute = 60_000L
    private val hour = 3_600_000L

    /** null = 从未连上过。 */
    @Test
    fun neverConnectedWhenNull() {
        assertEquals(LinkDiagnosis.NeverConnected, diagnose(null, now))
    }

    /** 0 / 负数同样按「从未连上」处理：0 会显示成「上次在线：1970 年前」。 */
    @Test
    fun neverConnectedWhenZeroOrNegative() {
        assertEquals(LinkDiagnosis.NeverConnected, diagnose(0L, now))
        assertEquals(LinkDiagnosis.NeverConnected, diagnose(-1L, now))
    }

    /** 9 分钟前：最近连上过，单位是分钟。 */
    @Test
    fun nineMinutesAgoIsRecentlyOnline() {
        assertEquals(LinkDiagnosis.RecentlyOnline(9L), diagnose(now - 9 * minute, now))
    }

    /** 2 小时前：仍然算「最近」，分钟数按 120 给。 */
    @Test
    fun twoHoursAgoIsRecentlyOnlineInMinutes() {
        assertEquals(LinkDiagnosis.RecentlyOnline(120L), diagnose(now - 2 * hour, now))
    }

    /** 30 小时前：超过 24 小时，进「很久以前」这一档，单位是小时。 */
    @Test
    fun thirtyHoursAgoIsLongAgoInHours() {
        assertEquals(LinkDiagnosis.LongAgo(30L), diagnose(now - 30 * hour, now))
    }

    /** 24 小时整仍属「最近」；再多 1 毫秒就换档（边界不能两边都算）。 */
    @Test
    fun twentyFourHourBoundaryIsExclusiveOnTheFarSide() {
        assertEquals(LinkDiagnosis.RecentlyOnline(24 * 60L), diagnose(now - 24 * hour, now))
        assertEquals(LinkDiagnosis.LongAgo(24L), diagnose(now - 24 * hour - 1L, now))
    }

    /** 手机时间被往回调过（lastOnlineAt 在未来）：按「刚刚」处理，不许出现负分钟数。 */
    @Test
    fun futureTimestampIsTreatedAsJustNow() {
        assertEquals(LinkDiagnosis.RecentlyOnline(0L), diagnose(now + 5 * minute, now))
    }

    /**
     * 口径 B（使用者拍板）：10 分钟内「刚刚」、1 小时内按分钟、24 小时内按小时、再久按天。
     *
     * 边界：「10 分钟」是闭区间（正好 10 分钟还算刚刚），
     * 「1 小时」按小时显示（正好 60 分钟显示「1 小时前」，不显示「60 分钟前」）。
     */
    @Test
    fun agoSpanFollowsTierB() {
        // 从未连上：没有「多久」可言，界面走另一条文案
        assertNull(agoSpanOf(LinkDiagnosis.NeverConnected))
        // 10 分钟以内（含 10 分钟）：刚刚
        assertEquals(AgoSpan(0L, AgoUnit.JUST_NOW), agoSpanOf(LinkDiagnosis.RecentlyOnline(0L)))
        assertEquals(AgoSpan(0L, AgoUnit.JUST_NOW), agoSpanOf(LinkDiagnosis.RecentlyOnline(9L)))
        assertEquals(AgoSpan(0L, AgoUnit.JUST_NOW), agoSpanOf(LinkDiagnosis.RecentlyOnline(10L)))
        // 10 分钟以上、1 小时以内：分钟
        assertEquals(AgoSpan(11L, AgoUnit.MINUTES), agoSpanOf(LinkDiagnosis.RecentlyOnline(11L)))
        assertEquals(AgoSpan(59L, AgoUnit.MINUTES), agoSpanOf(LinkDiagnosis.RecentlyOnline(59L)))
        // 1 小时到 24 小时：小时
        assertEquals(AgoSpan(1L, AgoUnit.HOURS), agoSpanOf(LinkDiagnosis.RecentlyOnline(60L)))
        assertEquals(AgoSpan(2L, AgoUnit.HOURS), agoSpanOf(LinkDiagnosis.RecentlyOnline(120L)))
        assertEquals(AgoSpan(24L, AgoUnit.HOURS), agoSpanOf(LinkDiagnosis.RecentlyOnline(1440L)))
        // 超过 24 小时：天（30 小时 = 1 天）
        assertEquals(AgoSpan(1L, AgoUnit.DAYS), agoSpanOf(LinkDiagnosis.LongAgo(24L)))
        assertEquals(AgoSpan(1L, AgoUnit.DAYS), agoSpanOf(LinkDiagnosis.LongAgo(30L)))
        assertEquals(AgoSpan(3L, AgoUnit.DAYS), agoSpanOf(LinkDiagnosis.LongAgo(72L)))
    }

    /** 日期时刻格式固定为「MM-dd HH:mm」；固定时区后结果可逐字断言。 */
    @Test
    fun clockFormatIsMonthDayHourMinute() {
        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        // 2026-11-15 22:28:23（东八区）
        val at = 1_794_752_903_096L
        assertEquals(
            "11-15 22:28",
            formatOnlineClock(at, shanghai, Locale.CHINA)
        )
    }

    /**
     * 错误横幅何时出现（使用者口径）：配置类立即显示，连线类要手动点过「连接」才显示。
     */
    @Test
    fun bannerVisibilityFollowsUserRule() {
        // 配置问题：不需要用户先去点按钮，立即显示
        assertTrue(shouldShowErrorBanner(LinkError.ConfigMissing, manualAttemptFailed = false))
        assertTrue(shouldShowErrorBanner(LinkError.TokenInvalid, manualAttemptFailed = false))
        // 连线问题：平时不打扰（电脑关机是常态），手动连过还失败才显示
        assertFalse(shouldShowErrorBanner(LinkError.HostUnreachable, manualAttemptFailed = false))
        assertFalse(shouldShowErrorBanner(LinkError.AgentDown, manualAttemptFailed = false))
        assertFalse(shouldShowErrorBanner(LinkError.Unknown, manualAttemptFailed = false))
        assertTrue(shouldShowErrorBanner(LinkError.HostUnreachable, manualAttemptFailed = true))
        assertTrue(shouldShowErrorBanner(LinkError.AgentDown, manualAttemptFailed = true))
        assertTrue(shouldShowErrorBanner(LinkError.Unknown, manualAttemptFailed = true))
    }
}
