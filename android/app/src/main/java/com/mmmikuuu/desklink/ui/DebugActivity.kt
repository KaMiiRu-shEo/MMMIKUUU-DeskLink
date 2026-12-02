package com.mmmikuuu.desklink.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.debug.DebugSession
import com.mmmikuuu.desklink.debug.formatDebugTimestamp
import com.mmmikuuu.desklink.debug.summary
import com.mmmikuuu.desklink.debug.typeLabel
import com.mmmikuuu.desklink.mode.FreezeArbiter
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.Protocol
import com.mmmikuuu.desklink.ui.theme.DeskLinkTheme
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.SystemBarIconsEffect
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.ui.theme.applyDeskLinkSystemBars
import com.mmmikuuu.desklink.ui.theme.pageBottomInset

/**
 * Debug 只读面板（任务书 §17.4，任务 14；任务 23 换新视觉并接入主题）。
 *
 * 本页只做三块，**不多做一件事**：
 * 1. 状态区：7 个只读字段（UiMode / PcState / shouldFreeze / manualFreeze / autoFreeze /
 *    WS 连接状态 / 当前桌搭前台包名）；
 * 2. 事件流：DebugBus.events 的最近 200 条，倒序，每条显示时间 + 类型 + 一句话摘要；
 * 3. 底部两个按钮：「清空事件」「返回」。
 *
 * 明确不做（任务书 §19 与任务 14 的边界）：
 * - 不做命令输入台、不做事件筛选、不做导出、不做模拟开关；
 * - 不修改任何状态，页面只读：所有状态都来自现有的 StateFlow。
 *
 * 入口在设置页「开发者选项 → 打开 Debug 面板」；debug.enabled=false 时入口不可点，
 * 本页也会显示「Debug 模式未开启」，事件列表恒为空。
 */
class DebugActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 配置的唯一入口：只在没读过盘时补读一次，避免把设置页 500ms 防抖里的改动冲掉
        val store = SettingsStore.get(this)

        // 任务 90JJ：边到边 + 系统栏透明（必须早于 setContent，否则会先闪一帧白底导航栏）
        applyDeskLinkSystemBars(themeModeOf(store.settings.value.appearance.themeMode))

        setContent {
            // 首次进入补一次读盘；读完 settings 会触发重组
            LaunchedEffect(Unit) {
                if (!store.hasLoadedFromDisk) {
                    store.load()
                }
            }

            val settings by store.settings.collectAsState()
            val debugEnabled = settings.debug.enabled

            // 任务 23：Debug 页也跟随外观主题；深色下事件类型色从 LocalTokens 取
            val themeMode = themeModeOf(settings.appearance.themeMode)
            DeskLinkTheme(mode = themeMode) {
                // 任务 90JJ：主题变了系统栏图标跟着换明暗
                SystemBarIconsEffect(themeMode)
                // 总开关变化时同步总线：开启则 start，关闭则 stop + 清空
                LaunchedEffect(debugEnabled) {
                    DebugSession.sync(debugEnabled)
                }

                DebugScreen(
                    store = store,
                    debugEnabled = debugEnabled
                )
            }
        }
    }

    /**
     * 页面主体。
     *
     * 状态区与事件流放在同一个 LazyColumn 里：竖屏时 7 行状态大约 240dp，
     * 横屏可用高度只有 411dp，如果状态区固定在上面，事件列表会被挤成一条缝。
     * 放进列表后横屏可以整体滚动，底部按钮始终可见。
     */
    @Composable
    private fun DebugScreen(store: SettingsStore, debugEnabled: Boolean) {
        val modeState by ModeController.get(this@DebugActivity).state.collectAsState()
        val pcState by PcStateProvider.state.collectAsState()
        val lastActiveAt by PcStateProvider.lastActiveAt.collectAsState()

        // 冻结仲裁器是进程内单例，只读它的三个可观测布尔
        val arbiter = remember { FreezeArbiter.get(this@DebugActivity) }
        val shouldFreeze by arbiter.shouldFreeze.collectAsState()
        val manualFreeze by arbiter.manualFreeze.collectAsState()
        val autoFreeze by arbiter.autoFreeze.collectAsState()

        val settings by store.settings.collectAsState()
        val events by DebugBus.events.collectAsState()

        // 关闭 Debug 时强制空列表：即使总线里还残留着旧事件也不显示
        val visibleEvents = remember(events, debugEnabled) {
            if (!debugEnabled) {
                emptyList<DebugEvent>()
            } else {
                events.takeLast(DebugSession.PAGE_LIMIT).reversed()
            }
        }

        val t = LocalTokens.current
        Surface(modifier = Modifier.fillMaxSize(), color = t.page) {
            Column(modifier = Modifier.fillMaxSize()) {
                ListTopBar(title = "Debug 面板", onBack = { finish() })

                if (!debugEnabled) {
                    Box(
                        modifier = Modifier.padding(
                            horizontal = Tokens.Space.xl,
                            vertical = Tokens.Space.sm
                        )
                    ) {
                        ListInlineBanner(
                            text = "Debug 模式未开启：请先到「设置 → 开发者选项」打开「Debug 模式」总开关。关闭状态下事件列表恒为空。",
                            color = t.danger,
                            background = t.dangerSoft
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        horizontal = Tokens.Space.xl,
                        vertical = Tokens.Space.sm
                    )
                ) {
                    item(key = "status_card") {
                        StatusCard(
                            mode = modeState.uiMode.displayName,
                            pcState = pcState,
                            lastActiveAt = lastActiveAt,
                            shouldFreeze = shouldFreeze,
                            manualFreeze = manualFreeze,
                            autoFreeze = autoFreeze,
                            foregroundApp = settings.deskSetup.foregroundApp,
                            debugEnabled = debugEnabled
                        )
                    }

                    item(key = "event_header") {
                        EventHeader(
                            shown = visibleEvents.size,
                            debugEnabled = debugEnabled
                        )
                    }

                    if (visibleEvents.isEmpty()) {
                        item(key = "event_empty") {
                            EmptyEvents(debugEnabled = debugEnabled)
                        }
                    } else {
                        itemsIndexed(
                            items = visibleEvents,
                            key = { index, event -> event.ts.toString() + "_" + index }
                        ) { index, event ->
                            EventRow(
                                event = event,
                                first = index == 0,
                                last = index == visibleEvents.lastIndex
                            )
                        }
                    }
                }

                BottomBar(
                    canClear = debugEnabled && events.isNotEmpty(),
                    onClear = { DebugBus.clear() },
                    onBack = { finish() }
                )
            }
        }
    }

    /**
     * 状态区：7 行，全部只读。
     *
     * 行高刻意压到 7dp 上下留白：横屏时事件列表才有的可看。
     */
    @Composable
    private fun StatusCard(
        mode: String,
        pcState: PcState,
        lastActiveAt: Long,
        shouldFreeze: Boolean,
        manualFreeze: Boolean,
        autoFreeze: Boolean,
        foregroundApp: String?,
        debugEnabled: Boolean
    ) {
        val t = LocalTokens.current
        ListSectionCard(
            title = "状态",
            subtitle = if (debugEnabled) "只读" else "Debug 模式未开启"
        ) {
            ListValueRow(label = "界面模式（UiMode）", value = mode)
            ListRowDivider()
            ListValueRow(
                label = "电脑状态（PcState）",
                value = pcStateText(pcState),
                valueColor = pcStateColor(pcState, t)
            )
            ListRowDivider()
            ListValueRow(label = "shouldFreeze", value = yesNo(shouldFreeze))
            ListRowDivider()
            ListValueRow(label = "manualFreeze", value = yesNo(manualFreeze))
            ListRowDivider()
            ListValueRow(label = "autoFreeze", value = yesNo(autoFreeze))
            ListRowDivider()
            ListValueRow(
                label = "WS 连接状态",
                value = wsStateText(pcState, lastActiveAt, System.currentTimeMillis())
            )
            ListRowDivider()
            ListValueRow(
                label = "桌搭前台包名",
                value = foregroundApp?.takeIf { it.isNotBlank() } ?: "未配置"
            )
        }
    }

    /** 事件流标题：条数 + 「倒序」说明。 */
    @Composable
    private fun EventHeader(shown: Int, debugEnabled: Boolean) {
        val t = LocalTokens.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = Tokens.Space.xs,
                    end = Tokens.Space.xs,
                    top = Tokens.Space.lg,
                    bottom = Tokens.Space.sm
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "事件流",
                style = ListGroupTitleStyle,
                color = t.ink
            )
            Spacer(modifier = Modifier.width(Tokens.Space.sm))
            Text(
                text = if (debugEnabled) {
                    "最近 " + shown + " 条 · 倒序"
                } else {
                    "已关闭 · 恒为空"
                },
                style = ListCaptionStyle,
                color = t.inkSecondary
            )
        }
    }

    /** 没有事件时的空状态：说清「为什么空」以及怎么产生事件。 */
    @Composable
    private fun EmptyEvents(debugEnabled: Boolean) {
        val t = LocalTokens.current
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (debugEnabled) {
                    "还没有事件。\n打开「记录 WS 原始消息」后会自动出现收发帧；\n也可以先去操作悬浮面板/开关机，再回来看。"
                } else {
                    "Debug 模式未开启，事件列表恒为空。"
                },
                style = ListBodyStyle,
                color = t.inkSecondary,
                textAlign = TextAlign.Center
            )
        }
    }

    /** 一条事件：第一行时间 + 类型，第二行摘要（最多两行）。 */
    @Composable
    private fun EventRow(event: DebugEvent, first: Boolean, last: Boolean) {
        val t = LocalTokens.current
        // 首尾项各留 16dp 圆角，中间用直角拼起来，看上去是一张连续的事件卡片
        val shape = when {
            first && last -> RoundedCornerShape(Tokens.Radius.lg)
            first -> RoundedCornerShape(
                topStart = Tokens.Radius.lg,
                topEnd = Tokens.Radius.lg
            )
            last -> RoundedCornerShape(
                bottomStart = Tokens.Radius.lg,
                bottomEnd = Tokens.Radius.lg
            )
            else -> RectangleShape
        }
        // 整个条目必须只有一个根布局：LazyColumn 的一个 item 里直接并排放多个布局会重叠
        Column(modifier = Modifier.fillMaxWidth()) {
            Surface(color = t.surface, shape = shape) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = Tokens.Space.md,
                            vertical = Tokens.Space.sm
                        )
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = formatDebugTimestamp(event.ts),
                            style = ListCaptionStyle,
                            color = t.inkSecondary,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(modifier = Modifier.width(Tokens.Space.sm))
                        Text(
                            text = event.typeLabel(),
                            style = ListCaptionStyle,
                            fontWeight = FontWeight.Bold,
                            color = eventColor(event, t)
                        )
                    }
                    Text(
                        text = event.summary(),
                        style = ListBodyStyle,
                        color = t.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!last) {
                ListRowDivider()
            }
        }
    }

    /** 底部固定两个按钮：「清空事件」「返回」。 */
    @Composable
    private fun BottomBar(canClear: Boolean, onClear: () -> Unit, onBack: () -> Unit) {
        val t = LocalTokens.current
        Surface(color = t.surface) {
            // 任务 90JJ：底栏的面色一直铺到导航栏底下（Surface 从栏顶画到底），
            // 按钮再让开导航栏 —— 这样三键模式下不会出现一条浅色缝，按钮也不会被压住
            Column(modifier = Modifier.fillMaxWidth().pageBottomInset()) {
                ListRowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = Tokens.Space.xl,
                            vertical = Tokens.Space.md
                        ),
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Space.md)
                ) {
                    ListOutlinedButton(
                        text = "清空事件",
                        onClick = onClear,
                        modifier = Modifier.weight(1f),
                        enabled = canClear
                    )
                    ListPrimaryButton(
                        text = "返回",
                        onClick = onBack,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/** 布尔值统一显示成「是 / 否」，避免每行各写一套。 */
private fun yesNo(value: Boolean): String = if (value) "是" else "否"

/** PcState 的中文显示。 */
private fun pcStateText(state: PcState): String = when (state) {
    PcState.Online -> "在线"
    PcState.Offline -> "离线"
    PcState.Connecting -> "连接中"
    is PcState.Error -> "错误（" + linkErrorText(state.reason) + "）"
}

/** PcState 对应的颜色：在线绿、错误红、离线/连接中灰；全部来自当前主题令牌。 */
private fun pcStateColor(state: PcState, t: Tokens.Palette): Color = when (state) {
    PcState.Online -> t.success
    is PcState.Error -> t.danger
    PcState.Offline, PcState.Connecting -> t.inkSecondary
}

/**
 * WS 连接状态。
 *
 * 为什么能这么算：WsClient 每 3 秒发一次 ping，电脑端会回 pong，
 * 所以「最近一次入站帧」就是链路活着的直接证据；8 秒没有任何入站帧时
 * WsClient 自己也会判离线（Protocol.WS_DEAD_AFTER），这里用同一个阈值，两边不会打架。
 *
 * 注意它与 PcState 的区别：电脑发 power.off 后 PcState 会立刻变「离线」，
 * 但 WS 连接可能还开着；本字段看的是链路，不是开关机。
 */
private fun wsStateText(state: PcState, lastActiveAt: Long, now: Long): String {
    if (state == PcState.Connecting && lastActiveAt <= 0L) return "连接中（还没有入站帧）"
    if (state is PcState.Error) return "错误（" + linkErrorText(state.reason) + "）"

    val silentMs = if (lastActiveAt <= 0L) Long.MAX_VALUE else now - lastActiveAt
    val deadMs = Protocol.WS_DEAD_AFTER.inWholeMilliseconds
    return if (silentMs <= deadMs) {
        "已连接（最后收帧 " + formatDebugTimestamp(lastActiveAt) + "）"
    } else if (lastActiveAt <= 0L) {
        "未收到过入站帧（等待连接）"
    } else {
        "已超过 " + (silentMs / 1000L) + " 秒无入站帧（按 8 秒规则视为断开）"
    }
}

/** LinkError 的中文短说明；与设置页/主面板的详细提示不同，这里只求一眼能看懂。 */
private fun linkErrorText(error: LinkError): String = when (error) {
    LinkError.ConfigMissing -> "配置不全"
    LinkError.TokenInvalid -> "token 不对"
    LinkError.HostUnreachable -> "连不上主机"
    LinkError.AgentDown -> "电脑端没启动"
    LinkError.Unknown -> "未知错误"
}

/**
 * 事件类型对应的颜色，方便快速扫视。
 *
 * 七类事件各用一种语义令牌，深色 / 浅色两套主题都保证可读；
 * 不再使用固定的 Legacy 色（那些是为旧浅色界面定的，深色下发暗）。
 */
private fun eventColor(event: DebugEvent, t: Tokens.Palette): Color = when (event) {
    is DebugEvent.Error -> t.danger
    is DebugEvent.FreezeAction -> t.warning
    is DebugEvent.StateChange -> t.accentSecondary
    is DebugEvent.WsIn -> t.success
    is DebugEvent.WsOut -> t.accent
    is DebugEvent.RootCmd -> t.inkTertiary
    is DebugEvent.OverlayEvent -> t.inkSecondary
}
