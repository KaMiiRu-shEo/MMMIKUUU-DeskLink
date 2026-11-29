package com.mmmikuuu.desklink.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 任务 90JL8 的纯逻辑单测：时钟页的页面过渡。
 *
 * 覆盖三件事：
 * 1. **时长常量**：进入 220ms、退出 180ms（任务书 §五 的硬指标，改数字先改这里）；
 *    进入带 8dp 上滑、退出是它的**倒放**（8dp 下滑），两个偏移量必须相等（使用者 2026-11-29 拍板）；
 * 2. **reduceMotion 目标直达**：开关打开时两个方向都是 0ms、`animated=false`
 *    （不许出现「关了动效还在淡入」）；
 * 3. **三份 XML 与常量不许各说各话**：动画资源的 duration 必须与常量逐字相等；
 *    顺带守着 Manifest —— 时钟页一旦又被配成独立任务 / 排除出最近任务，这条会变红。
 *
 * 为什么读源码文件：`res/anim` 里的三份动画 XML 与 `AndroidManifest.xml` 都是**结构**而不是某个函数的
 * 返回值，JVM 里拿不到 Android 资源表；用文件扫描才能在没有真机的时候也守住它们
 * （同仓库 NoOrientationWritesTest 就是这么做的）。
 */
class ClockPageTransitionTest {

    // ------------------------------------------------------------------
    // ① 过渡时长常量
    // ------------------------------------------------------------------

    @Test
    fun 进入220ms_退出180ms() {
        assertEquals("进入时钟页必须是 220ms", 220, PageTransition.ENTER_MS)
        assertEquals("退出时钟页必须是 180ms", 180, PageTransition.EXIT_MS)
        assertEquals("「瞬时」就是 0ms", 0, PageTransition.NONE_MS)
        assertEquals("进入时上滑 8dp", 8, PageTransition.ENTER_OFFSET_DP)
        assertEquals(
            "退出的下滑距离必须等于进入的上滑距离（倒放：同距离、反方向）",
            PageTransition.ENTER_OFFSET_DP,
            PageTransition.EXIT_OFFSET_DP
        )
        assertTrue("进入方向必须比退出方向长（220 > 180）", PageTransition.ENTER_MS > PageTransition.EXIT_MS)
    }

    @Test
    fun 正常动效_两个方向都带时长() {
        val plan = PageTransition.plan(reduceMotion = false)
        assertEquals("正常模式进入 220ms", 220, plan.enterMs)
        assertEquals("正常模式退出 180ms", 180, plan.exitMs)
        assertTrue("正常模式要播动画", plan.animated)
    }

    // ------------------------------------------------------------------
    // ② reduceMotion 时目标直达
    // ------------------------------------------------------------------

    @Test
    fun reduceMotion_目标直达_两个方向都是0ms() {
        val plan = PageTransition.plan(reduceMotion = true)
        assertEquals("reduceMotion 时进入时长必须是 0", 0, plan.enterMs)
        assertEquals("reduceMotion 时退出时长必须是 0", 0, plan.exitMs)
        assertFalse("reduceMotion 时必须标记为不播动画（调用方据此选 0ms 资源）", plan.animated)
    }

    @Test
    fun reduceMotion_不改变开关本身() {
        // 纯函数：同一输入多次调用必须一致，且不能把常量改掉（防止哪天写成可变字段）
        repeat(3) {
            assertEquals(PageTransition.Plan(0, 0, false), PageTransition.plan(reduceMotion = true))
        }
        assertEquals(PageTransition.ENTER_MS, 220)
        assertEquals(PageTransition.EXIT_MS, 180)
    }

    // ------------------------------------------------------------------
    // ③ XML / Manifest 结构守护
    // ------------------------------------------------------------------

    @Test
    fun 进入资源时长与常量一致() {
        assertXmlDuration("clock_page_enter.xml", PageTransition.ENTER_MS)
    }

    @Test
    fun 退出资源时长与常量一致() {
        assertXmlDuration("clock_page_exit.xml", PageTransition.EXIT_MS)
    }

    @Test
    fun 进入资源的上滑距离与常量一致() {
        // 8dp 是使用者在「纯淡入 / 淡入 + 8dp 上滑」里选的后者：改幅度必须同时改常量与 XML
        val text = readAnim("clock_page_enter.xml")
        val match = Regex("android:fromYDelta=\"(\\d+)dp\"").find(text)
            ?: fail("clock_page_enter.xml 里没有 android:fromYDelta=\"…dp\"（上滑距离）。").let { return }
        assertEquals(
            "fromYDelta 必须等于 PageTransition.ENTER_OFFSET_DP",
            PageTransition.ENTER_OFFSET_DP,
            match.groupValues[1].toInt()
        )
        assertTrue(
            "进入过渡必须是 alpha + translate 的组合（纯 alpha 就是「纯淡入」，不是拍板选的风格）",
            text.contains("<alpha") && text.contains("<translate")
        )
    }

    @Test
    fun 退出资源的下滑距离与常量一致() {
        // 使用者 2026-11-29：「从桌搭回到主面板时的动画按这个进入倒放」
        // → 退出 = 淡出 + 8dp 下滑，方向与进入相反，距离相同
        val text = readAnim("clock_page_exit.xml")
        val match = Regex("android:toYDelta=\"(\\d+)dp\"").find(text)
            ?: fail("clock_page_exit.xml 里没有 android:toYDelta=\"…dp\"（下滑距离）。").let { return }
        assertEquals(
            "toYDelta 必须等于 PageTransition.EXIT_OFFSET_DP",
            PageTransition.EXIT_OFFSET_DP,
            match.groupValues[1].toInt()
        )
        assertTrue(
            "退出过渡必须是 alpha + translate 的组合（纯淡出就不是「进入倒放」）",
            text.contains("<alpha") && text.contains("<translate")
        )
        assertTrue(
            "退出方向必须是向下（toYDelta 为正），不能和进入同向",
            text.contains("android:fromYDelta=\"0\"")
        )
    }

    @Test
    fun 主面板淡入时长与退出常量一致() {
        // "回主面板"时主面板必须淡入 180ms，否则不透明的新窗口会把时钟页的倒放整个盖住
        assertXmlDuration("main_panel_fade_in.xml", PageTransition.EXIT_MS)
        val text = readAnim("main_panel_fade_in.xml")
        assertTrue(
            "主面板进场必须是 alpha 0→1（半透明期间才透得出下面的时钟页）",
            text.contains("android:fromAlpha=\"0.0\"") && text.contains("android:toAlpha=\"1.0\"")
        )
    }

    @Test
    fun 无动画资源时长是0() {
        // reduceMotion 时用的就是它：0ms 才算「瞬时」，不能写成 1ms 这种「几乎瞬时」
        assertXmlDuration("clock_page_none.xml", PageTransition.NONE_MS)
    }

    @Test
    fun 时钟页不再使用独立任务_也不再排除出最近任务() {
        val manifest = locateMain("AndroidManifest.xml")
        val text = try {
            manifest.readText()
        } catch (e: Exception) {
            fail("读取 AndroidManifest.xml 失败：${manifest.path}（${e.message}）")
            return
        }
        // 只取 ClockActivity 这一个节点（到第一个 "/>" 为止），别误伤 TransitionOverlay 等
        val start = text.indexOf("android:name=\".ui.ClockActivity\"")
        assertTrue("AndroidManifest.xml 里找不到 ClockActivity 节点", start >= 0)
        val open = text.lastIndexOf("<activity", start)
        val end = text.indexOf("/>", start)
        assertTrue("ClockActivity 节点没有正常闭合（找不到 \"/>\"）", end > start)
        val node = text.substring(open, end)

        assertFalse(
            "时钟页不许再配 taskAffinity（独立任务会让切换变成「切 App」）：\n$node",
            node.contains("taskAffinity")
        )
        assertFalse(
            "时钟页不许再配 excludeFromRecents（最近任务里要能看到 DeskLink）：\n$node",
            node.contains("excludeFromRecents")
        )
        assertTrue(
            "时钟页应当保留 launchMode=\"singleTop\"（连点不会叠出第二个）：\n$node",
            node.contains("launchMode=\"singleTop\"")
        )
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 读一份 `res/anim` 下的动画资源；读不到直接让用例失败并给出路径。 */
    private fun readAnim(fileName: String): String {
        val file = locateMain("res/anim/$fileName")
        return try {
            file.readText()
        } catch (e: Exception) {
            fail("读取动画资源失败：${file.path}（${e.message}）")
            ""
        }
    }

    /**
     * 读 `src/main/res/anim/<名字>`，断言**每一个** `android:duration` 都等于 [expectedMs]。
     *
     * 为什么要求"每一个"：`<set android:duration>` 不会下发给子动画，子动画会退回 300ms 默认值
     * （2026-11-29 真机踩到：看起来"时长不对"）。所以两个子动画各写一份 duration 才是真生效，
     * 只写在 `<set>` 上会被这条测试抓出来。
     */
    private fun assertXmlDuration(fileName: String, expectedMs: Int) {
        val text = readAnim(fileName)
        val values = Regex("android:duration=\"(\\d+)\"")
            .findAll(text)
            .map { it.groupValues[1].toInt() }
            .toList()
        if (values.isEmpty()) {
            fail("动画资源 $fileName 里没有 android:duration")
            return
        }
        val childCount = Regex("<(alpha|translate|scale|rotate)\\b").findAll(text).count()
        assertTrue(
            "$fileName 的每个子动画都要写自己的 android:duration（<set> 上的不会下发）",
            values.size >= childCount && childCount > 0
        )
        values.forEachIndexed { index, value ->
            assertEquals(
                "$fileName 第 ${index + 1} 处 duration 必须等于 $expectedMs",
                expectedMs,
                value
            )
        }
    }

    /**
     * 找 `src/main` 下的文件。
     *
     * Gradle 单测的工作目录通常是模块目录（`app/`），IDE 里可能是仓库根，两种都兜住。
     */
    private fun locateMain(relative: String): File {
        val candidates = listOf(
            File("src/main/$relative"),
            File("app/src/main/$relative")
        )
        return candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "找不到 src/main/$relative（当前目录=${File(".").absolutePath}）"
            )
    }
}
