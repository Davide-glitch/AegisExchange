@echo off
rem ===========================================================================
rem  AegisExchange - kill one node, e.g. for the fault-isolation demo
rem  Usage: kill-node.bat node-3a      (also node-1a, node-2, node-4, node-5, ...)
rem  The node's window stays open so you can show that the process died.
rem  Restart it with the same "java ..." line shown at the top of that window, or
rem  re-run start.bat after stop.bat.
rem ===========================================================================
if "%~1"=="" (
    echo Usage: kill-node.bat ^<node-id^>   e.g. kill-node.bat node-3a
    exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$id = '%~1'; $nodes = Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -match ('-Daegis\.node=' + [regex]::Escape($id) + '(-|\s|$)') }; if (-not $nodes) { Write-Host \"No running node matches $id\"; exit 1 }; foreach ($n in $nodes) { Stop-Process -Id $n.ProcessId -Force; Write-Host ('Killed ' + ($n.CommandLine -replace '.*-Daegis\.node=(\S+).*', '$1') + ' (pid ' + $n.ProcessId + ')') }"
