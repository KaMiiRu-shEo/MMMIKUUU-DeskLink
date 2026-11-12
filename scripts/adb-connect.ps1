# adb-connect.ps1 —— 无线调试一键连接（任务 01A，2026-11-12）
#
# 用途：发现手机当前的无线调试端口 → adb connect → 等 2 秒 → 校验状态确实是 device。
#
# 设计约束（与任务书硬性要求一一对应）：
#   1) 不写死任何 IP / 端口，地址一律运行时用 `adb mdns services` 发现；
#   2) 不输出、不落盘配对码 / token；-Pair 时配对码只输入给 adb 自己；
#   3) 幂等：已经连着 device 时直接退出 0，不会重连出第二个设备条目；
#   4) 不写 ADB_* 环境变量、不改 PATH、不改 adb 的全局设置。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File scripts\adb-connect.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\adb-connect.ps1 -Pair
#
# 退出码：
#   0 = 已经有 device 状态的无线设备，或本次连接成功
#   1 = 失败（会打印三条中文排查建议）
#
# 实测提示（2026-11-12）：手机息屏/休眠后会停发 mDNS 广播，`adb mdns services`
# 会变成空列表；先点亮并解锁手机屏幕（或打开「无线调试」页面），再跑本脚本即可。

param(
    [switch]$Pair
)

$ErrorActionPreference = 'Continue'

# ---------------------------------------------------------------- 输出小工具
function Ok([string]$m)   { Write-Host "[ OK ] $m" -ForegroundColor Green }
function Bad([string]$m)  { Write-Host "[FAIL] $m" -ForegroundColor Red }
function Warn([string]$m) { Write-Host "[WARN] $m" -ForegroundColor Yellow }
function Info([string]$m) { Write-Host "       $m" -ForegroundColor DarkGray }
function Head([string]$m) { Write-Host ""; Write-Host "-- $m" -ForegroundColor Cyan }

# ---------------------------------------------------------------- 找 adb
# 只读查找，不设置任何环境变量、不改 PATH。顺序与 scripts\check-env.ps1 保持一致。
function Find-Adb {
    $candidates = @()
    if ($env:ANDROID_SDK_ROOT) { $candidates += (Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe') }
    if ($env:ANDROID_HOME)     { $candidates += (Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe') }
    $candidates += '<ANDROID_SDK>\Sdk\platform-tools\adb.exe'
    $candidates += '<PLATFORM_TOOLS>\adb.exe'
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd -and $cmd.Source) { $candidates += $cmd.Source }
    foreach ($p in $candidates) {
        if ($p -and (Test-Path $p)) { return $p }
    }
    return $null
}

# ---------------------------------------------------------------- 读 adb devices
# 返回对象数组：Serial / State / Wireless（序列号形如 IPv4:端口 即视为无线设备）。
# 只认 adb 的固定状态词，避免把 daemon 启动提示当成设备行。
function Get-DeviceRows {
    param([string]$Adb)
    $rows = @()
    $lines = @(& $Adb devices 2>$null)
    foreach ($line in $lines) {
        $t = "$line".Trim()
        if (-not $t) { continue }
        if ($t -match '^List of devices') { continue }
        $parts = $t -split '\s+'
        if ($parts.Count -lt 2) { continue }
        $state = $parts[1]
        if ($state -notmatch '^(device|offline|unauthorized|authorizing|recovery|sideload|bootloader)$') { continue }
        $rows += [pscustomobject]@{
            Serial   = $parts[0]
            State    = $state
            Wireless = ($parts[0] -match '^\d{1,3}(\.\d{1,3}){3}:\d+$')
        }
    }
    return @($rows)
}

# ---------------------------------------------------------------- 已经连着吗
# 幂等的第一道闸：只要有一台 device（优先无线），就直接返回它，后续不再 connect。
# USB 也算“已经连着”，避免插着线跑脚本时又连出一个无线条目。
function Get-ReadyDevice {
    param([string]$Adb)
    $rows = @(Get-DeviceRows -Adb $Adb)
    foreach ($r in $rows) {
        if ($r.Wireless -and $r.State -eq 'device') { return $r }
    }
    foreach ($r in $rows) {
        if ((-not $r.Wireless) -and $r.State -eq 'device') { return $r }
    }
    return $null
}

# ---------------------------------------------------------------- 成功输出
function Show-Connected {
    param([string]$Adb, [object]$Device, [switch]$Already)
    Write-Host ""
    if ($Already) { Ok "已连接，无需操作" }
    else { Ok "连接成功（已等 2 秒并校验为 device）" }
    Write-Host "设备地址（可直接复制）：" -ForegroundColor Yellow
    Write-Host $Device.Serial -ForegroundColor Cyan
    Write-Host "adb devices 结论：$($Device.Serial)  $($Device.State)"
    Info "后续 adb 命令可直接用，例如：adb -s $($Device.Serial) shell getprop ro.product.model"
}

# ---------------------------------------------------------------- 发现端口
# 从 `adb mdns services` 里抓 _adb-tls-connect._tcp 那一行的 IP:端口。
# mDNS 广播有延迟，最多试 8 次、每次间隔 2 秒；页面/屏幕刚唤醒、手机刚重启时尤其需要等。
function Get-MdnsTargets {
    param([string]$Adb)
    $targets = @()
    for ($i = 1; $i -le 8; $i++) {
        $lines = @(& $Adb mdns services 2>$null)
        foreach ($line in $lines) {
            $t = "$line".Trim()
            # 形如：adb-a7533d43-A2Z6hY  _adb-tls-connect._tcp  <手机IP>:<端口>
            if ($t -match '_adb-tls-connect\._tcp\s+(\S+)') {
                $addr = $Matches[1]
                if (($addr -match ':\d+$') -and ($targets -notcontains $addr)) {
                    $targets += $addr
                }
            }
        }
        if ($targets.Count -gt 0) { break }
        if ($i -lt 8) {
            Info "第 $i 次没发现无线调试地址，2 秒后重试（mDNS 广播可能还没出来）..."
            Start-Sleep -Seconds 2
        }
    }
    return @($targets)
}

# ---------------------------------------------------------------- 连接单个地址
# 连上后必须等 2 秒再查状态；offline 时断开重连一次（常见于端口刚变化或手机刚唤醒）。
function Connect-Target {
    param([string]$Adb, [string]$Target)

    # 若列表里已有这个地址但不是 device（offline/unauthorized），先断开旧条目，
    # 否则 adb 会回 "already connected" 而状态仍是 offline。
    $rows = @(Get-DeviceRows -Adb $Adb)
    foreach ($r in $rows) {
        if ($r.Serial -eq $Target -and $r.State -ne 'device') {
            Info "先断开旧条目：$Target（当前 $($r.State)）"
            & $Adb disconnect $Target 2>$null | Out-Null
            Start-Sleep -Milliseconds 500
        }
    }

    for ($try = 1; $try -le 2; $try++) {
        Head "连接 $Target（第 $try 次）"
        $out = @(& $Adb connect $Target 2>&1)
        foreach ($line in $out) { Info "$line" }

        # 任务要求：连接后等 2 秒再查 adb devices，避免把瞬时的 offline 当成功。
        Start-Sleep -Seconds 2
        $dev = $null
        foreach ($r in (Get-DeviceRows -Adb $Adb)) {
            if ($r.Serial -eq $Target) { $dev = $r; break }
        }
        if ($dev -and $dev.State -eq 'device') { return $dev }
        if ($dev) { Info "当前状态：$($dev.State)（不是 device）" }
        else { Info 'adb devices 里没有这个地址' }

        if ($dev -and $dev.State -eq 'offline' -and $try -lt 2) {
            Info 'offline：断开后重连一次'
            & $Adb disconnect $Target 2>$null | Out-Null
            Start-Sleep -Seconds 1
            continue
        }
        break
    }
    return $null
}

# ---------------------------------------------------------------- 配对模式
# 配对端口和无线调试端口不是同一个，而且不在 mDNS 广播里，所以让使用者从手机页面抄。
# 6 位配对码只输入给 adb 自己的提示符，本脚本不读取、不回显、不落盘。
function Invoke-PairFlow {
    param([string]$Adb)
    Head "配对模式（-Pair）"
    Write-Host "请在手机上操作：设置 → 开发者选项 → 无线调试 → 使用配对码配对设备。"
    Write-Host "页面上会显示两样东西："
    Write-Host "  1) 配对用的 IP:端口（注意：不是无线调试那个端口）"
    Write-Host "  2) 6 位配对码"
    Write-Host ""
    $pairAddr = Read-Host "请输入手机上显示的配对 IP:端口（只输入地址，不要输入配对码）"
    $pairAddr = "$pairAddr".Trim()
    if ($pairAddr -notmatch '^\d{1,3}(\.\d{1,3}){3}:\d{1,5}$') {
        Bad "配对地址格式不对：$pairAddr"
        Info '应为 IP:端口，例如 <手机IP>:<配对端口>；配对码是下一步才输入。'
        return $false
    }
    Write-Host ""
    Write-Host "接下来 adb 会要求输入 6 位配对码；请直接输入，输入过程由 adb 处理。" -ForegroundColor Yellow
    Write-Host "本脚本不会保存、回显或记录配对码。" -ForegroundColor Yellow
    & $Adb pair $pairAddr
    if ($LASTEXITCODE -ne 0) {
        Bad "配对失败（adb pair 退出码 $LASTEXITCODE）"
        Info '确认手机上的配对窗口还开着、IP:端口抄对了；配对码输错要关掉窗口重新点一次。'
        return $false
    }
    Ok '配对成功（配对码未记录）'
    Start-Sleep -Seconds 2
    return $true
}

# ---------------------------------------------------------------- 失败输出
# 三条排查建议 + 未配对时的 -Pair 提示；退出码固定 1。
function Show-Failure {
    param([string]$Adb, [string]$Reason)
    Write-Host ""
    Bad $Reason
    Write-Host ""
    Write-Host "请按顺序排查（三条）：" -ForegroundColor Yellow
    Write-Host "  1. 手机「无线调试」是否还开着：设置 → 开发者选项 → 无线调试。"
    Write-Host "     注意：手机息屏/休眠后会停发 mDNS 广播；先点亮并解锁屏幕，最好把「无线调试」页面打开，再重跑本脚本。"
    Write-Host "  2. 手机和电脑是否连在同一个 Wi-Fi / 同一网段（访客网络、不同 SSID 都不行）。"
    Write-Host "  3. 路由器是否开了「AP 隔离 / 客户端隔离」；开了设备之间不能互访，需要关掉或加白名单。"
    Write-Host ""
    Write-Host "如果是新电脑，或手机提示「未配对 / 撤销授权」，请加 -Pair 重新运行：" -ForegroundColor Yellow
    Write-Host "  powershell -ExecutionPolicy Bypass -File scripts\adb-connect.ps1 -Pair" -ForegroundColor Cyan
    if ($Adb) {
        Write-Host ""
        Write-Host "当前 adb devices：" -ForegroundColor Yellow
        $lines = @(& $Adb devices 2>$null)
        foreach ($line in $lines) {
            if ("$line".Trim()) { Write-Host "  $line" }
        }
    }
    exit 1
}

# ================================================================ 主流程
$adb = Find-Adb
if (-not $adb) {
    Write-Host ""
    Bad '找不到 adb.exe（<ANDROID_SDK>\Sdk\platform-tools、<PLATFORM_TOOLS>、PATH 都没有）'
    Info '安装方法见 docs/SETUP.md；本脚本不会改 PATH。'
    exit 1
}
Info "adb：$adb"

# 第一道闸：已经连着 device（无线优先，USB 也算）就直接退出，保证幂等。
$ready = Get-ReadyDevice -Adb $adb
if ($ready) {
    Show-Connected -Adb $adb -Device $ready -Already
    if (-not $ready.Wireless) { Info '当前是 USB 连接；要改用无线，请拔线后重跑本脚本。' }
    exit 0
}

# 需要时先配对，配对成功后再走正常的“发现 → 连接 → 校验”。
if ($Pair) {
    if (-not (Invoke-PairFlow -Adb $adb)) {
        Show-Failure -Adb $adb -Reason '配对没有成功，无线调试还没连上'
    }
}

# 第二道闸：运行时发现端口，不依赖任何写死的地址。
Info '正在用 adb mdns services 发现无线调试端口（手机需保持亮屏）...'
$targets = @(Get-MdnsTargets -Adb $adb)
if ($targets.Count -eq 0) {
    Show-Failure -Adb $adb -Reason '没有发现无线调试设备（adb mdns services 里没有 _adb-tls-connect._tcp 条目）'
}

Head "发现 $($targets.Count) 个无线调试地址"
foreach ($t in $targets) { Info $t }

foreach ($target in $targets) {
    $dev = Connect-Target -Adb $adb -Target $target
    if ($dev) {
        Show-Connected -Adb $adb -Device $dev
        Write-Host ""
        Info '手机重启 / 端口变化 / 掉线后，重跑本脚本即可。'
        exit 0
    }
}

# 所有地址都没进 device：把最后状态带进失败信息。
$last = @(Get-DeviceRows -Adb $adb | Where-Object { $_.Wireless } | ForEach-Object { "$($_.Serial)=$($_.State)" }) -join '、'
if (-not $last) { $last = '（无线设备条目）' }
Show-Failure -Adb $adb -Reason "发现了 $($targets.Count) 个地址，但都没能进入 device 状态：$last"
