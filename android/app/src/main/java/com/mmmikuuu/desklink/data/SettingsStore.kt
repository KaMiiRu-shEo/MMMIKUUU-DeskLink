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
import com.mmmikuuu.desklink.service.ToastGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
    private val dataStore: DataStore<Preferences>,
    /**
     * 落盘用的应用级协程作用域（任务 12）。
     *
     * 为什么必须由 Store 自己持有：设置页每个输入框都会调 [submit]，防抖窗口 500ms。
     * 如果这个协程挂在 Activity 的 lifecycleScope 上，用户改完立刻退出设置页（或转屏）
     * 就会被取消，改动不会落盘 —— 这正是任务 12 常见问题里写的「改完过一会又变回去」。
     * 生产环境的单例版本由 [build] 传入 DataStore 自己的 IO 作用域；测试可以注入假作用域。
     */
    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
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
     * 「只改一个字段再整份写回」这条路径的互斥锁（任务 26）。
     *
     * 上次在线时间是后台自己写的，可能和用户正在设置页改配置的 [submit] 撞在一起；
     * 两处都是「读当前值 → 改 → 整份落盘」，串行一下才不会互相把对方刚改的字段冲掉。
     */
    private val fieldWriteMutex = Mutex()

    /**
     * 磁盘上的配置是否已经读过一次。
     *
     * 设置页 / 应用选择器 / 日志页首次进入时用它决定「要不要先 load()」：
     * 已经读过就**绝不再读**，否则会把刚改、还在 500ms 防抖窗口里的值冲掉。
     */
    @Volatile
    var hasLoadedFromDisk: Boolean = false
        private set

    private val _saveState = MutableStateFlow<SaveState>(SaveState.Idle)

    /**
     * 最近一次保存的状态，设置页底部据此显示「正在保存… / 已保存 HH:mm:ss / 保存失败」。
     *
     * 状态只反映 [submit]（界面改动的唯一出口）的进度，[save] 的直接调用不参与。
     */
    val saveState: StateFlow<SaveState> = _saveState.asStateFlow()

    /**
     * 设置页 / 应用选择器改配置的唯一入口（任务 12 硬性要求 1）。
     *
     * 语义：
     * 1. **应用级协程**里等 500ms，期间又有新改动就把这次丢掉 —— 手速再快也只写最后一次；
     * 2. 等待与写入都不受界面生命周期影响，退回主面板 / 转屏 / 锁屏都不会丢改动；
     * 3. 落盘失败不会崩：错误已经写进 Log.e 与 [RingLog]，界面读 [saveState] 显示红字。
     *
     * 注意：这里**不**直接改 [settings]。内存里的值只在真正落盘成功后更新，
     * 保证「界面看到的配置 = 磁盘上的配置」这条契约不被破坏（见本类顶部规则 2）。
     */
    fun submit(settings: AppSettings) {
        _saveState.value = SaveState.Saving
        appScope.launch {
            val outcome = try {
                saveDebouncedInternal(settings)
            } catch (e: Exception) {
                logError(
                    "提交配置时发生异常，本次改动没有落盘。原因：${e.message}",
                    e,
                    TOAST_KEY_WRITE
                )
                DebounceOutcome.FAILED
            }
            when (outcome) {
                DebounceOutcome.SAVED ->
                    _saveState.value = SaveState.Saved(System.currentTimeMillis())

                // 被更新的请求取代：由那次请求负责收尾，这里不动状态，界面继续显示「正在保存…」
                DebounceOutcome.SUPERSEDED -> Unit

                DebounceOutcome.FAILED ->
                    _saveState.value = SaveState.Failed("保存失败：原因已记入日志页")
            }
        }
    }

    /**
     * 从磁盘读取配置，并把结果同步到 [settings]。
     *
     * 任何异常都不会抛出：读不出来就是全默认值 + 错误日志。
     */
    suspend fun load(): AppSettings = withContext(Dispatchers.IO) {
        val result = readFromDisk()
        _settings.value = result
        // 之后再进设置页 / 应用选择器就不必重复读盘，免得把防抖窗口里的改动冲掉
        hasLoadedFromDisk = true
        applyRingLogConfig(result)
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
     * 只改「外观配置」的便捷入口（任务 21）。
     *
     * 走的是同一个 [save] → [writeToDisk] 路径，不另开写盘口子：
     * 版本检查、迁移、蒙层钳位、Log.e 与 RingLog 全部照旧生效。
     *
     * 会先把外观合并进当前内存配置，再整份落盘；如果还没读过磁盘，
     * 先 [load] 一次，避免拿全默认值把用户其它设置覆盖掉。
     */
    suspend fun saveAppearance(appearance: AppearanceConfig): Boolean {
        if (!hasLoadedFromDisk) load()
        return save(_settings.value.copy(appearance = appearance))
    }

    /**
     * 记录「最后一次连上电脑」的时刻（任务 26 引入，任务 90A 去掉同分钟防抖）。
     *
     * **唯一调用方**是 [com.mmmikuuu.desklink.net.PcStateProvider] 的「跃迁到在线」那一下；
     * 而「这一次算不算跃迁」由网络层按**状态**判断（`isOnlineTransition`：上一次不是在线、
     * 这一次是在线），**不按时间差判断** —— 所以本方法不再做任何时间窗拦截：被调用就写盘。
     *
     * 为什么改（任务 90A）：任务 26 在这里加了「同一分钟只写一次」的防抖，
     * 一分钟内断开再连上会被静默跳过，用户看到的现象就是「上次在线」永远停在第一次连上的时刻
     * （真机日志原文：`上次在线时间在 1 分钟内已记录过，本次跳过（防抖）`）。
     * 一次跃迁就是一次真实的「非在线 → 在线」，每次都必须刷新，不再有"抖动"要压。
     *
     * 三条约束照旧：
     * 1. **不在主线程**：本方法本身是挂起的，[save] 内部还会再切一次 `Dispatchers.IO`；
     * 2. **失败不影响界面**：写不进去只是返回 false，异常已经在 [writeToDisk] 里兜住并写了 `Log.e`，
     *    不会抛给状态流（一次磁盘满不该把连接状态流打断）；
     * 3. **不丢别的字段**：接着内存里的当前配置写，不清空 PC 地址 / token / 外观。
     *
     * 还没读过盘时先 [load] 一次：否则拿全默认值写回去，会把用户的 PC 地址 / token 全部冲掉。
     *
     * @param at 事件发生的毫秒时间戳；<= 0 视为无效值，直接忽略（0 会显示成「1970 年前」）
     * @return true = 真的落盘了；false = 写失败 / 参数无效
     */
    suspend fun recordLastOnlineAt(at: Long): Boolean {
        if (at <= 0L) {
            Log.w(TAG, "忽略无效的上次在线时间：$at")
            return false
        }
        if (!hasLoadedFromDisk) load()
        return fieldWriteMutex.withLock {
            // 任务 90A：这里不再判断「距上次不到 1 分钟就跳过」。
            // 跃迁判断在 PcStateProvider 里按状态做（上一次不是在线 → 这一次是在线），
            // 走到这里就说明这是一次真实的重新连上，必须写。
            val saved = save(_settings.value.copy(lastOnlineAt = at))
            if (saved) {
                // 验收时要能在 logcat 里数出「断开重连 3 次 = 3 条记录」，所以每次写成功都留一行
                // （只写时间戳，不带 token / 地址这类敏感信息）
                Log.i(TAG, "已记录上次在线时间：$at")
            }
            saved
        }
    }

    /**
     * 带 500ms 防抖的保存入口（任务书 §16.5：设置页 debounce(500ms)）。
     *
     * 语义：先等 500ms；如果这期间又有更新的保存请求进来，本次直接放弃，
     * 只让最后那一次真正落盘。调用方不必自己再包一层 debounce。
     *
     * @return true 表示这次请求真的写入了；false 表示被更新的请求取代或被拒绝。
     */
    suspend fun saveDebounced(settings: AppSettings): Boolean =
        saveDebouncedInternal(settings) == DebounceOutcome.SAVED

    /**
     * [saveDebounced] 的完整版：把「被取代」和「写失败」区分开。
     *
     * 界面要显示三种状态（保存中 / 已保存 / 保存失败），只靠 Boolean 分不清
     * 「这次被新请求取代（不算失败）」和「真的写失败了」。对外仍然保留 Boolean 版本，
     * 是为了不破坏任务 04 已交付的 API 与既有单测。
     */
    private suspend fun saveDebouncedInternal(settings: AppSettings): DebounceOutcome {
        val mySerial = saveSerial.incrementAndGet()
        // 防抖窗口：这 500ms 是虚拟等待，不占 CPU，也不阻塞 IO 线程池
        delay(SAVE_DEBOUNCE_MS)
        if (mySerial != saveSerial.get()) {
            // 已经有更晚的保存请求排上了，本次丢弃，保证「松手那一次」才是最终值
            Log.d(TAG, "保存请求已被更新的请求取代，本次跳过落盘")
            return DebounceOutcome.SUPERSEDED
        }
        return if (save(settings)) DebounceOutcome.SAVED else DebounceOutcome.FAILED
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
            logError(
                "读取 DataStore 失败，本次使用全默认值；原文件保持不动。原因：${e.message}",
                e,
                TOAST_KEY_READ
            )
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
                e,
                TOAST_KEY_READ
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
        // 蒙层强度属于「存进来就可能越界」的字段：读的时候再钳一次，
        // 保证手工改过 JSON、或旧版本写进 200 的值不会原样流到界面
        return json.decodeFromJsonElement(AppSettings.serializer(), compatible).normalized()
    }

    /**
     * 把可能越界的值收进合法范围（目前只有蒙层强度需要）。
     *
     * 只在读盘 / 写盘边界调用：数据类本身不抛异常，坏 JSON 才不会把整份配置打成默认值。
     */
    private fun AppSettings.normalized(): AppSettings =
        copy(appearance = appearance.normalized())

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
                    "$CURRENT_SCHEMA_VERSION，防止旧版本 App 把新版本配置覆盖坏",
                null,
                TOAST_KEY_WRITE
            )
            return false
        }

        // 任务 26：上次在线时间只允许「变新」。
        // 一份更早的快照（例如设置页 500ms 防抖窗口里抓到的旧值）不能把已经记下来的
        // 「上次在线」冲回 null —— 那会让错误横幅从「上次在线：N 前」退回「从未连接成功」，正好是反的。
        val incoming = mergeLastOnlineAt(settings)

        val prepared = try {
            val migrated = if (incomingVersion < CURRENT_SCHEMA_VERSION) {
                migrateSettings(incoming, incomingVersion)
            } else {
                incoming
            }
            // 写盘前钳一次：保证磁盘上永远不会出现 200 / -5 这种越界值
            migrated.normalized()
        } catch (e: Exception) {
            logError("写入前的版本迁移失败，本次不写入。原因：${e.message}", e, TOAST_KEY_WRITE)
            return false
        }

        val payload = try {
            json.encodeToString(AppSettings.serializer(), prepared)
        } catch (e: Exception) {
            logError("配置序列化失败，本次不写入。原因：${e.message}", e, TOAST_KEY_WRITE)
            return false
        }

        try {
            dataStore.edit { preferences ->
                preferences[KEY_JSON] = payload
            }
        } catch (e: Exception) {
            // 磁盘满、权限异常等：不崩，记日志，返回失败让界面提示
            logError("写入 DataStore 失败，配置未保存。原因：${e.message}", e, TOAST_KEY_WRITE)
            return false
        }

        // 先算出「这次改了什么」再更新内存：describeChange 是拿新值和当前值比，
        // 顺序反了就会永远得到「内容无变化」（任务 12 真机日志里踩过）
        val changes = describeChange(prepared)
        // 落盘成功后才更新内存里的值，保证 StateFlow 与磁盘一致
        _settings.value = prepared
        applyRingLogConfig(prepared)
        // 日志页要能看到「本次操作记录」：每次真正落盘留一条，含改了什么
        RingLog.info(TAG, "配置已保存：" + changes)
        return true
    }

    /**
     * 把入参里的「上次在线时间」与内存当前值合并（任务 26）。
     *
     * 规则只有一条：**只能变新，不能变回 null、也不能变旧**。
     * 为什么需要：这个字段是后台自己在「跃迁到在线」时写的，而设置页保存用的是
     * 「打开时抓的那份快照」，两者撞车时后写的一份会把新时间冲掉。
     * 另外，用户原本就没改过它（快照里是 null）也不影响这次写盘，其它字段照旧按入参覆盖。
     */
    private fun mergeLastOnlineAt(incoming: AppSettings): AppSettings {
        val known = _settings.value.lastOnlineAt
        val next = incoming.lastOnlineAt
        val merged = when {
            // 内存里还没有记录：谁先记下就用谁的
            known == null || known <= 0L -> next
            // 入参没带 / 比已知的更旧：保留已知的（这是本条规则的核心）
            next == null || next < known -> known
            else -> next
        }
        return if (merged == next) incoming else incoming.copy(lastOnlineAt = merged)
    }

    /**
     * 一句话说明这次写盘改了什么，写进 [RingLog] 给日志页看。
     *
     * 只挑「人一眼能看出区别」的字段比较，不把整份 JSON 塞进日志
     * （300 条的环形缓冲，一条日志几十行会把别的记录挤没）。
     */
    private fun describeChange(updated: AppSettings): String {
        val before = _settings.value
        val changes = ArrayList<String>()
        if (before.pcHost != updated.pcHost) changes += "PC 地址=" + updated.pcHost.ifBlank { "（空）" }
        if (before.pcWsPort != updated.pcWsPort) changes += "WS 端口=" + updated.pcWsPort
        if (before.authToken != updated.authToken) {
            changes += "token=" + if (updated.authToken.isEmpty()) "（空）" else "已设置"
        }
        if (before.readyPort != updated.readyPort) changes += "就绪端口=" + updated.readyPort
        if (before.wolMac != updated.wolMac) changes += "MAC=" + updated.wolMac.ifBlank { "（空）" }
        if (before.wolBroadcast != updated.wolBroadcast) {
            changes += "广播=" + updated.wolBroadcast.ifBlank { "（空）" }
        }
        if (before.deskSetup != updated.deskSetup) {
            val foreground = updated.deskSetup.foregroundApp ?: "（空）"
            changes += "桌搭：前台=" + foreground + "，后台 " + updated.deskSetup.backgroundApps.size + " 个"
        }
        if (before.gridSizeDp != updated.gridSizeDp) changes += "网格=" + updated.gridSizeDp + "dp"
        if (before.logBufferSize != updated.logBufferSize) changes += "日志条数=" + updated.logBufferSize
        if (before.autoEnterDeskOnBoot != updated.autoEnterDeskOnBoot) {
            changes += "开机进桌搭=" + updated.autoEnterDeskOnBoot
        }
        if (before.autoExitDeskOnShutdown != updated.autoExitDeskOnShutdown) {
            changes += "关机退桌搭=" + updated.autoExitDeskOnShutdown
        }
        if (before.enterDeskAfterManualWake != updated.enterDeskAfterManualWake) {
            changes += "唤醒进桌搭=" + updated.enterDeskAfterManualWake
        }
        if (before.autoShowPanelOnScreenOn != updated.autoShowPanelOnScreenOn) {
            changes += "亮屏弹面板=" + updated.autoShowPanelOnScreenOn
        }
        if (before.transition != updated.transition) changes += "过渡动画已更新"
        if (before.appearance != updated.appearance) changes += "外观配置已更新"
        // 任务 26：「上次在线」会自己写盘，日志里要能看见，否则没法确认防抖有没有生效
        if (before.lastOnlineAt != updated.lastOnlineAt) changes += "上次在线时间已更新"
        if (before.debug != updated.debug) changes += "Debug 设置已更新（总开关=" + updated.debug.enabled + "）"
        if (changes.isEmpty()) return "内容无变化"
        return changes.joinToString("；")
    }

    /**
     * 把「日志缓冲条数」与 Debug「详细日志」同步给 [RingLog]。
     *
     * 只在这里算一次，其他地方不许再写 300 / 1000 这种字面量。
     */
    private fun applyRingLogConfig(settings: AppSettings) {
        RingLog.configure(
            logBufferSize = settings.logBufferSize,
            verboseLog = settings.debug.enabled && settings.debug.verboseLog
        )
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
                1 -> migrateV1ToV2(current)
                2 -> migrateV2ToV3(current)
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
            // 老版本没有保护名单，补上（少这一条就可能把桌面冻结掉）。
            // 任务 90JK：桌面取「运行时探测结果」（有缓存用缓存，没有就回退并写日志），
            // 不写死任何一个桌面包名。这段发生在读盘/写盘的 IO 边界上，不碰主线程。
            fields["protectedPackages"] = json.encodeToJsonElement(
                ListSerializer(String.serializer()),
                cachedProtectedPackages()
            )
        }

        fields["schemaVersion"] = JsonPrimitive(CURRENT_SCHEMA_VERSION)
        return JsonObject(fields)
    }

    /**
     * v1 → v2 迁移。
     *
     * 只做一件事：v1 的过渡页背景图存在 `transition.imageUri`，v2 把它复制到
     * `appearance.transitionBackgroundUri`；两个字段都保留，旧版本降级读取时不会缺字段。
     * 其余 5 个外观字段一律取 [AppearanceConfig] 的默认值。
     *
     * 注意：这是纯「读时迁移」，不写盘；原 JSON 在用户主动保存前保持原样。
     */
    private fun migrateV1ToV2(source: JsonObject): JsonObject {
        val fields = source.toMutableMap()

        // 老字段可能不存在、也可能显式是 null，两种情况都按「没有图」处理
        val legacyImageUri = (fields["transition"] as? JsonObject)
            ?.get("imageUri")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull

        val existing = fields["appearance"] as? JsonObject
        val appearance = if (existing != null) {
            json.decodeFromJsonElement(AppearanceConfig.serializer(), existing)
        } else {
            AppearanceConfig()
        }
        // 已经有值就不覆盖；只有缺省（null）时才接上旧图，避免把手工改过的配置冲掉
        val withLegacyImage = if (appearance.transitionBackgroundUri == null && legacyImageUri != null) {
            appearance.copy(transitionBackgroundUri = legacyImageUri)
        } else {
            appearance
        }
        fields["appearance"] = json.encodeToJsonElement(
            AppearanceConfig.serializer(),
            withLegacyImage
        )
        fields["schemaVersion"] = JsonPrimitive(2)
        return JsonObject(fields)
    }

    /**
     * v2 → v3 迁移（任务 26）。
     *
     * **只做一件事**：补上 `lastOnlineAt = null`（= 还没在这个版本里连上过电脑）。
     * 其它字段一个都不动：ip / 端口 / token / 桌搭应用 / 三张背景图 / 主题模式
     * 全部原样留在 JsonObject 里，解码时按原值读回（单测 `migrateV2ToV3KeepsAllFields` 逐项核对）。
     *
     * 注意：这是纯「读时迁移」，不写盘；原 JSON 在用户主动保存前保持原样。
     */
    private fun migrateV2ToV3(source: JsonObject): JsonObject {
        val fields = source.toMutableMap()

        // 已经有这个键（手工补过 / 将来回滚再升级）就保持原值，只补缺失的情况
        if (!fields.containsKey("lastOnlineAt")) {
            fields["lastOnlineAt"] = JsonNull
        }
        fields["schemaVersion"] = JsonPrimitive(3)
        return JsonObject(fields)
    }

    /**
     * 统一的错误日志出口。
     *
     * 任务要求：读写失败「不许崩，也不许静默吞掉」。三件事一次做完：
     * 1. `Log.e` 给 logcat；
     * 2. [RingLog] 给日志页，不用连电脑；
     * 3. 任务 15：给用户一条中文提示，**同一原因 30 秒内只弹一次**（[toastKey] 区分原因）。
     *
     * 为什么要按原因分 key：配置「读坏了」和「写不进去」是两件事，
     * 合并成一个 key 的话，先读坏再写失败时第二条提示会被第一条吃掉，反而看不出真实原因。
     *
     * @param toastKey 提示去重用的 key；默认值是"其它配置异常"这一档
     */
    private fun logError(
        message: String,
        error: Throwable? = null,
        toastKey: String = TOAST_KEY_OTHER
    ) {
        Log.e(TAG, message, error)
        // 任务 12 起同步一份到内存环形日志：日志页能直接看到，不用再连电脑看 logcat
        RingLog.error(TAG, message)
        // 任务 15：给用户的提示只写"发生了什么 + 去哪看"，不把整段异常塞进 Toast
        val toastText = when (toastKey) {
            TOAST_KEY_READ -> "读取配置失败：已回退默认值，原文件保留（详情见日志页）"
            TOAST_KEY_WRITE -> "保存配置失败：本次改动没有落盘（详情见日志页）"
            else -> "配置读写出现异常（详情见日志页）"
        }
        ToastGuard.showApp(toastKey, toastText)
    }

    companion object {
        /** 日志 tag，排查时 `adb logcat -s SettingsStore` 即可。 */
        const val TAG: String = "SettingsStore"

        /** 当前支持的配置结构版本。改结构时必须 +1 并补一个迁移函数。 */
        const val CURRENT_SCHEMA_VERSION: Int = 3

        /** 任务 15：配置"读失败"（DataStore 坏 / JSON 坏）的提示去重 key。 */
        const val TOAST_KEY_READ: String = "settings_store_read"

        /** 任务 15：配置"写失败"（拒绝写入 / IO 异常）的提示去重 key。 */
        const val TOAST_KEY_WRITE: String = "settings_store_write"

        /** 其它配置异常（备份失败等）的提示去重 key。 */
        const val TOAST_KEY_OTHER: String = "settings_store_other"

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
            // DataStore 的写入与 submit 的防抖共用这个 IO 作用域：界面销毁也不会取消
            return SettingsStore(dataStore, scope)
        }
    }
}

/**
 * 一次保存请求的最终结果（[SettingsStore.saveDebouncedInternal] 用）。
 *
 * 为什么要区分「被取代」和「失败」：设置页连续输入时会刻意让前面的请求作废，
 * 那不该显示成「保存失败」，否则用户每敲一个字都会看到一次红字。
 */
private enum class DebounceOutcome {
    /** 真的写进磁盘了。 */
    SAVED,

    /** 防抖窗口里来了更新的请求，本次按设计丢弃。 */
    SUPERSEDED,

    /** 写失败（版本过高、序列化失败、磁盘异常等），原因已写进 Log.e 与 RingLog。 */
    FAILED
}

/**
 * 设置页底部显示的保存状态。
 *
 * 只读 [SettingsStore.saveState]；界面不自己猜「有没有存上」。
 */
sealed class SaveState {

    /** 还没有改过任何东西。 */
    object Idle : SaveState()

    /** 改动了，正在 500ms 防抖窗口或落盘中。 */
    object Saving : SaveState()

    /** 已落盘；[at] 是落盘完成的时刻，用来显示「已保存 18:45:05」。 */
    data class Saved(val at: Long) : SaveState()

    /** 落盘失败；[reason] 是给用户看的中文原因（细节在日志页）。 */
    data class Failed(val reason: String) : SaveState()
}
