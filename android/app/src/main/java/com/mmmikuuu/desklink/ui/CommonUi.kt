package com.mmmikuuu.desklink.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * 设置页 / 应用选择器 / 日志页共用的外观小块（任务 12）。
 *
 * 只放「三页长得一样」的东西：色板、顶部返回栏、分组卡片、输入行、开关行、跳转行、行内红字。
 * 这里**不写任何业务逻辑** —— 校验在 SettingsInput.kt，筛选在 AppListLogic.kt / LogExport.kt，
 * 三个 Activity 只负责把这些小块拼起来。
 */

/** 页面底色：与主面板一致（浅灰白）。 */
internal val PAGE_BG: Color = Color(0xFFF5F7FA)

/** 卡片底色：纯白，靠边框与底色区分层次。 */
internal val CARD_BG: Color = Color(0xFFFFFFFF)

/** 卡片边框 / 分隔线。 */
internal val CARD_BORDER: Color = Color(0xFFE4E7EC)

/** 主文字色。 */
internal val TEXT_MAIN: Color = Color(0xFF101828)

/** 次要文字色（说明、包名、时间）。 */
internal val TEXT_MUTED: Color = Color(0xFF475467)

/** 行内校验错误的红色（硬性要求 5：校验错误一律红字，不弹 Toast）。 */
internal val ERROR_RED: Color = Color(0xFFB42318)

/** 强调蓝：选中态、链接式按钮。 */
internal val ACCENT_BLUE: Color = Color(0xFF1D4ED8)

/** 预留项 / 禁用项的灰色。 */
internal val DISABLED_GRAY: Color = Color(0xFF98A2B3)

/** 警告琥珀（预留标签用）。 */
internal val WARN_AMBER: Color = Color(0xFFB54708)

/**
 * 顶部返回栏：左边「← 返回」，中间标题，右边留同样宽度保证标题真正居中。
 *
 * 三个新页面都用它，避免每页各写一套 Row 导致返回按钮的位置对不齐。
 */
@Composable
internal fun ScreenTopBar(title: String, onBack: () -> Unit) {
    Surface(color = CARD_BG, shadowElevation = 1.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack, modifier = Modifier.width(88.dp)) {
                Text(
                    text = "← 返回",
                    fontSize = 15.sp,
                    color = ACCENT_BLUE
                )
            }
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = TEXT_MAIN,
                textAlign = TextAlign.Center
            )
            // 右侧占位与左侧按钮同宽，标题才会落在屏幕正中
            Spacer(modifier = Modifier.width(88.dp))
        }
    }
}

/**
 * 一个设置分组。
 *
 * @param title 分组名（连接 / 唤醒 / 桌搭 / 联动 / 悬浮窗几何 / 日志 / 预留 / Debug）
 * @param subtitle 分组说明，例如「预留，暂不生效」这种一眼能看到的提醒
 * @param content 组内的行
 */
@Composable
internal fun SectionCard(
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = TEXT_MAIN
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = WARN_AMBER
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = CARD_BG),
            border = BorderStroke(1.dp, CARD_BORDER)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                content = content
            )
        }
    }
}

/** 组内两行之间的细分隔线。 */
@Composable
internal fun RowDivider() {
    HorizontalDivider(thickness = 1.dp, color = CARD_BORDER)
}

/**
 * 一行文本输入。
 *
 * @param error 非空时显示红色行内提示（OutlinedTextField 的 isError 也会变红）
 * @param hint 没有错误时显示的正常说明
 * @param onFocusLost 输入框失去焦点时回调（用于把 MAC 这类值换成规范化写法）
 */
@Composable
internal fun SettingTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    onFocusLost: (() -> Unit)? = null
) {
    // 自己记「上一帧有没有焦点」：onFocusChanged 只给当前状态，判断「刚失焦」要靠前一帧
    var hadFocus by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            singleLine = true,
            isError = error != null,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            supportingText = {
                when {
                    error != null -> Text(
                        text = error,
                        color = ERROR_RED,
                        style = MaterialTheme.typography.bodySmall
                    )

                    hint != null -> Text(
                        text = hint,
                        color = TEXT_MUTED,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    if (hadFocus && !focusState.isFocused) {
                        onFocusLost?.invoke()
                    }
                    hadFocus = focusState.isFocused
                }
        )
    }
}

/**
 * 一行开关。
 *
 * @param enabled false 时整行变灰（例如 Debug 子项在总开关关闭时）
 */
@Composable
internal fun SettingSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) TEXT_MAIN else DISABLED_GRAY
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) TEXT_MUTED else DISABLED_GRAY
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

/**
 * 一行「点进去选」的入口（应用选择、日志页）。
 *
 * 右侧显示当前值（已选应用名 / 条数），下方一行灰色说明。
 */
@Composable
internal fun SettingNavRow(
    title: String,
    value: String,
    subtitle: String?,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 整行可点：比只让小按钮可点更好按中
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = TEXT_MAIN
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = if (value == NONE_VALUE) TEXT_MUTED else ACCENT_BLUE
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TEXT_MUTED
                )
            }
        }
        TextButton(onClick = onClick) {
            Text(text = "选择 ›", fontSize = 14.sp, color = ACCENT_BLUE)
        }
    }
}

/** 「未选择」的占位文案，SettingNavRow 用它决定颜色。 */
internal const val NONE_VALUE: String = "未选择"

/**
 * 一行「只看不改」的信息（预留项、背景图、保护名单）。
 *
 * @param tag 右侧的小标签，例如「预留，暂不生效」
 */
@Composable
internal fun SettingReadOnlyRow(
    title: String,
    value: String,
    tag: String? = null,
    subtitle: String? = null,
    valueColor: Color = TEXT_MUTED
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = TEXT_MAIN
            )
            if (tag != null) {
                Text(
                    text = tag,
                    style = MaterialTheme.typography.labelSmall,
                    color = WARN_AMBER
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = valueColor
            )
        }
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TEXT_MUTED
            )
        }
    }
}

/** 一段说明文字（分组底部、页面底部用）。 */
@Composable
internal fun NoteText(text: String, color: Color = TEXT_MUTED) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = color
    )
}

/** 行内错误横幅（保存失败、导出失败这类整页级提示，同样不用 Toast）。 */
@Composable
internal fun InlineBanner(text: String, color: Color, background: Color) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = background,
        border = BorderStroke(1.dp, color)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = color
        )
    }
}

/** 一行可点的小标签组（动效、覆盖状态这类少量候选用它，比下拉框少两次点击）。 */
@Composable
internal fun ChipRow(
    options: List<Pair<String?, String>>,
    selectedValue: String?,
    onSelect: (String?) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for ((value, label) in options) {
            androidx.compose.material3.FilterChip(
                selected = value == selectedValue,
                onClick = { onSelect(value) },
                label = { Text(label, style = MaterialTheme.typography.bodySmall) }
            )
        }
    }
}
