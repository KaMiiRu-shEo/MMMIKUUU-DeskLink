package com.mmmikuuu.desklink.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 当前默认桌面探测的单元测试（任务 90JK）。
 *
 * 为什么能在这台电脑上跑：探测逻辑被拆成「纯函数」+「碰 PackageManager 的一层」，
 * 这里只测纯函数与注入函数，不需要真机、也不需要真的 PackageManager 实例
 * （PackageManager 是抽象类，JVM 单测里造不出可用的假对象，所以按任务书允许的方式用注入函数模拟）。
 *
 * 覆盖四条：
 * 1. [resolveSuccessReturnsThatPackage] —— 解析成功时返回该包名；
 * 2. [resolveFailureFallsBackToMiuiHome] —— 解析失败时回退 com.miui.home；
 * 3. [protectedListContainsCurrentLauncher] —— 保护名单包含「当前桌面」；
 * 4. [protectedListFollowsLauncherChange] —— 换桌面后保护名单随之变化。
 */
class LauncherResolverTest {

    /** 每个用例结束后把探测缓存清干净，避免影响别的用例。 */
    @After
    fun tearDown() {
        LauncherProbe.invalidate()
    }

    /** 用例 1：解析成功 → 返回的必须是解析到的那个包名，不能被回退值覆盖。 */
    @Test
    fun resolveSuccessReturnsThatPackage() {
        val resolved = resolveLauncherOrFallback("com.example.thirdparty.launcher")

        assertEquals("com.example.thirdparty.launcher", resolved)
        assertFalse(
            "解析成功时绝不能返回回退值",
            resolved == PACKAGE_LAUNCHER_FALLBACK && resolved != "com.example.thirdparty.launcher"
        )
    }

    /** 用例 2：解析失败（null / 空串 / 全空白）→ 一律回退到 com.miui.home。 */
    @Test
    fun resolveFailureFallsBackToMiuiHome() {
        assertEquals("com.miui.home", resolveLauncherOrFallback(null))
        assertEquals("com.miui.home", resolveLauncherOrFallback(""))
        assertEquals("com.miui.home", resolveLauncherOrFallback("   "))
        assertEquals(
            "回退常量必须是 com.miui.home（全工程唯一允许写死的桌面包名）",
            "com.miui.home",
            PACKAGE_LAUNCHER_FALLBACK
        )
    }

    /** 用例 3：保护名单必须包含「当前桌面」，并且始终包含本 App 与系统 UI。 */
    @Test
    fun protectedListContainsCurrentLauncher() {
        val list = defaultProtectedFrom { "com.example.thirdparty.launcher" }

        assertTrue("必须包含当前桌面", list.contains("com.example.thirdparty.launcher"))
        assertTrue("必须包含本 App 自己", list.contains(PACKAGE_SELF))
        assertTrue("必须包含系统 UI", list.contains(PACKAGE_SYSTEM_UI))
        assertEquals("保护名单固定三项，且不能有重复", 3, list.size)
        assertEquals(
            "顺序固定：本 App → 系统 UI → 当前桌面",
            listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI, "com.example.thirdparty.launcher"),
            list
        )
    }

    /** 用例 4：换桌面后，保护名单随之变化（不重启、不改配置也要变）。 */
    @Test
    fun protectedListFollowsLauncherChange() {
        // 换桌面之前：MIUI 桌面
        var current = "com.miui.home"
        val before = defaultProtectedFrom { current }
        assertTrue(before.contains("com.miui.home"))

        // 把系统默认桌面换成 Nova 之后（探测函数返回新值）
        current = "com.teslacoilsw.launcher"
        val after = defaultProtectedFrom { current }

        assertTrue("换桌面后保护名单必须包含新桌面", after.contains("com.teslacoilsw.launcher"))
        assertFalse("旧桌面不能继续被当成唯一的桌面保护项", after.contains("com.miui.home"))
        assertFalse("旧保护名单与新保护名单必须不同", before == after)

        // 用户自己配的额外保护项照旧叠加，不会被默认名单覆盖
        val merged = mergeProtected(after, listOf("com.example.user.picked"))
        assertTrue(merged.contains("com.teslacoilsw.launcher"))
        assertTrue(merged.contains("com.example.user.picked"))
        assertTrue(merged.contains(PACKAGE_SELF))
    }

    /** 附加：探测函数抛异常时按「探测失败」处理，不把异常抛给调用方，并回退到 com.miui.home。 */
    @Test
    fun thrownExceptionIsTreatedAsFailure() {
        val list = defaultProtectedFrom { throw IllegalStateException("模拟系统服务不可用") }

        assertEquals(listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI, "com.miui.home"), list)
    }

    /** 附加：拿不到 Context 的兜底路径 —— 没有缓存时用回退常量，有缓存时用缓存。 */
    @Test
    fun cachedFallbackUsesCacheWhenAvailable() {
        LauncherProbe.invalidate()
        assertEquals(
            "没有缓存时必须回退到 com.miui.home",
            listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI, "com.miui.home"),
            cachedProtectedPackages()
        )

        LauncherProbe.update("com.example.thirdparty.launcher")
        assertEquals(
            "有缓存时必须用缓存里的当前桌面",
            listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI, "com.example.thirdparty.launcher"),
            cachedProtectedPackages()
        )
    }

    /** 附加：保护名单去空白、去重，不会出现空串或重复项。 */
    @Test
    fun protectedListIsTrimmedAndDeduplicated() {
        assertEquals(
            listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI),
            buildDefaultProtected("   ")
        )
        assertEquals(
            "同一个包重复出现时只保留一份",
            listOf(PACKAGE_SELF, PACKAGE_SYSTEM_UI),
            buildDefaultProtected(PACKAGE_SYSTEM_UI)
        )
    }
}
