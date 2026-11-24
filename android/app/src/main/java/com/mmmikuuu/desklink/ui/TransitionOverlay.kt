@file:android.annotation.SuppressLint("ExifInterface")

package com.mmmikuuu.desklink.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.core.WakeController
import com.mmmikuuu.desklink.core.WakeState
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.AppearanceConfig
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
import com.mmmikuuu.desklink.mode.ModeTransitionTarget
import com.mmmikuuu.desklink.mode.ModeTransitionWait
import com.mmmikuuu.desklink.overlay.OverlayContent
import com.mmmikuuu.desklink.overlay.OverlayHost
import com.mmmikuuu.desklink.overlay.WindowParams
import com.mmmikuuu.desklink.ui.theme.Tokens
import com.mmmikuuu.desklink.util.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 日志 tag：`adb logcat -s TransitionOverlay`。 */
private const val TAG = "TransitionOverlay"

/** Intent 里存过渡页模式（wake / shutdown）。 */
private const val EXTRA_MODE = "extra_transition_mode"

/** Intent 里存标题（来自 TransitionConfig.title）。 */
private const val EXTRA_TITLE = "extra_transition_title"

/** Intent 里存副标题（来自 TransitionConfig.subtitle）。 */
private const val EXTRA_SUBTITLE = "extra_transition_subtitle"

/**
 * Intent 里存背景图 URI。
 *
 * 任务 24 起优先放 `appearance.transitionBackgroundUri`；该字段为空时退回旧的
 * `TransitionConfig.imageUri`（迁移只做复制、旧字段不删，见台账 21I）。
 */
private const val EXTRA_IMAGE_URI = "extra_transition_image_uri"

/** Intent 里存蒙层强度（%，来自 appearance.scrimPercent，0–80）。 */
private const val EXTRA_SCRIM_PERCENT = "extra_transition_scrim_percent"

/** Intent 里存动效（来自 TransitionConfig.effect；目前只按 fade 播放）。 */
private const val EXTRA_EFFECT = "extra_transition_effect"

/** Intent 里存关机动画时长（毫秒）。 */
private const val EXTRA_SHUTDOWN_MS = "extra_transition_shutdown_ms"

/**
 * Intent 里存「点开机时 WakeController 已经走到第几轮会话」。
 *
 * 过渡页用它过滤掉上一轮留下的终态：StateFlow 订阅时会立刻收到一个当前值，
 * 如果上一轮是「成功 / 超时」，不比较会话号就会把旧结论当成这一次的结论。
 */
private const val EXTRA_BASELINE_SESSION = "extra_transition_baseline_session"

/** 标题字号（sp）。TransitionConfig 没有字号字段，见报告 §偏离说明。 */
private const val TITLE_SIZE_SP = 28f

/** 副标题字号（sp）。 */
private const val SUBTITLE_SIZE_SP = 16f

/** 失败原因字号（sp）。 */
private const val REASON_SIZE_SP = 16f

/** 背景图读不到时的说明字号（sp）。 */
private const val NOTE_SIZE_SP = 14f

// 蒙层下限（有图时至少 35%）只有一处定义：ui/ModeTransitionContent.kt 的
// ModeTransitionStyle.MIN_IMAGE_SCRIM_PERCENT（任务 90IA 起，任务 13 的过渡页与模式遮罩共用）。

/**
 * 过渡页（任务 13，任务书 §10）。
 *
 * ### 它是什么
 * 用户点「开机」后要等 20–60 秒，这段时间不能只转圈。本 Activity 是一张
 * **透明主题**（`Theme.Translucent.NoTitleBar`）的全屏过场页：
 * - 背景：优先用 `appearance.transitionBackgroundUri`，为空再退回旧的 `transition.imageUri`；
 *   有图走 `fitCenter`（留边填令牌底色）+ 可读性蒙层，无图则令牌底色 + 标题；
 *   颜色一律取 `Tokens`，不依赖 Activity 的 MaterialTheme；
 * - 内容：标题 + 副标题（默认「正在唤醒电脑…」）；
 * - 开机：监听 [WakeController] 的终态，成功立刻淡出 `finish()`，失败显示原因 +「重试」「取消」；
 * - 关机：按 `shutdownDurationMs` 到点自动淡出 `finish()`，**没有任何跳过按钮**（任务书 §19）。
 *
 * ### 三条硬约束
 * 1. **不做网络请求**：只订阅 [WakeController.state] 这个内存状态流，发包 / 端口轮询全在它自己的 IO 作用域里；
 * 2. **不许整图进内存**：解码前先 `inJustDecodeBounds`，再按 View 尺寸算 `inSampleSize`（[TransitionRules]），
 *    `onDestroy` 里把 Bitmap 回收、把 imageUri 置空；
 * 3. **不设全屏 flag**：只加 `FLAG_KEEP_SCREEN_ON`（等待 20–60 秒时别自动熄屏），
 *    不加 `FLAG_FULLSCREEN` / `SYSTEM_UI_FLAG_FULLSCREEN`，通知横幅与来电能自然盖在上面。
 *
 * ### 为什么图片加载写在这里而不是 Compose
 * 这是一个只有几行文字的过场页，用平台 View 比 Compose 少一层重组与依赖；
 * 淡入淡出直接走 `ViewPropertyAnimator`，没有动画资源、也没有第三方库。
 *
 * ### 为什么抑制 ExifInterface 的 lint 警告
 * 照片方向用平台自带的 `android.media.ExifInterface` 读（API 24 起就支持 InputStream，
 * 本项目 minSdk 26 完全够用）。lint 建议换成 `androidx.exifinterface`，但铁律 6 规定
 * 不许新增 AndroidX 依赖，所以这里是**有意**保留平台实现，只屏蔽这一条警告。
 */
class TransitionOverlay : Activity() {

    /** 当前模式；onCreate 里从 Intent 解析，解析失败直接关闭。 */
    private var mode: TransitionMode = TransitionMode.WAKE

    /** 从 Intent 解析出来的一次性显示配置。 */
    private var snapshot: TransitionSnapshot? = null

    /** 根布局：背景色 + 图片 + 居中文字，三层都挂在它上面。 */
    private var root: FrameLayout? = null

    /** `fitCenter` 的背景图；没有图时保持 GONE。 */
    private var imageView: ImageView? = null

    /** 背景图上的可读性蒙层；无图或图片读取失败时保持 GONE。 */
    private var scrimView: View? = null

    /** 标题：等待时是「正在唤醒电脑…」，失败时是「唤醒失败」。 */
    private var titleView: TextView? = null

    /** 副标题；配置为空时整行不显示。 */
    private var subtitleView: TextView? = null

    /** 背景图读取失败时的一行说明（不影响纯色背景继续显示）。 */
    private var imageErrorView: TextView? = null

    /** 失败原因（两行中文里的第二行）。 */
    private var failureReasonView: TextView? = null

    /** 失败态才显示的按钮行：重试 / 取消。 */
    private var buttonRow: LinearLayout? = null

    private var retryButton: Button? = null

    private var cancelButton: Button? = null

    /** 当前正在显示的 Bitmap；`onDestroy` 里必须回收并置空（硬性要求 5）。 */
    private var displayedBitmap: Bitmap? = null

    /**
     * 刚在 IO 线程解码完、还没来得及交给主线程的 Bitmap。
     *
     * 存在的意义：Activity 可能在解码途中被关掉（如用户按返回）。用这个字段先「接住」
     * 解出来的图，`onDestroy` 就能把它回收，不依赖 GC。
     */
    @Volatile
    private var pendingBitmap: Bitmap? = null

    /** 当前背景图 URI；`onDestroy` 里置空（硬性要求 5）。 */
    private var imageUri: Uri? = null

    /** 是否已经在淡出：防止「成功」与「超时」同时到达时 finish 两次。 */
    private var closing = false

    /** Activity 是否已经销毁：解码线程用它决定要不要回收刚解码出来的 Bitmap。 */
    @Volatile
    private var released = false

    /** 本次点击对应的唤醒会话基线（重试时更新）。 */
    private var baselineSessionId: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 只用来收集 WakeState 与跑图片解码；onDestroy 整体取消。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 关机模式到点的收尾。 */
    private val shutdownFinish = Runnable {
        Log.i(TAG, "关机过渡页到时（${snapshot?.shutdownDurationMs}ms），自动淡出关闭，不提供跳过入口")
        dismissWithFade()
    }

    /** 唤醒结果的安全网：60 秒总时长之外再等 15 秒，避免页面永远停在等待态。 */
    private val wakeWatchdog = Runnable {
        if (closing) return@Runnable
        Log.w(TAG, "等待唤醒结果超过 ${TransitionRules.WAKE_WATCHDOG_MS}ms，按失败处理（安全网）")
        showFailure(getString(R.string.transition_failed_no_result))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeInstances += 1

        val parsedMode = TransitionMode.fromValue(intent.getStringExtra(EXTRA_MODE))
        if (parsedMode == null) {
            Log.e(TAG, "过渡页缺少或收到非法的模式参数，直接关闭（不显示空白页）")
            finish()
            return
        }
        mode = parsedMode
        val parsedSnapshot = TransitionSnapshot.read(this, intent, mode)
        snapshot = parsedSnapshot
        baselineSessionId = parsedSnapshot.baselineSessionId

        // 自己用淡入淡出，禁掉系统默认的 Activity 转场，避免「先白闪一下再淡入」
        overridePendingTransition(0, 0)

        // 只加「保持屏幕常亮」：它和全屏无关，是为了 20–60 秒等待里别让屏幕自动熄灭。
        // 不设全屏 flag：通知横幅与来电要能自然压在过渡页上面（任务书 §10）。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val effectToPlay = TransitionRules.normalizeEffect(parsedSnapshot.effect)
        if (!TransitionRules.isSupportedEffect(parsedSnapshot.effect)) {
            Log.i(
                TAG,
                "动效「${parsedSnapshot.effect}」暂不支持，按 $effectToPlay 处理（任务 13 只实现淡入淡出）"
            )
        }

        val rootView = buildViews(parsedSnapshot)
        root = rootView
        setContentView(rootView)
        startEnterAnimation()

        when (mode) {
            TransitionMode.WAKE -> {
                observeWakeResult()
                armWakeWatchdog()
            }

            TransitionMode.SHUTDOWN -> armShutdownFinish(parsedSnapshot.shutdownDurationMs)
        }

        val backgroundImageUri = parsedSnapshot.imageUri
        if (backgroundImageUri != null) {
            // 等一帧再解码：这时 ImageView 才有真实宽高，采样倍数才按「View 尺寸」算
            rootView.post { startImageLoad(backgroundImageUri) }
        }

        Log.i(
            TAG,
            "过渡页已显示：mode=${mode.value}，背景=${if (parsedSnapshot.imageUri == null) "纯色" else "已选图片"}，" +
                "标题=「${parsedSnapshot.title}」，动效=${parsedSnapshot.effect}，当前会话基线=$baselineSessionId"
        )
        RingLog.info(
            TAG,
            if (mode == TransitionMode.WAKE) "开机过渡页已显示（等待电脑就绪）" else "关机过渡页已显示（到点自动关闭）"
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 正常不会走到这里（同一时刻只允许一张过渡页）。真走到了也不重开，保持当前这一张。
        Log.w(TAG, "过渡页收到新的 Intent，本次忽略：${intent.getStringExtra(EXTRA_MODE)}")
    }

    override fun onDestroy() {
        released = true
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root?.animate()?.cancel()
        // 显式断开 ImageView 对 Bitmap 的引用，再回收 Bitmap；两步顺序不能反
        imageView?.setImageDrawable(null)
        imageView?.setImageBitmap(null)
        displayedBitmap?.let { bitmap ->
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        displayedBitmap = null
        pendingBitmap?.let { bitmap ->
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        pendingBitmap = null

        // 硬性要求 5：finish() 后释放 Bitmap 与 imageUri 的临时引用
        imageUri = null
        root = null
        imageView = null
        scrimView = null
        titleView = null
        subtitleView = null
        imageErrorView = null
        failureReasonView = null
        buttonRow = null
        retryButton = null
        cancelButton = null

        activeInstances = (activeInstances - 1).coerceAtLeast(0)
        Log.i(TAG, "过渡页已关闭：Bitmap 与 imageUri 的临时引用已释放")
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // 布局
    // ------------------------------------------------------------------

    /**
     * 建整张过渡页。
     *
     * 结构固定四层（没有 XML 布局文件、没有 drawable 资源）：
     * ```
     * FrameLayout（令牌底色）
     *  ├─ ImageView（fitCenter，有图时才显示）
     *  ├─ View（可读性蒙层，只有有图时才显示）
     *  └─ LinearLayout（居中：标题 / 副标题 / 说明 / 失败原因 / 按钮）
     * ```
     * 蒙层是任务 24 新加的：它保证白字压在浅色照片上仍然读得清。
     */
    private fun buildViews(snapshot: TransitionSnapshot): FrameLayout {
        val container = FrameLayout(this).apply {
            // 任务 24：底色不再读配置里的十六进制，统一用令牌的方向 A 近黑页底。
            // fitCenter 的留边也由它填充；颜色取 Tokens，不依赖 Activity 的 MaterialTheme。
            setBackgroundColor(Tokens.Dark.page.toArgb())
        }

        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            // 图片之外的留边由根布局的令牌底色填充（不拉伸、不裁剪）
        }
        container.addView(
            image,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        imageView = image

        // 任务 24：图片上压一层可读性蒙层（在图片之上、文字之下）。
        // 无图时直接 GONE：令牌底色已经够深，不需要再压一层。
        val scrim = View(this).apply {
            setBackgroundColor(
                Tokens.Dark.page
                    .copy(alpha = snapshot.scrimAlphaValue)
                    .toArgb()
            )
            visibility = if (snapshot.imageUri == null) View.GONE else View.VISIBLE
        }
        container.addView(
            scrim,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        scrimView = scrim

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(24), dp(32), dp(24))
        }

        val title = TextView(this).apply {
            // 主文字色：令牌 ink（深色侧 #F2F6FA），与 DESIGN.md 的主文档一致
            setTextColor(Tokens.Dark.ink.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TITLE_SIZE_SP)
            // 标题字体（任务 19）：28sp 是字阶里的「展示档」，换霞鹜文楷子集；
            // 读不到字体时退回原来的系统粗体，过渡页不能因为字体问题白屏。
            val customTypeface = titleTypeface()
            typeface = customTypeface ?: Typeface.DEFAULT_BOLD
            // 楷体只有 Regular 一档：字体读到后用合成粗体补回「标题压得住」的分量。
            // 注意这里不能用 Typeface.create(字体, BOLD)——那会把自定义字体丢掉、退回系统黑体
            // （真机实测：过渡页标题曾经因此仍是黑体）。系统粗体本身已经够粗，不再叠合成粗体。
            paint.isFakeBoldText = customTypeface != null
            gravity = Gravity.CENTER
            // 图片背景可能是浅色，加一层文字阴影保证白字始终能看清（不额外盖遮罩）
            setShadowLayer(8f, 0f, 3f, Tokens.Legacy.textShadow.toArgb())
            setLineSpacing(0f, 1.15f)
            text = snapshot.title
        }
        titleView = title
        content.addView(
            title,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val subtitle = TextView(this).apply {
            setTextColor(Tokens.Legacy.overlayText.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, SUBTITLE_SIZE_SP)
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Tokens.Legacy.textShadow.toArgb())
            setLineSpacing(0f, 1.15f)
            text = snapshot.subtitle
            visibility = if (snapshot.subtitle.isBlank()) View.GONE else View.VISIBLE
        }
        subtitleView = subtitle
        content.addView(
            subtitle,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        )

        val imageError = TextView(this).apply {
            setTextColor(Tokens.Legacy.overlayText.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, NOTE_SIZE_SP)
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Tokens.Legacy.textShadow.toArgb())
            text = getString(R.string.transition_image_load_failed)
            visibility = View.GONE
        }
        imageErrorView = imageError
        content.addView(
            imageError,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        )

        val reason = TextView(this).apply {
            // 失败原因与标题同档：令牌主文色，压在蒙层 / 令牌底上仍然清晰
            setTextColor(Tokens.Dark.ink.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, REASON_SIZE_SP)
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Tokens.Legacy.textShadow.toArgb())
            setLineSpacing(0f, 1.2f)
            visibility = View.GONE
        }
        failureReasonView = reason
        content.addView(
            reason,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        )

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        buttonRow = buttons
        val retry = buildActionButton(getString(R.string.transition_retry), PRIMARY_BUTTON) {
            retryWake()
        }
        val cancel = buildActionButton(getString(R.string.transition_cancel), SECONDARY_BUTTON) {
            cancelWaiting()
        }
        retryButton = retry
        cancelButton = cancel
        buttons.addView(retry)
        buttons.addView(
            cancel,
            LinearLayout.LayoutParams(dp(132), dp(48)).apply { marginStart = dp(16) }
        )
        content.addView(
            buttons,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(24) }
        )

        container.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        return container
    }

    /** 失败态用的一个按钮：代码画圆角背景，不新增 drawable 资源。 */
    private fun buildActionButton(text: String, color: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            // 按钮文字：令牌主文色（不写平台 Color.WHITE，颜色只从令牌来）
            setTextColor(Tokens.Dark.ink.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(dp(132), dp(48))
            setOnClickListener { onClick() }
        }

    /** dp → px 统一走 [Dp]，不在本文件里自己乘 density。 */
    private fun dp(value: Int): Int = Dp.px(this, value)

    /**
     * 标题字体（任务 19）：霞鹜文楷子集，供 28sp 的过渡页标题使用。
     *
     * - 资源是 `res/font/lxgw_title.ttf`（子集，约 248KB），由 `scripts/subset-font.ps1` 生成；
     * - 只有标题用它；副标题 16sp 属于正文区间，仍然用系统字体（硬性要求 3）；
     * - `resources.getFont` 需要 API 26，本项目 minSdk = 26 刚好可用；
     *   万一资源读不到（被裁掉 / 文件损坏），返回 null，调用点退回系统粗体，不让过渡页崩。
     * - 这里**只取原始字重**，粗体交给调用点的 paint.isFakeBoldText：
     *   用 Typeface.create(font, BOLD) 会丢掉自定义字体（真机实测会退回系统黑体）。
     */
    private fun titleTypeface(): Typeface? = try {
        resources.getFont(R.font.lxgw_title)
    } catch (e: Exception) {
        Log.w(TAG, "标题字体读取失败，本次回退系统字体：${e.message}")
        null
    }

    // ------------------------------------------------------------------
    // 动画与收尾
    // ------------------------------------------------------------------

    /** 淡入（即 effect=fade；其它值在任务 13 也按 fade 播放）。 */
    private fun startEnterAnimation() {
        val view = root ?: return
        view.alpha = 0f
        view.animate()
            .alpha(1f)
            .setDuration(TransitionRules.ENTER_FADE_MS)
            .start()
    }

    /** 淡出后 finish；Activity 的默认转场已经在 onCreate 里关掉。 */
    private fun dismissWithFade() {
        if (closing) return
        closing = true
        mainHandler.removeCallbacksAndMessages(null)
        retryButton?.isEnabled = false
        cancelButton?.isEnabled = false

        val view = root
        if (view == null || isFinishing || isDestroyed) {
            finish()
            return
        }
        view.animate()
            .alpha(0f)
            .setDuration(TransitionRules.EXIT_FADE_MS)
            .withEndAction {
                if (!isFinishing && !isDestroyed) finish()
                overridePendingTransition(0, 0)
            }
            .start()
    }

    /** 关机流程：到点自动关闭，没有按钮、没有跳过入口（任务书 §19）。 */
    private fun armShutdownFinish(durationMs: Long) {
        val duration = TransitionRules.resolveShutdownDuration(durationMs)
        Log.i(TAG, "关机过渡页将在 ${duration}ms 后自动关闭（不提供跳过入口）")
        mainHandler.removeCallbacks(shutdownFinish)
        mainHandler.postDelayed(shutdownFinish, duration)
    }

    // ------------------------------------------------------------------
    // 开机流程
    // ------------------------------------------------------------------

    /**
     * 订阅唤醒终态。
     *
     * **不做网络请求**：WakeController 自己发包 / 轮询，这里只读 `StateFlow`。
     *
     * 会话号过滤见 [EXTRA_BASELINE_SESSION]：只有「结果会话号 > 点开机时的会话号」才是本次的结论。
     */
    private fun observeWakeResult() {
        scope.launch {
            WakeController.instance.state.collect { state ->
                if (closing) return@collect
                val resultSessionId = WakeController.instance.lastResultSessionId
                if (resultSessionId <= baselineSessionId) {
                    // 初始订阅会立刻收到当前值：可能是上一轮的成功 / 超时，不能当成这次的结果
                    return@collect
                }
                when (state) {
                    is WakeState.Ready -> {
                        Log.i(TAG, "收到唤醒成功（会话 $resultSessionId，skipped=${state.skipped}）→ 淡出关闭")
                        mainHandler.removeCallbacks(wakeWatchdog)
                        RingLog.info(TAG, "电脑已就绪，过渡页自动关闭")
                        dismissWithFade()
                    }

                    WakeState.Timeout -> showFailure(getString(R.string.transition_failed_timeout))

                    is WakeState.Failed -> showFailure(state.reason)

                    WakeState.Cancelled -> {
                        Log.i(TAG, "唤醒链路被取消（会话 $resultSessionId）→ 关闭过渡页")
                        dismissWithFade()
                    }

                    WakeState.Idle, WakeState.Sending, is WakeState.Waiting -> Unit
                }
            }
        }
    }

    /** 失败态：标题换成「唤醒失败」，下面一行中文原因，再给两个按钮。 */
    private fun showFailure(reason: String) {
        if (closing) return
        mainHandler.removeCallbacks(wakeWatchdog)
        // 失败后页面要等用户选择，不再需要「等待期间保持屏幕常亮」：
        // 这里放开系统息屏，避免用户走开时一直亮屏耗电；页面本身仍然在，亮屏就能看到。
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        titleView?.text = getString(R.string.transition_failed_title)
        subtitleView?.visibility = View.GONE
        failureReasonView?.text = reason
        failureReasonView?.visibility = View.VISIBLE
        buttonRow?.visibility = View.VISIBLE
        retryButton?.isEnabled = true
        cancelButton?.isEnabled = true
        Log.w(TAG, "过渡页进入失败态：$reason")
        RingLog.warn(TAG, "过渡页进入失败态：$reason")
    }

    /** 「重试」：回到等待态，重新投一次 WakeClicked（仍然走状态机，不自己发包）。 */
    private fun retryWake() {
        val current = snapshot ?: return
        if (closing) return

        titleView?.text = current.title
        subtitleView?.text = current.subtitle
        subtitleView?.visibility = if (current.subtitle.isBlank()) View.GONE else View.VISIBLE
        failureReasonView?.visibility = View.GONE
        buttonRow?.visibility = View.GONE

        // 重新开始等待：恢复保持屏幕常亮，直到下一次成功 / 失败
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        baselineSessionId = WakeController.instance.lastSessionId
        armWakeWatchdog()
        try {
            ModeController.get(this).dispatch(ModeEvent.WakeClicked)
            Log.i(TAG, "点「重试」：重新投递 WakeClicked（新会话基线=$baselineSessionId）")
        } catch (e: Exception) {
            // 极端情况下（状态机已被销毁等）也不能让页面卡在等待态
            Log.e(TAG, "点「重试」时投递事件失败", e)
            showFailure(getString(R.string.transition_failed_no_result))
        }
    }

    /** 「取消」：停止还在跑的探测（如果有），然后关闭页面。 */
    private fun cancelWaiting() {
        Log.i(TAG, "点「取消」：关闭过渡页，并停止还在跑的探测")
        WakeController.instance.cancel()
        dismissWithFade()
    }

    /** 安全网计时：正常路径会在这之前收到成功 / 失败并移除它。 */
    private fun armWakeWatchdog() {
        mainHandler.removeCallbacks(wakeWatchdog)
        mainHandler.postDelayed(wakeWatchdog, TransitionRules.WAKE_WATCHDOG_MS)
    }

    // ------------------------------------------------------------------
    // 背景图：按 View 尺寸采样解码
    // ------------------------------------------------------------------

    /**
     * 在 IO 线程解码背景图。
     *
     * 用 `NonCancellable`：即便 Activity 在解码途中被关闭，解码也会跑完并返回，
     * 这样本方法就能把刚解出来的 Bitmap 立刻回收，而不是让它等 GC。
     */
    private fun startImageLoad(rawUri: String) {
        val uri = Uri.parse(rawUri)
        imageUri = uri
        val view = imageView ?: return
        scope.launch {
            val viewWidth = if (view.width > 0) view.width else resources.displayMetrics.widthPixels
            val viewHeight = if (view.height > 0) view.height else resources.displayMetrics.heightPixels

            val bitmap = withContext(NonCancellable + Dispatchers.IO) {
                val decoded = decodeSampledBitmap(this@TransitionOverlay, uri, viewWidth, viewHeight)
                if (decoded == null) {
                    null
                } else {
                    // 先让 onDestroy 能看见它，再检查 Activity 是否已经销毁
                    pendingBitmap = decoded
                    if (released) {
                        pendingBitmap = null
                        decoded.recycle()
                        null
                    } else {
                        decoded
                    }
                }
            }

            if (released) {
                // 页面已经销毁：刚解出来的图没有人会显示，立刻回收
                bitmap?.recycle()
                return@launch
            }
            if (bitmap == null) {
                Log.e(TAG, "背景图读取失败，回退到纯色背景：$uri")
                RingLog.warn(TAG, "过渡页背景图读取失败，已回退纯色背景")
                imageErrorView?.visibility = View.VISIBLE
                // 图没显示出来就没有「压图」的必要，撤掉蒙层回到令牌底色
                scrimView?.visibility = View.GONE
                return@launch
            }

            pendingBitmap = null
            displayedBitmap = bitmap
            view.setImageBitmap(bitmap)
            view.visibility = View.VISIBLE
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(TransitionRules.ENTER_FADE_MS).start()
        }
    }

    // ------------------------------------------------------------------
    // 对外入口
    // ------------------------------------------------------------------

    companion object {

        /** 当前真正创建出来的过渡页数量（用于幂等，避免叠两张）。 */
        @Volatile
        private var activeInstances: Int = 0

        /** 现在有没有过渡页在显示。 */
        fun isShowing(): Boolean = activeInstances > 0

        /**
         * 手动唤醒时显示过渡页（只由 UI 的「开机」点击调用）。
         *
         * **调用顺序必须是「先 showForWake、再 dispatch(WakeClicked)」**：
         * 这里要先把当前会话号记进 Intent，否则唤醒可能在页面订阅之前就跑完了。
         *
         * @return true 表示已经发出启动请求；false 表示配置不全 / 已有一张过渡页 / 启动失败，
         *   调用方照常投递 WakeClicked 即可（状态机会给中文原因）。
         */
        fun showForWake(context: Context): Boolean {
            val app = context.applicationContext
            if (activeInstances > 0) {
                Log.i(TAG, "已经有一张过渡页在显示，忽略这次 showForWake")
                return false
            }
            if (WakeController.instance.isBusy) {
                // 唤醒链路正在跑：再弹一张只会让两张页面抢同一个结果
                Log.i(TAG, "唤醒链路还在等待中，忽略这次 showForWake")
                return false
            }
            val settings = SettingsStore.get(app).settings.value
            if (!TransitionRules.canStartManualWake(settings)) {
                Log.w(TAG, "配置不全（PC 地址 / WOL MAC / 就绪端口），不显示开机过渡页；状态机会给中文原因")
                return false
            }
            val intent = buildIntent(app, TransitionMode.WAKE, settings)
                .putExtra(EXTRA_BASELINE_SESSION, WakeController.instance.lastSessionId)
            return launch(app, intent, "开机等待")
        }

        /**
         * 电脑关机时显示过渡页（只在收到 `power.off` 且「关机自动退桌搭」打开时调用）。
         *
         * @return true 表示已发出启动请求；调用方据此决定要不要等动画放完再投递 PowerOff。
         */
        fun showForShutdown(
            context: Context,
            autoExitDeskOnShutdown: Boolean,
            shutdownDurationMs: Long
        ): Boolean {
            val app = context.applicationContext
            val duration = TransitionRules.resolveShutdownDuration(shutdownDurationMs)
            if (!TransitionRules.shouldShowOnPowerOff(autoExitDeskOnShutdown, duration)) {
                Log.i(
                    TAG,
                    "按规则不显示关机过渡页：autoExitDeskOnShutdown=$autoExitDeskOnShutdown，duration=${duration}ms"
                )
                return false
            }
            if (activeInstances > 0) {
                Log.i(TAG, "已经有一张过渡页在显示，忽略这次 showForShutdown")
                return false
            }
            val settings = SettingsStore.get(app).settings.value
            val intent = buildIntent(app, TransitionMode.SHUTDOWN, settings)
                .putExtra(EXTRA_SHUTDOWN_MS, duration)
            return launch(app, intent, "关机动画")
        }

        /**
         * 组装 Intent：只放显示需要的配置快照，Activity 不直接读 DataStore。
         *
         * 任务 24 的背景图口径（台账 21I）：
         * ① 优先 `appearance.transitionBackgroundUri`；
         * ② 为空再退回旧的 `transition.imageUri`（迁移只复制、旧字段不删）。
         * 两者都只传已持久化的 SAF URI 字符串，页面自己不申请权限。
         */
        private fun buildIntent(
            app: Context,
            mode: TransitionMode,
            settings: AppSettings
        ): Intent = Intent(app, TransitionOverlay::class.java).apply {
            val appearance = settings.appearance
            val transition = settings.transition
            putExtra(EXTRA_MODE, mode.value)
            putExtra(EXTRA_TITLE, transition.title)
            putExtra(EXTRA_SUBTITLE, transition.subtitle)
            putExtra(
                EXTRA_IMAGE_URI,
                appearance.transitionBackgroundUri ?: transition.imageUri
            )
            putExtra(EXTRA_SCRIM_PERCENT, appearance.scrimPercent)
            putExtra(EXTRA_EFFECT, transition.effect)
        }

        /** 启动 Activity；被系统拦截（后台启动限制）时只记日志，不抛异常。 */
        private fun launch(app: Context, intent: Intent, reason: String): Boolean = try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            app.startActivity(intent)
            Log.i(TAG, "已发出过渡页启动请求（$reason）")
            true
        } catch (e: Exception) {
            Log.e(TAG, "启动过渡页失败（$reason）：${e.message}", e)
            RingLog.error(TAG, "启动过渡页失败（$reason）：${e.message}")
            false
        }
    }
}

// ----------------------------------------------------------------------
// 背景图解码（任务 13 的过渡页与任务 90IA 的模式遮罩共用，同一个 TAG 口径）
// ----------------------------------------------------------------------

/**
 * 读原图尺寸 → 算 `inSampleSize` → 采样解码 → 按 EXIF 方向摆正。
 *
 * 全程最多同时持有一张「采样后」的 Bitmap；原图从来不会被整张解码。
 * 任务 90IA 把这三个方法从 [TransitionOverlay] 里提出来，加上 Context 参数，
 * 让 [ModeTransitionOverlay] 的窗口内容也能复用同一套解码（而不是再写一份）。
 *
 * @param context 只用 applicationContext 读 ContentResolver，不会泄漏 Activity
 * @param sampleSizeOf 采样倍数策略：过渡页 Activity 用 fitCenter（默认），
 *   模式切换遮罩用 [ModeTransitionStyle.coverSampleSize]（90IA 拍板 centerCrop）
 */
private fun decodeSampledBitmap(
    context: Context,
    uri: Uri,
    viewWidth: Int,
    viewHeight: Int,
    sampleSizeOf: (srcWidth: Int, srcHeight: Int, viewWidth: Int, viewHeight: Int) -> Int =
        { srcWidth, srcHeight, width, height ->
            TransitionRules.calculateInSampleSize(srcWidth, srcHeight, width, height)
        }
): Bitmap? {
    // 任务 25 去重：读尺寸 / 二次解码的公共部分在 BackgroundBitmap.kt；
    // 这里只保留调用方自己的采样策略与 EXIF 摆正。
    val bounds = readImageBounds(context, uri, TAG) ?: return null
    val sampleSize = sampleSizeOf(bounds.width, bounds.height, viewWidth, viewHeight)
    val decoded = decodeImageWithSample(context, uri, sampleSize, TAG) ?: return null

    Log.i(
        TAG,
        "背景图解码：原图 ${bounds.width}x${bounds.height}，目标 ${viewWidth}x${viewHeight}，" +
            "inSampleSize=$sampleSize，解码后 ${decoded.width}x${decoded.height}"
    )
    return rotateByExif(decoded, readExifRotation(context, uri))
}

/** 读 EXIF 方向（手机相册里的照片常见 90° / 180° / 270°）。失败按不旋转处理。 */
private fun readExifRotation(context: Context, uri: Uri): Int = try {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val exif = ExifInterface(input)
        when (
            exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        ) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    } ?: 0
} catch (e: Exception) {
    Log.w(TAG, "读取 EXIF 方向失败，按不旋转处理：${e.message}")
    0
}

/** 按 EXIF 角度旋转；旋转会产生第二张 Bitmap，所以先回收原来那张（采样后尺寸不大）。 */
private fun rotateByExif(source: Bitmap, degrees: Int): Bitmap {
    if (degrees == 0) return source
    return try {
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (rotated !== source) source.recycle()
        rotated
    } catch (e: Exception) {
        Log.e(TAG, "按 EXIF 旋转背景图失败，按原方向显示", e)
        source
    }
}

/**
 * 一次过渡页的显示配置（从 Intent 解析出来的快照）。
 *
 * 为什么不在 Activity 里直接读 [SettingsStore]：
 * 1. 读 DataStore 是 IO，主线程不能碰；Intent 里带快照就不需要再读盘；
 * 2. 主面板 / 悬浮面板 / 前台服务三个调用点已经各自拿到配置，传快照不会出现
 *    「页面起来了但配置还没 load 完」的半截状态。
 */
private data class TransitionSnapshot(
    val title: String,
    val subtitle: String,
    val imageUri: String?,
    val effect: String,
    val shutdownDurationMs: Long,
    val baselineSessionId: Long,
    /** 蒙层强度（%，0–80），来自 appearance.scrimPercent。 */
    val scrimPercent: Int
) {

    /**
     * 实际绘制用的蒙层 alpha。
     *
     * 先按设置钳 0–80，再抬到 [ModeTransitionStyle.MIN_IMAGE_SCRIM_PERCENT]：过渡页是白字压图，
     * 没有下限时浅色照片会让标题消失。这个下限只作用于**有图**的情况。
     */
    val scrimAlphaValue: Float
        // 任务 25：与主面板 / 悬浮面板共用 ui.scrimAlpha；第二个参数就是过渡页
        // 「白字压图至少 35%」的可读性下限，不再在本文件里重复写一遍钳位。
        get() = scrimAlpha(
            scrimPercent,
            floorPercent = ModeTransitionStyle.MIN_IMAGE_SCRIM_PERCENT
        )

    companion object {

        /** 从 Intent 解析；标题 / 副标题按模式给默认值。 */
        fun read(context: Activity, intent: Intent, mode: TransitionMode): TransitionSnapshot {
            val rawTitle = intent.getStringExtra(EXTRA_TITLE)?.trim().orEmpty()
            val rawSubtitle = intent.getStringExtra(EXTRA_SUBTITLE)?.trim().orEmpty()

            // 关机时固定用「电脑正在关机…」：配置里的默认标题是「正在唤醒电脑…」，
            // 直接拿来用会在关机时显示一句完全相反的话（见 13-报告.md §偏离说明）。
            val title = when {
                mode == TransitionMode.SHUTDOWN -> context.getString(R.string.transition_shutdown_title)
                rawTitle.isNotEmpty() -> rawTitle
                else -> context.getString(R.string.transition_wake_title_default)
            }
            val subtitle = when {
                rawSubtitle.isNotEmpty() -> rawSubtitle
                mode == TransitionMode.SHUTDOWN -> context.getString(R.string.transition_shutdown_subtitle)
                else -> ""
            }

            return TransitionSnapshot(
                title = title,
                subtitle = subtitle,
                imageUri = intent.getStringExtra(EXTRA_IMAGE_URI)?.takeIf { it.isNotBlank() },
                effect = intent.getStringExtra(EXTRA_EFFECT) ?: TransitionRules.EFFECT_FADE,
                shutdownDurationMs = TransitionRules.resolveShutdownDuration(
                    intent.getLongExtra(EXTRA_SHUTDOWN_MS, 0L)
                ),
                baselineSessionId = intent.getLongExtra(EXTRA_BASELINE_SESSION, 0L),
                // 默认值取模型里的默认（当前 40），不在本文件重复写魔数
                scrimPercent = intent.getIntExtra(
                    EXTRA_SCRIM_PERCENT,
                    AppearanceConfig().scrimPercent
                )
            )
        }
    }
}

/** 失败态主按钮（重试）的底色：与主面板「开机」同一套绿色语义，直接取面板令牌。 */
private val PRIMARY_BUTTON: Int = Tokens.Panel.wakeButton.toArgb()

/** 失败态次按钮（取消）的底色：半透明黑，压在浅色图片上也看得清白字。 */
private val SECONDARY_BUTTON: Int = Tokens.Legacy.secondaryButton.toArgb()
// ----------------------------------------------------------------------
// 模式切换转场遮罩（任务 90I）
// ----------------------------------------------------------------------

/** 遮罩收起方式：淡出 200ms，或者「减少动效」下直接移除。 */
enum class TransitionDismissMode {
    /** 先淡出 200ms，再移除窗口。 */
    FADE,

    /** 不播放任何动画，直接移除窗口（reduceMotion=true 的硬要求）。 */
    DIRECT
}

/**
 * 模式切换遮罩的**纯规则**（任务 90I）。
 *
 * 这里只有数字、字符串解析和「该不该淡出」的判断，不 import 任何 Android 视图类；
 * JVM 单测可以直接覆盖 1.5 秒预算、reduceMotion 与 `dumpsys` 解析。
 * 真正的窗口 / Compose / 动画在下面的 [ModeTransitionOverlay] 里。
 */
object ModeTransitionTiming {

    /** 从遮罩出现到**移除**的总预算：1.5 秒（含淡出）。 */
    const val TOTAL_BUDGET_MS: Long = 1500L

    /** 有动效时的淡出时长。 */
    const val FADE_OUT_MS: Long = 200L

    /** 前台轮询的最小间隔。 */
    const val POLL_INTERVAL_MS: Long = 200L

    /**
     * 预留给主线程收尾的时间（毫秒）。
     *
     * 看门狗到点后要 post 到主线程、再启动淡出/removeView；真机实测这段会有
     * 9–37ms 的抖动（主线程正在跑模式动作或转屏时更明显）。预留 50ms，
     * 保证日志里的「出现 → 移除」仍不超过 [TOTAL_BUDGET_MS]。
     */
    private const val HANDLER_SLACK_MS: Long = 50L

    /**
     * 前台轮询窗口（从遮罩出现开始算）。
     *
     * 有动效：1.5s − 200ms 淡出 − 50ms 主线程余量 = 1250ms；
     * reduceMotion：没有淡出，1.5s − 50ms 余量 = 1450ms。
     * 两种情况都保证「出现 → 移除」≤ 1.5 秒。
     */
    fun pollWindowMs(reduceMotion: Boolean): Long =
        if (reduceMotion) {
            TOTAL_BUDGET_MS - HANDLER_SLACK_MS
        } else {
            TOTAL_BUDGET_MS - FADE_OUT_MS - HANDLER_SLACK_MS
        }

    /** reduceMotion=true 必须走 [TransitionDismissMode.DIRECT]，不许再调动画器。 */
    fun dismissMode(reduceMotion: Boolean): TransitionDismissMode =
        if (reduceMotion) TransitionDismissMode.DIRECT else TransitionDismissMode.FADE

    /**
     * 收起策略的**唯一实现**：单测与生产走同一条路径。
     *
     * - reduceMotion=true：一次都不调用 [fadeOut]，直接 [removeNow]；
     * - reduceMotion=false：调一次 [fadeOut]（时长固定 200ms），动画结束后再 [removeNow]。
     */
    fun dismissWithPolicy(
        reduceMotion: Boolean,
        fadeOut: (durationMs: Long, onEnd: () -> Unit) -> Unit,
        removeNow: () -> Unit
    ) {
        if (dismissMode(reduceMotion) == TransitionDismissMode.DIRECT) {
            removeNow()
        } else {
            fadeOut(FADE_OUT_MS, removeNow)
        }
    }

    /** 组件名形态：包名至少带一个点，后面跟 `/` 与 Activity 名。 */
    private val COMPONENT_REGEX = Regex("""([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/[A-Za-z0-9_.$]+""")

    /**
     * 从 `dumpsys` 输出里解析当前前台应用的包名。
     *
     * 兼容四种常见行（Android 13–15 / HyperOS 都出现过）：
     * `mResumedActivity`、`topResumedActivity`、`mCurrentFocus`、`mFocusedApp`。
     * 先按这四种关键字找，找不到再退回「任意一行里第一个 包名/Activity」。
     */
    fun parseForegroundPackage(dumpsysOutput: String): String? {
        if (dumpsysOutput.isBlank()) return null
        val lines = dumpsysOutput.lines()
        val preferred = listOf("topResumedActivity", "mResumedActivity", "mCurrentFocus", "mFocusedApp")
        for (key in preferred) {
            for (line in lines) {
                if (!line.contains(key)) continue
                val match = COMPONENT_REGEX.find(line)
                if (match != null) return match.groupValues[1]
            }
        }
        return lines.firstNotNullOfOrNull { line ->
            COMPONENT_REGEX.find(line)?.groupValues?.get(1)
        }
    }

    /**
     * 从 `dumpsys window displays` 里读**当前显示方向**（任务 90JD 第七轮）。
     *
     * 返回 0/1/2/3 = `Surface.ROTATION_0/90/180/270`，直接喂给 `settings put system user_rotation`；
     * 解析不到返回 null（调用方就不锁方向，绝不瞎猜一个值把屏幕转歪）。
     *
     * 真机（HyperOS）实测输出形如：`mDisplayRotation=ROTATION_90`，也可能写作 `mRotation=ROTATION_90`。
     */
    fun parseDisplayRotation(dump: String): Int? {
        if (dump.isBlank()) return null
        for (raw in dump.lines()) {
            val line = raw.trim()
            if (!line.contains("mDisplayRotation=ROTATION_") && !line.contains("mRotation=ROTATION_")) {
                continue
            }
            val value = when {
                line.contains("ROTATION_90") -> 1
                line.contains("ROTATION_180") -> 2
                line.contains("ROTATION_270") -> 3
                line.contains("ROTATION_0") -> 0
                else -> null
            }
            if (value != null) return value
        }
        return null
    }

    /**
     * 只看「单词」的旋转解析（任务 90JD1）。
     *
     * 与 [parseDisplayRotation] 的区别：那个要求整行里带 `mDisplayRotation=` 前缀；
     * 这个直接在一段文本里找第一个 `ROTATION_数字`，因为真机命令用的是
     * `dumpsys window displays | grep -m1 -oE 'ROTATION_[0-9]+'`（只回一个单词）。
     *
     * @return 0/1/2/3；找不到返回 null（调用方不许猜）
     */
    fun parseRotationWord(raw: String): Int? {
        if (raw.isBlank()) return null
        val match = ROTATION_WORD_REGEX.find(raw) ?: return null
        return when (match.groupValues[0]) {
            "ROTATION_90" -> GravityRotationRules.ROTATION_90
            "ROTATION_180" -> GravityRotationRules.ROTATION_180
            "ROTATION_270" -> GravityRotationRules.ROTATION_270
            "ROTATION_0" -> GravityRotationRules.ROTATION_0
            else -> null
        }
    }

    /** `ROTATION_0` / `ROTATION_90` / `ROTATION_180` / `ROTATION_270` 这四个单词。 */
    private val ROTATION_WORD_REGEX = Regex("""ROTATION_(0|90|180|270)""")

    /** 包名白名单：只允许拼进 shell 的合法包名（防命令注入）。 */
    private val PACKAGE_NAME_REGEX = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    /** 这个字符串能不能安全地拼进 root 命令（拦掉空格、分号、反引号这类东西）。 */
    fun isSafePackageName(pkg: String): Boolean =
        pkg.isNotBlank() && PACKAGE_NAME_REGEX.matches(pkg)

    /**
     * 从 `dumpsys window windows` 的窗口列表里判断目标应用**是否已经画出首帧**（任务 90JD）。
     *
     * 真机（Android 15 / HyperOS）实测的窗口块长这样：
     * ```
     *   Window #15 Window{aaf8afd u0 cn.youxiao.flitik/cn.youxiao.flitik.MainActivity}:
     *     mHasSurface=true isReadyForDisplay()=true mWindowRemovalAllowed=false
     *       Surface: shown=true      mDrawState=HAS_DRAWN       mLastHidden=false
     * ```
     * 只有 `mHasSurface=true` **且** `mDrawState=HAS_DRAWN` 才算画完；`DRAW_PENDING` 还要等。
     *
     * @return true = 已画出首帧；false = 窗口在但还没画完；null = 连这个包的窗口都还没建出来
     */
    fun parseWindowFirstFrame(dump: String, packageName: String): Boolean? {
        if (dump.isBlank() || packageName.isBlank()) return null
        val marker = " " + packageName + "/"
        var inTarget = false
        var sawTargetWindow = false
        var hasSurface = false
        var drawn = false
        var result: Boolean? = null

        for (raw in dump.lines()) {
            val line = raw.trim()
            if (line.startsWith("Window #")) {
                // 上一个窗口块已经结束：它是目标窗口就立刻给结论
                if (inTarget) {
                    result = hasSurface && drawn
                    if (result == true) return true
                }
                inTarget = line.contains(marker)
                if (inTarget) sawTargetWindow = true
                hasSurface = false
                drawn = false
                continue
            }
            if (!inTarget) continue
            if (line.contains("mHasSurface=")) hasSurface = line.contains("mHasSurface=true")
            if (line.contains("mDrawState=")) drawn = line.contains("mDrawState=HAS_DRAWN")
        }
        if (inTarget && hasSurface && drawn) return true
        return if (sawTargetWindow) false else null
    }

    /**
     * 从同一份 `dumpsys window windows` 里解析**此刻真正压在最上面的那个应用窗口**是谁（任务 90JD 第二轮）。
     *
     * 为什么需要它：`dumpsys activity activities` 的 `mResumedActivity` 会比屏幕**早**一步变成目标应用，
     * 2026-11-23 真机就撞到过「日志说时钟已在前台且 HAS_DRAWN，但遮罩淡出的那 200ms 里屏幕上还是系统桌面」——
     * 于是一个「绿屏」变成了用户眼里的「先回桌面、再闪出时钟」。
     *
     * 窗口列表是**按 z 序从高到低**排的；我们要跳过：
     * - 我们自己的悬浮窗（遮罩 / 热区 / 面板，包名 = [ownPackage]）；
     * - 没有包名的系统窗口（`MiuiShellDropTarget`、`DockAssistantView` 这类）。
     * 剩下的第一个就是「最上面的应用窗口」。
     *
     * @return 最上层应用窗口的包名；解析不出来返回 null
     */
    fun parseTopAppPackage(dump: String, ownPackage: String): String? {
        if (dump.isBlank()) return null
        for (raw in dump.lines()) {
            val line = raw.trim()
            if (!line.startsWith("Window #")) continue
            val match = COMPONENT_REGEX.find(line) ?: continue
            val pkg = match.groupValues[1]
            if (pkg == ownPackage) continue
            if (pkg in SYSTEM_UI_PACKAGES) continue
            return pkg
        }
        return null
    }

    /**
     * 判断「最上层应用」时要忽略的系统界面包名。
     *
     * 真机 2026-11-24 实测：进桌搭时弹出了 MIUI 的权限弹窗（`com.miui.securitycenter`），
     * 它压在最上面，于是「目标是不是最上层」永远不成立 —— 遮罩只能靠宽限收。
     * 这类窗口压在目标上面并不代表「目标还没到前台」，判定时要跳过。
     */
    private val SYSTEM_UI_PACKAGES: Set<String> = setOf(
        "com.miui.securitycenter",
        "com.lbe.security.miui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.android.systemui",
        "android"
    )

    /**
     * 解析 `pidof <pkg>` 的结果：目标进程还在不在（任务 90JD 兜底①）。
     *
     * 三条口径，绝不含糊：
     * - 超时 / 未执行 → null（查不出来，不许当成「进程没了」）；
     * - 输出里有正整数 PID → true；
     * - 退出码 1 → false（toybox 的 pidof 找不到进程就是 1）；
     * - 其余（退出码 0 但没输出、别的非零码）→ null（不猜）。
     */
    fun parsePidAlive(raw: String, exit: Int, timedOut: Boolean, skipped: Boolean): Boolean? {
        if (timedOut || skipped) return null
        val first = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        val pid = first?.toIntOrNull()
        if (pid != null && pid > 0) return true
        if (exit == 1 && first == null) return false
        return null
    }
}

// ----------------------------------------------------------------------
// 重力方向（任务 90JD1）
// ----------------------------------------------------------------------

/**
 * 「遮罩该按哪个方向摆」的**纯规则**（任务 90JD1）。
 *
 * 为什么要有这一层：遮罩是 `TYPE_APPLICATION_OVERLAY` 全屏窗口，**它没有「自己的方向」**——
 * 屏幕上能看到什么方向，完全由「显示方向」决定；而显示方向默认跟着**前台应用**的要求走
 * （进桌面时 launcher 竖屏、进桌搭时时钟横屏），于是转场期间一定会转屏，遮罩也跟着转。
 *
 * 本卡的硬性要求是「方向跟**重力**（手上怎么拿），不跟前台应用」，做法是：
 * 1. 用 [GravityRotationTracker]（`OrientationEventListener`，传感器）读设备物理姿态；
 * 2. 转场期间把 `user_rotation` 锁到这个方向（见 `CoreService.disableSystemAnimations`）；
 * 3. 收遮罩后把 `user_rotation` / `accelerometer_rotation` 还原成调用前的值。
 *
 * 这里只有纯换算：给角度，返回 0/1/2/3。**绝不用** `configuration.orientation`，
 * 也**绝不用**前台应用的 `screenOrientation`（那是本卡第一个硬性禁令）。
 */
object GravityRotationRules {

    /**
     * 四个旋转值的字面量。
     *
     * 与 `android.view.Surface.ROTATION_0/90/180/270`（= 0/1/2/3）逐字对应，
     * 也等于 `settings put system user_rotation` 的取值。刻意写成字面量：
     * JVM 单测跑在「没有 Android 实现」的环境里（`returnDefaultValues = true`），
     * 直接用字面量能保证单测验的是**同一套数字**，不是被 mock 掉的 0。
     */
    const val ROTATION_0: Int = 0
    const val ROTATION_90: Int = 1
    const val ROTATION_180: Int = 2
    const val ROTATION_270: Int = 3

    /**
     * 重力角度（0–359，`OrientationEventListener` 的输出）→ 显示旋转值（0/1/2/3）。
     *
     * 换算表（手机自然方向是竖屏；AOSP 对「设备物理姿态 → 显示旋转」的标准换算）：
     *
     * | 重力角度 | 设备怎么拿 | 锁定值 |
     * |---|---|---|
     * | 0（含 315–359） | 正着竖持 | `ROTATION_0` |
     * | 90（45–134） | 顺时针转 90°（横持，左边朝上） | `ROTATION_270` |
     * | 180（135–224） | 倒着竖持 | `ROTATION_180` |
     * | 270（225–314） | 顺时针转 270°（横持，右边朝上） | `ROTATION_90` |
     *
     * 为什么 90° 对应 `ROTATION_270`：屏幕内容是**反向补偿**设备的旋转的，
     * 设备顺时针转 90°，内容要逆时针转 90° 才「正」；这两个值是标准换算，不是笔误。
     *
     * 注意：本机是手机（自然方向竖屏）。如果以后上平板（自然方向横屏），
     * 这张表要按 `Display.getNaturalWidth/Height` 再翻一次，届时另开卡。
     */
    fun surfaceRotationOf(orientationDegrees: Int): Int {
        val d = normalize(orientationDegrees)
        return when {
            d < 45 -> ROTATION_0
            d < 135 -> ROTATION_270
            d < 225 -> ROTATION_180
            d < 315 -> ROTATION_90
            else -> ROTATION_0
        }
    }

    /** 旋转值 → 角度（0/90/180/270），只给日志与单测看，不参与任何判定。 */
    fun degreesOf(rotation: Int): Int = when (rotation) {
        ROTATION_90 -> 90
        ROTATION_180 -> 180
        ROTATION_270 -> 270
        else -> 0
    }

    /** 这个旋转值是不是横屏姿态（90 / 270）。 */
    fun isLandscape(rotation: Int): Boolean =
        rotation == ROTATION_90 || rotation == ROTATION_270

    /** 把任意角度收进 [0, 360)，负数也能正确换算（传感器偶发给 -1 时不至于算错）。 */
    fun normalize(degrees: Int): Int = ((degrees % 360) + 360) % 360

    /**
     * 重力样本最长可以用多久（毫秒）。
     *
     * 5Hz 的监听器正常每 200ms 刷新一次；超过 1.5 秒没新样本，说明传感器停了、
     * 设备平放了、或者进程被冻结过 —— 这种「陈旧方向」比「不锁方向」更危险。
     */
    const val MAX_SAMPLE_AGE_MS: Long = 1_500L

    /**
     * 这枚重力样本现在还能不能用（任务 90JD1）。
     *
     * 为什么要单独抽出来：真机上「上一次横着拿过一下、现在平放在桌上」会让监听器停止回调，
     * 只剩一个陈旧角度；如果拿它去锁方向，转场会把整块屏幕掰成横屏（本卡要消灭的现象）。
     * 判定条件就两条：角度有效（>= 0）且样本不旧于 [MAX_SAMPLE_AGE_MS]。
     */
    fun isUsable(sampledAtElapsed: Long, nowElapsed: Long): Boolean =
        sampledAtElapsed > 0L && nowElapsed - sampledAtElapsed <= MAX_SAMPLE_AGE_MS
}

/**
 * 「显示方向稳定了没有」的判定（任务 90JD1）。
 *
 * 口径（任务要求）：**连续两次采样一致**才算稳定。第一次采样只用来记住基准；
 * 之后只要有一次不一样，就作废重来（不稳定的转屏中途绝不能算数）。
 *
 * 为什么需要它：切到桌面时，如果只等「launcher 窗口画出首帧」就收起遮罩，
 * 有可能正好卡在「屏幕还在转」的那一帧 —— 遮罩一撤，用户就看到半转不转的画面，
 * 观感上就是「遮罩断了」。加上这一条之后，收的时机被推到「方向不再变化」之后。
 *
 * 纯逻辑、无 Android 依赖，JVM 单测直接覆盖。
 */
class RotationStabilitySampler {

    /** 上一次的有效采样；null = 还没采过。 */
    private var last: Int? = null

    /** 已经满足「连续两次一致」了吗。 */
    @Volatile
    var isStable: Boolean = false
        private set

    /**
     * 喂一次采样。
     *
     * @param rotation 本次读到的显示旋转（0–3）；null = 这次没读到（不许当成「一致」）
     * @return 本次采样之后是否已经稳定
     */
    fun sample(rotation: Int?): Boolean {
        if (rotation == null) return isStable
        val previous = last
        last = rotation
        isStable = previous == rotation
        return isStable
    }

    /** 新的一次转场要重新开始数（上一次的稳定不能顺延）。 */
    fun reset() {
        last = null
        isStable = false
    }
}

/**
 * 读**重力方向**的唯一实现（任务 90JD1）。
 *
 * 用 [OrientationEventListener]（内部就是加速度计 / 重力传感器），**不是**
 * `configuration.orientation`，也**不是**前台应用的 `screenOrientation`。
 *
 * 用法：
 * 1. 服务启动时在主线程 `start()`（一次就好，长期挂着，代价是传感器 5Hz 左右）；
 * 2. 每次转场开始前 `snapshot()` 取**一次**方向，之后整段转场都用这个值
 *    （任务要求：显示期间不许再变）；
 * 3. 服务销毁时 `stop()`。
 *
 * 线程约定：`start()` / `stop()` 必须在主线程；`snapshot()` 任意线程可读。
 */
class GravityRotationTracker(context: Context) {

    /** 最近一次读到的重力角度（0–359）；-1 = 当前**没有有效方向**（还没收到过 / 设备平放）。 */
    @Volatile
    private var lastDegrees: Int = -1

    /** 最近一次读到的时间（`SystemClock.elapsedRealtime`），用来判断样本有多旧。 */
    @Volatile
    private var lastAtElapsed: Long = 0L

    /**
     * 监听器。`SENSOR_DELAY_NORMAL` 大约 5Hz，只存一个整数，不做任何计算，
     * 对电量的影响可以忽略（真机上长期挂着的代价写在报告里）。
     *
     * **关键一条（2026-11-24 真机踩到）**：设备平放在桌上时，`OrientationEventListener`
     * 会持续回调 [ORIENTATION_UNKNOWN]。这时必须**把已有样本作废**，不能沿用上一次的值 ——
     * 否则「上午横着拿过一下、现在平放在桌上」会被判成横屏，转场时把整块屏幕掰成横屏，
     * 遮罩也跟着转（正是本卡要消灭的现象）。平放 = 判断不了「手上怎么拿」= 本次不锁方向。
     */
    private val listener = object : OrientationEventListener(
        context.applicationContext,
        SensorManager.SENSOR_DELAY_NORMAL
    ) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) {
                // 平放 / 传感器给不出方向：作废，让 snapshot() 返回 null（本次不锁方向）
                lastDegrees = -1
                return
            }
            lastDegrees = orientation
            lastAtElapsed = SystemClock.elapsedRealtime()
        }
    }

    private var started: Boolean = false

    /** 开始监听（主线程；重复调用只生效一次）。 */
    fun start() {
        if (started) return
        started = true
        val available = listener.canDetectOrientation()
        if (!available) {
            Log.w(TAG, "重力方向监听不可用（传感器被禁用 / 设备不支持）→ 本次转场不锁方向")
            return
        }
        try {
            listener.enable()
            Log.i(TAG, "重力方向监听已启动（OrientationEventListener，SENSOR_DELAY_NORMAL ≈ 5Hz）")
        } catch (e: Exception) {
            Log.e(TAG, "启动重力方向监听失败（转场不锁方向，遮罩仍会显示）", e)
        }
    }

    /** 停止监听（主线程；服务销毁时调用）。 */
    fun stop() {
        if (!started) return
        started = false
        try {
            listener.disable()
            Log.i(TAG, "重力方向监听已停止")
        } catch (e: Exception) {
            Log.w(TAG, "停止重力方向监听失败（不影响功能）：${e.message}")
        }
    }

    /**
     * 取一次「现在手上是怎么拿的」。
     *
     * @return null = 设备平放 / 传感器不可用 / 样本太旧（超过 [MAX_SAMPLE_AGE_MS]）；
     *   这时调用方**不许**拿 `configuration.orientation` 或前台应用方向来兜底，
     *   只能「不锁方向」并在日志里说明（本卡硬性要求 1）。
     */
    fun snapshot(): GravityRotation? {
        val degrees = lastDegrees
        if (degrees < 0) return null
        val sampledAt = lastAtElapsed
        if (!GravityRotationRules.isUsable(sampledAt, SystemClock.elapsedRealtime())) return null
        return GravityRotation(
            orientationDegrees = GravityRotationRules.normalize(degrees),
            surfaceRotation = GravityRotationRules.surfaceRotationOf(degrees),
            sampledAtElapsed = sampledAt
        )
    }

    companion object {
        /** 样本最老可以用多久（毫秒），与 [GravityRotationRules.MAX_SAMPLE_AGE_MS] 同一口径。 */
        const val MAX_SAMPLE_AGE_MS: Long = GravityRotationRules.MAX_SAMPLE_AGE_MS
    }
}

/**
 * 一次「重力方向」采样结果（任务 90JD1）。
 *
 * @param orientationDegrees 原始重力角度（0–359，日志用）
 * @param surfaceRotation 换算出来的显示旋转（0–3，直接写进 `user_rotation`）
 * @param sampledAtElapsed 采样时刻（开机毫秒），用来判断这枚样本有多旧
 */
data class GravityRotation(
    val orientationDegrees: Int,
    val surfaceRotation: Int,
    val sampledAtElapsed: Long
) {
    /** 日志写法：`重力=270°（横屏）→ 锁定 user_rotation=1`。 */
    fun describe(): String =
        "重力=${orientationDegrees}°（" +
            (if (GravityRotationRules.isLandscape(surfaceRotation)) "横屏" else "竖屏") +
            "）→ 锁定 user_rotation=${surfaceRotation}（" +
            GravityRotationRules.degreesOf(surfaceRotation) + "°）"
}

/**
 * 一次遮罩**为什么收起**（任务 90JD）。
 *
 * 中文标签直接进日志：排查时一眼能看出是「正常等到了首帧」，还是三条兜底里的哪一条。
 */
enum class ModeTransitionEnd(val label: String) {
    /** 段二正常路径：目标首帧已确认，**且**整段桌搭动作（解冻 / 启动 / 置顶）已经全部完成。 */
    FIRST_FRAME("目标应用首帧已确认、动作已完成"),

    /** 段一正常路径：目标已到前台，**且**动作（冻结 / Home）已经全部完成。 */
    FOREGROUND_AND_ACTION("目标已到前台、动作已完成"),

    /** 动作已完成，但目标一直没确认（到前台 / 首帧）：宽限期到了就放弃等待。 */
    ACTION_DONE_TARGET_MISSING("动作已完成但目标未确认（放弃等待）"),

    /** 兜底①：目标应用进程曾经活着、现在查不到了。 */
    FALLBACK_TARGET_GONE("兜底①：目标应用进程消失"),

    /** 兜底②之一：用户再次触发模式事件。 */
    FALLBACK_USER_EVENT("兜底②：用户再次触发模式事件"),

    /** 兜底②之二：前台服务被停止。 */
    FALLBACK_SERVICE_STOPPED("兜底②：前台服务停止"),

    /** 兜底③：遮罩显示超过 20 秒仍未确认到目标。 */
    FALLBACK_DEADLOCK("兜底③：遮罩显示超过 20 秒仍未确认目标")
}

/**
 * 「这个会话只收一次」的闩，同时记住收起的第一个原因（任务 90JD）。
 *
 * 为什么不用 AtomicBoolean：轮询命中、20 秒看门狗、兜底②请求可能同时到达，
 * 除了「只收一次」，还需要知道**是谁先到的**，日志才说得清命中了哪一条。
 */
class ModeTransitionEndLatch {

    /** 第一个收起原因；null = 还在等。 */
    @Volatile
    var end: ModeTransitionEnd? = null
        private set

    /** 是否已经决定收起（任何一条原因）。 */
    val isStopped: Boolean get() = end != null

    /** 抢占「收起」这件唯一的事；返回 true 表示本次抢到，调用方可以真的去收。 */
    fun stop(reason: ModeTransitionEnd): Boolean = synchronized(this) {
        if (end != null) {
            false
        } else {
            end = reason
            true
        }
    }
}

/** 遮罩等待期间，一次判定给出的结论（任务 90JD 修订版）。 */
enum class ModeTransitionVerdict {
    /** 目标已确认（段一=到前台 / 段二=首帧）且动作已完成 → 淡出收起。 */
    DONE,

    /** 兜底①：目标进程曾经活着，现在没了 → 立即收起。 */
    TARGET_PROCESS_GONE,

    /** 动作已完成但目标一直没确认，宽限期已过 → 收起（不算兜底，但要写清原因）。 */
    ACTION_DONE_NO_TARGET,

    /** 兜底③：超过 20 秒还没等到 → 立即收起。 */
    DEADLOCK_TIMEOUT,

    /** 继续等。 */
    KEEP_WAITING
}

/**
 * 遮罩等待期的**纯判定规则**（任务 90JD；2026-11-23 真机反馈后修订）。
 *
 * 这里没有任何 Android 类：输入是一堆探测结果，输出是「继续等 / 可以收 / 命中兜底」。
 * 真机上的进程消失、20 秒超时、动作完成但目标不来，都能在 JVM 单测里各跑一遍。
 */
object ModeTransitionWaitLogic {

    /** 兜底③的阈值：遮罩显示超过 20 秒仍未确认目标 → 视为异常，立即收起。 */
    const val DEADLOCK_MS: Long = 20_000L

    /**
     * 两次探测之间的间隔（毫秒）。
     *
     * 遮罩没有固定预算，间隔只影响「确认 → 收起」的反应速度；
     * 真机一次 `dumpsys` 本身要 150–600ms，所以这里取 120ms 就够，打不满 CPU。
     */
    const val LAUNCH_POLL_INTERVAL_MS: Long = 120L

    /**
     * 动作完成后，还愿意再等目标多久（毫秒）。
     *
     * 为什么需要：动作做完说明「该做的都做了」，此时目标还没确认到（比如 goHome 失败、
     * 解析不到桌面包）多半是出错了；再挂 20 秒会让人以为卡死。
     * 这不是正常路径的上限 —— 正常路径早在目标确认那一刻就收了。
     */
    const val ACTION_DONE_GRACE_MS: Long = 1_500L

    /**
     * 遮罩至少显示多久才允许收起（毫秒）。
     *
     * 2026-11-24 真机反馈：从桌面切回主面板时，悬浮面板自己会先拉起 MainActivity，
     * 遮罩的 addView 被排到后面；等它上屏时动作已经做完，原来会「一闪而过」。
     * 450ms 足够人眼确认「遮罩出现过」，又不会让正常路径明显变慢。
     */
    const val MIN_VISIBLE_MS: Long = 600L

    /**
     * 窗口 dump 读不到目标窗口时，允许「前台连续命中几次」就认账（任务 90JD1）。
     *
     * 为什么需要：`parseWindowFirstFrame` 靠 `Window #` 行里的 `包名/Activity` 认窗口；
     * 个别 ROM（或窗口还没建出来的那一瞬）会解析不到，返回 null（= 查不出来）。
     * 如果死等 `HAS_DRAWN`，遮罩只能靠「动作完成 + 1.5 秒宽限」收，正常路径会被拖慢。
     *
     * 折中口径：`frameDrawn == true` 立刻认；`frameDrawn == null` 且「前台连续两次都是目标」
     * 也认（此时 `dumpsys activity` 已经两次说它在最前面了，足够作为「已经上屏」的证据）。
     * `frameDrawn == false`（明确说还没画完）永不认。
     */
    const val WINDOW_UNKNOWN_FOREGROUND_HITS: Int = 2

    /**
     * 目标是否算「已经确认上屏」（任务 90JD1）。
     *
     * 三个输入分别对应三种真机现象：
     * - `frameDrawn == true`：窗口 `mHasSurface=true` + `mDrawState=HAS_DRAWN`，最硬的证据；
     * - `frameDrawn == null`：这次没解析到窗口（ROM 字段不同 / 还没建），退到「前台连续命中」；
     * - `foregroundHits`：**连续**几次探测到「前台就是目标」（中途变过就清零）。
     */
    fun confirmTarget(
        frameDrawn: Boolean?,
        foregroundHits: Int,
        unknownHits: Int = WINDOW_UNKNOWN_FOREGROUND_HITS
    ): Boolean = when (frameDrawn) {
        true -> true
        false -> false
        null -> foregroundHits >= unknownHits
    }

    /**
     * 判定一次探测的结果，**判定顺序本身就是口径**，单测逐条锁死：
     *
     * 1. 目标已确认（[targetSeen]：段一=到前台**且窗口已画出首帧** / 段二=首帧）**且**动作已完成
     *    **且**显示方向已稳定（[rotationStable]）→ [ModeTransitionVerdict.DONE]（哪怕已经超过 20 秒也认）；
     * 2. 段二里「目标进程曾经活着 → 现在查不到」→ [ModeTransitionVerdict.TARGET_PROCESS_GONE]（兜底①）；
     * 3. 动作已完成、目标却一直没确认，且过了 [actionGraceMs] → [ModeTransitionVerdict.ACTION_DONE_NO_TARGET]；
     * 4. 已显示时间 ≥ [deadlockMs] → [ModeTransitionVerdict.DEADLOCK_TIMEOUT]（兜底③）；
     * 5. 其余 → [ModeTransitionVerdict.KEEP_WAITING]。
     *
     * 为什么「动作完成」也是条件（使用者拍板②）：90C 的顺序是「起前台时钟 → 起后台 Live2D →
     * 再把时钟置顶」，时钟首帧出现时后台还没起完；回主面板也一样 —— 主面板先到前台，
     * 冻结还在跑。只按「到前台」收，冻结完成那一下就在遮罩外面了（2026-11-23 真机反馈）。
     *
     * 为什么「方向稳定」也是条件（任务 90JD1 要求 2）：只等 launcher 首帧就收，可能正好收在
     * 「屏幕还在转」的那一帧；遮罩一撤就看到半转不转的画面，观感就是「遮罩断开」。
     * 要求「连续两次采样一致」（[RotationStabilitySampler]）之后才收，收的时机一定在转屏结束之后。
     *
     * 注意：**没有**「等够 N 秒就收」这条正常路径 —— 20 秒只用于异常兜底，日志写明命中哪一条。
     *
     * @param wait 收的判据（段一=到前台 / 段二=首帧）
     * @param targetSeen 目标是否已确认（段一=到前台且首帧 / 段二=首帧 HAS_DRAWN）
     * @param actionFinished 状态机是否已发「转场结束」（冻结 / 解冻 / 启动全部做完）
     * @param actionFinishedElapsedMs 动作完成那一刻「遮罩已显示多少毫秒」；null = 还没完成
     * @param targetProcessSeen 本次遮罩期间是否见过目标进程活着；没见过就不判兜底①，
     *   否则「应用本来就还没启动」会被误判成「进程消失」
     * @param targetProcessAlive 本次探针结果：true 活着 / false 没了 / null 查不出来
     * @param rotationStable 显示方向是否已「连续两次采样一致」；段二（进桌搭）不判这一条，传 true
     */
    fun decide(
        wait: ModeTransitionWait,
        targetSeen: Boolean,
        actionFinished: Boolean,
        actionFinishedElapsedMs: Long?,
        elapsedMs: Long,
        targetProcessSeen: Boolean,
        targetProcessAlive: Boolean?,
        rotationStable: Boolean = true,
        deadlockMs: Long = DEADLOCK_MS,
        actionGraceMs: Long = ACTION_DONE_GRACE_MS
    ): ModeTransitionVerdict {
        if (targetSeen && actionFinished && rotationStable) {
            return ModeTransitionVerdict.DONE
        }
        if (wait == ModeTransitionWait.FIRST_FRAME && targetProcessSeen && targetProcessAlive == false) {
            return ModeTransitionVerdict.TARGET_PROCESS_GONE
        }
        if (actionFinished &&
            !targetSeen &&
            actionFinishedElapsedMs != null &&
            elapsedMs - actionFinishedElapsedMs >= actionGraceMs
        ) {
            return ModeTransitionVerdict.ACTION_DONE_NO_TARGET
        }
        if (elapsedMs >= deadlockMs) {
            return ModeTransitionVerdict.DEADLOCK_TIMEOUT
        }
        return ModeTransitionVerdict.KEEP_WAITING
    }
}

/**
 * 模式切换时盖住系统应用切换动画的全屏遮罩（任务 90I；任务 90IA 升级样式）。
 *
 * 为什么用 [OverlayHost] 而不是任务 13 的过渡页 Activity：
 * Activity 一旦被 `startActivity` 拉起，就会**退到目标应用后面**，盖不住切换；
 * `TYPE_APPLICATION_OVERLAY` 窗口才能一直压在目标应用上面，直到前台轮询命中或超时。
 *
 * 样式（90IA 起）：**标题 + 背景图**的过渡页 —— 三种切换按目标模式给标题，
 * 背景图优先取 `appearance.transitionBackgroundUri`、为空回退 `transition.imageUri`，
 * 读不到就只剩令牌底色 + 标题。构图本身在 [ModeTransitionContent] 里。
 *
 * 三条不能破的时序口径（与 90I 完全一致，本卡一个字都没改）：
 * 1. **出现即不透明、不做淡入**：状态机要等「首帧已绘制」才执行 startActivity / goHome，
 *    淡入会让动作开始时遮罩还是半透明，正好把要盖住的那一下硬切漏出来；
 *    背景图也是解码完直接换上，不播任何入场动画；
 * 2. **收起仍然 200ms 淡出**（reduceMotion 时直接移除，一次都不调动画器）；
 * 3. 收起时机（2026-11-23 真机反馈后）= **动作完成 + 目标确认**，不设固定上限，
 *    只有兜底三条（进程消失 / 服务停止或用户再次触发 / 20 秒）能让它提前收。
 *
 * 线程约定：所有方法都必须在主线程调用；[show] 里还会再检查一次，不在主线程直接返回 false。
 */
object ModeTransitionOverlay {

    /** 窗口业务 id；同一 id 重复 show 时 OverlayHost 会「先隐后显」。 */
    const val ID: String = "mode_transition"

    /** 只留 applicationContext，避免进程级单例持有 Activity。 */
    @Volatile
    private var appContext: Context? = null

    /** 当前挂着的遮罩内容；null 表示没有窗口。 */
    @Volatile
    private var content: ModeTransitionWindow? = null

    /** 防止淡出动画与超时看门狗同时触发，重复 removeView。 */
    @Volatile
    private var dismissing: Boolean = false

    /**
     * 挂上全屏遮罩（必须在主线程、必须在状态机动作之前调用）。
     *
     * 目标模式由 **CoreService 显式传入**（90IA 收尾拍板：不接受遮罩内部去状态机里取）；
     * 背景图与蒙层仍是当前配置的快照，从内存里的 `SettingsStore.settings` 读，不碰磁盘：
     * - 背景图：`appearance.transitionBackgroundUri` 优先，为空回退 `transition.imageUri`；
     * - 蒙层：`appearance.scrimPercent`，有图时最少 35%（[ModeTransitionStyle] 里判）。
     *
     * @param target 本次转场等哪个目标（决定标题）
     * @param onFirstFrame 遮罩第一帧真正绘制完成后回调；CoreService 用它回执状态机
     * @return true = 窗口已挂上；false = 没有悬浮窗权限 / addView 失败
     */
    fun show(
        context: Context,
        target: ModeTransitionTarget,
        targetRotation: Int,
        onFirstFrame: () -> Unit
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.e(TAG, "模式转场遮罩必须在主线程显示，本次拒绝（避免窗口加不上去）")
            return false
        }
        val app = context.applicationContext
        appContext = app
        dismissing = false

        val resolvedTarget = target
        val settings = SettingsStore.get(app).settings.value
        // 空串等同于没配置：不让一个无效 URI 把「回退到旧字段」这条规则吃掉
        val imageUri = settings.appearance.transitionBackgroundUri?.takeIf { it.isNotBlank() }
            ?: settings.transition.imageUri?.takeIf { it.isNotBlank() }
        val title = app.getString(ModeTransitionStyle.titleResOf(resolvedTarget))
        Log.i(
            TAG,
            "模式转场遮罩参数：目标=$resolvedTarget，标题=「$title」，" +
                "背景图=" + (if (imageUri != null) "有（异步解码 + 降采样）" else "无（令牌底色）") +
                "，蒙层设置=" + settings.appearance.scrimPercent + "%（有图时下限 " +
                ModeTransitionStyle.MIN_IMAGE_SCRIM_PERCENT + "%），" +
                "目标方向=${targetRotation}（${GravityRotationRules.degreesOf(targetRotation)}°，" +
                "内容会按屏幕方向反向补偿）"
        )

        val newContent = ModeTransitionWindow(
            target = resolvedTarget,
            title = title,
            backgroundUri = imageUri,
            scrimPercent = settings.appearance.scrimPercent,
            reduceMotion = settings.appearance.reduceMotion,
            targetRotation = targetRotation,
            onFirstFrame = onFirstFrame,
            onOrientationReapply = { reapply(app) }
        )
        content = newContent
        val ok = try {
            OverlayHost.get(app).show(ID, newContent, windowParams())
            OverlayHost.get(app).isShowing(ID)
        } catch (e: Exception) {
            Log.e(TAG, "模式转场遮罩挂窗口抛异常", e)
            false
        }
        if (!ok) {
            content = null
            Log.e(TAG, "模式转场遮罩没有挂上窗口（多半没有悬浮窗权限）；状态机会在 500ms 后放行")
            return false
        }
        Log.i(TAG, "模式转场遮罩已加窗口：令牌底色 + 标题 + 背景图（异步）、吞触摸；等首帧确认后再切应用")
        return true
    }

    /** 遮罩窗口参数：全屏、吞触摸（90I 口径，本卡未改）。 */
    private fun windowParams(): WindowParams = WindowParams(
        // -1 = MATCH_PARENT：让窗口跟着屏幕走，转屏时也不用重新算像素
        widthPx = ViewGroup.LayoutParams.MATCH_PARENT,
        heightPx = ViewGroup.LayoutParams.MATCH_PARENT,
        // 遮罩期间吞掉触摸：避免用户点到被盖住的旧界面，造成误触
        touchable = true
    )

    /**
     * 按当前方向重建遮罩窗口（2026-11-24 真机反馈）。
     *
     * 真机上转屏后遮罩会停在旧方向：竖屏遮罩压在横屏画面上时两边会露出桌面。
     * 重建一次（宿主同 id = 先隐后显）能保证窗口与内容都是新方向的。
     */
    private fun reapply(app: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        if (content == null || dismissing) return
        try {
            // 原地更新窗口参数：窗口不摘除 → 转屏瞬间不会出现「没有遮罩」的空档
            val ok = OverlayHost.get(app).updateWindowParams(ID, windowParams())
            Log.i(TAG, "遮罩已按新方向原地重排（结果=$ok，MATCH_PARENT，覆盖整屏）")
        } catch (e: Exception) {
            Log.e(TAG, "遮罩按新方向重排失败（保留原窗口）", e)
        }
    }

    /**
     * 把已经在显示的遮罩**重新压到最上层**（2026-11-24 使用者拍板）。
     *
     * 为什么需要：Live2D 桌宠（`com.pavastudio…floatingviewer`）自己也是
     * `TYPE_APPLICATION_OVERLAY`，它在桌搭启动后添加，层级就压在我们的遮罩上面
     * （真机逐帧 `docs/截图/90jd/g3.png` 里角色直接挡到了标题）。系统没有公开的「置顶」API，
     * 只能按同一个 id 再 show 一次 —— 宿主的语义是「先隐后显」，等于把窗口重新加到最上面。
     *
     * 代价：会有一次极短的重建闪烁；所以调用方（CoreService）只在「检测到别的应用窗口
     * 压在最上层」且**每个包只做一次**时调用。
     *
     * @return true = 已经重新挂上
     */
    fun raise(context: Context): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.w(TAG, "必须主线程才能把遮罩抬到最上层，本次忽略")
            return false
        }
        val app = context.applicationContext
        val current = content
        if (current == null) {
            Log.i(TAG, "遮罩抬层请求忽略：当前没有遮罩")
            return false
        }
        appContext = app
        return try {
            OverlayHost.get(app).show(ID, current, windowParams())
            Log.i(TAG, "遮罩已重新压到最上层（被后来的悬浮窗盖住过）")
            true
        } catch (e: Exception) {
            Log.e(TAG, "遮罩抬层失败（保持原样，不影响收尾判定）", e)
            false
        }
    }

    /**
     * 收起遮罩：有动效时淡出 200ms，reduceMotion 时直接移除。
     *
     * @param onRemoved 窗口真正 removeView 之后回调（CoreService 用它记总耗时）
     */
    fun dismiss(reduceMotion: Boolean, onRemoved: () -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.e(TAG, "模式转场遮罩必须在主线程收起，本次忽略（等 1.5 秒兜底）")
            return
        }
        if (dismissing) return
        val current = content
        if (current == null) {
            onRemoved()
            return
        }
        dismissing = true
        Log.i(
            TAG,
            "模式转场遮罩准备收起：reduceMotion=$reduceMotion，" +
                "淡出=" + (if (reduceMotion) 0 else ModeTransitionTiming.FADE_OUT_MS) + "ms"
        )
        ModeTransitionTiming.dismissWithPolicy(
            reduceMotion = reduceMotion,
            fadeOut = { durationMs, onEnd -> current.fadeOut(durationMs, onEnd) },
            removeNow = {
                removeNow(
                    if (reduceMotion) "reduceMotion=true 直接移除" else "200ms 淡出完成",
                    expected = current
                )
                onRemoved()
            }
        )
    }

    /** 服务销毁 / 收起异常时的强制兜底：不播放动画，立刻 removeView。 */
    fun hideNow(context: Context, reason: String) {
        val app = context.applicationContext
        appContext = app
        dismissing = true
        content = null
        try {
            OverlayHost.get(app).hide(ID)
        } catch (e: Exception) {
            Log.e(TAG, "模式转场遮罩强制移除失败（$reason）", e)
        }
        Log.i(TAG, "模式转场遮罩已强制移除（$reason）")
    }

    /**
     * 真正 removeView；必须在主线程。
     *
     * [expected] 是发起淡出的那个内容实例。如果淡出期间已经有一张新遮罩顶替，
     * 说明旧窗口早被 OverlayHost 的「同 id 先隐后显」拆掉了，这里绝不能按 id 再 hide 一次，
     * 否则会把新遮罩误删（连点两次模式按钮时会出现）。
     */
    private fun removeNow(reason: String, expected: ModeTransitionWindow?) {
        if (content !== expected) {
            Log.i(TAG, "模式转场遮罩的淡出结束时窗口已被新遮罩替换，本次不再 removeView（$reason）")
            return
        }
        content = null
        val app = appContext
        if (app != null) {
            try {
                OverlayHost.get(app).hide(ID)
            } catch (e: Exception) {
                Log.e(TAG, "模式转场遮罩 removeView 失败（$reason）", e)
            }
        }
        Log.i(TAG, "模式转场遮罩窗口已移除（$reason）")
    }
}

/**
 * 遮罩窗口里的内容（任务 90IA 起是「标题 + 背景图」的过渡页）。
 *
 * 首帧确认仍用 [ViewTreeObserver.OnPreDrawListener]（90I 的口径一个字没改）：
 * 它比 Compose 的 recomposition 更早，而且此时 View 自己的不透明底色与标题已经铺好，
 * 正是「遮罩真的盖住屏幕」的那一帧；确认之后状态机才放行 `startActivity` / `goHome`。
 *
 * 背景图是**后到**的，但不许白闪，也不许淡入：
 * 1. 窗口一挂上，ComposeView 先铺令牌底色、Compose 立刻画标题 —— 首帧不可能露白；
 * 2. 解码在 Dispatchers.IO 上按屏幕尺寸降采样（TransitionRules.calculateInSampleSize），
 *    回到主线程才替换成 ImageBitmap；到得早就早显示，到得晚就只剩底色；
 * 3. 图到达时**不播任何入场动画**：遮罩必须「出现即不透明」，
 *    给图加淡入等于把要盖住的那一下硬切再露一次。
 */
private class ModeTransitionWindow(
    /** 目标模式：标题为空时用它兜底查资源（正常路径标题已由外层查好）。 */
    private val target: ModeTransitionTarget,
    /** 已经按目标模式查好的标题文案（外层会写进日志，两处永远一致）。 */
    private val title: String,
    /** 背景图 SAF URI；null = 没有图，直接用令牌底色。 */
    private val backgroundUri: String?,
    /** 蒙层强度（%），有图时实际不会低于 35%。 */
    private val scrimPercent: Int,
    /** 「减少动效」：true 时标题下方的加载点不再跳动（静态三点）。 */
    private val reduceMotion: Boolean,
    /**
     * 本次转场要摆成的方向（0–3）：重力方向；没有重力样本时是「点下去那一刻的方向」。
     *
     * 遮罩内容会按 `targetRotation` 与**当前显示方向**的差值反向旋转（方案 B），
     * 所以哪怕屏幕在中途被前台应用掰过去，用户眼里遮罩也不动。
     */
    private val targetRotation: Int,
    private val onFirstFrame: () -> Unit,
    /** 转屏后按新方向重排窗口（由 [ModeTransitionOverlay] 提供，内容类不直接碰宿主）。 */
    private val onOrientationReapply: () -> Unit
) : OverlayContent {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var view: ComposeView? = null

    private var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null

    /** Compose 读它决定画不画背景图；只在主线程写（onCreate / 解码回来 / onDestroy）。 */
    private var backgroundImage by mutableStateOf<ImageBitmap?>(null)

    /**
     * 当前显示方向（`Display.rotation`，0–3）；Compose 读它算补偿角度。
     *
     * 用 [DisplayManager.DisplayListener] 盯着：屏幕每转一次就更新，内容立刻反向补回来，
     * 所以「遮罩翻一下」在用户眼里不会发生（只有窗口重挂的一帧，见报告）。
     */
    private var displayRotation by mutableStateOf(0)

    /** 拿默认显示器；null = 还没建好 / 拿不到（这时不做补偿，等于 0°）。 */
    private var displayManager: DisplayManager? = null

    /** 显示变化的监听器；onDestroy 必须注销，否则会漏。 */
    private var displayListener: DisplayManager.DisplayListener? = null

    /** 已经显示在画面上的图；onDestroy 必须回收（硬要求：不许把整张原图丢给 GC）。 */
    @Volatile
    private var displayedBitmap: Bitmap? = null

    /**
     * 只跑背景图解码。
     *
     * 刻意**不在 onDestroy 里 cancel**：解码跑在 NonCancellable + IO 上，
     * 若外层 Job 先被取消，`withContext` 返回时协程已处于取消状态、会在恢复点直接抛异常，
     * 那张刚解出来的 Bitmap 就没有任何人回收。让它自然跑完、由 [active] 判断去留，
     * 才是「遮罩几百毫秒就关掉」场景下不漏 Bitmap 的写法（任务 13 的 Activity 同理）。
     */
    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** onDestroy 之后不再回调首帧，也拒绝把解码结果塞进已销毁的画面。 */
    @Volatile
    private var active: Boolean = true

    @Volatile
    private var frameReported: Boolean = false

    @Volatile
    private var fadeEnded: Boolean = false

    override fun onCreate(ctx: Context): ComposeView {
        val composeView = ComposeView(ctx)
        view = composeView
        // 关键：窗口一挂上就先用 View 自己的背景色铺一层不透明令牌底色。
        // 不能只等 Compose 首帧 —— 那之前窗口是透明的，正好会漏出要盖住的那一下硬切。
        composeView.setBackgroundColor(ModeTransitionStyle.baseBackgroundArgb())
        // 先对齐一次当前显示方向，再开始监听（之后每次转屏都会更新）
        syncDisplayRotation(ctx)
        startDisplayListener(ctx)
        Log.i(
            TAG,
            "模式转场遮罩方向补偿：目标=${targetRotation}，屏幕=${displayRotation}，" +
                "补偿=" + compensationDegrees(targetRotation, displayRotation) + "°"
        )
        composeView.setContent {
            ModeTransitionOriented(
                targetRotation = targetRotation,
                displayRotation = displayRotation
            ) {
                ModeTransitionContent(
                    target = target,
                    title = title,
                    background = backgroundImage,
                    scrimPercent = scrimPercent,
                    reduceMotion = reduceMotion
                )
            }
        }
        installFirstFrameListener(composeView)
        // 背景图最后才开始解：标题与底色已经准备好，解码永远不挡首帧
        startBackgroundLoad(ctx)
        return composeView
    }

    /** 读一次当前显示方向（失败就保持上一次的值，绝不抛）。 */
    private fun syncDisplayRotation(ctx: Context) {
        try {
            val manager = displayManager
                ?: ctx.getSystemService(DisplayManager::class.java)?.also { displayManager = it }
            val rotation = manager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
            if (rotation != null && rotation != displayRotation) {
                Log.i(
                    TAG,
                    "模式转场遮罩感知到屏幕方向变化：${displayRotation} → ${rotation}，" +
                        "内容补偿=" + compensationDegrees(targetRotation, rotation) + "°"
                )
                displayRotation = rotation
            }
        } catch (e: Exception) {
            Log.w(TAG, "读取显示方向失败（本次不做补偿）：${e.message}")
        }
    }

    /** 盯着显示变化：屏幕一被掰，内容立刻反向补回来。 */
    private fun startDisplayListener(ctx: Context) {
        if (displayListener != null) return
        val manager = displayManager
            ?: ctx.getSystemService(DisplayManager::class.java)?.also { displayManager = it }
            ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) syncDisplayRotation(ctx)
            }
        }
        try {
            manager.registerDisplayListener(listener, mainHandler)
            displayListener = listener
        } catch (e: Exception) {
            Log.w(TAG, "注册显示监听失败（转屏时不做补偿）：${e.message}")
        }
    }

    /** 注销显示监听（onDestroy 必须调，否则每次转场都会漏一个监听器）。 */
    private fun stopDisplayListener() {
        val listener = displayListener ?: return
        displayListener = null
        try {
            displayManager?.unregisterDisplayListener(listener)
        } catch (e: Exception) {
            Log.w(TAG, "注销显示监听失败（不影响功能）：${e.message}")
        }
    }

    /**
     * 异步解码背景图（Dispatchers.IO + 降采样），完成后再回主线程替换。
     *
     * 没图 / 读不到 / 授权被回收都只留一行日志，画面继续用令牌底色 + 标题，**不崩、不白闪**。
     */
    private fun startBackgroundLoad(ctx: Context) {
        val raw = backgroundUri
        if (raw.isNullOrBlank()) {
            Log.i(TAG, "模式转场遮罩没有背景图：本次只显示令牌底色 + 标题「$title」")
            return
        }
        val app = ctx.applicationContext
        // 全屏 centerCrop：按「可见裁切区 + 像素预算」算采样倍数，绝不把整张原图读进内存
        val metrics = app.resources.displayMetrics
        decodeScope.launch {
            val bitmap = withContext(NonCancellable + Dispatchers.IO) {
                decodeSampledBitmap(
                    context = app,
                    uri = Uri.parse(raw),
                    viewWidth = metrics.widthPixels,
                    viewHeight = metrics.heightPixels,
                    sampleSizeOf = { srcWidth, srcHeight, width, height ->
                        ModeTransitionStyle.coverSampleSize(srcWidth, srcHeight, width, height)
                    }
                )
            }
            if (bitmap == null) {
                Log.w(TAG, "模式转场遮罩背景图读不到，回退令牌底色：$raw")
                return@launch
            }
            if (!active) {
                // 窗口已经关掉：刚解出来的图没有归宿，立刻回收
                bitmap.recycle()
                return@launch
            }
            backgroundImage = bitmap.asImageBitmap()
            displayedBitmap = bitmap
            Log.i(
                TAG,
                "模式转场遮罩背景图已显示（不淡入）：${bitmap.width}x${bitmap.height}，标题「$title」"
            )
        }
    }

    /** 第一次 preDraw 就是遮罩窗口真正上屏的那一帧；只回调一次。 */
    private fun installFirstFrameListener(composeView: ComposeView) {
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (active && !frameReported) {
                    frameReported = true
                    Log.i(
                        TAG,
                        "模式转场遮罩首帧已绘制（令牌底色 + 标题「$title」，可以开始切应用）"
                    )
                    onFirstFrame()
                }
                composeView.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        }
        preDrawListener = listener
        composeView.viewTreeObserver.addOnPreDrawListener(listener)
    }

    override fun onOrientationChanged(portrait: Boolean) {
        // 2026-11-24 真机反馈：转屏后遮罩会停在旧方向（竖屏遮罩压在横屏画面上，两边露出桌面）。
        // 注意**不能**重建窗口 —— 重建会有一帧空窗，用户看到的就是「遮罩断开」。
        // 这里改用原地 relayout（宿主 updateWindowParams），窗口不摘除、不留空档。
        Log.i(TAG, "模式转场遮罩遇到转屏（portrait=$portrait）→ 原地重排窗口（不重建、不断开）")
        onOrientationReapply()
    }

    override fun onDestroy() {
        active = false
        stopDisplayListener()
        mainHandler.removeCallbacksAndMessages(null)
        val listener = preDrawListener
        if (listener != null) {
            try {
                view?.viewTreeObserver?.removeOnPreDrawListener(listener)
            } catch (e: Exception) {
                // 窗口已经 detach 时 ViewTreeObserver 可能不可用，不影响后续清理
                Log.i(TAG, "模式转场遮罩移除 preDraw 监听时窗口已 detach：${e.message}")
            }
        }
        preDrawListener = null
        view = null
        // 先断开 Compose 对图的引用，再回收 Bitmap（顺序与任务 13 的过渡页 onDestroy 一致）
        backgroundImage = null
        displayedBitmap?.recycle()
        displayedBitmap = null
        Log.i(TAG, "模式转场遮罩窗口内容已释放：标题与背景图引用已清空")
    }

    /** 淡出 200ms；即使系统把动画取消，也在同一 200ms 兜底回调里保证窗口能被移除。 */
    fun fadeOut(durationMs: Long, onEnd: () -> Unit) {
        val target = view
        if (target == null) {
            onEnd()
            return
        }
        val finish = Runnable {
            if (fadeEnded) return@Runnable
            fadeEnded = true
            mainHandler.removeCallbacksAndMessages(null)
            Log.i(TAG, "模式转场遮罩淡出结束（${durationMs}ms）")
            onEnd()
        }
        // 兜底与动画同一时刻触发：宁可直接移除，也不能把 1.5 秒总预算拖长
        mainHandler.postDelayed(finish, durationMs)
        target.animate()
            .alpha(0f)
            .setDuration(durationMs)
            .withEndAction(finish)
            .start()
    }
}