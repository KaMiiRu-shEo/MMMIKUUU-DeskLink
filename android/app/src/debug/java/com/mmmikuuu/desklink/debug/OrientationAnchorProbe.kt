package com.mmmikuuu.desklink.debug

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.overlay.OverlayContent
import com.mmmikuuu.desklink.overlay.OverlayHost
import com.mmmikuuu.desklink.overlay.WindowParams
import com.mmmikuuu.desklink.util.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 任务 90JD2：0×0 方向锚点窗口实验（**只验证，不实现**）。
 *
 * ## 这个实验要回答的唯一问题
 *
 * 「在一个 0×0、不可见、不可触摸的悬浮窗上设 screenOrientation，到底能不能让屏幕转过去？」
 *
 * 背景：90JD1 用的是「遮罩内容反向补偿」（方案 B），代价是要算补偿角度、可能 180° 颠倒。
 * 外部方案提出「方向锚点与视觉遮罩分离」：让一个不带任何视觉内容的窗口去承载方向请求，
 * 画面窗口完全不参与方向决策。这个思路成立的前提是 —— 系统真的会读悬浮窗的 screenOrientation。
 * 而 screenOrientation 本来是 **Activity 的 API**，悬浮窗设它极可能被窗口管理服务直接忽略。
 * 所以本类只做测量：依次设三种方向，把「屏幕到底转没转」原样记进 logcat，不做任何判断性推测。
 *
 * ## 明确不做的事（任务卡硬性要求）
 *
 * 1. 不改 TransitionOverlay / ModeTransitionContent / CoreService / ModeController 一行；
 * 2. **不用** wm fixed-to-user-rotation（那会把系统桌面压成中间一条，是历史硬红线）；
 * 3. 不新起前台服务、不动 foregroundServiceType、不把 configChanges 写进 Service；
 * 4. 不从非视觉上下文取 WindowManager：加/移窗口一律走 OverlayHost（它内部用窗口上下文）；
 * 5. 不写系统设置（settings put / wm 一条都没有），实验结束把两个窗口 remove 掉就干净了。
 *
 * ## 只进 debug 构建
 *
 * 本文件放在 src/debug/java/ —— **release 变体根本不会编译它**。
 * release 里存在同名同 API 的空壳（src/release/java/.../OrientationAnchorProbe.kt），
 * isAvailable() 返回 false，start() 什么都不做，所以正式包里那一行永远不出现。
 */
object OrientationAnchorProbe {

    /** 日志 tag：adb logcat -s OrientationAnchorProbe。 */
    const val TAG: String = "OrientationAnchorProbe"

    /** 锚点窗口的宿主业务 id（0×0，不画任何东西）。 */
    private const val ANCHOR_ID: String = "90jd2-anchor"

    /** 可见标记窗口的宿主业务 id（顶部横幅，用来判断「窗口还在不在」）。 */
    private const val BANNER_ID: String = "90jd2-banner"

    /** 每个「方向阶段」持续多久（毫秒）。12 秒够看清 + 截图，又不至于等到睡着。 */
    private const val PHASE_MS: Long = 12_000L

    /** 基线阶段（锚点已挂但没设方向）持续多久。 */
    private const val BASELINE_MS: Long = 4_000L

    /** 移除锚点后观察「方向是否自己恢复」的时间。 */
    private const val RESTORE_MS: Long = 6_000L

    /** 采样间隔：每 400ms 读一次显示方向，用来判断「这一阶段里到底转没转」。 */
    private const val SAMPLE_MS: Long = 400L

    /** 当前是否正在跑（同一时刻只允许一份，避免两轮实验互相打架）。 */
    @Volatile
    private var running: Boolean = false

    /** 本轮的协程作用域；手动停止 / 页面销毁时整体取消。 */
    private var scope: CoroutineScope? = null

    /** 顶部横幅的内容（持有引用才能改文字）。 */
    private var banner: BannerContent? = null

    /** 锚点窗口的内容（持有引用才能在「方向重挂」之后立刻补参数）。 */
    private var anchor: AnchorContent? = null

    /**
     * 本阶段要的 screenOrientation。
     *
     * 为什么要单独存一份：宿主在方向变化时会用**最初**的窗口参数重挂窗口，
     * 把这里设的值冲掉。重挂回调（[AnchorContent.onOrientationChanged]）是同步来的，
     * 只靠 400ms 采样去补太慢，会出现「转过去 → 参数丢 → 转回来」的来回拉扯。
     * 所以重挂一发生，就用这个字段把值立刻补回去。
     */
    @Volatile
    private var desiredOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    /** 实验结果汇总，最后一次性打到 logcat，方便整段复制进报告。 */
    private val summary = mutableListOf<String>()

    /**
     * debug 构建才可用。
     *
     * 设置页用它决定「要不要显示这一行」——release 空壳里返回 false，整行不出现。
     */
    fun isAvailable(): Boolean = true

    /**
     * 当前是否有一轮实验正在跑。
     *
     * 设置页用轮询它来刷新按钮状态：界面自己的 remember 状态在转屏重建、
     * 或者一轮跑完之后不会自动回到「空闲」，会让按钮一直停在禁用态（真机踩到过）。
     */
    fun isRunning(): Boolean = running

    /**
     * 开始一轮实验。
     *
     * 必须在设置页（前台 Activity）里调用：悬浮窗要求调用方处于前台，这是 OverlayHost 的约定。
     *
     * @param context 任意 Context，内部只用 applicationContext
     * @return true = 已经开跑；false = 上一轮还没结束
     */
    fun start(context: Context): Boolean {
        if (!isAvailable()) return false
        if (running) {
            Log.w(TAG, "上一轮实验还在跑，忽略这次点击")
            return false
        }
        running = true
        summary.clear()
        val appContext = context.applicationContext
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = newScope
        newScope.launch {
            try {
                runExperiment(appContext)
            } catch (e: Exception) {
                Log.e(TAG, "实验过程抛异常，仍会清理窗口", e)
            } finally {
                // 无论正常结束、异常还是被取消，都必须把窗口全摘掉（任务要求 5：确认无残留）
                cleanup(appContext)
                running = false
                scope = null
            }
        }
        return true
    }

    /** 手动停止（页面销毁时调用）：取消协程，finally 里的 cleanup 会摘掉全部窗口。 */
    fun stop() {
        scope?.cancel()
        scope = null
    }

    // ------------------------------------------------------------------
    // 实验主流程
    // ------------------------------------------------------------------

    /**
     * 依次跑：基线 → ①LANDSCAPE → ②LOCKED → ③PORTRAIT → 移除锚点观察恢复。
     *
     * 每个阶段都做三件事：设方向 → 每 400ms 采一次显示方向 → 阶段结束时给结论。
     */
    private suspend fun runExperiment(appContext: Context) {
        val host = OverlayHost.get(appContext)
        val displayManager = appContext.getSystemService(DisplayManager::class.java)

        Log.i(TAG, "===== 90JD2 方向锚点实验开始 =====")
        Log.i(
            TAG,
            "设备：_build=" + android.os.Build.MODEL + " / Android " + android.os.Build.VERSION.RELEASE
        )
        val baselineRotation = currentRotation(displayManager)
        val baselineOrientation = currentOrientationWord(appContext)
        Log.i(
            TAG,
            "实验前基线：显示旋转=" + baselineRotation + "（" + degreesOf(baselineRotation) + "°），" +
                "应用配置=" + baselineOrientation + "；此时**还没有任何实验窗口**"
        )
        summary += "实验前基线：显示旋转=" + baselineRotation + "（" + degreesOf(baselineRotation) +
            "°），应用配置=" + baselineOrientation + "，无实验窗口"

        // ① 先立可见标记：顶部横幅。它让使用者随时知道「实验窗口还在、现在是第几步」
        val bannerContent = BannerContent()
        banner = bannerContent
        host.show(
            BANNER_ID,
            bannerContent,
            WindowParams(
                widthPx = ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx = Dp.px(appContext, 112),
                gravity = Gravity.TOP,
                touchable = false
            )
        )
        updateBanner("准备中", 0, baselineRotation)

        // ② 再立 0×0 锚点窗：先按「不指定方向」建出来，阶段里再逐个改
        val anchorContent = AnchorContent { reapplyAnchorAfterRebuild(appContext) }
        anchor = anchorContent
        host.show(
            ANCHOR_ID,
            anchorContent,
            WindowParams(
                widthPx = 0,
                heightPx = 0,
                gravity = Gravity.TOP or Gravity.START,
                touchable = false
            )
        )
        // 建完立刻确认它的真实窗口参数（0×0、三个 flag），并写进日志当证据
        logAnchorParams(host, "锚点窗口刚建好（未设方向）")

        // ③ 基线：锚点已经挂着，但 screenOrientation = UNSPECIFIED（等于不请求任何方向）
        runPhase(
            host = host,
            appContext = appContext,
            displayManager = displayManager,
            label = "基线：锚点已存在但未设方向",
            orientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            durationMs = BASELINE_MS
        )

        // ④ 三种方向各来一遍
        runPhase(
            host = host,
            appContext = appContext,
            displayManager = displayManager,
            label = "① LANDSCAPE（强制横屏）",
            orientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            durationMs = PHASE_MS
        )
        runPhase(
            host = host,
            appContext = appContext,
            displayManager = displayManager,
            label = "② LOCKED（锁定当前方向）",
            orientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED,
            durationMs = PHASE_MS
        )
        runPhase(
            host = host,
            appContext = appContext,
            displayManager = displayManager,
            label = "③ PORTRAIT（强制竖屏）",
            orientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            durationMs = PHASE_MS
        )

        // ⑤ 移除锚点，观察方向是否「自己回到原样」（A 级判定的必要条件：不留后遗症）
        Log.i(TAG, "移除锚点窗口（只留横幅），观察方向是否恢复")
        host.hide(ANCHOR_ID)
        val beforeRestore = currentRotation(displayManager)
        var restoreChanged = false
        var last = beforeRestore
        val restoreStart = SystemClock.elapsedRealtime()
        while (currentCoroutineContext()[Job]?.isActive != false) {
            val used = SystemClock.elapsedRealtime() - restoreStart
            if (used >= RESTORE_MS) break
            delay(SAMPLE_MS)
            val now = currentRotation(displayManager)
            if (now != last) {
                restoreChanged = true
                Log.i(TAG, "移除锚点后显示方向变化：" + last + " → " + now)
                last = now
            }
            updateBanner(
                "④ 锚点已移除（观察是否恢复）",
                ((RESTORE_MS - used) / 1000L).toInt(),
                now
            )
        }
        val afterRestoreRotation = currentRotation(displayManager)
        Log.i(
            TAG,
            "移除锚点后：旋转=" + afterRestoreRotation + "（" + degreesOf(afterRestoreRotation) + "°），" +
                "期间是否变化=" + (if (restoreChanged) "是" else "否") +
                "；应用配置=" + currentOrientationWord(appContext)
        )
        summary += "移除锚点后：旋转=" + afterRestoreRotation + "（" +
            degreesOf(afterRestoreRotation) + "°），期间变化=" + (if (restoreChanged) "是" else "否")

        Log.i(TAG, "===== 90JD2 摘要（可直接复制进报告） =====")
        summary.forEach { Log.i(TAG, "90JD2| " + it) }
        Log.i(TAG, "===== 90JD2 摘要结束 =====")
    }

    /**
     * 跑一个「方向阶段」。
     *
     * 做的事：改锚点的 screenOrientation → 每 400ms 采样一次显示方向 → 结束时给结论。
     * 结论只陈述事实（转没转、何时转），不替使用者下判断。
     */
    private suspend fun runPhase(
        host: OverlayHost,
        appContext: Context,
        displayManager: DisplayManager?,
        label: String,
        orientation: Int,
        durationMs: Long
    ) {
        val applied = applyAnchorOrientation(host, orientation, label)
        val startRotation = currentRotation(displayManager)
        val startOrientation = currentOrientationWord(appContext)
        Log.i(
            TAG,
            "阶段开始：" + label + "；screenOrientation=" + orientationName(orientation) +
                "（" + orientation + "），锚点参数已提交=" + applied +
                "；起始旋转=" + startRotation + "（" + degreesOf(startRotation) + "°）" +
                "，起始应用配置=" + startOrientation
        )

        var changes = 0
        var lastRotation = startRotation
        var lastOrientation = startOrientation
        val startedAt = SystemClock.elapsedRealtime()
        while (currentCoroutineContext()[Job]?.isActive != false) {
            val used = SystemClock.elapsedRealtime() - startedAt
            if (used >= durationMs) break
            delay(SAMPLE_MS)
            // OverlayHost 在方向变化时会「removeViewImmediate + addView」重挂窗口，
            // 重挂用的是最初那份窗口参数 —— 我们设的 screenOrientation 会被冲掉。
            // 这里每轮核对一次：被冲掉就补回去，并**把这件事记进日志**（它本身就是一条证据）。
            ensureAnchorOrientation(host, orientation, label)
            val nowRotation = currentRotation(displayManager)
            val nowOrientation = currentOrientationWord(appContext)
            if (nowRotation != lastRotation) {
                changes += 1
                Log.i(
                    TAG,
                    "阶段内旋转变化：" + lastRotation + " → " + nowRotation +
                        "（" + degreesOf(lastRotation) + "° → " + degreesOf(nowRotation) + "°）@ +" + used + "ms"
                )
                lastRotation = nowRotation
            }
            if (nowOrientation != lastOrientation) {
                changes += 1
                Log.i(TAG, "阶段内应用配置变化：" + lastOrientation + " → " + nowOrientation + " @ +" + used + "ms")
                lastOrientation = nowOrientation
            }
            updateBanner(label, ((durationMs - used) / 1000L).toInt(), nowRotation)
        }

        val endRotation = currentRotation(displayManager)
        val endOrientation = currentOrientationWord(appContext)
        val turned = endRotation != startRotation
        val conclusion = "阶段结束：" + label + "；屏幕是否转=" + turned +
            "；旋转 " + startRotation + "→" + endRotation +
            "（" + degreesOf(startRotation) + "°→" + degreesOf(endRotation) + "°）" +
            "；应用配置 " + startOrientation + "→" + endOrientation +
            "；阶段内变化次数=" + changes
        Log.i(TAG, conclusion)
        summary += conclusion
    }

    // ------------------------------------------------------------------
    // 锚点窗口的 screenOrientation
    // ------------------------------------------------------------------

    /**
     * 把 screenOrientation 写到 0×0 锚点窗口上。
     *
     * **怎么拿到窗口参数**：OverlayHost 负责 addView，加完之后视图的 layoutParams
     * 就是这份窗口真实的 LayoutParams；改完再走宿主的 updateViewLayout 提交
     * （这样仍然用宿主那个窗口上下文的 WindowManager，不自己去取 WINDOW_SERVICE）。
     *
     * 同时补齐任务要求的三个 flag：NOT_FOCUSABLE / NOT_TOUCHABLE / NOT_TOUCH_MODAL
     * （宿主默认给前两个，NOT_TOUCH_MODAL 由这里补）。
     *
     * @return true = 参数真的提交进系统了
     */
    private fun applyAnchorOrientation(
        host: OverlayHost,
        orientation: Int,
        label: String
    ): Boolean {
        val view = host.contentView(ANCHOR_ID)
        if (view == null) {
            Log.e(TAG, "取不到锚点窗口的视图，无法设置方向（阶段=" + label + "）")
            return false
        }
        val lp = view.layoutParams as? WindowManager.LayoutParams
        if (lp == null) {
            Log.e(TAG, "锚点窗口的 layoutParams 不是 WindowManager.LayoutParams，无法设置方向（阶段=" + label + "）")
            return false
        }
        lp.flags = lp.flags or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        lp.screenOrientation = orientation
        desiredOrientation = orientation
        val ok = host.updateViewLayout(ANCHOR_ID, lp)
        Log.i(
            TAG,
            "锚点参数已提交（阶段=" + label + "）：screenOrientation=" +
                orientationName(orientation) + "（" + orientation + "），flags=0x" +
                Integer.toHexString(lp.flags) + "，尺寸=" + lp.width + "x" + lp.height +
                "，成功=" + ok
        )
        return ok
    }

    /**
     * 核对锚点窗口当前的 screenOrientation 是否还是本阶段要的值。
     *
     * 为什么需要：宿主（OverlayHost）在方向变化时会把已挂窗口「先移除、再用**最初**那份
     * WindowParams 重挂」。重挂之后 screenOrientation 必然回到 0，如果不补，
     * 这一阶段的结论就会被「参数被冲掉」污染 —— 到底是系统忽略了方向请求，还是我们根本没在请求，
     * 就分不清了。所以这里每 400ms 核一次，冲掉就补回，并写明「被重挂冲掉了」。
     */
    private fun ensureAnchorOrientation(host: OverlayHost, orientation: Int, label: String) {
        val view = host.contentView(ANCHOR_ID) ?: return
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        if (lp.screenOrientation == orientation) return
        Log.i(
            TAG,
            "锚点参数被方向重挂冲掉了（当前=" + lp.screenOrientation + "，应为=" + orientation +
                "），已按本阶段重新设置（阶段=" + label + "）"
        )
        applyAnchorOrientation(host, orientation, label)
    }

    /**
     * 方向重挂之后立刻把 screenOrientation 补回去。
     *
     * 调用时机：宿主把窗口「移除再用最初参数加回来」之后，会回调内容的 onOrientationChanged。
     * 那一刻窗口参数已经回到 0（UNSPECIFIED），我们在这里立刻重设，
     * 把「参数丢失」的窗口期压到一帧级，避免屏幕在两种方向之间来回拉锯。
     *
     * 用 post 而不是直接改：onOrientationChanged 是在视图布局过程中被调用的，
     * 这时候直接 updateViewLayout 可能在布局流程里再触发一次布局。
     */
    private fun reapplyAnchorAfterRebuild(appContext: Context) {
        if (!running) return
        val host = OverlayHost.get(appContext)
        val view = host.contentView(ANCHOR_ID) ?: return
        view.post {
            val lp = view.layoutParams as? WindowManager.LayoutParams ?: return@post
            if (lp.screenOrientation == desiredOrientation) return@post
            Log.i(
                TAG,
                "方向重挂后立刻补回锚点参数：当前=" + lp.screenOrientation +
                    "，应=" + desiredOrientation + "（" + orientationName(desiredOrientation) + "）"
            )
            applyAnchorOrientation(host, desiredOrientation, "重挂补参数")
        }
    }

    /** 把锚点窗口建好之后的真实参数写进日志（证明它是 0×0、是覆盖层类型、三个 flag 都在）。 */
    private fun logAnchorParams(host: OverlayHost, reason: String) {
        val view = host.contentView(ANCHOR_ID)
        val lp = view?.layoutParams as? WindowManager.LayoutParams
        if (lp == null) {
            Log.e(TAG, reason + "：读不到窗口参数")
            return
        }
        Log.i(
            TAG,
            reason + "：type=" + lp.type +
                "（TYPE_APPLICATION_OVERLAY=" + WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY + "），" +
                "尺寸=" + lp.width + "x" + lp.height + "px，flags=0x" + Integer.toHexString(lp.flags) + "，" +
                "不可聚焦=" + (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0) + "，" +
                "不可触摸=" + (lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0) + "，" +
                "NOT_TOUCH_MODAL=" + (lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0) + "，" +
                "screenOrientation=" + lp.screenOrientation
        )
    }

    // ------------------------------------------------------------------
    // 窗口收尾
    // ------------------------------------------------------------------

    /**
     * 摘掉所有实验窗口。
     *
     * 顺序与 OverlayHost 的约定一致（宿主内部先 disposeComposition 再 removeView）。
     * 重复调用安全：宿主对不存在的 id 直接返回 false。
     */
    private fun cleanup(appContext: Context) {
        val host = OverlayHost.get(appContext)
        host.hide(ANCHOR_ID)
        host.hide(BANNER_ID)
        banner = null
        anchor = null
        desiredOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        Log.i(
            TAG,
            "实验结束：锚点窗口还在=" + host.isShowing(ANCHOR_ID) +
                "，横幅还在=" + host.isShowing(BANNER_ID) +
                "；本次没有写过任何系统设置（user_rotation / accelerometer_rotation / wm 都没动）"
        )
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 顶部横幅的文字：阶段名 + 剩余秒数 + 当前旋转，使用者一眼就能对上口令。 */
    private fun updateBanner(label: String, remainSec: Int, rotation: Int) {
        val text = "90JD2 方向锚点实验（看到这条横幅 = 实验窗口还在）\n" +
            "阶段：" + label + "\n" +
            "剩余 " + remainSec.coerceAtLeast(0) + " 秒" +
            "　当前旋转：" + rotation + "（" + degreesOf(rotation) + "°）"
        banner?.text?.value = text
    }

    /** 读默认显示器的当前旋转（0/1/2/3）。读不到返回 -1，绝不猜。 */
    private fun currentRotation(displayManager: DisplayManager?): Int {
        return try {
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: -1
        } catch (e: Exception) {
            Log.w(TAG, "读取显示旋转失败：" + e.message)
            -1
        }
    }

    /** 应用侧看到的配置方向（竖屏 / 横屏），用来说明「窗口上下文有没有跟着转」。 */
    private fun currentOrientationWord(appContext: Context): String {
        return when (appContext.resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> "横屏"
            Configuration.ORIENTATION_PORTRAIT -> "竖屏"
            else -> "未定"
        }
    }

    /** ROTATION_* 常量对应的角度（只用于日志，别拿来算补偿）。 */
    private fun degreesOf(rotation: Int): Int = when (rotation) {
        Surface.ROTATION_0 -> 0
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> -1
    }

    /** screenOrientation 的英文常量名，日志里既写名字也写数值。 */
    private fun orientationName(orientation: Int): String = when (orientation) {
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED -> "UNSPECIFIED"
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> "LANDSCAPE"
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> "PORTRAIT"
        ActivityInfo.SCREEN_ORIENTATION_LOCKED -> "LOCKED"
        else -> "OTHER"
    }

    // ------------------------------------------------------------------
    // 两个窗口内容
    // ------------------------------------------------------------------

    /**
     * 锚点窗口的内容：**什么都不画**。
     *
     * 用 OverlayContent 而不是普通 View，是为了让视图由 OverlayHost 的**窗口上下文**创建
     * （宿主调 onCreate(ctx) 时传的就是窗口上下文），满足「不从非视觉上下文取 WindowManager」。
     * 0×0 已经在窗口参数里定死，这里即使有内容也看不见。
     */
    private class AnchorContent(
        /** 方向重挂之后要立刻做的事（把 screenOrientation 补回去）。 */
        private val onRebuilt: () -> Unit
    ) : OverlayContent {
        override fun onCreate(ctx: Context): ComposeView {
            val view = ComposeView(ctx)
            view.setContent { /* 故意留空：锚点窗口只承载 screenOrientation，不画任何东西 */ }
            return view
        }

        override fun onOrientationChanged(portrait: Boolean) {
            // 宿主刚刚把窗口「移除 + 用最初参数重挂」，screenOrientation 已被冲掉。
            // 这里立刻补回去 —— 这是「锚点方案能不能用」的关键工程细节，不是可选项。
            Log.i(TAG, "锚点窗口收到方向变化：portrait=" + portrait + "，准备补回 screenOrientation")
            onRebuilt()
        }

        override fun onDestroy() = Unit
    }

    /** 顶部横幅：半透明红底 + 白字，用来判断「实验窗口还在不在、现在是第几步」。 */
    private class BannerContent : OverlayContent {

        /** 横幅文字；Compose 读到变化就重绘。 */
        val text = mutableStateOf("90JD2 方向锚点实验")

        override fun onCreate(ctx: Context): ComposeView {
            val view = ComposeView(ctx)
            view.setContent {
                val current = text.value
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xF2B00020))
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    Text(
                        text = current,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 22.sp
                    )
                }
            }
            return view
        }

        override fun onOrientationChanged(portrait: Boolean) {
            // 横幅跟着窗口重排，不需要自己改内容
        }

        override fun onDestroy() = Unit
    }
}
