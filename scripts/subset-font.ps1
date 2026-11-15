<#
.SYNOPSIS
    霞鹜文楷标题子集：一条命令完成「收集字符 → 子集化 → 覆盖率报告 → 放进 res/font」。

.DESCRIPTION
    任务 19 的可重跑脚本。什么时候要重跑：
        · 往 strings.xml 里加了带「新字」的文案（标题会用到新字时）；
        · 换了字体版本（-FontVersion）；
        · 删掉了 .tmp 目录（全量 ttf 没了，加 -Download 自动重下）。

    它做的事（顺序固定，任一步失败就停）：
        0. 检查 .venv\Scripts\python.exe 与 fonttools 是否就绪；
        1. （可选）下载全量 LXGWWenKai-Regular.ttf 到 .tmp\fonts\（不进 git）；
        2. 收集 strings.xml 的全部字符 + ASCII 可打印 + 常用中文标点 → .tmp\fonts\charset.txt，
           并输出覆盖率（必须 100%）；
        3. 调 pyftsubset 生成子集（--layout-features='*' --no-hinting）；
        4. 把子集的家族名改成不含 OFL 保留字体名（'LXGW' / '霞鹜文楷'）的名字；
        5. 读子集真正的 cmap，逐个核对 strings.xml 的字符（这一步才是防豆腐块的证据）；
        6. 通过后才复制到 android\app\src\main\res\font\lxgw_title.ttf。

.PARAMETER FontVersion
    字体版本标签，默认 v1.530（2026-10-18 发布）。换版本请连同 DESIGN.md 一起改。

.PARAMETER Download
    本地没有全量 ttf 时自动从 GitHub Release 下载。不加这个开关时，缺文件会停下来告诉你怎么下。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\subset-font.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\subset-font.ps1 -Download
#>
param(
    [string]$FontVersion = 'v1.530',
    [switch]$Download
)

$ErrorActionPreference = 'Stop'

# 控制台按 UTF-8 输出，否则中文报告在 GBK 控制台里会变成乱码（01-通用规范.md §七 第 11 条的坑）
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$env:PYTHONIOENCODING = 'utf-8'

# ── 路径（全部相对仓库根目录，换机器也能直接用） ──────────────────────────────
$repoRoot = Split-Path -Parent $PSScriptRoot
$python = Join-Path $repoRoot '.venv\Scripts\python.exe'
$helper = Join-Path $repoRoot 'scripts\font_subset.py'
$stringsXml = Join-Path $repoRoot 'android\app\src\main\res\values\strings.xml'
$tmpDir = Join-Path $repoRoot '.tmp\fonts'
$fullFont = Join-Path $tmpDir 'LXGWWenKai-Regular.ttf'
$charsetFile = Join-Path $tmpDir 'charset.txt'
$reportFile = Join-Path $tmpDir 'report.txt'
$subsetTmp = Join-Path $tmpDir 'lxgw_title.ttf'
$resFontDir = Join-Path $repoRoot 'android\app\src\main\res\font'
$resFont = Join-Path $resFontDir 'lxgw_title.ttf'

# 子集的字体家族名：不含 OFL 保留字体名（'LXGW'、'霞鹜文楷'）
$newFamily = 'DeskLink WenKai Subset'

# UTF-8 无 BOM 追加写报告（PS 5.1 的 Add-Content -Encoding UTF8 会带 BOM，别的工具读起来会多出一个字符）
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
function Add-ReportLine {
    param([string]$Text)
    [System.IO.File]::AppendAllText($reportFile, $Text + "`r`n", $utf8NoBom)
}

function Write-Step {
    param([string]$Text)
    Write-Host ''
    Write-Host ('▶ ' + $Text) -ForegroundColor Cyan
}

function Stop-WithError {
    param([string]$Text)
    Write-Host ''
    Write-Host ('✗ ' + $Text) -ForegroundColor Red
    exit 1
}

# ── 第 0 步：环境检查 ────────────────────────────────────────────────────────
Write-Step '第 0 步：检查 Python 与 fonttools'

if (-not (Test-Path $python)) {
    Stop-WithError "找不到项目 venv 的 Python：$python（先按 docs/工作流程/01-环境三件套就绪.md 建好 .venv）"
}
if (-not (Test-Path $stringsXml)) {
    Stop-WithError "找不到界面文案：$stringsXml"
}
if (-not (Test-Path $helper)) {
    Stop-WithError "找不到子集工具：$helper"
}

$fonttoolsVersion = & $python -c "import fontTools, sys; print(fontTools.version)" 2>$null
if ($LASTEXITCODE -ne 0 -or -not $fonttoolsVersion) {
    Stop-WithError "venv 里没有 fonttools。先运行：.venv\Scripts\python.exe -m pip install fonttools brotli"
}

# pyftsubset 优先用 venv 里的 exe；没有就退回模块方式（任务书 §五 常见问题里的写法）
$pyftsubsetExe = Join-Path $repoRoot '.venv\Scripts\pyftsubset.exe'
$useExe = Test-Path $pyftsubsetExe

New-Item -ItemType Directory -Force $tmpDir | Out-Null
New-Item -ItemType Directory -Force $resFontDir | Out-Null

# 报告每次重建，避免把上一轮的数字当成这一轮的证据
if (Test-Path $reportFile) { Remove-Item $reportFile -Force }
Add-ReportLine ('=== 霞鹜文楷标题子集 · 报告（' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + '）===')
Add-ReportLine ('字体版本标签     : ' + $FontVersion)
Add-ReportLine ('fonttools 版本   : ' + $fonttoolsVersion)
Add-ReportLine ('Python           : ' + $python)

Write-Host ('  Python        : ' + $python)
Write-Host ('  fonttools     : ' + $fonttoolsVersion)
Write-Host ('  pyftsubset    : ' + $(if ($useExe) { $pyftsubsetExe } else { 'python -m fontTools.subset（exe 不在，退回模块方式）' }))

# ── 第 1 步：全量字体 ──────────────────────────────────────────────────────
Write-Step '第 1 步：检查全量字体（.tmp\fonts，不进 git）'

if (-not (Test-Path $fullFont)) {
    if ($Download) {
        & $python $helper download --version $FontVersion --dest $fullFont --report $reportFile
        if ($LASTEXITCODE -ne 0) { Stop-WithError '下载全量字体失败，检查网络后重试（或手动下载后放到 .tmp\fonts\）' }
    }
    else {
        Stop-WithError @"
本地没有全量字体：$fullFont
请任选一种：
  ① 重跑并加 -Download：powershell -ExecutionPolicy Bypass -File scripts\subset-font.ps1 -Download
  ② 手动从 GitHub 下载后放到 .tmp\fonts\：
     https://github.com/lxgw/LxgwWenKai/releases/download/$FontVersion/LXGWWenKai-Regular.ttf
"@
    }
}
$fullSize = (Get-Item $fullFont).Length
Write-Host ('  全量字体      : ' + $fullFont + '（' + [math]::Round($fullSize / 1MB, 2) + ' MB）')
Add-ReportLine ('全量字体         : ' + $fullFont + '（' + $fullSize + ' 字节）')

# ── 第 2 步：收集字符集 + 覆盖率 ───────────────────────────────────────────
Write-Step '第 2 步：收集字符集并核对覆盖率（strings.xml + ASCII + 常用中文标点）'

& $python $helper charset --strings $stringsXml --charset-out $charsetFile --report $reportFile --font $fullFont
if ($LASTEXITCODE -ne 0) { Stop-WithError '字符集覆盖率不足 100%，已停止（不会产出子集）' }
$charsetCount = ([System.IO.File]::ReadAllText($charsetFile, $utf8NoBom)).Length
Write-Host ('  charset.txt   : ' + $charsetFile + '（' + $charsetCount + ' 个字符）')

# ── 第 3 步：子集化 ────────────────────────────────────────────────────────
Write-Step '第 3 步：pyftsubset 子集化'

# --layout-features='*'  保留全部 OpenType 布局特性（标点挤压 / 连字，中文排版靠它）
# --no-hinting           去掉 hinting（手机屏不需要，能省一大截体积）
# --name-IDs / --name-languages：保留版权(0)、版本(5)、许可证(13/14) 记录，OFL 要求随字体分发
if ($useExe) {
    $subsetCommand = $pyftsubsetExe
    $subsetArgs = @(
        $fullFont,
        "--text-file=$charsetFile",
        "--output-file=$subsetTmp",
        '--layout-features=*',
        '--no-hinting',
        '--name-IDs=0,1,2,3,4,5,6,13,14',
        '--name-languages=*'
    )
}
else {
    $subsetCommand = $python
    $subsetArgs = @(
        '-m', 'fontTools.subset',
        $fullFont,
        "--text-file=$charsetFile",
        "--output-file=$subsetTmp",
        '--layout-features=*',
        '--no-hinting',
        '--name-IDs=0,1,2,3,4,5,6,13,14',
        '--name-languages=*'
    )
}
Write-Host ('  命令          : ' + $subsetCommand + ' ' + ($subsetArgs -join ' '))
Add-ReportLine ''
Add-ReportLine '=== 第二步 子集化命令（fonttools） ==='
Add-ReportLine ('pyftsubset ' + ($subsetArgs -join ' '))

& $subsetCommand @subsetArgs
if ($LASTEXITCODE -ne 0) { Stop-WithError 'pyftsubset 执行失败（参数或源字体有问题，见上面的原始报错）' }
if (-not (Test-Path $subsetTmp)) { Stop-WithError 'pyftsubset 没产出文件：' + $subsetTmp }

# ── 第 4 步：改字体名（OFL 保留字体名合规） ────────────────────────────────
Write-Step '第 4 步：改字体家族名（OFL 1.1 §3：修改版不得使用保留字体名）'

& $python $helper rename --subset $subsetTmp --report $reportFile --family $newFamily
if ($LASTEXITCODE -ne 0) { Stop-WithError '改字体名失败，已停止（不会把含保留名的子集放进 res）' }

# ── 第 5 步：核对子集真实覆盖率 ────────────────────────────────────────────
Write-Step '第 5 步：核对子集 cmap 覆盖率（防豆腐块的最终证据）'

& $python $helper verify --strings $stringsXml --subset $subsetTmp --report $reportFile
if ($LASTEXITCODE -ne 0) { Stop-WithError '子集缺字，已停止（不会把有豆腐块的字体放进 res）' }

# ── 第 6 步：放进 res/font ─────────────────────────────────────────────────
Write-Step '第 6 步：复制到 res\font\lxgw_title.ttf'

Copy-Item -Path $subsetTmp -Destination $resFont -Force
$resSize = (Get-Item $resFont).Length
$resHash = (Get-FileHash -Path $resFont -Algorithm SHA256).Hash.ToLower()

Write-Host ('  已写入        : ' + $resFont)
Write-Host ('  体积          : ' + [math]::Round($resSize / 1KB, 1) + ' KB（' + $resSize + ' 字节）')
Write-Host ('  SHA-256       : ' + $resHash)
Add-ReportLine ''
Add-ReportLine '=== 第六步 落地到 res/font ==='
Add-ReportLine ('res 字体路径     : ' + $resFont)
Add-ReportLine ('res 字体体积     : ' + $resSize + ' 字节（' + [math]::Round($resSize / 1KB, 1) + ' KB）')
Add-ReportLine ('SHA-256          : ' + $resHash)

# ── 汇总 ───────────────────────────────────────────────────────────────────
Write-Step '完成'
Write-Host ('  子集体积      : ' + [math]::Round($resSize / 1KB, 1) + ' KB（上限 1024 KB）')
Write-Host ('  覆盖率        : 100%（见报告）')
Write-Host ('  报告          : ' + $reportFile)
Write-Host ''
Write-Host '  下一步：cd android; $env:GRADLE_USER_HOME=''<REPO>\android\.gradle\dsh-user-home''; .\gradlew.bat assembleDebug'

exit 0
