package com.mmmikuuu.desklink.ui.clock.edit

import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-11-29 五项真机反馈的**纯逻辑**回归测试。
 *
 * 基准口径同其它编辑层测试：可用区域 2924 × 1440 px。
 */
class ClockEditFixTest {

    private val areaW = 2924f
    private val areaH = 1440f

    private fun module(
        x: Float = 0.2f, y: Float = 0.2f,
        w: Float = 0.4f, h: Float = 0.4f,
        scale: Float = 1f
    ) = ClockModule(
        id = "time",
        kind = ClockModuleKind.TIME,
        x = x, y = y, w = w, h = h, scale = scale
    )

    /* ============================================================
     * 「缩放应该随框拖动」：拖把手要同时改框与字号
     * ============================================================ */

    /** 往右下拖 = 框和字号一起变大，且**等比**（不会变形）。 */
    @Test
    fun dragOutwardsGrowsBoxAndScaleTogether() {
        val start = module(w = 0.4f, h = 0.4f, scale = 1f)
        // 往右下各拖 10% 的可用区域
        val after = ClockEditLogic.resizedByHandle(
            start, areaW * 0.1f, areaH * 0.1f, areaW, areaH
        )

        assertTrue("框要变大", after.w > start.w);
        assertTrue("框要变大", after.h > start.h);
        assertTrue("字号要跟着变大", after.scale > start.scale);

        // 等比：w / h 的放大倍数必须相同
        val kw = after.w / start.w
        val kh = after.h / start.h
        assertEquals("宽高必须等比（模块不许变形）", kw, kh, 0.0001f);
        // 字号倍率与框倍率一致
        assertEquals("字号与框同比例", kw, after.scale / start.scale, 0.0001f);
    }

    /** 往左上拖 = 框和字号一起变小。 */
    @Test
    fun dragInwardsShrinksBoxAndScaleTogether() {
        val start = module(w = 0.4f, h = 0.4f, scale = 1f)
        val after = ClockEditLogic.resizedByHandle(
            start, -areaW * 0.05f, -areaH * 0.05f, areaW, areaH
        )
        assertTrue("框要变小", after.w < start.w);
        assertTrue("字号要变小", after.scale < start.scale);
    }

    /** 位置不许动：拖角缩放的语义是「右下角固定，只动右上那条对角」。 */
    @Test
    fun resizeNeverMovesTheOrigin() {
        val start = module(x = 0.13f, y = 0.27f, w = 0.3f, h = 0.3f)
        val after = ClockEditLogic.resizedByHandle(
            start, areaW * 0.08f, areaH * 0.08f, areaW, areaH
        )
        assertEquals("x 不许动", start.x, after.x, 0f);
        assertEquals("y 不许动", start.y, after.y, 0f);
    }

    /** 字号钳制在 0.5–3.0，拖到极限也不会越界。 */
    @Test
    fun resizeClampsScaleIntoRange() {
        val big = ClockEditLogic.resizedByHandle(
            module(w = 0.2f, h = 0.2f, scale = 1f), areaW * 5f, areaH * 5f, areaW, areaH
        );
        assertTrue("字号不许超过 3.0", big.scale <= ClockModule.SCALE_MAX + 0.0001f);

        val small = ClockEditLogic.resizedByHandle(
            module(w = 0.2f, h = 0.2f, scale = 1f), -areaW * 5f, -areaH * 5f, areaW, areaH
        );
        assertTrue("字号不许低于 0.5", small.scale >= ClockModule.SCALE_MIN - 0.0001f);
    }

    /** 框不许小于协议下限，也不许越过屏幕右 / 下边。 */
    @Test
    fun resizeKeepsBoxLegal() {
        val tiny = ClockEditLogic.resizedByHandle(
            module(w = 0.2f, h = 0.2f), -areaW * 5f, -areaH * 5f, areaW, areaH
        );
        assertTrue("框宽不许小于 MIN_SIZE", tiny.w >= ClockModule.MIN_SIZE);
        assertTrue("框高不许小于 MIN_SIZE", tiny.h >= ClockModule.MIN_SIZE);

        // 贴着右下角的模块放大：x + w / y + h 不许超过 1
        val atCorner = module(x = 0.7f, y = 0.7f, w = 0.3f, h = 0.3f)
        val grown = ClockEditLogic.resizedByHandle(
            atCorner, areaW * 2f, areaH * 2f, areaW, areaH
        );
        assertTrue("右边不许出屏", grown.x + grown.w <= 1.0001f);
        assertTrue("下边不许出屏", grown.y + grown.h <= 1.0001f);
    }

    /** 位移为 0 = 什么都不变（按一下不动不会让模块抖一下）。 */
    @Test
    fun zeroDeltaKeepsEverything() {
        val start = module(w = 0.33f, h = 0.27f, scale = 1.4f)
        val after = ClockEditLogic.resizedByHandle(start, 0f, 0f, areaW, areaH)
        assertEquals("w 不许变", start.w, after.w, 0.0001f);
        assertEquals("h 不许变", start.h, after.h, 0.0001f);
        assertEquals("scale 不许变", start.scale, after.scale, 0.0001f);
    }

    /** 非法参数原样返回，不抛异常。 */
    @Test
    fun invalidResizeArgumentsAreIgnored() {
        val start = module()
        listOf(
            ClockEditLogic.resizedByHandle(start, Float.NaN, 0f, areaW, areaH),
            ClockEditLogic.resizedByHandle(start, 0f, Float.NaN, areaW, areaH),
            ClockEditLogic.resizedByHandle(start, 100f, 100f, 0f, areaH),
            ClockEditLogic.resizedByHandle(start, 100f, 100f, areaW, -1f)
        ).forEach { after ->
            assertEquals("非法参数不许改动 w", start.w, after.w, 0f);
            assertEquals("非法参数不许改动 scale", start.scale, after.scale, 0f);
        }
    }

    /** 会话级：resizeTo 用按下时的快照重算，**不是**拿当前值累加。 */
    @Test
    fun resizeToRecomputesFromStartSnapshotNotAccumulating() {
        val start = module(w = 0.4f, h = 0.4f, scale = 1f)
        val session = ClockEditSession.begin(
            com.mmmikuuu.desklink.data.ClockLayout(modules = listOf(start))
        )

        // 连拖两次相同的位移：结果必须与只拖一次相同（从快照重算）
        val once = session.resizeTo("time", start, areaW * 0.1f, areaH * 0.1f, areaW, areaH)
        val twice = once.resizeTo("time", start, areaW * 0.1f, areaH * 0.1f, areaW, areaH)

        val a = once.draft.modules.first()
        val b = twice.draft.modules.first()
        assertEquals("重复拖同一距离不该继续放大（说明是重算不是累加）", a.w, b.w, 0.0001f);
        assertEquals("字号同理", a.scale, b.scale, 0.0001f);
    }

    /** resizeTo 不碰 visible / style / z。 */
    @Test
    fun resizeToKeepsOtherFields() {
        val start = module().copy(style = "T6", z = 30, visible = true)
        val session = ClockEditSession.begin(
            com.mmmikuuu.desklink.data.ClockLayout(modules = listOf(start))
        )
        val after = session
            .resizeTo("time", start, areaW * 0.05f, areaH * 0.05f, areaW, areaH)
            .draft.modules.first()

        assertEquals("style 不许变", start.style, after.style);
        assertEquals("z 不许变", start.z, after.z);
        assertEquals("visible 不许变", start.visible, after.visible);
        assertEquals("kind 不许变", start.kind, after.kind);
    }
}
