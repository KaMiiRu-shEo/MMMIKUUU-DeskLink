package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.mode.ModeTransitionWait
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 转场遮罩「什么时候能收」的纯逻辑测试（任务 90JD；2026-11-23 真机反馈后修订）。
 *
 * 这一版的口径（使用者真机反馈后定的）：
 * - 遮罩从**点击那一刻**就铺，收的条件统一是「**动作完成 + 目标确认**」；
 * - 段一（进桌面 / 回主面板）：目标确认 = 到前台；
 * - 段二（进桌搭）：目标确认 = 窗口 HAS_DRAWN（首帧）；
 * - 动作完成但目标一直不来：宽限 1.5 秒后放弃（不是正常路径）；
 * - 兜底：进程消失（仅段二）、20 秒死锁；三条兜底都只执行一次。
 */
class ModeTransitionWaitLogicTest {

    /** 真机上的前台桌搭应用（翻页时钟）。 */
    private val target = "cn.youxiao.flitik"

    /** 真机上的系统桌面（旧界面）。 */
    private val other = "com.miui.home"

    // ------------------------------------------------------------------
    // 正常路径：动作完成 + 目标确认
    // ------------------------------------------------------------------

    /** 段一：到前台但动作没做完 → 继续等（冻结还在跑）。 */
    @Test
    fun foregroundWait_needsActionFinishedToo() {
        assertEquals(
            "目标到前台但冻结还没跑完：不许收",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = true,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 800,
                targetProcessSeen = false,
                targetProcessAlive = null
            )
        )
        assertEquals(
            "动作做完但目标没到前台：也不许收",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = false,
                actionFinished = true,
                actionFinishedElapsedMs = 800,
                elapsedMs = 900,
                targetProcessSeen = false,
                targetProcessAlive = null
            )
        )
        assertEquals(
            "两件都满足：收",
            ModeTransitionVerdict.DONE,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 800,
                elapsedMs = 900,
                targetProcessSeen = false,
                targetProcessAlive = null
            )
        )
    }

    /** 段二：首帧没画出来就不收，哪怕动作早就做完了。 */
    @Test
    fun firstFrameWait_needsDrawnFrame() {
        assertEquals(
            "动作完成但首帧没确认：继续等",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = false,
                actionFinished = true,
                actionFinishedElapsedMs = 1_000,
                elapsedMs = 1_200,
                targetProcessSeen = true,
                targetProcessAlive = true
            )
        )
        assertEquals(
            "首帧确认 + 动作完成：收",
            ModeTransitionVerdict.DONE,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 1_000,
                elapsedMs = 1_200,
                targetProcessSeen = true,
                targetProcessAlive = true
            )
        )
    }

    /** 正常命中优先于兜底：过了 20 秒但条件都满足，仍按正常命中收。 */
    @Test
    fun doneWinsOverDeadlock() {
        assertEquals(
            ModeTransitionVerdict.DONE,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 4_000,
                elapsedMs = 25_000,
                targetProcessSeen = true,
                targetProcessAlive = true
            )
        )
    }

    // ------------------------------------------------------------------
    // 动作完成但目标没来：1.5 秒宽限后放弃
    // ------------------------------------------------------------------

    @Test
    fun actionDoneWithoutTarget_waitsGraceThenGivesUp() {
        assertEquals(
            "刚完成，还没到宽限：继续等",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = false,
                actionFinished = true,
                actionFinishedElapsedMs = 1_000,
                elapsedMs = 2_000,
                targetProcessSeen = false,
                targetProcessAlive = null
            )
        )
        assertEquals(
            "宽限到了（1.5 秒）：放弃等待",
            ModeTransitionVerdict.ACTION_DONE_NO_TARGET,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = false,
                actionFinished = true,
                actionFinishedElapsedMs = 1_000,
                elapsedMs = 2_500,
                targetProcessSeen = false,
                targetProcessAlive = null
            )
        )
        assertEquals("宽限常量必须是 1.5 秒", 1_500L, ModeTransitionWaitLogic.ACTION_DONE_GRACE_MS)
    }

    // ------------------------------------------------------------------
    // 兜底①：目标进程消失（只在段二、且必须「曾经活着」）
    // ------------------------------------------------------------------

    @Test
    fun targetProcessGoneFallbackFiresWhenProcessDisappears() {
        assertEquals(
            "段二：进程从「运行中」变成「查不到」= 兜底①",
            ModeTransitionVerdict.TARGET_PROCESS_GONE,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = false,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 3_000,
                targetProcessSeen = true,
                targetProcessAlive = false
            )
        )
    }

    @Test
    fun targetProcessGoneFallbackNeedsSeenAlive() {
        assertEquals(
            "从没见过进程活着：不能当成「消失了」",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = false,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 3_000,
                targetProcessSeen = false,
                targetProcessAlive = false
            )
        )
        assertEquals(
            "查不出来（pidof 超时/被跳过）不许当成进程没了",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = false,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 3_000,
                targetProcessSeen = true,
                targetProcessAlive = null
            )
        )
        assertEquals(
            "段一根本不做进程探测：即使传了「没了」也不该命中兜底①",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = false,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 3_000,
                targetProcessSeen = true,
                targetProcessAlive = false
            )
        )
    }

    // ------------------------------------------------------------------
    // 兜底③：20 秒死锁
    // ------------------------------------------------------------------

    @Test
    fun deadlockFallbackFiresAt20Seconds() {
        assertEquals("兜底③阈值必须是 20 秒", 20_000L, ModeTransitionWaitLogic.DEADLOCK_MS)

        assertEquals(
            "19.999 秒：还在等",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = false,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 19_999,
                targetProcessSeen = false,
                targetProcessAlive = null
            )
        )
        assertEquals(
            "整 20 秒：兜底③",
            ModeTransitionVerdict.DEADLOCK_TIMEOUT,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = false,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 20_000,
                targetProcessSeen = false,
                targetProcessAlive = null
            )
        )
    }

    // ------------------------------------------------------------------
    // 兜底②：用户再次触发模式事件 / 服务停止 → 只收一次
    // ------------------------------------------------------------------

    @Test
    fun endLatchOnlyDismissesOnceAndKeepsFirstReason() {
        val latch = ModeTransitionEndLatch()
        assertFalse("还没收过", latch.isStopped)
        assertNull(latch.end)

        assertTrue("第一次抢到", latch.stop(ModeTransitionEnd.FALLBACK_SERVICE_STOPPED))
        assertTrue(latch.isStopped)
        assertEquals(ModeTransitionEnd.FALLBACK_SERVICE_STOPPED, latch.end)

        assertFalse("第二次抢不到", latch.stop(ModeTransitionEnd.FIRST_FRAME))
        assertEquals("原因不许被覆盖", ModeTransitionEnd.FALLBACK_SERVICE_STOPPED, latch.end)
    }

    /** 每条结束原因的中文标签都要写清「正常命中 / 哪一条兜底」，且互不重复。 */
    @Test
    fun endLabelsAreDistinctAndExplainThemselves() {
        assertTrue(
            "服务停止必须写明「兜底②」",
            ModeTransitionEnd.FALLBACK_SERVICE_STOPPED.label.contains("兜底②") &&
                ModeTransitionEnd.FALLBACK_SERVICE_STOPPED.label.contains("服务停止")
        )
        assertTrue(
            "用户再次触发必须写明「兜底②」",
            ModeTransitionEnd.FALLBACK_USER_EVENT.label.contains("兜底②") &&
                ModeTransitionEnd.FALLBACK_USER_EVENT.label.contains("再次触发")
        )
        assertTrue(ModeTransitionEnd.FALLBACK_TARGET_GONE.label.contains("兜底①"))
        assertTrue(
            ModeTransitionEnd.FALLBACK_DEADLOCK.label.contains("兜底③") &&
                ModeTransitionEnd.FALLBACK_DEADLOCK.label.contains("20 秒")
        )
        assertTrue(
            "段一正常命中要同时说清「到前台」与「动作完成」",
            ModeTransitionEnd.FOREGROUND_AND_ACTION.label.contains("前台") &&
                ModeTransitionEnd.FOREGROUND_AND_ACTION.label.contains("动作已完成")
        )
        assertTrue(
            "段二正常命中要同时说清「首帧」与「动作完成」",
            ModeTransitionEnd.FIRST_FRAME.label.contains("首帧") &&
                ModeTransitionEnd.FIRST_FRAME.label.contains("动作已完成")
        )
        assertTrue(
            "「动作完成但目标没来」要能一眼看出是放弃等待，不是兜底",
            ModeTransitionEnd.ACTION_DONE_TARGET_MISSING.label.contains("未确认") &&
                !ModeTransitionEnd.ACTION_DONE_TARGET_MISSING.label.contains("兜底")
        )

        val labels = ModeTransitionEnd.values().map { it.label }
        assertEquals("七条结束原因的中文标签不许重复", labels.size, labels.toSet().size)
    }

    // ------------------------------------------------------------------
    // reduceMotion：不淡出，但照样等「动作完成 + 目标确认」
    // ------------------------------------------------------------------

    @Test
    fun reduceMotionSkipsFadeButStillWaits() {
        assertEquals(
            "reduceMotion 也不能动作没做完就收",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = true,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 1_200,
                targetProcessSeen = true,
                targetProcessAlive = true
            )
        )

        var fadeCalls = 0
        var removed = 0
        ModeTransitionTiming.dismissWithPolicy(
            reduceMotion = true,
            fadeOut = { _, _ -> fadeCalls += 1 },
            removeNow = { removed += 1 }
        )
        assertEquals("reduceMotion=true 时一次都不许调动画器", 0, fadeCalls)
        assertEquals("必须直接移除", 1, removed)
    }

    // ------------------------------------------------------------------
    // 真机 dumpsys / pidof 解析口径
    // ------------------------------------------------------------------

    @Test
    fun windowFirstFrameParserReadsRealDumpsysBlock() {
        val drawn = """
              Window #14 Window{439b3d7 u0 com.miui.home/com.miui.home.launcher.Launcher}:
                mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false
                  Surface: shown=true      mDrawState=HAS_DRAWN       mLastHidden=false
              Window #15 Window{aaf8afd u0 cn.youxiao.flitik/cn.youxiao.flitik.MainActivity}:
                mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false
                  Surface: shown=true      mDrawState=HAS_DRAWN       mLastHidden=false
        """.trimIndent()
        assertEquals(true, ModeTransitionTiming.parseWindowFirstFrame(drawn, target))
        assertNull(
            "别的包画完了不算目标画完（目标连窗口都还没有）",
            ModeTransitionTiming.parseWindowFirstFrame(drawn, "com.pavostudio.live2dviewerex.floatingviewer")
        )

        val pending = """
              Window #15 Window{aaf8afd u0 cn.youxiao.flitik/cn.youxiao.flitik.MainActivity}:
                mHasSurface=false isReadyForDisplay()=false mWindowRemovalAllowed=false
                  mDrawState=DRAW_PENDING       mLastHidden=false
        """.trimIndent()
        assertEquals(
            "窗口在但还没画完：false（继续等）",
            false,
            ModeTransitionTiming.parseWindowFirstFrame(pending, target)
        )
        assertNull("空输出不许崩", ModeTransitionTiming.parseWindowFirstFrame("", target))
    }

    /**
     * 最上层应用窗口解析（2026-11-23 真机反馈补的）：跳过我们自己的悬浮窗与没有包名的系统窗口。
     *
     * 真机撞到的问题：`mResumedActivity` 已经说是时钟，但屏幕上还是桌面，
     * 遮罩按「已确认」收掉，淡出的 200ms 里用户看到了桌面。
     */
    @Test
    fun topAppPackageSkipsOwnOverlayAndSystemWindows() {
        val dump = """
              Window #0 Window{57c6028 u0 MiuiShellDropTarget}:
                mHasSurface=true isReadyForDisplay()=true
              Window #1 Window{d0d6fae u0 DockAssistantView}:
                mHasSurface=false isReadyForDisplay()=false
              Window #16 Window{aaa1111 u0 com.mmmikuuu.desklink/ModeTransitionWindow}:
                mHasSurface=true isReadyForDisplay()=true
              Window #15 Window{aaf8afd u0 cn.youxiao.flitik/cn.youxiao.flitik.MainActivity}:
                mHasSurface=true isReadyForDisplay()=true
              Window #14 Window{439b3d7 u0 com.miui.home/com.miui.home.launcher.Launcher}:
                mHasSurface=true isReadyForDisplay()=true
        """.trimIndent()
        assertEquals(
            "最上层应用窗口是时钟（自己的遮罩要被跳过）",
            target,
            ModeTransitionTiming.parseTopAppPackage(dump, "com.mmmikuuu.desklink")
        )

        val launcherOnTop = """
              Window #16 Window{aaa1111 u0 com.mmmikuuu.desklink/ModeTransitionWindow}:
                mHasSurface=true
              Window #14 Window{439b3d7 u0 com.miui.home/com.miui.home.launcher.Launcher}:
                mHasSurface=true
        """.trimIndent()
        assertEquals(
            "时钟还没到最上层：此时不许判「已确认」",
            other,
            ModeTransitionTiming.parseTopAppPackage(launcherOnTop, "com.mmmikuuu.desklink")
        )
        assertNull("全是系统窗口/自己的窗口：解析不出目标", ModeTransitionTiming.parseTopAppPackage(
            """
              Window #0 Window{57c6028 u0 MiuiShellDropTarget}:
                mHasSurface=true
            """.trimIndent(),
            "com.mmmikuuu.desklink"
        ))

        // 2026-11-24 真机：MIUI 权限弹窗压在最上面，不能因此认为「目标没到前台」
        val withSecurityDialog = """
              Window #20 Window{ccc2222 u0 com.miui.securitycenter/com.miui.permcenter.permissions.PermissionsEditorActivity}:
                mHasSurface=true
              Window #15 Window{aaf8afd u0 cn.youxiao.flitik/cn.youxiao.flitik.MainActivity}:
                mHasSurface=true
        """.trimIndent()
        assertEquals(
            "系统权限弹窗要跳过，最上层应用仍然是时钟",
            target,
            ModeTransitionTiming.parseTopAppPackage(withSecurityDialog, "com.mmmikuuu.desklink")
        )
    }

    @Test
    fun pidofParserDistinguishesGoneFromUnknown() {
        assertEquals(true, ModeTransitionTiming.parsePidAlive("15757", exit = 0, timedOut = false, skipped = false))
        assertEquals(false, ModeTransitionTiming.parsePidAlive("", exit = 1, timedOut = false, skipped = false))
        assertNull(
            "超时不许当成进程没了",
            ModeTransitionTiming.parsePidAlive("", exit = -1, timedOut = true, skipped = false)
        )
        assertNull(
            "没执行不许当成进程没了",
            ModeTransitionTiming.parsePidAlive("", exit = -1, timedOut = false, skipped = true)
        )
        assertNull(
            "退出码 0 但没有 PID：查不出来，不猜",
            ModeTransitionTiming.parsePidAlive("", exit = 0, timedOut = false, skipped = false)
        )
    }

    @Test
    fun packageNameWhitelistRejectsShellInjection() {
        assertTrue(ModeTransitionTiming.isSafePackageName("cn.youxiao.flitik"))
        assertTrue(ModeTransitionTiming.isSafePackageName("com.pavostudio.live2dviewerex.floatingviewer"))
        assertFalse(ModeTransitionTiming.isSafePackageName("cn.youxiao.flitik; rm -rf /"))
        assertFalse(ModeTransitionTiming.isSafePackageName("cn.youxiao.flitik && reboot"))
        assertFalse(ModeTransitionTiming.isSafePackageName("(reboot)"))
        assertFalse(ModeTransitionTiming.isSafePackageName(""))
        assertFalse("单个词不是包名", ModeTransitionTiming.isSafePackageName("clock"))
    }

    // ------------------------------------------------------------------
    // 任务 90JD1：进桌面时「三条件全满足才收」
    // ------------------------------------------------------------------

    /**
     * 任务 90JD1 要求 2：`EnterDesktop` 的结束条件有**三条**——
     * ① launcher 窗口已画出首帧（由调用方置 [ModeTransitionWaitLogic.decide] 的 `targetSeen`）
     * ② 显示方向已稳定（`rotationStable`，连续两次采样一致）
     * ③ 冻结动作已完成（`actionFinished`）
     * 三条全满足才是 DONE；少任何一条都要继续等（除非兜底命中）。
     */
    @Test
    fun enterDesktop_needsAllThreeConditions() {
        // ① 只差目标确认：动作做完、方向稳定，但窗口还没画出来 → 等
        assertEquals(
            "launcher 首帧没确认：不许收",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = false,
                actionFinished = true,
                actionFinishedElapsedMs = 500,
                elapsedMs = 900,
                targetProcessSeen = false,
                targetProcessAlive = null,
                rotationStable = true
            )
        )

        // ② 只差方向稳定：目标已上屏、动作已完成，但屏幕还在转 → 等
        assertEquals(
            "首帧到了、冻结也做完了，但方向还在变：仍然不许收（这正是「遮罩断开」的成因）",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 500,
                elapsedMs = 900,
                targetProcessSeen = false,
                targetProcessAlive = null,
                rotationStable = false
            )
        )

        // ③ 只差动作完成：目标上屏 + 方向稳定，但冻结还在跑 → 等
        assertEquals(
            "冻结还没跑完：不许收",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = true,
                actionFinished = false,
                actionFinishedElapsedMs = null,
                elapsedMs = 900,
                targetProcessSeen = false,
                targetProcessAlive = null,
                rotationStable = true
            )
        )

        // 三条都满足 → 收
        assertEquals(
            "三条全满足才收",
            ModeTransitionVerdict.DONE,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 500,
                elapsedMs = 900,
                targetProcessSeen = false,
                targetProcessAlive = null,
                rotationStable = true
            )
        )
    }

    /**
     * 方向一直不稳定时，**不许**无限挂着：20 秒死锁兜底照样生效（三条兜底保留）。
     */
    @Test
    fun enterDesktop_stillHasDeadlockFallbackWhenRotationNeverSettles() {
        assertEquals(
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 500,
                elapsedMs = 19_999,
                targetProcessSeen = false,
                targetProcessAlive = null,
                rotationStable = false
            )
        )
        assertEquals(
            "满 20 秒仍然只等方向：兜底③必须兜住",
            ModeTransitionVerdict.DEADLOCK_TIMEOUT,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FOREGROUND,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 500,
                elapsedMs = 20_000,
                targetProcessSeen = false,
                targetProcessAlive = null,
                rotationStable = false
            )
        )
    }

    /**
     * 段二（进桌搭）不判方向稳定：默认参数是 `true`，行为与 90JD 完全一致。
     *
     * 为什么不做：进桌搭的目标是时钟（横屏应用），它自己就会要求显示方向变成横屏，
     * 遮罩方向在那一刻本来就该跟着走；这一段另有「首帧 + 动作完成」两道闸。
     */
    @Test
    fun enterDeskIgnoresRotationGateByDefault() {
        assertEquals(
            ModeTransitionVerdict.DONE,
            ModeTransitionWaitLogic.decide(
                wait = ModeTransitionWait.FIRST_FRAME,
                targetSeen = true,
                actionFinished = true,
                actionFinishedElapsedMs = 4_000,
                elapsedMs = 4_300,
                targetProcessSeen = true,
                targetProcessAlive = true
            )
        )
    }
}
