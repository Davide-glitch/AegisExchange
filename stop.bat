@echo off
rem ===========================================================================
rem  AegisExchange - stop everything started by start.bat
rem  Kills every Java node (found by its -Daegis.node marker) together with its
rem  console window, then removes the Docker containers. All state lives in memory
rem  or in containers without volumes, so the next start.bat begins clean.
rem ===========================================================================
cd /d "%~dp0"

echo Stopping Java nodes...
powershell -NoProfile -ExecutionPolicy Bypass -Command "$nodes = Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -match '-Daegis\.node=' }; foreach ($n in $nodes) { Stop-Process -Id $n.ProcessId -Force -ErrorAction SilentlyContinue; Stop-Process -Id $n.ParentProcessId -Force -ErrorAction SilentlyContinue }; Write-Host ('  stopped ' + @($nodes).Count + ' node(s)')"

echo Stopping Docker infrastructure...
docker compose down

echo AegisExchange stopped.
