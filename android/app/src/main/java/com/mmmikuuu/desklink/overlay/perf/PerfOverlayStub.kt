package com.mmmikuuu.desklink.overlay.perf

import android.content.Context
import androidx.compose.ui.platform.ComposeView
import com.mmmikuuu.desklink.overlay.OverlayContent

/**
 * 性能悬浮窗的占位实现（任务书 §9.2 / §13，任务 14 的骨架）。
 *
 * 任务书对首版的要求只有一句：**接口存在、可编译、默认不创建**。
 * 所以这里刻意什么都不做：
 * - onCreate 返回一个空 ComposeView，不 setContent、不读性能数据；
 * - onOrientationChanged / onDestroy 都是空实现；
 * - **全仓库没有任何地方 new 它**（验收会用 grep 检查）。
 *
 * 为什么不做成「构造时就建窗口」：
 * 窗口必须由 OverlayHost.show(...) 添加，而且调用方要处于前台；
 * 这个类只是一个「内容」，不能自己碰 WindowManager。
 *
 * 以后真正启用时（见 README 的预留模块说明）：
 * 1. 在 AppSettings.overlays 里加一个 id = "perf" 的 OverlayInstance；
 * 2. 由某个前台路径判断 overlays 非空后，再 OverlayHost.get(ctx).show("perf", 一个 PerfOverlayStub 实例, params)；
 * 3. overlays 为空时**一步都不走**，这样默认路径上不会产生任何窗口。
 */
// 预留：默认关闭，启用见 README
class PerfOverlayStub : OverlayContent {

    /**
     * 返回空视图：不加载数据、不启动协程、不发任何 perf 帧。
     *
     * 宿主会在 addView 之前补三个 owner，所以这里可以安全地创建 ComposeView。
     */
    override fun onCreate(ctx: Context): ComposeView {
        return ComposeView(ctx)
    }

    /** 旋转时没有内容需要重排（窗口尺寸交给未来的实现决定）。 */
    override fun onOrientationChanged(portrait: Boolean) {
        // 预留：默认关闭，启用见 README
    }

    /** 窗口销毁时没有资源需要释放。 */
    override fun onDestroy() {
        // 预留：默认关闭，启用见 README
    }
}
