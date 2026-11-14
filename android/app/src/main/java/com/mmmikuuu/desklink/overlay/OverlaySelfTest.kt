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
 * 入口：主面板底部的版本号连续点 5 次（[com.mmmikuuu.desklink.ui.MainActivity] 里实现）。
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
            val beforeKb = measurePssKb()
            Log.i(
                TAG,
                "自检开始：show/hide $ROUNDS 次，起始 PSS=${beforeKb / 1024}MB。" +
                    "对比命令：adb shell dumpsys meminfo com.mmmikuuu.desklink"
            )

            repeat(ROUNDS) { index ->
                // 每轮新建内容：任何一处没释放干净，50 轮之后都会在 meminfo 里显形
                showAndHideOnce(host, appContext, store)

                val done = index + 1
                if (done % PROGRESS_EVERY == 0) {
                    Log.i(TAG, "自检进度 $done/$ROUNDS，当前 PSS=${readPssKb() / 1024}MB")
                }
            }

            val afterKb = measurePssKb()
            val deltaMb = (afterKb - beforeKb) / 1024
            Log.i(
                TAG,
                "自检结束：结束 PSS=${afterKb / 1024}MB，参考差值=${deltaMb}MB。" +
                    "注意：首次运行会含 Compose/Skia 的一次性预热（同一进程第二次起才稳定），" +
                    "而且宿主界面本身也在持续分配，所以单次前后差不能直接判泄漏。" +
                    "验收请连跑两次，用第二次的 dumpsys meminfo 前后差（应 < 5MB），" +
                    "并确认 Views / ViewRootImpl 计数不变。"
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
     * 跑一轮完整的 show/hide。
     *
     * 每轮都新建 [SidebarView]：Composition、协程作用域、帧回调都在这个对象里，
     * 任何一处没释放干净，几十轮之后就会在 PSS 与 ViewRootImpl 计数里显形。
     */
    private suspend fun showAndHideOnce(
        host: OverlayHost,
        appContext: Context,
        store: SettingsStore
    ) {
        val content = SidebarView(appContext, store)
        host.show(SidebarOverlay.ID, content, content.windowParams())
        delay(SETTLE_DELAY_MS)
        host.hide(SidebarOverlay.ID)
        delay(SETTLE_DELAY_MS)
    }

    /**
     * 先请求一次 GC、等一下回收，再读 PSS（KB）。
     *
     * 为什么必须先 GC：每轮 show/hide 都会产生一批「已经不可达、但还没被回收」的临时对象
     * （Compose 的 composition、SlotTable、临时 Bitmap 等）。不 GC 就读，
     * 读到的是「还没回收的垃圾」，会把正常的内存抖动误判成泄漏。
     * 真正的泄漏（Composition 没释放、视图被 WindowManager 引用）GC 是回收不掉的，
     * 所以 GC 后再对比，才是泄漏与否的判据。
     */
    private suspend fun measurePssKb(): Long {
        System.gc()
        // 给 ART 的并发 GC 一点时间；300ms 足够完成一次普通的回收
        delay(300)
        return readPssKb()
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
