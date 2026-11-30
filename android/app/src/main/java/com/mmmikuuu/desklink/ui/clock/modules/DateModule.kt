package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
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
    // 分派口径（任务 90JL9 收紧）：两个已登记变体各自一个分支，**D1 不再兼任兜底**。
    //
    // 上一版是 `if (style == "D2") { ...; return }` + 后面直接写 D1 的绘制。
    // 那种写法看着能跑，但它让「D1 的实现」和「认不出来的兜底」变成同一段代码 ——
    // 以后有人删掉 D1 分支也不会报错。现在 D1 是显式分支，else 单独兜底。
    when (ClockRenderers.of(slot.variant)) {
        // D1 单行小字（默认变体）
        ClockRenderer.DATE_SINGLE -> SingleLineDate(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
        // D2 竖排：年 / 月 / 日 / 星期各一行
        ClockRenderer.DATE_STACKED -> StackedDate(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：正常路径走不到（resolve 之后一定是登记过的短码），画 D1 保证不空白
        else -> SingleLineDate(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
    }
}

/**
 * D1 单行小字。
 *
 * 口径与 90JL 现状**逐字一致**（本卡硬性要求：不许改已实现变体的视觉）：
 * 单行、框内水平与垂直居中、`Font.bodyLarge` 16sp × scale、字距 −0.2sp、
 * 颜色 inkTertiary、超宽走省略号。
 *
 * 令牌与文案的计算从入口函数搬到这里，只是为了给 D2 让出分支位置，
 * 参数一个字都没改（D1 的视觉因此没有任何变化）。
 */
@Composable
private fun SingleLineDate(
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

/**
 * D2 竖排：年 / 月 / 日 / 星期各一行，整列居中。
 *
 * 字号按「一行能不能横着放下」自动缩：用最大字号量一次真实排版宽度，
 * 超了就等比缩小 —— 窄框里宁可字小，也不许溢出或省略（竖排日期被省略就没有意义了）。
 */
@Composable
private fun StackedDate(
    slot: ModuleSlot,
    tick: ClockTick,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()

    // 四行文案：年 / 月日 / 星期（月和日合成一行，四行在窄框里才排得下）
    val lines = listOf(
        stringResource(R.string.clock_d2_year, tick.year),
        stringResource(R.string.clock_d2_month_day, tick.month, tick.dayOfMonth),
        stringResource(weekdayResOf(ClockLogic.weekdayIndex(tick.dayOfWeek)))
    )

    val basePx = with(density) { Tokens.Font.bodyLarge.toPx() } * slot.scale
    // 行高留 1.5 倍，三行 + 行距不许超出框高
    val lineGap = basePx * 0.35f
    val maxHForLines = (slot.height - lineGap * (lines.size - 1)).coerceAtLeast(1f) / lines.size
    val fontPx = remember(lines, slot.width, maxHForLines) {
        // 按最宽那一行收一次（横着不许溢出），再按行高收一次
        val widest = lines.maxByOrNull { it.length } ?: ""
        val probePx = 100f
        val probe = measurer.measure(
            text = widest,
            style = TextStyle(
                fontSize = with(density) { probePx.toSp() },
                letterSpacing = (-0.2).sp
            ),
            maxLines = 1,
            softWrap = false
        )
        val w = probe.size.width.toFloat()
        val h = probe.size.height.toFloat()
        if (w <= 0f || h <= 0f) basePx
        else minOf(slot.width * 0.94f / w, maxHForLines / h) * probePx
    }.coerceAtLeast(1f)

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(with(density) { lineGap.toDp() })
    ) {
        lines.forEach { line ->
            Text(
                text = line,
                color = t.inkTertiary.copy(alpha = dimAlpha),
                fontSize = with(density) { fontPx.toSp() },
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                softWrap = false
            )
        }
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
