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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.ClockPreset
import com.mmmikuuu.desklink.data.ClockPresets
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * 编辑态的「预设」面板（任务 90JL4A）。
 *
 * 一个面板干三件事，都是**编辑态内部**的操作，不直接写盘：
 * 1. 列出内置预设（90JL9 起只剩「默认定稿」一套）+ 用户自己另存的模板；
 * 2. 点一条 → 套进当前草稿（由上层调 ClockEditLogic.applyPreset 并弹 Toast）；
 * 3. 模板可以删（内置预设不给删，「删除」按钮只在自己存的那几条上出现）。
 *
 * 为什么做成盖在编辑层上的板子而不是弹窗：时钟页是沉浸式全屏页，
 * 用 Compose 的 Dialog 会另起一个窗口、遮罩与返回键行为都要另外调；
 * 直接在编辑层里铺一块板子，返回键的语义仍然是「取消编辑」
 * （ClockEditHost 的 BackHandler 不用改）。
 *
 * 参数有五个：templates（用户自己另存的模板，内置预设不在这里）、
 * onApply（套用某一条，上层负责写进草稿并弹 Toast）、onSaveAs（另存为）、
 * onDelete（删一条模板）、onClose（关掉面板）。
 */
@Composable
internal fun ClockPresetPanel(
    templates: List<ClockPreset>,
    onApply: (ClockPreset) -> Unit,
    onSaveAs: (name: String) -> Unit,
    onDelete: (id: String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val statusBarPadding = WindowInsets.statusBars.asPaddingValues()
    var nameInput by remember { mutableStateOf("") }

    // 整块板子：先铺一层几乎不透明的遮罩（同时吃掉下层的点击，防止点到显隐方块），
    // 再摆内容。遮罩用 page 色，保证列表文字的对比度不受底下的表盘影响。
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(t.page.copy(alpha = PRESET_SCRIM_ALPHA))
    ) {
        // ① 挡板：**画在内容下面、与内容同级**，只负责把落在空白处的触摸吃掉，
        //    防止透到表盘的拖动 / 显隐方块上。
        //
        //    **为什么不能像以前那样挂在父节点上**（2026-11-29 使用者反馈「预设菜单不能正常滑动」）：
        //    挂在父节点时它是列表滚动节点的**祖先**，两者抢同一串手势事件；
        //    真机上表现就是「手指在列表上滑，列表纹丝不动」。
        //    改成同级垫底之后：落在内容上 = 内容先接（滚动正常），落在空白处 = 被挡板吃掉。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeAllPointerEvents()
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = PRESET_PANEL_MAX_WIDTH)
                .heightIn(max = PRESET_PANEL_MAX_HEIGHT)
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.clock_edit_preset_title),
                    color = t.ink,
                    fontSize = Tokens.Font.title
                )
                TextButton(onClick = onClose) {
                    Text(
                        text = stringResource(R.string.clock_edit_preset_close),
                        color = t.inkSecondary,
                        fontSize = Tokens.Font.body
                    )
                }
            }

            // ① 内置预设（90JL9 起只剩「默认定稿」一套）
            Text(
                text = stringResource(R.string.clock_edit_preset_builtin),
                color = t.inkTertiary,
                fontSize = Tokens.Font.caption
            )
            ClockPresets.all.forEach { preset ->
                PresetRow(
                    title = preset.name,
                    subtitle = stringResource(R.string.clock_edit_preset_builtin_tag),
                    onApply = { onApply(preset) },
                    onDelete = null
                )
            }

            // ② 用户自己另存的模板
            Text(
                text = stringResource(R.string.clock_edit_preset_templates),
                color = t.inkTertiary,
                fontSize = Tokens.Font.caption
            )
            if (templates.isEmpty()) {
                Text(
                    text = stringResource(R.string.clock_edit_preset_templates_empty),
                    color = t.inkTertiary,
                    fontSize = Tokens.Font.body
                )
            } else {
                templates.forEach { preset ->
                    PresetRow(
                        title = preset.name,
                        subtitle = stringResource(R.string.clock_edit_preset_template_tag),
                        onApply = { onApply(preset) },
                        onDelete = { onDelete(preset.id) }
                    )
                }
            }

            // ③ 另存为
            Text(
                text = stringResource(R.string.clock_edit_preset_save_as),
                color = t.inkTertiary,
                fontSize = Tokens.Font.caption
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.sm)
            ) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it.take(NAME_INPUT_MAX) },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.clock_edit_preset_name_hint),
                            color = t.inkTertiary,
                            fontSize = Tokens.Font.body
                        )
                    },
                    textStyle = TextStyle(
                        color = t.ink,
                        fontSize = Tokens.Font.body
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = t.accent,
                        unfocusedBorderColor = t.line,
                        cursorColor = t.accent,
                        focusedContainerColor = t.surfaceAlt,
                        unfocusedContainerColor = t.surfaceAlt
                    ),
                    shape = RoundedCornerShape(Tokens.Radius.md),
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        onSaveAs(nameInput)
                        nameInput = ""
                    }
                ) {
                    Text(
                        text = stringResource(R.string.clock_edit_preset_save_action),
                        color = t.accent,
                        fontSize = Tokens.Font.body
                    )
                }
            }
            // 说清「同名会覆盖」，不然用户会以为存坏了
            Text(
                text = stringResource(R.string.clock_edit_preset_save_note),
                color = t.inkTertiary,
                fontSize = Tokens.Font.caption
            )
        }
    }
}

/** 预设列表里的一行：点整行套用；有 onDelete 时右边多一个「删除」。 */
@Composable
private fun PresetRow(
    title: String,
    subtitle: String,
    onApply: () -> Unit,
    onDelete: (() -> Unit)?
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(t.surfaceAlt, RoundedCornerShape(Tokens.Radius.sm))
            .border(1.dp, t.line, RoundedCornerShape(Tokens.Radius.sm))
            .clickable(onClick = onApply)
            .padding(horizontal = Tokens.Space.md, vertical = Tokens.Space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = t.ink,
                fontSize = Tokens.Font.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = t.inkTertiary,
                fontSize = Tokens.Font.caption,
                maxLines = 1
            )
        }
        if (onDelete != null) {
            TextButton(onClick = onDelete) {
                Text(
                    text = stringResource(R.string.clock_edit_preset_delete),
                    color = t.inkSecondary,
                    fontSize = Tokens.Font.body
                )
            }
        }
    }
}

/** 名字输入框允许敲进去的字数（超出部分保存时会被 ClockTemplates 截断）。 */
private const val NAME_INPUT_MAX = 32

/** 预设面板底下的遮罩不透明度：92%（几乎不透明，保证列表文字对比度）。 */
private const val PRESET_SCRIM_ALPHA = 0.92f

/** 面板最大宽度：给横屏用，别横贯整屏。 */
private val PRESET_PANEL_MAX_WIDTH = 480.dp

/** 面板最大高度：留出上下呼吸位，内容多了内部滚动。 */
private val PRESET_PANEL_MAX_HEIGHT = 520.dp

/**
 * 吃掉落在面板上的所有按下事件，避免穿透到底下的显隐方块 / 拖动热区。
 *
 * 不用 clickable 是因为 clickable 会带涟漪与「点击」语义；这里只是"别让下面收到"。
 *
 * **必须挂在「与内容同级、画在内容下面的挡板」上**，不能挂在内容的父节点上 ——
 * 挂父节点会和内部列表的滚动抢手势（2026-11-29 真机症状：预设列表滑不动）。
 */
private fun Modifier.consumeAllPointerEvents(): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                // 只吃掉「没被里面那层按钮 / 输入框用掉」的事件：
                // 已经消费过的（点按钮、输入框选字）不要去动它，否则按钮会失灵。
                event.changes.forEach { if (!it.isConsumed) it.consume() }
            }
        }
    }
)
