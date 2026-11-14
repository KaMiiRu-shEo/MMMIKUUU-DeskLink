package com.mmmikuuu.desklink.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.data.SaveState
import com.mmmikuuu.desklink.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 桌搭应用选择器（任务 12 第 3 条）。
 *
 * 三件事：
 * 1. 列出**第三方应用**：用 PackageManager.MATCH_ALL 拿全量清单，再用 flags 过掉系统应用
 *    （FLAG_SYSTEM / FLAG_UPDATED_SYSTEM_APP），并排除本 App 自己 —— 硬性要求 3；
 * 2. 前台单选、后台多选，支持按应用名或包名搜索，已选项回显；
 * 3. 每勾一下就写进 SettingsStore（应用级 500ms 防抖），所以「返回即存」天然成立：
 *    就算立刻按返回，落盘协程仍在跑。
 *
 * 保护名单（桌面 / 系统 UI / 本 App）本来就是系统应用、进不了可选列表，
 * 但仍然在列表末尾单独列出来并标灰，让用户明确知道「这几个不能选，是故意的」。
 */
class AppPickerActivity : ComponentActivity() {

    /** 进程内唯一的配置入口。 */
    private lateinit var store: SettingsStore

    /** 进来时默认停在哪个页签（前台 / 后台）。 */
    private var initialMode: String = MODE_FOREGROUND

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore.get(this)
        initialMode = intent.getStringExtra(EXTRA_MODE) ?: MODE_FOREGROUND
        setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                PickerScreen()
            }
        }
    }

    /**
     * 页面主体。
     *
     * 数据流：先从 SettingsStore 读当前桌搭清单（等上一次保存收尾，避免读到旧值），
     * 再在 IO 线程列应用；勾选直接改本地状态并同步提交。
     */
    @Composable
    private fun PickerScreen() {
        val context = LocalContext.current
        val saveState by store.saveState.collectAsState()

        var loading by remember { mutableStateOf(true) }
        var allApps by remember { mutableStateOf<List<SelectableApp>>(emptyList()) }
        var protectedApps by remember { mutableStateOf<List<ProtectedApp>>(emptyList()) }
        // Int 状态用 mutableIntStateOf：避免自动装箱（与任务 11 的写法保持一致）
        var totalInstalled by remember { mutableIntStateOf(0) }
        var tab by remember { mutableStateOf(initialMode) }
        var query by remember { mutableStateOf("") }
        var foreground by remember { mutableStateOf<String?>(null) }
        var background by remember { mutableStateOf<List<String>>(emptyList()) }
        val listScroll = rememberScrollState()

        // 换页签或改搜索词就回到顶部：否则会停在上一份列表的滚动位置，看起来像「列表空了」
        LaunchedEffect(tab, query) { listScroll.scrollTo(0) }

        LaunchedEffect(Unit) {
            if (!store.hasLoadedFromDisk) {
                store.load()
            }
            // 进选择器前可能还有一次防抖没落盘：等它写完再取当前清单
            withTimeoutOrNull(2_000L) {
                store.saveState.first { it !is SaveState.Saving }
            }
            val setup = store.settings.value.deskSetup
            foreground = setup.foregroundApp
            background = setup.backgroundApps
            val loaded = withContext(Dispatchers.IO) { loadInstalledApps(context) }
            allApps = loaded.apps
            protectedApps = loaded.protectedApps
            totalInstalled = loaded.totalInstalled
            loading = false
        }

        /**
         * 把当前勾选写回 SettingsStore。
         *
         * 先做一次前台/后台互斥处理（同一个包不能既当前台又当后台），再提交。
         * 没有变化就不写盘，避免无意义的 IO 与日志。
         */
        fun persist() {
            val (fixedForeground, fixedBackground) = resolveDeskSelection(foreground, background)
            foreground = fixedForeground
            background = fixedBackground
            val base = store.settings.value
            val updated = base.copy(
                deskSetup = base.deskSetup.copy(
                    foregroundApp = fixedForeground,
                    backgroundApps = fixedBackground
                )
            )
            if (updated == base) return
            store.submit(updated)
            RingLog.info(
                TAG,
                "已更新桌搭应用：前台=" + (fixedForeground ?: "（空）") +
                    "，后台 " + fixedBackground.size + " 个"
            )
        }

        /** 点一行：前台页签走单选，后台页签走多选。 */
        fun toggle(pkg: String) {
            if (tab == MODE_BACKGROUND) {
                val next = toggleBackground(background, pkg)
                background = next
                // 同一个包不能既前台又后台：勾进后台就把前台让出来
                if (next.contains(pkg)) {
                    foreground = foreground?.takeIf { it != pkg }
                }
            } else {
                val next = toggleForeground(foreground, pkg)
                foreground = next
                // 新选的前台如果原来在后台列表里，要从后台移除
                if (next != null) {
                    background = background.filterNot { it == next }
                }
            }
            persist()
        }

        Surface(modifier = Modifier.fillMaxSize(), color = PAGE_BG) {
            Column(modifier = Modifier.fillMaxSize()) {
                ScreenTopBar(
                    title = stringResource(R.string.picker_title),
                    onBack = { finish() }
                )

                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    // 前台 / 后台两个页签：单选与多选的规则不同，用同一个列表但勾选控件不同
                    ChipRow(
                        options = listOf(
                            MODE_FOREGROUND to stringResource(R.string.picker_tab_foreground),
                            MODE_BACKGROUND to stringResource(R.string.picker_tab_background)
                        ),
                        selectedValue = tab,
                        onSelect = { value -> if (value != null) tab = value }
                    )
                    NoteText(
                        text = stringResource(
                            if (tab == MODE_FOREGROUND) {
                                R.string.picker_note_foreground
                            } else {
                                R.string.picker_note_background
                            }
                        )
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(R.string.picker_search_hint)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                    )
                    Text(
                        text = stringResource(
                            R.string.picker_stats,
                            allApps.size,
                            totalInstalled
                        ) + "  ·  " + stringResource(
                            R.string.picker_selected_count,
                            (if (tab == MODE_FOREGROUND) {
                                if (foreground == null) 0 else 1
                            } else {
                                background.size
                            })
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = TEXT_MUTED,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    Text(
                        text = when (saveState) {
                            is SaveState.Saving -> stringResource(R.string.picker_saving)
                            is SaveState.Failed -> stringResource(R.string.picker_save_failed)
                            else -> stringResource(R.string.picker_saved_auto)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (saveState is SaveState.Failed) ERROR_RED else TEXT_MUTED,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                val filtered = remember(allApps, query) { filterApps(allApps, query) }

                when {
                    loading -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = stringResource(R.string.picker_loading), color = TEXT_MUTED)
                    }

                    filtered.isEmpty() -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(text = stringResource(R.string.picker_empty), color = TEXT_MUTED)
                    }

                    else -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            // 53 个第三方应用不需要虚拟列表：用普通 Column + 滚动更稳，
                            // 也不会出现「切换页签后列表还停在旧位置」的问题
                            .verticalScroll(listScroll)
                    ) {
                        for (app in filtered) {
                            AppRow(
                                app = app,
                                selected = if (tab == MODE_FOREGROUND) {
                                    foreground == app.pkg
                                } else {
                                    background.contains(app.pkg)
                                },
                                multiSelect = tab == MODE_BACKGROUND,
                                onToggle = { toggle(app.pkg) }
                            )
                        }
                        ProtectedSection(rows = protectedApps)
                    }
                }
            }
        }
    }

    /** 一行可选应用：首字头像 + 应用名 + 包名 + 勾选控件。 */
    @Composable
    private fun AppRow(
        app: SelectableApp,
        selected: Boolean,
        multiSelect: Boolean,
        onToggle: () -> Unit
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(ACCENT_BLUE.copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center
            ) {
                // 用应用名首字当图标：不加载 Drawable，主线程零 IO
                Text(
                    text = app.label.take(1),
                    color = ACCENT_BLUE,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TEXT_MAIN
                )
                Text(
                    text = app.pkg,
                    style = MaterialTheme.typography.labelSmall,
                    color = TEXT_MUTED
                )
            }
            if (multiSelect) {
                Checkbox(checked = selected, onCheckedChange = { onToggle() })
            } else {
                RadioButton(selected = selected, onClick = onToggle)
            }
        }
    }

    /**
     * 保护名单：灰色、不可点。
     *
     * 这三项在任何情况下都不允许被冻结（误冻桌面会黑屏且难恢复），
     * 所以既不会出现在可选列表里，也不会被写进 DeskSetup。
     */
    @Composable
    private fun ProtectedSection(rows: List<ProtectedApp>) {
        Column {
            Spacer(modifier = Modifier.height(10.dp))
            SectionCard(title = stringResource(R.string.picker_protected_title)) {
                NoteText(text = stringResource(R.string.picker_protected_note))
                for (row in rows) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = row.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = DISABLED_GRAY
                            )
                            Text(
                                text = row.pkg,
                                style = MaterialTheme.typography.labelSmall,
                                color = DISABLED_GRAY
                            )
                        }
                        Text(
                            text = stringResource(R.string.picker_protected_tag),
                            style = MaterialTheme.typography.labelSmall,
                            color = WARN_AMBER
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    /**
     * 一次性把所有应用读完（一次 PackageManager 调用，避免逐包查询）。
     *
     * 这里显式传 MATCH_ALL = 0x00020000（“不要按调用方的包可见性过滤”）。lint 的 WrongConstant
     * 白名单没有把 MATCH_ALL 列进 getInstalledPackages 的合法入参（那是 lint 自己的白名单不全），
     * 所以按既定方案局部压制；权限 QUERY_ALL_PACKAGES 已在 Manifest 里声明并注释了理由。
     */
    @android.annotation.SuppressLint("WrongConstant")
    private fun loadInstalledApps(context: Context): LoadedApps {
        val packageManager = context.packageManager
        val apps = ArrayList<SelectableApp>()
        var total = 0
        try {
            // Android 13+ 用 PackageInfoFlags；低版本用旧的 int flags 重载。
            // 两者都带 MATCH_ALL（“不要按调用方的包可见性过滤”），这是列出全部已装应用的关键。
            val installed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                packageManager.getInstalledPackages(
                    PackageManager.PackageInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getInstalledPackages(PackageManager.MATCH_ALL)
            }
            total = installed.size
            android.util.Log.i(TAG, "已安装应用共 " + total + " 个（MATCH_ALL）")
            for (info in installed) {
                val appInfo = info.applicationInfo ?: continue
                // 硬性要求 3：系统应用与自身都不进可选列表
                if (!isSelectableApp(info.packageName, appInfo.flags)) continue
                val label = try {
                    packageManager.getApplicationLabel(appInfo).toString()
                } catch (e: Exception) {
                    info.packageName
                }
                apps.add(SelectableApp(pkg = info.packageName, label = label.ifBlank { info.packageName }))
            }
        } catch (e: Exception) {
            // 查询失败不能让选择器崩：返回空列表，界面显示「没有匹配的第三方应用」
            android.util.Log.e(TAG, "读取已安装应用失败", e)
            RingLog.error(TAG, "读取已安装应用失败：" + e.message)
        }
        android.util.Log.i(TAG, "其中可选第三方应用 " + apps.size + " 个")
        val protectedRows = protectedAppRows { pkg -> appLabel(context, pkg) }
        return LoadedApps(
            apps = sortApps(apps),
            protectedApps = protectedRows,
            totalInstalled = total
        )
    }

    /** 取应用名；查不到就用包名。 */
    private fun appLabel(context: Context, pkg: String): String = try {
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        context.packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
    } catch (e: Exception) {
        pkg
    }

    /** 一次读取的结果。 */
    private data class LoadedApps(
        val apps: List<SelectableApp>,
        val protectedApps: List<ProtectedApp>,
        val totalInstalled: Int
    )

    companion object {

        /** 日志 tag：adb logcat -s AppPickerActivity。 */
        const val TAG: String = "AppPickerActivity"

        /** Intent extra：进来时显示哪个页签。 */
        const val EXTRA_MODE: String = "mode"

        /** 前台（单选）。 */
        const val MODE_FOREGROUND: String = "foreground"

        /** 后台（多选）。 */
        const val MODE_BACKGROUND: String = "background"

        /** 造一个进入选择器的 Intent（设置页两处入口都走它，避免手写 intent）。 */
        fun intent(context: Context, mode: String): Intent =
            Intent(context, AppPickerActivity::class.java).putExtra(EXTRA_MODE, mode)
    }
}
