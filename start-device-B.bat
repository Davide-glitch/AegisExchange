@echo off
rem ===========================================================================
rem  AegisExchange - 2-laptop setup, DEVICE B (the core hub, needs Docker Desktop)
rem  Runs: Docker (Redpanda event bus, PostgreSQL, Nginx gateway Node-0), Node-2 wallet,
rem        Node-1A ingestion, Node-3A + 3B matching, Node-4 market data, Node-9 dashboard.
rem  Start this laptop first, then start-device-A.bat on the GPU laptop.
rem  Options: -Reconfigure (ask for the IPs again)   -NoBrowser
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role B %*
set "RC=%errorlevel%"
pause
exit /b %RC%
