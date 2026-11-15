package com.mmmikuuu.desklink.ui.panel

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.ui.icons.BackIcon
import com.mmmikuuu.desklink.ui.icons.DeskIcon
import com.mmmikuuu.desklink.ui.icons.DesktopIcon
import com.mmmikuuu.desklink.ui.icons.IconSpec
import com.mmmikuuu.desklink.ui.icons.PowerIcon
import com.mmmikuuu.desklink.ui.theme.TitleFont
import com.mmmikuuu.desklink.ui.theme.Tokens

/**
 * 控制面板的**唯一一份**内容（任务书 §11.1 / §11.2；任务 22 换成图标 + 短标签的视觉）。
 *
 * 为什么只有这一份：悬浮面板（[compact] = true）与主面板（[compact] = false）
 * 必须显示同一套东西。只要出现第二份布局，以后改一处忘一处，两边就一定会不一致。
 *
 * ### 两种形态的差别
 * - 主面板（compact = false）：这是「控制台」，三种状态里的起点。
 *   三个图标按钮 ——「开机」「桌面模式」「桌搭模式」，图标在上、短标签在下；
 *   其中「开机」与「桌面模式」本来是两个模式各给一个明确入口，不做含糊的切换键。
 * - 悬浮面板（compact = true）：只有两个图标按钮 ——「开机」「模式切换」（桌面 / 桌搭来回切），
 *   右上角是一个返回箭头「回到主面板」；设置、日志这些低频功能只留在主面板的三点抽屉里。
 *
 * ### 内容（顺序固定）
 * 1. 连接状态四态文字 + 电脑名；
 * 2. 图标按钮组（开机 / 桌面模式 / 桌搭模式，紧凑版是 开机 / 模式切换）；
 * 3. 未配置地址时的一行提示；主面板额外给一句模式说明；紧凑版给「10 秒自动收起」提示。
 *
 * 明确**不做**的两件事（防误触 / 防越权）：
 * - 不放「全部解冻（应急）」：那根安全绳只在主面板的三点抽屉最上方；
 * - 不放设置 / 日志入口：那是主面板抽屉里的事，悬浮面板保持整洁。
 *
 * 本 Composable 自己画背景（悬浮面板的窗口是透明的，内容不画背景就是一片全透明），
 * 颜色一律直接读令牌层 [com.mmmikuuu.desklink.ui.theme.Tokens]，**不读 MaterialTheme、也不读 LocalTokens**：
 * 悬浮窗跑在 WindowManager 里，没有 Activity 那套主题，读主题就会拿到默认值或崩掉。
 *
 * 未用到的回调留了默认空实现：主面板不传 [onToggleMode] / [onOpenMainPanel]，
 * 悬浮面板不传 [onEnterDesktop] / [onEnterDesk]，这样调用点不用写一堆空 lambda。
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
 * @param uiMode 当前界面模式（只读），用来给「桌面模式 / 桌搭模式」按钮加填充高亮；
 *   传 null（悬浮面板的默认调用）时两个模式按钮都不高亮。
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

    // 紧凑版的间距、图标、字号都小一档；两档都只用令牌里的值（4 的倍数）
    val contentPadding = if (compact) Tokens.Space.md else Tokens.Space.lg
    val gap = if (compact) Tokens.Space.sm else Tokens.Space.md
    val titleSize = if (compact) Tokens.Font.bodyLarge else Tokens.Font.title
    // 标题字体（任务 19）：只有 20sp 的标题档用霞鹜文楷；
    // 紧凑版标题是 16sp，落在正文区间，按硬性要求 3 继续用系统字体。
    val titleFont = if (compact) null else TitleFont
    val stateSize = if (compact) Tokens.Font.bodyLarge else Tokens.Font.title
    val detailSize = if (compact) Tokens.Font.caption else Tokens.Font.body
    val buttonHeight = if (compact) 56.dp else 72.dp
    val buttonGap = if (compact) Tokens.Space.sm else Tokens.Space.md

    // 状态色过渡：减少动效打开时时长为 0，颜色直接跳到新值，不做补间
    val statusColor by animateColorAsState(
        targetValue = stateColor(state),
        animationSpec = tween(Tokens.Motion.resolve(Tokens.Motion.fast, reduceMotion)),
        label = "连接状态颜色过渡"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Tokens.Radius.lg))
            .background(PANEL_BACKGROUND)
            .padding(contentPadding)
            // 紧凑版的高度由窗口写死（竖屏 280dp / 横屏 220dp），内容再长也要能看全
            .then(
                if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier
            ),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        if (compact) {
            // 紧凑版把「回到主面板」放在标题右边：横屏窗口只有 220dp 高，省一行是一行。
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
        } else {
            Text(
                text = stringResource(R.string.control_title),
                fontSize = titleSize,
                fontFamily = titleFont,
                fontWeight = FontWeight.Bold,
                color = TEXT_PRIMARY
            )
        }

        // ── 第 1 项：连接状态四态文字 + 电脑名 ──────────────────────────────
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 一个纯装饰的小圆点：颜色与状态文字一致，扫一眼就能看出在不在线
            Box(
                modifier = Modifier
                    .size(if (compact) 8.dp else 10.dp)
                    .background(statusColor, CircleShape)
            )
            Spacer(modifier = Modifier.width(Tokens.Space.sm))
            Text(
                text = stateLabel(state),
                fontSize = stateSize,
                fontWeight = FontWeight.Bold,
                color = statusColor
            )
        }

        Text(
            text = stringResource(
                R.string.control_pc_name,
                pcName.ifBlank { stringResource(R.string.connection_value_unknown) }
            ),
            fontSize = detailSize,
            color = TEXT_SECONDARY
        )

        // ── 第 2 项：图标按钮组（图标在上、短标签在下） ─────────────────────
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(buttonGap)
        ) {
            // 「开机」：主操作，用面板专用的开机绿底；没配置地址时禁用（但仍显示短标签）
            IconActionButton(
                label = stringResource(R.string.control_wake),
                description = stringResource(R.string.control_wake),
                enabled = !wakeDisabled,
                compact = compact,
                reduceMotion = reduceMotion,
                // 「开机」是主操作：图标背面垫一层填充高亮（使用者拍板的「线框 + 填充高亮」风格）
                highlight = true,
                showLabel = showLabels,
                containerColor = WAKE_BUTTON,
                contentColor = TEXT_PRIMARY,
                modifier = Modifier
                    .weight(1f)
                    .height(buttonHeight),
                onClick = onWake,
                icon = { tint, visualSize ->
                    PowerIcon(color = tint, contentDescription = null, visualSize = visualSize)
                }
            )

            if (compact) {
                // 悬浮面板：一个键在两个模式之间切换（用电脑时手边只有这一块）
                IconActionButton(
                    label = stringResource(R.string.control_short_toggle),
                    description = stringResource(R.string.control_toggle_desk),
                    enabled = true,
                    compact = compact,
                    reduceMotion = reduceMotion,
                    // 悬浮面板只有一个「切换」动作：它既不是桌面也不是桌搭，不套模式高亮
                    highlight = false,
                    showLabel = showLabels,
                    containerColor = DESK_BUTTON,
                    contentColor = TEXT_PRIMARY,
                    modifier = Modifier
                        .weight(1f)
                        .height(buttonHeight),
                    onClick = onToggleMode,
                    icon = { tint, visualSize ->
                        DeskIcon(color = tint, contentDescription = null, visualSize = visualSize)
                    }
                )
            } else {
                // 主面板（控制台）：「进入桌面模式」「进入桌搭模式」各一个明确入口
                IconActionButton(
                    label = stringResource(R.string.freeze_desktop_mode),
                    description = stringResource(R.string.control_enter_desktop),
                    enabled = true,
                    compact = compact,
                    reduceMotion = reduceMotion,
                    // 当前就处在桌面模式时，这一枚带填充高亮（模式 = 已选中的状态）
                    highlight = uiMode == UiMode.DESKTOP,
                    showLabel = showLabels,
                    containerColor = DESK_BUTTON,
                    contentColor = TEXT_PRIMARY,
                    modifier = Modifier
                        .weight(1f)
                        .height(buttonHeight),
                    onClick = onEnterDesktop,
                    icon = { tint, visualSize ->
                        DesktopIcon(color = tint, contentDescription = null, visualSize = visualSize)
                    }
                )
                IconActionButton(
                    label = stringResource(R.string.freeze_desk_mode),
                    description = stringResource(R.string.control_enter_desk),
                    enabled = true,
                    compact = compact,
                    reduceMotion = reduceMotion,
                    // 当前就处在桌搭模式时，这一枚带填充高亮
                    highlight = uiMode == UiMode.DESK,
                    showLabel = showLabels,
                    containerColor = DESK_BUTTON,
                    contentColor = TEXT_PRIMARY,
                    modifier = Modifier
                        .weight(1f)
                        .height(buttonHeight),
                    onClick = onEnterDesk,
                    icon = { tint, visualSize ->
                        DeskIcon(color = tint, contentDescription = null, visualSize = visualSize)
                    }
                )
            }
        }

        if (wakeDisabled) {
            Text(
                text = stringResource(R.string.control_wake_disabled_hint),
                fontSize = detailSize,
                color = WARN_TEXT
            )
        }

        // 主面板给一句「两个模式分别做什么」；悬浮面板装不下这句，只保留自动收起提示
        if (!compact) {
            Text(
                text = stringResource(R.string.control_mode_hint),
                fontSize = detailSize,
                color = TEXT_SECONDARY
            )
        } else {
            Text(
                text = stringResource(R.string.control_compact_hint),
                fontSize = Tokens.Font.caption,
                color = TEXT_TERTIARY
            )
        }

    }
}

/**
 * 「图标在上、短标签在下」的动作按钮（任务 22 的主视觉）。
 *
 * 三个要点：
 * 1. **短标签**必须保留：纯图标有「猜不出功能」的风险，而且 DESIGN.md §六 也要求
 *    「主操作必须能被中文说清」；
 * 2. 图标是装饰性的（contentDescription = null）：无障碍描述挂在**按钮**上，
 *    由 [description] 说明「点了会发生什么」（例如「进入桌面模式」），
 *    标签文字用 clearAndSetSemantics 隐藏，避免读屏时把同一句话念两遍；
 * 3. 按下缩放用 [Tokens.Motion.resolve] 取时长：减少动效打开时是 0ms，直接到终态。
 *
 * @param highlight true = 图标背面垫一层同色半透明填充（「线框 + 填充高亮」风格）；
 *   用来强调主操作（开机）与当前所处的模式（桌面 / 桌搭）。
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
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier,
    onClick: () -> Unit,
    icon: @Composable (tint: Color, visualSize: Dp) -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = pressScale(interactionSource = interactionSource, reduceMotion = reduceMotion)
    val iconSize = if (compact) IconSpec.CompactVisualSize else IconSpec.VisualSize
    // 禁用时：底色按 35% 透明、字色换成次级文（与旧版「开机」按钮的禁用观感一致）
    val effectiveContainer = if (enabled) containerColor else containerColor.copy(alpha = 0.35f)
    val effectiveContent = if (enabled) contentColor else TEXT_SECONDARY

    Box(
        // 按下缩放的变换挂在最外层；缩放中心默认是控件中心
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(Tokens.Radius.md))
            .background(effectiveContainer)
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
            // 图标外面套一层固定大小的圆：不开高亮时它完全透明（不占视觉），
            // 开了高亮就是「线框 + 填充高亮」里那层填充，图标本身仍然是线框。
            Box(
                modifier = Modifier
                    .size(if (compact) 30.dp else 38.dp)
                    .then(
                        if (highlight) {
                            Modifier
                                .clip(CircleShape)
                                .background(effectiveContent.copy(alpha = HIGHLIGHT_ALPHA))
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                icon(effectiveContent, iconSize)
            }
            if (showLabel) {
                Spacer(modifier = Modifier.height(Tokens.Space.xs))
                Text(
                    text = label,
                    fontSize = if (compact) Tokens.Font.caption else Tokens.Font.body,
                    fontWeight = FontWeight.Medium,
                    color = effectiveContent,
                    // 无障碍名称由按钮上的 contentDescription 承担，这里不再重复念一遍
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
        }
    }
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

/** 「开机」按钮底色：令牌 Tokens.Panel.wakeButton #1F7A4D，配主文 4.90:1。 */
private val WAKE_BUTTON = Tokens.Panel.wakeButton

/** 「桌面 / 桌搭」按钮底色：令牌 Tokens.Panel.modeButton #2B5C8A，配主文 6.44:1。 */
private val DESK_BUTTON = Tokens.Panel.modeButton

/** 需要用户处理的提示（未配置 PC 地址）：令牌 Tokens.Dark.warning #FBBF24，对面板底 11.30:1。 */
private val WARN_TEXT = Tokens.Dark.warning

/**
 * 四态对应的颜色：在线绿、离线灰、连接中橙、错误红（与主界面同一套语义）。
 *
 * 四个值都是深色令牌，不随主面板主题反相：悬浮面板底下是什么内容不可控，
 * 状态色必须在任何桌面背景上都能被认出来（见 DESIGN.md 第二节「面板恒深色」）。
 */
private fun stateColor(state: PcState): Color = when (state) {
    PcState.Online -> Tokens.Dark.success
    PcState.Offline -> Tokens.Dark.disabled
    PcState.Connecting -> Tokens.Dark.warning
    is PcState.Error -> Tokens.Dark.danger
}

/** 四态的中文文字；文案全部在 strings.xml，与主界面共用同一批 key。 */
@Composable
private fun stateLabel(state: PcState): String = when (state) {
    PcState.Online -> stringResource(R.string.connection_state_online)
    PcState.Offline -> stringResource(R.string.connection_state_offline)
    PcState.Connecting -> stringResource(R.string.connection_state_connecting)
    is PcState.Error -> stringResource(R.string.connection_state_error)
}
