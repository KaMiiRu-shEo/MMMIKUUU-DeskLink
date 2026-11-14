package com.mmmikuuu.desklink.debug

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Debug 事件的「人话」摘要（任务 14 的只读页使用）。
 *
 * 为什么单独放一个文件：
 * 1. 事件对象只允许在 DebugBus.emit 的 lambda 里构造，**摘要必须等到 UI 渲染时再算**，
 *    不能塞进 lambda（那会让关闭 Debug 时也做字符串拼接）；
 * 2. 摘要是纯函数，可以在 JVM 单测里直接验，不需要 Android 环境。
 */

/** 事件类型的中文短标签，列表第一列用。 */
fun DebugEvent.typeLabel(): String = when (this) {
    is DebugEvent.RootCmd -> "root 命令"
    is DebugEvent.WsIn -> "WS 收"
    is DebugEvent.WsOut -> "WS 发"
    is DebugEvent.StateChange -> "状态变化"
    is DebugEvent.FreezeAction -> "冻结动作"
    is DebugEvent.OverlayEvent -> "悬浮窗"
    is DebugEvent.Error -> "错误"
}

/**
 * 一句话摘要，列表第二行用。
 *
 * 约定：所有分支都只产生**一行**文本；过长的原始 JSON 会截断到 120 个字符，
 * 避免一条 WebSocket 消息把整个列表撑开。
 */
fun DebugEvent.summary(): String = when (this) {
    is DebugEvent.RootCmd -> {
        val output = stdout.oneLine(80)
        val base = cmd.oneLine(80) + "（exit=" + exit + "）"
        if (output.isBlank()) base else base + "：" + output
    }

    is DebugEvent.WsIn -> "收到：" + raw.oneLine(120)

    is DebugEvent.WsOut -> "发出：" + raw.oneLine(120)

    is DebugEvent.StateChange -> from + " → " + to + "（" + reason.oneLine(60) + "）"

    is DebugEvent.FreezeAction -> pkg.oneLine(60) + " " + action + "：" + if (success) "成功" else "失败"

    is DebugEvent.OverlayEvent -> id.oneLine(40) + "：" + event.oneLine(80)

    is DebugEvent.Error -> "[" + tag.oneLine(32) + "] " + msg.oneLine(120)
}

/** 事件时间，格式固定为 HH:mm:ss.SSS（与日志页一致）。 */
fun formatDebugTimestamp(ts: Long): String {
    if (ts <= 0L) return "--:--:--.---"
    return TIME_FORMAT.format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))
}

/**
 * 把任意文本压成一行。
 *
 * @param max 最大字符数；超出部分用省略号代替
 */
private fun String.oneLine(max: Int): String {
    val flat = replace("\r", " ").replace("\n", " ").trim()
    return if (flat.length <= max) flat else flat.take(max) + "…"
}

/** 时间格式器：DateTimeFormatter 是不可变且线程安全的，可以只建一次。 */
private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
