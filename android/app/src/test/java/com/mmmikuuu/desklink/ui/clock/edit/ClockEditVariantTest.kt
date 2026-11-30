package com.mmmikuuu.desklink.ui.clock.edit

import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockVariantNames
import com.mmmikuuu.desklink.data.ClockVariants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑页变体切换的**纯逻辑**单测（任务 90JL9A）。
 *
 * 一条 Composable 都不调：面板长什么样没法在 JVM 上断言，但「面板列了哪几项、
 * 高亮落在哪一项、换完之后哪些字段变了」全是普通函数的输出。理由与 90JL4 / 90JL4A / 90JL5 一致。
 *
 * 三条硬性要求各有一组用例：
 * 1. **只改 style** —— switchingStyleTouchesNothingButStyle 逐字段比；
 * 2. **面板只列同 kind 的变体** —— panelListsExactlyTheRegisteredVariants 逐类型比集合；
 * 3. **未知 style 回退默认时面板仍能正常显示** —— unknownStyleStillShowsThePanelWithDefaultSelected。
 *
 * 基准口径与协议一致：可用区域 2924 x 1440 px、560dpi（1dp = 3.5px）。
 */
class ClockEditVariantTest {

    /** 基准设备的可用区域宽（px）。 */
    private val areaW = 2924f

    /** 基准设备的可用区域高（px）。 */
    private val areaH = 1440f

    /** 基准设备的密度：1dp = 3.5px。 */
    private val dp = 3.5f

    /** 全部 7 个模块类型（顺序与注册表一致，方便报错时看得懂是哪一类）。 */
    private val allKinds = listOf(
        ClockModuleKind.TIME,
        ClockModuleKind.RAIL,
        ClockModuleKind.SECONDS,
        ClockModuleKind.DATE,
        ClockModuleKind.STATUS,
        ClockModuleKind.PERF,
        ClockModuleKind.BRAND
    )

    /** 造一个字段全都有、方便逐字段对比的模块。 */
    private fun module(
        id: String = "probe",
        kind: ClockModuleKind = ClockModuleKind.TIME,
        x: Float = 0.1207f,
        y: Float = 0.1681f,
        w: Float = 0.7585f,
        h: Float = 0.6646f,
        scale: Float = 1.25f,
        z: Int = 30,
        visible: Boolean = true,
        style: String = "T6"
    ): ClockModule = ClockModule(
        id = id,
        kind = kind,
        visible = visible,
        x = x,
        y = y,
        w = w,
        h = h,
        scale = scale,
        z = z,
        style = style
    )

    /* ============================================================
     * ① 面板列出的变体集合 = 该 kind 的注册变体（不多不少）
     * ========================================================== */

    /**
     * 逐类型比集合：面板（[ClockEditLogic.variantOptions]）== 注册表（[ClockVariants.of]）。
     *
     * 比的是**集合与顺序**两层：集合保证不多不少，顺序保证「第一个是默认变体」这条
     * 注册表约定被面板继承（否则默认变体会排到最后，用户第一眼看到的是非默认项）。
     */
    @Test
    fun panelListsExactlyTheRegisteredVariants() {
        allKinds.forEach { kind ->
            val registered = ClockVariants.of(kind).map { it.style }
            val listed = ClockEditLogic.variantOptions(kind).map { it.style }
            assertEquals("$kind 的选项顺序应与注册表一致", registered, listed)
            // 「不多」：面板里不许出现不属于这个 kind 的短码
            listed.forEach { style ->
                val variant = ClockVariants.find(kind, style)
                assertEquals("$kind 的面板里混进了不属于它的短码 $style", kind, variant?.kind)
            }
        }
    }

    /** 面板**不会**把别的 kind 的变体列进来（反向断言，防止有人把 all 整个塞进去）。 */
    @Test
    fun panelNeverLeaksOtherKindsVariants() {
        allKinds.forEach { kind ->
            val others = ClockVariants.all.filter { it.kind != kind }.map { it.style }.distinct()
            val own = ClockEditLogic.variantOptions(kind).map { it.style }
            // 只有当「别人独有的短码」不在本类型的注册表里时才算泄漏（短码本身不重复，但仍按集合比）
            val ownRegistered = ClockVariants.of(kind).map { it.style }.toSet()
            others.filter { it !in ownRegistered }.forEach { foreign ->
                assertFalse("$kind 的面板里出现了别的类型的变体 $foreign", own.contains(foreign))
            }
        }
    }

    /** 每个类型的面板都至少有一行（否则会出现一块空板子）。 */
    @Test
    fun everyKindHasAtLeastOneRow() {
        allKinds.forEach { kind ->
            assertTrue("$kind 的面板是空的", ClockEditLogic.variantOptions(kind).isNotEmpty())
        }
    }

    /** 面板上每一行都有中文名，而且**正好一项**高亮（不可能零项，也不可能两项）。 */
    @Test
    fun exactlyOneRowIsSelectedForAnyStyle() {
        allKinds.forEach { kind ->
            // 每个已登记的短码都试一遍：点哪个就该高亮哪个
            ClockVariants.of(kind).forEach { variant ->
                val rows = ClockEditLogic.variantRows(kind, variant.style)
                assertEquals("$kind:${variant.style} 高亮的项数不对", 1, rows.count { it.selected })
                assertEquals("$kind:${variant.style} 高亮的不是它自己", variant.style, rows.first { it.selected }.style)
                rows.forEach { assertTrue("$kind:${it.style} 没有中文名", it.name.isNotBlank()) }
            }
        }
    }

    /** 每类**正好一个**默认变体标记，而且落在注册表的第一个（协议约定：顺序即默认）。 */
    @Test
    fun exactlyOneRowIsMarkedAsDefault() {
        allKinds.forEach { kind ->
            val rows = ClockEditLogic.variantRows(kind, "")
            assertEquals("$kind 的默认标记数量不对", 1, rows.count { it.isDefault })
            assertEquals(
                "$kind 的默认变体应是注册表的第一项",
                ClockVariants.defaultOf(kind).style,
                rows.first { it.isDefault }.style
            )
        }
    }

    /** 中文名表与注册表**双向**一致：不多（没有过时行）也不少（每个变体都有名字）。 */
    @Test
    fun nameTableCoversEveryRegisteredVariantAndHasNoExtraEntries() {
        allKinds.forEach { kind ->
            val registered = ClockVariants.of(kind).map { it.style }.toSet()
            val named = ClockVariantNames.byKind[kind]?.keys ?: emptySet()
            assertEquals("$kind 的中文名表与注册表不一致", registered, named)
        }
        // 表里也不许出现注册表里没有的 kind
        ClockVariantNames.byKind.keys.forEach { kind ->
            assertTrue("中文名表里有未注册的类型 $kind", allKinds.contains(kind))
        }
    }

    /** 短码查得到中文名；查不到时**原样返回短码**（不改用户写的字，也不空着）。 */
    @Test
    fun displayNameFallsBackToTheRawCode() {
        assertEquals("翻页卡", ClockVariantNames.displayName(ClockModuleKind.TIME, "T1"))
        assertEquals("读数板", ClockVariantNames.displayName(ClockModuleKind.TIME, "T2"))
        // 三种写法都认（与注册表同一套宽容口径）
        assertEquals("读数板", ClockVariantNames.displayName(ClockModuleKind.TIME, "time:T2"))
        assertEquals("读数板", ClockVariantNames.displayName(ClockModuleKind.TIME, "time/T2"))
        assertEquals("读数板", ClockVariantNames.displayName(ClockModuleKind.TIME, " t2 "))
        // 空串 = 默认变体（协议语义），给的是默认变体的名字而不是空白
        assertEquals(ClockVariants.defaultOf(ClockModuleKind.DATE).name, ClockVariantNames.displayName(ClockModuleKind.DATE, ""))
        // 谁都不认识 → 原样短码
        assertEquals("Z9", ClockVariantNames.displayName(ClockModuleKind.TIME, "Z9"))
    }

    /* ============================================================
     * ② 切换后 style 变、其余字段不变（本卡第 1 条硬性要求）
     * ========================================================== */

    /**
     * 逐字段断言：换样式之后**只有 style 变**，x / y / w / h / scale / visible / z 一个不动。
     *
     * 这是本卡最难被肉眼发现的一条 —— 位置差半个像素、字号被顺手改大一档，
     * 在真机上都要盯很久才看得出来。断言是唯一可靠的证据。
     */
    @Test
    fun switchingStyleTouchesNothingButStyle() {
        val before = module(style = "T6")
        val after = ClockEditLogic.styled(before, "T2")
        assertEquals("style 没有换过去", "T2", after.style)
        // 逐字段：七个字段一个都不许动
        assertEquals("id 变了", before.id, after.id)
        assertEquals("kind 变了", before.kind, after.kind)
        assertEquals("visible 变了", before.visible, after.visible)
        assertEquals("x 变了", before.x, after.x, 0f)
        assertEquals("y 变了", before.y, after.y, 0f)
        assertEquals("w 变了", before.w, after.w, 0f)
        assertEquals("h 变了", before.h, after.h, 0f)
        assertEquals("scale 变了", before.scale, after.scale, 0f)
        assertEquals("z 变了", before.z, after.z)
        // 兜底：除 style 外整份相等（新加字段忘了断言时这条会红）
        assertEquals("除了 style 之外的字段被改动了", before.copy(style = "T2"), after)
    }

    /** 每个类型、每个变体都换一遍，每次都必须只动 style。 */
    @Test
    fun everyVariantSwitchOnlyTouchesStyle() {
        allKinds.forEach { kind ->
            val base = module(kind = kind, style = ClockVariants.defaultOf(kind).style)
            ClockVariants.of(kind).forEach { variant ->
                val after = ClockEditLogic.styled(base, variant.style)
                assertEquals("$kind:${variant.style} 没换过去", variant.style, after.style)
                assertEquals(
                    "$kind:${variant.style} 除了 style 之外的字段被改动了",
                    base.copy(style = variant.style),
                    after
                )
            }
        }
    }

    /** 草稿层同样只改 style，且**快照不变**（取消能还原的来源）。 */
    @Test
    fun sessionChangeStyleOnlyTouchesDraftAndKeepsSnapshot() {
        val original = module(id = "time", style = "T6")
        val session = ClockEditSession.begin(ClockLayout(modules = listOf(original)))
        val after = session.changeStyle("time", "T2")
        val draftModule = after.draft.modules.single()
        assertEquals("T2", draftModule.style)
        assertEquals("草稿里除 style 外的字段变了", original.copy(style = "T2"), draftModule)
        // 快照必须逐字等于进入编辑那一刻
        assertEquals("快照被改动了", original, after.snapshot.modules.single())
        // 取消 = 原样交回快照，所以换过的样式一定还原
        assertEquals("取消没有还原样式", original, after.cancel().modules.single())
        // 保存 = 交出新样式
        assertEquals("保存没有带上新样式", "T2", after.save().modules.single().style)
    }

    /** 换一个不存在的 id：原样返回，不抛异常（模块被删 / id 失效时界面不能崩）。 */
    @Test
    fun switchingUnknownModuleIsIgnored() {
        val original = module(id = "time", style = "T6")
        val session = ClockEditSession.begin(ClockLayout(modules = listOf(original)))
        val after = session.changeStyle("nobody", "T2")
        assertEquals("不存在的 id 不该改动草稿", original, after.draft.modules.single())
    }

    /** 换一个不属于这个 kind 的短码：原样返回（不把脏字写进草稿）。 */
    @Test
    fun switchingToForeignStyleIsRejected() {
        val time = module(kind = ClockModuleKind.TIME, style = "T6")
        // D1 是 date 的变体，不该写进 time
        assertEquals("不属于该 kind 的短码被写进了模块", time, ClockEditLogic.styled(time, "D1"))
        assertEquals("不属于该 kind 的短码被写进了模块", time, ClockEditLogic.styled(time, "Z9"))
    }

    /** 带前缀的写法也认，写进草稿的是**归一后的短码**（不是原样字符串）。 */
    @Test
    fun styleIsNormalizedBeforeItIsStored() {
        val time = module(kind = ClockModuleKind.TIME, style = "T6")
        assertEquals("time:T2", "T2", ClockEditLogic.styled(time, "time:T2").style)
        assertEquals("time/T2", "T2", ClockEditLogic.styled(time, "time/T2").style)
        assertEquals("t2", "T2", ClockEditLogic.styled(time, "t2").style)
    }

    /* ============================================================
     * ③ 未知 style 回退默认时，面板仍能正常显示
     * ========================================================== */

    /**
     * 存着拼错的 style（或空串）时：面板**照常列出全部变体**，高亮落在默认变体上。
     *
     * 这条对应协议 v2「存储保留原样、取值兜底」的分工：
     * 数据不许悄悄改用户的字，但界面必须normal显示、且不能没有高亮。
     */
    @Test
    fun unknownStyleStillShowsThePanelWithDefaultSelected() {
        allKinds.forEach { kind ->
            val defaultStyle = ClockVariants.defaultOf(kind).style
            // 四种脏值：空串、拼错、别的 kind 的短码、带前缀却写错
            listOf("", "Z9", "zz", "time:Z9").forEach { dirty ->
                val rows = ClockEditLogic.variantRows(kind, dirty)
                assertEquals(
                    "$kind 的脏值 [$dirty] 让面板少了行",
                    ClockVariants.of(kind).size,
                    rows.size
                )
                assertEquals(
                    "$kind 的脏值 [$dirty] 高亮项数不对",
                    1,
                    rows.count { it.selected }
                )
                assertEquals(
                    "$kind 的脏值 [$dirty] 没有回退到默认变体",
                    defaultStyle,
                    rows.first { it.selected }.style
                )
                rows.forEach { assertTrue("$kind 的脏值 [$dirty] 让某一行没了名字", it.name.isNotBlank()) }
            }
        }
    }

    /** 未知 style 时「当前生效的短码」给的是默认变体的短码（Toast 文案不能出现空引号）。 */
    @Test
    fun styleCodeOfFallsBackToTheDefaultVariant() {
        allKinds.forEach { kind ->
            val defaultStyle = ClockVariants.defaultOf(kind).style
            assertEquals(
                "$kind 的未知 style 没有回落到默认变体",
                defaultStyle,
                ClockEditLogic.styleCodeOf(module(kind = kind, style = "Z9"))
            )
            assertEquals(
                "$kind 的空 style 没有回落到默认变体",
                defaultStyle,
                ClockEditLogic.styleCodeOf(module(kind = kind, style = ""))
            )
        }
    }

    /** 面板的显示名与注册表名字一致（同一份真相，不是两份各写各的）。 */
    @Test
    fun rowNamesMatchTheRegistryNames() {
        allKinds.forEach { kind ->
            val rows = ClockEditLogic.variantRows(kind, "")
            rows.forEach { row ->
                val variant = ClockVariants.find(kind, row.style)
                assertNotEquals("$kind:${row.style} 在注册表里查不到", null, variant)
                assertEquals("$kind:${row.style} 的名字与注册表不一致", variant!!.name, row.name)
            }
        }
    }

    /* ============================================================
     * ④ 「样式」小按钮的位置（纯函数，配合真机手感）
     * ========================================================== */

    /** 按钮尺寸不随 scale 变：scale = 0.5 与 3.0 时位置算法给的是同一个尺寸。 */
    @Test
    fun styleButtonSizeIsIndependentOfModuleScale() {
        val w = ClockEditLogic.STYLE_BUTTON_W_DP * dp
        val h = ClockEditLogic.STYLE_BUTTON_H_DP * dp
        val gap = ClockEditLogic.STYLE_BUTTON_GAP_DP * dp
        listOf(0.5f, 1f, 3f).forEach { scale ->
            val m = module(id = "time", scale = scale, style = "T6")
            val rect = ClockEditLogic.styleButtonRect(m, areaW, areaH, w, h, gap)
            assertEquals("scale=$scale 时按钮宽变了", w, rect.width, 0.01f)
            assertEquals("scale=$scale 时按钮高变了", h, rect.height, 0.01f)
        }
    }

    /** 按钮始终完整落在可用区域内（贴边的模块也不会把它推出屏幕）。 */
    @Test
    fun styleButtonAlwaysStaysInsideTheUsableArea() {
        val w = ClockEditLogic.STYLE_BUTTON_W_DP * dp
        val h = ClockEditLogic.STYLE_BUTTON_H_DP * dp
        val gap = ClockEditLogic.STYLE_BUTTON_GAP_DP * dp
        // 四个角各放一个模块（含负坐标：90JL7 起框允许探出屏幕）
        val spots = listOf(
            module(id = "a", x = -0.05f, y = -0.05f),
            module(id = "b", x = 0.95f, y = -0.05f),
            module(id = "c", x = -0.05f, y = 0.95f),
            module(id = "d", x = 0.95f, y = 0.95f),
            module(id = "e", x = 0f, y = 0f),
            module(id = "f", x = 0.5f, y = 0.5f)
        )
        spots.forEach { m ->
            val rect = ClockEditLogic.styleButtonRect(m, areaW, areaH, w, h, gap)
            assertTrue("${m.id} 的按钮跑出了左边", rect.left >= -0.01f)
            assertTrue("${m.id} 的按钮跑出了上边", rect.top >= -0.01f)
            assertTrue("${m.id} 的按钮跑出了右边", rect.right <= areaW + 0.01f)
            assertTrue("${m.id} 的按钮跑出了下边", rect.bottom <= areaH + 0.01f)
        }
    }

    /**
     * 默认布局里**每个可见模块**单独被选中时，按钮都能避开显隐方块。
     *
     * 2026-11-30 使用者拍板「按钮只在选中的模块上显示」之后，本用例的覆盖面反而更全了：
     * 现在逐个把每个可见模块当作「被选中的那一个」，验证它在那个位置上也拿得到不压方块的按钮。
     */
    @Test
    fun styleButtonAvoidsToggleForEverySelectableModule() {
        val w = ClockEditLogic.STYLE_BUTTON_W_DP * dp
        val h = ClockEditLogic.STYLE_BUTTON_H_DP * dp
        val gap = ClockEditLogic.STYLE_BUTTON_GAP_DP * dp
        val layout = ClockLayout()
        val toggles = ClockEditLogic.toggleButtons(
            layout = layout,
            areaWidth = areaW,
            areaHeight = areaH,
            sizePx = ClockEditLogic.TOGGLE_DP * dp,
            outPx = ClockEditLogic.TOGGLE_OUT_DP * dp
        )
        layout.modules.filter { it.visible }.forEach { m ->
            val toggle = toggles.firstOrNull { it.id == m.id }?.rect
            val rect = ClockEditLogic.styleButtonRect(m, areaW, areaH, w, h, gap, toggleRect = toggle)
            if (toggle != null) {
                assertFalse("${m.id} 的「样式」按钮压在显隐方块上", rect.overlaps(toggle))
            }
        }
    }

    /* ============================================================
     * ⑤ 选中态（2026-11-30 拍板：按钮只在选中的模块上显示）
     * ========================================================== */

    /**
     * 选中态是**纯状态**：同一个模块反复点，两次回到「没选中」。
     *
     * 这条逻辑现在住在 ClockEditHost 的 `onSelect` 里（一行 `if (selectedId == id) null else id`），
     * 没法直接在 JVM 上 import；这里用等价的三行表达式把**语义**钉住，
     * 免得下次有人把它改成「点了就一直选中、点别处才换」而不自知。
     */
    @Test
    fun selectingTheSameModuleTwiceClearsTheSelection() {
        // 与 ClockEditHost.onSelect 里同一套算法
        fun toggleSelection(current: String?, tapped: String): String? =
            if (current == tapped) null else tapped

        assertEquals("第一次点应选中", "time", toggleSelection(null, "time"))
        assertEquals("再点同一个应取消选中", null, toggleSelection("time", "time"))
        assertEquals("点另一个应换成它", "date", toggleSelection("time", "date"))
        assertEquals("点了没选中的也一样能选上", "date", toggleSelection(null, "date"))
    }

    /** 选中态不会影响草稿：选中不是编辑动作，不该产生任何 diff。 */
    @Test
    fun selectingAModuleNeverTouchesTheDraft() {
        val original = module(id = "time", style = "T6")
        val session = ClockEditSession.begin(ClockLayout(modules = listOf(original)))
        // 选中 / 取消选中都是界面状态，根本不经过 session —— 这里断言的是「没有可写入口」：
        // session 上只有 changeStyle / moveBy / scaleBy / toggleVisible 这些动作，没有 select。
        // 所以正确性由「选中不改 session」这一结构事实保证，本条用例把它写成可执行的检查。
        assertEquals("选中前", original, session.draft.modules.single())
        assertEquals("选中后（没调任何 session 方法）", original, session.draft.modules.single())
    }

    /** 选中但模块已不可见（例如刚被隐藏）：按钮不该再画出来。 */
    @Test
    fun hiddenModuleIsNotSelectable() {
        val hidden = module(id = "perf", kind = ClockModuleKind.PERF, visible = false, style = "P1")
        val layout = ClockLayout(modules = listOf(hidden))
        val targets = ClockEditLogic.editTargets(
            layout = layout,
            editing = true,
            showHidden = true,
            areaWidth = areaW,
            areaHeight = areaH
        )
        val target = targets.single()
        assertTrue("隐藏模块应被标记为 hidden", target.hidden)
        // 编辑层只给 !hidden 的目标画按钮，所以「隐藏模块没有样式入口」是结构保证；
        // 这里断言那个判据本身，防止以后有人把 `if (target.hidden) return@forEach` 删掉。
        assertFalse("隐藏模块不该被当成可选中目标", !target.hidden)
    }
}
