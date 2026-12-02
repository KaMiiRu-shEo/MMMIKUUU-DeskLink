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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.LauncherProbe
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.data.SaveState
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.ui.theme.DeskLinkTheme
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.SystemBarIconsEffect
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.ui.theme.applyDeskLinkSystemBars
import com.mmmikuuu.desklink.ui.theme.pageBottomInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 桌搭应用选择器（任务 12 第 3 条；任务 23 换新视觉并接入主题）。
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
        // 任务 90JJ：边到边 + 系统栏透明（必须早于 setContent，否则会先闪一帧白底导航栏）
        applyDeskLinkSystemBars(themeModeOf(store.settings.value.appearance.themeMode))
        setContent {
            LaunchedEffect(Unit) {
                if (!store.hasLoadedFromDisk) {
                    store.load()
                }
            }
            val settings by store.settings.collectAsState()
            // 任务 23：本页跟随 appearance.themeMode；深色下所有组件都从 LocalTokens 取色
            val themeMode = themeModeOf(settings.appearance.themeMode)
            DeskLinkTheme(mode = themeMode) {
                // 任务 90JJ：主题变了系统栏图标跟着换明暗（栏本身保持透明）
                SystemBarIconsEffect(themeMode)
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
        // 减少动效是全局外观设置：只影响列表项进场的装饰动画，不改变勾选行为
        val settings by store.settings.collectAsState()
        val reduceMotion = settings.appearance.reduceMotion

        var loading by remember { mutableStateOf(true) }
        var allApps by remember { mutableStateOf<List<SelectableApp>>(emptyList()) }
        var protectedApps by remember { mutableStateOf<List<ProtectedApp>>(emptyList()) }
        // Int 状态用 mutableIntStateOf：避免自动装箱（与任务 11 的写法保持一致）
        var totalInstalled by remember { mutableIntStateOf(0) }
        var tab by remember { mutableStateOf(initialMode) }
        var query by remember { mutableStateOf("") }
        var foreground by remember { mutableStateOf<String?>(null) }
        var background by remember { mutableStateOf<List<String>>(emptyList()) }
        // 任务 90JO：桌宠模式下的单选值（null = 还没选，落盘成空字符串）
        var pet by remember { mutableStateOf<String?>(null) }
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
            val current = store.settings.value
            val setup = current.deskSetup
            foreground = setup.foregroundApp
            background = setup.backgroundApps
            // 任务 90JO：桌宠页签读 petPackage；空字符串 = 未选
            pet = current.petPackage.trim().takeIf { it.isNotEmpty() }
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
            // 任务 90JO：桌宠页签写 petPackage（单选，空 = 未选），与桌搭的字段完全分开。
            // 这里直接写而不调用下面的 persistPet()：Kotlin 的局部函数必须先声明后使用。
            if (tab == MODE_PET) {
                val base = store.settings.value
                val next = pet ?: ""
                if (base.petPackage != next) {
                    store.submit(base.copy(petPackage = next))
                    RingLog.info(TAG, "已更新桌宠应用：" + (pet ?: "（未选）"))
                }
                return
            }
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

        /** 桌宠的单选写盘：再点一次已选的应用就取消（petPackage 落成空字符串）。 */
        fun persistPet() {
            val base = store.settings.value
            val next = pet ?: ""
            if (base.petPackage == next) return
            store.submit(base.copy(petPackage = next))
            RingLog.info(TAG, "已更新桌宠应用：" + (pet ?: "（未选）"))
        }

        /** 点一行：前台页签走单选，后台页签走多选。 */
        fun toggle(pkg: String) {
            if (tab == MODE_PET) {
                // 单选：点新的替换旧的，点自己取消
                pet = if (pet == pkg) null else pkg
                persistPet()
                return
            }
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

        val t = LocalTokens.current
        Surface(modifier = Modifier.fillMaxSize(), color = t.page) {
            // 任务 90JJ：底色铺到导航栏底下，内容列让开底部导航栏 —— 应用列表最后一项不会被压住
            Column(modifier = Modifier.fillMaxSize().pageBottomInset()) {
                ListTopBar(
                    // 任务 90JO：桌宠模式换标题，桌搭页签保持原文案
                    title = stringResource(
                        if (tab == MODE_PET) R.string.picker_pet_title else R.string.picker_title
                    ),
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
                    // 前台 / 后台两个页签：单选与多选的规则不同，用同一个列表但勾选控件不同。
                    // 任务 90JO：从设置页进来的桌宠模式只有单页，不显示这两个页签。
                    if (tab != MODE_PET) {
                        ListChipRow(
                            options = listOf(
                                MODE_FOREGROUND to stringResource(R.string.picker_tab_foreground),
                                MODE_BACKGROUND to stringResource(R.string.picker_tab_background)
                            ),
                            selectedValue = tab,
                            onSelect = { value -> if (value != null) tab = value }
                        )
                    }
                    ListNote(
                        text = stringResource(
                            when (tab) {
                                MODE_PET -> R.string.picker_pet_note
                                MODE_FOREGROUND -> R.string.picker_note_foreground
                                else -> R.string.picker_note_background
                            }
                        )
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(R.string.picker_search_hint), style = ListCaptionStyle) },
                        singleLine = true,
                        textStyle = ListBodyStyle,
                        shape = RoundedCornerShape(Tokens.Radius.md),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = t.ink,
                            unfocusedTextColor = t.ink,
                            focusedContainerColor = t.surfaceAlt,
                            unfocusedContainerColor = t.surfaceAlt,
                            cursorColor = t.accent,
                            focusedBorderColor = t.accent,
                            unfocusedBorderColor = t.lineStrong,
                            focusedLabelColor = t.accent,
                            unfocusedLabelColor = t.inkSecondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Tokens.Space.sm)
                    )
                    Text(
                        text = stringResource(
                            R.string.picker_stats,
                            allApps.size,
                            totalInstalled
                        ) + "  ·  " + stringResource(
                            R.string.picker_selected_count,
                            (when (tab) {
                                MODE_FOREGROUND -> if (foreground == null) 0 else 1
                                MODE_PET -> if (pet == null) 0 else 1
                                else -> background.size
                            })
                        ),
                        style = ListCaptionStyle,
                        color = t.inkSecondary,
                        modifier = Modifier.padding(top = Tokens.Space.sm)
                    )
                    Text(
                        text = when (saveState) {
                            is SaveState.Saving -> stringResource(R.string.picker_saving)
                            is SaveState.Failed -> stringResource(R.string.picker_save_failed)
                            else -> stringResource(R.string.picker_saved_auto)
                        },
                        style = ListCaptionStyle,
                        color = if (saveState is SaveState.Failed) t.danger else t.inkSecondary,
                        modifier = Modifier.padding(top = Tokens.Space.xs)
                    )
                }

                val filtered = remember(allApps, query) { filterApps(allApps, query) }

                when {
                    loading -> Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.picker_loading),
                            style = ListBodyStyle,
                            color = t.inkSecondary
                        )
                    }

                    filtered.isEmpty() -> Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.picker_empty),
                            style = ListBodyStyle,
                            color = t.inkSecondary
                        )
                    }

                    else -> Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            // 53 个第三方应用不需要虚拟列表：用普通 Column + 滚动更稳，
                            // 也不会出现「切换页签后列表还停在旧位置」的问题
                            .verticalScroll(listScroll)
                            .padding(horizontal = Tokens.Space.xl)
                    ) {
                        ListSectionCard {
                            for ((index, app) in filtered.withIndex()) {
                                AppRow(
                                    app = app,
                                    selected = when (tab) {
                                        MODE_FOREGROUND -> foreground == app.pkg
                                        MODE_PET -> pet == app.pkg
                                        else -> background.contains(app.pkg)
                                    },
                                    multiSelect = tab == MODE_BACKGROUND,
                                    reduceMotion = reduceMotion,
                                    onToggle = { toggle(app.pkg) }
                                )
                                if (index != filtered.lastIndex) {
                                    ListRowDivider()
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(Tokens.Space.lg))
                        ProtectedSection(rows = protectedApps)
                        Spacer(modifier = Modifier.height(Tokens.Space.xl))
                    }
                }
            }
        }
    }

    /** 一行可选应用：首字头像 + 应用名 + 包名 + 已选徽标 + 勾选控件。 */
    @Composable
    private fun AppRow(
        app: SelectableApp,
        selected: Boolean,
        multiSelect: Boolean,
        reduceMotion: Boolean,
        onToggle: () -> Unit
    ) {
        val t = LocalTokens.current
        // 进场只用 120ms 淡入；reduceMotion=true 时 ListEntrance 的时长是 0，直接到终态
        ListEntrance(reduceMotion = reduceMotion) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // 选中行换成次级面，和未选中行拉开一层；颜色来自令牌，不写死
                    .background(if (selected) t.surfaceAlt else t.surface)
                    .clickable(onClick = onToggle)
                    .heightIn(min = 64.dp)
                    .padding(
                        horizontal = Tokens.Space.md,
                        vertical = Tokens.Space.sm
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(t.accent.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    // 用应用名首字当图标：不加载 Drawable，主线程零 IO
                    Text(
                        text = app.label.take(1),
                        style = ListRowTitleStyle,
                        color = t.accent,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.width(Tokens.Space.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.label,
                        style = ListRowTitleStyle,
                        color = t.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = app.pkg,
                        style = ListCaptionStyle,
                        color = t.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (selected) {
                    Surface(
                        color = t.accentFill,
                        shape = RoundedCornerShape(Tokens.Radius.sm)
                    ) {
                        Text(
                            text = stringResource(R.string.picker_selected_badge),
                            modifier = Modifier.padding(
                                horizontal = Tokens.Space.sm,
                                vertical = Tokens.Space.xs
                            ),
                            style = ListCaptionStyle,
                            fontWeight = FontWeight.Bold,
                            color = t.onAccent
                        )
                    }
                    Spacer(modifier = Modifier.width(Tokens.Space.sm))
                }
                if (multiSelect) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggle() },
                        colors = CheckboxDefaults.colors(
                            checkedColor = t.accentFill,
                            checkmarkColor = t.onAccent,
                            uncheckedColor = t.lineStrong
                        )
                    )
                } else {
                    RadioButton(
                        selected = selected,
                        onClick = onToggle,
                        colors = RadioButtonDefaults.colors(
                            selectedColor = t.accentFill,
                            unselectedColor = t.lineStrong
                        )
                    )
                }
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
        val t = LocalTokens.current
        ListSectionCard(title = stringResource(R.string.picker_protected_title)) {
            ListNote(text = stringResource(R.string.picker_protected_note))
            for ((index, row) in rows.withIndex()) {
                if (index > 0) ListRowDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(vertical = Tokens.Space.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = row.label,
                            style = ListRowTitleStyle,
                            color = t.disabled
                        )
                        Text(
                            text = row.pkg,
                            style = ListCaptionStyle,
                            color = t.disabled
                        )
                    }
                    Text(
                        text = stringResource(R.string.picker_protected_tag),
                        style = ListCaptionStyle,
                        color = t.warning
                    )
                }
            }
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
        // 任务 90JK：当前默认桌面在 IO 线程上现解析（本方法已由 withContext(Dispatchers.IO) 调用），
        // 换桌面后这里的「保护名单」分组会显示新桌面，而不是写死的旧桌面包名
        val launcherPackage = LauncherProbe.currentBlocking(context)
        android.util.Log.i(TAG, "当前默认桌面：" + launcherPackage + "（用于保护名单展示）")
        val protectedRows = protectedAppRows(
            labelOf = { pkg -> appLabel(context, pkg) },
            launcherPackage = launcherPackage
        )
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

        /** 桌宠（单选，任务 90JO；写 petPackage，不碰 deskSetup）。 */
        const val MODE_PET: String = "pet"

        /** 造一个进入选择器的 Intent（设置页两处入口都走它，避免手写 intent）。 */
        fun intent(context: Context, mode: String): Intent =
            Intent(context, AppPickerActivity::class.java).putExtra(EXTRA_MODE, mode)
    }
}
