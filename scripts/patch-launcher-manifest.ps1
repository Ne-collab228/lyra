<#
.SYNOPSIS
  Добавляет в манифест Lyra.exe «активную кодовую страницу UTF-8» (Windows 10 1903+, у нас минимум 2004).
.DESCRIPTION
  Лаунчер jpackage ищет java.dll через «ANSI»-функции Windows. Если в пути установки есть символы, которых нет в системной
  кодовой странице (кириллица при английской Windows, 1252), запуск падает с «Error: could not find java.dll», код 2.
  С UTF-8 в манифесте те же функции принимают путь в UTF-8, и запуск работает при любых символах в пути.
  Обновляются только ресурсы манифеста через UpdateResource; Windows SDK не нужен. Повторный запуск безопасен.
#>
param([Parameter(Mandatory = $true)][string]$Exe)
$ErrorActionPreference = 'Stop'
$Exe = (Resolve-Path -LiteralPath $Exe).Path

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
public static class LyraRes {
    public delegate bool EnumLangProc(IntPtr h, IntPtr type, IntPtr name, ushort lang, IntPtr lp);
    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)] static extern IntPtr LoadLibraryEx(string f, IntPtr h, uint flags);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool FreeLibrary(IntPtr h);
    [DllImport("kernel32.dll", SetLastError = true)] static extern IntPtr FindResource(IntPtr h, IntPtr name, IntPtr type);
    [DllImport("kernel32.dll", SetLastError = true)] static extern IntPtr LoadResource(IntPtr h, IntPtr res);
    [DllImport("kernel32.dll")] static extern IntPtr LockResource(IntPtr r);
    [DllImport("kernel32.dll")] static extern uint SizeofResource(IntPtr h, IntPtr res);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool EnumResourceLanguages(IntPtr h, IntPtr type, IntPtr name, EnumLangProc proc, IntPtr lp);
    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)] static extern IntPtr BeginUpdateResource(string f, bool del);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool UpdateResource(IntPtr h, IntPtr type, IntPtr name, ushort lang, byte[] data, uint cb);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool EndUpdateResource(IntPtr h, bool discard);
    static readonly IntPtr RT_MANIFEST = (IntPtr)24;
    static readonly IntPtr ID1 = (IntPtr)1;

    /// <summary>Текущий манифест (или null) и язык ресурса.</summary>
    public static string Read(string exe, out ushort lang) {
        lang = 1033;
        IntPtr h = LoadLibraryEx(exe, IntPtr.Zero, 0x2 /* LOAD_LIBRARY_AS_DATAFILE */);
        if (h == IntPtr.Zero) throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());
        try {
            IntPtr r = FindResource(h, ID1, RT_MANIFEST);
            if (r == IntPtr.Zero) return null;
            ushort found = 0; bool any = false;
            EnumResourceLanguages(h, RT_MANIFEST, ID1, (hh, t, n, l, p) => { if (!any) { found = l; any = true; } return true; }, IntPtr.Zero);
            if (any) lang = found;
            IntPtr data = LockResource(LoadResource(h, r));
            byte[] buf = new byte[SizeofResource(h, r)];
            Marshal.Copy(data, buf, 0, buf.Length);
            string s = System.Text.Encoding.UTF8.GetString(buf);
            return s.TrimStart('\uFEFF');
        } finally { FreeLibrary(h); }
    }

    public static void Write(string exe, string manifest, ushort lang) {
        byte[] bytes = new System.Text.UTF8Encoding(false).GetBytes(manifest);
        IntPtr u = BeginUpdateResource(exe, false);
        if (u == IntPtr.Zero) throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());
        bool ok = UpdateResource(u, RT_MANIFEST, ID1, lang, bytes, (uint)bytes.Length);
        int err = Marshal.GetLastWin32Error();
        if (!EndUpdateResource(u, !ok) && ok) throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());
        if (!ok) throw new System.ComponentModel.Win32Exception(err);
    }
}
'@

$lang = [uint16]1033
$xml = [LyraRes]::Read($Exe, [ref]$lang)
$setting = '<activeCodePage xmlns="http://schemas.microsoft.com/SMI/2019/WindowsSettings">UTF-8</activeCodePage>'
if ($xml -and $xml -match 'activeCodePage') { Write-Host "Манифест $Exe уже содержит activeCodePage, ничего не меняю."; exit 0 }
if (-not $xml) {
    Write-Host 'В Lyra.exe нет манифеста, создаю новый.'
    $xml = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' + "`r`n" +
        '<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">' + "`r`n" +
        '<trustInfo xmlns="urn:schemas-microsoft-com:asm.v3"><security><requestedPrivileges><requestedExecutionLevel level="asInvoker" uiAccess="false"/></requestedPrivileges></security></trustInfo>' + "`r`n" +
        '</assembly>'
}
if ($xml -match '<windowsSettings>') {
    $xml = $xml -replace '<windowsSettings>', "<windowsSettings>$setting"
} elseif ($xml -match '<application[^>]*>') {
    $xml = $xml -replace '(<application[^>]*>)', "`$1<windowsSettings>$setting</windowsSettings>"
} else {
    $xml = $xml -replace '</assembly>', "<application xmlns=`"urn:schemas-microsoft-com:asm.v3`"><windowsSettings>$setting</windowsSettings></application></assembly>"
}
# лаунчер из JDK копируется с атрибутом «только чтение»: BeginUpdateResource в этом случае отвечает «носитель защищён от записи»
$item = Get-Item -LiteralPath $Exe
if ($item.IsReadOnly) { $item.IsReadOnly = $false }
[LyraRes]::Write($Exe, $xml, $lang)

$check = [LyraRes]::Read($Exe, [ref]$lang)
if ($check -notmatch 'UTF-8</activeCodePage>') { throw 'Манифест не обновился: activeCodePage не найден после записи.' }
Write-Host "Манифест $Exe обновлён: activeCodePage=UTF-8 (язык ресурса $lang)."
