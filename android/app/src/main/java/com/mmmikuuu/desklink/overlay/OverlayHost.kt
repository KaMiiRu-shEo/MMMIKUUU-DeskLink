package com.mmmikuuu.desklink.overlay

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.ui.platform.ComposeView
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.debug.DebugBus
import com.mmmikuuu.desklink.debug.DebugEvent
import com.mmmikuuu.desklink.service.ToastGuard

/**
 * 一个悬浮窗窗口的参数（单位：**像素**）。
 *
 * 为什么用 px 而不是 dp：窗口最终就是按像素摆放的，而安全区（状态栏/导航栏/刘海）
 * 也是系统直接给的像素值。dp 只在「持久化」和「界面写尺寸」时用，
 * 换算必须走 util/Dp.kt（全工程唯一入口），调用方自己转换后再传进来。
 */
data class WindowParams(
    /** 窗口宽度（px）。 */
    val widthPx: Int,
    /** 窗口高度（px）。 */
    val heightPx: Int,
    /** 窗口左上角 x（px），配合 [gravity] 使用。 */
    val xPx: Int = 0,
    /** 窗口左上角 y（px），配合 [gravity] 使用。 */
    val yPx: Int = 0,
    /** 重力方向；默认左上角定位，x/y 就是相对屏幕左上角的绝对坐标。 */
    val gravity: Int = Gravity.TOP or Gravity.START,
    /** 是否接收触摸。false 时追加 FLAG_NOT_TOUCHABLE（任务 09 的小条是 true）。 */
    val touchable: Boolean = true,
    /**
     * 是否监听窗口外的触摸（任务 10 的悬浮面板用它做「点外部收起」）。
     *
     * true 时追加 FLAG_WATCH_OUTSIDE_TOUCH：用户点在窗口之外的任意位置，
     * 系统会给这个窗口发**一个** ACTION_OUTSIDE 事件（只有位置，没有完整的按下/移动/抬起），
     * 由内容自己决定怎么处理（见 FloatingPanelView 的 OnTouchListener）。
     */
    val watchOutsideTouch: Boolean = false
)

/**
 * 添加窗口失败的归因（F-19：只分两类，不再围绕 token 排查）。
 *
 * - [NO_PERMISSION]：没有悬浮窗权限。表现是 SecurityException 或
 *   BadTokenException("permission denied for window type 2038")；
 * - [WRONG_TYPE]：窗口类型/参数不被接受。表现是 BadTokenException("Unable to add window ...")
 *   或其它 IllegalArgumentException。
 */
enum class OverlayFailure(val label: String) {
    NO_PERMISSION("无权限"),
    WRONG_TYPE("类型错")
}

/**
 * 悬浮窗统一宿主（任务书 §9.2）。
 *
 * 职责：
 * 1. 统一用 TYPE_APPLICATION_OVERLAY 建窗口；
 * 2. **不设置** LayoutParams.token（F-19：token 由系统分配，不是失败原因）；
 * 3. addView 必须 try-catch，失败按「类型错 / 无权限」归因，写日志 + DebugEvent + 中文提示；
 * 4. hide 固定顺序：先 disposeComposition()，再 removeView（反过来会泄漏）；
 * 5. 屏幕方向变化时通知内容自己重算几何。
 *
 * 线程约定：所有方法都应在主线程调用；万一是别的线程，会自动转到主线程执行并打日志。
 *
 * 安全边界（硬性要求 1）：本类只负责「加/移窗口」，
 * **谁**调用 show 必须自己保证处于前台（前台服务上下文，或 Activity 在前台）。
 * 绝不允许在 BroadcastReceiver、后台 Service 回调里调它。
 */
class OverlayHost private constructor(context: Context) : ComponentCallbacks {

    /** 只持有 applicationContext：宿主是进程级单例，持有 Activity 会直接泄漏。 */
    private val appContext: Context = context.applicationContext

    private val mainHandler = Handler(Looper.getMainLooper())

    private val displayManager: DisplayManager? =
        appContext.getSystemService(DisplayManager::class.java)

    /** 当前挂着的窗口，key 是业务 id；所有读写都在主线程。 */
    private val entries = LinkedHashMap<String, Entry>()

    /** 上一次看到的屏幕方向，用来过滤掉「字号变化」这类无关的配置回调。 */
    private var portraitNow: Boolean = isPortrait(appContext.resources.configuration)

    /**
     * 默认显示器的窗口环境（WindowManager + 给视图用的视觉上下文）。
     *
     * 任务书 §9.1 要求「显式指定 display」。公开 SDK 的 WindowManager.LayoutParams
     * 并没有 display 字段（用 javap 查 android-34 的 android.jar 可以确认），
     * 公开 API 下的等价写法就是：从「绑定到该 Display 的 Context」取 WindowManager。
     *
     * 任务 90G：这里的 Context 从 createDisplayContext 改成 **createWindowContext**。
     * 原因是 AOSP 从 Android 12 起把 displayContext 也算作「非视觉上下文」，
     * 从它取 WINDOW_SERVICE 会触发 StrictMode 的 IncorrectContextUseViolation；
     * 窗口上下文（TYPE_APPLICATION_OVERLAY）既绑定到默认显示器，又是合规的视觉上下文。
     */
    /**
     * 窗口环境**不能只建一次**。
     *
     * 真机（2026-11-24）实测：窗口上下文会把创建那一刻的显示尺寸**冻结**住 —— 手机已经转成横屏
     * （`dumpsys window displays` = ROTATION_90、3200×1440），而遮罩窗口的父容器还是
     * `frame=[0,0][1440,3200]`（竖屏），于是遮罩只盖住一块竖屏，旁边露出桌面。
     * 所以方向一变就把这里清空，下一次取用时按当前显示重建；已挂的窗口由
     * [rebuildWindowsForNewConfiguration] 重挂一次。
     */
    @Volatile
    private var windowEnvironment: WindowEnvironment? = null

    /** 取（必要时按当前显示重建）窗口环境。 */
    private fun environment(): WindowEnvironment? {
        windowEnvironment?.let { return it }
        val built = buildWindowEnvironment()
        windowEnvironment = built
        return built
    }

    /** 加窗口 / 更新窗口 / 移除窗口用的 WindowManager（与视图用的是同一个窗口上下文）。 */
    private val windowManager: WindowManager? get() = environment()?.windowManager

    /**
     * 建 ComposeView 用的**视觉上下文**（任务 90G）。
     *
     * 只把 WindowManager 换成窗口上下文还不够：真机复现发现 `View` / `ViewRootImpl`
     * 构造时会用**视图自己的 Context** 调 `ViewConfiguration.get(...)`，同样触发
     * IncorrectContextUseViolation（「ViewConfiguration needs a proper configuration」）。
     * 所以 ComposeView 也必须用窗口上下文创建；拿不到窗口上下文时才退回应用上下文。
     */
    private val viewContext: Context get() = environment()?.viewContext ?: appContext

    /** 默认显示器；拿不到就退回旧 API（仅用于日志与显式 display 尽力而为）。 */
    private val defaultDisplay: Display? by lazy {
        displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: legacyDefaultDisplay()
    }

    init {
        // 方向变化的唯一感知入口：Application 级别的配置回调（主线程触发）
        appContext.registerComponentCallbacks(this)
    }

    // ------------------------------------------------------------------
    // 对外 API
    // ------------------------------------------------------------------

    /**
     * 显示一个悬浮窗。
     *
     * @param id 业务 id，同一个 id 重复 show 会「先隐后显」（幂等，不会出现两个窗口）
     * @param content 窗口内容
     * @param params 窗口参数（px）
     */
    fun show(id: String, content: OverlayContent, params: WindowParams) {
        runOnMain {
            showOnMain(id, content, params)
        }
    }

    /**
     * 显示一个**已经建好的普通 View** 窗口（任务 90JB：隐形热区不走 Compose 宿主）。
     *
     * 为什么需要这个入口：热区是一条完全透明、不绘制任何内容的触摸条，
     * 用 ComposeView 承载它既浪费（多建一套 composition / owner），也违反「不画任何东西」的本意。
     * 窗口的权限检查、addView 归因、removeView 顺序仍然全部由本宿主统一负责，
     * 与 Compose 内容走同一套失败处理。
     *
     * 注意：这类窗口没有 [OverlayContent]，因此：
     * - 方向变化由 View 自己监听（热区注册的是应用级 ComponentCallbacks）；
     * - hide 时不会调 disposeComposition / onDestroy，只 removeView。
     *
     * @param id 业务 id
     * @param view 已经建好的视图（调用方负责它的内部状态）
     * @param params 窗口参数（px）
     */
    fun showView(id: String, view: View, params: WindowParams) {
        runOnMain {
            showViewOnMain(id, view, params)
        }
    }

    /**
     * 隐藏并销毁一个悬浮窗。
     *
     * 顺序固定：disposeComposition() → removeView → content.onDestroy()。
     */
    fun hide(id: String) {
        runOnMain {
            hideOnMain(id, "调用方 hide")
        }
    }

    /** 隐藏所有窗口（服务停止时兜底用）。 */
    fun hideAll() {
        runOnMain {
            entries.keys.toList().forEach { id -> hideOnMain(id, "hideAll") }
        }
    }

    /** 某个 id 当前是否真的挂着窗口。 */
    fun isShowing(id: String): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "isShowing($id) 不在主线程调用，结果可能不准")
        }
        return entries.containsKey(id)
    }

    /**
     * 读某个窗口当前的矩形（px）；没有显示时返回 null（任务 90G）。
     *
     * 面板飞入要先知道小条在哪条边；x/y 只能从**当前**的 layoutParams 读，
     * 因为拖动小条时改的就是它，Entry.params 只是首次显示时的快照。
     */
    fun windowBoundsPx(id: String): Rect? {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "windowBoundsPx($id) 不在主线程调用，结果可能不准")
        }
        val entry = entries[id] ?: return null
        val lp = entry.view.layoutParams as? WindowManager.LayoutParams ?: return null
        return Rect(lp.x, lp.y, lp.x + lp.width, lp.y + lp.height)
    }

    /**
     * 用「窗口参数」更新一个已显示窗口（任务 90JB：热区旋转后重排）。
     *
     * 与 [updateViewLayout] 的区别：调用方不需要自己拼 WindowManager.LayoutParams
     * （拼错 flags 会让窗口变成不可触摸 / 不接收 insets）。这里复用与 addView 相同的
     * [buildLayoutParams]，保证前后参数口径一致。
     */
    fun updateWindowParams(id: String, params: WindowParams): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "updateWindowParams($id) 不在主线程调用，已忽略")
            return false
        }
        return updateViewLayout(id, buildLayoutParams(params))
    }

    /**
     * 读某个窗口当前的内容视图（任务 90JB：面板的跟手 / 回程动画直接改它的 translationX）。
     *
     * 只给 overlay 包内部的生产代码用；返回 null 表示窗口不在。
     */
    fun contentView(id: String): View? {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "contentView($id) 不在主线程调用，结果可能不准")
        }
        return entries[id]?.view
    }

    /**
     * 只改内容视图的 translationX（任务 90JB：按住拖面板时每帧调用）。
     *
     * **为什么不 updateViewLayout**：拖动面板时窗口参数（x/y/宽高）不应变化，
     * 每帧 updateViewLayout 会让系统反复重新布局；只改视图平移既跟手又不重建布局。
     *
     * @return true = 窗口还在；false = 已不存在 / 不在主线程
     */
    fun setContentViewTranslation(id: String, translationX: Float): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "setContentViewTranslation($id) 不在主线程调用，已忽略")
            return false
        }
        val entry = entries[id] ?: return false
        entry.view.translationX = translationX
        return true
    }

    /**
     * 更新某个已显示窗口的布局参数（任务 90G：小条拖动时每帧调用）。
     *
     * **为什么放在宿主里**：内容层自己拿 WindowManager 只能拿到 Application / displayContext 的，
     * 会触发 StrictMode 的 IncorrectContextUseViolation；这里用的就是当初 addView 的那个
     * WindowManager（由窗口上下文创建），既合规又保证是同一个窗口实例。
     *
     * @return true = 窗口还在且更新成功；false = 窗口已不存在 / 不在主线程
     */
    fun updateViewLayout(id: String, params: WindowManager.LayoutParams): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "updateViewLayout($id) 不在主线程调用，已忽略")
            return false
        }
        val entry = entries[id] ?: return false
        val wm = windowManager ?: return false
        return try {
            wm.updateViewLayout(entry.view, params)
            true
        } catch (e: IllegalArgumentException) {
            // 窗口已经被移除（比如宿主正在 hide），此时更新参数没有意义
            Log.w(TAG, "更新窗口[$id]位置时窗口已不存在：${e.message}")
            false
        } catch (e: Exception) {
            Log.e(TAG, "更新窗口[$id]位置失败", e)
            false
        }
    }

    // ------------------------------------------------------------------
    // 显示 / 隐藏
    // ------------------------------------------------------------------

    /**
     * 真正加窗口的实现（已在主线程）。
     *
     * 失败时一定会：安全释放内容视图 → 归因 → 写日志 → 发 DebugEvent → 弹中文提示。
     */
    private fun showOnMain(id: String, content: OverlayContent, params: WindowParams) {
        // ① 幂等：同 id 先隐后显，避免同一业务出现两个窗口
        if (entries.containsKey(id)) {
            Log.i(TAG, "show($id)：该 id 已在显示，先隐后显")
            hideOnMain(id, "重复 show，先隐后显")
        }

        // ② 前置权限检查（§9.1：canDrawOverlays 为 true 也不代表一定能 addView，所以 ④ 仍要 try-catch）
        if (!Settings.canDrawOverlays(appContext)) {
            reportFailure(id, OverlayFailure.NO_PERMISSION, null, "Settings.canDrawOverlays() 返回 false")
            safeDestroy(content, id)
            return
        }

        val wm = windowManager
        if (wm == null) {
            reportFailure(id, OverlayFailure.WRONG_TYPE, null, "拿不到 WindowManager")
            safeDestroy(content, id)
            return
        }

        // ③ 先建内容并挂好三个 owner（Compose 三件套），此时视图还没 attach
        // 任务 90G：ComposeView 也用窗口上下文创建（View/ViewRootImpl 的 ViewConfiguration 检查同样要求视觉上下文）
        val composeHost = ComposeOverlayHost(appContext, viewContext)
        val view: ComposeView
        try {
            view = composeHost.attach(content)
        } catch (e: Exception) {
            Log.e(TAG, "show($id)：ComposeView 创建失败（三个 owner 或内容实现有问题）", e)
            reportFailure(id, OverlayFailure.WRONG_TYPE, e, "ComposeView 创建失败：${e.message}")
            safeDestroy(content, id)
            return
        }

        val layoutParams = buildLayoutParams(params)

        // ④ 加窗口：必须 try-catch，异常不能只 printStackTrace
        try {
            wm.addView(view, layoutParams)
        } catch (e: SecurityException) {
            reportFailure(id, OverlayFailure.NO_PERMISSION, e, "addView 抛 SecurityException：${e.message}")
            discard(composeHost, content, id)
            return
        } catch (e: WindowManager.BadTokenException) {
            val failure = attributeBadToken(e)
            reportFailure(id, failure, e, "addView 抛 BadTokenException：${e.message}")
            discard(composeHost, content, id)
            return
        } catch (e: Exception) {
            reportFailure(id, attribute(e), e, "addView 抛 ${e.javaClass.simpleName}：${e.message}")
            discard(composeHost, content, id)
            return
        }

        entries[id] = Entry(id, content, composeHost, view, params)
        Log.i(
            TAG,
            "show($id) 成功：type=TYPE_APPLICATION_OVERLAY(${WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY}) " +
                "尺寸=${params.widthPx}x${params.heightPx}px 位置=(${params.xPx},${params.yPx}) " +
                "flags=0x${Integer.toHexString(layoutParams.flags)}"
        )
        DebugBus.emit { DebugEvent.OverlayEvent(id, "show成功") }
    }

    /**
     * 添加「普通 View」窗口的实现（任务 90JB，已在主线程）。
     *
     * 与 [showOnMain] 共用权限检查、参数组装与失败归因；区别只是内容不是 Compose，
     * 失败时也没有 composition 需要释放。
     */
    private fun showViewOnMain(id: String, view: View, params: WindowParams) {
        if (entries.containsKey(id)) {
            Log.i(TAG, "showView($id)：该 id 已在显示，先隐后显")
            hideOnMain(id, "重复 show，先隐后显")
        }

        if (!Settings.canDrawOverlays(appContext)) {
            reportFailure(id, OverlayFailure.NO_PERMISSION, null, "Settings.canDrawOverlays() 返回 false（showView）")
            return
        }

        val wm = windowManager
        if (wm == null) {
            reportFailure(id, OverlayFailure.WRONG_TYPE, null, "拿不到 WindowManager（showView）")
            return
        }

        val layoutParams = buildLayoutParams(params)
        try {
            wm.addView(view, layoutParams)
        } catch (e: SecurityException) {
            reportFailure(id, OverlayFailure.NO_PERMISSION, e, "addView 抛 SecurityException：${e.message}")
            return
        } catch (e: WindowManager.BadTokenException) {
            val failure = attributeBadToken(e)
            reportFailure(id, failure, e, "addView 抛 BadTokenException：${e.message}")
            return
        } catch (e: Exception) {
            reportFailure(id, attribute(e), e, "addView 抛 ${e.javaClass.simpleName}：${e.message}")
            return
        }

        entries[id] = Entry(id, null, null, view, params)
        Log.i(
            TAG,
            "showView($id) 成功：type=TYPE_APPLICATION_OVERLAY(${WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY}) " +
                "尺寸=${params.widthPx}x${params.heightPx}px 位置=(${params.xPx},${params.yPx}) " +
                "flags=0x${Integer.toHexString(layoutParams.flags)} 内容=普通 View（非 Compose）"
        )
        DebugBus.emit { DebugEvent.OverlayEvent(id, "showView成功") }
    }

    /**
     * 真正移除窗口的实现（已在主线程）。
     *
     * **顺序不可换**：先 disposeComposition()，再 removeView。
     * 反过来会让 Compose 的 recomposer 在视图已经 detached 之后还活着，窗口泄漏。
     * 普通 View（任务 90JB 的热区）没有 composition，跳过第 ① 步即可。
     */
    private fun hideOnMain(id: String, reason: String): Boolean {
        val entry = entries.remove(id) ?: return false

        // ① 先释放 composition（Compose 三件套的收尾）；普通 View 没有这一步
        try {
            entry.host?.dispose()
        } catch (e: Exception) {
            Log.e(TAG, "hide($id)：disposeComposition 失败，仍继续移除窗口", e)
        }

        // ② 再移除窗口（即使上一步失败也必须移除，否则窗口会一直挂在屏幕上）
        try {
            windowManager?.removeView(entry.view)
        } catch (e: Exception) {
            // 窗口已经被系统移除（比如进程重建、显示切换）时 removeView 会抛，这不算错误
            Log.w(TAG, "hide($id)：removeView 抛 ${e.javaClass.simpleName}，窗口可能已被系统移除", e)
        }

        // ③ 内容收尾（普通 View 没有 OverlayContent）
        entry.content?.let { safeDestroy(it, id) }

        Log.i(TAG, "hide($id) 完成（$reason）")
        DebugBus.emit { DebugEvent.OverlayEvent(id, "hide") }
        return true
    }

    /**
     * 失败后的统一清理：composition 已建但没进窗口，也要按顺序拆掉。
     */
    private fun discard(host: ComposeOverlayHost, content: OverlayContent, id: String) {
        try {
            host.dispose()
        } catch (e: Exception) {
            Log.e(TAG, "show($id) 失败后释放 composition 也失败", e)
        }
        safeDestroy(content, id)
    }

    /** 内容销毁包一层：内容的 onDestroy 抛异常不能连累宿主。 */
    private fun safeDestroy(content: OverlayContent, id: String) {
        try {
            content.onDestroy()
        } catch (e: Exception) {
            Log.e(TAG, "悬浮窗[$id] 内容 onDestroy 抛异常", e)
        }
    }

    // ------------------------------------------------------------------
    // 窗口参数
    // ------------------------------------------------------------------

    /**
     * 组装 WindowManager.LayoutParams。
     *
     * 几个**故意为之**的点：
     * - 类型固定 TYPE_APPLICATION_OVERLAY（2038），Android 8+ 唯一允许的悬浮窗类型；
     * - **不设置 token**：F-19 已证实 token 由系统分配，自己设反而会 BadToken；
     * - 统一 FLAG_NOT_FOCUSABLE：悬浮窗不抢输入焦点，只接收点击；
     * - 可选 FLAG_WATCH_OUTSIDE_TOUCH：任务 10 的悬浮面板靠它收到「点面板外」；
     * - FLAG_LAYOUT_IN_SCREEN：坐标系变成「整屏左上角」，位置完全由内容按安全区算，
     *   不会被状态栏 inset 再插一脚；安全区钳制由内容负责（见 SidebarGeometry）；
     * - setFitInsetsTypes(0)：不让系统按系统栏给窗口做二次 inset，避免两套钳制打架。
     */
    private fun buildLayoutParams(params: WindowParams): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!params.touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        // 点面板外收起（任务 10）：只有明确要求的内容才加，小条不需要
        if (params.watchOutsideTouch) {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }

        val lp = WindowManager.LayoutParams(
            params.widthPx,
            params.heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = params.gravity
        lp.x = params.xPx
        lp.y = params.yPx

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 允许窗口按整屏坐标摆放，不让系统因为刘海/挖孔把窗口整体挪走；
            // 真正「不进刘海」的钳制由内容的 safeArea 负责（SidebarView.readSafeArea）。
            // 注意：LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS 是 API 30 才有的常量，
            // 所以必须放在 R 判断里（28/29 保留系统默认行为）。
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // 关闭系统按系统栏做的 fit inset：安全区由 SidebarView 自己算
            lp.setFitInsetsTypes(0)
            lp.setFitInsetsSides(0)
            applyDisplayExplicitly(lp)
        }
        return lp
    }

    /**
     * 「显式指定 display」的尽力而为。
     *
     * 公开 SDK 没有 WindowManager.LayoutParams.display 字段，所以：
     * - 真正生效的是 windowManager 取自窗口上下文（见 [buildWindowEnvironment]）；
     * - 这里再尝试反射写一次 display，写不进去也不影响功能，只记一条日志，
     *   方便以后升级 SDK 后确认字段是否已经公开。
     */
    private fun applyDisplayExplicitly(lp: WindowManager.LayoutParams) {
        val display = defaultDisplay ?: return
        try {
            val field = WindowManager.LayoutParams::class.java.getField("display")
            field.set(lp, display)
            Log.i(TAG, "已显式指定 LayoutParams.display=displayId ${display.displayId}")
        } catch (e: Throwable) {
            Log.i(TAG, "公开 SDK 无 LayoutParams.display 字段，display 由窗口上下文绑定（等价），原因：${e.javaClass.simpleName}")
        }
    }

    /**
     * 失败归因（只分两类）。
     */
    private fun attribute(error: Throwable): OverlayFailure {
        return when (error) {
            is SecurityException -> OverlayFailure.NO_PERMISSION
            is WindowManager.BadTokenException -> attributeBadToken(error)
            else -> OverlayFailure.WRONG_TYPE
        }
    }

    /**
     * BadTokenException 的细分：
     * - 消息里带 permission/denied → 缺权限（系统把 appop 问题映射成了 BadToken）；
     * - 其它（Unable to add window / invalid type）→ 类型错。
     */
    private fun attributeBadToken(error: WindowManager.BadTokenException): OverlayFailure {
        val message = error.message.orEmpty().lowercase()
        val permissionLike = message.contains("permission") ||
            message.contains("denied") ||
            message.contains("权限")
        return if (permissionLike) OverlayFailure.NO_PERMISSION else OverlayFailure.WRONG_TYPE
    }

    /**
     * 失败的统一出口：日志 + DebugEvent + 中文提示。
     *
     * 硬性要求 5：不许只 e.printStackTrace()；这里必须写清归因与用户该怎么处理。
     */
    private fun reportFailure(
        id: String,
        failure: OverlayFailure,
        error: Throwable?,
        detail: String
    ) {
        val hintRes = when (failure) {
            OverlayFailure.NO_PERMISSION -> R.string.overlay_error_no_permission
            OverlayFailure.WRONG_TYPE -> R.string.overlay_error_wrong_type
        }
        val hint = appContext.getString(hintRes)
        Log.e(TAG, "悬浮窗[$id]添加失败，归因=${failure.label}；现场=$detail；处理提示=$hint", error)
        DebugBus.emit { DebugEvent.OverlayEvent(id, "show失败-${failure.label}") }
        // 任务 15：同一归因（无权限 / 类型错）30 秒内只提示一次。
        // 不加闸门的话，没授权时每次亮屏、每次重连都会各弹一条，一晚上能刷几十条。
        // ToastGuard 内部已经处理了"非主线程 / Toast 本身抛异常"两种情况，这里不再套 try-catch。
        ToastGuard.show(appContext, "overlay_" + failure.name, hint)
    }

    // ------------------------------------------------------------------
    // 方向变化
    // ------------------------------------------------------------------

    /**
     * 屏幕方向变化：通知每个内容自己重算几何。
     *
     * 只比较方向，字号/语言变化不触发；宿主动窗口是内容自己的事（见 SidebarView）。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        val portrait = isPortrait(newConfig)
        if (portrait == portraitNow) return
        portraitNow = portrait
        Log.i(TAG, "屏幕方向变化：portrait=$portrait，通知 ${entries.size} 个悬浮窗")
        // 2026-11-24 真机实测：窗口上下文把显示尺寸冻结在创建那一刻，
        // 不重建的话横屏下的遮罩仍然是竖屏大小（旁边露出桌面）。这里先重建环境、再重挂窗口。
        rebuildWindowsForNewConfiguration()
        entries.values.forEach { entry ->
            // 普通 View（任务 90JB 的热区）自己监听 ComponentCallbacks，这里跳过
            val content = entry.content ?: return@forEach
            try {
                content.onOrientationChanged(portrait)
            } catch (e: Exception) {
                Log.e(TAG, "悬浮窗[${entry.id}] 方向变化处理失败（窗口保持原样）", e)
            }
            DebugBus.emit { DebugEvent.OverlayEvent(entry.id, "方向变化 portrait=$portrait") }
        }
    }

    /**
     * 方向变化后：按当前显示重建窗口环境，并把已挂的窗口**用同一个 View 重挂一次**。
     *
     * 只重建环境、不重挂是不够的 —— 已 addView 的窗口仍挂在旧 WindowManager 上，
     * 布局父容器还是旧方向的尺寸。重挂用的是原 View，不重建 Compose 内容，
     * 所以最多只有一帧的重排，没有「内容消失再出现」的观感。
     */
    private fun rebuildWindowsForNewConfiguration() {
        val snapshot = entries.values.toList()
        if (snapshot.isEmpty()) {
            // 没有窗口也要把环境清掉，下一次 show 才会用新方向
            windowEnvironment = null
            return
        }
        val oldWm = windowManager
        oldWm?.let { wm ->
            snapshot.forEach { entry ->
                try {
                    wm.removeViewImmediate(entry.view)
                } catch (e: Exception) {
                    Log.w(TAG, "方向变化重挂：移除 [${entry.id}] 失败（继续）", e)
                }
            }
        }
        windowEnvironment = null
        val newWm = windowManager
        if (newWm == null) {
            Log.e(TAG, "方向变化重挂失败：拿不到新的窗口环境，${snapshot.size} 个窗口已移除")
            entries.clear()
            return
        }
        var ok = 0
        snapshot.forEach { entry ->
            try {
                newWm.addView(entry.view, buildLayoutParams(entry.params))
                ok += 1
            } catch (e: Exception) {
                Log.e(TAG, "方向变化重挂 [${entry.id}] 失败", e)
            }
        }
        Log.i(TAG, "方向变化后已按新窗口环境重挂：${ok}/${snapshot.size} 个窗口（portrait=$portraitNow）")
    }

    override fun onLowMemory() {
        // 不做任何事：悬浮窗内容很小，不需要响应低内存回调
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /**
     * 取绑定到默认 Display 的 WindowManager（§9.1 的「显式指定 display」）。
     */
    private fun buildWindowEnvironment(): WindowEnvironment? {
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display == null) {
            // 没有显示器就不可能有悬浮窗：直接失败，绝不退回 Application 上下文取 WindowManager
            Log.e(TAG, "创建窗口环境失败：DisplayManager 找不到默认显示器")
            return null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 首选：窗口上下文（视觉上下文），WindowManager 与视图都用它
            try {
                val windowContext = createOverlayWindowContext(display)
                val wm = windowContext.getSystemService(WindowManager::class.java)
                if (wm != null) return WindowEnvironment(wm, windowContext)
                Log.w(TAG, "窗口上下文取不到 WindowManager，退回 displayContext")
            } catch (e: Exception) {
                // 个别 ROM 可能不允许这种建法：退回 displayContext 保功能，日志里留下原因
                Log.w(TAG, "创建窗口上下文失败，退回 displayContext（可能产生 StrictMode 提示）", e)
            }
        }
        return try {
            // API 30 以下没有窗口上下文，也没有 Android 12+ 的这条检查
            val displayContext = appContext.createDisplayContext(display)
            val wm = displayContext.getSystemService(WindowManager::class.java) ?: return null
            WindowEnvironment(wm, displayContext)
        } catch (e: Exception) {
            Log.e(TAG, "创建 WindowManager 失败", e)
            null
        }
    }

    /**
     * 建一个绑定到指定显示器的窗口上下文。
     *
     * - API 31+：createWindowContext(Display, int, Bundle)；
     * - API 30：没有「显示器版」重载，先 createDisplayContext(display) 再 createWindowContext(int, Bundle)。
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun createOverlayWindowContext(display: Display): Context {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.createWindowContext(
                display,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                null
            )
        } else {
            appContext.createDisplayContext(display).createWindowContext(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                null
            )
        }
    }

    /** 一个窗口上下文的两件套：加窗口的 WindowManager + 建视图的视觉 Context。 */
    private class WindowEnvironment(
        val windowManager: WindowManager,
        val viewContext: Context
    )

    /** 旧接口兜底：窗口上下文拿不到显示时用默认显示器。 */
    @Suppress("DEPRECATION")
    private fun legacyDefaultDisplay(): Display? {
        return try {
            windowManager?.defaultDisplay
        } catch (e: Exception) {
            Log.w(TAG, "读取 defaultDisplay 失败：${e.message}")
            null
        }
    }

    /** 不在主线程时转到主线程执行（悬浮窗只能在主线程操作）。 */
    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            Log.w(TAG, "悬浮窗操作不在主线程，已排队到主线程执行")
            mainHandler.post { block() }
        }
    }

    /**
     * 一个已显示窗口的全部状态。
     *
     * 任务 90JB 起有两种内容：
     * - Compose 内容（面板 / 遮罩 / 小条自检）：[content] 与 [host] 非空；
     * - 普通 View（隐形热区）：[content] 与 [host] 都是 null，收尾时只 removeView。
     */
    private class Entry(
        val id: String,
        val content: OverlayContent?,
        val host: ComposeOverlayHost?,
        val view: View,
        val params: WindowParams
    )

    companion object {
        /** 日志 tag：adb logcat -s OverlayHost。 */
        const val TAG: String = "OverlayHost"

        /** 进程内单例；同一个进程只允许一个宿主，避免窗口表分叉。 */
        @Volatile
        private var instance: OverlayHost? = null

        /**
         * 取进程内唯一的 [OverlayHost]。
         *
         * @param context 任意 Context，内部只留 applicationContext
         */
        fun get(context: Context): OverlayHost {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: OverlayHost(context.applicationContext).also { instance = it }
            }
        }

        /** 配置里的方向是否是竖屏（默认按竖屏处理）。 */
        private fun isPortrait(configuration: Configuration): Boolean {
            return configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        }
    }
}
