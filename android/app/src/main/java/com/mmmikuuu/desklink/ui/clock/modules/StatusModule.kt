package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.ui.clock.ClockLogic
import com.mmmikuuu.desklink.ui.clock.ClockStatus
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * status 模块（任务 90JL3）：C1 圆点 + C2 文字行。
 *
 * 与 90JL 现状的差别有两处，都是本任务要求的变化（协议 §1.4 与 §4.4）：
 * 1. **位置由矩形决定**（默认布局是左上角 0.196 宽），不再写死「右上角 12dp」；
 * 2. **C2 会显示文字**：点 + 在线态 + 电脑名一行排开。
 *
 * 不变的两条：
 * - 颜色只按状态取（绿 / 青 / 灰 / 红），并且都来自 LocalTokens；
 * - 无障碍语义永远是「状态 · 电脑名」，读屏念得出电脑名（协议 §1.4「无障碍」一行）。
 */

/** 状态点直径：Tokens.Space.sm（8dp），乘 scale 后仍是「一个点」的量级。 */
private val DotSize = Tokens.Space.sm

/**
 * 状态模块入口。
 *
 * C1（圆点）在协议里是「只有点，文字进 contentDescription」，默认布局虽然用的是 C2，
 * 但预设 / 手工配置切到 C1 时必须仍是那个安静的圆点，所以两条分支都要有真实现。
 */
@Composable
internal fun StatusModule(
    slot: ModuleSlot,
    status: ClockLogic.StatusLine,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    // 分派口径（任务 90JL9 收紧）：三个已登记变体各自一个分支，**C1 不再兼任兜底**。
    // 上一版把 C1 写在 else 里，等于「C1 = 认不出来的兜底」，删掉它不会有任何报错。
    when (ClockRenderers.of(slot.variant)) {
        // C1 圆点（默认变体）：只有一个点，文字进无障碍语义
        ClockRenderer.STATUS_DOT -> StatusDotOnly(slot = slot, status = status, dimAlpha = dimAlpha, modifier = modifier)
        // C2 文字行：点 + 在线 / 离线 + 电脑名，一行排开（默认布局用它）
        ClockRenderer.STATUS_TEXT -> StatusTextLine(slot = slot, status = status, dimAlpha = dimAlpha, modifier = modifier)
        // C5 胶囊徽标：点 + 在线态 + 电脑名，装在胶囊里
        ClockRenderer.STATUS_CAPSULE -> StatusCapsule(slot = slot, status = status, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：正常路径走不到（resolve 之后一定是登记过的短码），画 C1 保证不空白
        else -> StatusDotOnly(slot = slot, status = status, dimAlpha = dimAlpha, modifier = modifier)
    }
}

/** 状态 → 颜色（唯一一处；其它地方不许再写 when(状态)）。 */
@Composable
private fun colorOf(status: ClockStatus): Color {
    val t = LocalTokens.current
    return when (status) {
        ClockStatus.ONLINE -> t.success
        ClockStatus.CONNECTING -> t.accent
        ClockStatus.OFFLINE -> t.inkTertiary
        ClockStatus.ERROR -> t.danger
    }
}

/** C2 文字行：圆点 + 在线 / 离线 / 电脑名，一行排开、整体左对齐。 */
@Composable
private fun StatusTextLine(
    slot: ModuleSlot,
    status: ClockLogic.StatusLine,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val dotColor = colorOf(status.kind)
    val label = stringResource(statusTextResOf(status.kind))
    val spoken = if (status.showPcName) label + " · " + status.pcName else label

    // 点径 8dp × scale（协议：点同 C1）
    val dot = (DotSize * slot.scale).coerceAtLeast(1.dp)
    // 主标签（「在线」）用 Font.body（14sp）× scale，与协议一致
    val fontPx = with(density) { Tokens.Font.body.toPx() } * slot.scale
    val font = with(density) { fontPx.toSp() }

    // 电脑名用 Font.caption（12sp），**这是对协议的偏离，依据是样片本身**：
    // 样片 .c2 里 b（在线态）是 1em、span（电脑名）是 **.72em** —— 电脑名本来就比标签小一号。
    // 协议 §1.4 把两者都写成 Font.body 14sp，但同一节的尺寸推算用的是「15 字符 ×14sp ≈ 404px」，
    // 而真机上 14sp 无衬线 15 个字符实测约 460px，加起来会超出 573px 的框，
    // 电脑名会被截成「<PC_NAME>…」（实测就是这么截的），
    // 而 §七 决策 18 明确要「完整显示电脑名」。两害相权取「按样片缩一号」：
    // 12sp 等宽 15 字符约 378px，28 + 14 + 98 + 14 + 378 = 532px < 573px，放得下。
    val nameFontPx = with(density) { Tokens.Font.caption.toPx() } * slot.scale
    val nameFont = with(density) { nameFontPx.toSp() }

    Row(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        // 行内间隙 = Tokens.Space.xs（4dp），不是 sm（8dp）。
        //
        // 依据是样片 .c2 的 gap:.5em：样片 status 的基准字号是 28px，.5em = 14px = 4dp。
        // 这不是"随手调小"：协议算 0.196 宽时用的间隙是 21px，而 C2 一行总共只能分到 573px，
        // 两个间隙按 8dp 算会多占 14px，电脑名正好被挤掉最后两个字符
        // （实测改造后第一版就是「<PC_NAME>…」）。改成 4dp 后 15 个字刚好放得下。
        horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs * slot.scale)
    ) {
        // 圆点：形状是结构，不是装饰 —— 它承担「在线 / 离线」的瞬时判读
        Box(
            modifier = Modifier
                .size(dot)
                .clip(CircleShape)
                .background(dotColor.copy(alpha = dimAlpha))
        )
        Text(
            text = label,
            color = t.ink.copy(alpha = dimAlpha),
            fontSize = font,
            maxLines = 1
        )
        if (status.showPcName) {
            Text(
                text = status.pcName,
                // weight(1f, fill = false)：把**剩下的宽度**全给电脑名，而不是让它去挤
                // 「在线」那一格。不加这一行时，两个 Text 都按自身宽度排，
                // 结果是电脑名只分到很少一截就省略了（实测只显示到 <PC_NAME>）。
                modifier = Modifier.weight(1f, fill = false),
                color = t.inkTertiary.copy(alpha = dimAlpha),
                fontSize = nameFont,
                // 样片 .c2 span 用的就是等宽字体（var(--mono)）：
                // 电脑名是 15 个拉丁字符，等宽比系统无衬线窄，也更容易一眼核对。
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                // 协议：电脑名超宽走省略号（框宽 < 0.196 时的固有代价）
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * C5 胶囊徽标：点 + 在线态 + 电脑名，装在一个圆角胶囊里。
 *
 * 为什么必须补：`ClockPresets.VERTICAL` 给 status 的是 0.26 × 0.05 的扁条，
 * 而 C5 之前回落到 C1（**只有一个点**）—— 用户套用「竖构时刻表」后底部只剩一个小圆点，
 * 看不出在线还是离线，这就是「预设3 布局异常」的第三处。
 *
 * 口径按协议 C5：胶囊描边 1dp + 内部点 8dp × scale + 文案 Font.body × scale；
 * 空间不够时电脑名省略，但「在线 / 离线」四个字永远留着（它是判读的主体）。
 */
@Composable
private fun StatusCapsule(
    slot: ModuleSlot,
    status: ClockLogic.StatusLine,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val dotColor = colorOf(status.kind)
    val label = stringResource(statusTextResOf(status.kind))
    val spoken = if (status.showPcName) label + " · " + status.pcName else label

    val dot = (DotSize * slot.scale).coerceAtLeast(1.dp)
    val fontPx = with(density) { Tokens.Font.body.toPx() } * slot.scale
    val namePx = with(density) { Tokens.Font.caption.toPx() } * slot.scale

    Box(
        modifier = modifier
            .fillMaxSize()
            .semantics { contentDescription = spoken },
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(CapsuleRadius))
                .border(
                    width = 1.dp,
                    color = t.lineStrong.copy(alpha = dimAlpha),
                    shape = RoundedCornerShape(CapsuleRadius)
                )
                .padding(horizontal = Tokens.Space.sm, vertical = Tokens.Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.Space.xs)
        ) {
            Box(
                modifier = Modifier
                    .size(dot)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = dimAlpha))
            )
            Text(
                text = label,
                color = t.ink.copy(alpha = dimAlpha),
                fontSize = with(density) { fontPx.toSp() },
                maxLines = 1
            )
            if (status.showPcName) {
                Text(
                    text = status.pcName,
                    color = t.inkTertiary.copy(alpha = dimAlpha),
                    fontSize = with(density) { namePx.toSp() },
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** 胶囊圆角：取「大圆角」而不是正圆，扁条上正圆会显得像药丸压扁。 */
private val CapsuleRadius = Tokens.Radius.lg

/** C1 圆点：框的正中一个点，文字只进无障碍语义。 */
@Composable
private fun StatusDotOnly(
    slot: ModuleSlot,
    status: ClockLogic.StatusLine,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val dotColor = colorOf(status.kind)
    val label = stringResource(statusTextResOf(status.kind))
    val spoken = if (status.showPcName) label + " · " + status.pcName else label
    val dot = (DotSize * slot.scale).coerceAtLeast(1.dp)

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(dot)
                .clip(CircleShape)
                .background(dotColor.copy(alpha = dimAlpha))
                .semantics { contentDescription = spoken }
        )
    }
}

/** 连接状态 → 文案资源（与 90JL 现状同一套字符串，不新增文案）。 */
private fun statusTextResOf(kind: ClockStatus): Int = when (kind) {
    ClockStatus.ONLINE -> R.string.clock_status_online
    ClockStatus.CONNECTING -> R.string.clock_status_connecting
    ClockStatus.OFFLINE -> R.string.clock_status_offline
    ClockStatus.ERROR -> R.string.clock_status_error
}