package com.mmmikuuu.desklink.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 变体**覆盖关系**与预设精简的单测（任务 90JL9）。
 *
 * 这份文件只回答三个问题，一个问题一组：
 *
 * ① **有没有变体在「回落」**：注册表里的每个 id，都必须能在渲染器表 [ClockRenderers]
 *    里找到属于自己的那一项，而且是**一一对应**（多一个少一个都红）；
 * ② **预设是不是只剩一套**：`ClockPresets.all` 必须是 1 套，且那套就是默认定稿；
 * ③ **老配置里写了已删除的预设 id 会不会崩**：`instrument` / `vertical` 一律回落
 *    `classic`，不抛异常、不返回 null。
 *
 * 为什么 ① 要靠「表」而不是靠「读源码」：源码里的 when 分支没法在 JVM 上枚举，
 * 而「漏写一个分支」正是本任务要消灭的失败模式。把分派键抽成枚举之后，
 * 「注册表有、表里没有」和「表里有、注册表没有」都变成了可断言的事实。
 */
class ClockVariantCoverageTest {

    /** 与生产代码（SettingsStore）一致的读写法：允许未知键、默认值也写出来。 */
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // ---------------------------------------------------------------- ① 无回落

    /**
     * ①-a 注册表里的**每一个**变体都必须在渲染器表里各有一项。
     *
     * 这条就是「不许回落到默认变体」的可执行版本：只要有一个变体映射不到渲染器，
     * 它在界面上就只能画成别的东西（= 回落），而这条断言会立刻变红。
     */
    @Test
    fun everyRegisteredVariantHasItsOwnRenderer() {
        ClockVariants.all.forEach { variant ->
            val renderer = ClockRenderers.of(variant)
            assertNotNull(
                "变体 ${variant.id}（${variant.name}）在渲染器表里没有对应实现 —— 这就是一处回落",
                renderer
            )
            assertEquals(
                "变体 ${variant.id} 不能借用别的类型的渲染器",
                variant.kind,
                renderer!!.kind
            )
            assertEquals(
                "变体 ${variant.id} 的短码与渲染器表必须逐字相同",
                variant.style.uppercase(),
                renderer.style
            )
        }
    }

    /**
     * ①-b 反向：渲染器表里**不许有多余项**。
     *
     * 反过来的漏洞同样存在 —— 表里留着一个注册表早就删掉的渲染器，
     * 会让人误以为「这个变体还在」，也让文档与代码对不上。
     */
    @Test
    fun everyRendererMapsBackToARegisteredVariant() {
        ClockRenderer.entries.forEach { renderer ->
            val variant = ClockVariants.find(renderer.kind, renderer.style)
            assertNotNull(
                "渲染器 ${renderer.name}（${renderer.variantId}）在注册表里不存在 —— 多余实现要删掉",
                variant
            )
            assertEquals(
                "渲染器 ${renderer.name} 的变体 id 与注册表不一致",
                variant!!.id,
                renderer.variantId
            )
        }
    }

    /**
     * ①-c 两侧的数量逐个类型相等：不留「某类多登记了 1 个变体、少写了 1 个渲染器」。
     *
     * 逐类型比而不是只比总数：总数相等也可能是一边走了一个、另一边多了一个。
     */
    @Test
    fun rendererCountMatchesRegistryCountForEveryKind() {
        ClockModuleKind.entries.forEach { kind ->
            assertEquals(
                "${kind.id} 的变体数与渲染器数必须相等",
                ClockVariants.of(kind).size,
                ClockRenderers.of(kind).size
            )
            // 顺序也要一致：注册表第一个是默认变体，渲染器表里同位置也必须是它
            assertEquals(
                "${kind.id} 的默认变体在渲染器表里必须排第一（顺序即约定）",
                ClockVariants.defaultOf(kind).style,
                ClockRenderers.of(kind).first().style
            )
        }
    }

    /**
     * ①-d 变体总数一个不少，且每个都有独立渲染器（本任务的硬指标）。
     *
     * **关于「18 还是 17」（任务卡说 18，实测 17，以代码为准）**：
     * `grep -c "ClockVariant(" ClockLayout.kt` 数出 **18**，但那 18 里有一条是
     * `data class ClockVariant(` 的构造器声明本身，不是变体。
     * 真正的登记项是 **17** 个，逐类拆分可复核：
     * time 4（T1/T2/T5/T6）+ rail 1（R1）+ seconds 1（S1）+ date 2（D1/D2）
     * + status 3（C1/C2/C5）+ perf 4（P1/P3/P4/P5）+ brand 2（B1/B3）= 17。
     * 文档 `04-模块变体清单.md` 的登记表也是 17 行，与之吻合。
     *
     * 本卡的要求「注册表里每个变体都要有真实现」因此按 **17 个**成立；
     * 若要凑成 18，得**新增**一个变体（样片里还有 T3/T4/T7/T8、S2–S5、D3–D5、C3/C4、P2、B2/B4/B5），
     * 那属于范围外的新增，已作为人工决策项登记在报告 §七。
     *
     * 这个数字被写死成断言：以后有人删掉一个变体（或删掉它的渲染器），这里先红。
     */
    @Test
    fun allRegisteredVariantsExist() {
        assertEquals("注册表必须是 17 个变体（18 是 grep 把构造器声明也数进去了）", 17, ClockVariants.all.size)
        assertEquals("渲染器表也必须与注册表等长", ClockVariants.all.size, ClockRenderer.entries.size)
        // 渲染器名字本身不许重复（否则 when 分支会撞车）
        val names = ClockRenderer.entries.map { it.name }
        assertEquals("渲染器名字不许重复", names.size, names.toSet().size)
        // (kind, style) 组合也不许重复
        val pairs = ClockRenderer.entries.map { it.kind.id + ":" + it.style }
        assertEquals("(类型, 短码) 组合不许重复", pairs.size, pairs.toSet().size)
    }

    /**
     * ①-e 「渲染器表查不到」必须返回 null，**不许偷偷兜底成默认变体**。
     *
     * 兜底会让「忘了加渲染器」变成静默的画错；这里明确钉住 null 这个契约。
     */
    @Test
    fun rendererLookupDoesNotSilentlyFallBack() {
        assertNull("不存在的短码必须查不到（不许兜底）", ClockRenderers.of(ClockModuleKind.TIME, "T9"))
        assertNull("空短码也查不到", ClockRenderers.of(ClockModuleKind.DATE, ""))
        assertNull("别的类型的短码不许串味", ClockRenderers.of(ClockModuleKind.TIME, "D1"))
        // 三种写法都要认（与 ClockVariants.find 同一套宽容口径）
        assertNotNull("带类型前缀也要能查到", ClockRenderers.of(ClockModuleKind.TIME, "time:T2"))
        assertNotNull("小写也要能查到", ClockRenderers.of(ClockModuleKind.PERF, "p4"))
    }

    // ---------------------------------------------------------------- ② 预设只剩一套

    /** ②-a 内置预设恰好 1 套，且就是默认定稿。 */
    @Test
    fun onlyOneBuiltInPresetRemains() {
        assertEquals("内置预设只允许 1 套", 1, ClockPresets.all.size)
        assertEquals("那唯一一套必须是 classic", ClockPresets.ID_CLASSIC, ClockPresets.all[0].id)
        assertEquals("名字必须是「默认定稿」", "默认定稿", ClockPresets.all[0].name)
        assertEquals("默认预设必须逐字段等于默认布局", DEFAULT_CLOCK_LAYOUT, ClockPresets.all[0].layout)
    }

    /** ②-b 删掉的两套 id 不许再出现在 all 里（否则等于没删）。 */
    @Test
    fun removedPresetIdsAreGoneFromTheList() {
        val ids = ClockPresets.all.map { it.id }
        assertFalse("instrument 必须已从内置预设里删除", ids.contains(ClockPresets.ID_INSTRUMENT_LEGACY))
        assertFalse("vertical 必须已从内置预设里删除", ids.contains(ClockPresets.ID_VERTICAL_LEGACY))
        assertNull("byId(\"instrument\") 必须查不到（删除是彻底的）", ClockPresets.byId(ClockPresets.ID_INSTRUMENT_LEGACY))
        assertNull("byId(\"vertical\") 必须查不到", ClockPresets.byId(ClockPresets.ID_VERTICAL_LEGACY))
    }

    /** ②-c 内置预设的可见模块仍然全部「完整可读」（剧本不能自带「一打开就糊」）。 */
    @Test
    fun theOnlyPresetIsFullyReadable() {
        ClockPresets.all.single().applied().modules.filter { it.visible }.forEach { module ->
            assertEquals(
                "默认定稿里的 ${module.id} 必须完整可读",
                ClockReadability.FULL,
                module.readability()
            )
        }
    }

    // ---------------------------------------------------------------- ③ 老配置兜底

    /**
     * ③-a 老配置里带已删除的预设 id：`fallbackOf` 一律回落默认定稿，**不崩、不返回 null**。
     *
     * 这是本任务第四条硬性要求（「老配置里带 instrument / vertical 的要能回落不崩」）
     * 的可执行版本。`fallbackOf` 的返回类型本身不可空，所以「不崩」由编译期 + 这条断言共同保证。
     */
    @Test
    fun removedPresetIdsFallBackToClassicWithoutCrashing() {
        val legacy = listOf(
            ClockPresets.ID_INSTRUMENT_LEGACY,
            ClockPresets.ID_VERTICAL_LEGACY,
            "  instrument  ",       // 带空白的脏 id
            "INSTRUMENT",           // 大写
            "Vertical",             // 首字母大写
            "",                     // 空串 = 没选预设
            "no-such-preset",       // 完全不认识的 id
            "classic"               // 唯一能查到的那个
        )
        legacy.forEach { id ->
            val preset = ClockPresets.fallbackOf(id)
            assertEquals("id=「$id」必须回落成默认定稿", ClockPresets.ID_CLASSIC, preset.id)
            // 注意口径：classic 的 layout 与 DEFAULT_CLOCK_LAYOUT 逐字段相同，
            // 但 applied() 会再归一化一次；两者都断言，多余的那次归一化必须幂等。
            assertEquals("回落后的布局必须逐字段等于默认布局", DEFAULT_CLOCK_LAYOUT, preset.layout)
            // 回落出来的东西必须能直接套用（不抛异常、结果合法）
            val applied = preset.applied()
            assertEquals("回落后的布局套用后仍是合法的默认布局", DEFAULT_CLOCK_LAYOUT, applied)
        }
    }

    /** ③-b `isRemovedId` 能认出这两套（界面据此提示「此预设已下线」）。 */
    @Test
    fun removedIdsAreRecognizable() {
        assertTrue("instrument 应被认出是已删除预设", ClockPresets.isRemovedId("instrument"))
        assertTrue("vertical 应被认出是已删除预设", ClockPresets.isRemovedId("  VERTICAL  "))
        assertFalse("classic 不是已删除预设", ClockPresets.isRemovedId("classic"))
        assertFalse("空格串不是已删除预设", ClockPresets.isRemovedId(""))
        assertFalse("不认识的 id 不算已删除预设", ClockPresets.isRemovedId("my-template"))
    }

    /**
     * ③-c 整份老配置（模板里存过一个已删除预设的布局）读出来仍然能渲染。
     *
     * 这条走的是真正的 JSON 反序列化路径：老配置里 `clockTemplates` 可能带着
     * 一套用 T5 / D2 / C5 / B3 的布局（原「竖构时刻表」），升级后这些变体全部有真实现，
     * 所以它读出来必须：① 不崩；② 每个模块都能分派到自己的渲染器。
     */
    @Test
    fun legacyConfigWithRemovedPresetsStillRenders() {
        // 这里只反序列化 `clockTemplates` 这个**元素类型**（ClockPreset），不套 AppSettings 外壳：
        // 外壳字段（token / 地址等）与本卡无关，套进来只会让测试变脆。
        val raw = """
            [
                { "id": "instrument", "name": "仪表读数",
                  "layout": { "orientation": "landscape", "modules": [
                    { "id": "time", "kind": "time", "style": "T2", "w": 0.84, "h": 0.60 },
                    { "id": "perf", "kind": "perf", "style": "P4", "w": 0.30, "h": 0.10 }
                  ] } },
                { "id": "vertical", "name": "竖构时刻表",
                  "layout": { "orientation": "landscape", "modules": [
                    { "id": "time", "kind": "time", "style": "T5", "w": 0.22, "h": 0.62 },
                    { "id": "date", "kind": "date", "style": "D2", "w": 0.12, "h": 0.24 },
                    { "id": "status", "kind": "status", "style": "C5", "w": 0.26, "h": 0.05 },
                    { "id": "brand", "kind": "brand", "style": "B3", "w": 0.05, "h": 0.16 }
                  ] } }
            ]
        """.trimIndent()

        val templates = json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(ClockPreset.serializer()),
            raw
        )

        assertEquals("老配置里的两份模板都要读出来", 2, templates.size)
        templates.forEach { preset ->
            // id 原样保留（不替用户改名 —— 与「未知 style 原样留着」同一口径）
            assertTrue(
                "老模板 id 必须原样保留：${preset.id}",
                preset.id == ClockPresets.ID_INSTRUMENT_LEGACY || preset.id == ClockPresets.ID_VERTICAL_LEGACY
            )
            // 但「这个 id 现在还存不存在」走 fallbackOf，必须回落 classic
            assertEquals(
                "${preset.id} 现在应回落成默认定稿",
                ClockPresets.ID_CLASSIC,
                ClockPresets.fallbackOf(preset.id).id
            )
            // 每个模块都必须能分派到自己那个渲染器（= 不再有回落）
            preset.layout.modules.forEach { module ->
                val renderer = ClockRenderers.of(module.variant())
                assertNotNull("${preset.id} 的 ${module.id} 必须能分派到渲染器", renderer)
                assertEquals(
                    "${preset.id} 的 ${module.id} 必须画成它自己登记的变体（不是默认变体）",
                    module.style.uppercase(),
                    renderer!!.style
                )
            }
        }
    }

    /**
     * ③-d 老**布局**（不是模板）里带已删除预设用过的变体，渲染同样不受影响。
     *
     * 与 ③-c 的区别：这条验的是 `AppSettings.clockLayout` 这一份存盘布局，
     * 它同样是升级后原样读进来的东西。
     */
    @Test
    fun legacyStoredLayoutWithEveryVariantStillResolves() {
        ClockVariants.all.forEach { variant ->
            val layout = ClockLayout(
                orientation = ClockLayout.ORIENTATION_LANDSCAPE,
                modules = listOf(
                    ClockModule(
                        id = "m-" + variant.id.replace(':', '-'),
                        kind = variant.kind,
                        style = variant.style,
                        x = 0.1f,
                        y = 0.1f,
                        w = 0.5f,
                        h = 0.4f
                    )
                )
            ).normalized()

            val module = layout.modules.single()
            assertEquals("${variant.id} 读出后仍是自己（不许被归一化改掉）", variant, module.variant())
            assertEquals(
                "${variant.id} 必须分派到自己那个渲染器",
                variant.style,
                ClockRenderers.of(module.variant())!!.style
            )
        }
    }
}
