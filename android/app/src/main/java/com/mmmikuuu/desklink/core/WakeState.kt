package com.mmmikuuu.desklink.core

/**
 * 「开机」按钮的七种状态（任务 06 第 4 条）。
 *
 * 界面只读这个状态：按钮是否可点、状态文字写什么、要不要出「重试」，全部由它决定，
 * 界面自己不做任何判断、不碰网络。
 */
sealed interface WakeState {

    /** 还没点过（或换了一台电脑重新填了配置）。 */
    data object Idle : WakeState

    /** 正在发唤醒包。通常只闪一下，属于过渡态。 */
    data object Sending : WakeState

    /**
     * 包已经发出去，正在等电脑就绪。
     *
     * @param attempt 第几次探测，从 1 开始；界面显示「（第 N 次探测）」
     */
    data class Waiting(val attempt: Int) : WakeState

    /**
     * 成功：电脑的 `host:readyPort` 已经能连上（或 Debug 跳过了检查）。
     *
     * @param skipped 是否是 Debug 的 `skipWolProbe` 直接判定的成功（没发包、没探测）
     */
    data class Ready(val skipped: Boolean) : WakeState

    /** 60 秒内一直连不上就绪端口；界面显示「唤醒超时，请检查 WOL 设置」并给「重试」。 */
    data object Timeout : WakeState

    /** 用户主动取消了等待（不是失败，电脑可能正在启动）。 */
    data object Cancelled : WakeState

    /**
     * 没发出去：MAC / 广播地址 / 端口不合法，或配置没填全。
     *
     * @param reason 中文原因，直接显示给用户
     */
    data class Failed(val reason: String) : WakeState

    /**
     * 「开机」按钮现在能不能点。
     *
     * 等待期间必须是 `false`：避免连点发出一堆包（任务 06 第 4 条）。
     * 「重试」是另一个按钮，只在 [Timeout] 时出现。
     */
    val canClickWake: Boolean
        get() = this !is Sending && this !is Waiting
}
