package com.mmmikuuu.desklink.ui.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.net.LinkError
import com.mmmikuuu.desklink.net.PcState
import com.mmmikuuu.desklink.ui.theme.TitleFont
import com.mmmikuuu.desklink.ui.theme.Tokens

/**
 * 控制面板的**唯一一份**内容（任务书 §11.1 / §11.2）。
 *
 * 为什么只有这一份：悬浮面板（[compact] = true）与主面板（[compact] = false）
 * 必须显示同一套东西。只要出现第二份布局，以后改一处忘一处，两边就一定会不一致。
 *
 * ### 两种形态的差别（2026-11-14 按用户反馈调整）
 * - 主面板（compact = false）：这是「控制台」，三种状态里的起点。
 *   提供**两个明确的按钮**：「进入桌面模式」「进入桌搭模式」，不再用一个含糊的切换键 ——
 *   原来那个键在控制台里点一下只会进桌搭，想直接冻结得点两次，容易绕回面板。
 * - 悬浮面板（compact = true）：保留**一个**「桌面 / 桌搭切换」键（用电脑时手边就只有这一块），
 *   右上角的小按钮从「设置」改成「回到主面板」—— 设置、日志这些低频功能只留在主面板。
 *
 * ### 内容
 * 1. 连接状态四态文字 + 电脑名；
 * 2. 「开机」按钮；
 * 3. 主面板：两个模式按钮；悬浮面板：一个切换按钮 + 「回到主面板」；
 * 4. 悬浮面板底部的「10 秒自动收起」提示。
 *
 * 明确**不做**的两件事（防误触 / 防越权）：
 * - 不放「全部解冻（应急）」：那根安全绳只留在主页面；
 * - 不放设置 / 日志入口：那是主面板底部的事，悬浮面板保持整洁。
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
    onOpenMainPanel: () -> Unit = {}
) {
    // 「没配置 PC 地址」在全工程只有这一个出口：PcStateProvider 在 host 为空或端口非法时
    // 把四态置成 Error(ConfigMissing)。这里据此禁用「开机」，不自己去读 SettingsStore
    // （内容层不碰存储，主面板与悬浮面板才能共用同一套判断）。
    val wakeDisabled = isWakeDisabled(state)

    val contentPadding = if (compact) 12.dp else 18.dp
    val gap = if (compact) 6.dp else 12.dp
    val titleSize = if (compact) 15.sp else 20.sp
    // 标题字体（任务 19）：只有 20sp 的标题档用霞鹜文楷；
    // 悬浮面板的紧凑标题是 15sp，落在 12–16 的正文区间，按硬性要求 3 继续用系统字体。
    val titleFont = if (compact) null else TitleFont
    val stateSize = if (compact) 18.sp else 24.sp
    val bodySize = if (compact) 11.sp else 13.sp
    val buttonHeight = if (compact) 40.dp else 48.dp
    val corners = if (compact) 14.dp else 18.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(corners))
            .background(PANEL_BACKGROUND)
            .padding(contentPadding)
            // 紧凑版的高度由窗口写死（竖屏 280dp / 横屏 220dp），内容再长也要能看全
            .then(
                if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier
            ),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        if (compact) {
            // 紧凑版把「设置」放在标题右边：横屏窗口只有 220dp 高，省一行是一行。
            // 它仍然是第 4 项内容，只是排版换了位置，没有第二份实现。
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
                // 悬浮面板右上角：回到主面板（设置、日志都只放在主面板）
                ReturnMainEntry(onClick = onOpenMainPanel)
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
                    .background(stateColor(state), CircleShape)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stateLabel(state),
                fontSize = stateSize,
                fontWeight = FontWeight.Bold,
                color = stateColor(state)
            )
        }

        Text(
            text = stringResource(
                R.string.control_pc_name,
                pcName.ifBlank { stringResource(R.string.connection_value_unknown) }
            ),
            fontSize = if (compact) 12.sp else 14.sp,
            color = TEXT_SECONDARY
        )

        // ── 第 2 项：开机 ────────────────────────────────────────────────
        if (compact) {
            // 紧凑版：按钮竖着排满整行，手指好点
            WakeButton(
                enabled = !wakeDisabled,
                compact = true,
                onClick = onWake,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(buttonHeight)
            )
        } else {
            // 完整版：「开机」与「进入桌面模式」并排（都是常用操作）
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                WakeButton(
                    enabled = !wakeDisabled,
                    compact = false,
                    onClick = onWake,
                    modifier = Modifier
                        .weight(1f)
                        .height(buttonHeight)
                )
                ModeButton(
                    text = stringResource(R.string.control_enter_desktop),
                    compact = false,
                    onClick = onEnterDesktop,
                    modifier = Modifier
                        .weight(1f)
                        .height(buttonHeight)
                )
            }
        }
        if (wakeDisabled) {
            Text(
                text = stringResource(R.string.control_wake_disabled_hint),
                fontSize = bodySize,
                color = WARN_TEXT
            )
        }

        // ── 第 3 项：模式 ────────────────────────────────────────────────
        if (compact) {
            // 悬浮面板：一个键在两个模式之间切换（用电脑时手边只有这一块）
            ModeButton(
                text = stringResource(R.string.control_toggle_desk),
                compact = true,
                onClick = onToggleMode,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(buttonHeight)
            )
        } else {
            // 主面板（控制台）：再给一个「进入桌搭模式」的明确入口 + 一句说明，
            // 这样从控制台出发，桌面模式、桌搭模式都能一步到位。
            ModeButton(
                text = stringResource(R.string.control_enter_desk),
                compact = false,
                onClick = onEnterDesk,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(buttonHeight)
            )
            Text(
                text = stringResource(R.string.control_mode_hint),
                fontSize = bodySize,
                color = TEXT_SECONDARY
            )
        }

        // 只有悬浮面板会自动收起，所以只有紧凑版需要这句提示
        if (compact) {
            Text(
                text = stringResource(R.string.control_compact_hint),
                fontSize = 10.sp,
                color = TEXT_TERTIARY
            )
        }
    }
}

/** 「开机」按钮：紧凑版与完整版共用同一个实现，只有字号不同。 */
@Composable
private fun WakeButton(
    enabled: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = WAKE_BUTTON,
            contentColor = TEXT_PRIMARY,
            disabledContainerColor = WAKE_BUTTON.copy(alpha = 0.35f),
            disabledContentColor = TEXT_SECONDARY
        )
    ) {
        Text(
            text = stringResource(R.string.control_wake),
            fontSize = if (compact) 14.sp else 16.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * 模式按钮：「进入桌面模式」「进入桌搭模式」（主面板）与「桌面 / 桌搭切换」（悬浮面板）共用。
 *
 * 文案由调用方给（三个 key 都在 strings.xml），这里只负责样式，避免出现三套长得不一样的按钮。
 */
@Composable
private fun ModeButton(
    text: String,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = DESK_BUTTON,
            contentColor = TEXT_PRIMARY
        )
    ) {
        Text(
            text = text,
            fontSize = if (compact) 14.sp else 16.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * 悬浮面板右上角的「回到主面板」：文字按钮，不是主操作。
 *
 * 高度压到 28dp，否则 220dp 的横屏窗口装不下；设置 / 日志都只在主面板里，
 * 悬浮面板保持「开机 + 模式切换」两件事。
 */
@Composable
private fun ReturnMainEntry(onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(28.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = TEXT_SECONDARY)
    ) {
        Text(
            text = stringResource(R.string.control_return_main),
            fontSize = 12.sp
        )
    }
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

/**
 * 面板背景色：令牌 Tokens.Panel.overlayBackground #C00E1119（alpha = 0.75）。
 *
 * 透明度的硬上限见 FEASIBILITY.md F-05：Android 12+ 对「非可触摸窗口」的遮挡透明度，
 * 大于 0.8 就会阻断下层触摸；#CC000000 的 alpha 恰好 0.8、零余量。
 * 本面板虽然是可触摸窗口、不受这条限制，但为了与侧边小条观感一致、也不给以后改窗口属性留坑，
 * 这里取 0.75，符合任务书「建议 ≤0.75」的口径。
 *
 * 令牌取值后仍然是 0.75：色相从旧的 #1A1A1A 换成方向 A 的 --panel-bg，#0E1119。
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

/** 「桌面 / 桌搭切换」按钮底色：令牌 Tokens.Panel.modeButton #2B5C8A，配主文 6.44:1。 */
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
