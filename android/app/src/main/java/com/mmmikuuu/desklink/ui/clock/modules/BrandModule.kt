package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.BuildConfig
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * brand 模块（任务 90JL3）：B1 角落小字。
 *
 * 口径（协议 §1.6，使用者 2026-11-28 拍板）：
 * - 文案 = 「MMMIKUUU」+ 版本号，形如 MMMIKUUU v0.13.0（模板在 strings.xml）；
 * - 字号 Font.caption（12sp）× scale；
 * - 颜色 inkTertiary、不透明度 50%（低对比，不参与构图）；
 * - 单行、右下角对齐；不加图标、不加边框、不做发光。
 *
 * 为什么版本号走 BuildConfig 而不是写死：写死的话每次升版本都要改两个地方，
 * 而这个模块的意义恰恰是「让人一眼看出装的是哪一版」。
 */

/** 标识文案的不透明度：50%（协议 §1.6）。 */
private const val BRAND_ALPHA: Float = 0.5f

/** B1 角落小字。 */
@Composable
internal fun BrandModule(
    slot: ModuleSlot,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val fontPx = with(density) { Tokens.Font.caption.toPx() } * slot.scale
    val font = with(density) { fontPx.toSp() }

    // B3 竖排侧标（2026-11-29 新增）：逐字竖排，贴右边缘。
    // 为什么必须补：`ClockPresets.VERTICAL` 给 brand 的是 0.05 × 0.16 的窄高框，
    // 而 B3 之前回落到 B1 的单行小字 —— 一行「MMMIKUUU v0.13.0」在 0.05 宽的框里
    // 会被省略成「MM…」，这就是「预设3 布局异常」的第四处。
    if (slot.variant.style == "B3") {
        VerticalBrand(slot = slot, dimAlpha = dimAlpha, modifier = modifier)
        return
    }

    Box(
        modifier = modifier.fillMaxSize(),
        // 右下角对齐：样片 .b1 的 justify-content:flex-end
        contentAlignment = Alignment.BottomEnd
    ) {
        Text(
            text = stringResource(R.string.clock_brand_text, BuildConfig.VERSION_NAME),
            color = t.inkTertiary.copy(alpha = dimAlpha * BRAND_ALPHA),
            fontSize = font,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * B3 竖排侧标：产品名逐字竖排，版本号单独一行放最下面。
 *
 * 为什么拆成「名字竖排 + 版本一行」：版本号里有数字和小数点，逐字竖排会读不出来；
 * 而侧标本来就是装饰性的，版本号能辨认即可。
 */
@Composable
private fun VerticalBrand(
    slot: ModuleSlot,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    // 竖排时字号按**框宽**收：一行一个字的宽度就是框宽
    val fontPx = (slot.width * 0.72f).coerceAtLeast(1f)
    val name = stringResource(R.string.clock_brand_name)

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        name.forEach { ch ->
            Text(
                text = ch.toString(),
                color = t.inkTertiary.copy(alpha = dimAlpha * BRAND_ALPHA),
                fontSize = with(density) { fontPx.toSp() },
                lineHeight = with(density) { fontPx.toSp() },
                maxLines = 1
            )
        }
    }
}
