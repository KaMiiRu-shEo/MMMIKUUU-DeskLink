package com.mmmikuuu.desklink.debug

/**
 * Debug 事件总线的「启停开关」（任务 14 的只读页使用）。
 *
 * 背景：总开关属于 AppSettings.debug.enabled，但 DebugBus 是一个没有 Context 的 object，
 * 它自己没法读配置。本任务能改的文件里没有 CoreService / Application，
 * 所以由 DebugActivity 在打开时把总开关同步过来：
 *
 * - 开启：DebugBus.start(...)，容量用任务书 §16.10 的 2000；
 * - 关闭：DebugBus.stop()，队列清空、sink 置空，之后 emit 直接返回（零开销）；
 * - 重复调用是安全的：已经开启时不会重建队列，避免把已有事件冲掉。
 *
 * **边界（如实写进 14-报告）**：
 * 退出 Debug 页后这里不会主动 stop，这样用户可以去操作面板/开关机，再回来查看事件；
 * 如果用户在设置里关掉总开关且不再进入 Debug 页，总线会一直保持开启。
 * 彻底的「关闭即停、全程采集」需要 CoreService / Application 订阅 SettingsStore，
 * 这属于任务 15/16 的文件范围，本任务不越界修改。
 */
object DebugSession {

    /** 只读页最多展示最近 200 条（任务 14 要求），队列本身仍按 2000 容量存。 */
    const val PAGE_LIMIT: Int = 200

    /** 队列容量：与 DebugBus 的默认值一致，避免出现第二个 2000 字面量。 */
    val CAPACITY: Int = DebugBus.DEFAULT_CAPACITY

    /**
     * 按总开关同步总线状态。
     *
     * 只在「从未开启 → 开启」这一刻发一条事件，用来证明总线真的在工作；
     * 重复调用不会重复发，避免每次重组都刷屏。
     */
    fun sync(enabled: Boolean) {
        if (enabled) {
            if (!DebugBus.isEnabled) {
                DebugBus.start(CAPACITY)
                DebugBus.emit { DebugEvent.OverlayEvent("debug", "Debug 事件总线已开启") }
            }
        } else {
            DebugBus.stop()
        }
    }
}
