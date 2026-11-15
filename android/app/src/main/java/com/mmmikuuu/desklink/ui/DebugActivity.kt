package com.mmmikuuu.desklink.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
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
import androidx.compose.ui.unit.sp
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
import com.mmmikuuu.desklink.ui.theme.Tokens

/**
 * Debug 只读面板（任务书 §17.4，任务 14）。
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

        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                // 首次进入补一次读盘；读完 settings 会触发重组
                LaunchedEffect(Unit) {
                    if (!store.hasLoadedFromDisk) {
                        store.load()
                    }
                }

                val settings by store.settings.collectAsState()
                val debugEnabled = settings.debug.enabled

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

        Surface(modifier = Modifier.fillMaxSize(), color = PAGE_BG) {
            Column(modifier = Modifier.fillMaxSize()) {
                ScreenTopBar(title = "Debug 面板", onBack = { finish() })

                if (!debugEnabled) {
                    Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        InlineBanner(
                            text = "Debug 模式未开启：请先到「设置 → 开发者选项」打开「Debug 模式」总开关。关闭状态下事件列表恒为空。",
                            color = ERROR_RED,
                            background = Tokens.Legacy.errorBanner
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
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
                        ) { _, event ->
                            EventRow(event)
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
        SectionCard(
            title = "状态",
            subtitle = if (debugEnabled) "只读" else "Debug 模式未开启"
        ) {
            StatusRow(label = "界面模式（UiMode）", value = mode)
            RowDivider()
            StatusRow(label = "电脑状态（PcState）", value = pcStateText(pcState), valueColor = pcStateColor(pcState))
            RowDivider()
            StatusRow(label = "shouldFreeze", value = yesNo(shouldFreeze))
            RowDivider()
            StatusRow(label = "manualFreeze", value = yesNo(manualFreeze))
            RowDivider()
            StatusRow(label = "autoFreeze", value = yesNo(autoFreeze))
            RowDivider()
            StatusRow(
                label = "WS 连接状态",
                value = wsStateText(pcState, lastActiveAt, System.currentTimeMillis())
            )
            RowDivider()
            StatusRow(
                label = "桌搭前台包名",
                value = foregroundApp?.takeIf { it.isNotBlank() } ?: "未配置"
            )
        }
    }

    /** 一行「标签 + 值」，值靠左对齐，长包名自动省略。 */
    @Composable
    private fun StatusRow(label: String, value: String, valueColor: Color = TEXT_MAIN) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                modifier = Modifier.width(118.dp),
                style = MaterialTheme.typography.bodySmall,
                color = TEXT_MUTED
            )
            Text(
                text = value,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    /** 事件流标题：条数 + 「倒序」说明。 */
    @Composable
    private fun EventHeader(shown: Int, debugEnabled: Boolean) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 2.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "事件流",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = TEXT_MAIN
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (debugEnabled) {
                    "最近 " + shown + " 条 · 倒序"
                } else {
                    "已关闭 · 恒为空"
                },
                style = MaterialTheme.typography.labelSmall,
                color = TEXT_MUTED
            )
        }
    }

    /** 没有事件时的空状态：说清「为什么空」以及怎么产生事件。 */
    @Composable
    private fun EmptyEvents(debugEnabled: Boolean) {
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
                style = MaterialTheme.typography.bodySmall,
                color = TEXT_MUTED,
                textAlign = TextAlign.Center
            )
        }
    }

    /** 一条事件：第一行时间 + 类型，第二行摘要（最多两行）。 */
    @Composable
    private fun EventRow(event: DebugEvent) {
        // 整个条目必须只有一个根布局：LazyColumn 的一个 item 里直接并排放多个布局会重叠
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatDebugTimestamp(event.ts),
                        style = MaterialTheme.typography.labelSmall,
                        color = TEXT_MUTED,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = event.typeLabel(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = eventColor(event)
                    )
                }
                Text(
                    text = event.summary(),
                    style = MaterialTheme.typography.bodySmall,
                    color = TEXT_MAIN,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            HorizontalDivider(thickness = 1.dp, color = CARD_BORDER)
        }
    }

    /** 底部固定两个按钮：「清空事件」「返回」。 */
    @Composable
    private fun BottomBar(canClear: Boolean, onClear: () -> Unit, onBack: () -> Unit) {
        Surface(color = CARD_BG, shadowElevation = 2.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onClear,
                    modifier = Modifier.weight(1f),
                    enabled = canClear
                ) {
                    Text(text = "清空事件", fontSize = 14.sp)
                }
                Button(
                    onClick = onBack,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(text = "返回", fontSize = 14.sp)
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

/** PcState 对应的颜色：在线绿、错误红、离线/连接中灰。 */
private fun pcStateColor(state: PcState): Color = when (state) {
    PcState.Online -> Tokens.Legacy.online
    is PcState.Error -> ERROR_RED
    PcState.Offline, PcState.Connecting -> TEXT_MUTED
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

/** 事件类型对应的颜色，方便快速扫视。 */
private fun eventColor(event: DebugEvent): Color = when (event) {
    is DebugEvent.Error -> ERROR_RED
    is DebugEvent.FreezeAction -> WARN_AMBER
    is DebugEvent.StateChange -> Tokens.Legacy.stateChange
    is DebugEvent.WsIn -> Tokens.Legacy.online
    is DebugEvent.WsOut -> Tokens.Legacy.info
    is DebugEvent.RootCmd -> Tokens.Legacy.command
    is DebugEvent.OverlayEvent -> Tokens.Legacy.overlayEvent
}
