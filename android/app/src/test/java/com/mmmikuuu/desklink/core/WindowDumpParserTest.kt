package com.mmmikuuu.desklink.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `dumpsys window windows` 解析器的 3 个用例。
 *
 * 这个解析器决定「后台应用的悬浮窗是不是已经自己恢复了」：
 * 判断对了 → 桌搭模式只解冻、不再打开软件界面；
 * 判断错了 → 要么白白把软件顶到前台，要么后台悬浮窗没恢复却被跳过。
 *
 * 用例全部用真机 dump 的字段格式（可对照 07-报告.md §五.2），不连真机。
 */
class WindowDumpParserTest {

    private val live2dPkg = "com.pavostudio.live2dviewerex.floatingviewer"

    /** 用例 1：可见的 APPLICATION_OVERLAY 窗口必须被识别出来。 */
    @Test
    fun visibleApplicationOverlayIsDetected() {
        val dump = """
              Window #14 Window{5c8921 u0 $live2dPkg}:
                mOwnerUid=10293 showForAllUsers=false package=$live2dPkg appop=SYSTEM_ALERT_WINDOW
                mAttrs={(228,456)(755x1562) gr=TOP LEFT CENTER pkg = $live2dPkg ty=APPLICATION_OVERLAY fmt=TRANSLUCENT}
                mViewVisibility=0x0 mHaveFrame=true
                isOnScreen=true
                isVisible=true
        """.trimIndent()

        assertTrue(
            "可见的悬浮窗必须识别成「已恢复」，否则会多启动一次后台软件",
            WindowDumpParser.visibleOverlayPackages(dump).contains(live2dPkg)
        )
    }

    /** 用例 2：普通 Activity 窗口不是悬浮窗，不能被误判。 */
    @Test
    fun activityWindowIsNotTreatedAsOverlay() {
        val dump = """
              Window #3 Window{aabbcc u0 com.example.alpha/com.example.alpha.MainActivity}:
                mOwnerUid=10123 package=com.example.alpha
                mAttrs={... pkg = com.example.alpha ty=APPLICATION fmt=OPAQUE}
                mViewVisibility=0x0
                isOnScreen=true
                isVisible=true
        """.trimIndent()

        val visible = WindowDumpParser.visibleOverlayPackages(dump)
        assertTrue("普通 Activity 不能被当成悬浮窗", visible.isEmpty())
        assertFalse(visible.contains("com.example.alpha"))
    }

    /** 用例 3：存在但隐藏的悬浮窗不算「已恢复」，必须允许重新启动。 */
    @Test
    fun hiddenOverlayIsNotTreatedAsVisible() {
        val dump = """
              Window #14 Window{5c8921 u0 $live2dPkg}:
                mOwnerUid=10293 package=$live2dPkg
                mAttrs={... pkg = $live2dPkg ty=APPLICATION_OVERLAY fmt=TRANSLUCENT}
                mViewVisibility=0x8
                isOnScreen=false
                isVisible=false
        """.trimIndent()

        assertFalse(
            "隐藏的悬浮窗不能算已恢复，否则冷启动时会被跳过",
            WindowDumpParser.visibleOverlayPackages(dump).contains(live2dPkg)
        )
    }
}
