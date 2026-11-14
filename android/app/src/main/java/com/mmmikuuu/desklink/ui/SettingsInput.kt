package com.mmmikuuu.desklink.ui

import com.mmmikuuu.desklink.data.AppSettings

/**
 * 设置页里「用键盘输入」的那一类字段。
 *
 * 为什么把它们抽成一个枚举 + 一组纯函数：
 * 1. 三处校验文案（IP / 端口 / MAC）必须在设置页与单测里**逐字一致**，放进 Composable 里就没法测；
 * 2. 每个字段「改一个字 → 校验 → 合法才写进 AppSettings」的规则是纯数据变换，
 *    在 JVM 上就能把边界（99999、ZZ:ZZ、空值、三段 IP）全部锁死，不用真机点键盘。
 */
internal enum class TextFieldId {

    /** PC 地址：IPv4，允许为空（表示还没配置）。 */
    PC_HOST,

    /** WebSocket 端口：1–65535。 */
    WS_PORT,

    /** 鉴权 token：任意字符串，允许为空。 */
    AUTH_TOKEN,

    /** WOL 之后就绪探测的端口：1–65535。 */
    READY_PORT,

    /** 唤醒 MAC：三种写法都接受，保存时统一成 AA:BB:CC:DD:EE:FF。 */
    WOL_MAC,

    /** 广播地址：IPv4，允许为空。 */
    WOL_BROADCAST,

    /** 网格大小：4–48 dp。 */
    GRID_SIZE,

    /** 日志缓冲条数：50–2000。 */
    LOG_BUFFER_SIZE,

    /** 过渡动画标题：任意文本。 */
    TRANSITION_TITLE,

    /** 过渡动画副标题：任意文本。 */
    TRANSITION_SUBTITLE,

    /** 关机动画时长：0–60000 毫秒。 */
    TRANSITION_DURATION_MS;

    /**
     * 从已保存的配置里取出这个字段应该显示在输入框里的文本。
     *
     * 设置页第一次打开、以及输入框失焦做规范化时都用这一份，保证「显示的就是存的」。
     */
    fun readFrom(settings: AppSettings): String = when (this) {
        PC_HOST -> settings.pcHost
        WS_PORT -> settings.pcWsPort.toString()
        AUTH_TOKEN -> settings.authToken
        READY_PORT -> settings.readyPort.toString()
        WOL_MAC -> settings.wolMac
        WOL_BROADCAST -> settings.wolBroadcast
        GRID_SIZE -> settings.gridSizeDp.toString()
        LOG_BUFFER_SIZE -> settings.logBufferSize.toString()
        TRANSITION_TITLE -> settings.transition.title
        TRANSITION_SUBTITLE -> settings.transition.subtitle
        TRANSITION_DURATION_MS -> settings.transition.shutdownDurationMs.toString()
    }
}

/**
 * 一次「输入框内容变化」的处理结果。
 *
 * 约定：**只有 [Ok] 才会被写进 [AppSettings]**；[Invalid] 的 [settings] 是原样返回的旧配置，
 * 界面据此显示行内红字、并且不落盘（任务 12 硬性要求 5：校验错误用行内红字，不弹 Toast）。
 */
internal sealed class FieldUpdate {

    /** 这次处理之后的配置（[Invalid] 时就是没变的旧值）。 */
    abstract val settings: AppSettings

    /** 校验通过：界面应把 [settings] 提交给 SettingsStore。 */
    data class Ok(override val settings: AppSettings) : FieldUpdate()

    /** 校验不通过：界面显示 [error] 红字，不提交。 */
    data class Invalid(
        override val settings: AppSettings,
        val error: String
    ) : FieldUpdate()
}

/**
 * 单个值的解析结果。
 *
 * 用泛型而不是「返回 null 表示失败」：失败时必须带一句中文原因，界面上才有字可显示。
 */
internal sealed class ParseResult<out T> {

    /** 解析成功，[value] 是规范化之后的值。 */
    data class Ok<T>(val value: T) : ParseResult<T>()

    /** 解析失败，[message] 是可以直接显示给人看的中文。 */
    data class Err(val message: String) : ParseResult<Nothing>()
}

// ----------------------------------------------------------------------
// 校验文案：与 strings.xml 里的 settings_error_* 保持一致（改一处必须改两处）
// ----------------------------------------------------------------------

/** IP 格式错误。 */
internal const val ERROR_IP: String = "格式不对：应形如 192.168.1.2（四段 0–255 的数字）"

/** 端口格式错误。 */
internal const val ERROR_PORT: String = "格式不对：必须是 1–65535 的整数"

/** MAC 格式错误。 */
internal const val ERROR_MAC: String = "格式不对：应形如 AA:BB:CC:DD:EE:FF（也支持 AA-BB-CC-DD-EE-FF 与 AABBCCDDEEFF）"

/** 网格大小格式错误。 */
internal const val ERROR_GRID: String = "格式不对：必须是 4–48 的整数（单位 dp）"

/** 日志缓冲条数格式错误。 */
internal const val ERROR_LOG_BUFFER: String = "格式不对：必须是 50–2000 的整数"

/** 关机动画时长格式错误。 */
internal const val ERROR_DURATION: String = "格式不对：必须是 0–60000 的整数（单位毫秒）"

/** 网格大小的允许范围（dp）。 */
internal const val GRID_SIZE_MIN: Int = 4
internal const val GRID_SIZE_MAX: Int = 48

/** 关机动画时长的允许范围（毫秒）。 */
internal const val DURATION_MIN_MS: Int = 0
internal const val DURATION_MAX_MS: Int = 60_000

/**
 * 解析 IPv4。空字符串视为「未配置」，返回空串而不是报错。
 *
 * 规则：正好四段、每段 1–3 位纯数字、数值 0–255。不接受空格、负号、十六进制。
 */
internal fun parseIpv4(raw: String): ParseResult<String> {
    val text = raw.trim()
    if (text.isEmpty()) return ParseResult.Ok("")
    val parts = text.split('.')
    if (parts.size != 4) return ParseResult.Err(ERROR_IP)
    for (part in parts) {
        if (part.isEmpty() || part.length > 3) return ParseResult.Err(ERROR_IP)
        if (!part.all { it in '0'..'9' }) return ParseResult.Err(ERROR_IP)
        val value = part.toIntOrNull() ?: return ParseResult.Err(ERROR_IP)
        if (value !in 0..255) return ParseResult.Err(ERROR_IP)
    }
    return ParseResult.Ok(text)
}

/**
 * 解析一个落在 [min]..[max] 的整数（端口、网格、日志条数、动画时长都用它）。
 *
 * 只接受纯数字：`80a`、`--1`、`1.5`、空串都算错。
 */
internal fun parseIntInRange(raw: String, min: Int, max: Int, errorMessage: String): ParseResult<Int> {
    val text = raw.trim()
    if (text.isEmpty() || text.length > 6) return ParseResult.Err(errorMessage)
    if (!text.all { it in '0'..'9' }) return ParseResult.Err(errorMessage)
    val value = text.toIntOrNull() ?: return ParseResult.Err(errorMessage)
    if (value !in min..max) return ParseResult.Err(errorMessage)
    return ParseResult.Ok(value)
}

/**
 * 把 MAC 的三种写法统一成冒号大写格式。
 *
 * 支持的写法（任务 12 明确要求三种都认）：
 * - `AA:BB:CC:DD:EE:FF`
 * - `AA-BB-CC-DD-EE-FF`
 * - `AABBCCDDEEFF`
 *
 * 空字符串视为「未配置」，返回空串；其余情况必须正好 12 位十六进制。
 */
internal fun normalizeMac(raw: String): ParseResult<String> {
    val text = raw.trim()
    if (text.isEmpty()) return ParseResult.Ok("")
    val hex = text.replace(":", "").replace("-", "").replace(" ", "")
    if (hex.length != 12) return ParseResult.Err(ERROR_MAC)
    if (!hex.all { it.isHexDigit() }) return ParseResult.Err(ERROR_MAC)
    return ParseResult.Ok(hex.uppercase().chunked(2).joinToString(":"))
}

/** 单个字符是不是十六进制数字（0-9 / a-f / A-F）。 */
internal fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/**
 * 输入框内容变化的唯一处理入口。
 *
 * @param id 哪个字段
 * @param raw 用户现在输入框里的**原始**文本（不做任何预处理）
 * @param current 当前已提交的配置
 */
internal fun applyTextField(id: TextFieldId, raw: String, current: AppSettings): FieldUpdate =
    when (id) {
        TextFieldId.PC_HOST -> when (val result = parseIpv4(raw)) {
            is ParseResult.Ok -> FieldUpdate.Ok(current.copy(pcHost = result.value))
            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }

        TextFieldId.WS_PORT -> when (
            val result = parseIntInRange(raw, 1, 65_535, ERROR_PORT)
        ) {
            is ParseResult.Ok -> FieldUpdate.Ok(current.copy(pcWsPort = result.value))
            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }

        TextFieldId.AUTH_TOKEN -> FieldUpdate.Ok(current.copy(authToken = raw.trim()))

        TextFieldId.READY_PORT -> when (
            val result = parseIntInRange(raw, 1, 65_535, ERROR_PORT)
        ) {
            is ParseResult.Ok -> FieldUpdate.Ok(current.copy(readyPort = result.value))
            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }

        TextFieldId.WOL_MAC -> when (val result = normalizeMac(raw)) {
            is ParseResult.Ok -> FieldUpdate.Ok(current.copy(wolMac = result.value))
            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }

        TextFieldId.WOL_BROADCAST -> when (val result = parseIpv4(raw)) {
            is ParseResult.Ok -> FieldUpdate.Ok(current.copy(wolBroadcast = result.value))
            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }

        TextFieldId.GRID_SIZE -> when (
            val result = parseIntInRange(raw, GRID_SIZE_MIN, GRID_SIZE_MAX, ERROR_GRID)
        ) {
            is ParseResult.Ok -> FieldUpdate.Ok(current.copy(gridSizeDp = result.value))
            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }

        TextFieldId.LOG_BUFFER_SIZE -> when (
            val result = parseIntInRange(raw, 50, 2_000, ERROR_LOG_BUFFER)
        ) {
            is ParseResult.Ok -> FieldUpdate.Ok(current.copy(logBufferSize = result.value))
            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }

        TextFieldId.TRANSITION_TITLE -> FieldUpdate.Ok(
            current.copy(transition = current.transition.copy(title = raw))
        )

        TextFieldId.TRANSITION_SUBTITLE -> FieldUpdate.Ok(
            current.copy(transition = current.transition.copy(subtitle = raw))
        )

        TextFieldId.TRANSITION_DURATION_MS -> when (
            val result = parseIntInRange(raw, DURATION_MIN_MS, DURATION_MAX_MS, ERROR_DURATION)
        ) {
            is ParseResult.Ok -> FieldUpdate.Ok(
                current.copy(
                    transition = current.transition.copy(
                        shutdownDurationMs = result.value.toLong()
                    )
                )
            )

            is ParseResult.Err -> FieldUpdate.Invalid(current, result.message)
        }
    }

/**
 * 只把 [source] 里 [id] 这一个字段的值拷到 [target] 上，其它字段保持 [target] 原样。
 *
 * 用途：用户把某个输入框改成了非法值（例如端口 99999）时，界面要把这一项**回滚**到
 * 开始编辑前的值。回滚只能回滚这一个字段 —— 期间用户可能还拨了别的开关，不能一起吃掉。
 */
internal fun copyFieldValue(id: TextFieldId, source: AppSettings, target: AppSettings): AppSettings =
    when (id) {
        TextFieldId.PC_HOST -> target.copy(pcHost = source.pcHost)
        TextFieldId.WS_PORT -> target.copy(pcWsPort = source.pcWsPort)
        TextFieldId.AUTH_TOKEN -> target.copy(authToken = source.authToken)
        TextFieldId.READY_PORT -> target.copy(readyPort = source.readyPort)
        TextFieldId.WOL_MAC -> target.copy(wolMac = source.wolMac)
        TextFieldId.WOL_BROADCAST -> target.copy(wolBroadcast = source.wolBroadcast)
        TextFieldId.GRID_SIZE -> target.copy(gridSizeDp = source.gridSizeDp)
        TextFieldId.LOG_BUFFER_SIZE -> target.copy(logBufferSize = source.logBufferSize)
        TextFieldId.TRANSITION_TITLE ->
            target.copy(transition = target.transition.copy(title = source.transition.title))
        TextFieldId.TRANSITION_SUBTITLE ->
            target.copy(transition = target.transition.copy(subtitle = source.transition.subtitle))
        TextFieldId.TRANSITION_DURATION_MS -> target.copy(
            transition = target.transition.copy(
                shutdownDurationMs = source.transition.shutdownDurationMs
            )
        )
    }

/**
 * 过渡动画目前支持的三种动效（与 TransitionConfig.effect 的取值一一对应）。
 *
 * 只给三个候选而不让用户手输，是为了避免把 "fade " / "Fade" / "淡入" 这种拼写差异写进配置 ——
 * 任务 13 做过渡动画时要按字符串匹配，多一个变体就多一个分支。
 */
internal enum class TransitionEffect(val value: String, val label: String) {
    FADE("fade", "淡入"),
    SLIDE("slide", "滑动"),
    ZOOM("zoom", "缩放");

    companion object {
        /** 按配置里的字符串找枚举；认不出来就按默认的淡入处理（不崩）。 */
        fun fromValue(value: String): TransitionEffect =
            entries.firstOrNull { it.value == value } ?: FADE
    }
}

/**
 * Debug「覆盖 PC 状态」的三个候选值（none 表示不覆盖）。
 *
 * 与 DebugConfig.mockPcState 的约定一致：null = 不覆盖，"on" / "off" = 强制在线 / 离线。
 */
internal enum class MockPcState(val value: String?, val label: String) {
    NONE(null, "不覆盖"),
    ON("on", "强制在线（on）"),
    OFF("off", "强制离线（off）");

    companion object {
        /** 按配置里的字符串（可能为 null）找枚举；认不出来按「不覆盖」处理。 */
        fun fromValue(value: String?): MockPcState =
            entries.firstOrNull { it.value == value } ?: NONE
    }
}
