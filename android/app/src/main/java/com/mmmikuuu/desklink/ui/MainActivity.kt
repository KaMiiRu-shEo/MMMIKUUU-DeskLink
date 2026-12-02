package com.mmmikuuu.desklink.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.mmmikuuu.desklink.BuildConfig
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.core.LaunchMethod
import com.mmmikuuu.desklink.data.AppearanceConfig
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.ConsoleStopAction
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.mode.ModeState
import com.mmmikuuu.desklink.mode.ModeStep
import com.mmmikuuu.desklink.mode.ModeStepKind
import com.mmmikuuu.desklink.mode.UiMode
import com.mmmikuuu.desklink.mode.consoleStopAction
import com.mmmikuuu.desklink.net.AgoUnit
import com.mmmikuuu.desklink.net.LinkDiagnosis
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.diagnose
import com.mmmikuuu.desklink.net.shouldShowErrorBanner
import com.mmmikuuu.desklink.overlay.OverlaySelfTest
import com.mmmikuuu.desklink.overlay.SidebarOverlay
import com.mmmikuuu.desklink.service.CoreService
import com.mmmikuuu.desklink.service.KeepAlive
import com.mmmikuuu.desklink.ui.icons.BackIcon
import com.mmmikuuu.desklink.ui.icons.EmergencyIcon
import com.mmmikuuu.desklink.ui.icons.LogIcon
import com.mmmikuuu.desklink.ui.icons.SettingsIcon
import com.mmmikuuu.desklink.ui.panel.ControlContent
import com.mmmikuuu.desklink.ui.panel.LocalConnectAction
import com.mmmikuuu.desklink.ui.panel.LocalLastOnlineHint
import com.mmmikuuu.desklink.ui.panel.LocalMoreEntryAction
import com.mmmikuuu.desklink.ui.panel.lastOnlineAgoOf
import com.mmmikuuu.desklink.ui.panel.shouldShowLastOnlineLine
import com.mmmikuuu.desklink.ui.panel.uiModeText
import com.mmmikuuu.desklink.ui.theme.DeskLinkTheme
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.ThemeMode
import com.mmmikuuu.desklink.ui.theme.TitleFont
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * 主界面（任务书 §11.1，任务 11；任务 22 换成新视觉：图标化操作 + 三点抽屉）。
 *
 * 这个页面只做三件事：
 * 1. 把任务 10 的 [ControlContent]（compact = false）摆进来 —— 悬浮面板与主面板永远是同一份内容，
 *    这里**没有**第二套状态/按钮布局；
 * 2. 补两块「只有主界面才有」的内容：右上角的三点菜单（抽屉里放应急 / 设置 / 日志 / Debug）
 *    与底部版本号；
 * 3. 按方向选择排版：竖屏一条 [Column]，横屏 [Row] 左右分栏，两边各自可滚动。
 *
 * 数据来源（硬性要求 2）：
 * - 电脑四态只读 [PcStateProvider.state] 与 [PcStateProvider.pcName]；
 * - 界面模式与逐包结果只读 [ModeController.state]；
 * - 动作只走 [ModeController.dispatch]（安全绳例外：它必须能打断当前动作，见
 *   [ModeController.emergencyUnsuspend]）；
 * - 外观（主题 / 减少动效 / 背景图 / 蒙层）只读 SettingsStore.settings.appearance。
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
     * 「上次在线」相对时间的刷新基准（任务 90A）。
     *
     * 只有状态块那一行需要「多久以前」，所以不必做全局时钟：主面板可见期间每
     * [MINUTE_TICK_MS] 更新一次这个时间戳，组合层据此重算那一行。
     * 面板不可见（onPause）时计时协程立刻取消 —— 后台继续跑就是耗电 bug，
     * 也不许用「每秒 delay(1000)」那种循环（硬性要求 4）。
     */
    private val minuteTick = mutableLongStateOf(System.currentTimeMillis())

    /** 每分钟计时的协程；onPause 取消、onResume 重起，同一时刻最多一个。 */
    private var minuteTickJob: Job? = null

    /** 计时协程的作用域：onDestroy 整体取消，绝不留活过 Activity 的任务。 */
    private val minuteTickScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * 控制台是否已经请求过收尾（任务 90A）。
     *
     * 为什么要这个标记：主面板点按钮会立刻收尾，紧接着「模式离开 PANEL」的状态观察者还会再收到一次，
     * 没有标记就会重复 `finish()`（任务 90JL8 之前是 `finishAndRemoveTask()`）。
     * 它只是去重，不参与任何业务判断。
     */
    @Volatile
    private var consoleFinished = false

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

        // 任务 90JQ：登记「这块主面板还活着」的弱引用（只给 PanelLauncher 做只读查询）。
        // 为什么要登记：PanelLauncher 判断「后台启动有没有被系统拦」必须知道实例还在不在、
        // 有没有在 finish —— 而 isForeground 是 onResume/onPause 维护的，屏幕熄着时它并不可靠。
        // 用弱引用：绝不会因为这张登记表把 Activity 泄漏到进程结束。
        aliveInstance = WeakReference(this)

        // 任务 25A：全面屏适配的第一步 —— 必须在 setContent 之前调用。
        // 它做两件事：① 让窗口内容画到状态栏 / 导航条 / 刘海底下（底色才能真正铺满整屏）；
        // ② 系统栏本身变成透明（否则会是一条灰条，样片里没有这条灰条）。
        // 内容自己再用 statusBarsPadding / navigationBarsPadding / displayCutoutPadding 把
        // 文字与按钮推进安全区 —— 关掉系统默认适配、再手工加内缝，顺序不能反。
        //
        // 系统栏图标的明暗按 **App 主题** 决定（默认深色），不按系统深色开关：
        // 手机上开的是浅色模式时，自动判定会给黑图标，压在近黑的底色上等于看不见。
        val shellDark = isDarkShell(
            themeModeOf(SettingsStore.get(applicationContext).settings.value.appearance.themeMode)
        )
        enableEdgeToEdge(
            statusBarStyle = systemBarStyle(shellDark),
            navigationBarStyle = systemBarStyle(shellDark)
        )

        // 任务 90JL8「退出动画按进入倒放」的关键一步（2026-11-29 真机修正）：
        // 从时钟页点「回到主面板」时，系统播的是一条 **OPEN 转场**（主面板启动），
        // 用主面板自己的 OPEN 规格，**不听**时钟页的 CLOSE 规格 —— 所以只给时钟页设倒放，
        // 会被主面板的默认进场动画整个盖掉（真机看到的"退出动画没生效"就是这个）。
        // 这里反过来：主面板保持不动（0ms），把 180ms「淡出 + 8dp 下滑」交给正在关闭的时钟页，
        // 于是屏幕上只有"时钟页向下退场、主面板就位"。
        // 只在「时钟页还在」时这么设，正常从桌面点图标启动主面板不受影响。
        // 两者取"或"：主面板可能先创建（时钟页还在），也可能后创建（时钟页已经 finish）。
        // 只看 isShowing() 会漏掉后者 —— 真机上 hideClock() 与 Activity 启动都在主线程队列里，
        // 时序不保证（第一次修正在真机日志里连这行日志都没打出来）。
        if (ClockActivity.consumeReturnToPanelRequest() || ClockActivity.isShowing()) {
            applyReturnFromClockTransition()
        }

        // 全应用唯一的前台服务：连接从这里开始，通知权限没给也照常跑
        CoreService.start(this)
        requestNotificationPermissionIfNeeded()

        setContent {
            val context = LocalContext.current
            // 配置只有一份真相：进程内单例（台账第 10 条）
            val store = remember(context) { SettingsStore.get(context.applicationContext) }
            // 冷启动时先把磁盘上的配置读进来；已经读过就绝不再读（会把设置页防抖窗口里的改动冲掉）
            LaunchedEffect(store) {
                if (!store.hasLoadedFromDisk) store.load()
            }
            val settings by store.settings.collectAsState()
            val appearance = settings.appearance

            // 任务 22：主题跟随「外观配置」里的 themeMode；
            // 解析规则（system / light / dark、坏值回落深色）在 ThemeModeLogic.themeModeOf 里，有单测口径。
            val themeMode = themeModeOf(appearance.themeMode)
            DeskLinkTheme(mode = themeMode) {
                // 主题可能在运行中切换（设置页改「主题」、系统深色开关）：系统栏图标要跟着走，
                // 否则浅色主题下白图标压在白底上同样看不见。初始值已经在 onCreate 里设过一次。
                LaunchedEffect(themeMode) {
                    applySystemBarIcons(isDarkShell(themeMode))
                }
                MainPanelScreen(
                    appearance = appearance,
                    lastOnlineAt = settings.lastOnlineAt
                )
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
        // 任务 90C 追加（2026-11-19）：主面板可见时按原规则收 / 留小条；见 SidebarOverlay.onMainPanelVisible
        SidebarOverlay.onMainPanelVisible(this)
    }

    /** 面板不可见 → 轮询立刻停（内部取消 HTTP 调用，1 秒内停住）。 */
    override fun onStop() {
        Log.i(TAG, "主面板不可见 → 停止 /status 轮询")
        // 任务 90JL8（硬性要求 3：退出时钟时**不许**把后台的主面板带出来）：
        // 时钟页一盖住本页，主面板就必须立刻结束自己。
        //
        // 为什么不能在「桌搭动作跑完」才收（那是原有逻辑）：桌搭动作要解冻 + 等 1 秒 + 拉起，
        // 这段时间里本页还活在时钟页下面 —— 用户这时按返回，露出来的就是主面板，
        // 看起来像「退出时钟又跳回了另一个 App」。onStop 发生在时钟页真正盖住本页之后，
        // 此刻 finish() 不会露出系统桌面，也不会再有这个窗口。
        //
        // 任务 90JP（2026-12-02 真机 bug）：**同一段 onStop 也会发生在"回主面板"的两条自动路径上**。
        // ① 电脑关机：状态机先投递 ReturnToConsole（异步入队，模式还是 DESK）再拉起本页；
        // ② 电脑端消失 / 断链：状态机先拉起本页，再收时钟页、最后才落 PANEL。
        // 两条路上屏幕若已熄灭，本页一起来就立刻 onStop —— 旧代码会把「状态机自己拉起、正要留给
        // 用户看到的那块主面板」当成「被时钟页盖住的主面板」收掉，结果只剩系统桌面。
        // 所以这里改用纯函数 [consoleStopAction] 判断：回主面板途中（有限期豁免窗口）只留不收。
        val controller = ModeController.get(this)
        when (
            consoleStopAction(
                uiMode = controller.state.value.uiMode,
                consoleFinished = consoleFinished,
                consoleReturning = controller.isConsoleReturnInProgress()
            )
        ) {
            ConsoleStopAction.FINISH ->
                finishConsole("时钟页已盖住本页（桌搭模式），主面板退出任务，避免退出时钟时被翻出来")

            ConsoleStopAction.CONSOLE_RETURNING ->
                Log.i(
                    TAG,
                    "控制台退场豁免：正在回主面板（关机 / 断链）中，模式仍是桌搭，" +
                        "但这块主面板是状态机自己拉起、要留给用户看到的 → 不结束主面板"
                )

            ConsoleStopAction.ALREADY_FINISHED,
            ConsoleStopAction.NOT_DESK -> Unit
        }
        // 任务 90C 追加（2026-11-19）：主面板被 Home / 其他 App / 进模式顶走后，把入口小条放回来
        SidebarOverlay.onMainPanelHidden(this)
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
        // 任务 90A：面板可见了才开「每分钟重算上次在线」的计时器（不可见时必须停）
        startMinuteTick()
    }

    /** 一旦不可见就置 false：被系统拦掉的启动不会走到这里，所以它能当「是否成功」的判据。 */
    override fun onPause() {
        isForeground = false
        // 任务 90A：面板一不可见就停算相对时间，后台不允许继续跑计时器
        stopMinuteTick()
        super.onPause()
    }

    /** Activity 销毁：把计时协程的作用域整体取消，绝不留活到进程结束的任务。 */
    override fun onDestroy() {
        // 任务 90JQ：这块面板已经销毁 → 注销弱引用（只注销自己，防旧的 onDestroy 把新实例抹掉）
        if (aliveInstance?.get() === this) {
            aliveInstance = null
        }
        minuteTickScope.cancel()
        super.onDestroy()
    }

    /**
     * 启动「每分钟重算上次在线」的计时器（任务 90A）。
     *
     * 只在面板可见（onResume ~ onPause）期间运行；已经在跑就什么也不做。
     * 第一个 tick 立刻把基准设成当前时间，保证刚打开面板时那一行不是旧值。
     */
    private fun startMinuteTick() {
        if (minuteTickJob != null) return
        minuteTick.longValue = System.currentTimeMillis()
        minuteTickJob = minuteTickScope.launch {
            while (isActive) {
                // 60 秒一次：粒度到分钟就够了；**不是**每秒循环（硬性要求 4）
                delay(MINUTE_TICK_MS)
                minuteTick.longValue = System.currentTimeMillis()
            }
        }
        Log.i(TAG, "面板可见：开启「上次在线」每分钟重算（间隔 ${MINUTE_TICK_MS}ms）")
    }

    /** 停止计时器（onPause）：取消协程，下一次 onResume 重新起一个。 */
    private fun stopMinuteTick() {
        minuteTickJob?.cancel()
        minuteTickJob = null
    }

    /**
     * 把每分钟计时器重新对齐到「现在」（任务 90A）。
     *
     * 为什么需要：计时器是 onResume 时起跑的，如果断开发生在两个 tick 之间，
     * 「刚刚 → 1 分钟前」最多要等两个周期才看得见。刚进入离线 / 错误时把计时器
     * 重起一次，下一次重算就正好落在 60 秒后，验收口径「等 1 分钟变 1 分钟前」才对得上。
     * 面板不可见（计时器没在跑）时什么也不做 —— 后台本来就不许算。
     */
    private fun reanchorMinuteTick() {
        if (minuteTickJob == null) return
        stopMinuteTick()
        startMinuteTick()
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
     * App 主题是不是深色（任务 25A：系统栏图标明暗的唯一判据）。
     *
     * 口径与 ui/theme/Design.kt 的 DeskLinkTheme 一致：SYSTEM 交给系统的深色开关，
     * LIGHT / DARK 是写死的模式。这里不读令牌、不读 MaterialTheme —— 它要在 setContent 之前
     * 就能算出答案，那时还没有 Compose 上下文。
     */
    private fun isDarkShell(mode: ThemeMode): Boolean = when (mode) {
        ThemeMode.SYSTEM -> (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }

    /**
     * 系统栏样式：透明栏 + 与底色相配的图标明暗。
     *
     * 深色底 → [SystemBarStyle.dark]（亮图标）；浅色底 → [SystemBarStyle.light]（深图标）。
     * 两个系统栏用同一口径：本页面铺满整屏，状态栏与导航条底下都是页面底色。
     */
    private fun systemBarStyle(dark: Boolean): SystemBarStyle =
        if (dark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        }

    /**
     * 「从时钟页返回主面板」这一条路的转场（任务 90JL8）。
     *
     * 口径：**主面板不动、时钟页倒放**。34+ 用新 API，26–33 退回 `overridePendingTransition`
     * （在那个系统上它同样要"由被启动的一方在 onCreate 里设"才生效）。
     *
     * 为什么时钟页那边也设了 CLOSE：按返回（没有下一个页面）时走的是 CLOSE 转场，
     * 那条路由时钟页自己的 CLOSE 规格负责；这里只管"有主面板接盘"的 OPEN 转场。
     */
    @Suppress("DEPRECATION")
    private fun applyReturnFromClockTransition() {
        val reduceMotion = SettingsStore.get(applicationContext).settings.value.appearance.reduceMotion
        // 主面板必须**淡入**：一上来就不透明会把下面正在"淡出 + 8dp 下滑"的时钟页整个盖住
        // （真机"看不到退出动画"的真因；WM 日志里 opt={t=CUSTOM ...} 证明动画一直在跑）。
        val enter = if (reduceMotion) R.anim.clock_page_none else R.anim.main_panel_fade_in
        val exit = if (reduceMotion) R.anim.clock_page_none else R.anim.clock_page_exit
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, enter, exit)
        } else {
            overridePendingTransition(enter, exit)
        }
        Log.i(
            TAG,
            "从时钟页返回主面板：主面板淡入 180ms + 时钟页倒放 180ms" +
                "（reduceMotion=$reduceMotion，资源 enter=$enter exit=$exit）"
        )
    }

    /**
     * 只改系统栏图标的明暗，不动边到边设置（边到边在 onCreate 里设过一次就不再变）。
     *
     * 主题切到浅色时必须把图标换深色，否则白图标会消失在白底上 —— 这是「全面屏适配」的另一半：
     * 内容让开了内缝，系统栏自己也得看得清。
     */
    private fun applySystemBarIcons(dark: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }

    /**
     * 从控制台进入某个模式：先投事件，再走**唯一**那一处收尾 [finishConsole]。
     *
     * 为什么移除：控制台只是起点，进入桌面/桌搭之后用户不该再把它当成一个还可以「返回」的页面；
     * 留在最近任务里既容易误触（一划又回到面板），也会和桌搭模式抢前台。
     * 前台服务、悬浮小条、状态机都不依赖这个 Activity，关掉它不会影响它们。
     *
     * 任务 90A：这里不再自己调 finishAndRemoveTask()，而是和「悬浮面板进模式」那条路径
     * 共用同一个收尾方法 [finishConsole]（悬浮面板那条由 MainPanelScreen 里的状态观察者触发）。
     */
    private fun leaveConsole(
        modeController: ModeController,
        event: ModeEvent,
        why: String
    ) {
        modeController.dispatch(event)
        Log.i(TAG, "$why → 已投递 ${event.name}")
        // 2026-11-24 使用者反馈：「进入桌搭没必要先进桌面」。
        // 进桌搭时**不能**立刻 finish —— 否则本页面一关，下面就是系统桌面，屏幕上会先闪一下
        // 桌面再被时钟替换掉。这里改成等桌搭动作（解冻 + 启动 + 置顶）跑完，由
        // [MainPanelScreen] 里的状态观察者统一收尾；进桌面模式仍然按下即收尾。
        // 任务 90JL8：收尾改成「只关自己」之后，这里更不需要提前关 —— 时钟页一盖住本页，
        // onStop 里就会立刻 finish()，露出桌面的窗口比原来还短。
        if (event == ModeEvent.EnterDesk) {
            Log.i(TAG, "进桌搭：先不收尾，等时钟页盖住本页后由 onStop 收尾（避免露出桌面）")
            return
        }
        finishConsole("从主面板进模式：${event.name}")
    }

    /**
     * 控制台的**唯一收尾实现**（任务 90A）：记一行日志，然后结束主面板自己。
     *
     * 两个触发点都只调这一个方法，别的任何地方都不许再直接调 finishAndRemoveTask()：
     * 1. **主面板**点「桌面模式 / 桌搭模式」→ [leaveConsole] 投完事件立刻收尾
     *    （按下即离场，不用等冻结跑完）；
     * 2. **悬浮面板**的「桌面 / 桌搭切换」→ 只投事件，由 [MainPanelScreen] 里那条
     *    ModeController.state 观察者在模式真正离开 PANEL 时收尾。
     *
     * 幂等：Activity 已经在 finish 时再调一次不会出事（[consoleFinished] 兜住重复调用）。
     *
     * **任务 90JL8：收尾方式按模式分两种（见 [consoleExitAction]）**：
     * - **桌搭模式**：只能 `finish()`。同任务下「移除任务」会把时钟页一起拔掉
     *   （2026-11-27 实测：时钟页画出来 0.6 秒就没了）；
     * - **桌面模式等**：必须 `finishAndRemoveTask()`。2026-11-29 真机修正 —— 只 `finish()` 时
     *   任务变空后这台 ROM 不会把它从最近任务里收走，桌面模式下会多出一张 DeskLink 卡片，
     *   而使用者明确要求桌面模式**继续隐藏**。
     */
    private fun finishConsole(reason: String) {
        if (consoleFinished) return
        // 任务 90JP（2026-12-02）：**正在回主面板**（关机 / 断链）时，任何「主面板自己收尾」都要跳过。
        //
        // 为什么放在这个唯一入口上，而不是只改 onStop 那一处：真机复验时发现还有第二条收尾路径
        // —— 90A 的 `ModeController.state` 观察者（「桌搭动作已完成」那条）。主面板是在
        // 状态机还持有动作锁（busy=true）时被拉起的，等 busy 落回 false、模式却仍是
        // DESK（PANEL 要等这条动作跑完才写入），那条观察者就会把这块面板收掉。
        // 它和 onStop 守卫是同一个根因的两个出口，只堵一个等于没堵（2026-12-02 真机三次复验：
        // 屏幕熄灭走 onStop 那条；屏幕常亮走这条）。
        //
        // 豁免是有期限的（见 ConsoleReturnGuardWindow：关机 6 秒 / 断链 2.5 秒），
        // 时间一到所有收尾语义恢复原样。
        val controller = ModeController.get(this)
        if (controller.isConsoleReturnInProgress()) {
            Log.i(
                TAG,
                "控制台退场豁免（${reason}）：正在回主面板（关机 / 断链）中 → 不结束主面板（这块面板要留给用户看到）"
            )
            return
        }
        consoleFinished = true
        when (consoleExitAction(controller.state.value.uiMode)) {
            ConsoleExitAction.FINISH_AND_REMOVE_TASK -> {
                Log.i(TAG, "控制台退场（${reason}）：结束主面板并从最近任务移除（桌面模式下不占卡片）")
                finishAndRemoveTask()
            }

            ConsoleExitAction.FINISH_TASK -> {
                Log.i(TAG, "控制台退场（${reason}）：只结束主面板本身（任务交给时钟页持有）")
                finish()
            }
        }
    }

    // ------------------------------------------------------------------
    // 页面骨架
    // ------------------------------------------------------------------

    /**
     * 主面板主体：只订阅 StateFlow，把数据与「点击后做什么」交给下面两个排版函数。
     *
     * 方向判断用 [BoxWithConstraints] 的实际宽高，而不是 Configuration.orientation：
     * 分屏、折叠屏、强制旋转时，实际可用区域才是排版的依据。
     *
     * @param appearance 外观配置（主题 / 减少动效 / 主面板背景图 / 蒙层强度）
     * @param lastOnlineAt 上次连上电脑的时间（任务 26）；null = 从未连上过。
     *   **只**给错误横幅的第二行用，四态的显示完全不经过它。
     */
    @Composable
    private fun MainPanelScreen(appearance: AppearanceConfig, lastOnlineAt: Long?) {
        val context = LocalContext.current
        val coroutineScope = rememberCoroutineScope()

        // 四态与电脑名：全工程唯一来源
        val pcState by PcStateProvider.state.collectAsState()
        val pcName by PcStateProvider.pcName.collectAsState()

        // 状态机：全进程唯一（ModeController.get 内部保证）。这里只读，不写
        val modeController = remember(context) { ModeController.get(context) }
        val modeState by modeController.state.collectAsState()

        // 任务 90A：控制台的第二条收尾路径 —— 只读 ModeController.state，
        // 模式一旦离开 PANEL（例如悬浮面板点了「桌面 / 桌搭切换」），本任务就从最近任务移除。
        // 主面板自己的两个按钮还会在 leaveConsole 里立刻收尾；两处都只调 finishConsole 一个实现。
        LaunchedEffect(modeController) {
            var previous = modeController.state.value.uiMode
            // 2026-11-24：进桌搭时本页面要**留到桌搭动作做完**（见 leaveConsole 的说明），
            // 否则页脚一关就露出系统桌面。这里用 busy 的 true→false 当作「动作跑完」的信号。
            var deskActionRunning = false
            modeController.state.collect { latest ->
                val current = latest.uiMode
                if (current == UiMode.DESK) {
                    if (latest.busy) {
                        deskActionRunning = true
                    } else if (deskActionRunning) {
                        deskActionRunning = false
                        finishConsole("桌搭动作已完成（模式=${current.displayName}）")
                    }
                } else {
                    deskActionRunning = false
                    if (shouldExitConsole(previous, current)) {
                        finishConsole("模式 ${previous.displayName} → ${current.displayName}")
                    }
                }
                previous = current
            }
        }

        // 任务 90A：刚进入「离线 / 错误」（状态块开始显示「上次在线」）的那一刻，
        // 把每分钟计时器重新对齐，保证 60 秒后的那次重算正好把「刚刚」变成「1 分钟前」。
        LaunchedEffect(pcState) {
            if (pcState == PcState.Offline || pcState is PcState.Error) {
                reanchorMinuteTick()
            }
        }

        // 三点抽屉的开关：抽屉里的内容在下面 MoreBottomSheet 里，这里只存「开 / 关」
        var showMoreSheet by remember { mutableStateOf(false) }

        // 任务 26 / 90A：状态块里的「上次在线：…」一行
        // （从没连上过、或当前在线时是 null；离线 / 错误时才显示，且每分钟重算一次）
        val lastOnlineHint = lastOnlineStatusLine(pcState, lastOnlineAt, minuteTick.longValue)
        // 任务 26：状态块右侧「重新连接」按钮的动作 —— 只投一条指令，重连在 IO 线程里做
        val onConnectNow = remember { { PcStateProvider.connectNow() } }

        // 主操作按钮要不要带短标签（使用者拍板：做成可切换的开关，默认打开）。
        // 用 rememberSaveable：转屏 / 系统回收后仍然保持选择；进程彻底杀掉后回到默认的「显示」。
        // 说明：外观配置（AppearanceConfig）里没有这个字段，而数据层不在本任务写入范围内，
        // 所以这里先做成「本次运行有效」的界面偏好；要长期记住需要任务 25 往外观配置里加字段。
        var showActionLabels by rememberSaveable { mutableStateOf(true) }

        // DevOptions.unlocked 是普通字段、不是 State，所以这里用一层本地 State 跟着它走：
        // 解锁发生在版本号连点上（本页），抽屉里的 Debug 入口据此出现。
        var debugUnlocked by remember { mutableStateOf(DevOptions.unlocked) }

        // 版本号连点计数器（任务 09 的 5 次 + 任务 12 的 7 次，共用同一个计数器）。
        // 判定顺序写在 MainPanelLogic.versionTapAction 的注释里：先判 7 次解锁，再判 5 次自检。
        val versionTapCounter = remember {
            VersionTapCounter(
                target = DevOptions.UNLOCK_TAPS,
                windowMs = DevOptions.TAP_WINDOW_MS
            )
        }
        val onVersionTap: () -> Unit = {
            val result = versionTapCounter.onTap(System.currentTimeMillis())
            // Reached 只会在凑够 7 下时出现；Counting 带当前累计次数
            val count = when (result) {
                is TapResult.Counting -> result.count
                TapResult.Reached -> DevOptions.UNLOCK_TAPS
            }
            when (val action = versionTapAction(count = count, debugBuild = BuildConfig.DEBUG)) {
                is VersionTapAction.SelfTestHint -> Toast.makeText(
                    context,
                    context.getString(R.string.overlay_selftest_hint, action.remaining),
                    Toast.LENGTH_SHORT
                ).show()

                VersionTapAction.RunSelfTest -> OverlaySelfTest.run(context, coroutineScope)

                is VersionTapAction.UnlockHint -> Toast.makeText(
                    context,
                    context.getString(R.string.settings_unlock_hint, action.remaining),
                    Toast.LENGTH_SHORT
                ).show()

                VersionTapAction.Unlock -> {
                    // unlock() 返回 true 表示「这次才刚解锁」：提示只弹一次
                    val firstTime = DevOptions.unlock()
                    debugUnlocked = true
                    if (firstTime) {
                        Toast.makeText(context, R.string.settings_unlock_success, Toast.LENGTH_SHORT).show()
                    }
                }

                VersionTapAction.None -> Unit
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
                leaveConsole(modeController, ModeEvent.EnterDesktop, "点「桌面模式」")
            },
            onEnterDesk = {
                leaveConsole(modeController, ModeEvent.EnterDesk, "点「桌搭模式」")
            },
            // 任务 12：设置页 / 日志页已经是真页面，这里直接跳转
            onOpenSettings = {
                startActivity(Intent(context, SettingsActivity::class.java))
            },
            onOpenLogs = {
                startActivity(Intent(context, LogActivity::class.java))
            },
            // 任务 22：Debug 入口只在解锁开发者选项后出现在抽屉里
            onOpenDebug = {
                startActivity(Intent(context, DebugActivity::class.java))
            },
            // 安全绳：不排队，先打断当前动作，再清 auto/manual 并无条件解冻
            onEmergency = { modeController.emergencyUnsuspend() },
            // 点三点时顺手刷新一次解锁状态：可能在设置页里刚解锁完回来
            onOpenMore = {
                debugUnlocked = DevOptions.unlocked
                showMoreSheet = true
            },
            onVersionTap = onVersionTap
        )

        Box(modifier = Modifier.fillMaxSize()) {
            // 背景：有图 = 图 + 可调蒙层；没图 = 纯令牌底色（任务 22 要求）。
            // 这一层铺满整个窗口（包括状态栏 / 导航条 / 刘海底下那个区域），
            // 「底色铺满整屏」说的就是它 —— 它不参与任何 insets 计算。
            PanelBackground(uri = appearance.mainBackgroundUri, scrimPercent = appearance.scrimPercent)

            // 任务 25A：内容层让开三种系统栏内缝，底色仍然铺到屏幕边缘。
            // 三个都要加：① 竖屏的刘海与状态栏同在顶部（Compose 会扣掉重叠部分，不会叠成两份）；
            // ② 导航条 / 手势条在底部；③ 横屏时刘海在左（或右）边 ——
            //    只有 displayCutoutPadding 能让开左右侧的黑边，statusBarsPadding 管不到。
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .displayCutoutPadding()
            ) {
                val landscape = mainPanelOrientation(maxWidth.value, maxHeight.value) ==
                    MainPanelOrientation.LANDSCAPE
                // 「更多」入口交给共用的 ControlContent 画在操作区网格里：
                // 走 CompositionLocal 是为了不改 ControlContent 的对外签名（硬性要求 3）
                CompositionLocalProvider(
                    LocalMoreEntryAction provides actions.onOpenMore,
                    // 任务 26：主面板才递「上次在线」与「连接」这两个插槽（悬浮面板高度固定，不递）
                    LocalLastOnlineHint provides lastOnlineHint,
                    LocalConnectAction provides onConnectNow
                ) {
                    if (landscape) {
                        LandscapePanel(
                            pcState = pcState,
                            pcName = pcName,
                            uiMode = modeState.uiMode,
                            actions = actions,
                            keepAliveTick = keepAliveTick.intValue,
                            reduceMotion = appearance.reduceMotion,
                            showLabels = showActionLabels,
                            lastOnlineAt = lastOnlineAt
                        )
                    } else {
                        PortraitPanel(
                            pcState = pcState,
                            pcName = pcName,
                            uiMode = modeState.uiMode,
                            actions = actions,
                            keepAliveTick = keepAliveTick.intValue,
                            reduceMotion = appearance.reduceMotion,
                            showLabels = showActionLabels,
                            lastOnlineAt = lastOnlineAt
                        )
                    }
                }
            }
        }

        // 底部抽屉：内容顺序由 mainSheetItems 决定，界面只负责按顺序摆
        if (showMoreSheet) {
            MoreBottomSheet(
                modeState = modeState,
                debugUnlocked = debugUnlocked,
                showLabels = showActionLabels,
                onShowLabelsChange = { enabled -> showActionLabels = enabled },
                actions = actions,
                onDismiss = { showMoreSheet = false }
            )
        }
    }

    /**
     * 竖屏：满屏构图（任务 25A，对齐样片方向 A + 深色的 app-frame）。
     *
     * 整页**不滚动**：
     * ① 上方提示条（保活 / 错误原因，只在需要时出现，不出现就完全不占位）；
     * ② 下面整块是共用的 [ControlContent]：状态块在上、操作块吃掉剩余高度。
     *
     * 为什么去掉整页 verticalScroll：整页滚动会让内容停在顶部、下半屏留一片空底色，
     * 那正是本任务要修的毛病。这里只有操作块内部在「确实放不下按钮」时才滚。
     *
     * 应急 / 设置 / 日志 / 版本号都不在这里：使用者拍板「收入二级菜单」，它们只在三点抽屉里。
     */
    @Composable
    private fun PortraitPanel(
        pcState: PcState,
        pcName: String,
        uiMode: UiMode,
        actions: MainPanelActions,
        keepAliveTick: Int,
        reduceMotion: Boolean,
        showLabels: Boolean,
        lastOnlineAt: Long?
    ) {
        PanelBody(
            pcState = pcState,
            pcName = pcName,
            uiMode = uiMode,
            actions = actions,
            keepAliveTick = keepAliveTick,
            reduceMotion = reduceMotion,
            showLabels = showLabels,
            lastOnlineAt = lastOnlineAt,
            verticalPadding = Tokens.Space.md
        )
    }

    /**
     * 横屏：同样是满屏构图，只是页边距紧一档。
     *
     * 「两栏」由 [ControlContent] 的宽扁排法自己完成（状态块 ‖ 操作块，两块都铺满高度），
     * 所以这里不再单独摆右栏：右栏原本放的应急 / 设置入口已经按使用者要求收进三点抽屉。
     */
    @Composable
    private fun LandscapePanel(
        pcState: PcState,
        pcName: String,
        uiMode: UiMode,
        actions: MainPanelActions,
        keepAliveTick: Int,
        reduceMotion: Boolean,
        showLabels: Boolean,
        lastOnlineAt: Long?
    ) {
        PanelBody(
            pcState = pcState,
            pcName = pcName,
            uiMode = uiMode,
            actions = actions,
            keepAliveTick = keepAliveTick,
            reduceMotion = reduceMotion,
            showLabels = showLabels,
            lastOnlineAt = lastOnlineAt,
            verticalPadding = Tokens.Space.sm
        )
    }

    /**
     * 竖屏与横屏共用的页面骨架：提示条 + 共用的 [ControlContent]，整块铺满。
     *
     * @param verticalPadding 上下页边距（竖屏 12dp / 横屏 8dp，横屏高度更紧）
     */
    @Composable
    private fun PanelBody(
        pcState: PcState,
        pcName: String,
        uiMode: UiMode,
        actions: MainPanelActions,
        keepAliveTick: Int,
        reduceMotion: Boolean,
        showLabels: Boolean,
        lastOnlineAt: Long?,
        verticalPadding: Dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = Tokens.Space.lg, vertical = verticalPadding),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.md)
        ) {
            // 任务 15：白名单没加时，把原因摆在第一屏（读完状态为「已加入」就整条消失）
            KeepAliveBanner(tick = keepAliveTick, onOpenSettings = actions.onOpenSettings)
            // 任务 26：错误横幅多一行「上次在线 / 从未连接成功」，其余位置与尺寸都没动
            ConnectionErrorBanner(state = pcState, lastOnlineAt = lastOnlineAt)

            // 状态块 + 操作块：占满提示条之外的全部高度（比例由内容决定，不按固定比例分）
            ControlPanel(
                pcState = pcState,
                pcName = pcName,
                uiMode = uiMode,
                actions = actions,
                reduceMotion = reduceMotion,
                showLabels = showLabels,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
        }
    }

    // ------------------------------------------------------------------
    // 共用小块
    // ------------------------------------------------------------------

    /**
     * 主面板背景（任务 22）。
     *
     * - 有图（appearance.mainBackgroundUri 不为空）：先铺一张 [Image]（Crop，铺满），
     *   再压一层「页面底色 × scrimPercent」的蒙层，保证文字对比度不被背景图破坏；
     * - 无图 / 读图失败：只铺令牌里的页面底色，和 v0.6 的观感一致。
     *
     * 为什么不用 AsyncImage：AsyncImage 属于 Coil，本任务**只许改** ui/ 下的四个文件，
     * 不能往 build.gradle.kts 里加依赖。所以这里用 [Image] + 自己在 IO 线程解码：
     * 先读尺寸、再按 2 的幂降采样到最长边 [MAX_BACKGROUND_EDGE] 以内，避免大图 OOM。
     */
    @Composable
    private fun PanelBackground(uri: String?, scrimPercent: Int) {
        val context = LocalContext.current
        // 页面底色：令牌里的 page（深色近黑 / 浅色冷白），既当无图时的底，也当蒙层色
        val pageColor = PAGE_BACKGROUND
        // 只在 uri 变化时重新解码；解码在 Dispatchers.IO，主线程不碰磁盘（StrictMode 红线）
        // 用「remember 保存结果 + LaunchedEffect 解码」而不是 produceState：
        // 两者行为等价（uri 变化时取消上一次解码），但 Compose lint 的
        // ProduceStateDoesNotAssignValue 在「赋值右侧是 withContext 挂起调用」时
        // 会误报（主面板与悬浮面板两处都被判成错误），换成这个写法可以让
        // `lint` 保持 0 error，同时不改变任何运行时行为。
        var bitmap by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(uri) {
            bitmap = if (uri.isNullOrBlank()) {
                null
            } else {
                withContext(Dispatchers.IO) { decodeBackground(context, uri)?.asImageBitmap() }
            }
        }

        Box(modifier = Modifier.fillMaxSize().background(pageColor)) {
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image,
                    // 纯背景图：没有任何信息含义，读屏时跳过
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                // 蒙层：页面底色按 scrimPercent 压上去（0% = 原图，80% = 几乎只剩底色）
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(pageColor.copy(alpha = scrimAlpha(scrimPercent)))
                )
            }
        }
    }

    /*
     * 任务 25A：原来的「右上角三点入口」[MoreEntryRow] 已删除 ——
     * 三点入口现在由共用的 ControlContent 画在操作区网格的最后一格
     * （通过 LocalMoreEntryAction 插槽传入，见 ui/panel/ControlContent.kt）。
     * 这样它跟「开机 / 桌面 / 桌搭」在同一块网格里，和样片的 block-head 一致，
     * 也不再需要一条单独占高度的顶栏。
     */

    /**
     * 任务 10 的内容组件，主面板传 compact = false。
     *
     * 任务 25A：外面不再垫一层不透明卡片底 —— [ControlContent] 在主面板形态下不画整卡背景，
     * 而是自己画两块「区块」（细描边 + 块头 + 发丝线），直接落在页面底色上，
     * 这才是样片的构图；这里只把调用方给的高度 / 宽度转交给它。
     */
    @Composable
    private fun ControlPanel(
        pcState: PcState,
        pcName: String,
        uiMode: UiMode,
        actions: MainPanelActions,
        reduceMotion: Boolean,
        showLabels: Boolean,
        modifier: Modifier = Modifier
    ) {
        Box(modifier = modifier.fillMaxWidth()) {
            ControlContent(
                state = pcState,
                pcName = pcName,
                onWake = actions.onWake,
                compact = false,
                onEnterDesktop = actions.onEnterDesktop,
                onEnterDesk = actions.onEnterDesk,
                // 任务 22：「减少动效」打开时，按下缩放与状态色过渡时长按令牌降为 0
                reduceMotion = reduceMotion,
                // 标签开关（抽屉底部可切）；模式用来给「桌面 / 桌搭」按钮加填充高亮
                showLabels = showLabels,
                uiMode = uiMode
            )
        }
    }

    // ------------------------------------------------------------------
    // 三点抽屉（任务 22）
    // ------------------------------------------------------------------

    /**
     * 底部抽屉：顺序固定为 ① 设置 ② 日志 ③ Debug（仅解锁后可见）。
     *
     * 2026-11-29（任务 90JO 第二轮）：使用者拍板**隐藏「全部解冻（应急）」按钮**。
     * [mainSheetItems] 默认不再返回 `EMERGENCY`，所以下面的应急分支现在不会渲染；
     * 代码与 [ModeController.emergencyUnsuspend] 都保留，将来传 `showEmergency = true` 即可恢复。
     *
     * 抽屉仍然 [skipPartiallyExpanded]：一打开就是全展开，设置 / 日志不会被半展开截掉。
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun MoreBottomSheet(
        modeState: ModeState,
        debugUnlocked: Boolean,
        showLabels: Boolean,
        onShowLabelsChange: (Boolean) -> Unit,
        actions: MainPanelActions,
        onDismiss: () -> Unit
    ) {
        val scope = rememberCoroutineScope()
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        // 先收起抽屉再跳转：避免「新页面已经打开、抽屉还挂在上面」
        val closeThen: (() -> Unit) -> Unit = { block ->
            scope.launch { sheetState.hide() }.invokeOnCompletion {
                onDismiss()
                block()
            }
        }

        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            // 去掉顶部拖拽条：它会把第一项往下挤一截，且不是本任务要的视觉
            dragHandle = null
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Tokens.Space.xl, vertical = Tokens.Space.lg),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.md)
            ) {
                mainSheetItems(debugUnlocked).forEach { item ->
                    when (item) {
                        MainSheetItem.EMERGENCY -> {
                            EmergencySheetSection(modeState = modeState, onEmergency = actions.onEmergency)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }

                        MainSheetItem.SETTINGS -> SheetEntry(
                            title = stringResource(R.string.control_settings),
                            subtitle = stringResource(R.string.main_sheet_subtitle_settings),
                            onClick = { closeThen(actions.onOpenSettings) }
                        ) { tint ->
                            SettingsIcon(color = tint, contentDescription = null)
                        }

                        MainSheetItem.LOGS -> SheetEntry(
                            title = stringResource(R.string.main_entry_logs),
                            subtitle = stringResource(R.string.main_sheet_subtitle_logs),
                            onClick = { closeThen(actions.onOpenLogs) }
                        ) { tint ->
                            LogIcon(color = tint, contentDescription = null)
                        }

                        MainSheetItem.DEBUG -> SheetEntry(
                            title = stringResource(R.string.main_sheet_debug),
                            subtitle = stringResource(R.string.main_sheet_subtitle_debug),
                            onClick = { closeThen(actions.onOpenDebug) }
                        ) { tint ->
                            LogIcon(color = tint, contentDescription = null)
                        }
                    }
                }

                // 显示开关放在四个入口之后：任务 22 要求的 ①应急 ②设置 ③日志 ④Debug 顺序不变，
                // 这一行只是「按钮要不要带短标签」的显示偏好（使用者拍板做成可切换）。
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ShowLabelsRow(checked = showLabels, onCheckedChange = onShowLabelsChange)

                // 任务 25A：主面板上不再写「两个模式分别做什么」「面板 10 秒自动收起」这类说明，
                // 统一收进这里（二级菜单），主面板只留状态与按钮
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = stringResource(R.string.main_sheet_notes_title),
                    fontSize = Tokens.Font.caption,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.control_mode_hint),
                    fontSize = Tokens.Font.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.control_compact_hint),
                    fontSize = Tokens.Font.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 任务 25A：版本号不再常显在底部，按使用者要求收进抽屉最下面。
                // 两个连点手势（7 下解锁开发者选项 / debug 包 5 下自检）跟着这一行走，
                // 所以它的点击回调仍是 MainPanelActions.onVersionTap，逻辑零改动。
                VersionFooter(onVersionTap = actions.onVersionTap)
            }
        }
    }

    /**
     * 「按钮显示文字标签」开关。
     *
     * 用 [toggleable] 把整行做成一个 switch 语义节点（读屏会念「按钮显示文字标签，开关」），
     * 里面的 [Switch] 只负责画，不再自己处理点击（onCheckedChange = null），避免出现两个可点区域。
     */
    @Composable
    private fun ShowLabelsRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Tokens.Radius.md))
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange
                )
                .padding(horizontal = Tokens.Space.xs, vertical = Tokens.Space.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs)
            ) {
                Text(
                    text = stringResource(R.string.main_sheet_labels_title),
                    fontSize = Tokens.Font.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.main_sheet_labels_note),
                    fontSize = Tokens.Font.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = checked, onCheckedChange = null)
        }
    }

    /**
     * 抽屉最上面的应急区：红色标题 + 红色按钮 + 一行说明 +（有操作时）逐包结果。
     *
     * 「全部解冻（应急）」是安全绳（台账第 32 / 49 条）：
     * - **任何状态都可点**：不随 busy 变灰，正在冻结时也能点；
     * - 点下去只调 [MainPanelActions.onEmergency]，由状态机先打断当前动作、清 auto/manual，再无条件解冻。
     */
    @Composable
    private fun EmergencySheetSection(modeState: ModeState, onEmergency: () -> Unit) {
        val onDanger = LocalTokens.current.onDanger
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.main_emergency_title),
                    fontSize = Tokens.Font.title,
                    fontWeight = FontWeight.Bold,
                    color = EMERGENCY_TEXT
                )
                Spacer(modifier = Modifier.width(Tokens.Space.sm))
                Text(
                    text = stringResource(R.string.main_emergency_mode, uiModeText(modeState.uiMode)),
                    modifier = Modifier.weight(1f),
                    fontSize = Tokens.Font.caption,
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
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EMERGENCY_BUTTON,
                    // 字色跟着错误填充走：深色下深字配亮红、浅色下白字配深红，两边都 ≥6.4:1
                    contentColor = onDanger
                )
            ) {
                EmergencyIcon(color = onDanger, contentDescription = null, visualSize = 20.dp)
                Spacer(modifier = Modifier.width(Tokens.Space.sm))
                Text(
                    text = stringResource(R.string.freeze_emergency),
                    fontSize = Tokens.Font.bodyLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = stringResource(R.string.main_emergency_note),
                fontSize = Tokens.Font.caption,
                color = MUTED_TEXT
            )

            // 结果区：第一次打开时还没有操作，就整块不显示，避免白白占掉空间
            if (modeState.busy || modeState.steps.isNotEmpty() || modeState.lastEvent != null) {
                Text(
                    text = stringResource(
                        if (isEmergencyResult(modeState.lastEvent)) {
                            R.string.main_result_title_emergency
                        } else {
                            R.string.main_result_title_last
                        }
                    ),
                    fontSize = Tokens.Font.body,
                    fontWeight = FontWeight.Bold,
                    color = MUTED_TEXT
                )

                if (modeState.busy) {
                    Text(
                        text = stringResource(R.string.main_emergency_running),
                        fontSize = Tokens.Font.caption,
                        color = EMERGENCY_TEXT
                    )
                } else {
                    modeState.message?.let { line ->
                        Text(
                            text = line,
                            fontSize = Tokens.Font.caption,
                            color = MUTED_TEXT
                        )
                    }
                    if (modeState.steps.isEmpty()) {
                        Text(
                            text = stringResource(R.string.main_result_empty),
                            fontSize = Tokens.Font.caption,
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

    /**
     * 抽屉里的一行入口：左边图标、中间标题 + 说明、右边「›」。
     *
     * 右边的「›」是把 [BackIcon] 转 180° 复用的（不额外再画一个图标）；
     * 它是纯装饰，所以 contentDescription 显式传 null —— 这一行的无障碍名称由标题文字承担。
     */
    @Composable
    private fun SheetEntry(
        title: String,
        subtitle: String,
        onClick: () -> Unit,
        icon: @Composable (Color) -> Unit
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Tokens.Radius.md))
                .clickable(onClick = onClick)
                .padding(horizontal = Tokens.Space.xs, vertical = Tokens.Space.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                icon(MaterialTheme.colorScheme.primary)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs)
            ) {
                Text(
                    text = title,
                    fontSize = Tokens.Font.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    fontSize = Tokens.Font.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            BackIcon(
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                contentDescription = null,
                visualSize = 16.dp,
                modifier = Modifier.rotate(180f)
            )
        }
    }

    // ------------------------------------------------------------------
    // 顶部提示条（保活 / 连接错误）
    // ------------------------------------------------------------------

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
            shape = RoundedCornerShape(Tokens.Radius.md),
            color = KEEP_ALIVE_BACKGROUND,
            border = BorderStroke(1.dp, KEEP_ALIVE_BORDER)
        ) {
            Row(
                modifier = Modifier.padding(start = Tokens.Space.lg, end = Tokens.Space.sm, top = Tokens.Space.xs, bottom = Tokens.Space.xs),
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
     * 「错误」状态下顶部那条红色横幅（任务 11 引入；任务 26 起承载全部连接类报错）。
     *
     * 三行内容，全部来自 strings.xml：
     * 1. `错误原因：<短原因>`（main_reason_*，原有）；
     * 2. `<详细排错提示>`（connection_hint_*，任务 26 从底部 Toast 搬进来）；
     * 3. `从未连接成功：…`（只在从没连上过时补一句）。
     *
     * 出现时机（使用者口径）：token 错 / 配置不全立即出现；连线类要用户点过「连接」还没连上才出现，
     * 平时自动重连一律静默 —— 只改状态文字，不弹窗。
     *
     * 为什么放在 ControlContent 上面而不是里面：ControlContent 的签名里没有「原因」这个入参，
     * 而共用组件的硬性要求是**只显示四态文字**。所以原因做成状态区上面的一条独立横幅，
     * 四态文字仍然只有 ControlContent 那一份（共用 connection_state_* 文案），不复制状态布局。
     */
    @Composable
    private fun ConnectionErrorBanner(state: PcState, lastOnlineAt: Long?) {
        val error = state as? PcState.Error ?: return
        // 任务 26（使用者口径）：连线类错误要「手动点过连接、这次还是连不上」才摆出来；
        // 配置类错误（token 错 / 没填地址）立即显示 —— 那两种必须让用户马上看到并去改。
        val manualConnectFailed by PcStateProvider.manualConnectFailed.collectAsState()
        if (!shouldShowErrorBanner(error.reason, manualConnectFailed)) return
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(Tokens.Radius.md),
            color = ERROR_BACKGROUND,
            border = BorderStroke(1.dp, ERROR_BORDER)
        ) {
            // 任务 26：只在这块里多排一行文字；横幅形状、颜色、内外边距与任务 25A 一致
            Column(
                modifier = Modifier.padding(
                    horizontal = Tokens.Space.lg,
                    vertical = Tokens.Space.md
                ),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.xs)
            ) {
                Text(
                    text = stringResource(R.string.main_error_reason, connectionReason(error.reason)),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = ERROR_TEXT
                )
                // 详细排错提示：原来是一条底部 Toast（使用者嫌「显示不全、风格不统一」），
                // 任务 26 收尾时搬进这条横幅；文案仍是 strings.xml 里原有的 connection_hint_*，没有第二份。
                Text(
                    text = connectionHint(error.reason),
                    style = MaterialTheme.typography.bodySmall,
                    color = ERROR_TEXT
                )
                // 第二行补充：只有「从没连上过」才补一句排错方向；
                // 曾经连上过的「上次在线」已经挪到状态块里（任务 26 收尾时使用者拍板），这里不重复
                if (lastOnlineDiagnosis(lastOnlineAt) == LinkDiagnosis.NeverConnected) {
                    Text(
                        text = stringResource(R.string.connection_history_never),
                        style = MaterialTheme.typography.bodySmall,
                        color = ERROR_TEXT
                    )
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

    /**
     * 底部版本号。
     *
     * 版本取自 [BuildConfig.VERSION_NAME]（编译期常量），不走 PackageManager，
     * 所以不会在组合阶段产生磁盘读。
     *
     * **两个连点手势（台账 66B）**：
     * - debug 构建连点 5 次 → 跑悬浮窗泄漏自检（任务 09）；
     * - 连点 7 次 → 解锁开发者选项（任务 12 的 Debug 分组与任务 22 抽屉里的 Debug 入口）。
     * 判定顺序固定在 [versionTapAction] 里：先判 7 次解锁，再判 5 次自检、最后给提示；
     * 连点 7 下的过程中两件事都会发生，但顺序固定、不会互相覆盖。
     */
    @Composable
    private fun VersionFooter(onVersionTap: () -> Unit) {
        Text(
            text = stringResource(R.string.main_version_footer, BuildConfig.VERSION_NAME),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onVersionTap() }
                .padding(vertical = Tokens.Space.xs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }

    // ------------------------------------------------------------------
    // 文案映射（全部在 strings.xml）
    // ------------------------------------------------------------------

    /**
     * 上次在线的诊断（错误横幅与状态块共用；算法在 net/LinkDiagnosis.kt，纯 JVM 有单测）。
     */
    private fun lastOnlineDiagnosis(lastOnlineAt: Long?): LinkDiagnosis =
        diagnose(lastOnlineAt, System.currentTimeMillis())

    /**
     * 状态块里的「上次在线：2 分钟前」一行（任务 26 引入，任务 90A 改口径）。
     *
     * 三条规则：
     * 1. **在线时不显示**（连接中也不显示）：判断在纯函数
     *    [com.mmmikuuu.desklink.ui.panel.shouldShowLastOnlineLine] 里，内容层还会再挡一次；
     * 2. **相对时间粒度到分钟**：换算写在纯函数
     *    [com.mmmikuuu.desklink.ui.panel.lastOnlineAgoOf]（不到 1 分钟「刚刚」、1 分钟就是「1 分钟前」）；
     * 3. **每分钟重算**：时间基准是 [minuteTick]，只在面板可见期间更新（onResume 起 / onPause 停）。
     *
     * 返回 null = 这次不画这一行（从没连上过 / 当前在线 / 连接中）。
     * 「从没连上过」由错误横幅的「从未连接成功」负责说清，两处不重复说同一件事。
     *
     * @param state 电脑四态（只用来判断这一行该不该出现）
     * @param lastOnlineAt 上次在线时间戳；null / <= 0 = 从未连上过
     * @param now 当前时间（毫秒），由调用方传入，方便单测固定时间
     */
    @Composable
    private fun lastOnlineStatusLine(state: PcState, lastOnlineAt: Long?, now: Long): String? {
        val at = lastOnlineAt?.takeIf { it > 0L } ?: return null
        val span = lastOnlineAgoOf(now, at)
        val ago = when (span.unit) {
            AgoUnit.JUST_NOW -> stringResource(R.string.connection_history_just_now)
            AgoUnit.MINUTES -> stringResource(R.string.connection_history_minutes, span.amount)
            AgoUnit.HOURS -> stringResource(R.string.connection_history_hours, span.amount)
            AgoUnit.DAYS -> stringResource(R.string.connection_history_days, span.amount)
        }
        val line = stringResource(R.string.connection_history_status, ago)
        // 任务 90A：在线 / 连接中整行不显示 —— 计算照做（只是一次字符串格式化），画不画由纯函数定
        return line.takeIf { shouldShowLastOnlineLine(state, it) }
    }

    /**
     * 每类连接错误的**详细排错提示**（文案在 strings.xml 的 `connection_hint_*`）。
     *
     * 任务 26 之前这些句子是底部 Toast 弹出来的（使用者评价：显示不全、风格和面板不统一）；
     * 现在改由主面板顶部的错误横幅承载 —— 位置固定、能一次看全、和面板同一套配色。
     */
    @Composable
    private fun connectionHint(reason: LinkError): String = when (reason) {
        LinkError.ConfigMissing -> stringResource(R.string.connection_hint_config)
        LinkError.TokenInvalid -> stringResource(R.string.connection_hint_token)
        LinkError.HostUnreachable -> stringResource(R.string.connection_hint_host)
        LinkError.AgentDown -> stringResource(R.string.connection_hint_agent)
        LinkError.Unknown -> stringResource(R.string.connection_hint_unknown)
    }

    /**
     * 错误原因的**一句话**说明。
     *
     * 只给「是什么原因」，不写长排错步骤：它要放在状态下面当一行，长句会把横屏的面板挤到滚动区外面。
     * 详细的排错步骤是 [connectionHint]（connection_hint_*），紧挨着排在它下面。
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
         *
         * **任务 90JQ 起它不再是「到前台」的唯一判据**：屏幕熄着时它可能是 `true`
         * （onPause 不一定来），拿它当判据会误判。判据见 `PanelLauncher.classifyLaunch`。
         */
        @Volatile
        var isForeground: Boolean = false
            private set

        /**
         * 进程内「最近一块主面板」的弱引用（任务 90JQ）。
         *
         * 只在 `onCreate` 登记、`onDestroy` 注销；弱引用保证不会把 Activity 泄漏到进程结束。
         * 为什么用弱引用而不是强引用：主面板会被反复创建/销毁（进模式、回面板），
         * 强引用一旦漏清就是内存泄漏 + 「幽灵实例」误判。
         */
        @Volatile
        private var aliveInstance: WeakReference<MainActivity>? = null

        /**
         * 只读查询：主面板这块 Activity 现在「在不在、有没有在收尾」（任务 90JQ）。
         *
         * 这是本任务在 [MainActivity] 里**唯一**新增的对外查询；它只读状态、不做任何判断，
         * 三态判定统一在 `PanelLauncher.classifyLaunch` 里（纯函数、有 JVM 单测）。
         *
         * 三个字段的真实含义：
         * - `exists`：弱引用还能取到实例。**注意**：`finish()` 之后实例也可能还活着（等销毁）；
         * - `finishing`：`isFinishing()`，已经调过 `finish()` / 被系统要求结束；
         * - `destroyed`：`isDestroyed()`，`onDestroy` 已走完（此后再取不到实例）。
         *
         * 屏幕熄着时这四项的实测值见 `docs/验收报告/90JQ-报告.md` §二（真机取数，不是推测）。
         */
        fun presence(): PanelPresence {
            val activity = aliveInstance?.get() ?: return PanelPresence(false, false, false)
            return PanelPresence(
                exists = true,
                finishing = activity.isFinishing,
                destroyed = activity.isDestroyed
            )
        }

    }
}

/*
 * 任务 25A：底部不再常显版本号（使用者拍板「收进二级菜单」），
 * 版本号现在画在三点抽屉最下面 —— 连点 7 下解锁开发者选项、debug 包连点 5 下自检
 * 这两个手势仍挂在它身上，从抽屉里点同样有效。
 */

/**
 * 背景图解码后的最长边上限（像素）。
 *
 * 1920 已经远超过手机屏幕宽度，再大只会白占内存；
 * 按 2 的幂降采样（inSampleSize）是 BitmapFactory 唯一不额外分配中间图的方式。
 */
private const val MAX_BACKGROUND_EDGE = 1920

/**
 * 「上次在线」相对时间的重算间隔（任务 90A）。
 *
 * 一分钟一次：验收口径是「断开后显示刚刚，1 分钟后变成 1 分钟前」，粒度到分钟；
 * 不用每秒循环，也不在面板不可见时继续跑（见 MainActivity.startMinuteTick / stopMinuteTick）。
 */
private const val MINUTE_TICK_MS: Long = 60_000L

/** 背景图读盘 / 解码的日志 tag（与页面共用 MainActivity，方便 logcat 一条命令过滤）。 */
private const val BACKGROUND_TAG = "MainActivity"

/**
 * 主面板「这块 Activity 还在不在」的只读快照（任务 90JQ）。
 *
 * 由 [MainActivity.presence] 产出，只描述状态、不做任何判断 ——
 * 「算不算被系统拦」由 `PanelLauncher.classifyLaunch` 这个纯函数决定（有 JVM 单测）。
 *
 * 为什么要这个类型：`isForeground` 是 `onResume`~`onPause` 的进程内标志，屏幕熄着时
 * 它不可靠（onPause 不一定来）。而「实例还在、没在 finish」才是「面板真的拉起来了」的硬证据。
 *
 * @param exists 弱引用还能取到这块 Activity（finish 之后、onDestroy 之前也可能为 true）
 * @param finishing 已经调过 finish()（`isFinishing()`）
 * @param destroyed onDestroy 已走完（`isDestroyed()`）
 */
data class PanelPresence(
    val exists: Boolean,
    val finishing: Boolean,
    val destroyed: Boolean
) {
    /** 实例在、且没有在收尾/销毁 = 这块面板还活着（哪怕当前不可见：屏幕熄着就是这种）。 */
    val alive: Boolean get() = exists && !finishing && !destroyed

    /** 一行中文，写日志用（报告里的量测表就是照这几项填的）。 */
    fun describe(): String = "实例在=$exists 正在收尾=$finishing 已销毁=$destroyed"
}

/**
 * 控制台「该不该在模式变化时收尾」的唯一判据（任务 90A，纯函数、有 JVM 单测）。
 *
 * 规则（只读 ModeController 给的两次模式，不自己算任何东西）：
 * - 模式**离开了 PANEL**（进桌面 / 桌搭）→ 收尾，控制台从最近任务消失；
 * - 变化后仍然是 PANEL（回到主面板 / 关机回面板 / 亮屏弹面板）→ 不收尾，控制台当然要在；
 * - 模式根本没变（例如已经在桌面模式里再点一次同一个按钮）→ 不收尾。
 *
 * 为什么单独抽成纯函数：主面板按钮与悬浮面板切换键两条入口最终都要落到这条规则上，
 * 抽出来才能在 JVM 单测里把三种情况全部锁住（见 `ui/ConsoleExitTest`）。
 *
 * @param previous 上一次的界面模式
 * @param current 这一次的界面模式
 * @return true = 现在应该把控制台从最近任务里移除
 */
internal fun shouldExitConsole(previous: UiMode, current: UiMode): Boolean =
    previous != current && current != UiMode.PANEL

/**
 * 控制台收尾时**怎么处理它所在的任务**（任务 90JL8，纯函数、有 JVM 单测）。
 *
 * 两个方向的要求刚好相反，所以必须分开：
 * - **桌面模式**（以及任何非桌搭落点）：DeskLink 要继续"隐藏"，任务必须**从最近任务移除**
 *   → [ConsoleExitAction.FINISH_AND_REMOVE_TASK]。2026-11-29 真机证明：只 `finish()` 时
 *   空任务不会被这台 ROM 收走，最近任务里会多一张卡片；
 * - **桌搭模式**：任务里有时钟页要接着显示，只能结束主面板自己
 *   → [ConsoleExitAction.FINISH_TASK]。这时若删任务，时钟页会一起被拔掉（2026-11-27 实测）。
 *
 * @param current 收尾后要落到的模式（实际只会传 DESK / DESKTOP，PANEL 走安全分支）
 */
internal fun consoleExitAction(current: UiMode): ConsoleExitAction =
    if (current == UiMode.DESK) ConsoleExitAction.FINISH_TASK else ConsoleExitAction.FINISH_AND_REMOVE_TASK

/** 控制台收尾时对任务的处理方式，见 [consoleExitAction]。 */
internal enum class ConsoleExitAction {
    /** 结束主面板**并把任务从最近任务移除**（桌面模式：DeskLink 继续隐藏）。 */
    FINISH_AND_REMOVE_TASK,

    /** 只结束主面板自己，任务留给同一任务里的时钟页（桌搭模式）。 */
    FINISH_TASK
}

/**
 * 主面板上的点击回调集合。
 *
 * 单独打包是为了让竖屏 / 横屏两个排版函数用同一份回调，不会一边改了另一边忘改。
 */
private data class MainPanelActions(
    val onWake: () -> Unit,
    val onEnterDesktop: () -> Unit,
    val onEnterDesk: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenLogs: () -> Unit,
    val onOpenDebug: () -> Unit,
    val onEmergency: () -> Unit,
    val onOpenMore: () -> Unit,
    val onVersionTap: () -> Unit
)

/**
 * 读取主面板背景图（任务 22）。
 *
 * 两遍解码：
 * 1. 第一遍 inJustDecodeBounds 只量宽高，不分配像素内存；
 * 2. 第二遍按 2 的幂降采样，把最长边压到 [MAX_BACKGROUND_EDGE] 以内。
 *
 * 任何异常（URI 权限被回收、文件被删、图片损坏）都只是返回 null：
 * 界面退回纯令牌底色，不崩、不弹窗。
 *
 * @return 解码好的 Bitmap；读不出来返回 null
 */
private fun decodeBackground(context: Context, uri: String): Bitmap? {
    val parsed = Uri.parse(uri)
    // 任务 25 去重：两遍解码的公共部分在 BackgroundBitmap.kt；
    // 这里只保留主面板自己的尺寸策略（最长边不超过 1920）。
    val bounds = readImageBounds(context, parsed, BACKGROUND_TAG) ?: return null

    var sampleSize = 1
    while (bounds.width / sampleSize > MAX_BACKGROUND_EDGE ||
        bounds.height / sampleSize > MAX_BACKGROUND_EDGE
    ) {
        sampleSize *= 2
    }

    return decodeImageWithSample(context, parsed, sampleSize, BACKGROUND_TAG)
}

/*
 * 主面板的颜色常量（任务 18 起）：全部改成令牌引用，深/浅两套各自取自己的值。
 *
 * 写法说明：这些是 @Composable 属性的 getter，取值发生在组合期间，
 * 所以同一份代码在深色下取 Tokens.Dark、在浅色下取 Tokens.Light，不需要传参。
 */

/** 页面底色：主文压上去 深 18.08:1 / 浅 15.64:1。 */
private val PAGE_BACKGROUND: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.page

/** 应急按钮底：错误色的填充（深色下是亮红、浅色下是深红），字色配 onDanger。 */
private val EMERGENCY_BUTTON: Color
    @Composable
    @ReadOnlyComposable
    get() = LocalTokens.current.danger

/** 应急区的红标题 / 「正在解冻」提示：深 6.89:1 / 浅 6.29:1（对各自的面对比度）。 */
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
 * 逐包结果列表在抽屉的应急区里，压在「面」上：成功 深 10.64:1 / 浅 4.80:1，错误 深 6.89:1 / 浅 6.29:1。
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
