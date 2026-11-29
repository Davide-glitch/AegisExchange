@echo off
rem ===========================================================================
rem  AegisExchange - multi-laptop setup: show which nodes are up on every laptop
rem  Works from any laptop (uses devices.env). Option: -Reconfigure
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role check %*
pause
