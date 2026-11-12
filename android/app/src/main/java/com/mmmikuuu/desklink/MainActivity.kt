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
import com.mmmikuuu.desklink.core.LaunchResult
import com.mmmikuuu.desklink.core.PackageRepo
import com.mmmikuuu.desklink.core.PackageResult
import com.mmmikuuu.desklink.core.WakeController
import com.mmmikuuu.desklink.core.WakeState
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.DEFAULT_PROTECTED
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.FreezeArbiter
import com.mmmikuuu.desklink.mode.FreezeOutcome
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.Protocol
import com.mmmikuuu.desklink.service.CoreService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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

        // 冻结链路：PackageRepo 负责真实命令，FreezeArbiter 负责策略与幂等。
        // 两者都只被界面读取状态 / 调用方法，界面本身不拼 root 命令。
        val freezeRepo = remember(context) { PackageRepo(context) }
        val freezeArbiter = remember(context) { FreezeArbiter.get(context) }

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

                // ---------------- 桌面 / 桌搭模式（任务 07） ----------------
                // 放在连接状态上面：打开 App 第一眼就能看到「全部解冻（应急）」这条安全绳
                FreezeCard(
                    saved = savedSettings,
                    repo = freezeRepo,
                    arbiter = freezeArbiter
                )
                Spacer(modifier = Modifier.height(4.dp))

                // ---------------- 连接状态（任务 05） ----------------
                // 放在最上面：打开 App 第一眼就能看到「在线 · 电脑名」
                ConnectionStatusCard()
                Spacer(modifier = Modifier.height(4.dp))

                // ---------------- 开机（任务 06） ----------------
                // 紧跟在连接状态下面：出门前先看一眼电脑在不在线，再点「开机」
                WakeCard(saved = savedSettings)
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
                    note = stringResource(R.string.app_version_note)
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
     * 「桌面 / 桌搭模式」卡片（任务 07）。
     *
     * 界面只做四件事：
     * 1. 读 `FreezeArbiter` 的三个 StateFlow（auto / manual / shouldFreeze）并显示；
     * 2. 把按钮点击翻译成「改策略 + 调仲裁器」；
     * 3. 把逐包结果原样列出来（成功/失败 + 原因），失败绝不静默；
     * 4. 把保护名单画成灰色、Checkbox 禁用，从交互上就选不中。
     *
     * 所有 root 命令都在 `PackageRepo` → `RootShell` 里，界面不拼任何命令字符串。
     * 「全部解冻（应急）」按钮永远 `enabled=true`：即使别的动作正在跑，点它也会取消当前任务、
     * 立刻执行无条件解冻。
     */
    @Composable
    private fun FreezeCard(
        saved: AppSettings,
        repo: PackageRepo,
        arbiter: FreezeArbiter
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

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
        var results by remember { mutableStateOf<List<FreezeUiResult>>(emptyList()) }
        var statusLine by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var actionJob by remember { mutableStateOf<Job?>(null) }

        // 同一时刻只允许一个冻结/解冻动作；应急按钮会取消旧动作后重新排队
        val actionMutex = remember { Mutex() }
        val actionGeneration = remember { AtomicInteger(0) }

        val extraValid = extraPkg.trim().let { it.isNotEmpty() && repo.isValidPackageName(it) }
        fun labelOf(pkg: String): String = labels[pkg] ?: pkg

        /**
         * 启动一个动作。
         *
         * @param cancelCurrent true 时先取消正在跑的动作（只给「全部解冻（应急）」用）
         */
        fun startAction(cancelCurrent: Boolean, block: suspend () -> Unit) {
            if (busy && !cancelCurrent) return
            if (cancelCurrent) actionJob?.cancel()

            val generation = actionGeneration.incrementAndGet()
            busy = true
            val newJob = scope.launch {
                try {
                    // 串行化：旧动作清理 su 会话时，新动作在这里等，不会两条链路同时发命令
                    actionMutex.withLock { block() }
                } catch (e: CancellationException) {
                    // 被应急按钮取消：把取消继续抛给协程框架，不显示成失败
                    throw e
                } catch (e: Exception) {
                    statusLine = context.getString(
                        R.string.freeze_status_unexpected,
                        e.message ?: e.javaClass.simpleName
                    )
                } finally {
                    // 只有「当前这一代」动作能清掉 busy；旧动作晚到的 finally 不能覆盖新动作
                    if (actionGeneration.get() == generation) busy = false
                }
            }
            actionJob = newJob
        }

        fun freezeUi(result: PackageResult): FreezeUiResult = FreezeUiResult(
            label = labelOf(result.pkg),
            success = result.success,
            detail = result.reason,
            isLaunch = false,
            launchMethod = null
        )

        fun launchUi(result: LaunchResult): FreezeUiResult = FreezeUiResult(
            label = labelOf(result.pkg),
            success = result.success,
            detail = result.reason,
            isLaunch = true,
            launchMethod = result.method
        )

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
                        startAction(cancelCurrent = true) {
                            val extra = extraIfValid()
                            val all = (deskPkgs + protectedPkgs + listOfNotNull(extra)).distinct()
                            statusLine = null
                            // 应急解冻不经过「目标是否变化」的幂等判断，只要真实挂着就解
                            val outcome: FreezeOutcome = arbiter.emergencyUnsuspend(all)
                            results = outcome.results.map(::freezeUi)
                            statusLine = outcome.message
                        }
                    },
                    // 任何时候都可点：不随 busy 变灰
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
                if (busy) {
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
                    Button(
                        onClick = {
                            startAction(cancelCurrent = false) {
                                val extra = extraIfValid()
                                val pkgs = (
                                    selected.filterNot { it in protectedPkgs } +
                                        listOfNotNull(extra)
                                    ).distinct()

                                if (pkgs.isEmpty()) {
                                    statusLine = context.getString(R.string.freeze_status_no_selection)
                                } else {
                                    statusLine = null
                                    // 顺序按任务书：先 manual=true，再 suspend 全部
                                    arbiter.setManual(true)
                                    val outcome = arbiter.apply(pkgs)
                                    results = outcome.results.map(::freezeUi)
                                    statusLine = outcome.message
                                }
                            }
                        },
                        enabled = !busy
                    ) {
                        Text(text = stringResource(R.string.freeze_desktop_mode))
                    }

                    Button(
                        onClick = {
                            startAction(cancelCurrent = false) {
                                val extra = extraIfValid()
                                val unfreezePkgs = (deskPkgs + listOfNotNull(extra)).distinct()

                                statusLine = context.getString(R.string.freeze_status_unfreezing)
                                // 先只解冻。仍然活着的悬浮窗服务（例如 Live2DWindowService）
                                // 会在解冻后自己把窗口加回来，不需要也不应该再打开它的软件界面。
                                val outcome = arbiter.ensureUnsuspended(unfreezePkgs)
                                results = outcome.results.map(::freezeUi)

                                statusLine = context.getString(R.string.freeze_status_waiting_launch)
                                // 延迟常量全工程唯一来源：Protocol.FREEZE_CMD_DELAY（PLAN.md §6.3）
                                delay(Protocol.FREEZE_CMD_DELAY)

                                val foreground = saved.deskSetup.foregroundApp?.trim().orEmpty()
                                val backgrounds = saved.deskSetup.backgroundApps
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() && it != foreground }
                                    .distinct()

                                // 关键：解冻后先查后台应用有没有「已经可见的悬浮窗」。
                                // 有 → 只解冻，不再 am start，避免软件界面顶到前台；
                                // 没有（手机重启后的冷启动 / 进程被杀）→ 才启动兜底。
                                val overlayVisible = if (backgrounds.isEmpty()) {
                                    emptyMap()
                                } else {
                                    repo.queryOverlayVisible(backgrounds)
                                }
                                val restored = backgrounds.filter { overlayVisible[it] == true }
                                val needLaunch = backgrounds.filter { overlayVisible[it] != true }

                                val launchResults = mutableListOf<LaunchResult>()
                                // 冷启动的后台先启动（这时它的软件界面可能会短暂出现）
                                needLaunch.forEach { pkg ->
                                    launchResults += repo.launch(pkg)
                                }
                                // 给冷启动的后台服务 1 秒把悬浮窗挂上，再启动前台
                                if (needLaunch.isNotEmpty()) {
                                    delay(Protocol.FREEZE_CMD_DELAY)
                                }
                                // 前台最后启动：无论后台是「已恢复」还是「刚启动」，
                                // 最终任务栈顶都是翻页时钟，Live2D 只以悬浮窗形式留在上层。
                                if (foreground.isNotEmpty()) {
                                    launchResults += repo.launch(foreground)
                                }

                                // 最后才把 manual 清零（与任务书的事件顺序一致）
                                arbiter.setManual(false)

                                val rows = mutableListOf<FreezeUiResult>()
                                rows += outcome.results.map(::freezeUi)
                                // 后台逐包结果：已恢复的明确写「跳过启动」；冷启动的写真实启动结果
                                backgrounds.forEach { pkg ->
                                    val launched = launchResults.firstOrNull { it.pkg == pkg }
                                    if (launched != null) {
                                        rows += launchUi(launched)
                                    } else {
                                        rows += FreezeUiResult(
                                            label = labelOf(pkg),
                                            success = true,
                                            detail = "解冻后悬浮窗已自动恢复，未重复打开软件界面",
                                            isLaunch = true,
                                            launchMethod = null
                                        )
                                    }
                                }
                                // 前台结果放最后，和实际启动顺序一致
                                if (foreground.isNotEmpty()) {
                                    launchResults.firstOrNull { it.pkg == foreground }?.let {
                                        rows += launchUi(it)
                                    }
                                }
                                results = rows

                                val launchFailures = launchResults.count { !it.success }
                                statusLine = when {
                                    foreground.isEmpty() && backgrounds.isEmpty() ->
                                        context.getString(R.string.freeze_status_desk_empty)

                                    launchFailures > 0 -> context.getString(
                                        R.string.freeze_status_desk_partial,
                                        launchFailures
                                    )

                                    foreground.isEmpty() -> context.getString(
                                        R.string.freeze_status_desk_no_foreground,
                                        restored.size,
                                        needLaunch.size
                                    )

                                    else -> context.getString(
                                        R.string.freeze_status_desk_summary,
                                        restored.size,
                                        needLaunch.size
                                    )
                                }
                            }
                        },
                        enabled = !busy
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
                statusLine?.let { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF475467)
                    )
                }
                if (results.isEmpty()) {
                    Text(
                        text = stringResource(R.string.freeze_result_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                results.forEach { result ->
                    FreezeResultRow(result)
                }
            }
        }
    }

    /**
     * 一行逐包结果：`<应用名>：成功 / 失败（原因）`。
     *
     * 启动结果也用同一套格式：`<应用名>：启动成功（第一级 …）/ 启动失败（原因）`；
     * 后台悬浮窗已自动恢复时显示 `<应用名>：跳过启动（…）`，不再打开软件界面。
     */
    @Composable
    private fun FreezeResultRow(result: FreezeUiResult) {
        val text = when {
            // 后台应用解冻后悬浮窗已经回来了：没有启动界面，属于成功的一种
            result.isLaunch && result.success && result.launchMethod == null ->
                stringResource(
                    R.string.freeze_launch_skipped,
                    result.label,
                    result.detail ?: "悬浮窗已恢复"
                )

            result.isLaunch && result.success -> {
                val method = when (result.launchMethod) {
                    LaunchMethod.RESOLVE_ACTIVITY ->
                        stringResource(R.string.freeze_launch_method_resolve)

                    LaunchMethod.MONKEY ->
                        stringResource(R.string.freeze_launch_method_monkey)

                    null -> ""
                }
                stringResource(R.string.freeze_launch_success, result.label, method)
            }

            result.isLaunch -> stringResource(
                R.string.freeze_launch_failed,
                result.label,
                result.detail ?: "未知原因"
            )

            result.success && !result.detail.isNullOrBlank() -> stringResource(
                R.string.freeze_result_success_reason,
                result.label,
                result.detail
            )

            result.success -> stringResource(R.string.freeze_result_success, result.label)

            else -> stringResource(
                R.string.freeze_result_failed_reason,
                result.label,
                result.detail ?: "未知原因"
            )
        }

        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (result.success) Color(0xFF166534) else Color(0xFFB42318)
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
     * 「开机」卡片（任务 06 第 4 条）：一个按钮 + 一段状态文字 + 超时后的「重试」。
     *
     * 界面这边什么都不做，只做两件事：
     * 1. 订阅 [WakeController.instance] 的状态流，按状态决定按钮能不能点、文字写什么；
     * 2. 点击时把「当前已保存的配置」交给 controller，由它在 IO 线程里发包、轮询。
     *
     * 所以这里**没有**任何 socket、协程计时或重试逻辑 —— 60 秒的上限、2 秒的间隔都在
     * `PortProbe` 里，界面刷新不会影响它们。
     */
    @Composable
    private fun WakeCard(saved: AppSettings) {
        val controller = WakeController.instance
        val state by controller.state.collectAsState()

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
                        onClick = { controller.wake(saved) },
                        // 等待期间禁用：连点也只会被 controller 再挡一次，不会发出一堆包
                        enabled = state.canClickWake
                    ) {
                        Text(text = stringResource(R.string.wake_button))
                    }

                    // 60 秒不通才出现「重试」；其他时候不占位置
                    if (state is WakeState.Timeout) {
                        TextButton(onClick = { controller.wake(saved) }) {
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
        note: String?
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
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

        /** 一秒钟的毫秒数，只用于把「最后活跃」换算成秒。 */
        private const val ONE_SECOND_MS = 1_000L

        /** 一分钟的毫秒数，超过一分钟后改用「N 分钟前」。 */
        private const val ONE_MINUTE_MS = 60_000L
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

/**
 * 界面上的一行逐包结果。
 *
 * `isLaunch=true` 时 `launchMethod` 表示走通的 F-02 级别；启动失败时它为 null，
 * 原因在 [detail] 里。冻结/解冻结果则看 [detail]（例如「已是挂起状态」）。
 */
private data class FreezeUiResult(
    val label: String,
    val success: Boolean,
    val detail: String?,
    val isLaunch: Boolean,
    val launchMethod: LaunchMethod?
)
