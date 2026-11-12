package com.mmmikuuu.desklink.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent

/**
 * 亮灭屏接收器（任务 08 第 3 条）。
 *
 * ### 必须运行时注册
 * `ACTION_SCREEN_ON` / `ACTION_SCREEN_OFF` **不许写进 `AndroidManifest.xml`**
 * （`PLAN.md` §3 的 Manifest 说明：`ScreenReceiver 不在清单注册`）。
 * 原因有两层：
 * 1. 这两个广播从 Android 8 起就不再支持静态注册，写进清单也收不到；
 * 2. 硬性要求：这里只是「把系统广播翻译成状态机事件」，不许在接收器里做任何视图操作
 *    （`任务书.md` §9.1：禁止在 `BroadcastReceiver` 里 `addView`）。
 *
 * ### 只做两件事
 * - `ACTION_SCREEN_ON` → [ModeEvent.ScreenOn] 投给状态机（120 秒冷却与「电脑是否离线」
 *   都在 `ModeController.handleScreenOn()` 里判断 —— 本类不做任何业务判断）；
 * - `ACTION_SCREEN_OFF` → **只记日志**：`PLAN.md` §6.4 的 13 行表里没有「熄屏」这一行，
 *   熄屏不改 `UiMode`，也不做任何冻结动作。
 */
class ScreenReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SCREEN_ON -> {
                Log.i(TAG, "收到 ACTION_SCREEN_ON → 投递 ScreenOn（冷却与离线判断在 ModeController 里）")
                dispatchSafely(context, ModeEvent.ScreenOn)
            }

            Intent.ACTION_SCREEN_OFF -> {
                // 13 行表没有熄屏事件：这里刻意什么都不做，只留一行日志便于对照
                Log.i(TAG, "收到 ACTION_SCREEN_OFF：13 行表里没有对应事件，不改 UiMode、不执行冻结")
            }

            else -> Log.w(TAG, "忽略未知广播：${intent.action}")
        }
    }

    /**
     * 投递事件。
     *
     * `BroadcastReceiver.onReceive` 必须在主线程 10 秒内返回，所以这里只做「入队」，
     * 真正的动作由状态机在 IO 线程上串行执行。
     */
    private fun dispatchSafely(context: Context, event: ModeEvent) {
        try {
            ModeController.get(context).dispatch(event)
        } catch (e: Exception) {
            // 接收器里抛异常会被系统判成 ANR；这里兜住并留中文日志
            Log.e(TAG, "投递 ${event.name} 失败：${e.message}", e)
        }
    }

    companion object {
        /** 日志 tag：`adb logcat -s ScreenReceiver`。 */
        const val TAG: String = "ScreenReceiver"

        /** 当前已注册的实例；`null` 表示没注册（幂等 register / unregister 用）。 */
        @Volatile
        private var registered: ScreenReceiver? = null

        /**
         * 运行时注册（由 [CoreService] 在 `onCreate` 里调用，幂等）。
         *
         * 用 `applicationContext` 注册：接收器跟着进程走，不挂在哪个 Activity 上，
         * 转屏、切页面都不会掉。
         */
        fun register(context: Context) {
            if (registered != null) {
                Log.i(TAG, "已经注册过，本次忽略重复注册")
                return
            }
            val app = context.applicationContext
            val receiver = ScreenReceiver()
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    // Android 13+ 要求显式声明导出标志；这两个都是系统广播，用 NOT_EXPORTED 即可
                    app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    app.registerReceiver(receiver, filter)
                }
                registered = receiver
                Log.i(TAG, "已运行时注册 ACTION_SCREEN_ON / ACTION_SCREEN_OFF（不在 Manifest 里）")
            } catch (e: Exception) {
                Log.e(TAG, "注册亮灭屏接收器失败，亮屏自动弹面板会不可用：${e.message}", e)
            }
        }

        /** 运行时注销（由 [CoreService] 在 `onDestroy` 里调用，幂等）。 */
        fun unregister(context: Context) {
            val receiver = registered ?: run {
                Log.i(TAG, "没有注册过，本次忽略重复注销")
                return
            }
            try {
                context.applicationContext.unregisterReceiver(receiver)
                Log.i(TAG, "已注销亮灭屏接收器")
            } catch (e: IllegalArgumentException) {
                // 已经被系统注销过了：不是错误
                Log.w(TAG, "注销亮灭屏接收器时发现它已经不在了：${e.message}")
            } catch (e: Exception) {
                Log.e(TAG, "注销亮灭屏接收器失败：${e.message}", e)
            } finally {
                registered = null
            }
        }
    }
}
