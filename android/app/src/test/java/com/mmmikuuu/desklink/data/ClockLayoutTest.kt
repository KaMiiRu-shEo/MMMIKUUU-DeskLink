package com.mmmikuuu.desklink.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 表盘模块协议的纯数据测试（任务 90JL2）。
 *
 * 覆盖任务卡要求的四条：
 * ① 默认布局能序列化 / 反序列化；
 * ② 老配置（没有 clockLayout）读出来是 null 且不崩；
 * ③ 坐标越界时钳制到合法范围；
 * ④ perf 模块存在、但没有数据时的占位字段。
 *
 * 另外补一条「默认布局必须与 90JL 现状等价」的常量断言：
 * 这些数字是从真机截图上量出来的（见 docs/设计/03-表盘模块协议.md §四），
 * 谁改了默认值，这里会立刻红，避免「升级后第一眼就不一样」。
 */
class ClockLayoutTest {

    /** 与 SettingsStore 生产代码一致的两个开关，保证测的就是真实读写口径。 */
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** ① 默认布局往返：序列化再反序列化必须逐字段一致。 */
    @Test
    fun defaultLayoutSerializesAndDeserializes() {
        val text = json.encodeToString(ClockLayout.serializer(), DEFAULT_CLOCK_LAYOUT)

        // 存进 JSON 的是小写 kind，不是 Kotlin 的枚举名
        assertTrue("kind 必须序列化成小写 id", text.contains("\"kind\":\"time\""))
        assertTrue("必须带 orientation 键", text.contains("\"orientation\":\"landscape\""))

        val back = json.decodeFromString(ClockLayout.serializer(), text)
        assertEquals("往返后必须逐字段一致", DEFAULT_CLOCK_LAYOUT, back)
        assertEquals("90JL6 之后默认布局是 7 个模块（六个旧类型 + rail）", 7, back.modules.size)
    }

    /** ② 老配置：v3 JSON 里没有 clockLayout 时读成 null，且其它字段照常。 */
    @Test
    fun oldSettingsJsonWithoutClockLayoutDecodesToNull() {
        // 这是老版本 App 真实会写出来的形状：schemaVersion=3、没有 clockLayout 这个键
        val legacyJson = """
            {
              "schemaVersion": 3,
              "pcHost": "192.168.1.43",
              "pcWsPort": 8765,
              "authToken": "legacy-token-keep-me",
              "wolMac": "AA:BB:CC:DD:EE:FF",
              "lastOnlineAt": null
            }
        """.trimIndent()

        val settings = json.decodeFromString(AppSettings.serializer(), legacyJson)

        assertNull("老配置没有这个键，必须读出 null", settings.clockLayout)
        assertEquals("192.168.1.43", settings.pcHost)
        assertEquals("legacy-token-keep-me", settings.authToken)
        assertEquals("版本号不许被读操作改动", 3, settings.schemaVersion)

        // null 的语义：渲染层要用默认布局，而不是「什么都没有」
        assertEquals(DEFAULT_CLOCK_LAYOUT, resolveClockLayout(settings.clockLayout))
    }

    /** ③ 坐标越界：负数 / 大于 1 / 宽高为 0 / 层级与缩放越界，全部钳制。 */
    @Test
    fun outOfRangeCoordinatesAreClamped() {
        val fixed = ClockModule(
            id = "",
            kind = ClockModuleKind.BRAND,
            visible = true,
            x = -0.5f,
            y = 2f,
            w = 0f,
            h = 9f,
            scale = 99f,
            z = -5
        ).normalized()

        assertEquals("空 id 要回填类型 id", "brand", fixed.id)
        // 90JL7 放宽：x 允许为负（下限 = -w），只为允许布局框探出屏幕、让外边框贴边
        assertEquals("负数 x 钳到 -w（而不是 0）", -ClockModule.MIN_SIZE, fixed.x, 0.0001f)
        assertEquals("超过 1 的 y 钳到 1 − h? 不：y 上限是 1", 1f, fixed.y, 0.0001f)
        assertEquals("宽为 0 钳到格式下限", ClockModule.MIN_SIZE, fixed.w, 0.0001f)
        assertEquals("高超过 1 钳到 1", 1f, fixed.h, 0.0001f)
        assertEquals("缩放越大越界钳到上限", ClockModule.SCALE_MAX, fixed.scale, 0.0001f)
        assertEquals("层级负数钳到 0", 0, fixed.z)

        // x + w 越过右边界时，把 x 往回推到刚好贴边（而不是把宽压小）
        val pushed = ClockModule(
            x = 0.9f,
            y = 0.95f,
            w = 0.5f,
            h = 0.3f
        ).normalized()
        // 90JL7：x 上限放宽到 1，合法值原样保留（0.9 / 0.95 都在范围内）
        assertEquals("合法值原样保留", 0.9f, pushed.x, 0.0001f)
        assertEquals("合法值原样保留", 0.95f, pushed.y, 0.0001f)
        assertTrue("框至少还有一部分在屏内（左边界 ≤ 1）", pushed.x <= 1f)
        assertTrue("框至少还有一部分在屏内（右边界 ≥ 0）", pushed.x + pushed.w >= 0f)

        // 整份布局也要能一键钳制，且不改变合法值
        val safe = ClockLayout(
            orientation = "sideways",
            modules = listOf(pushed)
        ).normalized()
        assertEquals(
            "不认识的方向按横屏处理",
            ClockLayout.ORIENTATION_LANDSCAPE,
            safe.orientation
        )
        assertEquals(pushed, safe.modules.single())
    }

    /** ④ perf 模块：已定义、默认隐藏、没有数据时用占位符，字段都在合法范围内。 */
    @Test
    fun perfModuleIsDefinedWithoutData() {
        val perf = DEFAULT_CLOCK_LAYOUT.module("perf")
        assertNotNull("默认布局里必须有 perf 模块", perf)
        perf!!

        assertEquals(ClockModuleKind.PERF, perf.kind)
        assertEquals("perf", perf.id)
        assertFalse("本期没有数据，默认不显示", perf.visible)
        assertEquals("默认字号档的缩放系数必须是 1", 1f, perf.scale, 0.0001f)
        assertEquals("占位符固定为一个破折号", "—", CLOCK_PERF_PLACEHOLDER)
        assertTrue("占位符不能是空串", CLOCK_PERF_PLACEHOLDER.isNotBlank())

        // 框本身必须是可渲染的（在 0–1 内、不越界）
        assertTrue(perf.x in 0f..1f)
        assertTrue(perf.y in 0f..1f)
        assertTrue(perf.x + perf.w <= 1f + 0.0001f)
        assertTrue(perf.y + perf.h <= 1f + 0.0001f)
    }

    /** 默认布局的七个模块必须齐全、id 唯一，且归一化是幂等的。 */
    @Test
    fun defaultLayoutCoversAllKindsAndIsIdempotent() {
        val modules = DEFAULT_CLOCK_LAYOUT.modules
        assertEquals("90JL6 之后是 7 个模块：六个旧类型 + rail", 7, modules.size)
        assertEquals(
            "id 不许重复（否则编辑器会改错实例）",
            modules.size,
            modules.map { it.id }.toSet().size
        )
        assertEquals(
            "所有类型一个都不能少（含 90JL6 新增的 rail）",
            ClockModuleKind.entries.toSet(),
            modules.map { it.kind }.toSet()
        )
        assertEquals(
            "合法布局归一化后必须完全不变（幂等）",
            DEFAULT_CLOCK_LAYOUT,
            DEFAULT_CLOCK_LAYOUT.normalized()
        )
    }

    /**
     * 默认布局的「防回退」断言（**90JL2A 已按使用者导出的 JSON 更新期望值**）。
     *
     * 数据来源变了，口径也要跟着写清楚：
     * - 90JL2 那版是从真机截图逐像素换算的（与 90JL 第三轮现状等价）；
     * - 90JL2A 之后是**使用者 2026-11-28 在样片工作台里亲自摆的**，导出 JSON 后原样落地。
     *
     * 所以这条用例现在守的是「别把使用者摆好的布局改回旧值」，而不是「等价于某张截图」。
     * 基准设备仍是 3200×1440、左右各 138px 刘海 → 可用区域 2924×1440。
     */
    @Test
    fun defaultLayoutMatchesCurrentClockPage() {
        val time = DEFAULT_CLOCK_LAYOUT.module("time")!!
        assertEquals(0.1207f, time.x, 0.0001f)
        assertEquals(0.1681f, time.y, 0.0001f)
        assertEquals("使用者 11-28 微调过宽度（0.7586 → 0.7585）", 0.7585f, time.w, 0.0001f)
        assertEquals(0.6646f, time.h, 0.0001f)
        assertTrue("时间必须显示", time.visible)

        // 90JL6：刻度尺是独立模块，位置必须精确接在 time 的下方、
        // 宽/左与 time 相同（这就是"拆分前后视觉一致"的数据保证）。
        val rail = DEFAULT_CLOCK_LAYOUT.module("rail")!!
        assertEquals("rail 与 time 同宽", time.w, rail.w, 0.0001f)
        assertEquals("rail 左边与 time 对齐", time.x, rail.x, 0.0001f)
        assertEquals("rail 顶边 = time 底边", time.y + time.h, rail.y, 0.0001f)
        assertEquals("rail 高 = 原刻度区域高度（0.13 ÷ 1.31 × time 高）", 0.06595f, rail.h, 0.0001f)
        assertEquals("rail 默认 z = 25（time 30 之下、perf 20 之上）", 25, rail.z)
        assertTrue("刻度尺必须显示", rail.visible)

        val seconds = DEFAULT_CLOCK_LAYOUT.module("seconds")!!
        assertEquals("秒线贴屏幕上沿", 0f, seconds.x, 0.0001f)
        assertEquals(0f, seconds.y, 0.0001f)
        assertEquals("秒线横框吃满可用宽度", 1f, seconds.w, 0.0001f)
        assertEquals("h 只是命中区（线本身 3dp）", 0.0403f, seconds.h, 0.0001f)

        val date = DEFAULT_CLOCK_LAYOUT.module("date")!!
        assertEquals("日期贴可用区域顶部", 0f, date.y, 0.0001f)
        // 90JL7 追加修复：原来 w = 1（满宽），满宽的框在编辑器里 x 被钳成 0，日期不能左右拖。
        // 收窄到 0.30 且居中（x = 0.35），文字落点与改前一像素不差。
        assertEquals("日期框收窄到 0.30（可左右拖）", 0.30f, date.w, 0.0001f)
        assertEquals("日期框仍居中（x + w/2 = 0.5）", 0.5f, date.x + date.w / 2f, 0.0001f)
        assertEquals(0.125f, date.h, 0.0001f)

        val status = DEFAULT_CLOCK_LAYOUT.module("status")!!
        assertEquals("状态在左上角（90JL2A 拍板从右上角搬过来）", 0f, status.x, 0.0001f)
        assertEquals(0f, status.y, 0.0001f)
        assertEquals(
            "宽度加宽到 0.196，才能完整放下 C2 的「● 在线 <PC_NAME>」",
            0.196f, status.w, 0.0001f
        )
        assertEquals(0.0625f, status.h, 0.0001f)
        assertTrue("状态必须显示", status.visible)

        val perf = DEFAULT_CLOCK_LAYOUT.module("perf")!!
        assertFalse("perf 仍默认隐藏（本期没有数据）", perf.visible)
        assertEquals(0f, perf.x, 0.0001f)

        val brand = DEFAULT_CLOCK_LAYOUT.module("brand")!!
        assertTrue("brand 在 90JL2A 改为默认显示", brand.visible)
        assertTrue("brand 仍在右下角", brand.x > 0.8f && brand.y > 0.8f)

        // 默认布局必须已经是合法值：一个坐标都不该被钳制
        assertEquals(DEFAULT_CLOCK_LAYOUT, resolveClockLayout(null))
        assertEquals(DEFAULT_CLOCK_LAYOUT, resolveClockLayout(DEFAULT_CLOCK_LAYOUT))
    }

    /**
     * 90JL2A 新增：默认布局里六个模块的变体必须就是使用者选定的那六个。
     *
     * 使用者 2026-11-28 逐条指定：**T6 / S1 / D1 / C2 / P1 / B1**。
     * 这条用例的作用是：谁把默认变体改回别的值，会立刻红，避免"升级后第一眼就换了个样式"。
     */
    @Test
    fun defaultLayoutUsesTheVariantsChosenByUser() {
        assertEquals("time 用 T6 日刻度", "T6", DEFAULT_CLOCK_LAYOUT.module("time")!!.style)
        assertEquals("seconds 用 S1 顶线", "S1", DEFAULT_CLOCK_LAYOUT.module("seconds")!!.style)
        assertEquals("date 用 D1 单行小字", "D1", DEFAULT_CLOCK_LAYOUT.module("date")!!.style)
        assertEquals("status 用 C2 文字行", "C2", DEFAULT_CLOCK_LAYOUT.module("status")!!.style)
        assertEquals("perf 用 P1 单行", "P1", DEFAULT_CLOCK_LAYOUT.module("perf")!!.style)
        assertEquals("brand 用 B1 角落小字", "B1", DEFAULT_CLOCK_LAYOUT.module("brand")!!.style)
        assertEquals("rail 用 R1 日刻度尺（90JL6 拆出的默认变体）", "R1", DEFAULT_CLOCK_LAYOUT.module("rail")!!.style)

        // 每个变体都必须能真的解析出来（不是靠兜底混过去的）
        DEFAULT_CLOCK_LAYOUT.modules.forEach { module ->
            val resolved = ClockVariants.find(module.kind, module.style)
            assertNotNull("${module.id} 的变体「${module.style}」必须在注册表里", resolved)
            assertEquals("${module.id} 解析结果不许回落", module.style, resolved!!.style)
        }
    }

    /**
     * C2 的宽度必须真的够放「点 + 在线 + 电脑名」，否则等于"登记了却显示不全"。
     *
     * 口径：基准设备可用区 2924px 宽，完整一行实测约 572px → 0.1957 归一化。
     * 这里断言框宽 ≥ 变体登记的 minW，把「加宽」这件事钉死在数据里。
     */
    @Test
    fun statusBoxIsWideEnoughForC2() {
        val status = DEFAULT_CLOCK_LAYOUT.module("status")!!
        val c2 = ClockVariants.resolve(ClockModuleKind.STATUS, "C2")
        assertEquals("C2", c2.style)
        assertTrue(
            "status 框宽 ${status.w} 必须 ≥ C2 的推荐最小宽 ${c2.minW}，否则电脑名会被截断",
            status.w >= c2.minW
        )
        assertEquals(
            "status 在默认布局下必须是完整形态",
            ClockReadability.FULL,
            status.readability()
        )
    }
    /**
     * 90JL2A 新增：默认布局里三个顶部模块的**已知重叠**必须如实存在，不许被谁"顺手"挪开。
     *
     * 使用者导出的坐标让 seconds / date / status 都以 y = 0 起框，视觉上互相覆盖；
     * 重叠由 z 决定先后（status 50 > seconds 40 > date 35）。这条用例的作用是：
     * 将来谁想"修正"这个重叠，会先让这条红，从而被迫回来看这里为什么允许重叠。
     */
    @Test
    fun topModulesAreIntentionallyOverlapping() {
        val seconds = DEFAULT_CLOCK_LAYOUT.module("seconds")!!
        val date = DEFAULT_CLOCK_LAYOUT.module("date")!!
        val status = DEFAULT_CLOCK_LAYOUT.module("status")!!

        assertEquals("三个模块都贴顶", 0f, seconds.y, 0.0001f)
        assertEquals(0f, date.y, 0.0001f)
        assertEquals(0f, status.y, 0.0001f)

        assertTrue("层级必须 status > seconds > date", status.z > seconds.z && seconds.z > date.z)
    }
}
