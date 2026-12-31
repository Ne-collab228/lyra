# Проверка: читает сеанс SMTC одного приложения так же, как сторонняя программа, и сохраняет обложку в файл. Чужие сеансы не выводит.
param([string]$AppId, [string]$OutFile)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
Add-Type -AssemblyName System.Runtime.WindowsRuntime
[void][Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
[void][Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType = WindowsRuntime]
$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
function Await($op, $type) { $t = $asTask.MakeGenericMethod($type).Invoke($null, @($op)); [void]$t.Wait(10000); $t.Result }
$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
$current = $mgr.GetCurrentSession()
"current_is_probe=" + [bool]($current -ne $null -and $current.SourceAppUserModelId -eq $AppId)
$s = $mgr.GetSessions() | Where-Object { $_.SourceAppUserModelId -eq $AppId } | Select-Object -First 1
if ($s -eq $null) { "session=none"; exit }
$p = Await ($s.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
"session=found"
"title=" + $p.Title
"artist=" + $p.Artist
"album=" + $p.AlbumTitle
if ($p.Thumbnail -eq $null) { "thumbnail=none"; exit }
$stream = Await ($p.Thumbnail.OpenReadAsync()) ([Windows.Storage.Streams.IRandomAccessStreamWithContentType])
$read = [System.IO.WindowsRuntimeStreamExtensions].GetMethod('AsStreamForRead', [type[]]@([Windows.Storage.Streams.IInputStream]))
$file = [System.IO.File]::Create($OutFile)
$read.Invoke($null, @($stream)).CopyTo($file)
$size = $file.Length
$file.Close()
"thumbnail=$size"
