# Тест: печатает одну JSON-строку со всеми сессиями SMTC системы (как их видит флайаут мультимедиа).
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
Add-Type -AssemblyName System.Runtime.WindowsRuntime
[void][Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
function Await($op, $type) { $t = $asTask.MakeGenericMethod($type).Invoke($null, @($op)); [void]$t.Wait(30000); $t.Result }
$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
$out = @()
foreach ($s in $mgr.GetSessions()) {
    $props = Await ($s.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
    $c = $s.GetPlaybackInfo().Controls
    $out += [ordered]@{ app = $s.SourceAppUserModelId; title = $props.Title; artist = $props.Artist; status = $s.GetPlaybackInfo().PlaybackStatus.ToString(); next = $c.IsNextEnabled; prev = $c.IsPreviousEnabled; play = $c.IsPlayEnabled; pause = $c.IsPauseEnabled }
}
'{"sessions":' + (ConvertTo-Json -InputObject @($out) -Compress -Depth 4) + '}'
