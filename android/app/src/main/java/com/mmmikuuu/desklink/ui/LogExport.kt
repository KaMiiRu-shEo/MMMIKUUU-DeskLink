package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.data.LogEntry
import com.mmmikuuu.desklink.data.LogLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 日志页的筛选档位（任务 12：全部 / 信息 / 警告 / 错误）。
 *
 * 与 [LogLevel] 的三档一一对应；没有「调试」档，因为 RingLog 不产生 DEBUG 级别（见 LogLevel 注释）。
 */
internal enum class LogFilter(val label: String) {

    /** 全部：不过滤。 */
    ALL("全部"),

    /** 只看信息。 */
    INFO("信息"),

    /** 只看警告。 */
    WARN("警告"),

    /** 只看错误。 */
    ERROR("错误");

    /** 这一档能不能显示 [level] 这条日志。 */
    fun accepts(level: LogLevel): Boolean = when (this) {
        ALL -> true
        INFO -> level == LogLevel.INFO
        WARN -> level == LogLevel.WARN
        ERROR -> level == LogLevel.ERROR
    }
}

/** 按档位过滤；入参必须是 RingLog 的快照（已按时间升序）。 */
internal fun filterLogEntries(entries: List<LogEntry>, filter: LogFilter): List<LogEntry> =
    if (filter == LogFilter.ALL) entries else entries.filter { filter.accepts(it.level) }

/**
 * 时间戳格式化：`yyyy-MM-dd HH:mm:ss.SSS`。
 *
 * 用设备本地时区（不是 UTC）：导出给朋友看时，时间要和他手机上显示的一致。
 * [SimpleDateFormat] 不是线程安全的，所以每次现建一个 —— 日志量很小，不值得为它做缓存池。
 */
internal fun formatLogTimestamp(ts: Long, zone: TimeZone = TimeZone.getDefault()): String {
    val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA)
    format.timeZone = zone
    return format.format(Date(ts))
}

/**
 * 一行日志的文本形式：时间戳 + 级别 + 模块 + 消息。
 *
 * 例：`2026-11-14 18:45:05.123  [信息]  SettingsStore      配置已保存：PC 地址=192.168.1.2`
 *
 * 模块补空格对齐到 16 列，是为了导出后用记事本看时人能一眼扫出「哪一块在报」。
 */
internal fun formatLogLine(entry: LogEntry, zone: TimeZone = TimeZone.getDefault()): String {
    val timestamp = formatLogTimestamp(entry.ts, zone)
    val level = "[" + entry.level.label + "]"
    val module = entry.module.padEnd(16, ' ')
    return timestamp + "  " + level + "  " + module + "  " + entry.message
}

/**
 * 导出的整份文本（任务 12：内容含时间戳 + 级别 + 模块 + 消息，按时间升序）。
 *
 * 头部三行写清「什么时候导的、共几条」，正文之外不加任何无法阅读的格式：
 * 用户拿到的是一个能直接双击打开的 .txt。
 *
 * @param entries 要导出的条目（调用方传入当前筛选结果；这里再做一次升序排序兜底）
 */
internal fun exportLogText(
    entries: List<LogEntry>,
    exportedAt: Long = System.currentTimeMillis(),
    zone: TimeZone = TimeZone.getDefault()
): String {
    // 按时间升序：同一毫秒的条目保持原有先后（sortedBy 是稳定排序）
    val sorted = entries.sortedBy { it.ts }
    val builder = StringBuilder()
    builder.append("MMMIKUUU（DeskLink）运行日志\n")
    builder.append("导出时间：").append(formatLogTimestamp(exportedAt, zone)).append("\n")
    builder.append("条目数：").append(sorted.size).append("（按时间升序，最新的在最下面）\n")
    builder.append("------------------------------------------------------------\n")
    for (entry in sorted) {
        builder.append(formatLogLine(entry, zone)).append("\n")
    }
    return builder.toString()
}

/**
 * 默认的导出文件名：`desklink-log-20261114-184505.txt`。
 *
 * 带时间戳是为了不覆盖上一次导出的文件（SAF 里重名会自动加 (1)，但那样不好认）。
 */
internal fun defaultLogFileName(
    now: Long = System.currentTimeMillis(),
    zone: TimeZone = TimeZone.getDefault()
): String {
    val format = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA)
    format.timeZone = zone
    return "desklink-log-" + format.format(Date(now)) + ".txt"
}
