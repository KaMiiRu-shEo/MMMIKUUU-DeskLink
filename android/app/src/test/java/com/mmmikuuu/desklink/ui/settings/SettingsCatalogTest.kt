package com.mmmikuuu.desklink.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置分组目录的纯逻辑测试（任务 90JI 第 10 条）。
 *
 * 三个测试对象：
 * 1. **归属映射不多不少**：43 个项、每页各自的项数、每页 order 从 0 连续到 n-1；
 * 2. **每页排序常量**：一级页 5 页的顺序、每页第一项是最常改的、不常改的压在页底；
 * 3. **摘要文本生成**：五张入口卡在「有值 / 无值 / 开关开合」下的输出。
 *
 * 43 这个数字怎么来的（改造前真实项数，先数后搬）：
 * 边缘滑动入口 1 + 连接 5 + 外观 7 + 唤醒 3 + 桌搭 5 + 联动 4 + 悬浮窗几何 1 + 日志 2
 * + 保活 6 + Debug 8 + 方向锚点实验 1 = **45 项**，
 * 减去删掉的「预留」2 行占位 = **43 项**。
 * 注意：任务书里写的「10 组约 56 项 / 预留 7 项」是按 `settings_` 字符串引用数粗估的，
 * 与代码里真实的控件数不一致；本文件按代码逐个数，报告里有逐项对照表。
 */
class SettingsCatalogTest {

    @Test
    fun `归属映射覆盖全部项_不多不少`() {
        // 总项数：删掉「预留」后必须正好 43 项
        assertEquals(43, SettingsItem.entries.size)

        // 每页各自的项数（加起来必须等于 43）
        val expected = mapOf(
            SettingsPage.COMMON to 6,
            SettingsPage.CONNECTION to 5,
            SettingsPage.DESK to 7,
            SettingsPage.APPEARANCE to 8,
            SettingsPage.ADVANCED to 17
        )
        assertEquals(43, expected.values.sum())

        for (page in SettingsPage.entries) {
            val items = SettingsItem.of(page)
            assertEquals(
                "「${page.name}」页项数与对照表不一致",
                expected.getValue(page),
                items.size
            )
            // order 必须是 0、1、2 …… n-1，不得跳号也不得重复
            assertEquals(
                "「${page.name}」页 order 不连续",
                (0 until items.size).toList(),
                items.map { it.order }
            )
            // 每一项的 page 字段必须与它被归到的页一致（防止复制粘贴写错页）
            assertTrue(items.all { it.page == page })
        }
    }

    @Test
    fun `每页排序常量_一级页顺序与页内首末项`() {
        // 一级页从上到下：常用 → 连接 → 桌搭 → 外观 → 高级
        assertEquals(
            listOf(
                SettingsPage.COMMON,
                SettingsPage.CONNECTION,
                SettingsPage.DESK,
                SettingsPage.APPEARANCE,
                SettingsPage.ADVANCED
            ),
            SettingsPage.entries.toList()
        )

        // 每页第一项必须是「最常改的那一项」（任务书验收标准）
        assertEquals(SettingsItem.NAV_MODE, SettingsItem.of(SettingsPage.COMMON).first())
        assertEquals(SettingsItem.PC_HOST, SettingsItem.of(SettingsPage.CONNECTION).first())
        assertEquals(SettingsItem.AUTO_ENTER, SettingsItem.of(SettingsPage.DESK).first())
        assertEquals(SettingsItem.THEME, SettingsItem.of(SettingsPage.APPEARANCE).first())
        assertEquals(SettingsItem.LOG_BUFFER, SettingsItem.of(SettingsPage.ADVANCED).first())

        // 不常改的压在页底：WOL 广播地址、悬浮窗网格、方向锚点实验
        assertEquals(SettingsItem.WOL_BROADCAST, SettingsItem.of(SettingsPage.DESK).last())
        assertEquals(SettingsItem.GRID_SIZE, SettingsItem.of(SettingsPage.APPEARANCE).last())
        assertEquals(SettingsItem.ORIENTATION_PROBE, SettingsItem.of(SettingsPage.ADVANCED).last())

        // 常用页的三块内容顺序：边缘滑动入口 → 桌宠 → 过渡动画
        val common = SettingsItem.of(SettingsPage.COMMON)
        assertTrue(common.indexOf(SettingsItem.NAV_MODE) < common.indexOf(SettingsItem.PET_APP))
        assertTrue(common.indexOf(SettingsItem.PET_APP) < common.indexOf(SettingsItem.TRANSITION_TITLE))

        // 「预留」整组已删除：枚举里不得再有预留项
        assertTrue(SettingsItem.entries.none { it.name.startsWith("RESERVED") })
    }

    @Test
    fun `摘要文本生成_连接页`() {
        assertEquals("192.168.1.2:8765", SettingsSummary.connection("192.168.1.2", 8765, "未配置"))
        // 地址为空 = 还没配置，摘要给「未配置」而不是「:8765」
        assertEquals("未配置", SettingsSummary.connection("", 8765, "未配置"))
        assertEquals("未配置", SettingsSummary.connection("   ", 8765, "未配置"))
    }

    @Test
    fun `摘要文本生成_常用页`() {
        assertEquals(
            "小电视 · 淡入",
            SettingsSummary.common("小电视", "淡入", "未选择桌宠", " · ")
        )
        // 没选桌宠时用占位词，仍然带出过渡动效
        assertEquals(
            "未选择桌宠 · 滑动",
            SettingsSummary.common(null, "滑动", "未选择桌宠", " · ")
        )
        assertEquals(
            "未选择桌宠 · 缩放",
            SettingsSummary.common("  ", "缩放", "未选择桌宠", " · ")
        )
    }

    @Test
    fun `摘要文本生成_桌搭页与外观页`() {
        assertEquals(
            "自动进桌搭 开 · 自动退桌搭 关",
            SettingsSummary.desk(true, false, "自动进桌搭", "自动退桌搭", "开", "关", " · ")
        )
        assertEquals(
            "自动进桌搭 关 · 自动退桌搭 开",
            SettingsSummary.desk(false, true, "自动进桌搭", "自动退桌搭", "开", "关", " · ")
        )

        // 没开减少动效时只显示主题
        assertEquals("深色", SettingsSummary.appearance("深色", false, "已减少动效", " · "))
        assertEquals("浅色 · 已减少动效", SettingsSummary.appearance("浅色", true, "已减少动效", " · "))
    }

    @Test
    fun `摘要文本生成_高级页`() {
        assertEquals(
            "日志 600 条 · Debug 未解锁",
            SettingsSummary.advanced(600, false, "日志", "条", "Debug 已开启", "Debug 未解锁", " · ")
        )
        assertEquals(
            "日志 2000 条 · Debug 已开启",
            SettingsSummary.advanced(2000, true, "日志", "条", "Debug 已开启", "Debug 未解锁", " · ")
        )
    }
}
