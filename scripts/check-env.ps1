# check-env.ps1 —— DeskLink 开工前置条件自检（任务 01 修订版，2026-11-12）
# 对应 docs/SETUP.md 与 PLAN.md §2 的 E1–E8；本脚本按本机真实情况判定，不是通用模板。
# 用法：powershell -ExecutionPolicy Bypass -File scripts\check-env.ps1
# 退出码：0 = 无阻塞项（输出 RESULT: PASS）；1 = 至少一项 FAIL
# 本脚本只读：不安装任何东西、不改任何环境变量、不动 JAVA_HOME。

$ErrorActionPreference = 'Continue'
$script:fail = 0
$script:warn = 0

function Ok([string]$m)   { Write-Host "[ OK ] $m" -ForegroundColor Green }
function Bad([string]$m)  { Write-Host "[FAIL] $m" -ForegroundColor Red;    $script:fail++ }
function Warn([string]$m) { Write-Host "[WARN] $m" -ForegroundColor Yellow; $script:warn++ }
function Info([string]$m) { Write-Host "       $m" -ForegroundColor DarkGray }
function Head([string]$m) { Write-Host ""; Write-Host "-- $m" -ForegroundColor Cyan }

$root = Split-Path -Parent $PSScriptRoot

# ---------------------------------------------------------------- E2 Android SDK
Head "E2 Android SDK（platforms;android-34 + build-tools;34.0.0 + platform-tools）"
# SDK 根目录优先读环境变量：本机路径属于个人信息，不写死在公开仓库里。
# 没设环境变量时用占位符，脚本会提示“目录不存在”，按 docs/SETUP.md 设好即可。
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT }
       elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME }
       else { '<ANDROID_SDK>' }
if (-not (Test-Path $sdk)) {
    Bad "Android SDK 目录不存在：$sdk"
    Info '安装方法见 docs/SETUP.md：先把 SDK 解压到任意目录（示例：<ANDROID_SDK>\cmdline-tools\latest），再把 ANDROID_SDK_ROOT 环境变量指向它，最后跑 sdkmanager'
} else {
    Info "SDK 根目录：$sdk"
    if (Test-Path (Join-Path $sdk 'platforms\android-34\android.jar')) { Ok 'platforms;android-34 已安装（android.jar 存在）' }
    else { Bad 'platforms;android-34 缺失（platforms\android-34\android.jar 不存在）' }
    if (Test-Path (Join-Path $sdk 'build-tools\34.0.0\aapt2.exe')) { Ok 'build-tools;34.0.0 已安装（aapt2.exe 存在）' }
    else { Bad 'build-tools;34.0.0 缺失（build-tools\34.0.0\aapt2.exe 不存在）' }
    if (Test-Path (Join-Path $sdk 'platform-tools\adb.exe')) { Ok 'platform-tools 已安装（adb.exe 存在）' }
    else { Bad 'platform-tools 缺失（platform-tools\adb.exe 不存在）' }
    # ANDROID_HOME 为空不算阻塞项，但工程 local.properties 会写死 sdk.dir，提前提示
    if ($env:ANDROID_HOME -and ($env:ANDROID_HOME.TrimEnd('\') -ne $sdk)) {
        Warn "ANDROID_HOME 指向 $env:ANDROID_HOME，与约定路径 $sdk 不一致（工程以 local.properties 为准）"
    }
}

# ---------------------------------------------------------------- E1 真机（adb 授权 + root）
Head "E1 adb + 已授权真机（USB 调试 / 无线调试 + root）"
$adb = $null
$sdkAdb = $null
if (Test-Path $sdk) { $sdkAdb = Join-Path $sdk 'platform-tools\adb.exe' }
$pathAdb = (Get-Command adb -ErrorAction SilentlyContinue).Source
# 只认 SDK 自带的 adb 与 PATH 里的 adb；不再写死某个盘符下的解压目录
foreach ($p in @($sdkAdb, $pathAdb)) {
    if ($p -and (Test-Path $p)) { $adb = $p; break }
}
if (-not $adb) {
    Bad 'adb.exe 找不到（SDK 的 platform-tools、PATH 都没有；可把 adb 所在目录加进 PATH）'
} else {
    Info "adb：$adb"
    # 解析 adb devices：序列号 + 状态列。无线设备的序列号形如 IPv4:端口，同样算 device。
    $rows = @()
    $raw = @(& $adb devices 2>$null)
    foreach ($line in $raw) {
        $t = "$line".Trim()
        if (-not $t -or $t -match '^List of devices') { continue }
        $parts = $t -split '\s+'
        if ($parts.Count -lt 2) { continue }
        $rows += [pscustomobject]@{ Serial = $parts[0]; State = $parts[1] }
    }
    $deviceRows = @($rows | Where-Object { $_.State -eq 'device' })
    $wifiRows = @($deviceRows | Where-Object { $_.Serial -match '^\d{1,3}(\.\d{1,3}){3}:\d+$' })
    # unauthorized / offline 仍然阻塞：它们既不算设备，也不许把 E1 放行。
    $badRows = @($rows | Where-Object { $_.State -eq 'offline' -or $_.State -eq 'unauthorized' -or $_.State -eq 'authorizing' })
    if ($deviceRows.Count -eq 0) {
        if ($badRows.Count -gt 0) {
            $badText = ($badRows | ForEach-Object { "$($_.Serial)=$($_.State)" }) -join '、'
            Bad "有设备但状态不是 device：$badText —— E1 未闭环（unauthorized/offline 仍算阻塞）"
            Info 'unauthorized：在手机上允许 RSA 指纹，或跑 scripts\adb-connect.ps1 -Pair 重新配对'
        } else {
            Bad '没有处于 device 状态的设备（USB / 无线都没有）—— E1 未闭环'
        }
        Info '无线调试：先点亮手机屏幕，再跑 scripts\adb-connect.ps1（端口变了也用它）'
        Info 'USB 调试：插线后在手机弹窗里允许 RSA 指纹'
    } else {
        if ($wifiRows.Count -gt 0) {
            Ok "$($deviceRows.Count) 台设备处于 device 状态（其中无线 $($wifiRows.Count) 台）"
        } else {
            Ok "$($deviceRows.Count) 台设备处于 device 状态"
        }
        $deviceRows | ForEach-Object { Info "$($_.Serial)`t$($_.State)" }
        # 无线设备也算通过，但端口会漂移：给出重跑入口。
        if ($wifiRows.Count -gt 0) {
            Info '无线设备已通过；无线端口变了就跑 scripts\adb-connect.ps1（自动发现新端口）'
        } else {
            Info '想改用无线：手机开无线调试后跑 scripts\adb-connect.ps1'
        }
        # 多设备时用 -s 指定，避免 getprop/su 报 "more than one device/emulator"（不改变判定语义）
        $serial = $deviceRows[0].Serial
        # 顺手记录机型与系统版本，方便核对 docs/优化提示词/01-通用规范.md §七
        $model = (& $adb -s $serial shell getprop ro.product.model 2>$null | Out-String).Trim()
        $sdkVer = (& $adb -s $serial shell getprop ro.build.version.sdk 2>$null | Out-String).Trim()
        if ($model) { Info "机型：$model    SDK：$sdkVer" }
        # root 检测：su -c id 需要在 8 秒内返回 uid=0，超时视为未授权（Magisk 弹窗没勾"记住选择"时的典型表现）
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = $adb
        $psi.Arguments = "-s $serial shell su -c id"
        $psi.UseShellExecute = $false
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $psi.CreateNoWindow = $true
        $proc = [System.Diagnostics.Process]::Start($psi)
        if ($proc.WaitForExit(8000)) {
            $out = ($proc.StandardOutput.ReadToEnd() + $proc.StandardError.ReadToEnd()).Trim()
            if ($out -match 'uid=0') { Ok "root 可用：$out" }
            else { Bad "su -c id 没有返回 uid=0：$out" }
        } else {
            try { $proc.Kill() } catch { }
            Bad 'su -c id 超时（8s）—— 检查手机上的 Magisk 授权弹窗'
        }
    }
}

# ---------------------------------------------------------------- E3 JDK 17
Head "E3 JDK 17"
# JDK 路径同样只从环境变量读，避免把本机安装目录写进公开仓库
$jdk = if ($env:JDK17_HOME) { $env:JDK17_HOME }
       elseif ($env:JAVA_HOME) { $env:JAVA_HOME }
       else { '<JDK_HOME>' }
if (Test-Path (Join-Path $jdk 'bin\java.exe')) {
    Ok "JDK 17 已存在：$jdk"
    Info '构建时由用户级 %USERPROFILE%\.gradle\gradle.properties 的 org.gradle.java.home 指定，本脚本不改系统 JAVA_HOME'
    if ($env:JAVA_HOME -and ($env:JAVA_HOME.TrimEnd('\') -ne $jdk.TrimEnd('\'))) {
        Info "提示：当前 JAVA_HOME=$env:JAVA_HOME（任务 02 会在工程内覆盖，不在这里改）"
    }
} else {
    Bad "JDK 17 不存在：$jdk\bin\java.exe"
    Info '把 JDK 17 解压到任意目录（示例：<JDK_HOME>），再把 JAVA_HOME 指向它即可'
}

# ---------------------------------------------------------------- E4 Python 3.12 + venv
Head "E4 Python 3.12 + 项目内 .venv 依赖"
$venvPy = Join-Path $root '.venv\Scripts\python.exe'
if (-not (Test-Path $venvPy)) {
    Bad ".venv 不存在：$venvPy"
    Info '创建：py -3.12 -m venv .venv'
} else {
    $ver = (& $venvPy -c "import sys;print('%d.%d.%d' % sys.version_info[:3])" 2>$null | Out-String).Trim()
    if ($ver -match '^3\.12\.') { Ok "venv Python 版本：$ver" }
    else { Bad "venv 里的 Python 不是 3.12.x：$ver" }
    # 只要求这三个能被导入（win32api 来自 pywin32），缺一即阻塞
    $missing = @()
    foreach ($mod in @('aiohttp', 'pystray', 'win32api')) {
        & $venvPy -c "import $mod" 2>$null
        if ($LASTEXITCODE -ne 0) { $missing += $mod }
    }
    if ($missing.Count -eq 0) {
        Ok '依赖可导入：aiohttp、pystray、win32api'
    } else {
        Bad ('缺少依赖：' + ($missing -join '、'))
        Info "$venvPy -m pip install aiohttp pystray pywin32 pillow pytest"
    }
    # pytest 是 pc_agent 测试用的，缺了只告警（不影响开工判定，但任务 01 验收会跑它）
    & $venvPy -c "import pytest" 2>$null
    if ($LASTEXITCODE -eq 0) { Info '（附加）pytest 可导入' } else { Warn '（附加）pytest 不可导入，pc_agent 的 14 个测试跑不了' }
}

# ---------------------------------------------------------------- E8 端口 8765
Head "E8 端口 8765 空闲"
$listen = $null
try { $listen = Get-NetTCPConnection -LocalPort 8765 -State Listen -ErrorAction Stop } catch { }
if ($listen) { Bad "8765 已被监听（pid $($listen[0].OwningProcess)），改 pcWsPort 或先停掉占用进程" }
else { Ok '8765/TCP 空闲' }

# ---------------------------------------------------------------- E5 防火墙
Head "E5 8765 防火墙放行规则"
try {
    $rule = netsh advfirewall firewall show rule name="DeskLink 8765" 2>&1 | Out-String
    if ($rule -match 'DeskLink 8765') { Ok '规则 "DeskLink 8765" 已存在' }
    else {
        Warn '未找到规则 "DeskLink 8765"'
        Info '管理员 shell 里执行：netsh advfirewall firewall add rule name="DeskLink 8765" dir=in action=allow protocol=TCP localport=8765'
    }
} catch { Warn "查询防火墙规则失败：$($_.Exception.Message)" }

# ---------------------------------------------------------------- E6 WOL
Head "E6 WOL / 网卡信息"
try {
    $macs = (getmac /v /fo csv 2>&1 | ConvertFrom-Csv) | Where-Object { $_.'Physical Address' -match '^([0-9A-Fa-f]{2}-){5}' }
    if ($macs) {
        Warn '下面只是网卡清单，需要人工确认哪块是有线网卡（WOL 必须有线）'
        $macs | ForEach-Object { Info ("{0}  {1}  {2}" -f $_.'Connection Name', $_.'Physical Address', $_.'Transport Name') }
    } else { Warn '读不到物理网卡 MAC（需要管理员权限）' }
} catch { Warn "getmac 失败：$($_.Exception.Message)" }
try {
    $pm = Get-NetAdapterPowerManagement -ErrorAction Stop | Select-Object Name, WakeOnMagicPacket
    $pm | ForEach-Object { Info ("电源管理 {0}：WakeOnMagicPacket={1}" -f $_.Name, $_.WakeOnMagicPacket) }
} catch { Warn '读不到网卡电源管理（需要管理员），请人工确认"允许此设备唤醒计算机"' }
Info '另外还需要：BIOS 开 Wake-on-LAN、关 ErP、有线连接，并用第三方 WOL 工具成功唤醒过一次'

# ---------------------------------------------------------------- Gradle 缓存
Head "Gradle 发行版缓存"
$dists = Get-ChildItem (Join-Path $env:USERPROFILE '.gradle\wrapper\dists') -ErrorAction SilentlyContinue
if ($dists) { $dists | ForEach-Object { Info $_.Name }; Ok 'wrapper 可离线解析；AGP/Kotlin/Compose 依赖仍需一次联网构建' }
else { Warn '没有缓存的 Gradle 发行版，首次构建要多下约 130MB' }

# ---------------------------------------------------------------- 仓库文档
Head "仓库文档"
$md = Get-ChildItem $root -Filter '*.md' -ErrorAction SilentlyContinue
if ($md) { $md | ForEach-Object { Info ("{0}  {1} 字节" -f $_.Name, $_.Length) } }
$hasPlan = @($md | Where-Object { $_.Name -eq 'PLAN.md' }).Count -gt 0
if ($hasPlan) { Ok 'PLAN.md 存在' } else { Bad 'PLAN.md 缺失' }

# ---------------------------------------------------------------- 权限
Head "当前 shell 权限"
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if ($isAdmin) { Ok '当前是管理员' } else { Warn '非管理员：防火墙规则与网卡查询需要管理员' }

# ---------------------------------------------------------------- 汇总
Write-Host ""
if ($script:fail -eq 0) {
    Write-Host "RESULT: PASS ($($script:warn) warning(s))" -ForegroundColor Green
    exit 0
}
Write-Host "RESULT: $($script:fail) blocking item(s), $($script:warn) warning(s)" -ForegroundColor Red
exit 1
