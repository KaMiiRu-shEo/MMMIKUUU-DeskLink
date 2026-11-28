package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.ui.clock.ClockLogic
import com.mmmikuuu.desklink.ui.clock.ClockTick
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * date 模块（任务 90JL3）：只实现 D1「单行小字」。
 *
 * 口径（协议 §1.3，与 90JL 现状逐字一致）：
 * - 单行、水平居中、垂直居中于模块框；
 * - 字号 Tokens.Font.bodyLarge（16sp）× scale，**不是** clockMedium 40sp；
 * - 字距 −0.2sp；颜色 inkTertiary；
 * - 超出框宽时末尾省略号（协议要求「90JL3 实现」）。
 *
 * D2「竖排」本期只声明：变体表里已登记，但默认布局不用它，
 * 真被选中时按 D1 的形态画（见 [DateModule]），完整竖排等后续卡补。
 */

/**
 * 日期模块入口。
 *
 * @param tick 当前时间（年月日 + 星期都在里面）
 * @param dimAlpha 夜间降亮系数
 */
@Composable
internal fun DateModule(
    slot: ModuleSlot,
    tick: ClockTick,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current

    // 字号 = 令牌档 × 最终系数（含 module.scale 与 fitScale，见 ClockLayoutMath.fontScaleOf）
    val fontPx = with(density) { Tokens.Font.bodyLarge.toPx() } * slot.scale
    val font = with(density) { fontPx.toSp() }

    // 文案：2026 年 11 月 28 日  星期六（与 90JL 现状逐字一致）
    val text = stringResource(
        R.string.clock_date_full,
        tick.year,
        tick.month,
        tick.dayOfMonth
    ) + "  " + stringResource(weekdayResOf(ClockLogic.weekdayIndex(tick.dayOfWeek)))

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            modifier = Modifier.fillMaxWidth(),
            color = t.inkTertiary.copy(alpha = dimAlpha),
            fontSize = font,
            // 字距收紧（使用者要求「字间距调小」）：日期是一句短语，字要连成气
            letterSpacing = (-0.2).sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            // 协议要求：超出框宽时末尾省略号，而不是把字压扁
            overflow = TextOverflow.Ellipsis
        )
    }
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
