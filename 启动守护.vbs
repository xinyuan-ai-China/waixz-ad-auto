' 后台启动守护进程（无窗口）。由 一键启动.bat 生成 logs\run-watchdog.cmd
Set fso = CreateObject("Scripting.FileSystemObject")
Set sh = CreateObject("WScript.Shell")
dir = fso.GetParentFolderName(WScript.ScriptFullName)
sh.CurrentDirectory = dir
On Error Resume Next
If fso.FileExists(dir & "\logs\run-watchdog.cmd") Then
    sh.Run """" & dir & "\logs\run-watchdog.cmd""", 0, False
End If
