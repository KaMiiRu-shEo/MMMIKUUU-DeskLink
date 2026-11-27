package com.mmmikuuu.desklink.mode

import com.mmmikuuu.desklink.core.LaunchResult
import com.mmmikuuu.desklink.core.PackageOps
import com.mmmikuuu.desklink.core.PackageResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 冻结仲裁的 6 条契约测试（任务书 T3.5 / PLAN.md §7.1）。
 *
 * 为什么不连真机：
 * 1. `pm suspend` 是本项目唯一有破坏性的操作，单测**绝不能**真的去冻结手机上的应用；
 * 2. 6 个用例要覆盖「策略组合 / 清除 / 幂等 / 失败隔离」，用假 [PackageOps] 才跑得稳定；
 * 3. 真机验收在报告里单独做，单测只锁「编排逻辑」。
 *
 * 6 个用例：
 * 1. [autoOnlyFreezes] —— 仅自动策略为真；
 * 2. [manualOnlyFreezes] —— 仅手动策略为真；
 * 3. [bothPoliciesTrueFreezeOnlyOnce] —— 两者都真时只执行一次、不重复；
 * 4. [bothPoliciesFalseUnsuspends] —— 两者都假时解冻；
 * 5. [repeatedApplyDoesNotExecuteCommandsAgain] —— 重复调用幂等，且动作前会复核真实状态；
 * 6. [singlePackageFailureDoesNotStopOthers] —— 单包失败不影响其余包。
 */
class FreezeArbiterTest {

    private val pkgA = "com.example.alpha"
    private val pkgB = "com.example.beta"
    private val pkgC = "com.example.gamma"

    /** 假包操作：只改内存里的集合，命令记录到列表，绝不接触真机。 */
    private class FakePackageOps(
        initialSuspended: Set<String> = emptySet(),
        private val failingSuspend: Set<String> = emptySet(),
        private val failingUnsuspend: Set<String> = emptySet()
    ) : PackageOps {

        val suspended: MutableSet<String> = initialSuspended.toMutableSet()
        val suspendBatches = mutableListOf<List<String>>()
        val unsuspendBatches = mutableListOf<List<String>>()
        var queryCount: Int = 0

        override suspend fun isSuspended(pkg: String): Boolean = pkg in suspended

        override suspend fun querySuspended(pkgs: List<String>): Map<String, Boolean?> {
            queryCount += 1
            return pkgs.associateWith { it in suspended }
        }

        override suspend fun suspendAll(pkgs: List<String>): List<PackageResult> {
            suspendBatches += pkgs
            return pkgs.map { pkg ->
                if (pkg in failingSuspend) {
                    PackageResult.failed(pkg, "模拟 suspend 失败")
                } else {
                    suspended += pkg
                    PackageResult(pkg, success = true)
                }
            }
        }

        override suspend fun unsuspendAll(pkgs: List<String>): List<PackageResult> {
            unsuspendBatches += pkgs
            return pkgs.map { pkg ->
                if (pkg in failingUnsuspend) {
                    PackageResult.failed(pkg, "模拟 unsuspend 失败")
                } else {
                    suspended -= pkg
                    PackageResult(pkg, success = true)
                }
            }
        }

        override suspend fun launch(pkg: String): LaunchResult {
            // 这里的用例都不测启动；给一个不会误导的成功结果
            return LaunchResult(pkg = pkg, success = true)
        }
    }

    /** 用例 1：只有 auto=true → 应冻结，manual 保持 false。 */
    @Test
    fun autoOnlyFreezes() = runTest {
        val ops = FakePackageOps()
        val arbiter = FreezeArbiter(
            packages = ops,
            initialPolicies = listOf(AutoPolicy(initial = true), ManualPolicy(initial = false))
        )

        val outcome = arbiter.apply(listOf(pkgA, pkgB))

        assertTrue("auto=true 时 shouldFreeze 必须为 true", arbiter.shouldFreeze.value)
        assertTrue("auto 的可观测布尔应为 true", arbiter.autoFreeze.value)
        assertFalse("manual 不应被 auto 连带置真", arbiter.manualFreeze.value)
        assertEquals("只应发起一次批量冻结", 1, ops.suspendBatches.size)
        assertEquals("两个包都要在同一个批次里", listOf(pkgA, pkgB), ops.suspendBatches.single())
        assertTrue("结果必须全部成功", outcome.results.all { it.success })
        assertTrue("结果里两个包都要有", outcome.results.map { it.pkg }.containsAll(listOf(pkgA, pkgB)))
    }

    /** 用例 2：只有 manual=true → 应冻结，auto 保持 false。 */
    @Test
    fun manualOnlyFreezes() = runTest {
        val ops = FakePackageOps()
        val arbiter = FreezeArbiter(
            packages = ops,
            initialPolicies = listOf(AutoPolicy(initial = false), ManualPolicy(initial = true))
        )

        val outcome = arbiter.apply(listOf(pkgA))

        assertTrue("manual=true 时 shouldFreeze 必须为 true", arbiter.shouldFreeze.value)
        assertFalse("auto 的可观测布尔应为 false", arbiter.autoFreeze.value)
        assertTrue("manual 的可观测布尔应为 true", arbiter.manualFreeze.value)
        assertEquals(1, ops.suspendBatches.size)
        assertEquals(listOf(pkgA), ops.suspendBatches.single())
        assertTrue(outcome.results.single().success)
    }

    /** 用例 3：auto 与 manual 都为真 → 仍然只冻结一次、不重复执行命令。 */
    @Test
    fun bothPoliciesTrueFreezeOnlyOnce() = runTest {
        val ops = FakePackageOps()
        val arbiter = FreezeArbiter(
            packages = ops,
            initialPolicies = listOf(AutoPolicy(initial = false), ManualPolicy(initial = false))
        )

        // 用 setter 改，顺便验证 shouldFreeze 的 Observable 语义
        arbiter.setAuto(true)
        arbiter.setManual(true)

        val outcome = arbiter.apply(listOf(pkgA, pkgB))

        assertTrue(arbiter.shouldFreeze.value)
        assertEquals("两个策略都为真也只能产生一个批次", 1, ops.suspendBatches.size)
        assertEquals(
            "同一个包在一次仲裁里只能出现一次（不能 auto 一次、manual 又一次）",
            listOf(pkgA, pkgB),
            ops.suspendBatches.single()
        )
        assertEquals("结果数量必须与包数量一致", 2, outcome.results.size)
        assertTrue(outcome.results.all { it.success })
    }

    /** 用例 4：auto 与 manual 都为假 → 应解冻；初始已挂起的包全部恢复。 */
    @Test
    fun bothPoliciesFalseUnsuspends() = runTest {
        val ops = FakePackageOps(initialSuspended = setOf(pkgA, pkgB, pkgC))
        val arbiter = FreezeArbiter(
            packages = ops,
            initialPolicies = listOf(AutoPolicy(initial = false), ManualPolicy(initial = false))
        )

        val outcome = arbiter.apply(listOf(pkgA, pkgB, pkgC))

        assertFalse("两者都假时 shouldFreeze 必须为 false", arbiter.shouldFreeze.value)
        assertEquals("不应执行 suspend", 0, ops.suspendBatches.size)
        assertEquals("只应发起一次批量解冻", 1, ops.unsuspendBatches.size)
        assertEquals(
            "三个包都要在同一个解冻批次里",
            listOf(pkgA, pkgB, pkgC),
            ops.unsuspendBatches.single()
        )
        assertTrue("解冻后内存状态必须全部为未挂起", ops.suspended.isEmpty())
        assertTrue(outcome.results.all { it.success })
    }

    /** 用例 5：重复调用幂等；动作前会用真实状态过滤，已挂起的不重复 suspend。 */
    @Test
    fun repeatedApplyDoesNotExecuteCommandsAgain() = runTest {
        // pkgA 一开始就是挂起的：第一次仲裁只应冻结 pkgB
        val ops = FakePackageOps(initialSuspended = setOf(pkgA))
        val arbiter = FreezeArbiter(
            packages = ops,
            initialPolicies = listOf(AutoPolicy(initial = true), ManualPolicy(initial = false))
        )

        val first = arbiter.apply(listOf(pkgA, pkgB))
        val second = arbiter.apply(listOf(pkgA, pkgB))

        assertEquals("第一次只应冻结真实未挂起的 pkgB", listOf(pkgB), ops.suspendBatches.single())
        assertTrue("第一次必须真的执行命令", first.changed)
        assertFalse("第二次目标没变化，必须幂等跳过", second.changed)
        assertEquals("第二次不许再执行 suspend", 1, ops.suspendBatches.size)
        assertEquals("第二次也不许执行 unsuspend", 0, ops.unsuspendBatches.size)
        assertEquals("第二次结果应为空，界面只显示「没有重复执行」", 0, second.results.size)
        assertTrue(ops.suspended.containsAll(listOf(pkgA, pkgB)))
    }

    /** 用例 6：单包失败不影响其余包；失败原因必须逐包带出来。 */
    @Test
    fun singlePackageFailureDoesNotStopOthers() = runTest {
        val ops = FakePackageOps(failingSuspend = setOf(pkgB))
        val arbiter = FreezeArbiter(
            packages = ops,
            initialPolicies = listOf(AutoPolicy(initial = true), ManualPolicy(initial = false))
        )

        val outcome = arbiter.apply(listOf(pkgA, pkgB, pkgC))

        assertEquals(
            "一个包失败也必须把整批命令都发出去（命令之间互不影响）",
            listOf(pkgA, pkgB, pkgC),
            ops.suspendBatches.single()
        )
        assertEquals("每个包都要有独立结果", 3, outcome.results.size)

        val byPkg = outcome.results.associateBy { it.pkg }
        assertTrue("pkgA 必须成功", byPkg.getValue(pkgA).success)
        assertFalse("pkgB 必须失败", byPkg.getValue(pkgB).success)
        assertTrue("pkgC 必须成功（不能被 pkgB 拖累）", byPkg.getValue(pkgC).success)
        assertNotNull("失败必须带原因，不许静默", byPkg.getValue(pkgB).reason)
    }

    /**
     * 用例 7（任务 90JK）：默认保护名单里的「当前默认桌面」永远拒绝冻结。
     *
     * 模拟真机现场：用户把系统默认桌面换成了第三方桌面，保护名单应当自动包含它，
     * 冻结时**一条 suspend 命令都不许对桌面执行**。
     */
    @Test
    fun currentLauncherIsNeverFrozen() = runTest {
        val ops = FakePackageOps()
        // 假的「当前默认桌面」：用注入函数模拟，不碰真的 PackageManager
        var launcher = "com.example.thirdparty.launcher"
        val arbiter = FreezeArbiter(
            packages = ops,
            initialPolicies = listOf(AutoPolicy(initial = true), ManualPolicy(initial = false)),
            protectedProvider = { emptyList() },
            defaultsProvider = {
                listOf("com.mmmikuuu.desklink", "com.android.systemui", launcher)
            }
        )

        val outcome = arbiter.apply(listOf(launcher, pkgA))

        val byPkg = outcome.results.associateBy { it.pkg }
        assertFalse("当前桌面必须被拒绝冻结", byPkg.getValue(launcher).success)
        assertTrue("普通应用照常冻结", byPkg.getValue(pkgA).success)
        assertEquals("只允许对普通应用发起冻结，桌面不许进命令批次", listOf(pkgA), ops.suspendBatches.single())
        assertFalse("桌面不能被真的挂起", ops.suspended.contains(launcher))

        // 再换一次桌面：保护名单跟着变，新桌面同样不会被冻。
        // 先把策略翻回 false 再翻回 true，避免命中「策略没变化」的幂等跳过。
        arbiter.setManual(false)
        arbiter.setManual(true)
        launcher = "com.example.another.launcher"
        val second = arbiter.apply(listOf(launcher, pkgB))
        val byPkgSecond = second.results.associateBy { it.pkg }
        assertFalse("换桌面后新桌面也必须被拒绝冻结", byPkgSecond.getValue(launcher).success)
        assertTrue("普通应用照常冻结", byPkgSecond.getValue(pkgB).success)
        assertEquals(
            "换桌面后只允许对普通应用发起冻结",
            listOf(pkgB),
            ops.suspendBatches.last()
        )
    }
}
