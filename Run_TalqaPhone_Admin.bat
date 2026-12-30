@echo off
title TalqaPhone - Run as Administrator
echo Starting TalqaPhone with Administrator privileges (for Task Manager / UAC control)...
powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-Process -Name TalqaPhone,pc_remote_agent -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue; Get-CimInstance Win32_Process -Filter \"Name='node.exe'\" -ErrorAction SilentlyContinue | Where-Object { $_.CommandLine -like '*TalqaPhone*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }; Start-Sleep -Milliseconds 400; $exe = Join-Path $env:LOCALAPPDATA 'TalqaPhone\TalqaPhone.exe'; if (Test-Path $exe) { Start-Process -FilePath $exe -Verb RunAs } else { Start-Process -FilePath 'F:\TalqaPhone\TalqaPhone.exe' -Verb RunAs }"
