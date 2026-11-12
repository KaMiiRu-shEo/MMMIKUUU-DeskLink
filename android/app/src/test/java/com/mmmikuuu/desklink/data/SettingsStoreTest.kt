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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * SettingsStore 的四条核心契约测试（对应 PLAN.md §7.1 与任务 04 的验收）：
 * 1. 写读往返一致；
 * 2. JSON 损坏时回退全默认值，且原值备份存在、原文件不被覆盖；
 * 3. schemaVersion 0 → 1 迁移后字段值正确；
 * 4. schemaVersion 比当前大时拒绝写入。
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
        assertTrue("整块 JSON 里应当有 schemaVersion", raw!!.contains("\"schemaVersion\":1"))
        assertTrue("整块 JSON 里应当有 deskSetup", raw.contains("\"deskSetup\""))
        assertTrue("整块 JSON 里应当有 protectedPackages", raw.contains("\"protectedPackages\""))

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
     * 用例 3：schemaVersion 0 → 1 迁移。
     *
     * 期望：老配置里用户填过的值一个不少，缺的新字段补成默认值，版本号变成 1。
     */
    @Test
    fun migratesSchemaVersionZeroToOne() = runTest {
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

        assertEquals("版本号必须迁移到 1", 1, migrated.schemaVersion)
        // 用户填过的值原样保留
        assertEquals("172.16.5.9", migrated.pcHost)
        assertEquals(9443, migrated.pcWsPort)
        assertEquals("legacy-token", migrated.authToken)
        assertEquals(22, migrated.readyPort)
        assertEquals("AA:BB:CC:DD:EE:FF", migrated.wolMac)
        assertEquals("172.16.5.255", migrated.wolBroadcast)
        // v0 没有的两块由迁移补上
        assertEquals(DEFAULT_DESK_SETUP, migrated.deskSetup)
        assertEquals(DEFAULT_PROTECTED, migrated.protectedPackages)
        // 读的时候只返回迁移结果，不偷偷写盘，文件仍是用户原来那份 v0
        assertEquals("读操作不允许改写原文件", legacyJson, readRawJson())

        // 写入路径同样要迁移：v0 的对象落盘之后必须是 v1
        assertTrue(store.save(AppSettings(schemaVersion = 0, pcHost = "192.168.1.30")))
        val afterSave = store.load()
        assertEquals("写盘后版本号必须是 1", 1, afterSave.schemaVersion)
        assertEquals("192.168.1.30", afterSave.pcHost)
        assertTrue(
            "落盘的 JSON 里 schemaVersion 必须是 1",
            readRawJson()!!.contains("\"schemaVersion\":1")
        )
    }

    /**
     * 用例 4：schemaVersion 比当前大（比如用户装回了旧版 App）。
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

    // ------------------------------------------------------------------
    // 直接读写 DataStore 的小工具：用来模拟「用户手工改坏文件」
    // ------------------------------------------------------------------

    private suspend fun writeRawJson(rawJson: String) {
        dataStore.edit { preferences -> preferences[keyJson] = rawJson }
    }

    private suspend fun readRawJson(): String? = dataStore.data.first()[keyJson]

    private suspend fun readRawJsonBackup(): String? = dataStore.data.first()[keyJsonBackup]
}
