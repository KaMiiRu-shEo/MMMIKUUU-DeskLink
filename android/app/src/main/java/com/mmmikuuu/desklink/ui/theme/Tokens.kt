package com.mmmikuuu.desklink.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * ============================================================================
 * 全工程唯一的视觉令牌层（任务 18）
 * ============================================================================
 *
 * 规则（v0.7 三个界面组并行改皮肤时必须守）：
 * 1. 颜色、字号、圆角、间距、动效时长的**唯一写死处就是这个文件**。
 *    其它任何文件都只允许引用这里，不许再出现 Color(0x…) 字面量。
 * 2. 语义名不许改名（成功 / 错误 / 警告 / 禁用 / 强调），换方向只换色值。
 * 3. 悬浮面板（跑在 WindowManager 里，没有 Activity 主题）直接读 Tokens，
 *    不经过 MaterialTheme —— 见下面 Panel。
 *
 * 颜色来源：docs/设计/00-视觉样片.html 里方向 A「深夜霓虹」的两块变量，
 * 即 :root[data-dir="a"][data-theme="dark"] 与 :root[data-dir="a"][data-theme="light"]
 * （样本第 104 行起 / 第 158 行起）。色值逐字照抄，没有二次调色；
 * 样本里没单列的「禁用」取 --ink-3（三级文色）。
 *
 * 对比度怎么算：WCAG 2.1 相对亮度，比值 = (L1 + 0.05) / (L2 + 0.05)，
 * L = 0.2126R + 0.7152G + 0.0722B（R/G/B 为线性化后的分量）。
 * 本文件每个颜色后面的数字都是按这个公式**实算**的，没有估；
 * 逐条明细与算式说明见 docs/设计/DESIGN.md 第二节。
 *
 * 阈值：正文（< 18.66sp）≥ 4.5:1，大字（≥ 18.66sp 或 ≥ 14sp 粗体）≥ 3:1。
 */
object Tokens {

    /**
     * 一套主题里用到的全部颜色。
     *
     * 做成接口是为了让 Light / Dark 必须给齐全部字段：
     * 少一个就编译不过，不会出现「深色漏配某个颜色、运行时借用 Material 默认紫」。
     */
    interface Palette {
        /** 底：页面最底层背景。 */
        val page: Color

        /** 面：卡片、面板这类承载内容的平面。 */
        val surface: Color

        /** 次级面：需要和 surface 再拉开一层的面（输入框底、选中行）。 */
        val surfaceAlt: Color

        /** 主文：标题与正文。 */
        val ink: Color

        /** 次文：说明、包名、时间这类辅助信息。 */
        val inkSecondary: Color

        /** 三级文：最弱的一档（10 秒自动收起这类提示）。 */
        val inkTertiary: Color

        /** 强调：选中态、链接式按钮、需要用户注意的读数。 */
        val accent: Color

        /** 强调次色：第二强调，用来区分「另一类动作」（样片里是品红 / 玫红）。 */
        val accentSecondary: Color

        /** 强调填充：按钮整个面被强调色填满时用。 */
        val accentFill: Color

        /** 强调填充上的字色：只配 accentFill 使用，不许拿去配别的底。 */
        val onAccent: Color

        /** 成功：在线、冻结 / 解冻成功。 */
        val success: Color

        /** 警告：需要用户处理但还没出错（未配置地址、未加白名单）。 */
        val warning: Color

        /** 错误：连接失败、冻结失败、校验不通过。 */
        val danger: Color

        /** 禁用：不可点的项、预留项。 */
        val disabled: Color

        /** 成功软底：成功状态的小横幅底。 */
        val successSoft: Color

        /** 警告软底：警告小横幅底。 */
        val warningSoft: Color

        /** 错误软底：错误小横幅底。 */
        val dangerSoft: Color

        /** 描边：1dp 分隔线、卡片边框。装饰用，不单独承担信息。 */
        val line: Color

        /** 强描边：输入框、粗边框这类需要被看见的边界。 */
        val lineStrong: Color

        /** 错误填充上的字色：只配 danger 使用（深色下深字配亮红，浅色下白字配深红）。 */
        val onDanger: Color
    }

    /**
     * 深色主题（默认）：样片方向 A「深夜霓虹」，像一块在暗房里通电的信号板。
     *
     * 每条注释的格式是「用途 · 对底实测对比度 · 对面实测对比度」。
     */
    object Dark : Palette {
        // 底：页面底色 #0B0B10；与面 1.06:1（只做层次，不承担文字对比）
        override val page: Color = Color(0xFF0B0B10)

        // 面：卡片底色 #11131B；对底 1.06:1（同上，靠描边分层）
        override val surface: Color = Color(0xFF11131B)

        // 次级面：选中行 / 输入框底 #171A25；对面 1.07:1
        override val surfaceAlt: Color = Color(0xFF171A25)

        // 主文：标题与正文 #F2F6FA；对底 18.08:1、对面 17.07:1（正文 ≥4.5 ✓）
        override val ink: Color = Color(0xFFF2F6FA)

        // 次文：说明 / 包名 / 时间 #AFB9C9；对底 9.92:1、对面 9.36:1（正文 ≥4.5 ✓）
        override val inkSecondary: Color = Color(0xFFAFB9C9)

        // 三级文：10 秒自动收起这类最弱提示 #8D99AC；对底 6.81:1、对面 6.43:1（正文 ≥4.5 ✓）
        override val inkTertiary: Color = Color(0xFF8D99AC)

        // 强调：链接式按钮 / 选中态 / 读数 #22D3EE；对底 10.86:1、对面 10.26:1（正文 ≥4.5 ✓）
        override val accent: Color = Color(0xFF22D3EE)

        // 强调次色：第二类动作的边界与高亮 #F472B6；对底 7.41:1、对面 7.00:1（正文 ≥4.5 ✓）
        override val accentSecondary: Color = Color(0xFFF472B6)

        // 强调填充：被强调色填满的按钮面 #22D3EE；配 onAccent 时 10.59:1（正文 ≥4.5 ✓）
        override val accentFill: Color = Color(0xFF22D3EE)

        // 强调填充上的字：只配 accentFill #041116；10.59:1（正文 ≥4.5 ✓）
        override val onAccent: Color = Color(0xFF041116)

        // 成功：在线 / 冻结解冻成功 #4ADE80；对底 11.27:1、对面 10.64:1（正文 ≥4.5 ✓）
        override val success: Color = Color(0xFF4ADE80)

        // 警告：未配置地址 / 未加白名单 #FBBF24；对底 11.76:1、对面 11.10:1（正文 ≥4.5 ✓）
        override val warning: Color = Color(0xFFFBBF24)

        // 错误：连接失败 / 校验不通过 #FB7185；对底 7.29:1、对面 6.89:1（正文 ≥4.5 ✓）
        override val danger: Color = Color(0xFFFB7185)

        // 禁用：不可点项 / 预留项 #8D99AC（取 --ink-3）；对底 6.81:1、对面 6.43:1（≥4.5 ✓）
        override val disabled: Color = Color(0xFF8D99AC)

        // 成功软底：成功小横幅底 #10281D；成功色压上去 8.97:1（正文 ≥4.5 ✓）
        override val successSoft: Color = Color(0xFF10281D)

        // 警告软底：警告小横幅底 #2B2110；警告色压上去 9.47:1（正文 ≥4.5 ✓）
        override val warningSoft: Color = Color(0xFF2B2110)

        // 错误软底：错误小横幅底 #2C1218；错误色压上去 6.47:1（正文 ≥4.5 ✓）
        override val dangerSoft: Color = Color(0xFF2C1218)

        // 描边：1dp 分隔线与卡片边框 #2A3241；对底 1.52:1（纯装饰，不承担信息）
        override val line: Color = Color(0xFF2A3241)

        // 强描边：输入框等需要被看见的边界 #4B586D；对底 2.73:1（装饰性边界，未到 3:1，见 DESIGN.md 备注二）
        override val lineStrong: Color = Color(0xFF4B586D)

        // 错误填充上的字：深字配亮红 #0B0B10（取 --bg）；对 danger 7.29:1（正文 ≥4.5 ✓）
        override val onDanger: Color = Color(0xFF0B0B10)
    }

    /**
     * 浅色主题：样片方向 A 的浅色版，把信号板搬到冷白工作台上（不是深色反相）。
     */
    object Light : Palette {
        // 底：页面底色 #EDF1F6；与面 1.08:1（只做层次，不承担文字对比）
        override val page: Color = Color(0xFFEDF1F6)

        // 面：卡片底色 #F8FAFD；对底 1.08:1
        override val surface: Color = Color(0xFFF8FAFD)

        // 次级面：选中行 / 输入框底 #FFFFFF；对面 1.05:1
        override val surfaceAlt: Color = Color(0xFFFFFFFF)

        // 主文：标题与正文 #111827；对底 15.64:1、对面 16.97:1（正文 ≥4.5 ✓）
        override val ink: Color = Color(0xFF111827)

        // 次文：说明 / 包名 / 时间 #475467；对底 6.78:1、对面 7.35:1（正文 ≥4.5 ✓）
        override val inkSecondary: Color = Color(0xFF475467)

        // 三级文：最弱提示 #5F6B7D；对底 4.76:1、对面 5.17:1（正文 ≥4.5 ✓）
        override val inkTertiary: Color = Color(0xFF5F6B7D)

        // 强调：链接式按钮 / 选中态 #0E7490；对底 4.72:1、对面 5.12:1（正文 ≥4.5 ✓）
        override val accent: Color = Color(0xFF0E7490)

        // 强调次色：第二类动作 #BE185D；对底 5.32:1、对面 5.77:1（正文 ≥4.5 ✓）
        override val accentSecondary: Color = Color(0xFFBE185D)

        // 强调填充：被强调色填满的按钮面 #22D3EE；配 onAccent 时 9.07:1（正文 ≥4.5 ✓）
        override val accentFill: Color = Color(0xFF22D3EE)

        // 强调填充上的字：只配 accentFill #06232A；9.07:1（正文 ≥4.5 ✓）
        override val onAccent: Color = Color(0xFF06232A)

        // 成功：在线 / 冻结解冻成功 #15803D；对底 4.42:1（**低于正文 4.5**，只许做大字或落在面上：对面 4.80:1 ✓）
        override val success: Color = Color(0xFF15803D)

        // 警告：未配置地址 / 未加白名单 #92400E；对底 6.25:1、对面 6.78:1（正文 ≥4.5 ✓）
        override val warning: Color = Color(0xFF92400E)

        // 错误：连接失败 / 校验不通过 #B42318；对底 5.80:1、对面 6.29:1（正文 ≥4.5 ✓）
        override val danger: Color = Color(0xFFB42318)

        // 禁用：不可点项 / 预留项 #5F6B7D（取 --ink-3）；对底 4.76:1、对面 5.17:1（≥4.5 ✓）
        override val disabled: Color = Color(0xFF5F6B7D)

        // 成功软底：成功小横幅底 #DCFCE7；成功色压上去 4.57:1（正文 ≥4.5 ✓）
        override val successSoft: Color = Color(0xFFDCFCE7)

        // 警告软底：警告小横幅底 #FEF3C7；警告色压上去 6.37:1（正文 ≥4.5 ✓）
        override val warningSoft: Color = Color(0xFFFEF3C7)

        // 错误软底：错误小横幅底 #FEE4E2；错误色压上去 5.45:1（正文 ≥4.5 ✓）
        override val dangerSoft: Color = Color(0xFFFEE4E2)

        // 描边：1dp 分隔线与卡片边框 #C8D1DE；对底 1.36:1（纯装饰，不承担信息）
        override val line: Color = Color(0xFFC8D1DE)

        // 强描边：输入框等需要被看见的边界 #8A97A9；对底 2.61:1（装饰性边界，未到 3:1，见 DESIGN.md 备注二）
        override val lineStrong: Color = Color(0xFF8A97A9)

        // 错误填充上的字：白字配深红 #FFFFFF（取 --surface-2）；对 danger 6.57:1（正文 ≥4.5 ✓）
        override val onDanger: Color = Color(0xFFFFFFFF)
    }

    /**
     * 面板专用色：悬浮面板与主面板里的控制台卡片**恒用深色**，不随主题反相。
     *
     * 为什么单独放一层、不放进 Light / Dark：
     * 悬浮面板跑在 WindowManager 里，底下是什么桌面内容不可控；它一直是一块深色信号板，
     * 主面板里那块控制台卡片与它共用同一份内容（ui/panel/ControlContent.kt），
     * 所以两边必须同色，否则同一份内容会出现两套观感。
     */
    object Panel {
        /**
         * 面板的不透明底：主面板里给 ControlContent 垫的那一层。
         *
         * 取样本 --panel-bg（深色侧 #0E1119）。ControlContent 自己画的是 75% 不透明的那层，
         * 放在浅色页面上会透成灰，所以主面板先垫一层同色的实底。
         */
        val opaqueBackground: Color = Color(0xFF0E1119)

        /**
         * 面板的半透明底：悬浮面板用 #C00E1119。
         *
         * alpha = 0.75，与样本 --panel-bg 同色相；不透明度上限见 FEASIBILITY.md F-05
         * （系统对遮挡触摸的上限是 0.8，任务书口径 ≤0.75，这里取 0.75 留余量）。
         * 实测：垫在纯白页面上时主文 7.81:1、次文 4.28:1、三级文 2.94:1；
         * 垫在近黑页面上时主文 17.52:1、次文 9.61:1、三级文 6.60:1。
         * 半透明窗口的对比度随桌面内容变化，这是它固有的代价，细则见 DESIGN.md 备注二。
         */
        val overlayBackground: Color = Color(0xC00E1119)

        // 「开机」按钮底 #1F7A4D，沿用 v0.6 旧值；按钮字色主文压上去 4.90:1（正文 ≥4.5 ✓）
        val wakeButton: Color = Color(0xFF1F7A4D)

        // 「进入桌面 / 桌搭」按钮底 #2B5C8A，沿用 v0.6 旧值；按钮字色主文压上去 6.44:1（正文 ≥4.5 ✓）
        val modeButton: Color = Color(0xFF2B5C8A)
    }

    /**
     * 参考线：对齐辅助线专用色 #FF4D4F。
     *
     * 语义是「辅助线」，**不是错误色**：它只用于 AlignGuideCanvas 画的吸附参考线，
     * 与 danger（连接失败 / 校验不通过）无关，所以不复用 danger。
     * 参考线画在悬浮窗里，没有 Activity 主题，固定一套，不随深 / 浅主题变化。
     */
    val guide: Color = Color(0xFFFF4D4F)

    /**
     * v0.6 遗留状态色：Debug / 日志 / 设置 / 过渡页在任务 20 清理时，
     * 找不到与 20 个语义令牌**逐字节相等**的项。
     *
     * 2026-11-15 由使用者拍板「逐个定名」：这些值原样搬进令牌层，调用点不再写十六进制，
     * 因此外观与 v0.6 完全一致。它们不是新设计色，v0.7 换皮时如果要并回 success / accent /
     * inkSecondary 等语义，只改这里，不要在界面文件里另写色值。
     */
    object Legacy {
        // Debug 关闭提示的浅红底 #FFF3F2（不是 dangerSoft #FEE4E2，不能混用）
        val errorBanner: Color = Color(0xFFFFF3F2)

        // Debug 在线状态 / WS 入站事件的绿 #067647（不是 success #15803D）
        val online: Color = Color(0xFF067647)

        // Debug 状态变更事件的紫 #6941C6（没有对应语义色）
        val stateChange: Color = Color(0xFF6941C6)

        // Debug WS 出站 / 日志「信息」级的蓝 #175CD3（不是 accent #0E7490）
        val info: Color = Color(0xFF175CD3)

        // Debug root 命令的深灰 #344054（不是 inkSecondary #475467）
        val command: Color = Color(0xFF344054)

        // Debug 悬浮事件的青蓝 #026AA2（没有对应语义色）
        val overlayEvent: Color = Color(0xFF026AA2)

        // 日志 / 设置页成功提示的深绿 #166534（不是 success #15803D）
        val successText: Color = Color(0xFF166534)

        // 过渡页副标题 / 图片加载失败说明的 80% 白 #CCFFFFFF
        val overlayText: Color = Color(0xCCFFFFFF)

        // 过渡页文字阴影的 70% 黑 #B3000000
        val textShadow: Color = Color(0xB3000000)

        // 过渡页失败态次按钮的 60% 黑 #99000000
        val secondaryButton: Color = Color(0x99000000)

        // 过渡页默认纯黑底 #FF000000
        val defaultBackground: Color = Color(0xFF000000)
    }

    /**
     * 字阶：5 级，单位 sp。
     *
     * 行高用倍数（不是固定 sp），换字号时行距自动跟着走：
     * 大字号配 lineHeightTight，正文配 lineHeightNormal，长段说明配 lineHeightRelaxed。
     *
     * 注意：本任务**只定义**，不改任何现有界面的字号（那是任务 19 的事）。
     */
    object Font {
        // 说明级 12sp · 行高 ×1.5：脚注、10 秒提示、标签
        val caption: TextUnit = 12.sp

        // 正文级 14sp · 行高 ×1.5：说明文字、次文
        val body: TextUnit = 14.sp

        // 正文加强 16sp · 行高 ×1.5：主要说明、按钮文字
        val bodyLarge: TextUnit = 16.sp

        // 标题级 20sp · 行高 ×1.25：卡片标题、状态名
        val title: TextUnit = 20.sp

        // 展示级 28sp · 行高 ×1.25：页面主标题
        val display: TextUnit = 28.sp

        /*
         * 任务 90JL 新增（使用者 2026-11-27 拍板）：全屏时钟页专用两档。
         *
         * 为什么必须新增：现有 5 级最大只有 28sp，全屏横屏时钟要「躺在床上也看得清」，
         * 28sp 在横屏上只占不到 1/10 屏高，读起来像标题而不像钟。
         *
         * 两条硬约束（写死在这里，别的页面不许用）：
         * 1. **只给时钟页**（ui/clock/ 目录与 ui/ClockActivity.kt）用；主面板、设置页、
         *    悬浮面板一律不许引用这两档 —— 那会让字阶重新散开，正是任务 18 收口要消灭的。
         * 2. 只加这两档，**不许**再随手加 15sp / 17sp 之类的中间值。
         */

        // 时钟主时间 72sp（等宽数字）：横屏全屏时钟的 HH:mm
        val clockLarge: TextUnit = 72.sp

        // 时钟日期 40sp：日期 + 星期这一行（只在时钟页用）
        val clockMedium: TextUnit = 40.sp
        // 行高倍数 1.3：大字号（标题、展示）—— 与样片标题的 1.35 呼吸感一致
        const val lineHeightTight: Float = 1.3f

        // 行高倍数 1.6：正文与按钮 —— 样片面板块的 1.6~1.7
        const val lineHeightNormal: Float = 1.6f

        // 行高倍数 1.8：长段说明（可读性优先）—— 与样片 body 的 1.8 一致
        const val lineHeightRelaxed: Float = 1.8f
    }

    /**
     * 圆角：3 档。
     *
     * 只允许这三档，避免「某张卡片顺手调圆」导致同类组件圆角各不相同。
     * 注意：本任务**不改**现有界面的圆角值，现有 10 / 12 / 14 / 18dp 留到任务 22–24 收口。
     */
    object Radius {
        // 4dp：小标签、小按钮
        val sm: Dp = 4.dp

        // 8dp：输入框、行内小块
        val md: Dp = 8.dp

        // 16dp：卡片、面板
        val lg: Dp = 16.dp
    }

    /**
     * 间距：只用 4 的倍数。
     *
     * 任何新写的 padding / spacedBy / size 都从这里取，禁止 5、7、10、14 这类随手值。
     */
    object Space {
        // 4dp：图标与文字的缝
        val xs: Dp = 4.dp

        // 8dp：同一组内的行距
        val sm: Dp = 8.dp

        // 12dp：组内块间距
        val md: Dp = 12.dp

        // 16dp：组与组之间
        val lg: Dp = 16.dp

        // 24dp：页面左右留白
        val xl: Dp = 24.dp

        // 32dp：大块之间
        val xxl: Dp = 32.dp
    }

    /**
     * 动效时长：3 档，单位毫秒。
     *
     * 用法：状态色变化 / 按下的即时反馈用 fast，面板展开收起用 medium，页面级过渡用 slow。
     */
    object Motion {
        // 120ms：颜色、透明度这类即时反馈
        const val fast: Int = 120

        // 200ms：面板展开、进入 / 离开
        const val medium: Int = 200

        // 320ms：整页过渡（过渡动画页不在此列，它的时长由用户设置决定）
        const val slow: Int = 320

        /**
         * 按「减少动效」开关降级。
         *
         * 开关打开时一律返回 0：动画直接跳到终态，不做补间。
         * 只缩短时长、**不改变**界面最终长相，也不取消任何必要的状态提示。
         */
        fun resolve(baseMillis: Int, reduceMotion: Boolean): Int = if (reduceMotion) 0 else baseMillis
    }
}
