package com.mmmikuuu.desklink.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log

/**
 * 背景图「两遍解码」的公共底层（任务 25 去重）。
 *
 * 并行开发时，主面板（任务 22）、悬浮面板（任务 24）与过渡页（任务 24）
 * 各自写了一遍「openInputStream → inJustDecodeBounds → 按 inSampleSize 再解一次」。
 * 三处的**尺寸策略**确实不同（主面板按最长边 1920、面板按 4MP 上限、过渡页按
 * fitCenter 的 View 尺寸），但「怎么安全地读本地图片」是同一件事；
 * 任务 25 把这一步收到这里，三处只保留各自的采样倍数计算与失败日志。
 *
 * 这里只做纯读取：不申请权限、不缓存、不回收 Bitmap（回收仍由调用方负责，
 * 过渡页的 onDestroy 必须自己 recycle，见 TransitionOverlay）。
 */

/** 图片原始尺寸（逻辑像素）。 */
internal data class ImageBounds(val width: Int, val height: Int)

/**
 * 第一遍：只量宽高，不分配像素内存。
 *
 * @param tag 日志 tag（沿用调用方自己的 tag，logcat 过滤口径不变）
 * @return null = URI 失效 / 持久化权限被回收 / 图片损坏；调用方应回退纯色底
 */
internal fun readImageBounds(context: Context, uri: Uri, tag: String): ImageBounds? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Log.w(tag, "图片尺寸非法（URI 可能已失效）：${bounds.outWidth}x${bounds.outHeight}")
            null
        } else {
            ImageBounds(bounds.outWidth, bounds.outHeight)
        }
    } catch (e: Exception) {
        Log.w(tag, "读取图片尺寸失败，回退纯色底：${e.message}")
        null
    }
}

/**
 * 第二遍：按 [sampleSize] 解码。
 *
 * @param sampleSize 2 的幂；由调用方按自己的显示策略算好
 * @param tag 日志 tag
 * @return null = 读不到 / 解码失败；调用方应回退纯色底
 */
internal fun decodeImageWithSample(
    context: Context,
    uri: Uri,
    sampleSize: Int,
    tag: String
): Bitmap? {
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, options)
        }
    } catch (e: Exception) {
        Log.w(tag, "解码图片失败，回退纯色底：${e.message}")
        null
    }
}
