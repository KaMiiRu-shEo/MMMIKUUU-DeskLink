package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawBehind
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * seconds 模块（任务 90JL3）：只为实现 S1「顶线」。
 *
 * 这一版与 90JL 现状的差别只有一处：**位置由矩形决定**，而不再是「贴屏幕最上沿」。
 * 其余口径一字未改：
 * - 线高固定 3dp × scale（协议 §1.2：不是按框高算）；
 * - 长度 = (秒 + 1) / 60 × 框宽，第 0 秒也有一小段；
 * - 从框的水平中点向两侧对称生长（左右永远等长，不会让画面偏一边）；
 * - 颜色 inkSecondary，不透明度 72% × 夜间系数。
 *
 * 为什么 h（0.0403）不参与：它只是给编辑器留的命中区（协议 §4.4 最后一段）。
 * 谁要是拿 h 当线高，这条线会粗成 8 倍。
 */

/** 秒线基础线高 3dp（乘 scale 后仍然是「细线」这个量级）。 */
private val SecondsLineHeight: Dp = 3.dp

/** 满一分钟时两侧合计伸出框宽的 100%（即整条框宽）。 */
private const val MAX_LINE_FRACTION: Float = 1.0f

/**
 * S1 顶线。
 *
 * @param second 当前秒（0–59）
 * @param dimAlpha 夜间降亮系数
 */
@Composable
internal fun SecondsModule(
    slot: ModuleSlot,
    second: Int,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    // 分派口径（任务 90JL9 收紧）：登记变体各一个分支，else 只做兜底。
    // 目前只登记了 S1，但形状与其它模块统一 —— 将来加 S2 时不必重新搭一遍结构。
    when (ClockRenderers.of(slot.variant)) {
        // S1 顶线：贴框顶向两侧生长的细线（默认变体）
        ClockRenderer.TOP_LINE -> TopLineSeconds(slot = slot, second = second, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：正常路径走不到（resolve 之后一定是登记过的短码）
        else -> TopLineSeconds(slot = slot, second = second, dimAlpha = dimAlpha, modifier = modifier)
    }
}

/**
 * S1 顶线。绘制口径与 90JL 现状逐字一致，只是从入口函数搬到独立函数里，
 * 好让「已登记变体 → 独立分支」这条结构对所有模块都成立。
 */
@Composable
private fun TopLineSeconds(
    slot: ModuleSlot,
    second: Int,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current

    // 0..59 秒 → 0..1；加 1 是为了「第 0 秒」也有一小段，不然整分钟开头看着像坏了
    val progress = (second.coerceIn(0, 59) + 1) / 60f
    val fraction = progress * MAX_LINE_FRACTION

    // 线高 = 3dp × scale（**只乘线粗**，不乘框高）
    val lineH: Dp = (SecondsLineHeight * slot.scale).coerceAtLeast(1.dp)

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                // 线贴**框顶**（协议 §1.2「线贴模块框的顶边」）：
                // 默认布局里框的 y = 0，所以它看起来仍然贴着屏幕最上沿。
                val h = with(density) { lineH.toPx() }
                val w = size.width * fraction
                drawRect(
                    color = t.inkSecondary.copy(alpha = dimAlpha * 0.72f),
                    topLeft = androidx.compose.ui.geometry.Offset(
                        x = (size.width - w) / 2f,
                        y = 0f
                    ),
                    size = androidx.compose.ui.geometry.Size(width = w, height = h)
                )
            }
    )
}

/*
 * 其余 4 个秒变体（S2 圆环 / S3 数字 / S4 刻度条 / S5 竖条）本期只声明、不实现：
 * 变体注册表里没有登记它们（使用者只选了 S1），所以渲染端永远拿不到这些短码。
 * 将来登记后，这里按同样的 [ModuleSlot] 口径各补一个 Composable 即可。
 */
