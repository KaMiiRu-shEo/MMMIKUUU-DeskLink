package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockVariantNames
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * 编辑态的「样式」面板（任务 90JL9A）。
 *
 * 它只干一件事：列出**当前选中模块那一个 kind** 的全部已登记变体，点一条就把草稿里
 * 该模块的 style 换掉（位置 / 尺寸 / 字号 / 显隐 / 层级一个字节都不动），立刻重绘。
 *
 * 四条与 ClockPresetPanel 对齐的设计决定（刻意做成一样的，使用者在真机上已经用过那一套）：
 * 1. **不用 Dialog**：时钟页是沉浸式全屏页，Dialog 会另起一个窗口，遮罩与返回键行为
 *    都要另外调；直接在编辑层里铺一块板子，返回键的语义仍然是「先关面板、再取消编辑」
 *    （ClockEditHost 的 BackHandler 里加了一行同款判断）。
 * 2. **同样的遮罩 + 同样的板子**：92% 的 page 色遮罩 + surface 圆角板 + 1dp line 描边，
 *    尺寸上限也是同一组常量，所以两个面板看起来是同一套东西。
 * 3. **必须吃掉穿透事件**：面板底下的编辑层有拖动热区、显隐方块、把手，
 *    点面板空白处若漏下去就会把底下的模块拖走（本卡硬性要求 4）。
 *    做法与 90JL7 修好的那一版完全一致 —— 挡板**与内容同级、画在内容下面**：
 *    落在内容上的手势先给列表（能滚），落在空白处的被挡板吃掉。
 *    挂到内容父节点上会和列表滚动抢手势（2026-11-29 真机踩过：预设列表滑不动）。
 * 4. **面板不随当前样式滚动到选中项**：一屏最多 4 行（time 最多 4 个变体），
 *    全部可见，不需要 scrollTo；真机字体放大到极限时用 maxHeight + 内滚动兜底。
 *
 * 参数六个：kind（当前选中模块的类型）、title（模块类型的中文名）、
 * rows（[ClockEditLogic.variantRows] 算好的行）、onPick（选了某个短码）、onClose（关面板）。
 */
@Composable
internal fun ClockVariantPanel(
    kind: ClockModuleKind,
    rows: List<ClockVariantOption>,
    onPick: (style: String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues()

    // 整块板子：先铺一层几乎不透明的遮罩（同时吃掉下层的点击），再摆内容。
    // 遮罩用 page 色，保证列表文字的对比度不受底下的表盘影响。
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(t.page.copy(alpha = VARIANT_SCRIM_ALPHA))
    ) {
        // ① 挡板：画在内容**下面**、与内容**同级**，只负责把落在空白处的触摸吃掉。
        //    为什么不能挂在父节点上：父节点是列表滚动节点的祖先，两者会抢同一串手势，
        //    真机表现就是「手指在列表上滑，列表纹丝不动」（90JL7 已踩过并修好）。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeAllPointerEvents()
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = VARIANT_PANEL_MAX_WIDTH)
                .heightIn(max = VARIANT_PANEL_MAX_HEIGHT)
                .padding(statusBarPadding)
                .background(
                    color = t.surface,
                    shape = RoundedCornerShape(Tokens.Radius.lg)
                )
                .border(
                    width = 1.dp,
                    color = t.line,
                    shape = RoundedCornerShape(Tokens.Radius.lg)
                )
                .verticalScroll(rememberScrollState())
                .padding(Tokens.Space.lg),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.sm)
        ) {
            // ② 标题行：左边「时间 · 样式」，右边「关闭」
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(
                        R.string.clock_edit_variant_title,
                        ClockVariantNames.kindName(kind)
                    ),
                    color = t.ink,
                    fontSize = Tokens.Font.title
                )
                TextButton(onClick = onClose) {
                    Text(
                        text = stringResource(R.string.clock_edit_variant_close),
                        color = t.inkSecondary,
                        fontSize = Tokens.Font.body
                    )
                }
            }

            // ③ 一行说明：说清「只换样子、位置和大小不动」，避免用户以为整个布局都变了
            Text(
                text = stringResource(R.string.clock_edit_variant_note),
                color = t.inkTertiary,
                fontSize = Tokens.Font.caption
            )

            // ④ 变体列表：**只列同 kind 的变体**（rows 由 ClockEditLogic.variantRows 算好，
            //    它直接转调 ClockVariants.of(kind)，所以「多一个少一个」在单测里就会红）
            rows.forEach { row ->
                VariantRow(
                    row = row,
                    onPick = { onPick(row.style) }
                )
            }
        }
    }
}

/**
 * 列表里的一行：左「中文名」+ 右「短码」，选中的那一行用 accent 描边 + 实心底。
 *
 * 为什么短码要和中文名并排显示：短码是**写进配置的那串字**（`T2` 这种），
 * 用户手工改配置、或者在别处看到日志时要能对上号；只给中文名等于把这些线索藏起来。
 */
@Composable
private fun VariantRow(
    row: ClockVariantOption,
    onPick: () -> Unit
) {
    val t = LocalTokens.current
    // 选中 = accent 边框 + accent 10% 底；未选中 = line 边框 + 次级面底
    val borderColor = if (row.selected) t.accent else t.line
    val fillColor = if (row.selected) t.accent.copy(alpha = VARIANT_SELECTED_FILL_ALPHA) else t.surfaceAlt
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(fillColor, RoundedCornerShape(Tokens.Radius.sm))
            .border(1.dp, borderColor, RoundedCornerShape(Tokens.Radius.sm))
            .clickable(onClick = onPick)
            .padding(horizontal = Tokens.Space.md, vertical = Tokens.Space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tokens.Space.sm)
        ) {
            Text(
                text = row.name,
                color = if (row.selected) t.accent else t.ink,
                fontSize = Tokens.Font.bodyLarge
            )
            // 「默认」小字只出现在该类型的默认变体上：不选也是它，说清这一点省得用户困惑
            if (row.isDefault) {
                Text(
                    text = stringResource(R.string.clock_edit_variant_default_tag),
                    color = t.inkTertiary,
                    fontSize = Tokens.Font.caption
                )
            }
        }
        // 短码：等宽感靠字距而不是换字体（本工程没有引入等宽字体族）
        Text(
            text = row.style,
            color = if (row.selected) t.accent else t.inkSecondary,
            fontSize = Tokens.Font.body
        )
    }
}

/** 面板最大宽度：给横屏用，别横贯整屏（与预设面板同一个值）。 */
private val VARIANT_PANEL_MAX_WIDTH = 480.dp

/** 面板最大高度：留出上下呼吸位，内容多了内部滚动（与预设面板同一个值）。 */
private val VARIANT_PANEL_MAX_HEIGHT = 520.dp

/** 遮罩不透明度：92%（与预设面板一致，几乎不透明，保证列表文字对比度）。 */
private const val VARIANT_SCRIM_ALPHA = 0.92f

/** 选中行的底色不透明度：12%（accent 淡淡的铺一层，靠描边区分选中）。 */
private const val VARIANT_SELECTED_FILL_ALPHA = 0.12f

/**
 * 吃掉落在面板上的所有按下事件，避免穿透到底下的拖动热区 / 显隐方块 / 把手。
 *
 * 不用 clickable 是因为 clickable 会带涟漪与「点击」语义；这里只是「别让下面收到」。
 *
 * **必须挂在「与内容同级、画在内容下面的挡板」上**，不能挂在内容的父节点上 ——
 * 挂父节点会和内部列表的滚动抢手势（2026-11-29 真机症状：预设列表滑不动）。
 */
private fun Modifier.consumeAllPointerEvents(): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                // 只吃掉「没被里面那层按钮用掉」的事件：已经消费过的不要去动它，否则按钮会失灵。
                event.changes.forEach { if (!it.isConsumed) it.consume() }
            }
        }
    }
)
