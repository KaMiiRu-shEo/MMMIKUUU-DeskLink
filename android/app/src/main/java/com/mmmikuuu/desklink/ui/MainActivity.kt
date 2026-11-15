package com.mmmikuuu.desklink.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.BuildConfig
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.core.LaunchMethod
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.mode.ModeState
import com.mmmikuuu.desklink.mode.ModeStep
import com.mmmikuuu.desklink.mode.ModeStepKind
import com.mmmikuuu.desklink.mode.UiMode
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.overlay.OverlaySelfTest
import com.mmmikuuu.desklink.service.CoreService
import com.mmmikuuu.desklink.service.KeepAlive
import com.mmmikuuu.desklink.ui.panel.ControlContent
import com.mmmikuuu.desklink.ui.theme.DEFAULT_THEME_MODE
import com.mmmikuuu.desklink.ui.theme.DeskLinkTheme
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 主界面（任务书 §11.1，任务 11）。
 *
 * 这个页面只做三件事：
 * 1. 把任务 10 的 [ControlContent]（compact = false）摆进来 —— 悬浮面板与主面板永远是同一份内容，
 *    这里**没有**第二套状态/按钮布局；
 * 2. 补两块「只有主界面才有」的内容：红色的「全部解冻（应急）」安全绳 + 底部设置/日志入口；
 * 3. 按方向选择排版：竖屏一条 [Column]，横屏 [Row] 左右分栏，两边各自可滚动。
 *
 * 数据来源（硬性要求 2）：
 * - 电脑四态只读 [PcStateProvider.state] 与 [PcStateProvider.pcName]；
 * - 界面模式与逐包结果只读 [ModeController.state]；
 * - 动作只走 [ModeController.dispatch]（安全绳例外：它必须能打断当前动作，见
 *   [ModeController.emergencyUnsuspend]）。
 *
 * 界面里不拼任何 su / pm / am 命令，也不自己判断「该不该冻结」——那些都在状态机与冻结仲裁器里。
 */
class MainActivity : ComponentActivity() {

    /**
     * 保活提示条的刷新计数器（任务 15）。
     *
     * 从设置页 / 系统页面返回时 onResume 会 +1，提示条据此重新读一次「有没有加白名单」，
     * 用户加完回来那条提示会自动消失，不需要重启 App。
     */
    private val keepAliveTick = mutableIntStateOf(0)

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
            // 任务 18：主面板套上全应用唯一的主题外壳（方向 A「深夜霓虹」，默认深色）。
            // ThemeMode 的数据字段到任务 21 才加进 AppSettings，这里先读常量，
            // 之后只要把 DEFAULT_THEME_MODE 换成设置里的值，这一行不用再动。
            DeskLinkTheme(mode = DEFAULT_THEME_MODE) {
                MainPanelScreen()
            }
        }
    }

    /**
     * 面板可见 → 允许 /status 轮询（任务 05：只在面板可见或 WOL 等待时轮询）。
     *
     * [PcStateProvider.setPanelVisible] 只是往指令队列里丢一条消息，
     * 真正的网络请求在 IO 线程上，主线程不会碰网络。
     */
    override fun onStart() {
        super.onStart()
        Log.i(TAG, "主面板可见 → 开启 /status 轮询")
        PcStateProvider.setPanelVisible(true)
    }

    /** 面板不可见 → 轮询立刻停（内部取消 HTTP 调用，1 秒内停住）。 */
    override fun onStop() {
        Log.i(TAG, "主面板不可见 → 停止 /status 轮询")
        PcStateProvider.setPanelVisible(false)
        super.onStop()
    }

    /**
     * 记录「主界面是不是真的在前台」。任务 08 的 [com.mmmikuuu.desklink.service.PanelLauncher]
     * 靠这个进程内标志判断「后台启动 Activity 有没有被系统静默拦掉」（F-04）。
     */
    override fun onResume() {
        super.onResume()
        isForeground = true
        // 每次回到主面板都重新读一次保活状态（任务 15：主面板只加这一条提示条）
        keepAliveTick.intValue = keepAliveTick.intValue + 1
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
     * 从控制台进入某个模式：先投事件，再把本任务从「最近任务」里移除。
     *
     * 为什么移除：控制台只是起点，进入桌面/桌搭之后用户不该再把它当成一个还可以「返回」的页面；
     * 留在最近任务里既容易误触（一划又回到面板），也会和桌搭模式抢前台。
     * 前台服务、悬浮小条、状态机都不依赖这个 Activity，`finishAndRemoveTask()` 不会影响它们。
     */
    private fun leaveConsole(
        modeController: ModeController,
        event: ModeEvent,
        why: String
    ) {
        modeController.dispatch(event)
        Log.i(TAG, "$why → 已投递 ${event.name}，控制台退出并从最近任务移除")
        finishAndRemoveTask()
    }

    // ------------------------------------------------------------------
    // 页面骨架
    // ------------------------------------------------------------------

    /**
     * 主面板主体：只订阅 StateFlow，把数据与「点击后做什么」交给下面两个排版函数。
     *
     * 方向判断用 [BoxWithConstraints] 的实际宽高，而不是 Configuration.orientation：
     * 分屏、折叠屏、强制旋转时，实际可用区域才是排版的依据。
     */
    @Composable
    private fun MainPanelScreen() {
        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()

        // 四态与电脑名：全工程唯一来源
        val pcState by PcStateProvider.state.collectAsState()
        val pcName by PcStateProvider.pcName.collectAsState()

        // 状态机：全进程唯一（ModeController.get 内部保证）。这里只读，不写
        val modeController = remember(context) { ModeController.get(context) }
        val modeState by modeController.state.collectAsState()

        // 任务 09 的隐藏手势：debug 构建连点底部版本号 5 次，跑悬浮窗泄漏自检
        var versionTapCount by remember { mutableIntStateOf(0) }
        var lastVersionTapAt by remember { mutableLongStateOf(0L) }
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

        val actions = MainPanelActions(
            // 按钮只把「用户点了什么」翻译成事件，真正的动作用状态机串行执行。
            // 顺序固定：先弹过渡页（它要记下「点击前」的唤醒会话号），再投 WakeClicked。
            // 反过来的话，唤醒可能在过渡页订阅之前就跑完，页面会停在等待态。
            onWake = {
                coroutineScope.launch {
                    // 冷启动时配置可能还在从磁盘读：先等它加载完，否则 showForWake 读到的
                    // 还是全默认值（没地址 / 没图），过渡页会被误判成「配置不全」而不显示。
                    val store = SettingsStore.get(context)
                    if (!store.hasLoadedFromDisk) {
                        store.load()
                    }
                    TransitionOverlay.showForWake(context)
                    modeController.dispatch(ModeEvent.WakeClicked)
                }
            },
            // 控制台是三种状态的起点：两个模式各给一个明确的按钮，不再用含糊的切换键
            onEnterDesktop = {
                leaveConsole(modeController, ModeEvent.EnterDesktop, "点「进入桌面模式」")
            },
            onEnterDesk = {
                leaveConsole(modeController, ModeEvent.EnterDesk, "点「进入桌搭模式」")
            },
            // 任务 12：设置页 / 日志页已经是真页面，这里直接跳转（占位提示已删除）
            onOpenSettings = {
                startActivity(Intent(context, SettingsActivity::class.java))
            },
            onOpenLogs = {
                startActivity(Intent(context, LogActivity::class.java))
            },
            // 安全绳：不排队，先打断当前动作，再清 auto/manual 并无条件解冻
            onEmergency = { modeController.emergencyUnsuspend() },
            onVersionTap = onVersionTap
        )

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = PAGE_BACKGROUND
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val landscape = mainPanelOrientation(maxWidth.value, maxHeight.value) ==
                    MainPanelOrientation.LANDSCAPE
                if (landscape) {
                    LandscapePanel(
                        pcState = pcState,
                        pcName = pcName,
                        modeState = modeState,
                        actions = actions,
                        keepAliveTick = keepAliveTick.intValue
                    )
                } else {
                    PortraitPanel(
                        pcState = pcState,
                        pcName = pcName,
                        modeState = modeState,
                        actions = actions,
                        keepAliveTick = keepAliveTick.intValue
                    )
                }
            }
        }
    }

    /**
     * 竖屏：一条 [Column] 从上到下 —— 状态区 → 操作区 → 应急区 → 底部入口，整页可滚动。
     *
     * [ControlContent] 把「状态 + 开机 + 桌面/桌搭切换 + 设置」画在一块深色卡片里，
     * 所以这里的阅读顺序就是任务要求的「状态区 → 操作区」。
     */
    @Composable
    private fun PortraitPanel(
        pcState: PcState,
        pcName: String,
        modeState: ModeState,
        actions: MainPanelActions,
        keepAliveTick: Int
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // 左右只留 8dp：5 寸机（360dp 宽）上，ControlContent 里两个并排按钮本身
                // 已经吃掉 18dp 内边距，外面再留 14dp 会把「桌面 / 桌搭切换」挤成两行。
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 任务 15：白名单没加时，把原因摆在第一屏（读完状态为「已加入」就整条消失）
            KeepAliveBanner(tick = keepAliveTick, onOpenSettings = actions.onOpenSettings)
            ConnectionErrorBanner(state = pcState)
            ControlPanel(pcState = pcState, pcName = pcName, actions = actions)
            EmergencyCard(modeState = modeState, onEmergency = actions.onEmergency)
            BottomEntries(actions = actions)
            VersionFooter(onVersionTap = actions.onVersionTap)
        }
    }

    /**
     * 横屏：左右分栏。
     *
     * 左侧放状态 + 操作（[ControlContent]），右侧放应急 + 入口。
     * 左侧给 1.5 份宽度、右侧 1 份：左边有两个并排按钮，宽度不够时中文会被挤成两行。
     * 两列各自 verticalScroll，高度不够时在各自列里滚动，不会互相挤压。
     */
    @Composable
    private fun LandscapePanel(
        pcState: PcState,
        pcName: String,
        modeState: ModeState,
        actions: MainPanelActions,
        keepAliveTick: Int
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.5f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ControlPanel(pcState = pcState, pcName = pcName, actions = actions)
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 横屏可用高度只有 ~350dp，ControlContent 已经占掉 ~300dp。
                // 错误原因放到右侧这一列：左侧不会因为多一行而被挤出屏幕，
                // 右侧本来就有富余高度，四态文字仍然只在 ControlContent 里出现一次。
                KeepAliveBanner(tick = keepAliveTick, onOpenSettings = actions.onOpenSettings)
                ConnectionErrorBanner(state = pcState)
                EmergencyCard(modeState = modeState, onEmergency = actions.onEmergency)
                BottomEntries(actions = actions)
                VersionFooter(onVersionTap = actions.onVersionTap)
            }
        }
    }

    // ------------------------------------------------------------------
    // 共用小块
    // ------------------------------------------------------------------

    /**
     * 任务 10 的内容组件，主面板传 compact = false。
     *
     * 外面只加一层不透明的深色底：ControlContent 自己的背景是 0.75 不透明度的黑色，
     * 直接放在浅色页面上会透成灰。这一层不复制任何布局，只是给它一个「黑色底」。
     */
    @Composable
    private fun ControlPanel(
        pcState: PcState,
        pcName: String,
        actions: MainPanelActions
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = CONTROL_CONTENT_BASE
        ) {
            ControlContent(
                state = pcState,
                pcName = pcName,
                onWake = actions.onWake,
                compact = false,
                onEnterDesktop = actions.onEnterDesktop,
                onEnterDesk = actions.onEnterDesk
            )
        }
    }

    /**
     * 保活提示条（任务 15：主面板**只**加这一条，不改别的布局）。
     *
     * 只有在「电池优化白名单没加」时出现。为什么主面板也要提示：白名单没加时，
     * 灭屏久了系统可能把后台冻结，用户回来看到「离线」会以为是电脑没开；
     * 这一条把真正的原因摆在第一屏，点「去设置」直达设置页的「保活（四道门）」。
     *
     * 状态读的是 PowerManager 的官方判断，不猜；读失败（null）时不打扰用户。
     */
    @Composable
    private fun KeepAliveBanner(tick: Int, onOpenSettings: () -> Unit) {
        val context = LocalContext.current
        var whitelisted by remember { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(tick) {
            // 读系统状态放 IO：主面板首帧不掉帧
            whitelisted = withContext(Dispatchers.IO) { KeepAlive.isBatteryWhitelisted(context) }
        }
        // null = 还在读；true = 已加入：两种情况都不显示
        if (whitelisted != false) return

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = KEEP_ALIVE_BACKGROUND,
            border = BorderStroke(1.dp, KEEP_ALIVE_BORDER)
        ) {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = KeepAlive.TEXT_MAIN_BANNER,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = KEEP_ALIVE_TEXT
                )
                TextButton(onClick = onOpenSettings) {
                    Text(text = "去设置", fontSize = 14.sp, color = KEEP_ALIVE_TEXT)
                }
            }
        }
    }

    /**
     * 「错误」状态下的一行原因（任务要求：错误时下面一行给原因）。
     *
     * 为什么放在 ControlContent 上面而不是里面：ControlContent 的签名里没有「原因」这个入参，
     * 而本任务的硬性要求是**不许改它的内部实现**。所以原因做成状态区上面的一条独立横幅，
     * 四态文字仍然只有 ControlContent 那一份（共用 connection_state_* 文案），不复制状态布局。
     */
    @Composable
    private fun ConnectionErrorBanner(state: PcState) {
        val error = state as? PcState.Error ?: return
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = ERROR_BACKGROUND,
            border = BorderStroke(1.dp, ERROR_BORDER)
        ) {
            Text(
                text = stringResource(R.string.main_error_reason, connectionReason(error.reason)),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = ERROR_TEXT
            )
        }
    }

    /**
     * 应急区：红色「全部解冻（应急）」+ 当前模式 + 逐包结果。
     *
     * 这是整个 App 的安全绳，规矩（台账第 32 / 49 条）：
     * - **任何状态都可点**：不随 busy 变灰，正在冻结时也能点；
     * - 点了就调 [ModeController.emergencyUnsuspend]，它先打断当前动作、清掉 auto/manual，
     *   再无条件解冻；界面这里不做任何判断。
     */
    @Composable
    private fun EmergencyCard(modeState: ModeState, onEmergency: () -> Unit) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = EMERGENCY_BACKGROUND),
            border = BorderStroke(1.dp, EMERGENCY_BORDER)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.main_emergency_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = EMERGENCY_TEXT
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.main_emergency_mode, uiModeLabel(modeState.uiMode)),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MUTED_TEXT,
                        textAlign = TextAlign.End
                    )
                }

                Button(
                    onClick = onEmergency,
                    // 硬性要求：任何状态都可点，包括状态机 busy 的时候
                    enabled = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EMERGENCY_BUTTON,
                        // 字色跟着错误填充走：深色下深字配亮红、浅色下白字配深红，两边都 ≥6.4:1
                        contentColor = LocalTokens.current.onDanger
                    )
                ) {
                    Text(
                        text = stringResource(R.string.freeze_emergency),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = stringResource(R.string.main_emergency_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = EMERGENCY_TEXT
                )

                // 结果区：第一次打开时还没有操作，就整块不显示，避免白白占掉一屏高度
                if (modeState.busy || modeState.steps.isNotEmpty() || modeState.lastEvent != null) {
                    Text(
                        text = stringResource(
                            if (isEmergencyResult(modeState.lastEvent)) {
                                R.string.main_result_title_emergency
                            } else {
                                R.string.main_result_title_last
                            }
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MUTED_TEXT
                    )

                    if (modeState.busy) {
                        Text(
                            text = stringResource(R.string.main_emergency_running),
                            style = MaterialTheme.typography.bodySmall,
                            color = EMERGENCY_TEXT
                        )
                    } else {
                        modeState.message?.let { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MUTED_TEXT
                            )
                        }
                        if (modeState.steps.isEmpty()) {
                            Text(
                                text = stringResource(R.string.main_result_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MUTED_TEXT
                            )
                        } else {
                            modeState.steps.forEach { step ->
                                ModeStepRow(step = step)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 一行逐包结果：包名 + 成功 / 失败（原因）。
     *
     * 数据来自 [ModeState.steps]，由状态机产出；界面只负责翻译成中文，不判断成功与否。
     * 这里显示包名而不是应用名：查应用名要访问 PackageManager，放在 Compose 里会变成主线程磁盘读，
     * 正好踩到本任务要守的 StrictMode 红线。
     */
    @Composable
    private fun ModeStepRow(step: ModeStep) {
        val detail = step.detail ?: stringResource(R.string.main_result_no_detail)
        val method = when (step.method) {
            LaunchMethod.RESOLVE_ACTIVITY -> stringResource(R.string.freeze_launch_method_resolve)
            LaunchMethod.MONKEY -> stringResource(R.string.freeze_launch_method_monkey)
            null -> ""
        }
        val text = when (step.kind) {
            ModeStepKind.SKIP_LAUNCH ->
                stringResource(R.string.freeze_launch_skipped, step.pkg, detail)

            ModeStepKind.LAUNCH -> if (step.success) {
                stringResource(R.string.freeze_launch_success, step.pkg, method)
            } else {
                stringResource(R.string.freeze_launch_failed, step.pkg, detail)
            }

            ModeStepKind.UNFREEZE, ModeStepKind.SUSPEND -> when {
                step.success && !step.detail.isNullOrBlank() ->
                    stringResource(R.string.freeze_result_success_reason, step.pkg, step.detail)

                step.success -> stringResource(R.string.freeze_result_success, step.pkg)
                else -> stringResource(R.string.freeze_result_failed_reason, step.pkg, detail)
            }
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "•",
                style = MaterialTheme.typography.bodySmall,
                color = if (step.success) SUCCESS_TEXT else ERROR_TEXT
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = text,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = if (step.success) SUCCESS_TEXT else ERROR_TEXT
            )
        }
    }

    /** 底部入口：设置 / 日志。两个都是任务 12 的事，这里只给中文占位提示。 */
    @Composable
    private fun BottomEntries(actions: MainPanelActions) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = actions.onOpenSettings,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
            ) {
                Text(
                    text = stringResource(R.string.control_settings),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            OutlinedButton(
                onClick = actions.onOpenLogs,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
            ) {
                Text(
                    text = stringResource(R.string.main_entry_logs),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }

    /**
     * 底部版本号。
     *
     * 版本取自 [BuildConfig.VERSION_NAME]（编译期常量），不走 PackageManager，
     * 所以不会在组合阶段产生磁盘读；debug 构建里它还保留任务 09 的「连点 5 次」隐藏手势。
     */
    @Composable
    private fun VersionFooter(onVersionTap: (() -> Unit)?) {
        val tap = onVersionTap
        Text(
            text = stringResource(R.string.main_version_footer, BuildConfig.VERSION_NAME),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (tap != null) Modifier.clickable { tap() } else Modifier)
                .padding(vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }

    // ------------------------------------------------------------------
    // 文案映射（全部在 strings.xml）
    // ------------------------------------------------------------------

    /** 三种界面模式的中文名；模式值只读，不在这里修改。 */
    @Composable
    private fun uiModeLabel(mode: UiMode): String = when (mode) {
        UiMode.PANEL -> stringResource(R.string.mode_panel)
        UiMode.DESK -> stringResource(R.string.mode_desk)
        UiMode.DESKTOP -> stringResource(R.string.mode_desktop)
    }

    /**
     * 错误原因的一句话说明。
     *
     * 只给「是什么原因」，不写长排错步骤：它要放在状态下面当一行，长句会把横屏的面板挤到滚动区外面。
     * 详细的四类排错文案仍在 connection_hint_*，任务 12 的设置页 / 日志页会用到。
     */
    @Composable
    private fun connectionReason(reason: LinkError): String = when (reason) {
        LinkError.ConfigMissing -> stringResource(R.string.main_reason_config_missing)
        LinkError.TokenInvalid -> stringResource(R.string.main_reason_token_invalid)
        LinkError.HostUnreachable -> stringResource(R.string.main_reason_host_unreachable)
        LinkError.AgentDown -> stringResource(R.string.main_reason_agent_down)
        LinkError.Unknown -> stringResource(R.string.main_reason_unknown)
    }

    companion object {
        /** 日志 tag，排查时 adb logcat -s MainActivity。 */
        private const val TAG = "MainActivity"

        /**
         * 主界面当前是不是真的在前台（任务 08：判断后台启动 Activity 有没有被拦）。
         *
         * onResume 置 true、onPause 置 false。只给 [com.mmmikuuu.desklink.service.PanelLauncher]
         * 读，界面自己不读它做任何业务判断。
         */
        @Volatile
        var isForeground: Boolean = false
            private set

        /** 任务 09 隐藏手势：连点版本号多少次触发悬浮窗泄漏自检。 */
        private const val VERSION_TAP_TARGET = 5

        /** 任务 09 隐藏手势：两次点击的最大间隔（毫秒），超过就重新计数。 */
        private const val VERSION_TAP_WINDOW_MS = 3_000L
    }
}

/**
 * 主面板上的点击回调集合。
 *
 * 单独打包是为了让竖屏 / 横屏两个排版函数用同一份回调，不会一边改了另一边忘改。
 * [onVersionTap] 为 null 表示 release 构建，版本号不可点。
 */
private data class MainPanelActions(
    val onWake: () -> Unit,
    val onEnterDesktop: () -> Unit,
    val onEnterDesk: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenLogs: () -> Unit,
    val onEmergency: () -> Unit,
    val onVersionTap: (() -> Unit)?
)

/*
 * 主面板的颜色常量（任务 18 起）：全部改成令牌引用，深/浅两套各自取自己的值。
 *
 * 写法说明：这些是 @Composable 属性的 getter，取值发生在组合期间，
 * 所以同一份代码在深色下取 Tokens.Dark、在浅色下取 Tokens.Light，不需要传参。
 * 常量名保持不变，调用点（下面 300 多行）一个都没改 —— 布局与文案零改动。
 */

/** 页面底色：主文压上去 深 18.08:1 / 浅 15.64:1。 */
private val PAGE_BACKGROUND: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.page

/**
 * 控制面板的不透明底色：令牌 Tokens.Panel.opaqueBackground #0E1119。
 *
 * ControlContent 自己画的是 75% 不透明的面板底；放在浅色页面上会透成灰。
 * 这里垫一层同色相的不透明底，最终观感就与悬浮面板里那块一致，
 * 也让「同一份内容」在主面板与悬浮面板上永远是同一个颜色。
 */
private val CONTROL_CONTENT_BASE: Color
    @Composable
    @ReadOnlyComposable
    get() = Tokens.Panel.opaqueBackground

/**
 * 应急卡：底用「面」，边 / 字 / 按钮用错误色。
 *
 * 为什么底不用 dangerSoft 而用 surface：结果列表里要同时出现成功色与错误色的小字，
 * 而浅色下成功色压在 dangerSoft 上只有 4.16:1（低于正文 4.5），压在面上是 4.80:1。
 * 红身份由红边 + 红标题 + 红按钮承担，观感仍是「应急」。
 */
private val EMERGENCY_BACKGROUND: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.surface

/** 应急卡边线：错误色，深 6.89:1 / 浅 6.29:1（对各自的面对比度）。 */
private val EMERGENCY_BORDER: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.danger

/** 应急按钮底：错误色的填充（深色下是亮红、浅色下是深红），字色配 onDanger。 */
private val EMERGENCY_BUTTON: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.danger

/** 应急卡的红字 / 红标题：深 6.89:1 / 浅 6.29:1。 */
private val EMERGENCY_TEXT: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.danger

/** 错误横幅的底 / 边：软底 + 错误色边，错误色压软底 深 6.47:1 / 浅 5.45:1。 */
private val ERROR_BACKGROUND: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.dangerSoft

/** 错误横幅边线。 */
private val ERROR_BORDER: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.danger

/** 保活提示条的琥珀软底 / 边 / 字（任务 15）：它是「提醒」，不是「报错」，所以不用红色。 */
private val KEEP_ALIVE_BACKGROUND: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.warningSoft

/** 保活提示条边线：警告色压软底 深 9.47:1 / 浅 6.37:1。 */
private val KEEP_ALIVE_BORDER: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.warning

/** 保活提示条文字：警告色，对页面底 深 11.76:1 / 浅 6.25:1。 */
private val KEEP_ALIVE_TEXT: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.warning

/**
 * 成功绿、失败红、次要灰。
 *
 * 逐包结果列表在应急卡里，压在「面」上：成功 深 10.64:1 / 浅 4.80:1，错误 深 6.89:1 / 浅 6.29:1。
 */
private val SUCCESS_TEXT: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.success

/** 失败红：与错误语义同一口径。 */
private val ERROR_TEXT: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.danger

/** 次要灰：说明、条数、占位提示。面上 深 9.36:1 / 浅 7.35:1。 */
private val MUTED_TEXT: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.inkSecondary
