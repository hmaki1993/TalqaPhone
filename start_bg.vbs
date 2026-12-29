Set fso = CreateObject("Scripting.FileSystemObject")
dir = fso.GetParentFolderName(WScript.ScriptFullName)
exe = dir & "\TalqaPhone.exe"
If fso.FileExists(exe) Then
  CreateObject("WScript.Shell").Run """" & exe & """ --background", 0, False
End If
