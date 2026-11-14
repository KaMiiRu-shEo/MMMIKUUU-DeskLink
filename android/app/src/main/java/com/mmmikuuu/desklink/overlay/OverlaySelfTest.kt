package com.mmmikuuu.desklink.overlay

import android.content.Context
import android.os.Debug
import android.util.Log
import android.widget.Toast
import com.mmmikuuu.desklink.BuildConfig
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 悬浮窗泄漏自检（只在 debug 构建可用）。
 *
 * 入口：自检页的「应用版本号」连续点 5 次（[com.mmmikuuu.desklink.MainActivity] 里实现）。
 * 做的事：把侧边小条 **show/hide 50 次**，前后各读一次本进程 PSS 并打日志，
 * 方便人工用 `adb shell dumpsys meminfo com.mmmikuuu.desklink` 对比前后是否抖动 < 5MB。
 *
 * 这里刻意每轮都新建一个 [SidebarView]：真正的泄漏（Composition 没释放、协程没取消、
 * 视图被 WindowManager 引用着）只有这样才暴露得出来；全程复用同一个实例反而测不出问题。
 *
 * 只在 debug 构建可用的两道保险：
 * 1. 入口手势本身包在 BuildConfig.DEBUG 里；
 * 2. 这里再判一次，release 包即使被反射调到也直接返回。
 */
object OverlaySelfTest {

    /** 日志 tag：adb logcat -s OverlaySelfTest。 */
    const val TAG: String = "OverlaySelfTest"

    /** 循环次数：任务要求 50 次。 */
    const val ROUNDS: Int = 50

    /**
     * 每步之间让出 32ms（约两帧）。
     *
     * 太快的话 addView/removeView 会挤在同一帧里，测不出真实的内存曲线，
     * 也容易撞上 WindowManager 的事务上限。
     */
    private const val SETTLE_DELAY_MS: Long = 32L

    /** 每 10 次打一行进度，方便看曲线是不是单调上涨。 */
    private const val PROGRESS_EVERY: Int = 10

    /**
     * 跑一次 50 次 show/hide 自检。
     *
     * 必须在主线程调用（点击事件里就是主线程）；内部用协程切回主线程串行执行。
     *
     * @param context 任意 Context，内部只用 applicationContext
     * @param scope 界面给的协程作用域（页面销毁时跟着取消）
     */
    fun run(context: Context, scope: CoroutineScope) {
        if (!BuildConfig.DEBUG) {
            Log.w(TAG, "非 debug 构建，忽略悬浮窗泄漏自检")
            return
        }
        val appContext = context.applicationContext
        Toast.makeText(
            appContext,
            appContext.getString(R.string.overlay_selftest_started, ROUNDS),
            Toast.LENGTH_SHORT
        ).show()

        scope.launch(Dispatchers.Main) {
            val store = SettingsStore.get(appContext)
            // 先确保配置已从磁盘读出来：小条位置存在 SettingsStore 里，读不到会显示在默认位置
            store.load()
            val host = OverlayHost.get(appContext)
            val beforeKb = readPssKb()
            Log.i(
                TAG,
                "自检开始：show/hide $ROUNDS 次，起始 PSS=${beforeKb / 1024}MB。" +
                    "对比命令：adb shell dumpsys meminfo com.mmmikuuu.desklink"
            )

            repeat(ROUNDS) { index ->
                // 每轮新建内容：任何一处没释放干净，50 轮之后都会在 meminfo 里显形
                val content = SidebarView(appContext, store)
                host.show(SidebarOverlay.ID, content, content.windowParams())
                delay(SETTLE_DELAY_MS)
                host.hide(SidebarOverlay.ID)
                delay(SETTLE_DELAY_MS)

                val done = index + 1
                if (done % PROGRESS_EVERY == 0) {
                    Log.i(TAG, "自检进度 $done/$ROUNDS，当前 PSS=${readPssKb() / 1024}MB")
                }
            }

            val afterKb = readPssKb()
            val deltaMb = (afterKb - beforeKb) / 1024
            Log.i(
                TAG,
                "自检结束：结束 PSS=${afterKb / 1024}MB，抖动=${deltaMb}MB（阈值 5MB）。" +
                    "若明显超过 5MB，看 logcat 里的 disposeComposition / removeView 顺序"
            )

            // 自检把小条 hide 掉了，这里恢复正式小条，别让人以为功能坏了
            SidebarOverlay.show(appContext)

            Toast.makeText(
                appContext,
                appContext.getString(R.string.overlay_selftest_finished, deltaMb),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * 读本进程当前 PSS（KB）。
     *
     * 用 Debug.MemoryInfo 而不是 dumpsys：自检要在界面上给出即时数字，
     * 但验收仍以 `dumpsys meminfo` 为准（它是全进程细账，含图形内存）。
     */
    private fun readPssKb(): Long {
        return try {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            info.totalPss.toLong()
        } catch (e: Exception) {
            Log.e(TAG, "读取 PSS 失败", e)
            0L
        }
    }
}
