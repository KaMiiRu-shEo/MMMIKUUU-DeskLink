package com.mmmikuuu.desklink.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.LogEntry
import com.mmmikuuu.desklink.data.LogLevel
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.ui.theme.DeskLinkTheme
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.SystemBarIconsEffect
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.ui.theme.applyDeskLinkSystemBars
import com.mmmikuuu.desklink.ui.theme.pageBottomInset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 运行日志页（任务 12 第 4 条；任务 23 换新视觉并接入主题）。
 *
 * 硬性约束（不许违反）：
 * 1. **只读内存**：数据来源只有 RingLog.entries，本页不打开任何文件、不读 DataStore；
 * 2. **导出是唯一落地途径**：ACTION_CREATE_DOCUMENT 让用户自己选保存位置，
 *    写的是 UTF-8 文本（带 BOM，Windows 记事本打开中文不乱码）；
 * 3. 过滤 / 复制 / 清空都在内存里完成，清空后不可恢复（有二次确认）。
 */
class LogActivity : ComponentActivity() {

    /** 导出写盘用的协程作用域：与界面生命周期解耦，退出页面也能写完。 */
    private val exportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 界面底部的状态提示（已复制 / 已导出 / 失败原因），不用 Toast 刷屏。 */
    private var statusText by mutableStateOf<String?>(null)

    /** 上面那行提示是不是「失败」：失败用红字，成功用绿字。 */
    private var statusIsError by mutableStateOf(false)

    /** 点「导出」那一刻的筛选结果；用户选完保存位置后按这份写盘。 */
    private var pendingExport: List<LogEntry> = emptyList()

    /** 这次导出建议的文件名；状态提示里用它，别拿 SAF 返回的文档 id（会显示成一串数字）。 */
    private var pendingExportName: String = ""

    /**
     * SAF 建文档选择器：type 必须是 text/plain，文件名在 launch 时带 .txt。
     *
     * Android 11+ 不需要任何存储权限，这里也不申请 WRITE_EXTERNAL_STORAGE。
     */
    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? -> onExportTargetPicked(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SettingsStore.get(this)
        // 任务 90JJ：边到边 + 系统栏透明（必须早于 setContent，否则会先闪一帧白底导航栏）
        applyDeskLinkSystemBars(themeModeOf(store.settings.value.appearance.themeMode))
        setContent {
            // 日志页只读内存，但主题要跟随已保存的外观配置（任务 23）
            LaunchedEffect(Unit) {
                if (!store.hasLoadedFromDisk) {
                    store.load()
                }
            }
            val settings by store.settings.collectAsState()
            val themeMode = themeModeOf(settings.appearance.themeMode)
            DeskLinkTheme(mode = themeMode) {
                // 任务 90JJ：主题切了，系统栏图标跟着换明暗（栏本身保持透明）
                SystemBarIconsEffect(themeMode)
                LogScreen()
            }
        }
    }

    override fun onDestroy() {
        exportScope.cancel()
        super.onDestroy()
    }

    /**
     * 页面主体。
     *
     * 注意：这里订阅的是 RingLog.entries —— 一个内存里的 StateFlow，
     * 任何模块写日志都会立刻反映到列表上，不需要下拉刷新。
     */
    @Composable
    private fun LogScreen() {
        val entries by RingLog.entries.collectAsState()
        var filter by remember { mutableStateOf(LogFilter.ALL) }
        var showClearConfirm by remember { mutableStateOf(false) }

        val filtered = remember(entries, filter) { filterLogEntries(entries, filter) }
        val capacity = RingLog.currentCapacity

        val t = LocalTokens.current
        Surface(modifier = Modifier.fillMaxSize(), color = t.page) {
            // 任务 90JJ：底色铺到导航栏底下（Surface 满屏），内容列让开底部导航栏；
            // 列表因此整块落在安全区里，最后一条日志不会被三键导航栏盖住
            Column(modifier = Modifier.fillMaxSize().pageBottomInset()) {
                ListTopBar(
                    title = stringResource(R.string.log_title),
                    onBack = { finish() }
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = Tokens.Space.xl,
                            vertical = Tokens.Space.md
                        )
                ) {
                    // 级别筛选：全部 / 信息 / 警告 / 错误
                    ListChipRow(
                        options = LogFilter.entries.map { it.label to it.label },
                        selectedValue = filter.label,
                        onSelect = { value ->
                            filter = LogFilter.entries.firstOrNull { it.label == value } ?: LogFilter.ALL
                        }
                    )
                    Text(
                        text = stringResource(R.string.log_count, entries.size, capacity),
                        style = ListCaptionStyle,
                        color = t.inkSecondary
                    )
                    ListNote(text = stringResource(R.string.log_note))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Tokens.Space.xs),
                        horizontalArrangement = Arrangement.spacedBy(Tokens.Space.sm)
                    ) {
                        ListOutlinedButton(
                            text = stringResource(R.string.log_copy),
                            onClick = { copyToClipboard(filtered) },
                            modifier = Modifier.weight(1f),
                            enabled = filtered.isNotEmpty()
                        )
                        ListOutlinedButton(
                            text = stringResource(R.string.log_clear),
                            onClick = { showClearConfirm = true },
                            modifier = Modifier.weight(1f),
                            enabled = entries.isNotEmpty()
                        )
                        ListPrimaryButton(
                            text = stringResource(R.string.log_export),
                            onClick = { startExport(filtered) },
                            modifier = Modifier.weight(1f),
                            enabled = filtered.isNotEmpty()
                        )
                    }
                    Text(
                        text = stringResource(R.string.log_export_hint, filtered.size),
                        style = ListCaptionStyle,
                        color = t.inkSecondary,
                        modifier = Modifier.padding(top = Tokens.Space.xs)
                    )
                    val status = statusText
                    if (status != null) {
                        Text(
                            text = status,
                            style = ListBodyStyle,
                            fontWeight = FontWeight.Bold,
                            color = if (statusIsError) t.danger else t.success,
                            modifier = Modifier.padding(top = Tokens.Space.xs)
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(
                            horizontal = Tokens.Space.xl,
                            vertical = Tokens.Space.sm
                        ),
                    shape = RoundedCornerShape(Tokens.Radius.lg),
                    color = t.surface,
                    border = BorderStroke(1.dp, t.line)
                ) {
                    if (filtered.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.log_empty),
                                style = ListBodyStyle,
                                color = t.inkSecondary
                            )
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            // 不加 key：日志允许出现完全相同的两条（同一毫秒同一模块），
                            // 用 key 反而会撞车崩掉；列表只在内存里，条数上限 2000，直接按位置复用即可
                            itemsIndexed(items = filtered) { index, entry ->
                                LogRow(entry)
                                if (index != filtered.lastIndex) {
                                    ListRowDivider()
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showClearConfirm) {
            AlertDialog(
                onDismissRequest = { showClearConfirm = false },
                shape = RoundedCornerShape(Tokens.Radius.lg),
                containerColor = t.surface,
                titleContentColor = t.ink,
                textContentColor = t.inkSecondary,
                title = { Text(text = stringResource(R.string.log_clear_confirm_title)) },
                text = { Text(text = stringResource(R.string.log_clear_confirm_text)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            RingLog.clear()
                            showClearConfirm = false
                            statusIsError = false
                            statusText = getString(R.string.log_cleared)
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.log_clear_confirm_ok),
                            style = ListBodyStyle,
                            color = LocalTokens.current.danger
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearConfirm = false }) {
                        Text(text = stringResource(R.string.log_clear_confirm_cancel))
                    }
                }
            )
        }
    }

    /** 一行日志：级别徽标 + 时间 + 模块 + 正文；级别色全部来自主题令牌。 */
    @Composable
    private fun LogRow(entry: LogEntry) {
        val t = LocalTokens.current
        val levelColor = when (entry.level) {
            // 深色下 Legacy.info 的蓝太暗，改用语义色：信息=强调、警告、错误
            LogLevel.INFO -> t.accent
            LogLevel.WARN -> t.warning
            LogLevel.ERROR -> t.danger
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = Tokens.Space.lg,
                    vertical = Tokens.Space.sm
                )
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = t.surfaceAlt,
                    shape = RoundedCornerShape(Tokens.Radius.sm),
                    border = BorderStroke(1.dp, levelColor)
                ) {
                    Text(
                        text = entry.level.label,
                        modifier = Modifier.padding(
                            horizontal = Tokens.Space.sm,
                            vertical = Tokens.Space.xs
                        ),
                        style = ListCaptionStyle,
                        fontWeight = FontWeight.Bold,
                        color = levelColor
                    )
                }
                Spacer(modifier = Modifier.width(Tokens.Space.sm))
                Text(
                    text = formatLogTimestamp(entry.ts),
                    style = ListCaptionStyle,
                    color = t.inkSecondary,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.width(Tokens.Space.sm))
                Text(
                    text = entry.module,
                    style = ListCaptionStyle,
                    color = t.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = entry.message,
                style = ListBodyStyle,
                color = t.ink
            )
        }
    }

    /** 复制当前筛选结果到剪贴板（只复制行，不带导出文件的表头）。 */
    private fun copyToClipboard(entries: List<LogEntry>) {
        if (entries.isEmpty()) return
        val text = entries.joinToString("\n") { line -> formatLogLine(line) }
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("DeskLink 日志", text))
            statusIsError = false
            statusText = getString(R.string.log_copied, entries.size)
        } catch (e: Exception) {
            statusIsError = true
            statusText = getString(R.string.log_copy_failed, e.message ?: "未知原因")
        }
    }

    /** 点「导出」：先记住当前筛选结果，再拉起系统保存对话框。 */
    private fun startExport(entries: List<LogEntry>) {
        pendingExport = entries
        pendingExportName = defaultLogFileName()
        statusText = null
        try {
            createDocumentLauncher.launch(pendingExportName)
        } catch (e: Exception) {
            // 极少数机型没有 DocumentsUI：明确告诉用户，不静默失败
            statusIsError = true
            statusText = getString(R.string.log_export_failed, e.message ?: "无法打开保存对话框")
        }
    }

    /**
     * 用户在系统对话框里选好位置（或取消）之后被调用。
     *
     * 写盘在 IO 线程；成功后把「已导出 N 条」显示在界面上，同时往 RingLog 记一条，
     * 方便下次导出时也能看到这件事发生过。
     */
    private fun onExportTargetPicked(uri: Uri?) {
        if (uri == null) {
            statusIsError = false
            statusText = getString(R.string.log_export_cancelled)
            return
        }
        val entries = pendingExport
        exportScope.launch {
            var error: String? = null
            try {
                val bytes = exportLogText(entries).toByteArray(Charsets.UTF_8)
                val stream = try {
                    contentResolver.openOutputStream(uri, "wt")
                } catch (e: Exception) {
                    // 个别 DocumentsProvider 不认 wt，退回 w
                    contentResolver.openOutputStream(uri, "w")
                } ?: throw IllegalStateException("无法打开输出流")
                stream.use { output ->
                    // UTF-8 BOM：Windows 记事本靠它识别编码，否则中文可能显示成乱码
                    output.write(UTF8_BOM)
                    output.write(bytes)
                    output.flush()
                }
            } catch (e: Exception) {
                error = e.message ?: "未知原因"
            }

            val displayName = pendingExportName.ifBlank { "日志文件" }
            if (error == null) {
                RingLog.info(TAG, "已导出 " + entries.size + " 条日志到 " + displayName)
            } else {
                RingLog.error(TAG, "导出日志失败：" + error)
            }

            withContext(Dispatchers.Main) {
                statusIsError = error != null
                statusText = if (error == null) {
                    getString(R.string.log_export_success, entries.size, displayName)
                } else {
                    getString(R.string.log_export_failed, error)
                }
            }
        }
    }

    companion object {

        /** 日志 tag：adb logcat -s LogActivity。 */
        const val TAG: String = "LogActivity"

        /** UTF-8 的 BOM 头（EF BB BF）。 */
        private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    }
}
