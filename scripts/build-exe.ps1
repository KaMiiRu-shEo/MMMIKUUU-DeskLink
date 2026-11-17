# DeskLink 一键打包 exe（任务 31）
#
# 用法（在仓库根目录，或任意目录都行，脚本自己会算路径）：
#     powershell -ExecutionPolicy Bypass -File scripts\build-exe.ps1                  # 只出 exe
#     powershell -ExecutionPolicy Bypass -File scripts\build-exe.ps1 -PortableZip     # 再打一个免安装 zip
#
# 这条命令做这些事，顺序不能换：
#   1. 清掉 build\ 与 dist\（"从零重建"才有意义，否则可能捡到上一次的残留）
#   2. 重新画图标 pc_agent\assets\desklink.ico（纯几何，1 秒，幂等）
#   3. 用 pc_agent\desklink.spec 跑 PyInstaller，产出 dist\<exe 名>.exe
#   4. 把配置模板复制到 dist\（exe 同目录），并补一份 dist\config.json
#   5. 打印 exe 体积、SHA-256、版本号与耗时
#   6. （可选）把 exe + config.json + 使用说明压成 dist\<exe 名>-免安装包.zip
#
# 说明：PyInstaller 只装在 .venv 里（见 pc_agent/requirements-build.txt），
# 不写进 pc_agent/requirements.txt——那份是业务依赖，使用者不需要装打包工具。
#
# ！！本文件必须存成 UTF-8 **带 BOM**！！
# Windows PowerShell 5.1 读无 BOM 的 .ps1 会按 GBK 解码，中文变乱码并连带把引号吃掉，
# 直接报 "The string is missing the terminator"。用记事本另存为时选「UTF-8」即可（记事本默认带 BOM）。

[CmdletBinding()]
param(
    # 想换 Python 解释器时传：-Python "D:\Python312\python.exe"
    [string]$Python = '',
    # 顺手再打一个「免安装压缩包」（exe + config.json + 使用说明）
    [switch]$PortableZip
)

$ErrorActionPreference = 'Stop'

# ---- 路径：脚本在 <仓库根>\scripts\ 下，往上一级就是仓库根 ----
$RepoRoot = Split-Path -Parent $PSScriptRoot
$AgentDir = Join-Path $RepoRoot 'pc_agent'
$SpecFile = Join-Path $AgentDir 'desklink.spec'
$BuildDir = Join-Path $RepoRoot 'build'
$DistDir = Join-Path $RepoRoot 'dist'
$IconScript = Join-Path $PSScriptRoot 'make-icon.py'
$ExampleConfig = Join-Path $AgentDir 'config.example.json'
$SourceConfig = Join-Path $AgentDir 'config.json'
$ReadmeFile = Join-Path $RepoRoot 'docs\交付\免安装包-说明.txt'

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

# PyInstaller 没装就直接给中文提示，不让用户去看英文 Traceback
& $Python -m PyInstaller --version *> $null
if ($LASTEXITCODE -ne 0) {
    throw "没装 PyInstaller。先跑这条命令： & '$Python' -m pip install -r '$AgentDir\requirements-build.txt'"
}
$PyInstallerVersion = (& $Python -m PyInstaller --version).Trim()
Write-Ok ("PyInstaller " + $PyInstallerVersion)

# ---- 1. 清理旧产物 ----
Write-Step '清理 build\ 与 dist\'
foreach ($dir in @($BuildDir, $DistDir)) {
    if (Test-Path -LiteralPath $dir) {
        Remove-Item -LiteralPath $dir -Recurse -Force
        Write-Ok "已删除 $dir"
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

# ---- 3. 打包 ----
Write-Step 'PyInstaller 打包（onefile + windowed，第一次约 1~3 分钟）'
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

# dist\ 里应该正好一个 exe；多了少了都说明打包姿势不对
$ExeFiles = @(Get-ChildItem -LiteralPath $DistDir -Filter '*.exe' -File)
if ($ExeFiles.Count -ne 1) {
    throw "dist\ 里应当正好有 1 个 exe，实际 $($ExeFiles.Count) 个。"
}
$ExeFile = $ExeFiles[0]
Write-Ok ("产出        " + $ExeFile.FullName)

# ---- 4. 配置模板 ----
Write-Step '把配置模板放进 dist\（配置必须和 exe 同目录）'
$DistExample = Join-Path $DistDir 'config.example.json'
Copy-Item -LiteralPath $ExampleConfig -Destination $DistExample -Force
Write-Ok '已复制 config.example.json'

# dist\config.json 是 exe 真正读的那份：优先带你本机现有的 token，没有才用空模板
$DistConfig = Join-Path $DistDir 'config.json'
if (Test-Path -LiteralPath $SourceConfig) {
    Copy-Item -LiteralPath $SourceConfig -Destination $DistConfig -Force
    Write-Ok '已按 pc_agent\config.json 生成 dist\config.json（沿用你现在的 token）'
}
else {
    Copy-Item -LiteralPath $ExampleConfig -Destination $DistConfig -Force
    Write-Ok '已按模板生成 dist\config.json（token 是空的，第一次用请在控制台里填）'
}

# ---- 5. 汇总数字 ----
$SizeBytes = (Get-Item -LiteralPath $ExeFile.FullName).Length
$SizeMB = [math]::Round($SizeBytes / 1MB, 2)
$Hash = (Get-FileHash -LiteralPath $ExeFile.FullName -Algorithm SHA256).Hash
$VersionInfo = (Get-Item -LiteralPath $ExeFile.FullName).VersionInfo

Write-Step '打包结果'
Write-Host ("    exe        " + $ExeFile.FullName)
Write-Host ("    体积       $SizeBytes 字节（$SizeMB MB）")
Write-Host ("    SHA-256    $Hash")
Write-Host ("    版本       " + $VersionInfo.FileVersion + "（" + $VersionInfo.ProductName + "）")
Write-Host ("    打包耗时   " + [math]::Round($Stopwatch.Elapsed.TotalSeconds, 1) + " 秒（不含图标与拷贝）")

# ---- 6. 免安装压缩包（可选）----
if ($PortableZip) {
    Write-Step '打免安装压缩包（exe + config.json + 使用说明）'
    if (-not (Test-Path -LiteralPath $ReadmeFile)) {
        throw "找不到使用说明：$ReadmeFile"
    }
    $StagingDir = Join-Path $BuildDir 'portable'
    if (Test-Path -LiteralPath $StagingDir) {
        Remove-Item -LiteralPath $StagingDir -Recurse -Force
    }
    New-Item -ItemType Directory -Path $StagingDir -Force | Out-Null

    Copy-Item -LiteralPath $ExeFile.FullName -Destination $StagingDir -Force
    # 压缩包里放**空 token 的模板**，不放你本机那份带真 token 的 config.json：
    # 这个包是发给别人/发到发布页的，带上你的 token 等于把自家门钥匙一起发出去。
    Copy-Item -LiteralPath $ExampleConfig -Destination (Join-Path $StagingDir 'config.json') -Force
    Copy-Item -LiteralPath $ReadmeFile -Destination (Join-Path $StagingDir '使用说明.txt') -Force

    $ZipName = [System.IO.Path]::GetFileNameWithoutExtension($ExeFile.Name) + '-免安装包.zip'
    $ZipPath = Join-Path $DistDir $ZipName
    if (Test-Path -LiteralPath $ZipPath) {
        Remove-Item -LiteralPath $ZipPath -Force
    }
    Compress-Archive -Path (Join-Path $StagingDir '*') -DestinationPath $ZipPath -CompressionLevel Optimal
    Remove-Item -LiteralPath $StagingDir -Recurse -Force

    $ZipItem = Get-Item -LiteralPath $ZipPath
    Write-Host ("    压缩包     " + $ZipItem.FullName)
    Write-Host ("    体积       " + $ZipItem.Length + " 字节（" + [math]::Round($ZipItem.Length / 1MB, 2) + " MB）")
    Write-Host ("    内部文件   " + ((Get-ChildItem -LiteralPath $DistDir -Filter '*.zip' | Select-Object -First 1).Name + '：exe / config.json（空 token 模板）/ 使用说明.txt'))
}

Write-Host ''
Write-Host '下一步：双击 dist 里的 exe —— 托盘出现即成功；右键托盘「打开控制台」进面板。' -ForegroundColor Yellow
Write-Host '        开机自启请在托盘里勾选：写进注册表的是"这个 exe 的绝对路径 + --silent"。' -ForegroundColor Yellow

# 明确收尾：PowerShell 5.1 会把 PyInstaller 写到 stderr 的 INFO 日志当成错误记录，
# 导致脚本"成功跑完却返回 1"。这里显式返回 0，让「打包成功」这件事只有一种退出码。
exit 0
