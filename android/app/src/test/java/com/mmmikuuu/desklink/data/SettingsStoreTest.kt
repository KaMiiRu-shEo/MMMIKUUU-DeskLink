package com.mmmikuuu.desklink.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * SettingsStore 的核心契约测试（对应 PLAN.md §7.1、任务 04 与任务 21 的验收）：
 * 1. 写读往返一致；
 * 2. JSON 损坏时回退全默认值，且原值备份存在、原文件不被覆盖；
 * 3. schemaVersion 0 → 当前版本迁移后字段值正确；
 * 4. schemaVersion 比当前大时拒绝写入；
 * 5. v1 → v2 只复制过渡页背景图，旧字段一个不丢；
 * 6. v2 缺 appearance 时用默认值；
 * 7. 蒙层强度读写都钳进 0–80；
 * 8. 任务 26：lastOnlineAt 往返持久化；
 * 9. 任务 26：v2 → v3 迁移后旧值（ip / token / 桌搭 / 三张背景图 / 主题模式）全保留、lastOnlineAt=null；
 * 10. 任务 26 / 90A：每次「非在线 → 在线」都写一次「上次在线时间」（不再有 1 分钟防抖），且不会冲掉别的字段。
 *
 * 说明：这里用真实的 DataStore（落在项目内的 `app/build/tmp` 下），不 mock 文件系统，
 * 这样「写进去的东西到底能不能读回来」才是真的被验证过。
 */
class SettingsStoreTest {

    /** 单个用例的临时工作目录，用完就删。 */
    private lateinit var workDir: File

    /** DataStore 自己的协程作用域，用例结束时取消。 */
    private lateinit var dataStoreScope: CoroutineScope

    private lateinit var dataStore: DataStore<Preferences>

    /** 被测对象。 */
    private lateinit var store: SettingsStore

    /** 直接读写 JSON key 用的 Preferences key。 */
    private val keyJson = stringPreferencesKey(SettingsStore.KEY_SETTINGS_JSON)
    private val keyJsonBackup = stringPreferencesKey(SettingsStore.KEY_SETTINGS_JSON_BAK)

    @Before
    fun setUp() {
        // 任务 90JK：清掉「当前默认桌面」的探测缓存，保证本文件里的断言不受别的用例影响
        LauncherProbe.invalidate()
        // 刻意不放到系统临时目录：受限环境（沙箱）里系统临时目录可能不可写，
        // 放在工程 build 目录下最稳，且会被 gradle clean 自然清掉
        val baseDir = File("build/tmp/settings-store-test")
        workDir = File(baseDir, "case-${System.nanoTime()}")
        assertTrue("创建测试目录失败：${workDir.absolutePath}", workDir.mkdirs())

        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStore = PreferenceDataStoreFactory.create(scope = dataStoreScope) {
            File(workDir, "${SettingsStore.DATA_STORE_FILE}.preferences_pb")
        }
        store = SettingsStore(dataStore)
    }

    @After
    fun tearDown() {
        dataStoreScope.cancel()
        workDir.deleteRecursively()
    }

    /**
     * 用例 1：写入后读回来，每一个字段都必须一模一样。
     *
     * 同时校验「单 key 整块 JSON」这条硬性要求：Preferences 里只能有 settings_json 一个 key。
     */
    @Test
    fun saveLoadRoundTripKeepsAllFields() = runTest {
        val original = AppSettings(
            pcHost = "192.168.1.2",
            pcWsPort = 9000,
            authToken = "token-abc-123",
            readyPort = 22,
            wolMac = "AA:BB:CC:DD:EE:FF",
            wolBroadcast = "192.168.1.255",
            deskSetup = DeskSetup(
                foregroundApp = PACKAGE_FLIP_CLOCK,
                backgroundApps = listOf(PACKAGE_LIVE2D)
            ),
            // 预留字段也一起走一遍，保证序列化没有漏
            overlays = listOf(
                OverlayInstance(
                    id = "perf-1",
                    metrics = listOf("cpu_usage", "gpu_usage"),
                    style = OverlayStyle(backgroundHex = "#C0000000"),
                    portrait = OverlayGeometry(x = 10, y = 20, width = 200, height = 120),
                    landscape = OverlayGeometry(x = 30, y = 40, width = 300, height = 140),
                    locked = true
                )
            ),
            transition = TransitionConfig(
                imageUri = "content://test/image/1",
                title = "开机中",
                subtitle = "请稍等",
                backgroundColorHex = "#FF102030",
                effect = "slide",
                shutdownDurationMs = 8000L
            ),
            appearance = AppearanceConfig(
                themeMode = "light",
                reduceMotion = true,
                mainBackgroundUri = "content://test/main",
                panelBackgroundUri = "content://test/panel",
                transitionBackgroundUri = "content://test/transition",
                scrimPercent = 65
            ),
            debug = DebugConfig(
                enabled = true,
                verboseLog = true,
                showDebugOverlay = true,
                mockPerfData = true,
                mockPcState = "off",
                skipWolProbe = true,
                logWsMessages = true
            )
        )

        assertTrue("保存应当成功", store.save(original))
        // 数据类是 data class，equals 会逐字段比较，这里等于逐字段核对
        assertEquals("往返后必须逐字段一致", original, store.load())
        // StateFlow 也要同步到同一份值，界面才不会显示旧配置
        assertEquals(original, store.settings.value)

        // 硬性要求：单 key。Preferences 里只允许出现 settings_json
        val keys = dataStore.data.first().asMap().keys.map { it.name }
        assertEquals(listOf(SettingsStore.KEY_SETTINGS_JSON), keys)

        // 存的是「整块 JSON」：schemaVersion 与嵌套对象都必须在文件里
        val raw = readRawJson()
        assertNotNull("settings_json 应该已经写入", raw)
        assertTrue("整块 JSON 里应当有 schemaVersion", raw!!.contains("\"schemaVersion\":3"))
        assertTrue("整块 JSON 里应当有 deskSetup", raw.contains("\"deskSetup\""))
        assertTrue("整块 JSON 里应当有 protectedPackages", raw.contains("\"protectedPackages\""))
        assertTrue("整块 JSON 里应当有 appearance", raw.contains("\"appearance\""))

        // 另一个入口 saveDebounced 也要能正常落盘（会先等 500ms 防抖窗口）
        val updated = original.copy(pcHost = "192.168.1.3", wolMac = "11:22:33:44:55:66")
        assertTrue("saveDebounced 应当成功落盘", store.saveDebounced(updated))
        assertEquals(updated, store.load())
    }

    /**
     * 用例 2：把 JSON 改坏一个字符后再读。
     *
     * 期望：不崩、回退全默认值、原文件不被覆盖、原值出现在 settings_json_bak 里。
     */
    @Test
    fun brokenJsonFallsBackToDefaultsAndBacksUp() = runTest {
        // 先存一份好配置，确认它本来是能读出来的
        val good = AppSettings(
            pcHost = "10.0.0.8",
            pcWsPort = 8765,
            authToken = "keep-me",
            wolMac = "AA:BB:CC:DD:EE:FF"
        )
        assertTrue(store.save(good))
        assertEquals(good, store.load())

        // 手工改坏一个字符：把 "10.0.0.8" 里的第二个点换成引号。
        // 长度不变，JSON 直接非法（模拟用户在文件里手滑改错）
        val rawBefore = readRawJson()!!
        val broken = rawBefore.replace("\"10.0.0.8\"", "\"10.0\"0.8\"")
        assertTrue("构造损坏 JSON 失败，原文里没找到 pcHost", broken != rawBefore)
        writeRawJson(broken)

        // 重新读取：不许抛异常，必须回到全默认值
        val recovered = store.load()
        assertEquals("损坏后必须回退到全默认值", AppSettings(), recovered)
        assertEquals("", recovered.pcHost)
        assertEquals("", recovered.authToken)

        // 原文件一个字都不能动
        assertEquals("损坏的原文不允许被覆盖", broken, readRawJson())

        // 备份里必须能找到原值
        val backup = readRawJsonBackup()
        assertNotNull("settings_json_bak 必须存在", backup)
        assertEquals(broken, backup)
        assertTrue("备份里应当能找回原来的 token", backup!!.contains("keep-me"))
    }

    /**
     * 用例 3：schemaVersion 0 → 3 迁移（0→1、1→2 分支保持原样，再走 2→3）。
     *
     * 期望：老配置里用户填过的值一个不少，缺的新字段补成默认值，版本号变成当前版本。
     */
    @Test
    fun migratesSchemaVersionZeroToCurrent() = runTest {
        // 模拟旧版本 App 写下的 v0 配置：没有 deskSetup，也没有 protectedPackages
        val legacyJson = """
            {
              "schemaVersion": 0,
              "pcHost": "172.16.5.9",
              "pcWsPort": 9443,
              "authToken": "legacy-token",
              "readyPort": 22,
              "wolMac": "AA:BB:CC:DD:EE:FF",
              "wolBroadcast": "172.16.5.255"
            }
        """.trimIndent()
        writeRawJson(legacyJson)

        val migrated = store.load()

        assertEquals("版本号必须迁移到当前版本 3", 3, migrated.schemaVersion)
        // 用户填过的值原样保留
        assertEquals("172.16.5.9", migrated.pcHost)
        assertEquals(9443, migrated.pcWsPort)
        assertEquals("legacy-token", migrated.authToken)
        assertEquals(22, migrated.readyPort)
        assertEquals("AA:BB:CC:DD:EE:FF", migrated.wolMac)
        assertEquals("172.16.5.255", migrated.wolBroadcast)
        // v0 没有的两块由迁移补上
        assertEquals(DEFAULT_DESK_SETUP, migrated.deskSetup)
        // 任务 90JK：v0 补的保护名单取「运行时探测到的当前桌面」（有缓存用缓存，没有就回退）
        assertEquals(cachedProtectedPackages(), migrated.protectedPackages)
        // v2 的 appearance 没有历史值可继承，六项全取默认值
        assertEquals(AppearanceConfig(), migrated.appearance)
        // 读的时候只返回迁移结果，不偷偷写盘，文件仍是用户原来那份 v0
        assertEquals("读操作不允许改写原文件", legacyJson, readRawJson())

        // 写入路径同样要迁移：v0 的对象落盘之后必须是 v2
        assertTrue(store.save(AppSettings(schemaVersion = 0, pcHost = "192.168.1.30")))
        val afterSave = store.load()
        assertEquals("写盘后版本号必须是 3", 3, afterSave.schemaVersion)
        assertEquals("192.168.1.30", afterSave.pcHost)
        assertTrue(
            "落盘的 JSON 里 schemaVersion 必须是 3",
            readRawJson()!!.contains("\"schemaVersion\":3")
        )
    }

    /**
     * 用例 4：schemaVersion 1 → 2 迁移。
     *
     * 构造一份「手机上正在用的 v1 配置」（PC 地址/token/桌搭应用/过渡页背景图/debug 全有），
     * 期望：旧字段一个不少，且过渡页背景图自动复制到 appearance.transitionBackgroundUri。
     */
    @Test
    fun migrateV1ToV2KeepsOldFields() = runTest {
        val legacyImageUri = "content://com.android.providers.media.documents/document/image%3A1001"
        val v1Json = """
            {
              "schemaVersion": 1,
              "pcHost": "192.168.1.2",
              "pcWsPort": 8765,
              "authToken": "v1-token-keep-me",
              "readyPort": 3389,
              "wolMac": "AA:BB:CC:DD:EE:FF",
              "wolBroadcast": "192.168.1.255",
              "deskSetup": {
                "foregroundApp": "cn.youxiao.flitik",
                "backgroundApps": ["com.pavostudio.live2dviewerex.floatingviewer"]
              },
              "transition": {
                "imageUri": "content://com.android.providers.media.documents/document/image%3A1001",
                "title": "正在唤醒电脑…",
                "subtitle": "旧配置副标题",
                "backgroundColorHex": "#FF000000",
                "effect": "fade",
                "shutdownDurationMs": 3000
              },
              "autoEnterDeskOnBoot": false,
              "autoShowPanelOnScreenOn": false,
              "gridSizeDp": 24,
              "logBufferSize": 600,
              "debug": {
                "enabled": true,
                "verboseLog": true,
                "showDebugOverlay": false,
                "mockPerfData": false,
                "mockPcState": "offline",
                "skipWolProbe": true,
                "logWsMessages": true
              }
            }
        """.trimIndent()
        writeRawJson(v1Json)

        val migrated = store.load()

        assertEquals("版本号必须迁移到当前版本 3", 3, migrated.schemaVersion)
        // 用户填过的旧字段逐项保留
        assertEquals("192.168.1.2", migrated.pcHost)
        assertEquals(8765, migrated.pcWsPort)
        assertEquals("v1-token-keep-me", migrated.authToken)
        assertEquals(3389, migrated.readyPort)
        assertEquals("AA:BB:CC:DD:EE:FF", migrated.wolMac)
        assertEquals("192.168.1.255", migrated.wolBroadcast)
        assertEquals(
            DeskSetup(
                foregroundApp = PACKAGE_FLIP_CLOCK,
                backgroundApps = listOf(PACKAGE_LIVE2D)
            ),
            migrated.deskSetup
        )
        assertEquals(legacyImageUri, migrated.transition.imageUri)
        assertEquals("旧配置副标题", migrated.transition.subtitle)
        assertEquals(
            DebugConfig(
                enabled = true,
                verboseLog = true,
                mockPcState = "offline",
                skipWolProbe = true,
                logWsMessages = true
            ),
            migrated.debug
        )
        // 只新增外观：过渡页背景图接上旧 imageUri，其余 5 个字段是默认值
        assertEquals(
            AppearanceConfig(transitionBackgroundUri = legacyImageUri),
            migrated.appearance
        )
        // 读迁移不写盘，旧文件保持原样（用户没点保存就不改文件）
        assertEquals("读操作不允许改写原文件", v1Json, readRawJson())
    }

    /**
     * 用例 5：v2 配置里没有 appearance 字段。
     *
     * 期望：不崩，appearance 取六项默认值（深色 / 不动效 / 三图 null / 40%），其它字段照常读取。
     */
    @Test
    fun appearanceDefaultsWhenMissing() = runTest {
        val v2Json = """
            {
              "schemaVersion": 2,
              "pcHost": "10.0.0.9",
              "authToken": "v2-token",
              "transition": { "imageUri": "content://test/old-transition" }
            }
        """.trimIndent()
        writeRawJson(v2Json)

        val loaded = store.load()

        assertEquals("v2 读进来后要升到 3", 3, loaded.schemaVersion)
        assertEquals("10.0.0.9", loaded.pcHost)
        assertEquals("v2-token", loaded.authToken)
        assertEquals(AppearanceConfig(), loaded.appearance)
    }

    /**
     * 用例 6：蒙层强度越界。
     *
     * 期望：写 200 落盘成 80，写 -5 落盘成 0；读盘时同样钳位，界面永远拿不到越界值。
     */
    @Test
    fun scrimClampedToRange() = runTest {
        assertTrue(
            store.save(
                AppSettings(
                    pcHost = "192.168.1.2",
                    appearance = AppearanceConfig(scrimPercent = 200)
                )
            )
        )
        assertEquals(80, store.load().appearance.scrimPercent)
        assertTrue(
            "落盘的 JSON 里必须是钳位后的 80",
            readRawJson()!!.contains("\"scrimPercent\":80")
        )

        // 便捷入口 saveAppearance 也走同一条写盘路径，并且不能把其它字段冲掉
        assertTrue(store.saveAppearance(AppearanceConfig(scrimPercent = -5)))
        val after = store.load()
        assertEquals(0, after.appearance.scrimPercent)
        assertEquals("192.168.1.2", after.pcHost)
        assertTrue(
            "落盘的 JSON 里必须是钳位后的 0",
            readRawJson()!!.contains("\"scrimPercent\":0")
        )

        // 范围内的值原样保留
        assertTrue(store.saveAppearance(AppearanceConfig(scrimPercent = 60)))
        assertEquals(60, store.load().appearance.scrimPercent)

        // 读路径也要钳位：手工把文件改成 200 后，界面仍然拿到 80
        writeRawJson(readRawJson()!!.replace("\"scrimPercent\":60", "\"scrimPercent\":200"))
        assertEquals(80, store.load().appearance.scrimPercent)
    }

    /**
     * 用例 7：schemaVersion 比当前大（比如用户装回了旧版 App）。
     *
     * 期望：拒绝写入、记日志、磁盘上的旧配置原封不动。
     */
    @Test
    fun refusesToWriteFutureSchemaVersion() = runTest {
        val current = AppSettings(
            pcHost = "192.168.1.10",
            pcWsPort = 8765,
            authToken = "now"
        )
        assertTrue(store.save(current))
        val rawBefore = readRawJson()!!

        val future = current.copy(
            schemaVersion = SettingsStore.CURRENT_SCHEMA_VERSION + 1,
            pcHost = "6.6.6.6"
        )
        assertFalse("版本高于当前必须拒绝写入", store.save(future))

        // 磁盘上的内容一个字都没变
        assertEquals("拒绝写入时磁盘内容不允许变化", rawBefore, readRawJson())
        // 内存里的当前值也不允许被污染
        assertEquals("192.168.1.10", store.settings.value.pcHost)
        // 再读一次，仍然是写入前的旧配置
        val reloaded = store.load()
        assertEquals("192.168.1.10", reloaded.pcHost)
        assertEquals(SettingsStore.CURRENT_SCHEMA_VERSION, reloaded.schemaVersion)
    }

    /**
     * 用例 8：lastOnlineAt 往返持久化（任务 26）。
     *
     * 期望：写进去的毫秒时间戳读回来一个不差，整块 JSON 里也有这个键；
     * 全新配置（没写过磁盘）默认值是 null = 从未连上过。
     */
    @Test
    fun lastOnlineAtRoundTrip() = runTest {
        val at = 1_700_000_123_456L
        val original = AppSettings(
            pcHost = "192.168.1.2",
            authToken = "token-keep-me",
            lastOnlineAt = at
        )

        assertTrue("保存应当成功", store.save(original))
        assertEquals("上次在线时间必须原样读回来", at, store.load().lastOnlineAt)
        assertEquals("内存里的值也要同步", at, store.settings.value.lastOnlineAt)
        assertTrue(
            "整块 JSON 里必须有 lastOnlineAt",
            readRawJson()!!.contains("\"lastOnlineAt\":" + at)
        )

        // 默认值必须是 null（= 从未连上过），不能是 0
        assertNull("AppSettings 默认值必须是 null", AppSettings().lastOnlineAt)
    }

    /**
     * 用例 9：v2 → v3 迁移（任务 26）。
     *
     * 构造一份「手机上正在用的 v2 配置」：ip / 端口 / token / 桌搭应用 / 过渡页 / 三张背景图 /
     * 主题模式 / 减少动效 / debug 全都有，就是没有 lastOnlineAt。
     * 期望：版本升到 3，**旧值逐项保留**，lastOnlineAt 补成 null，读迁移不改写原文件。
     */
    @Test
    fun migrateV2ToV3KeepsAllFields() = runTest {
        val v2Json = """
            {
              "schemaVersion": 2,
              "pcHost": "192.168.1.2",
              "pcWsPort": 8765,
              "authToken": "v2-token-keep-me",
              "readyPort": 445,
              "wolMac": "AA:BB:CC:DD:EE:FF",
              "wolBroadcast": "192.168.1.255",
              "deskSetup": {
                "foregroundApp": "cn.youxiao.flitik",
                "backgroundApps": ["com.pavostudio.live2dviewerex.floatingviewer"]
              },
              "transition": {
                "imageUri": "content://test/transition-old",
                "title": "正在唤醒电脑…",
                "subtitle": "旧配置副标题",
                "backgroundColorHex": "#FF000000",
                "effect": "fade",
                "shutdownDurationMs": 3000
              },
              "autoEnterDeskOnBoot": false,
              "autoShowPanelOnScreenOn": false,
              "gridSizeDp": 24,
              "logBufferSize": 600,
              "appearance": {
                "themeMode": "light",
                "reduceMotion": true,
                "mainBackgroundUri": "content://test/main-image",
                "panelBackgroundUri": "content://test/panel-image",
                "transitionBackgroundUri": "content://test/transition-image",
                "scrimPercent": 65
              },
              "debug": { "enabled": true, "verboseLog": true, "mockPcState": "off" }
            }
        """.trimIndent()
        writeRawJson(v2Json)

        val migrated = store.load()

        assertEquals("版本号必须升到 3", 3, migrated.schemaVersion)
        // —— 连接相关 ——
        assertEquals("192.168.1.2", migrated.pcHost)
        assertEquals(8765, migrated.pcWsPort)
        assertEquals("v2-token-keep-me", migrated.authToken)
        assertEquals(445, migrated.readyPort)
        assertEquals("AA:BB:CC:DD:EE:FF", migrated.wolMac)
        assertEquals("192.168.1.255", migrated.wolBroadcast)
        // —— 桌搭应用 ——
        assertEquals(
            DeskSetup(
                foregroundApp = PACKAGE_FLIP_CLOCK,
                backgroundApps = listOf(PACKAGE_LIVE2D)
            ),
            migrated.deskSetup
        )
        // —— 过渡页与其它开关 ——
        assertEquals("content://test/transition-old", migrated.transition.imageUri)
        assertEquals("旧配置副标题", migrated.transition.subtitle)
        assertFalse(migrated.autoEnterDeskOnBoot)
        assertFalse(migrated.autoShowPanelOnScreenOn)
        assertEquals(24, migrated.gridSizeDp)
        assertEquals(600, migrated.logBufferSize)
        // —— 外观：主题模式 + 三张背景图 + 减少动效 + 蒙层 ——
        assertEquals("light", migrated.appearance.themeMode)
        assertTrue(migrated.appearance.reduceMotion)
        assertEquals("content://test/main-image", migrated.appearance.mainBackgroundUri)
        assertEquals("content://test/panel-image", migrated.appearance.panelBackgroundUri)
        assertEquals(
            "content://test/transition-image",
            migrated.appearance.transitionBackgroundUri
        )
        assertEquals(65, migrated.appearance.scrimPercent)
        // —— debug ——
        assertTrue(migrated.debug.enabled)
        assertEquals("off", migrated.debug.mockPcState)
        // —— 新增字段：补默认 null ——
        assertNull("v2 没有这个字段，迁移后必须是 null（= 从未连上过）", migrated.lastOnlineAt)
        // 读迁移不写盘：原文件仍是用户那份 v2
        assertEquals("读操作不允许改写原文件", v2Json, readRawJson())

        // 写路径也要把版本号写成 3，且保留刚迁移出来的时间戳语义（这里是 null）
        assertTrue(store.save(migrated.copy(pcHost = "192.168.1.99")))
        val afterSave = store.load()
        assertEquals(3, afterSave.schemaVersion)
        assertEquals("192.168.1.99", afterSave.pcHost)
        assertEquals("v2-token-keep-me", afterSave.authToken)
        assertNull(afterSave.lastOnlineAt)
        assertTrue(readRawJson()!!.contains("\"lastOnlineAt\":null"))
    }

    /**
     * 用例 10：每次「非在线 → 在线」都写一次（任务 90A 去掉了同分钟防抖）。
     *
     * 期望：同一分钟内连续记录也要落盘，后一次必须覆盖前一次 ——
     * 这正是「上次在线永远不更新」的根因修复（v0.10 在这里被 1 分钟防抖静默跳过）。
     * 另外写这个字段不许把用户的 ip / token / 外观冲掉（「只改一个字段」的底线）。
     */
    @Test
    fun recordLastOnlineAtWritesOnEveryTransition() = runTest {
        val base = 1_700_000_000_000L
        assertTrue(
            store.save(
                AppSettings(
                    pcHost = "10.0.0.5",
                    authToken = "token-keep",
                    appearance = AppearanceConfig(themeMode = "light")
                )
            )
        )

        assertTrue("第一次跃迁必须落盘", store.recordLastOnlineAt(base))
        assertEquals(base, store.load().lastOnlineAt)

        assertTrue(
            "30 秒后第二次跃迁也必须落盘（不再有 1 分钟防抖）",
            store.recordLastOnlineAt(base + 30_000L)
        )
        assertEquals("磁盘值必须被刷新", base + 30_000L, store.load().lastOnlineAt)

        assertTrue("第三次跃迁同样要写", store.recordLastOnlineAt(base + 45_000L))
        assertEquals(base + 45_000L, store.load().lastOnlineAt)

        // 只该改这一个字段：其它配置一个都不许丢
        val after = store.load()
        assertEquals("10.0.0.5", after.pcHost)
        assertEquals("token-keep", after.authToken)
        assertEquals("light", after.appearance.themeMode)

        // 非法时间戳（0 / 负数）直接忽略，不写盘
        assertFalse("0 不是合法时间戳", store.recordLastOnlineAt(0L))
        assertFalse("负数不是合法时间戳", store.recordLastOnlineAt(-1L))
        assertEquals(base + 45_000L, store.load().lastOnlineAt)
    }

    /**
     * 用例 11：老配置里没有 clockLayout（任务 90JL2）。
     *
     * 这是本任务最关键的兼容性断言：一份「手机上升级前就在用」的 v3 配置，
     * 必须能原样读出来、clockLayout 为 null、**不崩也不回退成默认值**。
     * 之后再保存一次时，JSON 里会出现 `"clockLayout":null`（encodeDefaults=true），
     * 语义仍然是「用默认布局」，不会凭空写出一份布局把现状改掉。
     */
    @Test
    fun legacyConfigWithoutClockLayoutLoadsAsNull() = runTest {
        val legacyJson = """
            {
              "schemaVersion": 3,
              "pcHost": "192.168.1.43",
              "pcWsPort": 8765,
              "authToken": "token-keep-me",
              "readyPort": 445,
              "wolMac": "AA:BB:CC:DD:EE:FF",
              "lastOnlineAt": 1700000000000
            }
        """.trimIndent()
        writeRawJson(legacyJson)

        val loaded = store.load()

        assertNull("没有 clockLayout 这个键时必须读出 null", loaded.clockLayout)
        // 其它字段一个都不许丢（这是「老配置不报错」的完整含义）
        assertEquals("192.168.1.43", loaded.pcHost)
        assertEquals(8765, loaded.pcWsPort)
        assertEquals("token-keep-me", loaded.authToken)
        assertEquals(445, loaded.readyPort)
        assertEquals(1_700_000_000_000L, loaded.lastOnlineAt)
        assertEquals(3, loaded.schemaVersion)

        // 读操作不改写原文件
        assertEquals("读操作不允许改写原文件", legacyJson, readRawJson())

        // 保存后仍然是 null（= 继续用默认布局），而不是被写死成某一份具体布局
        assertTrue(store.save(loaded.copy(pcHost = "192.168.1.44")))
        val after = store.load()
        assertNull(after.clockLayout)
        assertEquals("192.168.1.44", after.pcHost)
        assertTrue(
            "落盘 JSON 里必须是 clockLayout:null",
            readRawJson()!!.contains("\"clockLayout\":null")
        )
    }

    /**
     * 用例 12：自定义布局能落盘、能读回（任务 90JL2）。
     *
     * 同时验证两件事：
     * 1. 模块的 9 个字段（含 kind 的小写序列化）完整往返；
     * 2. 只改布局不会把用户的 PC 地址 / token 冲掉。
     */
    @Test
    fun customClockLayoutRoundTrips() = runTest {
        val custom = ClockLayout(
            orientation = ClockLayout.ORIENTATION_LANDSCAPE,
            modules = listOf(
                ClockModule(
                    id = "time",
                    kind = ClockModuleKind.TIME,
                    visible = true,
                    x = 0.1f,
                    y = 0.2f,
                    w = 0.5f,
                    h = 0.4f,
                    scale = 1.5f,
                    z = 30
                ),
                ClockModule(
                    id = "brand",
                    kind = ClockModuleKind.BRAND,
                    visible = true,
                    x = 0.7f,
                    y = 0.8f,
                    w = 0.2f,
                    h = 0.1f,
                    scale = 0.8f,
                    z = 5
                )
            )
        )
        val original = AppSettings(
            pcHost = "192.168.1.7",
            authToken = "token-layout-keep",
            clockLayout = custom
        )

        assertTrue("保存应当成功", store.save(original))
        val after = store.load()

        assertEquals("布局必须逐字段一致", custom, after.clockLayout)
        assertEquals("PC 地址不许被冲掉", "192.168.1.7", after.pcHost)
        assertEquals("token 不许被冲掉", "token-layout-keep", after.authToken)

        val raw = readRawJson()!!
        assertTrue("整块 JSON 里必须有 clockLayout", raw.contains("\"clockLayout\""))
        assertTrue("kind 必须按小写 id 落盘", raw.contains("\"kind\":\"brand\""))
        assertTrue("方向键必须在", raw.contains("\"orientation\":\"landscape\""))
    }

    /**
     * 用例 13（任务 90JO）：老配置里有 deskSetup、没有 petPackage。
     *
     * 期望：不崩、deskSetup 的前台 / 后台值**一个不丢**（虽然界面上已隐藏、逻辑上不参与），
     * petPackage 读到默认值 Live2D，schemaVersion 仍是 3，读操作不改写原文件。
     */
    @Test
    fun legacyConfigWithDeskSetupKeepsValuesAndDefaultsPetPackage() = runTest {
        val legacyJson = """
            {
              "schemaVersion": 3,
              "pcHost": "192.168.1.77",
              "authToken": "legacy-pet-token",
              "deskSetup": {
                "foregroundApp": "com.example.old.clock",
                "backgroundApps": ["com.example.old.pet", "com.example.old.pet2"]
              }
            }
        """.trimIndent()
        writeRawJson(legacyJson)

        val loaded = store.load()

        assertEquals("版本号不许因为本任务变化", 3, loaded.schemaVersion)
        assertEquals("192.168.1.77", loaded.pcHost)
        assertEquals("legacy-pet-token", loaded.authToken)
        assertEquals(
            "老配置的 deskSetup 必须原样读出来（隐藏不等于删除）",
            DeskSetup(
                foregroundApp = "com.example.old.clock",
                backgroundApps = listOf("com.example.old.pet", "com.example.old.pet2")
            ),
            loaded.deskSetup
        )
        assertEquals(
            "老配置没有 petPackage 这个键时读默认值 Live2D",
            PACKAGE_LIVE2D,
            loaded.petPackage
        )
        assertEquals("读操作不允许改写原文件", legacyJson, readRawJson())
    }

    /**
     * 用例 14（任务 90JO）：petPackage 往返持久化，空字符串表示「未选」。
     */
    @Test
    fun petPackageRoundTripsAndEmptyMeansUnselected() = runTest {
        assertTrue(store.save(AppSettings(petPackage = "com.test.pet")))
        assertEquals("com.test.pet", store.load().petPackage)
        assertTrue(
            "整块 JSON 里必须有 petPackage",
            readRawJson()!!.contains("\"petPackage\":\"com.test.pet\"")
        )

        assertTrue(store.save(AppSettings(petPackage = "")))
        val cleared = store.load()
        assertEquals("空字符串 = 用户还没选", "", cleared.petPackage)
        assertTrue(
            "落盘也必须是空字符串，而不是 null / 默认值",
            readRawJson()!!.contains("\"petPackage\":\"\"")
        )
        assertEquals("schemaVersion 不许升", 3, cleared.schemaVersion)
        assertEquals("AppSettings 默认桌宠是 Live2D", PACKAGE_LIVE2D, AppSettings().petPackage)
    }
    // ------------------------------------------------------------------
    // 直接读写 DataStore 的小工具：用来模拟「用户手工改坏文件」
    // ------------------------------------------------------------------

    private suspend fun writeRawJson(rawJson: String) {
        dataStore.edit { preferences -> preferences[keyJson] = rawJson }
    }

    private suspend fun readRawJson(): String? = dataStore.data.first()[keyJson]

    private suspend fun readRawJsonBackup(): String? = dataStore.data.first()[keyJsonBackup]
}
