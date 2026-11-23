@echo off
rem ===========================================================================
rem  AegisExchange - one-time setup
rem  Checks prerequisites, builds all modules into executable jars, pulls the
rem  Docker images, and optionally downloads the Ollama model for the AI agent.
rem  Run again after every code change (it rebuilds the jars).
rem ===========================================================================
setlocal EnableDelayedExpansion
cd /d "%~dp0"
set "LLM_MODEL=qwen2.5:7b"

echo.
echo === [1/5] Checking Java 21 ===
where java >nul 2>nul || (echo ERROR: Java not found. Install a JDK 21, e.g. Eclipse Temurin 21. & goto :fail)
set "JAVA_MAJOR="
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do set "JAVA_VER=%%~v"
for /f "delims=." %%m in ("!JAVA_VER!") do set "JAVA_MAJOR=%%m"
if not "!JAVA_MAJOR!"=="21" if !JAVA_MAJOR! LSS 21 (echo ERROR: Java !JAVA_VER! found, Java 21+ is required. & goto :fail)
echo Java !JAVA_VER! OK

echo.
echo === [2/5] Locating Maven ===
set "MVN="
where mvn >nul 2>nul && set "MVN=mvn"
if not defined MVN (
    for /d %%D in ("%ProgramFiles%\JetBrains\IntelliJ IDEA*") do (
        if exist "%%D\plugins\maven\lib\maven3\bin\mvn.cmd" set "MVN=%%D\plugins\maven\lib\maven3\bin\mvn.cmd"
    )
)
if not defined MVN (
    echo ERROR: Maven not found. Install Apache Maven and add it to PATH,
    echo        or install IntelliJ IDEA, whose bundled Maven is detected automatically.
    goto :fail
)
echo Using Maven: !MVN!

echo.
echo === [3/5] Building all modules (mvn clean package) ===
rem Running nodes lock their jars on Windows, which makes the build fail
powershell -NoProfile -ExecutionPolicy Bypass -Command "if (Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -match '-Daegis\.node=' }) { exit 1 }"
if errorlevel 1 (echo ERROR: AegisExchange nodes are running and lock their jars. Run stop.bat first. & goto :fail)
call "!MVN!" -q -B clean package -DskipTests
if errorlevel 1 (echo ERROR: Maven build failed. & goto :fail)
echo Build OK - executable jars are in each module's target\ folder

echo.
echo === [4/5] Checking Docker and pulling images ===
where docker >nul 2>nul || (echo ERROR: Docker not found. Install Docker Desktop. & goto :fail)
docker info >nul 2>nul || (echo ERROR: Docker is installed but not running. Start Docker Desktop and re-run. & goto :fail)
docker compose pull
if errorlevel 1 (echo ERROR: docker compose pull failed. & goto :fail)

echo.
echo === [5/5] AI agent model (optional) ===
where ollama >nul 2>nul
if errorlevel 1 (
    echo Ollama not found - the SecOps agent will use rule-based justifications.
    echo Install Ollama from https://ollama.com to get AI-written justifications.
) else (
    ollama list | findstr /b /c:"%LLM_MODEL%" >nul
    if errorlevel 1 (
        choice /c YN /t 20 /d N /m "Download Ollama model %LLM_MODEL% now (about 4.7 GB)? Defaults to N in 20s"
        if !errorlevel! EQU 1 ollama pull %LLM_MODEL%
    ) else (
        echo Ollama model %LLM_MODEL% already present.
    )
)

echo.
echo Setup complete. Run start.bat to launch the cluster.
endlocal
exit /b 0

:fail
echo.
echo Setup did not complete.
endlocal
exit /b 1
