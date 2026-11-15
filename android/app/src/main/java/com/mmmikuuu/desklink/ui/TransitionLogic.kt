package com.mmmikuuu.desklink.ui

import android.content.Intent
import androidx.compose.ui.graphics.toArgb
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 过渡页的两种用途（任务 13）。
 *
 * - [WAKE]：用户点「开机」后一直显示，直到就绪端口连通（成功）或超时（失败）；
 * - [SHUTDOWN]：电脑发来 `power.off` 后显示固定时长，到点自动关闭。
 *
 * 用枚举而不是两个 boolean：Activity 里所有分支都按它走，永远不会出现
 * 「既像开机又像关机」的半截状态。
 */
internal enum class TransitionMode(val value: String) {

    /** 手动唤醒（只由 [com.mmmikuuu.desklink.mode.ModeEvent.WakeClicked] 触发）。 */
    WAKE("wake"),

    /** 电脑关机（只由 `power.off` 且「关机自动退桌搭」打开时触发）。 */
    SHUTDOWN("shutdown");

    companion object {
        /** 按 Intent 里存的字符串找模式；认不出来返回 null（界面据此直接关闭，绝不瞎猜）。 */
        fun fromValue(value: String?): TransitionMode? =
            entries.firstOrNull { it.value == value }
    }
}

/**
 * 过渡页的**纯逻辑**（任务 13）。
 *
 * 为什么单独放一个文件：下面这些规则全是「输入 → 输出」的纯函数，
 * 在 JVM 单测里就能把边界锁死，不用为了验一个采样倍数去真机看 logcat。
 *
 * 三个必须守住的点：
 * 1. [calculateInSampleSize] 按 **View 尺寸**算采样，绝不让整张原图进内存；
 * 2. [hasPersistableReadGrant] 是 SAF 的硬闸门（FEASIBILITY.md C-9 / F-21）：
 *    两个 flag 少一个就**不许**调 `takePersistableUriPermission`；
 * 3. [shouldShowOnPowerOff] 是「什么时候该显示动画」的唯一判断：
 *    电脑自行开机、没收到 `power.off`、或开关关闭时都不显示。
 */
internal object TransitionRules {

    /** 目前唯一实现的动效：淡入淡出（§10 没有要求别的）。 */
    const val EFFECT_FADE: String = "fade"

    /** 淡入时长（毫秒）。 */
    const val ENTER_FADE_MS: Long = 200L

    /** 淡出时长（毫秒）；Activity 真正 finish 在这之后。 */
    const val EXIT_FADE_MS: Long = 200L

    /**
     * 兜底背景色：不透明黑（与 `TransitionConfig.backgroundColorHex` 的默认值一致）。
     *
     * 用 Int 而不是字符串，是为了让「解析失败就用它」只有一个出口。
     */
    val DEFAULT_BACKGROUND_ARGB: Int = Tokens.Legacy.defaultBackground.toArgb()

    /**
     * 唤醒结果等待上限（毫秒）。
     *
     * WakeController 自己的总时长是 60 秒；这里多留 15 秒余量，只作**安全网**：
     * 万一 `WakeClicked` 没真正启动一轮唤醒（事件被合并、进程刚重启等），
     * 过渡页也不能永远停在「正在唤醒」上。正常路径永远走不到这个值。
     */
    const val WAKE_WATCHDOG_MS: Long = 75_000L

    /** 采样倍数的上限：防止超大图 + 异常尺寸导致 `sample * 2` 溢出。 */
    private const val MAX_SAMPLE: Int = 1 shl 16

    /**
     * 动效统一按淡入淡出处理。
     *
     * 任务 13 的边界是「只支持 fade」：配置里可能存着 slide / zoom（任务 12 的候选项），
     * 这里**不报错、不改配置**，一律按 fade 播放，并在报告里写明。
     */
    fun normalizeEffect(effect: String?): String = EFFECT_FADE

    /** 这个配置值是不是当前真正支持的动效；只用于打日志，不影响播放。 */
    fun isSupportedEffect(effect: String?): Boolean =
        effect?.trim()?.lowercase() == EFFECT_FADE

    /**
     * 解析 `#AARRGGBB` / `#RRGGBB`（也接受不带 `#` 的写法）。
     *
     * 返回 null 表示格式不认识，由调用方回退到 [DEFAULT_BACKGROUND_ARGB]。
     * 不直接调 `android.graphics.Color.parseColor`：那个方法在 JVM 单测里不可用，
     * 而且它遇到非法值会抛异常，不适合「读配置」这种必须容错的场景。
     */
    fun parseColorHex(hex: String?): Int? {
        val text = hex?.trim()?.removePrefix("#") ?: return null
        if (text.length != 6 && text.length != 8) return null
        if (!text.all { it.isHexDigit() }) return null
        val value = text.toLongOrNull(16) ?: return null
        return if (text.length == 6) (0xFF000000L or value).toInt() else value.toInt()
    }

    /** 解析背景色；解析不出来就用不透明黑，绝不让过渡页变成透明或崩溃。 */
    fun resolveBackgroundArgb(hex: String?): Int =
        parseColorHex(hex) ?: DEFAULT_BACKGROUND_ARGB

    /**
     * 关机动画时长：限制在设置页允许的 0–60000 毫秒内。
     *
     * 配置可能被手工改坏（负数、超出范围），这里统一夹紧，避免 `postDelayed` 收到怪值。
     */
    fun resolveShutdownDuration(durationMs: Long): Long =
        durationMs.coerceIn(DURATION_MIN_MS.toLong(), DURATION_MAX_MS.toLong())

    /**
     * 收到 `power.off` 时要不要显示关机过渡页（任务 13 第 4 条）。
     *
     * 三个条件缺一不可：
     * 1. 收到了 `power.off`（调用方保证；电脑自行开机走的是 PowerOn，不会问到这里）；
     * 2. 设置里「关机自动退桌搭」打开；
     * 3. 时长大于 0（时长为 0 等于不播放，没必要弹一个立刻消失的页面）。
     */
    fun shouldShowOnPowerOff(
        autoExitDeskOnShutdown: Boolean,
        shutdownDurationMs: Long
    ): Boolean = autoExitDeskOnShutdown && resolveShutdownDuration(shutdownDurationMs) > 0L

    /**
     * 手动唤醒的配置前置条件。
     *
     * 与 `ModeController.handleWakeClicked` 的校验保持一致（PC 地址、WOL MAC），
     * 外加就绪端口范围（WakeController 会校验）。
     *
     * 为什么在**弹过渡页之前**还要挡一次：如果配置不全，状态机会直接给中文错误、
     * 根本不会启动唤醒；这时过渡页要是已经弹出来，就会永远停在「正在唤醒」。
     */
    fun canStartManualWake(settings: AppSettings): Boolean =
        settings.pcHost.isNotBlank() &&
            settings.wolMac.isNotBlank() &&
            settings.readyPort in 1..65_535

    /**
     * SAF 硬闸门（FEASIBILITY.md C-9 / F-21）：
     * 返回 Intent 必须**同时**带 READ 与 PERSISTABLE 两个 flag，才允许持久化。
     *
     * 少任何一个都直接返回 false，调用方给「请重新选择图片」，
     * **绝不**去试 `takePersistableUriPermission`（那会抛 SecurityException）。
     *
     * 说明：这里直接引用 [Intent] 的常量，不自己另写 0x1 / 0x40，避免两处数值不一致。
     */
    fun hasPersistableReadGrant(flags: Int): Boolean {
        val hasRead = flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        val hasPersistable = flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0
        return hasRead && hasPersistable
    }

    /**
     * 计算 `BitmapFactory.Options.inSampleSize`（2 的幂）。
     *
     * 关键：过渡页用 `fitCenter` 显示图片，图片最终会被缩放到**能放进 View 的最大尺寸**，
     * 所以采样目标不是「View 宽 × View 高」，而是「保持原图比例、刚好放进 View」的尺寸。
     *
     * 举例：4000×3000 的横图放进 1440×3200 的竖屏，显示尺寸是 1440×1080，
     * 采样 2 后解码成 2000×1500 就够清晰；如果按「两边都要大于 View」的常见算法，
     * 会判定 3000 < 3200 而直接采样 1，把 4000×3000（约 48MB）整个读进内存 —— 正是本任务禁止的。
     *
     * @return 1 表示原图不比 View 大，可以原样解码（此时原图本身就不大）
     */
    fun calculateInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        viewWidth: Int,
        viewHeight: Int
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0) return 1
        if (viewWidth <= 0 || viewHeight <= 0) return 1

        // fitCenter 的缩放比例：取「宽、高各自能放下」里更小的那个
        val scale = min(
            viewWidth.toDouble() / srcWidth.toDouble(),
            viewHeight.toDouble() / srcHeight.toDouble()
        )
        // 原图本来就比 View 小：不采样，直接原样解码（此时整张图也不大）
        if (scale >= 1.0) return 1

        val targetWidth = (srcWidth * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (srcHeight * scale).roundToInt().coerceAtLeast(1)

        var sample = 1
        // 每次翻倍，直到再翻一倍就会小于显示尺寸为止
        while (sample < MAX_SAMPLE &&
            srcWidth / (sample * 2) >= targetWidth &&
            srcHeight / (sample * 2) >= targetHeight
        ) {
            sample *= 2
        }
        return sample
    }
}
