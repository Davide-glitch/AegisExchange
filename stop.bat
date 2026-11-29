@echo off
rem ===========================================================================
rem  AegisExchange - stop everything on this laptop (solo or any device)
rem  Kills every Java node (found by its -Daegis.node marker) together with its
rem  console window, then removes the Docker containers. All state lives in memory
rem  or in containers without volumes, so the next start begins clean.
rem ===========================================================================
cd /d "%~dp0"

echo Stopping Java nodes...
rem Kills the JVMs and their windows; also closes windows of nodes that already crashed
powershell -NoProfile -ExecutionPolicy Bypass -Command "$p = Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match '-Daegis\.node=' }; $java = @($p | Where-Object { $_.Name -eq 'java.exe' }).Count; foreach ($x in $p) { Stop-Process -Id $x.ProcessId -Force -ErrorAction SilentlyContinue }; Write-Host ('  stopped ' + $java + ' running node(s), closed ' + @($p | Where-Object { $_.Name -eq 'cmd.exe' }).Count + ' window(s)')"

rem Settings of a multi-laptop session; the next start script writes them again
if exist node-env.cmd del /q node-env.cmd

echo Stopping Docker infrastructure...
rem Device A of the 2-laptop setup may not run Docker at all
docker info >nul 2>nul && docker compose down

echo AegisExchange stopped.
