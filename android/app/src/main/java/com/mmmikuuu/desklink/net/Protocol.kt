package com.mmmikuuu.desklink.net

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * 通信协议的唯一常量表（`PLAN.md` §6.1 消息帧、§6.2 鉴权、§6.3 计时语义）。
 *
 * 规矩只有一条：**所有时间与协议字符串都从这里取**。
 * 别处再写 `3000L`、`"ping"`、`"Bearer "` 这种字面量就算违约（任务 05 验收里会 grep）。
 *
 * 计时常量目前只被 [WsClient] 与 [StatusPoller] 用到，剩下的（WOL / 冻结 / 悬浮窗 / Debug 浮层）
 * 是给 06、07、10、14 预留的：先把数值锁死在这里，后面那些任务直接引用，避免同一个数字出现两遍。
 */
object Protocol {

    // ------------------------------------------------------------------
    // 路由与鉴权（§6.2）
    // ------------------------------------------------------------------

    /** WebSocket 路由：与 `/status` 共用 8765 端口（FEASIBILITY F-01）。 */
    const val WS_PATH: String = "/ws"

    /** HTTP 状态路由：`GET /status`。 */
    const val STATUS_PATH: String = "/status"

    /** 鉴权头名字。 */
    const val AUTH_HEADER: String = "Authorization"

    /** 鉴权头前缀，后面直接拼 token（token 为空时也要发空 Bearer，§6.2）。 */
    const val AUTH_HEADER_PREFIX: String = "Bearer "

    // ------------------------------------------------------------------
    // 帧格式（§6.1）：{ "type": "...", "ts": 1699999999999, "data": { } }
    // ------------------------------------------------------------------

    /** 信封字段名。帧格式不许自己发挥，三个字段名只在这里出现。 */
    object Field {
        const val TYPE: String = "type"
        const val TS: String = "ts"
        const val DATA: String = "data"

        /** `/status` 的响应体是平铺的 `{"state":"on","agentVersion":"1.0"}`，不在 data 里。 */
        const val STATE: String = "state"
        const val AGENT_VERSION: String = "agentVersion"
        const val PC_NAME: String = "pcName"
    }

    /** 消息类型（§6.1 表）。 */
    object Msg {
        // 电脑 → 手机
        const val HELLO: String = "hello"
        const val POWER: String = "power"
        const val PONG: String = "pong"
        const val PERF: String = "perf"

        // 手机 → 电脑
        const val PING: String = "ping"
        const val REQUEST_STATUS: String = "requestStatus"
        const val DEBUG: String = "debug"
    }

    /** 协议里的取值。 */
    object Value {
        const val ON: String = "on"
        const val OFF: String = "off"
    }

    /**
     * 单帧上限 64KB；超过电脑端直接断开（§6.1）。
     *
     * 手机端不主动发大帧，这里保留常量是为了让「协议上限」有唯一出处，
     * 排查「为什么一发大包就掉线」时能直接指回这一行。
     */
    const val MAX_FRAME_BYTES: Int = 64 * 1024

    // ------------------------------------------------------------------
    // 计时语义（§6.3）—— 数值全部来自 PLAN，改这里之前先改文档
    // ------------------------------------------------------------------

    /** 手机端每 3 秒发一次协议 `ping`（保活 + 判活依据，FEASIBILITY F-03）。 */
    val WS_PING_INTERVAL: Duration = 3.seconds

    /** 8 秒内没有任何**入站**帧就判离线；自己发出去多少帧都不算活跃。 */
    val WS_DEAD_AFTER: Duration = 8.seconds

    /** 电脑端 aiohttp 的 30 秒空闲关闭，只是兜底；手机端 3 秒 ping 会让它永远不触发。 */
    val WS_HEARTBEAT_PC: Duration = 30.seconds

    /** 重连退避：1s → 2s → 5s → 10s 封顶，无限重试。 */
    val RECONNECT_BACKOFF: List<Duration> = listOf(1.seconds, 2.seconds, 5.seconds, 10.seconds)

    /** §6.3 的 `STATUS_POLL`：每 2 秒打一次 `/status`。 */
    val STATUS_POLL_INTERVAL: Duration = 2.seconds

    /** §6.3 的 `STATUS_POLL`：单次 `/status` 最多等 3 秒。 */
    val STATUS_POLL_TIMEOUT: Duration = 3.seconds

    /** §6.3 的 `WOL_PROBE`：单次端口探测 1500ms 超时（任务 06 使用）。 */
    val WOL_PROBE_TIMEOUT: Duration = 1_500.milliseconds

    /** §6.3 的 `WOL_PROBE`：两次探测之间间隔 2 秒（任务 06 使用）。 */
    val WOL_PROBE_INTERVAL: Duration = 2.seconds

    /** §6.3 的 `WOL_PROBE`：一次唤醒最多等 60 秒（任务 06 使用）。 */
    val WOL_PROBE_TOTAL: Duration = 60.seconds

    /** 亮屏自动拉面板的冷却时间，进程内变量即可（任务 08 使用）。 */
    val SCREEN_ON_COOLDOWN: Duration = 120.seconds

    /**
     * 悬浮控制面板「无操作自动收起」的时间（任务 10 使用；任务书 §11.2 的 10s 超时）。
     *
     * 面板里任何一次点击都会把计时重置成这个值，收起时计时协程整体取消。
     */
    val CONTROL_PANEL_AUTO_HIDE: Duration = 10.seconds

    /** 冻结/解冻命令下发后，等 1000ms 再 `am start`（任务 07 使用）。 */
    val FREEZE_CMD_DELAY: Duration = 1_000.milliseconds

    /** 设置页落盘防抖（任务 12 使用；`SettingsStore` 已经引用它）。 */
    val OVERLAY_DEBOUNCE: Duration = 500.milliseconds

    /** Debug 状态浮层刷新间隔（任务 14 使用）。 */
    val DEBUG_OVERLAY_REFRESH: Duration = 2.seconds

    /**
     * 同类事件合并窗口（任务 08 使用）。
     *
     * `PLAN.md` §6.4 的约束里写的「300ms 内同类事件合并」：同一类事件在窗口内重复到达时，
     * 状态机只处理第一条、后面的直接丢弃并记日志。数值只允许在这里出现。
     */
    val MODE_EVENT_MERGE: Duration = 300.milliseconds

    /**
     * 「启动 MainActivity 弹面板」之后，等多久判定「系统把后台启动拦掉了」（任务 08 使用，F-04）。
     *
     * 后台启动 Activity 被拦时 `startActivity` **不会抛异常**（静默失败），
     * 只能等一小会儿再看主界面有没有真的到前台；等不到就走全屏 Intent 通知兜底。
     */
    val PANEL_LAUNCH_TIMEOUT: Duration = 1_200.milliseconds

    /** 界面「最后活跃 N 秒前」的刷新间隔；纯 UI 计时，不属于 §6.3。 */
    val UI_CLOCK_TICK: Duration = 1.seconds
}
