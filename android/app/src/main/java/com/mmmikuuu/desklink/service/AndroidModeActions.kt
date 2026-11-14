package com.mmmikuuu.desklink.service

import android.content.Context
import com.mmmikuuu.desklink.core.ScreenControl
import com.mmmikuuu.desklink.mode.ModeDeviceActions
import com.mmmikuuu.desklink.mode.PanelOutcome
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
}
