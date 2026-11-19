# DeskLink exe 冒烟脚本（任务 31 创建；任务 90D 改为文件夹版 onedir）
#
# 用法（仓库根目录）：
#     powershell -ExecutionPolicy Bypass -File scripts\smoke-exe.ps1
#     powershell -ExecutionPolicy Bypass -File scripts\smoke-exe.ps1 -ExitMode manual   # 第 6 步等你点托盘退出
#
# 产物路径（90D 起）：
#     dist\DeskLinkAgent\DeskLinkAgent.exe   <- 默认找这个（onedir 文件夹版）
#     dist\DeskLinkAgent\config.json         <- 配置与 logs 都在 exe 同目录
# 旧的 dist\DeskLinkAgent.exe（onefile）仍兼容，但会提示"单文件形态"。
#
# 它按六步顺序跑，每一步都打印原始输出：
#   1. 双击 exe（等价 Start-Process）-> 等托盘出现，计时；检查没有黑窗口
#   2. 控制台 8766 页面 + 六项 API 逐个点名（status/config/service/logs/qr/autostart）
#   3. 页面里改一个配置（PUT /api/config）-> 产物 config.json 真的变
#   4. --silent 启动 -> 不弹浏览器、只出托盘
#   5. 再双击一次 -> 不闪退，直接打开控制台（单实例把控制台唤起来）
#   6. 退出 -> netstat 里 8765 / 8766 都为空
#
# 第 6 步的「托盘退出」只能人工点（有托盘菜单才叫托盘退出）：
#   -ExitMode manual 时脚本会停在最后一步等你点，点完它自动验端口；
#   默认 auto 用 Stop-Process 收尾，同样验证端口已经释放。
#
# ！！本文件必须存成 UTF-8 带 BOM（道理同 build-exe.ps1）！！

[CmdletBinding()]
param(
    [string]$ExePath = '',
    [ValidateSet('auto', 'manual')]
    [string]$ExitMode = 'auto',
    [int]$TrayTimeoutSeconds = 180
)

$ErrorActionPreference = 'Stop'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$DistDir = Join-Path $RepoRoot 'dist'
$AppName = 'DeskLinkAgent'
$OnedirExe = Join-Path $DistDir ($AppName + '\' + $AppName + '.exe')
$OnefileExe = Join-Path $DistDir ($AppName + '.exe')
# 下面三个路径在确定 exe 之后才算（见第 0 步）：onedir 的 config/logs 在 exe 同目录
$AppDir = ''
$ConfigPath = ''
$LogPath = ''
$IsOnedir = $false
$ConsoleUrl = 'http://127.0.0.1:8766/ui'
$ApiBase = 'http://127.0.0.1:8766'

function Write-Step([string]$Text) {
    Write-Host ''
    Write-Host ('===== ' + $Text + ' =====') -ForegroundColor Cyan
}

function Write-Ok([string]$Text) { Write-Host ('  [OK]   ' + $Text) -ForegroundColor Green }
function Write-Bad([string]$Text) { Write-Host ('  [FAIL] ' + $Text) -ForegroundColor Red }
function Write-Info([string]$Text) { Write-Host ('  ' + $Text) }

function Get-BrowserCount {
    # 只统计"用户能看到"的浏览器主进程，用来判断"有没有弹浏览器"
    return @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.ProcessName -in @('firefox', 'chrome', 'msedge', 'iexplore', 'brave', 'opera') }).Count
}

function Get-PortListeners {
    # 只认「LISTENING」且端口号后面必须跟空白：否则 127.0.0.1:8766 的对端临时端口、
    # 以及 TIME_WAIT 里的历史连接都会被误判成"端口没释放"。
    $lines = & netstat -ano | Select-String -Pattern ':8765\s|:8766\s' | Where-Object { $_.Line -match 'LISTENING' }
    return @($lines)
}

function Wait-LogLine([string]$Pattern, [int]$TimeoutSeconds) {
    # 等日志里出现某一行；返回等到的秒数，超时返回 -1
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-Path -LiteralPath $LogPath) {
            $text = Get-Content -LiteralPath $LogPath -Raw -Encoding UTF8
            if ($text -match $Pattern) { return [math]::Round($sw.Elapsed.TotalSeconds, 2) }
        }
        Start-Sleep -Milliseconds 100
    }
    return -1
}

function Wait-Http([string]$Url, [int]$TimeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $r = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3
            if ($r.StatusCode -eq 200) { return $true }
        }
        catch { Start-Sleep -Milliseconds 200 }
    }
    return $false
}

# ---------- 0. 前置检查 ----------
Write-Step '0. 前置检查'
if (-not $ExePath) {
    # 90D 起优先认文件夹版；旧单文件版仍兼容（方便在 90F 合并前做对照）
    if (Test-Path -LiteralPath $OnedirExe) {
        $ExePath = $OnedirExe
    }
    elseif (Test-Path -LiteralPath $OnefileExe) {
        $ExePath = $OnefileExe
    }
    else {
        throw "找不到 exe：$OnedirExe（也没有旧的 $OnefileExe）。先跑 scripts\build-exe.ps1"
    }
}
if (-not (Test-Path -LiteralPath $ExePath)) { throw "找不到 exe：$ExePath" }
$AppDir = Split-Path -Parent $ExePath
$ConfigPath = Join-Path $AppDir 'config.json'
$LogPath = Join-Path $AppDir 'logs\agent.log'
$IsOnedir = Test-Path -LiteralPath (Join-Path $AppDir '_internal')
if (-not (Test-Path -LiteralPath $ConfigPath)) { throw "exe 旁边没有 config.json：$ConfigPath（先跑 scripts\build-exe.ps1）" }
Write-Ok ('exe        ' + $ExePath)
Write-Ok ('产物目录   ' + $AppDir + $(if ($IsOnedir) { '（onedir 文件夹版）' } else { '（onefile 单文件）' }))
Write-Ok ('config     ' + $ConfigPath)

$existing = Get-PortListeners
if ($existing.Count -gt 0) {
    Write-Bad '8765/8766 已被占用，本脚本要求从"什么都没跑"开始。占用如下：'
    $existing | ForEach-Object { Write-Info ('  ' + $_.Line) }
    throw '请先退出正在运行的 DeskLink 再跑冒烟。'
}
Write-Ok '8765 / 8766 当前空闲'

$browserBefore = Get-BrowserCount
Write-Ok ("浏览器进程基线：$browserBefore 个")

# 每轮都从干净的日志开始，便于按行判定
if (Test-Path -LiteralPath (Join-Path $AppDir 'logs')) {
    Remove-Item -LiteralPath (Join-Path $AppDir 'logs') -Recurse -Force
}

$result = [ordered]@{}
$result['产品形态'] = $(if ($IsOnedir) { 'onedir 文件夹版' } else { 'onefile 单文件' })

# ---------- 1. 双击 exe -> 托盘 ----------
Write-Step '1. 双击 exe：托盘出现 + 没有黑窗口'
$conhostBefore = @(Get-Process conhost -ErrorAction SilentlyContinue).Count
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$proc = Start-Process -FilePath $ExePath -WorkingDirectory $AppDir -PassThru
$traySeconds = Wait-LogLine '托盘已就绪' $TrayTimeoutSeconds
$sw.Stop()
if ($traySeconds -lt 0) {
    Write-Bad "等了 $TrayTimeoutSeconds 秒日志里也没有「托盘已就绪」"
    if (Test-Path -LiteralPath $LogPath) { Get-Content -LiteralPath $LogPath -Encoding UTF8 | ForEach-Object { Write-Info $_ } }
    throw '第 1 步失败：托盘没起来。'
}
$result['首启到托盘出现'] = [math]::Round($sw.Elapsed.TotalSeconds, 2)
Write-Ok ("首启 -> 托盘出现：" + $result['首启到托盘出现'] + " 秒（PID=$($proc.Id)）")
Start-Sleep -Seconds 1
$live = Get-Process -Id $proc.Id -ErrorAction SilentlyContinue
if (-not $live) { throw '第 1 步失败：托盘起来后进程却没了。' }
Write-Ok ("进程存活：PID=$($live.Id)  主窗口句柄=$($live.MainWindowHandle)（0 = 没有可见主窗口，即无黑窗）")
$sameName = @(Get-Process -Name $AppName -ErrorAction SilentlyContinue)
Write-Ok ("同名进程数：$($sameName.Count)（onedir 期望 1；onefile 时代是父子 2 个）")
$result['同名进程数'] = $sameName.Count
$conhostAfter = @(Get-Process conhost -ErrorAction SilentlyContinue).Count
Write-Ok ("conhost 进程：启动前 $conhostBefore 个 -> 启动后 $conhostAfter 个（多出来才是黑窗）")
$up = Wait-Http ($ConsoleUrl) 30
if (-not $up) { throw '第 1 步失败：控制台 8766 不通。' }
Write-Ok '控制台 8766 已就绪'
Write-Info '--- 产物 logs\agent.log（前 8 行）---'
Get-Content -LiteralPath $LogPath -Encoding UTF8 | Select-Object -First 8 | ForEach-Object { Write-Info ('  ' + $_) }
$tempMarker = Select-String -LiteralPath $LogPath -Pattern 'Could not create temporary directory' -Encoding UTF8 -ErrorAction SilentlyContinue
if ($tempMarker) {
    Write-Bad '日志里出现 Could not create temporary directory!（onedir 不应再解包）'
    $result['无临时目录报错'] = $false
}
else {
    Write-Ok '日志里没有 Could not create temporary directory（文件夹版不再解包到 %TEMP%）'
    $result['无临时目录报错'] = $true
}
$browserAfter1 = Get-BrowserCount
Write-Info ("浏览器进程：启动前 $browserBefore 个 -> 启动后 $browserAfter1 个（双击启动会自动打开控制台）")
$result['双击自动打开浏览器'] = ($browserAfter1 -gt $browserBefore)

# ---------- 2. 控制台页面 + 六项 API ----------
Write-Step '2. 托盘「打开控制台」对应的 8766 页面与六项 API'
$sw2 = [System.Diagnostics.Stopwatch]::StartNew()
$page = Invoke-WebRequest -Uri $ConsoleUrl -UseBasicParsing -TimeoutSec 10
$sw2.Stop()
$result['控制台首屏'] = [math]::Round($sw2.Elapsed.TotalSeconds, 2)
Write-Ok ("GET /ui  " + $page.StatusCode + "  " + $page.RawContentLength + " 字节  首屏 " + $result['控制台首屏'] + " 秒")
Write-Info ('  页面标题：' + ([regex]::Match($page.Content, '<title>(.*?)</title>').Groups[1].Value))

function Show-Api([string]$Method, [string]$Path, [string]$Body = '') {
    $uri = $ApiBase + $Path
    try {
        if ($Body) {
            $r = Invoke-WebRequest -Uri $uri -Method $Method -UseBasicParsing -TimeoutSec 10 -ContentType 'application/json' -Body ([System.Text.Encoding]::UTF8.GetBytes($Body))
        }
        else {
            $r = Invoke-WebRequest -Uri $uri -Method $Method -UseBasicParsing -TimeoutSec 10
        }
        $preview = $r.Content
        if ($preview.Length -gt 160) { $preview = $preview.Substring(0, 160) + '…' }
        Write-Ok ("$Method $Path  ->  " + $r.StatusCode + "  " + $preview)
        return $r
    }
    catch {
        Write-Bad ("$Method $Path  ->  " + $_.Exception.Message)
        return $null
    }
}

$statusResp = Show-Api 'GET' '/api/status'
$status = $statusResp.Content | ConvertFrom-Json
Write-Info ("    running=" + $status.running + "  pcName=" + $status.pcName + "  port=" + $status.port + "  agentVersion=" + $status.agentVersion)
Write-Info ("    logPath=" + $status.logPath)
Write-Info ("    firstRun=" + $status.firstRun + "  elevated=" + $status.elevated + "  canSubscribe1074=" + $status.canSubscribe1074)
$statusKeys = @($status.PSObject.Properties.Name)
$newFieldOk = $true
foreach ($field in @('firstRun', 'elevated', 'canSubscribe1074')) {
    if ($statusKeys -contains $field) {
        Write-Ok ("/api/status 含字段 " + $field)
    }
    else {
        Write-Bad ("/api/status 缺字段 " + $field)
        $newFieldOk = $false
    }
}
$result['三个新字段'] = $newFieldOk
Write-Info '（POST /api/elevate 会弹 UAC，冒烟脚本不自动点；取消路径见人工验收）'
Show-Api 'GET' '/api/config' | Out-Null
Show-Api 'GET' '/api/logs?tail=3' | Out-Null
Show-Api 'GET' '/api/qr' | Out-Null
Show-Api 'GET' '/api/autostart' | Out-Null
Show-Api 'POST' '/api/service' '{"action":"stop"}' | Out-Null
Start-Sleep -Milliseconds 800
$afterStop = Get-PortListeners | Where-Object { $_.Line -match ':8765' }
Write-Info ("    停服务后 8765 监听：" + $(if (@($afterStop).Count -eq 0) { '（无）' } else { @($afterStop)[0].Line.Trim() }))
Show-Api 'POST' '/api/service' '{"action":"start"}' | Out-Null
Start-Sleep -Milliseconds 800
$afterStart = Get-PortListeners | Where-Object { $_.Line -match ':8765' }
Write-Info ("    起服务后 8765 监听：" + $(if (@($afterStart).Count -eq 0) { '（无，失败）' } else { @($afterStart)[0].Line.Trim() }))

# ---------- 3. 页面里改配置 -> distconfig.json 变 ----------
Write-Step '3. 改一个配置保存 -> 产物 config.json 真的变'
$beforeHash = (Get-FileHash -LiteralPath $ConfigPath -Algorithm SHA256).Hash
$beforeRaw = Get-Content -LiteralPath $ConfigPath -Raw -Encoding UTF8
$beforeLevel = ($beforeRaw | ConvertFrom-Json).logLevel
Write-Info ("改之前：logLevel=" + $beforeLevel + "  SHA256=" + $beforeHash.Substring(0, 16) + "…")
$newLevel = if ($beforeLevel -eq 'DEBUG') { 'INFO' } else { 'DEBUG' }
$put = Show-Api 'PUT' '/api/config' ('{"logLevel":"' + $newLevel + '"}')
$afterHash = (Get-FileHash -LiteralPath $ConfigPath -Algorithm SHA256).Hash
$afterLevel = (Get-Content -LiteralPath $ConfigPath -Raw -Encoding UTF8 | ConvertFrom-Json).logLevel
Write-Info ("改之后：logLevel=" + $afterLevel + "  SHA256=" + $afterHash.Substring(0, 16) + "…")
if ($afterLevel -ne $newLevel) { Write-Bad '产物 config.json 里的 logLevel 没变，第 3 步失败' } else { Write-Ok '产物 config.json 已按页面提交的内容改写' }
if ($afterHash -eq $beforeHash) { Write-Bad '文件哈希没变，第 3 步失败' } else { Write-Ok '文件哈希变了（确实是写盘，不是只改内存）' }
$result['配置文件可写'] = ($afterHash -ne $beforeHash -and $afterLevel -eq $newLevel)
# 改回去，交付物别留下调试开关
Show-Api 'PUT' '/api/config' ('{"logLevel":"' + $beforeLevel + '"}') | Out-Null
$restoredHash = (Get-FileHash -LiteralPath $ConfigPath -Algorithm SHA256).Hash
Write-Info ("已改回 logLevel=" + $beforeLevel + "  SHA256=" + $restoredHash.Substring(0, 16) + "…")

# ---------- 4. --silent ----------
Write-Step '4. --silent：不弹浏览器、只出托盘'
Stop-Process -Id $proc.Id -Force
$deadline = (Get-Date).AddSeconds(20)
while ((Get-Date) -lt $deadline -and @(Get-PortListeners).Count -gt 0) { Start-Sleep -Milliseconds 300 }
Write-Info ("停掉第 1 步的进程后，8765/8766 监听：" + @(Get-PortListeners).Count + " 条")
Remove-Item -LiteralPath (Join-Path $AppDir 'logs') -Recurse -Force -ErrorAction SilentlyContinue
$browserBefore4 = Get-BrowserCount
$proc4 = Start-Process -FilePath $ExePath -ArgumentList '--silent' -WorkingDirectory $AppDir -PassThru
$tray4 = Wait-LogLine '托盘已就绪' $TrayTimeoutSeconds
if ($tray4 -lt 0) { throw '第 4 步失败：--silent 启动后托盘没起来。' }
Write-Ok ("--silent 启动：托盘出现用时 " + $tray4 + " 秒（PID=$($proc4.Id)）")
$silentLine = Select-String -LiteralPath $LogPath -Pattern '静默启动' -Encoding UTF8
if ($silentLine) { Write-Ok ('日志：' + $silentLine.Line.Trim()) } else { Write-Bad '日志里没有「静默启动」这一行' }
$up4 = Wait-Http $ConsoleUrl 30
Write-Ok ("控制台仍可用：" + $up4)
Start-Sleep -Seconds 3
$browserAfter4 = Get-BrowserCount
Write-Info ("浏览器进程：--silent 前 $browserBefore4 个 -> 3 秒后 $browserAfter4 个")
$result['--silent 不弹浏览器'] = ($browserAfter4 -le $browserBefore4)
if ($browserAfter4 -le $browserBefore4) { Write-Ok '没有新开浏览器' } else { Write-Bad '冒出了新浏览器进程' }

# ---------- 5. 再双击一次 ----------
Write-Step '5. 再双击一次：不闪退，直接打开控制台'
$browserBefore5 = Get-BrowserCount
$proc5 = Start-Process -FilePath $ExePath -WorkingDirectory $AppDir -PassThru
$exited = $proc5.WaitForExit(30000)
$proc5.Refresh()
Write-Ok ("第二个进程是否自己退出：" + $exited + $(if ($exited) { "（退出码 " + $proc5.ExitCode + "）" } else { '' }))
$dupLine = Select-String -LiteralPath $LogPath -Pattern '已有一个 DeskLink PC Agent 在运行' -Encoding UTF8
if ($dupLine) { Write-Ok ('日志：' + $dupLine.Line.Trim()) } else { Write-Bad '日志里没有单实例提示' }
$stillAlive = Get-Process -Id $proc4.Id -ErrorAction SilentlyContinue
Write-Ok ("第一个实例还在：" + [bool]$stillAlive)
$up5 = Wait-Http $ConsoleUrl 10
Write-Ok ("控制台仍可打开：" + $up5)
Start-Sleep -Seconds 3
$browserAfter5 = Get-BrowserCount
Write-Info ("浏览器进程：$browserBefore5 个 -> $browserAfter5 个（第二次双击应当把已开着的控制台唤到前台）")
$result['重复启动不闪退'] = [bool]($exited -and $stillAlive -and $up5)

# ---------- 6. 退出 -> 端口释放 ----------
Write-Step '6. 退出 -> 8765 / 8766 释放'
Write-Info '退出前监听：'
Get-PortListeners | ForEach-Object { Write-Info ('  ' + $_.Line.Trim()) }
if ($ExitMode -eq 'manual') {
    Write-Host ''
    Write-Host '  现在请你手动点托盘：右键青色圆环图标 -> 「退出」。' -ForegroundColor Yellow
    Write-Host '  脚本最多等 120 秒，你一退出它就会自动验端口。' -ForegroundColor Yellow
    $waited = Get-Process -Id $proc4.Id -ErrorAction SilentlyContinue
    if ($waited) { $waited.WaitForExit(120000) | Out-Null }
    $gone = -not (Get-Process -Id $proc4.Id -ErrorAction SilentlyContinue)
    Write-Info ("托盘退出后进程是否消失：" + $gone)
}
else {
    Write-Info '（auto 模式：用 Stop-Process 结束进程，等价于"进程没了之后端口该释放"）'
    Stop-Process -Id $proc4.Id -Force
}
$deadline = (Get-Date).AddSeconds(30)
while ((Get-Date) -lt $deadline) {
    if (@(Get-PortListeners).Count -eq 0) { break }
    Start-Sleep -Milliseconds 200
}
$left = @(Get-PortListeners)
if ($left.Count -eq 0) {
    Write-Ok 'netstat -ano | findstr ":8765 :8766" 为空'
    $result['退出后端口释放'] = $true
}
else {
    Write-Bad '还有残留监听：'
    $left | ForEach-Object { Write-Info ('  ' + $_.Line.Trim()) }
    $result['退出后端口释放'] = $false
}

# ---------- 汇总 ----------
Write-Step '汇总'
foreach ($key in $result.Keys) { Write-Info ("$key = " + $result[$key]) }
if ($result['退出后端口释放'] -eq $false) { throw '冒烟失败：端口没释放。' }
if ($result['三个新字段'] -ne $true) { throw '冒烟失败：/api/status 缺少 90D 的 firstRun / elevated / canSubscribe1074。' }
if ($result['无临时目录报错'] -eq $false) { throw '冒烟失败：日志出现 Could not create temporary directory。' }
Write-Host ''
Write-Host '冒烟脚本跑完了。' -ForegroundColor Green
