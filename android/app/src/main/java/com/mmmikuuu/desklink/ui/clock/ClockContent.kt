package com.mmmikuuu.desklink.ui.clock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.CLOCK_PERF_PLACEHOLDER
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockPreset
import com.mmmikuuu.desklink.net.PcStateProvider
import com.mmmikuuu.desklink.net.PerfState
import com.mmmikuuu.desklink.ui.clock.edit.ClockEditHost
import com.mmmikuuu.desklink.ui.theme.LocalTokens
import com.mmmikuuu.desklink.ui.theme.Tokens
import kotlinx.coroutines.delay
import java.time.LocalDateTime

/**
 * 时钟页的主体（任务 90JL 创建；任务 90JL3 改为**按布局渲染**）。
 *
 * ### 这一版与上一版的区别（只有一件）
 * 上一版把位置写死在代码里（日期贴顶、卡片居中、状态点右上角），
 * 这一版把「画在哪、多大」全部交给 [ClockLayout]：
 * 模块的矩形、层级、字号系数都由数据决定，渲染端只负责按矩形铺开。
 *
 * 于是「改布局常量能改外观」这句要求才真正成立 ——
 * 改 `data/ClockLayout.kt` 里的 x / y / w / h / z，重装后表盘就变了，不用改一行界面代码。
 *
 * ### 这一版**没有**改的事
 * 1. 秒仍是顶端中点向左右生长的线、日期仍是单行小字、状态仍是左上角那行字（默认布局如此）；
 * 2. 颜色仍然只从 [LocalTokens] 取，字号仍只走令牌档（time 的自绘缩放除外）；
 * 3. 翻页动画、防烧屏漂移、夜间降亮、减少动效的行为一个都没动；
 * 4. **没有**任何拖拽 / 缩放手势 —— 那是 90JL4 的事，这一版只读布局。
 *
 * ### 三条硬约束（改动前先看）
 * 1. 本文件与 `ui/clock/modules/` 不许出现 `Color(0x…)` 字面量；
 * 2. 不做发光 / 渐变 / 背景图：只有纯色底、卡片、文字（网格与扫描线是 drawBehind 画的，
 *    且默认关闭，见 `ClockBackdrop`）；
 * 3. 布局只能通过 `ClockLayoutMath.layoutFor` 取，不许直接读配置字段。
 *
 * ### 任务 90JL4 加进来的事（只做位置）
 * 长按 800ms 进入编辑 → 拖动模块 → 松手吸附 1/8 网格并钳制在可用区域内 →
 * 保存（写整份布局）或取消（还原进入时的快照）。缩放 / 显隐 / 预设不在本卡。
 * 手势全在 `ui/clock/edit/` 这个独立层里，[ClockBoard] 依旧**零 pointerInput**。
 *
 * @param reduceMotion 「减少动效」开关：打开时翻页与漂移一律瞬时到位、不发生位移
 * @param layout 配置里存的布局；**null = 用默认布局**（老配置走这条，与改造前完全一致）
 * @param backdrop 是否铺网格 + 扫描线底纹（设置项，默认开启）
 * @param onSaveLayout 编辑模式点「保存」时回调：整份 [ClockLayout] 交给调用方写盘
 * @param templates 用户另存出来的表盘模板（任务 90JL4A；默认空列表，老配置读出来就是空）
 * @param onSaveTemplates 模板增删时回调：同样必须走 SettingsStore.submit()
 */
@Composable
internal fun ClockScreen(
    reduceMotion: Boolean,
    layout: ClockLayout? = null,
    backdrop: Boolean = true,
    onSaveLayout: (ClockLayout) -> Unit = {},
    templates: List<ClockPreset> = emptyList(),
    onSaveTemplates: (List<ClockPreset>) -> Unit = {}
) {
    val t = LocalTokens.current
    val clock = rememberSecondTick()
    val pcState by PcStateProvider.state.collectAsState()
    val pcName by PcStateProvider.pcName.collectAsState()
    val status = ClockLogic.statusLineOf(pcState, pcName)
    val dim = rememberNightDim()
    val drift = rememberDriftOffset(reduceMotion)

    // 可用区域 = 整屏扣掉对称的刘海内缝（协议 §2.1）。
    // 模块坐标是相对这块区域的归一化值，所以这一层的内缝就是「参照系」本身。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(t.page)
            .symmetricSafePadding()
    ) {
        // 防烧屏漂移：**只作用在 time 模块上**。
        //
        // 为什么不是整块表盘一起漂：上一版就是只漂两张卡，日期 / 秒线 / 状态点是钉死的。
        // 这一版要保持「改布局不改外观」，所以漂移的作用范围也照旧 ——
        // 把整块表盘一起挪 12dp 会连带改掉日期行与状态点的位置，那是 90JL4 之后
        // 可以重新讨论的产品决定，不是渲染引擎该顺手做的事。
        ClockBoardWithDrift(
            layout = layout,
            templates = templates,
            tick = clock,
            status = status,
            reduceMotion = reduceMotion,
            dimAlpha = dim,
            drift = drift,
            backdrop = backdrop,
            onSaveLayout = onSaveLayout,
            onSaveTemplates = onSaveTemplates
        )

        // 任务 90JM：屏幕底部那一行性能小字（底注）。
        //
        // 为什么放在 ClockBoard 之外、而不是做成一个「底注模块」：
        // 模块是要被编辑页拖动 / 缩放 / 显隐的对象，而这一行是**固定底注**——
        // 使用者要的是「一低头就能看见」，不是「自己摆一个框出来」。
        // 它也不与 perf 模块冲突：perf 模块默认隐藏（见 DEFAULT_CLOCK_LAYOUT），
        // 底部行是该数据在默认布局下唯一的展示位置。
        ClockPerfFooter(dimAlpha = dim)
    }
}

/**
 * 屏幕底部的性能读数行（任务 90JM）。
 *
 * 口径（全部来自任务卡与铁律）：
 * 1. **只读 [PerfState]，不做任何网络请求**：本页从头到尾不碰 WS / HTTP；
 * 2. 有数据时是 `CPU 37% · 62° · GPU 12% · 风扇 1200`（缺字段自动跳过，
 *    拼接与格式化的判定全在纯函数 [PerfLineLogic]，有单测）；
 * 3. 没数据 / 刚断连时是占位符 `—`（`CLOCK_PERF_PLACEHOLDER`），**绝不显示假数据**，
 *    也**绝不残留上一帧**（`WsClient` 会话结束时会 [PerfState.clear]）；
 * 4. 颜色只取 [LocalTokens]（inkTertiary，与 brand 同一档弱色），字号 [Tokens.Font.caption]；
 * 5. 单行 + 省略号：窗口很窄时宁可截断，也不让这一行换行把表盘顶歪。
 *
 * @param dimAlpha 夜间降亮系数（22:00–07:00 是 0.62，与表盘其它文字同一口径）
 */
@Composable
private fun ClockPerfFooter(dimAlpha: Float) {
    val t = LocalTokens.current
    // 订阅 PerfState：电脑端每推一帧这里就会重组一次（1.5s 一跳，代价只有一行文本）
    val snapshot by PerfState.snapshot.collectAsState()
    // 标签文案统一在 PerfLabels.kt 里取（两处展示共用，避免一处改了另一处没改）
    val labels = rememberPerfLabels()
    val text = PerfLineLogic.render(
        entries = PerfLineLogic.entriesOf(snapshot),
        labelOf = labels,
        placeholder = CLOCK_PERF_PLACEHOLDER
    )

    Box(
        modifier = Modifier.fillMaxSize(),
        // 底部居中：表盘是「一眼看时间」，这行小字是「低头看一眼」，都不该抢中心
        contentAlignment = Alignment.BottomCenter
    ) {
        Text(
            text = text,
            // 与 brand 同一档弱色：它是辅助读数，不是主视觉
            color = t.inkTertiary.copy(alpha = dimAlpha),
            fontSize = Tokens.Font.caption,
            // 等宽数字：数值每 1.5 秒变一次，比例字体会让整行左右抖动
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // 贴边留 8dp（Tokens.Space.sm）；安全区已由上层 symmetricSafePadding 处理好
            modifier = Modifier.padding(bottom = Tokens.Space.sm)
        )
    }
}

/**
 * 表盘 + 漂移偏移。
 *
 * 漂移**只作用在 time 模块**（改造前也是这样：日期 / 秒线 / 状态点一直是钉死的）。
 * 把整块表盘一起挪 12dp 会连带改掉日期行与状态点的位置，那属于产品决定，
 * 不是渲染引擎该顺手做的事 —— 所以这里只把位移量透传给 ClockBoard，
 * 由它加在 time 的矩形上。
 */
@Composable
private fun ClockBoardWithDrift(
    layout: ClockLayout?,
    templates: List<ClockPreset>,
    tick: ClockTick,
    status: ClockLogic.StatusLine,
    reduceMotion: Boolean,
    dimAlpha: Float,
    drift: DriftOffset,
    backdrop: Boolean,
    onSaveLayout: (ClockLayout) -> Unit,
    onSaveTemplates: (List<ClockPreset>) -> Unit
) {
    // 任务 90JL4：这里换成「表盘 + 编辑层」的总装。
    // ClockBoard 的渲染逻辑一个字没改，只是它上面多了一层只在编辑态才存在的编辑层。
    // 任务 90JL4A：编辑层再叠加双指缩放 / 显隐方块 / 预设面板 / 30 秒自动退出。
    ClockEditHost(
        layout = layout,
        templates = templates,
        tick = tick,
        status = status,
        reduceMotion = reduceMotion,
        dimAlpha = dimAlpha,
        drift = drift,
        backdrop = backdrop,
        onSaveLayout = onSaveLayout,
        onSaveTemplates = onSaveTemplates,
        modifier = Modifier.fillMaxSize()
    )
}

/**
 * 对称的安全区内缝（**这是「画面看起来偏右」的修复**）。
 *
 * 为什么不能直接用 displayCutoutPadding()：
 * 横屏时刘海在左侧，displayCutoutPadding 只给 left 加内缝（本机实测 138px），
 * 于是整块内容整体右移了半个刘海宽 —— 使用者第一次反馈「中心偏右」就是这一条。
 *
 * 这里改成：取左右两侧的较大值、同时加到左右两边，上下同理。
 * 既让开了刘海（内容不会压到挖孔），又保证内容仍然居中。
 */
@Composable
private fun Modifier.symmetricSafePadding(): Modifier {
    val cutout = WindowInsets.displayCutout
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    // WindowInsets.getXxx 返回的是像素 Int，必须转成 dp
    val left: Dp = with(density) { cutout.getLeft(density, layoutDirection).toDp() }
    val right: Dp = with(density) { cutout.getRight(density, layoutDirection).toDp() }
    val top: Dp = with(density) { cutout.getTop(density).toDp() }
    val bottom: Dp = with(density) { cutout.getBottom(density).toDp() }

    val horizontal: Dp = maxOf(left, right)
    val vertical: Dp = maxOf(top, bottom)
    return padding(start = horizontal, end = horizontal, top = vertical, bottom = vertical)
}

/** 漂移偏移（防烧屏用）。 */
internal data class DriftOffset(val x: Dp, val y: Dp)

/**
 * 防烧屏漂移：每 4 分钟换一个位置，在 ±12dp 内走四个角。
 *
 * **2026-11-29 默认关闭**（`CLOCK_DRIFT_ENABLED = false`）。
 *
 * 关掉的三条理由：
 * 1. **这台手机是 LCD，不是 OLED**（mMaxLuminance=420、hdrCapabilities 只有 4 类、
 *    无 allmSupported）。烧屏是 OLED 有机发光材料的老化问题，LCD 根本不会烧屏 ——
 *    这条功能在本机上收益是零；
 * 2. **它会让「查看态」和「编辑态」的位置对不上**：编辑态刻意把漂移归零（否则框和字错位），
 *    而查看态有 ±12dp 的偏移 —— 用户一进编辑，主视觉 time 模块就会跳一下。
 *    使用者反馈的「编辑模式位置与实际位置不符」，有很大一部分就是这一条造成的；
 * 3. 时钟是**摆着看的**，位置每 4 分钟跳一格反而干扰阅读。
 *
 * 想恢复：把 [CLOCK_DRIFT_ENABLED] 改回 true 即可（**不动布局数据、不新增设置项**）。
 */
/**
 * 防烧屏漂移的总开关（2026-11-29 起为 false，理由见 [rememberDriftOffset] 的说明）。
 *
 * 为什么做成常量而不是设置项：它是**设备能力问题**（LCD 不需要），不是用户偏好；
 * 加一个设置项会让「设置 → 外观」多一条几乎没人会用的开关。
 */
internal const val CLOCK_DRIFT_ENABLED: Boolean = false

@Composable
internal fun rememberDriftOffset(reduceMotion: Boolean): DriftOffset {
    val offsets = remember {
        listOf(
            DriftOffset(0.dp, 0.dp),
            DriftOffset(DriftMax, DriftMax),
            DriftOffset(-DriftMax, DriftMax),
            DriftOffset(-DriftMax, -DriftMax)
        )
    }
    val index by produceState(initialValue = 0) {
        // 总开关关闭 或 用户开了「减少动效」→ 一次都不漂，永远是 (0, 0)
        if (!CLOCK_DRIFT_ENABLED || reduceMotion) return@produceState
        while (true) {
            delay(DriftIntervalMs)
            value = (value + 1) % offsets.size
        }
    }
    return if (!CLOCK_DRIFT_ENABLED || reduceMotion) offsets[0] else offsets[index]
}

/** 漂移幅度：±12dp（补偿量，不是间距，所以不走 Tokens.Space）。 */
private val DriftMax: Dp = 12.dp

/** 漂移换位间隔：4 分钟。 */
private const val DriftIntervalMs: Long = 4L * 60L * 1000L

/**
 * 夜间降亮：22:00–07:00 把文字压到 62% 不透明度。
 *
 * 为什么用 alpha 而不是改颜色：颜色必须来自令牌，copy(alpha=…) 不改色相、
 * 只降亮度，仍然落在同一套令牌上（不会新造一个「夜景绿」）。
 */
@Composable
private fun rememberNightDim(): Float {
    val hour by produceState(initialValue = LocalDateTime.now().hour) {
        while (true) {
            value = LocalDateTime.now().hour
            delay(60_000L)
        }
    }
    return if (hour >= 22 || hour < 7) NIGHT_ALPHA else 1f
}

/** 夜间亮度系数。 */
private const val NIGHT_ALPHA: Float = 0.62f

/** 时钟需要的时间字段。 */
internal data class ClockTick(
    val year: Int,
    val hour: Int,
    val minute: Int,
    val second: Int,
    val month: Int,
    val dayOfMonth: Int,
    /** ISO 星期：周一 = 1 … 周日 = 7。 */
    val dayOfWeek: Int
)

/**
 * 每秒刷新一次的时间源。
 *
 * 这一版要显示秒，所以从「每分钟」改成「每秒」。仍然用 produceState：
 * 界面离开组合时协程自动取消，不会在后台留一个每秒醒的循环。
 *
 * 醒来时刻对齐到下一个整秒（1000 − 当前毫秒），秒跳不会比真实时间晚。
 */
@Composable
private fun rememberSecondTick(): ClockTick {
    val tick by produceState(initialValue = readClockTick()) {
        while (true) {
            val now = LocalDateTime.now()
            value = ClockTick(
                year = now.year,
                hour = now.hour,
                minute = now.minute,
                second = now.second,
                month = now.monthValue,
                dayOfMonth = now.dayOfMonth,
                dayOfWeek = now.dayOfWeek.value
            )
            delay(ClockLogic.millisUntilNextSecond(now.nano / 1_000_000))
        }
    }
    return tick
}

/** 首次组合时立刻算一次，避免第一帧空着。 */
private fun readClockTick(): ClockTick {
    val now = LocalDateTime.now()
    return ClockTick(
        year = now.year,
        hour = now.hour,
        minute = now.minute,
        second = now.second,
        month = now.monthValue,
        dayOfMonth = now.dayOfMonth,
        dayOfWeek = now.dayOfWeek.value
    )
}