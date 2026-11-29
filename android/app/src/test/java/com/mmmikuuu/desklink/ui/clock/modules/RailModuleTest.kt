package com.mmmikuuu.desklink.ui.clock.modules

import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockReadability
import com.mmmikuuu.desklink.data.ClockVariants
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_LAYOUT
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_MODULES
import com.mmmikuuu.desklink.data.resolveClockLayout
import com.mmmikuuu.desklink.ui.clock.edit.ClockEditLogic
import com.mmmikuuu.desklink.ui.clock.edit.ClockEditSession
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 刻度线拆成独立模块（任务 90JL6）的守门单测。
 *
 * 这个任务最容易犯的三个错，这里逐条钉死：
 * 1. **参数被"顺手"改了**：48 格 / 0.055 / 0.075 / 0.13 一个数都不许动（观感会变）；
 * 2. **拆分后位置偏了**：rail 必须精确接在 time 的下方，顶边 = time 的底边；
 * 3. **T6 还在画刻度**：那样编辑框仍会框住两块，本任务等于没做。
 *
 * 既有的「6 个模块」类断言已在本任务同步改成 7 个（rail 是新增类型，不是替换）。
 *
 * 基准口径与其它表盘单测一致：可用区域 2924 × 1440 px（基准设备）。
 */
class RailModuleTest {

    /** 基准设备可用区域宽（px）。 */
    private val areaW = 2924f

    /** 基准设备可用区域高（px）。 */
    private val areaH = 1440f

    /* ============================================================
     * ① rail 变体注册完整
     * ============================================================ */

    @Test
    fun railVariantIsRegisteredCompletely() {
        val variant = ClockVariants.resolve(ClockModuleKind.RAIL, "R1")

        assertEquals("默认短码必须是 R1", "R1", variant.style)
        assertEquals("完整的变体 id 是 rail:R1", "rail:R1", variant.id)
        assertEquals("kind 必须是 rail", ClockModuleKind.RAIL, variant.kind)
        assertEquals("必须有中文名", "日刻度尺", variant.name)
        assertTrue("推荐最小宽必须 > 0", variant.minW > 0f)
        assertTrue("推荐最小高必须 > 0", variant.minH > 0f)
        assertTrue("可读性下限宽必须 > 0", variant.floorW > 0f)
        assertTrue("可读性下限高必须 > 0", variant.floorH > 0f)
        assertTrue("推荐最小宽必须 ≥ 下限宽", variant.minW >= variant.floorW)
        assertTrue("推荐最小高必须 ≥ 下限高", variant.minH >= variant.floorH)
        assertTrue("必须有字号口径", variant.font.isNotBlank())
        assertFalse("本期只有一个变体，没有更简的兜底", variant.hasFallback)

        // 空串（老数据 / 没选过样式）必须落到 R1；kind 的默认变体也只能是 R1
        assertEquals("空 style 必须回落 R1", variant, ClockVariants.resolve(ClockModuleKind.RAIL, ""))
        assertEquals("rail 的默认变体就是第一个登记项", variant, ClockVariants.defaultOf(ClockModuleKind.RAIL))
        assertEquals("rail 目前只登记 1 个变体", 1, ClockVariants.of(ClockModuleKind.RAIL).size)
    }

    /* ============================================================
     * ② 默认布局含且仅含一个 rail
     * ============================================================ */

    @Test
    fun defaultLayoutContainsExactlyOneRail() {
        val rails = DEFAULT_CLOCK_LAYOUT.modules.filter { it.kind == ClockModuleKind.RAIL }
        assertEquals("默认布局必须有且仅有一个 rail", 1, rails.size)

        val rail = rails.single()
        assertEquals("模块 id 固定为 rail", "rail", rail.id)
        assertEquals("默认变体是 R1", "R1", rail.style)
        assertEquals("渲染时解析出的也是 R1", "R1", rail.variant().style)
        assertTrue("默认必须显示（否则升级后第一眼刻度就没了）", rail.visible)
        assertEquals("默认布局下的可读性必须是完整形态", ClockReadability.FULL, rail.readability())

        // 每个模块的 id 仍然唯一（rail 不能和 time 抢 id）
        val ids = DEFAULT_CLOCK_LAYOUT.modules.map { it.id }
        assertEquals("模块 id 不许重复", ids.size, ids.toSet().size)
    }

    /* ============================================================
     * ③ 老布局（无 rail）照常渲染，不崩、也不偷偷补模块
     * ============================================================ */

    @Test
    fun legacyLayoutWithoutRailStillRendersAndIsNotPatched() {
        // 老布局 = 90JL6 之前的默认布局，逐字段原样（只是少一个 rail）
        val legacyModules = DEFAULT_CLOCK_MODULES.filterNot { it.kind == ClockModuleKind.RAIL }
        assertEquals("老布局是 6 个模块", 6, legacyModules.size)
        val legacy = ClockLayout(
            orientation = ClockLayout.ORIENTATION_LANDSCAPE,
            modules = legacyModules
        )

        // 读出来不许补模块、不许改坐标
        val resolved = resolveClockLayout(legacy)
        assertEquals("老布局读出来仍是 6 个模块", 6, resolved.modules.size)
        assertFalse("不许偷偷补 rail", resolved.modules.any { it.kind == ClockModuleKind.RAIL })
        assertEquals("坐标与变体一个字段都不许改", legacy.normalized(), resolved)

        // 渲染层：能正常算出槽位（visible 的 5 个：time/seconds/date/status/brand）
        val slots = ClockLayoutMath.slots(resolved, areaW, areaH)
        assertEquals("老布局照常渲染 5 个可见模块", 5, slots.size)
        assertEquals("time 仍然是 T6", "T6", slots.first { it.module.id == "time" }.variant.style)
        assertFalse("老布局里没有 rail 槽位", slots.any { it.module.id == "rail" })

        // 编辑层：也要能正常列出目标（perf 隐藏也要在 showHidden 时出现）
        val targets = ClockEditLogic.editTargets(
            layout = resolved,
            editing = true,
            showHidden = true,
            areaWidth = areaW,
            areaHeight = areaH
        )
        assertEquals("编辑层能列出全部 6 个老模块", 6, targets.size)
        assertFalse("老布局的编辑层里没有 rail", targets.any { it.id == "rail" })
    }

    /* ============================================================
     * ④ time:T6 不再产生刻度（用源码断言，Compose 没法在 JVM 里跑）
     * ============================================================ */

    @Test
    fun timeT6NoLongerDrawsTheRail() {
        val timeSource = readModuleSource("TimeModule.kt")
        val railSource = readModuleSource("RailModule.kt")

        // 刻度相关的常量与绘制调用必须只出现在 RailModule 里
        listOf(
            "TICK_COUNT",
            "TICK_LABELS",
            "RAIL_DROP_RATIO",
            "POINTER_CAP_RATIO",
            "TICK_LABEL_RATIO",
            "drawLine("
        ).forEach { marker ->
            assertFalse(
                "TimeModule.kt 里不该再出现 `$marker`（刻度已拆到 RailModule）",
                timeSource.contains(marker)
            )
            assertTrue(
                "RailModule.kt 里必须保留 `$marker`（参数照搬）",
                railSource.contains(marker)
            )
        }

        // 但数字字号的口径必须仍按"整列总比例"算 —— 否则拆刻度会把数字放大一圈
        assertTrue(
            "TimeModule 必须继续用 DayDialSpec.DIGIT_TOTAL_RATIO 解数字字号",
            timeSource.contains("DayDialSpec.DIGIT_TOTAL_RATIO")
        )
    }

    /* ============================================================
     * ⑤ z 排序：rail 在 time 之下、perf 之上
     * ============================================================ */

    @Test
    fun railSortsBelowTimeAndAbovePerf() {
        val time = DEFAULT_CLOCK_LAYOUT.module("time")!!
        val rail = DEFAULT_CLOCK_LAYOUT.module("rail")!!
        val perf = DEFAULT_CLOCK_LAYOUT.module("perf")!!

        assertTrue("rail 必须在 time 之下", rail.z < time.z)
        assertTrue("rail 必须在 perf 之上", rail.z > perf.z)
        assertEquals("rail 的默认 z 就是 25", 25, rail.z)

        val order = ClockLayoutMath.drawOrder(DEFAULT_CLOCK_LAYOUT).map { it.id }
        // perf 默认隐藏，所以顺序里只比较 brand / rail / time
        assertTrue("brand 先画", order.indexOf("brand") < order.indexOf("rail"))
        assertTrue("rail 先画（在下层）", order.indexOf("rail") < order.indexOf("time"))
        assertTrue("time 在 rail 上层", order.indexOf("time") > order.indexOf("rail"))
    }

    /* ============================================================
     * ⑥ 视觉位置：默认 rail 的框 = 改造前 T6 内部刻度所在的那条区域
     * ============================================================ */

    @Test
    fun railBoxMatchesTheOldT6RailRegion() {
        val time = DEFAULT_CLOCK_LAYOUT.module("time")!!
        val rail = DEFAULT_CLOCK_LAYOUT.module("rail")!!

        val timeRect = ClockLayoutMath.pixelRect(time, areaW, areaH)
        val railRect = ClockLayoutMath.pixelRect(rail, areaW, areaH)

        // 宽 / 左 / 右：原来刻度就是铺满 time 的框宽
        assertEquals("rail 左边 = time 左边", timeRect.left, railRect.left, 0.01f)
        assertEquals("rail 右边 = time 右边", timeRect.right, railRect.right, 0.01f)

        // 顶边：原刻度整体下落 0.13df 之后，顶边正好落在 time 框的底边上
        assertEquals("rail 顶边 = time 底边", timeRect.bottom, railRect.top, 0.5f)

        // 高度：原刻度区域 = 0.13 × 数字字号；数字字号 = time 框高 ÷ 1.31
        val digitFontPx = timeRect.height / DayDialSpec.DIGIT_TOTAL_RATIO
        val expectedRailHeight = DayDialSpec.railHeightForDigitFont(digitFontPx)
        assertEquals(
            "rail 高必须等于原 T6 刻度区域的高度（±0.5px 容差来自 dp 取整）",
            expectedRailHeight,
            railRect.height,
            0.5f
        )

        // 「下落量 == 刻度区域自身高度」是上面那条顶边能对齐的根本原因，单独钉死
        assertEquals(
            "下落量必须等于刻度区域高度，否则 rail 的顶边会跑掉",
            DayDialSpec.railHeightForDigitFont(digitFontPx),
            DayDialSpec.railDropForDigitFont(digitFontPx),
            0.0001f
        )
    }

    /* ============================================================
     * ⑦ 刻度参数照搬（一个数都不许改）
     * ============================================================ */

    @Test
    fun railParametersAreCopiedFromT6Unchanged() {
        assertEquals("48 格 = 每格 30 分钟", 48, DayDialSpec.TICK_COUNT)
        assertEquals("刻度尺高 0.055 × 数字字号", 0.055f, DayDialSpec.RAIL_H_RATIO, 0f)
        assertEquals("标签行高 0.075 × 数字字号", 0.075f, DayDialSpec.TICKS_RATIO, 0f)
        assertEquals("标签字号 0.075 × 数字字号", 0.075f, DayDialSpec.TICK_LABEL_RATIO, 0f)
        assertEquals("下落比例 0.13（原 RAIL_DROP_RATIO 原值）", 0.13f, DayDialSpec.RAIL_DROP_RATIO, 0f)
        assertEquals("指针帽宽 0.07 × 数字字号", 0.07f, DayDialSpec.POINTER_CAP_RATIO, 0f)
        assertEquals("标签五个锚点", listOf("00", "06", "12", "18", "24"), DayDialSpec.TICK_LABELS)
        assertEquals(
            "刻度区域总比例 = 刻度尺 + 标签",
            DayDialSpec.RAIL_H_RATIO + DayDialSpec.TICKS_RATIO,
            DayDialSpec.RAIL_TOTAL_RATIO,
            0f
        )
    }

    /* ============================================================
     * ⑧ 编辑框：刻度独立成框，且能单独拖动
     * ============================================================ */

    @Test
    fun railEditBoxEqualsItsOwnBoxAndMovesIndependently() {
        val rail = DEFAULT_CLOCK_LAYOUT.module("rail")!!
        val railBox = ClockEditLogic.pixelRectOf(rail, areaW, areaH)
        val railContent = ClockEditLogic.contentRectOf(rail, areaW, areaH)

        assertEquals("rail 的编辑框 = 它自己的布局框（内容就是刻度尺与标签）", railBox, railContent)

        // 拖 rail：只有 rail 动，time 一个字段都不许变 —— 这就是本任务的验收目标②
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val timeBefore = session.draft.module("time")!!
        val moved = session.moveBy("rail", 0.05f, 0.05f)
        val railAfter = moved.draft.module("rail")!!

        assertEquals("rail 的 x 跟着位移", rail.x + 0.05f, railAfter.x, 0.0001f)
        assertEquals("rail 的 y 跟着位移", rail.y + 0.05f, railAfter.y, 0.0001f)
        assertEquals("拖 rail 不许动 time", timeBefore, moved.draft.module("time"))
        assertEquals("其余模块也不许动", rail.w, railAfter.w, 0f)
        assertEquals("其余模块也不许动", rail.h, railAfter.h, 0f)
    }

    /* ============================================================
     * 工具：读主源码做"职责归属"断言
     * ============================================================ */

    /**
     * 读一个模块的源码。
     *
     * 为什么不走 Compose 测试：项目没有 Robolectric / compose-ui-test（铁律：不许加依赖），
     * 而"T6 里还有没有刻度代码"这件事又必须被自动守住（否则以后谁顺手加回去，没人发现）。
     * 退而求其次读源码：Gradle 单测的工作目录是模块目录 `android/app`，
     * 同时兼容从仓库根目录跑的情况。
     */
    private fun readModuleSource(fileName: String): String {
        val relative = "src/main/java/com/mmmikuuu/desklink/ui/clock/modules/$fileName"
        val candidates = listOf(File(relative), File("app/$relative"))
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("找不到源码 $relative（工作目录=${File(".").absolutePath}）", file)
        return file!!.readText()
    }
}
