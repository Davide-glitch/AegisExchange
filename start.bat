@echo off
rem ===========================================================================
rem  AegisExchange - start the whole 13-node cluster on this machine
rem
rem  Infrastructure runs in Docker (PostgreSQL, Redpanda, Nginx gateway = Node-0).
rem  Every Java node opens in its own console window/tab titled "AEGIS Node-..."; close it
rem  (or run kill-node.bat <node-id>) to kill that node, e.g. during the fault-isolation
rem  demo, and start-node.bat <node-id> to bring it back. stop.bat stops everything.
rem  Each node also writes its log to logs\<node>.log.
rem
rem  Usage: start.bat            start everything and open the dashboard
rem         start.bat nobrowser  same, without opening the browser
rem ===========================================================================
setlocal EnableDelayedExpansion
cd /d "%~dp0"

for %%M in (order-ingestion-service account-wallet-service matching-engine-service market-data-service surveillance-risk-service enforcement-governance-service aegis-mcp-server autonomous-secops-agent aegis-client-suite) do (
    if not exist "%%M\target\%%M-1.0.0.jar" (
        echo ERROR: %%M\target\%%M-1.0.0.jar is missing. Run setup.bat first.
        exit /b 1
    )
)

docker info >nul 2>nul || (echo ERROR: Docker is not running. Start Docker Desktop first. & exit /b 1)

rem Single-laptop mode: forget any multi-laptop settings a device script left behind
if exist node-env.cmd del /q node-env.cmd

echo Checking that the node ports 8081-8092 are free...
powershell -NoProfile -ExecutionPolicy Bypass -Command "$busy = @(); foreach ($port in 8081..8092) { $c = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1; if ($c) { $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue; $busy += ('  port ' + $port + ' is used by ' + $p.ProcessName + ' (pid ' + $c.OwningProcess + ')') } }; if ($busy) { Write-Host 'ERROR: ports needed by AegisExchange nodes are already in use:'; $busy | ForEach-Object { Write-Host $_ }; Write-Host 'Run stop.bat if these are old AegisExchange nodes, otherwise close those programs (e.g. another dev server).'; exit 1 }; exit 0"
if errorlevel 1 exit /b 1

echo === Starting infrastructure: PostgreSQL, Redpanda, Nginx gateway (Node-0 :8080) ===
docker compose up -d
if errorlevel 1 (echo ERROR: docker compose up failed. & exit /b 1)

echo Waiting for PostgreSQL to become healthy...
set /a tries=0
:wait_pg
set "PG="
for /f %%s in ('docker inspect -f "{{.State.Health.Status}}" aegis-postgres-ssot 2^>nul') do set "PG=%%s"
if /i "!PG!"=="healthy" goto pg_ok
set /a tries+=1
if !tries! GEQ 60 (echo ERROR: PostgreSQL did not become healthy. & exit /b 1)
call :sleep 2
goto wait_pg
:pg_ok

echo Waiting for the Redpanda topics...
set /a tries=0
:wait_topics
docker exec aegis-redpanda-bus rpk topic list 2>nul | findstr /c:"enforcement-events" >nul
if not errorlevel 1 goto topics_ok
set /a tries+=1
if !tries! GEQ 60 (echo ERROR: Redpanda topics were not created. Check: docker logs aegis-redpanda-init & exit /b 1)
call :sleep 2
goto wait_topics
:topics_ok

echo === Launching Java nodes (logs also written to logs\) ===
for %%N in (node-2 node-1a node-1b node-3a node-3b node-3c node-4 node-5 node-6 node-7 node-8 node-9) do (
    call "%~dp0start-node.bat" %%N
    if errorlevel 1 exit /b 1
)

echo.
echo All 12 Java nodes are starting (plus Node-0, the Nginx gateway, in Docker).
echo   Dashboard     http://localhost:8092   sign in as officer / officer-pass  or  trader-1 / trader-pass
echo   Gateway       http://localhost:8080
echo   Swagger UI    http://localhost:8081/swagger-ui.html  (ingestion), :8083 wallet, :8089 governance
echo   MCP endpoint  http://localhost:8090/mcp
where ollama >nul 2>nul || echo NOTE: Ollama not found - the AI agent will run in rules mode.
echo Nodes need about 20-40 seconds to finish starting.

if /i not "%~1"=="nobrowser" (
    call :sleep 30
    start "" http://localhost:8092
)
endlocal
exit /b 0

rem  Portable sleep (timeout /t fails when stdin is redirected, e.g. from an IDE or script)
:sleep
ping -n %~1 127.0.0.1 >nul
exit /b 0
