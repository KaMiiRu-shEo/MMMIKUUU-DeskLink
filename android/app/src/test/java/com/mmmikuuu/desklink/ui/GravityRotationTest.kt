package com.mmmikuuu.desklink.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 重力方向 → 显示旋转的纯逻辑测试（任务 90JD1 要求 5 的 ①②）。
 *
 * 这一组只验「数字对不对」，不碰任何 Android 类：
 * - ① 重力角度 → 0/90/180/270 的映射（含四个分界点与负数）；
 * - ② 「方向稳定」判定（连续两次采样一致才算）。
 *
 * 额外把这次一起用的两个小工具也钉住：
 * - `parseRotationWord`：真机命令只回一个 `ROTATION_xx` 单词时的解析；
 * - `confirmTarget`：窗口 dump 读不到时「前台连续命中两次」的兜底确认。
 */
class GravityRotationTest {

    // ------------------------------------------------------------------
    // ① 重力角度 → 旋转值
    // ------------------------------------------------------------------

    /**
     * 四个扇区的中心值与分界点。
     *
     * 口径（手机自然方向竖屏）：0° → ROTATION_0；90° → ROTATION_270；
     * 180° → ROTATION_180；270° → ROTATION_90。分界在 45/135/225/315。
     */
    @Test
    fun gravityAngleMapsToFourRotations() {
        // 正竖持：0° / 319° 都应该还是 ROTATION_0
        assertEquals(0, GravityRotationRules.surfaceRotationOf(0))
        assertEquals(0, GravityRotationRules.surfaceRotationOf(44))
        assertEquals(0, GravityRotationRules.surfaceRotationOf(316))
        assertEquals(0, GravityRotationRules.surfaceRotationOf(359))

        // 顺时针转 90°（横持）：45–134
        assertEquals(3, GravityRotationRules.surfaceRotationOf(45))
        assertEquals(3, GravityRotationRules.surfaceRotationOf(90))
        assertEquals(3, GravityRotationRules.surfaceRotationOf(134))

        // 倒竖持：135–224
        assertEquals(2, GravityRotationRules.surfaceRotationOf(135))
        assertEquals(2, GravityRotationRules.surfaceRotationOf(180))
        assertEquals(2, GravityRotationRules.surfaceRotationOf(224))

        // 顺时针转 270°（另一侧横持）：225–314
        assertEquals(1, GravityRotationRules.surfaceRotationOf(225))
        assertEquals(1, GravityRotationRules.surfaceRotationOf(270))
        assertEquals(1, GravityRotationRules.surfaceRotationOf(314))
    }

    /** 四种「握持」的横竖屏归属必须成对：0/180 竖、90/270 横。 */
    @Test
    fun portraitAndLandscapeSplitIsBalanced() {
        assertFalse(GravityRotationRules.isLandscape(GravityRotationRules.surfaceRotationOf(0)))
        assertFalse(GravityRotationRules.isLandscape(GravityRotationRules.surfaceRotationOf(180)))
        assertTrue(GravityRotationRules.isLandscape(GravityRotationRules.surfaceRotationOf(90)))
        assertTrue(GravityRotationRules.isLandscape(GravityRotationRules.surfaceRotationOf(270)))
    }

    /** 反算：旋转值 → 角度，日志里用的就是这组数字（0/90/180/270）。 */
    @Test
    fun rotationToDegreesMatchesSurfaceConstants() {
        assertEquals(0, GravityRotationRules.degreesOf(GravityRotationRules.ROTATION_0))
        assertEquals(90, GravityRotationRules.degreesOf(GravityRotationRules.ROTATION_90))
        assertEquals(180, GravityRotationRules.degreesOf(GravityRotationRules.ROTATION_180))
        assertEquals(270, GravityRotationRules.degreesOf(GravityRotationRules.ROTATION_270))
    }

    /** 越界角度（传感器偶发负数 / 360）必须能正确归一，不能落到 default 分支上乱猜。 */
    @Test
    fun outOfRangeAnglesAreNormalized() {
        assertEquals(270, GravityRotationRules.normalize(-90))
        assertEquals(0, GravityRotationRules.normalize(360))
        assertEquals(10, GravityRotationRules.normalize(370))
        // -90 == 270 → 横持（ROTATION_90）
        assertEquals(
            GravityRotationRules.surfaceRotationOf(270),
            GravityRotationRules.surfaceRotationOf(-90)
        )
    }

    // ------------------------------------------------------------------
    // ② 「方向稳定」判定
    // ------------------------------------------------------------------

    /** 第一次采样只记基准；第二次一致才算稳定；变了就作废。 */
    @Test
    fun stabilityNeedsTwoConsecutiveEqualSamples() {
        val sampler = RotationStabilitySampler()

        assertFalse("第一次采样不能算稳定", sampler.sample(GravityRotationRules.ROTATION_0))
        assertTrue("连续两次 0 才算稳定", sampler.sample(GravityRotationRules.ROTATION_0))

        assertFalse(
            "变成横屏：稳定作废",
            sampler.sample(GravityRotationRules.ROTATION_90)
        )
        assertTrue(
            "横屏再来一次：重新稳定",
            sampler.sample(GravityRotationRules.ROTATION_90)
        )
    }

    /** 读到 null（这次没读到方向）不许当成「一致」，也不许把已有结论推翻。 */
    @Test
    fun nullSampleNeitherConfirmsNorResets() {
        val sampler = RotationStabilitySampler()
        sampler.sample(GravityRotationRules.ROTATION_0)
        assertTrue(sampler.sample(GravityRotationRules.ROTATION_0))

        assertTrue("读不到方向：沿用「已稳定」的结论", sampler.sample(null))

        val fresh = RotationStabilitySampler()
        assertFalse("还没稳定时读不到方向，仍然是没稳定", fresh.sample(null))
    }

    /** 新一次转场必须重新数（上一次的稳定不能顺延到下一次）。 */
    @Test
    fun resetForgetsPreviousTransition() {
        val sampler = RotationStabilitySampler()
        sampler.sample(GravityRotationRules.ROTATION_0)
        assertTrue(sampler.sample(GravityRotationRules.ROTATION_0))

        sampler.reset()
        assertFalse("reset 之后要重新两次采样", sampler.isStable)
        assertFalse(sampler.sample(GravityRotationRules.ROTATION_0))
        assertTrue(sampler.sample(GravityRotationRules.ROTATION_0))
    }

    // ------------------------------------------------------------------
    // 附：方向单词解析（真机命令只回一个 ROTATION_xx）
    // ------------------------------------------------------------------

    /** `dumpsys window displays | grep -m1 -oE 'ROTATION_[0-9]+'` 的真实输出。 */
    @Test
    fun rotationWordParserReadsSingleWord() {
        assertEquals(1, ModeTransitionTiming.parseRotationWord("ROTATION_90\n"))
        assertEquals(0, ModeTransitionTiming.parseRotationWord("ROTATION_0"))
        assertEquals(2, ModeTransitionTiming.parseRotationWord("  ROTATION_180  "))
        assertEquals(3, ModeTransitionTiming.parseRotationWord("ROTATION_270"))
        assertNull("空输出不许猜", ModeTransitionTiming.parseRotationWord(""))
        assertNull("乱七八糟的输出不许猜", ModeTransitionTiming.parseRotationWord("rotation unknown"))
    }

    /** 兼容整行 `mDisplayRotation=ROTATION_90`（两种解析口径不能互相打架）。 */
    @Test
    fun rotationWordParserAlsoHandlesFullLine() {
        val dump = "  mDisplayRotation=ROTATION_90 mDisplayInfo=..."
        assertEquals(1, ModeTransitionTiming.parseRotationWord(dump))
        assertEquals(1, ModeTransitionTiming.parseDisplayRotation(dump))
    }

    /**
     * 陈旧样本不许用（真机踩到的坑）。
     *
     * 场景：上午横着拿过一下 → 手机平放桌上，监听器只回调 ORIENTATION_UNKNOWN、
     * 不再刷新角度。如果继续用那枚旧样本，转场会把屏幕掰成横屏，遮罩跟着乱转。
     */
    @Test
    fun staleGravitySampleIsRejected() {
        val now = 100_000L
        assertTrue("200ms 前的样本：可用", GravityRotationRules.isUsable(now - 200, now))
        assertTrue("刚好 1.5 秒：仍然可用", GravityRotationRules.isUsable(now - 1_500, now))
        assertFalse("超过 1.5 秒：太旧，不许用来锁方向", GravityRotationRules.isUsable(now - 1_501, now))
        assertFalse("从没采过（0）：不许用", GravityRotationRules.isUsable(0, now))
    }

    // ------------------------------------------------------------------
    // 附：目标确认（窗口首帧 / 连续命中兜底）
    // ------------------------------------------------------------------

    /** 读得到窗口：只认 HAS_DRAWN（true）；明确 false 时绝不认。 */
    @Test
    fun confirmTargetPrefersDrawnFrame() {
        assertTrue(ModeTransitionWaitLogic.confirmTarget(frameDrawn = true, foregroundHits = 0))
        assertFalse(ModeTransitionWaitLogic.confirmTarget(frameDrawn = false, foregroundHits = 9))
    }

    /** 读不到窗口：要「前台连续命中两次」才认，一次不够。 */
    @Test
    fun confirmTargetFallsBackToConsecutiveHits() {
        assertFalse(ModeTransitionWaitLogic.confirmTarget(frameDrawn = null, foregroundHits = 1))
        assertTrue(ModeTransitionWaitLogic.confirmTarget(frameDrawn = null, foregroundHits = 2))
        assertTrue(ModeTransitionWaitLogic.confirmTarget(frameDrawn = null, foregroundHits = 5))
    }

    // ------------------------------------------------------------------
    // 附：遮罩内容的「反向旋转补偿」（方案 B）
    // ------------------------------------------------------------------

    /**
     * 屏幕被前台应用掰走时，遮罩内容要补多少度（任务 90JD1 方案 B）。
     *
     * 口径：`rotationZ = (目标方向 − 屏幕方向) × 90°`，正数 = 顺时针（Compose 的约定）。
     * 依据：官方 `OrientationEventListener` 说 `orientation=90°` 是「设备左侧朝上」（顺时针 90°），
     * 它对应 `ROTATION_270`；也就是说 ROTATION_90 = 设备逆时针转 90°。
     * 于是「从显示姿态转到持握姿态」= 把手机转 `(目标−显示) × 90°`，画面同向跟着转，反着补回来即可。
     */
    @Test
    fun compensationDegreesCancelsForegroundRotation() {
        // 方向一致：不补
        for (r in 0..3) {
            assertEquals("目标=屏幕=$r 时不该补角度", 0f, compensationDegrees(r, r))
        }
        // 横着拿（3）、屏幕被掰回竖屏（0）→ 逆时针 90°
        assertEquals(-90f, compensationDegrees(3, 0))
        // 竖着拿（0）、屏幕被掰成横屏（1）→ 也是逆时针 90°
        assertEquals(-90f, compensationDegrees(0, 1))
        // 倒着拿（2）→ 180°
        assertEquals(180f, compensationDegrees(2, 0))
        assertEquals(180f, compensationDegrees(1, 3))
        // 绕一圈：目标 0、屏幕 3 → 顺时针 90°
        assertEquals(90f, compensationDegrees(0, 3))
    }

    /** 差几个四分之一圈（0–3），与 [compensationDegrees] 必须一一对应。 */
    @Test
    fun compensationQuarterTurnsMatchDegrees() {
        assertEquals(0, compensationQuarterTurns(0, 0))
        assertEquals(3, compensationQuarterTurns(3, 0))
        assertEquals(3, compensationQuarterTurns(0, 1))
        assertEquals(2, compensationQuarterTurns(2, 0))
        assertEquals(1, compensationQuarterTurns(0, 3))
        // 四个组合的奇偶决定「要不要交换宽高」
        assertEquals(1, compensationQuarterTurns(3, 0) % 2)
        assertEquals(0, compensationQuarterTurns(2, 0) % 2)
    }
}
