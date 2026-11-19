package com.mmmikuuu.desklink.overlay

import android.content.Context
import android.util.Log
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * 把一个 [ComposeView] 正确装进 WindowManager 的「Compose 宿主」。
 *
 * 它解决的问题（FEASIBILITY.md C-7 / F-13）：
 * `ComposeView` 直接 `addView` 到 WindowManager 时没有 Activity 帮它准备宿主环境，
 * 只要缺下面三个 owner 里的任意一个，运行期就会抛
 * `IllegalStateException: ViewTreeLifecycleOwner not found from androidx.compose.ui.platform.ComposeView`：
 *
 * 1. [ViewTreeLifecycleOwner]：Compose 的 recomposer 要靠它判断「现在该不该重组」；
 * 2. [ViewTreeSavedStateRegistryOwner]：`rememberSaveable` / `SaveableStateRegistry` 需要它；
 * 3. [ViewTreeViewModelStoreOwner]：`viewModel()` 需要它，缺了会在组合里崩溃。
 *
 * 顺序也是硬要求：**先挂三个 owner，再 `addView`**（attach 时才会真正创建 composition）。
 * 本类只负责「准备 owner + 收尾」，真正加/移窗口在 [OverlayHost] 里做。
 */
class ComposeOverlayHost(
    context: Context,
    /**
     * 建 ComposeView 用的**视觉上下文**（任务 90G）。
     *
     * 默认等于传入的 context；生产路径由 [OverlayHost] 传窗口上下文，
     * 这样 View / ViewRootImpl / Compose 内部取 ViewConfiguration 时都满足
     * Android 12+ 的「proper configuration」要求，不再触发 IncorrectContextUseViolation。
     */
    private val viewContext: Context = context
) :
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    /** 只留 applicationContext：宿主是长生命周期对象，绝不能持有 Activity。 */
    private val appContext: Context = context.applicationContext

    /** Compose 要用的生命周期；我们自己当 owner，自己驱动状态。 */
    private val lifecycleRegistry = LifecycleRegistry(this)

    /** savedState 注册表；没有 Activity 帮忙，只能自己建。 */
    private val savedStateController = SavedStateRegistryController.create(this)

    /** ViewModel 存储；销毁时 clear，避免 ViewModel 泄漏。 */
    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    /** 当前挂在窗口里的视图；null 表示还没 attach 或已经释放。 */
    private var attachedView: ComposeView? = null

    /**
     * 让窗口内容就绪，但**不**加窗口（加窗口由 [OverlayHost] 负责，便于统一 try-catch）。
     *
     * 关键顺序：
     * ① 内容创建 ComposeView（此时未 attach，`setContent` 只是登记）；
     * ② 给这个 View 挂三个 owner；
     * ③ savedState 依次 attach / restore；
     * ④ 生命周期推到 RESUMED（Compose 才会开始正常重组）。
     *
     * 这四步都发生在 `addView` 之前，所以第 ① 步里内容怎么写都不会踩到「owner not found」。
     */
    fun attach(content: OverlayContent): ComposeView {
        // 任务 90G：视图用窗口上下文创建（不是 applicationContext），
        // 否则 View/ViewRootImpl 的 ViewConfiguration 与 WindowManager 两类 StrictMode 都会命中。
        val view = content.onCreate(viewContext)

        // ② 三件套：一个都不能少，而且必须在 attach（addView）之前挂好。
        // 注意：这三个是「文件门面」里的扩展函数（@file:JvmName 生成 facade class），
        // Kotlin 里不能用 ViewTreeLifecycleOwner.set(...) 那种写法，否则编译期就是 unresolved reference。
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)

        // ③ savedState：先 attach（要求生命周期还在 INITIALIZED），再恢复一个空状态
        savedStateController.performAttach()
        savedStateController.performRestore(null)

        // ④ 推到 RESUMED：LifecycleRegistry 会自动补齐 ON_CREATE / ON_START / ON_RESUME
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED

        attachedView = view
        return view
    }

    /**
     * 释放 composition。
     *
     * **调用顺序不可换**：必须先 [ComposeView.disposeComposition]，再由 [OverlayHost] 调 `removeView`。
     * 反过来（先 removeView）时视图已经 detached，但 recomposer 可能还在跑；
     * Compose 官方 overlay 样例与 FEASIBILITY.md F-13 都明确要求「先 dispose 再 remove」。
     *
     * 本方法只做 composition 与生命周期的收尾，不碰 WindowManager；重复调用是安全的。
     */
    fun dispose() {
        val view = attachedView ?: return
        attachedView = null
        try {
            view.disposeComposition()
        } catch (e: Exception) {
            Log.e(TAG, "disposeComposition() 失败：Composition 可能已被系统提前释放", e)
        }
        // 最后把生命周期推到 DESTROYED 并清 ViewModel，避免 ViewModel / 观察者泄漏
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        viewModelStore.clear()
    }

    private companion object {
        /** 日志 tag：`adb logcat -s ComposeOverlayHost`。 */
        const val TAG: String = "ComposeOverlayHost"
    }
}
