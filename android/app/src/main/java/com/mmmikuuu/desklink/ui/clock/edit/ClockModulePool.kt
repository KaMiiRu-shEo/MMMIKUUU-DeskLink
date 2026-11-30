package com.mmmikuuu.desklink.ui.clock.edit

import androidx.compose.ui.geometry.Rect
import com.mmmikuuu.desklink.data.ClockLayout
import com.mmmikuuu.desklink.data.ClockModule
import com.mmmikuuu.desklink.data.ClockModuleKind
import com.mmmikuuu.desklink.data.ClockVariant
import com.mmmikuuu.desklink.data.ClockVariants

/*
 * 表盘「模块池」（任务 90JL10）：**只管"列表里有哪些模块"**。
 *
 * 这张卡的范围极窄，写清楚免得后人顺手扩：
 * - 本文件**只做两件事**：① 造一个新模块（[defaultModule]）；② 删一个模块（[removeModule]）；
 * - **不碰渲染**（ui/clock/modules/ 下一个字节都改不得）、**不碰变体分派**
 *   （[ClockVariants] / ClockRenderers 一律只读）、**不碰拖动 / 缩放 / 框贴合**
 *   （那些纯函数在 ClockEditLogic 里，本卡一行都不改）；
 * - 保存仍然只走 SettingsStore.submit()（调用方负责），schemaVersion 不升。
 *
 * 为什么做成纯函数 + 单独文件：
 * 「新增的模块落在哪、id 会不会撞、最后一个能不能删」这三件事全是普通数据运算，
 * 在 JVM 单测里能逐条断言；一旦混进 Composable，就只能靠真机肉眼看，
 * 而 id 撞车这种问题在真机上表现为"拖 A 动 B"，极难现场定位。
 *
 * 三条硬性约定（都能被单测直接验证）：
 * 1. **id 永不重复**：同类多实例用 date / date#2 / date#3 递增后缀
 *    （渲染端按 id 做 key，撞了就会串）；
 * 2. **新模块一定整块落在屏内**：居中放置、尺寸取该 kind 推荐最小尺寸 × [SIZE_MULTIPLIER]，
 *    并再钳一次，保证 0 ≤ x、x + w ≤ 1（"布局框整个在屏内"对这一处仍然成立）；
 * 3. **表盘至少留 1 个模块**：删到只剩一个时**拒绝**并给出原因（[ModuleRemoveBlocked]），
 *    由界面层翻成中文提示；删不存在的 id 是**幂等**的（不报错、不改数据）。
 */

/**
 * 模块池：可添加的 7 种模块 + 造新模块 / 删模块的纯函数。
 *
 * 为什么是 object 而不是一堆顶层函数：与 [ClockEditLogic] 同一口径 ——
 * 常量（[SIZE_MULTIPLIER]、[ID_SEPARATOR]）和它们的使用者放在一起，
 * 改一个数不用满工程找。
 */
internal object ClockModulePool {

    /**
     * 模块池里列出的全部类型（界面按这个顺序画 7 行）。
     *
     * 顺序照抄协议 §一 的模块清单（时间 → 刻度尺 → 秒线 → 日期 → 状态 → 性能 → 标识），
     * 不是枚举声明顺序的随意排列：使用者翻协议文档时能一眼对上号。
     * 显式列出而不是用 values()：让「池子里放哪 7 个」成为一处可读的清单 ——
     * 将来若要隐藏某种模块（例如 perf 没数据前不给加），只需要改这一行，
     * 界面与单测都不用动。
     */
    val kinds: List<ClockModuleKind> = listOf(
        ClockModuleKind.TIME,
        ClockModuleKind.RAIL,
        ClockModuleKind.SECONDS,
        ClockModuleKind.DATE,
        ClockModuleKind.STATUS,
        ClockModuleKind.PERF,
        ClockModuleKind.BRAND
    )

    /**
     * 新模块的尺寸 = 该 kind 推荐最小尺寸 × 1.5（任务卡指定）。
     *
     * 为什么是 1.5 而不是直接给一个固定值：每种模块的推荐最小尺寸差得很远
     * （秒线 0.10 × 0.02，时间 0.34 × 0.24），固定值必然让某一类要么小得画不出、
     * 要么大得盖住半屏。乘 1.5 是"比最小可读尺寸宽裕一半"的口径：
     * 新加进来的模块**一眼能看清内容**，同时又不会把已有布局挤乱（它只是叠上去，不做碰撞）。
     */
    const val SIZE_MULTIPLIER: Float = 1.5f

    /**
     * 同类多实例的 id 后缀分隔符：date → date#2。
     *
     * 用 # 而不是下划线：# 在 JSON key、日志、界面里都很显眼，
     * 一眼能看出"这是第二个日期"，也不会与 kind id 本身（全是小写英文字母）混淆。
     */
    const val ID_SEPARATOR: String = "#"

    /**
     * 自动递增后缀的起点：第一个重复项是 #2（#1 留给无后缀的那个）。
     */
    const val FIRST_SUFFIX: Int = 2

    /**
     * 某种模块的**默认层级**（协议 §2.4「层级默认值」的逐字落地）。
     *
     * brand 10 < perf 20 < rail 25 < time 30 < date 35 < seconds 40 < status 50
     *
     * 新加的模块取它所属 kind 的这一档：于是"加一个日期"会和已有日期处在同一层
     * （同 z 时列表里靠后的压前面的），不会莫名盖住状态点或时间。
     * **不改渲染、不改任何一个已有模块的 z** —— 这里只是给新模块挑一个值。
     */
    fun defaultZOf(kind: ClockModuleKind): Int = when (kind) {
        ClockModuleKind.BRAND -> 10
        ClockModuleKind.PERF -> 20
        ClockModuleKind.RAIL -> 25
        ClockModuleKind.TIME -> 30
        ClockModuleKind.DATE -> 35
        ClockModuleKind.SECONDS -> 40
        ClockModuleKind.STATUS -> 50
    }

    /**
     * 某种模块的**推荐变体**（= 该 kind 的默认变体，取它的 minW / minH 当推荐最小尺寸）。
     *
     * 为什么从变体注册表取而不是在池子里另写一张表：minW / minH 是"这个变体画得出来"
     * 的唯一真相（协议 §四「可读性档位」按它判定 FULL / COMPACT）。另写一份必然漂移，
     * 到时候新模块的尺寸和可读性判定对不上，表现出来就是"新加的模块一进来就被判成极小"。
     */
    fun recommendedVariantOf(kind: ClockModuleKind): ClockVariant = ClockVariants.defaultOf(kind)

    /**
     * 新模块的尺寸（归一化 w / h），已钳进 [ClockModule.MIN_SIZE]–1.0。
     *
     * 两次钳制缺一不可：
     * 1. 乘 1.5 之后可能大于 1（当前数据里没有，但协议允许改推荐值）；
     * 2. 也要防推荐值本身比 [ClockModule.MIN_SIZE] 还小（同样是为将来兜底）。
     */
    fun sizeOf(kind: ClockModuleKind): Pair<Float, Float> {
        val variant = recommendedVariantOf(kind)
        val w = (variant.minW * SIZE_MULTIPLIER).coerceIn(ClockModule.MIN_SIZE, 1f)
        val h = (variant.minH * SIZE_MULTIPLIER).coerceIn(ClockModule.MIN_SIZE, 1f)
        return w to h
    }

    /**
     * 给某种模块挑一个**当前没被占用**的 id。
     *
     * 规则（单测 addingThreeDatesGivesUniqueIds 守着）：
     * - kind.id 没被占用 → 就用它（date）；
     * - 否则从 [FIRST_SUFFIX] 起逐个试 date#2、date#3 …，取第一个空的。
     *
     * 为什么不是"数量 + 1"（例如已有 3 个就取 #4）：删掉中间那个之后，
     * 数量 + 1 会撞上还活着的那个 id。这里只认"有没有人用"，所以删了再加也永远不撞。
     *
     * @param kind 要加的模块类型
     * @param existing 现有模块（顺序无关，只看 id 集合）
     */
    fun uniqueId(kind: ClockModuleKind, existing: List<ClockModule>): String {
        val used = existing.map { it.id }.toSet()
        val base = kind.id
        if (base !in used) return base
        var n = FIRST_SUFFIX
        while (true) {
            val candidate = base + ID_SEPARATOR + n
            if (candidate !in used) return candidate
            n++
        }
    }

    /**
     * 造一个新模块（任务卡第 1 条）。
     *
     * 字段口径：
     * - [ClockModule.id]：见 [uniqueId]，**保证不与现有任何 id 相同**；
     * - [ClockModule.kind]：入参；
     * - [ClockModule.visible]：true —— 新加的模块必须**立刻看得见**（验收目标 ①）；
     * - x / y：**居中放置**（(1 - w) / 2），所以它一定出现在屏幕正中间、整块在屏内；
     * - w / h：见 [sizeOf]（推荐最小尺寸 × 1.5）；
     * - [ClockModule.scale]：1f（不动别人定好的字号档）；
     * - [ClockModule.z]：见 [defaultZOf]（该 kind 的默认档）；
     * - [ClockModule.style]：该 kind 的**默认变体**短码（用户随后可在样式面板里换）。
     *
     * **不做重叠检测**：协议 §2.4 允许模块重叠（z 决定谁在上），编辑器也不做碰撞
     * （90JL4 明确不做的产品决策）。新模块叠在旧模块上也照常可拖 —— 拖开就行。
     *
     * @param kind 要加的模块类型
     * @param existing 现有模块列表（用来避让 id；不改它）
     */
    fun defaultModule(kind: ClockModuleKind, existing: List<ClockModule>): ClockModule {
        val (w, h) = sizeOf(kind)
        return ClockModule(
            id = uniqueId(kind, existing),
            kind = kind,
            visible = true,
            x = ((1f - w) / 2f).coerceAtLeast(0f),
            y = ((1f - h) / 2f).coerceAtLeast(0f),
            w = w,
            h = h,
            scale = 1f,
            z = defaultZOf(kind),
            style = recommendedVariantOf(kind).style
        )
    }

    /** 当前布局里某种模块有几个（模块池面板上显示"已有 N 个"用）。 */
    fun countOf(layout: ClockLayout, kind: ClockModuleKind): Int =
        layout.modules.count { it.kind == kind }

    /**
     * 从布局里删掉一个模块（任务卡第 1 条）。
     *
     * 三种结果（见 [ModuleRemoveResult]）：
     * 1. [ModuleRemoveResult.Removed]：真的删掉了，layout 是删完之后的那份；
     * 2. [ModuleRemoveResult.Rejected]：**会删成空表盘** → 拒绝，
     *    原因在 [ModuleRemoveBlocked.LAST_MODULE]，layout **原样返回**
     *    （调用方据此保持草稿不变，只弹一句中文提示）；
     * 3. [ModuleRemoveResult.NotFound]：这个 id 不存在 → **幂等**，
     *    layout 原样返回，不抛异常。
     *
     * 为什么"删不存在的 id"不报错：这条路径会从两个地方走到 —— 界面上的小叉
     * （正常不会发生，但草稿可能在两次点击之间被别的操作整份替换）、
     * 以及以后可能出现的批量删除。幂等比抛异常好：不崩、不提示、数据不动。
     *
     * **不做归一化**：删一个模块不该顺手改其它模块的坐标（那是 90JL7 的钳制口径，
     * 只在保存出口和拖动松手时发生）。方向、其它模块字段、列表顺序全部逐字保留。
     *
     * @param layout 当前布局（编辑态是草稿）
     * @param id 要删的模块 id
     */
    fun removeModule(layout: ClockLayout, id: String): ModuleRemoveResult {
        val target = layout.modules.firstOrNull { it.id == id }
            ?: return ModuleRemoveResult.NotFound(layout)
        // 只剩这一个：删完就是空表盘 —— 拒绝（硬性要求：至少 1 个模块）
        if (layout.modules.size <= 1) {
            return ModuleRemoveResult.Rejected(
                layout = layout,
                blocked = ModuleRemoveBlocked.LAST_MODULE
            )
        }
        return ModuleRemoveResult.Removed(
            layout = layout.copy(modules = layout.modules.filterNot { it.id == id }),
            removed = target
        )
    }

    /* ============================================================
     * 界面辅助：删除小叉的位置（纯函数，理由同 ClockEditLogic 里那些位置函数）
     * ========================================================== */

    /** 删除小叉的边长：20dp（与右下角把手、"样式"按钮同高，视觉上成一套）。 */
    const val DELETE_BUTTON_DP: Int = 20

    /** 删除小叉与模块外框 / 其它小控件之间的间隙：4dp（与显隐方块、把手同一值）。 */
    const val DELETE_BUTTON_GAP_DP: Int = 4

    /**
     * 算出**删除小叉**该画在哪（选中模块才有，见 ClockEditOverlay）。
     *
     * 为什么和"样式"按钮分开算而不是共用一张候选表：两个按钮会同时出现在同一个模块上
     * （选中的模块既有"样式"也有"删除"），必须**互不重叠**，而共用一个函数只能给出一个位置。
     * 于是 [avoid] 收"已经被占用的矩形"：调用方把显隐方块、右下角把手、"样式"按钮都传进来，
     * 本函数逐个候选位试过去，取第一个不撞的。
     *
     * 候选位顺序 = 优先级：
     * 1. 内容矩形**左上角**（往外让 4dp）—— 显隐方块在右上、把手在右下、样式按钮默认在右侧，
     *    左上角是唯一"天生"空着的位置，也是删东西最符合直觉的位置；
     * 2. 左侧贴齐上边、左侧贴齐下边、右侧、上方、下方；
     * 3. 最后一个候选是**框内左上角**（实在没地方了也要有入口，宁可轻微重叠）。
     *
     * 所有候选都会先被推回可用区域内（贴边的模块上按钮会被推回来，否则点不中）。
     *
     * @param avoid 已被占用的矩形（显隐方块 / 把手 / 样式按钮）；空列表 = 不避让
     */
    fun deleteButtonRect(
        module: ClockModule,
        areaWidth: Float,
        areaHeight: Float,
        sizePx: Float,
        gapPx: Float,
        avoid: List<Rect> = emptyList()
    ): Rect {
        val box = ClockEditLogic.contentRectOf(module, areaWidth, areaHeight)
        val candidates = listOf(
            Rect(box.left - gapPx - sizePx, box.top - gapPx - sizePx, box.left - gapPx, box.top - gapPx),
            Rect(box.left - gapPx - sizePx, box.top, box.left - gapPx, box.top + sizePx),
            Rect(box.left - gapPx - sizePx, box.bottom - sizePx, box.left - gapPx, box.bottom),
            Rect(box.right + gapPx, box.top, box.right + gapPx + sizePx, box.top + sizePx),
            Rect(box.left, box.top - gapPx - sizePx, box.left + sizePx, box.top - gapPx),
            Rect(box.left, box.bottom + gapPx, box.left + sizePx, box.bottom + gapPx + sizePx),
            Rect(box.right - sizePx, box.bottom + gapPx, box.right, box.bottom + gapPx + sizePx),
            Rect(box.left, box.top, box.left + sizePx, box.top + sizePx)
        )
        val clamped = candidates.map { pushInside(it, areaWidth, areaHeight) }
        // 第一条不与任何已占用矩形相交的就用它
        clamped.firstOrNull { candidate -> avoid.none { candidate.overlaps(it) } }?.let { return it }
        // 全撞：仍然返回第一个 —— 「有入口」比「绝不重叠」更重要
        return clamped.first()
    }

    /** 把一个矩形整体推回可用区域内（尺寸已合法时一定推得回去）。 */
    private fun pushInside(rect: Rect, areaWidth: Float, areaHeight: Float): Rect {
        val left = rect.left.coerceIn(0f, (areaWidth - rect.width).coerceAtLeast(0f))
        val top = rect.top.coerceIn(0f, (areaHeight - rect.height).coerceAtLeast(0f))
        return Rect(left, top, left + rect.width, top + rect.height)
    }

    /* ============================================================
     * 会话层：把上面的纯函数接到 ClockEditSession 上（**不改 ClockEditLogic 一个字**）
     * ========================================================== */

    /**
     * 在草稿末尾**追加**一个新模块（走 copy(draft = …)，
     * 所以保存 / 取消的快照语义自动继承：加完点「取消」仍然整份回到进入编辑那一刻）。
     *
     * 为什么追加到末尾而不是插到同 kind 后面：协议 §2.4「同 z 按 modules 列表顺序，
     * 后面的压前面的」—— 追加保证新模块在自己那一层里是**最上面**的那个，
     * 用户加完立刻能看到它（而不是被同类老模块盖住）。
     */
    fun ClockEditSession.addingModule(kind: ClockModuleKind): ClockEditSession {
        val created = defaultModule(kind, draft.modules)
        return copy(draft = draft.copy(modules = draft.modules + created))
    }

    /**
     * 会话上的"删一个模块"：返回**新的会话** + **结果对象**（含被拒原因）。
     *
     * 被拒 / 找不到时返回会话就是**原来那个会话**（同一个引用），
     * 调用方据此"什么都不做、只弹提示"，不会留下半改状态。
     */
    fun ClockEditSession.removingModule(id: String): SessionRemoval {
        val result = removeModule(draft, id)
        // 被拒 / 找不到：会话原样返回（result.layout 与 draft 逐字相同）
        return SessionRemoval(
            session = if (result is ModuleRemoveResult.Removed) copy(draft = result.layout) else this,
            result = result
        )
    }
}

/**
 * 删模块的结果（任务卡第 1 条要求的"拒绝并返回原因"）。
 *
 * 做成 sealed interface 而不是"两个布尔值"：界面层用 when 分派，编译器会盯着
 * "以后加了新结果忘处理"这件事；返回原因也只有一个位置（[Rejected.blocked]），
 * 不会出现"提示文案和实际行为对不上"。
 */
internal sealed interface ModuleRemoveResult {

    /** 这次调用**之后**的布局（被拒 / 找不到时与入参逐字相同）。 */
    val layout: ClockLayout

    /** 被删掉的那个模块；没删（被拒 / 找不到）时为 null。 */
    val removed: ClockModule?

    /** 真的删掉了一个模块。 */
    data class Removed(
        override val layout: ClockLayout,
        override val removed: ClockModule
    ) : ModuleRemoveResult

    /** 拒绝删除（会违反"至少 1 个模块"这条硬性要求）。 */
    data class Rejected(
        override val layout: ClockLayout,
        val blocked: ModuleRemoveBlocked
    ) : ModuleRemoveResult {
        override val removed: ClockModule? get() = null
    }

    /** 这个 id 不在布局里 —— 幂等：不报错、不改数据。 */
    data class NotFound(
        override val layout: ClockLayout
    ) : ModuleRemoveResult {
        override val removed: ClockModule? get() = null
    }
}

/**
 * 删除被拒绝的**原因**（界面层据此翻成 strings.xml 里的中文句子）。
 *
 * 现在只有一种，但**仍然做成枚举**：原因属于"产品规则"，不是错误码 ——
 * 将来若出现"删了之后某层会空"之类的第二条规则，只加一项，界面层补一句文案即可。
 */
internal enum class ModuleRemoveBlocked {

    /**
     * 这是表盘上最后一个模块。
     *
     * 为什么必须拦：空表盘 = 一块什么都没有的屏幕，用户只会以为"应用坏了"，
     * 而且编辑态连一个可点中的模块都没有 —— 长按进入编辑后无从操作，
     * 等于把自己锁在死界面上（任务卡硬性要求 3）。
     */
    LAST_MODULE
}

/**
 * 一次"删模块"的返回值：新会话 + 结果。
 *
 * 把两者绑在一起（而不是让调用方先问结果、再自己拼会话）：调用点只有一处，
 * 但"被拒时必须是原会话"这条容易写错 —— 绑一起就写不错了。
 */
internal data class SessionRemoval(
    val session: ClockEditSession,
    val result: ModuleRemoveResult
)
