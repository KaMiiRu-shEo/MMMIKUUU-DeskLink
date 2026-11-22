# adb-connect.ps1 —— 无线调试一键连接（任务 01A 建立，2026-11-22 升级为多级发现）
#
# 用途：找到手机当前的无线调试端口 → adb connect → 等 2 秒 → 校验状态确实是 device。
#
# 为什么升级（2026-11-22 实测）：
#   无线调试的端口每次开关/重启都会变，手机 IP 也会漂；mDNS 在息屏后还会停广播。
#   只认 mDNS 的旧版会「干等到超时」或「拿过期地址连错」。现在按四级顺序找：
#     ① 缓存地址（.tmp\adb-target.txt，连成功一次就记住）
#     ② mDNS 广播（adb mdns services，最多等 ~10 秒）
#     ③ 已知 IP 的 5555 端口（若曾执行过 adb tcpip 5555）
#     ④ 已知 IP 的 TLS 端口段扫描（30000–50000，仅最后手段，约 20 秒）
#
# 设计约束（与任务书硬性要求一一对应）：
#   1) 不写死任何 IP / 端口；缓存只来自「本次真的连上过」的地址；
#   2) 不输出、不落盘配对码 / token；-Pair 时配对码只输入给 adb 自己；
#   3) 幂等：已经连着 device 时直接退出 0，不会重连出第二个设备条目；
#   4) 不写 ADB_* 环境变量、不改 PATH、不改 adb 的全局设置。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File scripts\adb-connect.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\adb-connect.ps1 -Pair
#   powershell -ExecutionPolicy Bypass -File scripts\adb-connect.ps1 -Scan      # 额外扫 30000-50000 端口（慢，约 1-2 分钟/IP）
#
# 退出码：
#   0 = 已经有 device 状态的无线设备，或本次连接成功
#   1 = 失败（会打印排查建议）
#
# 想手工指定地址（例如手机页面显示的 IP:端口）：
#   把那一行写进 .tmp\adb-target.txt（只写一行，例如 192.168.1.4:42615），再跑本脚本。

param(
    [switch]$Pair,
    [switch]$Scan
)

$ErrorActionPreference = 'Continue'

# ---------------------------------------------------------------- 输出小工具
function Ok([string]$m)   { Write-Host "[ OK ] $m" -ForegroundColor Green }
function Bad([string]$m)  { Write-Host "[FAIL] $m" -ForegroundColor Red }
function Warn([string]$m) { Write-Host "[WARN] $m" -ForegroundColor Yellow }
function Info([string]$m) { Write-Host "       $m" -ForegroundColor DarkGray }
function Head([string]$m) { Write-Host ""; Write-Host "-- $m" -ForegroundColor Cyan }
# ---------------------------------------------------------------- 带超时的 adb 调用
# 为什么不能直接 `& adb ...` 或读管道：
#   adb.exe 启动守护进程后自己退出，但守护进程会继承 stdout 句柄，
#   于是 ReadToEnd 永远等不到 EOF → 整条脚本假死（2026-11-22 踩过）。
# 做法：把输出重定向到临时文件，超时就杀进程，再从文件读。
function Invoke-AdbLines {
    param([string]$Adb, [string]$Arguments, [int]$TimeoutMs = 8000)
    $tag = [guid]::NewGuid().ToString('N').Substring(0, 8)
    $outFile = Join-Path $env:TEMP "adb-out-$tag.txt"
    $errFile = Join-Path $env:TEMP "adb-err-$tag.txt"
    try {
        $proc = Start-Process -FilePath $Adb -ArgumentList $Arguments -NoNewWindow -PassThru `
            -RedirectStandardOutput $outFile -RedirectStandardError $errFile -ErrorAction Stop
        $exited = $proc.WaitForExit($TimeoutMs)
        if (-not $exited) {
            try { $proc.Kill() } catch { }
            return @('__TIMEOUT__')
        }
        $all = ''
        if (Test-Path $outFile) { $all += (Get-Content $outFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue) }
        if (Test-Path $errFile) { $all += "`n" + (Get-Content $errFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue) }
        return @(("$all") -split "`r?`n" | Where-Object { $_ -ne '' })
    } catch {
        return @('__ERROR__ ' + $_.Exception.Message)
    } finally {
        Remove-Item $outFile, $errFile -Force -ErrorAction SilentlyContinue
    }
}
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
# ---------------------------------------------------------------- 缓存地址
# 缓存只记「真的连上过 device」的地址；失败时不会被写脏。
$RepoRoot   = Split-Path -Parent $PSScriptRoot
$CacheDir   = Join-Path $RepoRoot '.tmp'
$CacheFile  = Join-Path $CacheDir 'adb-target.txt'

function Get-CachedTarget {
    if (-not (Test-Path $CacheFile)) { return $null }
    $line = (Get-Content $CacheFile -Encoding UTF8 -ErrorAction SilentlyContinue | Select-Object -First 1)
    $line = "$line".Trim()
    if ($line -match '^\d{1,3}(\.\d{1,3}){3}:\d{1,5}$') { return $line }
    return $null
}

function Save-CachedTarget {
    param([string]$Target)
    if ($Target -notmatch '^\d{1,3}(\.\d{1,3}){3}:\d{1,5}$') { return }
    try {
        if (-not (Test-Path $CacheDir)) { New-Item -ItemType Directory -Path $CacheDir -Force | Out-Null }
        Set-Content -Path $CacheFile -Value $Target -Encoding UTF8
    } catch { }
}

# ---------------------------------------------------------------- 读 adb devices
function Get-DeviceRows {
    param([string]$Adb)
    $rows = @()
    $lines = @(Invoke-AdbLines -Adb $Adb -Arguments 'devices' -TimeoutMs 8000)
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

function Get-ReadyDevice {
    param([string]$Adb)
    $rows = @(Get-DeviceRows -Adb $Adb)
    foreach ($r in $rows) { if ($r.Wireless -and $r.State -eq 'device') { return $r } }
    foreach ($r in $rows) { if ((-not $r.Wireless) -and $r.State -eq 'device') { return $r } }
    return $null
}

function Show-Connected {
    param([string]$Adb, [object]$Device, [switch]$Already)
    Write-Host ""
    if ($Already) { Ok "已连接，无需操作" }
    else { Ok "连接成功（已等 2 秒并校验为 device）" }
    Write-Host "设备地址（可直接复制）：" -ForegroundColor Yellow
    Write-Host $Device.Serial -ForegroundColor Cyan
    Write-Host "adb devices 结论：$($Device.Serial)  $($Device.State)"
    Info "后续 adb 命令可直接用，例如：adb -s $($Device.Serial) shell getprop ro.product.model"
    Info "地址已缓存到 .tmp\adb-target.txt，下次优先用它。"
}

# ---------------------------------------------------------------- ① 缓存 / ② mDNS
function Get-MdnsTargets {
    param([string]$Adb)
    $targets = @()
    # 5 次 × 2 秒：够等屏幕刚唤醒时的广播，又不至于让整条命令卡太久（后面还有兜底）。
    for ($i = 1; $i -le 5; $i++) {
        $lines = @(Invoke-AdbLines -Adb $Adb -Arguments 'mdns services' -TimeoutMs 8000)
        foreach ($line in $lines) {
            $t = "$line".Trim()
            if ($t -match '_adb-tls-connect\._tcp\s+(\S+)') {
                $addr = $Matches[1]
                if (($addr -match ':\d+$') -and ($targets -notcontains $addr)) { $targets += $addr }
            }
        }
        if ($targets.Count -gt 0) { break }
        if ($i -lt 5) {
            Info "第 $i 次没发现无线调试地址，2 秒后重试（mDNS 广播可能还没出来）..."
            Start-Sleep -Seconds 2
        }
    }
    return @($targets)
}

# ---------------------------------------------------------------- 候选 IP
# 从缓存、mDNS 结果、ARP 表里收集「同一网段的 IP」，供 5555 与端口扫描使用。
function Get-CandidateIps {
    param([string[]]$Targets)
    $ips = @()
    foreach ($t in $Targets) {
        if ($t -match '^(\d{1,3}(\.\d{1,3}){3}):\d+$') { $ips += $Matches[1] }
    }
    $cached = Get-CachedTarget
    if ($cached -and $cached -match '^(\d{1,3}(\.\d{1,3}){3}):\d+$') { $ips += $Matches[1] }
    # 只有显式 -Scan 时才从 ARP 表补充候选 IP。
    # 注意：不要用 Get-NetIPAddress —— CIM 查询在受限环境里会长时间阻塞（2026-11-22 实测）。
    if ($Scan) {
        $arp = @(arp -a 2>$null)
        foreach ($line in $arp) {
            if ($line -match '(192\.168\.\d{1,3}\.\d{1,3})\s') { $ips += $Matches[1] }
        }
    }
    return @($ips | Select-Object -Unique)
}

# ---------------------------------------------------------------- ③ 5555
function Test-PortOpen {
    param([string]$Ip, [int]$Port, [int]$TimeoutMs = 600)
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $client.ConnectAsync($Ip, $Port)
        if ($task.Wait($TimeoutMs) -and $client.Connected) { return $true }
    } catch { }
    finally { try { $client.Close() } catch { } }
    return $false
}

# ---------------------------------------------------------------- ④ TLS 端口段扫描
# 只在 ①②③ 全失败时调用；只扫「已知 IP」，不扫全网段。
function Find-TlsPorts {
    param([string]$Ip, [int]$From = 30000, [int]$To = 50000, [int]$Batch = 800, [int]$WaitMs = 800)

    $hits = @()
    for ($start = $From; $start -le $To; $start += $Batch) {
        $end = [Math]::Min($start + $Batch - 1, $To)
        $items = New-Object System.Collections.ArrayList
        for ($p = $start; $p -le $end; $p++) {
            $c = New-Object System.Net.Sockets.TcpClient
            try {
                $task = $c.ConnectAsync($Ip, $p)
                [void]$items.Add([pscustomobject]@{ Port = $p; Client = $c; Task = $task; Open = $false })
            } catch { try { $c.Close() } catch { } }
        }
        $deadline = [DateTime]::UtcNow.AddMilliseconds($WaitMs)
        foreach ($it in $items) {
            $remain = [int]($deadline - [DateTime]::UtcNow).TotalMilliseconds
            if ($remain -lt 0) { $remain = 0 }
            try {
                if ($it.Task.Wait($remain) -and $it.Client.Connected) {
                    $it.Open = $true
                    $hits += $it.Port
                }
            } catch { }
            try { $it.Client.Close() } catch { }
        }
        if ($hits.Count -gt 0) { break }
        Write-Host "      已扫到 $end ..." -ForegroundColor DarkGray
    }
    return @($hits)
}

# ---------------------------------------------------------------- 连接单个地址
function Connect-Target {
    param([string]$Adb, [string]$Target)

    $rows = @(Get-DeviceRows -Adb $Adb)
    foreach ($r in $rows) {
        if ($r.Serial -eq $Target -and $r.State -ne 'device') {
            Info "先断开旧条目：$Target（当前 $($r.State)）"
            $null = Invoke-AdbLines -Adb $Adb -Arguments "disconnect $Target" -TimeoutMs 6000
            Start-Sleep -Milliseconds 500
        }
    }

    for ($try = 1; $try -le 2; $try++) {
        Head "连接 $Target（第 $try 次）"
        $out = @(Invoke-AdbLines -Adb $Adb -Arguments "connect $Target" -TimeoutMs 10000)
        foreach ($line in $out) { Info "$line" }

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
            $null = Invoke-AdbLines -Adb $Adb -Arguments "disconnect $Target" -TimeoutMs 6000
            Start-Sleep -Seconds 1
            continue
        }
        break
    }
    return $null
}

# ---------------------------------------------------------------- 配对模式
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
function Show-Failure {
    param([string]$Adb, [string]$Reason)
    Write-Host ""
    Bad $Reason
    Write-Host ""
    Write-Host "请按顺序排查：" -ForegroundColor Yellow
    Write-Host "  1. 手机「无线调试」是否还开着：设置 → 开发者选项 → 无线调试。"
    Write-Host "     息屏后 mDNS 会停广播：点亮解锁、停在「无线调试」页面，再重跑本脚本。"
    Write-Host "  2. 手机与电脑是否同一 Wi-Fi / 同网段（访客网络、不同 SSID 都不行）。"
    Write-Host "  3. 路由器是否开了「AP 隔离 / 客户端隔离」；开了设备之间不能互访。"
    Write-Host ""
    Write-Host "最省事的兜底：把手机「无线调试」页面顶部那行 IP:端口 抄下来，写进：" -ForegroundColor Yellow
    Write-Host "  .tmp\adb-target.txt" -ForegroundColor Cyan
    Write-Host "（只写一行，例如 192.168.1.4:42615），再重跑本脚本。" -ForegroundColor Yellow
    Write-Host ""
    Write-Host "如果是新电脑，或手机提示「未配对 / 撤销授权」，请加 -Pair 重新运行：" -ForegroundColor Yellow
    Write-Host "  powershell -ExecutionPolicy Bypass -File scripts\adb-connect.ps1 -Pair" -ForegroundColor Cyan
    if ($Adb) {
        Write-Host ""
        Write-Host "当前 adb devices：" -ForegroundColor Yellow
        $lines = @(Invoke-AdbLines -Adb $Adb -Arguments 'devices' -TimeoutMs 8000)
        foreach ($line in $lines) { if ("$line".Trim()) { Write-Host "  $line" } }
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

# adb 服务可能在上一条命令结束后被回收，这里确保它在跑（不改任何全局设置）。
$null = Invoke-AdbLines -Adb $adb -Arguments 'start-server' -TimeoutMs 10000

# 第一道闸：已经连着 device（无线优先，USB 也算）就直接退出，保证幂等。
$ready = Get-ReadyDevice -Adb $adb
if ($ready) {
    Show-Connected -Adb $adb -Device $ready -Already
    if ($ready.Wireless) { Save-CachedTarget -Target $ready.Serial }
    if (-not $ready.Wireless) { Info '当前是 USB 连接；要改用无线，请拔线后重跑本脚本。' }
    exit 0
}

if ($Pair) {
    if (-not (Invoke-PairFlow -Adb $adb)) {
        Show-Failure -Adb $adb -Reason '配对没有成功，无线调试还没连上'
    }
}

# ① 缓存地址优先
$cached = Get-CachedTarget
if ($cached) {
    Head "① 先试缓存地址：$cached"
    $dev = Connect-Target -Adb $adb -Target $cached
    if ($dev) { Save-CachedTarget -Target $dev.Serial; Show-Connected -Adb $adb -Device $dev; exit 0 }
    Info '缓存地址已失效（端口变了），继续往下找。'
}

# ② mDNS
Info '② 正在用 adb mdns services 发现无线调试端口（手机需保持亮屏）...'
$targets = @(Get-MdnsTargets -Adb $adb)
if ($targets.Count -gt 0) {
    Head "发现 $($targets.Count) 个无线调试地址"
    foreach ($t in $targets) { Info $t }
    foreach ($target in $targets) {
        $dev = Connect-Target -Adb $adb -Target $target
        if ($dev) { Save-CachedTarget -Target $dev.Serial; Show-Connected -Adb $adb -Device $dev; exit 0 }
    }
}

# ③ / ④ 需要候选 IP
$ips = @(Get-CandidateIps -Targets $targets)
if ($ips.Count -gt 0) { Info "候选 IP：$($ips -join '、')" }

foreach ($ip in $ips) {
    $t = "$ip`:5555"
    if (Test-PortOpen -Ip $ip -Port 5555) {
        Head "③ $t 端口是开的，试连"
        $dev = Connect-Target -Adb $adb -Target $t
        if ($dev) { Save-CachedTarget -Target $dev.Serial; Show-Connected -Adb $adb -Device $dev; exit 0 }
    }
}

# ④-a 自动兜底：缓存与 mDNS 都失败时，扫一次"缓存里的那个 IP"的端口段。
# 只扫缓存 IP（不扫全网段），约 20 秒；命中的端口逐个试连。
$cachedForScan = Get-CachedTarget
if (-not $Scan -and $cachedForScan -and ($cachedForScan -match '^(\d{1,3}(\.\d{1,3}){3}):\d+$')) {
    $autoIp = $Matches[1]
    Head "④ 缓存地址已失效，自动扫描 $autoIp 的 30000–50000 端口（约 20 秒）"
    $autoPorts = @(Find-TlsPorts -Ip $autoIp)
    if ($autoPorts.Count -gt 0) {
        Info "命中端口：$($autoPorts -join '、')"
        foreach ($ap in $autoPorts) {
            $dev = Connect-Target -Adb $adb -Target "$autoIp`:$ap"
            if ($dev) { Save-CachedTarget -Target $dev.Serial; Show-Connected -Adb $adb -Device $dev; exit 0 }
        }
    } else {
        Info '缓存 IP 上没有命中端口（手机 IP 可能也变了）。'
    }
}
if ($Scan -and $ips.Count -gt 0) {
    foreach ($ip in $ips) {
        Head "④ 扫描 $ip 的 30000–50000 端口（最后手段，约 20 秒）"
        $ports = @(Find-TlsPorts -Ip $ip)
        if ($ports.Count -gt 0) {
            Info "命中的端口：$($ports -join '、')"
            foreach ($p in $ports) {
                $t = "$ip`:$p"
                $dev = Connect-Target -Adb $adb -Target $t
                if ($dev) { Save-CachedTarget -Target $dev.Serial; Show-Connected -Adb $adb -Device $dev; exit 0 }
            }
        }
    }
}

$last = @(Get-DeviceRows -Adb $adb | Where-Object { $_.Wireless } | ForEach-Object { "$($_.Serial)=$($_.State)" }) -join '、'
if (-not $last) { $last = '（没有无线设备条目）' }
Show-Failure -Adb $adb -Reason "四级发现都没能连上 device：$last"
