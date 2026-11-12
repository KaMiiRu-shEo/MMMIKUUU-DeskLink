package com.mmmikuuu.desklink.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.mmmikuuu.desklink.net.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * 配置的读写入口（PLAN.md §6.6 持久化规则）。
 *
 * 存储形态：`DataStore<Preferences>` 里只放 **一个** key —— `settings_json`，
 * 整份 [AppSettings] 序列化成一整块 JSON 放在里面，绝不拆成多个 key。
 *
 * 三条不可退让的规则：
 * 1. 读失败（JSON 改坏了、字段类型不对、DataStore 文件损坏）→ 全默认值 + `Log.e` + **不覆盖原文件**，
 *    只把原始内容抄一份到 `settings_json_bak`；
 * 2. 写之前检查 `schemaVersion`：比当前旧先走迁移函数，比当前新则拒绝写入并记日志（防旧版覆盖新版）；
 * 3. 所有磁盘 IO 都在 `Dispatchers.IO` 上，不让主线程摸文件。
 *
 * 界面只允许读 [settings] 这个 StateFlow，不许在 Composable 里直接碰 DataStore。
 */
class SettingsStore(
    private val dataStore: DataStore<Preferences>
) {

    /** 内部持有的当前配置；界面通过 [settings] 只读订阅。 */
    private val _settings = MutableStateFlow(AppSettings())

    /**
     * 界面唯一的数据来源。
     *
     * 初始值是全默认配置；调用 [load] 或 [save] 之后会被更新成真实值。
     */
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** 用来实现「后到的保存请求覆盖先到的」的序号，保证 500ms 只会真正写最后一次。 */
    private val saveSerial = AtomicLong(0L)

    /**
     * 从磁盘读取配置，并把结果同步到 [settings]。
     *
     * 任何异常都不会抛出：读不出来就是全默认值 + 错误日志。
     */
    suspend fun load(): AppSettings = withContext(Dispatchers.IO) {
        val result = readFromDisk()
        _settings.value = result
        result
    }

    /**
     * 立刻把配置写进 DataStore。
     *
     * @return true 写入成功；false 表示被拒绝或写失败（原因一定已经写进 `Log.e`）。
     */
    suspend fun save(settings: AppSettings): Boolean = withContext(Dispatchers.IO) {
        writeToDisk(settings)
    }

    /**
     * 带 500ms 防抖的保存入口（任务书 §16.5：设置页 debounce(500ms)）。
     *
     * 语义：先等 500ms；如果这期间又有更新的保存请求进来，本次直接放弃，
     * 只让最后那一次真正落盘。调用方不必自己再包一层 debounce。
     *
     * @return true 表示这次请求真的写入了；false 表示被更新的请求取代或被拒绝。
     */
    suspend fun saveDebounced(settings: AppSettings): Boolean {
        val mySerial = saveSerial.incrementAndGet()
        // 防抖窗口：这 500ms 是虚拟等待，不占 CPU，也不阻塞 IO 线程池
        delay(SAVE_DEBOUNCE_MS)
        if (mySerial != saveSerial.get()) {
            // 已经有更晚的保存请求排上了，本次丢弃，保证「松手那一次」才是最终值
            Log.d(TAG, "保存请求已被更新的请求取代，本次跳过落盘")
            return false
        }
        return save(settings)
    }

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /**
     * 真正的读取逻辑：取 Preference、解 JSON、失败就备份并回退默认值。
     */
    private suspend fun readFromDisk(): AppSettings {
        val preferences = try {
            dataStore.data.first()
        } catch (e: IOException) {
            // DataStore 文件本身读不了（磁盘错误、文件被写坏成非法的 Preferences 格式）
            logError("读取 DataStore 失败，本次使用全默认值；原文件保持不动。原因：${e.message}", e)
            return AppSettings()
        }

        val rawJson = preferences[KEY_JSON]
        if (rawJson.isNullOrBlank()) {
            // 全新安装，还没保存过任何东西：直接默认值，不需要备份
            return AppSettings()
        }

        val parsed = try {
            decodeJson(rawJson)
        } catch (e: Exception) {
            logError(
                "配置解析失败，本次使用全默认值；原内容保留在 $KEY_SETTINGS_JSON 不覆盖，" +
                    "同时已备份到 $KEY_SETTINGS_JSON_BAK。原因：${e.message}",
                e
            )
            null
        }

        if (parsed != null) {
            return parsed
        }

        // 解析失败：先备份原始内容（不覆盖 settings_json 本身），再回退全默认值
        backupBrokenJson(rawJson)
        return AppSettings()
    }

    /**
     * 把一段 JSON 解成 [AppSettings]，中间按需跑迁移。
     *
     * 失败会抛异常，由调用方统一兜住并转为「回退默认值」。
     */
    private fun decodeJson(rawJson: String): AppSettings {
        val element = json.parseToJsonElement(rawJson)
        if (element !is JsonObject) {
            throw IllegalArgumentException("根节点不是 JSON 对象")
        }

        // schemaVersion 缺省时按当前版本处理，兼容以前手工写进来的裸 JSON
        val version = element["schemaVersion"]?.jsonPrimitive?.int ?: CURRENT_SCHEMA_VERSION
        if (version > CURRENT_SCHEMA_VERSION) {
            // 版本比本 App 新：这份配置可能是新版 App 写的，绝不能按旧结构瞎解释
            throw IllegalStateException(
                "schemaVersion=$version 高于本版本支持的 $CURRENT_SCHEMA_VERSION"
            )
        }

        val compatible = if (version < CURRENT_SCHEMA_VERSION) {
            migrateJsonObject(element, version)
        } else {
            element
        }
        return json.decodeFromJsonElement(AppSettings.serializer(), compatible)
    }

    /**
     * 把损坏的原始 JSON 备份到 `settings_json_bak`。
     *
     * 注意：只写备份 key，**不动** `settings_json`，这样用户还有机会手工救回来。
     */
    private suspend fun backupBrokenJson(rawJson: String) {
        try {
            dataStore.edit { preferences ->
                preferences[KEY_BAK] = rawJson
            }
            Log.w(TAG, "已把无法解析的原始配置备份到 $KEY_SETTINGS_JSON_BAK")
        } catch (e: Exception) {
            // 连备份都写不进去也不能崩，只能记日志
            logError("备份损坏的配置失败（$KEY_SETTINGS_JSON_BAK）", e)
        }
    }

    // ------------------------------------------------------------------
    // 写
    // ------------------------------------------------------------------

    /**
     * 真正的写入逻辑：版本检查 → 迁移 → 序列化 → 落盘。
     */
    private suspend fun writeToDisk(settings: AppSettings): Boolean {
        val incomingVersion = settings.schemaVersion

        if (incomingVersion > CURRENT_SCHEMA_VERSION) {
            logError(
                "拒绝写入：待写入的 schemaVersion=$incomingVersion 高于当前支持的 " +
                    "$CURRENT_SCHEMA_VERSION，防止旧版本 App 把新版本配置覆盖坏"
            )
            return false
        }

        val prepared = try {
            if (incomingVersion < CURRENT_SCHEMA_VERSION) {
                migrateSettings(settings, incomingVersion)
            } else {
                settings
            }
        } catch (e: Exception) {
            logError("写入前的版本迁移失败，本次不写入。原因：${e.message}", e)
            return false
        }

        val payload = try {
            json.encodeToString(AppSettings.serializer(), prepared)
        } catch (e: Exception) {
            logError("配置序列化失败，本次不写入。原因：${e.message}", e)
            return false
        }

        try {
            dataStore.edit { preferences ->
                preferences[KEY_JSON] = payload
            }
        } catch (e: Exception) {
            // 磁盘满、权限异常等：不崩，记日志，返回失败让界面提示
            logError("写入 DataStore 失败，配置未保存。原因：${e.message}", e)
            return false
        }

        // 落盘成功后才更新内存里的值，保证 StateFlow 与磁盘一致
        _settings.value = prepared
        return true
    }

    /**
     * 对「整个对象」形式的旧版本配置做迁移：先转成 JSON 对象，复用同一套迁移函数，再转回来。
     */
    private fun migrateSettings(settings: AppSettings, fromVersion: Int): AppSettings {
        val source = json.encodeToJsonElement(AppSettings.serializer(), settings) as JsonObject
        val migrated = migrateJsonObject(source, fromVersion)
        return json.decodeFromJsonElement(AppSettings.serializer(), migrated)
    }

    /**
     * 逐个版本往上迁移，直到当前版本。新增版本时在这里加一个 `when` 分支 + 一个迁移函数即可。
     */
    private fun migrateJsonObject(source: JsonObject, fromVersion: Int): JsonObject {
        var current = source
        var version = fromVersion
        while (version < CURRENT_SCHEMA_VERSION) {
            current = when (version) {
                0 -> migrateV0ToV1(current)
                else -> throw IllegalStateException("缺少 schemaVersion=$version 的迁移函数")
            }
            version += 1
        }
        return current
    }

    /**
     * v0 → v1 迁移。
     *
     * v0 是「还没有 schemaVersion 约定」的老结构：没有桌搭应用清单、也没有保护名单。
     * 迁移只补这两块，用户已经填过的 PC 地址、端口、token、MAC 一律原样保留。
     */
    private fun migrateV0ToV1(source: JsonObject): JsonObject {
        val fields = source.toMutableMap()

        if (!fields.containsKey("deskSetup")) {
            // 老版本没有桌搭清单，补上实测确认的默认值
            fields["deskSetup"] = json.encodeToJsonElement(
                DeskSetup.serializer(),
                DEFAULT_DESK_SETUP
            )
        }
        if (!fields.containsKey("protectedPackages")) {
            // 老版本没有保护名单，补上（少这一条就可能把桌面冻结掉）
            fields["protectedPackages"] = json.encodeToJsonElement(
                ListSerializer(String.serializer()),
                DEFAULT_PROTECTED
            )
        }

        fields["schemaVersion"] = JsonPrimitive(CURRENT_SCHEMA_VERSION)
        return JsonObject(fields)
    }

    /**
     * 统一的错误日志出口。
     *
     * 任务要求：读写失败「不许崩，也不许静默吞掉」。本任务先写 `Log.e`，
     * v0.4 接上日志页之后再同步一份到 RingLog。
     */
    private fun logError(message: String, error: Throwable? = null) {
        Log.e(TAG, message, error)
    }

    companion object {
        /** 日志 tag，排查时 `adb logcat -s SettingsStore` 即可。 */
        const val TAG: String = "SettingsStore"

        /** 当前支持的配置结构版本。改结构时必须 +1 并补一个迁移函数。 */
        const val CURRENT_SCHEMA_VERSION: Int = 1

        /** 唯一存放整块 JSON 的 key。 */
        const val KEY_SETTINGS_JSON: String = "settings_json"

        /** 读失败时备份原始内容的 key。 */
        const val KEY_SETTINGS_JSON_BAK: String = "settings_json_bak"

        /**
         * 设置保存的防抖窗口（毫秒）。
         *
         * 数值等于 `PLAN.md` §6.3 的 `OVERLAY_DEBOUNCE`（500ms），这里直接引用 [Protocol]，
         * 保证「500」这个数字全工程只出现在 `net/Protocol.kt` 一处（任务 05 硬性要求）。
         */
        val SAVE_DEBOUNCE_MS: Long = Protocol.OVERLAY_DEBOUNCE.inWholeMilliseconds

        /** DataStore 文件名（最终文件是 datastore/<这个名字>.preferences_pb）。 */
        const val DATA_STORE_FILE: String = "desklink_settings"

        private val KEY_JSON = stringPreferencesKey(KEY_SETTINGS_JSON)
        private val KEY_BAK = stringPreferencesKey(KEY_SETTINGS_JSON_BAK)

        /**
         * JSON 解析器。
         *
         * - ignoreUnknownKeys = true：多出来的字段直接忽略，旧版本读新文件也不炸；
         * - encodeDefaults = true：默认值也写进 JSON，保证 schemaVersion 永远在文件里。
         */
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** 进程内单例。同一个文件创建第二个 DataStore 会抛异常，所以必须共享。 */
        @Volatile
        private var instance: SettingsStore? = null

        /**
         * 取进程内唯一的 [SettingsStore]，供各界面和服务共用。
         *
         * @param context 任意 Context，内部只用 applicationContext，不会泄漏 Activity。
         */
        fun get(context: Context): SettingsStore {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: build(context.applicationContext).also { instance = it }
            }
        }

        /**
         * 真正创建 DataStore 与 SettingsStore。
         *
         * 测试里不走这里，而是直接 `SettingsStore(自己造的 DataStore)`。
         */
        private fun build(context: Context): SettingsStore {
            // DataStore 的读写都跑在这个 IO 作用域里，主线程不会碰磁盘
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
                // 不传 corruptionHandler：文件损坏时要抛 CorruptionException，
                // 我们的读取逻辑会兜住并保留原文件，而不是被 DataStore 直接清空
                context.preferencesDataStoreFile(DATA_STORE_FILE)
            }
            return SettingsStore(dataStore)
        }
    }
}
