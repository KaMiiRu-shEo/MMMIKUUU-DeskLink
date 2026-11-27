package com.mmmikuuu.desklink.ui.clock

import com.mmmikuuu.desklink.net.PcState

/**
 * 内部时钟页的**纯逻辑**（任务 90JL）。
 *
 * 为什么单独抽一个文件：时钟页上真正需要验证的东西全是「输入 → 输出」——
 * 时间怎么补零、下一次分钟跳变还要等多久、电脑四态翻译成哪一种连接状态、
 * 星期几怎么写成中文下标。这些都能在 JVM 单测里跑，不用为了看一眼「07:05」去真机截图。
 *
 * 这个文件**不许**出现任何 Android 类（Context / Color / dp 都不行）：
 * 一旦引入，gradlew test 就跑不起来了，也就没法在合入前锁住格式。
 */
internal object ClockLogic {

    /**
     * 把时、分格式化成两位的「时:分」。
     *
     * 为什么自己拼而不是用 java.time 的 DateTimeFormatter：
     * 时钟页每 60 秒只算一次，自己拼更不容易在时区 / locale 上出意外
     * （某些地区默认用 12 小时制，会变成「下午 3:05」，那就不是钟了）。
     */
    fun formatHourMinute(hour: Int, minute: Int): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        return pad2(h) + ":" + pad2(m)
    }

    /** 两位补零；负数按 0 处理（时间不可能是负数，出现就说明取值错了）。 */
    fun pad2(value: Int): String {
        val v = if (value < 0) 0 else value
        return if (v < 10) "0" + v else v.toString()
    }

    /**
     * 距离「下一个整秒」还有多少毫秒。
     *
     * 这一版时钟页要显示秒，所以刷新节奏从「每分钟」改成「每秒」。
     * 醒来时刻对齐到整秒（1000 减当前毫秒），秒跳就不会比真实时间晚，
     * 和电脑上的钟对拍也不会差半拍。
     *
     * @param millis 当前毫秒位（0–999）
     * @return 1–1000 之间的毫秒数；取值非法时退回 200ms（宁可多醒一次，也不能卡住）
     */
    fun millisUntilNextSecond(millis: Int): Long {
        val ms = if (millis in 0..999) millis else 0
        val remain = 1_000L - ms
        return if (remain in 1..1_000L) remain else 200L
    }

    /**
     * 距离「下一次整分钟」还有多少毫秒。
     *
     * 时钟页**不按秒轮询**：秒针不显示，每秒醒一次只会白耗电。但也不能每 60 秒
     * 拍一次脑袋——那样分钟跳变会比真实时间晚最多 1 秒，两个钟摆一起看就对不上。
     * 所以每轮都算出「还差多少到整分」，睡到那一刻再刷新。
     *
     * @param second 当前秒（0–59）
     * @param millis 当前毫秒（0–999）
     * @return 1–60000 之间的毫秒数；取值非法时退回 1 秒（宁可多醒一次，也不能卡住）
     */
    fun millisUntilNextMinute(second: Int, millis: Int): Long {
        if (second !in 0..59) return 1_000L
        val ms = if (millis in 0..999) millis else 0
        val passed = second * 1_000L + ms
        val remain = 60_000L - passed
        return if (remain in 1..60_000L) remain else 1_000L
    }

    /**
     * ISO 星期（java.time.DayOfWeek.value，周一 = 1 … 周日 = 7）→ 0–6 的下标。
     *
     * 下标口径与 strings.xml 里的 clock_weekday_mon … clock_weekday_sun 一致：
     * 0 = 周一，6 = 周日。界面按这个下标取中文，逻辑层不出现任何中文字面量。
     *
     * 越界一律按周一处理：真的出现越界，屏幕上显示「星期一」也比崩溃或显示空白强。
     */
    fun weekdayIndex(isoDayOfWeek: Int): Int {
        if (isoDayOfWeek !in 1..7) return 0
        return isoDayOfWeek - 1
    }

    /**
     * 电脑四态 → 时钟页的四种连接状态。
     *
     * 为什么把 Connecting 单独列出来而不是并入「离线」：
     * 刚亮屏、刚切换到桌搭时一定会有那么一两秒在连接中，并入离线会让状态点在
     * 「离线（灰）→ 在线（绿）」之间先闪一下灰色，看起来像掉线。
     *
     * Error 单独成一档（红点）：那是需要用户动手的（token 错 / 地址没填），
     * 与「电脑关着」不是一回事，不能混成同一个灰点。
     */
    fun statusKindOf(state: PcState): ClockStatus = when (state) {
        PcState.Online -> ClockStatus.ONLINE
        PcState.Connecting -> ClockStatus.CONNECTING
        PcState.Offline -> ClockStatus.OFFLINE
        is PcState.Error -> ClockStatus.ERROR
    }

    /**
     * 连接状态行的**要素**：不是最终字符串，而是一组「该显示哪条文案」的判定结果。
     *
     * 为什么要拆：中文字面量必须留在 strings.xml（铁律 16），
     * 而「有没有电脑名」「该不该显示电脑名」是逻辑问题，得能在单测里锁住。
     *
     * @param showPcName 是否把电脑名拼在后面（在线**且**电脑名非空时才显示）
     */
    data class StatusLine(
        val kind: ClockStatus,
        /** 电脑名（已 trim）；空串表示还没收到过 hello.pcName。 */
        val pcName: String,
        /** 最终是否要把电脑名拼进状态行。 */
        val showPcName: Boolean
    )

    /** 由电脑四态与电脑名算出状态行要素（在线且名字非空才拼名字）。 */
    fun statusLineOf(state: PcState, pcName: String): StatusLine {
        val name = pcName.trim()
        val kind = statusKindOf(state)
        return StatusLine(
            kind = kind,
            pcName = name,
            showPcName = kind == ClockStatus.ONLINE && name.isNotEmpty()
        )
    }

    /**
     * 时钟页在**非桌搭模式**下必须立刻退出（硬性要求 8）。
     *
     * @param currentModeName 状态机此刻的 UiMode.displayName（"PANEL" / "DESK" / "DESKTOP"）
     * @return true = 还该留在屏幕上；false = 立刻 finish
     */
    fun shouldStayVisible(currentModeName: String?): Boolean = currentModeName == MODE_DESK

    /** 桌搭模式的 UiMode.displayName（与 UiMode.DESK.displayName 逐字一致）。 */
    const val MODE_DESK: String = "DESK"
}

/**
 * 时钟页状态点与状态文字的四种状态（在线 / 连接中 / 离线 / 错误）。
 *
 * 只有这四个值，**不**把颜色写在这里：颜色只能从 LocalTokens.current.* 取，
 * 本文件保持「零 Android 依赖」，才好写单测。
 */
internal enum class ClockStatus {
    /** 在线：绿点。 */
    ONLINE,

    /** 连接中：青点（accent 只用于可交互与状态，DESIGN.md §一.3）。 */
    CONNECTING,

    /** 离线：三级文灰点。 */
    OFFLINE,

    /** 错误（需要用户动手）：红点。 */
    ERROR
}
