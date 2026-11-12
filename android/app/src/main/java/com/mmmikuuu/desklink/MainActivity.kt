package com.mmmikuuu.desklink

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 唯一页面：中文环境自检页。
 * 本任务不包含任何业务功能，只展示六项环境信息与通过/失败状态。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            // 固定使用浅色配色，不跟随系统深色主题
            MaterialTheme(colorScheme = lightColorScheme()) {
                SelfCheckScreen()
            }
        }
    }

    /**
     * 自检页主体。
     */
    @Composable
    private fun SelfCheckScreen() {
        val context = LocalContext.current
        val versionName = remember(context) { readVersionName(context) }
        val screenInfo = remember(context) { readScreenInfo(context) }
        val overlayGranted = remember(context) { Settings.canDrawOverlays(context) }

        // root 检测是耗时操作，先显示“检测中”，完成后再刷新页面
        var rootState by remember { mutableStateOf<RootCheckState>(RootCheckState.Checking) }
        LaunchedEffect(Unit) {
            rootState = checkRoot()
        }

        val release = Build.VERSION.RELEASE.orEmpty()
        val androidVersion = if (release.isBlank()) {
            stringResource(R.string.version_unknown)
        } else {
            release
        }
        val sdkInt = Build.VERSION.SDK_INT
        val sdkPassed = sdkInt >= Build.VERSION_CODES.O

        val rootPassed = (rootState as? RootCheckState.Done)?.passed
        val rootValue = when (val state = rootState) {
            RootCheckState.Checking -> stringResource(R.string.root_checking_value)
            is RootCheckState.Done -> state.value
        }
        val rootNote = (rootState as? RootCheckState.Done)?.note

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.self_check_title),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.self_check_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                SelfCheckRow(
                    title = stringResource(R.string.item_android_version),
                    value = androidVersion,
                    status = CheckStatus.PASS,
                    note = stringResource(R.string.android_version_note)
                )

                SelfCheckRow(
                    title = stringResource(R.string.item_sdk),
                    value = stringResource(
                        R.string.sdk_value,
                        sdkInt,
                        Build.VERSION_CODES.O
                    ),
                    status = if (sdkPassed) CheckStatus.PASS else CheckStatus.FAIL,
                    note = stringResource(R.string.sdk_note)
                )

                SelfCheckRow(
                    title = stringResource(R.string.item_root),
                    value = rootValue,
                    status = when (rootPassed) {
                        null -> CheckStatus.CHECKING
                        true -> CheckStatus.PASS
                        false -> CheckStatus.FAIL
                    },
                    note = rootNote
                )

                SelfCheckRow(
                    title = stringResource(R.string.item_overlay),
                    value = stringResource(
                        if (overlayGranted) R.string.overlay_granted else R.string.overlay_denied
                    ),
                    status = if (overlayGranted) CheckStatus.PASS else CheckStatus.FAIL,
                    note = if (overlayGranted) null else stringResource(R.string.overlay_denied_note)
                )

                val hasVersion = versionName.isNotBlank()
                SelfCheckRow(
                    title = stringResource(R.string.item_app_version),
                    value = if (hasVersion) {
                        versionName
                    } else {
                        stringResource(R.string.version_unknown)
                    },
                    status = if (hasVersion) CheckStatus.PASS else CheckStatus.FAIL,
                    note = stringResource(R.string.app_version_note)
                )

                val hasScreenInfo = screenInfo != null
                SelfCheckRow(
                    title = stringResource(R.string.item_screen),
                    value = if (screenInfo != null) {
                        stringResource(
                            R.string.screen_value,
                            screenInfo.widthDp,
                            screenInfo.heightDp,
                            screenInfo.widthPx,
                            screenInfo.heightPx
                        )
                    } else {
                        stringResource(R.string.screen_unknown)
                    },
                    status = if (hasScreenInfo) CheckStatus.PASS else CheckStatus.FAIL,
                    note = if (hasScreenInfo) stringResource(R.string.screen_note) else null
                )

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.self_check_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    /**
     * 单行自检信息：左侧标题、值、说明，右侧状态标签。
     */
    @Composable
    private fun SelfCheckRow(
        title: String,
        value: String,
        status: CheckStatus,
        note: String?
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (note != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                StatusBadge(status = status)
            }
        }
    }

    /**
     * 状态标签：通过为绿色，失败为红色，检测中为灰色。
     */
    @Composable
    private fun StatusBadge(status: CheckStatus) {
        val text = when (status) {
            CheckStatus.CHECKING -> stringResource(R.string.check_checking)
            CheckStatus.PASS -> stringResource(R.string.check_pass)
            CheckStatus.FAIL -> stringResource(R.string.check_fail)
        }
        val background = when (status) {
            CheckStatus.CHECKING -> Color(0xFFEFF1F4)
            CheckStatus.PASS -> Color(0xFFE7F4EA)
            CheckStatus.FAIL -> Color(0xFFFDE7E7)
        }
        val foreground = when (status) {
            CheckStatus.CHECKING -> Color(0xFF475467)
            CheckStatus.PASS -> Color(0xFF166534)
            CheckStatus.FAIL -> Color(0xFFB42318)
        }

        Text(
            text = text,
            modifier = Modifier
                .background(background, RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            color = foreground,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium
        )
    }

    /**
     * 在 IO 线程执行 su -c id，绝不在主线程等待 root 命令。
     * 失败时返回“失败”以及中文原因，页面仍然正常显示。
     */
    private suspend fun checkRoot(): RootCheckState = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
        } catch (e: IOException) {
            return@withContext rootFailure(R.string.root_fail_no_su)
        } catch (e: SecurityException) {
            return@withContext rootFailure(R.string.root_fail_io)
        }

        try {
            // 最多等待 15 秒，给首次 root 授权弹窗留出操作时间
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@withContext rootFailure(R.string.root_fail_timeout)
            }

            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val exitCode = process.exitValue()

            when {
                exitCode != 0 -> RootCheckState.Done(
                    passed = false,
                    value = getString(R.string.root_fail_value),
                    note = if (output.isBlank()) {
                        getString(R.string.root_fail_empty)
                    } else {
                        getString(R.string.root_fail_exit, output)
                    }
                )

                output.isBlank() -> rootFailure(R.string.root_fail_empty)
                !output.contains("uid=0") -> rootFailure(R.string.root_fail_not_root)
                else -> RootCheckState.Done(
                    passed = true,
                    value = getString(R.string.root_pass_value),
                    note = getString(R.string.root_pass_note)
                )
            }
        } catch (e: InterruptedException) {
            // 恢复中断标记，交给上层协程退出
            Thread.currentThread().interrupt()
            rootFailure(R.string.root_fail_io)
        } catch (e: IOException) {
            rootFailure(R.string.root_fail_io)
        } finally {
            process.destroy()
        }
    }

    /**
     * 构造一个 root 失败的展示状态。
     */
    private fun rootFailure(noteResId: Int): RootCheckState.Done {
        return RootCheckState.Done(
            passed = false,
            value = getString(R.string.root_fail_value),
            note = getString(noteResId)
        )
    }

    /**
     * 读取 versionName；异常或空值时返回空字符串。
     */
    @Suppress("DEPRECATION")
    private fun readVersionName(context: Context): String {
        return try {
            context.packageManager
                .getPackageInfo(context.packageName, 0)
                .versionName
                .orEmpty()
        } catch (e: PackageManager.NameNotFoundException) {
            ""
        }
    }

    /**
     * 读取当前窗口的 dp 尺寸与物理像素。
     */
    private fun readScreenInfo(context: Context): ScreenInfo? {
        val windowManager = context.getSystemService(WindowManager::class.java) ?: return null

        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }

        if (bounds.width() <= 0 || bounds.height() <= 0) {
            return null
        }

        val density = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        return ScreenInfo(
            widthDp = (bounds.width() / density).roundToInt(),
            heightDp = (bounds.height() / density).roundToInt(),
            widthPx = bounds.width(),
            heightPx = bounds.height()
        )
    }
}

/**
 * 自检项状态。
 */
private enum class CheckStatus {
    CHECKING,
    PASS,
    FAIL
}

/**
 * root 检测的三种展示状态。
 */
private sealed interface RootCheckState {
    data object Checking : RootCheckState

    data class Done(
        val passed: Boolean,
        val value: String,
        val note: String?
    ) : RootCheckState
}

/**
 * 屏幕信息，dp 由物理像素除以 density 得到。
 */
private data class ScreenInfo(
    val widthDp: Int,
    val heightDp: Int,
    val widthPx: Int,
    val heightPx: Int
)
