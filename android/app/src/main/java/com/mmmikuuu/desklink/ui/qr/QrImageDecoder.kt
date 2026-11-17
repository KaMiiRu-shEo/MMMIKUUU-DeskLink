package com.mmmikuuu.desklink.ui.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 从相册 / 截图里识别二维码（用户拍板增加的额外路径，任务 33 收尾问题）。
 *
 * 为什么单独放一个文件、不塞进 [QrScanner]：
 * - 相机扫码依赖 Camera2 的生命周期；相册只读一次图片，两条路径互不干扰；
 * - 从相册选图时**不需要**相机权限，也不应该保持相机预览（省电、避免隐私指示灯常亮）。
 *
 * 依赖仍然只有 zxing：图片解码用系统 [BitmapFactory]，没有引 Coil / CameraX / ML Kit。
 *
 * 安全：不打印图片 URI、不打印二维码原文、不打印 token；失败只返回一句中文原因。
 */
object QrImageDecoder {

    /** 日志 tag：只看异常类名，不带图片路径。 */
    private const val TAG = "QrImageDecoder"

    /** 解码前把最长边缩到 1600px：截图通常 1080×2400，太大只会吃内存、不会提高识别率。 */
    private const val MAX_SIDE_PX: Int = 1600

    /** 最大降采样倍数，防止极端大图把 inSampleSize 算到很大。 */
    private const val MAX_SAMPLE_SIZE: Int = 8

    /**
     * 读一张图片并解析成连接码。
     *
     * @return 成功 = 图片里有合法连接码；失败 = 中文原因（读不到图 / 没二维码 / 解析不合法）
     */
    suspend fun decode(context: Context, uri: Uri): Result<ConnectPayload> =
        withContext(Dispatchers.IO) {
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { stream -> stream.readBytes() }
            } catch (e: Exception) {
                Log.w(TAG, "读取图片失败：${e.javaClass.simpleName}")
                null
            }
            if (bytes == null || bytes.isEmpty()) {
                return@withContext failure("读不到这张图片，请换一张")
            }

            // 第一遍只读尺寸，第二遍按 inSampleSize 真正解码
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return@withContext failure("这张图片读不出来，请换一张")
            }

            val options = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "图片太大，解码时内存不足")
                null
            } catch (e: Exception) {
                Log.w(TAG, "图片解码失败：${e.javaClass.simpleName}")
                null
            }
            if (bitmap == null) {
                return@withContext failure("图片太大，内存不够，请换一张小一点的")
            }

            try {
                val width = bitmap.width
                val height = bitmap.height
                if (width <= 0 || height <= 0) {
                    return@withContext failure("这张图片读不出来，请换一张")
                }
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

                val text = decodeText(pixels, width, height)
                    ?: return@withContext failure("图片里没有找到二维码")
                // 二维码解出来了，剩下的规则与相机扫码完全一致：先校验，再交给界面写配置
                QrPayload.parse(text)
            } finally {
                bitmap.recycle()
            }
        }

    /** 用 zxing 解一张已经转成 ARGB 的位图；没有二维码返回 null。 */
    private fun decodeText(pixels: IntArray, width: Int, height: Int): String? {
        val reader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true,
                    DecodeHintType.CHARACTER_SET to "UTF-8"
                )
            )
        }
        return try {
            val source = RGBLuminanceSource(width, height, pixels)
            reader.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (e: NotFoundException) {
            null
        } catch (e: Exception) {
            Log.w(TAG, "图片解码异常：${e.javaClass.simpleName}")
            null
        } finally {
            reader.reset()
        }
    }

    /** 按最长边计算 2 的幂次降采样；例如 4000×3000、上限 1600 → 2。 */
    private fun calculateInSampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / sample > MAX_SIDE_PX || height / sample > MAX_SIDE_PX) {
            sample *= 2
            if (sample >= MAX_SAMPLE_SIZE) break
        }
        return sample.coerceAtMost(MAX_SAMPLE_SIZE)
    }

    /** 统一失败出口，保证界面永远有中文原因可显示。 */
    private fun failure(message: String): Result<ConnectPayload> =
        Result.failure(QrScanException(message))
}
