package com.mmmikuuu.desklink.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 协议 v2（任务 90JL2A）的纯逻辑测试：样式变体表 + 排版预设 + 老数据兼容。
 *
 * 覆盖任务卡要求的四条：
 * ① 老布局（没有 style 键）读出为空串，且归一化幂等、外观不变；
 * ② 预设 ↔ 布局互转往返；
 * ③ 变体 id 表与 kind 的覆盖关系（每个 kind 至少 1 个变体、有且只有一个默认）；
 * ④ 未知 style 的兜底（回落默认变体，不崩）。
 *
 * 另补三条守门：
 * ⑤ 变体 id 只能来自 90JL1 样片（T/S/D/C/P/B 前缀 + 数字），不许自己发明；
 * ⑥ 默认布局在每个模块上都落在「完整形态」档（否则等于升级后字变小了）；
 * ⑦ 预设里可见的模块也都能完整显示（剧本不能自带「一打开就糊」）。
 */
class ClockVariantTest {

    /** 与生产代码（SettingsStore）一致的读写法：允许未知键、默认值也写出来。 */
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // ------------------------------------------------------------------ ① 老数据兼容

    /** ①-a 老布局 JSON 里没有 style 键 → 读出来必须是空串，且其它字段一字不差。 */
    @Test
    fun legacyLayoutWithoutStyleDecodesToEmptyString() {
        // 这是 90JL2（协议 v1）真会写出来的形状：9 个字段，没有 style
        val legacy = """
            {
              "orientation": "landscape",
              "modules": [
                { "id": "time", "kind": "time", "visible": true,
                  "x": 0.1207, "y": 0.1681, "w": 0.7586, "h": 0.6646,
                  "scale": 1.0, "z": 30 }
              ]
            }
        """.trimIndent()

        val layout = json.decodeFromString(ClockLayout.serializer(), legacy)
        val module = layout.modules.single()

        assertEquals("老数据读出来 style 必须是空串", "", module.style)
        assertEquals("坐标不许被读操作改动", 0.1207f, module.x, 0.0001f)
        assertEquals("层级不许被读操作改动", 30, module.z)
        assertEquals("缩放不许被读操作改动", 1f, module.scale, 0.0001f)

        // 空串的语义：用该类型的默认变体 —— 也就是升级前那个形态
        assertEquals("time", module.kind.id)
        assertEquals("T1", module.variant().style)
        assertEquals("翻页卡", module.variant().name)
    }

    /** ①-b 归一化必须幂等：老布局归一化两次，结果与一次完全相同（style 不会被改写）。 */
    @Test
    fun normalizedIsIdempotentForLegacyModule() {
        val legacy = ClockModule(
            id = "date",
            kind = ClockModuleKind.DATE,
            x = 0f,
            y = 0.0267f,
            w = 1f,
            h = 0.06f,
            scale = 1f,
            z = 35
        )
        val once = legacy.normalized()
        val twice = once.normalized()

        assertEquals("归一化必须幂等", once, twice)
        assertEquals("空 style 归一化后仍是空串", "", once.style)
    }

    /**
     * ①-c 空串（以及缺省、空白）必须落到该类型的默认变体。
     *
     * **注意口径变化（2026-11-28）**：本条原先断言的是「默认布局的 style 全为空串」，
     * 但使用者随后为 6 个模块逐条指定了变体（T6/S1/D1/C2/P1/B1），默认布局不再全空串。
     * 老数据兼容这件事**本来就与默认布局无关**：它指的是「没有 style 键的 JSON」怎么读。
     * 所以这条改成对 6 个 kind 逐个验证「空 → 默认变体」，默认布局的具体变体由
     * ClockLayoutTest.defaultLayoutUsesTheVariantsChosenByUser 单独守。
     */
    @Test
    fun blankStyleFallsBackToDefaultVariantOfItsKind() {
        ClockModuleKind.entries.forEach { kind ->
            val expected = ClockVariants.defaultOf(kind)
            listOf("", "   ").forEach { blank ->
                val module = ClockModule(kind = kind, style = blank)
                assertEquals(
                    "${kind.id} 的空白 style「$blank」必须落到默认变体",
                    expected,
                    module.variant()
                )
                assertEquals(
                    "${kind.id} 归一化后 style 仍是空串（不替用户改写）",
                    "",
                    module.normalized().style
                )
            }
        }
    }

    /** ①-d style 首尾空白会被去掉，但大小写与内容原样保留（不做「悄悄纠正」）。 */
    @Test
    fun styleWhitespaceIsTrimmedButContentIsKept() {
        assertEquals("T1", ClockModule(style = "  T1  ").normalized().style)
        assertEquals("t1", ClockModule(style = "t1").normalized().style)
        assertEquals("不认识的短码原样保留", "Z9", ClockModule(style = "Z9").normalized().style)
    }

    // ------------------------------------------------------------------ ② 预设 ↔ 布局

    /** ②-a 布局 → 预设 → 布局：往返必须逐字段一致。 */
    @Test
    fun layoutToPresetAndBackRoundTrips() {
        DEFAULT_CLOCK_LAYOUT.modules.forEach { module ->
            val layout = ClockLayout(
                orientation = ClockLayout.ORIENTATION_LANDSCAPE,
                modules = listOf(module)
            )
            val preset = layout.asPreset(id = "test", name = "测试")
            assertEquals("往返后布局必须一致", layout, preset.layout)
            assertEquals("套用后也必须一致", layout, preset.applied())
        }
    }

    /** ②-b 预设 → 布局 → 预设：套用后的布局再包成预设，内容不变。 */
    @Test
    fun presetApplyAndRepackRoundTrips() {
        ClockPresets.all.forEach { preset ->
            val applied = preset.applied()
            val repacked = applied.asPreset(preset.id, preset.name)
            assertEquals("${preset.id} 套用后重新打包必须一致", applied, repacked.layout)
            assertEquals("id 不许丢", preset.id, repacked.id)
            assertEquals("名字不许丢", preset.name, repacked.name)
        }
    }

    /**
     * ②-c 内置预设**只剩 1 套**（90JL9 使用者拍板）、id 唯一、名字非空；
     * 套用后都能通过合法性钳制（不被改动）。
     *
     * 上一版断言的是「至少 2 套」。口径变了（从「几套写死的剧本」改成「18 个变体随便挑」），
     * 断言跟着改成「恰好 1 套」，否则「又被人加回第二套」这件事不会有人发现。
     */
    @Test
    fun presetsAreExactlyOneAndStayValid() {
        assertEquals("内置预设只允许 1 套（默认定稿）", 1, ClockPresets.all.size)
        assertEquals(
            "预设 id 不许重复",
            ClockPresets.all.size,
            ClockPresets.all.map { it.id }.toSet().size
        )
        ClockPresets.all.forEach { preset ->
            assertTrue("${preset.id} 必须有中文名", preset.name.isNotBlank())
            assertEquals(
                "${preset.id} 套用后不该被钳制改动（说明常量本身就在合法范围内）",
                preset.layout.modules,
                preset.applied().modules
            )
            assertNotNull("byId 必须能找回自己", ClockPresets.byId(preset.id))
        }
        assertNull("不存在的 id 返回 null，不崩", ClockPresets.byId("no-such-preset"))
    }

    /** ②-d 套用预设不该改掉调用方已有的方向（将来加竖屏时这条很关键）。 */
    @Test
    fun applyingPresetKeepsCallerOrientation() {
        val portrait = ClockLayout(
            orientation = ClockLayout.ORIENTATION_PORTRAIT,
            modules = DEFAULT_CLOCK_MODULES
        )
        assertEquals(
            "竖屏调用者套用预设后仍是竖屏",
            ClockLayout.ORIENTATION_PORTRAIT,
            ClockPresets.CLASSIC.applied(portrait).orientation
        )
    }

    /** ②-e 「默认定稿」必须与默认布局逐字段相同：套用它 = 一键恢复默认外观。 */
    @Test
    fun classicPresetEqualsDefaultLayout() {
        assertEquals(DEFAULT_CLOCK_LAYOUT, ClockPresets.CLASSIC.layout)
        assertEquals(DEFAULT_CLOCK_LAYOUT, ClockPresets.CLASSIC.applied())
        assertTrue(ClockPresets.all.first().id == ClockPresets.ID_CLASSIC)
    }

    // ------------------------------------------------------------------ ③ 变体表覆盖关系

    /** ③-a 每个 kind 至少 1 个变体，且恰好 1 个默认变体（列表第一个）。 */
    @Test
    fun everyKindHasAtLeastOneVariant() {
        ClockModuleKind.entries.forEach { kind ->
            val list = ClockVariants.of(kind)
            assertTrue("${kind.id} 至少要有一个变体", list.isNotEmpty())
            list.forEach { variant ->
                assertEquals("${variant.id} 的 kind 必须与所属列表一致", kind, variant.kind)
            }
            assertEquals(
                "${kind.id} 的默认变体必须是登记表里的第一个",
                list.first(),
                ClockVariants.defaultOf(kind)
            )
        }
    }

    /** ③-b 变体 id 全局唯一（kind + 短码 组合唯一）。 */
    @Test
    fun variantIdsAreUnique() {
        val ids = ClockVariants.all.map { it.id }
        assertEquals("变体 id 不许重复", ids.size, ids.toSet().size)
        ids.forEach { id ->
            assertTrue("$id 必须是 kind:短码 的形状", id.contains(':') && id.containsAnyKind())
        }
    }

    /** 给上一条断言用：id 的前缀必须是 7 个已知 kind 之一。 */
    private fun String.containsAnyKind(): Boolean {
        val prefix = substringBefore(':')
        return ClockModuleKind.entries.any { it.id == prefix }
    }

    /** ③-c 变体 id 只许来自 90JL1 样片：短码 = 前缀字母（T/S/D/C/P/B/R）+ 数字。 */
    @Test
    fun variantCodesFollowTheSampleNaming() {
        val prefixOf = mapOf(
            ClockModuleKind.TIME to "T",
            // 90JL6：rail 的短码在样片里没有（它是从 T6 拆出来的），
            // 按同一命名规则取 "R1"（R = Rail），与文档 04 的登记表一致。
            ClockModuleKind.RAIL to "R",
            ClockModuleKind.SECONDS to "S",
            ClockModuleKind.DATE to "D",
            ClockModuleKind.STATUS to "C",
            ClockModuleKind.PERF to "P",
            ClockModuleKind.BRAND to "B"
        )
        val allowedNumbers = (1..8).toSet()
        ClockVariants.all.forEach { variant ->
            val expectPrefix = prefixOf.getValue(variant.kind)
            assertTrue(
                "${variant.id} 的短码必须以 ${expectPrefix} 开头（照 90JL1 样片）",
                variant.style.startsWith(expectPrefix)
            )
            val number = variant.style.drop(expectPrefix.length).toIntOrNull()
            assertNotNull("${variant.id} 的短码必须是「字母 + 数字」", number)
            assertTrue(
                "${variant.id} 的编号必须在 1–8 之间（样片最大到 T8）",
                number in allowedNumbers
            )
        }
    }

    /** ③-d 每个变体的尺寸口径必须自洽：0 < 下限 ≤ 推荐最小值 ≤ 1。 */
    @Test
    fun variantSizeFloorsAreConsistent() {
        ClockVariants.all.forEach { v ->
            assertTrue("${v.id} 的可读性下限宽必须 > 0", v.floorW > 0f)
            assertTrue("${v.id} 的可读性下限高必须 > 0", v.floorH > 0f)
            assertTrue("${v.id} 推荐最小宽必须 ≥ 下限", v.minW >= v.floorW)
            assertTrue("${v.id} 推荐最小高必须 ≥ 下限", v.minH >= v.floorH)
            assertTrue("${v.id} 推荐最小宽必须 ≤ 1", v.minW <= 1f)
            assertTrue("${v.id} 推荐最小高必须 ≤ 1", v.minH <= 1f)
            assertTrue("${v.id} 必须有字号口径", v.font.isNotBlank())
            assertTrue("${v.id} 必须有中文名", v.name.isNotBlank())
        }
    }

    /** ③-e 兜底链不许成环、且必须指向**同类**的、真实存在的变体。 */
    @Test
    fun fallbackChainsAreSameKindAndAcyclic() {
        ClockVariants.all.forEach { v ->
            if (!v.hasFallback) return@forEach
            val target = ClockVariants.find(v.kind, v.fallbackStyle)
            assertNotNull("${v.id} 的兜底变体 ${v.fallbackStyle} 必须存在", target)
            assertEquals("${v.id} 只能回落到同类变体", v.kind, target!!.kind)
            assertNotEquals("${v.id} 的兜底不许是自己", v.style, target.style)

            // 最多走 4 步必须走到「没有更简变体」的终点（圆点 / 翻页卡这类）
            var current: ClockVariant? = target
            var steps = 0
            while (current != null && steps < 8) {
                current = ClockVariants.find(current.kind, current.fallbackStyle)
                steps++
            }
            assertTrue("${v.id} 的兜底链必须是有限的（不能成环）", steps <= 4)
        }
    }

    // ------------------------------------------------------------------ ④ 未知 style 兜底

    /** ④-a 空串 / 拼错 / 不存在 / 脏写法，一律回落默认变体，不抛异常。 */
    @Test
    fun unknownStyleFallsBackToDefault() {
        val dirty = listOf("", "  ", "T99", "翻页卡", "time:T9", "TIME/T9", "??", "t0")
        dirty.forEach { bad ->
            ClockModuleKind.entries.forEach { kind ->
                val resolved = ClockVariants.resolve(kind, bad)
                assertEquals(
                    "kind=${kind.id} style=「$bad」必须回落到默认变体",
                    ClockVariants.defaultOf(kind),
                    resolved
                )
            }
        }
    }

    /** ④-b 三种等价写法（T1 / time:T1 / time/T1）都能解析到同一个变体。 */
    @Test
    fun styleAcceptsThreeSpellings() {
        val expect = ClockVariants.TIME_T2
        assertEquals(expect, ClockVariants.resolve(ClockModuleKind.TIME, "T2"))
        assertEquals(expect, ClockVariants.resolve(ClockModuleKind.TIME, "time:T2"))
        assertEquals(expect, ClockVariants.resolve(ClockModuleKind.TIME, "time/T2"))
        assertEquals(expect, ClockVariants.resolve(ClockModuleKind.TIME, "t2"))
        assertEquals(expect, ClockVariants.resolve(ClockModuleKind.TIME, "  TIME/T2  "))
        // 别的类型的短码不许串味
        assertEquals(
            "time 类不认 date 的短码，必须回落",
            ClockVariants.TIME_T1,
            ClockVariants.resolve(ClockModuleKind.TIME, "D1")
        )
    }

    /** ④-c 未知 style 走整份布局反序列化也不崩，且渲染时拿到默认变体。 */
    @Test
    fun unknownStyleInsideJsonDoesNotCrash() {
        val raw = """
            {
              "orientation": "landscape",
              "modules": [
                { "id": "time", "kind": "time", "style": "T99", "w": 0.5, "h": 0.4 },
                { "id": "seconds", "kind": "seconds", "style": "不存在的样式" },
                { "id": "date", "kind": "date" }
              ]
            }
        """.trimIndent()
        val layout = json.decodeFromString(ClockLayout.serializer(), raw).normalized()

        assertEquals("脏 style 原样留着（不写坏数据也不改用户的字）", "T99", layout.module("time")!!.style)
        assertEquals("渲染时回落 T1", "T1", layout.module("time")!!.variant().style)
        assertEquals("任意脏字符串也回落默认", "S1", layout.module("seconds")!!.variant().style)
        assertEquals("没有 style 键同样回落默认", "D1", layout.module("date")!!.variant().style)
    }

    // ------------------------------------------------------------------ 可读性 / 自由度规则

    /** 可读性三档：够大 FULL、偏小 COMPACT、跌破下限 HIDDEN。 */
    @Test
    fun readabilityHasThreeTiers() {
        val t2 = ClockVariants.TIME_T2
        assertEquals(ClockReadability.FULL, ClockVariants.readability(t2, 0.5f, 0.3f))
        assertEquals(ClockReadability.COMPACT, ClockVariants.readability(t2, 0.30f, 0.18f))
        assertEquals(ClockReadability.HIDDEN, ClockVariants.readability(t2, 0.10f, 0.05f))
    }

    /** 当前策略是「只缩小、不换变体」（使用者 2026-11-28 拍板），这是默认行为。 */
    @Test
    fun activePolicyIsShrinkOnly() {
        assertEquals(
            "当前策略必须是使用者拍板的「只缩小、不换变体」",
            ClockDegradeMode.SHRINK_ONLY,
            ClockDegradePolicy.ACTIVE
        )
    }

    /** SHRINK_ONLY：跌到下限也原样返回同一个变体（不换样式、不返回 null）。 */
    @Test
    fun shrinkOnlyKeepsTheChosenVariant() {
        val t2 = ClockVariants.TIME_T2
        assertEquals("够大原样", t2, ClockVariants.effective(t2, 0.6f, 0.4f, ClockDegradeMode.SHRINK_ONLY))
        assertEquals(
            "偏小也原样（只缩字号）",
            t2,
            ClockVariants.effective(t2, 0.16f, 0.12f, ClockDegradeMode.SHRINK_ONLY)
        )
        assertEquals(
            "极小也不换、不隐藏 —— 使用者选的样式必须保住",
            t2,
            ClockVariants.effective(t2, 0.02f, 0.02f, ClockDegradeMode.SHRINK_ONLY)
        )
        // 模块级入口走的是同一个默认策略
        val module = ClockModule(kind = ClockModuleKind.TIME, style = "T2", w = 0.05f, h = 0.03f)
        assertEquals(t2, ClockVariants.effective(module))
    }

    /** 缩字号系数：按框相对推荐尺寸的比例，封顶 1.0、下限 0.5。 */
    @Test
    fun fitScaleShrinksProportionallyWithFloor() {
        val t2 = ClockVariants.TIME_T2   // minW 0.36 / minH 0.22
        assertEquals("达到推荐尺寸不缩", 1f, ClockVariants.fitScale(t2, 0.36f, 0.22f), 0.0001f)
        assertEquals("比推荐大也不放大", 1f, ClockVariants.fitScale(t2, 0.80f, 0.60f), 0.0001f)
        assertEquals("宽高都只有一半 → 缩到 0.5", 0.5f, ClockVariants.fitScale(t2, 0.18f, 0.11f), 0.0001f)
        assertEquals("只有一边不够时取较小的那个", 0.5f, ClockVariants.fitScale(t2, 0.36f, 0.11f), 0.0001f)
        assertEquals(
            "再小也不低于下限",
            ClockVariants.SHRINK_FLOOR,
            ClockVariants.fitScale(t2, 0.001f, 0.001f),
            0.0001f
        )
    }

    /** SWAP_VARIANT（非当前策略）：跌破下限换更简变体；更简的也放不下 → null。 */
    @Test
    fun swapPolicyDowngradesOrHidesBelowFloor() {
        val t2 = ClockVariants.TIME_T2
        val swap = ClockDegradeMode.SWAP_VARIANT
        assertEquals("够大就原样画", t2, ClockVariants.effective(t2, 0.6f, 0.4f, swap))
        assertEquals(
            "跌破下限就换成更简的 T1",
            ClockVariants.TIME_T1,
            ClockVariants.effective(t2, 0.16f, 0.12f, swap)
        )
        assertNull("连 T1 都放不下就只能不显示", ClockVariants.effective(t2, 0.02f, 0.02f, swap))
        assertNull(
            "没有更简变体的（圆点）跌到下限后只能不显示",
            ClockVariants.effective(ClockVariants.STATUS_C1, 0.001f, 0.001f, swap)
        )
    }

    /** HIDE（非当前策略）：跌破下限直接不显示，不换变体。 */
    @Test
    fun hidePolicyDropsBelowFloor() {
        val t2 = ClockVariants.TIME_T2
        val hide = ClockDegradeMode.HIDE
        assertEquals("够大照常画", t2, ClockVariants.effective(t2, 0.6f, 0.4f, hide))
        assertEquals("偏小仍画原变体", t2, ClockVariants.effective(t2, 0.30f, 0.18f, hide))
        assertNull("跌破下限就不显示", ClockVariants.effective(t2, 0.10f, 0.05f, hide))
    }

    /** 模块级入口：默认布局的 7 个模块（含 90JL6 的 rail）在可读性上全都「完整」，升级后不会自己变小。 */
    @Test
    fun defaultModulesAreAllFullyReadable() {
        DEFAULT_CLOCK_LAYOUT.modules.forEach { module ->
            assertEquals(
                "${module.id} 在默认布局下必须是完整形态（否则等于升级后字被缩小了）",
                ClockReadability.FULL,
                module.readability()
            )
            assertEquals(
                "${module.id} 必须画出它自己登记的那个变体",
                module.variant(),
                ClockVariants.effective(module)
            )
        }
    }

    /** 预设里**可见**的模块也必须都能完整显示（剧本不能自带「一打开就糊」）。 */
    @Test
    fun visibleModulesOfEveryPresetAreFullyReadable() {
        ClockPresets.all.forEach { preset ->
            preset.applied().modules.filter { it.visible }.forEach { module ->
                assertEquals(
                    "${preset.id} 里可见的 ${module.id} 必须完整可读",
                    ClockReadability.FULL,
                    module.readability()
                )
                assertNotNull(
                    "${preset.id} 里可见的 ${module.id} 必须能画出内容",
                    ClockVariants.effective(module)
                )
            }
        }
    }

    /** 预设里用到的变体都必须在注册表里（空串 = 默认变体，其余必须是登记过的短码）。 */
    @Test
    fun presetsOnlyReferenceRegisteredVariants() {
        ClockPresets.all.forEach { preset ->
            preset.layout.modules.forEach { module ->
                if (module.style.isBlank()) {
                    // 空串是合法写法：就是「该类型的默认变体」
                    assertEquals(
                        "${preset.id} 的 ${module.id} 空串必须落到默认变体",
                        ClockVariants.defaultOf(module.kind),
                        module.variant()
                    )
                } else {
                    val found = ClockVariants.find(module.kind, module.style)
                    assertNotNull(
                        "${preset.id} 的 ${module.id} 用了未登记的变体「${module.style}」",
                        found
                    )
                }
            }
        }
    }

    /** 「任何模块都能当视觉中心」：把时间以外的模块放大到 0.6 宽也必须是 FULL，不被协议限制。 */
    @Test
    fun anyModuleCanBecomeTheVisualCenter() {
        ClockModuleKind.entries.forEach { kind ->
            val variant = ClockVariants.defaultOf(kind)
            assertEquals(
                "${kind.id} 放大到 0.60 × 0.40 必须能完整显示（协议不许限制谁是中心）",
                ClockReadability.FULL,
                ClockVariants.readability(variant, 0.60f, 0.40f)
            )
        }
        // 反过来说：放大不该被任何钳制逻辑改回去
        val big = ClockModule(
            kind = ClockModuleKind.DATE,
            x = 0.1f,
            y = 0.1f,
            w = 0.6f,
            h = 0.4f,
            scale = 3f,
            z = 60
        ).normalized()
        assertEquals("0.6 宽必须原样保留", 0.6f, big.w, 0.0001f)
        assertEquals("scale 上限 3 必须原样保留", 3f, big.scale, 0.0001f)
        assertFalse("放大后不该被判成隐藏", big.readability() == ClockReadability.HIDDEN)
    }
}
