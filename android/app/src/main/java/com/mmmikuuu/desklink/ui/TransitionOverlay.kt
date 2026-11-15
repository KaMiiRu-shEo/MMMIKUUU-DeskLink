@file:android.annotation.SuppressLint("ExifInterface")

package com.mmmikuuu.desklink.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.core.WakeController
import com.mmmikuuu.desklink.core.WakeState
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.AppearanceConfig
import com.mmmikuuu.desklink.data.RingLog
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent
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

/**
 * 有背景图时，蒙层强度的可读性下限（%）。
 *
 * 设置页允许把 appearance.scrimPercent 调到 0；但过渡页是**白字压在图片上**，
 * 浅色照片 + 0% 蒙层会让标题直接看不见。所以过渡页在实际渲染时至少压 35%，
 * 用户调得更高就按用户的来（上限仍是 80）。
 * 无图时不加这一层：令牌底色本身已经够深。
 */
private const val MIN_IMAGE_SCRIM_PERCENT = 35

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
                    .copy(alpha = snapshot.scrimAlpha)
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
                val decoded = decodeSampledBitmap(uri, viewWidth, viewHeight)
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

    /**
     * 读原图尺寸 → 算 `inSampleSize` → 采样解码 → 按 EXIF 方向摆正。
     *
     * 全程最多同时持有一张「采样后」的 Bitmap；原图从来不会被整张解码。
     */
    private fun decodeSampledBitmap(uri: Uri, viewWidth: Int, viewHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
        } catch (e: Exception) {
            Log.e(TAG, "读取背景图尺寸失败：${e.message}", e)
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Log.e(TAG, "背景图尺寸非法：${bounds.outWidth}x${bounds.outHeight}")
            return null
        }

        val sampleSize = TransitionRules.calculateInSampleSize(
            bounds.outWidth,
            bounds.outHeight,
            viewWidth,
            viewHeight
        )
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, options)
            }
        } catch (e: Exception) {
            Log.e(TAG, "解码背景图失败：${e.message}", e)
            return null
        } ?: return null

        Log.i(
            TAG,
            "背景图解码：原图 ${bounds.outWidth}x${bounds.outHeight}，目标 ${viewWidth}x${viewHeight}，" +
                "inSampleSize=$sampleSize，解码后 ${decoded.width}x${decoded.height}"
        )
        return rotateByExif(decoded, readExifRotation(uri))
    }

    /** 读 EXIF 方向（手机相册里的照片常见 90° / 180° / 270°）。失败按不旋转处理。 */
    private fun readExifRotation(uri: Uri): Int = try {
        contentResolver.openInputStream(uri)?.use { input ->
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
     * 先按设置钳 0–80，再抬到 [MIN_IMAGE_SCRIM_PERCENT]：过渡页是白字压图，
     * 没有下限时浅色照片会让标题消失。这个下限只作用于**有图**的情况。
     */
    val scrimAlpha: Float
        get() = scrimPercent
            .coerceIn(AppearanceConfig.SCRIM_PERCENT_MIN, AppearanceConfig.SCRIM_PERCENT_MAX)
            .coerceAtLeast(MIN_IMAGE_SCRIM_PERCENT) / 100f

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
