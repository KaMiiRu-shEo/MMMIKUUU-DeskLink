package com.mmmikuuu.desklink.ui.clock.modules

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.ui.theme.LocalTokens

/*
 * 表盘底纹（任务 90JL3）：网格 + 扫描线，**全部用 drawBehind 画，不贴任何图片**。
 *
 * 口径照抄 docs/设计/02-时钟样片.html 的舞台（.stage / .stage::after）：
 * - 网格：32dp 一格、1px 线、颜色取 line（#2A3241），"极暗"——只做空间感，不参与阅读；
 * - 扫描线：每 4dp 里 1px 的 page 色压暗（样片 rgba(11,11,16,.20)），
 *   比网格更淡，远看几乎没有，凑近才看得到那层"CRT"质地。
 *
 * **为什么默认是关闭的（[CLOCK_SHOW_BACKDROP] = false）**：
 * 任务硬性要求「默认布局与改造前一致」，而改造前的时钟页是纯色底、没有这两层。
 * 打开它会让第一眼就与对照截图不同 —— 那是产品决定，不是实现决定，
 * 所以做成一个常量 + 收尾时问使用者，代码先写好、默认不生效。
 */

/**
 * 是否显示底纹。改这一个常量即可全局切换（**默认 false = 与改造前一致**）。
 */
internal const val CLOCK_SHOW_BACKDROP: Boolean = false

/** 网格格边长：32dp（样片 .cell-stage 的 32px 是在 2924px 宽的舞台上，换算到 dp 同量级）。 */
private val GridCell: Dp = 32.dp

/** 扫描线的重复周期：4dp 一条（样片 repeating-linear-gradient 的 3px/4px）。 */
private val ScanPeriod: Dp = 4.dp

/** 扫描线的线宽：1dp。 */
private val ScanLine: Dp = 1.dp

/** 网格线的不透明度：极暗，只做空间感（样片 #1B2230 对底 #0B0B10 只有 1.2:1）。 */
private const val GRID_ALPHA: Float = 0.55f

/** 扫描线的不透明度：比网格更淡，不许抢内容。 */
private const val SCAN_ALPHA: Float = 0.20f

/**
 * 表盘底纹层（放在所有模块**下面**，不拦截任何触摸事件）。
 *
 * @param enabled 关掉时什么都不画（连 drawBehind 都不挂），保证零开销
 */
@Composable
internal fun ClockBackdrop(enabled: Boolean = CLOCK_SHOW_BACKDROP) {
    if (!enabled) return
    val t = LocalTokens.current
    val density = LocalDensity.current
    val cellPx = with(density) { GridCell.toPx() }
    val periodPx = with(density) { ScanPeriod.toPx() }
    val scanPx = with(density) { ScanLine.toPx() }
    val gridColor = t.line.copy(alpha = GRID_ALPHA)
    val scanColor = t.page.copy(alpha = SCAN_ALPHA)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                // ① 竖线
                var x = 0f
                while (x < size.width) {
                    drawLine(
                        color = gridColor,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 1f
                    )
                    x += cellPx
                }
                // ② 横线
                var y = 0f
                while (y < size.height) {
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1f
                    )
                    y += cellPx
                }
                // ③ 扫描线：每条 1px，压暗底子
                var sy = 0f
                while (sy < size.height) {
                    drawRect(
                        color = scanColor,
                        topLeft = Offset(0f, sy),
                        size = androidx.compose.ui.geometry.Size(size.width, scanPx)
                    )
                    sy += periodPx
                }
            }
    )
}
