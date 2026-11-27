package com.mmmikuuu.desklink.ui.clock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlinx.coroutines.delay
import java.time.LocalDateTime

/**
 * 时钟页的主体（任务 90JL）。
 *
 * 三条口径，改动前先看：
 * 1. **颜色只从 [LocalTokens] 取**：本文件（以及整个 ui/clock 目录）里
 *    不许出现任何 Color(0x…) 字面量，脚本 scripts/check-tokens.ps1 必须 0 命中；
 * 2. **字号只用令牌**：5 级正文 + 时钟页专用的 clockLarge / clockMedium 两档，
 *    不许写 15sp、17sp 之类的中间值；
 * 3. **极简版**：只有近黑底、冷白大字、一行小状态点。不做发光、渐变、背景图、装饰线
 *    （使用者 2026-11-27 明确要求：要加也得等看过这一版再议）。
 *
 * 关于「分钟跳变要平滑」：这里**不做任何补间动画**，平滑靠两点保证 ——
 * ① 数字用等宽字形（[FontFamily.Monospace]），换数字时每个字符宽度完全一致，
 *    整行不会左右抖半格；② 刷新精确对齐到整分（见 [rememberMinuteTick]），
 *    跳变不会晚半秒，看起来是一次到位，而不是慢慢爬。
 * 这样也顺带满足了「reduceMotion=true 时不做任何动画」——本来就没有动画。
 */
@Composable
internal fun ClockScreen() {
    val t = LocalTokens.current
    val clock = rememberMinuteTick()
    val pcState by PcStateProvider.state.collectAsState()
    val pcName by PcStateProvider.pcName.collectAsState()
    val status = ClockLogic.statusLineOf(pcState, pcName)

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 底色铺到屏幕最边缘（铁律 19）：enableEdgeToEdge 之后由这里负责上色
            .background(t.page)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                // 刘海 / 导航条让开：横屏时刘海在左侧，靠 displayCutoutPadding 让开
                .displayCutoutPadding()
                .safeDrawingPadding()
                .padding(horizontal = Tokens.Space.xl, vertical = Tokens.Space.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // ① 超大时间：等宽字形，宽度不随数字变化抖动
            Text(
                text = ClockLogic.formatHourMinute(clock.hour, clock.minute),
                color = t.ink,
                fontSize = Tokens.Font.clockLarge,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Light,
                textAlign = TextAlign.Center,
                maxLines = 1
            )

            Spacer(modifier = Modifier.height(Tokens.Space.md))

            // ② 日期（含星期）：中文用系统字体，字号走 clockMedium
            Text(
                text = stringResource(R.string.clock_date_month_day, clock.month, clock.dayOfMonth) +
                    " " + stringResource(weekdayResOf(ClockLogic.weekdayIndex(clock.dayOfWeek))),
                color = t.inkSecondary,
                fontSize = Tokens.Font.clockMedium,
                textAlign = TextAlign.Center,
                maxLines = 1
            )

            Spacer(modifier = Modifier.height(Tokens.Space.xl))

            // ③ 一行小状态点：点 + 文字（在线 / 在线 · 电脑名 / 离线 / 连接中 / 出错）
            StatusRow(status = status)
        }
    }
}

/**
 * 状态行：一个 8dp 的圆点 + 一句中文。
 *
 * 点的颜色只在这四个语义令牌里选（DESIGN.md §二）：
 * 在线 success、连接中 accent、离线 inkTertiary、错误 danger。
 * 圆点本身是纯装饰（旁边一定有文字说明），所以不写 contentDescription。
 */
@Composable
private fun StatusRow(status: ClockLogic.StatusLine) {
    val t = LocalTokens.current
    // 点的颜色与文字颜色分开取：离线时用一个更弱的三级文，避免灰点太抢眼
    val dotColor: Color = when (status.kind) {
        ClockStatus.ONLINE -> t.success
        ClockStatus.CONNECTING -> t.accent
        ClockStatus.OFFLINE -> t.inkTertiary
        ClockStatus.ERROR -> t.danger
    }
    val textColor: Color = when (status.kind) {
        ClockStatus.ONLINE -> t.success
        ClockStatus.CONNECTING -> t.inkSecondary
        ClockStatus.OFFLINE -> t.inkTertiary
        ClockStatus.ERROR -> t.danger
    }
    val label = stringResource(statusTextResOf(status.kind))

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.Space.sm)
    ) {
        Box(
            modifier = Modifier
                .size(Tokens.Space.sm)
                .clip(CircleShape)
                .background(dotColor)
        )
        // 文字本身就说明了状态，读屏不需要再念一遍圆点
        Text(
            text = if (status.showPcName) label + " · " + status.pcName else label,
            color = textColor,
            fontSize = Tokens.Font.bodyLarge,
            maxLines = 1
        )
    }
}

/** 一行时钟需要的时间字段（只留界面真正用到的）。 */
private data class ClockTick(
    val hour: Int,
    val minute: Int,
    val month: Int,
    val dayOfMonth: Int,
    /** ISO 星期：周一 = 1 … 周日 = 7。 */
    val dayOfWeek: Int
)

/**
 * 每分钟刷新一次的时间源（**不按秒轮询**）。
 *
 * 为什么用 produceState 而不是 rememberInfiniteTransition：
 * 我们不要动画，只要「整分那一刻重算一次」。produceState 在界面离开组合时自动取消协程，
 * 不会在后台留下一个每秒醒的循环（那是耗电大户，也是任务 25 性能复测的重点）。
 *
 * 醒来时刻由 [ClockLogic.millisUntilNextMinute] 精确算出：睡到下一个整分，
 * 所以跳变不会比真实时间晚——差 1 秒的话和电脑上的钟摆一起看就对不上了。
 */
@Composable
private fun rememberMinuteTick(): ClockTick {
    val tick by produceState(initialValue = readClockTick()) {
        while (true) {
            val now = LocalDateTime.now()
            value = ClockTick(
                hour = now.hour,
                minute = now.minute,
                month = now.monthValue,
                dayOfMonth = now.dayOfMonth,
                dayOfWeek = now.dayOfWeek.value
            )
            delay(ClockLogic.millisUntilNextMinute(now.second, now.nano / 1_000_000))
        }
    }
    return tick
}

/** 首次组合时立刻算一次，避免第一帧空着（空一帧会看到时间闪一下）。 */
private fun readClockTick(): ClockTick {
    val now = LocalDateTime.now()
    return ClockTick(
        hour = now.hour,
        minute = now.minute,
        month = now.monthValue,
        dayOfMonth = now.dayOfMonth,
        dayOfWeek = now.dayOfWeek.value
    )
}

/** 星期下标（0 = 周一 … 6 = 周日）→ 文案资源；越界按周一。 */
private fun weekdayResOf(index: Int): Int = when (index) {
    0 -> R.string.clock_weekday_mon
    1 -> R.string.clock_weekday_tue
    2 -> R.string.clock_weekday_wed
    3 -> R.string.clock_weekday_thu
    4 -> R.string.clock_weekday_fri
    5 -> R.string.clock_weekday_sat
    else -> R.string.clock_weekday_sun
}

/** 连接状态 → 文案资源。 */
private fun statusTextResOf(kind: ClockStatus): Int = when (kind) {
    ClockStatus.ONLINE -> R.string.clock_status_online
    ClockStatus.CONNECTING -> R.string.clock_status_connecting
    ClockStatus.OFFLINE -> R.string.clock_status_offline
    ClockStatus.ERROR -> R.string.clock_status_error
}
