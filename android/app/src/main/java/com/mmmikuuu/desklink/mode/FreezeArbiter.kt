package com.mmmikuuu.desklink.mode

import android.content.Context
import android.util.Log
import com.mmmikuuu.desklink.core.PackageOps
import com.mmmikuuu.desklink.core.PackageRepo
import com.mmmikuuu.desklink.core.PackageResult
import com.mmmikuuu.desklink.data.DEFAULT_PROTECTED_FALLBACK
import com.mmmikuuu.desklink.data.currentProtectedPackages
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.data.mergeProtected
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 一次仲裁的结果，界面直接拿来渲染逐包列表。
 *
 * @param target 本次仲裁后的目标状态（true = 应该冻结）
 * @param changed 是否**真的执行了命令**；false 表示状态没变化、被幂等跳过
 * @param results 逐包结果（顺序与传入的包列表一致）
 * @param message 给界面状态行的一句中文说明
 */
data class FreezeOutcome(
    val target: Boolean,
    val changed: Boolean,
    val results: List<PackageResult>,
    val message: String? = null
)

/**
 * 冻结仲裁器（任务书 §7.1 / PLAN.md §6.4 T3.1）。
 *
 * 三件事，顺序不能反：
 * 1. **算目标**：`shouldFreeze = auto || manual`，两个布尔都可观测（[autoFreeze] / [manualFreeze]）；
 * 2. **只在结果变化时动手**：目标与上次应用过的结果相同就直接返回，不重复执行 `suspend`；
 * 3. **动手前先看真实状态**：批量 `dumpsys` 复核，已经挂起的包不再 `suspend`，
 *    已经解冻的包不再 `unsuspend`。
 *
 * 所有真实命令都经 [PackageOps]（生产环境是 `PackageRepo` → `RootShell`），
 * 所以本类可以在 JVM 单测里用假实现完整跑一遍，不会碰真机、不会真的冻结应用。
 *
 * @param packages 包操作入口；单测注入假实现
 * @param initialPolicies 策略列表（任务书要求接受 `List<FreezePolicy>`）；
 *   缺 `AutoPolicy` / `ManualPolicy` 时自动补一个默认实例
 * @param protectedProvider 额外的保护名单（用户配置）；默认硬保护永远叠加
 * @param defaultsProvider 默认硬保护名单的来源。任务 90JK 起生产环境传「基础两项 + 当前默认桌面」，
 *   每次仲裁前现解析一次（换桌面后立刻生效）；单测可以不传，走 [DEFAULT_PROTECTED_FALLBACK]。
 */
class FreezeArbiter(
    private val packages: PackageOps,
    initialPolicies: List<FreezePolicy> = listOf(AutoPolicy(), ManualPolicy()),
    private val protectedProvider: () -> List<String> = { emptyList() },
    private val defaultsProvider: suspend () -> List<String> = { DEFAULT_PROTECTED_FALLBACK }
) {

    /** 自动策略；界面与任务 08 都可以读它的 [AutoPolicy.enabled]。 */
    val auto: AutoPolicy =
        initialPolicies.filterIsInstance<AutoPolicy>().firstOrNull() ?: AutoPolicy()

    /** 手动策略；由「桌面模式 / 桌搭模式 / 全部解冻」修改。 */
    val manual: ManualPolicy =
        initialPolicies.filterIsInstance<ManualPolicy>().firstOrNull() ?: ManualPolicy()

    /** 实际参与 `shouldFreeze` 计算的完整策略列表。 */
    val policies: List<FreezePolicy> = (initialPolicies + auto + manual).distinct()

    private val _shouldFreeze = MutableStateFlow(computeShouldFreeze())

    /**
     * `auto || manual` 的观测值。
     *
     * 注意：这是「目标」；真实世界是否已经挂起仍以 `dumpsys` 为准（两者可能短暂不一致，
     * 比如命令失败时）。界面同时展示目标与逐包结果。
     */
    val shouldFreeze: StateFlow<Boolean> = _shouldFreeze.asStateFlow()

    /** 自动策略的可观测布尔。 */
    val autoFreeze: StateFlow<Boolean> = auto.enabled

    /** 手动策略的可观测布尔。 */
    val manualFreeze: StateFlow<Boolean> = manual.enabled

    /** 串行化：界面连点、自动策略与手动策略同时变化时，只允许一个仲裁在跑。 */
    private val mutex = Mutex()

    /**
     * 上一次**完全成功**应用过的目标。
     *
     * `null` 表示还没应用过；部分包失败时保持原值，这样下一次点击还会重试失败项，
     * 但已经成功的包会被 `isSuspended` 复核挡掉，不会重复执行命令。
     */
    private var lastApplied: Boolean? = null

    // ------------------------------------------------------------------
    // 策略开关
    // ------------------------------------------------------------------

    /** 改自动策略，并同步刷新 [shouldFreeze]（不会自动执行命令）。 */
    fun setAuto(value: Boolean) {
        auto.set(value)
        refreshShouldFreeze()
        Log.i(TAG, "自动冻结策略：$value → shouldFreeze=${shouldFreeze.value}")
    }

    /** 改手动策略，并同步刷新 [shouldFreeze]（不会自动执行命令）。 */
    fun setManual(value: Boolean) {
        manual.set(value)
        refreshShouldFreeze()
        Log.i(TAG, "手动冻结策略：$value → shouldFreeze=${shouldFreeze.value}")
    }

    private fun refreshShouldFreeze() {
        _shouldFreeze.value = computeShouldFreeze()
    }

    private fun computeShouldFreeze(): Boolean = policies.any { it.enabled.value }

    // ------------------------------------------------------------------
    // 仲裁
    // ------------------------------------------------------------------

    /**
     * 按当前策略执行一次仲裁。
     *
     * 幂等规则：目标与上次成功应用的结果相同 → 直接返回 [FreezeOutcome.changed]=false，
     * **一条命令都不执行**。
     */
    suspend fun apply(pkgs: List<String>): FreezeOutcome = mutex.withLock {
        val target = shouldFreeze.value
        val distinct = pkgs.distinct()

        if (lastApplied == target) {
            val message = "策略结果没有变化（shouldFreeze=$target），没有重复执行命令"
            Log.i(TAG, "仲裁跳过：$message")
            return@withLock FreezeOutcome(
                target = target,
                changed = false,
                results = emptyList(),
                message = message
            )
        }

        if (distinct.isEmpty()) {
            lastApplied = target
            return@withLock FreezeOutcome(
                target = target,
                changed = false,
                results = emptyList(),
                message = "冻结名单为空，没有可操作的应用"
            )
        }

        if (target) {
            freezeLocked(distinct)
        } else {
            unfreezeLocked(distinct)
        }
    }

    /**
     * 「桌搭模式」专用：无论当前策略是什么，把名单里**真实处于挂起状态**的包全部解冻。
     *
     * 为什么不直接调 [apply]：桌搭模式的语义是「我要用这些应用」，
     * 即使自动策略此刻要求冻结，也不能把它自己刚启动的应用再冻回去。
     * 解冻后 `manual` 由界面在启动完应用后置 false（顺序见 `MainActivity`）。
     */
    suspend fun ensureUnsuspended(pkgs: List<String>): FreezeOutcome = mutex.withLock {
        ensureUnsuspendedLocked(pkgs.distinct())
    }

    /**
     * 「全部解冻（应急）」专用：先把两个策略都清掉，再无条件解冻全部名单。
     *
     * 这是整个项目唯一的安全绳：不经过「目标是否变化」的判断，
     * 只要 `dumpsys` 显示还挂着，就执行 `pm unsuspend`。
     */
    suspend fun emergencyUnsuspend(pkgs: List<String>): FreezeOutcome = mutex.withLock {
        auto.set(false)
        manual.set(false)
        refreshShouldFreeze()
        Log.w(TAG, "收到「全部解冻（应急）」：已清除 auto/manual，开始无条件解冻")
        ensureUnsuspendedLocked(pkgs.distinct())
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    /** 冻结：先复核，已经挂起的包跳过；保护名单内的包拒绝。 */
    private suspend fun freezeLocked(pkgs: List<String>): FreezeOutcome {
        val protected = protectedPackages()
        val blocked = pkgs.filter { it in protected }
        val actionable = pkgs.filterNot { it in protected }

        if (blocked.isNotEmpty()) {
            Log.w(TAG, "保护名单生效，拒绝冻结：$blocked")
        }

        val states = if (actionable.isEmpty()) emptyMap() else packages.querySuspended(actionable)
        val toFreeze = actionable.filter { states[it] != true }

        val collected = LinkedHashMap<String, PackageResult>()

        blocked.forEach { pkg ->
            collected[pkg] = PackageResult.failed(pkg, "在保护名单中，拒绝冻结")
        }
        actionable.forEach { pkg ->
            if (pkg !in toFreeze) {
                collected[pkg] = PackageResult.already(pkg, "已是挂起状态，未重复执行 suspend")
            }
        }

        if (toFreeze.isNotEmpty()) {
            packages.suspendAll(toFreeze).forEach { result ->
                collected[result.pkg] = result
            }
        }

        val results = ordered(pkgs, collected)
        val allSuccess = results.all { it.success }
        if (allSuccess) {
            lastApplied = true
        }

        val failedCount = results.count { !it.success }
        val message = when {
            toFreeze.isEmpty() -> "所有应用都已经处于挂起状态，没有重复执行 suspend"
            failedCount == 0 -> "已冻结 ${toFreeze.size} 个应用"
            else -> "冻结完成：${toFreeze.size} 个中 $failedCount 个失败，详情见逐包结果"
        }
        Log.i(
            TAG,
            "冻结仲裁完成：目标=挂起，执行=${toFreeze.size}，失败=$failedCount，changed=${toFreeze.isNotEmpty()}"
        )
        return FreezeOutcome(
            target = true,
            changed = toFreeze.isNotEmpty(),
            results = results,
            message = message
        )
    }

    /** 解冻：先复核，已经解冻的包跳过；解冻不做保护名单过滤（恢复性操作）。 */
    private suspend fun unfreezeLocked(pkgs: List<String>): FreezeOutcome {
        val states = packages.querySuspended(pkgs)
        val toUnfreeze = pkgs.filter { states[it] != false }

        val collected = LinkedHashMap<String, PackageResult>()
        pkgs.forEach { pkg ->
            if (pkg !in toUnfreeze) {
                collected[pkg] = PackageResult.already(pkg, "已是解冻状态，未重复执行 unsuspend")
            }
        }
        if (toUnfreeze.isNotEmpty()) {
            packages.unsuspendAll(toUnfreeze).forEach { result ->
                collected[result.pkg] = result
            }
        }

        val results = ordered(pkgs, collected)
        val allSuccess = results.all { it.success }
        if (allSuccess) {
            lastApplied = false
        }

        val failedCount = results.count { !it.success }
        val message = when {
            toUnfreeze.isEmpty() -> "所有应用都已经处于解冻状态，没有重复执行 unsuspend"
            failedCount == 0 -> "已解冻 ${toUnfreeze.size} 个应用"
            else -> "解冻完成：${toUnfreeze.size} 个中 $failedCount 个失败，详情见逐包结果"
        }
        Log.i(
            TAG,
            "解冻仲裁完成：目标=解冻，执行=${toUnfreeze.size}，失败=$failedCount，changed=${toUnfreeze.isNotEmpty()}"
        )
        return FreezeOutcome(
            target = false,
            changed = toUnfreeze.isNotEmpty(),
            results = results,
            message = message
        )
    }

    /** [ensureUnsuspended] / [emergencyUnsuspend] 的共用实现（调用方已持有 mutex）。 */
    private suspend fun ensureUnsuspendedLocked(pkgs: List<String>): FreezeOutcome {
        if (pkgs.isEmpty()) {
            lastApplied = false
            return FreezeOutcome(
                target = false,
                changed = false,
                results = emptyList(),
                message = "解冻名单为空"
            )
        }

        val states = packages.querySuspended(pkgs)
        val toUnfreeze = pkgs.filter { states[it] != false }

        val collected = LinkedHashMap<String, PackageResult>()
        pkgs.forEach { pkg ->
            if (pkg !in toUnfreeze) {
                collected[pkg] = PackageResult.already(pkg, "已是解冻状态，无需操作")
            }
        }
        if (toUnfreeze.isNotEmpty()) {
            packages.unsuspendAll(toUnfreeze).forEach { result ->
                collected[result.pkg] = result
            }
        }

        val results = ordered(pkgs, collected)
        val allSuccess = results.all { it.success }
        // 解冻后真实状态是「未挂起」。即使自动策略此刻仍要求冻结，
        // 下一次 apply 也会因为目标 true 与 lastApplied false 不同而重新评估。
        lastApplied = if (allSuccess) false else null

        val failedCount = results.count { !it.success }
        val message = when {
            toUnfreeze.isEmpty() -> "所有应用都已经处于解冻状态"
            failedCount == 0 -> "已解冻 ${toUnfreeze.size} 个应用"
            else -> "解冻完成：${toUnfreeze.size} 个中 $failedCount 个失败，详情见逐包结果"
        }
        Log.i(
            TAG,
            "强制解冻完成：执行=${toUnfreeze.size}，失败=$failedCount，changed=${toUnfreeze.isNotEmpty()}"
        )
        return FreezeOutcome(
            target = false,
            changed = toUnfreeze.isNotEmpty(),
            results = results,
            message = message
        )
    }

    /**
     * 保护名单 = **当前默认硬保护名单**（本 App + 系统 UI + 当前桌面）+ 用户配置的 `protectedPackages`。
     *
     * 任务 90JK：桌面不写死，由 [defaultsProvider] 在每次冻结前现场解析；
     * 换桌面后不需要改配置，这条名单会自动包含新桌面。
     */
    private suspend fun protectedPackages(): Set<String> =
        mergeProtected(defaultsProvider(), protectedProvider())

    /** 按输入顺序把逐包结果排好；缺结果说明实现有 bug，也按失败显示，绝不静默。 */
    private fun ordered(
        pkgs: List<String>,
        collected: Map<String, PackageResult>
    ): List<PackageResult> = pkgs.map { pkg ->
        collected[pkg] ?: PackageResult.failed(pkg, "内部错误：没有拿到该包的执行结果")
    }

    companion object {
        /** 日志 tag：`adb logcat -s FreezeArbiter`。 */
        const val TAG: String = "FreezeArbiter"

        /** 进程内单例；界面转屏/重建后策略状态不丢。 */
        @Volatile
        private var instance: FreezeArbiter? = null

        /**
         * 取全进程共用的仲裁器。
         *
         * 保护名单每次动作时现读 [SettingsStore] 的内存 StateFlow（不碰磁盘），
         * 所以用户以后在设置页改保护名单能立刻生效。
         */
        fun get(context: Context): FreezeArbiter {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: FreezeArbiter(
                    packages = PackageRepo(context.applicationContext),
                    protectedProvider = {
                        SettingsStore.get(context).settings.value.protectedPackages
                    },
                    // 每次仲裁前现解析「当前默认桌面」，换桌面后保护名单自动跟着变
                    defaultsProvider = {
                        currentProtectedPackages(context)
                    }
                ).also { instance = it }
            }
        }
    }
}
