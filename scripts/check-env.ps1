# check-env.ps1 - DeskLink prerequisite self-check (T0.1)
# Checks PLAN.md section 2 items E1-E8 plus the build toolchain.
# Usage:  powershell -ExecutionPolicy Bypass -File scripts\check-env.ps1
# Exit code 0 = all blocking items OK, 1 = at least one FAIL.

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
Head "E2 Android SDK (platform 34 + build-tools 34.0.0 + platform-tools)"
$sdk = $null
$sdkCandidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, '<ANDROID_SDK>\Sdk', (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path $_) }
foreach ($c in $sdkCandidates) {
    if ((Test-Path (Join-Path $c 'platforms\android-34\android.jar')) -or (Test-Path (Join-Path $c 'build-tools'))) { $sdk = $c; break }
}
if (-not $sdk -and $sdkCandidates.Count -gt 0) { $sdk = $sdkCandidates[0] }

if (-not $sdk) {
    Bad "Android SDK not found (ANDROID_HOME / <ANDROID_SDK>\Sdk / %LOCALAPPDATA%\Android\Sdk)"
    Info 'Install Android Studio, or cmdline-tools then: sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"'
} else {
    Info "SDK root: $sdk"
    if (Test-Path (Join-Path $sdk 'platforms\android-34\android.jar')) { Ok 'platforms;android-34' } else { Bad 'platforms;android-34 missing' }
    if (Test-Path (Join-Path $sdk 'build-tools\34.0.0\aapt2.exe'))     { Ok 'build-tools;34.0.0' } else { Bad 'build-tools;34.0.0 missing' }
    if (Test-Path (Join-Path $sdk 'platform-tools\adb.exe'))          { Ok 'platform-tools' }     else { Bad 'platform-tools missing' }
}

# ---------------------------------------------------------------- adb / E1 device
Head "E1 adb + rooted device"
$adb = $null
$sdkAdb = $null
if ($sdk) { $sdkAdb = Join-Path $sdk 'platform-tools\adb.exe' }
$pathAdb = (Get-Command adb -ErrorAction SilentlyContinue).Source
foreach ($p in @($sdkAdb, '<PLATFORM_TOOLS>\adb.exe', $pathAdb)) {
    if ($p -and (Test-Path $p)) { $adb = $p; break }
}
if (-not $adb) {
    Bad 'adb.exe not found'
} else {
    Info "adb: $adb"
    $devices = & $adb devices 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice$' }
    $count = @($devices).Count
    if ($count -eq 0) {
        Bad 'no device connected (adb devices is empty) - E1 not closed'
        Info 'Enable USB debugging, plug the rooted phone in, accept the RSA prompt'
    } else {
        Ok "$count device(s) connected"
        $devices | ForEach-Object { Info $_ }
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = $adb
        $psi.Arguments = 'shell su -c id'
        $psi.UseShellExecute = $false
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $psi.CreateNoWindow = $true
        $proc = [System.Diagnostics.Process]::Start($psi)
        if ($proc.WaitForExit(8000)) {
            $out = ($proc.StandardOutput.ReadToEnd() + $proc.StandardError.ReadToEnd()).Trim()
            if ($out -match 'uid=0') { Ok "root ok: $out" } else { Bad "su -c id did not return uid=0: $out" }
        } else {
            try { $proc.Kill() } catch { }
            Bad 'su -c id timed out (8s) - check root prompt on the phone'
        }
    }
}

# ---------------------------------------------------------------- E3 JDK 17
Head "E3 JDK 17"
$jdk = $null
$jdkCandidates = @($env:JAVA_HOME, '<JDK_HOME>\17') | Where-Object { $_ -and (Test-Path (Join-Path $_ 'bin\java.exe')) }
foreach ($c in $jdkCandidates) {
    $v = (& (Join-Path $c 'bin\java.exe') -version 2>&1 | Out-String)
    if ($v -match 'version "17\.') { $jdk = $c; Info "JDK 17: $c"; break }
}
if ($jdk) {
    Ok 'JDK 17 found - set org.gradle.java.home to it in android\gradle.properties'
} else {
    Bad 'JDK 17 not found (AGP 8.x needs it; JAVA_HOME currently points elsewhere)'
    Info 'Install JDK 17 and point org.gradle.java.home at it'
}

# ---------------------------------------------------------------- E4 Python 3.11
Head "E4 Python 3.11 + packages"
$pyCmd = $null
$pyArgs = @()
foreach ($cand in @(@('py', @('-3.11')), @('python', @()), @('python3', @()))) {
    $exe = Get-Command $cand[0] -ErrorAction SilentlyContinue
    if (-not $exe) { continue }
    if ($exe.Source -like '*WindowsApps*') { continue }
    $probe = & $exe.Source @($cand[1]) -c "import sys;print('%d.%d' % sys.version_info[:2])" 2>$null
    if ($probe -match '^3\.11') { $pyCmd = $exe.Source; $pyArgs = $cand[1]; break }
}
if (-not $pyCmd) {
    Bad 'Python 3.11 not found (only the Microsoft Store alias stub is on PATH)'
    Info 'Install from python.org, tick "Add python.exe to PATH"'
} else {
    Ok "Python 3.11: $pyCmd"
    $missing = @()
    foreach ($mod in @('aiohttp', 'pystray', 'win32api', 'pytest')) {
        & $pyCmd @pyArgs -c "import $mod" 2>$null
        if ($LASTEXITCODE -ne 0) { $missing += $mod }
    }
    if ($missing.Count -eq 0) {
        Ok 'packages: aiohttp, pystray, win32api, pytest'
    } else {
        Bad ("missing packages: " + ($missing -join ', '))
        Info ("$pyCmd " + ($pyArgs -join ' ') + ' -m pip install aiohttp pystray pywin32 pillow pytest')
    }
}

# ---------------------------------------------------------------- E8 port 8765
Head "E8 port 8765 free"
$listen = $null
try { $listen = Get-NetTCPConnection -LocalPort 8765 -State Listen -ErrorAction Stop } catch { }
if ($listen) { Bad "8765 already listening (pid $($listen[0].OwningProcess)) - change pcWsPort" } else { Ok '8765/TCP free' }

# ---------------------------------------------------------------- E5 firewall
Head "E5 firewall rule for 8765"
try {
    $rule = netsh advfirewall firewall show rule name="DeskLink 8765" 2>&1 | Out-String
    if ($rule -match 'DeskLink 8765') { Ok 'rule "DeskLink 8765" present' }
    else {
        Warn 'rule "DeskLink 8765" not found'
        Info 'Run in an elevated shell: netsh advfirewall firewall add rule name="DeskLink 8765" dir=in action=allow protocol=TCP localport=8765'
    }
} catch { Warn "could not query firewall rules: $($_.Exception.Message)" }

# ---------------------------------------------------------------- E6 WOL
Head "E6 WOL / NIC info"
try {
    $macs = (getmac /v /fo csv 2>&1 | ConvertFrom-Csv) | Where-Object { $_.'Physical Address' -match '^([0-9A-Fa-f]{2}-){5}' }
    if ($macs) {
        Warn 'adapter list below is informational - confirm the wired NIC is the one used for WOL'
        $macs | ForEach-Object { Info ("{0}  {1}  {2}" -f $_.'Connection Name', $_.'Physical Address', $_.'Transport Name') }
    } else { Warn 'no physical adapter MAC read (needs elevated shell)' }
} catch { Warn "getmac failed: $($_.Exception.Message)" }
try {
    $pm = Get-NetAdapterPowerManagement -ErrorAction Stop | Select-Object Name, WakeOnMagicPacket
    $pm | ForEach-Object { Info ("PowerManagement {0}: WakeOnMagicPacket={1}" -f $_.Name, $_.WakeOnMagicPacket) }
} catch { Warn 'cannot read NIC power management (needs admin) - verify "Wake on Magic Packet" by hand' }
Info 'Also required: BIOS Wake-on-LAN on, ErP off, wired link, and one successful wake with a third-party WOL tool'

# ---------------------------------------------------------------- Gradle cache
Head "Gradle distributions cached"
$dists = Get-ChildItem (Join-Path $env:USERPROFILE '.gradle\wrapper\dists') -ErrorAction SilentlyContinue
if ($dists) { $dists | ForEach-Object { Info $_.Name } ; Ok 'Gradle wrapper can resolve offline; AGP/Kotlin/Compose still need one online build' }
else { Warn 'no cached Gradle distribution - first build downloads ~130MB' }

# ---------------------------------------------------------------- repo docs
Head "Repo documents"
$md = Get-ChildItem $root -Filter '*.md' -ErrorAction SilentlyContinue
if ($md) { $md | ForEach-Object { Info ("{0}  {1} bytes" -f $_.Name, $_.Length) } }
$hasPlan = @($md | Where-Object { $_.Name -eq 'PLAN.md' }).Count -gt 0
if ($hasPlan) { Ok 'PLAN.md present' } else { Bad 'PLAN.md missing' }

# ---------------------------------------------------------------- shell rights
Head "Shell"
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if ($isAdmin) { Ok 'running elevated' } else { Warn 'not elevated - firewall rule and NIC queries need admin' }

Write-Host ""
if ($script:fail -eq 0) { Write-Host "RESULT: PASS ($($script:warn) warning(s))" -ForegroundColor Green; exit 0 }
Write-Host "RESULT: $($script:fail) blocking item(s), $($script:warn) warning(s)" -ForegroundColor Red
exit 1
