package com.mmmikuuu.desklink.service

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.core.ScreenControl
import com.mmmikuuu.desklink.mode.ModeDeviceActions
import com.mmmikuuu.desklink.mode.PanelOutcome
import com.mmmikuuu.desklink.ui.ClockActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [ModeDeviceActions] 的生产实现：把状态机的「亮屏 / 熄屏 / 弹面板」落到 Android 上。
 *
 * 这是 `mode` 与 Android 之间的唯一一层胶水：
 * - 状态机（`mode/ModeController`）只认识接口，JVM 单测里换成假实现就能跑完 13 行表；
 * - 真正碰 `Context`、`Intent`、通知的代码全部留在 `service` 层。
 */
class AndroidModeActions(context: Context) : ModeDeviceActions {

    /** 只用 applicationContext：状态机的生命周期与界面无关，绝不能持有 Activity。 */
    private val appContext: Context = context.applicationContext

    /** 亮屏：`input keyevent 224`（root 会话里执行，见 [ScreenControl]）。 */
    override suspend fun wakeScreen(): Boolean = withContext(Dispatchers.IO) {
        ScreenControl.wake()
    }

    /** 熄屏：`input keyevent 223`。 */
    override suspend fun sleepScreen(): Boolean = withContext(Dispatchers.IO) {
        ScreenControl.sleep()
    }

    /** 回到系统桌面：`input keyevent 3`（进入桌面模式、冻结完成后调用）。 */
    override suspend fun goHome(): Boolean = withContext(Dispatchers.IO) {
        ScreenControl.home()
    }

    /** 弹面板：主路径 `startActivity`，被拦就发全屏 Intent 通知（F-04 / F-20）。 */
    override suspend fun showPanel(): PanelOutcome = PanelLauncher.showPanel(appContext)

    /** 全屏通知未授权时的一次性中文引导。 */
    override suspend fun showFullScreenIntentGuide() {
        PanelLauncher.showFullScreenIntentGuide(appContext)
    }

    /**
     * 断连回主面板时的一句短提示（90JD3）。
     *
     * Toast 必须在主线程弹；这里切到 `Dispatchers.Main`，**不碰磁盘、不阻塞**。
     * 用系统 Toast 的字体，不依赖 App 的字体子集。
     */
    override suspend fun showDisconnectedHint() {
        withContext(Dispatchers.Main) {
            try {
                Toast.makeText(
                    appContext,
                    appContext.getString(R.string.connection_toast_back_to_panel),
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                // Toast 失败只是少一句提示，绝不能让断连处理跟着失败
                Log.w(TAG, "断连提示 Toast 显示失败：${e.message}")
            }
        }
    }

    /**
     * 显示内部时钟页（任务 90JL）。
     *
     * `startActivity` 必须在主线程发起，所以这里切到 `Dispatchers.Main`；
     * 方法本身是 suspend，调用方（状态机的 IO 消费者）照常等它返回。
     *
     * 真机上「后台启动 Activity」有时会被系统静默拦掉（F-04 同一条限制）：
     * 那种情况不抛异常，这里也只能如实把请求发出去并留一行日志 ——
     * 是否真的上来，由转场遮罩那边的「目标窗口首帧」判定去确认，不在这一层假装成功。
     */
    override suspend fun showClock(): Boolean = withContext(Dispatchers.Main) {
        try {
            ClockActivity.start(appContext)
            true
        } catch (e: Exception) {
            Log.e(TAG, "显示内部时钟页失败：${e.message}", e)
            false
        }
    }

    /**
     * 收掉内部时钟页（离开桌搭时调用）；没有实例时是空操作。
     *
     * @param removeTask true = 连任务一起从最近任务移除（进桌面模式 / 断链回面板：没有页面接盘）
     */
    override suspend fun hideClock(removeTask: Boolean) {
        withContext(Dispatchers.Main) {
            ClockActivity.finishIfShowing(removeTask)
        }
    }

    /** 日志 tag：本类的几条界面动作共用。 */
    private companion object {
        const val TAG: String = "AndroidModeActions"
    }
}