package com.mmmikuuu.desklink.ui.clock.modules

import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_LAYOUT
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_MODULES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 渲染引擎的**纯逻辑**单测（任务 90JL3）。
 *
 * 这里一条 Composable 都不调：验的是「模块该画在哪、按什么顺序、字号乘多少」，
 * 这些都是 [ClockLayoutMath] 里的普通函数，能在 JVM 上直接跑。
 * 为什么要这样拆：归一化坐标算错在真机上也未必一眼看得出来（差 3% 就是 87px，
 * 在 3200 宽的屏上只是"看着有点偏"），只能靠断言锁住。
 *
 * 基准口径（与协议 §四 的基准设备一致）：可用区域 2924 × 1440 px。
 */
class ClockLayoutMathTest {

    /** 基准设备的可用区域宽（px）：3200 − 左右各 138 刘海内缝。 */
    private val areaW = 2924f

    /** 基准设备的可用区域高（px）：1440。 */
    private val areaH = 1440f

    /* ============================================================
     * ① 归一化 → px 换算（含边界 0 / 1）
     * ============================================================ */

    /**
     * 四个边界值同时取极值：x = 0、y = 0、x + w = 1、y + h = 1。
     *
     * 这几个数必须是**精确**的 0 与区域宽高：差一点点就说明用了 `left + w × W`
     * 这种会累积误差的写法，在全屏模块上会露出 1px 的边。
     */
    @Test
    fun pixelRectIsExactAtBoundaries() {
        val full = ClockModule(
            id = "full",
            kind = ClockModuleKind.TIME,
            x = 0f,
            y = 0f,
            w = 1f,
            h = 1f
        )
        val rect = ClockLayoutMath.pixelRect(full, areaW, areaH)
        assertEquals("左边必须精确为 0", 0f, rect.left, 0f)
        assertEquals("上边必须精确为 0", 0f, rect.top, 0f)
        assertEquals("右边必须精确等于可用宽", areaW, rect.right, 0f)
        assertEquals("下边必须精确等于可用高", areaH, rect.bottom, 0f)
    }

    /**
     * 普通取值：默认布局里的 time 框必须落在实测的那几个像素上（±1px 容差）。
     *
     * **两套坐标别搞混**（第一次写这条断言时正好踩了）：
     * - 协议文档 §4.2 表里写的「左 491、上 242、2218×957」是**屏幕坐标**（含左右各 138 的刘海内缝）；
     * - `ClockModule.x` 是**相对可用区域**的归一化值，可用区域从屏幕 x = 138 起。
     *
     * 所以换算是：491 − 138 = **353px**，2218 宽的右边界 2709 − 138 = **2571px**。
     * 纵轴没有内缝，242 / 1199 直接照用。
     */
    @Test
    fun pixelRectMatchesMeasuredDefaultTimeBox() {
        val time = DEFAULT_CLOCK_MODULES.first { it.id == "time" }
        val rect = ClockLayoutMath.pixelRect(time, areaW, areaH)
        assertEquals("左边 = 屏幕 491 − 刘海 138", 353f, rect.left, 1f)
        assertEquals("上边 = 屏幕 242（纵向没有内缝）", 242f, rect.top, 1f)
        assertEquals("右边 = 屏幕 2709 − 刘海 138", 2571f, rect.right, 1f)
        assertEquals("下边 = 屏幕 1199", 1199f, rect.bottom, 1f)
        // 顺带锁住宽度：0.7585 × 2924 ≈ 2218（与样片导出的 w 一致）
        assertEquals(2218f, rect.width, 1f)
    }

    /** 宽高为 0 时矩形退化成一个点，但左右上下不许反转（right ≥ left、bottom ≥ top）。 */
    @Test
    fun degenerateRectNeverInverts() {
        val module = ClockModule(
            id = "tiny",
            kind = ClockModuleKind.BRAND,
            x = 0.5f,
            y = 0.5f,
            w = 0f,
            h = 0f
        )
        val rect = ClockLayoutMath.pixelRect(module, areaW, areaH)
        assertTrue("right 不许小于 left", rect.right >= rect.left)
        assertTrue("bottom 不许小于 top", rect.bottom >= rect.top)
    }

    /* ============================================================
     * ② z 排序
     * ============================================================ */

    /**
     * 默认布局的绘制顺序必须逐条对上协议的层级：
     * brand 10 < perf 20 < **rail 25** < time 30 < date 35 < seconds 40 < status 50，
     * 而 perf 默认隐藏，所以不出现在顺序里。
     *
     * 这条同时守住协议 §4.4 的「三个顶部模块故意重叠」：
     * 顺序里 date 在 seconds 之前、seconds 在 status 之前，
     * **不许有人"顺手修正"成不重叠**。
     */
    @Test
    fun drawOrderFollowsZAndSkipsHidden() {
        val order = ClockLayoutMath.drawOrder(DEFAULT_CLOCK_LAYOUT).map { it.id }
        assertEquals(listOf("brand", "rail", "time", "date", "seconds", "status"), order)
        assertFalse("perf 默认隐藏，不该出现在绘制顺序里", order.contains("perf"))
    }

    /** 同 z 时必须**保持列表顺序**（协议 §2.4：后面的压前面的）。 */
    @Test
    fun drawOrderIsStableWhenZIsEqual() {
        val a = ClockModule(id = "a", kind = ClockModuleKind.DATE, z = 10)
        val b = ClockModule(id = "b", kind = ClockModuleKind.DATE, z = 10)
        val c = ClockModule(id = "c", kind = ClockModuleKind.DATE, z = 5)
        val layout = ClockLayout(modules = listOf(a, b, c))
        assertEquals(listOf("c", "a", "b"), ClockLayoutMath.drawOrder(layout).map { it.id })
    }

    /* ============================================================
     * ③ visible = false 不渲染
     * ============================================================ */

    /** 隐藏的模块既不出现在绘制顺序里，也不出现在槽位列表里。 */
    @Test
    fun hiddenModuleIsNotLaidOut() {
        val layout = ClockLayout(
            modules = listOf(
                ClockModule(id = "shown", kind = ClockModuleKind.DATE, visible = true, z = 10),
                ClockModule(id = "hidden", kind = ClockModuleKind.DATE, visible = false, z = 20)
            )
        )
        val ids = ClockLayoutMath.slots(layout, areaW, areaH).map { it.module.id }
        assertEquals(listOf("shown"), ids)
    }

    /** 全部隐藏时槽位列表为空 —— 渲染端这时什么都不画（不是崩溃、也不是回退默认布局）。 */
    @Test
    fun allHiddenProducesNoSlots() {
        val layout = ClockLayout(
            modules = listOf(
                ClockModule(id = "x", kind = ClockModuleKind.PERF, visible = false),
                ClockModule(id = "y", kind = ClockModuleKind.BRAND, visible = false)
            )
        )
        assertTrue(ClockLayoutMath.slots(layout, areaW, areaH).isEmpty())
    }

    /* ============================================================
     * ④ scale 只影响字号
     * ============================================================ */

    /**
     * 两个模块除了 scale 之外完全相同：**像素框必须一模一样，字号系数才不同**。
     *
     * 这是「只缩字号、不拉字形」那条铁律的直接断言（协议 §2.3 第 1 条）。
     */
    @Test
    fun scaleChangesFontNotBox() {
        val base = ClockModule(
            id = "date",
            kind = ClockModuleKind.DATE,
            x = 0.1f,
            y = 0.2f,
            w = 0.5f,
            h = 0.1f,
            scale = 1f,
            style = "D1"
        )
        val scaled = base.copy(scale = 2f)

        val rectBase = ClockLayoutMath.pixelRect(base, areaW, areaH)
        val rectScaled = ClockLayoutMath.pixelRect(scaled, areaW, areaH)
        assertEquals("scale 不许改框的左边", rectBase.left, rectScaled.left, 0f)
        assertEquals("scale 不许改框的上边", rectBase.top, rectScaled.top, 0f)
        assertEquals("scale 不许改框的宽", rectBase.width, rectScaled.width, 0f)
        assertEquals("scale 不许改框的高", rectBase.height, rectScaled.height, 0f)

        val scaleBase = ClockLayoutMath.fontScaleOf(base)
        val scaleScaled = ClockLayoutMath.fontScaleOf(scaled)
        assertNotEquals("scale 必须改变字号系数", scaleBase, scaleScaled, 0f)
        assertEquals("scale 2.0 时字号系数正好翻倍", scaleBase * 2f, scaleScaled, 0.0001f)
    }

    /**
     * 框太小时字号会被 fitScale 压下去，但**变体不许换**（当前策略「只缩小、不换变体」）。
     */
    @Test
    fun undersizedBoxShrinksFontButKeepsVariant() {
        val module = ClockModule(
            id = "time",
            kind = ClockModuleKind.TIME,
            w = 0.02f,
            h = 0.02f,
            scale = 1f,
            style = "T6"
        )
        val slot = ClockLayoutMath.slots(
            ClockLayout(modules = listOf(module)),
            areaW,
            areaH
        ).single()
        assertEquals("框再小也不许换变体", "T6", slot.variant.style)
        assertTrue("框小到极限时字号系数应触底 0.5", slot.scale >= 0.5f)
        assertEquals("触底值就是 0.5", 0.5f, slot.scale, 0.0001f)
    }

    /* ============================================================
     * ⑤ 空布局 / 坏布局回退默认布局
     * ============================================================ */

    /** 没存过布局（老配置）→ 默认布局。 */
    @Test
    fun nullLayoutFallsBackToDefault() {
        assertEquals(DEFAULT_CLOCK_LAYOUT, ClockLayoutMath.layoutFor(null))
    }

    /** 存了但是空列表（编辑器删光了 / JSON 被改坏）→ 默认布局，不是一块空表盘。 */
    @Test
    fun emptyLayoutFallsBackToDefault() {
        val empty = ClockLayout(modules = emptyList())
        assertEquals("空布局必须回退默认布局", DEFAULT_CLOCK_LAYOUT, ClockLayoutMath.layoutFor(empty))
    }

    /** 竖屏方向本期不渲染 → 回落默认横屏布局（协议 §2.5）。 */
    @Test
    fun portraitLayoutFallsBackToLandscapeDefault() {
        val portrait = ClockLayout(
            orientation = ClockLayout.ORIENTATION_PORTRAIT,
            modules = DEFAULT_CLOCK_MODULES
        )
        val resolved = ClockLayoutMath.layoutFor(portrait)
        assertEquals(
            "竖屏坐标还没设计，必须回落默认横屏",
            ClockLayout.ORIENTATION_LANDSCAPE,
            resolved.orientation
        )
    }

    /**
     * 被手工改坏的坐标要在**画出来之前**被钳制：
     * x 超出 1、w 为负这类值不许让模块跑到屏幕外。
     */
    @Test
    fun outOfRangeCoordinatesAreClampedBeforeDrawing() {
        val broken = ClockLayout(
            modules = listOf(
                ClockModule(
                    id = "bad",
                    kind = ClockModuleKind.DATE,
                    x = 0.99f,
                    y = 0.99f,
                    w = 0.5f,
                    h = 0.5f
                )
            )
        )
        val slot = ClockLayoutMath.slots(ClockLayoutMath.layoutFor(broken), areaW, areaH).single()
        // 90JL7：data 层只保证「框至少一部分在屏内」（为了允许外边框贴边）；
        // 「内容不出屏」由编辑器负责，这里验的是不会被钳成负数或跑到屏幕另一头去。
        assertTrue("左边不许小于 -w（框至少一部分在屏内）", slot.rect.left >= -slot.rect.width - 0.01f)
        assertTrue("框必须还有一部分在可用区域内", slot.rect.left < areaW && slot.rect.right > 0f)
    }

    /* ============================================================
     * 默认布局的渲染顺序与变体（防回退）
     * ============================================================ */

    /**
     * 默认布局的模块都拿到了使用者拍板的变体（T6 / R1 / S1 / D1 / C2 / P1 / B1）。
     * 谁在渲染层把变体写死成 T1 / C1，这条就会红。
     */
    @Test
    fun defaultLayoutRendersTheVariantsChosenByUser() {
        val slots = ClockLayoutMath.slots(DEFAULT_CLOCK_LAYOUT, areaW, areaH)
        val variantById = slots.associate { it.module.id to it.variant.style }
        // perf 默认隐藏，所以不在槽位里；其余 5 个必须在
        assertEquals("T6", variantById["time"])
        // 90JL6：刻度尺是独立模块，默认布局里必须是一个 R1
        assertEquals("R1", variantById["rail"])
        assertEquals("S1", variantById["seconds"])
        assertEquals("D1", variantById["date"])
        assertEquals("C2", variantById["status"])
        assertEquals("B1", variantById["brand"])
        assertFalse("perf 默认隐藏，不该出现在槽位里", variantById.containsKey("perf"))
    }

    /** 顶部三个模块的重叠**故意保留**：坐标不许被"修正"。 */
    @Test
    fun topModulesStillOverlapOnPurpose() {
        val slots = ClockLayoutMath.slots(DEFAULT_CLOCK_LAYOUT, areaW, areaH)
        val seconds = slots.first { it.module.id == "seconds" }
        val date = slots.first { it.module.id == "date" }
        val status = slots.first { it.module.id == "status" }
        // 三者都以 y = 0 起框
        assertEquals(0f, seconds.rect.top, 0f)
        assertEquals(0f, date.rect.top, 0f)
        assertEquals(0f, status.rect.top, 0f)
        // status 的 z 最大 → 画在最后（最上层）
        assertEquals("status", slots.last().module.id)
        // 90JL7 追加：date 从满宽收窄到 0.30 并居中（为了能左右拖动），
        // 所以 status 与 date 现在**左右并排、不再水平相交**；
        // 「三个顶部模块都以 y = 0 起框、按 z 叠放」这条设计没有变（上面三条断言守着）。
        assertFalse(
            "status 与 date 现在左右分开（date 收窄后可拖）",
            status.rect.left < date.rect.right && date.rect.left < status.rect.right
        )
        // seconds 仍然满宽横跨，与两者都相交 —— 这条才是「重叠故意保留」的现状
        assertTrue("秒线仍然横贯两侧", seconds.rect.left < date.rect.left && seconds.rect.right > date.rect.right)
    }
}
