@echo off
rem ===========================================================================
rem  AegisExchange - 2-laptop setup: show which nodes are up on both laptops
rem  Works from either laptop (uses devices.env). Option: -Reconfigure
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role check %*
pause
