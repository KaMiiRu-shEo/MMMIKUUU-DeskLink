package com.mmmikuuu.desklink.ui.icons

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * ============================================================================
 * 主面板组（任务 22）的 8 个自绘几何图标
 * ============================================================================
 *
 * 为什么不用图标库 / 不用 png：
 * 1. 任务 22 的硬性要求 2：不许引 material-icons-extended、不许放 png/svg 资源；
 * 2. 自绘的好处是「一份代码同时决定形状、线宽、颜色」，深 / 浅主题下只需要换 color 参数，
 *    不会出现「深色图标的 png 放到浅色页面上看不见」；
 * 3. 图形全部用 Canvas 的直线 / 圆弧 / 圆角矩形拼出来，没有任何外部文件。
 *
 * 统一规格（任务 22 的口径）：
 * - 画布 24×24 的逻辑坐标（下面每个图形都按 0~24 写坐标，最后乘缩放系数）；
 * - 视觉尺寸 24dp（紧凑面板另给 20dp，见 [IconSpec.CompactVisualSize]）；
 * - 线宽 2dp、圆头端点、圆角拐角；
 * - 颜色由调用方传 [Color]（一般传 LocalContentColor.current 或令牌色）；
 * - 每个图标都必须接受 [contentDescription]：
 *   · 有独立含义的图标传中文描述（例如「更多」「回到主面板」）；
 *   · 图标旁边已经有同样含义文字的（纯装饰），必须显式传 null，不许空着不写。
 *
 * 注意：DESIGN.md §六 的图标表写的是「22dp 视觉 / 1.5dp 线宽」，那是样片 HTML 的行内图标规格；
 * 任务 22 的任务书明确要求「24dp 视觉尺寸、2dp 线宽」，本文件按**任务书**执行。
 * 两边口径的差异已写进 docs/验收报告/22-报告.md，留给任务 25 统一或由使用者拍板改 DESIGN.md。
 */

/**
 * 图标的统一规格常量。
 *
 * 集中放一处，是为了以后要「整体加粗 0.5dp」或「整体缩到 22dp」时只改这里，
 * 不用去八个图标里逐个找数字。
 */
object IconSpec {

    /** 逻辑画布边长（24×24 的「24」）。所有图形的坐标都按这个比例写。 */
    const val VIEWPORT: Float = 24f

    /** 主面板（非紧凑）的视觉尺寸：24dp。 */
    val VisualSize: Dp = 24.dp

    /** 紧凑面板（悬浮面板）的视觉尺寸：20dp。 */
    val CompactVisualSize: Dp = 20.dp

    /** 统一线宽：2dp。 */
    val StrokeWidth: Dp = 2.dp
}

/**
 * 所有图标共用的绘制外壳（私有，不对外）。
 *
 * 它做四件事：
 * 1. 按 [visualSize] 定尺寸；
 * 2. 把 24 逻辑单位的坐标换算成像素（[unit]）；
 * 3. 生成统一线宽 / 圆头 / 圆角的描边样式（[stroke]）；
 * 4. 把无障碍描述挂到 Canvas 上（传 null 时就是纯装饰，读屏软件会跳过）。
 */
@Composable
private fun GeometricIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier,
    visualSize: Dp,
    strokeWidth: Dp,
    onDraw: DrawScope.(unit: Float, stroke: Stroke) -> Unit
) {
    // 只有调用方给了描述才挂语义；传 null 表示「这个图标是装饰，读屏时跳过」
    val accessibility = if (contentDescription == null) {
        Modifier
    } else {
        Modifier.semantics { this.contentDescription = contentDescription }
    }
    Canvas(modifier = modifier.size(visualSize).then(accessibility)) {
        // 24 逻辑单位 → 实际像素；取短边，保证非正方形时也不变形
        val unit = size.minDimension / IconSpec.VIEWPORT
        val stroke = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        onDraw(unit, stroke)
    }
}

/**
 * 开机 / WOL：经典电源符号（顶部一竖 + 底部一段开口圆弧）。
 *
 * 圆弧从右下开始绕一圈到左下，顶部留出缺口给那一竖，
 * 所以看上去是「一圈没合上的环 + 一根竖线」，不会和「开关」混淆。
 */
@Composable
fun PowerIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 顶部竖线：从 y=3 到 y=10.5（停在圆环缺口中间，不与圆弧相接）
    drawLine(
        color = color,
        start = Offset(12f * unit, 3f * unit),
        end = Offset(12f * unit, 10.5f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 圆环：中心 (12,12)、半径 7.5；308° 起、顺时针扫 284°，正好在顶部留 76° 的缺口
    val radius = 7.5f * unit
    drawArc(
        color = color,
        startAngle = 308f,
        sweepAngle = 284f,
        useCenter = false,
        topLeft = Offset(12f * unit - radius, 12f * unit - radius),
        size = Size(radius * 2f, radius * 2f),
        style = stroke
    )
}

/**
 * 桌面模式：一台显示器（屏幕 + 支架 + 底座）。
 *
 * 越简单越好认：方屏、细支架、一条底座横线，和「桌搭」那个带桌面的图标区分开。
 */
@Composable
fun DesktopIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 屏幕：左上 (3,4)、18×13，圆角 1.5（不要尖角，和整体圆头风格一致）
    drawRoundRect(
        color = color,
        topLeft = Offset(3f * unit, 4f * unit),
        size = Size(18f * unit, 13f * unit),
        cornerRadius = CornerRadius(1.5f * unit),
        style = stroke
    )
    // 支架：屏幕底边中点往下 4 个单位
    drawLine(
        color = color,
        start = Offset(12f * unit, 17f * unit),
        end = Offset(12f * unit, 21f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 底座：一条 8 单位宽的横线
    drawLine(
        color = color,
        start = Offset(8f * unit, 21f * unit),
        end = Offset(16f * unit, 21f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}

/**
 * 桌搭模式：桌子 + 桌上的屏幕。
 *
 * 与 [DesktopIcon] 的差别是「多了一张桌子」：桌板 + 两条桌腿，
 * 屏幕上移，扫一眼就能看出「桌面（一台电脑）」和「桌搭（一套桌面布置）」不是同一个意思。
 */
@Composable
fun DeskIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 桌上的屏幕：左上 (5,3)、14×9，圆角 1.5
    drawRoundRect(
        color = color,
        topLeft = Offset(5f * unit, 3f * unit),
        size = Size(14f * unit, 9f * unit),
        cornerRadius = CornerRadius(1.5f * unit),
        style = stroke
    )
    // 桌板：一条 18 单位长的横线
    drawLine(
        color = color,
        start = Offset(3f * unit, 16f * unit),
        end = Offset(21f * unit, 16f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 两条桌腿：从桌板两端往下 5 个单位（略带内收，看起来更稳）
    drawLine(
        color = color,
        start = Offset(6f * unit, 16f * unit),
        end = Offset(6f * unit, 21f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(18f * unit, 16f * unit),
        end = Offset(18f * unit, 21f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}

/**
 * 应急 / 全部解冻：警示三角 + 感叹号。
 *
 * 用三角而不是「锁」：这一项是**安全绳**（任何时候都能点、点了立刻解冻），
 * 三角在全世界都是「注意 / 紧急」的第一直觉，比一把锁更容易在夜里一眼认出来。
 *
 * 三角的尖角由 [StrokeJoin.Round] 自动磨圆，不需要手动画弧。
 */
@Composable
fun EmergencyIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 三角：顶点 (12,3)，底边 y=20，左右到 x=3 / x=21
    val triangle = Path().apply {
        moveTo(12f * unit, 3f * unit)
        lineTo(21f * unit, 20f * unit)
        lineTo(3f * unit, 20f * unit)
        close()
    }
    drawPath(path = triangle, color = color, style = stroke)
    // 感叹号的那一竖
    drawLine(
        color = color,
        start = Offset(12f * unit, 9f * unit),
        end = Offset(12f * unit, 14.2f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 感叹号的点：半径取半个线宽，正好和圆头端点一样粗
    drawCircle(color = color, radius = stroke.width / 2f, center = Offset(12f * unit, 17f * unit))
}

/**
 * 三点菜单（更多）。
 *
 * 三个点就是「点」本身，只能用填充圆画，这是图标本身的字形，不是「填充风格」——
 * 其余 7 个图标仍然是纯线框。
 */
@Composable
fun MoreDotsIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, _ ->
    // 竖排三点：x 都是 12，y 分别是 5 / 12 / 19，半径 1.6（直径 3.2，比 2dp 线宽略粗一点才看得见）
    listOf(5f, 12f, 19f).forEach { y ->
        drawCircle(color = color, radius = 1.6f * unit, center = Offset(12f * unit, y * unit))
    }
}

/**
 * 日志：一张「有文字行的纸」。
 *
 * 没有用「终端 >_」，是因为日志页里也有中文说明，纸张的隐喻更接近「记录」。
 */
@Composable
fun LogIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 纸张轮廓：左上 (5,3)、14×18，圆角 2
    drawRoundRect(
        color = color,
        topLeft = Offset(5f * unit, 3f * unit),
        size = Size(14f * unit, 18f * unit),
        cornerRadius = CornerRadius(2f * unit),
        style = stroke
    )
    // 三行文字：前两行齐长，第三行短一点（像一段真的记录）
    val lines = listOf(
        Triple(9f, 15f, 8f),
        Triple(9f, 15f, 12f),
        Triple(9f, 13f, 16f)
    )
    lines.forEach { (startX, endX, y) ->
        drawLine(
            color = color,
            start = Offset(startX * unit, y * unit),
            end = Offset(endX * unit, y * unit),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round
        )
    }
}

/**
 * 设置：三根横线 + 三个旋钮（「推子 / 调节」图形）。
 *
 * 没有画齿轮：齿轮要十几个小齿，24dp 下会糊成一团；推子只有直线和圆，
 * 在任何尺寸下都干净，也是现在主流设置入口的通用画法。
 */
@Composable
fun SettingsIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 三根横线：y = 6 / 12 / 18，左右各留 3.5 的空
    listOf(6f, 12f, 18f).forEach { y ->
        drawLine(
            color = color,
            start = Offset(3.5f * unit, y * unit),
            end = Offset(20.5f * unit, y * unit),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round
        )
    }
    // 三个旋钮：位置错开，像三个被拉到不同位置的推子
    drawCircle(color = color, radius = 2.2f * unit, center = Offset(9f * unit, 6f * unit), style = stroke)
    drawCircle(color = color, radius = 2.2f * unit, center = Offset(15f * unit, 12f * unit), style = stroke)
    drawCircle(color = color, radius = 2.2f * unit, center = Offset(8f * unit, 18f * unit), style = stroke)
}

/**
 * 返回：左箭头（一横 + 一个指向左的尖）。
 *
 * 两个地方用它：
 * 1. 悬浮面板右上角「回到主面板」；
 * 2. 底部抽屉里给每一行当「›」用（旋转 180° 就是右箭头，不用再画一个）。
 */
@Composable
fun BackIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 箭杆：从右往左
    drawLine(
        color = color,
        start = Offset(20f * unit, 12f * unit),
        end = Offset(4f * unit, 12f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 箭头：两条斜线
    drawLine(
        color = color,
        start = Offset(10f * unit, 6f * unit),
        end = Offset(4f * unit, 12f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(10f * unit, 18f * unit),
        end = Offset(4f * unit, 12f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}

/**
 * 重新连接：一圈带缺口的圆弧 + 末端一个箭头（任务 26 的「连接」按钮，图标-only，不带文字）。
 *
 * 为什么画「转一圈的箭头」而不是插头：这个按钮的语义是「再试一次连接」，
 * 循环箭头是通用图语，和「开机」的电源符号也不会撞脸。
 * 画布 24×24、线宽 2dp、圆头端点，和本文件其余图标同一套规格。
 */
@Composable
fun ConnectIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 圆弧：中心 (12,12)、半径 7.5；从 20° 顺时针扫 280°，右上留 80° 的缺口放箭头
    val radius = 7.5f * unit
    drawArc(
        color = color,
        startAngle = 20f,
        sweepAngle = 280f,
        useCenter = false,
        topLeft = Offset(12f * unit - radius, 12f * unit - radius),
        size = Size(radius * 2f, radius * 2f),
        style = stroke
    )
    // 箭头：圆弧终点在 (15.75, 5.5)，切线方向朝右下；从终点往外画两条短线拼成「∧」
    val tip = Offset(18.5f * unit, 7.1f * unit)
    drawLine(
        color = color,
        start = tip,
        end = Offset(14.5f * unit, 2.8f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = tip,
        end = Offset(12.8f * unit, 5.8f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}
/**
 * 模式切换：两条**平行且方向相反**的箭头（任务 26，悬浮面板「桌面 / 桌搭切换」用）。
 *
 * 为什么换成这个图形：切换键的语义是「在两个模式之间来回换」，
 * 上下两条箭头一右一左正好表达「互换」；原来用的是单支「桌子」图标，读不出「切换」。
 */
@Composable
fun SwapArrowsIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 上一条：从左往右（y=9），右端一个向右的箭头
    drawLine(
        color = color,
        start = Offset(4f * unit, 9f * unit),
        end = Offset(20f * unit, 9f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(20f * unit, 9f * unit),
        end = Offset(15.8f * unit, 4.8f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(20f * unit, 9f * unit),
        end = Offset(15.8f * unit, 13.2f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 下一条：从右往左（y=15），左端一个向左的箭头
    drawLine(
        color = color,
        start = Offset(20f * unit, 15f * unit),
        end = Offset(4f * unit, 15f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(4f * unit, 15f * unit),
        end = Offset(8.2f * unit, 10.8f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(4f * unit, 15f * unit),
        end = Offset(8.2f * unit, 19.2f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}

/**
 * 电脑 + 信号（任务 90H）：一台显示器，右下角三根逐渐升高的信号柱。
 *
 * 为什么是「显示器 + 信号柱」而不是「电脑 + wifi 弧」：24dp 的画布里要塞两段同心弧 + 一台电脑，
 * 弧和屏幕边会挤在一起糊成一团；三根竖线在任何尺寸下都是干净的直线，20dp 时也分得清。
 * 语义：这一枚代表**电脑在不在线**（root ping 的结果），和服务那一枚是一对，形状要能一眼分开。
 *
 * 规格与同文件其它图标一致：24×24 逻辑画布、2dp 线宽、圆头端点；颜色由调用方传（在线绿 / 离线灰）。
 *
 * @param contentDescription 无障碍描述（状态块里传当前状态文案，例如「电脑在线」）
 */
@Composable
fun PcSignalIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 屏幕：左上 (2,4)、12×9，圆角 1.5（与桌面图标同一档，看起来是同一套机器）
    drawRoundRect(
        color = color,
        topLeft = Offset(2f * unit, 4f * unit),
        size = Size(12f * unit, 9f * unit),
        cornerRadius = CornerRadius(1.5f * unit),
        style = stroke
    )
    // 支架：屏幕底边中点往下到 y=18
    drawLine(
        color = color,
        start = Offset(8f * unit, 13f * unit),
        end = Offset(8f * unit, 18f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 底座：以支架为中心的一条 7 单位横线
    drawLine(
        color = color,
        start = Offset(4.5f * unit, 18f * unit),
        end = Offset(11.5f * unit, 18f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
    // 信号柱：三根，底边对齐 y=18，顶端 14.5 / 11.5 / 8.5（一根比一根高，形状本身就说明「信号」）
    listOf(
        Triple(16f, 18f, 14.5f),
        Triple(19f, 18f, 11.5f),
        Triple(22f, 18f, 8.5f)
    ).forEach { (x, bottom, top) ->
        drawLine(
            color = color,
            start = Offset(x * unit, bottom * unit),
            end = Offset(x * unit, top * unit),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round
        )
    }
}

/**
 * 云 / 链路（任务 90H）：一朵用三段半圆 + 一条底边画出来的云。
 *
 * 语义：这一枚代表**服务在不在线**（WebSocket / 电脑端的 DeskLink 有没有跑起来）。
 * 为什么画云而不是画插头或链条：电脑端的服务是「跑在那台电脑上的一个云服务」，云是最短的那句话；
 * 插头 / 链条在小尺寸下都是碎碎的短线，20dp 里看不清。
 *
 * 三段弧是**严丝合缝**接起来的（左半圆终点 = 顶部大弧起点、顶部大弧终点 = 右半圆起点、
 * 右半圆终点 = 底边右端），所以看上去是一条闭合的云轮廓，不是「三个圈叠在一起」。
 *
 * 规格与同文件其它图标一致：24×24 逻辑画布、2dp 线宽、圆头端点；颜色由调用方传（在线绿 / 未启动灰）。
 *
 * @param contentDescription 无障碍描述（状态块里传当前状态文案，例如「服务在线」）
 */
@Composable
fun CloudLinkIcon(
    color: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    visualSize: Dp = IconSpec.VisualSize,
    strokeWidth: Dp = IconSpec.StrokeWidth
) = GeometricIcon(color, contentDescription, modifier, visualSize, strokeWidth) { unit, stroke ->
    // 左半圆：圆心 (7,14)、半径 4；从 90°（正下方 (7,18)）顺时针扫 180° 到 270°（正上方 (7,10)）
    drawArc(
        color = color,
        startAngle = 90f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(3f * unit, 10f * unit),
        size = Size(8f * unit, 8f * unit),
        style = stroke
    )
    // 顶部大弧：圆心 (12,10)、半径 5；从 180°（(7,10)）顺时针扫 180° 到 0°（(17,10)），顶点在 (12,5)
    drawArc(
        color = color,
        startAngle = 180f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(7f * unit, 5f * unit),
        size = Size(10f * unit, 10f * unit),
        style = stroke
    )
    // 右半圆：圆心 (17,14)、半径 4；从 270°（(17,10)）顺时针扫 180° 到 90°（(17,18)）
    drawArc(
        color = color,
        startAngle = 270f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(13f * unit, 10f * unit),
        size = Size(8f * unit, 8f * unit),
        style = stroke
    )
    // 底边：把左右两个半圆的下端连起来，云才有了「平底」
    drawLine(
        color = color,
        start = Offset(7f * unit, 18f * unit),
        end = Offset(17f * unit, 18f * unit),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round
    )
}
