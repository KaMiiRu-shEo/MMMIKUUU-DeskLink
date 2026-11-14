package com.mmmikuuu.desklink.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.Protocol
import com.mmmikuuu.desklink.ui.MainActivity
import com.mmmikuuu.desklink.ui.TransitionOverlay
import com.mmmikuuu.desklink.ui.panel.ControlContent
import com.mmmikuuu.desklink.util.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min

/** 日志 tag：adb logcat -s FloatingPanelView。 */
private const val TAG = "FloatingPanelView"

/**
 * 悬浮控制面板的窗口尺寸（dp），只做纯计算，不碰 Android API —— 可以直接用 JVM 单测覆盖。
 *
 * 尺寸来自任务 10 的硬性要求：竖屏 320x280dp、横屏 380x220dp。
 * 单独抽成对象是为了让「按方向取尺寸」这件事只有一处，且能被 FloatingPanelGeometryTest 锁住。
 */
internal object FloatingPanelGeometry {

    /** 竖屏宽（dp）。 */
    const val PORTRAIT_WIDTH_DP: Int = 320

    /** 竖屏高（dp）。 */
    const val PORTRAIT_HEIGHT_DP: Int = 280

    /** 横屏宽（dp）。 */
    const val LANDSCAPE_WIDTH_DP: Int = 380

    /** 横屏高（dp）。 */
    const val LANDSCAPE_HEIGHT_DP: Int = 220

    /**
     * 按方向取面板尺寸。
     *
     * @param portrait true = 竖屏；false = 横屏
     * @return 宽 to 高（单位 dp）
     */
    fun sizeDp(portrait: Boolean): Pair<Int, Int> =
        if (portrait) {
            PORTRAIT_WIDTH_DP to PORTRAIT_HEIGHT_DP
        } else {
            LANDSCAPE_WIDTH_DP to LANDSCAPE_HEIGHT_DP
        }
}

/**
 * 悬浮控制面板（任务 10；任务书 §11.2）。
 *
 * ### 它负责什么
 * 1. 一个 [OverlayContent]：窗口内容就是 [ControlContent]（compact = true），
 *    与任务 11 的主面板共用同一份布局，绝不复制第二份；
 * 2. 窗口默认尺寸按方向取（竖屏 320x280dp、横屏 380x220dp），屏幕居中摆放；
 * 3. **点面板外收起**：窗口带 FLAG_WATCH_OUTSIDE_TOUCH，系统把窗口外的第一下
 *    作为 ACTION_OUTSIDE 发进来，这里转成收起；
 * 4. **10 秒无操作自动收起**：一个可取消、可重置的计时协程（[startAutoHide]），
 *    面板里任何一次按下都会重置它；**没有 postDelayed 野任务**，收起时协程整体取消；
 * 5. **旋转立即收起**：宿主方向回调里直接收起（推迟一帧，避免在宿主遍历窗口表时改表）；
 * 6. 面板显示期间才让 /status 轮询工作（[PcStateProvider.setPanelVisible]），
 *    收起时立刻关（StatusPoller 内部 cancelAndJoin + 取消 HTTP，1 秒内停）。
 *
 * ### 它不负责什么
 * - 不自己加/移窗口（宿主 [OverlayHost] 的事，且必须在主线程、调用方在前台）；
 * - 不自己判断「该不该冻结」：按钮只投 [ModeEvent]，状态机负责全部动作（任务 08 的规矩）；
 * - 不做过渡动画（任务 13）、不做主面板（任务 11）、不做设置页（任务 12）。
 *
 * 线程约定：所有回调都在主线程（宿主与 Compose 都保证）。
 *
 * @param appContext 只留 applicationContext，窗口内容不能持 Activity
 * @param onRequestClose 请求收起：由 [FloatingPanelOverlay] 传入，负责拆窗口并把小条放回来
 */
class FloatingPanelView(
    private val appContext: Context,
    private val onRequestClose: (String) -> Unit
) : OverlayContent {

    /** 宿主加进 WindowManager 的那个视图；收起时要往它上面 post，保证不在事件分发里拆窗口。 */
    private var composeView: ComposeView? = null

    private var windowManager: WindowManager? = null

    /** 当前方向；windowParams() 会先于 onCreate() 被调用，所以构造时就要按真实配置初始化。 */
    private var portrait: Boolean =
        appContext.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

    /** 计时协程的作用域：onDestroy 时整体取消，计时器不会活过面板。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 当前这次「10 秒无操作」计时；每次重置都是取消旧的、起新的。 */
    private var autoHideJob: Job? = null

    /** 是否已经请求过收起：防止「按钮点击 + 10 秒计时」同时触发导致收起两次。 */
    @Volatile
    private var closing = false

    // ------------------------------------------------------------------
    // OverlayContent
    // ------------------------------------------------------------------

    /**
     * 建内容视图。此时视图还没 attach，宿主会在 attach 之前补三个 owner。
     *
     * lint 的 ClickableViewAccessibility 在这里是误报：我们监听的是 ACTION_OUTSIDE（点窗口外），
     * 不是「点击」；面板里的按钮是 Compose 组件，无障碍的点击语义由 Compose 自己负责。
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(ctx: Context): ComposeView {
        windowManager = ctx.getSystemService(WindowManager::class.java)
        portrait = ctx.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

        // 面板一出现就允许 /status 轮询（§11.3：离线时靠它判断电脑开没开）
        PcStateProvider.setPanelVisible(true)

        val view = ComposeView(ctx)

        // 点面板外收起：ACTION_OUTSIDE 是系统按 FLAG_WATCH_OUTSIDE_TOUCH 派发的「窗口外第一下」。
        // 放在 View 层而不是 Compose 层，是因为 ACTION_OUTSIDE 不会进入 Compose 的命中测试。
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                requestClose("点面板外")
                true
            } else {
                false
            }
        }

        view.setContent {
            // 只读两个 StateFlow：状态与电脑名都不在内容层重新计算
            val state by PcStateProvider.state.collectAsState()
            val pcName by PcStateProvider.pcName.collectAsState()

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        // 面板里任何一次按下都重置 10 秒计时（按钮点完本来就会收起，
                        // 这里重置是为了「看完状态再多等几秒」时不被提前收回）
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            resetAutoHide()
                        }
                    },
                // 面板比窗口矮时居中，看起来像一张浮起来的卡片
                contentAlignment = Alignment.Center
            ) {
                ControlContent(
                    state = state,
                    pcName = pcName,
                    onWake = {
                        // 任务 06 的唤醒链路：界面只投事件，发包 / 轮询 / 成功后进哪个模式全在状态机里。
                        // 任务 13：先弹过渡页（记下点击前的会话号），再投事件；最后收起悬浮面板。
                        TransitionOverlay.showForWake(ctx)
                        ModeController.get(ctx).dispatch(ModeEvent.WakeClicked)
                        requestClose("点「开机」")
                    },
                    onToggleMode = {
                        // 悬浮面板保留「一个键切换两个模式」：用电脑时手边只有这一块
                        ModeController.get(ctx).dispatch(ModeEvent.ToggleManualFreeze)
                        requestClose("点「桌面 / 桌搭切换」")
                    },
                    onOpenMainPanel = {
                        // 回控制台 = 把手机恢复正常：先冻结桌搭应用，再拉起主面板
                        // （状态机里是 ReturnToConsole：冻结 + 切面板模式，但不按 Home）
                        ModeController.get(ctx).dispatch(ModeEvent.ReturnToConsole)
                        val started = runCatching {
                            ctx.startActivity(
                                Intent(ctx, MainActivity::class.java).addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                                )
                            )
                        }.isSuccess
                        if (started) {
                            Log.i(TAG, "回到主面板：已发出启动 MainActivity 的请求")
                        } else {
                            Log.e(TAG, "回到主面板失败：startActivity 抛异常（可能被后台启动限制拦截）")
                            Toast.makeText(ctx, R.string.control_return_main_failed, Toast.LENGTH_SHORT).show()
                        }
                        requestClose("点「回到主面板」")
                    },
                    compact = true
                )
            }
        }

        composeView = view
        startAutoHide()
        Log.i(TAG, "悬浮控制面板已创建：portrait=$portrait /status 轮询已开启，10 秒无操作自动收起")
        return view
    }

    /**
     * 旋转：立即收起（任务书 §7.3 / §11.2 都要求转屏收起）。
     *
     * 这里不能直接调宿主隐藏窗口：宿主正在 forEach 自己的窗口表，边遍历边增删会抛
     * ConcurrentModificationException。所以统一走 [requestClose] 的下一帧 post。
     */
    override fun onOrientationChanged(portrait: Boolean) {
        this.portrait = portrait
        // 状态机只记一条日志、不改 UiMode（任务书 §7.3：OrientationChanged 不改进程模式）
        ModeController.get(appContext).dispatch(ModeEvent.OrientationChanged)
        Log.i(TAG, "屏幕旋转（portrait=$portrait）→ 立即收起悬浮控制面板")
        requestClose("屏幕旋转")
    }

    /** 窗口已经被宿主移除：收尾计时协程，并确保 /status 轮询停掉。 */
    override fun onDestroy() {
        autoHideJob?.cancel()
        autoHideJob = null
        scope.cancel()
        composeView = null
        windowManager = null
        // 兜底：即使收起路径没走到（比如服务销毁、addView 失败），轮询也必须停
        PcStateProvider.setPanelVisible(false)
        Log.i(TAG, "悬浮控制面板已销毁：/status 轮询已关闭")
    }

    // ------------------------------------------------------------------
    // 给宿主用的初始窗口参数
    // ------------------------------------------------------------------

    /**
     * 计算面板第一次出现时的窗口参数（px）。
     *
     * 位置：屏幕居中。面板尺寸不大（最长边 380dp），居中天然避开状态栏与导航栏，
     * 不需要像小条那样做贴边钳制（那是 SidebarGeometry 的职责）。
     * 窗口带 FLAG_LAYOUT_IN_SCREEN，坐标系是整屏坐标，所以这里直接用屏幕 bounds。
     */
    fun windowParams(): WindowParams {
        val (widthDp, heightDp) = FloatingPanelGeometry.sizeDp(portrait)
        val bounds = readScreenBounds()
        val width = min(Dp.px(appContext, widthDp), bounds.width())
        val height = min(Dp.px(appContext, heightDp), bounds.height())
        val x = bounds.left + (bounds.width() - width) / 2
        val y = bounds.top + (bounds.height() - height) / 2
        Log.i(
            TAG,
            "悬浮控制面板初始参数：portrait=$portrait 尺寸=${width}x${height}px " +
                "位置=(${x},${y}) 屏幕=${bounds.width()}x${bounds.height()}"
        )
        return WindowParams(
            widthPx = width,
            heightPx = height,
            xPx = x,
            yPx = y,
            gravity = Gravity.TOP or Gravity.START,
            touchable = true,
            // 点面板外收起靠的就是这个 flag（宿主会把它加进 LayoutParams）
            watchOutsideTouch = true
        )
    }

    /**
     * 读整屏 bounds（px）。
     *
     * Android 11+ 用 WindowMetrics（含刘海区域，因为窗口带 LAYOUT_IN_SCREEN）；
     * 更低版本退回 displayMetrics（本项目 minSdk 26）。
     */
    private fun readScreenBounds(): Rect {
        val wm = windowManager ?: appContext.getSystemService(WindowManager::class.java).also {
            windowManager = it
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                return wm.currentWindowMetrics.bounds
            } catch (e: Exception) {
                Log.w(TAG, "读取 currentWindowMetrics 失败，退回 displayMetrics：${e.message}")
            }
        }
        val metrics = appContext.resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    // ------------------------------------------------------------------
    // 10 秒自动收起
    // ------------------------------------------------------------------

    /**
     * （重新）开始 10 秒无操作计时。
     *
     * 每次调用都先取消上一个 Job 再起新的，所以同一个时刻只有**一个**计时在跑；
     * 面板销毁时 [scope] 整体取消，不会留下任何「收起后还在跑」的任务。
     */
    private fun startAutoHide() {
        autoHideJob?.cancel()
        autoHideJob = scope.launch {
            delay(Protocol.CONTROL_PANEL_AUTO_HIDE)
            Log.i(
                TAG,
                "已经 ${Protocol.CONTROL_PANEL_AUTO_HIDE.inWholeSeconds} 秒没有操作，自动收起悬浮控制面板"
            )
            requestClose("10 秒无操作")
        }
    }

    /** 面板里有按下：重置计时（已请求收起时不再重置）。 */
    private fun resetAutoHide() {
        if (closing) return
        Log.d(TAG, "面板内有一次点击，10 秒计时重置")
        startAutoHide()
    }

    /**
     * 请求收起（幂等）。
     *
     * 真正拆窗口推迟到下一帧：按钮点击 / 外部触摸 / 旋转回调都可能正处在事件分发或宿主遍历中，
     * 在那种时机里同步 removeView 容易踩到「视图已被移除但还在派发事件」这类问题。
     */
    private fun requestClose(reason: String) {
        if (closing) return
        closing = true
        autoHideJob?.cancel()
        autoHideJob = null
        val view = composeView
        if (view == null) {
            // 视图还没建好（极罕见）：直接交给调用方
            onRequestClose(reason)
            return
        }
        view.post { onRequestClose(reason) }
    }
}

/**
 * 悬浮控制面板的对外入口（与服务、小条之间的唯一接线处）。
 *
 * 它负责「小条 ↔ 面板」这对窗口的交替：
 * - [show]：先收起小条，再显示面板（两块窗口不叠在一起）；
 * - [hide]：先拆面板，再把小条放回来（点小条出面板、面板收起回小条）。
 *
 * 硬性要求 1：调用 [show] 的地方必须处于前台（前台服务上下文或 Activity 在前台）。
 */
object FloatingPanelOverlay {

    /** 面板的业务 id（与小条的 SidebarGeometry.INSTANCE_ID 区分开，两者是不同窗口）。 */
    const val ID: String = "floating_panel"

    /** 日志 tag：adb logcat -s FloatingPanel。 */
    private const val TAG = "FloatingPanel"

    /**
     * 显示面板（幂等：已经显示时直接返回）。
     *
     * @param reason 显示原因，写进日志与 Debug 事件，便于对日志
     */
    fun show(context: Context, reason: String = "点侧边小条") {
        val appContext = context.applicationContext
        val host = OverlayHost.get(appContext)
        if (host.isShowing(ID)) {
            Log.i(TAG, "悬浮控制面板已经在显示，本次忽略 show（$reason）")
            return
        }

        // 先收起小条：点小条的位置正好是面板旁边，两块窗口同时存在会互相挡、也会抢层级
        SidebarOverlay.hide(appContext)

        val content = FloatingPanelView(appContext) { closeReason ->
            hide(appContext, closeReason)
        }
        host.show(ID, content, content.windowParams())
        Log.i(TAG, "请求显示悬浮控制面板（$reason）：id=$ID")
        DebugBus.emit { DebugEvent.OverlayEvent(ID, "控制面板显示（$reason）") }
    }

    /**
     * 收起面板（幂等：没显示时什么都不做）。
     *
     * 顺序固定：先拆面板（宿主内部 disposeComposition -> removeView -> onDestroy），
     * 再关 /status 轮询，最后把小条放回来。
     *
     * @param reason 收起原因，写进日志与 Debug 事件（点外部 / 10 秒 / 点了按钮 / 旋转 / 服务销毁）
     */
    fun hide(context: Context, reason: String) {
        val appContext = context.applicationContext
        val host = OverlayHost.get(appContext)
        if (!host.isShowing(ID)) {
            // 没显示：不做事，更不能再调 SidebarOverlay.show（服务销毁时会被调到这里）
            Log.i(TAG, "悬浮控制面板没在显示，忽略 hide（$reason）")
            return
        }

        host.hide(ID)
        // 面板收起 → 立刻停 /status 轮询（StatusPoller 内部 cancelAndJoin + 取消 HTTP，1 秒内停）
        PcStateProvider.setPanelVisible(false)
        // 小条回来：下一次点它还能再弹面板
        SidebarOverlay.show(appContext)

        Log.i(TAG, "悬浮控制面板已收起（$reason）")
        DebugBus.emit { DebugEvent.OverlayEvent(ID, "控制面板收起（$reason）") }
    }

    /** 面板当前是否真的挂着窗口。 */
    fun isShowing(context: Context): Boolean =
        OverlayHost.get(context.applicationContext).isShowing(ID)
}
