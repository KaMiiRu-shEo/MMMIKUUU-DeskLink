package com.mmmikuuu.desklink.overlay

import android.content.Context
import androidx.compose.ui.platform.ComposeView

/**
 * 悬浮窗内容统一接口（任务书 §9.2）。
 *
 * 一个 [OverlayContent] 就是「一个窗口里要显示什么」，生命周期由 [OverlayHost] 统一管理：
 *
 * 1. [onCreate]：构建 ComposeView。宿主会在这个视图 **attach 之前** 补上三个 owner
 *    （ViewTreeLifecycleOwner / SavedStateRegistryOwner / ViewModelStoreOwner），
 *    所以在这里直接 `setContent { ... }` 是安全的 —— 此时视图还没 attach，
 *    Compose 只登记内容，真正创建 composition 发生在 `addView` 那一刻；
 * 2. [onOrientationChanged]：横竖屏切换，内容自己按新方向重算几何（宿主不替它决定位置）；
 * 3. [onDestroy]：宿主已经 `disposeComposition()` 且 `removeView` 之后调用，用来收尾协程、监听器。
 *
 * 注意：**不要在** [onCreate] 里调用 `WindowManager.addView`，加窗口是宿主的职责，
 * 而且必须在主线程、且调用方处于前台（前台服务或前台 Activity）。
 */
interface OverlayContent {

    /**
     * 创建窗口里的内容视图。
     *
     * @param ctx 宿主给的 Context（目前是 applicationContext，不会泄漏 Activity）
     * @return 已经设置好内容的 ComposeView
     */
    fun onCreate(ctx: Context): ComposeView

    /**
     * 屏幕方向变化。宿主只在方向真的变了的时候调用。
     *
     * @param portrait true = 竖屏；false = 横屏
     */
    fun onOrientationChanged(portrait: Boolean)

    /**
     * 窗口已经被移除，内容做最后清理。之后这个实例不会再用。
     */
    fun onDestroy()
}
