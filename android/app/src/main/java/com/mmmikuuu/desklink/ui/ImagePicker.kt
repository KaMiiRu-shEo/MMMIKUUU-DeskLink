package com.mmmikuuu.desklink.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.RingLog

/**
 * 三处背景图对应的槽位（任务 23）。
 *
 * 这里不直接存字段名，而是用枚举让「选图回调」知道自己该写 AppearanceConfig 的哪一项；
 * 三处共用同一个 launcher 与同一段 SAF 逻辑，不许复制三份。
 */
internal enum class AppearanceImageSlot {

    /** 主面板背景图（appearance.mainBackgroundUri）。 */
    MAIN,

    /** 悬浮面板背景图（appearance.panelBackgroundUri）。 */
    PANEL,

    /** 过渡页背景图（appearance.transitionBackgroundUri）。 */
    TRANSITION
}

/**
 * 一次选图的结果。
 *
 * 只有 [Picked] 才允许写进配置；[Failed] 会带一句可以直接显示的中文原因；
 * [Cancelled] 表示用户主动取消，不是错误。
 */
internal sealed class ImagePickResult {

    /** 选到了图，并且已经拿到重启后仍然有效的读取授权。 */
    data class Picked(val uri: String) : ImagePickResult()

    /** 失败；[message] 是中文提示（同时会写入日志页）。 */
    data class Failed(val message: String) : ImagePickResult()

    /** 用户取消，配置保持不变。 */
    object Cancelled : ImagePickResult()
}

/**
 * 背景图选择的唯一实现（任务 23）。
 *
 * 这里把任务 13 已经验证过的 SAF 写法收成一份，供主面板 / 悬浮面板 / 过渡页三处复用：
 * 1. 必须用 [Intent.ACTION_OPEN_DOCUMENT]，不能用 ACTION_GET_CONTENT（后者的授权重启即失效）；
 * 2. 请求 Intent 上显式带 READ + PERSISTABLE 两个 flag；
 * 3. 回调先检查返回 Intent 的两个 flag，再调 takePersistableUriPermission；
 * 4. 任何一步失败都只提示「请重新选择图片」，绝不把没授权成功的 URI 存进配置。
 *
 * 与 TransitionRules.hasPersistableReadGrant 共用同一个 flag 判定，避免两套实现漂移。
 */
internal object ImagePicker {

    /** 日志 tag：adb logcat -s ImagePicker。 */
    const val TAG: String = "ImagePicker"

    /**
     * 组装系统文件选择器的 Intent。
     *
     * 两个 flag 一个都不能少：少了 PERSISTABLE，重启后图片就丢了；
     * 少了 READ，当前进程也读不到。
     */
    fun buildIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "image/*"
        // 部分相册/文件提供方只认 EXTRA_MIME_TYPES，这里两个一起给
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*"))
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        )
    }

    /**
     * 拉起系统相册。
     *
     * @return true 表示已经交给系统；false 表示这台机器没有可用的文件选择器，
     *         此时已经给过中文提示，调用方把「等待回调」的状态清掉即可。
     */
    fun launch(context: Context, launcher: ActivityResultLauncher<Intent>): Boolean = try {
        launcher.launch(buildIntent())
        true
    } catch (e: Exception) {
        // 极少数机型裁掉了 DocumentsUI：明确告诉用户，不静默失败
        notifyFailure(
            context,
            context.getString(
                R.string.settings_image_picker_missing,
                e.message ?: "系统相册不可用"
            )
        )
        false
    }

    /**
     * 处理系统相册的返回结果。
     *
     * 顺序不能变：拿 URI → 校验两个 flag → takePersistableUriPermission → 才返回成功。
     * 任何一步失败都只返回 [ImagePickResult.Failed]，由调用方提示并保持原配置。
     */
    fun handleResult(context: Context, resultCode: Int, data: Intent?): ImagePickResult {
        if (resultCode != Activity.RESULT_OK) {
            Log.i(TAG, "用户取消了背景图选择，配置不变")
            return ImagePickResult.Cancelled
        }

        val resultIntent = data
        if (resultIntent == null) {
            Log.e(TAG, "图片选择器返回 OK，但 Intent 为空")
            return ImagePickResult.Failed(context.getString(R.string.settings_image_pick_no_uri))
        }
        val uri = resultIntent.data
        if (uri == null) {
            Log.e(TAG, "图片选择器返回 OK，但 Intent 里没有 URI")
            return ImagePickResult.Failed(context.getString(R.string.settings_image_pick_no_uri))
        }

        val flags = resultIntent.flags
        if (!TransitionRules.hasPersistableReadGrant(flags)) {
            // 这时调 takePersistableUriPermission 会直接抛 SecurityException
            Log.e(
                TAG,
                "图片选择结果缺少持久化授权：flags=0x${flags.toString(16)}，" +
                    "需要同时带 FLAG_GRANT_READ_URI_PERMISSION 与 FLAG_GRANT_PERSISTABLE_URI_PERMISSION"
            )
            return ImagePickResult.Failed(context.getString(R.string.settings_image_pick_no_grant))
        }

        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            // 极少数提供方声称支持持久化、实际又拒绝：按失败处理，不写配置
            Log.e(TAG, "takePersistableUriPermission 被拒绝：${e.message}", e)
            return ImagePickResult.Failed(context.getString(R.string.settings_image_pick_denied))
        } catch (e: Exception) {
            Log.e(TAG, "takePersistableUriPermission 失败：${e.message}", e)
            return ImagePickResult.Failed(
                context.getString(
                    R.string.settings_image_pick_error,
                    e.message ?: "未知原因"
                )
            )
        }

        Log.i(TAG, "背景图已取得长期读取授权：$uri")
        RingLog.info(TAG, "已选择背景图，并取得重启后仍然有效的读取授权")
        return ImagePickResult.Picked(uri.toString())
    }

    /**
     * 统一的失败提示：Toast 给用户 + Logcat/RingLog 给排查。
     *
     * 文案由调用方传入，保证「为什么失败」能说清楚（没拿到 URI / 缺 flag / 授权被拒）。
     */
    fun notifyFailure(context: Context, message: String) {
        Log.e(TAG, message)
        RingLog.error(TAG, message)
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
