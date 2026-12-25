<#
.SYNOPSIS
  Дымовая проверка установщика Lyra: тихая установка, запуск, установка поверх работающей программы, удаление.
.DESCRIPTION
  Работает и на CI (windows-latest), и локально в Windows 10 (сборка 19041 и новее) или 11. Сценарии считаются отдельно:
    Ascii    — установка в обычную папку (этот вариант получает пользователь по умолчанию), полный цикл;
    Latin1   — символы вне ASCII, но в системной кодовой странице 1252 («C:\Café Lýra»): проверяет, что допустимые символы работают;
    Foreign  — выбрана папка с чужими файлами (в том числе подпапки app и runtime): установка, обновление и удаление ничего чужого не трогают;
    Cyrillic — кириллица и пробелы («C:\Тест Лира\Lyra»). Если системная кодовая страница кириллицу не содержит (английская Windows),
               установщик ОБЯЗАН отказаться с понятным сообщением (лаунчер Java в такой папке не запускается); если содержит (русская Windows) — полный цикл.
  LOCALAPPDATA для запускаемых процессов подменяется на временную папку, поэтому настоящие данные Lyra не затрагиваются.
  Скриншоты и журналы кладутся в -OutDir\<сценарий>, в том числе при провале. Тихий выход программы всегда объясняется:
  код выхода, stdout и stderr, файлы hs_err, журнал приложения, записи журнала событий Windows.
.PARAMETER Installer         Lyra-Setup-<версия>.exe
.PARAMETER OutDir            Куда класть скриншоты и журналы
.PARAMETER Scenario          Ascii, Latin1, Cyrillic, Foreign или Both (все, по умолчанию)
.PARAMETER AliveSeconds      Сколько секунд программа должна непрерывно проработать с окном
#>
param(
    [Parameter(Mandatory = $true)][string]$Installer,
    [string]$OutDir = (Join-Path (Get-Location) 'smoke-out'),
    [ValidateSet('Ascii', 'Latin1', 'Cyrillic', 'Foreign', 'Both')][string]$Scenario = 'Both',
    [int]$AliveSeconds = 20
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

Add-Type -TypeDefinition @'
using System; using System.Runtime.InteropServices;
public static class LyraInput {
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] public static extern void mouse_event(uint flags, uint dx, uint dy, uint data, UIntPtr extra);
}
'@
function Click-LyraWindow([int]$dx, [int]$dy) {
    $p = Lyra-Processes | Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero } | Select-Object -First 1
    if (-not $p) { Warn 'окно для щелчка не найдено'; return }
    $r = New-Object LyraInput+RECT
    [void][LyraInput]::GetWindowRect($p.MainWindowHandle, [ref]$r)
    [void][LyraInput]::SetForegroundWindow($p.MainWindowHandle); Start-Sleep -Milliseconds 300
    [void][LyraInput]::SetCursorPos($r.Left + $dx, $r.Top + $dy); Start-Sleep -Milliseconds 200
    [LyraInput]::mouse_event(0x2, 0, 0, 0, [UIntPtr]::Zero); Start-Sleep -Milliseconds 80; [LyraInput]::mouse_event(0x4, 0, 0, 0, [UIntPtr]::Zero)
    Write-Host "щелчок в окне Lyra: $($r.Left + $dx),$($r.Top + $dy)"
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

# Можно ли записать путь в системной ANSI-кодовой странице без потерь (так его читает лаунчер Java).
function Test-AnsiPath([string]$p) {
    $cp = [Globalization.CultureInfo]::CurrentCulture.TextInfo.ANSICodePage
    if ($cp -eq 65001) { return $true }
    try { $enc = [Text.Encoding]::GetEncoding($cp, [Text.EncoderFallback]::ExceptionFallback, [Text.DecoderFallback]::ExceptionFallback) } catch { return $true }
    try { [void]$enc.GetBytes($p); return $true } catch { return $false }
}

# Запуск установщика/деинсталлятора с ограничением по времени: зависший мастер не должен подвешивать весь прогон.
function Invoke-Setup([string]$exe, [string[]]$setupArgs, [string]$log, [int]$timeoutSec = 240) {
    $p = Start-Process -FilePath $exe -ArgumentList $setupArgs -PassThru
    if (-not $p.WaitForExit($timeoutSec * 1000)) {
        Write-Host "ОШИБКА: $(Split-Path $exe -Leaf) не завершился за $timeoutSec с, завершаю принудительно" -ForegroundColor Red
        if ($log -and (Test-Path -LiteralPath $log)) { Get-Content -LiteralPath $log -Tail 25 | ForEach-Object { Write-Host "   > $_" } }
        Get-Process | Where-Object { $_.Name -like 'Lyra-Setup*' -or $_.Name -like 'unins*' } | Stop-Process -Force -ErrorAction SilentlyContinue
        return -999
    }
    return $p.ExitCode
}

# Расшифровка кода выхода процесса.
function Explain-ExitCode([int]$c) {
    $u = [BitConverter]::ToUInt32([BitConverter]::GetBytes($c), 0)
    $hex = '0x{0:X8}' -f $u
    switch ($u) {
        0 { return "${hex}: нормальное завершение" }
        1 { return "${hex}: общая ошибка приложения" }
        2 { return "${hex}: лаунчер jpackage не смог запустить Java (например, 'could not find java.dll' из-за символов в пути)" }
        3221225725 { return "${hex}: STATUS_STACK_OVERFLOW, переполнение стека в нативном коде (в графике или JNI)" }
        3221225477 { return "${hex}: STATUS_ACCESS_VIOLATION, нарушение доступа в нативном коде" }
        3221226505 { return "${hex}: STATUS_STACK_BUFFER_OVERRUN / fail-fast" }
        3221225786 { return "${hex}: STATUS_CONTROL_C_EXIT, процесс принудительно прерван" }
        3221225781 { return "${hex}: STATUS_DLL_NOT_FOUND, не найдена библиотека DLL" }
        default { return "${hex}: неизвестный код" }
    }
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
    } elseif ($name -eq 'Latin1') {
        $installTop = Join-Path $env:SystemDrive 'Café Lýra'
        $installDir = Join-Path $installTop 'Lyra'
        $fakeLocal  = Join-Path $root 'Dätä Ünï'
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
        return Invoke-Setup $Installer $iargs $log
    }
    function Lyra-Processes { Get-Process -Name 'Lyra' -ErrorAction SilentlyContinue | Where-Object { $_.Path -and $_.Path.StartsWith($installDir, [StringComparison]::OrdinalIgnoreCase) } }
    function Lyra-Window { @(Lyra-Processes | Where-Object { $_.Refresh(); -not $_.HasExited -and $_.MainWindowHandle -ne [IntPtr]::Zero }).Count -gt 0 }
    # Первым появляется окно-заставка с логотипом: по наличию окна нельзя судить о запуске. Интерфейс нарисован, когда в журнале
    # появилась новая строка «Запуск по этапам» (Get-Content читает файл, который программа ещё пишет).
    $appLog = Join-Path $dataDir 'logs\lyra.log'
    function Ready-Count { if (Test-Path -LiteralPath $appLog) { @(Get-Content -LiteralPath $appLog -Encoding UTF8 -ErrorAction SilentlyContinue | Where-Object { $_ -match 'Запуск по этапам' }).Count } else { 0 } }
    function Wait-Ready([int]$before) { Wait-Until { (Ready-Count) -gt $before -and (Lyra-Window) } 90 }

    # Запуск с перехватом stdout/stderr; если процесс ушёл молча, собираем всё, что может объяснить причину.
    function Start-Lyra([string[]]$lyraArgs, [string]$tag) {
        $so = Join-Path $out "lyra-$tag-stdout.txt"; $se = Join-Path $out "lyra-$tag-stderr.txt"
        $sp = @{ FilePath = (Join-Path $installDir 'Lyra.exe'); WorkingDirectory = $installDir; PassThru = $true; RedirectStandardOutput = $so; RedirectStandardError = $se }
        if ($lyraArgs) { $sp.ArgumentList = $lyraArgs }
        return Start-Process @sp
    }
    function Explain-Exit($proc, [string]$tag, [datetime]$since) {
        Write-Host ("   процесс: завершён=$($proc.HasExited)" + $(if ($proc.HasExited) { ", код выхода=$($proc.ExitCode) (" + (Explain-ExitCode $proc.ExitCode) + ")" }))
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
        if (-not (Test-AnsiPath $installDir)) {
            Step "[$name] путь не помещается в системную кодовую страницу ($([Globalization.CultureInfo]::CurrentCulture.TextInfo.ANSICodePage)): установщик должен отказать"
            $code = Run-Installer 'refuse'
            Check ($code -ne 0) "установщик отказал (код $code)"
            Check (-not (Test-Path -LiteralPath (Join-Path $installDir 'Lyra.exe'))) 'файлы в такую папку не скопированы'
            $logText = Get-Content -LiteralPath (Join-Path $out 'installer-refuse.log') -Raw -ErrorAction SilentlyContinue
            Check ($logText -match 'кодовой странице|code page') 'в журнале установщика есть объяснение про кодовую страницу'
            return
        }
        Step "[$name] 1. Тихая установка"
        $code = Run-Installer 'install'
        Check ($code -eq 0) "установщик завершился с кодом 0 (код $code)"

        Step "[$name] 2. Файлы, ярлыки, запись об удалении"
        foreach ($f in 'Lyra.exe', 'app', 'runtime\bin\java.dll', 'unins000.exe') { Check (Test-Path -LiteralPath (Join-Path $installDir $f)) "есть $f" }
        Check ((Get-ChildItem -LiteralPath (Join-Path $installDir 'app') -Filter '*.jar' -ErrorAction SilentlyContinue | Measure-Object).Count -gt 0) 'в app есть jar-файлы'
        Check (Test-Path -LiteralPath (Join-Path $installDir 'app\lyra.jsa')) 'установщик построил архив классов app\lyra.jsa (быстрый запуск)'
        foreach ($l in @($startLnk, $deskLnk)) {
            if (Test-Path -LiteralPath $l) {
                $t = Get-ShortcutTarget $l
                Check ($t -ieq (Join-Path $installDir 'Lyra.exe')) "ярлык $(Split-Path $l -Leaf) в $(Split-Path $l -Parent) ведёт на Lyra.exe (цель: $t)"
            } else { Fail "нет ярлыка $l" }
        }
        $reg = Get-ItemProperty -Path $uninstKey -ErrorAction SilentlyContinue
        Check ($null -ne $reg -and $reg.DisplayName -eq 'Lyra') 'запись об удалении в настройках Windows (HKCU Uninstall)'

        Step "[$name] 2b. Самопроверка: нативные библиотеки FFmpeg, декодирование Opus и AAC (Lyra.exe --self-test)"
        $since = Get-Date
        $st = Start-Lyra @('--self-test') 'selftest'
        if (-not $st.WaitForExit(180000)) {
            Lyra-Processes | Stop-Process -Force -ErrorAction SilentlyContinue
            Fail 'Lyra.exe --self-test не завершилась за 180 с'
        } else {
            $resFile = Join-Path $dataDir 'self-test.txt'
            if (Test-Path -LiteralPath $resFile) { Copy-Item -LiteralPath $resFile -Destination (Join-Path $out 'self-test.txt') -Force; Get-Content -LiteralPath $resFile | ForEach-Object { Write-Host "   $_" } }
            Check ($st.ExitCode -eq 0) "самопроверка прошла (код $($st.ExitCode))"
            if ($st.ExitCode -ne 0) { Explain-Exit $st 'selftest' $since }
        }

        Step "[$name] 3. Запуск: процесс и окно должны продержаться $AliveSeconds с"
        Set-Content -LiteralPath $marker -Value 'данные пользователя' -Encoding UTF8
        $since = Get-Date
        $before = Ready-Count
        $launched = Start-Lyra @() 'run'
        $hasWindow = Wait-Ready $before
        if (-not $hasWindow) {
            # у приложения есть защита от падения в графике (RenderMode): после падения при следующем запуске эффекты выключены.
            # Первое падение видно как предупреждение; обязательно, чтобы второй запуск заработал.
            $launched.Refresh()
            $safe = Test-Path -LiteralPath (Join-Path $dataDir 'render.safe')
            $ec = if ($launched.HasExited) { "код $($launched.ExitCode): $(Explain-ExitCode $launched.ExitCode)" } else { 'процесс ещё жив, но окна нет' }
            Warn "[$name] первый запуск не дал окна ($ec; render.safe=$safe): пробую второй запуск, чтобы проверить безопасный режим"
            Copy-Item -LiteralPath (Join-Path $dataDir 'logs\lyra.log') -Destination (Join-Path $out 'app-first-run.log') -Force -ErrorAction SilentlyContinue
            Lyra-Processes | Stop-Process -Force -ErrorAction SilentlyContinue
            $since = Get-Date
            $before = Ready-Count
            $launched = Start-Lyra @() 'run2'
            $hasWindow = Wait-Ready $before
        }
        Check $hasWindow 'у программы появилось главное окно с интерфейсом (за 90 с)'
        if ($hasWindow) {
            # пропустить приветствие настоящим щелчком мыши по «Пропустить» (смещение от левого верхнего угла окна 728x63 при размере по умолчанию)
            Start-Sleep -Seconds 6
            Click-LyraWindow 728 63
            $until = (Get-Date).AddSeconds($AliveSeconds); $stable = $true
            while ((Get-Date) -lt $until) { if (-not (Lyra-Window)) { $stable = $false; break }; Start-Sleep -Milliseconds 500 }
            Check $stable "процесс и окно живы $AliveSeconds с подряд"
            Start-Sleep -Seconds 3
        } else { $launched.Refresh(); Explain-Exit $launched 'run' $since }
        Take-Screenshot (Join-Path $out 'desktop.png')

        if ($hasWindow) {
            Check ([bool](Get-Content -LiteralPath $appLog -Encoding UTF8 | Where-Object { $_ -match 'архив классов: да' })) 'программа запустилась с архивом классов'
        }

        Step "[$name] 4. Журнал программы"
        $logs = @(Get-ChildItem -LiteralPath $dataDir -Recurse -File -Include '*.log', '*.txt' -ErrorAction SilentlyContinue | Where-Object { $_.Name -notin 'smoke-marker.txt', 'self-test.txt' })
        if ($logs.Count -eq 0) { Fail "журнал программы не найден в $dataDir" }
        foreach ($l in $logs) {
            Copy-Item -LiteralPath $l.FullName -Destination (Join-Path $out ('app-' + $l.Name)) -Force
            $bad = @(Select-String -LiteralPath $l.FullName -Pattern '\b(ERROR|FATAL|SEVERE)\b|Exception|\s[EF]/\w+:' -CaseSensitive:$true | Where-Object { $_.Line -notmatch 'audio: не удалось открыть вывод' } | Select-Object -First 10)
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
        # как будто пользователь включил «Запускать вместе с Windows»: удаление программы должно убрать запись
        $runKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
        Set-ItemProperty -Path $runKey -Name 'Lyra' -Value ('"' + (Join-Path $installDir 'Lyra.exe') + '" --tray')
        $ulog = Join-Path $out 'uninstall.log'
        [void](Invoke-Setup (Join-Path $installDir 'unins000.exe') @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=`"$ulog`"") $ulog 120)
        # деинсталлятор Inno перезапускает себя из временной папки, поэтому ждём результат, а не процесс
        Check (Wait-Until { -not (Test-Path -LiteralPath $installDir) } 90) 'папка программы удалена'
        Check (-not (Test-Path -LiteralPath $startLnk)) 'ярлык в меню «Пуск» удалён'
        Check (-not (Test-Path -LiteralPath $deskLnk)) 'ярлык на рабочем столе удалён'
        Check ($null -eq (Get-ItemProperty -Path $uninstKey -ErrorAction SilentlyContinue)) 'запись об удалении убрана'
        Check (Wait-Until { $null -eq (Get-ItemProperty -Path $runKey -ErrorAction SilentlyContinue).Lyra } 30) 'запись автозапуска убрана'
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
        if (Test-Path -LiteralPath $u) { [void](Invoke-Setup $u @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART') $null 120); Start-Sleep -Seconds 5 }
        $env:LOCALAPPDATA = $realLocal
        Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $installTop -Recurse -Force -ErrorAction SilentlyContinue
    foreach ($f in $failures) { $allFailures.Add("[$name] $f") }
    if ($failures.Count -eq 0) { Write-Host "`n[$name] все проверки пройдены" -ForegroundColor Green } else { Write-Host "`n[$name] провалено проверок: $($failures.Count)" -ForegroundColor Red }
    }
}

# Установка в папку с чужими файлами: ничего чужого не должно пострадать ни при установке, ни при обновлении, ни при удалении.
function Run-Foreign {
    $name = 'Foreign'
    $failures = New-Object System.Collections.Generic.List[string]
    function Fail($t)  { Write-Host "ОШИБКА [$name]: $t" -ForegroundColor Red; $failures.Add($t) }
    function Check($ok, $t) { if ($ok) { Write-Host "ok: $t" } else { Fail $t } }
    $out = Join-Path $OutDir 'foreign'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $root = Join-Path ([IO.Path]::GetTempPath()) ('LyraForeign-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
    $games = Join-Path $root 'Games'
    $games2 = Join-Path $root 'Games2\Lyra'
    $files = @('keep.txt', 'app\foreign.txt', 'runtime\foreign.dll', 'sub\deep\x.txt')

    function New-Foreign([string]$dir) {
        foreach ($f in $files) { $p = Join-Path $dir $f; New-Item -ItemType Directory -Force -Path (Split-Path $p) | Out-Null; Set-Content -LiteralPath $p -Value "чужой файл $f" -Encoding UTF8 }
    }
    function Test-Foreign([string]$dir, [string]$what) {
        foreach ($f in $files) {
            $p = Join-Path $dir $f
            Check ((Test-Path -LiteralPath $p) -and ((Get-Content -LiteralPath $p -Raw -Encoding UTF8) -match [regex]::Escape("чужой файл $f"))) "${what}: чужой файл $f цел"
        }
    }
    function Install-To([string]$dir, [string]$tag) {
        $log = Join-Path $out "installer-$tag.log"
        $iargs = @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', '/SP-', '/CURRENTUSER', "/DIR=`"$dir`"", "/LOG=`"$log`"")
        return Invoke-Setup $Installer $iargs $log
    }
    function Uninstall-From([string]$dir) {
        $u = Join-Path $dir 'unins000.exe'
        if (Test-Path -LiteralPath $u) { [void](Invoke-Setup $u @('/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART') $null 120); [void](Wait-Until { -not (Test-Path -LiteralPath $u) } 60) }
    }

    try {
        Step "[$name] A. Установка в непустую чужую папку $games (имя не Lyra)"
        New-Foreign $games
        $code = Install-To $games 'a'
        if ($code -ne 0) { Get-Content -LiteralPath (Join-Path $out 'installer-a.log') -Tail 12 -ErrorAction SilentlyContinue | ForEach-Object { Write-Host "   > $_" } }
        $inner = Join-Path $games 'Lyra'
        if ($code -eq 0) {
            Check (Test-Path -LiteralPath (Join-Path $inner 'Lyra.exe')) 'установщик перешёл в подпапку Lyra и поставил программу туда'
            Check (Test-Path -LiteralPath (Join-Path $inner '.lyra-install')) 'в папке установки есть метка Lyra'
            Check (-not (Test-Path -LiteralPath (Join-Path $games 'Lyra.exe'))) 'в чужую папку Lyra.exe не скопирована'
        } else {
            Write-Host "   установщик отказал (код $code): в тихом режиме подмена папки не удалась, это допустимо"
            Check (-not (Test-Path -LiteralPath (Join-Path $games 'Lyra.exe'))) 'в чужую папку Lyra.exe не скопирована'
        }
        Test-Foreign $games 'после установки'

        Step "[$name] B. Чужая непустая папка с именем Lyra: обязан отказать"
        New-Foreign $games2
        $code = Install-To $games2 'b'
        Check ($code -ne 0) "установщик отказал (код $code)"
        Check (-not (Test-Path -LiteralPath (Join-Path $games2 'Lyra.exe'))) 'Lyra.exe в чужую папку Lyra не скопирована'
        Test-Foreign $games2 'после отказа'

        if ($code -ne 0 -and (Test-Path -LiteralPath (Join-Path $inner 'Lyra.exe'))) {
            Step "[$name] C. Обновление поверх существующей установки (опять выбрана чужая папка)"
            $code2 = Install-To $games 'c'
            Check ($code2 -eq 0) "обновление завершилось с кодом 0 (код $code2)"
            Check (Test-Path -LiteralPath (Join-Path $inner 'Lyra.exe')) 'Lyra.exe на месте после обновления'
            Test-Foreign $games 'после обновления'
        } elseif (-not (Test-Path -LiteralPath (Join-Path $inner 'Lyra.exe'))) {
            Step "[$name] C. Подпапка Lyra явно: установка, обновление"
            $code2 = Install-To $inner 'c1'
            Check ($code2 -eq 0) "установка в $inner завершилась кодом 0 (код $code2)"
            $code3 = Install-To $inner 'c2'
            Check ($code3 -eq 0) "обновление завершилось кодом 0 (код $code3)"
            Test-Foreign $games 'после установки и обновления в подпапку'
        }

        Step "[$name] D. Удаление"
        Uninstall-From $inner
        Check (-not (Test-Path -LiteralPath (Join-Path $inner 'Lyra.exe'))) 'программа удалена'
        Check (-not (Test-Path -LiteralPath $inner)) 'папка Lyra удалена (она была создана установщиком)'
        Test-Foreign $games 'после удаления'
        Test-Foreign $games2 'после удаления (вторая папка)'
    }
    catch { Fail "непредвиденная ошибка: $($_.Exception.Message)"; Write-Host $_.ScriptStackTrace }
    finally {
        Uninstall-From (Join-Path $games 'Lyra')
        Remove-Item -LiteralPath $root -Recurse -Force -ErrorAction SilentlyContinue
        foreach ($f in $failures) { $allFailures.Add("[$name] $f") }
        if ($failures.Count -eq 0) { Write-Host "`n[$name] все проверки пройдены" -ForegroundColor Green } else { Write-Host "`n[$name] провалено проверок: $($failures.Count)" -ForegroundColor Red }
    }
}

if ($Scenario -in 'Ascii', 'Both')    { Run-Scenario 'Ascii' }
if ($Scenario -in 'Foreign', 'Both')  { Run-Foreign }
if ($Scenario -in 'Latin1', 'Both')   { Run-Scenario 'Latin1' }
if ($Scenario -in 'Cyrillic', 'Both') { Run-Scenario 'Cyrillic' }

if ($allFailures.Count -gt 0) {
    Write-Host "`nИтого провалено проверок: $($allFailures.Count)" -ForegroundColor Red
    $allFailures | ForEach-Object { Write-Host " - $_" }
    exit 1
}
Write-Host "`nВсе проверки пройдены." -ForegroundColor Green
exit 0
