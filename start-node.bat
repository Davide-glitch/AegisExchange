@echo off
rem ===========================================================================
rem  AegisExchange - start (or restart) ONE Java node in its own window
rem  Usage: start-node.bat <node-id>
rem    node-1a node-1b      order ingestion       (:8081 :8082)
rem    node-2               wallet SSOT           (:8083)
rem    node-3a node-3b node-3c  matching engine   (:8084 :8085 :8086)
rem    node-4 market data (:8087)  node-5 surveillance (:8088)  node-6 governance (:8089)
rem    node-7 MCP server  (:8090)  node-8 SecOps agent (:8091)  node-9 dashboard  (:8092)
rem  Infrastructure must be running (start-solo.bat or start-device-B.bat).
rem  -Daegis.node=<id> marks the JVM so stop.bat / kill-node.bat can find it.
rem ===========================================================================
setlocal
cd /d "%~dp0"
rem On a multi-laptop setup the device scripts save this laptop's settings (Kafka and sign-in on
rem Device B, ...) in node-env.cmd, so a node restarted here rejoins the same cluster
if exist "%~dp0node-env.cmd" call "%~dp0node-env.cmd"
rem Lean JVM settings so 12 nodes fit on a laptop: serial GC, C1-only JIT, smaller code cache,
rem metaspace and thread stacks (each node needs roughly half the memory of the defaults)
set "JVM_OPTS=-Xms32m -Xmx256m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=48m -XX:MaxMetaspaceSize=192m -Xss512k"

if /i "%~1"=="node-1a" call :run "AEGIS Node-1A Ingestion :8081"        order-ingestion-service        node-1a-ingestion   "--SERVER_PORT=8081 --NODE_ID=node-1a" & goto :end
if /i "%~1"=="node-1b" call :run "AEGIS Node-1B Ingestion :8082"        order-ingestion-service        node-1b-ingestion   "--SERVER_PORT=8082 --NODE_ID=node-1b" & goto :end
if /i "%~1"=="node-2"  call :run "AEGIS Node-2 Wallet SSOT :8083"       account-wallet-service         node-2-wallet       "--SERVER_PORT=8083" & goto :end
if /i "%~1"=="node-3a" call :run "AEGIS Node-3A Matching :8084"         matching-engine-service        node-3a-matching    "--SERVER_PORT=8084 --NODE_ID=node-3a" & goto :end
if /i "%~1"=="node-3b" call :run "AEGIS Node-3B Matching :8085"         matching-engine-service        node-3b-matching    "--SERVER_PORT=8085 --NODE_ID=node-3b" & goto :end
if /i "%~1"=="node-3c" call :run "AEGIS Node-3C Matching :8086"         matching-engine-service        node-3c-matching    "--SERVER_PORT=8086 --NODE_ID=node-3c" & goto :end
if /i "%~1"=="node-4"  call :run "AEGIS Node-4 Market Data :8087"       market-data-service            node-4-market-data  "--SERVER_PORT=8087" & goto :end
if /i "%~1"=="node-5"  call :run "AEGIS Node-5 Surveillance :8088"      surveillance-risk-service      node-5-surveillance "--SERVER_PORT=8088" & goto :end
if /i "%~1"=="node-6"  call :run "AEGIS Node-6 Governance :8089"        enforcement-governance-service node-6-governance   "--SERVER_PORT=8089" & goto :end
if /i "%~1"=="node-7"  call :run "AEGIS Node-7 MCP Server :8090"        aegis-mcp-server               node-7-mcp-server   "--SERVER_PORT=8090" & goto :end
if /i "%~1"=="node-8"  call :run "AEGIS Node-8 SecOps Agent :8091"      autonomous-secops-agent        node-8-secops-agent "--SERVER_PORT=8091" & goto :end
if /i "%~1"=="node-9"  call :run "AEGIS Node-9 Client Dashboard :8092"  aegis-client-suite             node-9-client-suite "--SERVER_PORT=8092" & goto :end

echo Usage: start-node.bat ^<node-id^>   (node-1a node-1b node-2 node-3a node-3b node-3c node-4 ... node-9)
endlocal
exit /b 1

:end
endlocal
exit /b %errorlevel%

rem  :run "<window title>" <module> <log/marker id> "<spring arguments>"
:run
if not exist "%~2\target\%~2-1.0.0.jar" (
    echo ERROR: %~2\target\%~2-1.0.0.jar is missing. Run setup.bat first.
    exit /b 1
)
rem A Spring Boot repackage leaves <jar>.original next to the executable jar. Without it the jar
rem is a plain library jar (e.g. rebuilt by an IDE) and "java -jar" fails with "no main manifest".
if not exist "%~2\target\%~2-1.0.0.jar.original" (
    echo ERROR: %~2\target\%~2-1.0.0.jar is not an executable Spring Boot jar
    echo        ^(probably rebuilt by an IDE^). Run stop.bat, then setup.bat to rebuild it.
    exit /b 1
)
rem Fail fast with a clear message when another program already uses this node's port
powershell -NoProfile -ExecutionPolicy Bypass -Command "$m = [regex]::Match('%~4', 'SERVER_PORT=(\d+)'); if (-not $m.Success) { exit 0 }; $port = [int]$m.Groups[1].Value; $c = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1; if ($c) { $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue; Write-Host ('ERROR: port ' + $port + ' is already in use by ' + $p.ProcessName + ' (pid ' + $c.OwningProcess + '). Stop that program first.'); exit 1 }; exit 0"
if errorlevel 1 exit /b 1
if not exist logs mkdir logs
echo   %~1
start "%~1" cmd /k java %JVM_OPTS% -Daegis.node=%~3 -jar "%~2\target\%~2-1.0.0.jar" --logging.file.name=logs/%~3.log %~4
exit /b 0
