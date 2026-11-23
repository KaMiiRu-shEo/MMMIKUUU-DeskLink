package com.mmmikuuu.desklink.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 段二（启动前铺遮罩）等待规则的纯逻辑测试（任务 90JD）。
 *
 * 这些规则全部能在 JVM 上验，不需要真机、不碰 Android 窗口：
 * - 首帧判定：**目标到前台 + 窗口 HAS_DRAWN** 两个条件缺一不可；
 * - 收起条件（2026-11-23 使用者拍板②）：首帧确认过 **且** 桌搭动作全部完成才收；
 * - 兜底①：目标进程「曾经活着 → 现在没了」才收，从没见过就不乱判；
 * - 兜底③：满 20 秒才收（19.999 秒必须还在等），且是异常兜底、不是正常路径；
 * - 兜底②：用户再次触发模式事件 / 服务停止 → 立刻收，理由要能写进日志；
 * - 「只收一次」：三条兜底与正常命中同时到达时只执行一次；
 * - reduceMotion：不调淡出动画器，但**仍然等首帧 + 动作完成**；
 * - 真机 dumpsys / pidof 的解析口径。
 */
class ModeTransitionWaitLogicTest {

    /** 真机上的前台桌搭应用（翻页时钟）。 */
    private val target = "cn.youxiao.flitik"

    /** 真机上的系统桌面（遮罩要盖住的「旧界面」）。 */
    private val other = "com.miui.home"

    // ------------------------------------------------------------------
    // 首帧判定
    // ------------------------------------------------------------------

    /** 只有「目标在前台」还不够：窗口必须确认过 HAS_DRAWN，动作也必须做完。 */
    @Test
    fun firstFrameNeedsBothFrameAndFinishedAction() {
        assertEquals(
            "首帧没确认过：继续等",
            ModeTransitionVerdict.KEEP_WAITING,
            decide(elapsed = 900, seen = false, actionFinished = true)
        )
        assertEquals(
            "首帧确认了、但桌搭动作还没做完（后台 / 置顶还没起）：继续等",
            ModeTransitionVerdict.KEEP_WAITING,
            decide(elapsed = 900, seen = true, actionFinished = false)
        )
        assertEquals(
            "首帧确认 + 动作完成：正常命中",
            ModeTransitionVerdict.FIRST_FRAME,
            decide(elapsed = 900, seen = true, actionFinished = true)
        )
    }

    /** 正常命中优先于兜底条件：哪怕已经过了 20 秒，只要条件都满足就按正常命中。 */
    @Test
    fun firstFrameWinsOverDeadlock() {
        assertEquals(
            ModeTransitionVerdict.FIRST_FRAME,
            decide(elapsed = 25_000, seen = true, actionFinished = true)
        )
    }

    // ------------------------------------------------------------------
    // 兜底①：目标应用进程消失
    // ------------------------------------------------------------------

    /** 见过目标进程活着、现在查不到 → 兜底①立即收。 */
    @Test
    fun targetProcessGoneFallbackFiresWhenProcessDisappears() {
        assertEquals(
            "进程从「运行中」变成「查不到」= 兜底①",
            ModeTransitionVerdict.TARGET_PROCESS_GONE,
            ModeTransitionWaitLogic.decide(
                elapsedMs = 3_000,
                targetPackage = target,
                targetFirstFrameSeen = false,
                actionFinished = false,
                targetProcessSeen = true,
                targetProcessAlive = false
            )
        )
    }

    /** 从没见过目标进程活着（应用本来就没起来）不许判「消失」，否则一铺遮罩就秒收。 */
    @Test
    fun targetProcessGoneFallbackNeedsSeenAlive() {
        assertEquals(
            "从没见过进程活着：不能当成「消失了」",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                elapsedMs = 3_000,
                targetPackage = target,
                targetFirstFrameSeen = false,
                actionFinished = false,
                targetProcessSeen = false,
                targetProcessAlive = false
            )
        )
        assertEquals(
            "查不出来（pidof 超时/被跳过）不许当成进程没了",
            ModeTransitionVerdict.KEEP_WAITING,
            ModeTransitionWaitLogic.decide(
                elapsedMs = 3_000,
                targetPackage = target,
                targetFirstFrameSeen = false,
                actionFinished = false,
                targetProcessSeen = true,
                targetProcessAlive = null
            )
        )
    }

    // ------------------------------------------------------------------
    // 兜底③：20 秒死锁
    // ------------------------------------------------------------------

    /** 阈值常量必须是 20 秒，且 19.999 秒时还在等。 */
    @Test
    fun deadlockFallbackFiresAt20Seconds() {
        assertEquals("兜底③阈值必须是 20 秒", 20_000L, ModeTransitionWaitLogic.DEADLOCK_MS)

        assertEquals(
            "19.999 秒：还在等",
            ModeTransitionVerdict.KEEP_WAITING,
            decide(elapsed = 19_999, seen = false, actionFinished = true)
        )
        assertEquals(
            "整 20 秒：兜底③",
            ModeTransitionVerdict.DEADLOCK_TIMEOUT,
            decide(elapsed = 20_000, seen = false, actionFinished = true)
        )
        assertEquals(
            "21 秒仍是别的应用：兜底③",
            ModeTransitionVerdict.DEADLOCK_TIMEOUT,
            decide(elapsed = 21_000, seen = false, actionFinished = false)
        )
    }

    /** 20 秒到了、动作也做完了但始终没确认到首帧：仍要收（异常兜底）。 */
    @Test
    fun deadlockFallbackAlsoHandlesMissingFrame() {
        assertEquals(
            ModeTransitionVerdict.DEADLOCK_TIMEOUT,
            decide(elapsed = 20_000, seen = false, actionFinished = true)
        )
    }

    // ------------------------------------------------------------------
    // 兜底②：用户再次触发模式事件 / 服务停止
    // ------------------------------------------------------------------

    /** 同一个会话只收一次；先到的那个原因被记住，后面的不覆盖（日志才说得清命中哪一条）。 */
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

    /** 兜底②的两条（用户事件 / 服务停止）标签必须各自写清，且与正常命中、另外两条兜底不同。 */
    @Test
    fun fallbackTwoLabelsAreDistinctAndExplainThemselves() {
        assertTrue(
            "服务停止的日志必须写明「兜底②」",
            ModeTransitionEnd.FALLBACK_SERVICE_STOPPED.label.contains("兜底②") &&
                ModeTransitionEnd.FALLBACK_SERVICE_STOPPED.label.contains("服务停止")
        )
        assertTrue(
            "用户再次触发的日志必须写明「兜底②」",
            ModeTransitionEnd.FALLBACK_USER_EVENT.label.contains("兜底②") &&
                ModeTransitionEnd.FALLBACK_USER_EVENT.label.contains("再次触发")
        )
        assertTrue(ModeTransitionEnd.FALLBACK_TARGET_GONE.label.contains("兜底①"))
        assertTrue(
            ModeTransitionEnd.FALLBACK_DEADLOCK.label.contains("兜底③") &&
                ModeTransitionEnd.FALLBACK_DEADLOCK.label.contains("20 秒")
        )

        val labels = ModeTransitionEnd.values().map { it.label }
        assertEquals("七条结束原因的中文标签不许重复", labels.size, labels.toSet().size)
        assertTrue("正常命中不能写成兜底", !ModeTransitionEnd.FIRST_FRAME.label.contains("兜底"))
        assertTrue(
            "正常命中的标签要同时说清「首帧」与「动作完成」",
            ModeTransitionEnd.FIRST_FRAME.label.contains("首帧") &&
                ModeTransitionEnd.FIRST_FRAME.label.contains("动作")
        )
    }

    // ------------------------------------------------------------------
    // reduceMotion：不淡出，但仍等首帧 + 动作完成
    // ------------------------------------------------------------------

    /** 减少动效只影响「怎么收」，不影响「什么时候收」。 */
    @Test
    fun reduceMotionSkipsFadeButStillWaitsForFirstFrame() {
        assertEquals(
            "reduceMotion 也不能首帧没到就收",
            ModeTransitionVerdict.KEEP_WAITING,
            decide(elapsed = 1_200, seen = false, actionFinished = true)
        )
        assertEquals(
            "reduceMotion 也不能动作没做完就收",
            ModeTransitionVerdict.KEEP_WAITING,
            decide(elapsed = 1_200, seen = true, actionFinished = false)
        )

        val verdict = decide(elapsed = 1_400, seen = true, actionFinished = true)
        assertEquals(ModeTransitionVerdict.FIRST_FRAME, verdict)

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

    /**
     * dumpsys window windows 的真实窗口块（2026-11-23 本机 1440x3200 实测格式）：
     * 先 Window #N Window{... 包名/Activity}:，再 mHasSurface=...，最后 mDrawState=...。
     */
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

        val noWindow = """
              Window #14 Window{439b3d7 u0 com.miui.home/...}:
                mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false
                  Surface: shown=true      mDrawState=HAS_DRAWN       mLastHidden=false
        """.trimIndent()
        assertNull("连目标窗口都还没建出来：null", ModeTransitionTiming.parseWindowFirstFrame(noWindow, target))
        assertNull("空输出不许崩", ModeTransitionTiming.parseWindowFirstFrame("", target))
    }

    /** pidof 四种结果：查到 PID / 退出码 1（没有进程）/ 超时 / 没执行。 */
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

    /** 包名白名单：拼进 shell 之前必须拦住非法字符。 */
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

    /** 统一的判定入口（默认「进程还活着、曾经见过」）。 */
    private fun decide(
        elapsed: Long,
        seen: Boolean,
        actionFinished: Boolean
    ): ModeTransitionVerdict = ModeTransitionWaitLogic.decide(
        elapsedMs = elapsed,
        targetPackage = target,
        targetFirstFrameSeen = seen,
        actionFinished = actionFinished,
        targetProcessSeen = true,
        targetProcessAlive = true
    )
}
