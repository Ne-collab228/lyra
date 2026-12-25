<#
.SYNOPSIS
  Обновляет список классов для архива быстрого запуска (desktop\cds\lyra.classlist).
.DESCRIPTION
  Запускает уже собранную программу (:desktop:createDistributable) с временной папкой данных, ждёт, пока она нарисует окно и
  загрузит главную, и записывает, какие классы Java при этом понадобились. Настоящие данные пользователя и установленная
  Lyra не трогаются. Обновлять после смены версий Compose, Kotlin и других библиотек или крупных изменений запуска: устаревший
  список ничего не ломает, просто запуск понемногу замедляется. Нужен экран: программа открывает своё окно.
  После обновления пересоберите программу (список кладётся в неё при сборке).
#>
[CmdletBinding()]
param([int]$Seconds = 25)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$exe = Join-Path $repo 'desktop\build\compose\binaries\main\app\Lyra\Lyra.exe'
if (-not (Test-Path -LiteralPath $exe)) { throw "Нет $exe. Сначала: gradlew :desktop:createDistributable" }

$work = Join-Path ([IO.Path]::GetTempPath()) ('lyra-cds-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Force -Path $work | Out-Null
$list = Join-Path $work 'classes.lst'
$old = $env:LYRA_DATA_DIR, $env:JAVA_TOOL_OPTIONS, $env:LYRA_RENDER_PROBE
try {
    $env:LYRA_DATA_DIR = Join-Path $work 'data'
    # без пробы графики: это второй процесс с теми же параметрами, он переписал бы список своим
    $env:LYRA_RENDER_PROBE = '1'
    # без звука, с эффектами (их классы тоже нужны), без архива; кавычки нужны из-за пробелов в пути
    $env:JAVA_TOOL_OPTIONS = "-Dlyra.audio=null -Dlyra.effects=on -Xshare:off `"-XX:DumpLoadedClassList=$list`""
    Start-Process -FilePath $exe
    $env:JAVA_TOOL_OPTIONS = $old[1]
    Start-Sleep -Seconds $Seconds
    Start-Process -FilePath $exe -ArgumentList '--quit' -Wait
    $until = (Get-Date).AddSeconds(20)
    while ((Get-Process -Name Lyra -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $exe }) -and (Get-Date) -lt $until) { Start-Sleep -Milliseconds 300 }
    if (-not (Test-Path -LiteralPath $list)) { throw 'Список не записан: программа не запустилась' }
    # прокси-классы получают номера на ходу и в архив по имени не находятся
    $lines = @(Get-Content -LiteralPath $list -Encoding UTF8 | Where-Object { $_ -notmatch '\$Proxy' })
    $target = Join-Path $repo 'desktop\cds\lyra.classlist'
    [IO.File]::WriteAllText($target, (($lines -join "`n") + "`n"), (New-Object Text.UTF8Encoding($false)))
    Write-Host "Записано строк: $($lines.Count) -> $target"
} finally {
    $env:LYRA_DATA_DIR = $old[0]
    $env:JAVA_TOOL_OPTIONS = $old[1]
    $env:LYRA_RENDER_PROBE = $old[2]
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}
