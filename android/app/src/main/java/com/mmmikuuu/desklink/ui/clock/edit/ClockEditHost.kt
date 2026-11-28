package com.mmmikuuu.desklink.ui.clock.edit

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.ui.clock.ClockLogic
import com.mmmikuuu.desklink.ui.clock.ClockTick
import com.mmmikuuu.desklink.ui.clock.DriftOffset
import com.mmmikuuu.desklink.ui.clock.modules.ClockBoard
import com.mmmikuuu.desklink.ui.clock.modules.ClockLayoutMath

/*
 * 编辑模式的"总装"（任务 90JL4 第一半：只做位置）。
 *
 * 职责就四件：
 * 1. 管住「查看 / 编辑」这一个状态（本卡不做 30 秒自动退出，那是 90JL4A）；
 * 2. 查看态：只交给 ClockBoard + 一个「长按进入编辑」监听层；
 * 3. 编辑态：ClockBoard 换成**草稿布局**（拖动实时跟手），
 *    上面盖编辑层（细边框 / 遮罩 / 拖动热区）+ 顶部提示条；
 * 4. 保存 / 取消 / 系统返回键三者的语义（保存 = 交草稿，取消 = 还原快照）。
 *
 * 三条不许做的事（对应任务卡）：
 * - **不动 ClockBoard.kt**：本层只是把"另一份布局数据"递进去，渲染逻辑一行没改；
 * - **查看态不注册拖动**：查看态只有 ClockEditEntryLayer 里那一个长按监听，
 *   editTargets(false) 恒为空 → 编辑层不进入组合 → 拖动热区不存在；
 * - **不做碰撞检测**：拖动过程中模块之间没有任何相互约束，重叠是允许的。
 */

/**
 * 时钟页 + 编辑模式。
 *
 * @param layout 配置里存的布局（null = 默认布局，老配置走这条）
 * @param tick 当前时间
 * @param status 连接状态行
 * @param reduceMotion 「减少动效」开关
 * @param dimAlpha 夜间降亮系数
 * @param drift 防烧屏漂移
 * @param backdrop 是否铺底纹
 * @param onSaveLayout 保存时回调：调用方负责走 SettingsStore.submit() 写整份布局
 */
@Composable
internal fun ClockEditHost(
    layout: ClockLayout?,
    tick: ClockTick,
    status: ClockLogic.StatusLine,
    reduceMotion: Boolean,
    dimAlpha: Float,
    drift: DriftOffset,
    backdrop: Boolean,
    onSaveLayout: (ClockLayout) -> Unit,
    modifier: Modifier = Modifier
) {
    // 编辑会话：null = 查看态。整个编辑态的全部数据都在这里，
    // 不散落在多个 remember 里（否则"取消还原"要一个个复位，必然漏一个）。
    var session by remember { mutableStateOf<ClockEditSession?>(null) }

    // 保存之后、写盘生效之前的那一小段（SettingsStore.submit 有 500ms 防抖）。
    // 这段窗口里界面仍显示刚保存的位置，否则会"跳回旧位置再跳回来"，看起来像没存上。
    var pendingSaved by remember { mutableStateOf<ClockLayout?>(null) }

    // 配置里存的布局一变（写盘生效了），pending 就可以丢掉。
    LaunchedEffect(layout) {
        if (pendingSaved != null) pendingSaved = null
    }

    val editing = session != null
    // 这一帧真正用来画的那份布局：编辑中 = 草稿；刚保存 = 待落盘的那份；否则 = 配置
    val shown: ClockLayout? = session?.draft ?: pendingSaved ?: layout

    // 系统返回键 = 取消。只在编辑态拦截 —— 查看态完全不参与返回键（验收 ④）。
    BackHandler(enabled = editing) {
        session = null
        pendingSaved = null
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        // 可用区域 = 这一层量到的尺寸。ClockBoard 内部量的是同一块区域（都 fillMaxSize），
        // 所以编辑层与渲染端用的是**同一个** W_u / H_u，不会出现"框在这儿、模块在那儿"。
        val areaW = with(density) { maxWidth.toPx() }
        val areaH = with(density) { maxHeight.toPx() }

        // 编辑态**关掉防烧屏漂移**：漂移只作用在 time 模块上（最多 ±12dp），
        // 如果编辑框按布局坐标画、模块却被漂移挪开，用户会看到"框和内容对不上"，
        // 拖起来像有偏差。编辑期间把漂移归零，退出编辑后自动恢复。
        val activeDrift = if (editing) DriftOffset(0.dp, 0.dp) else drift

        ClockBoard(
            storedLayout = shown,
            tick = tick,
            status = status,
            reduceMotion = reduceMotion,
            dimAlpha = dimAlpha,
            driftX = activeDrift.x,
            driftY = activeDrift.y,
            backdropOn = backdrop,
            modifier = Modifier.fillMaxSize()
        )

        val draft = session?.draft
        if (draft != null) {
            // 编辑层：只画框 + 收拖动。查看态时根本不会走到这里。
            ClockEditOverlay(
                layout = draft,
                editing = true,
                areaWidthPx = areaW,
                areaHeightPx = areaH,
                onDrag = { id, dx, dy ->
                    // 拖动中：实时改草稿（不吸附、不钳制，跟手优先）
                    session = session?.moveBy(id, dx, dy)
                },
                onDragEnd = { id ->
                    // 松手：吸附 1/8 网格 + 钳制到 [0, 1-w] / [0, 1-h]
                    session = session?.settle(id)
                }
            )

            // 提示条最后画，保证它在最上面、不被模块边框压住
            ClockEditHintBar(
                onSave = {
                    val done = session
                    if (done != null) {
                        val saved = done.save()
                        pendingSaved = saved
                        session = null
                        onSaveLayout(saved)
                    }
                },
                onCancel = {
                    // 取消 = 当这次编辑没发生过：直接丢掉会话，
                    // 显示的布局自动回到 pendingSaved / 配置里的那一份。
                    session = null
                    pendingSaved = null
                }
            )
        } else {
            // 查看态：**全局唯一的**手势监听器，只认「按住 800ms」。
            ClockEditEntryLayer(
                onEnterEdit = {
                    // 快照取的必须是"屏幕上正在显示的那一份"（与渲染端同一个入口），
                    // 否则 storedLayout == null 时取消会从默认布局开始，与用户看到的对不上。
                    session = ClockEditSession.begin(ClockLayoutMath.layoutFor(layout))
                }
            )
        }
    }
}
