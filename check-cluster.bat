@echo off
rem ===========================================================================
rem  AegisExchange - show which nodes are up: on every laptop of a 2- or 3-laptop
rem  setup (uses devices.env), or on this laptop when it runs solo. Option: -Reconfigure
rem ===========================================================================
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\aegis-device.ps1" -Role check %*
pause
