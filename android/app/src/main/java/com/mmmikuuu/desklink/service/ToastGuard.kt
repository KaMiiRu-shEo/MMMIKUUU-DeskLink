package com.mmmikuuu.desklink.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.mmmikuuu.desklink.data.RingLog

/**
 * Toast 闸门（任务 15 硬性要求：**同一原因 30 秒内只弹一次**）。
 *
 * ### 为什么要有它
 * 上一轮实测过两类"降级反而更烦人"的现场：
 * 1. 悬浮窗没有权限时，每次亮屏、每次重连都会各弹一条 Toast，一晚上能弹几十条；
 * 2. root 被 Magisk 拒绝时，冻结链路会连续执行 3 个批次，每个批次失败都弹一条。
 *
 * 用户要的是"出问题我知道"，不是"出问题被刷屏"。所以这里按 [key] 做时间窗去重：
 * 同一个 key 在 [WINDOW_MS] 内只真正弹一次，被抑制的次数会写进 logcat 与日志页，
 * 既不会丢证据，也不会骚扰。
 *
 * ### 线程约定
 * - [show] / [showApp] / [showAppRes] 可以在**任意线程**调用：Toast 必须回到主线程才能显示，
 *   这里统一 post 到主线程；调用方不需要自己切线程。
 * - 判断是否抑制用的是 [SystemClock.elapsedRealtime]（开机毫秒数，不受系统时间被改影响），
 *   和墙钟无关，灭屏期间也照常走。
 *
 * ### 没有 Context 的模块怎么用
 * [com.mmmikuuu.desklink.core.RootShell]、[com.mmmikuuu.desklink.net.WsClient] 都是没有 Context 的
 * 单例，它们用 [showApp]：Context 由 [CoreService.onCreate] 里的 [init] 提供一次即可。
 * 没 init 时静默跳过（只写日志），绝不因为"提示弹不出来"而抛异常。
 */
object ToastGuard {

    /** 日志 tag：adb logcat -s ToastGuard。 */
    const val TAG: String = "ToastGuard"

    /** 同一原因的去重窗口：30 秒（任务 15 规定值，别处不许再写字面量）。 */
    const val WINDOW_MS: Long = 30_000L

    /** 每个 key 上一次**真正弹出**的时间（开机毫秒）。 */
    private val lastShownAt = HashMap<String, Long>()

    /** 被抑制的次数：写进日志页，报告里用来证明"确实只弹了一次"。 */
    private val suppressedCount = HashMap<String, Int>()

    private val lock = Any()

    /** 主线程 Handler：Toast 只能在主线程显示。 */
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    /** 应用上下文；由 [CoreService] 初始化。 */
    @Volatile
    private var appContext: Context? = null

    /**
     * 由 [CoreService.onCreate] 调用一次。
     *
     * 只留 applicationContext：服务可能被反复重建，留 Activity 或 Service 本身都会泄漏。
     */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * 带 Context 的调用方式（界面、悬浮窗宿主、数据层用它）。
     *
     * @return true 表示这次真的弹了；false 表示被 30 秒窗口抑制 / 弹不出来
     */
    fun show(
        context: Context,
        key: String,
        message: String,
        length: Int = Toast.LENGTH_LONG
    ): Boolean {
        appContext = context.applicationContext
        return showInternal(key, message, length)
    }

    /**
     * 没有 Context 的模块用它（root 命令、WS 客户端）。
     *
     * 没 [init] 过就直接返回 false，只在 logcat 留一行，绝不抛异常。
     */
    fun showApp(key: String, message: String, length: Int = Toast.LENGTH_LONG): Boolean {
        if (appContext == null) {
            Log.i(TAG, "Toast 上下文还没初始化，本次提示只写日志：[" + key + "] " + message)
            RingLog.info(TAG, "提示（未初始化，未弹）[" + key + "] " + message)
            return false
        }
        return showInternal(key, message, length)
    }

    /** 用字符串资源弹提示（错误文案已经在 strings.xml 里，别在代码里抄第二份）。 */
    fun showAppRes(key: String, resId: Int, length: Int = Toast.LENGTH_LONG): Boolean {
        val app = appContext ?: return showApp(key, "res=" + resId + "（上下文未初始化）", length)
        val text = try {
            app.getString(resId)
        } catch (e: Exception) {
            Log.e(TAG, "取字符串资源失败 res=" + resId, e)
            return false
        }
        return showInternal(key, text, length)
    }

    /** 这个 key 是否已经在窗口内弹过（报告与排查用，不产生副作用）。 */
    fun recentlyShown(key: String): Boolean = synchronized(lock) {
        val last = lastShownAt[key] ?: return false
        SystemClock.elapsedRealtime() - last < WINDOW_MS
    }

    /** 某个 key 累计被抑制了多少次（报告里证明"确实没有反复弹"）。 */
    fun suppressedTimes(key: String): Int = synchronized(lock) { suppressedCount[key] ?: 0 }

    /** 清空统计（单测/排查用；生产代码不需要调用）。 */
    fun reset() = synchronized(lock) {
        lastShownAt.clear()
        suppressedCount.clear()
    }

    /**
     * 真正的去重 + 弹窗。
     *
     * 去重判定与"记时间"在同一把锁里完成，所以两个线程同时报同一个原因也只会弹一次。
     */
    private fun showInternal(key: String, message: String, length: Int): Boolean {
        val now = SystemClock.elapsedRealtime()
        val windowSeconds = WINDOW_MS / 1000
        val allowed = synchronized(lock) {
            val last = lastShownAt[key]
            if (last != null && now - last < WINDOW_MS) {
                suppressedCount[key] = (suppressedCount[key] ?: 0) + 1
                false
            } else {
                lastShownAt[key] = now
                true
            }
        }

        if (!allowed) {
            Log.i(TAG, "同原因 " + windowSeconds + " 秒内已提示过，本次抑制：[" + key + "] " + message)
            return false
        }

        Log.w(TAG, "提示用户：[" + key + "] " + message)
        RingLog.warn(TAG, "[" + key + "] " + message)

        val app = appContext
        if (app == null) {
            Log.i(TAG, "没有应用上下文，提示没有真正弹出：[" + key + "]")
            return false
        }
        runOnMain {
            try {
                Toast.makeText(app, message, length).show()
            } catch (e: Exception) {
                // 极少数 ROM 在后台弹 Toast 会抛（权限 / token 问题）：吞掉，绝不带崩进程
                Log.e(TAG, "Toast 弹出失败：[" + key + "] " + e.message, e)
            }
        }
        return true
    }

    /** 不在主线程时转主线程执行。 */
    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
