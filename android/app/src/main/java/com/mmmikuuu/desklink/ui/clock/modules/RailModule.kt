package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.ClockRenderer
import com.mmmikuuu.desklink.data.ClockRenderers
import com.mmmikuuu.desklink.ui.clock.ClockTick
import com.mmmikuuu.desklink.ui.theme.LocalTokens

/*
 * rail 模块（任务 90JL6）：把 time 变体 T6「日刻度」里的**刻度尺 + 刻度标签 + 指针**
 * 整段剥出来，变成可以单独摆放 / 缩放 / 显隐的模块。
 *
 * 为什么必须拆：T6 原来把数字和刻度画在同一个框里，拖动 time 时刻度被迫跟着走，
 * 编辑框也只能把两块一起框住（框比数字大很多）。拆开之后二者的位置互不牵连。
 *
 * 三条不许变（本卡硬性要求）：
 * 1. **参数照搬**：线宽 1px、48 格、下落比例 0.13、标签 5 个锚点……全部照抄原 T6，
 *    一个数都没改（集中写在 [DayDialSpec] 里，time 与 rail 共用同一份真相）；
 * 2. **视觉位置不变**：默认布局里 rail 的框 = 原来刻度所在的那条区域（见默认布局注释），
 *    所以升级后第一眼看不出差别；
 * 3. **颜色只取 LocalTokens**：线 / 标签 / 指针三个颜色都走令牌，不出现硬编码色值。
 *
 * 默认布局里 rail 的 z = 25（在 time 30 之下、perf 20 之上），
 * 但两者在空间上并不重叠（rail 正好落在 time 框的下方），层级只影响极端情况。
 */

/**
 * rail 模块入口。
 *
 * 入参与其它模块一致：一个 [ModuleSlot]（已经算好像素框、实际生效的变体）。
 * 额外需要 [tick] 是因为**指针位置 = 当天已过分钟数 ÷ 1440**，这是 T6 原本就有的信息，
 * 拆分时刻度没有变简单，只是换了个框来画。
 *
 * 目前只登记了 `R1` 一个变体（`ClockVariants.resolve` 已经保证拿不到脏短码），
 * 将来要加「半宽 / 双侧」之类的变体时，在这里按 [ModuleSlot.variant] 分派即可。
 */
@Composable
internal fun RailModule(
    slot: ModuleSlot,
    tick: ClockTick,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    // 分派口径（任务 90JL9 收紧）：登记变体各一个分支，else 只做兜底。
    // 目前只有 R1，但形状与其它模块统一 —— 将来加 R2 时不必重新搭一遍结构。
    when (ClockRenderers.of(slot.variant)) {
        // R1 日刻度尺：48 格横刻度 + accent 指针 + 00/06/12/18/24 五个标签
        ClockRenderer.DAY_RAIL -> DayRail(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
        // 兜底：正常路径走不到（resolve 之后一定是登记过的短码）
        else -> DayRail(slot = slot, tick = tick, dimAlpha = dimAlpha, modifier = modifier)
    }
}

/**
 * R1 日刻度尺：一排 48 格竖线 + accent 指针 + 下方五个时间锚点。
 *
 * 绘制口径与原来的 T6 **逐行对应**：
 * - 刻度尺高 = 数字字号 × [DayDialSpec.RAIL_H_RATIO]；
 * - 标签行高 = 数字字号 × [DayDialSpec.TICKS_RATIO]；
 * - 标签字号 = 数字字号 × [DayDialSpec.TICK_LABEL_RATIO]；
 * - 指针帽宽 = 数字字号 × [DayDialSpec.POINTER_CAP_RATIO]。
 *
 * 唯一"新"的地方是**数字字号从哪来**：rail 已经不在 time 的框里了，
 * 所以这里用 rail 自己的框高反解 ——
 *
 *     刻度尺 + 标签的总高 = 数字字号 × (0.055 + 0.075) = 数字字号 × 0.13
 *     → 数字字号 = 框高 ÷ 0.13
 *
 * 默认布局的 rail 框高正是按这个等式从原 T6 的刻度区域反推出来的，
 * 因此两条路径算出的字号完全相同（基准设备约 730.55px），视觉位置不变。
 */
@Composable
private fun DayRail(
    slot: ModuleSlot,
    tick: ClockTick,
    dimAlpha: Float,
    modifier: Modifier = Modifier
) {
    val t = LocalTokens.current
    val density = LocalDensity.current

    // 由 rail 自己的框高反解「数字字号」，再按老比例拆成刻度尺与标签两段。
    // 为什么不再读 width：刻度尺是等距的 48 格，宽度只决定"每格多宽"，不决定线高；
    // 原来 T6 也只在"数字可能超宽"时才用宽度收字号，刻度本身始终跟着字号走。
    val dfPx: Float = DayDialSpec.digitFontPxForRailBoxHeight(slot.height)

    val railH: Dp = with(density) { (dfPx * DayDialSpec.RAIL_H_RATIO).toDp() }
        .coerceAtLeast(1.dp)
    val ticksH: Dp = with(density) { (dfPx * DayDialSpec.TICKS_RATIO).toDp() }

    val minutesOfDay = tick.hour * 60 + tick.minute
    val pointerFraction = (minutesOfDay / 1440f).coerceIn(0f, 1f)

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ① 刻度尺：48 格 + 指针（全部 drawBehind 画，不用图片）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(railH)
                .drawBehind {
                    val lineColor = t.lineStrong.copy(alpha = dimAlpha)
                    // 每格 1px 竖线：i / 48 是格子的左边缘，最后一格贴着右边界
                    for (i in 0 until DayDialSpec.TICK_COUNT) {
                        val x = size.width * (i.toFloat() / DayDialSpec.TICK_COUNT)
                        drawLine(
                            color = lineColor,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 1f
                        )
                    }
                    // 指针：一条贯穿刻度尺的 accent 细线 + 顶部一小段帽
                    val px = size.width * pointerFraction
                    val accent = t.accent.copy(alpha = dimAlpha)
                    drawLine(
                        color = accent,
                        start = Offset(px, -size.height * 0.6f),
                        end = Offset(px, size.height * 1.4f),
                        strokeWidth = 1f
                    )
                    drawRect(
                        color = accent,
                        topLeft = Offset(px, -size.height * 0.6f),
                        size = Size(
                            width = (dfPx * DayDialSpec.POINTER_CAP_RATIO).coerceAtLeast(1f),
                            height = 2f.coerceAtLeast(size.height * 0.06f)
                        )
                    )
                }
        )

        // ② 刻度标签：两端顶格（spaceBetween），与样片的 justify-content: space-between 一致
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ticksH),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DayDialSpec.TICK_LABELS.forEach { label ->
                Text(
                    text = label,
                    color = t.inkTertiary.copy(alpha = dimAlpha),
                    fontSize = with(density) { (dfPx * DayDialSpec.TICK_LABEL_RATIO).toSp() },
                    lineHeight = with(density) { (dfPx * DayDialSpec.TICK_LABEL_RATIO).toSp() },
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * T6 日刻度与 R1 刻度尺**共用**的全部比例与常量（任务 90JL6 从 TimeModule 原样搬来）。
 *
 * 为什么集中在一个对象里：数字与刻度拆成两个模块之后，两边仍然必须用同一套比例 ——
 * 一旦各写一份，改了一边忘了另一边，就会出现「数字 730px、刻度按 700px 排」这种
 * 肉眼很难发现、但怎么调都对不齐的错位。这里保留单一真相，两个模块都只读它。
 *
 * 每个数字的来源见各条注释；**一个都不要改**（改了观感就变，单测会红）。
 */
internal object DayDialSpec {

    /** 刻度总数：每格 30 分钟，48 格 = 24 小时。 */
    const val TICK_COUNT: Int = 48

    /** 刻度标签的五个锚点（样片 .ticks 里的五个 em）。 */
    val TICK_LABELS: List<String> = listOf("00", "06", "12", "18", "24")

    /** 刻度尺高 = 0.055 × 数字字号（样片 .t6 .scale height）。 */
    const val RAIL_H_RATIO: Float = 0.055f

    /** 刻度标签行高 = 0.075 × 数字字号（样片 .t6 .ticks font-size）。 */
    const val TICKS_RATIO: Float = 0.075f

    /** 刻度标签字号 = 0.075 × 数字字号。 */
    const val TICK_LABEL_RATIO: Float = 0.075f

    /** 刻度尺 + 标签的总高 = 数字字号 × 这个系数（0.055 + 0.075 = 0.13）。 */
    const val RAIL_TOTAL_RATIO: Float = RAIL_H_RATIO + TICKS_RATIO

    /**
     * 刻度尺 + 标签整体**向下落**的量 = 0.13 × 数字字号。
     *
     * 原来这是 T6 内部为了「让刻度落在数字下沿与屏幕底端的中间」调出来的值：
     * 框底在 y=1199，框以下还有 241px，刻度一直贴着框底会显得吊在半空。
     *
     * **拆分之后它没有消失，而是变成了布局坐标**：因为下落量恰好等于
     * 「刻度尺 + 标签」自身的高度（两者都是 0.13），所以下落之后刻度区域的**顶边
     * 正好落在 time 框的底边上** —— 默认布局里 rail 的 y 就是这么取的。
     * 这个等式由单测 `railTopMatchesTimeBoxBottomBecauseDropEqualsRailHeight` 守住。
     */
    const val RAIL_DROP_RATIO: Float = 0.13f

    /** 指针帽宽 = 0.07 × 数字字号（样片 .t6 .mark::before width）。 */
    const val POINTER_CAP_RATIO: Float = 0.07f

    /** 数字上方的留白 = 0.02 × 数字字号（T6 的整列算法仍然要用到它）。 */
    const val TOP_GAP_RATIO: Float = 0.02f

    /** 数字与刻度尺之间的行距 = 0.16 × 数字字号。 */
    const val MID_GAP_RATIO: Float = 0.16f

    /** 数字行框高 = 1.00 × 数字字号（留足上下呼吸位，避免字形下边缘被切）。 */
    const val LINE_H_RATIO: Float = 1.00f

    /**
     * T6 数字字号解算用的**总比例**：行框 + 两段行距 + 刻度尺 + 标签。
     *
     * **拆分之后 time 仍然用它算字号**（而不是"只剩数字就按数字高算"）：
     * 数字尺寸必须与改造前完全一致，否则「拆刻度」会顺带把数字放大一圈。
     */
    const val DIGIT_TOTAL_RATIO: Float =
        TOP_GAP_RATIO + LINE_H_RATIO + MID_GAP_RATIO + RAIL_H_RATIO + TICKS_RATIO

    /** 字形墨迹高占字号的比（实测 0.72），只用来把数字墨迹在框里垂直居中。 */
    const val INK_HEIGHT_RATIO: Float = 0.72f

    /** 「数字墨迹居中」的实测微调量 = 0.018 × 数字字号（往下）。 */
    const val DIGIT_CENTER_FIX_RATIO: Float = 0.018f

    /** 数字可用宽占框宽的比例（样片 data-rw=".94"）。 */
    const val WIDTH_FILL_RATIO: Float = 0.94f

    /** 等宽数字的 OpenType 特性名（tabular numerals）。 */
    const val FONT_FEATURE_TABULAR: String = "tnum"

    /**
     * 由 rail 框高反解数字字号（px）。
     *
     * 推导：刻度尺 + 标签的总高 = 字号 × [RAIL_TOTAL_RATIO]，所以字号 = 框高 ÷ 0.13。
     * 这个函数是「拆开之后还能不能对得上」的关键：默认布局的框高就是按它反推的。
     */
    fun digitFontPxForRailBoxHeight(boxHeightPx: Float): Float =
        boxHeightPx / RAIL_TOTAL_RATIO

    /** 数字字号 → 刻度尺 + 标签的总高（px）。单测用它验证默认布局的框高。 */
    fun railHeightForDigitFont(digitFontPx: Float): Float =
        digitFontPx * RAIL_TOTAL_RATIO

    /**
     * 数字字号 → 刻度区域整体下落的量（px）。
     *
     * 与 [railHeightForDigitFont] 相等，正是「rail 顶边 = time 底边」的原因；
     * 单测把这条等式钉死，防止将来有人只改其中一个 0.13。
     */
    fun railDropForDigitFont(digitFontPx: Float): Float =
        digitFontPx * RAIL_DROP_RATIO
}
