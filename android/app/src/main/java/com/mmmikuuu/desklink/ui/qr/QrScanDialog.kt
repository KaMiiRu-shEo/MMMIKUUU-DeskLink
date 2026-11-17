package com.mmmikuuu.desklink.ui.qr

import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.ui.ListBodyStyle
import com.mmmikuuu.desklink.ui.ListCaptionStyle
import com.mmmikuuu.desklink.ui.ListRowTitleStyle
import com.mmmikuuu.desklink.ui.theme.Tokens

/**
 * 全屏扫码界面（任务 33 第 4 条）：半透明遮罩 + 取景框 + 相机预览。
 *
 * 为什么用全屏 [Dialog] 而不是新 Activity：
 * 1. 扫码只是设置页里的一个临时动作，Dialog 退出即销毁，相机由 [DisposableEffect] 释放，
 *    不需要再往 Manifest 里加第四个页面；
 * 2. 返回键、点「关闭」、识别成功三条退出路径最终都走 [onDismiss] 或重组销毁，
 *    都会触发 [QrScanner.release]，满足「连续两次进出不报 camera in use」。
 *
 * 配色固定取 [Tokens.Dark] 与 [Tokens.Panel.overlayBackground]：
 * 取景框永远压在相机画面上（本质是深色底），浅色主题的深色文字压上去会看不清，
 * 所以这里**不跟随** LocalTokens，和悬浮窗「没有页面主题」的处理保持一致。
 * 所有颜色都来自令牌层，本文件没有裸色值。
 *
 * 安全：界面只显示错误原因（字段级中文），不显示二维码原文，更不显示 token。
 */
@Composable
fun QrScanDialog(
    onDismiss: () -> Unit,
    onScanned: (ConnectPayload) -> Unit
) {
    val context = LocalContext.current
    val scanner = remember { QrScanner(context) }

    // attempt：点「重试」时 +1，重新起一次 scanOnce；同一个 Scanner 复用（相机已在上次结束时释放）
    var attempt by remember { mutableIntStateOf(0) }

    // readyTick：TextureView 真正挂到窗口后 +1；在它变成 1 之前不调用 scanOnce，
    // 否则会出现「Scanner 还没 attach 就被扫」的竞态。
    var readyTick by remember { mutableIntStateOf(0) }

    // 识别到但内容不合法（例如扫到普通网址）时的中文原因；null 表示还在找
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(attempt, readyTick) {
        if (readyTick == 0) return@LaunchedEffect
        error = null
        val result = scanner.scanOnce()
        result.onSuccess { payload ->
            // 回调给设置页：由它先校验（这里已经是校验过的）再写配置
            onScanned(payload)
        }.onFailure { failure ->
            error = failure.message
                ?: context.getString(R.string.qr_scan_generic_failure)
        }
    }

    // 离开扫码界面（返回 / 关闭 / 识别成功）都会走到这里：释放相机、取消协程
    DisposableEffect(scanner) {
        onDispose { scanner.release() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false
        )
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // 取景框放在「顶部标题区」与「底部状态区」之间：
            // 顶部预留 128dp（Space.xxl × 4，含状态栏、标题与提示）、底部同样 128dp，
            // 中间剩下的空间再取 72% 宽 / 最大 320dp —— 横屏、小屏都不会压住文字。
            val topReserve = Tokens.Space.xxl * 4
            val bottomReserve = Tokens.Space.xxl * 4
            val available = (maxHeight - topReserve - bottomReserve)
                .coerceAtLeast(Tokens.Space.xxl * 4)
            val frameSide = minOf(maxWidth * 0.72f, available, 320.dp)
            val frameTop = topReserve + (available - frameSide) / 2f

            // ① 相机预览铺满全屏
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TextureView(ctx).also { view ->
                        scanner.attach(view)
                        // 等 View 完成 attach 再启动扫描；此时 surfaceTexture 可能还没好，
                        // QrScanner 会自己挂 SurfaceTextureListener 等它
                        view.post { readyTick += 1 }
                    }
                }
            )

            // ② 半透明遮罩：只在取景框四边压暗，中间保持清晰
            Canvas(modifier = Modifier.fillMaxSize()) {
                val sidePx = frameSide.toPx()
                val left = (size.width - sidePx) / 2f
                val top = frameTop.toPx()
                val right = left + sidePx
                val bottom = top + sidePx

                val scrim = Tokens.Panel.overlayBackground
                // 上
                drawRect(
                    color = scrim,
                    topLeft = Offset.Zero,
                    size = Size(size.width, top.coerceAtMost(size.height))
                )
                // 下
                if (bottom < size.height) {
                    drawRect(
                        color = scrim,
                        topLeft = Offset(0f, bottom),
                        size = Size(size.width, size.height - bottom)
                    )
                }
                // 左
                if (left > 0f) {
                    drawRect(
                        color = scrim,
                        topLeft = Offset(0f, top),
                        size = Size(left, sidePx)
                    )
                }
                // 右
                if (right < size.width) {
                    drawRect(
                        color = scrim,
                        topLeft = Offset(right, top),
                        size = Size(size.width - right, sidePx)
                    )
                }

                // ③ 取景框四角：强调色 3dp 圆头线；颜色只取令牌，线长/线宽是几何尺寸
                val corner = 28.dp.toPx()
                val stroke = 3.dp.toPx()
                val accent = Tokens.Dark.accent
                fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
                    drawLine(
                        color = accent,
                        start = Offset(x1, y1),
                        end = Offset(x2, y2),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round
                    )
                }
                // 左上
                line(left, top, left + corner, top)
                line(left, top, left, top + corner)
                // 右上
                line(right - corner, top, right, top)
                line(right, top, right, top + corner)
                // 左下
                line(left, bottom, left + corner, bottom)
                line(left, bottom - corner, left, bottom)
                // 右下
                line(right - corner, bottom, right, bottom)
                line(right, bottom - corner, right, bottom)
            }

            // ④ 文字与按钮：固定深色令牌，压在遮罩上可读
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = Tokens.Space.xl, vertical = Tokens.Space.lg)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.qr_scan_title),
                        style = ListRowTitleStyle,
                        color = Tokens.Dark.ink
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = stringResource(R.string.qr_scan_cancel),
                            style = ListBodyStyle,
                            color = Tokens.Dark.inkSecondary
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.qr_scan_hint),
                    style = ListCaptionStyle,
                    color = Tokens.Dark.inkSecondary
                )

                Spacer(modifier = Modifier.weight(1f))

                val reason = error
                if (reason == null) {
                    // 还在识别：只显示状态与取消，不伪造进度条
                    Text(
                        text = stringResource(R.string.qr_scan_scanning),
                        style = ListBodyStyle,
                        color = Tokens.Dark.ink,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(Tokens.Space.md))
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text(
                            text = stringResource(R.string.qr_scan_cancel),
                            style = ListBodyStyle,
                            color = Tokens.Dark.inkSecondary
                        )
                    }
                } else {
                    // 识别到了但不是可用的连接码：原样显示中文原因，并允许重试
                    Surface(
                        color = Tokens.Dark.dangerSoft,
                        shape = RoundedCornerShape(Tokens.Radius.md),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = reason,
                            modifier = Modifier.padding(
                                horizontal = Tokens.Space.lg,
                                vertical = Tokens.Space.md
                            ),
                            style = ListBodyStyle,
                            color = Tokens.Dark.danger,
                            textAlign = TextAlign.Center
                        )
                    }
                    Spacer(modifier = Modifier.height(Tokens.Space.md))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            onClick = { attempt += 1 },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Tokens.Dark.accentFill,
                                contentColor = Tokens.Dark.onAccent
                            )
                        ) {
                            Text(
                                text = stringResource(R.string.qr_scan_retry),
                                style = ListBodyStyle
                            )
                        }
                        Spacer(modifier = Modifier.width(Tokens.Space.lg))
                        TextButton(onClick = onDismiss) {
                            Text(
                                text = stringResource(R.string.qr_scan_cancel),
                                style = ListBodyStyle,
                                color = Tokens.Dark.inkSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(Tokens.Space.md))
                Text(
                    text = stringResource(R.string.qr_scan_no_token_note),
                    style = ListCaptionStyle,
                    color = Tokens.Dark.inkTertiary,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
