package com.mmmikuuu.desklink.overlay

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.Protocol
import com.mmmikuuu.desklink.ui.MainActivity
import com.mmmikuuu.desklink.ui.TransitionOverlay
import com.mmmikuuu.desklink.ui.decodeImageWithSample
import com.mmmikuuu.desklink.ui.panel.ControlContent
import com.mmmikuuu.desklink.ui.readImageBounds
import com.mmmikuuu.desklink.ui.scrimAlpha
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.util.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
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
 * @param onRequestClose 请求收起：由 [FloatingPanelOverlay] 传入，负责「先回程、再 removeView」；
 *        第二个参数是关闭来源（点外 / 10 秒 / 向左滑 / 按钮 / 旋转 / 拖回），供日志与单测口径使用
 * @param sidebarLeftPx 入口窗口当时的左边界（px，任务 90G 用来决定从哪条边飞入；
 *        任务 90JB 起入口是左边缘热区）；null = 热区不在显示，按左侧兜底
 * @param sidebarWidthPx 入口窗口当时的宽度（px）
 * @param followDrag true = 本次显示是「按住拖出」：面板先摆在屏幕外、不播入场动画，
 *        之后由热区把手指位移换算成 translationX；false = 轻点打开，播 300ms 入场动画
 */
class FloatingPanelView(
    private val appContext: Context,
    private val onRequestClose: (String, PanelCloseTrigger) -> Unit,
    private val sidebarLeftPx: Int? = null,
    private val sidebarWidthPx: Int = 0,
    private val followDrag: Boolean = false
) : OverlayContent {

    /** 宿主加进 WindowManager 的那个视图；收起时要往它上面 post，保证不在事件分发里拆窗口。 */
    private var composeView: ComposeView? = null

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

    /**
     * 入场动画方案（任务 90G）。
     *
     * 在 [windowParams] 里算好（那时才知道面板最终位置与屏幕宽度），
     * 在 [onCreate] 里先把视图摆到起点、attach 后再播放。
     */
    private var flyInPlan: PanelFlyIn.Plan? = null

    /**
     * 跟手模式下「面板整块藏在左边」时的 translationX（px）。
     *
     * 在 [windowParams] 里算好（那时才知道面板最终位置与宽度），
     * [FloatingPanelOverlay.beginPull] 用它作为跟手的起点。
     */
    private var followStartPx = 0f

    /** 跟手起点（px，负值）；只在 [windowParams] 之后有效。 */
    val followStartTranslationPx: Float get() = followStartPx

    /** 面板创建时刻（uptimeMillis），用来忽略刚出现时系统补发的 ACTION_OUTSIDE。 */
    private var createdAtUptimeMs = 0L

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
        // 方向仍从 applicationContext 读（与任务 10 一致）；ctx 是窗口上下文，只用来建视图
        portrait = appContext.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

        // 面板一出现就允许 /status 轮询（§11.3：离线时靠它判断电脑开没开）
        PcStateProvider.setPanelVisible(true)

        createdAtUptimeMs = SystemClock.uptimeMillis()

        val view = ComposeView(ctx)

        // 任务 90G 入场动画 / 任务 90JB 跟手：
        // - 轻点打开（followDrag=false）：addView 之前先摆到「屏幕外 + 完全透明」，
        //   等窗口 attach 后用 ViewPropertyAnimator 播 300ms 平移 + 淡入；reduceMotion=true 时不调动画器。
        // - 按住拖出（followDrag=true）：只摆在屏幕外、alpha 保持 1，不播入场动画；
        //   之后由热区把手指位移换算成 translationX，松手再吸附或回程。
        val reduceMotionNow = SettingsStore.get(ctx).settings.value.appearance.reduceMotion
        flyInPlan?.let { plan ->
            if (followDrag) {
                PanelFlyIn.applyFollowStart(view, plan)
                Log.i(
                    TAG,
                    "跟手模式：面板先摆在左侧屏外（平移=" + plan.startTranslationXPx +
                        "px，alpha=1），等手指拖动；不播入场动画"
                )
            } else if (reduceMotionNow) {
                // reduceMotion=true：连入场都不摆起点，addView 的第一帧就是「居中 + 不透明」，
                // 不给用户看到任何动画过程（也不创建动画器）
                view.alpha = 1f
                view.translationX = 0f
                Log.i(TAG, "reduceMotion=true：面板不播入场动画，直接居中显示")
            } else {
                PanelFlyIn.applyStart(view, plan)
                view.post { PanelFlyIn.play(view, plan, reduceMotion = false) }
            }
        }

        // 点面板外收起：ACTION_OUTSIDE 是系统按 FLAG_WATCH_OUTSIDE_TOUCH 派发的「窗口外第一下」。
        // 放在 View 层而不是 Compose 层，是因为 ACTION_OUTSIDE 不会进入 Compose 的命中测试。
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                val elapsed = SystemClock.uptimeMillis() - createdAtUptimeMs
                if (PanelFlyIn.shouldIgnoreOutsideTouch(elapsed)) {
                    Log.i(
                        TAG,
                        "面板刚出现 " + elapsed + "ms（< " + PanelFlyIn.OUTSIDE_GRACE_MS +
                            "ms）：忽略本次 ACTION_OUTSIDE，避免跟手刚开始就被误关"
                    )
                    true
                } else {
                    requestClose("点面板外", PanelCloseTrigger.OUTSIDE)
                    true
                }
            } else {
                false
            }
        }

        view.setContent {
            // 只读三个 StateFlow：状态、电脑名与外观配置都不在内容层重新计算
            val state by PcStateProvider.state.collectAsState()
            val pcName by PcStateProvider.pcName.collectAsState()
            // 任务 24：背景图与蒙层来自 appearance（SAF 持久化 URI），这里只读、不申请权限
            val settings by SettingsStore.get(ctx).settings.collectAsState()

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        // 任务 90JB：同一个手势循环里做两件事——
                        // ① 任何一次按下都重置 10 秒计时（按钮点完本来就会收起，
                        //    这里重置是为了「看完状态再多等几秒」时不被提前收回）；
                        // ② 识别「向外（左）滑」：横向位移占主导且超过 touchSlop 时，
                        //    直接改窗口根视图（view）的 translationX，面板跟手左移；
                        //    松手按 64dp 阈值决定关闭（先回程再移除）还是弹回原位。
                        // 注意：按下不消费，面板里的按钮仍然能正常点击；只有确认是横向左滑后才 consume。
                        val rootView = view
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            resetAutoHide()
                            var totalX = 0f
                            var totalY = 0f
                            var swiping = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.changedToUpIgnoreConsumed()) {
                                    if (swiping) {
                                        val densityNow = rootView.resources.displayMetrics.density
                                        if (PanelFlyIn.shouldCloseBySwipe(totalX, densityNow)) {
                                            Log.i(
                                                TAG,
                                                "面板上向左滑 " + (-totalX / densityNow) + "dp（阈值 " +
                                                    PanelFlyIn.SWIPE_CLOSE_DP + "dp）→ 先回程再移除"
                                            )
                                            requestClose("向左滑", PanelCloseTrigger.SWIPE_LEFT)
                                        } else {
                                            Log.d(
                                                TAG,
                                                "面板上向左滑 " + (-totalX / densityNow) +
                                                    "dp 未到阈值 → 弹回原位"
                                            )
                                            PanelFlyIn.animateBackToOpen(
                                                rootView,
                                                SettingsStore.get(ctx).settings.value.appearance.reduceMotion
                                            )
                                        }
                                    }
                                    break
                                }
                                totalX += change.positionChange().x
                                totalY += change.positionChange().y
                                if (!swiping) {
                                    // touchSlop 由 Compose 按当前设备给出，与小条的 8dp 不是一个语义：
                                    // 这里要的是「确认用户在横向拖」，先过系统 slop，再要求横向占主导
                                    val slop = viewConfiguration.touchSlop
                                    if (totalX < -slop && abs(totalX) > abs(totalY) * 1.5f) {
                                        swiping = true
                                        rootView.animate().cancel()
                                    }
                                }
                                if (swiping) {
                                    rootView.translationX = min(0f, totalX)
                                    change.consume()
                                }
                            }
                        }
                    },
                // 面板比窗口矮时居中，看起来像一张浮起来的卡片
                contentAlignment = Alignment.Center
            ) {
                // 任务 24：有图时在卡片后面铺「图片 + 蒙层」，铺满整个窗口；
                // 无图时这一层什么都不画，可见面板底由 ControlContent 自己的 0.75 令牌底负责，
                // 避免双层 0.75 叠成约 0.94 把 Live2D 遮掉。背景层不参与任何手势。
                PanelBackground(
                    imageUri = settings.appearance.panelBackgroundUri,
                    scrimPercent = settings.appearance.scrimPercent,
                    portrait = portrait,
                    modifier = Modifier.fillMaxSize()
                )
                // 圆角与描边贴着「内容卡片」走：ControlContent 自己已画 0.75 的令牌底，
                // 容器若再铺一层同样的 0.75，两层会叠成约 0.94，把底下的 Live2D 遮掉。
                // 所以无图时由这一层只负责描边，不再加底色；有图时图片在它下面透出。
                //
                // 任务 25A：改成 fillMaxSize —— ControlContent 现在铺满调用方给的空间，
                // 卡片必须跟窗口一样大，否则「状态区在上、操作网格在下」的构图会被包成一小块。
                // 窗口尺寸（竖屏 320x280 / 横屏 380x220dp）没有变，变的只是内部怎么分配。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(Tokens.Radius.lg))
                        .border(
                            width = 1.dp,
                            color = Tokens.Dark.line,
                            shape = RoundedCornerShape(Tokens.Radius.lg)
                        )
                ) {
                    ControlContent(
                        state = state,
                        pcName = pcName,
                        onWake = {
                            // 任务 06 的唤醒链路：界面只投事件，发包 / 轮询 / 成功后进哪个模式全在状态机里。
                            // 任务 13：先弹过渡页（记下点击前的会话号），再投事件；最后收起悬浮面板。
                            TransitionOverlay.showForWake(ctx)
                            ModeController.get(ctx).dispatch(ModeEvent.WakeClicked)
                            requestClose("点「开机」", PanelCloseTrigger.BUTTON)
                        },
                        onToggleMode = {
                            // 悬浮面板保留「一个键切换两个模式」：用电脑时手边只有这一块
                            ModeController.get(ctx).dispatch(ModeEvent.ToggleManualFreeze)
                            requestClose("点「桌面 / 桌搭切换」", PanelCloseTrigger.BUTTON)
                        },
                        onOpenMainPanel = {
                            // 回控制台 = 把手机恢复正常：先冻结桌搭应用，再拉起主面板
                            // （状态机里是 ReturnToConsole：冻结 + 切面板模式，但不按 Home）
                            ModeController.get(ctx).dispatch(ModeEvent.ReturnToConsole)
                            // 任务 90JL8（2026-11-29 第二次真机修正）：这条"从桌搭回到主面板"的转场
                            // 必须在这里把**整条转场**钉死 —— 主面板原地就位（0ms），
                            // 时钟页 180ms 淡出 + 8dp 下滑（进入的倒放）。
                            // 为什么不能只靠 Activity 自己的 overrideActivityTransition：
                            // 系统把这次操作判成 OPEN 转场，时序上时钟页可能已经被 finish，
                            // Activity 侧拿不到可靠的"这是从时钟页返回"的信号；而 ActivityOptions
                            // 是由**发起方**直接指定的，绕开所有时序与规格优先级问题。
                            // 减少动效打开时两个方向都瞬时（与时钟页内部、Activity 侧口径一致）
                            val reduceMotionNow = settings.appearance.reduceMotion
                            val started = runCatching {
                                val options = ActivityOptions.makeCustomAnimation(
                                    ctx,
                                    // 进场：主面板必须**淡入**（180ms）。一上来就不透明会把下面
                                    // 正在下滑淡出的时钟页整个盖住 —— 真机"看不到退出动画"的真因。
                                    if (reduceMotionNow) R.anim.clock_page_none else R.anim.main_panel_fade_in,
                                    // 出场：正在关闭的时钟页播放倒放（淡出 + 8dp 下滑）
                                    if (reduceMotionNow) R.anim.clock_page_none else R.anim.clock_page_exit
                                ).toBundle()
                                ctx.startActivity(
                                    Intent(ctx, MainActivity::class.java).addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    ),
                                    options
                                )
                                Log.i(TAG, "回到主面板：已发出启动请求，转场=主面板淡入 180ms + clock 倒放 180ms")
                            }.isSuccess
                            if (started) {
                                Log.i(TAG, "回到主面板：已发出启动 MainActivity 的请求")
                            } else {
                                Log.e(TAG, "回到主面板失败：startActivity 抛异常（可能被后台启动限制拦截）")
                                Toast.makeText(ctx, R.string.control_return_main_failed, Toast.LENGTH_SHORT).show()
                            }
                            requestClose("点「回到主面板」", PanelCloseTrigger.BUTTON)
                        },
                        compact = true,
                        // 任务 25 接口对齐：减少动效是写进 appearance 的全局外观开关，
                        // 悬浮面板也是「同一份 ControlContent」，不能因为调用点少传一个参数
                        // 就在悬浮面板里继续播按下缩放 / 状态色过渡。
                        reduceMotion = settings.appearance.reduceMotion
                    )
                }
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
        requestClose("屏幕旋转", PanelCloseTrigger.ROTATION)
    }

    /** 窗口已经被宿主移除：收尾计时协程，并确保 /status 轮询停掉。 */
    override fun onDestroy() {
        autoHideJob?.cancel()
        autoHideJob = null
        scope.cancel()
        // 入场动画没播完就被收起时，先取消动画并把视图状态复位，避免复用/残留属性
        composeView?.let { view ->
            view.animate().cancel()
            view.alpha = 1f
            view.translationX = 0f
        }
        composeView = null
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
        // 任务 90G：面板最终位置仍是屏幕居中；入场只改 View 的 translationX / alpha，
        // 所以这里先按「入口在哪条边」把动画方案算好，onCreate 里再播放。
        // 任务 90JB：入口是左边缘热区，方向自然落在 LEFT；跟手拖动也从同一个起点开始。
        val plan = PanelFlyIn.planForSidebar(
            sidebarLeftPx = sidebarLeftPx,
            sidebarWidthPx = sidebarWidthPx,
            panelLeftPx = x,
            panelWidthPx = width,
            screenWidthPx = bounds.width()
        )
        flyInPlan = plan
        followStartPx = plan.startTranslationXPx
        Log.i(
            TAG,
            "悬浮控制面板初始参数：portrait=$portrait 尺寸=${width}x${height}px " +
                "位置=(${x},${y}) 屏幕=${bounds.width()}x${bounds.height()} " +
                "入场=从${plan.edge.displayName()}侧飞入"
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
     * **任务 16 去重**：这里原来自己读了一遍 currentWindowMetrics（含 API 30 以下的
     * displayMetrics 兜底），是「读屏幕尺寸」的第三份实现。现在统一走
     * OverlayGeometryHelper.screenBoundsPx —— 注意它返回的是**整屏**矩形、不是安全区：
     * 面板是屏幕居中的，居中天然避开状态栏与导航栏，扣掉系统栏反而会让它偏上。
     * 窗口带 FLAG_LAYOUT_IN_SCREEN，坐标系就是整屏坐标，两者一致。
     */
    private fun readScreenBounds(): Rect = OverlayGeometryHelper.screenBoundsPx(appContext)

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
            requestClose("10 秒无操作", PanelCloseTrigger.AUTO_HIDE)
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
     *
     * @param trigger 关闭来源；面板层只负责上报，真正的「先回程再移除」由
     *        [FloatingPanelOverlay.hide] 按 [PanelDismissLogic] 执行
     */
    private fun requestClose(reason: String, trigger: PanelCloseTrigger) {
        if (closing) return
        closing = true
        autoHideJob?.cancel()
        autoHideJob = null
        val view = composeView
        if (view == null) {
            // 视图还没建好（极罕见）：直接交给调用方
            onRequestClose(reason, trigger)
            return
        }
        view.post { onRequestClose(reason, trigger) }
    }
}

/**
 * 悬浮面板容器背景（任务 24）。
 *
 * 只画「背景图 + 蒙层」，不画底色、不画描边：
 * 1. `appearance.panelBackgroundUri` 有图 → 显示图片（铺满、裁剪）+ 一层按 `scrimPercent` 调深的蒙层；
 * 2. 有图但读不到（URI 失效 / 权限被回收）→ 什么都不画，露出下面 ControlContent 的令牌底；
 * 3. 无图 → 同样什么都不画，可见面板底就是 ControlContent 自己的
 *    [Tokens.Panel.overlayBackground]（0.75）。
 *
 * **为什么无图时不在这里铺一层 0.75**：ControlContent 已经画了同一张 0.75 的令牌底，
 * 容器再垫一层会叠成 `1 - 0.25 × 0.25 = 0.9375`，底下的 Live2D 就基本看不见了（硬性要求 4）。
 * 这一层只负责「有图时把图放在卡片后面」，圆角与描边由外面那个贴着内容卡片的 Box 负责。
 *
 * **为什么图片层整体只有 0.75 的 alpha**：面板底下是 Live2D / 桌面，硬性要求是「不许全实心」。
 * 0.75 直接取自令牌 [Tokens.Panel.overlayBackground].alpha，与原先的面板不透明度语义一致；
 * 蒙层画在 0.75 这一层内部，所以图片这一层对下层的遮挡上限仍是 0.75。
 *
 * 本层只负责「画画」，不挂任何 pointerInput，拖动 / 点击 / 自动收起计时都不受影响。
 *
 * @param imageUri 已持久化的 SAF URI 字符串；null 或空白表示不设图
 * @param scrimPercent 蒙层强度（0–80），越界会被钳回
 * @param portrait true = 竖屏；只用来算解码目标尺寸，不参与布局
 */
@Composable
private fun PanelBackground(
    imageUri: String?,
    scrimPercent: Int,
    portrait: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val (widthDp, heightDp) = FloatingPanelGeometry.sizeDp(portrait)
    // 解码目标 = 面板窗口的真实像素尺寸；Crop 铺满，所以按「盖住」算采样倍数
    val targetWidthPx = with(density) { widthDp.dp.roundToPx() }
    val targetHeightPx = with(density) { heightDp.dp.roundToPx() }

    // 只读已持久化的 URI：读失败就保持 null（回退令牌底色），不在这里请求任何权限。
    // 与主面板一样用「remember 保存 + LaunchedEffect 解码」而非 produceState：
    // 行为等价，同时避开 ProduceStateDoesNotAssignValue 的已知误报。
    var decoded by remember(imageUri, targetWidthPx, targetHeightPx) {
        mutableStateOf<ImageBitmap?>(null)
    }
    LaunchedEffect(imageUri, targetWidthPx, targetHeightPx) {
        decoded = if (imageUri.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                decodePanelBackground(context, imageUri, targetWidthPx, targetHeightPx)
                    ?.asImageBitmap()
            }
        }
    }

    val shape = RoundedCornerShape(Tokens.Radius.lg)
    val bitmap = decoded
    Box(
        modifier = modifier
            // 只负责「图片 + 蒙层」；圆角裁剪保证图片的四角不越出卡片轮廓。
            // 底色与描边不在这里画：无图时 ControlContent 自己那层 0.75 令牌底就是面板底，
            // 容器再铺一层会叠成约 0.94，把底下的 Live2D 遮掉（硬性要求 4）。
            .clip(shape)
    ) {
        if (bitmap != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // 整层 0.75 alpha：图片与蒙层合成后对下层的遮挡仍然是 0.75
                    .graphicsLayer { alpha = PANEL_IMAGE_ALPHA }
            ) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                // 蒙层：0–80% 由用户在设置里调；颜色用令牌 page，不另写色值
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            // 全 App 唯一的蒙层换算：与主面板共用 scrimAlpha，
                            // 悬浮面板不设可读性下限（卡片本身还有 0.75 令牌底）
                            Tokens.Dark.page.copy(alpha = scrimAlpha(scrimPercent))
                        )
                )
            }
        }
    }
}

/** 面板图片层的不透明度：直接复用令牌 75%，不在这里写第二个魔数。 */
private val PANEL_IMAGE_ALPHA: Float = Tokens.Panel.overlayBackground.alpha

/** 极端长图的总像素上限（约 16MB ARGB）：超过就继续翻倍采样，避免一次解码吃掉几十 MB。 */
private const val MAX_PANEL_IMAGE_PIXELS: Long = 4_000_000L

/** 采样倍数上限：防止异常尺寸把 `sample * 2` 算溢出。 */
private const val MAX_PANEL_SAMPLE: Int = 1 shl 16

/**
 * 在 IO 线程解码面板背景图：先读尺寸，再按「铺满窗口」需要的分辨率采样。
 *
 * 读不到（URI 失效 / 没有持久化权限 / 图片损坏）返回 null，调用方回退令牌底色。
 * 这里**只读**，不调用 takePersistableUriPermission —— 权限在选图那一刻已经持久化。
 */
private fun decodePanelBackground(
    context: Context,
    uriString: String,
    targetWidthPx: Int,
    targetHeightPx: Int
): Bitmap? {
    val uri = Uri.parse(uriString)
    // 任务 25 去重：读尺寸 / 二次解码的公共部分在 ui/BackgroundBitmap.kt；
    // 这里只保留面板自己的「按窗口铺满 + 4MP 上限」采样策略。
    val bounds = readImageBounds(context, uri, TAG) ?: return null

    val sampleSize = panelSampleSize(
        srcWidth = bounds.width,
        srcHeight = bounds.height,
        targetWidth = targetWidthPx,
        targetHeight = targetHeightPx
    )
    return decodeImageWithSample(context, uri, sampleSize, TAG)?.also { bitmap ->
        Log.i(
            TAG,
            "悬浮面板背景图已解码：原图 ${bounds.width}x${bounds.height}，" +
                "目标 ${targetWidthPx}x${targetHeightPx}，inSampleSize=$sampleSize，" +
                "结果 ${bitmap.width}x${bitmap.height}"
        )
    }
}

/**
 * 算「铺满（Crop）」用的 inSampleSize（2 的幂）。
 *
 * 与过渡页的 fitCenter 算法不同：这里必须保证解码后的图能盖住窗口的两个方向，
 * 否则放大时会糊。最后再按总像素数兜一层，防止 1000×20000 这类长图解码爆内存。
 */
private fun panelSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    targetWidth: Int,
    targetHeight: Int
): Int {
    if (srcWidth <= 0 || srcHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) return 1
    // Crop 的缩放比取「宽、高各自盖住」里更大的那个
    val coverScale = maxOf(
        targetWidth.toDouble() / srcWidth.toDouble(),
        targetHeight.toDouble() / srcHeight.toDouble()
    )
    val neededWidth = (srcWidth * coverScale).coerceAtLeast(1.0)
    val neededHeight = (srcHeight * coverScale).coerceAtLeast(1.0)

    var sample = 1
    while (sample < MAX_PANEL_SAMPLE &&
        (srcWidth / (sample * 2)).toDouble() >= neededWidth &&
        (srcHeight / (sample * 2)).toDouble() >= neededHeight
    ) {
        sample *= 2
    }
    while (sample < MAX_PANEL_SAMPLE) {
        val pixels = (srcWidth.toLong() / sample) * (srcHeight.toLong() / sample)
        if (pixels <= MAX_PANEL_IMAGE_PIXELS) break
        sample *= 2
    }
    return sample
}

/**
 * 悬浮控制面板的对外入口（与服务、入口热区之间的唯一接线处）。
 *
 * 任务 90JB 起它负责三件事：
 * 1. **轻点打开**：[show] 走 300ms 从左侧飞入（reduceMotion=true 时瞬时出现）；
 * 2. **按住拖出**：[beginPull] / [updatePull] / [endPull] 由左边缘热区驱动，
 *    面板只改 translationX 跟手，松手按 25% 屏宽 / 速度阈值吸附或退回；
 * 3. **三条关闭路径统一回程**：点外 / 10 秒自收 / 向左滑 → [hide] 先播回程动画（≤250ms）
 *    再 removeView；reduceMotion=true 时直接移除。
 *
 * 与热区的关系：面板打开时**不隐藏热区**（它完全透明）。隐藏热区会中断正在进行的拖动，
 * 也会让「面板收起后自动恢复入口」多一次不必要的重建。
 *
 * 硬性要求 1：调用 [show] / [beginPull] 的地方必须处于前台
 * （前台服务上下文或 Activity 在前台）。
 */
object FloatingPanelOverlay {

    /** 面板的业务 id（与热区 SidebarGeometry.INSTANCE_ID 区分开，两者是不同窗口）。 */
    const val ID: String = "floating_panel"

    /** 日志 tag：adb logcat -s FloatingPanel。 */
    private const val TAG = "FloatingPanel"

    /** 正在走收起流程（含回程动画）：期间忽略重复 show / hide。只在主线程读写。 */
    private var closing = false

    /** 是否正在「按住拖出」：面板已挂上、手指还没松。只在主线程读写。 */
    private var pulling = false

    /** 跟手起点（面板整块藏在左侧时的 translationX，px）。 */
    private var pullStartTranslationPx = 0f

    /**
     * 轻点打开面板（幂等：已经显示时直接返回）。
     *
     * @param reason 显示原因，写进日志与 Debug 事件，便于对日志
     */
    fun show(context: Context, reason: String = "轻点左边缘热区") {
        val appContext = context.applicationContext
        val host = OverlayHost.get(appContext)
        resetStaleClosing(host, "show")
        if (closing) {
            Log.i(TAG, "面板正在收起，本次忽略 show（$reason）")
            return
        }
        if (host.isShowing(ID)) {
            Log.i(TAG, "悬浮控制面板已经在显示，本次忽略 show（$reason）")
            return
        }

        // 任务 90JB：入口是左边缘热区；先读它的窗口矩形决定飞入方向。
        // 拿不到时 PanelFlyIn 按左侧兜底（入口固定在左边），不会再从右边飞出来。
        val anchorBounds = host.windowBoundsPx(SidebarOverlay.ID)
        if (anchorBounds == null) {
            Log.i(TAG, "热区窗口不在显示：面板入场方向按左侧兜底（$reason）")
        }

        // 任务 90JB：**不再收起热区**。它全透明；收起会中断正在进行的拖动，
        // 而且面板收起后还要再重建一次。两块窗口同时存在不会互相挡（热区只有 20dp 宽、在屏幕最左）。
        val content = FloatingPanelView(
            appContext = appContext,
            onRequestClose = { closeReason, trigger -> hide(appContext, closeReason, trigger) },
            sidebarLeftPx = anchorBounds?.left,
            sidebarWidthPx = anchorBounds?.width() ?: 0,
            followDrag = false
        )
        host.show(ID, content, content.windowParams())
        if (!host.isShowing(ID)) {
            Log.e(TAG, "面板窗口没有挂上（可能没有悬浮窗权限），本次 show 失败（$reason）")
            return
        }
        Log.i(TAG, "请求显示悬浮控制面板（$reason）：id=$ID，轻点打开，从左侧飞入")
        DebugBus.emit { DebugEvent.OverlayEvent(ID, "控制面板显示（$reason）") }
    }

    /**
     * 开始「按住拖出」：先把面板以「整块藏在左侧」的状态挂上，返回起始 translationX。
     *
     * @return 起始 translationX（px，负值）；null = 拉不起来（面板已在显示 / 没有悬浮窗权限 / 正在收起）
     */
    fun beginPull(context: Context, reason: String): Float? {
        val appContext = context.applicationContext
        val host = OverlayHost.get(appContext)
        resetStaleClosing(host, "beginPull")
        if (closing) {
            Log.i(TAG, "面板正在收起，本次忽略拖出（$reason）")
            return null
        }
        if (pulling) {
            Log.i(TAG, "已经在跟手拖动中，忽略重复的 beginPull（$reason）")
            return null
        }
        if (host.isShowing(ID)) {
            Log.i(TAG, "面板已在显示：本次不重新拉起，忽略拖出（$reason）")
            return null
        }

        val anchorBounds = host.windowBoundsPx(SidebarOverlay.ID)
        val content = FloatingPanelView(
            appContext = appContext,
            onRequestClose = { closeReason, trigger -> hide(appContext, closeReason, trigger) },
            sidebarLeftPx = anchorBounds?.left,
            sidebarWidthPx = anchorBounds?.width() ?: 0,
            followDrag = true
        )
        host.show(ID, content, content.windowParams())
        if (!host.isShowing(ID)) {
            Log.e(TAG, "跟手模式下面板窗口没有挂上（可能没有悬浮窗权限），本次拖出失败（$reason）")
            return null
        }
        pullStartTranslationPx = content.followStartTranslationPx
        pulling = true
        host.setContentViewTranslation(ID, pullStartTranslationPx)
        Log.i(
            TAG,
            "跟手开始（$reason）：面板起始平移=" + pullStartTranslationPx +
                "px，窗口仍在屏幕居中位置，只改 translationX"
        )
        DebugBus.emit { DebugEvent.OverlayEvent(ID, "控制面板跟手开始（$reason）") }
        return pullStartTranslationPx
    }

    /**
     * 拖动中：把热区给的累计横向位移（px）换算成面板 translationX（只改视图，不重建布局）。
     *
     * @return true = 面板还在且已更新
     */
    fun updatePull(context: Context, dragXPx: Float): Boolean {
        if (!pulling) return false
        val target = PanelFlyIn.followTranslation(pullStartTranslationPx, dragXPx)
        return OverlayHost.get(context.applicationContext).setContentViewTranslation(ID, target)
    }

    /**
     * 松手：吸附居中，或退回左边缘（退回同样走「先回程再移除」）。
     *
     * @param commit true = 位移 / 速度达到阈值；false = 没拉成
     */
    fun endPull(context: Context, commit: Boolean) {
        if (!pulling) return
        pulling = false
        val appContext = context.applicationContext
        val host = OverlayHost.get(appContext)
        val view = host.contentView(ID)
        val reduceMotion = isReduceMotion(appContext)
        if (commit) {
            if (view == null) {
                Log.w(TAG, "跟手结束要吸附，但面板窗口已不在：按退回处理")
                hide(appContext, "跟手结束但面板已不在", PanelCloseTrigger.PULL_RETURN)
                return
            }
            val before = view.translationX
            PanelFlyIn.playSettle(view, reduceMotion)
            Log.i(
                TAG,
                "松手吸附：面板平移 " + before + "px → 0，时长=" +
                    (if (reduceMotion) 0 else PanelFlyIn.SETTLE_MS) + "ms（reduceMotion=" + reduceMotion + "）"
            )
            DebugBus.emit { DebugEvent.OverlayEvent(ID, "控制面板吸附居中") }
        } else {
            Log.i(TAG, "松手未到阈值：面板飞回左边缘后移除")
            hide(appContext, "松手未到 25% 屏宽，退回左边缘", PanelCloseTrigger.PULL_RETURN)
        }
    }

    /** 拖动被系统打断（ACTION_CANCEL / 热区被移除）：按「没拉成」处理。 */
    fun cancelPull(context: Context) {
        if (!pulling) return
        pulling = false
        Log.i(TAG, "拖动被取消：面板飞回左边缘后移除")
        hide(context.applicationContext, "拖动被取消，回左边缘", PanelCloseTrigger.PULL_RETURN)
    }

    /**
     * 收起面板（幂等：没显示时什么都不做）。
     *
     * 顺序固定（任务 90JB）：
     * 1. 算回程方案：[PanelDismissLogic.plan]（reduceMotion / 触发来源都在这里决定要不要动画）；
     * 2. 需要动画 → 只改 translationX 飞回左侧，动画结束再 removeView；
     * 3. removeView 之后：停 /status 轮询、把入口热区放回来。
     *
     * @param reason 收起原因，写进日志与 Debug 事件（点外部 / 10 秒 / 向左滑 / 按钮 / 旋转 / 服务销毁）
     * @param trigger 关闭来源；默认 OTHER = 直接移除（服务销毁等不需要用户等待的路径）
     */
    fun hide(context: Context, reason: String, trigger: PanelCloseTrigger = PanelCloseTrigger.OTHER) {
        val appContext = context.applicationContext
        val host = OverlayHost.get(appContext)
        if (!host.isShowing(ID)) {
            // 没显示：不做事，更不能再调 SidebarOverlay.show（服务销毁时会被调到这里）；
            // 顺手把可能残留的 closing 复位，避免之后永远开不了面板
            if (closing) {
                Log.w(TAG, "面板已不在但收起标记还是 true：本次复位（$reason）")
                closing = false
            }
            Log.i(TAG, "悬浮控制面板没在显示，忽略 hide（$reason）")
            return
        }
        if (closing) {
            Log.i(TAG, "面板已在收起流程中，忽略重复请求（$reason）")
            return
        }
        closing = true
        pulling = false

        val view = host.contentView(ID)
        val exit = exitTranslationPx(appContext)
        val current = view?.translationX ?: 0f
        val reduceMotion = isReduceMotion(appContext)
        val plan = PanelDismissLogic.plan(trigger, current, exit, reduceMotion)
        Log.i(
            TAG,
            "面板准备收起（" + reason + "）：触发=" + trigger.label +
                " 当前平移=" + current + "px 回程目标=" + exit + "px " +
                (if (plan.animate) {
                    "先播回程 " + plan.durationMs + "ms，结束后 removeView（预算 ≤" + PanelFlyIn.RETURN_MAX_MS + "ms）"
                } else {
                    "不播动画（reduceMotion=" + reduceMotion + "，触发=" + trigger.label + "），直接 removeView"
                })
        )

        if (view == null || !plan.animate) {
            removeNow(appContext, reason)
            return
        }

        view.animate().cancel()
        view.animate()
            .translationX(plan.endTranslationPx)
            .setDuration(plan.durationMs)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { removeNow(appContext, reason) }
            .start()
    }

    /**
     * 收起状态自愈：窗口已经不在、但 [closing] 还停在 true（例如回程动画被系统取消、
     * 窗口被别处移除），下一次打开会永远被忽略。这里在每次 show / beginPull 前复位。
     */
    private fun resetStaleClosing(host: OverlayHost, caller: String) {
        if (closing && !host.isShowing(ID)) {
            Log.w(TAG, "收起标记残留但面板窗口已不在：本次复位（调用方=$caller）")
            closing = false
        }
    }

    /** 真正移除窗口：宿主拆窗口 → 停轮询 → 恢复入口热区。 */
    private fun removeNow(appContext: Context, reason: String) {
        val host = OverlayHost.get(appContext)
        host.hide(ID)
        // 面板收起 → 立刻停 /status 轮询（StatusPoller 内部 cancelAndJoin + 取消 HTTP，1 秒内停）
        PcStateProvider.setPanelVisible(false)
        // 入口热区回来：面板打开期间没有隐藏热区，正常情况这里会走「已在显示」分支
        if (SidebarOverlay.isShowing(appContext)) {
            Log.i(TAG, "入口热区仍在显示：本次不重建（$reason）")
        } else {
            SidebarOverlay.show(appContext)
        }
        closing = false
        Log.i(TAG, "悬浮控制面板已收起（$reason）")
        DebugBus.emit { DebugEvent.OverlayEvent(ID, "控制面板收起（$reason）") }
    }

    /** 面板「整块藏到屏幕左侧」时的 translationX；读不到窗口时按整屏宽兜底。 */
    private fun exitTranslationPx(appContext: Context): Float {
        val bounds = OverlayHost.get(appContext).windowBoundsPx(ID)
        if (bounds != null) {
            return PanelFlyIn.exitTranslationPx(bounds.left, bounds.width())
        }
        val screenWidth = OverlayGeometryHelper.screenBoundsPx(appContext).width()
        Log.w(TAG, "读不到面板窗口矩形，回程目标按整屏宽兜底：" + (-screenWidth) + "px")
        return -screenWidth.toFloat()
    }

    /** 读「减少动效」开关：StateFlow 的内存值，不做磁盘 IO。 */
    private fun isReduceMotion(appContext: Context): Boolean =
        SettingsStore.get(appContext).settings.value.appearance.reduceMotion

    /** 面板当前是否真的挂着窗口。 */
    fun isShowing(context: Context): Boolean =
        OverlayHost.get(context.applicationContext).isShowing(ID)
}
