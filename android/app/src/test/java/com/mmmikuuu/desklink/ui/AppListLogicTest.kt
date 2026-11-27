package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.data.PACKAGE_SELF
import com.mmmikuuu.desklink.data.PACKAGE_SYSTEM_UI
import com.mmmikuuu.desklink.data.buildDefaultProtected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用选择器纯逻辑的测试（任务 12，硬性要求 3）。
 *
 * 重点锁死两件事：
 * 1. **系统应用一个都不许进可选列表**（FLAG_SYSTEM / FLAG_UPDATED_SYSTEM_APP）；
 * 2. 本 App 自己必须被排除，保护名单只能出现在「灰色不可选」那一组里。
 */
class AppListLogicTest {

    /** 普通第三方应用：flags 里没有系统位。 */
    private val thirdPartyFlags = 0

    @Test
    fun detectsSystemApps() {
        assertTrue(isSystemApp(APP_FLAG_SYSTEM))
        assertTrue(isSystemApp(APP_FLAG_UPDATED_SYSTEM))
        assertTrue(isSystemApp(APP_FLAG_SYSTEM or APP_FLAG_UPDATED_SYSTEM))
        assertFalse(isSystemApp(thirdPartyFlags))
        // 只有「可调试」等其他位不算系统应用
        assertFalse(isSystemApp(0x00000002))
    }

    @Test
    fun excludesSystemAppsAndSelf() {
        // 系统应用
        assertFalse(isSelectableApp("com.android.systemui", APP_FLAG_SYSTEM))
        // 系统桌面（本机 com.miui.home 也是系统应用）
        assertFalse(isSelectableApp("com.miui.home", APP_FLAG_SYSTEM))
        // 本 App 自己：不是系统应用，但必须排除
        assertFalse(isSelectableApp(PACKAGE_SELF, thirdPartyFlags))
        // 普通第三方应用
        assertTrue(isSelectableApp("cn.youxiao.flitik", thirdPartyFlags))
        assertTrue(isSelectableApp("com.pavostudio.live2dviewerex.floatingviewer", thirdPartyFlags))
    }

    @Test
    fun searchMatchesLabelOrPackage() {
        val apps = listOf(
            SelectableApp("cn.youxiao.flitik", "翻页时钟"),
            SelectableApp("com.example.music", "Music"),
            SelectableApp("com.pavostudio.live2dviewerex.floatingviewer", "Live2D")
        )

        assertEquals(3, filterApps(apps, "").size)
        assertEquals(1, filterApps(apps, "时钟").size)
        assertEquals("cn.youxiao.flitik", filterApps(apps, "时钟").first().pkg)
        // 包名片段也能搜到
        assertEquals(1, filterApps(apps, "pavostudio").size)
        // 不区分大小写
        assertEquals(1, filterApps(apps, "music").size)
        assertEquals(1, filterApps(apps, "MUSIC").size)
        assertEquals(0, filterApps(apps, "不存在的应用").size)
    }

    @Test
    fun foregroundIsSingleChoice() {
        // 没选过 → 选中
        assertEquals("a", toggleForeground(null, "a"))
        // 选的是同一个 → 取消
        assertNull(toggleForeground("a", "a"))
        // 选另一个 → 直接替换（单选）
        assertEquals("b", toggleForeground("a", "b"))
    }

    @Test
    fun backgroundIsMultiChoice() {
        assertEquals(listOf("a"), toggleBackground(emptyList(), "a"))
        assertEquals(listOf("a", "b"), toggleBackground(listOf("a"), "b"))
        // 再点一次 → 取消
        assertEquals(listOf("a"), toggleBackground(listOf("a", "b"), "b"))
        // 只有一个时再点一次 → 取消成空（不会出现两份）
        assertEquals(emptyList<String>(), toggleBackground(listOf("a"), "a"))
    }

    @Test
    fun resolvesForegroundBackgroundConflict() {
        // 同一个包不能既当前台又当后台：前台让位
        val resolved = resolveDeskSelection("a", listOf("a", "b"))
        assertNull(resolved.first)
        assertEquals(listOf("a", "b"), resolved.second)

        // 空白前台视为没配
        assertNull(resolveDeskSelection("   ", emptyList()).first)

        // 后台去重，顺序保持用户勾选顺序
        val deduped = resolveDeskSelection("c", listOf("a", "b", "a"))
        assertEquals("c", deduped.first)
        assertEquals(listOf("a", "b"), deduped.second)
    }

    /**
     * 保护名单固定是「本 App / 系统 UI / **当前默认桌面**」三项，且只用于「灰色不可选」展示。
     *
     * 任务 90JK：第三项不再写死，由调用方把运行时探测到的桌面包名传进来（这里用假值模拟）。
     */
    @Test
    fun protectedRowsComeFromCurrentLauncher() {
        val launcher = "com.example.thirdparty.launcher"
        val rows = protectedAppRows(
            labelOf = { pkg -> if (pkg == PACKAGE_SELF) "MMMIKUUU" else null },
            launcherPackage = launcher
        )
        val expected = buildDefaultProtected(launcher)
        assertEquals(3, rows.size)
        assertEquals(expected, rows.map { it.pkg })
        assertTrue("保护名单必须包含当前默认桌面", rows.any { it.pkg == launcher })
        assertTrue(rows.any { it.label == "MMMIKUUU" })
        // 查不到应用名就用包名兜底（这里让系统 UI 返回 null）
        assertEquals("com.android.systemui", rows.first { it.pkg == "com.android.systemui" }.label)
    }

    /** 任务 90JK：换桌面后，保护名单里显示的就应该是新桌面。 */
    @Test
    fun protectedRowsFollowLauncherChange() {
        val before = protectedAppRows({ null }, "com.miui.home").map { it.pkg }
        val after = protectedAppRows({ null }, "com.alternate.launcher").map { it.pkg }

        assertTrue("换桌面前的名单含旧桌面", before.contains("com.miui.home"))
        assertTrue("换桌面后的名单含新桌面", after.contains("com.alternate.launcher"))
        assertFalse("换桌面后不再保护旧桌面", after.contains("com.miui.home"))
        assertTrue(before != after)
        // 基础两项在任何情况下都在
        assertTrue(after.contains(PACKAGE_SELF))
        assertTrue(after.contains(PACKAGE_SYSTEM_UI))
    }

    /** 排序不能丢条目、不能抛异常。 */
    @Test
    fun sortingKeepsAllItems() {
        val apps = listOf(
            SelectableApp("c", "Zeta"),
            SelectableApp("a", "Alpha"),
            SelectableApp("b", "支付宝")
        )
        val sorted = sortApps(apps)
        assertEquals(3, sorted.size)
        assertEquals(apps.toSet(), sorted.toSet())
    }
}
