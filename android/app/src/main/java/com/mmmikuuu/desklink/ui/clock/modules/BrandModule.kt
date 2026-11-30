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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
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
    // 分派口径（任务 90JL9 收紧）：两个已登记变体各自一个分支，**B1 不再兼任兜底**。
    //
    // 上一版写的是 `if (style == "B3") { ...; return }`，后面直接画 B1；
    // 那样「B1 的实现」与「兜底」是同一段代码，删掉 B1 分支不会有任何报错。
    when (ClockRenderers.of(slot.variant)) {
        // B1 角落小字（默认变体）
        ClockRenderer.BRAND_CORNER -> CornerBrand(slot = slot, dimAlpha = dimAlpha, modifier = modifier)
        // B3 竖排侧标：逐字竖排，贴右边缘
        ClockRenderer.BRAND_VERTICAL -> VerticalBrand(slot = slot, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：正常路径走不到（resolve 之后一定是登记过的短码），画 B1 保证不空白
        else -> CornerBrand(slot = slot, dimAlpha = dimAlpha, modifier = modifier)
    }
}

/**
 * B1 角落小字。
 *
 * 口径（协议 §1.6）：`Font.caption` 12sp × scale、inkTertiary、不透明度 50%、单行省略号。
 * 计算从入口搬进来只是为了给 B3 让出分支位置，参数与对齐方式**一字未改**。
 */
@Composable
private fun CornerBrand(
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
        // 2026-11-29 修：从 BottomEnd 改为 CenterEnd。
        //
        // 使用者反馈「各部件的外框大小与实际内容大小不符」+「编辑模式位置与实际位置不符」，
        // 根因就在这里：brand 的框是 530 x 198 px，而字只有 caption 12sp 约 42px 高。
        // 用 BottomEnd 时字贴在框最底部，于是编辑框画的是 198px 高的一整块，
        // 用户看到的字只占底下 42px —— 框和内容差了一整个框高，拖起来当然对不上。
        // 改成垂直居中后，字始终落在框的正中，框的四条边就是它真正的活动范围。
        contentAlignment = Alignment.CenterEnd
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
    val name = stringResource(R.string.clock_brand_name)

    // 字号必须**同时**满足两个方向，取较小者（2026-11-29 真机修正）：
    // ① 横向：一个字不许比框宽还宽（否则左右被裁）；
    // ② 纵向：8 个字竖排的总高不许超过框高。
    //
    // 上一版只按宽度算（`width × 0.72`），于是 0.05 宽的框算出约 100px 的字，
    // 8 个字叠起来 800px，远超 0.16 高的框（约 230px）—— 真机上只露出最上面两个「M」。
    // 宽度用 0.92 而不是 0.78：竖排侧标的框只有 0.05 宽（≈146px），
    // 留太多余量字会小到看不清（2026-11-29 第一次修正后实测就是"能显示但太小"）。
    // 高度按字数均分，同样是"刚好放下"，不额外留白。
    val byWidth = slot.width * 0.92f
    val byHeight = if (name.isEmpty()) byWidth else slot.height / name.length
    val fontPx = minOf(byWidth, byHeight).coerceAtLeast(1f)

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        // 字距为 0：竖排时行与行之间不该有额外空隙，否则 8 个字又会超出框高
        verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterVertically)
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
