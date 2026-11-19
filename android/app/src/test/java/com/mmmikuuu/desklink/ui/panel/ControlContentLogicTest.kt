package com.mmmikuuu.desklink.ui.panel

import com.mmmikuuu.desklink.net.AgoSpan
import com.mmmikuuu.desklink.net.AgoUnit
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「开机」按钮禁用规则的 JVM 单测（任务 10）。
 *
 * 规则只有一条：**没配置 PC 地址**（四态为 Error(ConfigMissing)）时禁用，其余一律可点。
 * 这五个用例把「离线也必须能点开机」这条最容易写反的地方锁住了。
 */
class ControlContentLogicTest {

    /** 配置不全（host 为空 / 端口非法）：开机必须禁用。 */
    @Test
    fun wakeDisabled_whenConfigMissing() {
        assertTrue(isWakeDisabled(PcState.Error(LinkError.ConfigMissing)))
    }

    /** 电脑离线：这正是要开机的场景，按钮必须可点。 */
    @Test
    fun wakeEnabled_whenOffline() {
        assertFalse(isWakeDisabled(PcState.Offline))
    }

    /** 在线：按钮可点（用户可能想重启电脑，行为由状态机决定）。 */
    @Test
    fun wakeEnabled_whenOnline() {
        assertFalse(isWakeDisabled(PcState.Online))
    }

    /** 正在连接：还看不出配置对不对，不禁用（真按下去时状态机自己会校验）。 */
    @Test
    fun wakeEnabled_whenConnecting() {
        assertFalse(isWakeDisabled(PcState.Connecting))
    }

    /** token 错 / 连不上主机 / 电脑端没启动 / 未知错误：都算「配置过」，不禁用。 */
    @Test
    fun wakeEnabled_whenOtherErrors() {
        listOf(
            LinkError.TokenInvalid,
            LinkError.HostUnreachable,
            LinkError.AgentDown,
            LinkError.Unknown
        ).forEach { reason ->
            assertFalse("LinkError=$reason 不该禁用开机", isWakeDisabled(PcState.Error(reason)))
        }
    }

    // ------------------------------------------------------------------
    // 任务 25A：满屏构图的排法判定
    // ------------------------------------------------------------------

    /** 竖屏主面板（411 x 800 左右）：竖长 → 状态区在上、网格排两行。 */
    @Test
    fun layoutIsTall_whenHeightDominates() {
        assertEquals(ControlLayout.TALL, controlLayoutOf(379f, 800f))
    }

    /** 横屏主面板左栏（约 540 x 330）与悬浮窗（320 x 280 / 380 x 220）：宽扁 → 按钮排一行。 */
    @Test
    fun layoutIsWide_whenWidthDominates() {
        assertEquals(ControlLayout.WIDE, controlLayoutOf(540f, 330f))
        assertEquals(ControlLayout.WIDE, controlLayoutOf(320f, 280f))
        assertEquals(ControlLayout.WIDE, controlLayoutOf(380f, 220f))
    }

    /** 正方形按竖长处理：两行网格比一行四格更不容易把中文短标签挤成两行。 */
    @Test
    fun layoutIsTall_whenSquare() {
        assertEquals(ControlLayout.TALL, controlLayoutOf(300f, 300f))
    }

    // ------------------------------------------------------------------
    // 任务 90A：「上次在线」这一行
    // ------------------------------------------------------------------

    /** 在线时整行不渲染：哪怕调用方把文案递进来了，也不许画「上次在线」。 */
    @Test
    fun lastOnlineLineHidden_whenOnline() {
        assertFalse(shouldShowLastOnlineLine(PcState.Online, "上次在线：11-18 22:00（刚刚）"))
    }

    /** 连接中也不显示：那时还不知道连不连得上，这一行没有意义。 */
    @Test
    fun lastOnlineLineHidden_whenConnecting() {
        assertFalse(shouldShowLastOnlineLine(PcState.Connecting, "上次在线：11-18 22:00（刚刚）"))
    }

    /** 离线 / 错误才显示（用户需要知道「多久没连上」）。 */
    @Test
    fun lastOnlineLineShown_whenOfflineOrError() {
        val line = "上次在线：11-18 22:00（刚刚）"
        assertTrue(shouldShowLastOnlineLine(PcState.Offline, line))
        assertTrue(shouldShowLastOnlineLine(PcState.Error(LinkError.HostUnreachable), line))
    }

    /** 调用方没提供（悬浮面板不递这一行）或从没连上过：不显示。 */
    @Test
    fun lastOnlineLineHidden_whenNoHint() {
        assertFalse(shouldShowLastOnlineLine(PcState.Offline, null))
        assertFalse(shouldShowLastOnlineLine(PcState.Offline, "   "))
    }

    /** 相对时间粒度到分钟：满 1 分钟就是「1 分钟前」，不是「刚刚」。 */
    @Test
    fun lastOnlineAgo_minuteGranularity() {
        val base = 1_700_000_000_000L
        assertEquals(AgoSpan(0L, AgoUnit.JUST_NOW), lastOnlineAgoOf(base, base))
        assertEquals(AgoSpan(0L, AgoUnit.JUST_NOW), lastOnlineAgoOf(base + 59_000L, base))
        assertEquals(
            "满 1 分钟必须显示 1 分钟前",
            AgoSpan(1L, AgoUnit.MINUTES),
            lastOnlineAgoOf(base + 60_000L, base)
        )
        assertEquals(AgoSpan(59L, AgoUnit.MINUTES), lastOnlineAgoOf(base + 59L * 60_000L, base))
    }

    /** 小时 / 天分档，以及手机时间被往回调时的兜底（不许出现负的分钟数）。 */
    @Test
    fun lastOnlineAgo_hoursDaysAndClockBackwards() {
        val base = 1_700_000_000_000L
        assertEquals(AgoSpan(1L, AgoUnit.HOURS), lastOnlineAgoOf(base + 60L * 60_000L, base))
        assertEquals(AgoSpan(1L, AgoUnit.DAYS), lastOnlineAgoOf(base + 24L * 60L * 60_000L, base))
        assertEquals(
            "时钟回拨按刚刚处理",
            AgoSpan(0L, AgoUnit.JUST_NOW),
            lastOnlineAgoOf(base - 5_000L, base)
        )
    }

    // ------------------------------------------------------------------
    // 任务 90H：状态块的两行事实
    // ------------------------------------------------------------------

    /** ping 通了：第一行「电脑在线」。 */
    @Test
    fun pcLineOnline_whenPingReachable() {
        assertEquals(PcAliveLine.ONLINE, pcAliveLineOf(alive = true, probeFailed = false))
    }

    /** ping 不通：第一行「电脑不在线」（电脑真的关着）。 */
    @Test
    fun pcLineOffline_whenPingUnreachable() {
        assertEquals(PcAliveLine.OFFLINE, pcAliveLineOf(alive = false, probeFailed = false))
    }

    /** 还没测过（null）：第一行「检测中」。 */
    @Test
    fun pcLineChecking_whenNeverProbed() {
        assertEquals(PcAliveLine.CHECKING, pcAliveLineOf(alive = null, probeFailed = false))
    }

    /**
     * root 被拒 / 超时：第一行必须是「检测不可用」，**不许**显示成「电脑不在线」。
     *
     * 这是任务书 §五 第一条：把权限问题显示成电脑关机，用户会白按一次开机键。
     */
    @Test
    fun pcLineUnavailable_whenProbeFailed() {
        assertEquals(PcAliveLine.UNAVAILABLE, pcAliveLineOf(alive = null, probeFailed = true))
        assertEquals(
            "探测失败优先于上一次的结论",
            PcAliveLine.UNAVAILABLE,
            pcAliveLineOf(alive = true, probeFailed = true)
        )
        assertEquals(
            "探测失败也不许退化成不在线",
            PcAliveLine.UNAVAILABLE,
            pcAliveLineOf(alive = false, probeFailed = true)
        )
    }

    /** 四态 → 第二行的三条文案：在线 / 未启动 / 未知。 */
    @Test
    fun serviceLineFollowsFourStates() {
        assertEquals(ServiceLine.ONLINE, serviceLineOf(PcState.Online))
        assertEquals(ServiceLine.NOT_STARTED, serviceLineOf(PcState.Offline))
        assertEquals(ServiceLine.UNKNOWN, serviceLineOf(PcState.Connecting))
    }

    /**
     * 错误态分两拨：能断定「服务没起来」的（电脑端没启动 / 连不上主机）→ 服务未启动；
     * 配置类问题（token / 地址 / 未知）→ 服务状态未知（服务可能在跑，是配置不对）。
     */
    @Test
    fun serviceLineSplitsErrorReasons() {
        assertEquals(
            ServiceLine.NOT_STARTED,
            serviceLineOf(PcState.Error(LinkError.AgentDown))
        )
        assertEquals(
            ServiceLine.NOT_STARTED,
            serviceLineOf(PcState.Error(LinkError.HostUnreachable))
        )
        listOf(LinkError.TokenInvalid, LinkError.ConfigMissing, LinkError.Unknown).forEach { reason ->
            assertEquals(
                "LinkError=" + reason + " 时服务状态应未知",
                ServiceLine.UNKNOWN,
                serviceLineOf(PcState.Error(reason))
            )
        }
    }

    /**
     * 两张表合起来的组合验收（任务要求：Online / Offline / Error × 电脑三态）。
     *
     * 这一张表就是「电脑开着但服务停掉」「电脑关机」「两行都在线」三种现场的判据：
     * · 电脑在线 + 服务未启动 → (ONLINE, NOT_STARTED)：这正是本任务要区分出来的那种状态；
     * · 电脑不在线 + 服务未启动 → (OFFLINE, NOT_STARTED)：电脑关机；
     * · 电脑在线 + 服务在线 → (ONLINE, ONLINE)：一切正常。
     */
    @Test
    fun statusLinesMatrix() {
        // 第一行只由 ping 的结果决定，与四态无关
        listOf(PcState.Online, PcState.Offline, PcState.Error(LinkError.AgentDown)).forEach { state ->
            assertEquals(PcAliveLine.ONLINE, statusLinesOf(state, alive = true).pc)
            assertEquals(PcAliveLine.OFFLINE, statusLinesOf(state, alive = false).pc)
            assertEquals(PcAliveLine.CHECKING, statusLinesOf(state, alive = null).pc)
        }

        // 三种现场
        assertEquals(
            "电脑开着、服务停掉",
            StatusLines(PcAliveLine.ONLINE, ServiceLine.NOT_STARTED),
            statusLinesOf(PcState.Error(LinkError.AgentDown), alive = true)
        )
        assertEquals(
            "电脑关机",
            StatusLines(PcAliveLine.OFFLINE, ServiceLine.NOT_STARTED),
            statusLinesOf(PcState.Offline, alive = false)
        )
        assertEquals(
            "两行都在线",
            StatusLines(PcAliveLine.ONLINE, ServiceLine.ONLINE),
            statusLinesOf(PcState.Online, alive = true)
        )
        assertEquals(
            "root 被拒时第一行是检测不可用、第二行照旧",
            StatusLines(PcAliveLine.UNAVAILABLE, ServiceLine.ONLINE),
            statusLinesOf(PcState.Online, alive = true, probeFailed = true)
        )
    }
}

