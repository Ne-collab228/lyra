# Помощник SMTC для Lyra for Windows. Запускается приложением, читает со stdin строки base64(JSON), пишет команды в stdout.
# Завершается, когда закрывается stdin (то есть вместе с приложением).
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
try {
    Add-Type -TypeDefinition @'
using System; using System.Runtime.InteropServices;
public static class LyraNative {
    [DllImport("shell32.dll")] public static extern int SetCurrentProcessExplicitAppUserModelID([MarshalAs(UnmanagedType.LPWStr)] string id);
}
'@
    # тот же AppUserModelID, что у ярлыка установщика: панель покажет «Lyra», а не «Windows PowerShell»
    [void][LyraNative]::SetCurrentProcessExplicitAppUserModelID('Lyra.Desktop')
    [void][Windows.Media.Playback.MediaPlayer, Windows.Media, ContentType = WindowsRuntime]
    [void][Windows.Media.MediaPlaybackStatus, Windows.Media, ContentType = WindowsRuntime]
    [void][Windows.Media.MediaPlaybackType, Windows.Media, ContentType = WindowsRuntime]
    [void][Windows.Media.SystemMediaTransportControlsTimelineProperties, Windows.Media, ContentType = WindowsRuntime]
    [void][Windows.Storage.Streams.RandomAccessStreamReference, Windows.Storage.Streams, ContentType = WindowsRuntime]
    $player = New-Object Windows.Media.Playback.MediaPlayer
    $player.CommandManager.IsEnabled = $false
    $smtc = $player.SystemMediaTransportControls
    $smtc.IsEnabled = $true
} catch {
    [Console]::Out.WriteLine('UNSUPPORTED ' + $_.Exception.GetType().Name)
    exit 0
}
$buttons = 1
try {
    [void](Register-ObjectEvent -InputObject $smtc -EventName ButtonPressed -SourceIdentifier LyraButton)
} catch { $buttons = 0 }
[Console]::Out.WriteLine("READY buttons=$buttons")
[Console]::Out.Flush()

$map = @{ Play = 'PLAY'; Pause = 'PAUSE'; Stop = 'STOP'; Next = 'NEXT'; Previous = 'PREVIOUS' }
$reader = [Console]::In.ReadLineAsync()
while ($true) {
    $ev = Get-Event -SourceIdentifier LyraButton -ErrorAction SilentlyContinue | Select-Object -First 1
    while ($ev) {
        try {
            $name = $ev.SourceEventArgs.Button.ToString()
            if ($map.ContainsKey($name)) { [Console]::Out.WriteLine('CMD ' + $map[$name]); [Console]::Out.Flush() }
        } catch { }
        Remove-Event -EventIdentifier $ev.EventIdentifier -ErrorAction SilentlyContinue
        $ev = Get-Event -SourceIdentifier LyraButton -ErrorAction SilentlyContinue | Select-Object -First 1
    }
    if (-not $reader.IsCompleted) { Start-Sleep -Milliseconds 150; continue }
    $line = $reader.Result
    if ($null -eq $line) { break }          # stdin закрыт: приложение завершилось
    $reader = [Console]::In.ReadLineAsync()
    if ([string]::IsNullOrWhiteSpace($line)) { continue }
    try {
        $m = [System.Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($line.Trim())) | ConvertFrom-Json
        $u = $smtc.DisplayUpdater
        if ($m.clear) {
            $smtc.PlaybackStatus = [Windows.Media.MediaPlaybackStatus]::Closed
            $u.ClearAll(); $u.Update()
            continue
        }
        $u.Type = [Windows.Media.MediaPlaybackType]::Music
        $u.MusicProperties.Title = [string]$m.title
        $u.MusicProperties.Artist = [string]$m.artist
        $u.MusicProperties.AlbumTitle = if ($m.album) { [string]$m.album } else { '' }
        if ($m.cover) {
            try { $u.Thumbnail = [Windows.Storage.Streams.RandomAccessStreamReference]::CreateFromUri([Uri]$m.cover) } catch { }
        }
        $u.Update()
        $smtc.IsPlayEnabled = $true
        $smtc.IsPauseEnabled = $true
        $smtc.IsStopEnabled = $true
        $smtc.IsNextEnabled = [bool]$m.next
        $smtc.IsPreviousEnabled = [bool]$m.prev
        $smtc.PlaybackStatus = if ($m.playing) { [Windows.Media.MediaPlaybackStatus]::Playing } else { [Windows.Media.MediaPlaybackStatus]::Paused }
        try {
            $tl = New-Object Windows.Media.SystemMediaTransportControlsTimelineProperties
            $tl.StartTime = [TimeSpan]::Zero
            $dur = [TimeSpan]::FromMilliseconds([double]$m.dur)
            $tl.EndTime = $dur; $tl.MinSeekTime = [TimeSpan]::Zero; $tl.MaxSeekTime = $dur
            $tl.Position = [TimeSpan]::FromMilliseconds([double]$m.pos)
            $smtc.UpdateTimelineProperties($tl)
        } catch { }
    } catch { }
}
try { $smtc.IsEnabled = $false; $player.Dispose() } catch { }
