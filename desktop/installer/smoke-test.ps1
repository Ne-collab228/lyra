<#
.SYNOPSIS
  Дымовая проверка установщика Lyra: тихая установка, запуск, установка поверх работающей программы, удаление.
.DESCRIPTION
  Работает и на CI (windows-latest), и локально в Windows 11. Все данные проверки лежат во временной папке;
  LOCALAPPDATA для запускаемых процессов подменяется на неё, поэтому настоящие данные Lyra не затрагиваются
  (если программа берёт путь из переменной окружения; иначе проверка данных пользователя помечается предупреждением).
  В конце установленная копия удаляется. Скриншот и журналы кладутся в -OutDir, в том числе при провале.
.PARAMETER Installer         Lyra-Setup-<версия>.exe
.PARAMETER OutDir            Куда класть скриншот и журналы
.PARAMETER AliveSeconds      Сколько секунд программа должна непрерывно проработать с окном
.PARAMETER RequireSelfTest   Требовать, чтобы `Lyra.exe --self-test` существовал и завершился кодом 0 (иначе только предупреждение)
.PARAMETER AllowOldWindows   Только CI: передать установщику /ALLOWOLDWINDOWS=1 (windows-latest — это Windows Server)
#>
param(
    [Parameter(Mandatory = $true)][string]$Installer,
    [string]$OutDir = (Join-Path (Get-Location) 'smoke-out'),
    [int]$AliveSeconds = 20,
    [switch]$AllowOldWindows,
    [switch]$RequireSelfTest
)
$ErrorActionPreference = 'Stop'
$Installer = (Resolve-Path -LiteralPath $Installer).Path
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$OutDir = (Resolve-Path -LiteralPath $OutDir).Path

$root       = Join-Path ([IO.Path]::GetTempPath()) ('LyraSmoke-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
# пробелы и кириллица и в папке программы, и в папке данных — как у пользователей с русским именем в Windows
$installTop = Join-Path $env:SystemDrive 'Тест Лира'
$installDir = Join-Path $installTop 'Lyra'
$fakeLocal  = Join-Path $root 'Данные Лира'
$dataDir    = Join-Path $fakeLocal 'Lyra'
$marker     = Join-Path $dataDir 'smoke-marker.txt'
$appId      = '{4C592AD3-E7C9-4FE8-8DD4-03281DBDF12C}_is1'
$uninstKey  = "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\$appId"
$startLnk   = Join-Path ([Environment]::GetFolderPath('Programs')) 'Lyra.lnk'
$deskLnk    = Join-Path ([Environment]::GetFolderPath('DesktopDirectory')) 'Lyra.lnk'
New-Item -ItemType Directory -Force -Path $installDir, $dataDir | Out-Null
Write-Host "папка программы: $installDir; данные: $dataDir"

$script:failures = New-Object System.Collections.Generic.List[string]
function Step($t)  { Write-Host "`n=== $t" -ForegroundColor Cyan }
function Fail($t)  { Write-Host "ОШИБКА: $t" -ForegroundColor Red; $script:failures.Add($t) }
function Check($ok, $t) { if ($ok) { Write-Host "ok: $t" } else { Fail $t } }
function Warn($t)  { Write-Host "ПРЕДУПРЕЖДЕНИЕ: $t" -ForegroundColor Yellow; Write-Host "::warning::$t" }

# Дочерние процессы (установщик, программа) видят подменённый LOCALAPPDATA; оболочка Windows (ярлыки) использует настоящий.
$realLocal = $env:LOCALAPPDATA
$env:LOCALAPPDATA = $fakeLocal

function Run-Installer([string]$tag) {
    $log = Join-Path $OutDir "installer-$tag.log"
    $iargs = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-', '/CURRENTUSER', "/DIR=`"$installDir`"", '/TASKS=desktopicon', "/LOG=`"$log`"")
    if ($AllowOldWindows) { $iargs += '/ALLOWOLDWINDOWS=1' }
    $p = Start-Process -FilePath $Installer -ArgumentList $iargs -Wait -PassThru
    return $p.ExitCode
}

function Lyra-Processes { Get-Process -Name 'Lyra' -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($installDir, [StringComparison]::OrdinalIgnoreCase) } }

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

try {
    Step '1. Тихая установка в свою папку'
    $code = Run-Installer 'install'
    Check ($code -eq 0) "установщик завершился с кодом 0 (код $code)"

    Step '2. Файлы, ярлыки, запись об удалении'
    foreach ($f in 'Lyra.exe', 'app', 'runtime\bin\java.dll', 'unins000.exe') {
        Check (Test-Path -LiteralPath (Join-Path $installDir $f)) "есть $f"
    }
    Check ((Get-ChildItem -LiteralPath (Join-Path $installDir 'app') -Filter '*.jar' -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0) 'в app есть jar-файлы'
    $sh = New-Object -ComObject WScript.Shell
    foreach ($l in @($startLnk, $deskLnk)) {
        if (Test-Path -LiteralPath $l) {
            $t = $sh.CreateShortcut($l).TargetPath
            Check ($t -ieq (Join-Path $installDir 'Lyra.exe')) "ярлык $(Split-Path $l -Leaf) в $(Split-Path $l -Parent) ведёт на Lyra.exe"
        } else { Fail "нет ярлыка $l" }
    }
    $reg = Get-ItemProperty -Path $uninstKey -ErrorAction SilentlyContinue
    Check ($null -ne $reg -and $reg.DisplayName -eq 'Lyra') 'запись об удалении в настройках Windows (HKCU Uninstall)'

    Step '2b. Самопроверка: нативные библиотеки FFmpeg и декодирование Opus и AAC в пути с кириллицей'
    $st = Start-Process -FilePath (Join-Path $installDir 'Lyra.exe') -ArgumentList '--self-test' -WorkingDirectory $installDir -PassThru
    if (-not $st.WaitForExit($(if ($RequireSelfTest) { 180000 } else { 30000 }))) {
        Get-Process -Name 'Lyra' -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($installDir, [StringComparison]::OrdinalIgnoreCase) } | Stop-Process -Force -ErrorAction SilentlyContinue
        if ($RequireSelfTest) { Fail 'Lyra.exe --self-test не завершилась вовремя' } else { Warn 'Lyra.exe --self-test не завершилась за 30 с (ключ, видимо, ещё не реализован)' }
    }
    else {
        $resFile = Join-Path $dataDir 'self-test.txt'
        if (Test-Path -LiteralPath $resFile) { Copy-Item -LiteralPath $resFile -Destination (Join-Path $OutDir 'self-test.txt') -Force; Get-Content -LiteralPath $resFile | ForEach-Object { Write-Host "   $_" } }
        if ($st.ExitCode -eq 0) { Write-Host 'ok: самопроверка прошла' }
        elseif ($RequireSelfTest) { Fail "самопроверка не пройдена (код $($st.ExitCode)); подробности в self-test.txt" }
        else { Warn "самопроверка не пройдена или не реализована (код $($st.ExitCode)) — пока не обязательна" }
    }

    Step "3. Запуск: процесс и окно должны продержаться $AliveSeconds с"
    Set-Content -LiteralPath $marker -Value 'данные пользователя' -Encoding UTF8
    $launched = Start-Process -FilePath (Join-Path $installDir 'Lyra.exe') -WorkingDirectory $installDir -PassThru
    # jpackage может запускать JVM в дочернем процессе, поэтому ищем процесс Lyra с окном по пути установки, а не держимся за PID
    function Lyra-Window { @(Lyra-Processes | Where-Object { $_.Refresh(); -not $_.HasExited -and $_.MainWindowHandle -ne [IntPtr]::Zero }).Count -gt 0 }
    $hasWindow = Wait-Until { Lyra-Window } 90
    Check $hasWindow 'у программы появилось главное окно (за 90 с)'
    if (-not $hasWindow) {
        # диагностика: что стало с процессом, что в папке данных, и запуск того же через java.exe с выводом в файл
        $launched.Refresh()
        Write-Host ("   процесс запуска: завершён=$($launched.HasExited)" + $(if ($launched.HasExited) { ", код=$($launched.ExitCode)" }))
        Get-ChildItem -LiteralPath $dataDir -Recurse -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "   данные: $($_.FullName)" }
        Get-Process | Where-Object { $_.Path -and $_.Path.StartsWith($installDir, [StringComparison]::OrdinalIgnoreCase) } | ForEach-Object { Write-Host "   процесс: $($_.Name) $($_.Id)" }
        Get-Process -Name 'Lyra' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
        $cfg = Join-Path $installDir 'app\Lyra.cfg'
        if (Test-Path -LiteralPath $cfg) { Copy-Item -LiteralPath $cfg -Destination (Join-Path $OutDir 'Lyra.cfg') -Force }
        $out = Join-Path $OutDir 'app-console.txt'; $err = Join-Path $OutDir 'app-console-err.txt'
        $dbg = Start-Process -FilePath (Join-Path $installDir 'runtime\bin\java.exe') -ArgumentList '-Dfile.encoding=UTF-8', '-cp', "`"$installDir\app\*`"", 'com.volna.music.desktop.MainKt' -WorkingDirectory $installDir -PassThru -RedirectStandardOutput $out -RedirectStandardError $err
        [void]$dbg.WaitForExit(25000)
        if (-not $dbg.HasExited) { Stop-Process -Id $dbg.Id -Force -ErrorAction SilentlyContinue; Write-Host '   java.exe: за 25 с не завершилась (окно, возможно, было)' } else { Write-Host "   java.exe завершилась с кодом $($dbg.ExitCode)" }
        foreach ($f in $out, $err) { if (Test-Path $f) { Get-Content -LiteralPath $f -TotalCount 60 | ForEach-Object { Write-Host "   > $_" } } }
        Take-Screenshot (Join-Path $OutDir 'desktop-java.png')
    }
    if ($hasWindow) {
        $until = (Get-Date).AddSeconds($AliveSeconds)
        $stable = $true
        while ((Get-Date) -lt $until) {
            if (-not (Lyra-Window)) { $stable = $false; break }
            Start-Sleep -Milliseconds 500
        }
        Check $stable "процесс и окно живы $AliveSeconds с подряд"
    }
    Take-Screenshot (Join-Path $OutDir 'desktop.png')

    Step '4. Журнал программы'
    $logs = @(Get-ChildItem -LiteralPath $dataDir -Recurse -File -Include '*.log', '*.txt' -ErrorAction SilentlyContinue | Where-Object { $_.Name -ne 'smoke-marker.txt' })
    if ($logs.Count -eq 0) {
        Warn "журнал программы не найден в $dataDir (программа, возможно, не берёт путь из LOCALAPPDATA) — проверка ошибок пропущена"
    } else {
        foreach ($l in $logs) {
            Copy-Item -LiteralPath $l.FullName -Destination (Join-Path $OutDir ('app-' + $l.Name)) -Force
            $bad = @(Select-String -LiteralPath $l.FullName -Pattern '\b(ERROR|FATAL|SEVERE)\b|Exception|Не удалось' -CaseSensitive:$false | Select-Object -First 10)
            Check ($bad.Count -eq 0) "в журнале $($l.Name) нет ошибок"
            $bad | ForEach-Object { Write-Host "   $($_.Line)" }
        }
    }

    Step '5. Установка поверх работающей программы'
    Check ($null -ne (Lyra-Processes)) 'программа ещё работает перед обновлением'
    $code = Run-Installer 'upgrade'
    Check ($code -eq 0) "повторная установка завершилась с кодом 0 (код $code)"
    Check ($null -eq (Lyra-Processes)) 'работающая программа была закрыта установщиком'
    Check (Test-Path -LiteralPath (Join-Path $installDir 'Lyra.exe')) 'после обновления Lyra.exe на месте'
    Check (Test-Path -LiteralPath $marker) 'данные пользователя сохранились при обновлении'

    Step '6. Удаление'
    $unins = Join-Path $installDir 'unins000.exe'
    $ulog = Join-Path $OutDir 'uninstall.log'
    Start-Process -FilePath $unins -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$ulog`"" -Wait | Out-Null
    # деинсталлятор Inno перезапускает себя из временной папки, поэтому ждём результат, а не процесс
    $gone = Wait-Until { -not (Test-Path -LiteralPath $installDir) } 90
    Check $gone 'папка программы удалена'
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
    Get-Process -Name 'Lyra' -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($installDir, [StringComparison]::OrdinalIgnoreCase) } | Stop-Process -Force -ErrorAction SilentlyContinue
    if (-not (Test-Path (Join-Path $OutDir 'desktop.png'))) { Take-Screenshot (Join-Path $OutDir 'desktop-final.png') }
    # если проверка оборвалась до удаления — убрать установленную копию, чтобы не оставлять ярлыки и запись в настройках
    $u = Join-Path $installDir 'unins000.exe'
    if (Test-Path -LiteralPath $u) { Start-Process -FilePath $u -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART' -Wait | Out-Null; Start-Sleep -Seconds 5 }
    $env:LOCALAPPDATA = $realLocal
    Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $installTop -Recurse -Force -ErrorAction SilentlyContinue
}

if ($script:failures.Count -gt 0) {
    Write-Host "`nПровалено проверок: $($script:failures.Count)" -ForegroundColor Red
    $script:failures | ForEach-Object { Write-Host " - $_" }
    exit 1
}
Write-Host "`nВсе проверки пройдены." -ForegroundColor Green
