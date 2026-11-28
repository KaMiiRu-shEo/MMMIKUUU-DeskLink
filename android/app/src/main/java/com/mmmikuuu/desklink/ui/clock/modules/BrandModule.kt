package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Box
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
