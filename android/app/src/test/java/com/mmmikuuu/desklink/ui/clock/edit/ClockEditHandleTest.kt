package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_LAYOUT
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_MODULES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 右下角拖拽把手的**纯逻辑**单测（任务 90JL5）。
 *
 * 一条 Composable 都不调：验的是 ClockEditLogic.resizeHandleRect / scaledByDrag / handleAt
 * 与 ClockEditTarget.handleRect 这几个普通函数。理由同 90JL4A：
 * 手势本身没法在 JVM 上跑，但「把手在哪、拖多少像素涨多少倍、贴边时会不会跑到屏外」
 * 全是可断言的 —— 而这几件事恰恰是肉眼最难发现的（20dp 在基准设备上是 70px）。
 *
 * 基准口径与协议一致：可用区域 2924 x 1440 px、560dpi（1dp = 3.5px）。
 */
class ClockEditHandleTest {

    /** 基准设备的可用区域宽（px）。 */
    private val areaW = 2924f

    /** 基准设备的可用区域高（px）。 */
    private val areaH = 1440f

    /** 基准设备的密度：1dp = 3.5px。 */
    private val density = Density(3.5f)

    /** 把手热区边长：20dp = 70px。 */
    private val handlePx = 20f * 3.5f

    /** 显隐方块边长：16dp = 56px。 */
    private val togglePx = 16f * 3.5f

    /**
     * 造一个只关心坐标 / 尺寸 / 字号的模块（其它字段给安全的默认值）。
     *
     * 90JL7 起用 **rail** 而不是 time：rail 的内容内缩全为 0，「框 == 内容」，
     * 于是下面这些「把手距框右边 4dp」之类的几何断言不必每次都去扣一个内缩量。
     * 这是刻意的取景，不是把断言放宽。
     */
    private fun module(
        id: String = "probe",
        x: Float = 0.25f,
        y: Float = 0.25f,
        w: Float = 0.25f,
        h: Float = 0.25f,
        scale: Float = 1f,
        visible: Boolean = true
    ): ClockModule = ClockModule(
        id = id,
        kind = ClockModuleKind.RAIL,
        visible = visible,
        x = x,
        y = y,
        w = w,
        h = h,
        scale = scale
    )

    /** 把一个模块包成编辑目标（不带把手，由被测函数自己算）。 */
    private fun target(m: ClockModule): ClockEditTarget =
        ClockEditTarget(id = m.id, module = m, hidden = !m.visible)

    /**
     * 按**真实链路**算出把手矩形：走 editTargets（它会先算显隐方块、再让把手避开）。
     *
     * 为什么不直接调 resizeHandleRect：那只是其中一环。用户实际能不能点到，
     * 取决于 editTargets 填进 ClockEditTarget.handleRect 的那一个 —— 单测就该测那一个。
     */
    private fun handleOf(m: ClockModule): Rect {
        val targets = ClockEditLogic.editTargets(
            layout = ClockLayout(modules = listOf(m.normalized())),
            editing = true,
            showHidden = true,
            areaWidth = areaW,
            areaHeight = areaH,
            density = density
        )
        return targets.first().handleRect!!
    }

    /** 直接调纯函数（不避让显隐方块），用于单测「默认位置」这类与方块无关的口径。 */
    private fun rawHandleOf(m: ClockModule): Rect =
        ClockEditLogic.resizeHandleRect(target(m), areaW, areaH, density)

    /** 两个矩形有没有重叠（边贴边不算重叠）。 */
    private fun overlaps(a: Rect, b: Rect): Boolean =
        a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    /* ============================================================
     * (1) 把手矩形在模块右下角内侧
     * ============================================================ */

    /** 热区边长恒为 20dp（基准设备 70px），不乘 scale、也不随模块大小变。 */
    @Test
    fun handleIsExactlyTwentyDp() {
        val handle = handleOf(module());
        assertEquals("把手宽必须是 20dp", handlePx, handle.width, 0.001f);
        assertEquals("把手高必须是 20dp", handlePx, handle.height, 0.001f);
    }

    /** 缩放系数变了，把手**不许**跟着变大变小（任务卡常见问题第 3 条：缩小后把手不能消失）。 */
    @Test
    fun handleSizeDoesNotFollowModuleScale() {
        val small = handleOf(module(scale = 0.5f));
        val big = handleOf(module(scale = 3f));
        assertEquals("缩到最小时把手仍是 20dp", handlePx, small.width, 0.001f);
        assertEquals("放到最大时把手仍是 20dp", handlePx, big.width, 0.001f);
    }

    /** 默认情况下把手**整块缩在模块框里侧**，而且贴着右下角。 */
    @Test
    fun handleSitsInsideTheBottomRightCornerOfTheModule() {
        val m = module(x = 0.25f, y = 0.25f, w = 0.5f, h = 0.5f)
        val box = ClockEditLogic.pixelRectOf(m, areaW, areaH)
        val handle = handleOf(m)

        // 整块都在框内（内侧）
        assertTrue("把手左边界要在模块框里", handle.left >= box.left);
        assertTrue("把手上边界要在模块框里", handle.top >= box.top);
        assertTrue("把手右边界要在模块框里", handle.right <= box.right);
        assertTrue("把手下边界要在模块框里", handle.bottom <= box.bottom);

        // 而且贴着右下角：向内只让 4dp（14px），不是随便摆在中间
        assertEquals("距右边只让 4dp", box.right - 14f, handle.right, 0.001f);
        assertEquals("距下边只让 4dp", box.bottom - 14f, handle.bottom, 0.001f);
    }

    /** 把手在右下角，**不在**右上角（显隐方块在那儿）也不在中间。 */
    @Test
    fun handleIsAtTheBottomRightNotTheTop() {
        val m = module(x = 0.25f, y = 0.25f, w = 0.5f, h = 0.5f)
        val box = ClockEditLogic.pixelRectOf(m, areaW, areaH)
        val handle = handleOf(m)
        assertTrue("把手必须在框的下半部分", handle.center.y > box.center.y);
        assertTrue("把手必须在框的右半部分", handle.center.x > box.center.x);
    }

    /* ============================================================
     * (2) 与右上角显隐方块热区不重叠
     * ============================================================ */

    /** 默认布局里每个模块：把手热区与自己的显隐方块热区**不重叠**。 */
    @Test
    fun handleNeverOverlapsTheToggleButton() {
        val toggles = ClockEditLogic.toggleButtons(
            layout = DEFAULT_CLOCK_LAYOUT,
            areaWidth = areaW,
            areaHeight = areaH,
            sizePx = togglePx,
            outPx = 4f * 3.5f
        )
        assertTrue("默认布局应当有 7 个显隐方块（90JL6 新增 rail）", toggles.size == 7);

        // 只验可见模块：隐藏模块本来就没有把手（验收标准点名「每个**可见**模块」）
        DEFAULT_CLOCK_MODULES.filter { it.visible }.forEach { m ->
            val handle = handleOf(m)
            val toggle = toggles.first { it.id == m.id }
            assertFalse(
                "模块 ${m.id} 的把手与显隐方块热区重叠了",
                overlaps(handle, toggle.rect)
            )
        }
    }

    /** 极端情形：模块很小、且贴右上角时，两套热区仍不许重叠（硬性要求 4 的守门用例）。 */
    @Test
    fun handleNeverOverlapsToggleEvenForTinyCornerModules() {
        // 一个又小又贴右上角的模块：显隐方块会被推回屏内，把手也在右上区域附近
        val m = module(x = 0.98f, y = 0f, w = 0.02f, h = 0.02f)
        val toggles = ClockEditLogic.toggleButtons(
            layout = ClockLayout(modules = listOf(m)),
            areaWidth = areaW,
            areaHeight = areaH,
            sizePx = togglePx,
            outPx = 4f * 3.5f
        )
        assertFalse(
            "极小模块上，把手与显隐方块的热区也不许重叠",
            overlaps(handleOf(m), toggles.first().rect)
        )
    }

    /* ============================================================
     * (3) 位移 -> scale 换算（放大 / 缩小 / 钳制边界）
     * ============================================================ */

    /** **往上拖 = 放大**：拖满一个可用区高，系数正好 +1.0。 */
    @Test
    fun draggingUpEnlargesByOneScreenHeight() {
        val next = ClockEditLogic.scaledByDrag(1f, -areaH, density, areaH);
        assertEquals("拖满一屏高应当 +1.0 倍", 2f, next, 0.0001f);
    }

    /** **往下拖 = 缩小**：拖满一个可用区高，系数正好 -1.0。 */
    @Test
    fun draggingDownShrinksByOneScreenHeight() {
        val next = ClockEditLogic.scaledByDrag(2f, areaH, density, areaH);
        assertEquals("往下拖满一屏高应当 -1.0 倍", 1f, next, 0.0001f);
    }

    /** 拖半屏 = 变化 0.5 倍（换算是否线性）。 */
    @Test
    fun dragIsLinearInScreenHeight() {
        assertEquals("拖半屏 = +0.5 倍", 1.5f, ClockEditLogic.scaledByDrag(1f, -areaH / 2f, density, areaH), 0.0001f);
        assertEquals("拖四分之一屏 = +0.25 倍", 1.25f, ClockEditLogic.scaledByDrag(1f, -areaH / 4f, density, areaH), 0.0001f);
    }

    /** 位移为 0 = 不变（按一下不动不会把字号动一下）。 */
    @Test
    fun zeroDeltaKeepsScale() {
        assertEquals("没动就什么都不改", 1.7f, ClockEditLogic.scaledByDrag(1.7f, 0f, density, areaH), 0f);
    }

    /** 上限：往上狂拖也只到 3.0。 */
    @Test
    fun dragUpIsClampedAtUpperBound() {
        val next = ClockEditLogic.scaledByDrag(1f, -areaH * 10f, density, areaH);
        assertEquals("放大上限就是 3.0", 3f, next, 0f);
        assertEquals("并且等于 ClockModule.SCALE_MAX", ClockModule.SCALE_MAX, next, 0f);
    }

    /** 下限：往下狂拖也只到 0.5。 */
    @Test
    fun dragDownIsClampedAtLowerBound() {
        val next = ClockEditLogic.scaledByDrag(1f, areaH * 10f, density, areaH);
        assertEquals("缩小下限就是 0.5", 0.5f, next, 0f);
        assertEquals("并且等于 ClockModule.SCALE_MIN", ClockModule.SCALE_MIN, next, 0f);
    }

    /** 已经在上限时继续往上拖仍是 3.0；回头往下拖会立刻开始变小（不迟滞）。 */
    @Test
    fun clampedAtBoundNoHysteresis() {
        assertEquals("顶到头了再往上拖还是 3.0", 3f, ClockEditLogic.scaledByDrag(3f, -areaH, density, areaH), 0f);
        assertEquals("往下一拖立刻开始变小", 2.9f, ClockEditLogic.scaledByDrag(3f, areaH * 0.1f, density, areaH), 0.0001f);
    }

    /** 不同屏幕密度下「拖满一屏高 = +1.0 倍」这个口径不变（按 dp 换算的意义所在）。 */
    @Test
    fun sameScreenHeightRatioAtAnyDensity() {
        val hdpi = Density(1.5f)
        val xxhdpi = Density(4f)
        // 同一块屏幕（像素高 1440）在两种"密度"下都是拖满 1440px -> +1.0 倍
        assertEquals(2f, ClockEditLogic.scaledByDrag(1f, -1440f, hdpi, 1440f), 0.0001f);
        assertEquals(2f, ClockEditLogic.scaledByDrag(1f, -1440f, xxhdpi, 1440f), 0.0001f);
    }

    /** 非法参数一律当作「不变」，不抛异常、也不把 scale 抹成 0。 */
    @Test
    fun invalidArgumentsAreIgnored() {
        val start = 1.5f
        assertEquals("NaN 位移不改 scale", start, ClockEditLogic.scaledByDrag(start, Float.NaN, density, areaH), 0f);
        assertEquals("无穷位移不改 scale", start, ClockEditLogic.scaledByDrag(start, Float.POSITIVE_INFINITY, density, areaH), 0f);
        assertEquals("可用区高为 0 不改 scale", start, ClockEditLogic.scaledByDrag(start, -100f, density, 0f), 0f);
        assertEquals("可用区高为负不改 scale", start, ClockEditLogic.scaledByDrag(start, -100f, density, -5f), 0f);
        assertEquals("密度非法不改 scale", start, ClockEditLogic.scaledByDrag(start, -100f, Density(0f), areaH), 0f);
    }

    /* ============================================================
     * (4) 贴边：把手被推回屏内
     * ============================================================ */

    /** 贴**右边**的模块（x + w == 1）：把手整体仍在可用区域内。 */
    @Test
    fun handleStaysOnScreenWhenModuleHugsTheRightEdge() {
        val m = module(x = 0.75f, y = 0.25f, w = 0.25f, h = 0.25f)
        assertEquals("前提：这个模块确实贴右", 1f, m.x + m.w, 0f);
        val handle = handleOf(m);
        assertTrue("贴右时把手不能被推出屏幕", handle.right <= areaW);
        assertEquals("而且要紧贴右边界（只偏移到自己装得下）", areaW, handle.right, 0.001f);
        assertTrue("左边也要在屏内", handle.left >= 0f);
    }

    /** 贴**下边**的模块（y + h == 1）：把手整体仍在可用区域内。 */
    @Test
    fun handleStaysOnScreenWhenModuleHugsTheBottomEdge() {
        val m = module(x = 0.25f, y = 0.75f, w = 0.25f, h = 0.25f)
        assertEquals("前提：这个模块确实贴下", 1f, m.y + m.h, 0f);
        val handle = handleOf(m);
        assertTrue("贴下时把手不能被推出屏幕", handle.bottom <= areaH);
        assertEquals("而且要紧贴下边界", areaH, handle.bottom, 0.001f);
    }

    /** 同时贴右下角：两个方向都要偏移，整块仍在屏内。 */
    @Test
    fun handleStaysOnScreenWhenModuleHugsTheCorner() {
        val m = module(x = 0.75f, y = 0.75f, w = 0.25f, h = 0.25f)
        val handle = handleOf(m);
        assertTrue("右下角模块的把手右边界要在屏内", handle.right <= areaW);
        assertTrue("右下角模块的把手下边界要在屏内", handle.bottom <= areaH);
    }

    /** 浮点误差：x + w 是 0.9999 这种「差一点点 1」时，也必须按贴边处理。 */
    @Test
    fun almostHuggingStillCountsAsHugging() {
        val m = module(x = 0.75f, y = 0.25f, w = 0.2499999f, h = 0.25f)
        val handle = handleOf(m);
        assertTrue("差一点点 1 也要按贴边处理", handle.right <= areaW + 0.001f);
    }

    /** 默认布局里的每一个模块（含贴满宽的秒线 / 日期）把手都在屏内。 */
    @Test
    fun everyDefaultModuleHasAReachableHandle() {
        // 只验可见模块（隐藏的 perf 没有把手，这是设计）
        DEFAULT_CLOCK_MODULES.filter { it.visible }.forEach { m ->
            val handle = handleOf(m);
            assertTrue("模块 ${m.id} 的把手左边界要在屏内", handle.left >= 0f);
            assertTrue("模块 ${m.id} 的把手右边界要在屏内", handle.right <= areaW);
            assertTrue("模块 ${m.id} 的把手上边界要在屏内", handle.top >= 0f);
            assertTrue("模块 ${m.id} 的把手下边界要在屏内", handle.bottom <= areaH);
        }
    }

    /* ============================================================
     * (5) 查看态 / 隐藏模块：handleRect 为空
     * ============================================================ */

    /** 查看态：editTargets 返回空列表，所以**不存在**任何带把手的目标。 */
    @Test
    fun viewingModeHasNoHandleAtAll() {
        val targets = ClockEditLogic.editTargets(
            layout = DEFAULT_CLOCK_LAYOUT,
            editing = false,
            showHidden = true,
            areaWidth = areaW,
            areaHeight = areaH,
            density = density
        )
        assertTrue("查看态不许产生任何编辑目标", targets.isEmpty());
        assertTrue("查看态也不许有任何把手", targets.none { it.handleRect != null });
    }

    /** 编辑态：可见模块**都有**把手，隐藏模块**都没有**。 */
    @Test
    fun editingModeGivesHandleToVisibleModulesOnly() {
        val targets = ClockEditLogic.editTargets(
            layout = DEFAULT_CLOCK_LAYOUT,
            editing = true,
            showHidden = true,
            areaWidth = areaW,
            areaHeight = areaH,
            density = density
        )
        assertEquals("编辑态收全部 7 个模块（含 90JL6 的 rail）", 7, targets.size);

        targets.filter { !it.hidden }.forEach { target ->
            assertNotNull("可见模块 ${target.id} 必须有把手", target.handleRect);
        }
        targets.filter { it.hidden }.forEach { target ->
            assertNull("隐藏模块 ${target.id} 不该有把手", target.handleRect);
        }
        // 默认布局里只有 perf 是隐藏的
        assertNull("perf 默认隐藏，所以没有把手", targets.first { it.id == "perf" }.handleRect);
    }

    /** 拿不到尺寸 / 密度时（老调用点、只关心 id 与 hidden 的场景）把手为 null。 */
    @Test
    fun targetsWithoutAreaSizeHaveNoHandle() {
        val targets = ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, editing = true);
        assertTrue("编辑态仍然收模块", targets.isNotEmpty());
        assertTrue("但没给尺寸就算不出把手", targets.all { it.handleRect == null });
    }

    /* ============================================================
     * (6) 命中分流：落在把手 vs 落在模块体
     * ============================================================ */

    /** 把手中心算命中把手；把手之外（哪怕还在模块框里）不算。 */
    @Test
    fun handleAtOnlyHitsInsideTheHandle() {
        val m = module(x = 0.25f, y = 0.25f, w = 0.5f, h = 0.5f)
        val handle = handleOf(m)
        val t = target(m).copy(handleRect = handle)

        assertTrue("把手中心必须命中", ClockEditLogic.handleAt(t, handle.center));
        assertTrue("把手左上角内侧一点也要命中", ClockEditLogic.handleAt(t, Offset(handle.left + 1f, handle.top + 1f)));
        assertFalse("把手左边一点就不算", ClockEditLogic.handleAt(t, Offset(handle.left - 1f, handle.center.y)));
        assertFalse("模块框中心不算把手", ClockEditLogic.handleAt(t, ClockEditLogic.pixelRectOf(m, areaW, areaH).center));
    }

    /** 没有把手的目标（隐藏模块 / 查看态）永远不命中把手 —— 分流的第一道判断不会误报。 */
    @Test
    fun targetWithoutHandleNeverMatchesHandle() {
        val m = module()
        val t = target(m);
        assertNull("前提：这个目标没有把手", t.handleRect);
        assertFalse("没有把手就永远不命中", ClockEditLogic.handleAt(t, Offset(100f, 100f)));
    }

    /* ============================================================
     * (7) 会话：拖把手只改 scale，不动 w / h
     * ============================================================ */

    /** **硬性要求 5**：resizeBy 只改 scale，w / h / x / y / visible / style / z 全不变。 */
    @Test
    fun resizeNeverTouchesBoxOrPosition() {
        val before = module(x = 0.125f, y = 0.25f, w = 0.5f, h = 0.375f, scale = 1f);
        val session = ClockEditSession.begin(ClockLayout(modules = listOf(before)));
        val after = session.resizeBy("probe", startScale = 1f, deltaPx = -areaH / 2f, density = density, areaHeight = areaH)
            .draft.modules.first();

        assertNotEquals("scale 必须变了", before.scale, after.scale);
        assertEquals("w 不许变", before.w, after.w, 0f);
        assertEquals("h 不许变", before.h, after.h, 0f);
        assertEquals("x 不许变", before.x, after.x, 0f);
        assertEquals("y 不许变", before.y, after.y, 0f);
        assertEquals("visible 不许变", before.visible, after.visible);
        assertEquals("style 不许变", before.style, after.style);
        assertEquals("z 不许变", before.z, after.z);
    }

    /** 拖把手改完能保存，也能取消（取消后逐字段回到进入编辑那一刻）。 */
    @Test
    fun resizeCanBeSavedAndCancelled() {
        val original = module(id = "probe", scale = 1f)
        val session = ClockEditSession.begin(ClockLayout(modules = listOf(original)));
        val edited = session.resizeBy("probe", 1f, -areaH, density, areaH);

        assertEquals("草稿里的 scale 已经是 2.0", 2f, edited.draft.modules.first().scale, 0.0001f);
        assertEquals("快照不许被碰", 1f, edited.snapshot.modules.first().scale, 0f);
        assertEquals("取消 = 回到 1.0", 1f, edited.cancel().modules.first().scale, 0f);
        assertEquals("保存 = 交草稿的 2.0", 2f, edited.save().modules.first().scale, 0.0001f);
    }

    /** 拖不存在的 id 不抛异常，会话原样返回。 */
    @Test
    fun resizeUnknownIdIsIgnored() {
        val session = ClockEditSession.begin(ClockLayout(modules = listOf(module())));
        val after = session.resizeBy("nope", 1f, -areaH, density, areaH);
        assertEquals("不存在的 id 不该改动任何模块", 1f, after.draft.modules.first().scale, 0f);
    }

    /** 把手缩放**不引入吸附**：松手后 settleScale 只钳 scale，坐标一个字节不动。 */
    @Test
    fun handleResizeDoesNotSnapPosition() {
        // 故意给一个不在 1/8 格点上的位置
        val m = module(x = 0.1234f, y = 0.4321f, w = 0.25f, h = 0.25f, scale = 1f)
        val session = ClockEditSession.begin(ClockLayout(modules = listOf(m)));
        val after = session
            .resizeBy("probe", 1f, -areaH / 2f, density, areaH)
            .settleScale("probe")
            .draft.modules.first();

        assertEquals("x 不许被吸附", 0.1234f, after.x, 0f);
        assertEquals("y 不许被吸附", 0.4321f, after.y, 0f);
        assertEquals("w 不许变", 0.25f, after.w, 0f);
        assertEquals("h 不许变", 0.25f, after.h, 0f);
        assertEquals("scale 变了才对", 1.5f, after.scale, 0.0001f);
    }
}
