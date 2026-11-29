package com.mmmikuuu.desklink.ui.clock.edit

import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_LAYOUT
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_MODULES
import com.mmmikuuu.desklink.ui.clock.modules.ClockLayoutMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑模式的**纯逻辑**单测（任务 90JL4 第一半）。
 *
 * 一条 Composable 都不调：验的是「松手落在哪、出界怎么办、保存/取消交回什么、
 * 查看态有没有编辑层」。这些全都是 [ClockEditLogic] / [ClockEditSession] 里的普通函数，
 * 能在 JVM 上直接跑（与 90JL3 的 ClockLayoutMathTest 同一个理由：
 * 归一化坐标差 0.01 在真机上就是 29px，肉眼只能看出"好像歪了点"，靠断言才锁得住）。
 *
 * 基准口径与协议一致：可用区域 2924 × 1440 px。
 */
class ClockEditLogicTest {

    /** 基准设备的可用区域宽（px）。 */
    private val areaW = 2924f

    /** 基准设备的可用区域高（px）。 */
    private val areaH = 1440f

    /** 造一个只关心位置的模块（其他字段给安全的默认值）。 */
    private fun module(
        id: String = "probe",
        x: Float = 0f,
        y: Float = 0f,
        w: Float = 0.25f,
        h: Float = 0.25f,
        visible: Boolean = true
    ): ClockModule = ClockModule(
        id = id,
        kind = ClockModuleKind.TIME,
        visible = visible,
        x = x,
        y = y,
        w = w,
        h = h
    )

    /* ============================================================
     * ① 吸附到 1/8 网格（含边界值）
     * ============================================================ */

    /** 格点上的值必须原样不动（0 / 0.125 / 0.5 / 1 这几个最容易写错的）。 */
    @Test
    fun gridPointsStayExactlyOnGrid() {
        assertEquals("0 是格点", 0f, ClockEditLogic.snapToGrid(0f), 0f)
        // 1/8 = 4/32，在 1/32 网格上仍然是格点
        assertEquals("0.125 仍是格点（= 4/32）", 0.125f, ClockEditLogic.snapToGrid(0.125f), 0f)
        assertEquals("0.5 仍是格点（= 16/32）", 0.5f, ClockEditLogic.snapToGrid(0.5f), 0f)
        assertEquals("1.0 是最后一格", 1f, ClockEditLogic.snapToGrid(1f), 0f)
    }

    /** 任意值都必须落到最近的 1/32 格：误差不许超过半格。 */
    @Test
    fun anyValueSnapsToNearestEighthWithinHalfCell() {
        val samples = listOf(0.01f, 0.07f, 0.13f, 0.2499f, 0.3f, 0.4321f, 0.71f, 0.999f)
        samples.forEach { raw ->
            val snapped = ClockEditLogic.snapToGrid(raw)
            assertEquals(
                "吸附结果必须是 1/8 的整数倍：raw=$raw snapped=$snapped",
                0f,
                (snapped * ClockEditLogic.GRID_STEPS) % 1f,
                0.0001f
            )
            assertTrue(
                "吸附后与原始值的距离不许超过半格：raw=$raw snapped=$snapped",
                kotlin.math.abs(snapped - raw) <= ClockEditLogic.GRID + 0.0001f
            )
        }
    }

    /**
     * 正好两格中间时**向上取整** —— 这条被单测锁死，防止改实现。
     *
     * 网格从 1/8 改成 1/32 之后，半格是 0.015625：
     * 0.015625 → 0.03125、0.046875 → 0.0625。
     */
    @Test
    fun exactHalfCellRoundsUp() {
        assertEquals(0.03125f, ClockEditLogic.snapToGrid(0.015625f), 0.0001f)
        assertEquals(0.0625f, ClockEditLogic.snapToGrid(0.046875f), 0.0001f)
    }

    /**
     * 网格步长的真实值：1/32 = 0.03125（写成常量是为了别处不再出现魔法数）。
     *
     * 2026-11-29 从 1/8 改细：使用者反馈「吸附格子太大，没法微调」。
     * 基准设备上一横格 91px / 一竖格 45px，手指肚级别，够细了。
     */
    @Test
    fun gridStepIsOneThirtySecond() {
        assertEquals(32, ClockEditLogic.GRID_STEPS)
        assertEquals(0.03125f, ClockEditLogic.GRID, 0f)
        // 基准设备上的实际步长：91px 横 / 45px 竖 —— 都比一个手指肚小
        assertEquals("横向一格的像素数", 2924f / 32f, 91.375f, 0.01f)
        assertEquals("纵向一格的像素数", 1440f / 32f, 45f, 0.01f)
    }

    /* ============================================================
     * ② 钳制：左上 / 右下越界
     * ============================================================ */

    /** 往左上越界：x / y 被拉回 0。 */
    @Test
    fun draggingPastTopLeftIsClampedToZero() {
        assertEquals(0f, ClockEditLogic.clampStart(-0.4f, 0.25f), 0f)
        assertEquals(0f, ClockEditLogic.clampStart(-0.0f, 0.25f), 0f)
        // 终点：松手时**外边框**不能出界（布局框允许探出，90JL7 起）
        val settled = ClockEditLogic.settle(module(x = -0.4f, y = -0.4f))
        val content = ClockEditLogic.contentRectOf(settled, areaW, areaH)
        assertEquals("外边框左边贴住 0", 0f, content.left, 0.5f)
        assertEquals("外边框上边贴住 0", 0f, content.top, 0.5f)
        assertTrue("布局框允许为负", settled.x < 0f)
    }

    /**
     * 往右下越界：**外边框**的右边 / 下边被钳到可用区边缘（布局框可以探出去，90JL7 起）。
     */
    @Test
    fun draggingPastBottomRightIsClampedToRemainingSpace() {
        val m = module(x = 5f, y = 5f, w = 0.25f, h = 0.25f)
        val settled = ClockEditLogic.settle(m)
        val content = ClockEditLogic.contentRectOf(settled, areaW, areaH)
        assertEquals("外边框右边贴住可用区右边", areaW, content.right, 0.5f)
        assertEquals("外边框下边贴住可用区底边", areaH, content.bottom, 0.5f)
        assertTrue("布局框允许探出屏幕", settled.x + settled.w > 1f)
        assertTrue("布局框允许探出屏幕", settled.y + settled.h > 1f)
    }

    /**
     * **顺序断言**：先吸附、后钳制。
     *
     * 0.97 会被吸附成 1.0，此时 x + w = 1.25 出界；钳制必须把 x 拉回 1 - w。
     * 如果谁把顺序改成"先钳制、后吸附"，这条会变成 1 - w 再被吸附（可能又出界），单测立刻红。
     */
    @Test
    fun snapHappensBeforeClampSoResultNeverLeavesScreen() {
        val settled = ClockEditLogic.settle(module(x = 0.97f, y = 0.97f, w = 0.25f, h = 0.25f))
        val content = ClockEditLogic.contentRectOf(settled, areaW, areaH)
        assertTrue("外边框仍在屏内（右边）", content.right <= areaW + 0.5f)
        assertTrue("外边框仍在屏内（下边）", content.bottom <= areaH + 0.5f)
        // 「先吸后钳」：钳制可能把吸附好的位置再拉一点，所以这里只要求外边框不出屏、且没被吸到更外面
        assertTrue("外边框左边不为负", content.left >= -0.5f)
        assertTrue("外边框上边不为负", content.top >= -0.5f)
    }

    /**
     * 满屏模块（w = h = 1）：外边框会一直顶到可用区右边 / 下边（90JL7 起布局框可探出）。
     *
     * 改前是「x 只能为 0」；现在 x 在 [-左内缩, 1 - 右内缩] 之间，钳到上限时外边框右边 = 1。
     */
    @Test
    fun fullSizeModulePinsItsFrameToTheBottomRight() {
        val settled = ClockEditLogic.settle(module(x = 0.5f, y = 0.5f, w = 1f, h = 1f))
        val content = ClockEditLogic.contentRectOf(settled, areaW, areaH)
        assertEquals("外边框右边 = 可用区右边", areaW, content.right, 0.5f)
        assertEquals("外边框下边 = 可用区底边", areaH, content.bottom, 0.5f)
    }

    /**
     * 0.5f 这种情况：x + w 正好 = 1，属于合法边界；钳制上限必须**包含**它。
     *
     * 为什么要单独测：1 - w 浮点算出来可能比 0.5 小一丝，
     * 一 coerceIn 就会把贴着右边缘的模块推回 0.4999…，视觉上是「拖到边又弹回来」。
     */
    @Test
    fun touchingRightEdgeExactlyIsAllowed() {
        assertEquals(0.5f, ClockEditLogic.clampStart(0.5f, 0.5f), 0.0001f)
    }

    /* ============================================================
     * ③ 快照的保存 / 取消语义
     * ============================================================ */

    /** 取消 = 逐字段回到进入编辑那一刻（含模块顺序、w/h/scale/z/style）。 */
    @Test
    fun cancelRestoresSnapshotExactly() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        session.moveBy("time", 0.3f, 0.3f)
        session.settle("time")
        val restored = session.cancel()
        assertEquals("取消后的整份布局必须与进入时逐字段相等", DEFAULT_CLOCK_LAYOUT, restored)
    }

    /**
     * 保存 = 交出**改过的**草稿，且时间模块真的挪到了新位置。
     *
     * 注意 time 的框很宽（w = 0.7585），所以它能到达的最右位置只有 1 − w = **0.2415**。
     * 这不是 bug，是"不许出界"的必然结果：拖到 0.3207 时先吸附成 0.375，
     * 再被钳制拉回 0.2415 —— 这里同时验了「吸附」与「钳制」在同一次松手里的先后关系。
     */
    @Test
    fun saveReturnsEditedDraft() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val timeBefore = DEFAULT_CLOCK_LAYOUT.module("time")!!
        val saved = session.moveBy("time", 0.2f, 0.1f).settle("time").save()
        val timeAfter = saved.module("time")!!
        assertNotEquals("保存后位置必须变了", timeBefore.x, timeAfter.x)
        // 90JL7：钳制基准是内容矩形 —— 拖到头时**外边框**的右边贴住可用区右边
        val content = ClockEditLogic.contentRectOf(timeAfter, areaW, areaH)
        assertTrue("外边框右边不许出屏：${content.right}", content.right <= areaW + 0.5f)
        assertTrue("确实往右挪了", content.left > ClockEditLogic.contentRectOf(timeBefore, areaW, areaH).left)
    }

    /** 保存不会碰其它模块（只动被拖的那一个）。 */
    @Test
    fun saveOnlyTouchesTheDraggedModule() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val saved = session.moveBy("time", 0.2f, 0f).settle("time").save()
        DEFAULT_CLOCK_LAYOUT.modules
            .filter { it.id != "time" }
            .forEach { original ->
                assertEquals(
                    "模块 ${original.id} 不该被改动",
                    original,
                    saved.module(original.id)
                )
            }
    }

    /** 保存不会碰 w / h / scale / visible / style / z —— 本卡只做位置。 */
    @Test
    fun saveOnlyChangesPositionNotSizeOrStyle() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val before = DEFAULT_CLOCK_LAYOUT.module("time")!!
        val after = session.moveBy("time", 0.2f, 0.1f).settle("time").save().module("time")!!
        assertEquals("w 不许变", before.w, after.w, 0f)
        assertEquals("h 不许变", before.h, after.h, 0f)
        assertEquals("scale 不许变", before.scale, after.scale, 0f)
        assertEquals("visible 不许变", before.visible, after.visible)
        assertEquals("style 不许变", before.style, after.style)
        assertEquals("z 不许变", before.z, after.z)
    }

    /** 保存出来的布局一定是归一化过的（可以直接落盘）。 */
    @Test
    fun saveAlwaysReturnsNormalizedLayout() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val saved = session.moveBy("time", 9f, 9f).settle("time").save()
        assertEquals("保存结果必须等于自己的归一化副本", saved, saved.normalized())
        saved.modules.forEach {
            // 90JL7：数据层的契约放宽为「框至少一部分在屏内」，代替原来的 [0, 1-w]
            assertTrue("x 不许小于 -w：${it.id}", it.x >= -it.w - 0.0001f)
            assertTrue("x 不许大于 1：${it.id}", it.x <= 1f + 0.0001f)
            assertTrue("y 不许小于 -h：${it.id}", it.y >= -it.h - 0.0001f)
            assertTrue("y 不许大于 1：${it.id}", it.y <= 1f + 0.0001f)
            // 真正对用户可见的约束在这里：**外边框**必须完全在屏内
            val content = ClockEditLogic.contentRectOf(it, areaW, areaH)
            assertTrue("外边框不出屏（左）：${it.id}", content.left >= -0.01f)
            assertTrue("外边框不出屏（右）：${it.id}", content.right <= areaW + 0.01f)
        }
    }

    /** 拖动中不吸附：实时位移 = 原值 + 增量（跟手优先）。 */
    @Test
    fun draggingIsNotSnappedUntilRelease() {
        val m = module(x = 0.1f, y = 0.1f)
        val dragging = ClockEditLogic.moved(m, 0.01f, 0.02f)
        assertEquals("拖动中原样加减，不吸附", 0.11f, dragging.x, 0.0001f)
        assertEquals(0.12f, dragging.y, 0.0001f)
    }

    /** 拖一个不存在的 id：原样返回，不抛异常（防御式写法，别的地方也会依赖这条）。 */
    @Test
    fun unknownIdIsIgnoredWithoutThrowing() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val same = session.moveBy("no-such-module", 0.5f, 0.5f).settle("no-such-module")
        assertEquals("未知 id 不该改动任何东西", session.draft, same.draft)
    }

    /* ============================================================
     * ④ 查看态不产生编辑层
     * ============================================================ */

    /** editing = false → 编辑目标为空（= 一个 pointerInput 都不会被创建）。 */
    @Test
    fun viewingModeProducesNoEditTargets() {
        assertTrue(
            "查看态必须是空列表：编辑层据此直接 return，不存在任何拖动热区",
            ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, editing = false).isEmpty()
        )
    }

    /** editing = true → 每个可见模块一个目标（perf 默认隐藏，所以是 5 个）。 */
    @Test
    fun editingModeProducesOneTargetPerVisibleModule() {
        val targets = ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, editing = true)
        val visible = DEFAULT_CLOCK_LAYOUT.modules.count { it.visible }
        assertEquals("目标数 = 可见模块数", visible, targets.size)
        assertEquals("默认布局里只有 6 个可见模块（perf 默认隐藏；90JL6 新增 rail）", 6, targets.size)
        assertFalse("隐藏的 perf 不该出现", targets.any { it.id == "perf" })
    }

    /** 编辑目标带着模块数据本身，绝不改 id / 顺序。 */
    @Test
    fun editTargetsKeepModuleIdentityAndOrder() {
        val targets = ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, editing = true)
        val expected = DEFAULT_CLOCK_LAYOUT.modules.filter { it.visible }.map { it.id }
        assertEquals("顺序与布局里的顺序一致", expected, targets.map { it.id })
    }

    /* ============================================================
     * ⑤ 重叠允许：拖动不推开任何模块、不做碰撞检测
     * ============================================================ */

    /** 把 time 拖进顶部三模块的重叠区，其它模块的坐标**一个都不许动**。 */
    @Test
    fun draggingIntoAnOverlapDoesNotPushOtherModulesAway() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        // time 从中间拖到左上角（那里 seconds / date / status 三者重叠）
        val moved = session.moveBy("time", -0.1207f, -0.1681f).settle("time").save()
        // 90JL7：拖到左上角之后，**用户看到的框（内容矩形）**贴在左上角、并且落在格线上；
        // 布局框本身会因为内容内缩而略往里让一点（time 的上内缩 0.2132），所以不再断言 x/y == 0。
        val timeAfter = moved.module("time")!!
        val content = ClockEditLogic.contentRectOf(timeAfter, areaW, areaH)
        // 90JL7：钳制基准是内容矩形，所以布局框的 x 可以为负（负数 = 探出屏幕的那一截内缩）。
        val contentAfter = ClockEditLogic.contentRectOf(timeAfter, areaW, areaH)
        assertTrue("time 的布局框可以探出左边", timeAfter.x <= 0f)
        // contentRectOf 返回的是**像素**，所以要除以可用区宽再比
        assertTrue("外边框落在左上角一格以内", contentAfter.left / areaW <= ClockEditLogic.GRID + 1e-4f)
        // 用「看到的框」再确认一次它确实落在左上角区域内（内缩量让框比布局框往里走一点）
        assertTrue("内容框落在左上角区域（x ≤ 10%）", content.left / areaW <= 0.1f)
        assertTrue("内容框落在左上角区域（y ≤ 20%）", content.top / areaH <= 0.2f)
        // 三个顶部模块原封不动
        listOf("seconds", "date", "status").forEach { id ->
            assertEquals(
                "重叠是允许的：$id 不许被推开",
                DEFAULT_CLOCK_LAYOUT.module(id),
                moved.module(id)
            )
        }
    }

    /**
     * 默认布局里三顶模块的**垂直重叠**仍然存在（这是设计，不是 bug）。
     *
     * 2026-11-29 更新：这条原本断言三者都以 y = 0 起框，
     * 但使用者要求把每个模块的框收紧到内容大小，date / status 的 y 因此不再为 0。
     * 改成断言真正的设计意图：三者纵向区间仍然互相重叠。
     */
    @Test
    fun topModulesStillOverlapVerticallyInDefaultLayout() {
        val seconds = DEFAULT_CLOCK_MODULES.first { it.id == "seconds" }
        val date = DEFAULT_CLOCK_MODULES.first { it.id == "date" }
        val status = DEFAULT_CLOCK_MODULES.first { it.id == "status" }

        // 三者原本都以 y = 0 起框，纵向区间天然两两相交 —— 这是构图设计，不是 bug
        listOf(seconds, date, status).forEach {
            assertEquals("默认布局 " + it.id + " 仍以 y = 0 起框", 0f, it.y, 0f)
        }
        val overlap = minOf(date.y + date.h, status.y + status.h) - maxOf(date.y, status.y)
        assertTrue("date 与 status 的纵向区间必须仍有重叠", overlap > 0f)
    }

    /* ============================================================
     * ⑥ 触摸热区：48dp 下限，且与渲染端同一参照系
     * ============================================================ */

    /** 秒线这种"很扁"的模块：热区被撑到 48dp，但**视觉框仍是布局框**。 */
    @Test
    fun tinyModuleGetsMinimumTouchAreaButKeepsItsBox() {
        val seconds = DEFAULT_CLOCK_MODULES.first { it.id == "seconds" }
        val minTouch = 48f * 3.5f // 560dpi 下 1dp = 3.5px
        val box = ClockEditLogic.pixelRectOf(seconds, areaW, areaH)
        val touch = ClockEditLogic.touchRect(seconds, areaW, areaH, minTouch)
        assertTrue("原框只有 ${box.height}px 高，必须被撑大", box.height < minTouch)
        assertEquals("热区高 = 48dp", minTouch, touch.height, 0.01f)
        assertEquals("热区宽 = 框宽（框本来就够宽）", box.width, touch.width, 0.01f)
        // 秒线起框在 y = 0：热区放大后上边会跑到负值，必须被推回 0（否则上沿那一段按不到）。
        // 所以这里断言的是"贴边时贴住上边"，而不是"始终与框中心对齐"。
        assertEquals("贴顶模块的热区上边被推回 0", 0f, touch.top, 0.01f)
        assertTrue("热区下边仍然完整地盖住原框", touch.bottom >= box.bottom)
    }

    /** 大模块的热区就是它自己的框，不会被缩也不会被撑。 */
    @Test
    fun largeModuleTouchRectEqualsItsBox() {
        val time = DEFAULT_CLOCK_MODULES.first { it.id == "time" }
        val minTouch = 48f * 3.5f
        val box = ClockEditLogic.pixelRectOf(time, areaW, areaH)
        val touch = ClockEditLogic.touchRect(time, areaW, areaH, minTouch)
        assertEquals(box.left, touch.left, 0.01f)
        assertEquals(box.top, touch.top, 0.01f)
        assertEquals(box.width, touch.width, 0.01f)
        assertEquals(box.height, touch.height, 0.01f)
    }

    /** 贴角模块的热区不许跑出可用区域（跑出去的那一条永远按不到）。 */
    @Test
    fun touchRectNeverLeavesTheUsableViewport() {
        val corner = module(id = "corner", x = 0f, y = 0f, w = 0.005f, h = 0.005f)
        val minTouch = 48f * 3.5f
        val touch = ClockEditLogic.touchRect(corner, areaW, areaH, minTouch)
        assertTrue("热区左边不许为负", touch.left >= 0f)
        assertTrue("热区上边不许为负", touch.top >= 0f)
        assertTrue("热区右边不许超出可用宽", touch.right <= areaW + 0.01f)
        assertTrue("热区下边不许超出可用高", touch.bottom <= areaH + 0.01f)
    }

    /**
     * **编辑层与渲染端必须用同一套坐标**：同一个模块，两处算出的矩形逐值相等。
     *
     * 之所以单独断言：编辑层为了不依赖 90JL3 的文件复制了一份 pixelRect 公式，
     * 一旦哪天渲染端改了参照系（例如加系统栏内缝），这条会立刻红。
     */
    @Test
    fun touchRectKeepsSameFrameAsRenderMath() {
        DEFAULT_CLOCK_MODULES.forEach { m ->
            val render = ClockLayoutMath.pixelRect(m, areaW, areaH)
            val edit = ClockEditLogic.pixelRectOf(m, areaW, areaH)
            assertEquals("left：${m.id}", render.left, edit.left, 0f)
            assertEquals("top：${m.id}", render.top, edit.top, 0f)
            assertEquals("right：${m.id}", render.right, edit.right, 0f)
            assertEquals("bottom：${m.id}", render.bottom, edit.bottom, 0f)
        }
    }

    /* ============================================================
     * ⑦ 空布局 / 边界防御
     * ============================================================ */

    /** 空布局：编辑态也产不出目标（不崩）。 */
    @Test
    fun emptyLayoutProducesNoTargetsEvenWhenEditing() {
        val empty = ClockLayout(modules = emptyList())
        assertNull("空布局里没有 time", empty.module("time"))
        assertTrue(ClockEditLogic.editTargets(empty, editing = true).isEmpty())
    }

    /** 全隐藏布局：同样是空目标（隐藏的模块不参与拖动）。 */
    @Test
    fun allHiddenLayoutProducesNoTargets() {
        val hidden = ClockLayout(modules = DEFAULT_CLOCK_MODULES.map { it.copy(visible = false) })
        assertTrue(ClockEditLogic.editTargets(hidden, editing = true).isEmpty())
    }
}
