package com.mmmikuuu.desklink.mode

/**
 * 弹面板的结果类型（任务 08 第 3 条、FEASIBILITY F-04/F-20）。
 */
enum class PanelMethod {
    /** 主路径：`startActivity` 真的把 `MainActivity` 拉到了前台。 */
    ACTIVITY,

    /** 兜底路径：后台启动被系统拦掉，改发一条全屏 Intent 通知。 */
    FULL_SCREEN_NOTIFICATION,

    /** 两条路都不通（通知权限也没给），只能记错误日志。 */
    FAILED
}

/**
 * [ModeDeviceActions.showPanel] 的返回值。
 *
 * @param method 实际走通的是哪条路径
 * @param detail 失败/降级的中文原因（会写进日志与 Debug 事件）
 */
data class PanelOutcome(
    val method: PanelMethod,
    val detail: String? = null
) {
    /** 用户到底有没有看到「面板入口」：主界面起来了，或者通知发出去了。 */
    val shown: Boolean get() = method != PanelMethod.FAILED
}

/**
 * 状态机需要的**设备动作**（亮屏 / 熄屏 / 弹面板）。
 *
 * 为什么抽成接口：`mode` 层不许依赖 `service`（PLAN.md §3 的分层：`service` → `mode`），
 * 而这三个动作都要 `Context`、`startActivity`、`NotificationManager` 这些 Android 界面能力。
 * 所以：
 * - 接口留在 `mode` 层，[ModeController] 只认接口；
 * - 真正的实现是 `service/AndroidModeActions`（生产）与 JVM 单测里的假实现。
 *
 * 这样 13 行状态表的每一条都能在 JVM 上跑一遍单测，不需要真机、不会有任何窗口弹出。
 */
interface ModeDeviceActions {

    /**
     * 亮屏：`input keyevent 224`（**不是** 26，26 是 toggle，F-06）。
     *
     * @return true 表示命令执行成功；false 时实现方必须已经写好中文错误日志
     */
    suspend fun wakeScreen(): Boolean

    /**
     * 熄屏：`input keyevent 223`（F-06）。
     *
     * @return true 表示命令执行成功
     */
    suspend fun sleepScreen(): Boolean

    /**
     * 回到系统桌面：`input keyevent 3`。
     *
     * 桌面模式冻结完应用之后调用，让用户立刻看到「桌面」而不是停在控制台。
     * 默认实现返回 false（JVM 单测里的假实现不必为它写代码）；生产实现见
     * `service/AndroidModeActions`。
     *
     * @return true 表示命令执行成功
     */
    suspend fun goHome(): Boolean = false

    /**
     * 弹面板：先试启动 `MainActivity`，被系统拦（静默失败 / `ActivityNotFoundException`）
     * 就发一条全屏 Intent 通知兜底（F-04）；`canUseFullScreenIntent()` 为 false 时
     * 给一次性中文引导（F-20）。
     */
    suspend fun showPanel(): PanelOutcome

    /**
     * 显示**内部时钟页**（任务 90JL）：桌搭模式的「前台」不再是第三方翻页时钟，
     * 而是本应用自己的 `ui/ClockActivity`。
     *
     * 为什么放在这个接口里而不是让状态机直接 `startActivity`：
     * `mode` 层不许依赖 `ui` 层（与 [showPanel] 同一条分层理由）。状态机只认接口，
     * 真正碰 Intent 的代码留在 `service/AndroidModeActions`；JVM 单测里换成假实现，
     * 就能断言「桌搭模式到底有没有去启动第三方应用」。
     *
     * 重复调用是安全的：实现方用 `FLAG_ACTIVITY_CLEAR_TOP | SINGLE_TOP`，
     * 已经有一个在跑就把它拉到最上层，绝不开第二个时钟页。
     *
     * @return true 表示已发出启动请求；false 表示硬失败（实现方必须已写好中文日志）
     */
    suspend fun showClock(): Boolean = false

    /**
     * 收掉内部时钟页（离开桌搭时调用）。
     *
     * @param removeTask 任务 90JL8 追加：收掉时钟页之后，这个任务还要不要留？
     *   - `false`（默认）：有别的页面接盘（回主面板时主面板会进同一个任务）→ 只 finish 时钟页；
     *   - `true`：没有接盘页面（进桌面模式 / 断链回面板）→ 连任务一起从最近任务移除，
     *     否则这台 ROM 会留下一个空的 DeskLink 卡片（2026-11-29 真机实测）。
     *
     * 默认空实现：不是每个实现都需要收尾（例如 JVM 单测里的假实现只记录调用）。
     * 生产实现见 `service/AndroidModeActions`，真正收尾在 `ui/ClockActivity.finishIfShowing`。
     */
    suspend fun hideClock(removeTask: Boolean = false): Unit = Unit

    /**
     * 给用户一条「一次性中文引导」（例如全屏通知权限没开）。
     *
     * 只在需要用户动手的系统权限缺失时调用；实现方必须自己保证「一次性」。
     */
    suspend fun showFullScreenIntentGuide(): Unit

    /**
     * 断连回主面板时的一句短提示（90JD3 拍板：模式遮罩取消后，用户需要知道发生了什么）。
     *
     * 默认空实现：JVM 单测与无界面环境不需要 Toast；生产实现见
     * `service/AndroidModeActions`（主线程弹一条短 Toast，不写盘、不阻塞）。
     */
    suspend fun showDisconnectedHint(): Unit = Unit
}

/**
 * 生产环境用不到 `Context` 的场景（单测 / 预览）可以传这个空实现，
 * 让状态机在没有 Android 环境时也能编译运行。
 */
object NoOpModeDeviceActions : ModeDeviceActions {
    override suspend fun wakeScreen(): Boolean = false
    override suspend fun sleepScreen(): Boolean = false
    override suspend fun showPanel(): PanelOutcome =
        PanelOutcome(PanelMethod.FAILED, "当前环境没有 Android 界面能力")

    override suspend fun showFullScreenIntentGuide(): Unit = Unit
}