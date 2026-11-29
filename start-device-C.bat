@echo off
rem ===========================================================================
rem  AegisExchange - 3-laptop setup, DEVICE C (the third laptop)
rem  Runs: Node-1B ingestion, Node-3B matching, Node-9 dashboard. No Docker, no AI.
rem  Start Device B (start-device-B.bat) first; this script waits for it.
rem  Options: -Reconfigure (ask for the IPs again)   -NoBrowser
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role C %*
set "RC=%errorlevel%"
pause
exit /b %RC%
