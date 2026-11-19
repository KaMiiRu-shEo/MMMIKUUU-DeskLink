package com.mmmikuuu.desklink.ui.panel

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.mode.UiMode
import com.mmmikuuu.desklink.net.AgoSpan
import com.mmmikuuu.desklink.net.AgoUnit
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.ui.icons.BackIcon
import com.mmmikuuu.desklink.ui.icons.CloudLinkIcon
import com.mmmikuuu.desklink.ui.icons.ConnectIcon
import com.mmmikuuu.desklink.ui.icons.DeskIcon
import com.mmmikuuu.desklink.ui.icons.DesktopIcon
import com.mmmikuuu.desklink.ui.icons.IconSpec
import com.mmmikuuu.desklink.ui.icons.MoreDotsIcon
import com.mmmikuuu.desklink.ui.icons.PcSignalIcon
import com.mmmikuuu.desklink.ui.icons.PowerIcon
import com.mmmikuuu.desklink.ui.icons.SwapArrowsIcon
import com.mmmikuuu.desklink.ui.theme.TitleFont
import com.mmmikuuu.desklink.ui.theme.Tokens

/*
 * ============================================================================
 * 任务 25A：满屏构图的三条「只有一处定义」的东西
 * ============================================================================
 */

/**
 * 「更多」入口的插槽（任务 25A）。
 *
 * 为什么用 CompositionLocal 而不再加一个参数：硬性要求 3 写明「不许改 [ControlContent] 的
 * 对外签名」——主面板与悬浮面板共用同一个函数，加参数就要两边一起改，以后还可能被误传。
 * 用插槽的好处是：谁提供谁才出现，悬浮面板不提供，操作区里自然没有这一格，内容层不需要
 * 知道调用方是谁。默认值是 null（= 不画「更多」格），所以悬浮面板的调用点一行都不用改。
 *
 * 主面板在 ui/MainActivity.kt 里 provides 它自己的「更多」入口（打开三点抽屉）。
 */
val LocalMoreEntryAction = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * 状态块里「上次在线：2 小时前」那一行的插槽（任务 26；任务 90A 起只显示相对时间）。
 *
 * 为什么也是插槽：这行要「当前时间 + 配置里的时间戳」才算得出文案，而 [ControlContent]
 * 的对外签名被任务 25A 钉住了（主面板与悬浮面板共用同一个函数，不许再加参数）。
 * 主面板提供这句话；悬浮面板不提供 —— 悬浮窗高度固定（320x280 / 380x220dp），
 * 多一行字会把下面两个按钮挤扁，所以那里保持原样。默认 null = 不显示。
 */
val LocalLastOnlineHint = staticCompositionLocalOf<String?> { null }

/**
 * 状态块里「连接」按钮的插槽（任务 26，使用者要求：状态栏里放一个主动连接的按键）。
 *
 * 同样用插槽而不是加参数：谁提供谁才出现。悬浮面板不提供（窗口高度固定）。
 * 默认 null = 不画这一枚按钮。
 */
val LocalConnectAction = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * [ControlContent] 的两种排法。
 *
 * - [TALL]：可用区竖长（竖屏主面板）—— 状态区在上占大头、操作区在下排两行；
 * - [WIDE]：可用区宽扁（横屏主面板 / 悬浮窗）—— 状态区只占自然高度、按钮排一行。
 */
internal enum class ControlLayout {
    /** 竖长：两行网格。 */
    TALL,

    /** 宽扁：一行网格。 */
    WIDE
}

/**
 * 按可用宽高选排法（纯函数，见 ControlContentLogicTest）。
 *
 * 判据与主面板方向判定同口径（宽 > 高 = 宽扁），正方形按竖长处理：
 * 正方形区域里两行网格比一行三格更不容易把中文短标签挤成两行。
 */
internal fun controlLayoutOf(widthDp: Float, heightDp: Float): ControlLayout =
    if (widthDp > heightDp) ControlLayout.WIDE else ControlLayout.TALL

/*
 * ============================================================================
 * 任务 90A：状态块里「上次在线」那一行 —— 什么时候画、画多久以前
 * ============================================================================
 */

/**
 * 状态块里「上次在线：…」这一行**该不该渲染**（任务 90A，纯函数、有 JVM 单测）。
 *
 * 规则：**在线时不渲染**（在线就是事实，不需要在旁边补一句「上次在线」），
 * 连接中也不渲染（那时还不知道连不连得上，这一行没有意义）；
 * 只有离线 / 错误时才显示 —— 那两种状态下用户才知道"多久没连上"。
 *
 * 为什么判在内容层而不是只靠调用方：主面板与悬浮面板共用这一份内容，
 * 把「在线不画」的规则放在这里，任何调用点都不会画错（调用方仍然可以递 null 表示不提供）。
 *
 * @param state 电脑四态
 * @param hint 调用方算好的整行文案；null / 空白 = 这次不提供（例如悬浮面板高度固定，不递这一行）
 */
internal fun shouldShowLastOnlineLine(state: PcState, hint: String?): Boolean {
    if (hint.isNullOrBlank()) return false
    return when (state) {
        PcState.Offline, is PcState.Error -> true
        PcState.Online, PcState.Connecting -> false
    }
}

/** 一分钟的毫秒数（相对时间换算用；本文件只此一处）。 */
private const val MINUTE_MS = 60_000L

/** 一天有多少分钟（相对时间换算用）。 */
private const val MINUTES_PER_DAY = 24L * 60L

/**
 * 把「上次在线时间」换算成相对时间（任务 90A：**粒度到分钟**）。
 *
 * 口径：
 * - 不到 1 分钟 → `JUST_NOW`（界面念「刚刚」）；
 * - 1–59 分钟 → `MINUTES`（「N 分钟前」，**1 分钟就显示 1**，这是本任务验收的第 3 条）；
 * - 1–23 小时 → `HOURS`；
 * - 24 小时以上 → `DAYS`。
 *
 * 与 [com.mmmikuuu.desklink.net.agoSpanOf] 的区别：那个是任务 26 定的宽松口径
 * （10 分钟内一律「刚刚」），本任务**没有动它**（它的边界仍由 LinkDiagnosisTest 锁着）；
 * 本函数是状态块专用的分钟口径，两者互不影响。
 * 手机时间被往回调过时（now < at）按「刚刚」处理，绝不出现负的分钟数。
 *
 * @param now 当前时间（毫秒）；由调用方传入，本函数不读时钟，单测才能固定时间
 * @param at 上次在线时间（毫秒）
 */
internal fun lastOnlineAgoOf(now: Long, at: Long): AgoSpan {
    val elapsed = (now - at).coerceAtLeast(0L)
    val minutes = elapsed / MINUTE_MS
    return when {
        minutes <= 0L -> AgoSpan(0L, AgoUnit.JUST_NOW)
        minutes < 60L -> AgoSpan(minutes, AgoUnit.MINUTES)
        minutes < MINUTES_PER_DAY -> AgoSpan(minutes / 60L, AgoUnit.HOURS)
        else -> AgoSpan(minutes / MINUTES_PER_DAY, AgoUnit.DAYS)
    }
}

/*
 * ============================================================================
 * 任务 90H：状态块的两行事实（电脑 = root ping，服务 = WebSocket）
 * ============================================================================
 */

/**
 * 状态块第一行「电脑」的四种画法（任务 90H）。
 *
 * 为什么要有 [UNAVAILABLE] 这一档：root 被 Magisk 拒绝、su 卡住 10 秒、地址没配，
 * 这些情况下**根本不知道**电脑开没开。把它们画成「电脑不在线」等于骗用户去按开机键，
 * 所以单独占一档，文案是「检测不可用」（任务书 §五 第一条的要求）。
 */
internal enum class PcAliveLine {
    /** ping 通了：电脑开着。 */
    ONLINE,

    /** ping 不通：电脑关着，或不在同一网段。 */
    OFFLINE,

    /** 还没测出结果（刚打开面板 / 刚换了一台电脑）。 */
    CHECKING,

    /** 探测本身失败（root 被拒 / 超时 / 地址非法），不代表电脑关机。 */
    UNAVAILABLE
}

/** 状态块第二行「服务」的三种画法（任务 90H）。 */
internal enum class ServiceLine {
    /** WebSocket 已连上：电脑端服务在跑。 */
    ONLINE,

    /** 连不上 / 收到 power.off：电脑端那个服务没在跑。 */
    NOT_STARTED,

    /** 还在连，或者配置问题导致问不出结果。 */
    UNKNOWN
}

/** 两行合起来的结论（纯函数 [statusLinesOf] 的返回值，单测直接比它）。 */
internal data class StatusLines(val pc: PcAliveLine, val service: ServiceLine)

/**
 * 第一行怎么画（**纯函数**，ControlContentLogicTest 逐条锁住）。
 *
 * 判据顺序很重要：**探测失败优先**——root 被拒时不许沿用「上次在线」去宣称电脑在线，
 * 也不许退化成「电脑不在线」，只能是「检测不可用」。
 *
 * @param alive true = ping 通、false = 不通、null = 还没测出结果
 * @param probeFailed 探测本身失败（root 被拒 / 超时 / 没配置地址）
 */
internal fun pcAliveLineOf(alive: Boolean?, probeFailed: Boolean): PcAliveLine = when {
    probeFailed -> PcAliveLine.UNAVAILABLE
    alive == true -> PcAliveLine.ONLINE
    alive == false -> PcAliveLine.OFFLINE
    else -> PcAliveLine.CHECKING
}

/**
 * 第二行怎么画（**纯函数**）。
 *
 * 四态语义一个字都没改（任务 26 的口径），这里只是把同一个四态翻译成一句更具体的话：
 * - 在线 → 服务在线；
 * - 离线 → 服务未启动（WS 掉下去就是那个服务没了）；
 * - 连接中 → 服务状态未知（还没握上手）；
 * - 错误 → 分两种：
 *   · AgentDown（主机通、电脑端没启动）/ HostUnreachable（电脑没开，服务当然也没跑）→ 服务未启动；
 *   · TokenInvalid / ConfigMissing / Unknown → 服务状态未知（服务可能在跑，是配置不对）。
 *   后两种的中文原因由主面板顶部的错误横幅负责说清，这一行只说「服务」这一件事。
 */
internal fun serviceLineOf(state: PcState): ServiceLine = when (state) {
    PcState.Online -> ServiceLine.ONLINE
    PcState.Offline -> ServiceLine.NOT_STARTED
    PcState.Connecting -> ServiceLine.UNKNOWN
    is PcState.Error -> when (state.reason) {
        LinkError.AgentDown, LinkError.HostUnreachable -> ServiceLine.NOT_STARTED
        LinkError.TokenInvalid, LinkError.ConfigMissing, LinkError.Unknown -> ServiceLine.UNKNOWN
    }
}

/**
 * 两行一起算（**纯函数**，单测按 Online / Offline / Error × 电脑三态做组合表）。
 *
 * @param state 电脑四态（WebSocket 那一路，语义未改）
 * @param alive root ping 的结论（null = 还没测出结果）
 * @param probeFailed 探测本身是否失败
 */
internal fun statusLinesOf(
    state: PcState,
    alive: Boolean?,
    probeFailed: Boolean = false
): StatusLines = StatusLines(
    pc = pcAliveLineOf(alive, probeFailed),
    service = serviceLineOf(state)
)

/**
 * 控制面板的**唯一一份**内容（任务书 §11.1 / §11.2；任务 22 图标化；任务 25A 按样片重排）。
 *
 * 为什么只有这一份：悬浮面板（[compact] = true）与主面板（[compact] = false）
 * 必须显示同一套东西。只要出现第二份布局，以后改一处忘一处，两边就一定会不一致。
 *
 * ### 两种形态的差别
 * - 主面板（compact = false）：这是「控制台」，三种状态里的起点。
 *   三枚操作 ——「开机」「桌面模式」「桌搭模式」，图标在上、短标签在下；
 *   两个模式各给一个明确入口，不做「点一下不知道切到哪」的含糊切换键。
 * - 悬浮面板（compact = true）：只有两个 ——「开机」「模式切换」（桌面 / 桌搭来回切），
 *   右上角是一个返回箭头「回到主面板」；设置、日志这些低频功能只留在主面板的三点抽屉里。
 *
 * ### 内容（顺序固定）
 * 1. 状态块「连接状态」：连接状态四态文字 + 电脑名（+ 主面板的「当前模式」）；
 * 2. 操作块「主操作」：操作按钮组（主面板的「更多」入口画在块头右侧）。
 *
 * 明确**不做**的两件事（防误触 / 防越权）：
 * - 不放「全部解冻（应急）」：那根安全绳只在主面板的三点抽屉最上方；
 * - 不放设置 / 日志入口：那是主面板抽屉里的事（使用者任务 25A 明确要求「收入二级菜单」）。
 *
 * 本 Composable 自己画背景（悬浮面板的窗口是透明的，内容不画背景就是一片全透明），
 * 颜色一律直接读令牌层 [com.mmmikuuu.desklink.ui.theme.Tokens]，**不读 MaterialTheme、也不读 LocalTokens**：
 * 悬浮窗跑在 WindowManager 里，没有 Activity 那套主题，读主题就会拿到默认值或崩掉。
 *
 * ### 任务 25A：满屏构图（样式见 docs/设计/00-视觉样片.html 方向 A + 深色）
 * 1. 本组件**铺满调用方给的空间**（主面板给权重、悬浮窗给固定窗口）；
 * 2. 内容拆成两块「区块」（[BlockCard]）：区块头是「■ 标题 + 右侧说明」+ 一条发丝线，与样片一致；
 * 3. 竖长：状态块按内容高度、操作块吃掉剩余高度 —— **不按固定比例分**
 *    （使用者明确否掉了 6:4 / 5:5 / 4:6 三档，样片的区块本来就是按内容定高的）；
 *    宽扁（横屏 / 悬浮窗）：两块并排，各自铺满高度；
 * 4. 整块不滚动；只有「操作块确实放不下按钮」时才在操作块内部滚动；
 * 5. 主面板的「更多」入口通过 [LocalMoreEntryAction] 递进来，签名不变（硬性要求 3）。
 *
 * @param state 电脑四态（唯一来源：[com.mmmikuuu.desklink.net.PcStateProvider.state]）
 * @param pcName 电脑名（唯一来源：PcStateProvider.pcName）；空串时显示占位符
 * @param onWake 点「开机」；调用方负责翻译成 ModeEvent.WakeClicked
 * @param compact true = 紧凑版（悬浮面板）；false = 完整版（主面板）
 * @param onToggleMode 悬浮面板：「桌面 / 桌搭切换」→ ModeEvent.ToggleManualFreeze
 * @param onEnterDesktop 主面板：「进入桌面模式」→ ModeEvent.EnterDesktop
 * @param onEnterDesk 主面板：「进入桌搭模式」→ ModeEvent.EnterDesk
 * @param onOpenMainPanel 悬浮面板：「回到主面板」→ 拉起 MainActivity
 * @param reduceMotion true = 「减少动效」打开：按下缩放与状态色过渡时长按令牌降为 0（瞬时），
 *   界面最终长相不变。默认 false 是为了让悬浮面板这类没有传参的调用点保持原来的观感。
 * @param showLabels true = 按钮显示「图标下方的短标签」（默认，防猜不出功能）；
 *   false = 只显示图标（短标签开关在三点抽屉底部，任务 22 由使用者拍板做成可切换）。
 *   两种情况下 contentDescription 都照旧，读屏体验不受影响。
 * @param uiMode 当前界面模式（只读），用来给「桌面模式 / 桌搭模式」按钮加高亮边框，
 *   并在状态块头右侧显示「当前模式」；传 null（悬浮面板的默认调用）时两处都不显示。
 */
@Composable
fun ControlContent(
    state: PcState,
    pcName: String,
    onWake: () -> Unit,
    compact: Boolean,
    onToggleMode: () -> Unit = {},
    onEnterDesktop: () -> Unit = {},
    onEnterDesk: () -> Unit = {},
    onOpenMainPanel: () -> Unit = {},
    reduceMotion: Boolean = false,
    showLabels: Boolean = true,
    uiMode: UiMode? = null
) {
    // 「没配置 PC 地址」在全工程只有这一个出口：PcStateProvider 在 host 为空或端口非法时
    // 把四态置成 Error(ConfigMissing)。这里据此禁用「开机」，不自己去读 SettingsStore
    // （内容层不碰存储，主面板与悬浮面板才能共用同一套判断）。
    val wakeDisabled = isWakeDisabled(state)

    // 紧凑版的间距、字号都小一档；两档都只用令牌里的值（4 的倍数）
    val contentPadding = if (compact) Tokens.Space.md else Tokens.Space.lg
    val gap = if (compact) Tokens.Space.sm else Tokens.Space.md
    val titleSize = if (compact) Tokens.Font.bodyLarge else Tokens.Font.title
    val titleFont = if (compact) null else TitleFont
    val detailSize = if (compact) Tokens.Font.caption else Tokens.Font.body
    val buttonHeight = if (compact) 56.dp else 64.dp
    val buttonGap = Tokens.Space.sm

    // 任务 90H：电脑在不在线（root ping 的结果）在这里订阅。
    // 为什么在内容层直接读：① ControlContent 的对外签名被任务 25A 钉死（不许加参数）；
    // ② 两个调用点（MainActivity / FloatingPanelView）不在本任务的写入范围内。
    // 这里只读两个 StateFlow，不碰存储、不起协程 —— 主面板与悬浮面板因此自动看到同一份事实。
    val pcAlive by PcStateProvider.pcAlive.collectAsState()
    val pcProbeFailed by PcStateProvider.pcProbeFailed.collectAsState()

    // 两行文案的选择规则全部在纯函数 statusLinesOf 里（有 JVM 单测），内容层只负责画
    val lines = statusLinesOf(state, pcAlive, pcProbeFailed)

    // 两行各自的颜色过渡：减少动效打开时时长为 0，颜色直接跳到新值，不做补间
    val pcColor by animateColorAsState(
        targetValue = pcAliveLineColor(lines.pc),
        animationSpec = tween(Tokens.Motion.resolve(Tokens.Motion.fast, reduceMotion)),
        label = "电脑在线态颜色过渡"
    )
    val serviceColor by animateColorAsState(
        targetValue = serviceLineColorOf(lines.service),
        animationSpec = tween(Tokens.Motion.resolve(Tokens.Motion.fast, reduceMotion)),
        label = "服务在线态颜色过渡"
    )
    val pcLineText = pcAliveLineText(lines.pc)
    val serviceLineText = serviceLineText(lines.service)

    // 电脑名整句：两种排法共用，避免两处各拼一遍文案
    val pcNameText = stringResource(
        R.string.control_pc_name,
        pcName.ifBlank { stringResource(R.string.connection_value_unknown) }
    )

    // 「更多」入口由主面板通过 CompositionLocal 递进来（任务 25A）；
    // 悬浮面板不提供 → 操作块头右侧就没有这一枚，内容层不需要知道调用方是谁。
    val onMore = LocalMoreEntryAction.current

    // 任务 26 / 90A：主面板会递进「上次在线：…」与「连接」按钮；悬浮面板都不递。
    // 「在线时不渲染这一行」的规则统一在这里判（纯函数 shouldShowLastOnlineLine）：
    // 即使调用方递进来了，在线 / 连接中也整行不画。
    val lastOnlineHint = LocalLastOnlineHint.current
        ?.takeIf { shouldShowLastOnlineLine(state, it) }
    val onConnectNow = LocalConnectAction.current

    // 任务 90H：「连接」按钮现在挂在第一行事实的右侧，需要先落成一个可空局部值
    // （Composable 的 lambda 里不能对可空属性做智能转换，落成 val 才稳）
    val connectAction = onConnectNow

    // 紧凑版（悬浮窗）必须自己画 0.75 的面板底：窗口是透明的，不画就是一片透明。
    val compactPanelModifier = Modifier
        .clip(RoundedCornerShape(Tokens.Radius.sm))
        .background(PANEL_BACKGROUND)

    if (compact) {
        // ── 紧凑版（悬浮窗 320x280 / 380x220dp）：没有区块头，一行状态 + 两格按钮 ──
        // 窗口只有 220dp 高，区块头（每组 36dp）在这里是纯浪费：标题行已经说明这是「控制面板」
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(compactPanelModifier)
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.control_title),
                    fontSize = titleSize,
                    fontFamily = titleFont,
                    fontWeight = FontWeight.Bold,
                    color = TEXT_PRIMARY
                )
                ReturnMainIconButton(onClick = onOpenMainPanel, reduceMotion = reduceMotion)
            }

            // 任务 90H：两行事实（第一行电脑 = root ping，第二行服务 = WebSocket），
            // 每行左侧一枚自绘图标。窗口宽 320dp，两行都放得下完整中文标签。
            StatusFactLine(
                label = pcLineText,
                color = pcColor,
                compact = true,
                icon = { tint, size ->
                    PcSignalIcon(color = tint, contentDescription = pcLineText, visualSize = size)
                }
            )
            StatusFactLine(
                label = serviceLineText,
                color = serviceColor,
                compact = true,
                icon = { tint, size ->
                    CloudLinkIcon(color = tint, contentDescription = serviceLineText, visualSize = size)
                }
            )
            Text(
                text = pcNameText,
                fontSize = detailSize,
                color = TEXT_SECONDARY,
                maxLines = 1
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(buttonGap)
            ) {
                WakeCell(
                    compact = true,
                    enabled = !wakeDisabled,
                    reduceMotion = reduceMotion,
                    showLabels = showLabels,
                    onWake = onWake,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                ToggleModeButton(
                    compact = true,
                    reduceMotion = reduceMotion,
                    showLabels = showLabels,
                    onClick = onToggleMode,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
        return
    }

    // ── 完整版（主面板）：两块区块，竖长上下排 / 宽扁并排 ──────────────────
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {

        // 可用区的宽高比决定排法：宽扁（横屏）两块并排，竖长两块上下排
        val wide = controlLayoutOf(maxWidth.value, maxHeight.value) == ControlLayout.WIDE

        // 操作块里网格的最小高度：宽扁一行三格；竖长三行、每行一枚（2026-11-18 按使用者拍板改）
        val gridMin = if (wide) buttonHeight else buttonHeight * 3 + buttonGap * 2

        // ① 状态块：连接四态 + 电脑名（块头右侧给「当前模式」）
        val statusBlock: @Composable (Modifier) -> Unit = { blockModifier ->
            BlockCard(
                title = stringResource(R.string.control_section_status),
                meta = uiMode?.let { stringResource(R.string.mode_current, uiModeText(it)) },
                modifier = blockModifier,
                fillBody = wide
            ) {
                // 任务 90H：第一行「电脑」（root ping），右侧是任务 26 那枚「连接」按钮。
                // 「连接」只在主面板提供（悬浮面板高度固定，不递这个插槽）→ 这里判 null。
                StatusFactLine(
                    label = pcLineText,
                    color = pcColor,
                    compact = false,
                    modifier = Modifier.fillMaxWidth(),
                    trailing = if (connectAction == null) {
                        null
                    } else {
                        @Composable {
                            Spacer(modifier = Modifier.weight(1f))
                            // 连接中时禁用，避免连点时排队重连
                            ConnectIconButton(
                                onClick = connectAction,
                                enabled = state != PcState.Connecting,
                                reduceMotion = reduceMotion
                            )
                        }
                    },
                    icon = { tint, size ->
                        PcSignalIcon(color = tint, contentDescription = pcLineText, visualSize = size)
                    }
                )
                // 任务 90H：第二行「服务」（WebSocket）。四态语义一个字没改，
                // 只是把它翻译成一句更具体的话（见纯函数 serviceLineOf）。
                StatusFactLine(
                    label = serviceLineText,
                    color = serviceColor,
                    compact = false,
                    icon = { tint, size ->
                        CloudLinkIcon(color = tint, contentDescription = serviceLineText, visualSize = size)
                    }
                )
                Text(
                    text = pcNameText,
                    fontSize = detailSize,
                    color = TEXT_SECONDARY
                )
                // 任务 26：状态块里的第二行事实「上次在线：2 分钟前」（任务 90A 起只显示相对时间）；
                // 从没连上过时不显示（那种情况由错误横幅的「从未连接成功」负责说清）；
                // 任务 90A：在线时这一行整行不渲染，判断在 [shouldShowLastOnlineLine]。
                lastOnlineHint?.let { hint ->
                    Text(
                        text = hint,
                        fontSize = detailSize,
                        color = TEXT_SECONDARY
                    )
                }
            }
        }

        // ② 操作块：三个主操作成网格，「更多」在块头右侧
        val actionBlock: @Composable (Modifier) -> Unit = { blockModifier ->
            BlockCard(
                title = stringResource(R.string.control_section_actions),
                modifier = blockModifier,
                fillBody = true,
                headTrailing = if (onMore == null) {
                    null
                } else {
                    @Composable { MoreEntryButton(onClick = onMore, reduceMotion = reduceMotion) }
                }
            ) {
                // 网格：放得下就让按钮靠权重拉满整块；确实放不下（字体放大 / 极矮屏）才在块内滚动。
                // 滚动只发生在这里 —— 整页永远不滚，所以不会出现「上半屏内容 + 下半屏空白」
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val roomy = maxHeight >= gridMin
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (roomy) {
                                    Modifier
                                } else {
                                    Modifier.verticalScroll(rememberScrollState())
                                }
                            ),
                        verticalArrangement = Arrangement.spacedBy(buttonGap)
                    ) {
                        if (wide) {
                            // 宽扁：一行到底
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (roomy) {
                                            Modifier.weight(1f)
                                        } else {
                                            Modifier.height(buttonHeight)
                                        }
                                    ),
                                horizontalArrangement = Arrangement.spacedBy(buttonGap)
                            ) {
                                WakeCell(
                                    compact = false,
                                    enabled = !wakeDisabled,
                                    reduceMotion = reduceMotion,
                                    showLabels = showLabels,
                                    onWake = onWake,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                )
                                DesktopModeButton(
                                    compact = false,
                                    reduceMotion = reduceMotion,
                                    showLabels = showLabels,
                                    highlight = uiMode == UiMode.DESKTOP,
                                    onClick = onEnterDesktop,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                )
                                DeskModeButton(
                                    compact = false,
                                    reduceMotion = reduceMotion,
                                    showLabels = showLabels,
                                    highlight = uiMode == UiMode.DESK,
                                    onClick = onEnterDesk,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                )
                            }
                        } else {
                            // 竖长：三枚操作**竖排三行、等高等宽**（2026-11-18 按使用者拍板改）。
                            // 原来「开机」独占一整行、被操作块的剩余高度拉成一块巨卡；
                            // 现在三行都吃 1/3 高度，谁都不比谁大，操作块也不会留出空洞。
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (roomy) {
                                            Modifier.weight(1f)
                                        } else {
                                            Modifier.height(buttonHeight)
                                        }
                                    )
                            ) {
                                WakeCell(
                                    compact = false,
                                    enabled = !wakeDisabled,
                                    reduceMotion = reduceMotion,
                                    showLabels = showLabels,
                                    onWake = onWake,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (roomy) {
                                            Modifier.weight(1f)
                                        } else {
                                            Modifier.height(buttonHeight)
                                        }
                                    )
                            ) {
                                DesktopModeButton(
                                    compact = false,
                                    reduceMotion = reduceMotion,
                                    showLabels = showLabels,
                                    highlight = uiMode == UiMode.DESKTOP,
                                    onClick = onEnterDesktop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (roomy) {
                                            Modifier.weight(1f)
                                        } else {
                                            Modifier.height(buttonHeight)
                                        }
                                    )
                            ) {
                                DeskModeButton(
                                    compact = false,
                                    reduceMotion = reduceMotion,
                                    showLabels = showLabels,
                                    highlight = uiMode == UiMode.DESK,
                                    onClick = onEnterDesk,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }

                // 未配置地址时把原因摆在按钮下面（与按钮同一屏，不靠滚动才能看到）
                if (wakeDisabled) {
                    Text(
                        text = stringResource(R.string.control_wake_disabled_hint),
                        fontSize = detailSize,
                        color = WARN_TEXT
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
        ) {
            if (wide) {
                // 宽扁：两块并排，各自铺满高度（横屏就是这两栏）
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    statusBlock(Modifier.weight(1f).fillMaxHeight())
                    actionBlock(Modifier.weight(1.35f).fillMaxHeight())
                }
            } else {
                // 竖长：状态块按内容高度、操作块吃掉剩余高度（不按固定比例分）
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(gap)
                ) {
                    statusBlock(Modifier.fillMaxWidth())
                    actionBlock(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

/**
 * 操作格：图标在上、短标签在下（任务 22 的主视觉；任务 25A 换成样片的「细描边格子」）。
 *
 * 三个要点：
 * 1. **短标签**必须保留：纯图标有「猜不出功能」的风险，而且 DESIGN.md §六 也要求
 *    「主操作必须能被中文说清」；
 * 2. 图标是装饰性的（contentDescription = null）：无障碍描述挂在**按钮**上，
 *    由 [description] 说明「点了会发生什么」（例如「进入桌面模式」），
 *    标签文字用 clearAndSetSemantics 隐藏，避免读屏时把同一句话念两遍；
 * 3. 按下缩放用 [Tokens.Motion.resolve] 取时长：减少动效打开时是 0ms，直接到终态。
 *
 * 视觉（任务 25A 按样片改）：不再是饱和色块，改成「面 + 1dp 描边 + 彩色线框图标」——
 * 与样片 actions 区「细描边、颜色只落在图标与状态字上」的写法一致。
 *
 * @param iconColor 图标的颜色（开机 = 成功绿、桌面 = 强调青、桌搭 = 强调次色品红）
 * @param highlight true = 当前正处在这个模式：边框换成强调色、底色叠一层很淡的强调色
 * @param strong true = 这一格是主操作（开机）：边框用强描边，比其它格更显眼
 * @param showLabel true = 显示短标签；false = 只留图标（无障碍描述不变）。
 * @param icon 图标槽：参数是（当前色，视觉尺寸）。图标自己的 contentDescription 固定传 null。
 */
@Composable
private fun IconActionButton(
    label: String,
    description: String,
    enabled: Boolean,
    compact: Boolean,
    reduceMotion: Boolean,
    highlight: Boolean,
    showLabel: Boolean,
    iconColor: Color,
    modifier: Modifier,
    onClick: () -> Unit,
    strong: Boolean = false,
    icon: @Composable (tint: Color, visualSize: Dp) -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = pressScale(interactionSource = interactionSource, reduceMotion = reduceMotion)
    // 主面板的格子很高（操作块吃掉整块剩余高度），图标给大一档，格子才不像空盘子；
    // 紧凑版（悬浮窗）保持 20dp，320x280 的窗口里 32dp 会顶到标签
    val iconSize = if (compact) IconSpec.CompactVisualSize else 32.dp
    // 边框三档：当前模式 = 强调色；主操作 = 强描边；其它 = 普通描边
    val borderColor = when {
        highlight -> Tokens.Dark.accent
        strong -> Tokens.Dark.lineStrong
        else -> Tokens.Dark.line
    }
    // 禁用时图标与标签一起降为三级文色（与旧版「开机」的禁用观感一致）
    val tint = if (enabled) iconColor else TEXT_TERTIARY
    val labelColor = if (enabled) TEXT_PRIMARY else TEXT_TERTIARY

    Box(
        // 按下缩放的变换挂在最外层；缩放中心默认是控件中心
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(Tokens.Radius.sm))
            .background(Tokens.Dark.surfaceAlt)
            .then(
                if (highlight) {
                    Modifier.background(Tokens.Dark.accent.copy(alpha = HIGHLIGHT_ALPHA))
                } else {
                    Modifier
                }
            )
            .border(
                width = 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(Tokens.Radius.sm)
            )
            // 点击语义在前、描述语义在后：这样描述会被合并进同一个节点，
            // 读屏软件一次就能读到「点了会发生什么」+「这是按钮」
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { this.contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = Tokens.Space.xs, vertical = Tokens.Space.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            icon(tint, iconSize)
            if (showLabel) {
                Spacer(modifier = Modifier.height(Tokens.Space.xs))
                Text(
                    text = label,
                    fontSize = if (compact) Tokens.Font.caption else Tokens.Font.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = labelColor,
                    // 无障碍名称由按钮上的 contentDescription 承担，这里不再重复念一遍
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
        }
    }
}

/**
 * 一个「区块」：样片里的 block（任务 25A 的视觉核心之一）。
 *
 * 结构固定：① 区块头（■ 强调方块 + 标题 + 右侧说明 / 右侧操作）② 一条发丝线 ③ 内容。
 * 之前实现是一整块 16dp 大圆角卡片，而样片是**小圆角、1dp 描边、带块头与发丝线**的若干区块 ——
 * 这就是「风格与样片不符」里最显眼的一条。
 *
 * @param meta 块头右侧的说明文字（例如「当前模式：桌搭模式」）
 * @param headTrailing 块头右侧的可交互元素（主面板的「更多」），与 [meta] 二选一
 * @param fillBody true = 内容区吃掉剩余高度（操作块 / 宽扁布局的状态块）；
 *   false = 内容区按内容高度（竖屏的状态块，它不参与撑满）
 */
@Composable
private fun BlockCard(
    title: String,
    modifier: Modifier = Modifier,
    meta: String? = null,
    headTrailing: (@Composable () -> Unit)? = null,
    fillBody: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(Tokens.Radius.sm))
            .background(Tokens.Dark.surface)
            .border(width = 1.dp, color = Tokens.Dark.line, shape = RoundedCornerShape(Tokens.Radius.sm))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Tokens.Space.md, vertical = Tokens.Space.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 样片 block-head 前面的 8dp 强调方块
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(Tokens.Dark.accent)
            )
            Spacer(modifier = Modifier.width(Tokens.Space.sm))
            Text(
                text = title,
                fontSize = Tokens.Font.body,
                fontWeight = FontWeight.Bold,
                color = TEXT_PRIMARY
            )
            Spacer(modifier = Modifier.weight(1f))
            if (meta != null) {
                Text(
                    text = meta,
                    fontSize = Tokens.Font.caption,
                    color = TEXT_TERTIARY
                )
            }
            if (headTrailing != null) {
                headTrailing()
            }
        }
        // 发丝线：样片 block-head 的 border-bottom
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Tokens.Dark.line)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (fillBody) Modifier.weight(1f) else Modifier)
                .padding(Tokens.Space.md),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.sm),
            content = content
        )
    }
}

/**
 * 操作块头右侧的「更多」：一枚小图标按钮（触摸框 36dp）。
 *
 * 它是主面板专有的入口（悬浮面板不提供 [LocalMoreEntryAction]），
 * 位置照样片：actions 块的块头右侧，而不是一条单独占高度的顶栏。
 */
@Composable
private fun MoreEntryButton(onClick: () -> Unit, reduceMotion: Boolean) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = pressScale(interactionSource = interactionSource, reduceMotion = reduceMotion)
    val description = stringResource(R.string.main_more)
    Box(
        modifier = Modifier
            .size(36.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(Tokens.Radius.sm))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { this.contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        MoreDotsIcon(
            color = TEXT_SECONDARY,
            contentDescription = null,
            visualSize = IconSpec.CompactVisualSize
        )
    }
}

/**
 * 「开机」格：主操作，图标用成功绿（样片里「在线」用的就是这一档绿）。
 *
 * 单独抽出来是因为它在两种排法（宽扁 / 竖长）里都要用，
 * 而「图标颜色 + 强描边 + 禁用判断」这三件事必须两处一致。
 */
@Composable
private fun WakeCell(
    compact: Boolean,
    enabled: Boolean,
    reduceMotion: Boolean,
    showLabels: Boolean,
    onWake: () -> Unit,
    modifier: Modifier
) {
    IconActionButton(
        label = stringResource(R.string.control_wake),
        description = stringResource(R.string.control_wake),
        enabled = enabled,
        compact = compact,
        reduceMotion = reduceMotion,
        highlight = false,
        showLabel = showLabels,
        iconColor = WAKE_ICON,
        strong = true,
        modifier = modifier,
        onClick = onWake,
        icon = { tint, visualSize ->
            PowerIcon(color = tint, contentDescription = null, visualSize = visualSize)
        }
    )
}


/**
 * 悬浮面板的「桌面 / 桌搭切换」。
 *
 * 它既不是桌面模式也不是桌搭模式（是两者之间来回切），所以不套模式高亮 ——
 * 高亮的语义是「当前正处在这个模式」，套在切换键上会误导。
 */
@Composable
private fun ToggleModeButton(
    compact: Boolean,
    reduceMotion: Boolean,
    showLabels: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    IconActionButton(
        label = stringResource(R.string.control_short_toggle),
        description = stringResource(R.string.control_toggle_desk),
        enabled = true,
        compact = compact,
        reduceMotion = reduceMotion,
        highlight = false,
        showLabel = showLabels,
        iconColor = DESK_ICON,
        modifier = modifier,
        onClick = onClick,
        icon = { tint, visualSize ->
            // 任务 26：切换键换成「两条平行、方向相反」的箭头，一眼看出是在两个模式之间互换
            SwapArrowsIcon(color = tint, contentDescription = null, visualSize = visualSize)
        }
    )
}

/**
 * 主面板的「进入桌面模式」。
 *
 * @param highlight true = 当前就处在桌面模式（按钮内垫一层填充高亮）
 */
@Composable
private fun DesktopModeButton(
    compact: Boolean,
    reduceMotion: Boolean,
    showLabels: Boolean,
    highlight: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    IconActionButton(
        label = stringResource(R.string.freeze_desktop_mode),
        description = stringResource(R.string.control_enter_desktop),
        enabled = true,
        compact = compact,
        reduceMotion = reduceMotion,
        highlight = highlight,
        showLabel = showLabels,
        iconColor = DESKTOP_ICON,
        modifier = modifier,
        onClick = onClick,
        icon = { tint, visualSize ->
            DesktopIcon(color = tint, contentDescription = null, visualSize = visualSize)
        }
    )
}

/**
 * 主面板的「进入桌搭模式」。
 *
 * @param highlight true = 当前就处在桌搭模式（按钮内垫一层填充高亮）
 */
@Composable
private fun DeskModeButton(
    compact: Boolean,
    reduceMotion: Boolean,
    showLabels: Boolean,
    highlight: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    IconActionButton(
        label = stringResource(R.string.freeze_desk_mode),
        description = stringResource(R.string.control_enter_desk),
        enabled = true,
        compact = compact,
        reduceMotion = reduceMotion,
        highlight = highlight,
        showLabel = showLabels,
        iconColor = DESK_ICON,
        modifier = modifier,
        onClick = onClick,
        icon = { tint, visualSize ->
            DeskIcon(color = tint, contentDescription = null, visualSize = visualSize)
        }
    )
}


/**
 * 悬浮面板右上角的「回到主面板」：只有一个返回箭头，没有文字（横向空间不够）。
 *
 * 触摸框 44dp（DESIGN.md §六：图标触摸框 44dp），图标 20dp。
 * 它是图标按钮，所以 contentDescription 必须给：「回到主面板」。
 */
@Composable
private fun ReturnMainIconButton(onClick: () -> Unit, reduceMotion: Boolean) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = pressScale(interactionSource = interactionSource, reduceMotion = reduceMotion)
    val description = stringResource(R.string.control_return_main)
    Box(
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(Tokens.Radius.sm))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { this.contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        // 图标自身是装饰（按钮已有描述），所以显式传 null
        BackIcon(color = TEXT_SECONDARY, contentDescription = null, visualSize = IconSpec.CompactVisualSize)
    }
}

/**
 * 状态块右侧的「重新连接」按钮（任务 26）。
 *
 * 使用者要求：**只用矢量图标、不带文字**。所以触摸框 44dp、图标 20dp（与「回到主面板」同理），
 * 语义描述挂在按钮上（读屏能念「连接」），图标本身按装饰处理传 null。
 * 连接中禁用：避免连点时排一队重连。
 */
@Composable
private fun ConnectIconButton(onClick: () -> Unit, enabled: Boolean, reduceMotion: Boolean) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = pressScale(interactionSource = interactionSource, reduceMotion = reduceMotion)
    val description = stringResource(R.string.control_connect)
    // 可点时用强调青（令牌），禁用时降到更弱的灰，状态一眼能看出来
    val iconColor = if (enabled) Tokens.Dark.accent else TEXT_TERTIARY
    Box(
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(Tokens.Radius.sm))
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { this.contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        ConnectIcon(
            color = iconColor,
            contentDescription = null,
            visualSize = IconSpec.CompactVisualSize
        )
    }
}

/**
 * 按下缩放系数：按下时缩到 95%，松手回到 100%。
 *
 * 单独抽出来，是为了让「三个动作按钮」和「返回按钮」共用同一条动效规则：
 * 时长一律走 [Tokens.Motion.resolve]，减少动效打开时（0ms）就是瞬时切换。
 */
@Composable
private fun pressScale(interactionSource: InteractionSource, reduceMotion: Boolean): Float {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) PRESSED_SCALE else 1f,
        animationSpec = tween(Tokens.Motion.resolve(Tokens.Motion.fast, reduceMotion)),
        label = "按钮按下缩放"
    )
    return scale
}

/**
 * 「开机」按钮是否该禁用：只有「配置不全（没填 PC 地址 / 端口非法）」时禁用。
 *
 * 为什么单独抽成顶层函数：它是这个界面里唯一需要判断的规则，
 * 抽出来之后就能在 JVM 单测里把五条分支（在线 / 离线 / 连接中 / 配置不全 / 其它错误）全部锁住，
 * 不用为了验证一个布尔值去真机改配置。
 *
 * 注意：不要在这里判断「电脑是否离线」——离线正是要开机的场景，离线时按钮**必须**可用。
 */
internal fun isWakeDisabled(state: PcState): Boolean =
    state is PcState.Error && state.reason == LinkError.ConfigMissing

/** 按下时的缩放比例（0.95 = 略微内收，比 0.9 更克制，不会像在「跳」）。 */
private const val PRESSED_SCALE = 0.95f

/**
 * 图标填充高亮的不透明度：18%。
 *
 * 数值取 0.18 的理由：按钮底色本身就是饱和的绿 / 蓝，白字压上去大约 5~6:1；
 * 再叠一层 18% 的白，图标区域仍然是「同色系的浅一层」，既不刺眼，又能在 24dp 的小尺寸上看出「这一枚被选中」。
 * 再高（≥30%）就会变成一块白斑，与 DESIGN.md「强调色只用在可交互与状态两类元素上」冲突。
 */
private const val HIGHLIGHT_ALPHA = 0.18f

/**
 * 面板背景色：令牌 Tokens.Panel.overlayBackground #C00E1119（alpha = 0.75）。
 *
 * 透明度的硬上限见 FEASIBILITY.md F-05：Android 12+ 对「非可触摸窗口」的遮挡透明度，
 * 大于 0.8 就会阻断下层触摸；#CC000000 的 alpha 恰好 0.8、零余量。
 * 本面板虽然是可触摸窗口、不受这条限制，但为了与侧边小条观感一致、也不给以后改窗口属性留坑，
 * 这里取 0.75，符合任务书「建议 ≤0.75」的口径。
 */
private val PANEL_BACKGROUND = Tokens.Panel.overlayBackground

/** 主文字色：令牌 Tokens.Dark.ink #F2F6FA，对面板底（不透明时）17.38:1。 */
private val TEXT_PRIMARY = Tokens.Dark.ink

/** 次要文字色（电脑名、说明）：令牌 Tokens.Dark.inkSecondary #AFB9C9，对面板底 9.53:1。 */
private val TEXT_SECONDARY = Tokens.Dark.inkSecondary

/** 更弱的文字色（10 秒自动收起这类提示）：令牌 Tokens.Dark.inkTertiary #8D99AC，对面板底 6.55:1。 */
private val TEXT_TERTIARY = Tokens.Dark.inkTertiary

/**
 * 「开机」格的图标色：令牌 Tokens.Dark.success #4ADE80（样片里「在线」用的同一档绿）。
 *
 * 任务 25A 起按钮不再是饱和色块（样片里没有那种块），颜色只落在图标与状态字上：
 * 面板底 #171A25 上约 8.9:1，图标即使 20dp 也看得清。
 */
private val WAKE_ICON = Tokens.Dark.success

/** 「桌面模式」格的图标色：令牌 Tokens.Dark.accent #22D3EE（强调青）。 */
private val DESKTOP_ICON = Tokens.Dark.accent

/** 「桌搭模式」格的图标色：令牌 Tokens.Dark.accentSecondary #F472B6（强调次色品红）。 */
private val DESK_ICON = Tokens.Dark.accentSecondary

/** 需要用户处理的提示（未配置 PC 地址）：令牌 Tokens.Dark.warning #FBBF24，对面板底 11.30:1。 */
private val WARN_TEXT = Tokens.Dark.warning

/**
 * 四态对应的颜色：在线绿、离线灰、连接中橙、错误红（与主界面同一套语义）。
 *
 * 四个值都是深色令牌，不随主面板主题反相：悬浮面板底下是什么内容不可控，
 * 状态色必须在任何桌面背景上都能被认出来（见 DESIGN.md 第二节「面板恒深色」）。
 */
private fun pcAliveLineColor(line: PcAliveLine): Color = when (line) {
    PcAliveLine.ONLINE -> Tokens.Dark.success
    PcAliveLine.OFFLINE -> Tokens.Dark.disabled
    PcAliveLine.CHECKING -> Tokens.Dark.warning
    PcAliveLine.UNAVAILABLE -> Tokens.Dark.danger
}

/**
 * 第二行（服务）的颜色：在线绿 / 未启动灰 / 未知橙。
 *
 * 三个值同样只取令牌，不随主面板主题反相（原因见上一段）。
 */
private fun serviceLineColorOf(line: ServiceLine): Color = when (line) {
    ServiceLine.ONLINE -> Tokens.Dark.success
    ServiceLine.NOT_STARTED -> Tokens.Dark.disabled
    ServiceLine.UNKNOWN -> Tokens.Dark.warning
}

/**
 * 界面模式的中文名（全工程唯一实现；任务 25A 从 ui/MainActivity.kt 搬到这里）。
 *
 * 状态区（「当前模式：桌搭模式」）与三点抽屉（应急区的标题右侧）都用它；
 * 两份实现会让同一个模式在两个地方叫出两种名字。文案仍在 strings.xml。
 */
@Composable
internal fun uiModeText(mode: UiMode): String = when (mode) {
    UiMode.PANEL -> stringResource(R.string.mode_panel)
    UiMode.DESK -> stringResource(R.string.mode_desk)
    UiMode.DESKTOP -> stringResource(R.string.mode_desktop)
}

/** 第一行（电脑）的中文文案；四条文案全部在 strings.xml。 */
@Composable
private fun pcAliveLineText(line: PcAliveLine): String = when (line) {
    PcAliveLine.ONLINE -> stringResource(R.string.control_pc_online)
    PcAliveLine.OFFLINE -> stringResource(R.string.control_pc_offline)
    PcAliveLine.CHECKING -> stringResource(R.string.control_pc_checking)
    PcAliveLine.UNAVAILABLE -> stringResource(R.string.control_pc_unavailable)
}

/** 第二行（服务）的中文文案；三条文案全部在 strings.xml。 */
@Composable
private fun serviceLineText(line: ServiceLine): String = when (line) {
    ServiceLine.ONLINE -> stringResource(R.string.control_service_online)
    ServiceLine.NOT_STARTED -> stringResource(R.string.control_service_stopped)
    ServiceLine.UNKNOWN -> stringResource(R.string.control_service_unknown)
}

/**
 * 状态块里的一行事实（任务 90H）：左侧一枚自绘图标 + 一句中文。
 *
 * ### 无障碍
 * 图标**带** contentDescription（任务硬性要求：图标必须有描述），值就是这一行的中文文案；
 * 右边的文字用 clearAndSetSemantics 从语义树里摘掉，否则读屏会把同一句话念两遍
 * （与本文件 [IconActionButton] 的短标签处理方式一致）。
 *
 * ### 规格
 * 图标尺寸：紧凑版 20dp、完整版 24dp（[IconSpec]），线宽 2dp、圆头 —— 与同文件其它图标一致。
 * 颜色由调用方传（令牌色），本函数不写死任何色值。
 *
 * @param label 这一行的中文文案（同时作为图标的 contentDescription）
 * @param color 图标与文字的颜色（令牌色）
 * @param compact true = 悬浮面板的紧凑档（20dp 图标 / 14sp 文字）
 * @param trailing 行尾插槽（只有主面板的「连接」按钮用它，需要 RowScope 才能写 weight）
 * @param icon 画哪一枚图标（电脑 / 服务），参数是（颜色，视觉尺寸）
 */
@Composable
private fun StatusFactLine(
    label: String,
    color: Color,
    compact: Boolean,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    icon: @Composable (tint: Color, visualSize: Dp) -> Unit
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon(color, if (compact) IconSpec.CompactVisualSize else IconSpec.VisualSize)
        Spacer(modifier = Modifier.width(if (compact) Tokens.Space.xs else Tokens.Space.sm))
        Text(
            text = label,
            // 文案已经由左边的图标念出来了，这里不再重复
            modifier = Modifier.clearAndSetSemantics { },
            fontSize = if (compact) Tokens.Font.body else Tokens.Font.bodyLarge,
            fontWeight = FontWeight.Bold,
            color = color
        )
        trailing?.invoke(this)
    }
}
