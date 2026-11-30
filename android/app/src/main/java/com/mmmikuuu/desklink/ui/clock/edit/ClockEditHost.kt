package com.mmmikuuu.desklink.ui.clock.edit

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.mmmikuuu.desklink.R
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockPreset
import com.mmmikuuu.desklink.data.ClockTemplates
import com.mmmikuuu.desklink.data.ClockVariantNames
import com.mmmikuuu.desklink.ui.clock.edit.ClockModulePool.addingModule
import com.mmmikuuu.desklink.ui.clock.edit.ClockModulePool.removingModule
import com.mmmikuuu.desklink.ui.clock.ClockLogic
import com.mmmikuuu.desklink.ui.clock.ClockTick
import com.mmmikuuu.desklink.ui.clock.DriftOffset
import com.mmmikuuu.desklink.ui.clock.modules.ClockBoard
import com.mmmikuuu.desklink.ui.clock.modules.ClockLayoutMath
import kotlinx.coroutines.delay

/*
 * 编辑模式的"总装"（任务 90JL4 创建；任务 90JL4A 补齐缩放 / 显隐 / 预设 / 模板 / 自动退出）。
 *
 * 职责六件：
 * 1. 管住「查看 / 编辑」这一个状态；
 * 2. 查看态：只交给 ClockBoard + 一个「长按进入编辑」监听层；
 * 3. 编辑态：ClockBoard 换成**草稿布局**（拖动 / 缩放实时跟手），
 *    上面盖编辑层（细边框 / 遮罩 / 手势热区 / 显隐方块）+ 顶部提示条；
 * 4. 预设面板：套用内置预设（90JL9 起只剩默认定稿）+ 另存为模板 + 删除模板；
 * 5. **30 秒无操作自动退出且不保存**（恢复进入前快照）；
 * 6. 保存 / 取消 / 系统返回键三者的语义（保存 = 交草稿，取消 = 还原快照）。
 *
 * 三条不许做的事（对应任务卡）：
 * - **不动 ClockBoard.kt**：本层只是把"另一份布局数据"递进去，渲染逻辑一行没改；
 * - **查看态不注册拖动**：查看态只有 ClockEditEntryLayer 里那一个长按监听，
 *   editTargets(false) 恒为空 → 编辑层不进入组合 → 拖动热区不存在；
 * - **不做碰撞检测**：拖动过程中模块之间没有任何相互约束，重叠是允许的。
 */

/** 自动退出计时器的轮询间隔：0.5 秒（只用一个常量，别处不许写字面量）。 */
private const val AUTO_EXIT_POLL_MS: Long = 500L

/**
 * 时钟页 + 编辑模式。
 *
 * @param layout 配置里存的布局（null = 默认布局，老配置走这条）
 * @param templates 用户另存出来的模板（[com.mmmikuuu.desklink.data.AppSettings.clockTemplates]）
 * @param tick 当前时间
 * @param status 连接状态行
 * @param reduceMotion 「减少动效」开关
 * @param dimAlpha 夜间降亮系数
 * @param drift 防烧屏漂移
 * @param backdrop 是否铺底纹
 * @param onSaveLayout 保存时回调：调用方负责走 SettingsStore.submit() 写整份布局
 * @param onSaveTemplates 模板增删时回调：同样走 SettingsStore.submit()（保存唯一出口）
 */
@Composable
internal fun ClockEditHost(
    layout: ClockLayout?,
    templates: List<ClockPreset>,
    tick: ClockTick,
    status: ClockLogic.StatusLine,
    reduceMotion: Boolean,
    dimAlpha: Float,
    drift: DriftOffset,
    backdrop: Boolean,
    onSaveLayout: (ClockLayout) -> Unit,
    onSaveTemplates: (List<ClockPreset>) -> Unit,
    modifier: Modifier = Modifier
) {
    // 编辑会话：null = 查看态。整个编辑态的全部数据都在这里，
    // 不散落在多个 remember 里（否则"取消还原"要一个个复位，必然漏一个）。
    var session by remember { mutableStateOf<ClockEditSession?>(null) }

    // 保存之后、写盘生效之前的那一小段（SettingsStore.submit 有 500ms 防抖）。
    // 这段窗口里界面仍显示刚保存的位置，否则会"跳回旧位置再跳回来"，看起来像没存上。
    var pendingSaved by remember { mutableStateOf<ClockLayout?>(null) }

    // Toast 需要 Context（"已套用 X，可继续手动调整"这类提示）
    val context = LocalContext.current

    // 预设面板是否打开（只在编辑态有意义）
    var presetOpen by remember { mutableStateOf(false) }

    // 90JL9A：样式面板正在编辑哪个模块（null = 面板没开）。
    //
    // 存 **id 而不是 ClockModule**：模块每帧都在被草稿替换，存快照会显示旧值；
    // 面板每次重组都拿 id 去草稿里现取，所以「换完变体面板上高亮立刻跟着走」。
    // 空 id 也不合法（协议里 id 一定非空），所以 String? 刚好够用，不需要再包一层。
    var styleTargetId by remember { mutableStateOf<String?>(null) }

    // 90JL9A（2026-11-30 使用者拍板）：当前**选中**的模块 id（null = 没选中）。
    //
    // 「选中」只有两个作用：① 给模块画一圈加粗 accent 外框；② 在那个模块旁边显示
    // 「样式」小按钮。所以它在结构上就是「进编辑态时什么都没选、点一下才出现入口」。
    // 退出编辑态时它跟着 Composable 一起消失，不需要在别处复位。
    var selectedId by remember { mutableStateOf<String?>(null) }

    // 90JL10：模块池面板是否打开（只在编辑态有意义）。
    //
    // 与 [presetOpen] 平级：它是"往草稿里加一个模块"的入口，
    // 面板本身不持有任何编辑数据（点一行就调 ClockModulePool.addingModule 改草稿）。
    var poolOpen by remember { mutableStateOf(false) }

    // 「任何交互都重置计时」的唯一依据：上一次交互的开机毫秒（SystemClock.elapsedRealtime）。
    //
    // 为什么用时间戳而不是「计数器 + LaunchedEffect(key=计数器)」：拖动是**每帧**都在回调的，
    // 用计数器会让计时协程一秒重启六十次（能跑，但纯属浪费）。时间戳只写状态、
    // 不重启协程；下面那个 while 循环每次醒来重新读一次它，自然就是「交互 → 重新数 30 秒」。
    var lastInteractionAt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    // 90JL6：拖动时"原位置"的虚影（id → 按下那一刻的像素矩形）。
    //
    // 为什么要在编辑层之上再放一份矩形：模块自己每帧都在动，没有另一个参照物就
    // 分不清"我把它挪了多远"（1/32 网格下一横格只有 91px，很容易挪过头而不自知）。
    // Map 为空 = 没在拖，所以静止编辑态与查看态都不会多画任何东西。
    var dragOrigins by remember { mutableStateOf<Map<String, Rect>>(emptyMap()) }

    // 90JL6：正在拖把手缩放的模块 id（null = 没在缩）。
    // 只用来给网格画十字准星 —— 缩放时用户同样需要看到「现在对齐到哪一格」。
    var resizingId by remember { mutableStateOf<String?>(null) }

    // 90JL5：拖右下角把手时，按下那一刻的**模块快照**（框 + 字号都在里面）。
    //
    // 为什么要快照而不是逐帧累加：累加会把每帧的舍入误差、以及被 0.5/3.0 钳制掉的部分
    // 一起滚进结果里，表现就是"拖到边界再往回拖，前半段没反应"。
    // 每帧都从这份快照重算，越界后回拖立刻有响应。
    var handleStartModule by remember { mutableStateOf<ClockModule?>(null) }

    // 模板的本地镜像：另存 / 删除之后立刻反映到面板上，不等 500ms 防抖 + 落盘回来。
    var localTemplates by remember { mutableStateOf(templates) }
    // 配置真的变了（落盘生效）就同步一次，避免本地镜像与磁盘长期不一致。
    LaunchedEffect(templates) { localTemplates = templates }

    // 配置里存的布局一变（写盘生效了），pending 就可以丢掉。
    LaunchedEffect(layout) {
        if (pendingSaved != null) pendingSaved = null
    }

    val editing = session != null
    // 这一帧真正用来画的那份布局：编辑中 = 草稿；刚保存 = 待落盘的那份；否则 = 配置
    val shown: ClockLayout? = session?.draft ?: pendingSaved ?: layout

    // 任何交互都调它：记下这一刻 = 重新数 30 秒（拖动、缩放、点显隐、开面板、套预设…）
    val touch: () -> Unit = { lastInteractionAt = SystemClock.elapsedRealtime() }

    // 30 秒无操作自动退出：**不保存**（session = null 就是丢弃草稿、回到快照，
    // 于是界面自动显示进入编辑前的那一份 —— 这正是任务卡要的「到点退出且不保存」）。
    //
    // 只以 editing 为 key：进编辑态起一次，退出编辑态自动取消；
    // 循环里每次醒来都重新看「距上次交互过了多久」，所以交互会把倒计时推后。
    LaunchedEffect(editing) {
        if (!editing) return@LaunchedEffect
        while (true) {
            val now = SystemClock.elapsedRealtime()
            if (ClockEditLogic.shouldAutoExit(lastInteractionAt, now)) {
                session = null
                pendingSaved = null
                presetOpen = false
                poolOpen = false
                styleTargetId = null
                selectedId = null
                break
            }
            // 最多睡 POLL_MS 就醒一次：这样中途发生的交互能立刻被看到，
            // 退出时刻相对「最后一次交互」的误差不超过 POLL_MS（30 秒的功能不受影响），
            // 也避免了 remain = 0 时空转。
            delay(
                ClockEditLogic.remainingAutoExitMs(lastInteractionAt, now)
                    .coerceIn(1L, AUTO_EXIT_POLL_MS)
            )
        }
    }

    // 系统返回键 = 取消。只在编辑态拦截 —— 查看态完全不参与返回键（验收 ④）。
    // 预设面板开着时，返回键先关面板（更符合直觉，也避免"一按就把编辑整个丢了"）。
    // 样式面板盖在预设面板之上（它是后开的），所以返回键的收尾顺序也要按这个来：
    // 先关样式面板、再关预设面板、最后才是退出编辑 —— 任何一步都不许「一按就丢编辑」。
    BackHandler(enabled = editing) {
        if (styleTargetId != null) {
            styleTargetId = null
            touch()
        } else if (poolOpen) {
            // 90JL10：模块池面板盖在预设面板之上（它从提示条直接打开），所以先关它
            poolOpen = false
            touch()
        } else if (presetOpen) {
            presetOpen = false
            touch()
        } else {
            session = null
            pendingSaved = null
        }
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
            // 编辑层：只画框 + 收手势 + 画显隐方块。查看态时根本不会走到这里。
            ClockEditOverlay(
                layout = draft,
                editing = true,
                areaWidthPx = areaW,
                areaHeightPx = areaH,
                onDragStart = { id ->
                    // 第一帧位移之前记下"原来在哪"，用作拖动虚影。
                    // 只记一次：之后每帧都拿它当参照，而不是跟着模块一起漂。
                    touch()
                    val m = session?.draft?.modules?.firstOrNull { it.id == id }
                    // 90JL7 追加修复：虚影必须画在**用户看到的那个框**（内容矩形）上。
                    //
                    // 为什么：这里原来用 pixelRectOf（布局框）。布局框是命中区，比内容矩形大一圈
                    // （time 大 186/203/21/49px、date 大 1126px），于是拖动时屏幕上会同时出现
                    // 「实线框（内容矩形）」和「虚线框（布局框）」一大一小两个框 ——
                    // 使用者 2026-11-29 反馈「移动吸附还是有问题，吸附的边框比模块边框大」就是它。
                    dragOrigins = if (m != null) {
                        mapOf(id to ClockEditLogic.contentRectOf(m, areaW, areaH))
                    } else {
                        emptyMap()
                    }
                },
                onDrag = { id, dx, dy ->
                    // 拖动中：实时改草稿（不吸附、不钳制，跟手优先）
                    touch()
                    session = session?.moveBy(id, dx, dy)
                },
                onDragEnd = { id ->
                    // 松手：吸附到网格 + 钳制到 [0, 1-w] / [0, 1-h]
                    touch()
                    session = session?.settle(id)
                    // 松手后就不需要虚影了：那时模块已经落在最终位置
                    dragOrigins = emptyMap()
                },
                onScale = { id, factor ->
                    // 双指：**只乘字号系数**，w / h 不动（硬性要求 2）
                    touch()
                    session = session?.scaleBy(id, factor)
                },
                onScaleEnd = { id ->
                    // 捏合结束：只钳 scale（不吸附坐标 —— 缩一下不该让模块跳一格）
                    touch()
                    session = session?.settleScale(id)
                },
                onToggleVisible = { id ->
                    // 显隐开关：只翻 visible，坐标原样保留（关掉再打开还在原位）
                    touch()
                    session = session?.toggleVisible(id)
                },
                onResizeStart = { id ->
                    // 按下那一刻记下整份模块快照（框 + 字号）。
                    // 为什么不在 Overlay 里用局部变量记：它的 pointerInput 代码块会一直持有
                    // 创建那一刻的 target 快照，值变了也读不到 —— 起点会算错。
                    touch()
                    handleStartModule = session?.draft?.modules?.firstOrNull { it.id == id }
                    resizingId = id
                },
                onResize = { id, dx, dy ->
                    // 90JL5（2026-11-29 修订）：拖右下角把手 = **从右下角把框拉大 / 缩小**，
                    // 字号随框同比变化（使用者反馈「缩放应该随框拖动」）。
                    // 每帧都从按下时的快照重算，不做累加 —— 越界回拖立刻有响应。
                    val start = handleStartModule ?: return@ClockEditOverlay
                    touch()
                    session = session?.resizeTo(
                        id = id,
                        startModule = start,
                        dx = dx,
                        dy = dy,
                        areaWidth = areaW,
                        areaHeight = areaH
                    )
                },
                onResizeEnd = { id ->
                    // 松手收尾：只把 scale 钳一次（settleScale 原本就不吸附坐标）。
                    // **把手缩放不引入吸附**，这一条与双指捏合完全一致。
                    touch()
                    handleStartModule = null
                    resizingId = null
                    session = session?.settleScale(id)
                },
                selectedId = selectedId,
                onSelect = { id ->
                    // 90JL9A：轻点模块 = 选中它；再点同一个 = 取消选中。
                    // 取消选中时顺手把样式面板也关掉 —— 否则会留下一块「对着没人选的模块」的板子。
                    // 注意：这条路径在样式面板开着时走不到（面板是全屏的，点在面板上不会漏到模块），
                    // 所以这里的清理是**防御性**的，不是主流程。
                    touch()
                    val next = if (selectedId == id) null else id
                    selectedId = next
                    if (next == null) styleTargetId = null
                },
                onDelete = { id ->
                    // 90JL10：点了选中模块左上角的删除小叉。
                    //
                    // 三条语义（与拖动 / 缩放 / 换变体完全一致）：
                    // 1. **只改草稿**，快照不动 → 删错了点「取消」仍然整份还原；
                    // 2. 走 ClockModulePool.removeModule 这**唯一**的删除入口，
                    //    "至少留 1 个"的产品规则只在那里判断（本层不复述规则）；
                    // 3. 被拒 / id 不存在时返回的会话就是**原来那个**（不会出现半删状态），
                    //    这时只弹一句中文提示，其余什么都不做。
                    touch()
                    val before = session
                    val removal = before?.removingModule(id) ?: return@ClockEditOverlay
                    session = removal.session
                    when (val result = removal.result) {
                        is ModuleRemoveResult.Removed -> {
                            // 删掉的那个可能正被样式面板 / 选中态指着 —— 清理掉，
                            // 否则会留下一块"对着已经不在的模块"的板子和一圈外框。
                            if (styleTargetId == id) styleTargetId = null
                            if (selectedId == id) selectedId = null
                            Toast.makeText(
                                context,
                                context.getString(
                                    R.string.clock_edit_deleted,
                                    ClockVariantNames.kindName(result.removed.kind)
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        // 硬性要求 3：至少保留 1 个 —— 拒绝并给中文原因，数据一个字没动
                        is ModuleRemoveResult.Rejected -> Toast.makeText(
                            context,
                            context.getString(R.string.clock_edit_delete_last_blocked),
                            Toast.LENGTH_SHORT
                        ).show()
                        // 幂等：模块已经不在草稿里了，什么都不用做（也不提示，避免误解）
                        is ModuleRemoveResult.NotFound -> Unit
                    }
                },
                onOpenStyle = { id ->
                    // 90JL9A：点「样式」小按钮 → 打开变体面板。
                    // 打开面板也算一次交互（30 秒倒计时重新数），否则用户对着面板挑样式时
                    // 会被自动退出打断 —— 那比「不小心多停留 30 秒」难解释得多。
                    touch()
                    selectedId = id
                    styleTargetId = id
                },
                dragOrigins = dragOrigins,
                resizingId = resizingId
            )

            // 提示条最后画，保证它在最上面、不被模块边框压住
            ClockEditHintBar(
                onAdd = {
                    // 90JL10：打开 / 收起模块池面板。
                    // 与预设面板互斥：两块板子都盖在编辑层上，叠在一起会互相挡（而且返回键要按两次），
                    // 所以开其中一个就先关另一个。
                    touch()
                    presetOpen = false
                    poolOpen = !poolOpen
                },
                onPreset = {
                    touch()
                    poolOpen = false
                    presetOpen = !presetOpen
                },
                onSave = {
                    val done = session
                    if (done != null) {
                        val saved = done.save()
                        pendingSaved = saved
                        session = null
                        presetOpen = false
                        poolOpen = false
                        styleTargetId = null
                        selectedId = null
                        onSaveLayout(saved)
                    }
                },
                onCancel = {
                    // 取消 = 当这次编辑没发生过：直接丢掉会话，
                    // 显示的布局自动回到 pendingSaved / 配置里的那一份。
                    // 样式面板里换过的变体也在草稿里，所以这条路径同样把变体还原（验收目标 ④）。
                    session = null
                    pendingSaved = null
                    presetOpen = false
                    poolOpen = false
                    styleTargetId = null
                    selectedId = null
                }
            )

            // 预设面板：盖在编辑层之上（最后绘制 = 最上层）
            if (presetOpen) {
                ClockPresetPanel(
                    templates = localTemplates,
                    onApply = { preset ->
                        touch()
                        // 套进**草稿**（不写盘、不动快照）：套错了点「取消」仍能回去
                        session = session?.let { ClockEditLogic.applyPreset(it, preset) }
                        // 面板留着不关：方便连续试几套（每次套用都弹一次提示）
                        Toast.makeText(
                            context,
                            context.getString(R.string.clock_edit_preset_applied, preset.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onSaveAs = { name ->
                        touch()
                        val current = session ?: return@ClockPresetPanel
                        // 存的是**已归一化的当前草稿**（与保存走同一个出口口径）
                        val created = ClockTemplates.create(name, current.save())
                        localTemplates = ClockTemplates.upsert(localTemplates, created)
                        // 写盘仍然只走 SettingsStore.submit()
                        onSaveTemplates(localTemplates)
                        Toast.makeText(
                            context,
                            context.getString(R.string.clock_edit_template_saved, created.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onDelete = { id ->
                        touch()
                        localTemplates = ClockTemplates.remove(localTemplates, id)
                        onSaveTemplates(localTemplates)
                    },
                    onClose = {
                        touch()
                        presetOpen = false
                    }
                )
            }

            // 90JL10：模块池面板（「+ 添加」→ 这里）。
            //
            // 位置：与预设面板同级、画在它之后（后画的在上）。两者互斥（开关时互相清），
            // 所以实际上永远不会同时出现 —— 这一句只是让"后画的在上"这条规则保持一致。
            //
            // 加的是**草稿**（不写盘、不动快照）：加错了点「取消」仍然整份还原。
            // 加完**不关面板**：方便连着加好几个（与预设 / 样式面板同一手感）。
            if (poolOpen) {
                ClockModulePoolPanel(
                    layout = draft,
                    onPick = { kind ->
                        touch()
                        session = session?.addingModule(kind)
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.clock_edit_pool_added,
                                ClockVariantNames.kindName(kind)
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onClose = {
                        touch()
                        poolOpen = false
                    }
                )
            }

            // 90JL9A：样式面板（盖在预设面板之上 —— 它只能从模块按钮打开，
            // 而那时预设面板本来也关着；这里放在后面只是为了让「后画的在上」这条规则一致）。
            //
            // 选中的模块用 id 现取而不是存快照：换完变体草稿会整份替换，
            // 存下来的旧 ClockModule 会让面板上的高亮停在上一项。
            // 取不到（模块被删 / id 失效）就当面板没开 —— 不崩，也不留一块空板子。
            val styleModule = styleTargetId?.let { id -> draft.modules.firstOrNull { it.id == id } }
            if (styleModule != null) {
                ClockVariantPanel(
                    kind = styleModule.kind,
                    rows = ClockEditLogic.variantRows(styleModule.kind, styleModule.style),
                    onPick = { style ->
                        touch()
                        // **只改 style**：x / y / w / h / scale / visible / z 由 ClockEditLogic.styled
                        // 逐字保留（单测 switchingStyleTouchesNothingButStyle 守着）。
                        // 改的是草稿，所以点「取消」仍然整份还原（验收目标 ④）。
                        session = session?.changeStyle(styleModule.id, style)
                        // 面板**不关**：方便连续试几种（与预设面板同一手感）。
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.clock_edit_variant_applied,
                                ClockVariantNames.displayName(styleModule.kind, style)
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onClose = {
                        touch()
                        styleTargetId = null
                    }
                )
            }
        } else {
            // 查看态：**全局唯一的**手势监听器，只认「按住 800ms」。
            ClockEditEntryLayer(
                onEnterEdit = {
                    // 快照取的必须是"屏幕上正在显示的那一份"（与渲染端同一个入口），
                    // 否则 storedLayout == null 时取消会从默认布局开始，与用户看到的对不上。
                    session = ClockEditSession.begin(ClockLayoutMath.layoutFor(layout))
                    presetOpen = false
                    // 进入编辑的那一刻就算一次交互（30 秒从这一刻开始数）
                    touch()
                    // 操作说明只在进程内弹一次：常驻文字会一直挡着表盘
                    //（使用者 2026-11-29 反馈「编辑模式的提示框遮挡画面」）
                    showEditHintOnce(context)
                }
            )
        }
    }
}
