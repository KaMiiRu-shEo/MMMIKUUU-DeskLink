# check-tokens.ps1 —— 令牌收口自检（任务 18 新增，只读脚本）
#
# 用途：数一数 ui/ 下还剩下多少处硬编码颜色（Color(0x…)，把文件和行号列出来，
#       方便任务 20「硬编码色值清理」逐条收口。本任务（18）结束时允许仍有残留。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File scripts\check-tokens.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\check-tokens.ps1 -FailOnAny
#
# 参数：
#   -ScanPath   要扫描的目录，默认 android/app/src/main/java/com/mmmikuuu/desklink/ui
#   -AllowList  唯一允许写色值的文件（令牌层 Tokens.kt），默认 ui\theme\Tokens.kt；它单独统计、不算残留
#   -FailOnAny  只要还有残留就返回退出码 1；任务 20 收口后用它当门禁
#
# 退出码：默认恒为 0（只报告不拦人）；加 -FailOnAny 后，有残留返回 1，无残留返回 0。
# 本脚本只读：不写文件、不改 git 状态、不装任何东西。

[CmdletBinding()]
param(
    [string]$ScanPath = '',
    [string]$AllowList = 'ui\theme\Tokens.kt',
    [switch]$FailOnAny
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot

if ([string]::IsNullOrWhiteSpace($ScanPath)) {
    $ScanPath = Join-Path $repoRoot 'android\app\src\main\java\com\mmmikuuu\desklink\ui'
}

Write-Host ''
Write-Host '== DeskLink 令牌自检：ui/ 下还剩多少硬编码颜色 ==' -ForegroundColor Cyan
Write-Host "扫描目录：$ScanPath"
Write-Host "令牌层（单独统计、不算残留）：$AllowList"
Write-Host ''

if (-not (Test-Path -LiteralPath $ScanPath)) {
    Write-Host "[FAIL] 扫描目录不存在：$ScanPath" -ForegroundColor Red
    exit 2
}

# 只认 Color(0x 这种写法本身；setTextColor(0x…) 属于另一种写法，放在下面附录里单独提示
$marker = '(?<![A-Za-z])Color\(0x'
$markerIsRegex = $true
$files = @(Get-ChildItem -LiteralPath $ScanPath -Recurse -File -Filter *.kt | Sort-Object FullName)

$residual = @()   # 扣掉令牌层之后的残留
$allowed = @()    # 令牌层自己（Tokens.kt）
$otherHex = @()   # 非 Color(0x 形式的色值（例如 setTextColor(0xCCFFFFFF.toInt())），只提示

foreach ($f in $files) {
    $rel = $f.FullName.Substring($repoRoot.Length).TrimStart('\')
    $isAllowedFile = $rel.ToLowerInvariant().EndsWith($AllowList.ToLowerInvariant(), 'Ordinal')

    $lines = Get-Content -LiteralPath $f.FullName -Encoding UTF8
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = $lines[$i]
        # 整行是注释的行不算（注释里可能为了说明而举例子，例如「本文件不再写 Color(0x…)」）
        $trimmed = $line.TrimStart()
        if ($trimmed.StartsWith('*') -or $trimmed.StartsWith('//') -or $trimmed.StartsWith('/*')) { continue }

        $hits = [regex]::Matches($line, $marker).Count
        if ($hits -gt 0) {
            $row = [pscustomobject]@{
                File  = $rel
                Line  = $i + 1
                Count = $hits
                Text  = $line.Trim()
            }
            if ($isAllowedFile) { $allowed += $row } else { $residual += $row }
            continue
        }

        # 兜底提示：把 0xRRGGBB(AA) 写在 Color(...) 之外的地方也算硬编码，任务 20 要一起清
        if (-not $isAllowedFile -and $line -match '(?<!Color\()0x[0-9A-Fa-f]{8}(\.toInt\(\)|L\b)') {
            $otherHex += [pscustomobject]@{ File = $rel; Line = $i + 1; Text = $line.Trim() }
        }
    }
}

# ---------------------------- 令牌层自身 ----------------------------
$allowedCount = ($allowed | Measure-Object -Property Count -Sum).Sum
if ($null -eq $allowedCount) { $allowedCount = 0 }
Write-Host "-- 令牌层（允许写色值，不计入残留）：$allowedCount 处" -ForegroundColor DarkGray
if ($allowed.Count -gt 0) {
    Write-Host ("   " + (($allowed | ForEach-Object { $_.File }) | Select-Object -Unique) + "（第 1 处出现在第 $($allowed[0].Line) 行）") -ForegroundColor DarkGray
}

# ---------------------------- 残余清单 ----------------------------
Write-Host ''
if ($residual.Count -eq 0) {
    Write-Host '-- 其余文件：0 处 Color(0x 残留 ✅' -ForegroundColor Green
} else {
    Write-Host '-- 其余文件：仍有硬编码颜色（任务 20 的目标是清零）' -ForegroundColor Yellow
    $byFile = $residual | Group-Object File | Sort-Object Name
    foreach ($g in $byFile) {
        $sum = ($g.Group | Measure-Object -Property Count -Sum).Sum
        Write-Host ("   {0}  ：{1} 处" -f $g.Name, $sum) -ForegroundColor Yellow
    }
    Write-Host ''
    foreach ($r in ($residual | Sort-Object File, Line)) {
        Write-Host ("   {0}:{1}  {2}" -f $r.File, $r.Line, $r.Text)
    }
}

if ($otherHex.Count -gt 0) {
    Write-Host ''
    Write-Host "-- 附：不用 Color(0x 写法、但仍是写死色值的地方（共 $($otherHex.Count) 行，任务 20 一起看）" -ForegroundColor DarkGray
    foreach ($o in ($otherHex | Sort-Object File, Line)) {
        Write-Host ("   {0}:{1}  {2}" -f $o.File, $o.Line, $o.Text) -ForegroundColor DarkGray
    }
}

# ---------------------------- 汇总 ----------------------------
$residualTotal = ($residual | Measure-Object -Property Count -Sum).Sum
if ($null -eq $residualTotal) { $residualTotal = 0 }
$residualFiles = @($residual | Group-Object File).Count

Write-Host ''
Write-Host ('合计：{0} 个文件 / {1} 处 Color(0x 残留（令牌层另有 {2} 处，允许）' -f $residualFiles, $residualTotal, $allowedCount) -ForegroundColor Cyan
Write-Host '说明：本任务（18）允许仍有残留；任务 20 收口后再跑一次，目标 0 处。' -ForegroundColor DarkGray
Write-Host ''

if ($FailOnAny -and $residualTotal -gt 0) {
    Write-Host '[FAIL] -FailOnAny 已开启：还有残留硬编码，退出码 1' -ForegroundColor Red
    exit 1
}
exit 0
