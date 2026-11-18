package com.mmmikuuu.desklink.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.mode.ModeEvent

/**
 * 开机自启（任务 08 第 4 条）。
 *
 * ### 为什么它可以写进 Manifest
 * `BOOT_COMPLETED` 是**静态注册**的系统广播（运行时注册收不到，开机时进程还没起来），
 * 所以它和 [ScreenReceiver] 相反：必须在 `AndroidManifest.xml` 里注册，
 * 并配合 `RECEIVE_BOOT_COMPLETED` 权限（任务 02 已声明）。
 *
 * ### 它做什么
 * 1. 先把常驻前台服务 [CoreService] 拉起来（连接、亮灭屏接收器都在服务里）；
 * 2. 再投递 [ModeEvent.BootCompleted] —— 按 `PLAN.md` §6.4（2026-11-18 修订），
 *    它**不再等价于 `PowerOn`**：手机启动只拉起常驻服务、保持 PANEL；
 *    `autoEnterDeskOnBoot` 只对电脑 `power.on` 生效。
 *
 * 注意 `targetSdk 34` 是刻意不升的（F-22）：升到 35 后 `dataSync` 前台服务不允许从
 * `BOOT_COMPLETED` 启动，这个接收器就会失效。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED) {
            Log.w(TAG, "忽略非开机广播：$action")
            return
        }

        Log.i(TAG, "收到 BOOT_COMPLETED：先启动常驻服务，再投递 BootCompleted（只拉服务，不进桌搭）")
        try {
            CoreService.start(context)
        } catch (e: Exception) {
            // 服务起不来也不能阻断状态机；通知与连接会由下次打开 App 补上
            Log.e(TAG, "开机广播里启动 CoreService 失败：${e.message}", e)
        }

        try {
            ModeController.get(context).dispatch(ModeEvent.BootCompleted)
        } catch (e: Exception) {
            Log.e(TAG, "开机广播投递 BootCompleted 失败：${e.message}", e)
        }
    }

    companion object {
        /** 日志 tag：`adb logcat -s BootReceiver`。 */
        const val TAG: String = "BootReceiver"
    }
}
