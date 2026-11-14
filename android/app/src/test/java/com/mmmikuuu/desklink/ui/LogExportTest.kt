package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.data.LogEntry
import com.mmmikuuu.desklink.data.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * 日志页纯逻辑的测试（任务 12）。
 *
 * 覆盖三件事：
 * 1. 级别筛选（全部 / 信息 / 警告 / 错误）；
 * 2. 导出的每一行含「时间戳 + 级别 + 模块 + 消息」，且整篇按时间升序；
 * 3. 导出文件名带时间戳、后缀是 .txt。
 *
 * 时区固定成 Asia/Shanghai，时间格式化结果才是确定的。
 */
class LogExportTest {

    private val zone = TimeZone.getTimeZone("Asia/Shanghai")

    private fun entry(ts: Long, level: LogLevel, module: String, message: String) =
        LogEntry(ts = ts, level = level, module = module, message = message)

    /** 三档筛选各自只留下对应级别；「全部」一条不少。 */
    @Test
    fun filtersByLevel() {
        val entries = listOf(
            entry(1L, LogLevel.INFO, "SettingsStore", "配置已保存"),
            entry(2L, LogLevel.WARN, "设置", "校验未通过"),
            entry(3L, LogLevel.ERROR, "PackageRepo", "冻结失败")
        )

        assertEquals(3, filterLogEntries(entries, LogFilter.ALL).size)
        assertEquals(1, filterLogEntries(entries, LogFilter.INFO).size)
        assertEquals(1, filterLogEntries(entries, LogFilter.WARN).size)
        assertEquals(1, filterLogEntries(entries, LogFilter.ERROR).size)
        assertEquals(
            "冻结失败",
            filterLogEntries(entries, LogFilter.ERROR).first().message
        )
    }

    /** 一行文本里四样东西都要有：时间戳、级别、模块、消息。 */
    @Test
    fun lineContainsAllFourParts() {
        // 1970-01-01 08:00:00.000（东八区）
        val line = formatLogLine(
            entry(0L, LogLevel.WARN, "应用选择器", "已更新桌搭应用"),
            zone
        )

        assertTrue("要有时间戳：" + line, line.contains("1970-01-01 08:00:00.000"))
        assertTrue("要有级别：" + line, line.contains("[警告]"))
        assertTrue("要有模块：" + line, line.contains("应用选择器"))
        assertTrue("要有消息：" + line, line.contains("已更新桌搭应用"))
    }

    /** 导出的正文按时间升序，即使入参是乱序的。 */
    @Test
    fun exportSortsAscending() {
        val entries = listOf(
            entry(3_000L, LogLevel.ERROR, "C", "第三条"),
            entry(1_000L, LogLevel.INFO, "A", "第一条"),
            entry(2_000L, LogLevel.WARN, "B", "第二条")
        )

        val text = exportLogText(entries, exportedAt = 4_000L, zone = zone)
        val firstAt = text.indexOf("第一条")
        val secondAt = text.indexOf("第二条")
        val thirdAt = text.indexOf("第三条")

        assertTrue("三条都要在导出文本里", firstAt > 0 && secondAt > 0 && thirdAt > 0)
        assertTrue("必须按时间升序", firstAt < secondAt && secondAt < thirdAt)
        assertTrue("头部要有条目数", text.contains("条目数：3"))
    }

    /** 导出文件名形如 desklink-log-20261114-184505.txt。 */
    @Test
    fun defaultFileNameHasTimestampAndTxtSuffix() {
        // 2026-11-14 18:45:05 +08:00 = 1794653105000
        val name = defaultLogFileName(now = 1_794_653_105_000L, zone = zone)
        assertEquals("desklink-log-20261114-184505.txt", name)
        assertTrue(name.endsWith(".txt"))
    }

    /** 空列表也能导出：只有表头，不会抛异常。 */
    @Test
    fun exportEmptyListIsStillReadable() {
        val text = exportLogText(emptyList(), exportedAt = 0L, zone = zone)
        assertTrue(text.contains("条目数：0"))
        assertTrue(text.contains("MMMIKUUU"))
    }
}
