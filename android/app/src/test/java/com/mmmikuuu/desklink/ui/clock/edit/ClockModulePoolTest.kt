package com.mmmikuuu.desklink.ui.clock.edit

import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockVariants
import com.mmmikuuu.desklink.ui.clock.edit.ClockModulePool.addingModule
import com.mmmikuuu.desklink.ui.clock.edit.ClockModulePool.removingModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑页**自由增减模块**的纯逻辑单测（任务 90JL10）。
 *
 * 一条 Composable 都不调：面板长什么样没法在 JVM 上断言，但「新模块的 id 是什么、
 * 落在哪、删得掉删不掉」全是普通函数的输出。理由与 90JL4 / 90JL5 / 90JL9A 一致。
 *
 * 四组硬性用例（对应任务卡第 6 条）：
 * 1. **id 唯一** —— 连加三个 date → date / date#2 / date#3（另有"删了再加不撞"的补充用例）；
 * 2. **新模块在屏内** —— 7 种 kind 逐个断言 x / y / w / h 合法；
 * 3. **删到只剩一个时拒绝并给原因** —— 拒绝的是最后一个，且布局一个字节都没动；
 * 4. **删除不存在的 id 幂等** —— 不抛异常、布局原样、removed 为 null。
 *
 * 基准口径与协议一致：可用区域 2924 x 1440 px、560dpi（1dp = 3.5px）。
 */
class ClockModulePoolTest {

    /** 基准设备的可用区域宽（px）：用于"删除小叉位置"那组用例。 */
    private val areaW = 2924f

    /** 基准设备的可用区域高（px）。 */
    private val areaH = 1440f

    /** 基准设备密度：1dp = 3.5px。 */
    private val dp = 3.5f

    /** 全部 7 个模块类型（顺序与模块池注册的清单一致）。 */
    private val allKinds = ClockModulePool.kinds

    /** 造一个最小可用的模块（只用于搭布局）。 */
    private fun module(
        id: String,
        kind: ClockModuleKind = ClockModuleKind.TIME,
        x: Float = 0.2f,
        y: Float = 0.2f,
        w: Float = 0.3f,
        h: Float = 0.2f
    ): ClockModule = ClockModule(
        id = id,
        kind = kind,
        visible = true,
        x = x,
        y = y,
        w = w,
        h = h,
        scale = 1f,
        z = 30,
        style = ""
    )

    /** 只装一个模块的布局（"删到最后一个"的起点）。 */
    private fun singleModuleLayout(): ClockLayout =
        ClockLayout(modules = listOf(module("time", ClockModuleKind.TIME)))

    /* ============================================================
     * id 唯一：连加三个 date → date / date#2 / date#3
     * ========================================================== */

    /**
     * 任务卡原文的用例：在**空列表**里连加三个 date。
     *
     * 为什么从空列表开始：默认布局里本来就有一个 date，从它开始的话第一个新 date
     * 会直接变成 date#2，读用例的人容易误以为"第一个永远带后缀"。
     * 真实默认布局的场景由下一条 addingOnTopOfDefaultLayoutNeverCollides 覆盖。
     */
    @Test
    fun addingThreeDatesGivesUniqueIds() {
        val ids = mutableListOf<String>()
        var existing: List<ClockModule> = emptyList()
        repeat(3) {
            val created = ClockModulePool.defaultModule(ClockModuleKind.DATE, existing)
            ids += created.id
            existing = existing + created
        }
        assertEquals(listOf("date", "date#2", "date#3"), ids)
        assertEquals(3, ids.toSet().size)
    }

    /**
     * 叠加在**真实默认布局**上也永远不撞（7 种 kind 各连加两个）。
     *
     * 这条比上一条更接近现场：默认布局里 7 种 kind 各已有一个（id 与 kind 同名），
     * 所以第一次新加的应该是 date#2 而不是 date。
     */
    @Test
    fun addingOnTopOfDefaultLayoutNeverCollides() {
        var layout = ClockLayout()
        allKinds.forEach { kind ->
            repeat(2) {
                val created = ClockModulePool.defaultModule(kind, layout.modules)
                layout = layout.copy(modules = layout.modules + created)
            }
        }
        val ids = layout.modules.map { it.id }
        assertEquals("id 数量必须等于模块数量（有重复就说明 id 撞了）", ids.size, ids.toSet().size)
        assertTrue("date#2 应该在", "date#2" in ids)
        assertTrue("date#3 应该在", "date#3" in ids)
        assertTrue("time#2 应该在", "time#2" in ids)
    }

    /**
     * **删掉中间那个之后再加**不许撞上还活着的 id。
     *
     * 这是"数量 + 1"写法最容易踩的坑：三个 date 变成 date / date#2 / date#3，
     * 删掉中间的 date#2 之后数量是 2，数量 + 1 = #3 —— 而 #3 还活着。
     * 本实现只认"有没有人用"，所以这里必须给出 #2。
     */
    @Test
    fun addingAfterRemovingMiddleStillAvoidsCollision() {
        var layout = ClockLayout(modules = emptyList())
        repeat(3) {
            layout = layout.copy(
                modules = layout.modules + ClockModulePool.defaultModule(ClockModuleKind.DATE, layout.modules)
            )
        }
        val removed = ClockModulePool.removeModule(layout, "date#2")
        assertTrue(removed is ModuleRemoveResult.Removed)
        layout = removed.layout
        assertEquals(listOf("date", "date#3"), layout.modules.map { it.id })

        val created = ClockModulePool.defaultModule(ClockModuleKind.DATE, layout.modules)
        assertEquals("date#2", created.id)
        assertFalse(created.id in layout.modules.map { it.id })
    }

    /* ============================================================
     * 新模块在屏内：7 种 kind 逐个断言 x / y / w / h 合法
     * ========================================================== */

    /**
     * 每个 kind 的新模块都必须**整块落在屏内**，并且尺寸 = 推荐最小尺寸 × 1.5。
     *
     * 逐条断言（协议 §2.4 的不变量）：0 ≤ x、0 ≤ y、w / h 在 [MIN_SIZE, 1]、
     * x + w ≤ 1、y + h ≤ 1。另外断言"尺寸确实是 × 1.5"，
     * 因为那是产品口径的一部分（新模块要一眼看得清），不是随手可调的魔法数。
     */
    @Test
    fun newModuleAlwaysFitsOnScreen() {
        val existing = ClockLayout().modules
        allKinds.forEach { kind ->
            val m = ClockModulePool.defaultModule(kind, existing)
            val tag = "kind=" + kind.id
            assertTrue("$tag x 必须 ≥ 0（实际 " + m.x + "）", m.x >= 0f)
            assertTrue("$tag y 必须 ≥ 0（实际 " + m.y + "）", m.y >= 0f)
            assertTrue("$tag w 必须在 [MIN_SIZE, 1]（实际 " + m.w + "）", m.w >= ClockModule.MIN_SIZE && m.w <= 1f)
            assertTrue("$tag h 必须在 [MIN_SIZE, 1]（实际 " + m.h + "）", m.h >= ClockModule.MIN_SIZE && m.h <= 1f)
            assertTrue("$tag x + w 必须 ≤ 1（实际 " + (m.x + m.w) + "）", m.x + m.w <= 1f + 1e-5f)
            assertTrue("$tag y + h 必须 ≤ 1（实际 " + (m.y + m.h) + "）", m.y + m.h <= 1f + 1e-5f)
            // 居中放置：左右、上下留白相等（误差来自浮点，给 1e-5 容差）
            assertEquals("$tag 应该水平居中", (1f - m.w) / 2f, m.x, 1e-5f)
            assertEquals("$tag 应该垂直居中", (1f - m.h) / 2f, m.y, 1e-5f)
            // 尺寸 = 该 kind 默认变体的推荐最小尺寸 × 1.5（且被钳过）
            val variant = ClockVariants.defaultOf(kind)
            assertEquals(
                "$tag 宽度",
                (variant.minW * ClockModulePool.SIZE_MULTIPLIER).coerceIn(ClockModule.MIN_SIZE, 1f),
                m.w,
                1e-6f
            )
            assertEquals(
                "$tag 高度",
                (variant.minH * ClockModulePool.SIZE_MULTIPLIER).coerceIn(ClockModule.MIN_SIZE, 1f),
                m.h,
                1e-6f
            )
            // 归一化是幂等的：new 出来的模块再钳一次不该变（说明它本来就在合法范围内）
            assertEquals("$tag 归一化不该改动任何字段", m, m.normalized())
        }
    }

    /**
     * 新模块"其他字段"的口径：可见、scale=1、z 取该 kind 的默认档、style 取默认变体短码。
     *
     * 这一条把任务卡第 1 条里剩下的四小句逐字钉住 —— 它们各自都很容易在改动中被悄悄带偏
     * （例如把 visible 抄成 false，新模块加进来却看不见，用户会以为功能坏了）。
     */
    @Test
    fun newModuleHasVisibleScaleZAndDefaultStyle() {
        val existing = ClockLayout().modules
        allKinds.forEach { kind ->
            val m = ClockModulePool.defaultModule(kind, existing)
            val tag = "kind=" + kind.id
            assertTrue("$tag 新模块必须可见", m.visible)
            assertEquals("$tag scale 必须是 1", 1f, m.scale, 0f)
            assertEquals("$tag z 必须取该 kind 的默认档", ClockModulePool.defaultZOf(kind), m.z)
            assertEquals("$tag style 必须取默认变体", ClockVariants.defaultOf(kind).style, m.style)
            assertEquals("$tag kind 必须原样带过去", kind, m.kind)
        }
    }

    /**
     * 模块池列出的 = 协议里的 **7** 种（不多不少、顺序按协议 §一）。
     *
     * 写成断言而不是"看代码"：面板上少一行用户就加不到那种模块，
     * 多一行（例如枚举里以后加了新 kind）会画出一个渲染端还不认识的模块。
     */
    @Test
    fun poolListsExactlySevenKindsInProtocolOrder() {
        assertEquals(
            listOf(
                ClockModuleKind.TIME,
                ClockModuleKind.RAIL,
                ClockModuleKind.SECONDS,
                ClockModuleKind.DATE,
                ClockModuleKind.STATUS,
                ClockModuleKind.PERF,
                ClockModuleKind.BRAND
            ),
            ClockModulePool.kinds
        )
        assertEquals("枚举里现在就这 7 个", ClockModuleKind.values().toSet(), ClockModulePool.kinds.toSet())
    }

    /**
     * z 的默认档与协议 §2.4 的层级默认值逐字一致。
     *
     * 抄错了的后果很具体：新加的日期若拿到 z=10，会被 time（z=30）盖住 ——
     * 用户加完日期发现"看不见"，其实是叠在时间下面。
     */
    @Test
    fun defaultZMatchesProtocolLayering() {
        assertEquals(10, ClockModulePool.defaultZOf(ClockModuleKind.BRAND))
        assertEquals(20, ClockModulePool.defaultZOf(ClockModuleKind.PERF))
        assertEquals(25, ClockModulePool.defaultZOf(ClockModuleKind.RAIL))
        assertEquals(30, ClockModulePool.defaultZOf(ClockModuleKind.TIME))
        assertEquals(35, ClockModulePool.defaultZOf(ClockModuleKind.DATE))
        assertEquals(40, ClockModulePool.defaultZOf(ClockModuleKind.SECONDS))
        assertEquals(50, ClockModulePool.defaultZOf(ClockModuleKind.STATUS))
    }

    /* ============================================================
     * 删到只剩一个时拒绝并给原因
     * ========================================================== */

    /**
     * 任务卡第 4 条：**至少保留 1 个模块**。
     *
     * 三条断言缺一不可：
     * 1. 结果是 Rejected（不是"删了但其实没删"这种暧昧状态）；
     * 2. 原因确实是 LAST_MODULE（界面据此翻成中文提示）；
     * 3. **布局逐字未动**、removed 为 null（不许"提示说不能删、数据却变了"）。
     */
    @Test
    fun removingLastModuleIsRejectedWithReason() {
        val layout = singleModuleLayout()
        val result = ClockModulePool.removeModule(layout, "time")

        val rejected = result as ModuleRemoveResult.Rejected
        assertEquals(ModuleRemoveBlocked.LAST_MODULE, rejected.blocked)
        assertEquals("被拒时必须原样返回布局", layout, rejected.layout)
        assertNull("被拒时不该有被删掉的模块", rejected.removed)
        assertEquals(1, rejected.layout.modules.size)
    }

    /**
     * 从两个删到一个可以；再删最后一个被拒。
     *
     * 这条覆盖"临界点"：一个模块时被拒会不会**连带把别的也删了**、
     * 或者两个模块时是否也一并拒绝（两种都是常见实现错误）。
     */
    @Test
    fun removingDownToOneWorksThenStops() {
        var layout = ClockLayout(
            modules = listOf(
                module("time", ClockModuleKind.TIME),
                module("date", ClockModuleKind.DATE)
            )
        )
        val first = ClockModulePool.removeModule(layout, "date")
        assertTrue(first is ModuleRemoveResult.Removed)
        assertEquals("被删掉的应该是 date", "date", first.removed?.id)
        layout = first.layout
        assertEquals(1, layout.modules.size)

        assertTrue(ClockModulePool.removeModule(layout, "time") is ModuleRemoveResult.Rejected)
    }

    /**
     * 删除只动 modules 列表：被删掉的那个不在结果里，**其它模块逐字保留**、
     * 顺序不变、方向不变。
     *
     * 为什么单独一条：删除很容易被写成"过滤 + normalized()"，
     * 那样会**顺手改掉其它模块的坐标**（90JL7 的内容矩形钳制），
     * 用户会看到"我只删了一个东西，别的全跳位了"。
     */
    @Test
    fun removingOnlyDropsTheTargetModule() {
        val a = module("time", ClockModuleKind.TIME, x = 0.1207f, y = 0.1681f, w = 0.7585f, h = 0.6646f)
        val b = module("date", ClockModuleKind.DATE, x = 0.35f, y = 0f, w = 0.30f, h = 0.125f)
        val c = module("brand", ClockModuleKind.BRAND, x = 0.8187f, y = 0.9124988f, w = 0.1813f, h = 0.1375f)
        val layout = ClockLayout(
            orientation = ClockLayout.ORIENTATION_LANDSCAPE,
            modules = listOf(a, b, c)
        )

        val result = ClockModulePool.removeModule(layout, "date") as ModuleRemoveResult.Removed
        assertEquals("被删的就是 date", b, result.removed)
        assertEquals("剩下的顺序与字段必须逐字不变", listOf(a, c), result.layout.modules)
        assertEquals("方向不许变", layout.orientation, result.layout.orientation)
    }

    /* ============================================================
     * 删除不存在的 id：幂等
     * ========================================================== */

    /**
     * 任务卡第 6 条④：删一个不存在的 id —— **不抛异常、不改数据**。
     *
     * 连删两次同一个已删掉的 id 也必须安静（第一次 NotFound、第二次还是 NotFound）。
     */
    @Test
    fun removingUnknownIdIsIdempotent() {
        val layout = ClockLayout(
            modules = listOf(
                module("time", ClockModuleKind.TIME),
                module("date", ClockModuleKind.DATE)
            )
        )
        val result = ClockModulePool.removeModule(layout, "no-such-id")
        assertTrue(result is ModuleRemoveResult.NotFound)
        assertEquals("幂等：布局原样", layout, result.layout)
        assertNull(result.removed)

        val removed = ClockModulePool.removeModule(layout, "date").layout
        val again = ClockModulePool.removeModule(removed, "date")
        assertTrue(again is ModuleRemoveResult.NotFound)
        assertEquals(removed, again.layout)
    }

    /* ============================================================
     * 会话层：加 / 删都只改草稿（保存 / 取消语义）
     * ========================================================== */

    /**
     * 「加一个模块」走的是草稿：草稿多了一个、快照**一个字节都没变**。
     *
     * 这条是"加错了点取消能整份还原"的机制保证 —— 与 90JL4 拖动、90JL9A 换变体同一口径。
     */
    @Test
    fun addingModuleTouchesDraftOnly() {
        val base = ClockLayout(modules = listOf(module("time", ClockModuleKind.TIME)))
        val session = ClockEditSession.begin(base)

        val added = session.addingModule(ClockModuleKind.DATE)
        assertEquals("快照不许变", base, added.snapshot)
        assertEquals(2, added.draft.modules.size)
        assertEquals("date", added.draft.modules.last().id)
        assertEquals(base, added.cancel())
        assertEquals(2, added.save().modules.size)
    }

    /**
     * 「删一个模块」同理：草稿少一个、快照不变；**被拒时会话是同一个引用**。
     *
     * 用 assertSame 而不是 assertEquals：被拒时必须是"什么都没发生"，
     * 连一个新建的相等对象都不该产生（否则界面层会误以为状态变了、触发多余的重组）。
     */
    @Test
    fun removingModuleTouchesDraftOnlyAndRejectionKeepsSession() {
        val base = ClockLayout(
            modules = listOf(
                module("time", ClockModuleKind.TIME),
                module("date", ClockModuleKind.DATE)
            )
        )
        val session = ClockEditSession.begin(base)

        val removal = session.removingModule("date")
        assertTrue(removal.result is ModuleRemoveResult.Removed)
        assertEquals("快照不许变", base, removal.session.snapshot)
        assertEquals(1, removal.session.draft.modules.size)

        val blocked = removal.session.removingModule("time")
        assertTrue(blocked.result is ModuleRemoveResult.Rejected)
        assertSame("被拒时会话必须原样返回", removal.session, blocked.session)
    }

    /* ============================================================
     * 删除小叉的位置（纯函数；界面层照它摆，单测守它不压别的入口）
     * ========================================================== */

    /**
     * 删除小叉：尺寸 = 20dp、整块落在可用区域内、且**不与显隐方块重叠**。
     *
     * 为什么这条必须测：三个小控件（显隐方块、把手、删除叉）都贴在同一个模块框的四角附近，
     * 一旦重叠，用户点 ✕ 可能点到显隐 —— 而这是"删除"，
     * 误触的代价比别的都大（模块没了只剩一句提示，虽然有"取消"兜底）。
     */
    @Test
    fun deleteButtonIsInsideAreaAndAvoidsOtherControls() {
        val sizePx = ClockModulePool.DELETE_BUTTON_DP * dp
        val gapPx = ClockModulePool.DELETE_BUTTON_GAP_DP * dp
        val togglePx = ClockEditLogic.TOGGLE_DP * dp
        val toggleOutPx = ClockEditLogic.TOGGLE_OUT_DP * dp
        val defaultLayout = ClockLayout()
        val toggles = ClockEditLogic.toggleButtons(
            layout = defaultLayout,
            areaWidth = areaW,
            areaHeight = areaH,
            sizePx = togglePx,
            outPx = toggleOutPx
        )

        // 拿默认布局里的模块逐个验（居中大字 / 贴顶薄条 / 右下角小字都覆盖到）
        defaultLayout.modules.forEach { m ->
            val rect = ClockModulePool.deleteButtonRect(m, areaW, areaH, sizePx, gapPx)
            val tag = "module=" + m.id
            assertEquals("$tag 删除叉边长", sizePx, rect.width, 0.01f)
            assertEquals("$tag 删除叉高度", sizePx, rect.height, 0.01f)
            assertTrue(
                "$tag 删除叉必须整块在可用区域内（实际 " + rect + "）",
                rect.left >= -0.01f && rect.top >= -0.01f &&
                    rect.right <= areaW + 0.01f && rect.bottom <= areaH + 0.01f
            )

            // 把显隐方块当障碍物传进去，出来的位置不许压它
            val toggle = toggles.first { it.id == m.id }.rect
            val rect2 = ClockModulePool.deleteButtonRect(
                module = m,
                areaWidth = areaW,
                areaHeight = areaH,
                sizePx = sizePx,
                gapPx = gapPx,
                avoid = listOf(toggle)
            )
            assertFalse("$tag 删除叉不许压住显隐方块", rect2.overlaps(toggle))
        }
    }

    /**
     * 传了「已占用矩形」时，删除叉会**换位置**（候选位确实在用，不是摆设）。
     */
    @Test
    fun deleteButtonMovesAwayFromBlockedArea() {
        val sizePx = ClockModulePool.DELETE_BUTTON_DP * dp
        val gapPx = ClockModulePool.DELETE_BUTTON_GAP_DP * dp
        val m = ClockLayout().modules.first { it.id == "time" }

        val free = ClockModulePool.deleteButtonRect(m, areaW, areaH, sizePx, gapPx)
        val blocked = ClockModulePool.deleteButtonRect(m, areaW, areaH, sizePx, gapPx, listOf(free))
        assertFalse("被占用之后必须换位置", free == blocked)
        assertFalse("换完之后也不许压住占用区", blocked.overlaps(free))
    }

    /**
     * 计数辅助：面板上「已有 N 个」的数字来自 ClockModulePool.countOf。
     */
    @Test
    fun countOfMatchesLayout() {
        val layout = ClockLayout(
            modules = listOf(
                module("date", ClockModuleKind.DATE),
                module("date#2", ClockModuleKind.DATE),
                module("time", ClockModuleKind.TIME)
            )
        )
        assertEquals(2, ClockModulePool.countOf(layout, ClockModuleKind.DATE))
        assertEquals(1, ClockModulePool.countOf(layout, ClockModuleKind.TIME))
        assertEquals(0, ClockModulePool.countOf(layout, ClockModuleKind.PERF))
    }

    /**
     * 同类多实例是**一份真数据**：两个 date 各有自己的 style，互不影响。
     *
     * 这条对应验收目标 ②（同类可以加多个）里最容易被忽略的一半：
     * id 不冲突只是必要条件，真正要的是"两个实例能各自选不同变体"。
     */
    @Test
    fun twoDatesKeepIndependentStyle() {
        var layout = ClockLayout(modules = emptyList())
        layout = layout.copy(
            modules = layout.modules + ClockModulePool.defaultModule(ClockModuleKind.DATE, layout.modules)
        )
        layout = layout.copy(
            modules = layout.modules + ClockModulePool.defaultModule(ClockModuleKind.DATE, layout.modules)
        )
        assertEquals(listOf("date", "date#2"), layout.modules.map { it.id })

        // 只改第二个的变体（走 90JL9A 那条只改 style 的入口）
        val changed = ClockEditSession.begin(layout).changeStyle("date#2", "D2")
        val first = changed.draft.modules.first { it.id == "date" }
        val second = changed.draft.modules.first { it.id == "date#2" }
        assertEquals("第一条不该被改", "D1", first.style)
        assertEquals("第二条换成 D2", "D2", second.style)
        assertNotNull(first)
    }
}
