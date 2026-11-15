package com.mmmikuuu.desklink.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.BuildConfig
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.data.SaveState
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.service.KeepAlive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置页（任务书 §12 / §11.1，任务 12）。
 *
 * 这一页只做四件事：
 * 1. 把 §12 的 20 行设置按 8 组摆出来（连接 / 唤醒 / 桌搭 / 联动 / 悬浮窗几何 / 日志 / 预留 / Debug）；
 * 2. 每次改动都经 SettingsForm 校验，合法才交给 SettingsStore.submit（应用级 500ms 防抖落盘）；
 * 3. 校验失败只显示行内红字，不弹 Toast（硬性要求 5）；
 * 4. 底部版本号连点 7 次解锁「Debug 模式」分组（§11.1），解锁前整组不显示。
 *
 * 两条容易写错的规矩：
 * - 两项预留设置永远不落盘：perf 推送间隔、性能悬浮窗列表 在 AppSettings 里没有字段
 *   （FEASIBILITY.md F-17），界面只显示固定值 + 「预留，暂不生效」；
 * - Debug 子项必须在总开关打开后才可见（§12 最后一句），并且总开关默认关闭。
 */
class SettingsActivity : ComponentActivity() {

    /** 进程内唯一的配置入口；界面只通过它读写，绝不自己碰 DataStore。 */
    private lateinit var store: SettingsStore

    /**
     * 从系统页面（电池优化 / 自启动 / 权限编辑页）返回时刷新"保活状态"用的计数器（任务 15）。
     *
     * 为什么用计数器：Compose 读不到 onResume 事件，但读得到 State 的变化。
     * onResume 里 +1，保活分组里的 LaunchedEffect(tick) 就会重新读一次真实状态，
     * 所以"用户去系统里加完白名单回来，状态立刻从「未加入」变「已加入」"。
     */
    private val keepAliveTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore.get(this)
        setContent {
            // 固定浅色配色：本任务边界里不含深色主题
            MaterialTheme(colorScheme = lightColorScheme()) {
                SettingsScreen()
            }
        }
    }

    /**
     * 每次回到本页都让保活状态重新读一次（任务 15）。
     *
     * 放在 onResume 而不是 onStart：从系统设置返回时 onResume 一定会走，
     * 而且这时系统那边的开关已经落定，读到的就是最终状态。
     */
    override fun onResume() {
        super.onResume()
        // 自增一下即可触发重组；不需要保存值，也不需要落盘
        keepAliveTick.intValue = keepAliveTick.intValue + 1
    }

    /**
     * 页面骨架：先读盘 → 等上一次保存收尾 → 建表单，之后所有改动都写进表单。
     *
     * 为什么先等 saveState 不再 Saving：转屏 / 从应用选择器返回时，可能还有一次
     * 500ms 防抖没落盘；这时直接读 SettingsStore.settings 会拿到旧值，接着再改别的字段
     * 就会把刚改的值覆盖回去。
     */
    @Composable
    private fun SettingsScreen() {
        var form by remember { mutableStateOf<SettingsForm?>(null) }

        LaunchedEffect(Unit) {
            if (!store.hasLoadedFromDisk) {
                store.load()
            }
            withTimeoutOrNull(2_000L) {
                store.saveState.first { it !is SaveState.Saving }
            }
            form = SettingsForm(store.settings.value) { newSettings -> store.submit(newSettings) }
        }

        val saveState by store.saveState.collectAsState()

        Surface(modifier = Modifier.fillMaxSize(), color = PAGE_BG) {
            Column(modifier = Modifier.fillMaxSize()) {
                ScreenTopBar(
                    title = stringResource(R.string.settings_title),
                    onBack = { finish() }
                )
                val current = form
                if (current == null) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.settings_loading),
                            color = TEXT_MUTED
                        )
                    }
                } else {
                    // tick 每变一次（onResume 自增），保活分组就会重新读一次系统状态
                    SettingsContent(
                        form = current,
                        saveState = saveState,
                        keepAliveTick = keepAliveTick.intValue
                    )
                }
            }
        }
    }

    /**
     * 全部设置分组 + 底部版本号。
     *
     * 滚动容器只有这一层：设置项不多（20 行），用 verticalScroll 比 LazyColumn 简单，
     * 也避免输入框在复用行里被回收、焦点乱跳。
     */
    @Composable
    private fun SettingsContent(form: SettingsForm, saveState: SaveState, keepAliveTick: Int) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        // Debug 分组是否可见：内存标记，进程结束就回到隐藏（见 DevOptions 注释）
        var unlocked by remember { mutableStateOf(DevOptions.unlocked) }
        var tapHint by remember { mutableStateOf<String?>(null) }
        val tapCounter = remember { VersionTapCounter() }

        // 已选应用名：PackageManager 的查询放 IO 线程，主线程不读资源
        var labels by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        val appPackages = (listOfNotNull(form.settings.deskSetup.foregroundApp) +
            form.settings.deskSetup.backgroundApps).distinct()
        LaunchedEffect(appPackages) {
            labels = withContext(Dispatchers.IO) {
                appPackages.associateWith { pkg -> appLabel(context, pkg) }
            }
        }

        // 从应用选择器返回：等保存收尾后把表单刷新成最新配置
        val pickerLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) {
            scope.launch {
                withTimeoutOrNull(2_000L) {
                    store.saveState.first { it !is SaveState.Saving }
                }
                form.reloadFrom(store.settings.value)
            }
        }

        // 任务 13：过渡背景图选择器。
        // 用 StartActivityForResult 而不是 GetContent —— 只有 ACTION_OPEN_DOCUMENT 能长期授权，
        // GET_CONTENT 返回的 URI 重启后就失效（FEASIBILITY.md C-9 / F-21）。
        val imagePickerLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                onTransitionImagePicked(result.data, form)
            } else {
                Log.i(TAG, "用户取消了过渡背景图选择，配置不变")
            }
        }

        // 大屏/横屏上限宽 760dp 并居中：否则一行说明会被拉到 3000px，读起来很累，
        // 小屏（360dp）不受影响，仍然铺满可用宽度。
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ConnectionSection(form)
            WakeSection(form)
            DeskSection(
                form = form,
                labels = labels,
                onPickForeground = {
                    pickerLauncher.launch(
                        AppPickerActivity.intent(context, AppPickerActivity.MODE_FOREGROUND)
                    )
                },
                onPickBackground = {
                    pickerLauncher.launch(
                        AppPickerActivity.intent(context, AppPickerActivity.MODE_BACKGROUND)
                    )
                },
                onPickTransitionImage = {
                    try {
                        imagePickerLauncher.launch(buildTransitionImagePickerIntent())
                    } catch (e: Exception) {
                        // 极少数机型没有 DocumentsUI：明确告诉用户，不静默失败
                        Log.e(TAG, "打不开图片选择器：${e.message}", e)
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.settings_transition_image_pick_failed,
                                e.message ?: "无法打开系统相册"
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
            LinkSection(form)
            // 任务 15：保活四道门。放在「联动」之后、「悬浮窗几何」之前 ——
            // 用户排查"亮屏不弹面板"时，第一眼就在这附近看到该开哪几道门。
            KeepAliveSection(tick = keepAliveTick)
            OverlaySection(form)
            LogSection(
                form = form,
                onOpenLog = {
                    // 这个 lambda 的接收者是 ColumnScope，不是 Activity，所以要写明 this@SettingsActivity
                    startActivity(Intent(this@SettingsActivity, LogActivity::class.java))
                }
            )
            ReservedSection()
            if (unlocked) {
                DebugSection(form)
            }
            SaveStateRow(saveState = saveState)
            VersionFooter(
                tapHint = tapHint,
                unlocked = unlocked,
                onTap = {
                    val tapped = tapCounter.onTap(SystemClock.elapsedRealtime())
                    // 排查用：连点计数在 logcat 里可见（adb logcat -s SettingsActivity）
                    Log.i(TAG, "版本号点击：" + tapped)
                    when (val result = tapped) {
                        is TapResult.Reached -> {
                            // 只有第一次解锁才弹提示：之后再点 7 下不打扰
                            val firstTime = DevOptions.unlock()
                            unlocked = true
                            tapHint = null
                            if (firstTime) {
                                Toast.makeText(
                                    context,
                                    R.string.settings_unlock_success,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }

                        is TapResult.Counting -> {
                            tapHint = if (result.remaining <= DevOptions.HINT_FROM_REMAINING) {
                                context.getString(R.string.settings_unlock_hint, result.remaining)
                            } else {
                                null
                            }
                        }
                    }
                }
            )
            // 底部留白：让最后一个输入框不贴着导航栏，软键盘弹出时也能滚到
            Spacer(modifier = Modifier.height(24.dp))
        }
        }
    }

    // ------------------------------------------------------------------
    // 分组：连接
    // ------------------------------------------------------------------

    /** 连接：PC 地址 / WS 端口 / token（§12 第 1 行）。 */
    @Composable
    private fun ConnectionSection(form: SettingsForm) {
        SectionCard(title = stringResource(R.string.settings_group_connection)) {
            SettingTextField(
                label = stringResource(R.string.settings_label_pc_host),
                value = form.text(TextFieldId.PC_HOST),
                onValueChange = { form.onTextChange(TextFieldId.PC_HOST, it) },
                error = form.error(TextFieldId.PC_HOST),
                hint = stringResource(R.string.settings_hint_pc_host),
                keyboardType = KeyboardType.Uri
            )
            RowDivider()
            SettingTextField(
                label = stringResource(R.string.settings_label_ws_port),
                value = form.text(TextFieldId.WS_PORT),
                onValueChange = { form.onTextChange(TextFieldId.WS_PORT, it) },
                error = form.error(TextFieldId.WS_PORT),
                hint = stringResource(R.string.settings_hint_port),
                keyboardType = KeyboardType.Number
            )
            RowDivider()
            SettingTextField(
                label = stringResource(R.string.settings_label_token),
                value = form.text(TextFieldId.AUTH_TOKEN),
                onValueChange = { form.onTextChange(TextFieldId.AUTH_TOKEN, it) },
                error = form.error(TextFieldId.AUTH_TOKEN),
                hint = stringResource(R.string.settings_hint_token)
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：唤醒
    // ------------------------------------------------------------------

    /** 唤醒：MAC / 广播地址 / 就绪端口（§12 第 2、3 行）。 */
    @Composable
    private fun WakeSection(form: SettingsForm) {
        SectionCard(title = stringResource(R.string.settings_group_wake)) {
            val macRaw = form.text(TextFieldId.WOL_MAC)
            val normalized = (normalizeMac(macRaw) as? ParseResult.Ok)?.value
            SettingTextField(
                label = stringResource(R.string.settings_label_wol_mac),
                value = macRaw,
                onValueChange = { form.onTextChange(TextFieldId.WOL_MAC, it) },
                error = form.error(TextFieldId.WOL_MAC),
                hint = if (normalized != null && normalized != macRaw && macRaw.isNotBlank()) {
                    stringResource(R.string.settings_hint_mac_saved, normalized)
                } else {
                    stringResource(R.string.settings_hint_mac)
                },
                // 失焦时把输入框也换成统一的冒号格式，避免「存的」和「看的」不一致
                onFocusLost = { form.normalize(TextFieldId.WOL_MAC) }
            )
            RowDivider()
            SettingTextField(
                label = stringResource(R.string.settings_label_wol_broadcast),
                value = form.text(TextFieldId.WOL_BROADCAST),
                onValueChange = { form.onTextChange(TextFieldId.WOL_BROADCAST, it) },
                error = form.error(TextFieldId.WOL_BROADCAST),
                hint = stringResource(R.string.settings_hint_broadcast),
                keyboardType = KeyboardType.Uri
            )
            RowDivider()
            SettingTextField(
                label = stringResource(R.string.settings_label_ready_port),
                value = form.text(TextFieldId.READY_PORT),
                onValueChange = { form.onTextChange(TextFieldId.READY_PORT, it) },
                error = form.error(TextFieldId.READY_PORT),
                hint = stringResource(R.string.settings_hint_ready_port),
                keyboardType = KeyboardType.Number
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：桌搭
    // ------------------------------------------------------------------

    /** 桌搭：前台 / 后台应用（进入选择器）+ 过渡动画（§12 第 4、5 行）。 */
    @Composable
    private fun DeskSection(
        form: SettingsForm,
        labels: Map<String, String>,
        onPickForeground: () -> Unit,
        onPickBackground: () -> Unit,
        onPickTransitionImage: () -> Unit
    ) {
        val setup = form.settings.deskSetup
        val foregroundValue = setup.foregroundApp?.let { pkg ->
            labels[pkg]?.let { label -> label + "（" + pkg + "）" } ?: pkg
        } ?: NONE_VALUE
        val backgroundValue = if (setup.backgroundApps.isEmpty()) {
            NONE_VALUE
        } else {
            setup.backgroundApps.joinToString("、") { pkg -> labels[pkg] ?: pkg } +
                "（" + setup.backgroundApps.size + " 个）"
        }

        SectionCard(title = stringResource(R.string.settings_group_desk)) {
            SettingNavRow(
                title = stringResource(R.string.settings_label_foreground),
                value = foregroundValue,
                subtitle = stringResource(R.string.settings_hint_foreground),
                onClick = onPickForeground
            )
            RowDivider()
            SettingNavRow(
                title = stringResource(R.string.settings_label_background),
                value = backgroundValue,
                subtitle = stringResource(R.string.settings_hint_background),
                onClick = onPickBackground
            )
            RowDivider()
            Text(
                text = stringResource(R.string.settings_label_transition),
                modifier = Modifier.padding(top = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = TEXT_MAIN
            )
            SettingTextField(
                label = stringResource(R.string.settings_label_transition_title),
                value = form.text(TextFieldId.TRANSITION_TITLE),
                onValueChange = { form.onTextChange(TextFieldId.TRANSITION_TITLE, it) },
                error = form.error(TextFieldId.TRANSITION_TITLE),
                hint = null
            )
            SettingTextField(
                label = stringResource(R.string.settings_label_transition_subtitle),
                value = form.text(TextFieldId.TRANSITION_SUBTITLE),
                onValueChange = { form.onTextChange(TextFieldId.TRANSITION_SUBTITLE, it) },
                error = form.error(TextFieldId.TRANSITION_SUBTITLE),
                hint = null
            )
            Text(
                text = stringResource(R.string.settings_label_transition_effect),
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = TEXT_MUTED
            )
            ChipRow(
                options = TransitionEffect.entries.map { it.value to it.label },
                selectedValue = TransitionEffect.fromValue(form.settings.transition.effect).value,
                onSelect = { value ->
                    if (value != null) {
                        form.commit(
                            form.settings.copy(
                                transition = form.settings.transition.copy(effect = value)
                            )
                        )
                    }
                }
            )
            SettingTextField(
                label = stringResource(R.string.settings_label_transition_duration),
                value = form.text(TextFieldId.TRANSITION_DURATION_MS),
                onValueChange = { form.onTextChange(TextFieldId.TRANSITION_DURATION_MS, it) },
                error = form.error(TextFieldId.TRANSITION_DURATION_MS),
                hint = stringResource(R.string.settings_hint_transition_duration),
                keyboardType = KeyboardType.Number
            )
            RowDivider()
            // 任务 13：点击整行打开系统相册（ACTION_OPEN_DOCUMENT），选完先持久化授权再落盘。
            // 只显示「未设置 / 已选择」，不把一长串 content:// 暴露在界面上。
            SettingNavRow(
                title = stringResource(R.string.settings_label_transition_image),
                value = if (form.settings.transition.imageUri.isNullOrBlank()) {
                    stringResource(R.string.settings_transition_image_none)
                } else {
                    stringResource(R.string.settings_transition_image_selected)
                },
                subtitle = stringResource(R.string.settings_transition_image_note),
                onClick = onPickTransitionImage
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：联动
    // ------------------------------------------------------------------

    /** 联动：四个开关（§12 第 6–9 行）。 */
    @Composable
    private fun LinkSection(form: SettingsForm) {
        SectionCard(title = stringResource(R.string.settings_group_link)) {
            val settings = form.settings
            SettingSwitchRow(
                title = stringResource(R.string.settings_switch_auto_enter),
                subtitle = stringResource(R.string.settings_switch_auto_enter_note),
                checked = settings.autoEnterDeskOnBoot,
                onCheckedChange = { form.commit(settings.copy(autoEnterDeskOnBoot = it)) }
            )
            RowDivider()
            SettingSwitchRow(
                title = stringResource(R.string.settings_switch_auto_exit),
                subtitle = stringResource(R.string.settings_switch_auto_exit_note),
                checked = settings.autoExitDeskOnShutdown,
                onCheckedChange = { form.commit(settings.copy(autoExitDeskOnShutdown = it)) }
            )
            RowDivider()
            SettingSwitchRow(
                title = stringResource(R.string.settings_switch_manual_wake),
                subtitle = stringResource(R.string.settings_switch_manual_wake_note),
                checked = settings.enterDeskAfterManualWake,
                onCheckedChange = { form.commit(settings.copy(enterDeskAfterManualWake = it)) }
            )
            RowDivider()
            SettingSwitchRow(
                title = stringResource(R.string.settings_switch_screen_on),
                subtitle = stringResource(R.string.settings_switch_screen_on_note),
                checked = settings.autoShowPanelOnScreenOn,
                onCheckedChange = { form.commit(settings.copy(autoShowPanelOnScreenOn = it)) }
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：悬浮窗几何
    // ------------------------------------------------------------------

    /** 悬浮窗几何：网格大小（§12 第 10 行）。 */
    @Composable
    private fun OverlaySection(form: SettingsForm) {
        SectionCard(title = stringResource(R.string.settings_group_overlay)) {
            SettingTextField(
                label = stringResource(R.string.settings_label_grid),
                value = form.text(TextFieldId.GRID_SIZE),
                onValueChange = { form.onTextChange(TextFieldId.GRID_SIZE, it) },
                error = form.error(TextFieldId.GRID_SIZE),
                hint = stringResource(R.string.settings_hint_grid),
                keyboardType = KeyboardType.Number
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：日志
    // ------------------------------------------------------------------

    /** 日志：缓冲条数（§12 第 11 行）+ 进入日志页。 */
    @Composable
    private fun LogSection(form: SettingsForm, onOpenLog: () -> Unit) {
        SectionCard(title = stringResource(R.string.settings_group_log)) {
            SettingTextField(
                label = stringResource(R.string.settings_label_log_buffer),
                value = form.text(TextFieldId.LOG_BUFFER_SIZE),
                onValueChange = { form.onTextChange(TextFieldId.LOG_BUFFER_SIZE, it) },
                error = form.error(TextFieldId.LOG_BUFFER_SIZE),
                hint = stringResource(R.string.settings_hint_log_buffer),
                keyboardType = KeyboardType.Number
            )
            RowDivider()
            SettingNavRow(
                title = stringResource(R.string.settings_open_log_page),
                value = stringResource(R.string.settings_open_log_page_value),
                subtitle = stringResource(R.string.settings_open_log_page_note),
                onClick = onOpenLog
            )
        }
    }

    // ------------------------------------------------------------------
    // 分组：保活（任务 15）
    // ------------------------------------------------------------------

    /**
     * 保活四道门（任务 15 第 1 条）。
     *
     * 五块内容：
     * 1. 电池优化白名单：能读到真实状态（PowerManager），已加入显示「已加入」；未加入才给按钮，
     *    且只在用户点击时才拉系统对话框（硬性要求：不许反复弹）；
     * 2. 自启动管理：先探厂商页（小米 / 华为 / OPPO / vivo …），探不到就把中文路径常驻显示；
     * 3. 后台弹出界面（HyperOS 特有）：给说明 + 权限编辑页入口；
     * 4. 省电策略 = 无限制：同上；
     * 5. 前台服务复查：dataSync / START_STICKY / 重建路径，三项代码里能自证，直接显示结论。
     *
     * 状态刷新：父级把 onResume 的计数器传进来，tick 一变就重新读一次（withContext(IO)）。
     */
    @Composable
    private fun KeepAliveSection(tick: Int) {
        val context = LocalContext.current
        var status by remember { mutableStateOf<KeepAlive.Status?>(null) }

        LaunchedEffect(tick) {
            // PackageManager 查询与 PowerManager 调用都放 IO：设置页首帧不会因此掉帧
            status = withContext(Dispatchers.IO) { KeepAlive.snapshot(context) }
        }
        val current = status

        SectionCard(title = "保活（四道门）", subtitle = current?.romLabel) {
            // ① 电池优化白名单：状态是官方读得到的，照实显示
            KeepAliveDoorRow(
                title = "电池优化白名单",
                status = when (current?.batteryWhitelisted) {
                    true -> KeepAlive.TEXT_BATTERY_DONE
                    false -> KeepAlive.TEXT_BATTERY_MISSING
                    null -> "读取中…"
                },
                statusColor = when (current?.batteryWhitelisted) {
                    true -> ACCENT_BLUE
                    false -> WARN_AMBER
                    null -> TEXT_MUTED
                },
                subtitle = KeepAlive.TEXT_BATTERY_WHY,
                actionText = if (current != null && !current.batteryWhitelisted) {
                    KeepAlive.TEXT_BATTERY_ACTION
                } else {
                    null
                },
                onAction = { KeepAlive.requestBatteryWhitelist(context) }
            )
            RowDivider()

            // ② 自启动管理：探到厂商页就显示"可跳转：小米 / HyperOS"，探不到就显示手动说明
            val autoStartStatus = when {
                current == null -> "读取中…"
                current.autoStartLabel != null -> KeepAlive.TEXT_AUTOSTART_FOUND + current.autoStartLabel
                else -> KeepAlive.TEXT_AUTOSTART_NOT_FOUND
            }
            KeepAliveDoorRow(
                title = "自启动管理",
                status = autoStartStatus,
                statusColor = if (current?.autoStartLabel != null) ACCENT_BLUE else WARN_AMBER,
                subtitle = null,
                actionText = KeepAlive.TEXT_AUTOSTART_ACTION,
                onAction = { KeepAlive.openAutoStartSettings(context) }
            )
            if (current != null && current.autoStartLabel == null) {
                // 跳不过去时把路径常驻显示：一闪而过的 Toast 记不住四家 ROM 的路径
                NoteText(text = KeepAlive.TEXT_AUTOSTART_MANUAL, color = TEXT_MUTED)
            }
            RowDivider()

            // ③ 后台弹出界面（HyperOS 特有）
            KeepAliveDoorRow(
                title = KeepAlive.TEXT_BG_POPUP_TITLE,
                status = "需手动确认",
                statusColor = WARN_AMBER,
                subtitle = KeepAlive.TEXT_BG_POPUP_DESC + "\n" + KeepAlive.TEXT_BG_POPUP_PATH,
                actionText = KeepAlive.TEXT_EDITOR_ACTION,
                onAction = { KeepAlive.openPermissionEditor(context) }
            )
            RowDivider()

            // ④ 省电策略 = 无限制
            KeepAliveDoorRow(
                title = KeepAlive.TEXT_POWER_TITLE,
                status = "需手动确认",
                statusColor = WARN_AMBER,
                subtitle = KeepAlive.TEXT_POWER_DESC + "\n" + KeepAlive.TEXT_POWER_PATH,
                actionText = "打开应用信息页",
                onAction = { KeepAlive.openAppDetails(context) }
            )
            RowDivider()

            // ⑤ 前台服务复查：这三条是代码事实（Manifest + onStartCommand），不需要用户操作
            SettingReadOnlyRow(title = "前台服务类型", value = "dataSync", tag = "已确认")
            SettingReadOnlyRow(title = "被杀后重建", value = "START_STICKY", tag = "已确认")
            NoteText(text = KeepAlive.TEXT_SERVICE_CHECK)
        }
    }

    /**
     * 一行「门」：标题 + 右侧状态 + 说明 + 可选按钮。
     *
     * 为什么不用 SettingNavRow：那个右侧固定是「选择 ›」，而这里四道门的按钮文案各不相同，
     * 状态还要按颜色区分（已加入=蓝、未加入 / 需手动=琥珀）。
     */
    @Composable
    private fun KeepAliveDoorRow(
        title: String,
        status: String,
        statusColor: Color,
        subtitle: String?,
        actionText: String?,
        onAction: () -> Unit
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = TEXT_MAIN
                )
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor
                )
            }
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TEXT_MUTED
                )
            }
            if (actionText != null) {
                TextButton(onClick = onAction) {
                    Text(text = actionText, fontSize = 14.sp, color = ACCENT_BLUE)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 分组：预留
    // ------------------------------------------------------------------

    /**
     * 预留两项（§12 第 12、13 行）。
     *
     * 硬性要求 2：这两项在 AppSettings 里没有字段（FEASIBILITY.md F-17 明确首版不加，
     * 加了就要升 schema 并写迁移，会破坏持久化兼容）。所以这里只显示固定值 + 中文说明，
     * 没有任何输入控件，也不会调用 store。
     */
    @Composable
    private fun ReservedSection() {
        SectionCard(
            title = stringResource(R.string.settings_group_reserved),
            subtitle = stringResource(R.string.settings_reserved_badge)
        ) {
            SettingReadOnlyRow(
                title = stringResource(R.string.settings_reserved_perf_interval),
                value = stringResource(R.string.settings_reserved_perf_interval_value),
                tag = stringResource(R.string.settings_reserved_badge)
            )
            RowDivider()
            SettingReadOnlyRow(
                title = stringResource(R.string.settings_reserved_perf_list),
                value = stringResource(R.string.settings_reserved_perf_list_value),
                tag = stringResource(R.string.settings_reserved_badge)
            )
            NoteText(text = stringResource(R.string.settings_reserved_note))
        }
    }

    // ------------------------------------------------------------------
    // 分组：Debug
    // ------------------------------------------------------------------

    /**
     * Debug 分组（§12 第 14–20 行 / §17.3）。
     *
     * 只有版本号连点 7 次解锁后整组才出现；总开关默认关闭，关闭时 6 个子项一律不显示。
     * 6 个子项都写进已存在的 DebugConfig 字段，不新增任何数据模型字段。
     */
    @Composable
    private fun DebugSection(form: SettingsForm) {
        SectionCard(
            title = stringResource(R.string.settings_group_debug),
            subtitle = stringResource(R.string.settings_debug_unlocked_badge)
        ) {
            val debug = form.settings.debug
            SettingSwitchRow(
                title = stringResource(R.string.settings_debug_master),
                subtitle = stringResource(R.string.settings_debug_master_note),
                checked = debug.enabled,
                onCheckedChange = { enabled ->
                    form.commit(form.settings.copy(debug = debug.copy(enabled = enabled)))
                }
            )
            // 任务 14 的最小破例：Debug 只读页入口。总开关关闭时按钮置灰并显示原因。
            RowDivider()
            Text(
                text = "打开 Debug 面板",
                modifier = Modifier.padding(top = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = TEXT_MAIN
            )
            Text(
                text = if (debug.enabled) {
                    "查看当前状态与事件流（只读）"
                } else {
                    "Debug 模式未开启"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (debug.enabled) TEXT_MUTED else DISABLED_GRAY
            )
            TextButton(
                onClick = {
                    startActivity(Intent(this@SettingsActivity, DebugActivity::class.java))
                },
                enabled = debug.enabled,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(
                    text = "打开 ›",
                    fontSize = 14.sp,
                    color = if (debug.enabled) ACCENT_BLUE else DISABLED_GRAY
                )
            }
            if (!debug.enabled) {
                NoteText(text = stringResource(R.string.settings_debug_children_hidden))
            } else {
                RowDivider()
                SettingSwitchRow(
                    title = stringResource(R.string.settings_debug_verbose),
                    subtitle = stringResource(R.string.settings_debug_verbose_note),
                    checked = debug.verboseLog,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(verboseLog = it)))
                    }
                )
                RowDivider()
                SettingSwitchRow(
                    title = stringResource(R.string.settings_debug_overlay),
                    subtitle = stringResource(R.string.settings_debug_overlay_note),
                    checked = debug.showDebugOverlay,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(showDebugOverlay = it)))
                    }
                )
                RowDivider()
                SettingSwitchRow(
                    title = stringResource(R.string.settings_debug_mock_perf),
                    subtitle = stringResource(R.string.settings_debug_mock_perf_note),
                    checked = debug.mockPerfData,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(mockPerfData = it)))
                    }
                )
                RowDivider()
                Text(
                    text = stringResource(R.string.settings_debug_mock_state),
                    modifier = Modifier.padding(top = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = TEXT_MAIN
                )
                Text(
                    text = stringResource(R.string.settings_debug_mock_state_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = TEXT_MUTED
                )
                ChipRow(
                    options = MockPcState.entries.map { it.value to it.label },
                    selectedValue = debug.mockPcState,
                    onSelect = { value ->
                        form.commit(form.settings.copy(debug = debug.copy(mockPcState = value)))
                    }
                )
                RowDivider()
                SettingSwitchRow(
                    title = stringResource(R.string.settings_debug_skip_wol),
                    subtitle = stringResource(R.string.settings_debug_skip_wol_note),
                    checked = debug.skipWolProbe,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(skipWolProbe = it)))
                    }
                )
                RowDivider()
                SettingSwitchRow(
                    title = stringResource(R.string.settings_debug_ws_raw),
                    subtitle = stringResource(R.string.settings_debug_ws_raw_note),
                    checked = debug.logWsMessages,
                    onCheckedChange = {
                        form.commit(form.settings.copy(debug = debug.copy(logWsMessages = it)))
                    }
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 底部：保存状态 + 版本号
    // ------------------------------------------------------------------

    /** 保存状态行：正在保存 / 已保存 HH:mm:ss / 保存失败（红字）。 */
    @Composable
    private fun SaveStateRow(saveState: SaveState) {
        when (saveState) {
            is SaveState.Idle -> Unit
            is SaveState.Saving -> Text(
                text = stringResource(R.string.settings_save_saving),
                style = MaterialTheme.typography.bodySmall,
                color = TEXT_MUTED
            )

            is SaveState.Saved -> Text(
                text = stringResource(R.string.settings_save_saved, formatClock(saveState.at)),
                style = MaterialTheme.typography.bodySmall,
                color = SUCCESS_GREEN
            )

            is SaveState.Failed -> Text(
                text = saveState.reason,
                style = MaterialTheme.typography.bodySmall,
                color = ERROR_RED
            )
        }
    }

    /**
     * 底部版本号：连点 7 次解锁开发者选项。
     *
     * 与主面板版本号的 5 连点没有冲突：那个手势在主面板上、且只在 debug 构建里跑悬浮窗自检；
     * 本页的 7 连点是解锁入口，两处不在同一个控件上，点 7 下也只会触发这里。
     */
    @Composable
    private fun VersionFooter(tapHint: String?, unlocked: Boolean, onTap: () -> Unit) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 用 TextButton 而不是给 Text 加 clickable：
            // 1. 命中区域由按钮保证（整个宽度、40dp 高），不会因为行高浮动点不中；
            // 2. 无障碍服务也能把它识别成可点击控件。
            TextButton(
                onClick = onTap,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.settings_version_footer, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.labelSmall,
                    color = TEXT_MUTED,
                    textAlign = TextAlign.Center
                )
            }
            if (unlocked) {
                Text(
                    text = stringResource(R.string.settings_unlocked_tag),
                    style = MaterialTheme.typography.labelSmall,
                    color = ACCENT_BLUE,
                    textAlign = TextAlign.Center
                )
            } else if (tapHint != null) {
                Text(
                    text = tapHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = WARN_AMBER,
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 任务 13：过渡背景图导入（SAF）
    // ------------------------------------------------------------------

    /**
     * 组装「选背景图」的 Intent。
     *
     * 三条硬约束（FEASIBILITY.md C-9 / F-21）：
     * 1. 必须用 [Intent.ACTION_OPEN_DOCUMENT]，**不许**用 `ACTION_GET_CONTENT` —— 后者拿到的授权
     *    不能持久化，重启手机后图片就没了；
     * 2. 请求 Intent 上就要显式带 READ + PERSISTABLE 两个 flag；
     * 3. 回调里还要再检查返回 Intent 的两个 flag，缺一个就**放弃持久化**并提示重新选择
     *    （见 [onTransitionImagePicked]）。
     */
    private fun buildTransitionImagePickerIntent(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            // 部分相册/文件提供方只认 EXTRA_MIME_TYPES，这里两个一起给
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*"))
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }

    /**
     * 用户从系统相册选完图（或取消）之后的回调。
     *
     * 顺序**不能变**：
     * 1. 拿到 URI；
     * 2. 检查返回 Intent 是否同时带 READ 与 PERSISTABLE 两个 flag；
     * 3. 通过了才调 `takePersistableUriPermission`；
     * 4. 授权成功后才写进 `TransitionConfig.imageUri`（经 SettingsStore 的 500ms 防抖落盘）。
     *
     * 任何一步失败都只给中文提示「请重新选择图片」，绝不把没授权成功的 URI 存下来 ——
     * 否则重启后过渡页会白屏，而且现场看不出原因。
     */
    private fun onTransitionImagePicked(data: Intent?, form: SettingsForm) {
        val uri = data?.data
        if (uri == null) {
            Log.e(TAG, "图片选择器返回 OK，但 Intent 里没有 URI")
            RingLog.error(TAG, "图片选择失败：选择器没有返回 URI")
            showReselectImageToast()
            return
        }

        val flags = data.flags
        if (!TransitionRules.hasPersistableReadGrant(flags)) {
            // F-21：这时调 takePersistableUriPermission 会直接抛 SecurityException
            Log.e(
                TAG,
                "图片选择结果缺少持久化授权：flags=0x${flags.toString(16)}，" +
                    "需要同时带 FLAG_GRANT_READ_URI_PERMISSION 与 FLAG_GRANT_PERSISTABLE_URI_PERMISSION"
            )
            RingLog.error(TAG, "图片选择结果缺少持久化授权 flag，已放弃保存")
            showReselectImageToast()
            return
        }

        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            // 极少数提供方声称支持持久化、实际又拒绝：按失败处理，不写配置
            Log.e(TAG, "takePersistableUriPermission 被拒绝：${e.message}", e)
            RingLog.error(TAG, "背景图持久化授权被拒绝，请重新选择图片")
            showReselectImageToast()
            return
        } catch (e: Exception) {
            Log.e(TAG, "takePersistableUriPermission 失败：${e.message}", e)
            RingLog.error(TAG, "背景图持久化授权失败，请重新选择图片")
            showReselectImageToast()
            return
        }

        val updated = form.settings.copy(
            transition = form.settings.transition.copy(imageUri = uri.toString())
        )
        form.commit(updated)
        Log.i(TAG, "过渡背景图已取得长期读取授权并提交保存：$uri")
        RingLog.info(TAG, "已选择过渡背景图，并取得重启后仍然有效的读取授权")
    }

    /** 统一的失败提示：任务要求原话「请重新选择图片」。 */
    private fun showReselectImageToast() {
        Toast.makeText(
            this,
            getString(R.string.settings_transition_image_failed),
            Toast.LENGTH_SHORT
        ).show()
    }

    companion object {

        /** 日志 tag：adb logcat -s SettingsActivity。 */
        const val TAG: String = "SettingsActivity"

        /** 「已保存 18:45:05」里的时间部分。 */
        private fun formatClock(at: Long): String {
            val format = SimpleDateFormat("HH:mm:ss", Locale.CHINA)
            return format.format(Date(at))
        }

        /**
         * 取应用名；取不到就返回包名（绝不因为查不到而崩）。
         *
         * 必须在 IO 线程调用：getApplicationInfo 会走 PackageManager，读资源可能碰磁盘。
         */
        internal fun appLabel(context: android.content.Context, pkg: String): String = try {
            val info = context.packageManager.getApplicationInfo(pkg, 0)
            context.packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (e: Exception) {
            pkg
        }
    }
}

/** 成功绿（保存成功那行）。 */
private val SUCCESS_GREEN = Tokens.Legacy.successText

/**
 * 设置表单：界面上「正在编辑的那一份配置」。
 *
 * 三条规则：
 * 1. 文本输入框的原始文本单独存在 texts 里，哪怕校验不通过也不回退 —— 否则用户
 *    输入 192.168.1. 的瞬间内容会被吞掉；
 * 2. 只有 applyTextField 判定合法时，才把新配置放进 settings 并调 onCommit；
 * 3. normalize 在输入框失焦时把内容换成规范化后的值（主要给 MAC 用）。
 */
private class SettingsForm(
    initial: AppSettings,
    private val onCommit: (AppSettings) -> Unit
) {

    /** 当前已提交（或即将提交）的配置。界面读取它显示开关、候选项。 */
    var settings by mutableStateOf(initial)
        private set

    private val texts = mutableStateMapOf<TextFieldId, String>()

    private val errors = mutableStateMapOf<TextFieldId, String?>()

    /**
     * 每个输入框「开始编辑之前」的那一份配置。
     *
     * 为什么需要它：输入 99999 的过程中会经过 9 / 99 / 999 / 9999 这些**合法**的中间值，
     * 它们会被 500ms 防抖写进磁盘；等到第 5 位变成非法值时，磁盘上已经留下一个用户并不想要的 9999。
     * 所以一旦变非法，就把这个字段回滚到聚焦前的值，保证「非法输入 = 不保存」。
     */
    private val baselines = mutableStateMapOf<TextFieldId, AppSettings>()


    /** 输入框应该显示的文本：用户改过就用改过的，否则用已保存的值。 */
    fun text(id: TextFieldId): String = texts[id] ?: id.readFrom(settings)

    /** 这个字段当前的行内错误（null 表示没有错误）。 */
    fun error(id: TextFieldId): String? = errors[id]

    /** 输入框内容变化：先记住原文，再校验；合法才提交。 */
    fun onTextChange(id: TextFieldId, raw: String) {
        texts[id] = raw
        // 这一轮编辑的第一次击键：此刻 settings 还是编辑前的值，正好当回滚基线
        if (!baselines.containsKey(id)) baselines[id] = settings
        when (val update = applyTextField(id, raw, settings)) {
            is FieldUpdate.Ok -> {
                errors.remove(id)
                settings = update.settings
                onCommit(update.settings)
            }

            is FieldUpdate.Invalid -> {
                errors[id] = update.error
                // 非法输入绝不落盘：把这一项回滚到聚焦前的值（输入框里仍保留用户敲的内容 + 红字）
                val baseline = baselines[id]
                if (baseline != null) {
                    val restored = copyFieldValue(id, baseline, settings)
                    if (restored != settings) {
                        settings = restored
                        onCommit(restored)
                    }
                    // 回滚后这一轮编辑就结束了：下次再改要重新取基线，
                    // 否则会一直回滚到很久以前那次编辑前的值
                    baselines.remove(id)
                }
            }
        }
    }

    /** 失焦时把输入框内容换成规范化值（MAC 的 AA-BB-… → AA:BB:…）。 */
    fun normalize(id: TextFieldId) {
        // 这一次编辑结束，下次聚焦要重新取基线
        baselines.remove(id)
        // 还带着错误就别动：用户正在改，替换成旧值会让他没法继续输入
        if (errors[id] != null) return
        texts[id] = id.readFrom(settings)
    }

    /** 非文本控件（开关、候选项）的提交入口。 */
    fun commit(newSettings: AppSettings) {
        if (newSettings == settings) return
        settings = newSettings
        onCommit(newSettings)
    }

    /** 从外部（应用选择器返回后）刷新整份表单：清掉所有文本覆盖与错误。 */
    fun reloadFrom(newSettings: AppSettings) {
        texts.clear()
        errors.clear()
        baselines.clear()
        settings = newSettings
    }
}


