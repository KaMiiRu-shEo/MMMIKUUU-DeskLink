> **提示**：本项目的完成度仅为**基本可用**，且可能不会继续维护。如果你有类似的需求，建议改用完成度更高、更优质的作品：
> [github.com/ersinkoc/phonebox](https://github.com/ersinkoc/phonebox) —— 本项目绝大多数功能都已在其中实现，而且**不需要 root**。

# MMMIKUUU（DeskLink）

**用手机远程给电脑开机，电脑开关机时手机自动亮屏/熄屏并切换「桌搭模式」** —— 一台已 root 的 Android 手机 + 一个跑在 Windows 上的常驻小程序。

**图 1 · 主面板** —— 左边是「连接状态：电脑在线 + 电脑名」，右边是「开机 / 桌面模式 / 桌搭模式」三个按钮。

![主面板：显示「电脑在线」与电脑名，下面是「开机 / 桌面模式 / 桌搭模式」三个按钮](docs/截图/readme-01-panel.jpg)

**图 2 · 桌搭模式** —— 翻页时钟铺满整屏，左上角是绿色的「在线 · 电脑名」。

![桌搭模式：翻页时钟铺满整屏，左上角是绿色在线状态](docs/截图/readme-02-desk.jpg)

> 上面两张图就是仓库里的 `docs/截图/readme-01-panel.jpg` 与 `docs/截图/readme-02-desk.jpg`。
> 它们**真身是 JPEG**（文件头 `FF D8 FF`），所以扩展名是 `.jpg`——放成 `.png` 只会得到一个打不开的文件。
> 截图里有电脑名、Wi-Fi 名、token 二维码之类的东西 —— 公开仓库前请先打码（任务 92 会复核）。

---

## 先看形态：电脑端只有「文件夹版」一种，没有单文件 exe

| 你拿到的                                        | 里面是什么                                                     | 怎么用                            |
| ------------------------------------------- | --------------------------------------------------------- | ------------------------------ |
| `DeskLinkAgent-onedir.zip`（**推荐发给别人**）     | 压缩包里是一个 `DeskLinkAgent\` 文件夹：`DeskLinkAgent.exe` + `_internal\` + 配置模板 + 使用说明 | 解压 → 进文件夹 → 双击 `DeskLinkAgent.exe` |
| `dist\DeskLinkAgent\`（本机已构建好的文件夹）           | 同上，额外带你本机那份 `config.json`（含真 token，别外传）                  | 直接双击里面的 `DeskLinkAgent.exe`       |

- **不要找「单文件 exe」**：从 v0.12 起电脑端就是**文件夹版（onedir）**，`DeskLinkAgent-单文件.exe`、
  以及平铺在 `dist\` 根目录的 `DeskLinkAgent.exe` 都**已废弃并从发布物中移除**，看到它们请当旧版本处理。
- 为什么废弃：单文件版每次启动要把运行时解包进 `%TEMP%`，临时目录不可写时直接报
  `Could not create temporary directory!`；文件夹版把运行时摊在 exe 旁边，没有解包这一步，也不需要管理员。
- **exe 必须和 `_internal\` 待在一起**：只拷一个 exe 出去跑不起来。

---

## 它能做什么

1. **手机点「开机」，电脑自己起来** —— 发一个 102 字节的 WOL 魔术包，然后最多等 60 秒探测端口，直到电脑就绪。
2. **电脑关机，手机自动收摊** —— 收到关机事件后 3 秒内出「电脑正在关机…」过渡页，冻结桌搭应用、回主面板、熄屏。
3. **电脑开机，手机自动进入桌搭** —— 自动亮屏、解冻应用，先启动后台、再启动前台，翻页时钟置顶。
4. **一键在「桌搭模式 / 桌面模式」之间切换** —— 用 root 的 `pm suspend` 冻结/解冻指定的前后台应用，随时切回普通桌面。
5. **任意界面都能叫出控制面板** —— 屏幕**左边缘向内滑**（一条 20dp 宽的隐形热区，看不见是正常的）或点常驻通知，弹出带「开机 / 模式切换」的悬浮面板，10 秒无操作自动收起；另有一键「全部解冻（应急）」兜底。

---

## 前置条件

| 条件                   | 说明                                                          | 不满足会怎样                     |
| -------------------- | ----------------------------------------------------------- | -------------------------- |
| **手机已 root**         | Magisk / KernelSU 均可，`adb shell su -c id` 要返回 `uid=0(root)` | 冻结、亮屏、ping 全部失效，App 只能看不能做 |
| Android 12+（API 31+） | 悬浮窗按 Android 12 的新限制实现；`minSdk 26`，但只在 12+ 上验过              | 老系统上悬浮窗行为不保证               |
| 手机**无锁屏密码**          | 设计上要求无密码（本软件不处理解锁）                                          | 亮屏后停在锁屏页，桌搭应用看不到           |
| Windows 10 / 11      | 电脑端是 Python 冻结成的**文件夹版**（`DeskLinkAgent.exe` + `_internal\`），不是单文件 exe | —                          |
| 电脑已配置 WOL            | BIOS 开 Wake-on-LAN、关 ErP；网卡开「Wake on Magic Packet」；**有线**接入 | 「开机」按钮发得出包，但电脑不醒           |
| 手机与电脑**同一局域网**       | 同一个路由器/AP，能互相 ping 通                                        | 面板显示「离线」，唤醒包到不了电脑          |

> 端口固定：服务 `8765`（手机连这个）、本机控制台 `8766`（只有电脑自己能开）。两个端口都要空着。

---

## 首次配置 7 步

### 第 0 步（先做）：让电脑端跑起来，拿到 token

1. 解压 `DeskLinkAgent-onedir.zip`（或直接进 `dist\DeskLinkAgent\`），**双击文件夹里的 `DeskLinkAgent.exe`**。
2. 第一次启动会自动做三件事：在 exe 旁边生成 `config.json`（内含一个随机 token）、起服务、自动打开浏览器里的教程页 `http://127.0.0.1:8766/ui/onboarding.html`。

**成功判据**：托盘区出现 DeskLink 图标；浏览器打开教程页，页面上有「先把手机连上这台电脑」「确认端口与 token」两节；exe 同目录多出 `config.json` 与 `logs\agent.log` 两份文件。

> token 就是这套系统的钥匙（拿到它 = 能开你的机、能冻结你的应用）。教程页的 token 默认打码，点「显示」看、点「复制」复制。**不要贴到群里、不要提交进 Git。**  
> 想换 token：控制台 → 设置 → token 行点「生成」（32 位十六进制，自动复制到剪贴板），保存后手机侧要重新填。

### ① 装 APK

把 `MMMIKUUU-0.14.0-debug.apk` 传到手机安装；或用数据线：

```powershell
adb install -r dist\MMMIKUUU-0.14.0-debug.apk
```

**成功判据**：命令行最后一行是 `Success`；手机桌面/应用列表出现 **MMMIKUUU** 图标；点开看到「连接状态」「当前模式：面板」「主操作」三块。

> 这个 APK 是 **debug 包**（用 Android 调试密钥签名）。它和正式包功能一模一样，只是签名不同：以后换正式签名的包，必须**先卸载**再装，不能覆盖安装。

### ② 给悬浮窗权限（「显示在其他应用上层」）

手机：设置 → 应用管理 → MMMIKUUU → 权限 → **显示在其他应用上层 / 悬浮窗** → 允许。  
懒人版（数据线接着时）：

```powershell
adb shell appops set com.mmmikuuu.desklink SYSTEM_ALERT_WINDOW allow
adb shell appops get com.mmmikuuu.desklink SYSTEM_ALERT_WINDOW
```

**成功判据**：第二条命令输出里有 `SYSTEM_ALERT_WINDOW: allow`；回到手机桌面，**从屏幕左边缘向内滑一下**，能弹出「控制面板」小卡片（里面有「开机」「模式切换」两个按钮）。

> 这个入口是**隐形**的：一列 20dp 宽、整屏高、完全透明的热区（`dumpsys window` 里能看到 `mAttrs={(0,138)(70x2897)` 这样一个窗口），所以屏幕上看不到小条，属正常。  
> 小米/HyperOS 还要额外开两个：设置 → 应用设置 → MMMIKUUU → **后台弹出界面**（允许）、**自启动**（允许）。不开的话，权限是通的但面板弹不出来。

### ③ 给通知权限

手机：设置 → 应用管理 → MMMIKUUU → 通知 → 允许。或用命令：

```powershell
adb shell pm grant com.mmmikuuu.desklink android.permission.POST_NOTIFICATIONS
adb shell dumpsys package com.mmmikuuu.desklink | findstr POST_NOTIFICATIONS
```

**成功判据**：下拉通知栏有一条常驻通知「**DeskLink —— 点此打开控制面板**」（低优先级、不响不弹）；第二条命令输出 `granted=true`。

> 这条通知不是装饰：它是面板的第三个入口，也是前台服务不被系统随手杀掉的凭据。

### ④ 填电脑地址与 token

**推荐：扫码**（不用手打 32 位 token）

1. 电脑：控制台 → 教程页/面板 → 「显示二维码」（60 秒后自动隐藏，含 token，别截屏外传）。
2. 手机：MMMIKUUU → 设置 → 连接 → **「扫码导入（扫电脑上的二维码）」** → 允许相机 → 对准二维码。

**手动填**（扫码不行时）：设置 → 连接，填三格：

| 字段    | 填什么                                                      |
| ----- | -------------------------------------------------------- |
| PC 地址 | 电脑的局域网 IP，`ipconfig` 里「以太网」那块的 IPv4 地址（例：`<PC_IP>`） |
| WS 端口 | `8765`（没改过就别动）                                           |
| token | 第 0 步复制的 32 位十六进制                                        |

**成功判据**：主面板「连接状态」**3 秒内**从「离线/错误」变成「**电脑在线**」，并显示「电脑：<你的电脑名>」；扫码成功时顶部还会弹一条「已导入并重连：<ip>:<端口>」。

> 想验证电脑侧到底在不在：电脑上 `curl.exe -s http://127.0.0.1:8766/api/status` 应返回 `"running": true`。  
> 这个地址只绑本机回环（127.0.0.1），返回里带明文 token —— 只在自己电脑上看，别截图外发。

### ⑤ 填唤醒 MAC 与广播地址

两个值只影响「手机远程开机」，不影响其它功能。

1. 查网卡 MAC（**要有线网卡**，无线网卡关机后一般收不到魔术包）：

```powershell
getmac /v
```

看「以太网」那一行的物理地址，形如 `AA-BB-CC-DD-EE-FF`，填进手机时用冒号：`AA:BB:CC:DD:EE:FF`。

1. 算广播地址：看 `ipconfig` 的 IPv4 地址与子网掩码。

```powershell
ipconfig
```

IPv4 `<PC_IP>` + 掩码 `255.255.255.0` → 网段是 `<网段>` → **广播地址 `<BROADCAST_IP>`**（把最后一段换成 255）。

1. 手机：设置 → 唤醒，填「唤醒 MAC」「广播地址」，顺便确认「就绪端口」（默认 `3389`；本机装了远程桌面/共享建议填 `445`）。

**成功判据**：两条一起验 —— 手机点「开机」后，电脑端**真的起来了**；手机上依次看到「已发送唤醒包，等待电脑就绪…（第 N 次探测）」→「**电脑已就绪**」→ 过渡页自动收掉。

> 只发得出包、电脑不醒，是 WOL 没配好，不是软件问题。先用任意第三方 WOL 工具关机唤醒成功一次，再来排 DeskLink。

### ⑥ 选桌搭应用

手机：设置 → 桌搭 → 「前台应用」「后台应用」（还有一个可选的「桌宠应用」）→ 进应用选择器挑。

**成功判据**：设置页对应行显示出你选的**应用名**（不是包名乱码）；回主面板点「桌搭模式」后，被选中的应用从屏幕上消失、翻页时钟铺满全屏；点「桌面模式」后它们又回来。

想用命令复核冻结状态（把包名换成你选的）：

```powershell
adb shell dumpsys package cn.youxiao.flitik | findstr suspended
```

`... suspended=true` = 已冻结，`suspended=false` = 正常。

### ⑦ 加电池白名单与自启动

手机：设置 → **「保活（四道门）」** 分组，从上到下四行：

| 行       | 要做到                                  |
| ------- | ------------------------------------ |
| 电池优化白名单 | 点进去 → 选「允许」→ 回来这行显示 **已加入**          |
| 自启动管理   | 点进去 → 允许本应用自启（小米：应用设置 → 授权管理 → 自启动）  |
| 后台弹出界面  | HyperOS 特有，允许（见 ② 的说明）               |
| 省电策略    | 改成「无限制」（设置 → 应用管理 → MMMIKUUU → 省电策略） |

**成功判据**：**重启手机**（不做别的操作），30 秒内——回到桌面从左边缘向内滑能拉出控制面板、通知栏有「点此打开控制面板」、主面板「连接状态」显示「电脑在线」。用命令复核服务是否自启：

```powershell
adb shell "dumpsys activity services com.mmmikuuu.desklink | grep -E 'ServiceRecord|isForeground'"
```

应看到 `com.mmmikuuu.desklink/.service.CoreService` 且 `isForeground=true`。  
（注意：`grep` 写在**引号里面**，它是在手机上执行的；Android 没有 `findstr`。）

> ⚠️ **重装 App 之后这四道门会被系统清掉**（尤其 `adb install -r` 之后），要回来重新走一遍 ⑦。这是 Android 的行为，不是 App 的 bug。

---

## 日常怎么用

| 场景              | 怎么做                       | 会发生什么                            |
| --------------- | ------------------------- | -------------------------------- |
| **出门前**         | 手机主面板点「**开机**」            | 发魔术包 → 等端口通 → 过渡页自动收起 → 直接进桌搭模式  |
| **回家/电脑开机后**    | 什么都不用做                    | 手机自动亮屏 → 解冻应用 → 后台先起、前台置顶 → 进桌搭  |
| **要用电脑干正事**     | 点「**桌面模式**」（主面板或悬浮面板的切换键） | 桌搭应用被冻结、回到普通桌面；再点「桌搭模式」就回来       |
| **应用卡住/想全部放出来** | 主面板右上角「⋯」→「**全部解冻（应急）**」  | 逐个包解冻并显示结果，桌搭以外的应用也能一起放出来        |
| **想临时开面板**      | 从屏幕左边缘向内滑 / 点通知「点此打开控制面板」 | 面板弹出，10 秒不动或点面板外面自动收起            |
| **电脑关机**        | 正常点开始菜单关机                 | 手机 3 秒内出「电脑正在关机…」→ 冻结 → 回面板 → 熄屏 |

> 关掉浏览器标签**不会**退出电脑端：8765/8766 只在托盘右键「退出」（或 Ctrl+C、系统关机）时释放。

---

## 故障排查 5 条

### 1. 连不上电脑（面板显示「离线」/「错误：连不上主机」）

**先查这四样，从下往上排**：

```powershell
# ① 电脑端到底起没起（有 JSON 就是起了）
curl.exe -s http://127.0.0.1:8766/api/status

# ② 8765 有没有被别的程序占着（PID 不是 DeskLinkAgent 就是别人占了）
netstat -ano | findstr :8765

# ③ 防火墙放行了吗
Get-NetFirewallRule -DisplayName "DeskLink 8765" | Select-Object Enabled,Direction,Action

# ④ 手机和电脑是不是同一网段
ipconfig
```

- ① 打不开 → 电脑端没起，回第 0 步；托盘图标在但页面打不开 → 8766 被占用，见 ② 的处理方式。
- ② 输出里有 `LISTENING` 且 PID 不是 DeskLinkAgent → 那个程序占了 8765，关掉它，或把 `config.json` 的 `port` 改成别的（手机侧 WS 端口要同步改）。
- ③ 没有输出 → 规则没建，管理员 PowerShell 跑：  
  `netsh advfirewall firewall add rule name="DeskLink 8765" dir=in action=allow protocol=TCP localport=8765`
- ④ 手机是 `<网段>`、电脑是 `<另一网段>` → 不在同一网段（双路由/中继常见），换到同一个 Wi-Fi。
- 面板提示「token 不对 / 401」→ token 不一致：电脑端设置页点「生成」重发一个，手机扫码或手填。

> 本机实测撞到过这条：一个第三方程序（PhoneBoxAgent）占了 `127.0.0.1:8765`。Windows 允许两个程序同时绑 8765（一个绑回环、一个绑 0.0.0.0），于是**从电脑本机**访问会打到别人身上，只有手机走局域网 IP 才通。判断依据就是上面第 ② 条。

### 2. 唤醒包发出去了，电脑没反应

**先确认包到底发没发**：

```powershell
adb logcat -d | findstr WolSender
```

- 看到 `魔术包已发出：102 字节 → <BROADCAST_IP>:9（MAC=...）` → 包发了，问题在电脑侧：
  1. MAC 必须是**有线网卡**的（`getmac /v` 里「以太网」，不是 WLAN）；
  2. 广播地址最后一段应是 255；
  3. BIOS 开 Wake-on-LAN、关 ErP；网卡属性 → 电源管理 → 勾「允许此设备唤醒计算机」；
  4. 电脑必须是**有线**接入，且关机后网口灯还亮（有些主板关机断网 = WOL 必然失败）。
- 一行都没有 → 包没发出去：检查「唤醒 MAC」「广播地址」是否为空，手机是否连在同一 Wi-Fi。
- 包发了、电脑也起来了，但手机一直等 → 是「就绪端口」选错了（防火墙挡 3389 很常见），改成 `445` 或你确实开着的端口。
- 交叉验证：用任意第三方 WOL 工具发一次。能唤醒 → 网络和 BIOS 没问题，回来查 DeskLink 的 MAC/广播地址；也叫不醒 → 别折腾软件，先把 BIOS/网卡弄好。

### 3. 面板拉不出来 / 滑了没反应

```powershell
# ① 悬浮窗权限还在吗（重装后经常被清）
adb shell appops get com.mmmikuuu.desklink SYSTEM_ALERT_WINDOW

# ② 服务还活着吗
adb shell "dumpsys activity services com.mmmikuuu.desklink | grep isForeground"

# ③ 热区窗口到底挂上没有（有 mAttrs=(0,...) 这一行就是挂上了）
adb shell "dumpsys window windows | grep -A2 desklink"
```

- ① 不是 `allow` → 回第 ② 步重新授权。
- ② 没有输出 → 服务被系统杀了：设置 → 保活（四道门）四行重做一遍；小米还要单独允许「后台弹出界面」。
  |   |   |
  | - | - |
- ③ 没有那个窗口 → 悬浮窗权限有、但窗口没加上，重启 App 一次；日志里 `adb logcat -d | grep "隐形热区"` 会有 `请求显示隐形热区（...）：id=sidebar ... 完全透明`。
- 有窗口、滑了没反应 → 大概率是「后台弹出界面」被挡（HyperOS）：打开它，然后**杀掉 App 重开**（改权限后必须重启进程才生效）。
- **App 主面板在前台时热区是主动隐藏的**（日志：`请求隐藏边缘入口（隐形热区）`），这是设计——避免它挡住你自己的按钮。退到桌面或别的 App 再滑。
- 手势被系统抢走 → 三键导航下左边缘才是我们的；如果是手势导航，系统返回手势会优先，改用通知栏那条「点此打开控制面板」。
- 确认面板本身没问题：用通知入口或主面板里的按钮，能正常操作说明只是入口问题。

### 4. 电脑关机了，手机没反应

**先看电脑端有没有收到关机事件**（这是整条链路的起点）：

```powershell
# ① 电脑端能不能订阅 1074（关机事件）：返回里 "canSubscribe1074": true 才是好的
curl.exe -s http://127.0.0.1:8766/api/status

# ② 系统日志里到底有没有 1074
Get-WinEvent -FilterHashtable @{LogName='System'; Id=1074} -MaxEvents 5 | Format-Table TimeCreated -AutoSize
```

- ① 是 `false` → 用**管理员身份**重新启动 `DeskLinkAgent.exe`（订阅系统日志要权限）：托盘右键「退出」，再右键 exe「以管理员身份运行」。
- ② 有 1074 但手机没动 → 手机与电脑的连接断了：看面板是不是「离线」；断链 8 秒后手机会自己按「电脑没了」处理（冻结 + 回面板），这也算兜底成功。
- ② 没有 1074 → 这台电脑不是「正常关机」（长按电源键、拔电、蓝屏都不产生 1074），见「已知限制」第 1、2 条。
  |   |   |
  | - | - |
- 想验手机这一侧是否正常：控制台 → 日志，或 `adb logcat -d | findstr "power.off"`，正常会看到收到 `power.off` 后 2 秒内开始冻结。


### 5. 重启手机后配置丢了 / 服务不自启

```powershell
# ① 配置还在不在（能列出 datastore 文件就说明没丢）
adb shell "run-as com.mmmikuuu.desklink ls -l files/datastore"

# ② 服务自启了吗
adb shell "dumpsys activity services com.mmmikuuu.desklink | grep ServiceRecord"

# ③ 是不是被 force-stop 过（stopped=true 会吞掉开机广播）
adb shell "dumpsys package com.mmmikuuu.desklink | grep -o 'stopped=[a-z]*'"
```

- ① 列不出文件 → 配置真丢了：重新扫码导入（30 秒的事）。注意 `adb install -r` 重装后权限会被清，但配置一般还在。
- ② 没有 ServiceRecord → 自启动被系统拦了：重做第 ⑦ 步；小米的自启动管理必须允许。
- ③ `stopped=true` → 手动打开一次 App 就清掉了（`am force-stop` 或「强行停止」会留这个标记，它跨重启保留，导致开机广播收不到）。
- 还有一种「配置在、但连不上」：token 变了（电脑端点过「生成」）→ 手机侧重新扫码。

---

## 它不做什么

（照抄 `任务书.md` §19，一条不多一条不少）

- iOS/macOS/Linux 端。
- 外网穿透/远程唤醒（仅局域网）。
- 手机解锁/锁屏密码逻辑（前提无密码）。
- 性能悬浮窗实际 UI 与数据采集（仅预留）。
- 性能历史曲线。
- 悬浮窗绝对层级控制。
- Afterburner 共享内存直读。
- 动画跳过入口、保护名单用户覆盖。
- Debug 事件的自动持久化与自动上传。
- 远程调试 / ADB 集成。

---


## 目录结构

```
android/     Android 客户端（Kotlin + Compose，minSdk 26 / targetSdk 34）
             界面：主面板、设置、悬浮面板 + 左边缘隐形热区、翻页时钟、过渡动画、Debug 只读页
             业务：CoreService（状态机唯一来源）、RootShell、冻结仲裁、WOL、端口探测
pc_agent/    Windows 端（Python 3.12 + aiohttp）
             8765 = 给手机的服务（WebSocket + /status），8766 = 只给本机的控制台网页
             还负责：托盘、开机自启、1074 关机事件监听、二维码生成
docs/        文档：SETUP（环境）、acceptance（验收索引）、工作流程/（逐卡任务书）、
             验收报告/（每张卡的真实输出与截图）、截图/（README 用的图）
scripts/     开发与打包脚本：check-env（环境自检）、build-exe（打文件夹版）、
             smoke-exe、adb-connect（无线调试）、make-icon、字体子集
dist/        构建产物（APK / exe / zip）。不入 Git，由上面的命令生成，发布走 Release 附件
```

---

## 已知限制

1. **硬断电不产生关机事件。** 长按电源键、拔插头、蓝屏都不会写 1074，手机收不到「关机」。兜底是**断链自愈**：手机 8 秒收不到电脑消息就判定电脑没了 → 冻结应用 → 回主面板（这条路径实测有效，见 90 报告 S7）。
2. **睡眠 ≠ 关机。** 电脑进入睡眠/休眠时网络栈会断，手机同样按「断链 8 秒」处理，表现为「电脑没了」；等你唤醒电脑、DeskLink 收到 `power.on` 才恢复。想让睡眠和关机区分开，需要额外的睡眠事件源，当前没做。
3. **`targetSdk` 不许升到 35。** 从 Android 15（API 35）起，`dataSync` 类型的前台服务有 **6 小时/天** 的运行上限，且**禁止**开机自启——这两条正好掐死本项目的保活链路（F-22）。所以 `targetSdk` 固定 34，别顺手升。
4. **必须 root。** `pm suspend` 冻结、`input keyevent` 亮灭屏、ICMP ping 全走 `su`。没 root 就是「能连上、什么也做不了」。
5. **端口是固定的 8765 / 8766。** 撞上别的程序就改 `config.json` 的 `port`（手机侧 WS 端口同步改）；控制台端口写死在代码里。
6. **入口是隐形的。** 面板入口是一条 20dp 宽、整屏高、完全透明的左边缘热区，不是看得见的小条；主面板自身在前台时它还会主动隐藏。找不到入口就用通知栏那条常驻通知。
7. **单文件版 exe 已废弃，只发文件夹版。** 单文件版每次启动会把运行时解到 `%TEMP%`，临时目录不可写时报 `Could not create temporary directory!`；文件夹版（onedir）没有这个问题，也不需要管理员。电脑端请用 `dist\DeskLinkAgent\` 文件夹或 `DeskLinkAgent-onedir.zip`，**不要找单文件 exe**。

---

## 从源码构建（开发者）

### 环境

| 东西          | 本机实测位置              | 说明                                                                                                      |
| ----------- | ------------------- | ------------------------------------------------------------------------------------------------------- |
| JDK 17      | `<JDK_HOME>\17`        | `android/gradle.properties` 里 `org.gradle.java.home` 指过去，不依赖系统 `JAVA_HOME`                              |
| Android SDK | `<ANDROID_SDK>\Sdk`    | 需要 `platforms;android-34`、`build-tools;34.0.0`、`platform-tools`；`android/local.properties` 里写 `sdk.dir` |
| Python      | 3.12.10，项目内 `.venv` | `py -3.12 -m venv .venv` → `.venv\Scripts\python.exe -m pip install -r pc_agent\requirements.txt`       |
| adb         | `<PLATFORM_TOOLS>` | 手机开「USB 调试」或「无线调试」                                                                                      |

一条命令自检（不通过会逐条列出来）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\check-env.ps1
```

### 打 APK

```powershell
cd android
.\gradlew.bat :app:assembleDebug
```

产物 `android\app\build\outputs\apk\debug\app-debug.apk`（本机 **11,853,639 字节**，版本 `0.14.0` / `versionCode 14`）。

`.\gradlew.bat :app:assembleRelease` 也能过（`BUILD SUCCESSFUL`），但仓库里**没有配签名**，产物是 `app-release-unsigned.apk`（8,793,873 字节），`apksigner verify` 会报 `DOES NOT VERIFY / Missing META-INF/MANIFEST.MF` —— **装不上**。要正式包就自己加 `signingConfig`。

### 跑测试

```powershell
cd pc_agent
..\.venv\Scripts\python.exe -m pytest -q
```

预期 `70 passed`（PC 端）。Android 单测：`cd android; .\gradlew.bat test`。

> 如果本机 8766 被别的程序占着，`test_ui_routes.py` 里有一条绑定固定端口 8766 的用例会失败（`PermissionError ... 10013`），先释放 8766 再跑。

### 打 PC 端 exe

文件夹版（**推荐**，双击 `dist\DeskLinkAgent\DeskLinkAgent.exe`）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-exe.ps1
```

产出 `dist\DeskLinkAgent\`（exe + `_internal\`，共 104 个文件，exe **4,366,401 字节**）、免安装包 `dist\DeskLinkAgent-onedir.zip`。注意：**exe 必须和 `_internal\` 待在一起**，只拷 exe 跑不起来。

上面这条命令**只产文件夹版**，不会再有单文件 exe：脚本只调 `pc_agent\desklink.spec`（里面是
`EXE(exclude_binaries=True)` + `COLLECT`），打完先核对「exe + `_internal\` 都在」，结尾再检查一遍
`dist\` 根目录有没有残留的单文件 exe。（`pc_agent\desklink-onefile.spec` 是 v0.12 之前的历史文件，
留在仓库里只为留痕，**不要再拿它打包**。）

> PyInstaller 只是**打包工具**，不是运行时依赖：装它用 `pip install -r pc_agent\requirements-build.txt`，产物运行不需要 Python。

### 打包产物

| 产物                                                 | 怎么来                       | 进 Git 吗                               |
| -------------------------------------------------- | ------------------------- | ------------------------------------- |
| `dist\MMMIKUUU-0.14.0-debug.apk`                   | `assembleDebug` 后复制改名     | ❌ 不进（`.gitignore` 排除 `dist/`、`*.apk`） |
| `dist\DeskLinkAgent\` + `DeskLinkAgent-onedir.zip` | `scripts\build-exe.ps1`   | ❌ 不进                                  |

**没有「单文件 exe」这一项**——已废弃，`dist\` 里也不该出现（出现就是旧版本残留，删掉）。
`dist\_deprecated\` 只放被下线的旧产物，永远不发布。

**产物一律不入库**，发布时挂在 GitHub Release 附件里。仓库里只放源码、脚本和文档。

---

## 版本号怎么读

三个数字不是一回事，别以为装错了：

| 数字                  | 本版值                      | 从哪看                                                                                            |
| ------------------- | ------------------------ | ---------------------------------------------------------------------------------------------- |
| 手机端版本               | `0.14.0`（versionCode 14） | 手机 设置 → 应用管理 → MMMIKUUU；或 `adb shell dumpsys package com.mmmikuuu.desklink \| findstr version` |
| 电脑端文件版本             | `0.1.0`                  | 右键 `DeskLinkAgent.exe` → 属性 → 详细信息                                                             |
| 接口版本 `agentVersion` | `1.0`                    | `curl http://127.0.0.1:8766/api/status` 的返回里                                                   |

`agentVersion` 是**协议/接口**的版本（握手时上报），跟文件版本各自独立演进。

---

## 文档

| 文档                                       | 内容                                  |
| ---------------------------------------- | ----------------------------------- |
| [任务书.md](任务书.md)                         | 技术设计书 v1.2：字段名、状态机、协议的唯一权威来源        |
| [PLAN.md](PLAN.md)                       | 实施计划（任务卡、契约、验收口径）                   |
| [FEASIBILITY.md](FEASIBILITY.md)         | 可行性复核与 F-01…F-22 问题清单               |
| [docs/SETUP.md](docs/SETUP.md)           | 环境安装（SDK / Python / 真机 / 防火墙 / WOL） |
| [docs/acceptance.md](docs/acceptance.md) | 验收索引：每张卡判据 + 指向 `docs/验收报告/` 的真实输出  |
| [docs/工作流程/](docs/工作流程/)                 | 逐卡任务书（含提示词与验收标准）                    |
| [docs/验收报告/](docs/验收报告/)                 | 每张卡的验收报告与真机截图                       |

## 许可

源码用于个人自用与学习。第三方组件许可见各自仓库（Kotlin/Compose、aiohttp、pystray、pywin32、zxing、霞鹜文楷等），分发前请自行核对。
