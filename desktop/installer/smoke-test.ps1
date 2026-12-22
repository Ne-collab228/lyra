<#
.SYNOPSIS
  Дымовая проверка установщика Lyra: тихая установка, запуск, установка поверх работающей программы, удаление.
.DESCRIPTION
  Работает и на CI (windows-latest), и локально в Windows 11. Два сценария, результаты считаются отдельно:
    Ascii    — установка в обычную папку (этот вариант получает пользователь по умолчанию), полный цикл;
    Cyrillic — папка программы и папка данных с кириллицей и пробелами («C:\Тест Лира\Lyra»), установка, запуск, самопроверка, удаление.
  LOCALAPPDATA для запускаемых процессов подменяется на временную папку, поэтому настоящие данные Lyra не затрагиваются.
  Скриншоты и журналы кладутся в -OutDir\<сценарий>, в том числе при провале. Тихий выход программы всегда объясняется:
  код выхода, stdout и stderr, файлы hs_err, журнал приложения, записи журнала событий Windows.
.PARAMETER Installer         Lyra-Setup-<версия>.exe
.PARAMETER OutDir            Куда класть скриншоты и журналы
.PARAMETER Scenario          Ascii, Cyrillic или Both (по умолчанию)
.PARAMETER AliveSeconds      Сколько секунд программа должна непрерывно проработать с окном
.PARAMETER AllowOldWindows   Только CI: передать установщику /ALLOWOLDWINDOWS=1 (windows-latest — это Windows Server)
.PARAMETER RequireSelfTest   Требовать, чтобы `Lyra.exe --self-test` существовал и завершился кодом 0 (иначе только предупреждение)
#>
param(
    [Parameter(Mandatory = $true)][string]$Installer,
    [string]$OutDir = (Join-Path (Get-Location) 'smoke-out'),
    [ValidateSet('Ascii', 'Cyrillic', 'Both')][string]$Scenario = 'Both',
    [int]$AliveSeconds = 20,
    [switch]$AllowOldWindows,
    [switch]$RequireSelfTest
)
$ErrorActionPreference = 'Stop'
$Installer = (Resolve-Path -LiteralPath $Installer).Path
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$OutDir = (Resolve-Path -LiteralPath $OutDir).Path

$appId     = '{4C592AD3-E7C9-4FE8-8DD4-03281DBDF12C}_is1'
$uninstKey = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\$appId"
$startLnk  = Join-Path ([Environment]::GetFolderPath('Programs')) 'Lyra.lnk'
$deskLnk   = Join-Path ([Environment]::GetFolderPath('DesktopDirectory')) 'Lyra.lnk'
$realLocal = $env:LOCALAPPDATA
$allFailures = New-Object System.Collections.Generic.List[string]

function Step($t)  { Write-Host "`n=== $t" -ForegroundColor Cyan }
function Warn($t)  { Write-Host "ПРЕДУПРЕЖДЕНИЕ: $t" -ForegroundColor Yellow; Write-Host "::warning::$t" }

function Wait-Until([scriptblock]$cond, [int]$timeoutSec, [int]$stepMs = 500) {
    $end = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $end) { if (& $cond) { return $true }; Start-Sleep -Milliseconds $stepMs }
    return [bool](& $cond)
}

function Take-Screenshot([string]$path) {
    try {
        Add-Type -AssemblyName System.Windows.Forms, System.Drawing
        $b = [System.Windows.Forms.SystemInformation]::VirtualScreen
        $bmp = New-Object System.Drawing.Bitmap $b.Width, $b.Height
        $g = [System.Drawing.Graphics]::FromImage($bmp)
        $g.CopyFromScreen($b.Left, $b.Top, 0, 0, $bmp.Size)
        $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
        $g.Dispose(); $bmp.Dispose()
        Write-Host "скриншот: $path"
    } catch { Warn "скриншот не удался: $($_.Exception.Message)" }
}

# Путь ярлыка в Юникоде (WScript.Shell отдаёт путь в ANSI и портит кириллицу на системах с другой кодовой страницей).
function Get-ShortcutTarget([string]$lnk) {
    $dir = Split-Path -Parent $lnk
    $item = (New-Object -ComObject Shell.Application).Namespace($dir).ParseName((Split-Path -Leaf $lnk))
    if ($item) { return $item.GetLink.Path }
    return $null
}

function Run-Scenario([string]$name) {
    $failures = New-Object System.Collections.Generic.List[string]
    function Fail($t)  { Write-Host "ОШИБКА [$name]: $t" -ForegroundColor Red; $failures.Add($t) }
    function Check($ok, $t) { if ($ok) { Write-Host "ok: $t" } else { Fail $t } }

    $out = Join-Path $OutDir $name.ToLower()
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $root = Join-Path ([IO.Path]::GetTempPath()) ('LyraSmoke-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
    if ($name -eq 'Cyrillic') {
        $installTop = Join-Path $env:SystemDrive 'Тест Лира'
        $installDir = Join-Path $installTop 'Lyra'
        $fakeLocal  = Join-Path $root 'Данные Лира'
    } else {
        $installTop = Join-Path $env:SystemDrive 'LyraSmoke Test'
        $installDir = Join-Path $installTop 'Lyra'
        $fakeLocal  = Join-Path $root 'local data'
    }
    $dataDir = Join-Path $fakeLocal 'Lyra'
    $marker  = Join-Path $dataDir 'smoke-marker.txt'
    New-Item -ItemType Directory -Force -Path $installDir, $dataDir | Out-Null
    Step "[$name] папка программы: $installDir; данные: $dataDir"
    $env:LOCALAPPDATA = $fakeLocal

    function Run-Installer([string]$tag) {
        $log = Join-Path $out "installer-$tag.log"
        $iargs = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-', '/CURRENTUSER', "/DIR=`"$installDir`"", '/TASKS=desktopicon', "/LOG=`"$log`"")
        if ($AllowOldWindows) { $iargs += '/ALLOWOLDWINDOWS=1' }
        return (Start-Process -FilePath $Installer -ArgumentList $iargs -Wait -PassThru).ExitCode
    }
    function Lyra-Processes { Get-Process -Name 'Lyra' -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($installDir, [StringComparison]::OrdinalIgnoreCase) } }
    function Lyra-Window { @(Lyra-Processes | Where-Object { $_.Refresh(); -not $_.HasExited -and $_.MainWindowHandle -ne [IntPtr]::Zero }).Count -gt 0 }

    # Запуск с перехватом stdout/stderr; если процесс ушёл молча, собираем всё, что может объяснить причину.
    function Start-Lyra([string[]]$lyraArgs, [string]$tag) {
        $so = Join-Path $out "lyra-$tag-stdout.txt"; $se = Join-Path $out "lyra-$tag-stderr.txt"
        $sp = @{ FilePath = (Join-Path $installDir 'Lyra.exe'); WorkingDirectory = $installDir; PassThru = $true; RedirectStandardOutput = $so; RedirectStandardError = $se }
        if ($lyraArgs) { $sp.ArgumentList = $lyraArgs }
        return Start-Process @sp
    }
    function Explain-Exit($proc, [string]$tag, [datetime]$since) {
        Write-Host ("   процесс: завершён=$($proc.HasExited)" + $(if ($proc.HasExited) { ", код выхода=$($proc.ExitCode)" }))
        foreach ($f in "lyra-$tag-stdout.txt", "lyra-$tag-stderr.txt") {
            $p = Join-Path $out $f
            if ((Test-Path $p) -and (Get-Item $p).Length -gt 0) { Write-Host "   --- $f"; Get-Content -LiteralPath $p -TotalCount 60 | ForEach-Object { Write-Host "   > $_" } }
            else { Write-Host "   ${f}: пусто" }
        }
        Get-ChildItem -LiteralPath $dataDir -Recurse -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "   данные: $($_.FullName)" }
        Get-ChildItem -Path $installDir, $env:TEMP, (Get-Location).Path -Filter 'hs_err_pid*.log' -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "   hs_err: $($_.FullName)"; Copy-Item $_.FullName $out -Force }
        try {
            Get-WinEvent -FilterHashtable @{ LogName = 'Application'; StartTime = $since } -ErrorAction Stop |
                Where-Object { $_.Message -match 'Lyra|java|jpackage' } | Select-Object -First 5 |
                ForEach-Object { Write-Host "   событие Windows: $($_.ProviderName): $($_.Message.Substring(0, [Math]::Min(300, $_.Message.Length)))" }
        } catch { }
        $cfg = Join-Path $installDir 'app\Lyra.cfg'
        if (Test-Path -LiteralPath $cfg) { Copy-Item -LiteralPath $cfg -Destination (Join-Path $out 'Lyra.cfg') -Force }
        Write-Host "   кодовая страница ANSI: $([Globalization.CultureInfo]::CurrentCulture.TextInfo.ANSICodePage), OEM: $([Globalization.CultureInfo]::CurrentCulture.TextInfo.OEMCodePage)"
    }

    try {
        Step "[$name] 1. Тихая установка"
        $code = Run-Installer 'install'
        Check ($code -eq 0) "установщик завершился с кодом 0 (код $code)"

        Step "[$name] 2. Файлы, ярлыки, запись об удалении"
        foreach ($f in 'Lyra.exe', 'app', 'runtime\bin\java.dll', 'unins000.exe') { Check (Test-Path -LiteralPath (Join-Path $installDir $f)) "есть $f" }
        Check ((Get-ChildItem -LiteralPath (Join-Path $installDir 'app') -Filter '*.jar' -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0) 'в app есть jar-файлы'
        foreach ($l in @($startLnk, $deskLnk)) {
            if (Test-Path -LiteralPath $l) {
                $t = Get-ShortcutTarget $l
                Check ($t -ieq (Join-Path $installDir 'Lyra.exe')) "ярлык $(Split-Path $l -Leaf) в $(Split-Path $l -Parent) ведёт на Lyra.exe (цель: $t)"
            } else { Fail "нет ярлыка $l" }
        }
        $reg = Get-ItemProperty -Path $uninstKey -ErrorAction SilentlyContinue
        Check ($null -ne $reg -and $reg.DisplayName -eq 'Lyra') 'запись об удалении в настройках Windows (HKCU Uninstall)'

        Step "[$name] 2b. Самопроверка (FFmpeg, декодирование Opus и AAC)"
        $since = Get-Date
        $st = Start-Lyra @('--self-test') 'selftest'
        if (-not $st.WaitForExit($(if ($RequireSelfTest) { 180000 } else { 30000 }))) {
            Lyra-Processes | Stop-Process -Force -ErrorAction SilentlyContinue
            if ($RequireSelfTest) { Fail 'Lyra.exe --self-test не завершилась вовремя' } else { Warn "[$name] Lyra.exe --self-test не завершилась за 30 с (ключ, видимо, ещё не реализован)" }
        } else {
            $resFile = Join-Path $dataDir 'self-test.txt'
            if (Test-Path -LiteralPath $resFile) { Copy-Item -LiteralPath $resFile -Destination (Join-Path $out 'self-test.txt') -Force; Get-Content -LiteralPath $resFile | ForEach-Object { Write-Host "   $_" } }
            if ($st.ExitCode -eq 0) { Write-Host 'ok: самопроверка прошла' }
            else {
                Explain-Exit $st 'selftest' $since
                if ($RequireSelfTest) { Fail "самопроверка не пройдена (код $($st.ExitCode))" } else { Warn "[$name] самопроверка не пройдена или не реализована (код $($st.ExitCode)) — пока не обязательна" }
            }
        }

        Step "[$name] 3. Запуск: процесс и окно должны продержаться $AliveSeconds с"
        Set-Content -LiteralPath $marker -Value 'данные пользователя' -Encoding UTF8
        $since = Get-Date
        $launched = Start-Lyra @() 'run'
        $hasWindow = Wait-Until { Lyra-Window } 90
        Check $hasWindow 'у программы появилось главное окно (за 90 с)'
        if ($hasWindow) {
            $until = (Get-Date).AddSeconds($AliveSeconds); $stable = $true
            while ((Get-Date) -lt $until) { if (-not (Lyra-Window)) { $stable = $false; break }; Start-Sleep -Milliseconds 500 }
            Check $stable "процесс и окно живы $AliveSeconds с подряд"
            Start-Sleep -Seconds 3
        } else { $launched.Refresh(); Explain-Exit $launched 'run' $since }
        Take-Screenshot (Join-Path $out 'desktop.png')

        Step "[$name] 4. Журнал программы"
        $logs = @(Get-ChildItem -LiteralPath $dataDir -Recurse -File -Include '*.log', '*.txt' -ErrorAction SilentlyContinue | Where-Object { $_.Name -notin 'smoke-marker.txt', 'self-test.txt' })
        if ($logs.Count -eq 0) { Fail "журнал программы не найден в $dataDir" }
        foreach ($l in $logs) {
            Copy-Item -LiteralPath $l.FullName -Destination (Join-Path $out ('app-' + $l.Name)) -Force
            $bad = @(Select-String -LiteralPath $l.FullName -Pattern '\b(ERROR|FATAL|SEVERE)\b|Exception|\s[EF]/\w+:' -CaseSensitive:$true | Select-Object -First 10)
            Check ($bad.Count -eq 0) "в журнале $($l.Name) нет ошибок"
            $bad | ForEach-Object { Write-Host "   $($_.Line)" }
        }

        if ($name -eq 'Ascii') {
            Step "[$name] 5. Установка поверх работающей программы"
            Check ($null -ne (Lyra-Processes)) 'программа ещё работает перед обновлением'
            $code = Run-Installer 'upgrade'
            Check ($code -eq 0) "повторная установка завершилась с кодом 0 (код $code)"
            Check ($null -eq (Lyra-Processes)) 'работающая программа была закрыта установщиком'
            Check (Test-Path -LiteralPath (Join-Path $installDir 'Lyra.exe')) 'после обновления Lyra.exe на месте'
            Check (Test-Path -LiteralPath $marker) 'данные пользователя сохранились при обновлении'
        } else {
            Lyra-Processes | Stop-Process -Force -ErrorAction SilentlyContinue
        }

        Step "[$name] 6. Удаление"
        $ulog = Join-Path $out 'uninstall.log'
        Start-Process -FilePath (Join-Path $installDir 'unins000.exe') -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$ulog`"" -Wait | Out-Null
        # деинсталлятор Inno перезапускает себя из временной папки, поэтому ждём результат, а не процесс
        Check (Wait-Until { -not (Test-Path -LiteralPath $installDir) } 90) 'папка программы удалена'
        Check (-not (Test-Path -LiteralPath $startLnk)) 'ярлык в меню «Пуск» удалён'
        Check (-not (Test-Path -LiteralPath $deskLnk)) 'ярлык на рабочем столе удалён'
        Check ($null -eq (Get-ItemProperty -Path $uninstKey -ErrorAction SilentlyContinue)) 'запись об удалении убрана'
        Check (Test-Path -LiteralPath $marker) 'данные пользователя после удаления остались (по умолчанию)'
    }
    catch {
        Fail "непредвиденная ошибка: $($_.Exception.Message)"
        Write-Host $_.ScriptStackTrace
    }
    finally {
        Lyra-Processes | Stop-Process -Force -ErrorAction SilentlyContinue
        if (-not (Test-Path (Join-Path $out 'desktop.png'))) { Take-Screenshot (Join-Path $out 'desktop-final.png') }
        $u = Join-Path $installDir 'unins000.exe'
        if (Test-Path -LiteralPath $u) { Start-Process -FilePath $u -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART' -Wait | Out-Null; Start-Sleep -Seconds 5 }
        $env:LOCALAPPDATA = $realLocal
        Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $installTop -Recurse -Force -ErrorAction SilentlyContinue
    }
    foreach ($f in $failures) { $allFailures.Add("[$name] $f") }
    if ($failures.Count -eq 0) { Write-Host "`n[$name] все проверки пройдены" -ForegroundColor Green } else { Write-Host "`n[$name] провалено проверок: $($failures.Count)" -ForegroundColor Red }
}

if ($Scenario -in 'Ascii', 'Both')    { Run-Scenario 'Ascii' }
if ($Scenario -in 'Cyrillic', 'Both') { Run-Scenario 'Cyrillic' }

if ($allFailures.Count -gt 0) {
    Write-Host "`nИтого провалено проверок: $($allFailures.Count)" -ForegroundColor Red
    $allFailures | ForEach-Object { Write-Host " - $_" }
    exit 1
}
Write-Host "`nВсе проверки пройдены." -ForegroundColor Green
