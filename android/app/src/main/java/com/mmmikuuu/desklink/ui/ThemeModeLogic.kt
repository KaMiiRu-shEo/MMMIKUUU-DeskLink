package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.ui.theme.DEFAULT_THEME_MODE
import com.mmmikuuu.desklink.ui.theme.ThemeMode

/**
 * 配置里的主题字符串 → [ThemeMode]（全 App 唯一实现）。
 *
 * 为什么单独放一个文件：任务 22（主面板）与任务 23（四个列表页）在并行会话里
 * **各自写了一份**同签名映射：22 的叫 `panelThemeModeOf`（为了避开同名冲突），
 * 23 的叫 `themeModeOf`。两份逻辑必须完全一致，否则同一次配置在五个页面上可能
 * 解析出两种主题。任务 25 收口时把两份合并成这一份，五个页面都调它。
 *
 * 取值只有 "system" / "light" / "dark"；老配置、手改坏的值、空串、大小写与首尾空格
 * 一律先规范化，再认不出来就回到 [DEFAULT_THEME_MODE]（深色）。
 * 这样「配置坏了」不会变成「界面变白看不清」，也不会在启动时崩掉。
 *
 * @param raw 配置里的原始字符串（可能为 null、可能带空格、可能大小写不一致）
 */
internal fun themeModeOf(raw: String?): ThemeMode = when (raw?.trim()?.lowercase()) {
    "light" -> ThemeMode.LIGHT
    "dark" -> ThemeMode.DARK
    "system" -> ThemeMode.SYSTEM
    else -> DEFAULT_THEME_MODE
}
