package com.mmmikuuu.desklink.mode

import com.mmmikuuu.desklink.core.LaunchMethod
import com.mmmikuuu.desklink.core.LaunchResult
import com.mmmikuuu.desklink.core.PackageOps
import com.mmmikuuu.desklink.core.PackageResult
import com.mmmikuuu.desklink.core.PetModeActions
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

        /** 任务 90JP：`showPanel()` 被调到时的回调（用来断言「拉起那一刻模式是什么」）。 */
        var onShowPanel: (() -> Unit)? = null

        /** 亮的亮屏 / 熄屏命令是否成功。 */
        var screenOk: Boolean = true

        /** 回到桌面的命令是否成功（桌面模式冻结完成后会调它）。 */
        var homeOk: Boolean = true

        var guideShown: Int = 0

        /** 90JD3：断连回面板的短提示被调用了几次。 */
        var disconnectedHints: Int = 0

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
            onShowPanel?.invoke()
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

        /** 90JD3：断连短提示（只计数，不碰 Android 界面）。 */
        override suspend fun showDisconnectedHint() {
            disconnectedHints += 1
        }

        /** 任务 90JL：显示内部时钟页（只记录，不碰任何 Android 界面）。 */
        override suspend fun showClock(): Boolean {
            clockCalls += "show"
            if (clockShowFails) return false
            clockShown = true
            return true
        }

        /** 任务 90JL：收掉内部时钟页；90JL8 起记录"要不要连任务一起移除"。 */
        override suspend fun hideClock(removeTask: Boolean) {
            clockCalls += if (removeTask) "hide+removeTask" else "hide"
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

        /** 任务 90JO 第二轮：桌宠同步的调用记录（`on:` / `off:` + 包名）。 */
        val petCalls = mutableListOf<String>()

        /** 假实现返回的成功值；用来验证「桌宠失败不许阻塞模式切换」。 */
        var petSucceeds: Boolean = true

        /** 桌宠被同步时，时钟页已经被请求过几次（应 >= 1，证明顺序是「先时钟、后桌宠」）。 */
        var petClockCallsWhenSynced: Int = -1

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
                clock = { now },
                petActions = object : PetModeActions {
                    override suspend fun sync(petPackage: String, deskMode: Boolean): Boolean {
                        petCalls += (if (deskMode) "on:" else "off:") + petPackage
                        // 记录此刻时钟页的状态：桌宠必须排在 showClock 之后
                        petClockCallsWhenSynced = actions.clockCalls.size
                        return petSucceeds
                    }
                }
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

    /** 开关打开：回主面板 + 熄屏，模式回 PANEL；任务 90JO 起不再冻结桌搭应用。 */
    @Test
    fun row2_powerOff_switchOn_freezesAndSleeps() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertTrue("90JO 后关机不再因 deskSetup 冻结任何应用", h.packages.suspended.isEmpty())
        assertTrue(
            "不许再对桌搭应用执行 suspend",
            h.packages.calls.none { it.startsWith("suspend:") }
        )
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
    // 任务 90JP：关机收尾豁免窗口
    // ------------------------------------------------------------------

    /**
     * 关机路径的**顺序守护**：`showPanel()` 被调用的那一刻，模式**还是 DESK**。
     *
     * 这条不是"缺陷"，而是**故意保留**的现场（2026-12-02 真机日志：三次关机复现里，主面板的
     * `START` 都带 `BAL_ALLOW_VISIBLE_WINDOW` —— 后台启动之所以被允许，正因为时钟页还活着、
     * 本应用有可见窗口）。所以修法不是把 showPanel 挪到 PANEL 之后（那会丢掉这个授权），
     * 而是给主面板 `onStop` 的守卫加一条有限期豁免。谁把顺序改成"等 PANEL 再 showPanel"，
     * 这条用例会红。
     */
    @Test
    fun t90jp_powerOff_showsPanelWhileStillDesk() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        var modeAtShowPanel: UiMode? = null
        h.actions.onShowPanel = { modeAtShowPanel = h.controller.uiMode }

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals("拉起主面板那一刻模式必须仍是桌搭（承载后台启动授权）", UiMode.DESK, modeAtShowPanel)
        assertEquals("落点不许变：必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("照常熄屏", h.actions.calls.contains("sleep"))
    }

    /** 关机路径会打开豁免窗口：这段时间里主面板 `onStop` 不该收掉自己。 */
    @Test
    fun t90jp_powerOff_opensGuardWindow() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        assertFalse("关机前不该有豁免窗口", h.controller.isConsoleReturnInProgress())

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertTrue("关机结束瞬间窗口仍在（刚发完熄屏命令，主面板可能紧跟着 onStop）", h.controller.isConsoleReturnInProgress())
    }

    /** 窗口是自过期的：时间一到，90JL8 的守卫必须恢复（否则那个老 bug 会回来）。 */
    @Test
    fun t90jp_guardWindow_expiresByItself() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()
        assertTrue(h.controller.isConsoleReturnInProgress())

        h.now += ConsoleReturnGuardWindow.SHUTDOWN_WINDOW_MS
        assertFalse("窗口到点自动关闭，守卫恢复", h.controller.isConsoleReturnInProgress())
    }

    /** 开关关闭（不做任何动作）时**不许**开窗口：那条路径压根没拉起主面板。 */
    @Test
    fun t90jp_powerOff_switchOff_doesNotOpenGuardWindow() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(autoExitDeskOnShutdown = false)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertFalse(h.controller.isConsoleReturnInProgress())
    }

    /** 正常「回主面板」路径不受影响：落点 PANEL、不熄屏、也不开豁免窗口。 */
    @Test
    fun t90jp_returnToConsole_isUnaffected() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.ReturnToConsole)
        advanceUntilIdle()

        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertFalse("手动回主面板不熄屏", h.actions.calls.contains("sleep"))
        assertFalse("手动回主面板不开豁免窗口", h.controller.isConsoleReturnInProgress())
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
     * 关机不铺模式遮罩（90JD3），仍然复用 ReturnToConsole，落点仍是主面板。
     */
    @Test
    fun powerOff_hasNoModeTransition_andStillLandsOnPanel() = runTest {
        val h = Harness(this)
        assertFalse(ModeTransitionGate.shouldTransition(ModeEvent.PowerOff))
        assertFalse(ModeTransitionGate.shouldTransition(ModeEvent.ReturnToConsole))
        assertNull(ModeTransitionGate.targetOf(ModeEvent.PowerOff))

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        assertNull("进入桌搭也不许有转场信号", h.controller.transition.value)

        h.controller.dispatch(ModeEvent.PowerOff)
        advanceUntilIdle()

        assertEquals(
            "最后处理的事件必须是 ReturnToConsole（证明是复用它，不是另写一套）",
            "ReturnToConsole",
            h.controller.state.value.lastEvent
        )
        assertEquals("落点仍然必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
    }

    // ------------------------------------------------------------------
    // 第 4 / 5 / 6 行：PowerOn / BootCompleted
    // ------------------------------------------------------------------

    /** 开关打开：进桌搭（只切模式 + 打开时钟页）+ 亮屏；90JO 后不再解冻 / 启动应用。 */
    @Test
    fun row4_powerOn_switchOn_entersDesk() = runTest {
        val h = Harness(this)
        // 90JO：桌面模式不再冻结桌搭应用，这一步只确认状态能切到 DESKTOP
        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()
        assertTrue("桌面模式不再挂起桌搭应用", h.packages.suspended.isEmpty())
        h.packages.calls.clear()
        // 任务 90JL：上面那次进桌面模式已经收过一次时钟页（hide），这里清掉再数
        h.actions.clockCalls.clear()

        h.controller.dispatch(ModeEvent.PowerOn)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        // 任务 90JO：桌搭模式不再解冻 / 启动任何 deskSetup 应用，只切模式 + 打开时钟页
        assertTrue(
            "桌搭动作里不许启动任何应用",
            h.packages.calls.none { it.startsWith("launch:") }
        )
        assertTrue(
            "也不许再解冻任何应用",
            h.packages.calls.none { it.startsWith("unsuspend:") }
        )
        assertEquals("时钟页只该拉起一次", listOf("show"), h.actions.clockCalls)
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

    /** DESK 下断链：只置自动冻结标记并回面板；任务 90JO 起不再冻结桌搭应用。 */
    @Test
    fun row7_wsDown_fromDesk_freezes() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals("断连落点必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue(h.arbiter.autoFreeze.value)
        assertTrue("90JO 后断链不再冻结桌搭应用", h.packages.suspended.isEmpty())
        assertFalse("断链不该熄屏", h.actions.calls.contains("sleep"))
    }

    /**
     * 断连后桌搭应用必须**保持原状**（任务 90JO）。
     *
     * 以前这条断言的是「两个包都 suspended=true」；现在 deskSetup 不参与任何冻结，
     * 所以真正要守住的是「一条 suspend 都没有、两个包都还是 false」。
     */
    @Test
    fun row7_wsDown_fromDesk_doesNotTouchDeskPackages() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals("断连落点必须是主面板", UiMode.PANEL, h.controller.state.value.uiMode)
        assertEquals(
            "两个桌搭包都必须保持未挂起",
            mapOf(CLOCK to false, LIVE2D to false),
            h.packages.querySuspended(listOf(CLOCK, LIVE2D))
        )
        assertTrue(
            "断连回面板不许再对桌搭应用执行 suspend",
            h.packages.calls.none { it.startsWith("suspend:") }
        )
    }

    /** 恢复后仍按 PowerOn 进桌搭：断链停在 PANEL 不影响 power.on → DESK 链路。 */
    @Test
    fun row7_wsDown_thenPowerOn_unfreezes() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("90JO 后断连不再挂起桌搭应用", h.packages.suspended.isEmpty())

        h.controller.dispatch(ModeEvent.PowerOn)
        advanceUntilIdle()

        assertEquals("恢复后仍按 PowerOn 进桌搭", UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("PowerOn 后仍然一个包都不挂起", h.packages.suspended.isEmpty())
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
        assertTrue(
            "90JO 后桌搭模式不再启动任何第三方应用",
            h.packages.calls.none { it.startsWith("launch:") }
        )
    }

    /** 唤醒成功 + enterDeskAfterManualWake=false → DESKTOP（冻结，不启动）。 */
    @Test
    fun row10_wakeSuccess_switchFalse_entersDesktop() = runTest {
        val h = Harness(this)
        h.settings = h.settings.copy(enterDeskAfterManualWake = false)
        h.controller.dispatch(ModeEvent.WakeSuccess)
        advanceUntilIdle()

        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertTrue("90JO 后桌面模式不再冻结桌搭应用", h.packages.suspended.isEmpty())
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

    /**
     * 桌搭模式（任务 90JO）：只切模式 + 打开时钟页。
     *
     * 即使配置里前后台应用都「在运行 / 被冻结」，也不许出现 launch / unsuspend / ps。
     */
    @Test
    fun row13_enterDesk_doesNotTouchDeskApps() = runTest {
        val h = Harness(this)
        h.packages.suspended += DESK_PACKAGES
        h.packages.running[LIVE2D] = true
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue(
            "桌搭模式不许启动任何第三方应用",
            h.packages.calls.none { it.startsWith("launch:") }
        )
        assertTrue(
            "桌搭模式不许解冻任何应用（deskSetup 已不参与）",
            h.packages.calls.none { it.startsWith("unsuspend:") }
        )
        assertTrue("也不查询进程（不需要判断谁在运行）", h.packages.calls.none { it == "ps" })
        assertEquals("时钟页只该拉起一次", listOf("show"), h.actions.clockCalls)
        assertTrue("状态机不该留下逐包步骤", h.controller.state.value.steps.isEmpty())
        assertTrue("桌搭模式不该回桌面", h.actions.calls.none { it == "home" })
    }

    /** 桌面模式（任务 90JO）：只切模式 + 回桌面，不再冻结桌搭应用。 */
    @Test
    fun row13_enterDesktop_doesNotFreezeDeskApps() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()

        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertTrue("90JO 后一个桌搭应用都不许被挂起", h.packages.suspended.isEmpty())
        assertTrue(h.arbiter.manualFreeze.value)
        assertTrue(
            "不许对桌搭应用执行 suspend",
            h.packages.calls.none { it.startsWith("suspend:") }
        )
        // 桌面模式的最后一步是「打开桌面」
        assertEquals(listOf("home"), h.actions.calls.filter { it == "home" })
    }

    /**
     * 悬浮面板「回到主面板」：只切回面板模式，不再冻结桌搭应用，且**不按 Home**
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
        assertTrue("90JO 后回控制台不再冻结桌搭应用", h.packages.suspended.isEmpty())
        assertTrue("回控制台不许 suspend", h.packages.calls.none { it.startsWith("suspend:") })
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
        // 90JO 后桌面模式不再冻结 deskSetup，这里手工造出「旧配置遗留的挂起」再验应急解冻
        h.packages.suspended += DESK_PACKAGES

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
    // 任务 90JD3：模式切换一律不投递转场（开关机过渡页由 CoreService 单独负责）
    // ------------------------------------------------------------------

    /** 14 个事件里没有任何一个会开闸；目标映射也全部为 null。 */
    @Test
    fun modeTransitionGate_isCompletelyClosed() {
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
        all.forEach { event ->
            assertFalse("${event.name} 不许再铺模式遮罩", ModeTransitionGate.shouldTransition(event))
            assertNull("${event.name} 不许再有转场目标", ModeTransitionGate.targetOf(event))
            assertNull("${event.name} 不许再有真正目标（冻结）", ModeTransitionGate.targetFor(event, shouldFreeze = true))
            assertNull("${event.name} 不许再有真正目标（解冻）", ModeTransitionGate.targetFor(event, shouldFreeze = false))
        }
    }

    /** 进桌面：没有遮罩、不等回执，动作照常执行、落点不变。 */
    @Test
    fun enterDesktop_hasNoOverlay_andStillLandsOnDesktop() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesktop)
        assertNull("dispatch 这一帧不许有转场信号", h.controller.transition.value)

        advanceUntilIdle()

        assertNull("动作完成后也不许有残留信号", h.controller.transition.value)
        assertEquals(UiMode.DESKTOP, h.controller.state.value.uiMode)
        assertEquals(listOf("home"), h.actions.calls.filter { it == "home" })
        assertTrue("90JO 后桌面模式不再冻结桌搭应用", h.packages.suspended.isEmpty())
    }

    /** 回主面板：没有遮罩，落点仍是 PANEL；90JO 后不再冻结桌搭应用。 */
    @Test
    fun returnToConsole_hasNoOverlay_andStillLandsOnPanel() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.ReturnToConsole)
        assertNull("dispatch 这一帧不许有转场信号", h.controller.transition.value)

        advanceUntilIdle()

        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertTrue("90JO 后回主面板不再冻结桌搭应用", h.packages.suspended.isEmpty())
        assertTrue("回主面板不按 Home", h.actions.calls.none { it == "home" })
    }

    /** 进桌搭：没有遮罩；90JO 后不再解冻 / 启动任何桌搭应用。 */
    @Test
    fun enterDesk_hasNoOverlay_andDoesNotTouchApps() = runTest {
        val h = Harness(this)
        h.packages.suspended += DESK_PACKAGES
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.EnterDesk)
        assertNull("dispatch 这一帧不许有转场信号", h.controller.transition.value)

        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue(
            "不许再解冻 deskSetup 应用",
            h.packages.calls.none { it.startsWith("unsuspend:") }
        )
        assertTrue(
            "不许再启动 deskSetup 应用",
            h.packages.calls.none { it.startsWith("launch:") }
        )
        assertTrue("内部时钟页必须被拉起", h.actions.clockCalls.contains("show"))
    }

    /** 悬浮面板「模式切换」：没有遮罩，动作照旧。 */
    @Test
    fun toggleManualFreeze_hasNoOverlay() = runTest {
        val h = Harness(this)
        h.arbiter.setManual(true)

        h.controller.dispatch(ModeEvent.ToggleManualFreeze)
        assertNull("悬浮面板切换也不许铺遮罩", h.controller.transition.value)

        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("动作照常拉起内部时钟页", h.actions.clockCalls.contains("show"))
    }

    /** 断连（从桌搭）：没有遮罩；自动冻结照常，回面板时给一句短提示。 */
    @Test
    fun wsDown_hasNoOverlay() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)

        h.controller.dispatch(ModeEvent.WsDown)
        assertNull("WsDown 不许有转场信号", h.controller.transition.value)

        advanceUntilIdle()

        assertNull(h.controller.transition.value)
        assertTrue("自动冻结标记必须照常置位", h.arbiter.autoFreeze.value)
        assertEquals("断连回面板必须给一句短提示", 1, h.actions.disconnectedHints)
    }

    /** 已经在主面板时断连：不切模式，也不该重复弹提示。 */
    @Test
    fun wsDown_whenAlreadyPanel_doesNotToast() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
        assertEquals("没有发生模式切换就不弹提示", 0, h.actions.disconnectedHints)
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

        // 90JL8：桌面模式没有页面接盘 → 收尾时连任务一起移除（否则最近任务留空卡片）
        assertEquals("必须调一次时钟页收尾（连任务移除）", listOf("hide+removeTask"), h.actions.clockCalls)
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

        // 90JP 第二轮（2026-12-02 使用者拍板）：断链也把主面板拉到前台 → 有页面接盘，
        // 时钟页**只 finish 自己**，绝不能再删任务（删了会把刚起来的主面板一起拔掉）。
        assertTrue("必须先拉起主面板（否则露出来的是系统桌面）", h.actions.calls.contains("panel"))
        assertEquals("有主面板接盘 → 时钟页只关自己", listOf("hide"), h.actions.clockCalls)
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** 断链时主面板**没**拉起来：仍然连任务一起移除，避免最近任务里留一张空卡片（90JL8 的原始理由）。 */
    @Test
    fun t90jp_wsDown_panelFailed_stillRemovesTask() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.actions.clockCalls.clear()
        h.actions.panelQueue.addLast(PanelOutcome(PanelMethod.FAILED, "测试：断链时拉起被拦"))

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals("没人接盘 → 必须连任务移除", listOf("hide+removeTask"), h.actions.clockCalls)
        assertEquals(UiMode.PANEL, h.controller.state.value.uiMode)
    }

    /** 断链不是关机：**不许**熄屏（网络抖一下就把屏幕灭了，那是另一个 bug）。 */
    @Test
    fun t90jp_wsDown_neverSleepsScreen() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertFalse("断链不许熄屏", h.actions.calls.contains("sleep"))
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
     * 时钟页起不来时：故障要如实写进结论，且不许因此去启动任何第三方应用。
     */
    @Test
    fun t90jl_showClockFailure_doesNotLaunchAnything() = runTest {
        val h = Harness(this)
        h.actions.clockShowFails = true
        h.packages.calls.clear()

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertEquals(UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue(
            "不许因为时钟页失败就去启动桌搭应用（90JO 起桌搭模式不启动任何第三方应用）",
            h.packages.calls.none { it.startsWith("launch:") }
        )
        val message = h.controller.state.value.message.orEmpty()
        assertTrue("失败要在结论里如实写出来", message.contains("启动失败"))
    }

    // ------------------------------------------------------------------
    // 任务 90JO 第二轮：桌宠跟随桌搭模式（不再有手动开关）
    // ------------------------------------------------------------------

    /** 进桌搭 → 桌宠显示（on:包名）。 */
    @Test
    fun t90jo_enterDesk_showsPet() = runTest {
        val h = Harness(this)

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertEquals(listOf("on:$PET"), h.petCalls)
        assertEquals(
            "桌宠必须在时钟页之后才同步（先时钟、后桌宠）",
            1,
            h.petClockCallsWhenSynced
        )
    }

    /** 桌面模式 → 桌宠隐藏（off:包名）。 */
    @Test
    fun t90jo_enterDesktop_hidesPet() = runTest {
        val h = Harness(this)

        h.controller.dispatch(ModeEvent.EnterDesktop)
        advanceUntilIdle()

        assertEquals(listOf("off:$PET"), h.petCalls)
    }

    /** 回主面板 → 桌宠隐藏。 */
    @Test
    fun t90jo_returnToConsole_hidesPet() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.petCalls.clear()

        h.now += 500L
        h.controller.dispatch(ModeEvent.ReturnToConsole)
        advanceUntilIdle()

        assertEquals(listOf("off:$PET"), h.petCalls)
    }

    /** 断链回面板 → 桌宠隐藏。 */
    @Test
    fun t90jo_wsDown_hidesPet() = runTest {
        val h = Harness(this)
        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()
        h.petCalls.clear()

        h.controller.dispatch(ModeEvent.WsDown)
        advanceUntilIdle()

        assertEquals(listOf("off:$PET"), h.petCalls)
    }

    /** 桌宠同步失败（没 root / 没装）不许阻塞模式切换。 */
    @Test
    fun t90jo_petFailure_doesNotBlockMode() = runTest {
        val h = Harness(this)
        h.petSucceeds = false

        h.controller.dispatch(ModeEvent.EnterDesk)
        advanceUntilIdle()

        assertEquals("桌宠失败也要进桌搭", UiMode.DESK, h.controller.state.value.uiMode)
        assertTrue("时钟页照常打开", h.actions.clockCalls.contains("show"))
    }
    companion object {
        /** 假配置里的前台应用（翻页时钟的位置）。 */
        private const val CLOCK = "com.test.clock"

        /** 假配置里的后台应用（Live2D 的位置）。 */
        private const val LIVE2D = "com.test.live2d"

        /** 桌搭清单（前台 + 后台）。 */
        private val DESK_PACKAGES = setOf(CLOCK, LIVE2D)

        /** 假配置里的桌宠应用（任务 90JO 第二轮）。 */
        private const val PET = "com.test.pet"

        /** 一份「能跑通桌搭模式」的默认配置。 */
        private fun defaultSettings(): AppSettings = AppSettings(
            pcHost = "192.168.1.10",
            wolMac = "AA:BB:CC:DD:EE:FF",
            deskSetup = DeskSetup(
                foregroundApp = CLOCK,
                backgroundApps = listOf(LIVE2D)
            ),
            petPackage = PET,
            protectedPackages = emptyList()
        )
    }
}
