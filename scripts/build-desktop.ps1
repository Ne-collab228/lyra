<#
.SYNOPSIS
  Локальная сборка Lyra for Windows: тесты, дистрибутив, установщик, проверка установки.
.DESCRIPTION
  Запускать в PowerShell на Windows 11 x64 из любой папки. Результат: desktop\build\installer\Lyra-Setup-<версия>.exe
  Нужны: JDK 17 или новее с jpackage (winget install EclipseAdoptium.Temurin.21.JDK) и
  Inno Setup 6.3 или новее (winget install JRSoftware.InnoSetup). Скрипт сначала проверяет, чего не хватает, и говорит об этом.
.PARAMETER Stage     All (по умолчанию), Tests, Dist, Installer, Smoke — выполнить только один этап (для CI)
.PARAMETER SkipTests Не запускать тесты (быстрая пересборка)
.PARAMETER SkipSmoke Не устанавливать и не запускать готовый установщик
.PARAMETER SmokeScenario Ascii, Latin1, Cyrillic, Foreign или Both: какие сценарии проверки установки запускать (для CI по одному)
.PARAMETER AllowOldWindows Только для CI на Windows Server: проверка установщика «нужна Windows 11» отключается. Дома не нужен.
#>
[CmdletBinding()]
param(
    [ValidateSet('All', 'Tests', 'Dist', 'Installer', 'Smoke')][string]$Stage = 'All',
    [switch]$SkipTests,
    [switch]$SkipSmoke,
    [switch]$AllowOldWindows,
    [ValidateSet('Ascii', 'Latin1', 'Cyrillic', 'Foreign', 'Both')][string]$SmokeScenario = 'Both'
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $repo

function Step($t) { Write-Host "`n=== $t" -ForegroundColor Cyan }
function Die($t)  { Write-Host "`nОШИБКА: $t" -ForegroundColor Red; exit 1 }

$want = @{
    Tests     = ($Stage -in 'All', 'Tests') -and -not $SkipTests
    Dist      = $Stage -in 'All', 'Dist'
    Installer = $Stage -in 'All', 'Installer'
    Smoke     = ($Stage -in 'All', 'Smoke') -and -not $SkipSmoke
}

# --- что нужно и что отсутствует -------------------------------------------------------------------------------
$missing = New-Object System.Collections.Generic.List[string]

if ($env:OS -ne 'Windows_NT') { $missing.Add('Сборка установщика работает только в Windows (здесь: ' + [Environment]::OSVersion.Platform + ').') }

$javaHome = $env:JAVA_HOME
$javaExe = if ($javaHome -and (Test-Path "$javaHome\bin\java.exe")) { "$javaHome\bin\java.exe" } else { (Get-Command java -ErrorAction SilentlyContinue).Source }
if (-not $javaExe) {
    $missing.Add('Не найдена Java (JDK 17+). Установите: winget install EclipseAdoptium.Temurin.21.JDK, затем откройте новое окно PowerShell.')
} else {
    $jdkBin = Split-Path -Parent $javaExe
    if (-not (Test-Path (Join-Path $jdkBin 'jpackage.exe'))) { $missing.Add("В $jdkBin нет jpackage.exe: нужен полный JDK, а не JRE.") }
    # PowerShell 5.1 при Stop считает вывод java -version (он идёт в stderr) ошибкой, поэтому Continue только здесь
    $ver = (& { $ErrorActionPreference = 'Continue'; & $javaExe -version 2>&1 | Select-Object -First 1 | ForEach-Object { "$_" } }) -replace '.*"(\d+)[\."].*', '$1'
    if ($ver -match '^\d+$' -and [int]$ver -lt 17) { $missing.Add("Java ${ver} слишком старая, нужна 17 или новее.") }
}

$propVersion = (Select-String -Path (Join-Path $repo 'gradle.properties') -Pattern '^\s*desktopVersion\s*=\s*(\S+)' | Select-Object -First 1).Matches.Groups[1].Value
if (-not $propVersion) { $missing.Add('В gradle.properties нет desktopVersion.') }
elseif ($propVersion -notmatch '^\d+\.\d+\.\d+$') { $missing.Add("desktopVersion=${propVersion}: нужен вид 1.2.3 (три числа).") }

function Find-Iscc {
    $c = @()
    foreach ($base in @(${env:ProgramFiles(x86)}, $env:ProgramFiles, "$env:LOCALAPPDATA\Programs")) {
        if ($base) { $c += Join-Path $base 'Inno Setup 6\ISCC.exe' }
    }
    $c += (Get-Command ISCC.exe -ErrorAction SilentlyContinue).Source
    return $c | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -First 1
}
$iscc = Find-Iscc
if ($want.Installer -and -not $iscc) {
    $missing.Add('Не найден Inno Setup 6 (ISCC.exe). Установите: winget install JRSoftware.InnoSetup')
} elseif ($iscc -and -not (Test-Path (Join-Path (Split-Path $iscc) 'Languages\Russian.isl'))) {
    $missing.Add("В установке Inno Setup нет Languages\Russian.isl ($iscc). Переустановите Inno Setup.")
}

if ($missing.Count -gt 0) {
    Write-Host "`nНе хватает для сборки:" -ForegroundColor Red
    $missing | ForEach-Object { Write-Host " - $_" -ForegroundColor Red }
    exit 1
}

$dist      = Join-Path $repo 'desktop\build\compose\binaries\main\app\Lyra'
$outDir    = Join-Path $repo 'desktop\build\installer'
$setupExe  = Join-Path $outDir "Lyra-Setup-$propVersion.exe"
$gradlew   = Join-Path $repo 'gradlew.bat'

function Gradle([string[]]$tasks) {
    & $gradlew @tasks --console=plain
    if ($LASTEXITCODE -ne 0) { Die "Gradle завершился с кодом $LASTEXITCODE (задачи: $($tasks -join ' '))" }
}

if ($want.Tests) {
    Step 'Тесты desktop-audio, desktop-platform и desktop'
    # модули, которых ещё нет в settings.gradle.kts (например, desktop-audio до слияния), пропускаются с заметкой
    $included = @(Select-String -Path (Join-Path $repo 'settings.gradle.kts') -Pattern 'include\(\s*"(:[^"]+)"' | ForEach-Object { $_.Matches[0].Groups[1].Value })
    $tasks = @()
    foreach ($m in ':desktop-audio', ':desktop-platform', ':desktop') {
        if ($included -contains $m) { $tasks += "${m}:test" }
        else {
            Write-Host "ПРОПУЩЕНО: модуля $m нет в settings.gradle.kts, его тесты не запускаются." -ForegroundColor Yellow
            Write-Host "::notice::Модуль $m отсутствует в settings.gradle.kts, тесты пропущены"
        }
    }
    Gradle $tasks
}

if ($want.Dist) {
    Step 'Дистрибутив (:desktop:createDistributable)'
    Gradle @(':desktop:createDistributable')
    # UTF-8 в манифесте лаунчера: без него Lyra.exe не запускается из папки с символами вне системной кодовой страницы
    & (Join-Path $repo 'scripts\patch-launcher-manifest.ps1') -Exe (Join-Path $dist 'Lyra.exe')
    if ($LASTEXITCODE -ne 0) { Die 'Не удалось поправить манифест Lyra.exe' }
}
if (($want.Installer -or $want.Smoke) -and -not (Test-Path (Join-Path $dist 'Lyra.exe'))) {
    Die "Нет $dist\Lyra.exe. Сначала выполните этап Dist (:desktop:createDistributable)."
}

if ($want.Installer) {
    Step "Установщик Inno Setup ($propVersion)"
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    & $iscc "/DAppVersion=$propVersion" "/DSourceDir=$dist" "/DOutputDir=$outDir" (Join-Path $repo 'desktop\installer\Lyra.iss')
    if ($LASTEXITCODE -ne 0) { Die "ISCC завершился с кодом $LASTEXITCODE" }
    if (-not (Test-Path $setupExe)) { Die "Установщик не появился: $setupExe" }
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $setupExe).Hash
    Write-Host ("Готово: {0} ({1:N1} МБ), SHA256 {2}" -f $setupExe, ((Get-Item $setupExe).Length / 1MB), $hash)
}

if ($want.Smoke) {
    if (-not (Test-Path $setupExe)) { Die "Нет $setupExe. Сначала выполните этап Installer." }
    Step 'Проверка установки (тихая установка, запуск, обновление, удаление)'
    $smokeArgs = @{ Installer = $setupExe; OutDir = (Join-Path $repo 'desktop\build\smoke'); Scenario = $SmokeScenario }
    if ($AllowOldWindows) { $smokeArgs.AllowOldWindows = $true }
    & (Join-Path $repo 'desktop\installer\smoke-test.ps1') @smokeArgs
    if ($LASTEXITCODE -ne 0) { Die 'Проверка установки не пройдена, см. desktop\build\smoke' }
}

Write-Host "`nГотово." -ForegroundColor Green
if (Test-Path $setupExe) { Write-Host "Установщик: $setupExe" }
