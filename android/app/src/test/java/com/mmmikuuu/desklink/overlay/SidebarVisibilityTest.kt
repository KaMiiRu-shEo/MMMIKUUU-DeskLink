package com.mmmikuuu.desklink.overlay

import com.mmmikuuu.desklink.mode.ModeState
import com.mmmikuuu.desklink.mode.UiMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 小条显隐策略的 JVM 单测（任务 90B 验收 ④）。
 *
 * 用假宿主记录 show/hide 调用，不启动 Android、不建窗口：
 * - [UiMode.PANEL] → hide；
 * - [UiMode.DESK] / [UiMode.DESKTOP] → show；
 * - 状态里 busy / message 变化不能重复触发（distinctUntilChanged 只认 uiMode）。
 *
 * 注意：订阅作用域**不能**用 runTest 的 backgroundScope —— 本项目实测
 * advanceUntilIdle() 不会推进 backgroundScope 里的后台协程（任务 08 的
 * ModeControllerTest 已在注释里记过这个坑）。这里统一用
 * 「独立 SupervisorJob + UnconfinedTestDispatcher（共用测试调度器）」，用例结束统一取消。
 */
class SidebarVisibilityTest {

    /** 每个用例创建的订阅作用域，结束时统一取消。 */
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        scopes.clear()
    }

    /** 假宿主：只把调用按顺序记下来。 */
    private class FakeHost : SidebarVisibilityHost {
        val calls = mutableListOf<String>()

        override fun showSidebar() {
            calls += "show"
        }

        override fun hideSidebar() {
            calls += "hide"
        }
    }

    /** 创建一个与 runTest 共用虚拟时钟的作用域。 */
    private fun TestScope.visibilityScope(): CoroutineScope {
        val scope = CoroutineScope(
            SupervisorJob() + UnconfinedTestDispatcher(testScheduler)
        )
        scopes += scope
        return scope
    }

    /** PANEL 态：进主面板时小条必须隐藏（第一次订阅就按当前值执行一次）。 */
    @Test
    fun panelMode_hidesSidebar() = runTest {
        val host = FakeHost()
        val state = MutableStateFlow(ModeState(uiMode = UiMode.PANEL))
        val controller = SidebarVisibilityController(host, visibilityScope())

        controller.bind(state)
        advanceUntilIdle()

        assertEquals(listOf("hide"), host.calls)
        controller.stop()
    }

    /** 非 PANEL 态：在桌面 / 桌搭里小条要自己回来。 */
    @Test
    fun deskAndDesktop_modes_showSidebar() = runTest {
        val host = FakeHost()
        val state = MutableStateFlow(ModeState(uiMode = UiMode.DESK))
        val controller = SidebarVisibilityController(host, visibilityScope())

        controller.bind(state)
        advanceUntilIdle()
        assertEquals(listOf("show"), host.calls)

        state.value = ModeState(uiMode = UiMode.DESKTOP)
        advanceUntilIdle()
        assertEquals(listOf("show", "show"), host.calls)
        controller.stop()
    }

    /** 完整一轮：PANEL → DESKTOP → DESK → PANEL，hide / show / hide 的顺序必须对。 */
    @Test
    fun modeTransitions_followPanelVisibilityRule() = runTest {
        val host = FakeHost()
        val state = MutableStateFlow(ModeState(uiMode = UiMode.PANEL))
        val controller = SidebarVisibilityController(host, visibilityScope())

        controller.bind(state)
        advanceUntilIdle()

        state.value = ModeState(uiMode = UiMode.DESKTOP)
        advanceUntilIdle()
        state.value = ModeState(uiMode = UiMode.DESK)
        advanceUntilIdle()
        state.value = ModeState(uiMode = UiMode.PANEL)
        advanceUntilIdle()

        assertEquals(listOf("hide", "show", "show", "hide"), host.calls)
        controller.stop()
    }

    /** 同一模式下 busy / message / steps 刷新（冻结进度）不能反复 show/hide。 */
    @Test
    fun sameModeStateRefresh_doesNotRepeatActions() = runTest {
        val host = FakeHost()
        val state = MutableStateFlow(ModeState(uiMode = UiMode.DESK))
        val controller = SidebarVisibilityController(host, visibilityScope())

        controller.bind(state)
        advanceUntilIdle()

        state.value = state.value.copy(busy = true, message = "正在冻结…")
        advanceUntilIdle()
        state.value = state.value.copy(busy = false, message = "冻结完成")
        advanceUntilIdle()

        assertEquals(listOf("show"), host.calls)
        controller.stop()
    }
}
