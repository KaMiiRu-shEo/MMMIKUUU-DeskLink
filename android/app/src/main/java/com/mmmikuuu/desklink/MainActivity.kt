package com.mmmikuuu.desklink

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.core.LaunchMethod
import com.mmmikuuu.desklink.core.PackageRepo
import com.mmmikuuu.desklink.core.WakeController
import com.mmmikuuu.desklink.core.WakeState
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.DEFAULT_PROTECTED
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.FreezeArbiter
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.mode.ModeStep
import com.mmmikuuu.desklink.mode.ModeStepKind
import com.mmmikuuu.desklink.mode.UiMode
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.Protocol
import com.mmmikuuu.desklink.overlay.OverlaySelfTest
import com.mmmikuuu.desklink.service.CoreService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 唯一页面：中文环境自检页 + 配置区。
 *
 * 本任务（04）只做「数据 + 界面」：不连网络、不发 WOL、不冻结应用。
 * 配置区是临时输入界面，v0.4 会被正式设置页替换，所以这里不做美化、不做应用选择器。
 */
class MainActivity : ComponentActivity() {

    /**
     * Android 13+ 的通知权限申请器。
     *
     * 结果只写日志：**拒绝也不影响任何功能** —— 前台服务照常运行，通知静默不显示。
     */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        Log.i(TAG, "POST_NOTIFICATIONS 授权结果=$granted（拒绝也不影响服务运行）")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 全应用唯一的前台服务：连接从这里开始，通知权限没给也照常跑
        CoreService.start(this)
        requestNotificationPermissionIfNeeded()

        setContent {
            // 固定使用浅色配色，不跟随系统深色主题
            MaterialTheme(colorScheme = lightColorScheme()) {
                SelfCheckScreen()
            }
        }
    }

    /**
     * 面板可见 → 允许 `/status` 轮询（任务 05：只在面板可见或 WOL 等待时轮询）。
     *
     * [PcStateProvider.setPanelVisible] 只是往指令队列里丢一条消息，
     * 真正的网络请求在 IO 线程上，主线程不会碰网络。
     */
    override fun onStart() {
        super.onStart()
        Log.i(TAG, "面板可见 → 开启 /status 轮询")
        PcStateProvider.setPanelVisible(true)
    }

    /**
     * 面板不可见 → 轮询立刻停（内部 `cancelAndJoin` + 取消 HTTP 调用，1 秒内停住）。
     */
    override fun onStop() {
        Log.i(TAG, "面板不可见 → 停止 /status 轮询")
        PcStateProvider.setPanelVisible(false)
        super.onStop()
    }

    /**
     * 记录「主界面是不是真的在前台」。任务 08 的 [com.mmmikuuu.desklink.service.PanelLauncher]
     * 靠这个进程内标志判断「后台启动 Activity 有没有被系统静默拦掉」（F-04）。
     *
     * 只用一个 `@Volatile` 布尔，不申请任何权限、不读 `ActivityManager`（那里拿不到可靠结果）。
     */
    override fun onResume() {
        super.onResume()
        isForeground = true
    }

    /** 一旦不可见就置 false：被系统拦掉的启动不会走到这里，所以它能当「是否成功」的判据。 */
    override fun onPause() {
        isForeground = false
        super.onPause()
    }

    /**
     * 申请 POST_NOTIFICATIONS（仅 Android 13+ 有）。
     *
     * 不判断结果、不看返回值：拒绝了也只是通知栏看不到那条常驻通知，
     * 服务与连接都不受影响（任务 05 硬性要求）。
     */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) return
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * 自检页主体：六项环境信息 + 配置区。
     */
    @Composable
    private fun SelfCheckScreen() {
        val context = LocalContext.current
        val versionName = remember(context) { readVersionName(context) }
        val screenInfo = remember(context) { readScreenInfo(context) }
        val overlayGranted = remember(context) { Settings.canDrawOverlays(context) }

        // root 检测是耗时操作，先显示“检测中”，完成后再刷新页面
        var rootState by remember { mutableStateOf<RootCheckState>(RootCheckState.Checking) }
        LaunchedEffect(Unit) {
            rootState = checkRoot()
        }

        // ---------------- 配置区状态 ----------------
        // 全进程共用一个 SettingsStore，界面只订阅它的 StateFlow，绝不直接读 DataStore
        val settingsStore = remember(context) { SettingsStore.get(context) }
        val savedSettings by settingsStore.settings.collectAsState()
        val coroutineScope = rememberCoroutineScope()

        // ---------------- 任务 09：debug 构建的隐藏手势 ----------------
        // 连点「应用版本号」5 次（每次间隔不超过 3 秒）触发「悬浮窗 show/hide 50 次」泄漏自检。
        // release 构建里 BuildConfig.DEBUG 为 false，onVersionTap 恒为 null，点击行为与以前完全一致。
        var versionTapCount by remember { mutableStateOf(0) }
        var lastVersionTapAt by remember { mutableStateOf(0L) }
        val onVersionTap: (() -> Unit)? = if (!BuildConfig.DEBUG) {
            null
        } else {
            {
                val now = System.currentTimeMillis()
                if (now - lastVersionTapAt > VERSION_TAP_WINDOW_MS) versionTapCount = 0
                lastVersionTapAt = now
                versionTapCount += 1
                when {
                    versionTapCount >= VERSION_TAP_TARGET -> {
                        // 够 5 次了：清零再跑，避免手抖多点几下又触发一轮
                        versionTapCount = 0
                        OverlaySelfTest.run(context, coroutineScope)
                    }

                    versionTapCount >= VERSION_TAP_TARGET - 2 -> Toast.makeText(
                        context,
                        context.getString(
                            R.string.overlay_selftest_hint,
                            VERSION_TAP_TARGET - versionTapCount
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        // 冻结链路：PackageRepo 负责真实命令，FreezeArbiter 负责策略与幂等。
        // 两者都只被界面读取状态 / 调用方法，界面本身不拼 root 命令。
        val freezeRepo = remember(context) { PackageRepo(context) }
        val freezeArbiter = remember(context) { FreezeArbiter.get(context) }

        // 状态机：全进程唯一（ModeController.get 内部保证）。界面只读它的 state，
        // 按钮只往里投事件；没有任何一处直接改 UiMode（任务 08 硬性要求 1）。
        val modeController = remember(context) { ModeController.get(context) }

        // form 为 null 表示还在读盘；读到之后才渲染输入框，避免用默认值覆盖已保存值
        var form by remember { mutableStateOf<ConfigForm?>(null) }
        var showErrors by remember { mutableStateOf(false) }
        var saveState by remember { mutableStateOf(SaveState.Idle) }

        LaunchedEffect(Unit) {
            // load() 内部已经把磁盘读取切到 Dispatchers.IO，这里不会阻塞主线程
            val loaded = settingsStore.load()
            form = ConfigForm.fromAppSettings(loaded)
        }

        /** 点「保存」：先校验，全部合法才落盘；不合法只在输入框下方显示红字，不弹窗。 */
        fun submitForm() {
            val current = form ?: return
            if (current.validate().isNotEmpty()) {
                showErrors = true
                saveState = SaveState.Idle
                return
            }
            showErrors = false
            saveState = SaveState.Saving
            coroutineScope.launch {
                // 用已保存的配置做底稿，只覆盖六个输入项，
                // 这样桌搭清单、Debug、过渡动画等字段不会被这六个输入框抹掉
                val ok = settingsStore.save(current.toAppSettings(savedSettings))
                saveState = if (ok) SaveState.Saved else SaveState.Failed
            }
        }

        val release = Build.VERSION.RELEASE.orEmpty()
        val androidVersion = if (release.isBlank()) {
            stringResource(R.string.version_unknown)
        } else {
            release
        }
        val sdkInt = Build.VERSION.SDK_INT
        val sdkPassed = sdkInt >= Build.VERSION_CODES.O

        val rootPassed = (rootState as? RootCheckState.Done)?.passed
        val rootValue = when (val state = rootState) {
            RootCheckState.Checking -> stringResource(R.string.root_checking_value)
            is RootCheckState.Done -> state.value
        }
        val rootNote = (rootState as? RootCheckState.Done)?.note

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.self_check_title),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.self_check_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                // ---------------- 桌面 / 桌搭模式（任务 07，任务 08 改为只读状态机） ----------------
                // 放在连接状态上面：打开 App 第一眼就能看到「全部解冻（应急）」这条安全绳
                FreezeCard(
                    saved = savedSettings,
                    repo = freezeRepo,
                    arbiter = freezeArbiter,
                    modeController = modeController
                )
                Spacer(modifier = Modifier.height(4.dp))

                // ---------------- 连接状态（任务 05） ----------------
                // 放在最上面：打开 App 第一眼就能看到「在线 · 电脑名」
                ConnectionStatusCard()
                Spacer(modifier = Modifier.height(4.dp))

                // ---------------- 开机（任务 06，任务 08 改为投事件） ----------------
                // 紧跟在连接状态下面：出门前先看一眼电脑在不在线，再点「开机」
                WakeCard()
                Spacer(modifier = Modifier.height(4.dp))

                SelfCheckRow(
                    title = stringResource(R.string.item_android_version),
                    value = androidVersion,
                    status = CheckStatus.PASS,
                    note = stringResource(R.string.android_version_note)
                )

                SelfCheckRow(
                    title = stringResource(R.string.item_sdk),
                    value = stringResource(
                        R.string.sdk_value,
                        sdkInt,
                        Build.VERSION_CODES.O
                    ),
                    status = if (sdkPassed) CheckStatus.PASS else CheckStatus.FAIL,
                    note = stringResource(R.string.sdk_note)
                )

                SelfCheckRow(
                    title = stringResource(R.string.item_root),
                    value = rootValue,
                    status = when (rootPassed) {
                        null -> CheckStatus.CHECKING
                        true -> CheckStatus.PASS
                        false -> CheckStatus.FAIL
                    },
                    note = rootNote
                )

                SelfCheckRow(
                    title = stringResource(R.string.item_overlay),
                    value = stringResource(
                        if (overlayGranted) R.string.overlay_granted else R.string.overlay_denied
                    ),
                    status = if (overlayGranted) CheckStatus.PASS else CheckStatus.FAIL,
                    note = if (overlayGranted) null else stringResource(R.string.overlay_denied_note)
                )

                val hasVersion = versionName.isNotBlank()
                SelfCheckRow(
                    title = stringResource(R.string.item_app_version),
                    value = if (hasVersion) {
                        versionName
                    } else {
                        stringResource(R.string.version_unknown)
                    },
                    status = if (hasVersion) CheckStatus.PASS else CheckStatus.FAIL,
                    note = stringResource(R.string.app_version_note),
                    // 只有 debug 构建才有隐藏手势；release 构建传 null，卡片不可点
                    onClick = onVersionTap
                )

                val hasScreenInfo = screenInfo != null
                SelfCheckRow(
                    title = stringResource(R.string.item_screen),
                    value = if (screenInfo != null) {
                        stringResource(
                            R.string.screen_value,
                            screenInfo.widthDp,
                            screenInfo.heightDp,
                            screenInfo.widthPx,
                            screenInfo.heightPx
                        )
                    } else {
                        stringResource(R.string.screen_unknown)
                    },
                    status = if (hasScreenInfo) CheckStatus.PASS else CheckStatus.FAIL,
                    note = if (hasScreenInfo) stringResource(R.string.screen_note) else null
                )

                // ---------------- 配置区 ----------------
                Spacer(modifier = Modifier.height(8.dp))

                ConfigCard(
                    form = form,
                    showErrors = showErrors,
                    saveState = saveState,
                    onFormChange = { form = it },
                    onSubmit = { submitForm() }
                )

                SavedValuesCard(saved = savedSettings)

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.self_check_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    /**
     * 「桌面 / 桌搭模式」卡片（任务 07 做的按钮，任务 08 改成只读状态机）。
     *
     * 界面现在只做三件事：
     * 1. 读 `ModeController.state`（模式 / 最近事件 / 原因 / 逐包结果）与
     *    `FreezeArbiter` 的三个只读 StateFlow，原样显示；
     * 2. 把按钮点击翻译成 [ModeEvent] 投给状态机（**不直接调仲裁器**，
     *    否则就变成第二个动作发起方，和 power 联动抢着冻结）；
     * 3. 「全部解冻（应急）」直接调 [ModeController.emergencyUnsuspend]（安全绳，不排队）。
     *
     * 所有 root 命令都在 `PackageRepo` → `RootShell` 里，界面不拼任何命令字符串。
     */
    @Composable
    private fun FreezeCard(
        saved: AppSettings,
        repo: PackageRepo,
        arbiter: FreezeArbiter,
        modeController: ModeController
    ) {
        val modeState by modeController.state.collectAsState()

        val auto by arbiter.autoFreeze.collectAsState()
        val manual by arbiter.manualFreeze.collectAsState()
        val shouldFreeze by arbiter.shouldFreeze.collectAsState()

        // 桌搭应用 = 前台 + 后台（去重、去空）
        val deskPkgs = remember(saved.deskSetup) {
            (listOfNotNull(saved.deskSetup.foregroundApp) + saved.deskSetup.backgroundApps)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

        // 保护名单 = 写死的 DEFAULT_PROTECTED + 用户配置；DEFAULT 永远叠加，删不掉
        val protectedPkgs = remember(saved.protectedPackages) {
            (DEFAULT_PROTECTED + saved.protectedPackages)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }

        // 应用名要在 IO 线程查（PackageManager 会读系统状态），查不到就退回包名
        var labels by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        LaunchedEffect(deskPkgs, protectedPkgs) {
            labels = withContext(Dispatchers.IO) {
                (deskPkgs + protectedPkgs).distinct().associateWith { repo.appLabel(it) }
            }
        }

        var selected by remember(deskPkgs) { mutableStateOf(deskPkgs.toSet()) }
        var extraPkg by remember { mutableStateOf("") }

        val extraValid = extraPkg.trim().let { it.isNotEmpty() && repo.isValidPackageName(it) }
        fun labelOf(pkg: String): String = labels[pkg] ?: pkg
        fun extraIfValid(): String? = extraPkg.trim().takeIf { extraValid }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.freeze_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.freeze_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // ── 安全绳：永远在最上面、永远可点 ─────────────────────────
                Button(
                    onClick = {
                        // 安全绳：不排队、先打断当前动作，再清 auto/manual 并无条件解冻。
                        // 具体动作用状态机内部处理（它仍然负责改 UiMode）
                        modeController.emergencyUnsuspend(listOfNotNull(extraIfValid()))
                    },
                    // 任何时候都可点：不随 busy 变灰（台账第 49 条）
                    enabled = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB42318))
                ) {
                    Text(text = stringResource(R.string.freeze_emergency))
                }
                Text(
                    text = stringResource(R.string.freeze_emergency_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFB42318)
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // ── 状态机（任务 08）：这里**只读**，不参与任何判断 ──────────
                Text(
                    text = stringResource(R.string.mode_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(R.string.mode_current, uiModeLabel(modeState.uiMode)),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = modeColor(modeState.uiMode)
                )
                Text(
                    text = stringResource(
                        R.string.mode_last_event,
                        modeState.lastEvent ?: stringResource(R.string.mode_no_event)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                modeState.reason?.let { reason ->
                    Text(
                        text = stringResource(R.string.mode_reason, reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // ── 目标状态 ─────────────────────────────────────────────
                Text(
                    text = stringResource(
                        if (shouldFreeze) R.string.freeze_target_freezed
                        else R.string.freeze_target_unfrozen,
                        auto.toString(),
                        manual.toString()
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (shouldFreeze) Color(0xFFB54708) else Color(0xFF166534)
                )
                if (modeState.busy) {
                    Text(
                        text = stringResource(R.string.freeze_busy),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB54708)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 两个按钮都只投事件：真正的 manual/suspend/unsuspend/启动全在状态机里做。
                    // 「追加测试包名」通过事件参数并进本次动作（验收辅助）。
                    Button(
                        onClick = {
                            modeController.dispatch(
                                ModeEvent.EnterDesktop,
                                listOfNotNull(extraIfValid())
                            )
                        },
                        enabled = !modeState.busy
                    ) {
                        Text(text = stringResource(R.string.freeze_desktop_mode))
                    }

                    Button(
                        onClick = {
                            modeController.dispatch(
                                ModeEvent.EnterDesk,
                                listOfNotNull(extraIfValid())
                            )
                        },
                        enabled = !modeState.busy
                    ) {
                        Text(text = stringResource(R.string.freeze_desk_mode))
                    }
                }

                Text(
                    text = stringResource(R.string.freeze_desktop_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.freeze_desk_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // ── 冻结名单（勾选）─────────────────────────────────────
                Text(
                    text = stringResource(R.string.freeze_list_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                if (deskPkgs.isEmpty()) {
                    Text(
                        text = stringResource(R.string.freeze_list_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                deskPkgs.forEach { pkg ->
                    val isProtected = pkg in protectedPkgs
                    val checked = !isProtected && pkg in selected
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            // 保护名单里的应用：灰色、不可勾选
                            enabled = !isProtected,
                            onCheckedChange = { value ->
                                if (!isProtected) {
                                    selected = if (value) selected + pkg else selected - pkg
                                }
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = labelOf(pkg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isProtected) {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                            Text(
                                text = pkg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isProtected) {
                            Text(
                                text = stringResource(R.string.freeze_protected_tag),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // ── 保护名单（只读灰显）────────────────────────────────
                Text(
                    text = stringResource(R.string.freeze_protected_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(R.string.freeze_protected_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                protectedPkgs.filterNot { it in deskPkgs }.forEach { pkg ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // checked 固定 false + enabled 固定 false：交互上完全不可选
                        Checkbox(
                            checked = false,
                            enabled = false,
                            onCheckedChange = null
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = labelOf(pkg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            )
                            Text(
                                text = pkg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = stringResource(R.string.freeze_protected_tag),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // ── 验收辅助：追加一个包名，专门用来验证「单包失败不影响其余」──
                OutlinedTextField(
                    value = extraPkg,
                    onValueChange = { extraPkg = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.freeze_extra_label)) },
                    singleLine = true,
                    isError = extraPkg.isNotBlank() && !extraValid,
                    supportingText = {
                        Text(
                            text = if (extraPkg.isNotBlank() && !extraValid) {
                                stringResource(R.string.freeze_extra_invalid)
                            } else {
                                stringResource(R.string.freeze_extra_hint)
                            },
                            color = if (extraPkg.isNotBlank() && !extraValid) {
                                Color(0xFFB42318)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // ── 逐包结果（失败必须看得见）────────────────────────────
                Text(
                    text = stringResource(R.string.freeze_result_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                modeState.message?.let { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF475467)
                    )
                }
                if (modeState.steps.isEmpty()) {
                    Text(
                        text = stringResource(R.string.freeze_result_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                modeState.steps.forEach { step ->
                    ModeStepRow(step = step, label = labelOf(step.pkg))
                }
            }
        }
    }

    /**
     * 一行逐包结果：`<应用名>：成功 / 失败（原因）`。
     *
     * 数据来自 `ModeController.state.steps`（由状态机产出，界面只负责翻译成中文）：
     * - 解冻 / 冻结：`<应用名>：成功（原因）` / `<应用名>：失败（原因）`；
     * - 启动：`<应用名>：启动成功（第一级 …）` / `<应用名>：启动失败（原因）`；
     * - 后台仍在运行、没有重复启动：`<应用名>：跳过启动（…）`。
     */
    @Composable
    private fun ModeStepRow(step: ModeStep, label: String) {
        val detail = step.detail ?: "未知原因"
        val method = when (step.method) {
            LaunchMethod.RESOLVE_ACTIVITY -> stringResource(R.string.freeze_launch_method_resolve)
            LaunchMethod.MONKEY -> stringResource(R.string.freeze_launch_method_monkey)
            null -> ""
        }
        val text = when (step.kind) {
            ModeStepKind.SKIP_LAUNCH ->
                stringResource(R.string.freeze_launch_skipped, label, step.detail ?: "进程仍在运行")

            ModeStepKind.LAUNCH -> if (step.success) {
                stringResource(R.string.freeze_launch_success, label, method)
            } else {
                stringResource(R.string.freeze_launch_failed, label, detail)
            }

            ModeStepKind.UNFREEZE, ModeStepKind.SUSPEND -> when {
                step.success && !step.detail.isNullOrBlank() ->
                    stringResource(R.string.freeze_result_success_reason, label, step.detail)

                step.success -> stringResource(R.string.freeze_result_success, label)
                else -> stringResource(R.string.freeze_result_failed_reason, label, detail)
            }
        }

        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (step.success) Color(0xFF166534) else Color(0xFFB42318)
        )
    }

    /**
     * 「连接状态」卡片（任务 05 第 6、8 条）。
     *
     * 显示四态之一 + 电脑名 + 最后活跃时间；状态为「错误」时多显示一行中文排错提示。
     * 断线**不弹 Toast 轰炸**：只有「在线过又断开」才弹一次，且整页生命周期最多一次。
     *
     * 这里只读 [PcStateProvider] 暴露的 StateFlow，不直接碰网络或 DataStore。
     */
    @Composable
    private fun ConnectionStatusCard() {
        val context = LocalContext.current
        val state by PcStateProvider.state.collectAsState()
        val pcName by PcStateProvider.pcName.collectAsState()
        val lastActiveAt by PcStateProvider.lastActiveAt.collectAsState()

        // 让「最后活跃 N 秒前」每秒跳一次；只是协程等待，不阻塞主线程
        var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(Protocol.UI_CLOCK_TICK)
                nowMs = System.currentTimeMillis()
            }
        }

        // 断线只提示一次：真正「在线过又断」才弹
        var everOnline by remember { mutableStateOf(false) }
        var lostToastShown by remember { mutableStateOf(false) }
        LaunchedEffect(state) {
            when (state) {
                PcState.Online -> everOnline = true
                PcState.Offline, is PcState.Error -> {
                    if (everOnline && !lostToastShown) {
                        lostToastShown = true
                        Toast.makeText(
                            context,
                            R.string.connection_toast_lost,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                PcState.Connecting -> Unit
            }
        }

        val elapsedMs = (nowMs - lastActiveAt).coerceAtLeast(0L)
        val lastActiveText = when {
            lastActiveAt <= 0L -> stringResource(R.string.connection_last_active_never)
            elapsedMs < ONE_MINUTE_MS -> stringResource(
                R.string.connection_last_active_seconds,
                (elapsedMs / ONE_SECOND_MS).toInt()
            )

            else -> stringResource(
                R.string.connection_last_active_minutes,
                (elapsedMs / ONE_MINUTE_MS).coerceAtLeast(1L).toInt()
            )
        }

        val stateColor = connectionStateColor(state)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.connection_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(stateColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = connectionHeadline(state, pcName),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = stateColor
                    )
                }

                ValueRow(
                    label = stringResource(R.string.connection_pc_name),
                    value = pcName.ifBlank { stringResource(R.string.connection_value_unknown) }
                )
                ValueRow(
                    label = stringResource(R.string.connection_last_active),
                    value = lastActiveText
                )

                // 连不上时的一行中文排错提示：token 错 / 连不上主机 / 电脑端没启动 / 配置不全
                val errorState = state as? PcState.Error
                if (errorState != null) {
                    Text(
                        text = linkErrorHint(errorState.reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB42318)
                    )
                }

                Text(
                    text = stringResource(R.string.connection_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    /**
     * 主行文案：电脑名未知时只显示状态，已知时显示「在线 · 电脑名」。
     */
    @Composable
    private fun connectionHeadline(state: PcState, pcName: String): String {
        val stateText = when (state) {
            PcState.Online -> stringResource(R.string.connection_state_online)
            PcState.Offline -> stringResource(R.string.connection_state_offline)
            PcState.Connecting -> stringResource(R.string.connection_state_connecting)
            is PcState.Error -> stringResource(R.string.connection_state_error)
        }
        return if (pcName.isBlank()) {
            stateText
        } else {
            stringResource(R.string.connection_status_line, stateText, pcName)
        }
    }

    /**
     * 四态对应的颜色：在线绿、离线灰、连接中橙、错误红。
     */
    private fun connectionStateColor(state: PcState): Color = when (state) {
        PcState.Online -> Color(0xFF166534)
        PcState.Offline -> Color(0xFF475467)
        PcState.Connecting -> Color(0xFFB54708)
        is PcState.Error -> Color(0xFFB42318)
    }

    /**
     * 三种界面模式的中文名（任务 08 的 [UiMode]，全工程只读、不写）。
     */
    @Composable
    private fun uiModeLabel(mode: UiMode): String = when (mode) {
        UiMode.PANEL -> stringResource(R.string.mode_panel)
        UiMode.DESK -> stringResource(R.string.mode_desk)
        UiMode.DESKTOP -> stringResource(R.string.mode_desktop)
    }

    /**
     * 模式对应的颜色：桌搭绿、桌面橙、面板灰。
     */
    private fun modeColor(mode: UiMode): Color = when (mode) {
        UiMode.DESK -> Color(0xFF166534)
        UiMode.DESKTOP -> Color(0xFFB54708)
        UiMode.PANEL -> Color(0xFF475467)
    }

    /**
     * 把链路错误原因翻成一句中文；文案全部在 `strings.xml` 里。
     */
    @Composable
    private fun linkErrorHint(reason: LinkError): String = when (reason) {
        LinkError.ConfigMissing -> stringResource(R.string.connection_hint_config)
        LinkError.TokenInvalid -> stringResource(R.string.connection_hint_token)
        LinkError.HostUnreachable -> stringResource(R.string.connection_hint_host)
        LinkError.AgentDown -> stringResource(R.string.connection_hint_agent)
        LinkError.Unknown -> stringResource(R.string.connection_hint_unknown)
    }

    /**
     * 「开机」卡片（任务 06 第 4 条；任务 08 起按钮只投 [ModeEvent.WakeClicked]）。
     *
     * 界面这边什么都不做，只做两件事：
     * 1. 订阅 [WakeController.instance] 的状态流，按状态决定按钮能不能点、文字写什么；
     * 2. 点击时把「点了一下开机」这件事交给状态机 —— 发包、轮询、成功后进哪个模式
     *    全在 `ModeController` 的 13 行表里，界面不参与判断。
     *
     * 60 秒上限、2 秒间隔都在 `PortProbe` 里；界面刷新不会影响它们。
     */
    @Composable
    private fun WakeCard() {
        val context = LocalContext.current
        val controller = WakeController.instance
        val state by controller.state.collectAsState()
        val modeController = remember(context) { ModeController.get(context) }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.wake_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.wake_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = { modeController.dispatch(ModeEvent.WakeClicked) },
                        // 等待期间禁用：连点也只会被 controller 再挡一次，不会发出一堆包
                        enabled = state.canClickWake
                    ) {
                        Text(text = stringResource(R.string.wake_button))
                    }

                    // 60 秒不通才出现「重试」；其他时候不占位置
                    if (state is WakeState.Timeout) {
                        TextButton(onClick = { modeController.dispatch(ModeEvent.WakeClicked) }) {
                            Text(text = stringResource(R.string.wake_retry))
                        }
                    }

                    // 等累了可以取消：立刻停止探测，不用等满 60 秒
                    if (state is WakeState.Waiting) {
                        TextButton(onClick = { controller.cancel() }) {
                            Text(text = stringResource(R.string.wake_cancel))
                        }
                    }
                }

                Text(
                    text = wakeStatusText(state),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = wakeStateColor(state)
                )
                Text(
                    text = stringResource(R.string.wake_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    /**
     * 把 [WakeState] 翻成一句中文；文案全部在 `strings.xml` 里。
     */
    @Composable
    private fun wakeStatusText(state: WakeState): String = when (state) {
        WakeState.Idle -> stringResource(R.string.wake_status_idle)
        WakeState.Sending -> stringResource(R.string.wake_status_sending)
        is WakeState.Waiting -> stringResource(R.string.wake_status_waiting, state.attempt)
        is WakeState.Ready -> stringResource(
            if (state.skipped) R.string.wake_status_ready_skipped else R.string.wake_status_ready
        )

        WakeState.Timeout -> stringResource(R.string.wake_status_timeout)
        WakeState.Cancelled -> stringResource(R.string.wake_status_cancelled)
        is WakeState.Failed -> stringResource(R.string.wake_status_failed, state.reason)
    }

    /**
     * 状态文字的颜色：成功绿、超时/失败红、等待中橙、未开始灰。
     */
    private fun wakeStateColor(state: WakeState): Color = when (state) {
        is WakeState.Ready -> Color(0xFF166534)
        is WakeState.Timeout, is WakeState.Failed -> Color(0xFFB42318)
        is WakeState.Waiting, WakeState.Sending -> Color(0xFFB54708)
        WakeState.Idle, WakeState.Cancelled -> Color(0xFF475467)
    }

    /**
     * 配置区：六个输入框 + 保存按钮。
     *
     * 校验不通过时只在对应输入框下方显示红字，不弹窗、不写盘。
     */
    @Composable
    private fun ConfigCard(
        form: ConfigForm?,
        showErrors: Boolean,
        saveState: SaveState,
        onFormChange: (ConfigForm) -> Unit,
        onSubmit: () -> Unit
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.config_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.config_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val current = form
                if (current == null) {
                    // 还在读盘：先给一句提示，避免用户看到一屏空白输入框
                    Text(
                        text = stringResource(R.string.config_loading),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    return@Column
                }

                val errors = current.validate()
                // 空字段只有在点过「保存」之后才标红，避免刚进页面就一屏红字
                fun errorFor(field: ConfigField): ConfigError? {
                    val error = errors[field] ?: return null
                    val value = when (field) {
                        ConfigField.PcHost -> current.pcHost
                        ConfigField.WsPort -> current.wsPort
                        ConfigField.AuthToken -> current.authToken
                        ConfigField.ReadyPort -> current.readyPort
                        ConfigField.WolMac -> current.wolMac
                        ConfigField.WolBroadcast -> current.wolBroadcast
                    }
                    return if (showErrors || value.isNotBlank()) error else null
                }

                ConfigFieldRow(
                    label = stringResource(R.string.config_pc_host),
                    value = current.pcHost,
                    error = errorFor(ConfigField.PcHost),
                    onValueChange = { onFormChange(current.copy(pcHost = it)) }
                )
                ConfigFieldRow(
                    label = stringResource(R.string.config_ws_port),
                    value = current.wsPort,
                    error = errorFor(ConfigField.WsPort),
                    numeric = true,
                    onValueChange = { onFormChange(current.copy(wsPort = it)) }
                )
                ConfigFieldRow(
                    label = stringResource(R.string.config_token),
                    value = current.authToken,
                    error = errorFor(ConfigField.AuthToken),
                    // token 不校验：电脑端允许留空（仅限局域网调试），填错只会在连接时 401
                    onValueChange = { onFormChange(current.copy(authToken = it)) }
                )
                ConfigFieldRow(
                    label = stringResource(R.string.config_ready_port),
                    value = current.readyPort,
                    error = errorFor(ConfigField.ReadyPort),
                    numeric = true,
                    onValueChange = { onFormChange(current.copy(readyPort = it)) }
                )
                ConfigFieldRow(
                    label = stringResource(R.string.config_wol_mac),
                    value = current.wolMac,
                    error = errorFor(ConfigField.WolMac),
                    hint = stringResource(R.string.config_hint_mac),
                    onValueChange = { onFormChange(current.copy(wolMac = it)) }
                )
                ConfigFieldRow(
                    label = stringResource(R.string.config_wol_broadcast),
                    value = current.wolBroadcast,
                    error = errorFor(ConfigField.WolBroadcast),
                    onValueChange = { onFormChange(current.copy(wolBroadcast = it)) }
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onSubmit,
                        enabled = saveState != SaveState.Saving
                    ) {
                        Text(text = stringResource(R.string.config_save))
                    }
                    when (saveState) {
                        SaveState.Idle -> Unit
                        SaveState.Saving -> ConfigStatusText(
                            text = stringResource(R.string.config_saving),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        SaveState.Saved -> ConfigStatusText(
                            text = stringResource(R.string.config_saved),
                            color = Color(0xFF166534)
                        )

                        SaveState.Failed -> ConfigStatusText(
                            text = stringResource(R.string.config_save_failed),
                            color = Color(0xFFB42318)
                        )
                    }
                }
            }
        }
    }

    /**
     * 单个配置输入框：标题、输入框、下方红字错误或灰色提示。
     */
    @Composable
    private fun ConfigFieldRow(
        label: String,
        value: String,
        error: ConfigError?,
        onValueChange: (String) -> Unit,
        numeric: Boolean = false,
        hint: String? = null
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(text = label) },
                singleLine = true,
                isError = error != null,
                keyboardOptions = if (numeric) {
                    KeyboardOptions(keyboardType = KeyboardType.Number)
                } else {
                    KeyboardOptions.Default
                },
                supportingText = {
                    when {
                        error != null -> Text(
                            text = configErrorText(error),
                            color = Color(0xFFB42318)
                        )

                        hint != null -> Text(
                            text = hint,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    }

    /**
     * 保存后的状态文字（绿=成功，红=失败），不是弹窗。
     */
    @Composable
    private fun ConfigStatusText(text: String, color: Color) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = color
        )
    }

    /**
     * 「当前已保存值」回显：证明磁盘上真的存着这些值，不是输入框里的临时内容。
     */
    @Composable
    private fun SavedValuesCard(saved: AppSettings) {
        val backgroundApps = saved.deskSetup.backgroundApps.filter { it.isNotBlank() }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.config_saved_values_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium
                )
                ValueRow(
                    label = stringResource(R.string.config_pc_host),
                    value = saved.pcHost
                )
                ValueRow(
                    label = stringResource(R.string.config_ws_port),
                    value = saved.pcWsPort.toString()
                )
                ValueRow(
                    label = stringResource(R.string.config_token),
                    value = saved.authToken
                )
                ValueRow(
                    label = stringResource(R.string.config_ready_port),
                    value = saved.readyPort.toString()
                )
                ValueRow(
                    label = stringResource(R.string.config_wol_mac),
                    value = saved.wolMac
                )
                ValueRow(
                    label = stringResource(R.string.config_wol_broadcast),
                    value = saved.wolBroadcast
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.config_desk_apps_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                ValueRow(
                    label = stringResource(R.string.config_desk_foreground),
                    value = saved.deskSetup.foregroundApp.orEmpty()
                )
                ValueRow(
                    label = stringResource(R.string.config_desk_background),
                    value = backgroundApps.joinToString(separator = "\n")
                )
                ValueRow(
                    label = stringResource(R.string.config_protected),
                    value = saved.protectedPackages.joinToString(separator = "\n")
                )
            }
        }
    }

    /**
     * 「标题：值」一行；值为空时显示「（空）」。
     */
    @Composable
    private fun ValueRow(label: String, value: String) {
        val shownValue = if (value.isBlank()) {
            stringResource(R.string.config_value_empty)
        } else {
            value
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = label,
                modifier = Modifier.width(88.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = shownValue,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }

    /**
     * 单行自检信息：左侧标题、值、说明，右侧状态标签。
     */
    @Composable
    private fun SelfCheckRow(
        title: String,
        value: String,
        status: CheckStatus,
        note: String?,
        onClick: (() -> Unit)? = null
    ) {
        // 只有传了 onClick 的卡片才可点（目前只有 debug 构建的「应用版本号」）
        val clickModifier = if (onClick != null) {
            Modifier.clickable(onClick = onClick)
        } else {
            Modifier
        }
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .then(clickModifier),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (note != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                StatusBadge(status = status)
            }
        }
    }

    /**
     * 状态标签：通过为绿色，失败为红色，检测中为灰色。
     */
    @Composable
    private fun StatusBadge(status: CheckStatus) {
        val text = when (status) {
            CheckStatus.CHECKING -> stringResource(R.string.check_checking)
            CheckStatus.PASS -> stringResource(R.string.check_pass)
            CheckStatus.FAIL -> stringResource(R.string.check_fail)
        }
        val background = when (status) {
            CheckStatus.CHECKING -> Color(0xFFEFF1F4)
            CheckStatus.PASS -> Color(0xFFE7F4EA)
            CheckStatus.FAIL -> Color(0xFFFDE7E7)
        }
        val foreground = when (status) {
            CheckStatus.CHECKING -> Color(0xFF475467)
            CheckStatus.PASS -> Color(0xFF166534)
            CheckStatus.FAIL -> Color(0xFFB42318)
        }

        Text(
            text = text,
            modifier = Modifier
                .background(background, RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            color = foreground,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium
        )
    }

    /**
     * 在 IO 线程执行 su -c id，绝不在主线程等待 root 命令。
     * 失败时返回“失败”以及中文原因，页面仍然正常显示。
     */
    private suspend fun checkRoot(): RootCheckState = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
        } catch (e: IOException) {
            return@withContext rootFailure(R.string.root_fail_no_su)
        } catch (e: SecurityException) {
            return@withContext rootFailure(R.string.root_fail_io)
        }

        try {
            // 最多等待 15 秒，给首次 root 授权弹窗留出操作时间
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@withContext rootFailure(R.string.root_fail_timeout)
            }

            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val exitCode = process.exitValue()

            when {
                exitCode != 0 -> RootCheckState.Done(
                    passed = false,
                    value = getString(R.string.root_fail_value),
                    note = if (output.isBlank()) {
                        getString(R.string.root_fail_empty)
                    } else {
                        getString(R.string.root_fail_exit, output)
                    }
                )

                output.isBlank() -> rootFailure(R.string.root_fail_empty)
                !output.contains("uid=0") -> rootFailure(R.string.root_fail_not_root)
                else -> RootCheckState.Done(
                    passed = true,
                    value = getString(R.string.root_pass_value),
                    note = getString(R.string.root_pass_note)
                )
            }
        } catch (e: InterruptedException) {
            // 恢复中断标记，交给上层协程退出
            Thread.currentThread().interrupt()
            rootFailure(R.string.root_fail_io)
        } catch (e: IOException) {
            rootFailure(R.string.root_fail_io)
        } finally {
            process.destroy()
        }
    }

    /**
     * 构造一个 root 失败的展示状态。
     */
    private fun rootFailure(noteResId: Int): RootCheckState.Done {
        return RootCheckState.Done(
            passed = false,
            value = getString(R.string.root_fail_value),
            note = getString(noteResId)
        )
    }

    /**
     * 读取 versionName；异常或空值时返回空字符串。
     */
    @Suppress("DEPRECATION")
    private fun readVersionName(context: Context): String {
        return try {
            context.packageManager
                .getPackageInfo(context.packageName, 0)
                .versionName
                .orEmpty()
        } catch (e: PackageManager.NameNotFoundException) {
            ""
        }
    }

    /**
     * 读取当前窗口的 dp 尺寸与物理像素。
     */
    private fun readScreenInfo(context: Context): ScreenInfo? {
        val windowManager = context.getSystemService(WindowManager::class.java) ?: return null

        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }

        if (bounds.width() <= 0 || bounds.height() <= 0) {
            return null
        }

        val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        return ScreenInfo(
            widthDp = (bounds.width() / density).roundToInt(),
            heightDp = (bounds.height() / density).roundToInt(),
            widthPx = bounds.width(),
            heightPx = bounds.height()
        )
    }

    companion object {
        /** 日志 tag，排查通知权限时 `adb logcat -s MainActivity`。 */
        private const val TAG = "MainActivity"

        /**
         * 主界面当前是不是真的在前台（任务 08：判断后台启动 Activity 有没有被拦）。
         *
         * `onResume` 置 true、`onPause` 置 false。只给 [com.mmmikuuu.desklink.service.PanelLauncher]
         * 读，界面自己不读它做任何业务判断。
         */
        @Volatile
        var isForeground: Boolean = false
            private set

        /** 一秒钟的毫秒数，只用于把「最后活跃」换算成秒。 */
        private const val ONE_SECOND_MS = 1_000L

        /** 一分钟的毫秒数，超过一分钟后改用「N 分钟前」。 */
        private const val ONE_MINUTE_MS = 60_000L

        /** 任务 09 隐藏手势：连点「应用版本号」多少次触发悬浮窗泄漏自检。 */
        private const val VERSION_TAP_TARGET = 5

        /** 任务 09 隐藏手势：两次点击的最大间隔（毫秒），超过就重新计数。 */
        private const val VERSION_TAP_WINDOW_MS = 3_000L
    }
}

/**
 * 配置区六个输入框的临时状态（都是字符串，输入框里不合法就是不合法的文本）。
 *
 * 之所以不直接编辑 AppSettings：输入过程中端口可能是空串或半截数字，
 * 直接转成 Int 会崩；等校验通过后再一次性转成 AppSettings 落盘。
 */
private data class ConfigForm(
    val pcHost: String,
    val wsPort: String,
    val authToken: String,
    val readyPort: String,
    val wolMac: String,
    val wolBroadcast: String
) {

    companion object {
        /** 从已保存的配置生成表单初值。 */
        fun fromAppSettings(settings: AppSettings): ConfigForm = ConfigForm(
            pcHost = settings.pcHost,
            wsPort = settings.pcWsPort.toString(),
            authToken = settings.authToken,
            readyPort = settings.readyPort.toString(),
            wolMac = settings.wolMac,
            wolBroadcast = settings.wolBroadcast
        )
    }

    /**
     * 逐项校验，返回「字段 → 错误原因」；返回空 map 表示全部合法、可以保存。
     */
    fun validate(): Map<ConfigField, ConfigError> {
        val errors = linkedMapOf<ConfigField, ConfigError>()

        when {
            pcHost.isBlank() -> errors[ConfigField.PcHost] = ConfigError.Required
            !isIpv4(pcHost.trim()) -> errors[ConfigField.PcHost] = ConfigError.IpFormat
        }
        if (!isValidPort(wsPort)) {
            errors[ConfigField.WsPort] = ConfigError.PortFormat
        }
        if (!isValidPort(readyPort)) {
            errors[ConfigField.ReadyPort] = ConfigError.PortFormat
        }
        when {
            wolMac.isBlank() -> errors[ConfigField.WolMac] = ConfigError.Required
            !isValidMac(wolMac.trim()) -> errors[ConfigField.WolMac] = ConfigError.MacFormat
        }
        when {
            wolBroadcast.isBlank() -> errors[ConfigField.WolBroadcast] = ConfigError.Required
            !isIpv4(wolBroadcast.trim()) -> errors[ConfigField.WolBroadcast] = ConfigError.IpFormat
        }

        return errors
    }

    /**
     * 校验通过后转成 [AppSettings]。
     *
     * 以磁盘上已有的 [base] 为底稿，只覆盖这六个字段；IP/MAC/端口都先 trim 再规范化，
     * MAC 统一成大写冒号格式（`AA-BB-CC-DD-EE-FF` 与 `AABBCCDDEEFF` 都会转过来）。
     */
    fun toAppSettings(base: AppSettings): AppSettings = base.copy(
        pcHost = pcHost.trim(),
        // 能走到这里说明 validate() 已经通过；toIntOrNull 只是兜底，避免任何情况下崩在界面上
        pcWsPort = wsPort.trim().toIntOrNull() ?: base.pcWsPort,
        authToken = authToken.trim(),
        readyPort = readyPort.trim().toIntOrNull() ?: base.readyPort,
        wolMac = normalizeMac(wolMac),
        wolBroadcast = wolBroadcast.trim()
    )
}

/** IPv4 校验：四段十进制、每段 0–255，不允许前导 0 之外的花样（192.168.01.2 也放行）。 */
private val IPV4_PATTERN = Regex(
    "^((25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])$"
)

/** MAC：标准冒号格式，任务书写的就是这种。 */
private val MAC_COLON_PATTERN = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

/** MAC：横杠格式，保存前会统一成冒号。 */
private val MAC_DASH_PATTERN = Regex("^([0-9A-Fa-f]{2}-){5}[0-9A-Fa-f]{2}$")

/** MAC：12 位连续十六进制，保存前会统一成冒号。 */
private val MAC_PLAIN_PATTERN = Regex("^[0-9A-Fa-f]{12}$")

/** 是否是合法的 IPv4 地址字符串。 */
private fun isIpv4(value: String): Boolean = IPV4_PATTERN.matches(value)

/** 是否是合法端口：纯数字且落在 1–65535。 */
private fun isValidPort(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed.length > 5) return false
    if (!trimmed.all { it in '0'..'9' }) return false
    val port = trimmed.toIntOrNull() ?: return false
    return port in 1..65535
}

/** 是否是合法 MAC（三种写法都收，保存时统一）。 */
private fun isValidMac(value: String): Boolean {
    return MAC_COLON_PATTERN.matches(value) ||
        MAC_DASH_PATTERN.matches(value) ||
        MAC_PLAIN_PATTERN.matches(value)
}

/**
 * 把 MAC 统一成 `AA:BB:CC:DD:EE:FF`。
 *
 * 传进来的已经通过 [isValidMac]，所以正常路径一定成功；万一不是，就原样返回，绝不抛异常。
 */
private fun normalizeMac(value: String): String {
    val trimmed = value.trim()
    val hex = trimmed.replace(":", "").replace("-", "").replace(" ", "")
    val allHex = hex.all { char ->
        char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'
    }
    if (hex.length != 12 || !allHex) {
        return trimmed
    }
    return hex.uppercase().chunked(2).joinToString(":")
}

/**
 * 把校验错误转成中文红字（走 strings.xml，方便以后改文案）。
 */
@Composable
private fun configErrorText(error: ConfigError): String = when (error) {
    ConfigError.Required -> stringResource(R.string.config_error_required)
    ConfigError.IpFormat -> stringResource(R.string.config_error_ip)
    ConfigError.PortFormat -> stringResource(R.string.config_error_port)
    ConfigError.MacFormat -> stringResource(R.string.config_error_mac)
}

/**
 * 配置区六个字段的标识，用于「字段 → 错误」映射。
 */
private enum class ConfigField {
    PcHost,
    WsPort,
    AuthToken,
    ReadyPort,
    WolMac,
    WolBroadcast
}

/**
 * 输入校验的错误类型。
 */
private enum class ConfigError {
    Required,
    IpFormat,
    PortFormat,
    MacFormat
}

/**
 * 保存按钮的四种状态（都不弹窗，只在按钮右侧显示一行小字）。
 */
private enum class SaveState {
    Idle,
    Saving,
    Saved,
    Failed
}

/**
 * 自检项状态。
 */
private enum class CheckStatus {
    CHECKING,
    PASS,
    FAIL
}

/**
 * root 检测的三种展示状态。
 */
private sealed interface RootCheckState {
    data object Checking : RootCheckState

    data class Done(
        val passed: Boolean,
        val value: String,
        val note: String?
    ) : RootCheckState
}

/**
 * 屏幕信息，dp 由物理像素除以 density 得到。
 */
private data class ScreenInfo(
    val widthDp: Int,
    val heightDp: Int,
    val widthPx: Int,
    val heightPx: Int
)
