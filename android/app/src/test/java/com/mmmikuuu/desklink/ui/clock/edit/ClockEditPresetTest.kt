package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.ui.geometry.Offset
import com.mmmikuuu.desklink.data.CLOCK_TEMPLATE_ID_PREFIX
import com.mmmikuuu.desklink.data.CLOCK_TEMPLATE_NAME_MAX
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockPreset
import com.mmmikuuu.desklink.data.ClockPresets
import com.mmmikuuu.desklink.data.ClockTemplates
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_LAYOUT
import com.mmmikuuu.desklink.data.DEFAULT_CLOCK_MODULES
import com.mmmikuuu.desklink.data.asPreset as asPresetForTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 缩放 / 显隐 / 预设 / 模板 / 30 秒自动退出 的**纯逻辑**单测（任务 90JL4A）。
 *
 * 一条 Composable 都不调：验的都是 ClockEditLogic、ClockEditSession、ClockTemplates
 * 里的普通函数。理由同 90JL4：手势本身没法在 JVM 上跑，但「缩完 scale 是几、
 * 有没有偷偷改 w/h、隐藏再打开回不回原位、模板增删后列表长什么样」全是可断言的。
 *
 * 基准口径与协议一致：可用区域 2924 x 1440 px、560dpi（1dp = 3.5px）。
 */
class ClockEditPresetTest {

    /** 基准设备的可用区域宽（px）。 */
    private val areaW = 2924f

    /** 基准设备的可用区域高（px）。 */
    private val areaH = 1440f

    /** 基准设备的密度：1dp = 3.5px。 */
    private val dp = 3.5f

    /** 造一个只关心尺寸 / 字号的模块（其它字段给安全的默认值）。 */
    private fun module(
        id: String = "probe",
        x: Float = 0f,
        y: Float = 0f,
        w: Float = 0.25f,
        h: Float = 0.25f,
        scale: Float = 1f,
        visible: Boolean = true
    ): ClockModule = ClockModule(
        id = id,
        kind = ClockModuleKind.TIME,
        visible = visible,
        x = x,
        y = y,
        w = w,
        h = h,
        scale = scale
    )

    /* ============================================================
     * (1) 缩放：只改 scale，钳制在 0.5-3.0，绝不改 w / h
     * ============================================================ */

    /** 上限：从 1.0 放大 10 倍也只能到 3.0（ClockModule.SCALE_MAX）。 */
    @Test
    fun scaleIsClampedAtUpperBound() {
        val zoomedin = ClockEditLogic.scaled(module(scale = 1f), 10f)
        assertEquals("放太大必须停在 3.0", ClockModule.SCALE_MAX, zoomedin.scale, 0f)
        assertEquals("上限就是 3.0", 3f, zoomedin.scale, 0f)
    }

    /** 下限：从 1.0 缩小到 1/100 也只能到 0.5（ClockModule.SCALE_MIN）。 */
    @Test
    fun scaleIsClampedAtLowerBound() {
        val shrunk = ClockEditLogic.scaled(module(scale = 1f), 0.01f)
        assertEquals("缩太小必须停在 0.5", ClockModule.SCALE_MIN, shrunk.scale, 0f)
        assertEquals("下限就是 0.5", 0.5f, shrunk.scale, 0f)
    }

    /** 反复捏合也不会越界：连续放大 20 次仍然 3.0，连续缩小 20 次仍然 0.5。 */
    @Test
    fun repeatedPinchingNeverLeavesTheAllowedRange() {
        var grown = module(scale = 1f)
        repeat(20) { grown = ClockEditLogic.scaled(grown, 1.2f) }
        assertEquals(ClockModule.SCALE_MAX, grown.scale, 0f)

        var shrunk = module(scale = 1f)
        repeat(20) { shrunk = ClockEditLogic.scaled(shrunk, 0.8f) }
        assertEquals(ClockModule.SCALE_MIN, shrunk.scale, 0f)
    }

    /**
     * **硬性要求 2**：缩放只乘字号，w / h / x / y 一个字节都不动。
     *
     * 这条是全卡最容易被「顺手」破坏的一处：改 scale 时如果同时动了框，
     * 模块就跟布局数据脱节，预设、模板、渲染三处都会跟着错。
     */
    @Test
    fun scalingNeverTouchesBoxOrPosition() {
        val before = module(x = 0.125f, y = 0.25f, w = 0.5f, h = 0.375f, scale = 1f)
        val after = ClockEditLogic.scaled(before, 1.5f)
        assertNotEquals("scale 必须变了", before.scale, after.scale)
        assertEquals("w 不许变", before.w, after.w, 0f)
        assertEquals("h 不许变", before.h, after.h, 0f)
        assertEquals("x 不许变", before.x, after.x, 0f)
        assertEquals("y 不许变", before.y, after.y, 0f)
        assertEquals("visible 不许变", before.visible, after.visible)
        assertEquals("style 不许变", before.style, after.style)
        assertEquals("z 不许变", before.z, after.z)
    }

    /** 非法倍数（0 / 负数 / NaN / 无穷）一律当作「不变」，不抛异常也不把 scale 抹成 0。 */
    @Test
    fun invalidScaleFactorIsIgnored() {
        val before = module(scale = 1.5f)
        listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { bad ->
            val after = ClockEditLogic.scaled(before, bad)
            assertEquals("非法倍数不该改动 scale", before.scale, after.scale, 0f)
        }
    }

    /** 捏合结束只钳 scale，**不吸附坐标**（缩一下不该让模块跳一格）。 */
    @Test
    fun settleScaleKeepsPositionUntilted() {
        val m = module(x = 0.1234f, y = 0.5678f, scale = 2.9f)
        val settled = ClockEditLogic.settleScale(m)
        assertEquals("坐标原样保留", m.x, settled.x, 0f)
        assertEquals("坐标原样保留", m.y, settled.y, 0f)
        assertEquals("scale 被钳到合法范围内", 2.9f, settled.scale, 0f)
    }

    /** 会话级的缩放：走 withModule 唯一入口，所以快照语义自动继承（取消能还原）。 */
    @Test
    fun sessionScaleByOnlyAffectsScaleAndCanBeCancelled() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val timeBefore = DEFAULT_CLOCK_LAYOUT.module("time")!!
        val zoomed = session.scaleBy("time", 1.5f)
        val timeAfter = zoomed.draft.module("time")!!
        assertEquals("scale 应该是原来的 1.5 倍", timeBefore.scale * 1.5f, timeAfter.scale, 0.0001f)
        assertEquals("w 不许变", timeBefore.w, timeAfter.w, 0f)
        assertEquals("h 不许变", timeBefore.h, timeAfter.h, 0f)
        assertEquals("取消后整份布局回到进入时", DEFAULT_CLOCK_LAYOUT, zoomed.cancel())
    }

    /** 缩放一个不存在的 id：原样返回、不抛异常。 */
    @Test
    fun scalingUnknownIdIsIgnored() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        assertEquals(session.draft, session.scaleBy("no-such-module", 2f).draft)
        assertEquals(session.draft, session.settleScale("no-such-module").draft)
    }

    /* ============================================================
     * (2) 显隐：只翻 visible，连点两次幂等
     * ============================================================ */

    /** 连点两次 = 回到原样（幂等），且坐标 / 尺寸 / 字号 / 变体一个都没动。 */
    @Test
    fun toggleVisibleIsIdempotent() {
        val before = DEFAULT_CLOCK_MODULES.first { it.id == "time" }
        val hidden = ClockEditLogic.toggled(before)
        val shown = ClockEditLogic.toggled(hidden)

        assertFalse("第一次点：可见变隐藏", hidden.visible)
        assertTrue("第二次点：隐藏变可见", shown.visible)
        assertEquals("连点两次必须逐字段回到原样", before, shown)
        assertEquals("隐藏不丢坐标", before.x, hidden.x, 0f)
        assertEquals("隐藏不丢坐标", before.y, hidden.y, 0f)
        assertEquals("隐藏不丢字号", before.scale, hidden.scale, 0f)
        assertEquals("隐藏不丢变体", before.style, hidden.style)
    }

    /** 会话级的显隐：走 withModule，所以「保存 / 取消」语义自动继承。 */
    @Test
    fun sessionToggleVisibleCanBeSavedAndCancelled() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val toggled = session.toggleVisible("perf")
        assertTrue("perf 默认隐藏，点一下应变成可见", toggled.draft.module("perf")!!.visible)
        assertTrue("保存结果里 perf 是可见的", toggled.save().module("perf")!!.visible)
        assertEquals("取消后回到进入时（perf 仍隐藏）", DEFAULT_CLOCK_LAYOUT, toggled.cancel())

        val twice = toggled.toggleVisible("perf")
        assertEquals("再点一次回到原样", DEFAULT_CLOCK_LAYOUT.module("perf"), twice.draft.module("perf"))
    }

    /* ============================================================
     * (3) 显隐小方块：位置、命中、隐藏模块也必须有
     * ============================================================ */

    /** 每个模块（含隐藏的）都有一个方块 —— 否则关掉一个模块就再也点不回来。 */
    @Test
    fun everyModuleGetsAToggleButtonIncludingHiddenOnes() {
        val buttons = ClockEditLogic.toggleButtons(
            layout = DEFAULT_CLOCK_LAYOUT,
            areaWidth = areaW,
            areaHeight = areaH,
            sizePx = 16f * dp,
            outPx = 4f * dp
        )
        assertEquals("方块数 = 模块数（不是可见模块数）", DEFAULT_CLOCK_MODULES.size, buttons.size)
        assertEquals("顺序与布局一致", DEFAULT_CLOCK_MODULES.map { it.id }, buttons.map { it.id })
        val perf = buttons.first { it.id == "perf" }
        assertFalse("perf 默认隐藏，所以方块是空心的", perf.visible)
        assertTrue("但是方块必须存在", buttons.any { it.id == "perf" })
    }

    /** 方块边长就是 16dp 换算出来的像素（56px），不会缩、不会撑。 */
    @Test
    fun toggleButtonIsExactlySixteenDp() {
        val size = 16f * dp
        val buttons = ClockEditLogic.toggleButtons(DEFAULT_CLOCK_LAYOUT, areaW, areaH, size, 4f * dp)
        buttons.forEach { toggle ->
            assertEquals("方块宽 = 16dp", size, toggle.rect.width, 0.01f)
            assertEquals("方块高 = 16dp", size, toggle.rect.height, 0.01f)
        }
    }

    /** 贴边模块的方块必须被推回可用区域内（跑出去的那一半永远点不到）。 */
    @Test
    fun toggleButtonsStayInsideTheUsableArea() {
        val size = 16f * dp
        val edge = ClockLayout(
            modules = listOf(
                module(id = "topLeft", x = 0f, y = 0f, w = 0.2f, h = 0.2f),
                module(id = "bottomRight", x = 0.8f, y = 0.8f, w = 0.2f, h = 0.2f)
            )
        )
        ClockEditLogic.toggleButtons(edge, areaW, areaH, size, 4f * dp).forEach { toggle ->
            assertTrue("左边不许为负", toggle.rect.left >= 0f)
            assertTrue("上边不许为负", toggle.rect.top >= 0f)
            assertTrue("右边不许出界", toggle.rect.right <= areaW + 0.01f)
            assertTrue("下边不许出界", toggle.rect.bottom <= areaH + 0.01f)
        }
    }

    /** 命中判定：只有在方块里才算点中；方块外（哪怕在模块框里）都不算。 */
    @Test
    fun toggleAtOnlyHitsInsideTheButton() {
        val buttons = ClockEditLogic.toggleButtons(
            DEFAULT_CLOCK_LAYOUT, areaW, areaH, 16f * dp, 4f * dp
        )
        val time = buttons.first { it.id == "time" }
        val center = Offset(time.rect.center.x, time.rect.center.y)
        assertEquals("点在方块正中就该命中", "time", ClockEditLogic.toggleAt(buttons, center)?.id)
        val outside = Offset(time.rect.left - 100f, time.rect.top - 100f)
        assertNull("点在方块外不该命中", ClockEditLogic.toggleAt(buttons, outside))
    }

    /* ============================================================
     * (4) 预设套用：style 与坐标都变，快照不变
     * ============================================================ */

    /**
     * 套用一份**自己搭的**预设：time 的变体变 T2、坐标变 0.08 / 0.16、尺寸也跟着变。
     *
     * 为什么不再是「套用仪表读数」：`instrument` 已在 90JL9 删除，内置预设只剩
     * 「默认定稿」一套（它逐字段等于默认布局，套用它坐标不会变）。
     * 但「套用预设会同时改变体与坐标」这条**行为**仍必须被守住 ——
     * 90JL9A 的「换变体」界面正是靠它工作，所以改用一份自建布局当预设。
     */
    @Test
    fun applyingPresetChangesBothStyleAndCoordinates() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val before = session.draft.module("time")!!
        val applied = ClockEditLogic.applyPreset(session, timeT2Preset())
        val after = applied.draft.module("time")!!

        assertEquals("变体要变：T6 变 T2", "T2", after.style)
        assertNotEquals("变体必须与原值不同", before.style, after.style)
        assertEquals("x 要变", 0.08f, after.x, 0.0001f)
        assertEquals("y 要变", 0.16f, after.y, 0.0001f)
        assertEquals("w 要变", 0.84f, after.w, 0.0001f)
        assertEquals("h 要变", 0.60f, after.h, 0.0001f)
        assertNotEquals("坐标必须与原值不同", before.x, after.x)
        assertEquals("渲染时实际生效的变体也是 T2", "T2", after.variant().style)
    }

    /** 套用只改**草稿**：快照一个字都不动，所以「取消」仍能回到进入编辑那一刻。 */
    @Test
    fun applyingPresetNeverTouchesSnapshot() {
        val session = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT)
        val applied = ClockEditLogic.applyPreset(session, timeT5Preset())
        assertSame("快照仍是原来的对象", session.snapshot, applied.snapshot)
        assertEquals("取消 = 回到进入编辑那一刻", DEFAULT_CLOCK_LAYOUT, applied.cancel())
        assertNotEquals("但草稿真的变了", session.draft, applied.draft)
    }

    /** 套用后保存出来的是一份**归一化过**的普通布局（可以直接落盘）。 */
    @Test
    fun appliedPresetSavesAsNormalizedLayout() {
        val saved = ClockEditLogic
            .applyPreset(ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT), timeT5Preset())
            .save()
        assertEquals("保存结果 = 自己的归一化副本", saved, saved.normalized())
        saved.modules.forEach {
            // 契约在 90JL7「第五次」放宽过：布局框可以出屏（允许 [-w, 1]），
            // 只要「还有一部分在屏内」即可 —— 所以这里断言的是放宽后的那条，不是旧的那条。
            assertTrue("框至少有一部分在屏内（x 不许小过 -w）", it.x >= -it.w - 0.0001f)
            assertTrue("框至少有一部分在屏内（x 不许大过 1）", it.x <= 1f + 0.0001f)
            assertTrue("框至少有一部分在屏内（y 不许小过 -h）", it.y >= -it.h - 0.0001f)
            assertTrue("框至少有一部分在屏内（y 不许大过 1）", it.y <= 1f + 0.0001f)
        }
        assertEquals("竖构剧本用的是 T5", "T5", saved.module("time")!!.style)
        assertEquals("竖构剧本的日期是 D2", "D2", saved.module("date")!!.style)
    }

    /** 套用「默认定稿」= 一键回到默认外观（逐字段等于 DEFAULT_CLOCK_LAYOUT）。 */
    @Test
    fun applyingClassicPresetRestoresDefaultLayout() {
        val edited = ClockEditSession.begin(DEFAULT_CLOCK_LAYOUT).moveBy("time", 0.3f, 0.3f).settle("time")
        val restored = ClockEditLogic.applyPreset(edited, ClockPresets.CLASSIC)
        assertEquals("套用默认定稿 = 回到默认布局", DEFAULT_CLOCK_LAYOUT, restored.save())
    }

    /* ============================================================
     * (5) 模板：另存 / 选用 / 删除 往返
     * ============================================================ */

    /** 另存 → 出现在列表里 → 删掉 → 列表空。整条往返逐字段闭合。 */
    @Test
    fun templateCreateListDeleteRoundTrips() {
        var templates: List<ClockPreset> = emptyList()
        val created = ClockTemplates.create("床头", DEFAULT_CLOCK_LAYOUT)
        templates = ClockTemplates.upsert(templates, created)

        assertEquals("存了一份", 1, templates.size)
        assertEquals("名字原样", "床头", templates[0].name)
        assertEquals("id 带 custom: 前缀", CLOCK_TEMPLATE_ID_PREFIX + "床头", templates[0].id)
        assertEquals("布局逐字段等于当前布局", DEFAULT_CLOCK_LAYOUT, templates[0].layout)

        assertEquals("删掉之后列表空", emptyList<ClockPreset>(), ClockTemplates.remove(templates, created.id))
        assertEquals("删不存在的 id 幂等", templates, ClockTemplates.remove(templates, "no-such-id"))
    }

    /** 同名再存 = 覆盖**同一位置**（不会跳到最后、也不会出现两条同名）。 */
    @Test
    fun savingSameNameOverwritesInPlace() {
        val a = ClockTemplates.create("A", DEFAULT_CLOCK_LAYOUT)
        val b = ClockTemplates.create("B", timeT2Preset().layout)
        var templates = ClockTemplates.upsert(ClockTemplates.upsert(emptyList(), a), b)

        val a2 = ClockTemplates.create("A", timeT5Preset().layout)
        templates = ClockTemplates.upsert(templates, a2)

        assertEquals("仍然是两条（同名覆盖，不是新增）", 2, templates.size)
        assertEquals("位置没变：A 仍在第一条", "A", templates[0].name)
        assertEquals("内容是新的", timeT5Preset().layout, templates[0].layout)
        assertEquals("B 没被碰", "B", templates[1].name)
    }

    /** 名字归一：去首尾空白 + 超长截断 + 空白时兜底成默认名。 */
    @Test
    fun templateNameIsSanitized() {
        assertEquals("首尾空白去掉", "床头", ClockTemplates.sanitizeName("  床头  "))
        assertEquals("空白名兜底", ClockTemplates.DEFAULT_TEMPLATE_NAME, ClockTemplates.sanitizeName("   "))
        val long = "长".repeat(CLOCK_TEMPLATE_NAME_MAX + 10)
        assertEquals("超长截断", CLOCK_TEMPLATE_NAME_MAX, ClockTemplates.sanitizeName(long).length)
        assertEquals(
            "同名不同空白 → 同一个 id（所以会覆盖而不是新增）",
            ClockTemplates.idOf("床头"),
            ClockTemplates.idOf("  床头 ")
        )
    }

    /** 模板列表 = 内置预设 + 自己存的，内置在前。 */
    @Test
    fun templatesAreAppendedAfterBuiltIns() {
        val merged = ClockTemplates.withBuiltIns(listOf(ClockTemplates.create("我的", DEFAULT_CLOCK_LAYOUT)))
        // 90JL9 起内置预设只剩 1 套（默认定稿），所以是 1 + 1 = 2
        assertEquals("内置 1 套 + 1 份模板", 2, merged.size)
        assertEquals("最前面就是内置预设", ClockPresets.all.map { it.id }, merged.take(1).map { it.id })
        assertTrue("自己存的在最后", merged.last().id.startsWith(CLOCK_TEMPLATE_ID_PREFIX))
    }

    /* ============================================================
     * (6) 30 秒无操作自动退出：到点退出、任何交互重置
     * ============================================================ */

    /** 29.999 秒不退；正好 30 秒退。 */
    @Test
    fun autoExitFiresExactlyAtThirtySeconds() {
        assertFalse("29.999 秒还不退", ClockEditLogic.shouldAutoExit(0L, 29_999L))
        assertTrue("正好 30 秒退", ClockEditLogic.shouldAutoExit(0L, 30_000L))
        assertTrue("超过 30 秒当然退", ClockEditLogic.shouldAutoExit(0L, 31_000L))
        assertEquals("30 秒这个数字由任务卡定死", 30_000L, ClockEditLogic.AUTO_EXIT_MS)
    }

    /**
     * **任何交互都重置计时**：交互之后计时起点变新，同样的「现在」就不再退出。
     *
     * 界面层的实现是 LaunchedEffect(interactionStep) 里 delay(30s) —— 每次交互 step + 1，
     * 旧协程被取消、新协程从 0 数起。这里用纯值把那条规则表达出来：
     * 第 20 秒发生了一次交互 → 起点变成 20 秒 → 到 49 秒都不该退，50 秒才退。
     */
    @Test
    fun anyInteractionResetsTheCountdown() {
        val start = 0L
        val interactedAt = 20_000L
        assertFalse("第 20 秒还没到点", ClockEditLogic.shouldAutoExit(start, interactedAt))

        // 交互 → 计时重置（起点换成交互那一刻）
        val restartedAt = interactedAt
        assertFalse(
            "重置后第 29.999 秒（即 49.999 秒）不该退",
            ClockEditLogic.shouldAutoExit(restartedAt, restartedAt + 29_999L)
        )
        assertTrue(
            "重置后满 30 秒（即 50 秒）才退",
            ClockEditLogic.shouldAutoExit(restartedAt, restartedAt + 30_000L)
        )
    }

    /** 剩余时间：满额 → 递减 → 到点 0，**永远不为负**（不会再给 delay 一个负数）。 */
    @Test
    fun remainingMillisCountsDownAndNeverGoesNegative() {
        assertEquals("刚开始 = 满额 30 秒", 30_000L, ClockEditLogic.remainingAutoExitMs(0L, 0L))
        assertEquals("走到 12 秒还剩 18 秒", 18_000L, ClockEditLogic.remainingAutoExitMs(0L, 12_000L))
        assertEquals("正好到点 = 0", 0L, ClockEditLogic.remainingAutoExitMs(0L, 30_000L))
        assertEquals("已经超时也不给负数", 0L, ClockEditLogic.remainingAutoExitMs(0L, 99_000L))
    }

    /* ============================================================
     * (7) 编辑目标：隐藏模块只给方块、不给拖动
     * ============================================================ */

    /** 编辑态要能拿到隐藏模块（否则关掉就点不回来），但它们被标成 hidden。 */
    @Test
    fun editingTargetsIncludeHiddenModulesButFlagThem() {
        val targets = ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, editing = true, showHidden = true)
        assertEquals("编辑态收全部模块", DEFAULT_CLOCK_MODULES.size, targets.size)
        val perf = targets.first { it.id == "perf" }
        assertTrue("perf 被标成隐藏（界面据此跳过画框与拖动）", perf.hidden)
        val time = targets.first { it.id == "time" }
        assertFalse("可见模块不是隐藏", time.hidden)
    }

    /** 默认行为（90JL4 的口径）不变：只收可见模块。 */
    @Test
    fun editingTargetsDefaultStillOnlyVisible() {
        val targets = ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, editing = true)
        assertEquals("默认仍是 6 个可见模块（90JL6 新增 rail）", 6, targets.size)
        assertFalse("perf 不在里面", targets.any { it.id == "perf" })
        assertTrue("全都不带隐藏标记", targets.none { it.hidden })
    }

    /** 查看态永远空 —— 这条 90JL4A 没有放松。 */
    @Test
    fun viewingModeStillProducesNoTargets() {
        assertTrue(ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, false, showHidden = true).isEmpty())
        assertTrue(ClockEditLogic.editTargets(DEFAULT_CLOCK_LAYOUT, false, showHidden = false).isEmpty())
    }

    /* ============================================================
     * 90JL9 的测试替身：自建两份「预设」
     * ==========================================================
     *
     * 内置预设从三套砍到一套（只剩默认定稿，套用它与默认布局逐字段相同，坐标不会变），
     * 所以「套用预设会同时改变体与坐标」这类行为要验，就得自己搭一份布局。
     * 这也正是 90JL9A「换变体」界面的用法：预设只是「一份布局 + 一个名字」，谁都能造。
     */

    /** 时间用 T2、撑到 0.08 / 0.16 / 0.84 / 0.60 的一份布局（原「仪表读数」的形态）。 */
    private fun timeT2Preset(): ClockPreset =
        DEFAULT_CLOCK_LAYOUT.copy(
            modules = DEFAULT_CLOCK_LAYOUT.modules.map { module ->
                if (module.kind == ClockModuleKind.TIME) {
                    module.copy(x = 0.08f, y = 0.16f, w = 0.84f, h = 0.60f, style = "T2")
                } else {
                    module
                }
            }
        ).asPresetForTest("test-t2", "测试 T2")

    /** 时间用 T5、日期用 D2 的一份布局（原「竖构时刻表」的主视觉部分）。 */
    private fun timeT5Preset(): ClockPreset =
        DEFAULT_CLOCK_LAYOUT.copy(
            modules = DEFAULT_CLOCK_LAYOUT.modules.map { module ->
                when (module.kind) {
                    ClockModuleKind.TIME -> module.copy(x = 0.30f, y = 0.16f, w = 0.22f, h = 0.62f, style = "T5")
                    ClockModuleKind.DATE -> module.copy(x = 0.60f, y = 0.22f, w = 0.24f, h = 0.24f, style = "D2")
                    else -> module
                }
            }
        ).asPresetForTest("test-t5", "测试 T5")
}
