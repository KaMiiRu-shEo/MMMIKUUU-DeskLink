package com.mmmikuuu.desklink.ui.clock

import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内部时钟页的纯逻辑单测（任务 90JL）。
 *
 * 这里覆盖四类「看截图看不出来、错了却很明显」的口径：
 * ① 时间补零；② 下一次整分还差多少毫秒；③ 电脑四态 → 状态点；④ 非桌搭模式必须退场。
 * 全部是纯函数，不需要真机、不碰 Android 类。
 */
class ClockLogicTest {

    // ------------------------------------------------------------------
    // 时间格式
    // ------------------------------------------------------------------

    /** 常规时间：分钟补零，小时补零。 */
    @Test
    fun formatHourMinute_padsBothParts() {
        assertEquals("07:05", ClockLogic.formatHourMinute(7, 5))
        assertEquals("00:00", ClockLogic.formatHourMinute(0, 0))
        assertEquals("23:59", ClockLogic.formatHourMinute(23, 59))
        assertEquals("12:30", ClockLogic.formatHourMinute(12, 30))
    }

    /** 越界值一律夹紧，绝不抛异常（时区 / 系统给出的怪值不能把时钟页打崩）。 */
    @Test
    fun formatHourMinute_clampsOutOfRange() {
        assertEquals("23:59", ClockLogic.formatHourMinute(99, 99))
        assertEquals("00:00", ClockLogic.formatHourMinute(-1, -1))
    }

    // ------------------------------------------------------------------
    // 下一次整分
    // ------------------------------------------------------------------

    /** 整分那一刻：还差整整 60 秒（等于下一分钟的开始）。 */
    @Test
    fun millisUntilNextMinute_atZeroSeconds_isFullMinute() {
        assertEquals(60_000L, ClockLogic.millisUntilNextMinute(0, 0))
    }

    /** 第 59 秒 900 毫秒：只差 100 毫秒就到整分（这是「跳变不晚」的关键）。 */
    @Test
    fun millisUntilNextMinute_justBeforeNext_isShort() {
        assertEquals(100L, ClockLogic.millisUntilNextMinute(59, 900))
    }

    /** 第 30 秒：还差 30 秒。 */
    @Test
    fun millisUntilNextMinute_halfMinute() {
        assertEquals(30_000L, ClockLogic.millisUntilNextMinute(30, 0))
    }

    /** 非法秒数退回 1 秒：宁可多醒一次，也不能返回 0 / 负数把自己卡死。 */
    @Test
    fun millisUntilNextMinute_invalidSecond_fallsBackToOneSecond() {
        assertEquals(1_000L, ClockLogic.millisUntilNextMinute(-1, 0))
        assertEquals(1_000L, ClockLogic.millisUntilNextMinute(60, 0))
    }

    /** 毫秒位非法时按 0 处理（返回值仍必须是正数）。 */
    @Test
    fun millisUntilNextMinute_invalidMillis_treatedAsZero() {
        assertEquals(30_000L, ClockLogic.millisUntilNextMinute(30, 5000))
    }

    // ------------------------------------------------------------------
    // 星期
    // ------------------------------------------------------------------

    /** ISO 星期 1–7 → 0–6：周一是 0，周日是 6。 */
    @Test
    fun weekdayIndex_mapsIsoToZeroBased() {
        assertEquals(0, ClockLogic.weekdayIndex(1))
        assertEquals(6, ClockLogic.weekdayIndex(7))
        assertEquals(4, ClockLogic.weekdayIndex(5))
    }

    /** 越界按周一（显示「星期一」也比崩溃或空白强）。 */
    @Test
    fun weekdayIndex_outOfRange_fallsBackToMonday() {
        assertEquals(0, ClockLogic.weekdayIndex(0))
        assertEquals(0, ClockLogic.weekdayIndex(8))
    }

    // ------------------------------------------------------------------
    // 连接状态
    // ------------------------------------------------------------------

    /** 四态一一对应，谁都不许并进别人那一档。 */
    @Test
    fun statusKindOf_coversAllFourStates() {
        assertEquals(ClockStatus.ONLINE, ClockLogic.statusKindOf(PcState.Online))
        assertEquals(ClockStatus.CONNECTING, ClockLogic.statusKindOf(PcState.Connecting))
        assertEquals(ClockStatus.OFFLINE, ClockLogic.statusKindOf(PcState.Offline))
        assertEquals(ClockStatus.ERROR, ClockLogic.statusKindOf(PcState.Error(LinkError.TokenInvalid)))
    }

    /** 在线且电脑名非空 → 状态行后面拼电脑名。 */
    @Test
    fun statusLine_onlineWithName_showsName() {
        val line = ClockLogic.statusLineOf(PcState.Online, "  <PC_NAME>  ")
        assertEquals(ClockStatus.ONLINE, line.kind)
        assertEquals("<PC_NAME>", line.pcName)
        assertTrue("调过 trim 之后要拼进状态行", line.showPcName)
    }

    /** 离线即使有（上一次的）电脑名也不拼：离线时那句话的重点是「连不上」。 */
    @Test
    fun statusLine_offline_neverShowsName() {
        val line = ClockLogic.statusLineOf(PcState.Offline, "<PC_NAME>")
        assertEquals(ClockStatus.OFFLINE, line.kind)
        assertFalse(line.showPcName)
    }

    /** 在线但还没收到过电脑名：不显示「在线 · 」这种尾巴。 */
    @Test
    fun statusLine_onlineWithoutName_doesNotShowName() {
        val line = ClockLogic.statusLineOf(PcState.Online, "   ")
        assertEquals("", line.pcName)
        assertFalse(line.showPcName)
    }

    // ------------------------------------------------------------------
    // 只许在桌搭模式出现
    // ------------------------------------------------------------------

    /** 只有 DESK 才留下；PANEL / DESKTOP / 未知值一律退场（硬性要求 8）。 */
    @Test
    fun shouldStayVisible_onlyInDeskMode() {
        assertTrue(ClockLogic.shouldStayVisible("DESK"))
        assertFalse(ClockLogic.shouldStayVisible("PANEL"))
        assertFalse(ClockLogic.shouldStayVisible("DESKTOP"))
        assertFalse(ClockLogic.shouldStayVisible(null))
        assertFalse(ClockLogic.shouldStayVisible(""))
    }

    // ------------------------------------------------------------------
    // 下一秒（2026-11-27 改版：时钟页显示秒，刷新节奏从每分钟改成每秒）
    // ------------------------------------------------------------------

    /** 整秒那一刻：还差 1000ms 到下一秒。 */
    @Test
    fun millisUntilNextSecond_atZero_isFullSecond() {
        assertEquals(1_000L, ClockLogic.millisUntilNextSecond(0))
    }

    /** 900ms：只差 100ms —— 这是「秒跳不晚」的关键。 */
    @Test
    fun millisUntilNextSecond_justBefore_isShort() {
        assertEquals(100L, ClockLogic.millisUntilNextSecond(900))
    }

    /** 999ms：只差 1ms。 */
    @Test
    fun millisUntilNextSecond_atLastMillis_isOne() {
        assertEquals(1L, ClockLogic.millisUntilNextSecond(999))
    }

    /** 非法毫秒位按 0 处理，返回值仍是正数（绝不返回 0 / 负数把自己卡死）。 */
    @Test
    fun millisUntilNextSecond_invalidMillis_stillPositive() {
        assertEquals(1_000L, ClockLogic.millisUntilNextSecond(-1))
        assertEquals(1_000L, ClockLogic.millisUntilNextSecond(5000))
    }

    // ------------------------------------------------------------------
    // 两位补零（翻页卡与秒都用它）
    // ------------------------------------------------------------------

    /** 0–9 补成两位，10 以上原样。 */
    @Test
    fun pad2_padsSingleDigit() {
        assertEquals("00", ClockLogic.pad2(0))
        assertEquals("05", ClockLogic.pad2(5))
        assertEquals("09", ClockLogic.pad2(9))
        assertEquals("10", ClockLogic.pad2(10))
        assertEquals("59", ClockLogic.pad2(59))
    }

    /** 负数按 0 处理（时间不可能是负数，出现就说明取值错了）。 */
    @Test
    fun pad2_negative_becomesZero() {
        assertEquals("00", ClockLogic.pad2(-3))
    }
}
