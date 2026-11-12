package com.mmmikuuu.desklink.debug

/**
 * 调试事件基类。
 *
 * 注意：事件对象只允许在 Debug 开启时由 [DebugBus.emit] 的 lambda 内部构造。
 * Debug 关闭时 emit 直接返回，下面这些 data class 一个都不会被创建。
 */
sealed class DebugEvent(val ts: Long = System.currentTimeMillis()) {

    /**
     * root 命令执行结果。
     */
    data class RootCmd(
        val cmd: String,
        val exit: Int,
        val stdout: String,
        val stderr: String
    ) : DebugEvent()

    /**
     * WebSocket 收到的原始消息。
     */
    data class WsIn(val raw: String) : DebugEvent()

    /**
     * WebSocket 发出的原始消息。
     */
    data class WsOut(val raw: String) : DebugEvent()

    /**
     * 状态机迁移。
     */
    data class StateChange(
        val from: String,
        val to: String,
        val reason: String
    ) : DebugEvent()

    /**
     * 冻结或解冻动作。
     */
    data class FreezeAction(
        val pkg: String,
        val action: String,
        val success: Boolean
    ) : DebugEvent()

    /**
     * 悬浮窗生命周期事件。
     */
    data class OverlayEvent(
        val id: String,
        val event: String
    ) : DebugEvent()

    /**
     * 通用错误。
     */
    data class Error(
        val tag: String,
        val msg: String
    ) : DebugEvent()
}
