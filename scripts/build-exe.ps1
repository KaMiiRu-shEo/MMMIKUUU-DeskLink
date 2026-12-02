# DeskLink 一键打包（任务 31 创建；任务 90D 改为「文件夹版 onedir」）
#
# 用法（在仓库根目录，或任意目录都行，脚本自己会算路径）：
#     powershell -ExecutionPolicy Bypass -File scripts\build-exe.ps1
#
# 产物（全在 dist\ 下）：
#     dist\DeskLinkAgent\DeskLinkAgent.exe    <- 双击这个，不需要管理员
#     dist\DeskLinkAgent\_internal\...         <- 运行时依赖（Python / DLL / web_ui）
#     dist\DeskLinkAgent\config.json           <- 本机配置（带你现有的 token）
#     dist\DeskLinkAgent\config.example.json   <- 配置模板
#     dist\DeskLinkAgent-onedir.zip            <- 发给别人用（里面是空 token 模板）
#
# 为什么改成文件夹版（onedir）
# ----------------------------
# onefile 的 exe 每次启动都把自己的运行时解包到 %TEMP%\_MEIxxxx，退出即删。
# 临时目录不可写时直接报 "Could not create temporary directory!"；用管理员跑只是
# 恰好写得进临时目录，问题没消失。onedir 把运行时摊在 exe 旁边，启动时不再解包，
# 所以那句报错从根上消失，也就不需要管理员权限。
#
# 本脚本按顺序做这些事：
#   1. 清掉 build\ 与 dist\（从零重建）
#   2. 重新画图标 pc_agent\assets\desklink.ico（纯几何，幂等）
#   3. 用 pc_agent\desklink.spec 跑 PyInstaller，产出 dist\DeskLinkAgent\
#   4. 把 config.json / config.example.json / 使用说明.txt 放进 exe 同目录
#   5. 对产物递归 Unblock-File（去掉网络标记），再逐个复查残留
#   6. 打印「产物路径 / exe 大小 / 文件数 / 是否已解除锁定」
#   7. 打 dist\DeskLinkAgent-onedir.zip（空 token 模板，绝不带你的真 token）
#
# ！！本文件必须存成 UTF-8 带 BOM！！
# Windows PowerShell 5.1 读无 BOM 的 .ps1 会按 GBK 解码，中文变乱码并连带把引号吃掉，
# 直接报 "The string is missing the terminator"。用记事本另存为时选「UTF-8」即可。

[CmdletBinding()]
param(
    # 想换 Python 解释器时传：-Python "D:\Python312\python.exe"
    [string]$Python = '',
    # 31 号遗留开关：onedir 版始终生成 zip，本开关不再改变行为，只为兼容旧命令而保留
    [switch]$PortableZip,
    # 仅用于隔离构建：本机还有另一份 DeskLinkAgent 在跑时，仍然允许打包当前目录
    [switch]$IgnoreRunningInstance
)

$ErrorActionPreference = 'Stop'

# ---- 名称与路径 ----
# 改 exe 名字要同步改 pc_agent\desklink.spec 与 scripts\smoke-exe.ps1
$AppName = 'DeskLinkAgent'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$AgentDir = Join-Path $RepoRoot 'pc_agent'
$SpecFile = Join-Path $AgentDir 'desklink.spec'
$BuildDir = Join-Path $RepoRoot 'build'
$DistDir = Join-Path $RepoRoot 'dist'
$AppDir = Join-Path $DistDir $AppName
$ExePath = Join-Path $AppDir ($AppName + '.exe')
$InternalDir = Join-Path $AppDir '_internal'
$WebUiDir = Join-Path $InternalDir 'web_ui'
$IconScript = Join-Path $PSScriptRoot 'make-icon.py'
$ExampleConfig = Join-Path $AgentDir 'config.example.json'
$SourceConfig = Join-Path $AgentDir 'config.json'
$ReadmeFile = Join-Path $RepoRoot 'docs\交付\免安装包-说明.txt'
$ZipPath = Join-Path $DistDir ($AppName + '-onedir.zip')

if (-not $Python) {
    $Python = Join-Path $RepoRoot '.venv\Scripts\python.exe'
}

function Write-Step([string]$Text) {
    Write-Host ''
    Write-Host "==> $Text" -ForegroundColor Cyan
}

function Write-Ok([string]$Text) {
    Write-Host "    OK  $Text" -ForegroundColor Green
}

function Write-Warn([string]$Text) {
    Write-Host "    !!  $Text" -ForegroundColor Yellow
}

if ($PortableZip) {
    Write-Warn '-PortableZip 是 31 号的旧开关；onedir 版始终生成 zip，本开关不影响结果。'
}

# ---- 0. 前置检查：解释器、spec、打包工具 ----
Write-Step '检查打包环境'
if (-not (Test-Path -LiteralPath $Python)) {
    throw "找不到 Python：$Python  —— 请先建好 .venv（见 docs/SETUP.md），或用 -Python 指定解释器。"
}
Write-Ok ("Python      " + $Python)
if (-not (Test-Path -LiteralPath $SpecFile)) {
    throw "找不到 spec 文件：$SpecFile"
}
Write-Ok ("spec        " + $SpecFile)
if (-not (Test-Path -LiteralPath $ExampleConfig)) {
    throw "找不到配置模板：$ExampleConfig"
}

# PyInstaller 没装就直接给中文提示，不让用户去看英文 Traceback
& $Python -m PyInstaller --version *> $null
if ($LASTEXITCODE -ne 0) {
    throw "没装 PyInstaller。先跑这条命令： & '$Python' -m pip install -r '$AgentDir\requirements-build.txt'"
}
$PyInstallerVersion = (& $Python -m PyInstaller --version).Trim()
Write-Ok ("PyInstaller " + $PyInstallerVersion)

# 如果同一份 dist 里的 exe 正在运行，Windows 不允许删除它。提前给中文提示，
# 而不是让 Remove-Item 抛一长串英文（隔离构建可用 -IgnoreRunningInstance 跳过）。
if (-not $IgnoreRunningInstance) {
    $running = @(Get-Process -Name $AppName -ErrorAction SilentlyContinue)
    if ($running.Count -gt 0) {
        $pids = ($running | ForEach-Object { $_.Id }) -join ', '
        throw "检测到 DeskLinkAgent 正在运行（PID: $pids）。请右键托盘「退出」后再打包；如果这是另一份目录里的实例，可加 -IgnoreRunningInstance。"
    }
}

# ---- 1. 清理旧产物 ----
Write-Step '清理 build\ 与 dist\'
foreach ($dir in @($BuildDir, $DistDir)) {
    if (Test-Path -LiteralPath $dir) {
        try {
            Remove-Item -LiteralPath $dir -Recurse -Force -ErrorAction Stop
            Write-Ok "已删除 $dir"
        }
        catch {
            throw "清理 $dir 失败：$($_.Exception.Message)。如果托盘里的 DeskLink 还在运行，请先右键「退出」再重试。"
        }
    }
    else {
        Write-Ok "本就没有 $dir"
    }
}

# ---- 2. 画图标 ----
Write-Step '生成图标 pc_agent\assets\desklink.ico'
& $Python $IconScript
if ($LASTEXITCODE -ne 0) {
    throw '图标生成失败，见上面的报错。'
}

# ---- 3. 打包（onedir）----
Write-Step 'PyInstaller 打包（onedir + windowed，第一次约 1~3 分钟）'
$Stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
Push-Location -LiteralPath $RepoRoot
try {
    & $Python -m PyInstaller $SpecFile --noconfirm --clean
    $BuildExitCode = $LASTEXITCODE
}
finally {
    Pop-Location
}
$Stopwatch.Stop()
if ($BuildExitCode -ne 0) {
    throw "PyInstaller 打包失败（退出码 $BuildExitCode），见上面的原始输出。"
}

# onedir 的产物必须是一个文件夹：exe + _internal。缺一个都说明打包姿势不对。
if (-not (Test-Path -LiteralPath $ExePath)) {
    throw "没有产出文件夹版 exe：$ExePath（检查 spec 里是否写了 COLLECT）"
}
if (-not (Test-Path -LiteralPath $InternalDir)) {
    throw "产物缺少 _internal 目录：$InternalDir（依赖没收进文件夹）"
}
$WebUiCount = @(Get-ChildItem -LiteralPath $WebUiDir -File -ErrorAction SilentlyContinue).Count
if ($WebUiCount -lt 8) {
    throw "web_ui 没有完整打进产物（$WebUiDir 下只有 $WebUiCount 个文件，至少应有 8 个）"
}
Write-Ok ("产出        " + $AppDir)
Write-Ok ("web_ui      $WebUiCount 个文件（在 _internal\web_ui）")

# ---- 4. 配置与说明放在 exe 同目录 ----
Write-Step '把配置模板放进产物文件夹（配置必须和 exe 同目录）'
Copy-Item -LiteralPath $ExampleConfig -Destination (Join-Path $AppDir 'config.example.json') -Force
Write-Ok '已复制 config.example.json'

# config.json 是 exe 真正读的那份：优先带你本机现有的 token，没有才用空模板
$AppConfig = Join-Path $AppDir 'config.json'
if (Test-Path -LiteralPath $SourceConfig) {
    Copy-Item -LiteralPath $SourceConfig -Destination $AppConfig -Force
    Write-Ok '已按 pc_agent\config.json 生成产物 config.json（沿用你现在的 token）'
}
else {
    Copy-Item -LiteralPath $ExampleConfig -Destination $AppConfig -Force
    Write-Ok '已按模板生成产物 config.json（token 是空的，第一次用请在控制台里填）'
}

if (Test-Path -LiteralPath $ReadmeFile) {
    Copy-Item -LiteralPath $ReadmeFile -Destination (Join-Path $AppDir '使用说明.txt') -Force
    Write-Ok '已复制 使用说明.txt'
}
else {
    Write-Warn "没找到 $ReadmeFile，产物里不放使用说明（不影响运行）"
}

# ---- 5. 递归解除网络标记 ----
Write-Step '对产物递归 Unblock-File（去掉 Zone.Identifier）'
$ProductFiles = @(Get-ChildItem -LiteralPath $AppDir -Recurse -File)
foreach ($file in $ProductFiles) {
    try {
        Unblock-File -LiteralPath $file.FullName -ErrorAction Stop
    }
    catch {
        Write-Warn ("解除失败：" + $file.FullName + " :: " + $_.Exception.Message)
    }
}
$StillLocked = @()
foreach ($file in $ProductFiles) {
    $stream = Get-Item -LiteralPath $file.FullName -Stream Zone.Identifier -ErrorAction SilentlyContinue
    if ($null -ne $stream) {
        $StillLocked += $file.FullName
    }
}
$Unblocked = ($StillLocked.Count -eq 0)
if ($Unblocked) {
    Write-Ok ("已解除锁定：" + $ProductFiles.Count + ' 个文件都没有 Zone.Identifier')
}
else {
    $sample = ($StillLocked | Select-Object -First 5) -join '; '
    throw "还有 $($StillLocked.Count) 个文件带网络标记（例如：$sample）。请检查文件权限后重试。"
}

# ---- 5.5 产物形态守卫：不再生产、也不容忍单文件 exe ----
# 背景：v0.12 起电脑端只发文件夹版（onedir）。单文件 exe 每次启动都要把运行时解包到 %TEMP%，
# 临时目录不可写时报 "Could not create temporary directory!"，所以它已废弃（任务 91A）。
# 第 1 步会把 dist\ 整个删掉，正常情况下这里不会命中；留这一步是为了「万一有人把旧 exe 拷回来」，
# 脚本也能当场发现并清掉，绝不会把废弃产物一起发出去。
Write-Step '确认 dist\ 根目录没有单文件 exe（已废弃的产物）'
$StrayOnefile = Join-Path $DistDir ($AppName + '.exe')
if (Test-Path -LiteralPath $StrayOnefile) {
    try {
        Remove-Item -LiteralPath $StrayOnefile -Force -ErrorAction Stop
        Write-Warn ("发现并删除废弃的单文件产物：" + $StrayOnefile)
    }
    catch {
        throw "发现废弃的单文件 exe 但删不掉：$StrayOnefile（$($_.Exception.Message)）。它可能正在运行，请先右键托盘「退出」再重试。"
    }
}
else {
    Write-Ok '没有（dist\ 里只有 DeskLinkAgent\ 文件夹版）'
}

# ---- 6. 汇总数字 ----
$ExeItem = Get-Item -LiteralPath $ExePath
$SizeBytes = $ExeItem.Length
$SizeMB = [math]::Round($SizeBytes / 1MB, 2)
$Hash = (Get-FileHash -LiteralPath $ExePath -Algorithm SHA256).Hash
$VersionInfo = $ExeItem.VersionInfo
$FileCount = @(Get-ChildItem -LiteralPath $AppDir -Recurse -File).Count
$DirCount = @(Get-ChildItem -LiteralPath $AppDir -Recurse -Directory).Count

Write-Step '打包结果'
Write-Host ("    产物路径   " + $AppDir)
Write-Host ("    exe        " + $ExePath)
Write-Host ("    exe 大小   $SizeBytes 字节（$SizeMB MB）")
Write-Host ("    文件数     $FileCount 个（另有 $DirCount 个目录，含 _internal）")
Write-Host ("    已解除锁定 " + $(if ($Unblocked) { '是（残留 Zone.Identifier 0 个）' } else { '否' }))
Write-Host ("    SHA-256    $Hash")
Write-Host ("    版本       " + $VersionInfo.FileVersion + "（" + $VersionInfo.ProductName + "）")
Write-Host ("    打包耗时   " + [math]::Round($Stopwatch.Elapsed.TotalSeconds, 1) + " 秒（不含图标与拷贝）")

# ---- 7. 打 onedir 压缩包（空 token 模板）----
Write-Step '打 DeskLinkAgent-onedir.zip（空 token 模板 + 使用说明）'
$StagingRoot = Join-Path $BuildDir 'portable'
$StagingApp = Join-Path $StagingRoot $AppName
if (Test-Path -LiteralPath $StagingRoot) {
    Remove-Item -LiteralPath $StagingRoot -Recurse -Force
}
New-Item -ItemType Directory -Path $StagingRoot -Force | Out-Null

# 复制整个产物再替换配置：zip 里绝不能出现你本机那份带真 token 的 config.json
Copy-Item -LiteralPath $AppDir -Destination $StagingRoot -Recurse -Force
Copy-Item -LiteralPath $ExampleConfig -Destination (Join-Path $StagingApp 'config.json') -Force
$StagingLogs = Join-Path $StagingApp 'logs'
if (Test-Path -LiteralPath $StagingLogs) {
    Remove-Item -LiteralPath $StagingLogs -Recurse -Force
}
if (Test-Path -LiteralPath $ReadmeFile) {
    Copy-Item -LiteralPath $ReadmeFile -Destination (Join-Path $StagingApp '使用说明.txt') -Force
}

if (Test-Path -LiteralPath $ZipPath) {
    Remove-Item -LiteralPath $ZipPath -Force
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
# includeBaseDirectory = true：解压后得到 DeskLinkAgent\ 文件夹，而不是一堆散文件
[System.IO.Compression.ZipFile]::CreateFromDirectory(
    $StagingApp,
    $ZipPath,
    [System.IO.Compression.CompressionLevel]::Optimal,
    $true
)

# 校验 zip：必须有 DeskLinkAgent\config.json，且里面不能有非空 token
$ZipEntryCount = 0
$ZipConfigText = ''
$Zip = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
try {
    $ZipEntryCount = $Zip.Entries.Count
    # .NET 在 Windows 上写出的 zip 条目用反斜杠（DeskLinkAgent\config.json），
    # 这里统一换成正斜杠再比较；Windows 资源管理器两种都能解压。
    $EntryName = $AppName + '/config.json'
    $Entry = $Zip.Entries | Where-Object { ($_.FullName -replace '\\', '/') -eq $EntryName } | Select-Object -First 1
    if ($null -eq $Entry) {
        throw "压缩包里没有 $EntryName（目录结构不对）"
    }
    $Reader = New-Object System.IO.StreamReader($Entry.Open(), [System.Text.Encoding]::UTF8)
    try {
        $ZipConfigText = $Reader.ReadToEnd()
    }
    finally {
        $Reader.Dispose()
    }
}
finally {
    $Zip.Dispose()
}
if ($ZipConfigText -match '"token"\s*:\s*"[^"]+"') {
    Remove-Item -LiteralPath $ZipPath -Force
    throw '压缩包里的 config.json 带了真实 token，已删除压缩包并中止（绝不能把钥匙发出去）。'
}
Remove-Item -LiteralPath $StagingRoot -Recurse -Force

$ZipItem = Get-Item -LiteralPath $ZipPath
Write-Host ("    压缩包     " + $ZipItem.FullName)
Write-Host ("    压缩包大小 " + $ZipItem.Length + " 字节（" + [math]::Round($ZipItem.Length / 1MB, 2) + " MB）")
Write-Host ("    内部条目   $ZipEntryCount 个（根目录 DeskLinkAgent\；config.json 是空 token 模板）")

Write-Host ''
Write-Host '下一步：双击 dist\DeskLinkAgent\DeskLinkAgent.exe —— 托盘出现即成功；右键托盘「打开控制台」进面板。' -ForegroundColor Yellow
Write-Host '        不要只拷 exe：_internal 整个文件夹必须跟它在一起。' -ForegroundColor Yellow
Write-Host '        开机自启请在托盘里勾选：写进注册表的是"这个 exe 的绝对路径 + --silent"。' -ForegroundColor Yellow

# 明确收尾：PowerShell 5.1 会把 PyInstaller 写到 stderr 的 INFO 日志当成错误记录，
# 导致脚本"成功跑完却返回 1"。这里显式返回 0，让「打包成功」这件事只有一种退出码。
exit 0
