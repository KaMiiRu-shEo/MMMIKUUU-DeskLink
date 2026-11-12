package com.mmmikuuu.desklink.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ps -A -o PID,NAME` 进程解析的 3 个用例。
 *
 * 桌搭模式用它判断「后台应用是不是还在运行」：
 * 在运行 → 只解冻，不再 `am start`；没运行（手机重启后的冷启动）→ 才启动兜底。
 *
 * 用例全部用 JVM 字符串，不连真机。
 */
class PackageRunningTest {

    private val alpha = "com.example.alpha"
    private val beta = "com.example.beta"

    /** 用例 1：主进程名等于包名 → 运行中。 */
    @Test
    fun mainProcessIsRunning() {
        val ps = """
            PID NAME
            1234 $alpha
            5678 com.android.systemui
        """.trimIndent()

        val running = parseRunningPackages(ps, listOf(alpha, beta))

        assertTrue("主进程存在时必须判为运行中", running.contains(alpha))
        assertFalse("没有进程的 beta 不能判为运行中", running.contains(beta))
    }

    /** 用例 2：子进程 `包名:xxx` 也算这个包在运行。 */
    @Test
    fun childProcessIsRunning() {
        val ps = """
            PID NAME
            1235 $alpha:remote
            1236 $alpha:push
        """.trimIndent()

        assertEquals(
            "主进程不在、但子进程在，也必须算运行中",
            setOf(alpha),
            parseRunningPackages(ps, listOf(alpha, beta))
        )
    }

    /** 用例 3：前缀相同的另一个包不能被误判。 */
    @Test
    fun similarPackageNameIsNotMatched() {
        val ps = """
            PID NAME
            1237 com.example.alphabet
            1238 com.example.alpha2:remote
        """.trimIndent()

        val running = parseRunningPackages(ps, listOf(alpha))
        assertTrue("com.example.alphabet 不能被当成 $alpha", running.isEmpty())
    }
}
