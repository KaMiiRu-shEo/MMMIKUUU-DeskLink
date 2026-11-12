package com.mmmikuuu.desklink

import android.app.Application
import android.os.StrictMode
import com.mmmikuuu.desklink.core.RootShell

/**
 * 应用入口。
 * Debug 构建打开 StrictMode 的 penaltyLog，主线程一旦做磁盘、网络等耗时操作就会留下日志。
 */
class DeskLinkApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        // 只在 Debug 构建启用，Release 构建不增加任何检查开销
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    // 检测所有线程策略：磁盘读写、网络、自定义慢调用等
                    .detectAll()
                    // 只写日志，不崩溃，便于开发期定位问题
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    // 检测未关闭的 Closeable、泄漏的 Activity 等
                    .detectAll()
                    // 只写日志，不崩溃
                    .penaltyLog()
                    .build()
            )
        }

        // root 命令的唯一入口：先告诉它临时文件放哪，再在后台自检三种 su 调用形式。
        // 都放在 IO 线程上，绝不阻塞应用启动、也绝不阻塞界面。
        RootShell.init(cacheDir)
        RootShell.warmUp()
    }
}
