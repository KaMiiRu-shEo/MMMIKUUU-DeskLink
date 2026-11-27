# DeskLink 设计规范（DESIGN.md）

> 版本：v0.6 设计系统 · 任务 18 产出（任务 19 补「字体与许可」一节，任务 20 补「辅助线与 v0.6 遗留色」）
> 日期：2026-11-15
> 唯一令牌层：android/app/src/main/java/com/mmmikuuu/desklink/ui/theme/Tokens.kt
> 主题装配：android/app/src/main/java/com/mmmikuuu/desklink/ui/theme/Design.kt
> 标题字体：android/app/src/main/res/font/lxgw_title.ttf（霞鹜文楷子集，来源与许可见「六之二」）
> 样片：docs/设计/00-视觉样片.html（方向 A，深 / 浅两套）；选型记录：docs/设计/01-选型说明.md
>
> 这份文件是后面 7 个界面任务（19、20、22、23、24、25、90）的**唯一口径**：
> 与本文冲突的界面改动一律不合并。

---

## 怎么用（30 秒）

1. **不许**再写 Color(0x…) 字面量。色值只有三个来源：
   - Compose 页面里 → LocalTokens.current.ink（跟随深 / 浅主题）；
   - Material 组件 → MaterialTheme.colorScheme.*（DeskLinkTheme 已从同一套令牌映射好）；
   - 悬浮面板这类**没有 Activity 主题**的地方 → Tokens.Dark.ink（静态可取，不依赖任何 Local）。
2. 新页面一律包一层 DeskLinkTheme(mode = DEFAULT_THEME_MODE) { … }。
3. 字号 / 圆角 / 间距 / 动效时长分别从 Tokens.Font / Radius / Space / Motion 取。
4. 提交前跑一次自检：powershell -ExecutionPolicy Bypass -File scripts\check-tokens.ps1
   （它只读，会列出还剩几处 Color(0x…) 以及具体文件与行号）。

---

## 一、选定方向与理由

**选定方向：A「深夜霓虹」；默认主题：深色。**（2026-11-15 由使用者拍板，记录在 docs/设计/01-选型说明.md §三）

理由（三条，按重要程度）：

1. **它把「连接状态」放在了视觉中心。** 四格信号灯条、青色状态点、等宽读数，都指向同一件事：
   这台电脑现在在不在线、满不满足开机条件。DeskLink 是工具，一打开要先回答这个问题。
2. **深色是它的主场。** 这块面板的典型使用场景是夜里在床上或关灯的书桌前点一下「开机」；
   近黑底 #0B0B10 加冷白字，夜里不刺眼，也不会像纯黑那样让文字边缘发抖。
3. **它给了第二强调色但不滥用。** 青色负责「可以点」，品红只负责「另一类动作 / 危险」，
   两个色相分工明确，不会出现「满屏都在强调」等于没强调。

未选 B、C 的原因：B（日系杂志）依赖大字号与长滚动，与「一块 320×280dp 的悬浮面板」相冲突；
C（街机终端）的等宽字体在中文小字号下笔画会糊，悬停在小条上读不清。

方向 A 的三条硬特征（落地时守住）：

- 1px 级细描边 + 4px 切角（切角在任务 22 落地，令牌层已备好 4dp 圆角档）；
- 冷白主文配近黑底，强调色只用在「可交互」与「状态」两类元素上；
- 数字（地址、端口、字节数）用等宽字形，中文用无衬线。

---

## 二、颜色表

**字号阈值说明**：正文（< 18.66sp）要求 ≥ 4.5:1；大字（≥ 18.66sp，或 ≥ 14sp 且粗体）要求 ≥ 3:1。
下表「底」= page（页面底色），「面」= surface（卡片 / 面板）。

| 令牌 | 深色值 | 浅色值 | 用途 | 深色侧实测 | 浅色侧实测 |
|---|---|---|---|---|---|
| page 底 | #0B0B10 | #EDF1F6 | 页面最底层背景 | 与面 1.06:1 | 与面 1.08:1 |
| surface 面 | #11131B | #F8FAFD | 卡片 / 面板 / 横幅底 | 对底 1.06:1 | 对底 1.08:1 |
| surfaceAlt 次级面 | #171A25 | #FFFFFF | 选中行、输入框底 | 对面 1.07:1 | 对面 1.05:1 |
| ink 主文 | #F2F6FA | #111827 | 标题与正文 | 底 18.08 / 面 17.07 | 底 15.64 / 面 16.97 |
| inkSecondary 次文 | #AFB9C9 | #475467 | 说明、包名、时间 | 底 9.92 / 面 9.36 | 底 6.78 / 面 7.35 |
| inkTertiary 三级文 | #8D99AC | #5F6B7D | 最弱提示（10 秒收起） | 底 6.81 / 面 6.43 | 底 4.76 / 面 5.17 |
| accent 强调 | #22D3EE | #0E7490 | 链接式按钮、选中态、读数 | 底 10.86 / 面 10.26 | 底 4.72 / 面 5.12 |
| accentSecondary 强调次色 | #F472B6 | #BE185D | 第二类动作、边界高亮 | 底 7.41 / 面 7.00 | 底 5.32 / 面 5.77 |
| accentFill 强调填充 | #22D3EE | #22D3EE | 被强调色填满的按钮面 | 配 onAccent 10.59 | 配 onAccent 9.07 |
| onAccent 填充上的字 | #041116 | #06232A | 只配 accentFill | 10.59 | 9.07 |
| success 成功 | #4ADE80 | #15803D | 在线、冻结 / 解冻成功 | 底 11.27 / 面 10.64 | 底 4.42 / 面 4.80 |
| warning 警告 | #FBBF24 | #92400E | 未配置地址、未加白名单 | 底 11.76 / 面 11.10 | 底 6.25 / 面 6.78 |
| danger 错误 | #FB7185 | #B42318 | 连接失败、校验不通过 | 底 7.29 / 面 6.89 | 底 5.80 / 面 6.29 |
| disabled 禁用 | #8D99AC | #5F6B7D | 不可点项、预留项 | 底 6.81 / 面 6.43 | 底 4.76 / 面 5.17 |
| successSoft 成功软底 | #10281D | #DCFCE7 | 成功小横幅底 | 成功色压上 8.97 | 成功色压上 4.57 |
| warningSoft 警告软底 | #2B2110 | #FEF3C7 | 警告小横幅底 | 警告色压上 9.47 | 警告色压上 6.37 |
| dangerSoft 错误软底 | #2C1218 | #FEE4E2 | 错误小横幅底 | 错误色压上 6.47 | 错误色压上 5.45 |
| line 描边 | #2A3241 | #C8D1DE | 1dp 分隔线、卡片边框 | 对底 1.52:1 | 对底 1.36:1 |
| lineStrong 强描边 | #4B586D | #8A97A9 | 输入框等需要被看见的边界 | 对底 2.73:1 | 对底 2.61:1 |
| onDanger 错误填充上的字 | #0B0B10 | #FFFFFF | 只配 danger | 7.29 | 6.57 |

**面板专用（不随主题反相，悬浮面板与主面板的控制台卡片共用）**

| 令牌 | 值 | 用途 | 实测 |
|---|---|---|---|
| Panel.opaqueBackground | #0E1119 | 主面板里给控制台卡片垫的不透明底 | 承载主文 17.38:1、次文 9.53:1 |
| Panel.overlayBackground | #C00E1119（alpha 0.75） | 悬浮面板的半透明底（F-05 口径 ≤0.75） | 见备注二 |
| Panel.wakeButton | #1F7A4D | 「开机」按钮底 | 配主文 4.90:1 |
| Panel.modeButton | #2B5C8A | 「进入桌面 / 桌搭」按钮底 | 配主文 6.44:1 |

**辅助线与 v0.6 遗留色（任务 20 逐个定名；不是 v0.7 的新设计色）**

任务 20 清理硬编码时，下面这些值在原有 20 个语义令牌里找不到逐字节相等的项。
2026-11-15 由使用者拍板「逐个定名」：原值搬进令牌层，调用点不再写十六进制，
因此**外观与 v0.6 完全一致**。v0.7 换皮时若要把它们并回 success / accent / inkSecondary
等语义，只改 Tokens.kt 这一处。

| 令牌 | 值 | 用途 |
|---|---|---|
| guide | #FF4D4F | 对齐参考线（辅助线，不是 error） |
| Legacy.errorBanner | #FFF3F2 | Debug 关闭提示的浅红底 |
| Legacy.online | #067647 | Debug 在线状态 / WS 入站事件 |
| Legacy.stateChange | #6941C6 | Debug 状态变更事件 |
| Legacy.info | #175CD3 | Debug WS 出站 / 日志「信息」级 |
| Legacy.command | #344054 | Debug root 命令 |
| Legacy.overlayEvent | #026AA2 | Debug 悬浮事件 |
| Legacy.successText | #166534 | 日志 / 设置页成功提示 |
| Legacy.overlayText | #CCFFFFFF | 过渡页副标题 / 图片失败说明（80% 白） |
| Legacy.textShadow | #B3000000 | 过渡页文字阴影（70% 黑） |
| Legacy.secondaryButton | #99000000 | 过渡页失败态次按钮（60% 黑） |
| Legacy.defaultBackground | #FF000000 | 过渡页默认纯黑底 |

### 备注一：对比度是怎么算出来的（可复核）

用 WCAG 2.1 的相对亮度，先把每个通道线性化：

- 通道值 c（0–1）：c ≤ 0.03928 时取 c / 12.92，否则取 ((c + 0.055) / 1.055) ^ 2.4；
- 相对亮度 L = 0.2126·R + 0.7152·G + 0.0722·B；
- 对比度 = (L_亮 + 0.05) / (L_暗 + 0.05)。

示例（深色主文压底）：#F2F6FA 的 L = 0.9169，#0B0B10 的 L = 0.0035，
比值 = (0.9169 + 0.05) / (0.0035 + 0.05) = **18.08:1**。表里每一个数字都是按这个式子逐对算的，
没有任何一项是估的；拿任意在线对比度计算器输同样两个色值，结果应当一致。

### 备注二：三个已知边界（不是漏配，是设计上的取舍）

1. **弱色文字**：line / lineStrong 这两档描边只有 1.36–2.73:1，它们是**装饰性分隔线**，
   不单独承担任何信息（状态一律另有文字说明），所以不套 3:1 的图形门线。
2. **半透明悬浮面板**：overlayBackground 是 75% 不透明，对比度随底下桌面内容浮动。
   垫在纯白内容上时：主文 7.81:1、次文 4.28:1、三级文 2.94:1；垫在近黑内容上时：17.52 / 9.61 / 6.60。
   这是半透明窗口的固有代价，换来的是「面板不会挡住桌面又被桌面挡住」。
   把不透明度提到 0.9 能解决，但会破坏「≤0.75」的口径，所以不动。
3. **浅色成功色**：success = #15803D 压在页面底上只有 4.42:1，**低于正文门线**。
   因此浅色下成功色只允许两种用法：① 字号 ≥ 18.66sp 或粗体（大字门线 3:1）；
   ② 落在「面」上（4.80:1）。主面板的逐包结果列表就属于第 ② 种——为此应急卡改用 surface 作底
   （红身份由红边、红标题、红按钮承担），而不是使用 dangerSoft（那会让成功色只剩 4.16:1）。

---

## 三、字阶表

| 级别 | 令牌 | 字号 | 行高倍数 | 字体 | 用途 |
|---|---|---|---|---|---|
| 说明 | Font.caption | 12sp | ×1.6 | 系统字体 | 脚注、10 秒自动收起提示、小标签 |
| 正文 | Font.body | 14sp | ×1.6 | 系统字体 | 说明文字、次文、逐包结果 |
| 正文加强 | Font.bodyLarge | 16sp | ×1.6 | 系统字体 | 按钮文字、主要说明 |
| 标题 | Font.title | 20sp | ×1.3 | **霞鹜文楷子集** | 卡片标题、状态名 |
| 展示 | Font.display | 28sp | ×1.3 | **霞鹜文楷子集** | 页面主标题（后续版本的主面板标题） |
| 时钟主时间 | Font.clockLarge | 72sp | ×1.3 | 系统字体（**等宽数字** `FontFamily.Monospace`） | 全屏时钟的 HH:mm —— **仅时钟页** |
| 时钟日期 | Font.clockMedium | 40sp | ×1.3 | 系统字体（中文） | 全屏时钟的「11 月 27 日 星期四」—— **仅时钟页** |

行高三个倍数（Tokens.Font）：lineHeightTight = 1.3、lineHeightNormal = 1.6、lineHeightRelaxed = 1.8。

**任务 90JL 新增的两档（clockLarge / clockMedium）**：使用者 2026-11-27 拍板的全屏时钟页专用字号。
现有 5 级最大只有 28sp，横屏全屏时钟要「躺在床上也看得清」，28sp 只占不到 1/10 屏高。
约束两条：① 只加这两档，不许再随手加 15sp / 17sp 之类；② **只用于时钟页**
（`ui/ClockActivity.kt` 与 `ui/clock/**`），主面板、设置页、悬浮面板一律不许引用。

**字体列的硬规则（任务 19）**：只有 20sp / 28sp 两档用霞鹜文楷；12 / 14 / 16 三档
（含"标题"语义但字号落在 16sp 及以下的栏目标题）**一律系统字体**——楷体在 12–16px 上
笔画会糊，手机上看起来是"发虚"而不是"手写感"。这条与「不许用第二种字体装饰正文」是同一条规则。

规则：

1. **只允许这 5 级**。要「稍微大一点」就换上一级，不许写 15sp、17sp 这种中间值。
2. 行高用倍数，不用固定 sp：换字号时行距自动跟着走。
3. 长段说明（≥ 3 行）用 lineHeightRelaxed = 1.8；按钮文字用 lineHeightNormal。
4. 任务 18 **不改**任何现有界面的字号；现有 10 / 12 / 15 / 17 / 24sp 等散值留到任务 22–24 收口。

---

## 四、圆角与间距规则

### 圆角（3 档）

| 令牌 | 值 | 用途 |
|---|---|---|
| Radius.sm | 4dp | 小标签、小按钮、切角 |
| Radius.md | 8dp | 输入框、行内小块、横幅 |
| Radius.lg | 16dp | 卡片、面板、对话框 |

规则：只允许这三档；同一类组件在整个 App 里必须同档。任务 18 不改现有圆角
（现有 10 / 12 / 14 / 18dp 留到任务 22–24 一次性换成 8 / 16dp）。

### 间距（只用 4 的倍数）

| 令牌 | 值 | 用途 |
|---|---|---|
| Space.xs | 4dp | 图标与文字的缝 |
| Space.sm | 8dp | 同一组内的行距 |
| Space.md | 12dp | 组内块间距 |
| Space.lg | 16dp | 组与组之间 |
| Space.xl | 24dp | 页面左右留白 |
| Space.xxl | 32dp | 大块之间 |

规则：

1. 新写的 padding / spacedBy / size 只能从上面 6 个值里取，**禁止** 5、7、10、14 这类随手值。
2. 现有的非 4 倍数间距（10 / 14 / 18dp）本轮**不改**，避免「顺手」把版面挤变形。
3. 例外只有一个：控件本身的最小触摸高度（48dp）与图标触摸框（44dp），它们不是间距。

---

## 五、动效规则

### 三档时长（Tokens.Motion）

| 令牌 | 值 | 用在哪 |
|---|---|---|
| Motion.fast | 120ms | 颜色、透明度这类即时反馈（按下、状态变色） |
| Motion.medium | 200ms | 面板展开 / 收起、弹层进出 |
| Motion.slow | 320ms | 页面级切换（主面板 → 设置页这种整页过渡） |

### 缓动

- 进入 / 展开：FastOutSlowInEasing（先快后慢，收得稳）；
- 离开 / 收起：LinearOutSlowInEasing（起步不拖沓）；
- 纯颜色变化：线性 tween 即可，不要加回弹。

### 「减少动效」开关怎么降级

开关打开后（App 内开关，或系统「开发者选项 → 动画时长缩放 = 关闭」）：

1. 所有补间时长走 Tokens.Motion.resolve(base, reduceMotion) —— 返回 **0ms**，动画直接跳到终态，
   界面最终长相与开关关闭时**完全一致**；
2. 无限循环的装饰动画（例如状态点的呼吸）一律停掉，改成静态色点；
3. 不做位移、缩放、旋转这类「为了好看」的运动，只保留必要的颜色 / 透明度变化；
4. **过渡动画页（TransitionOverlay）不受这条影响**：它的 3 秒是使用者在设置里明确选的功能时长，
   属于「功能」而不是「装饰动效」。系统「动画时长缩放」为 0 时，它照样按设置走完。

---

## 六、图标规范

| 项目 | 规定 |
|---|---|
| 线条粗细 | 1.5dp（对应样片 SVG 的 stroke-width: 1.5，24×24 画布） |
| 端点 / 拐角 | 圆头、圆角（stroke-linecap / linejoin = round） |
| 视觉尺寸 | 22dp（行内图标的可见尺寸，对应样片 .action-icon 里的 22×22） |
| 触摸框 | 28dp 视觉框；点击热区不小于 44×44dp（不够就加 padding 或用 minimumInteractiveComponentSize） |
| 颜色 | 跟随所在文字色（Compose 用 tint = LocalContentColor / 当前文字色），状态图标才用 success / warning / danger 令牌 |
| 填充 | 只描边、不填充；被选中的图标靠颜色区分，不靠「填充 + 描边」两套图形 |
| 数量 | 一屏不超过 5 个图标；能用中文说清的地方不加图标 |
| 特殊符号 | 不许用 emoji 当图标（不同机型渲染差异大，且无法着色） |

**必须带 contentDescription**：

- 有信息含义的图标：写中文描述，例如 contentDescription = "电脑在线"；
- 纯装饰图标（旁边已有同样含义的文字）：必须显式传 null，**不许**空着不写——
  Compose 里漏写参数编译不会报错，读屏软件却会读出文件名或直接跳过；
- 按钮里的图标：contentDescription 要说明「点了会发生什么」，不是「这个图标长什么样」。

---

## 六之二、字体与许可（任务 19）

### 用了什么字体

| 项 | 值 |
|---|---|
| 字体名 | 霞鹜文楷（LXGW WenKai）Regular |
| 版本 | **v1.530**（2026-10-18 发布，`Version 1.530; October 18, 2026`） |
| 来源（项目主页） | https://github.com/lxgw/LxgwWenKai |
| 来源（下载地址） | https://github.com/lxgw/LxgwWenKai/releases/download/v1.530/LXGWWenKai-Regular.ttf |
| 全量文件 | `LXGWWenKai-Regular.ttf`，25,928,940 字节（24.73 MB），47,336 个字形 |
| 全量文件 SHA-256 | `2d73eea94ad808999d90c0000c239a84a33b09d4bc6ab6c5b8bbf1eda8a7fc8b` |
| 打包进 APK 的文件 | `android/app/src/main/res/font/lxgw_title.ttf`（**子集**），253,548 字节（247.6 KB），801 个字形 |
| 子集内部家族名 | `DeskLink WenKai Subset`（见下面「为什么改名字」） |

### 许可证（OFL 1.1）

霞鹜文楷以 **SIL Open Font License 1.1** 发布。许可证全文：https://openfontlicense.org

字体自带的版权行（原样抄自字体 name 表，未改动）：

```
Copyright 2021-2026 LXGW (https://github.com/lxgw/LxgwWenKai), with Reserved Font Name
'霞鹜', '霞鶩', '落霞孤鹜', '落霞孤鶩' and 'LXGW'.
Copyright 2020 The Klee Project Authors (https://github.com/fontworks-fonts/Klee)
```

**为什么子集改了家族名**：OFL 1.1 §3 规定「修改版不得继续使用保留字体名」，而子集化属于修改，
上面的保留名里就包含 `LXGW`。所以子集文件的家族名改成 `DeskLink WenKai Subset`；
版权（nameID 0）、版本（5）、许可证（13）、许可证链接（14）四条记录**原样保留在子集里**，
随 APK 一起分发。改名的实现见 `scripts/font_subset.py` 的 `rename` 子命令。

### 为什么只打包子集

全量 24.73 MB 直接塞进 APK，安装包会从 10 MB 涨到 35 MB 以上——为一个标题字体不值得。
所以只打包"界面上真正会出现的那几百个字"：

- 字符口径 = `strings.xml` 里全部字符串的字符（532 个，去重）
  ∪ ASCII 可打印 95 个 ∪ 常用中文标点 46 个（含「」、，。：；！？——……·）= **591 个字符**；
- 子集 801 个字形（591 个字 + 布局特性需要的替换字形），**247.6 KB**，压缩进 APK 后约 151 KB；
- 覆盖率由脚本分两步核对：
  ① `strings.xml` 的 532 个字符是否都进了字符集（100.00%）；
  ② 子集字体**真实的 cmap** 里是否每个字都有字形（100.00%）——第 ② 步才是"不会出现豆腐块"的证据。

### 字体装在哪、谁在用

| 位置 | 内容 |
|---|---|
| `res/font/lxgw_title.ttf` | 子集字体文件本身（唯一被打进包里的字体资源） |
| `Design.kt` → `TitleFont` | `FontFamily(Font(R.font.lxgw_title))` |
| `Design.kt` → `TitleTextStyle` | 20sp 标题档：字体 + `Tokens.Font.title` + 行高 ×1.3 + 粗体 |
| `Design.kt` → `DisplayTextStyle` | 28sp 展示档：同上，字号换 `Tokens.Font.display` |
| `Design.kt` → `DeskLinkTypography` | Material 角色映射：`titleLarge` ← 20sp 档、`headlineMedium` ← 28sp 档；其余角色不覆盖（= 系统字体） |
| `ControlContent.kt` | 主面板「控制面板」标题（20sp）用 `TitleFont`；悬浮面板紧凑标题是 15sp，**继续系统字体** |
| `TransitionOverlay.kt` | 过渡页标题（28sp）用 `resources.getFont(R.font.lxgw_title)`，读不到就退回系统粗体 |

**注意事项（改动前先读）**

1. **不许**把 `TitleFont` 用到 12 / 14 / 16 三档上（硬性要求 3）；
2. 过渡页标题允许用户在设置里自定义文字。若自定义文字里有子集之外的字，
   Android 会**逐字回退**到系统字体（不会出豆腐块，但那一两个字会混排）；
   真要都用楷体，先跑下面的脚本把新字补进子集；
3. 字体文件不许换成全量 ttf：`res/font` 里只放 `lxgw_title.ttf` 这一个子集。

### 新增文案后必须重跑子集（重要）

只要 `strings.xml` 里**标题会用到的新字**超出了现有子集，标题上就会出现系统字体的混排或方块。
这时跑一条命令即可（收集字符 → 子集化 → 覆盖率报告 → 放进 `res/font`）：

```
powershell -ExecutionPolicy Bypass -File scripts\subset-font.ps1
```

- 全量 ttf 不在本地时加 `-Download`（会从上面那个 GitHub 地址下载到 `.tmp/fonts/`，**不进 git**）；
- 换了字体版本用 `-FontVersion v1.530` 这种标签；
- 脚本会在任何一步失败时**停下并且不覆盖** `res/font/lxgw_title.ttf`（覆盖率不是 100% 就不落地）；
- 每次运行的完整证据（字符数、覆盖率、体积、SHA-256）写在 `.tmp/fonts/report.txt`，提交时不需要带；
- 原始 20 MB ttf 只放 `.tmp/fonts/`（`.gitignore` 已忽略 `.tmp/`），仓库里只有子集与脚本。

---

## 六之三、外观配置字段（任务 21）

`AppearanceConfig` 在 `schemaVersion = 2` 引入，六个字段全部带默认值；旧版（v1）配置迁移时只把 `transition.imageUri` 复制到 `transitionBackgroundUri`，其余取默认值。本任务只落数据层，界面接线在任务 22/23/24。

| 字段 | 类型 / 取值 | 默认值 | 说明 |
|---|---|---|---|
| `themeMode` | `"system"` / `"light"` / `"dark"` | `"dark"` | 主题模式。默认深色是任务 17「方向 A 深夜霓虹」的拍板结果 |
| `reduceMotion` | `Boolean` | `false` | 关闭过渡 / 悬浮动效，降级规则见 §五 |
| `mainBackgroundUri` | SAF 持久化 URI 或 `null` | `null` | 主面板背景图；`null` = 纯色底 |
| `panelBackgroundUri` | SAF 持久化 URI 或 `null` | `null` | 悬浮面板背景图；`null` = 纯色底 |
| `transitionBackgroundUri` | SAF 持久化 URI 或 `null` | `null` | 过渡页背景图；v1 迁移时自动接上旧 `TransitionConfig.imageUri` |
| `scrimPercent` | `Int`，0–80 | `40` | 背景图上的蒙层强度（%）；读盘 / 写盘都会钳进 0–80 |

> 三处 URI 只存字符串，不复制图片；读取权限仍由 SAF 的 `takePersistableUriPermission` 保证。`TransitionConfig.imageUri` 继续保留（v2 不删），避免旧版本降级读取时缺字段。

---

## 七、明确不做

这一节是给后面所有界面任务看的「红线」，谁想加，先改这份文件并经过确认。

1. **不做立绘 / 角色形象**。DeskLink 是工具，主面板不是二次元主页；
   主视觉靠状态灯条、等宽读数、细描边，不靠人物图。
2. **不做真模糊**（BlurMaskFilter / RenderEffect 毛玻璃模糊）。
   真模糊在 Android 12 以下没有 API，在 12 以上要额外一层 RenderNode，掉帧且耗电；
   面板每次弹出都要重算，与「面板 1 秒内出得来」的体验目标冲突。
3. **不做紫蓝渐变**（#8B5CF6 → #3B82F6 这一类）。
   它不是这套方向的语言：方向 A 的强调色是青（#22D3EE）与品红（#F472B6），
   紫蓝渐变会让界面立刻变成「通用模板 App」。
4. **不做毛玻璃三件套**（半透明 + 模糊 + 高光边）。
   半透明面板我们只用一层 75% 的底色，不叠模糊、不加高光描边：
   高光边在深色壁纸上会变成「发光的框」，与低照度信号板的调性相反。

另外三条同属「不做」：

- 不加第三套主题（只有深 / 浅两套，跟随系统的第三种情况走 ThemeMode.SYSTEM 的解析结果）；
- 不做自定义字体下载（字体子集在任务 19 一次性打进包内）；
- 不做圆角气球式的大圆角（最大 16dp，不接受 24dp 以上的「胶囊卡片」）。

---

## 附录 A：本次拍板记录（2026-11-15）

| 问题 | 结论 |
|---|---|
| 主强调色要不要微调 | **不调**：保持样片原值，深色 #22D3EE（对底 10.86:1）/ 浅色 #0E7490（对底 4.72:1） |
| 字号是否整体放大一档 | **不放大**：保持 12 / 14 / 16 / 20 / 28sp |
| 任务 19：标题要不要再大一号（看过真机截图后） | **不放大**：主面板标题保持 20sp、过渡页标题保持 28sp |
| 任务 19：标题行高要不要更松（楷体通常需要） | **不调**：标题两档保持 ×1.3；现有标题都是单行，更松的行高只会影响将来换行的长标题 |

这四条都不是 AI 代选的，是在收尾问题里由使用者选定后写回本文件的。

## 附录 B：令牌消费清单（谁在用哪套）

| 文件 | 取色方式 | 说明 |
|---|---|---|
| ui/theme/Tokens.kt | 唯一写死色值的地方 | 40+ 处 Color(0x…)，全部有中文注释与实测对比度 |
| ui/theme/Design.kt | 映射 + 提供 | DeskLinkTheme / LocalTokens / ThemeMode，无颜色字面量 |
| ui/MainActivity.kt | LocalTokens.current（跟随主题） | 主面板页面底、应急卡、横幅、结果列表 |
| ui/CommonUi.kt | Tokens.Light（固定浅色） | 设置页 / 应用选择器 / 日志页共用小块；这三页仍由 MaterialTheme(lightColorScheme()) 包着 |
| ui/panel/ControlContent.kt | Tokens.Dark / Tokens.Panel（固定深色） | 悬浮面板与主面板控制台卡片共用；不读 MaterialTheme、不读 LocalTokens |
| ui/ClockActivity.kt + ui/clock/** | `DeskLinkTheme(mode = DEFAULT_THEME_MODE)` + LocalTokens.current | 桌搭内部时钟页（任务 90JL）：深色近黑底 + 冷白等宽大字，`Color(0x` **0 处** |

任务 20 收口时要做的最后一件事：让设置页 / 应用选择器 / 日志页 / Debug 页也套上 DeskLinkTheme，
然后把 CommonUi.kt 的固定浅色别名改成跟随 LocalTokens；那时 scripts/check-tokens.ps1 应输出 0 处残留。
