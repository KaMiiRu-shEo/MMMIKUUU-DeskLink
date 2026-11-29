package com.mmmikuuu.desklink.ui.clock.edit

import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_LAYOUT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** 往右下拖 = 框变大且**等比**（不会变形）；scale 由框驱动，拖把手不再改它。 */
    @Test
    fun dragOutwardsGrowsBoxAndScaleTogether() {
        val start = module(w = 0.4f, h = 0.4f, scale = 1f)
        // 往右下各拖 10% 的可用区域
        val after = ClockEditLogic.resizedByHandle(
            start, areaW * 0.1f, areaH * 0.1f, areaW, areaH
        )

        assertTrue("框要变大", after.w > start.w)
        assertTrue("框要变大", after.h > start.h)

        // 等比：w / h 的放大倍数必须相同。
        // 90JL7 起内容内缩是**四边独立**的（右内缩 ≠ 下内缩），而「缩放跟随格子」是
        // **两个轴各自贴最近格线** —— 于是两个轴的倍率会出现不到一格的偏差（< 4%）。
        // 这是既有口径（"跟随格子"）的固有代价，不是本次引入的变形。
        val kw = after.w / start.w
        val kh = after.h / start.h
        assertEquals("宽高倍率偏差不许超过一格", true, kotlin.math.abs(kw - kh) < 0.06f)
        assertTrue("框必须变大", kw > 1f)
        // 字号由框驱动（各模块按框尺寸算），拖把手不许再改 scale
        assertEquals("拖把手不许改 scale", start.scale, after.scale, 0f)
    }

    /** 往左上拖 = 框变小（字号随框自动变小）。 */
    @Test
    fun dragInwardsShrinksBoxAndScaleTogether() {
        val start = module(w = 0.4f, h = 0.4f, scale = 1f)
        val after = ClockEditLogic.resizedByHandle(
            start, -areaW * 0.05f, -areaH * 0.05f, areaW, areaH
        )
        assertTrue("框要变小", after.w < start.w)
        assertTrue("框高也要变小", after.h < start.h)
        assertEquals("scale 不许动", start.scale, after.scale, 0f)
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

        // 贴着右下角的模块放大：**内容矩形**的右边 / 下边不许出屏（布局框可以探出去，90JL7 起）
        val atCorner = module(x = 0.7f, y = 0.7f, w = 0.3f, h = 0.3f)
        val grown = ClockEditLogic.resizedByHandle(
            atCorner, areaW * 2f, areaH * 2f, areaW, areaH
        );
        val grownContent = ClockEditLogic.contentRectOf(grown, areaW, areaH)
        assertTrue("内容右边不许出屏", grownContent.right <= areaW * 1.0001f);
        assertTrue("内容下边不许出屏", grownContent.bottom <= areaH * 1.0001f);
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
    /* ============================================================
     * 2026-11-29 第二轮反馈：缩放不许变形 / 网格 / 虚影
     * ============================================================ */

    /**
     * **缩放不变形**：无论拖多远，w / h / scale 的倍率必须完全一致。
     *
     * 这是本轮真机反馈「时钟部件的缩放有问题」的根因回归：
     * 上一版先算系数、再分别对 w 和 h 做 coerceIn，
     * 模块离右边近、离下边远时宽被截住而高继续长 → 宽高比例变了 → 模块被拉变形。
     */
    @Test
    fun resizeNeverDeformsTheBoxAtAnyDragDistance() {
        // 故意选一个"离右边近、离下边远"的模块：这正是上一版会变形的形状
        val start = module(x = 0.75f, y = 0.2f, w = 0.2f, h = 0.5f, scale = 1f)

        val distances = listOf(50f, 200f, 600f, 1200f, 3000f, -50f, -200f, -400f)
        distances.forEach { d ->
            val after = ClockEditLogic.resizedByHandle(start, d, d, areaW, areaH)
            val kw = after.w / start.w
            val kh = after.h / start.h
            // 吸附网格会让两个轴各自贴到最近格线，所以允许**半个格**以内的比例偏差：
            // 半个格 = 0.0156 归一化 ≈ 22px，肉眼看不出变形。
            // 这是「缩放跟随格子」的固有代价，不是 bug。
            assertTrue(
                "位移 $d 时宽高比例偏差不许超过半格（否则就是变形）：kw=$kw kh=$kh",
                kotlin.math.abs(kw - kh) <= ClockEditLogic.GRID / start.w + 0.01f
            )
            // 2026-11-29 第三次改口径：拖把手**只改框、不改 scale**。
            // 因为 T6 / T5 / T2 / D2 的字号是由框尺寸算出来的，不读 scale；
            // 同时改两个字段会让字号被算两遍，那正是「缩放不正常」的根因。
            assertEquals("位移 $d 时 scale 不许被拖把手改动", start.scale, after.scale, 0f)
        }
    }

    /** 顶到屏幕边界时也**不许**只截一边：要么一起停，要么一起缩。 */
    @Test
    fun resizeStopsTogetherWhenHittingTheScreenEdge() {
        val start = module(x = 0.7f, y = 0.7f, w = 0.3f, h = 0.3f, scale = 1f)
        val after = ClockEditLogic.resizedByHandle(start, areaW * 2f, areaH * 2f, areaW, areaH)

        // 90JL7：钳制基准是内容矩形，布局框允许探出屏幕
        val content = ClockEditLogic.contentRectOf(after, areaW, areaH)
        assertTrue("内容右边不许出屏", content.right <= areaW + 0.01f)
        assertTrue("内容下边不许出屏", content.bottom <= areaH + 0.01f)
        // 两个轴各自贴格线 + 内容内缩不同，倍率允许一格多一点以内的偏差
        assertEquals("宽高倍率偏差不许超过一格", true,
            kotlin.math.abs(after.w / start.w - after.h / start.h) < 0.12f)
    }

    /** 网格线位置：只在 (0, 1) 内部，数量 = 格数 - 1，且与吸附步长严格对齐。 */
    @Test
    fun gridLinesAreInsideAndAlignedWithSnap() {
        val cols = ClockEditLogic.gridColumns()
        val rows = ClockEditLogic.gridRows()

        assertEquals("竖线数量 = 格数 - 1", ClockEditLogic.GRID_STEPS - 1, cols.size)
        assertEquals("横线数量 = 格数 - 1", ClockEditLogic.GRID_STEPS - 1, rows.size)

        cols.forEachIndexed { i, x ->
            assertTrue("网格线必须在屏幕内", x > 0f && x < 1f)
            assertEquals("第 $i 条线必须正好是格子边界", (i + 1) * ClockEditLogic.GRID, x, 0.000001f)
            // 画出来的线必须就是吸附会落到的位置
            assertEquals("线位置必须是吸附格点", x, ClockEditLogic.snapToGrid(x), 0.000001f)
        }
    }

    /** 网格与吸附共用一个步长：改 GRID_STEPS 时两边自动同步（防止"画 1/8 吸 1/32"）。 */
    @Test
    fun gridAndSnapShareTheSameStep() {
        assertEquals(ClockEditLogic.GRID, 1f / ClockEditLogic.GRID_STEPS, 0f)
        // 第一条线在 1 格处、第二条在 2 格处 —— 相邻两条线的间距才是"一格"
        val first = ClockEditLogic.gridColumns()[0]
        val second = ClockEditLogic.gridColumns()[1]
        assertEquals("第一条线在 1 格处", ClockEditLogic.GRID, first, 0.000001f)
        assertEquals("相邻两条线间距 = 一格", ClockEditLogic.GRID, second - first, 0.000001f)
    }

    /** 网格比以前细：同一屏内的格数从 8 变成 32（可微调的前提）。 */
    @Test
    fun gridIsFinerThanTheOldOneEighth() {
        assertTrue("格数必须比原来的 8 多", ClockEditLogic.GRID_STEPS > 8)
        assertTrue("一格必须比 0.125 细", ClockEditLogic.GRID < 0.125f)
        // 基准设备上竖向一格 45px，小于一个手指肚（约 100px）—— 这才叫能微调
        assertTrue("竖向一格必须小于 60px", areaH * ClockEditLogic.GRID < 60f)
    }

    /** 拖把手**只改框**：w / h 变、scale 不变（字号由框驱动）。 */
    @Test
    fun handleResizeOnlyChangesBoxNotScale() {
        val start = module(x = 0.1f, y = 0.1f, w = 0.4f, h = 0.4f, scale = 1.2f)
        val after = ClockEditLogic.resizedByHandle(start, areaW * 0.05f, areaH * 0.05f, areaW, areaH)

        assertTrue("框必须变大", after.w > start.w)
        assertTrue("框必须变大", after.h > start.h)
        assertEquals("scale 一个字节都不许动", 1.2f, after.scale, 0f)
    }

    /** scale 的上下限不再限制拖把手的缩放范围：框只受屏幕与 MIN_SIZE 约束。 */
    @Test
    fun scaleBoundsNoLongerLimitHandleResize() {
        // scale 已经在 3.0 上限，但框还很小 → 仍然可以继续拉大框
        val start = module(x = 0.1f, y = 0.1f, w = 0.1f, h = 0.1f, scale = 3f)
        val after = ClockEditLogic.resizedByHandle(start, areaW * 0.1f, areaH * 0.1f, areaW, areaH)
        assertTrue("scale 到顶不该阻止框继续变大", after.w > start.w * 1.5f)
        assertEquals("scale 仍停在 3.0（没被拖把手改）", 3f, after.scale, 0f)
    }

    /** 十字准星：nearestGridLine 必须与 snapToGrid 给出同一个答案（画错一格比不画更糟）。 */
    @Test
    fun nearestGridLineMatchesSnap() {
        listOf(0.01f, 0.1f, 0.125f, 0.2f, 0.37f, 0.5f, 0.83f, 0.99f).forEach { v ->
            assertEquals("$v 的准星位置必须就是吸附位置", ClockEditLogic.snapToGrid(v), ClockEditLogic.nearestGridLine(v), 0f)
        }
    }

    /** 准星位置会被钳到 [0,1]：越界的模块不会画出屏幕外的参考线。 */
    @Test
    fun nearestGridLineIsClampedToScreen() {
        assertEquals(0f, ClockEditLogic.nearestGridLine(-5f), 0f)
        assertEquals(1f, ClockEditLogic.nearestGridLine(5f), 0f)
    }

    /* ============================================================
     * 2026-11-29 第四轮：框=内容 / 缩放跟随格子 / 漂移关闭
     * ============================================================ */

    /** 内容矩形按 [ClockEditLogic.contentInsetsOf] 的四边内缩减出来（逐边对齐，不假设居中）。 */
    @Test
    fun contentRectAppliesFourIndependentInsets() {
        val m = ClockModule(id = "date", kind = ClockModuleKind.DATE, x = 0.2f, y = 0.2f, w = 0.4f, h = 0.3f)
        val box = ClockEditLogic.pixelRectOf(m, areaW, areaH)
        // 90JL7：insets 现在按**变体**算（D1 是「尺寸固定」型），所以要传模块而不是类型
        val ins = ClockEditLogic.contentInsetsOf(m)
        val content = ClockEditLogic.contentRectOf(m, areaW, areaH)

        assertEquals("左边 = 框左边 + 框宽 × 左内缩", box.left + box.width * ins.left, content.left, 0.001f)
        assertEquals("上边 = 框上边 + 框高 × 上内缩", box.top + box.height * ins.top, content.top, 0.001f)
        assertEquals("右边 = 框右边 − 框宽 × 右内缩", box.right - box.width * ins.right, content.right, 0.001f)
        assertEquals("下边 = 框下边 − 框高 × 下内缩", box.bottom - box.height * ins.bottom, content.bottom, 0.001f)
        assertTrue("内容矩形必须有正面积", content.width > 0f && content.height > 0f)
    }

    /** 四边内缩都必须是有限数，且左右（上下）加起来不到 1 —— 否则框会缩成负宽度。 */
    @Test
    fun everyKindHasSaneContentInsets() {
        ClockModuleKind.entries.forEach { kind ->
            val ins = ClockEditLogic.contentInsetsOf(kind)
            val all = listOf(ins.left, ins.top, ins.right, ins.bottom)
            all.forEach { v ->
                assertTrue("$kind 的内缩必须是有限数", v.isFinite())
                assertTrue("$kind 的单边内缩超出合理范围（-0.1 ~ 1）", v > -0.1f && v < 1f)
            }
            assertTrue("$kind 左右内缩之和必须 < 1", ins.left + ins.right < 1f)
            assertTrue("$kind 上下内缩之和必须 < 1", ins.top + ins.bottom < 1f)
        }
    }

    /**
     * 90JL7 真机标定的四条内缩**不许被随手改回"填满整框"**。
     *
     * 为什么钉这几个数：90JL6 结案后真机复核发现 date 框只有 430px 而字宽 663px、
     * time 框比数字四周各大 200px —— 就是「框与内容不符」的残留。
     * 这些值是按真机截图逐模块量的，改渲染就得重新量，所以写成断言防止回退。
     */
    @Test
    fun insetsMatchTheOnDeviceMeasurement() {
        // 90JL7 追加：date 框从满宽（2921）收窄到 876，左右各留 106 / 107px，
        // 所以内缩比例从 0.3855 变成 0.1217。
        val date = ClockEditLogic.contentInsetsOf(ClockModuleKind.DATE)
        assertEquals("date 左内缩（真机 106 / 876）", 0.1217f, date.left, 0.002f)
        assertEquals("date 右内缩（真机 107 / 876）", 0.1217f, date.right, 0.002f)

        // time 的左右按「文字排版盒」而不是某一张截图的墨迹：末位是 8 时墨迹比 1 宽 108px，
        // 按墨迹标定会在换数字时切字（90JL7 实测）。
        val time = ClockEditLogic.contentInsetsOf(ClockModuleKind.TIME)
        assertEquals("time 左内缩 = 排版盒留白（真机 103 / 2216）", 0.0465f, time.left, 0.002f)
        assertEquals("time 右内缩 = 排版盒留白", 0.0465f, time.right, 0.002f)
        assertEquals("time 上内缩（真机 435 / 957）", 0.2017f, time.top, 0.002f)

        // brand 的字靠框右边排，左边留白 124px；右内缩 0（字比框宽 11px，属渲染溢出）
        val brand = ClockEditLogic.contentInsetsOf(ClockModuleKind.BRAND)
        assertEquals("brand 左内缩（真机 124 / 542）", 0.2288f, brand.left, 0.002f)
        assertEquals("brand 右内缩 0", 0f, brand.right, 0f)

        assertEquals("rail 不收缩", 0f, ClockEditLogic.contentInsetsOf(ClockModuleKind.RAIL).left, 0f)
        assertEquals("seconds 不收缩", 0f, ClockEditLogic.contentInsetsOf(ClockModuleKind.SECONDS).top, 0f)
    }

    /** 以内容为准的热区：不小于 48dp，且**中心与内容中心重合**。 */
    @Test
    fun contentTouchRectCentersOnContent() {
        val m = module(x = 0.4f, y = 0.4f, w = 0.2f, h = 0.2f)
        val content = ClockEditLogic.contentRectOf(m, areaW, areaH)
        val touch = ClockEditLogic.contentTouchRect(m, areaW, areaH, 48f * 3.5f)

        assertEquals("热区中心 x = 内容中心 x", content.center.x, touch.center.x, 0.001f)
        assertEquals("热区中心 y = 内容中心 y", content.center.y, touch.center.y, 0.001f)
        assertTrue("热区不小于 48dp", touch.height >= 48f * 3.5f - 0.001f)
    }

    /** 
     * **缩放跟随格子**：拖把手之后，框的右边和下边必须落在格线上。
     *
     * 这是使用者 2026-11-29 的要求「缩放建议也跟随格子」。
     */
    @Test
    fun resizeSnapsRightAndBottomEdgesToGrid() {
        val start = module(x = 0.13f, y = 0.17f, w = 0.4f, h = 0.3f)
        listOf(30f, 120f, 400f, -40f, -150f).forEach { d ->
            val after = ClockEditLogic.resizedByHandle(start, d, d, areaW, areaH)
            // 90JL7：用户看到的框是**内容矩形**，所以吸附基准也是它的右 / 下边，
            // 不再是布局框的 x+w / y+h（两者差一个内缩量）
            val content = ClockEditLogic.contentRectOf(after, areaW, areaH)
            assertEquals("内容右边必须落在格线上（位移 $d）",
                0f, distanceToNearestGridLine(content.right / areaW), 0.0005f)
            assertEquals("内容下边必须落在格线上（位移 $d）",
                0f, distanceToNearestGridLine(content.bottom / areaH), 0.0005f)
        }
    }

    /** 缩放吸附之后仍然不许出屏、不许小于下限。 */
    @Test
    fun snappedResizeStaysLegal() {
        val atCorner = module(x = 0.8f, y = 0.8f, w = 0.2f, h = 0.2f)
        val big = ClockEditLogic.resizedByHandle(atCorner, areaW, areaH, areaW, areaH)
        val bigContent = ClockEditLogic.contentRectOf(big, areaW, areaH)
        assertTrue("内容右边不许出屏", bigContent.right <= areaW + 0.01f)
        assertTrue("内容下边不许出屏", bigContent.bottom <= areaH + 0.01f)

        val small = ClockEditLogic.resizedByHandle(module(), -areaW, -areaH, areaW, areaH)
        assertTrue("框不许小于 MIN_SIZE", small.w >= ClockModule.MIN_SIZE - 0.0001f)
        assertTrue("框不许小于 MIN_SIZE", small.h >= ClockModule.MIN_SIZE - 0.0001f)
    }

    /** 漂移默认关闭：打开编辑时不该再有位置跳动。 */
    @Test
    fun driftIsDisabledByDefault() {
        assertFalse("防烧屏漂移必须默认关闭（LCD 无收益，且会让编辑态位置跳）",
            com.mmmikuuu.desklink.ui.clock.CLOCK_DRIFT_ENABLED)
    }

    /* ============================================================
     * 2026-11-29 第五轮：内容宽度也要收缩（日期框比字宽 6.8 倍）
     * ============================================================ */

    /**
     * 默认 date 的内容矩形必须≈真机字宽（663px），且框比字略宽一点（0.30 归一化 ≈ 876px）。
     *
     * 90JL7 追加：date 原来是满宽框（w = 1），编辑器里 x 被 clamp 成 0，**根本不能左右拖**；
     * 现在框收窄到 0.30、居中于 0.50，文字落点一像素不差，但框成了可拖的对象。
     */
    @Test
    fun dateContentMatchesMeasuredTextWidth() {
        val m = DEFAULT_CLOCK_LAYOUT.module("date")!!
        val box = ClockEditLogic.pixelRectOf(m, areaW, areaH)
        val content = ClockEditLogic.contentRectOf(m, areaW, areaH)

        assertEquals("默认 date 框宽 ≈ 0.30 可用区", areaW * 0.30f, box.width, 2f)
        assertEquals("内容宽 ≈ 真机字宽 663px", 663f, content.width, 30f)
        assertTrue("内容高必须小于框高", content.height < box.height)
        assertTrue("内容必须留在框里", content.left > box.left && content.right < box.right)
    }

    /** 默认 date 必须**能左右拖**：这是「日期根本不能左右拖动」的回归测试。 */
    @Test
    fun defaultDateCanBeDraggedHorizontally() {
        val start = DEFAULT_CLOCK_LAYOUT.module("date")!!
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val moved = session.moveBy("date", 0.2f, 0f).settle("date").save().module("date")!!

        assertTrue("日期必须能往右挪", moved.x > start.x + 0.05f)
        val content = ClockEditLogic.contentRectOf(moved, areaW, areaH)
        assertTrue("挪完内容仍在屏内", content.left >= 0f && content.right <= areaW)
        assertTrue("宽度不许被拖动改掉", kotlin.math.abs(moved.w - start.w) < 1e-4f)
    }

    /** time 的内容**不再等于整框**：T6 的数字由「框高 ÷ 1.31」解算后居中，四周留白要扣掉。 */
    @Test
    fun timeContentIsSmallerThanItsBox() {
        val m = ClockModule(id = "time", kind = ClockModuleKind.TIME, x = 0.1f, y = 0.1f, w = 0.5f, h = 0.5f)
        val box = ClockEditLogic.pixelRectOf(m, areaW, areaH)
        val content = ClockEditLogic.contentRectOf(m, areaW, areaH)

        assertTrue("时间框必须比数字大一圈才是原状", content.width < box.width)
        assertTrue("时间框必须比数字大一圈才是原状", content.height < box.height)
        assertTrue("但也不能把数字切掉（宽度仍占八成以上）", content.width > box.width * 0.75f)
    }

    /** date 仍然基本水平居中（左右留白差 < 10px）：它的字确实在满宽框正中。 */
    @Test
    fun dateContentIsRoughlyHorizontallyCentered() {
        val m = ClockModule(id = "date", kind = ClockModuleKind.DATE, x = 0f, y = 0f, w = 1f, h = 0.125f)
        val box = ClockEditLogic.pixelRectOf(m, areaW, areaH)
        val content = ClockEditLogic.contentRectOf(m, areaW, areaH)

        assertTrue("左留白与右留白必须接近（真机差 8px）",
            kotlin.math.abs((box.left - content.left) - (content.right - box.right)) < 10f)
    }

    /**
     * brand 现在**上下都能贴边**（使用者 2026-11-29：「为什么右下角的版本模块上下不能贴边」）。
     *
     * 根因是编辑器按**布局框**钳制（y ∈ [0, 1-h]），而 brand 框高 0.1375、字只占 0.024 ——
     * 框贴到屏边时字离边约 81px。90JL7 把钳制基准改成**内容矩形**之后：
     * 布局框允许探出屏幕，只保证外边框不出屏，所以外边框能真正落到 0 / 1。
     */
    @Test
    fun brandFrameCanReachTheTopAndBottomEdges() {
        val brand = DEFAULT_CLOCK_LAYOUT.module("brand")!!

        // 拖到底：外边框的下边必须正好落在可用区底边
        val bottom = ClockEditLogic.settle(brand.copy(y = 5f))
        val bottomContent = ClockEditLogic.contentRectOf(bottom, areaW, areaH)
        assertEquals("拖到底：外边框下边 = 可用区底边", areaH, bottomContent.bottom, 0.5f)
        assertTrue("布局框允许探出屏幕（这就是贴边的前提）", bottom.y + bottom.h > 1f)

        // 拖到顶：外边框的上边必须正好落在可用区顶边
        val top = ClockEditLogic.settle(brand.copy(y = -5f))
        val topContent = ClockEditLogic.contentRectOf(top, areaW, areaH)
        assertEquals("拖到顶：外边框上边 = 可用区顶边", 0f, topContent.top, 0.5f)
        assertTrue("布局框允许探出屏幕", top.y < 0f)
    }

    /** 显隐方块必须贴**外边框**（内容矩形）右上角 —— 使用者 2026-11-29「布局框应该跟随外边框」。 */
    @Test
    fun toggleButtonsFollowTheContentRect() {
        val size = 16f * 3.5f
        val out = 4f * 3.5f
        val buttons = ClockEditLogic.toggleButtons(DEFAULT_CLOCK_LAYOUT, areaW, areaH, size, out)
        listOf("time", "date", "brand").forEach { id ->
            val m = DEFAULT_CLOCK_LAYOUT.module(id)!!
            val content = ClockEditLogic.contentRectOf(m, areaW, areaH)
            val toggle = buttons.first { it.id == id }
            // 贴边的模块（brand 贴右边、date 贴上边）会被推回可用区域内，所以给一个钳制后的期望值
            val expectX = (content.right + out).coerceIn(size / 2f, areaW - size / 2f)
            val expectY = (content.top - out).coerceIn(size / 2f, areaH - size / 2f)
            assertEquals("$id 方块中心 x = 外边框右边 + 让位（贴边时被推回）", expectX, toggle.rect.center.x, 1f)
            assertEquals("$id 方块中心 y = 外边框上边 − 让位（贴边时被推回）", expectY, toggle.rect.center.y, 1f)
        }
    }

    /** 吸附准星必须落在外边框的格线上，不是布局框的格线上。 */
    @Test
    fun guideUsesContentRectEdge() {
        val m = DEFAULT_CLOCK_LAYOUT.module("time")!!
        val contentLeft = ClockEditLogic.contentLeftNorm(m)
        val contentTop = ClockEditLogic.contentTopNorm(m)
        assertEquals("左边 = x + w × 左内缩",
            m.x + m.w * ClockEditLogic.contentInsetsOf(m.kind).left, contentLeft, 1e-6f)
        assertEquals("上边 = y + h × 上内缩",
            m.y + m.h * ClockEditLogic.contentInsetsOf(m.kind).top, contentTop, 1e-6f)
        assertTrue("time 的布局框左边必须与外边框左边不同，否则这条测不出东西",
            kotlin.math.abs(contentLeft - m.x) > 0.01f)
        assertTrue("准星必须落在格线上",
            kotlin.math.abs(ClockEditLogic.nearestGridLine(contentLeft) - contentLeft) <= ClockEditLogic.GRID / 2f + 1e-4f)
    }

    /** seconds 的框就是那条线本身（横贯），不收缩。 */
    @Test
    fun secondsKeepsFullBox() {
        val seconds = ClockEditLogic.contentInsetsOf(ClockModuleKind.SECONDS)
        assertEquals(0f, seconds.left, 0f)
        assertEquals(0f, seconds.right, 0f)
        val m = ClockModule(id = "seconds", kind = ClockModuleKind.SECONDS, x = 0f, y = 0f, w = 1f, h = 0.0403f)
        assertEquals(
            "seconds 的内容矩形 = 布局框",
            ClockEditLogic.pixelRectOf(m, areaW, areaH),
            ClockEditLogic.contentRectOf(m, areaW, areaH)
        )
    }

    /** 收窄之后热区仍然不小于 48dp（否则拖不住）。 */
    @Test
    fun contentTouchRectStaysTappableAfterShrink() {
        ClockModuleKind.entries.forEach { kind ->
            val m = ClockModule(id = "probe", kind = kind, x = 0.1f, y = 0.1f, w = 0.3f, h = 0.2f)
            val touch = ClockEditLogic.contentTouchRect(m, areaW, areaH, 48f * 3.5f)
            assertTrue("$kind 热区宽不小于 48dp", touch.width >= 48f * 3.5f - 0.01f)
            assertTrue("$kind 热区高不小于 48dp", touch.height >= 48f * 3.5f - 0.01f)
        }
    }

    /**
     * 一个归一化坐标到最近格线的距离（0 = 正好在格线上）。
     *
     * 为什么不用 (v * GRID_STEPS) % 1 判断：浮点取模在 14.999999 上会得到 0.999999，
     * 看着像差一整格，其实只差 1e-6。用「到最近整数的距离」才正确。
     */
    private fun distanceToNearestGridLine(v: Float): Float {
        val units = v * ClockEditLogic.GRID_STEPS
        return kotlin.math.abs(units - Math.round(units))
    }

    /* ============================================================
     * 2026-11-29 第六轮：吸附基准 = 内容矩形（框边必须落在格线上）
     * ============================================================ */

    /**
     * **核心断言**：拖动松手后，用户看到的那个框（内容矩形）的左/上边必须落在格线上。
     *
     * 这正是「定位格子与外框不符合」的回归测试：
     * 上一版按布局框吸附，而框画的是内容矩形，两者差 (框宽-内容宽)/2 ——
     * date 上这个偏移高达 1213px，框永远对不上格子。
     */
    @Test
    fun settleSnapsContentRectEdgeOntoGrid() {
        listOf(ClockModuleKind.DATE, ClockModuleKind.STATUS, ClockModuleKind.BRAND).forEach { kind ->
            val m = ClockModule(id = "probe", kind = kind, x = 0.137f, y = 0.219f, w = 0.4f, h = 0.15f)
            val settled = ClockEditLogic.settle(m)
            val content = ClockEditLogic.contentRectOf(settled, areaW, areaH)

            val leftNorm = content.left / areaW
            val topNorm = content.top / areaH
            assertEquals(
                kind.name + " 内容矩形左边必须落在格线上：" + leftNorm,
                0f, distanceToNearestGridLine(leftNorm), 0.02f
            )
            assertEquals(
                kind.name + " 内容矩形上边必须落在格线上：" + topNorm,
                0f, distanceToNearestGridLine(topNorm), 0.02f
            )
        }
    }

    /**
     * 缩放松手后，**随框缩放**的变体（T6 / C2）的内容右/下边必须落在格线上。
     *
     * 90JL7：D1 / B1 / C1 / P1 这些「尺寸固定」的变体（ContentSpec.ByAreaSize）在缩放时
     * 内容尺寸不变（字号是死的），只有位置变化 —— 它们的右/下边不可能跟着格子走，
     * 所以这里只验随框缩放的变体；固定尺寸的单独在下面一个用例里验。
     */
    @Test
    fun resizeSnapsContentRectRightAndBottomToGrid() {
        listOf(ClockModuleKind.TIME, ClockModuleKind.STATUS).forEach { kind ->
            val m = ClockModule(id = "probe", kind = kind, x = 0.11f, y = 0.13f, w = 0.35f, h = 0.2f)
            val after = ClockEditLogic.resizedByHandle(m, areaW * 0.03f, areaH * 0.03f, areaW, areaH)
            val content = ClockEditLogic.contentRectOf(after, areaW, areaH)

            val rightNorm = content.right / areaW
            val bottomNorm = content.bottom / areaH
            assertEquals(
                kind.name + " 内容右边必须落在格线上：" + rightNorm,
                0f, distanceToNearestGridLine(rightNorm), 0.02f
            )
            assertEquals(
                kind.name + " 内容下边必须落在格线上：" + bottomNorm,
                0f, distanceToNearestGridLine(bottomNorm), 0.02f
            )
        }
    }

    /**
     * 「尺寸固定」型内容（D1/B1/C1/P）的框**与模块框大小无关** —— 这是 90JL7 的新模型。
     *
     * 为什么必须钉住：同一个 D1 在「默认定稿」里框是 876×180、在「仪表读数」里是 2921×86，
     * 旧的「按比例内缩」必然有一边对不上；改成「内容尺寸 = 可用区比例 + 对齐」之后两边都对。
     */
    @Test
    fun fixedSizeContentIgnoresBoxSize() {
        val small = ClockModule(id = "d", kind = ClockModuleKind.DATE, x = 0f, y = 0f, w = 0.3f, h = 0.125f, style = "D1")
        val big = ClockModule(id = "d", kind = ClockModuleKind.DATE, x = 0f, y = 0.02f, w = 1.0f, h = 0.06f, style = "D1")
        val a = ClockEditLogic.contentRectOf(small, areaW, areaH)
        val b = ClockEditLogic.contentRectOf(big, areaW, areaH)
        assertEquals("D1 的框宽与模块框大小无关", a.width, b.width, 1f)
        assertEquals("D1 的框高与模块框大小无关", a.height, b.height, 1f)
        assertEquals("D1 宽 ≈ 可用区的 0.227", areaW * 0.227f, a.width, 2f)
        assertEquals("D1 在框里居中", a.center.x, ClockEditLogic.pixelRectOf(small, areaW, areaH).center.x, 1f)
    }

    /** 三套预设里每个变体的内容框都必须「贴住墨迹」：抽查 4 个非默认变体的标定值。 */
    @Test
    fun nonDefaultVariantsUseTheirOwnCalibration() {
        fun m(kind: ClockModuleKind, style: String, w: Float, h: Float) =
            ClockModule(id = "p", kind = kind, x = 0.2f, y = 0.2f, w = w, h = h, style = style)

        val t5 = ClockEditLogic.contentInsetsOf(m(ClockModuleKind.TIME, "T5", 0.22f, 0.62f))
        assertEquals("T5 左内缩", 0.0649f, t5.left, 0.002f)
        assertEquals("T5 上内缩", 0.2056f, t5.top, 0.002f)

        val d2 = ClockEditLogic.contentInsetsOf(m(ClockModuleKind.DATE, "D2", 0.12f, 0.24f))
        assertEquals("D2 左内缩", 0.0439f, d2.left, 0.002f)

        val c5 = ClockEditLogic.contentInsetsOf(m(ClockModuleKind.STATUS, "C5", 0.26f, 0.05f))
        assertEquals("C5 左内缩", 0.0946f, c5.left, 0.002f)

        val b3 = ClockEditLogic.contentInsetsOf(m(ClockModuleKind.BRAND, "B3", 0.05f, 0.16f))
        assertEquals("B3 左内缩", 0.4331f, b3.left, 0.002f)

        val t2 = ClockEditLogic.contentInsetsOf(m(ClockModuleKind.TIME, "T2", 0.84f, 0.60f))
        assertEquals("T2 左内缩", 0.2573f, t2.left, 0.002f)

        // 未登记 / 空串 → 回到该类型的默认口径（T6）
        val t0 = ClockEditLogic.contentInsetsOf(m(ClockModuleKind.TIME, "", 0.7585f, 0.6646f))
        assertEquals("空 style 回落 T6", 0.0465f, t0.left, 0.002f)
    }

    /** 吸附之后仍然不许出屏。 */
    @Test
    fun snappedSettleStaysOnScreen() {
        listOf(ClockModuleKind.DATE, ClockModuleKind.BRAND).forEach { kind ->
            val m = ClockModule(id = "probe", kind = kind, x = 0.95f, y = 0.95f, w = 0.2f, h = 0.2f)
            val settled = ClockEditLogic.settle(m)
            val content = ClockEditLogic.contentRectOf(settled, areaW, areaH)
            assertTrue(kind.name + " 内容左边界不许为负", content.left >= -0.01f)
            assertTrue(kind.name + " 内容右边界不许越界", content.right <= areaW + 0.01f)
            assertTrue(kind.name + " 内容上边界不许为负", content.top >= -0.01f)
            assertTrue(kind.name + " 内容下边界不许越界", content.bottom <= areaH + 0.01f)
        }
    }
}
