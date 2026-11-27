package com.mmmikuuu.desklink.mode

import com.mmmikuuu.desklink.core.LaunchMethod
import com.mmmikuuu.desklink.core.LaunchResult
import com.mmmikuuu.desklink.core.PackageOps
import com.mmmikuuu.desklink.core.PackageResult
import com.mmmikuuu.desklink.core.WakeState
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.DeskSetup
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.Protocol
import com.mmmikuuu.desklink.ui.shouldExitConsole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 状态机的 JVM 单测（任务 08）。
 *
 * 13 行表在真机上还要逐行复现（见 `docs/验收报告/08-报告.md`），
 * 但每一条的「前置 / 动作 / 结果」这里都先钉死一遍：
 * 假包操作、假设备动作、可控时钟，虚拟时间里跑完，不会碰真机、不会冻结任何应用。
 *
 * 覆盖点：
 * - 第 1 行 `ScreenOn`（含 120 秒冷却、开关 `autoShowPanelOnScreenOn`）；
 * - 第 2 / 3 行 `PowerOff`（开关开 / 关）；
 * - 第 4 / 5 行 `PowerOn`（开关开 / 关）与第 6 行 `BootCompleted`（只拉服务、不进桌搭）；
 * - 第 7 / 8 行 `WsDown`（DESK 才冻结、冻结后落 PANEL）/ `WsUp`（不清 autoFreeze）；
 * - 第 9 / 10 / 11 行 `WakeClicked` / `WakeSuccess`（两个分支）/ `WakeFailed`；
 * - 第 12 行 `ToggleManualFreeze`、第 13 行 `EnterDesk` / `EnterDesktop` / `OrientationChanged`；
 * - 外加：300ms 同类事件合并、单包失败不影响其余包、应急解冻。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ModeControllerTest {

    /** 每个用例创建的状态机作用域，结束后统一取消（不留后台协程）。 */
    private val scopesToCancel = mutableListOf<CoroutineScope>()

    /** 用例结束：取消所有状态机作用域，保证用例之间互不影响。 */
    @org.junit.After
    fun cleanUp() {
        scopesToCancel.forEach { it.cancel() }
        scopesToCancel.clear()
    }

    // ------------------------------------------------------------------
    // 假实现
    // ------------------------------------------------------------------

    /** 假的包操作：把每个动作按顺序记下来，方便断言「先启动后台、再启动前台」这类顺序要求。 */
    private class FakePackages : PackageOps {

        /** 当前处于挂起状态的包（假世界里的真相）。 */
        val suspended = linkedSetOf<String>()

        /** 包名 → 是否在运行；`null` 表示查不出来。 */
        val running = mutableMapOf<String, Boolean?>()

        /** 故意要失败的包（验证「单包失败不影响其余」）。 */
        var failPackages: Set<String> = emptySet()

        /** 解冻被调到时的回调：任务 90JD 用它断言「解冻阶段没有遮罩」。 */
        var onUnsuspend: (() -> Unit)? = null

        /** 冻结被调到时的回调：任务 90JD1 用它断言「冻结跑的时候遮罩还盖着」。 */
        var onSuspend: (() -> Unit)? = null

        /** 启动被调到时的回调：任务 90JD 用它断言「遮罩在 startActivity 之前就铺好了」。 */
        var onLaunch: ((String) -> Unit)? = null

        /** 按调用顺序记录的动作，例如 `suspend:a`、`launch:b`、`ps`。 */
        val calls = mutableListOf<String>()

        override suspend fun isSuspended(pkg: String): Boolean? = suspended.contains(pkg)

        override suspend fun querySuspended(pkgs: List<String>): Map<String, Boolean?> {
            calls += "query:${pkgs.joinToString(",")}"
            return pkgs.associateWith { suspended.contains(it) }
        }

        override suspend fun suspendAll(pkgs: List<String>): List<PackageResult> {
            onSuspend?.invoke()
            calls += pkgs.map { "suspend:$it" }
            return pkgs.map { pkg ->
                if (pkg in failPackages) {
                    PackageResult.failed(pkg, "测试：故意让这个包失败")
                } else {
                    suspended += pkg
                    PackageResult(pkg, success = true)
                }
            }
        }

        override suspend fun unsuspendAll(pkgs: List<String>): List<PackageResult> {
            onUnsuspend?.invoke()
            calls += pkgs.map { "unsuspend:$it" }
            return pkgs.map { pkg ->
                if (pkg in failPackages) {
                    PackageResult.failed(pkg, "测试：故意让这个包失败")
                } else {
                    suspended -= pkg
                    PackageResult(pkg, success = true)
                }
            }
        }

        override suspend fun launch(pkg: String): LaunchResult {
            onLaunch?.invoke(pkg)
            calls += "launch:$pkg"
            return if (pkg in failPackages) {
                LaunchResult(pkg, success = false, reason = "测试：启动失败")
            } else {
                LaunchResult(
                    pkg = pkg,
                    success = true,
                    method = LaunchMethod.RESOLVE_ACTIVITY,
                    component = "$pkg/.MainActivity"
                )
            }
        }

        override suspend fun queryRunning(pkgs: List<String>): Map<String, Boolean?> {
            calls += "ps"
            return pkgs.associateWith { running[it] }
        }
    }

    /** 假的设备动作：亮屏 / 熄屏 / 弹面板 / 引导，全部只记录不执行。 */
    private class FakeActions : ModeDeviceActions {

        val calls = mutableListOf<String>()

        /** 下一次弹面板走哪条路径（默认主路径成功）。 */
        var panelOutcome: PanelOutcome = PanelOutcome(PanelMethod.ACTIVITY, "测试：主路径成功")

        /**
         * 按顺序消费的面板结果队列（任务 90JD1 用）。
         *
         * 关机兜底要验「第 1 次失败 → 重试一次 → 通知 / 仍失败」，需要两次调用返回**不同**结果；
         * 队列非空时优先取队列，取空后回落到 [panelOutcome]。
         */
        val panelQueue: ArrayDeque<PanelOutcome> = ArrayDeque()

        /** 前 N 次 `showPanel()` 直接抛异常（模拟「拉起被系统拦 + 通知也发不出去」）。 */
        var panelThrows: Int = 0

        /** 亮的亮屏 / 熄屏命令是否成功。 */
        var screenOk: Boolean = true

        /** 回到桌面的命令是否成功（桌面模式冻结完成后会调它）。 */
        var homeOk: Boolean = true

        var guideShown: Int = 0

        /** 任务 90JL：内部时钟页当前是否「显示着」（假世界里的真相）。 */
        var clockShown: Boolean = false

        /** 任务 90JL：下一次 showClock() 是否要失败（验证失败也继续启动后台）。 */
        var clockShowFails: Boolean = false

        /**
         * 任务 90JL：时钟页两条动作的调用记录。
         *
         * 单独记一份而不是混进 [calls]：断言「离开桌搭时必须有时钟页收尾」时，
         * 要在暂停/冻结一堆调用里一眼看出收尾有没有发生。
         */
        val clockCalls = mutableListOf<String>()

        override suspend fun wakeScreen(): Boolean {
            calls += "wake"
            return screenOk
        }

        override suspend fun sleepScreen(): Boolean {
            calls += "sleep"
            return screenOk
        }

        override suspend fun goHome(): Boolean {
            calls += "home"
            return homeOk
        }

        override suspend fun showPanel(): PanelOutcome {
            calls += "panel"
            if (panelThrows > 0) {
                panelThrows -= 1
                throw IllegalStateException("测试：拉起面板时抛异常")
            }
            return panelQueue.removeFirstOrNull() ?: panelOutcome
        }

        override suspend fun showFullScreenIntentGuide() {
            calls += "guide"
            guideShown += 1
        }

        /** 任务 90JL：显示内部时钟页（只记录，不碰任何 Android 界面）。 */
        override suspend fun showClock(): Boolean {
            clockCalls += "show"
            if (clockShowFails) return false
            clockShown = true
            return true
        }

        /** 任务 90JL：收掉内部时钟页。 */
        override suspend fun hideClock() {
            clockCalls += "hide"
            clockShown = false
        }
    }

    /** 一台「假手机」：状态机 + 全部假依赖 + 可控时钟。 */
    private inner class Harness(scope: TestScope) {

        var settings: AppSettings = defaultSettings()

        var pcState: PcState = PcState.Offline

        var now: Long = 1_000_000L

        val packages = FakePackages()

        val actions = FakeActions()

        val arbiter = FreezeArbiter(packages, protectedProvider = { emptyList() })

        val wakeState = MutableStateFlow<WakeState>(WakeState.Idle)

        var wakeCalls: Int = 0

        /**
         * 状态机自己的作用域。
         *
         * 刻意**不挂在 `backgroundScope` 上**：`backgroundScope` 里的协程被标记成
         * 「后台工作」，`advanceUntilIdle()` 不会推进它们（实测：事件会一直卡在队列里）。
         * 这里用「独立 SupervisorJob + UnconfinedTestDispatcher（共用测试调度器）」：
         * - 虚拟时间仍然可控（delay 由测试调度器推进）；
         * - 投递事件时立即推进到第一个挂起点，测试不依赖线程调度；
         * - 每个用例结束后由 [cleanUp] 统一取消，不会把协程漏到下一个用例。
         */
        private val controllerScope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(scope.testScheduler)
        )

        val controller: ModeController

        init {
            scopesToCancel += controllerScope
            controller = ModeController(
                scope = controllerScope,
                arbiter = arbiter,
                packages = packages,
                settingsProvider = { settings },
                actions = actions,
                pcStateProvider = { pcState },
                wakeState = wakeState,
                startWake = { wakeCalls += 1 },
                clock = { now }
            )
        }
    }

    // ------------------------------------------------------------------
    // 第 1 行：ScreenOn
    // ------------------------------------------------------------------

    /** 电脑离线 + 冷却期外 → 弹面板，模式 PANEL。 */
    @Test
    fun row1_screenOn_pcOffline_showsPanel() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()

        assertEquals("必须真的调用一次弹面板", 1, h.actions.calls.count { it == "panel" })
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertEquals("ScreenOn", h.controller.state.value.lastEvent)
    }

    /** 电脑在线 → 按表不弹面板。 */
    @Test
    fun row1_screenOn_pcOnline_doesNothing() = runTest {
        val h = Harness(this)
        h.pcState = PcState.Online
        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()

        assertTrue("电脑在线时不该弹面板", h.actions.calls.none { it == "panel" })
    }

    /** 120 秒冷却：冷却期内第二次亮屏不弹，超过 120 秒才再弹。 */
    @Test
    fun row1_screenOn_cooldown120s() = runTest {
        val h = Harness(this)

        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()
        assertEquals(1, h.actions.calls.count { it == "panel" })

        // 1 秒后再亮屏：已过 300ms 合并窗口，但仍在 120 秒冷却里
        h.now += 1_000L
        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()
        assertEquals("冷却期内不能再弹面板", 1, h.actions.calls.count { it == "panel" })

        // 再等 120 秒（累计超过冷却期）
        h.now += Protocol.SCREEN_ON_COOLDOWN.inWholeMilliseconds
        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()
        assertEquals("冷却期过了必须再弹", 2, h.actions.calls.count { it == "panel" })
    }

    /** `autoShowPanelOnScreenOn=false` → 不启动面板（任务 08 第 5 条的开关要真的生效）。 */
    @Test
    fun row1_screenOn_switchOff_doesNothing() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(autoShowPanelOnScreenOn = false)
        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()

        assertTrue(h.actions.calls.none { it == "panel" })
    }

    /** 主界面被拦 → 走全屏通知兜底，模式仍然是 PANEL，且必须有日志（这里断言状态与调用）。 */
    @Test
    fun row1_screenOn_fullScreenNotificationFallback() = runTest {
        val h = Harness(this)
        h.actions.panelOutcome = PanelOutcome(
            PanelMethod.FULL_SCREEN_NOTIFICATION,
            "测试：后台启动被拦"
        )
        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()

        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertEquals(1, h.actions.calls.count { it == "panel" })
    }

    // ------------------------------------------------------------------
    // 第 2 / 3 行：PowerOff
    // ------------------------------------------------------------------

    /** 开关打开：冻结 + 面板 + 熄屏，模式回 PANEL。 */
    @Test
    fun row2_powerOff_switchOn_freezesAndSleeps() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertTrue("两个桌搭应用都要被挂起", h.packages.suspended.containsAll(DESK_PACKAGES))
        assertTrue("必须执行熄屏命令", h.actions.calls.contains("sleep"))
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** 开关关闭：什么都不做（模式保持、不冻结、不熄屏）。 */
    @Test
    fun row3_powerOff_switchOff_doesNothing() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(autoExitDeskOnShutdown = false)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        val modeBefore = h.controller.state.value.uiMode
        val suspendedBefore = h.packages.suspended.toSet()

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals("模式不能变", modeBefore, h.controller.state.value.uiMode)
        assertEquals("一个包都不许冻", suspendedBefore, h.packages.suspended.toSet())
        assertFalse("不许熄屏", h.actions.calls.contains("sleep"))
    }

    // ------------------------------------------------------------------
    // 任务 90JD1：关机落点与三条兜底
    // ------------------------------------------------------------------

    /**
     * 兜底顺序第 1 步：第一次拉面板失败（FAILED）→ **重试一次**成功后照常熄屏。
     *
     * 现场：HyperOS 拦后台启动 Activity 时是「静默失败」，`showPanel()` 内部等 1.2 秒
     * 才发现主界面没到前台；紧接着第二次往往就能成（第一次拉起把进程顶到前台了）。
     */
    @Test
    fun powerOff_firstPanelFailed_retriesOnceThenSleeps() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.actions.panelQueue.addLast(PanelOutcome(PanelMethod.FAILED, "测试：第一次被拦"))
        h.actions.panelQueue.addLast(PanelOutcome(PanelMethod.ACTIVITY, "测试：重试成功"))

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals("必须调两次 showPanel（第 1 次 + 重试一次）", 2, h.actions.calls.count { it == "panel" })
        assertTrue("重试成功后照常熄屏", h.actions.calls.contains("sleep"))
        assertEquals("落点必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /**
     * 兜底顺序第 2 步：两次都不成 ACTIVITY，但**全屏 Intent 通知**发出去了 → 仍算「已唤起」，熄屏。
     *
     * 为什么这里允许熄屏：通知已经在通知栏 / 锁屏上，息屏后点一下就是面板；
     * 而「不熄屏」只留给「通知也发不出去」那种彻底失败。
     */
    @Test
    fun powerOff_fullScreenNotificationCountsAsShown() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.actions.panelQueue.addLast(PanelOutcome(PanelMethod.FAILED, "测试：第一次被拦"))
        h.actions.panelQueue.addLast(
            PanelOutcome(PanelMethod.FULL_SCREEN_NOTIFICATION, "测试：已发全屏通知")
        )

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals(2, h.actions.calls.count { it == "panel" })
        assertTrue("通知已发出 → 可以熄屏", h.actions.calls.contains("sleep"))
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /**
     * 兜底顺序第 3 步：两次都失败（含抛异常）→ **不熄屏**，模式仍是 PANEL，且必须留中文提示。
     *
     * 这是「关机落到桌面」的正面防线：屏幕不黑，用户能直接看到「面板没起来」。
     */
    @Test
    fun powerOff_allPanelAttemptsFailed_keepsScreenOnAndStaysPanel() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.actions.panelQueue.addLast(PanelOutcome(PanelMethod.FAILED, "测试：第一次被拦"))
        h.actions.panelQueue.addLast(PanelOutcome(PanelMethod.FAILED, "测试：重试也被拦"))

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals("必须真的重试过一次", 2, h.actions.calls.count { it == "panel" })
        assertFalse("彻底失败时**不许**熄屏", h.actions.calls.contains("sleep"))
        assertEquals("结束状态必须是 PANEL", UiMode.PANEL, h.controller.state.value.uiMode)
        val message = h.controller.state.value.message.orEmpty()
        assertTrue("必须给用户一句中文说明，实际=$message", message.contains("取消熄屏"))
    }

    /** 抛异常也走同一条兜底链（不许把异常吞掉当成功）。 */
    @Test
    fun powerOff_panelThrows_retriesAndDoesNotSleep() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.actions.panelThrows = 2

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals("抛异常也要重试一次", 2, h.actions.calls.count { it == "panel" })
        assertFalse("两次都抛异常 → 不熄屏", h.actions.calls.contains("sleep"))
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /**
     * 关机**不再自己铺遮罩**：`PowerOff` 不在开闸表里，它复用 `ReturnToConsole` 的那张。
     *
     * 2026-11-24 返工（使用者要求「关机回主面板的对应操作改为直接复用桌面模式、桌搭模式对应的
     * 返回主面板操作」）：如果两条事件都铺，会出现「PowerOff 一张 + ReturnToConsole 一张」打架。
     */
    @Test
    fun powerOff_isNotItsOwnTransition_butReusesReturnToConsole() = runTest {
        val h = Harness(this)
        assertFalse("PowerOff 本身不铺遮罩（由它投递的 ReturnToConsole 负责）", ModeTransitionGate.shouldTransition(ModeEvent.PowerOff))
        assertNull("PowerOff 本身没有转场目标", ModeTransitionGate.targetOf(ModeEvent.PowerOff))
        assertTrue(ModeTransitionGate.shouldTransition(ModeEvent.ReturnToConsole))

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        // 冻结执行的那一刻，遮罩必须已经是「正在回到主面板」那张（目标 CONSOLE）
        var maskTargetDuringFreeze: ModeTransitionTarget? = null
        h.packages.onSuspend = { maskTargetDuringFreeze = h.controller.transition.value?.target }
        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals(
            "关机复用的就是「回到主面板」那张遮罩",
            ModeTransitionTarget.CONSOLE,
            maskTargetDuringFreeze
        )
        assertEquals(
            "最后处理的事件必须是 ReturnToConsole（证明是复用它，不是另写一套）",
            "ReturnToConsole",
            h.controller.state.value.lastEvent
        )
        assertEquals("落点仍然必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
    }

    // ------------------------------------------------------------------
    // 任务 90JD1：桌面 → 面板「先铺遮罩、后开面板」
    // ------------------------------------------------------------------

    /**
     * `ReturnToConsole` 的顺序：**信号先发出**（遮罩先铺），动作（冻结）在后；
     * 动作跑完才发「转场结束」。
     *
     * 为什么这么测：真正 addView 的窗口在 `CoreService`（JVM 单测里不存在），
     * 状态机能保证的是「信号在动作之前」——这正是「先铺后现」在状态机这一侧的全部要求；
     * 窗口侧另由 `CoreService` 的「面板窗口 HAS_DRAWN 才收」保证（真机日志取证）。
     */
    @Test
    fun returnToConsole_maskSignalPrecedesFreezeAction() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.ReturnToConsole)

        // dispatch 刚返回：信号已经在，动作还没开始（事件还排在队列里）
        val token = h.controller.transition.value
        assertNotNull("遮罩信号必须在动作之前就发出去", token)
        assertEquals(ModeTransitionTarget.CONSOLE, token!!.target)
        assertEquals("等主面板到前台（+ 窗口首帧）", ModeTransitionWait.FOREGROUND, token.wait)
        assertTrue(
            "此刻还没有任何冻结动作（动作还排在队列里）",
            h.packages.calls.none { it.startsWith("suspend:") }
        )

        advanceUntilIdle()
        assertTrue("动作必须真的执行了冻结", h.packages.suspended.containsAll(DESK_PACKAGES))
        assertNull("动作完成后才发「转场结束」", h.controller.transition.value)
        assertEquals("落点：主面板", UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /**
     * 「先铺后现」的另一半：**冻结正在跑的时候**，遮罩信号必须仍然在（不许提前收）。
     *
     * 测法：在假包操作的 `suspendAll` 里读一次 `transition.value` —— 那一刻正是真机上
     * 「动作已开始、还没结束」的现场。
     */
    @Test
    fun returnToConsole_maskStillUpWhileFreezeRunning() = runTest {
        val h = Harness(this)
        var during: ModeTransition? = null
        var sawNull = false
        h.packages.onSuspend = {
            during = h.controller.transition.value
            if (during == null) sawNull = true
        }

        h.controller.dispatch(ModeEvent.ReturnToConsole)
        advanceUntilIdle()

        assertNotNull("冻结期间的观察点必须被调到（否则本用例没测到东西）", during)
        assertFalse("冻结跑的时候遮罩不许已经收掉", sawNull)
        assertEquals(ModeTransitionTarget.CONSOLE, during!!.target)
        assertNull("冻结结束后才收", h.controller.transition.value)
    }

    // ------------------------------------------------------------------
    // 第 4 / 5 / 6 行：PowerOn / BootCompleted
    // ------------------------------------------------------------------

    /** 开关打开：解冻 + 进桌搭（前台 → 后台 → 前台再置顶）+ 亮屏。 */
    @Test
    fun row4_powerOn_switchOn_entersDesk() = runTest {
        val h = Harness(this)
        // 先造成「被冻结」的既成事实
        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()
        assertTrue(h.packages.suspended.containsAll(DESK_PACKAGES))
        h.packages.calls.clear()
        // 任务 90JL：上面那次进桌面模式已经收过一次时钟页（hide），这里清掉再数
        h.actions.clockCalls.clear()

        h.controller.dispatch(ModeEvent.PowerOn)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("必须解冻", h.packages.suspended.isEmpty())
        // 任务 90JL：前台不再 am start 第三方翻页时钟，改由内部时钟页承担。
        // 所以这里只剩「启动后台 Live2D」一次 launch；时钟页看 clockCalls。
        assertEquals(
            "前台改由内部时钟页承担后，桌搭动作里只该启动后台应用",
            listOf("launch:$LIVE2D"),
            h.packages.calls.filter { it.startsWith("launch:") }
        )
        assertEquals(
            "时钟页要先起一次、后台起来后再置顶一次（两次都是 showClock）",
            listOf("show", "show"),
            h.actions.clockCalls
        )
        assertTrue("时钟页最终必须是显示状态", h.actions.clockShown)
        assertTrue("桌搭动作之后要亮屏", h.actions.calls.contains("wake"))
        assertFalse("autoFreeze 必须被 power.on 清掉", h.arbiter.autoFreeze.value)
    }

    /** 开关关闭：只清冻结标记 + 亮屏，不进桌搭（模式不变、不启动任何应用）。 */
    @Test
    fun row5_powerOn_switchOff_onlyWakesScreen() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(autoEnterDeskOnBoot = false)
        h.packages.suspended += DESK_PACKAGES
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.PowerOn)
        advanceUntilIdle()

        assertEquals("模式不变（初始就是 PANEL）", UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("不许启动任何应用", h.packages.calls.none { it.startsWith("launch:") })
        assertTrue("必须亮屏", h.actions.calls.contains("wake"))
    }

    /** BootCompleted 只拉服务、不进桌搭（2026-11-18 按使用者拍板改）。 */
    @Test
    fun row6_bootCompleted_doesNotEnterDesk() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.BootCompleted)
        advanceUntilIdle()

        assertEquals("手机启动不进桌搭", UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("不许启动任何桌搭应用", h.packages.calls.none { it.startsWith("launch:") })
        assertFalse("不许亮屏（亮屏属于 power.on）", h.actions.calls.contains("wake"))
    }

    // ------------------------------------------------------------------
    // 第 7 / 8 行：WsDown / WsUp
    // ------------------------------------------------------------------

    /** DESK 下断链：自动冻结照旧，但落点是 PANEL（2026-11-19 修订）。 */
    @Test
    fun row7_wsDown_fromDesk_freezes() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals("断连落点必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue(h.arbiter.autoFreeze.value)
        assertTrue(h.packages.suspended.containsAll(DESK_PACKAGES))
        assertFalse("断链不该熄屏", h.actions.calls.contains("sleep"))
    }

    /**
     * 断连后两个桌搭包必须仍然真的被冻结（对应真机 `dumpsys package ... | grep suspended` 的 `true`）。
     *
     * 落点改成 PANEL 只改「停在哪」，冻结链路一步都没少：前台时钟与后台 Live2D
     * 都必须挂起，否则「回主面板」会把桌搭应用留在前台，等于没冻结。
     */
    @Test
    fun row7_wsDown_fromDesk_twoPackagesStaySuspended() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals("断连落点必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
        assertEquals(
            "两个桌搭包的 suspended 都必须是 true",
            mapOf(CLOCK to true, LIVE2D to true),
            h.packages.querySuspended(listOf(CLOCK, LIVE2D))
        )
    }

    /** 恢复后仍按 PowerOn 解冻：断链停在 PANEL 不影响既有的 power.on → 解冻 → 桌搭链路。 */
    @Test
    fun row7_wsDown_thenPowerOn_unfreezes() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("断连后两个包都挂着", h.packages.suspended.containsAll(DESK_PACKAGES))

        h.controller.dispatch(ModeEvent.PowerOn)
        advanceUntilIdle()

        assertEquals("恢复后仍按 PowerOn 进桌搭", UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("PowerOn 必须把两个包都解冻", h.packages.suspended.isEmpty())
        assertFalse("PowerOn 必须清掉 autoFreeze", h.arbiter.autoFreeze.value)
    }

    /** 面板模式下断链：只置 autoFreeze 标记，不执行冻结（表里写的是「若 DESK 则冻结」）。 */
    @Test
    fun row7_wsDown_fromPanel_marksOnly() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertTrue(h.arbiter.autoFreeze.value)
        assertTrue("面板模式下不执行冻结", h.packages.suspended.isEmpty())
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** WsUp 不清 autoFreeze、不改模式（清除只能由 power.on）。 */
    @Test
    fun row8_wsUp_doesNotClearAutoFreeze() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)

        h.controller.dispatch(ModeEvent.WsUp)
        advanceUntilIdle()

        assertTrue("WsUp 不许清 autoFreeze", h.arbiter.autoFreeze.value)
        assertEquals("WsUp 不许改模式（断连后的落点保持 PANEL）", UiMode.PANEL, h.controller.state.value.uiMode)
    }

    // ------------------------------------------------------------------
    // 第 9 / 10 / 11 行：WakeClicked / WakeSuccess / WakeFailed
    // ------------------------------------------------------------------

    /** 没配置 PC 地址时点「开机」：不发包，给出中文说明。 */
    @Test
    fun row9_wakeClicked_withoutConfig_doesNotSend() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(pcHost = "", wolMac = "")
        h.controller.dispatch(ModeEvent.WakeClicked)
        advanceUntilIdle()

        assertEquals(0, h.wakeCalls)
        assertNotNull("必须给一句中文说明", h.controller.state.value.message)
    }

    /** 配置齐全时点「开机」：交给 WakeController，UiMode 不变。 */
    @Test
    fun row9_wakeClicked_withConfig_startsWake() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.WakeClicked)
        advanceUntilIdle()

        assertEquals(1, h.wakeCalls)
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** 唤醒成功 + enterDeskAfterManualWake=true → DESK。 */
    @Test
    fun row10_wakeSuccess_switchTrue_entersDesk() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.WakeSuccess)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("内部时钟页必须被拉起", h.actions.clockCalls.contains("show"))
        assertTrue("后台 Live2D 照常启动", h.packages.calls.contains("launch:$LIVE2D"))
    }

    /** 唤醒成功 + enterDeskAfterManualWake=false → DESKTOP（冻结，不启动）。 */
    @Test
    fun row10_wakeSuccess_switchFalse_entersDesktop() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(enterDeskAfterManualWake = false)
        h.controller.dispatch(ModeEvent.WakeSuccess)
        advanceUntilIdle()

        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertTrue(h.packages.suspended.containsAll(DESK_PACKAGES))
        assertTrue("桌面模式不启动应用", h.packages.calls.none { it.startsWith("launch:") })
    }

    /** 唤醒失败：模式不变。 */
    @Test
    fun row11_wakeFailed_keepsMode() = runTest {
        val h = Harness(this)
        h.wakeState.value = WakeState.Failed("测试：MAC 不合法")
        h.controller.dispatch(ModeEvent.WakeFailed)
        advanceUntilIdle()

        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue(h.controller.state.value.message.orEmpty().contains("唤醒失败"))
    }

    // ------------------------------------------------------------------
    // 第 12 / 13 行：ToggleManualFreeze / EnterDesk / EnterDesktop / OrientationChanged
    // ------------------------------------------------------------------

    /** 手动冻结开关取反：先 DESKTOP，再 DESK。 */
    @Test
    fun row12_toggleManualFreeze_roundTrip() = runTest {
        val h = Harness(this)

        h.controller.dispatch(ModeEvent.ToggleManualFreeze)
        advanceUntilIdle()
        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertTrue(h.arbiter.manualFreeze.value)

        // 隔开 300ms 以上再点第二次，否则会被「同类事件合并」直接丢掉
        h.now += 500L
        h.controller.dispatch(ModeEvent.ToggleManualFreeze)
        advanceUntilIdle()
        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertFalse(h.arbiter.manualFreeze.value)
    }

    /** 桌搭模式：解冻 → 等 1 秒 → 先启动前台、再启动后台；已在运行的后台跳过启动。 */
    @Test
    fun row13_enterDesk_runningBackgroundIsSkipped() = runTest {
        val h = Harness(this)
        h.packages.suspended += DESK_PACKAGES
        h.packages.running[LIVE2D] = true
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertEquals(
            "后台进程还在运行 → 只解冻，不再 am start；前台是内部时钟页，不起任何第三方应用",
            emptyList<String>(),
            h.packages.calls.filter { it.startsWith("launch:") }
        )
        assertEquals(
            "时钟页仍然要起一次 + 置顶一次",
            listOf("show", "show"),
            h.actions.clockCalls
        )
        val steps = h.controller.state.value.steps
        assertTrue(
            "界面必须能看到「跳过启动」这一行",
            steps.any { it.pkg == LIVE2D && it.kind == ModeStepKind.SKIP_LAUNCH }
        )
        // 桌搭模式由桌搭应用自己到前台，不需要按 Home
        assertTrue("桌搭模式不该回桌面", h.actions.calls.none { it == "home" })
    }

    /** 桌面模式：manual=true + suspend 全部。 */
    @Test
    fun row13_enterDesktop_freezesAll() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()

        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertTrue(h.packages.suspended.containsAll(DESK_PACKAGES))
        assertTrue(h.arbiter.manualFreeze.value)
        // 桌面模式的最后一步是「打开桌面」：冻结完必须回到系统桌面，否则用户会以为点了没反应
        assertEquals(listOf("home"), h.actions.calls.filter { it == "home" })
    }

    /**
     * 悬浮面板「回到主面板」：冻结桌搭应用 + 切回面板模式，且**不按 Home**
     * （紧接着由悬浮面板自己拉起 MainActivity）。
     */
    @Test
    fun returnToConsole_freezesAndSwitchesToPanel() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        assertTrue("前提：桌搭模式下应用是解冻的", h.packages.suspended.isEmpty())
        h.packages.calls.clear()
        h.actions.calls.clear()

        h.controller.dispatch(ModeEvent.ReturnToConsole)
        advanceUntilIdle()

        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("回控制台必须冻结桌搭应用", h.packages.suspended.containsAll(DESK_PACKAGES))
        assertTrue("回控制台不按 Home（主面板由悬浮面板自己拉起）", h.actions.calls.none { it == "home" })
    }

    /** 单包失败不影响其余包：故意让一个包失败，其余仍然成功。 */
    @Test
    fun row13_enterDesktop_singleFailureDoesNotBlockOthers() = runTest {
        val h = Harness(this)
        h.packages.failPackages = setOf("com.test.bad")

        h.controller.dispatch(ModeEvent.EnterDesktop, listOf("com.test.bad"))
        advanceUntilIdle()

        val steps = h.controller.state.value.steps
        assertTrue("失败的那个包必须出现在结果里", steps.any { it.pkg == "com.test.bad" && !it.success })
        assertTrue("其余包仍然成功", steps.filter { it.pkg != "com.test.bad" }.all { it.success })
        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
    }

    /** 转屏不改模式。 */
    @Test
    fun row13_orientationChanged_keepsMode() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.OrientationChanged)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
    }

    // ------------------------------------------------------------------
    // 任务 90A：两条入口都要走到「控制台收尾」
    // ------------------------------------------------------------------

    /**
     * 入口一：主面板点「桌面模式」。
     *
     * 状态机把模式送出 PANEL，唯一的收尾判据 [shouldExitConsole] 必须成真，
     * 控制台才会从最近任务里消失（判据本身在 ui/ConsoleExitTest 里另有四条）。
     */
    @Test
    fun consoleExit_mainPanelDesktop_leavesPanel() = runTest {
        val h = Harness(this)
        val before = h.controller.state.value.uiMode
        assertEquals("前提：控制台起点是 PANEL", UiMode.PANEL, before)

        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()

        val after = h.controller.state.value.uiMode
        assertEquals(UiMode.DESKTOP, after)
        assertTrue("主面板进桌面模式后必须收尾", shouldExitConsole(before, after))
    }

    /** 入口一（另一个按钮）：主面板点「桌搭模式」同样要把控制台收掉。 */
    @Test
    fun consoleExit_mainPanelDesk_leavesPanel() = runTest {
        val h = Harness(this)
        val before = h.controller.state.value.uiMode

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        val after = h.controller.state.value.uiMode
        assertEquals(UiMode.DESK, after)
        assertTrue("主面板进桌搭模式后必须收尾", shouldExitConsole(before, after))
    }

    /**
     * 入口二：悬浮面板的「桌面 / 桌搭切换」（ToggleManualFreeze）。
     *
     * 悬浮面板碰不到 MainActivity，它只投这一条事件；控制台能收掉靠的就是
     * 「模式离开 PANEL」这条状态判据 —— 所以两条入口最终落在同一个收尾点上。
     */
    @Test
    fun consoleExit_floatingPanelToggle_leavesPanel() = runTest {
        val h = Harness(this)
        val before = h.controller.state.value.uiMode

        h.controller.dispatch(ModeEvent.ToggleManualFreeze)
        advanceUntilIdle()

        val after = h.controller.state.value.uiMode
        assertEquals("面板里点切换 → 进桌面模式", UiMode.DESKTOP, after)
        assertTrue("悬浮面板进模式后同样必须收尾", shouldExitConsole(before, after))
    }

    /** 反例：悬浮面板「回到主面板」把模式变回 PANEL —— 控制台当然要在，不许收尾。 */
    @Test
    fun consoleExit_returnToConsole_keepsConsole() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        val before = h.controller.state.value.uiMode
        assertEquals(UiMode.DESK, before)

        h.controller.dispatch(ModeEvent.ReturnToConsole)
        advanceUntilIdle()

        val after = h.controller.state.value.uiMode
        assertEquals(UiMode.PANEL, after)
        assertFalse("回到面板不许收尾", shouldExitConsole(before, after))
    }

    // ------------------------------------------------------------------
    // 横切：300ms 合并、应急解冻
    // ------------------------------------------------------------------

    /** 同类事件 300ms 内合并：只处理第一条。 */
    @Test
    fun dispatch_mergesSameEventWithin300ms() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.ScreenOn)
        h.controller.dispatch(ModeEvent.ScreenOn)
        h.controller.dispatch(ModeEvent.ScreenOn)
        advanceUntilIdle()

        assertEquals("300ms 内同类事件只能处理一次", 1, h.actions.calls.count { it == "panel" })
    }

    /** 应急解冻：打断动作、清自动/手动标记、无条件解冻，模式回 PANEL。 */
    @Test
    fun emergencyUnsuspend_unfreezesAndResetsMode() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()
        assertTrue(h.packages.suspended.containsAll(DESK_PACKAGES))

        h.controller.emergencyUnsuspend()
        advanceUntilIdle()

        assertTrue("应急解冻后一个包都不能挂着", h.packages.suspended.isEmpty())
        assertFalse(h.arbiter.autoFreeze.value)
        assertFalse(h.arbiter.manualFreeze.value)
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** 开机链路的终态会被桥接成事件：Ready → WakeSuccess → DESK。 */
    @Test
    fun wakeBridge_readyTriggersWakeSuccess() = runTest {
        val h = Harness(this)
        h.controller.start()
        advanceUntilIdle()

        h.wakeState.value = WakeState.Ready(skipped = false)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertEquals("WakeSuccess", h.controller.state.value.lastEvent)
    }

    // ------------------------------------------------------------------
    // 任务 90I：转场门
    // ------------------------------------------------------------------

    /**
     * 只有用户主动切模式的事件（+ 关机）触发转场；自动冻结等 10 条一律不触发。
     *
     * 2026-11-24（任务 90JD1）：开闸表新增 `PowerOff` —— 关机那条路径也要盖住，
     * 否则「冻结 → 回主面板 → 熄屏」这 1.5–3 秒是裸的（使用者反馈「关机时同样断开」）。
     */
    @Test
    fun transitionGate_onlyThreeUserModeEventsTrigger() {
        val all = listOf(
            ModeEvent.ScreenOn,
            ModeEvent.PowerOn,
            ModeEvent.PowerOff,
            ModeEvent.WsDown,
            ModeEvent.WsUp,
            ModeEvent.WakeClicked,
            ModeEvent.WakeSuccess,
            ModeEvent.WakeFailed,
            ModeEvent.ToggleManualFreeze,
            ModeEvent.EnterDesk,
            ModeEvent.EnterDesktop,
            ModeEvent.ReturnToConsole,
            ModeEvent.BootCompleted,
            ModeEvent.OrientationChanged
        )
        val triggered = all.filter { ModeTransitionGate.shouldTransition(it) }
        assertEquals(
            "14 个事件里只能有 EnterDesk / EnterDesktop / ReturnToConsole / ToggleManualFreeze 触发转场" +
                "（ToggleManualFreeze 是 2026-11-24 使用者要求补的；PowerOff 不在这里 —— 它复用 ReturnToConsole，见 90JD1 返工）",
            setOf(
                ModeEvent.EnterDesk,
                ModeEvent.EnterDesktop,
                ModeEvent.ReturnToConsole,
                ModeEvent.ToggleManualFreeze
            ),
            triggered.toSet()
        )
        assertFalse("WsDown 自动冻结不许铺遮罩", ModeTransitionGate.shouldTransition(ModeEvent.WsDown))
        assertFalse("PowerOff 不自己铺遮罩（复用 ReturnToConsole）", ModeTransitionGate.shouldTransition(ModeEvent.PowerOff))
        assertEquals(ModeTransitionTarget.LAUNCHER, ModeTransitionGate.targetOf(ModeEvent.EnterDesktop))
        assertEquals(ModeTransitionTarget.DESK_FOREGROUND, ModeTransitionGate.targetOf(ModeEvent.EnterDesk))
        assertEquals(ModeTransitionTarget.CONSOLE, ModeTransitionGate.targetOf(ModeEvent.ReturnToConsole))
        assertNull(ModeTransitionGate.targetOf(ModeEvent.WsDown))

        // 悬浮面板的切换：当前冻着 → 这次解冻进桌搭（等首帧）；当前没冻 → 这次冻结回桌面（等到前台）
        assertEquals(
            ModeTransitionTarget.DESK_FOREGROUND,
            ModeTransitionGate.targetFor(ModeEvent.ToggleManualFreeze, shouldFreeze = true)
        )
        assertEquals(
            ModeTransitionWait.FIRST_FRAME,
            ModeTransitionGate.waitFor(ModeTransitionTarget.DESK_FOREGROUND)
        )
        assertEquals(
            ModeTransitionTarget.LAUNCHER,
            ModeTransitionGate.targetFor(ModeEvent.ToggleManualFreeze, shouldFreeze = false)
        )
        assertEquals(
            ModeTransitionWait.FOREGROUND,
            ModeTransitionGate.waitFor(ModeTransitionTarget.LAUNCHER)
        )
    }

    /** 遮罩没有确认之前，原动作一步都不许走；确认后才按桌面模式执行。 */
    @Test
    fun transitionGate_waitsForOverlayAck_beforeAction() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesktop)

        val token = h.controller.transition.value
        assertNotNull("dispatch 之后必须立刻有转场信号", token)
        assertEquals(ModeTransitionTarget.LAUNCHER, token!!.target)
        assertTrue("遮罩未确认前不许按 Home", h.actions.calls.none { it == "home" })
        assertTrue("遮罩未确认前一个包都不许冻", h.packages.suspended.isEmpty())

        h.controller.notifyTransitionReady(token!!.id, true)
        advanceUntilIdle()

        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertEquals(listOf("home"), h.actions.calls.filter { it == "home" })
        assertTrue(h.packages.suspended.containsAll(DESK_PACKAGES))
        assertNull("动作完成后转场信号必须归 null", h.controller.transition.value)
    }

    /** 没有 CoreService 回执时，500ms 后必须自己放行，不能把状态机卡死。 */
    @Test
    fun transitionGate_ackTimeout_doesNotBlockForever() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesktop)
        // 2026-11-24：上一条提交（0a48d5a）把回执超时从 500ms 放宽到 1200ms（root 守卫要 0.4–1.3 秒），
        // 但漏改了这条断言，基线因此一直是红的；本卡顺手修正（已写进 90JD1 报告 §六）。
        assertEquals(1200L, ModeTransitionGate.ACK_TIMEOUT_MS)

        // 不调 notifyTransitionReady：直接让虚拟时间跑到超时
        advanceUntilIdle()

        assertEquals("超时后动作仍要执行", UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertNull(h.controller.transition.value)
    }

    /** 转场期间再来一个模式事件：明确选择「忽略」，不能排队造成连跳两下。 */
    @Test
    fun transitionGate_ignoresSecondModeEventWhileActive() = runTest {
        val h = Harness(this)
        // 任务 90JD：EnterDesk 改成「启动前才铺」，dispatch 时不再有信号；
        // 这条用例验的是「转场进行中再来一个模式事件」，所以用段一的 EnterDesktop 当第一个。
        h.controller.dispatch(ModeEvent.EnterDesktop)
        val first = h.controller.transition.value
        assertNotNull(first)

        h.controller.dispatch(ModeEvent.EnterDesk)
        assertEquals("第二次模式事件必须被忽略，票据不能被替换", first, h.controller.transition.value)

        h.controller.notifyTransitionReady(first!!.id, true)
        advanceUntilIdle()

        assertEquals("只有第一次的桌面模式生效", UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertTrue("第二次的桌搭模式一步都不许走", h.packages.calls.none { it.startsWith("launch:") })
        assertFalse("第二次的桌搭模式不许清掉手动冻结标记", !h.arbiter.manualFreeze.value)
    }

    /** 自动冻结（WsDown）不触发转场：信号始终是 null。 */
    @Test
    fun transitionGate_autoFreezeDoesNotStartTransition() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.WsDown)
        assertNull("WsDown 入队时不许有转场信号", h.controller.transition.value)

        advanceUntilIdle()
        assertNull(h.controller.transition.value)
    }

    /** 回主面板也走转场，目标是 DeskLink 自己的包（MainActivity）。 */
    @Test
    fun transitionGate_returnToConsoleTargetsConsole() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.ReturnToConsole)

        val token = h.controller.transition.value
        assertNotNull(token)
        assertEquals(ModeTransitionTarget.CONSOLE, token!!.target)

        h.controller.notifyTransitionReady(token!!.id, true)
        advanceUntilIdle()

        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("回主面板仍然要先冻结桌搭应用", h.packages.suspended.containsAll(DESK_PACKAGES))
        assertTrue("回主面板不按 Home", h.actions.calls.none { it == "home" })
    }
    // ------------------------------------------------------------------
    // 任务 90JD（2026-11-23 真机反馈后修订）：三条事件都「点击即铺」，区别只在收的判据
    // ------------------------------------------------------------------

    /**
     * EnterDesk：遮罩必须在 **dispatch 那一帧**就铺开，并且在解冻、启动的每一步都还在。
     *
     * 为什么改成这样（真机反馈）：旧版「解冻阶段不铺」在主面板关闭后会让屏幕回到系统桌面，
     * 那一下是裸的；新版从用户点下去就盖住，**解冻 → 等待 → 启动**全程都有遮罩，
     * 收的时候才去等「首帧 + 动作完成」。
     */
    @Test
    fun enterDesk_masksFromDispatch_throughUnfreezeAndLaunch() = runTest {
        val h = Harness(this)
        // 先造成「两个桌搭包真的被冻结」的既成事实，ensureUnsuspended 才会真的执行 unsuspend
        h.packages.suspended += DESK_PACKAGES
        val atUnfreeze = mutableListOf<ModeTransition?>()
        val atLaunch = mutableListOf<ModeTransition?>()
        h.packages.onUnsuspend = { atUnfreeze += h.controller.transition.value }
        h.packages.onLaunch = { atLaunch += h.controller.transition.value }

        h.controller.dispatch(ModeEvent.EnterDesk)
        val atDispatch = h.controller.transition.value
        assertNotNull("EnterDesk 必须在 dispatch 这一帧就发遮罩信号", atDispatch)
        assertEquals("EnterDesk 的收的判据是「首帧」", ModeTransitionWait.FIRST_FRAME, atDispatch!!.wait)
        assertEquals("遮罩等的目标是桌搭前台", ModeTransitionTarget.DESK_FOREGROUND, atDispatch.target)

        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("解冻必须真的被调用过", atUnfreeze.isNotEmpty())
        assertTrue("解冻那一刻遮罩必须已经挂着", atUnfreeze.all { it?.eventName == "EnterDesk" })
        assertTrue("启动必须真的被调用过", atLaunch.isNotEmpty())
        assertTrue("启动那一刻遮罩必须还挂着", atLaunch.all { it != null })
    }

    /** 段二：解冻完成后、启动前才铺 —— 顺序上「解冻调用」必须早于「启动调用」。 */
    @Test
    fun segmentTwo_enterDesk_unfreezeHappensBeforeLaunch() = runTest {
        val h = Harness(this)
        h.packages.suspended += DESK_PACKAGES
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        val firstUnfreeze = h.packages.calls.indexOfFirst { it.startsWith("unsuspend:") }
        val firstLaunch = h.packages.calls.indexOfFirst { it.startsWith("launch:") }
        assertTrue("必须真的解冻过", firstUnfreeze >= 0)
        assertTrue("必须真的启动过", firstLaunch >= 0)
        assertTrue(
            "解冻与启动的顺序不许改回（90C：先解冻、等 1s、再启动）",
            firstUnfreeze < firstLaunch
        )
    }

    /** 配置里一个桌搭应用都没有时：遮罩照铺，动作瞬间结束，由「动作完成但目标没来」的宽限收掉。 */
    @Test
    fun enterDesk_withoutApps_stillMasksThenFinishes() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(deskSetup = DeskSetup(foregroundApp = null, backgroundApps = emptyList()))
        h.controller.dispatch(ModeEvent.EnterDesk)
        assertNotNull("点下去就要有遮罩（否则用户看到的是面板凭空消失）", h.controller.transition.value)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertNull("动作结束后信号必须归 null，遮罩由 CoreService 按宽限收掉", h.controller.transition.value)
    }

    /** 段一：EnterDesktop 仍然是「动作前铺」——dispatch 一返回信号就得在。 */
    @Test
    fun segmentOne_enterDesktop_stillEmitsBeforeAction() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesktop)

        val token = h.controller.transition.value
        assertNotNull("段一必须动作前铺遮罩", token)
        assertEquals("进桌面的收的判据是「到前台」", ModeTransitionWait.FOREGROUND, token!!.wait)
        assertEquals(ModeTransitionTarget.LAUNCHER, token.target)

        h.controller.notifyTransitionReady(token.id, true)
        advanceUntilIdle()
        assertNull("动作完成后信号必须归 null", h.controller.transition.value)
    }

    /** 段一：ReturnToConsole 同样保持「动作前铺」。 */
    @Test
    fun segmentOne_returnToConsole_stillEmitsBeforeAction() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.ReturnToConsole)

        val token = h.controller.transition.value
        assertNotNull("段一必须动作前铺遮罩", token)
        assertEquals("回主面板的收的判据是「到前台」", ModeTransitionWait.FOREGROUND, token!!.wait)
        assertEquals(ModeTransitionTarget.CONSOLE, token.target)
    }

    /**
     * 悬浮面板「模式切换」也要铺遮罩（2026-11-24 使用者要求）。
     *
     * 场景：在系统桌面上拉出悬浮面板点「模式切换」→ 会解冻并启动时钟；
     * 以前这条路径完全没有遮罩，用户直接看到 launcher → 时钟 的裸切换。
     */
    @Test
    fun toggleManualFreeze_masksBeforeAction() = runTest {
        val h = Harness(this)
        // 当前是冻结态（桌面模式）→ 这次会解冻进桌搭
        h.arbiter.setManual(true)

        h.controller.dispatch(ModeEvent.ToggleManualFreeze)
        val token = h.controller.transition.value
        assertNotNull("悬浮面板的切换必须也铺遮罩", token)
        assertEquals(ModeTransitionTarget.DESK_FOREGROUND, token!!.target)
        assertEquals("进桌搭要等首帧", ModeTransitionWait.FIRST_FRAME, token.wait)
        assertTrue("遮罩确认前不许启动任何应用", h.packages.calls.none { it.startsWith("launch:") })

        h.controller.notifyTransitionReady(token.id, true)
        advanceUntilIdle()
        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("确认之后才允许拉起内部时钟页", h.actions.clockCalls.contains("show"))
    }

    /**
     * 兜底②：遮罩还挂着时用户再次触发模式事件 → 必须发「请立刻收起」的请求。
     *
     * 事件本身仍然按 90I 的口径忽略（不连跳两下），但遮罩没有固定上限，
     * 只忽略不通知就是死锁 —— 所以状态机必须把这条请求发出来。
     */
    @Test
    fun fallbackTwo_secondModeEvent_requestsImmediateDismiss() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        assertNull(h.controller.transitionAbort.value)

        h.controller.dispatch(ModeEvent.EnterDesktop)

        val abort = h.controller.transitionAbort.value
        assertNotNull("第二次模式事件必须发出「立即收起」请求", abort)
        assertEquals("请求里要写清是哪个事件触发的", "EnterDesktop", abort!!.eventName)
        assertNotNull("请求里要带上当时正在等的转场编号", abort.activeId)

        advanceUntilIdle()
        assertEquals("第二次事件仍然被忽略，只有第一次的桌搭模式生效", UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("第二次的桌面模式一步都不许走", h.actions.calls.none { it == "home" })
    }

    // ------------------------------------------------------------------
    // 任务 90JL：桌搭前台换成内部时钟页
    // ------------------------------------------------------------------

    /**
     * ① 进桌搭**不再启动第三方翻页时钟**：配置里前台是 CLOCK，但一次 launch 都不许有。
     *
     * 这条是本卡的核心收益：以前 enterDesk 会 packages.launch(foreground) 去 am start
     * cn.youxiao.flitik，每次切模式都跳一次别人的 App。现在前台由我们自己的 ClockActivity 画。
     */
    @Test
    fun t90jl_enterDesk_neverLaunchesForegroundApp() = runTest {
        val h = Harness(this)
        h.packages.suspended += DESK_PACKAGES
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertTrue(
            "前台包名必须一次都不许 launch（它已改由内部时钟页承担）",
            h.packages.calls.none { it == "launch:" + CLOCK }
        )
        assertTrue("内部时钟页必须被拉起", h.actions.clockCalls.contains("show"))
    }

    /** ② 进桌搭的状态仍然是 DESK（换前台不该影响状态机语义）。 */
    @Test
    fun t90jl_enterDesk_stillEndsInDeskMode() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertEquals("换前台不影响落点", UiMode.DESK, h.controller.state.value.uiMode)
        assertEquals("EnterDesk", h.controller.state.value.lastEvent)
    }

    /** ③ 离开桌搭（桌面模式）必须有时钟页收尾调用，且收尾发生在切模式之前。 */
    @Test
    fun t90jl_enterDesktop_finishesClockFirst() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        h.actions.clockCalls.clear()

        h.now += 500L
        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()

        assertEquals("必须调一次时钟页收尾", listOf("hide"), h.actions.clockCalls)
        assertFalse("收尾之后时钟页不该还显示着", h.actions.clockShown)
        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
    }

    /** ③ 回主面板（ReturnToConsole）同样要收掉时钟页。 */
    @Test
    fun t90jl_returnToConsole_finishesClock() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.actions.clockCalls.clear()

        h.now += 500L
        h.controller.dispatch(ModeEvent.ReturnToConsole)
        advanceUntilIdle()

        assertEquals("回主面板必须收掉时钟页", listOf("hide"), h.actions.clockCalls)
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** ③ 断链自动冻结（DESK → PANEL）也要收掉时钟页，否则钟会一直亮着。 */
    @Test
    fun t90jl_wsDown_finishesClock() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.actions.clockCalls.clear()

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals("断链落点是主面板，时钟页必须一起收", listOf("hide"), h.actions.clockCalls)
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** ③ 应急解冻是安全绳，落点 PANEL，时钟页也要收。 */
    @Test
    fun t90jl_emergencyUnsuspend_finishesClock() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.actions.clockCalls.clear()

        h.controller.emergencyUnsuspend()
        advanceUntilIdle()

        assertEquals("应急解冻必须收掉时钟页", listOf("hide"), h.actions.clockCalls)
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /**
     * 时钟页起不来时：故障要如实计进 launchFailures，但后台照常启动。
     *
     * 以前这条路径是「前台 am start 失败不阻塞后台」；换成 showClock 之后必须一样：
     * Live2D 是桌搭的另一半，不能因为时钟页起不来就整个不启动。
     */
    @Test
    fun t90jl_showClockFailure_stillLaunchesBackground() = runTest {
        val h = Harness(this)
        h.actions.clockShowFails = true
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("时钟页失败不许挡住后台启动", h.packages.calls.contains("launch:" + LIVE2D))
        val message = h.controller.state.value.message.orEmpty()
        assertTrue("失败要在结论里如实写出来", message.contains("启动失败"))
    }

    companion object {
        /** 假配置里的前台应用（翻页时钟的位置）。 */
        private const val CLOCK = "com.test.clock"

        /** 假配置里的后台应用（Live2D 的位置）。 */
        private const val LIVE2D = "com.test.live2d"

        /** 桌搭清单（前台 + 后台）。 */
        private val DESK_PACKAGES = setOf(CLOCK, LIVE2D)

        /** 一份「能跑通桌搭模式」的默认配置。 */
        private fun defaultSettings(): AppSettings = AppSettings(
            pcHost = "192.168.1.10",
            wolMac = "AA:BB:CC:DD:EE:FF",
            deskSetup = DeskSetup(
                foregroundApp = CLOCK,
                backgroundApps = listOf(LIVE2D)
            ),
            protectedPackages = emptyList()
        )
    }
}
