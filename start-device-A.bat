@echo off
rem ===========================================================================
rem  AegisExchange - multi-laptop setup, DEVICE A (the laptop with the GPU)
rem  Runs: Ollama qwen3:8b, Node-5 surveillance, Node-6 governance, Node-7 MCP server,
rem        Node-8 SecOps agent, Node-3C matching, and Node-1B ingestion when there are only
rem        2 laptops. No Docker needed.
rem  Start Device B (start-device-B.bat) first; this script waits for it.
rem  Options: -Reconfigure (ask for the IPs again)   -NoBrowser
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role A %*
set "RC=%errorlevel%"
pause
exit /b %RC%
