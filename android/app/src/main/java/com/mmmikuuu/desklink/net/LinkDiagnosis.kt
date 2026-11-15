package com.mmmikuuu.desklink.net

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/*
 * 任务 26：「这台电脑以前能不能连上」的只读诊断。
 *
 * 为什么单独放一个文件：四态（连接中 / 在线 / 离线 / 错误）的判定在 [PcStateProvider] 里，
 * 本文件只负责两件纯计算：
 * 1. 根据「上次在线时间」判断这台电脑是「从未连上」还是「多久以前连上过」（错误提示语要用）；
 * 2. 把那个时间戳格式化成「11-15 22:28」这种给人看的样子（状态块要用）。
 *
 * 三条约束：
 * 1. 纯函数：输入时间戳，输出枚举 / 字符串，不读存储、不碰 Android；
 * 2. 纯 JVM：**不 import 任何 android.* / androidx.***，可以脱离设备直接单测；
 * 3. 不带中文文案：单位与句子全在 strings.xml，这里只给「量 + 单位」和纯数字格式的日期。
 */

/**
 * 「多久以前」的显示单位（口径由使用者在任务 26 收尾时拍板：见 [agoSpanOf]）。
 */
enum class AgoUnit {
    /** 10 分钟以内：一律说「刚刚」，不显示具体分钟数。 */
    JUST_NOW,

    /** 1 小时以内：分钟。 */
    MINUTES,

    /** 24 小时以内：小时。 */
    HOURS,

    /** 超过 24 小时：天。 */
    DAYS
}

/** 一个「多久以前」的量：数值 + 单位（[AgoUnit.JUST_NOW] 时 amount 恒为 0，界面不显示数字）。 */
data class AgoSpan(val amount: Long, val unit: AgoUnit)

/**
 * 三档诊断结果（任务 26 第 3 条）。
 *
 * 注意它**只喂给提示语**：在线 / 离线 / 连接中 / 错误的显示完全不经过这里，
 * 所以就算这里算错，也不会改变四态。
 */
sealed interface LinkDiagnosis {
    /** 从未连上过（[com.mmmikuuu.desklink.data.AppSettings.lastOnlineAt] 为 null 或 0）。 */
    data object NeverConnected : LinkDiagnosis

    /** 最近连上过：分钟为单位，0 表示不到 1 分钟。 */
    data class RecentlyOnline(val minutesAgo: Long) : LinkDiagnosis

    /** 很久以前连上过：小时为单位（超过 [RECENTLY_WINDOW_MS] 才算这一档）。 */
    data class LongAgo(val hoursAgo: Long) : LinkDiagnosis
}

/** 「最近」与「很久以前」的分界：24 小时。 */
const val RECENTLY_WINDOW_MS: Long = 24L * 60L * 60L * 1000L

/** 10 分钟以内一律说「刚刚」（使用者拍板的口径 B）。 */
const val JUST_NOW_LIMIT_MINUTES: Long = 10L

/** 一分钟的毫秒数（本文件内部换算用）。 */
private const val MINUTE_MS: Long = 60L * 1000L

/** 一小时的毫秒数（本文件内部换算用）。 */
private const val HOUR_MS: Long = 60L * MINUTE_MS

/**
 * 把「上次在线时间」换算成一档诊断。
 *
 * 口径：
 * - 从来没连上过（null / 0 / 负数）→ [LinkDiagnosis.NeverConnected]；
 * - 24 小时以内 → [LinkDiagnosis.RecentlyOnline]（分钟数，向下取整）；
 * - 超过 24 小时 → [LinkDiagnosis.LongAgo]（小时数）。
 *
 * 为什么把 0 当「从未连上」：[AppSettings] 里 null 才是「从未连上」，
 * 但手工改过 JSON 或旧版本写入 0 时，会显示成「上次在线：1970 年前」这种荒唐话。
 *
 * @param lastOnlineAt 上次在线时间（毫秒时间戳）；null = 从未连上过
 * @param now 当前时间（毫秒时间戳）；由调用方传入，本函数不读时钟，单测才能固定时间
 */
fun diagnose(lastOnlineAt: Long?, now: Long): LinkDiagnosis {
    if (lastOnlineAt == null || lastOnlineAt <= 0L) return LinkDiagnosis.NeverConnected
    // 手机时间被往回调过时 elapsed 会是负数：按「刚刚」处理，不许出现负的分钟数
    val elapsed = (now - lastOnlineAt).coerceAtLeast(0L)
    return if (elapsed <= RECENTLY_WINDOW_MS) {
        LinkDiagnosis.RecentlyOnline(elapsed / MINUTE_MS)
    } else {
        LinkDiagnosis.LongAgo(elapsed / HOUR_MS)
    }
}

/**
 * 把诊断结果翻成「多久以前」的量与单位；[LinkDiagnosis.NeverConnected] 返回 null。
 *
 * 口径 B（使用者在任务 26 收尾时拍板）：
 * - 10 分钟以内 → [AgoUnit.JUST_NOW]（说「刚刚」，不说「7 分钟前」）；
 * - 1 小时以内 → [AgoUnit.MINUTES]（11–59 分钟）；
 * - 24 小时以内 → [AgoUnit.HOURS]（1–24 小时）；
 * - 超过 24 小时 → [AgoUnit.DAYS]（1 天起）。
 *
 * 「10 分钟」是闭区间（正好 10 分钟还算刚刚），「1 小时」是开区间（正好 60 分钟显示「1 小时前」，
 * 不显示「60 分钟前」）。三条边界都写在 [LinkDiagnosisTest] 里。
 */
fun agoSpanOf(diagnosis: LinkDiagnosis): AgoSpan? = when (diagnosis) {
    LinkDiagnosis.NeverConnected -> null

    is LinkDiagnosis.RecentlyOnline -> when {
        diagnosis.minutesAgo <= JUST_NOW_LIMIT_MINUTES -> AgoSpan(0L, AgoUnit.JUST_NOW)
        diagnosis.minutesAgo < 60L -> AgoSpan(diagnosis.minutesAgo, AgoUnit.MINUTES)
        else -> AgoSpan(diagnosis.minutesAgo / 60L, AgoUnit.HOURS)
    }

    is LinkDiagnosis.LongAgo -> AgoSpan((diagnosis.hoursAgo / 24L).coerceAtLeast(1L), AgoUnit.DAYS)
}

/**
 * 「上次在线」那行的日期时刻格式（使用者拍板要「日期与时刻 + 相对时间」）。
 *
 * 只包含数字与分隔符，不含中文，所以不需要进 strings.xml；
 * 时区与语言取调用方传入的（默认手机当前设置），单测里固定成 Asia/Shanghai 才能断言具体字符串。
 */
private const val ONLINE_CLOCK_PATTERN: String = "MM-dd HH:mm"

/**
 * 把上次在线的时刻格式化成「11-15 22:28」。
 *
 * @param at 上次在线时间（毫秒时间戳）
 * @param zone 时区；默认手机当前时区
 * @param locale 语言；默认手机当前语言（本格式里没有文字，两种语言结果一致）
 */
fun formatOnlineClock(
    at: Long,
    zone: TimeZone = TimeZone.getDefault(),
    locale: Locale = Locale.getDefault()
): String = SimpleDateFormat(ONLINE_CLOCK_PATTERN, locale).apply {
    timeZone = zone
}.format(Date(at))

/**
 * 错误横幅该不该出现（任务 26，使用者口径：「连不上再说，配置问题立刻说」）。
 *
 * - 配置类（[LinkError.ConfigMissing] / [LinkError.TokenInvalid]）：**立即**显示，
 *   因为那是用户必须去设置页改的东西，等他手动点「连接」才提示等于把问题藏起来；
 * - 连线类（主机不通 / 电脑端没启动 / 其它链路异常）：只有用户手动点过「连接」、
 *   且这次仍然没连上（[manualAttemptFailed]）时才显示；平时电脑关机只显示「离线」。
 *
 * 这是纯函数，界面直接读它，所以「什么时候弹错误栏」也能在 JVM 单测里锁住。
 */
fun shouldShowErrorBanner(reason: LinkError, manualAttemptFailed: Boolean): Boolean = when (reason) {
    LinkError.ConfigMissing, LinkError.TokenInvalid -> true
    LinkError.HostUnreachable, LinkError.AgentDown, LinkError.Unknown -> manualAttemptFailed
}