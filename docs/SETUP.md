# 开工前置条件与安装指南

> 对应 `PLAN.md` §2（E1–E8）与 T0.1。本文件随环境变化更新；`scripts\check-env.ps1` 是自动化的同一份清单。
> 判定标准：`check-env.ps1` 退出码 0 且 `RESULT: PASS`，才允许开始编码。

## 一、当前状态（2026-11-11 实测）

| 编号 | 条件 | 状态 | 说明 |
|---|---|---|---|
| E1 | 已 root 真机、Android 12+、无锁屏密码 | ❌ 未闭环 | `adb` 36.0.1 可用（`<PLATFORM_TOOLS>`），`adb devices` 列表为空 |
| E2 | Android SDK（platform 34 / build-tools 34.0.0 / platform-tools） | ❌ 未闭环 | 只有独立 platform-tools，无 SDK、无 `sdkmanager` |
| E3 | JDK 17 | ✅ 已满足 | `<JDK_HOME>\17`（17.0.12）；`JAVA_HOME` 仍指向 22，构建时用 `gradle.properties` 覆盖 |
| E4 | Python 3.11 + aiohttp/pystray/pywin32/pytest | ❌ 未闭环 | 仅 0 字节 Store 别名桩 |
| E5 | 同局域网 + 防火墙放行 8765/TCP | ⚠️ 待办 | 规则未加，需管理员 shell |
| E6 | WOL（BIOS + 网卡 + 有线 + MAC/广播地址） | ⚠️ 待你确认 | 非管理员读不到网卡信息 |
| E7 | 桌搭应用清单 | ⏳ 不急 | 设置页里选，无需提前准备 |
| E8 | 8765/TCP 空闲 | ✅ 已满足 | 无监听 |

附加状态：Gradle 8.14.3 / 8.2 已在 `~/.gradle` 缓存；Git 已就绪（仓库已初始化）。

## 二、你要做的（按顺序）

### 1. Android SDK（P0，E2）

方案 A —— Android Studio（推荐，自带 SDK Manager 与 JDK）：

1. 安装 Android Studio；
2. SDK Manager → SDK Platforms 勾 **Android 14.0 (API 34)**；SDK Tools 勾 **Android SDK Build-Tools 34**、**Android SDK Platform-Tools**；
3. SDK 路径通常为 `%LOCALAPPDATA%\Android\Sdk`。

方案 B —— 只要命令行：

```powershell
# 下载 commandlinetools-win-*.zip，解压到 <ANDROID_SDK>\Sdk\cmdline-tools\latest
cd <ANDROID_SDK>\Sdk\cmdline-tools\latest\bin
.\sdkmanager.bat "platform-tools" "platforms;android-34" "build-tools;34.0.0"
.\sdkmanager.bat --licenses   # 全部 y
```

验收：`<ANDROID_SDK>\Sdk\platforms\android-34\android.jar` 与 `<ANDROID_SDK>\Sdk\build-tools\34.0.0\aapt2.exe` 都存在。

> 首次构建还要联网拉 AGP / Kotlin / Compose 依赖（约 300–500MB）。本机代理 `127.0.0.1:7897` 对受限终端返回 403，所以**第一次构建请在你自己的终端或 Android Studio 里跑**，把 Gradle 缓存灌满，之后我这边才能离线复现构建。

### 2. Python 3.11（P0，E4）

1. 从 python.org 安装 3.11.x，勾选 **Add python.exe to PATH** 与 **py launcher**；
2. 装依赖：

```powershell
py -3.11 -m pip install --upgrade pip
py -3.11 -m pip install aiohttp pystray pywin32 pillow pytest
py -3.11 -c "import aiohttp, pystray, win32api; print('ok')"
```

> 不要用 Microsoft Store 版；它会留下 0 字节别名桩，`python -c` 静默无输出。

### 3. 真机（P0，E1；P3 前必须闭环）

1. 开发者选项 → USB 调试打开；
2. USB 连接电脑，手机上允许 RSA 指纹；
3. `adb devices` 出现 `<序列号> device`；
4. `adb shell su -c id` 返回 `uid=0(root) gid=0(root)`；
5. 手机**清除锁屏密码**（设计书前置条件）。

### 4. 防火墙（P1 前，管理员 PowerShell）

```powershell
netsh advfirewall firewall add rule name="DeskLink 8765" dir=in action=allow protocol=TCP localport=8765
```

### 5. WOL（P2 前，E6）

1. BIOS：开启 Wake on LAN / PME，关闭 ErP；
2. 设备管理器 → 网卡 → 高级：开启 *Wake on Magic Packet*；电源管理：允许此设备唤醒计算机；
3. **必须有线连接**，与手机同一网段；
4. 记下有线网卡 MAC（`getmac /v`）与广播地址（如 `<BROADCAST_IP>`）；
5. 用任意第三方 WOL 工具关机后唤醒成功一次 —— 先验网络和 BIOS，再判代码。

## 三、自检

```powershell
powershell -ExecutionPolicy Bypass -File scripts\check-env.ps1
```

全部通过时输出 `RESULT: PASS`；有阻塞项时退出码为 1 并逐条列出缺什么。

## 四、本机既有资源（不用再装）

| 资源 | 位置 | 用法 |
|---|---|---|
| JDK 17 | `<JDK_HOME>\17` | `android\gradle.properties` 里 `org.gradle.java.home` 指向它 |
| Gradle 发行版 | `~/.gradle/wrapper/dists/gradle-8.14.3-bin` | wrapper 可直接复用 |
| adb / fastboot | `<PLATFORM_TOOLS>` | 已能识别，等真机接入 |
| Git | 2.53 | 仓库已初始化，一卡一提交 |
