package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.data.CLOCK_PERF_PLACEHOLDER
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * perf 模块（任务 90JL3）：**本期只画占位符**，不接任何数据。
 *
 * 为什么必须画一个 —：
 * 协议 §1.5 写死「数据未到 / 电脑离线时显示占位符，**不许显示假数据**」。
 * 编造一个「CPU 12%」既会让使用者误判电脑状态，也会在 90JM 接真数据时掩盖问题。
 *
 * 为什么默认布局里它是隐藏的：90JL2A 拍板「本期无数据，先别出现在第一眼」。
 * 本模块的实现留着，90JL4 让使用者打开时立刻就有东西看。
 */

/**
 * P1 单行：所有指标连成一行（本期就是那一个占位符）。
 *
 * 口径按协议 §1.5：Font.body（14sp）× scale、等宽数字、颜色 inkSecondary、
 * 左上对齐（它是个方块，内容不该浮在正中）。
 */
@Composable
internal fun PerfModule(
    slot: ModuleSlot,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val fontPx = with(density) { Tokens.Font.body.toPx() } * slot.scale
    val font = with(density) { fontPx.toSp() }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopStart
    ) {
        Text(
            text = CLOCK_PERF_PLACEHOLDER,
            color = t.inkSecondary.copy(alpha = dimAlpha),
            fontSize = font,
            // 等宽数字：接真数据后各位数才会对齐（现在只有一个占位符，口径先立住）
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
