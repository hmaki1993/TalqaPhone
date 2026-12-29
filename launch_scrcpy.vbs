Dim shell, fso, baseDir, scDir, exe, cmd, i
Set shell = CreateObject("WScript.Shell")
Set fso = CreateObject("Scripting.FileSystemObject")
baseDir = fso.GetParentFolderName(WScript.ScriptFullName)

If fso.FileExists(baseDir & "\bin\scrcpy\scrcpy.exe") Then
  scDir = baseDir & "\bin\scrcpy"
ElseIf fso.FileExists(fso.GetParentFolderName(baseDir) & "\TalqaPhone_Release\bin\scrcpy\scrcpy.exe") Then
  scDir = fso.GetParentFolderName(baseDir) & "\TalqaPhone_Release\bin\scrcpy"
ElseIf fso.FileExists("F:\scrcpy-win64-v3.3.4\scrcpy.exe") Then
  scDir = "F:\scrcpy-win64-v3.3.4"
Else
  scDir = ""
End If

If scDir <> "" Then
  cmd = """" & scDir & "\scrcpy.exe"""
  shell.CurrentDirectory = scDir
Else
  cmd = "scrcpy.exe"
End If

For i = 0 To WScript.Arguments.Count - 1
  cmd = cmd & " """ & WScript.Arguments(i) & """"
Next
shell.Run cmd, 0, False
