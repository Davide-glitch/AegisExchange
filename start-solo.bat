@echo off
rem ===========================================================================
rem  AegisExchange - SOLO: the whole 13-node cluster on this one laptop
rem  Docker (Redpanda, PostgreSQL, Nginx gateway = Node-0), all 12 Java nodes, each
rem  in its own window, and the AI agent with Ollama qwen3:8b when it is installed.
rem  Every start is a clean exchange. Stop with stop.bat.
rem
rem  Other setups use the same setup.bat but another start script:
rem    2 laptops: start-device-B.bat (Docker laptop, first), start-device-A.bat (GPU laptop)
rem    3 laptops: the same, plus start-device-C.bat on the third laptop
rem
rem  Option: -NoBrowser   do not open the dashboard at the end
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role solo %*
set "RC=%errorlevel%"
pause
exit /b %RC%
