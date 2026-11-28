package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration

/*
 * 「长按进入编辑」的唯一入口层（任务 90JL4 第一半）。
 *
 * 为什么单独一个文件、而且只有一个 pointerInput：
 * 任务卡要求「查看态不注册任何 pointerInput」，同时又要求「长按 800ms 进入编辑」——
 * 这两条只有一种共存的写法：**整个查看态全局只允许这一个手势监听器**，
 * 它只认「按住 800ms」这一件事，点、划、双击都直接放过（不消耗、不响应）。
 * 一旦进入编辑，这一层立刻从组合里移除（上层不再调用它），
 * 于是编辑态里也只剩编辑层自己的拖动热区，两套手势永远不会同时存在。
 *
 * 800ms 的来源：Compose 的 detectTapGestures 用的是
 * ViewConfiguration.longPressTimeoutMillis（系统默认约 400ms），
 * 没法直接传参。所以这里**局部**换一个 ViewConfiguration（只改超时这一个字段），
 * 其余字段全部委托给系统值 —— 这样既满足「800ms」的字面要求，
 * 又不会把触摸斜率（touchSlop）之类的系统手感参数一起改掉。
 */

/** 进入编辑的长按时长：800ms（任务卡指定）。 */
internal const val EDIT_ENTRY_LONG_PRESS_MS: Long = 800L

/**
 * 铺满整块可用区域的「长按进入编辑」监听层。
 *
 * 三条约束：
 * 1. **只认长按**：onTap / onDoubleTap 一律不传，点一下什么都不发生（验收 ④）；
 * 2. **不改变任何视觉**：这一层不画东西、不加背景，只收手势；
 * 3. **只在查看态存在**：调用方（[com.mmmikuuu.desklink.ui.clock.ClockScreen]）
 *    在 editing = true 时不组合它。
 *
 * @param onEnterEdit 长按 800ms 触发（只调用一次，不会因为手指没松而重复）
 */
@Composable
internal fun ClockEditEntryLayer(
    onEnterEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val systemConfig = LocalViewConfiguration.current
    // 只覆盖长按超时，其余字段（双击超时、touchSlop…）原样委托给系统
    val editConfig = remember(systemConfig) {
        object : ViewConfiguration by systemConfig {
            override val longPressTimeoutMillis: Long = EDIT_ENTRY_LONG_PRESS_MS
        }
    }

    CompositionLocalProvider(LocalViewConfiguration provides editConfig) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .pointerInput(EDIT_ENTRY_LONG_PRESS_MS) {
                    // 注意：这里**只**传 onLongPress。没有 onTap，所以点一下、
                    // 划一下都不会有任何反应，也不会有"点击涟漪"这类副作用。
                    detectTapGestures(
                        onLongPress = { onEnterEdit() }
                    )
                }
        )
    }
}
