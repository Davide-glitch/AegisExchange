@echo off
rem ===========================================================================
rem  AegisExchange - multi-laptop setup, DEVICE B (the core hub, needs Docker Desktop)
rem  Runs: Docker (Redpanda event bus, PostgreSQL, Nginx gateway Node-0), Node-2 wallet and
rem        sign-in, Node-1A ingestion, Node-3A matching, Node-4 market data, and with only
rem        2 laptops also Node-3B matching and Node-9 dashboard (else they run on Device C).
rem  Start this laptop first, then start-device-A.bat (and start-device-C.bat).
rem  Options: -Reconfigure (ask for the IPs again)   -NoBrowser
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role B %*
set "RC=%errorlevel%"
pause
exit /b %RC%
