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
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockVariantNames
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * 编辑态的「模块池」面板（任务 90JL10）：列出 7 种模块，点一行就往草稿里加一个。
 *
 * 与 [ClockVariantPanel] / [ClockPresetPanel] 是**同一套视觉与同一套手势口径**，
 * 这里是刻意做成一模一样的（使用者在真机上已经用过那两块板子）：
 * 1. **不是 Dialog**：对话框会另起窗口，遮罩与返回键行为都要另外调；
 *    直接在编辑层里铺一块板子，返回键语义仍是"先关面板、再退出编辑"
 *    （ClockEditHost 的 BackHandler 里按顺序判断）。
 * 2. **同样的遮罩 + 同样的板子**：92% page 色遮罩 + surface 圆角板 + 1dp line 描边，
 *    同样的 480dp / 520dp 尺寸上限。
 * 3. **必须吃掉穿透事件**：面板底下是编辑层的拖动热区、显隐方块和把手，
 *    点面板空白处若漏下去就会把底下的模块拖走。做法与 90JL7 修好的那一版完全一致 ——
 *    挡板**与内容同级、画在内容下面**：落在内容上的手势先给列表（能滚），
 *    落在空白处的被挡板吃掉。挂到内容父节点上会和列表滚动抢手势。
 *
 * 面板**不关**：加完一个模块之后板子留着，方便连着加好几个；
 * 每加一个都弹一句 Toast（与预设 / 样式面板同一手感），并调 touch() 重置 30 秒倒计时。
 *
 * 参数三个：layout（当前草稿，只用来显示「已有 N 个」，本面板**不改**它）、
 * onPick（点了某种模块 → 上层往草稿里追加一个）、onClose（点「关闭」）。
 *
 * 写"参数三个：…"而不是 @param：这段是**普通块注释**（不是 KDoc），
 * 里面出现 @param 会触发 lint 的 WrongCommentType（认为你想写 KDoc 却写成了普通注释）。
 */
@Composable
internal fun ClockModulePoolPanel(
    layout: ClockLayout,
    onPick: (kind: ClockModuleKind) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(t.page.copy(alpha = POOL_SCRIM_ALPHA))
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
                .widthIn(max = POOL_PANEL_MAX_WIDTH)
                .heightIn(max = POOL_PANEL_MAX_HEIGHT)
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
            // ② 标题行：左「添加模块」，右「关闭」
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.clock_edit_pool_title),
                    color = t.ink,
                    fontSize = Tokens.Font.title
                )
                TextButton(onClick = onClose) {
                    Text(
                        text = stringResource(R.string.clock_edit_pool_close),
                        color = t.inkSecondary,
                        fontSize = Tokens.Font.body
                    )
                }
            }

            // ③ 说明行：说清"加进来之后还能拖能改"，并提醒可以同类加多个
            Text(
                text = stringResource(R.string.clock_edit_pool_note),
                color = t.inkTertiary,
                fontSize = Tokens.Font.caption
            )

            // ④ 7 行模块：列表来源是 ClockModulePool.kinds（唯一清单）
            ClockModulePool.kinds.forEach { kind ->
                PoolRow(
                    kind = kind,
                    count = ClockModulePool.countOf(layout, kind),
                    onPick = { onPick(kind) }
                )
            }
        }
    }
}

/**
 * 模块池里的一行：左「中文名」，右「已有 N 个」。
 *
 * 为什么要把「已有 N 个」显示出来：同类多实例是本卡新增的能力（一个 date 不够就加第二个），
 * 不显示数量的话用户看不出"到底有几个月日期" —— 而屏幕上它们可能互相重叠着。
 *
 * 中文名走 [ClockVariantNames.kindName]（协议术语表，与"样式"面板标题同一个来源），
 * 不另写一份到 strings.xml：两张表必然漂移，到时候面板上叫"秒线"、
 * 面板标题叫"秒"，用户会以为是两个东西。
 */
@Composable
private fun PoolRow(
    kind: ClockModuleKind,
    count: Int,
    onPick: () -> Unit
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(t.surfaceAlt, RoundedCornerShape(Tokens.Radius.sm))
            .border(1.dp, t.line, RoundedCornerShape(Tokens.Radius.sm))
            .clickable(onClick = onPick)
            .padding(horizontal = Tokens.Space.md, vertical = Tokens.Space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = ClockVariantNames.kindName(kind),
            color = t.ink,
            fontSize = Tokens.Font.bodyLarge
        )
        Text(
            // 数量是**纯数字 + 一句中文模板**：模板进 strings.xml，数字由界面传进来，
            // 这样以后要改"已有 N 个"的说法只改资源文件
            text = stringResource(R.string.clock_edit_pool_count, count),
            color = t.inkTertiary,
            fontSize = Tokens.Font.caption
        )
    }
}

/** 面板最大宽度：给横屏用，别横贯整屏（与预设 / 样式面板同一个值）。 */
private val POOL_PANEL_MAX_WIDTH = 480.dp

/** 面板最大高度：留出上下呼吸位，内容多了内部滚动（与预设 / 样式面板同一个值）。 */
private val POOL_PANEL_MAX_HEIGHT = 520.dp

/** 遮罩不透明度：92%（与预设 / 样式面板一致，几乎不透明，保证列表文字对比度）。 */
private const val POOL_SCRIM_ALPHA = 0.92f

/**
 * 吃掉落在面板上的所有按下事件，避免穿透到底下的拖动热区 / 显隐方块 / 把手。
 *
 * 与 [ClockVariantPanel] 里的同名扩展**逐字相同**（那边是 private，跨文件看不到，
 * 这里只能复制；两处都改才是对的，删掉任何一个都会让面板漏事件）。
 *
 * 不用 clickable 是因为 clickable 会带涟漪与「点击」语义；这里只是「别让下面收到」。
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
