package com.mmmikuuu.desklink.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.AppSettings
import com.mmmikuuu.desklink.data.SettingsStore
import com.mmmikuuu.desklink.ui.clock.SettingsDraft
import com.mmmikuuu.desklink.mode.ModeController
import com.mmmikuuu.desklink.ui.clock.ClockLogic
import com.mmmikuuu.desklink.ui.clock.ClockScreen
import com.mmmikuuu.desklink.ui.theme.DEFAULT_THEME_MODE
import com.mmmikuuu.desklink.ui.theme.DeskLinkTheme
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * 桌搭模式的**内部时钟页**（任务 90JL）。
 *
 * 为什么要它：以前桌搭模式要 `am start` 第三方翻页时钟 cn.youxiao.flitik，
 * 每次切换都跳一次别人的 App。现在前台由我们自己画：少一次应用跳转，
 * 也不用再依赖那个第三方应用是否还装在手机上。
 *
 * 五条硬约束（改动前先看）：
 * 1. **全屏 + 常亮 + 横竖屏都支持**：方向不再写死 landscape，改为跟随重力
 *    （Manifest 里 screenOrientation="fullSensor"），布局由 [ClockScreen] 按
 *    「宽 > 高」自动切换；常亮用 FLAG_KEEP_SCREEN_ON；系统栏用沉浸式隐藏；
 * 2. **只从 PcStateProvider 读状态**：本页**不做任何网络请求**，也不连 WS；
 * 3. **非桌搭模式一律不出现**：进页面时先看一次模式，进来的过程中模式
 *    一旦不是 DESK 就立刻 finish（见 observeMode）；
 * 4. **风格只走设计系统**：外层包 [DeskLinkTheme]，颜色只取 LocalTokens；
 * 5. **不留后台实例**：桌面模式 / 回主面板时由状态机调 [finishIfShowing] 收掉；
 *    本类只持有自己的弱引用，绝不把自己泄漏出去。
 */
class ClockActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // ① 先确认「现在真的该显示时钟」。
        //    为什么要在这里挡：本页只能由状态机在进桌搭时拉起，但系统（最近任务、
        //    进程重建、别的应用乱发 Intent）也可能把它重建出来。
        //    模式不是 DESK 就立刻关掉，绝不让它出现在桌面模式或主面板上（硬性要求 8）。
        val mode = ModeController.get(this).uiMode
        if (!ClockLogic.shouldStayVisible(mode.displayName)) {
            Log.w(TAG, "时钟页被拉起时模式是 ${mode.displayName}（不是桌搭），立刻关闭")
            finish()
            return
        }

        // ② 常亮：桌搭是「摆在那儿看」的模式，屏幕自己熄掉就失去意义。
        //    放在 onCreate 而不是 onResume：onResume 每次回到前台都会调，
        //    虽然重复 addFlags 无害，但 onPause 清掉之后再回来会有一帧没有 flag。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // ③ 沉浸式：边到边 + 隐藏系统栏（时钟页是纯展示，不需要状态栏与导航条）。
        //    enableEdgeToEdge 必须早于 setContent（铁律 19）。
        enableEdgeToEdge()
        hideSystemBars()

        // ⑤ 页面过渡（任务 90JL8）：进入 220ms「淡入 + 8dp 上滑」、退出 180ms「淡出 + 8dp 下滑」= 进入的倒放。
        //    为什么现在才需要它：本页与主面板已经改成**同一个任务**（Manifest 里去了
        //    taskAffinity 与 excludeFromRecents），系统不再播「App 之间」的任务切换动画，
        //    于是我们自己补一层页面过渡，让「主面板 → 时钟」看起来是同一应用里翻了一页。
        //    reduceMotion=true 时 enter/exit 都是 0ms（目标直达，见 PageTransition.plan）。
        applyEnterTransition()

        // ④b 返回手势（任务 90JL8）：时钟页按返回时没有页面接盘，任务要一起移除，
        //     否则最近任务里会留下一个空的 DeskLink 卡片（真机实测）。
        //     编辑态里 Compose 的 BackHandler 后注册、优先级更高，会先吃掉返回（取消编辑），
        //     所以这里不会抢"退出编辑"的手势。
        onBackPressedDispatcher.addCallback(this) {
            Log.i(TAG, "时钟页按返回：关闭并移除任务（没有下一个页面接盘）")
            finishAndRemoveTask()
        }

        // ④ 只读模式：模式一变（进桌面 / 回主面板 / 断链自动冻结）就自己退场，
        //    这是「时钟页不许留在后台」的第二道保险（第一道是状态机主动 finish）。
        observeMode()

        setContent {
            // 主题口径与主面板一致：外层包 DeskLinkTheme，颜色只从 LocalTokens 取。
            // 这里用 DEFAULT_THEME_MODE（深色）而不是跟随配置：时钟页的语义是
            // 「深夜桌搭」，浅色底 + 冷白字在夜里反而刺眼（DESIGN.md §一选型理由 2）。
            //
            // 2026-11-27：读一次 appearance.reduceMotion 传给 ClockScreen ——
            // 翻页动画与防烧屏漂移都由它控制（开关打开时一律瞬时到位）。
            val store = remember { SettingsStore.get(applicationContext) }
            LaunchedEffect(store) {
                if (!store.hasLoadedFromDisk) store.load()
            }
            val settings by store.settings.collectAsState()

            // 2026-11-29（修复「存读功能无法正常生效」）：
            // 这里维护一份**同步更新的配置草稿**，所有表盘相关的保存都在草稿上合并后再整份提交。
            //
            // 为什么不能直接用 settings.copy(...)：
            // 1. settings 是 collectAsState 抓到的值，而 submit() 要等落盘成功才更新内存值；
            //    防抖窗口内再提交，拿到的还是旧值。
            // 2. 布局保存与模板保存是两个独立入口，500ms 内先后触发时，
            //    submit 的防抖会把前一次整份丢弃（SUPERSEDED），
            //    后一次又只带了自己那个字段 —— 于是"存了一个、另一个没了"。
            // 用草稿当基准后，每一次提交都带着"到目前为止的全部改动"，被丢哪次都不丢信息。
            var draft by remember { mutableStateOf<AppSettings?>(null) }
            // 磁盘值追上来（草稿与它一致）就丢掉草稿，避免长期持有一份冗余副本
            LaunchedEffect(settings) { draft = SettingsDraft.retain(draft, settings) }
            // 这一帧的"基准配置"：有草稿用草稿，没有就是磁盘上的值
            val base = draft ?: settings

            DeskLinkTheme(mode = DEFAULT_THEME_MODE) {
                // 2026-11-28（任务 90JL3）：时钟页由 ClockLayout 驱动。
                // 这里只负责把「配置里存的布局」递进去，null = 默认布局（老配置走这条）；
                // 越界坐标的钳制在 ClockLayoutMath.layoutFor 里做，本页不判断合法性。
                ClockScreen(
                    reduceMotion = base.appearance.reduceMotion,
                    // 用 base 而不是 settings：刚保存、还没落盘时也要立刻显示新布局，
                    // 否则"存了没生效"的观感就是这一段造成的
                    layout = base.clockLayout,
                    // 底纹开关（设置 → 外观 → 时钟页底纹）；默认开启
                    backdrop = base.appearance.clockBackdrop,
                    // 任务 90JL4：编辑模式点「保存」→ 写整份布局。
                    //
                    // 走 SettingsStore.submit()（设置改动的**唯一出口**），不另开写盘口子：
                    // 防抖、版本检查、迁移、错误日志、saveState 全部照旧生效。
                    // 这里传出去的 layout 已经在 ClockEditSession.save() 里归一化过，
                    // 边界钳制不会漏（90JL3 报告 §七 第 1 条）。
                    onSaveLayout = { edited ->
                        // 在**草稿**上合并（不是 settings 上），再整份提交
                        val next = SettingsDraft.withLayout(base, edited)
                        draft = next
                        store.submit(next)
                    },
                    // 任务 90JL4A：编辑态里的「另存为 / 删除模板」。
                    // 同样走 SettingsStore.submit()（唯一出口），不另开写盘口子。
                    templates = base.clockTemplates,
                    onSaveTemplates = { list ->
                        // 同样在草稿上合并：**不动 clockLayout**，两次保存互不覆盖
                        val next = SettingsDraft.withTemplates(base, list)
                        draft = next
                        store.submit(next)
                    }
                )
            }
        }

        showing = WeakReference(this)
        Log.i(TAG, "内部时钟页已打开（全屏常亮、跟随重力；前台不再启动第三方翻页时钟）")
    }

    /** 订阅状态机的模式；一旦不是 DESK 就 finish（非桌搭模式下不许出现）。 */
    private fun observeMode() {
        val controller = ModeController.get(this)
        lifecycleScope.launch {
            controller.state.collect { state ->
                if (!ClockLogic.shouldStayVisible(state.uiMode.displayName)) {
                    Log.i(TAG, "模式变为 ${state.uiMode.displayName}（不是桌搭）→ 时钟页自动关闭")
                    finish()
                }
            }
        }
    }

    override fun onDestroy() {
        if (showing?.get() === this) showing = null
        Log.i(TAG, "内部时钟页已关闭")
        super.onDestroy()
    }

    /**
     * 隐藏状态栏与导航条（沉浸式）。
     *
     * 用 WindowInsetsControllerCompat 的 BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE：
     * 用户从边缘划一下仍能临时唤出系统栏（不然在某些 ROM 上会「划不出来」）。
     * 系统栏图标明暗跟着深色底走：深色底 → 浅色图标。
     */
    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    // ------------------------------------------------------------------
    // 页面过渡（任务 90JL8）
    // ------------------------------------------------------------------

    /**
     * 本页关闭时补一次 180ms 淡出 + 8dp 下滑（进入动画的倒放）。
     *
     * 为什么要覆写 finish()：时钟页有三种退出方式 —— ① 用户按返回 / 手势返回；
     * ② 状态机进「桌面模式」或「回主面板」时调 [finishIfShowing]；③ 模式不是桌搭时的自保关闭。
     * 三条最终都会走到 finish()，所以把退场转场挂在这里，一处覆盖三条，不会漏。
     *
     * 先调 super.finish() 再设转场：这是 overridePendingTransition 的官方用法
     * （"Call immediately after ... finish()"）；34+ 的 overrideActivityTransition
     * 在 onCreate 里已经登记过关闭方向，这里再设一次是幂等的保险。
     */
    override fun finish() {
        super.finish()
        applyExitTransition()
    }

    /** 进入方向的过渡：本页淡入 + 上滑 8dp（220ms），同时压在下面的页面保持不动。 */
    private fun applyEnterTransition() {
        val plan = PageTransition.plan(reduceMotionNow())
        val enter = if (plan.animated) R.anim.clock_page_enter else R.anim.clock_page_none
        val hold = R.anim.clock_page_none
        applyTransition(opening = true, enterAnim = enter, exitAnim = hold)
        // 34+ 的关闭方向要在「关闭之前」登记好，否则那一刻再设可能已经晚了：
        // 这里顺手把 CLOSE 也登记一次（26–33 不用，它们在 finish() 里现场设）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            applyTransition(
                opening = false,
                enterAnim = hold,
                exitAnim = if (plan.animated) R.anim.clock_page_exit else hold
            )
        }
        Log.i(
            TAG,
            "页面过渡（进入）：淡入 + ${PageTransition.ENTER_OFFSET_DP}dp 上滑 ${plan.enterMs}ms、" +
                "背景保持不动（reduceMotion=${!plan.animated}）"
        )
    }

    /** 退出方向的过渡：本页淡出 + 下滑 8dp（180ms），也就是进入方向（淡入 + 上滑 8dp）的**倒放**。 */
    private fun applyExitTransition() {
        val plan = PageTransition.plan(reduceMotionNow())
        val hold = R.anim.clock_page_none
        val exit = if (plan.animated) R.anim.clock_page_exit else hold
        applyTransition(opening = false, enterAnim = hold, exitAnim = exit)
        Log.i(
            TAG,
            "页面过渡（退出）：淡出 + ${PageTransition.EXIT_OFFSET_DP}dp 下滑 ${plan.exitMs}ms、" +
                "进入的倒放（reduceMotion=${!plan.animated}）"
        )
    }

    /**
     * 把「进入 / 退出」落到系统 API 上。
     *
     * - Android 14（API 34）起：`overridePendingTransition` 被标记为废弃，官方替代是
     *   `overrideActivityTransition`，所以 targetSdk 34 的包在 34+ 上走新 API；
     * - API 26–33：继续用 `overridePendingTransition`（新 API 在那些系统上不存在）。
     *
     * 两条路线上拿到的都是同一对资源 id，时长完全由 `res/anim/` 里的 XML 决定，
     * 而 XML 的时长由 PageTransition 的常量交叉校验（见 ClockPageTransitionTest）。
     *
     * @param opening true = 本页正在打开；false = 本页正在关闭
     * @param enterAnim 进入资源的动画（打开方）
     * @param exitAnim 退场资源的动画（关闭方）
     */
    @Suppress("DEPRECATION")
    private fun applyTransition(opening: Boolean, enterAnim: Int, exitAnim: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val type = if (opening) OVERRIDE_TRANSITION_OPEN else OVERRIDE_TRANSITION_CLOSE
            overrideActivityTransition(type, enterAnim, exitAnim)
        } else {
            overridePendingTransition(enterAnim, exitAnim)
        }
    }

    /**
     * 当前「减少动效」开关。
     *
     * 只读进程内单例的 StateFlow（**不碰磁盘**，不是主线程 IO）：与 FloatingPanelView /
     * TransitionOverlay 读法一致。设置还没从磁盘加载完时拿到的是默认值（false，有动画），
     * 这是唯一一种会「该瞬时却动了」的边界，写进 90JL8 报告的可接受项。
     */
    private fun reduceMotionNow(): Boolean =
        SettingsStore.get(applicationContext).settings.value.appearance.reduceMotion

    companion object {
        /** 日志 tag：`adb logcat -s ClockActivity`。 */
        const val TAG: String = "ClockActivity"

        /**
         * 当前正在显示的时钟页（弱引用）。
         *
         * 为什么用弱引用而不是强引用：状态机是进程级单例，强引用会把一个已经销毁的
         * Activity 留在内存里，既泄漏又会让 [finishIfShowing] 调到僵尸对象。
         */
        @Volatile
        private var showing: WeakReference<ClockActivity>? = null

        /**
         * 「这次关闭之后主面板会接盘」的标记（任务 90JL8，2026-11-29 真机第二次修正）。
         *
         * 为什么需要它：悬浮面板点「回到主面板」时，状态机的 `hideClock()` 可能**先于**
         * 主面板的 `onCreate` 执行（两者都在主线程队列里），等主面板创建时时钟页已经
         * `finish()` 了，`isShowing()` 一定是 false —— 第一次修正就是栽在这个时序上
         * （真机日志里根本没有"从时钟页返回主面板"那一行）。
         * 所以由时钟页在"只 finish、任务留给主面板"的那一刻置位，主面板 onCreate 时取走。
         */
        @Volatile
        private var returnToPanelPending: Boolean = false

        /** 主面板接手时调用一次：取走"这次从时钟页返回"的标记（取走即清空，不会漏给下一次）。 */
        fun consumeReturnToPanelRequest(): Boolean {
            val pending = returnToPanelPending
            returnToPanelPending = false
            return pending
        }

        /**
         * 时钟页此刻是否还在（任务 90JL8 的"回主面板"路径要用）。
         *
         * 为什么需要它：从悬浮面板点「回到主面板」时，主面板会**先**启动、时钟页随后才被状态机
         * `finish()`。主面板在 `onCreate` 里据此判断"这次是从时钟页返回的"，从而把倒放交给
         * 正在关闭的时钟页（主面板自己保持不动），否则主面板的默认进场动画会把时钟的倒放盖住。
         */
        fun isShowing(): Boolean {
            val activity = showing?.get() ?: return false
            return !activity.isFinishing
        }

        /** 拉起时钟页（只能由状态机在「进桌搭」时调用）。 */
        fun start(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, ClockActivity::class.java)
                // NEW_TASK：从 Service 侧启动 Activity 必须有它，否则直接抛异常
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // CLEAR_TOP + SINGLE_TOP：已经有一个在跑就复用它，绝不开第二个时钟页
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            try {
                app.startActivity(intent)
                Log.i(TAG, "已拉起内部时钟页（前台由我们自己画，不再启动第三方翻页时钟）")
            } catch (e: Exception) {
                // 后台启动 Activity 被系统拦掉时**不抛异常**，真被拦是「没出现」；
                // 这里接的是 ActivityNotFoundException 这类硬失败，必须留痕。
                Log.e(TAG, "拉起内部时钟页失败：${e.message}", e)
            }
        }

        /**
         * 关掉正在显示的时钟页（离开桌搭时由状态机调用）。
         *
         * 没有实例时什么都不做（不是错误：从桌面模式直接切主面板时本来就没开过）。
         */
        fun finishIfShowing(removeTask: Boolean = false) {
            val activity = showing?.get()
            if (activity == null) {
                Log.i(TAG, "离开桌搭：当前没有时钟页在显示，无需收尾")
                return
            }
            activity.runOnUiThread {
                if (!activity.isFinishing) {
                    if (removeTask) {
                        // 任务 90JL8（2026-11-29 真机修正）：**没有页面接盘**的路径（进桌面模式 /
                        // 断链回面板）必须连任务一起移除。只 finish() 在这台 ROM 上会留下一个空的
                        // DeskLink 卡片（桌面模式"没隐藏"就是这么来的）。
                        Log.i(TAG, "离开桌搭：关闭内部时钟页并移除任务（没有页面接盘，最近任务不许留空卡片）")
                        activity.finishAndRemoveTask()
                    } else {
                        // 回主面板：主面板正在进同一个任务，绝不能删任务 —— 否则会把刚起来的主面板
                        // 一起拔掉（悬浮面板「回到主面板」实测：先 startActivity 再 hideClock）。
                        // 只结束自己；退场转场在 finish() 的覆写里补（180ms 淡出 + 8dp 下滑）。
                        // 置位给主面板：让它把"倒放"写进这次 OPEN 转场（见 consumeReturnToPanelRequest）。
                        returnToPanelPending = true
                        Log.i(TAG, "离开桌搭：关闭内部时钟页（只 finish 自己，任务留给主面板；已标记倒放交接）")
                        activity.finish()
                    }
                }
            }
        }
    }
}