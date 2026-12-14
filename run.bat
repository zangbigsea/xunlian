@echo off
setlocal DisableDelayedExpansion
cd /d "%~dp0"
set "LC_JAVA="
set "LC_JAR_TOOL="
set "LC_RUNTIME_DIR="
set "LC_EXIT=1"

rem Prefer JAVA_HOME, then PATH, then common JDK installation directories.
if defined JAVA_HOME call :TryJava "%JAVA_HOME%\bin\java.exe"
if not defined LC_JAVA for /f "delims=" %%J in ('where java.exe 2^>nul') do call :TryJava "%%J"
if not defined LC_JAVA call :SearchRoot "%ProgramFiles%\Java"
if not defined LC_JAVA call :SearchRoot "%ProgramFiles%\Eclipse Adoptium"
if not defined LC_JAVA call :SearchRoot "%ProgramFiles%\Microsoft"
if not defined LC_JAVA call :SearchRoot "%ProgramFiles%\Amazon Corretto"
if not defined LC_JAVA call :SearchRoot "%LOCALAPPDATA%\Programs\Eclipse Adoptium"
if not defined LC_JAVA call :SearchRoot "%USERPROFILE%\.jdks"
if not defined LC_JAVA (
    echo Java 17 or newer with the JDK jar tool was not found.
    echo Install JDK 17+ and set JAVA_HOME to its directory.
    goto :Failed
)
echo Using Java: "%LC_JAVA%"
if /i "%~1"=="-CheckJava" exit /b 0

if not exist "%~dp0target\xunlian.jar" (
    echo Application JAR is missing. Build first: mvn clean verify
    goto :Failed
)
rem An atomic mkdir reserves a private runtime directory for this invocation.
:ReserveRuntime
set "LC_RUNTIME_DIR=%TEMP%\xunlian-%RANDOM%-%RANDOM%-%RANDOM%"
if exist "%LC_RUNTIME_DIR%" goto :ReserveRuntime
md "%LC_RUNTIME_DIR%" 2>nul
if errorlevel 1 (
    echo Cannot create runtime directory: "%LC_RUNTIME_DIR%"
    set "LC_RUNTIME_DIR="
    goto :Failed
)
copy /b /y "%~dp0target\xunlian.jar" "%LC_RUNTIME_DIR%\xunlian.jar" >nul
if errorlevel 1 (
    echo Cannot copy the application JAR.
    goto :CleanupFailed
)
rem Validate the report template in the copied JAR before starting the app.
pushd "%LC_RUNTIME_DIR%"
if errorlevel 1 goto :CleanupFailed
"%LC_JAR_TOOL%" xf "%LC_RUNTIME_DIR%\xunlian.jar" report-template.html
set "LC_EXTRACT_EXIT=%ERRORLEVEL%"
popd
if not "%LC_EXTRACT_EXIT%"=="0" (
    echo Cannot read the application JAR.
    goto :CleanupFailed
)
if not exist "%LC_RUNTIME_DIR%\report-template.html" (
    echo Report template is missing from the application JAR.
    goto :CleanupFailed
)
findstr /l /c:"/*__DATA__*/" "%LC_RUNTIME_DIR%\report-template.html" >nul
if errorlevel 1 (
    echo Report template is invalid.
    goto :CleanupFailed
)
rem Keep the project working directory for the database and user data.
"%LC_JAVA%" -jar "%LC_RUNTIME_DIR%\xunlian.jar" %*
set "LC_EXIT=%ERRORLEVEL%"
call :Cleanup
if not "%LC_EXIT%"=="0" goto :Failed
exit /b 0

:CleanupFailed
call :Cleanup
:Failed
if /i not "%~1"=="-CheckJava" if not defined XUNLIAN_NO_PAUSE if not defined LINKCHECKER_NO_PAUSE pause
exit /b %LC_EXIT%

:Cleanup
rem Remove only exact files created here; never delete directories recursively.
if not defined LC_RUNTIME_DIR exit /b
if exist "%LC_RUNTIME_DIR%\report-template.html" del /f /q "%LC_RUNTIME_DIR%\report-template.html" >nul 2>&1
if exist "%LC_RUNTIME_DIR%\xunlian.jar" del /f /q "%LC_RUNTIME_DIR%\xunlian.jar" >nul 2>&1
rd "%LC_RUNTIME_DIR%" >nul 2>&1
exit /b

:SearchRoot
if defined LC_JAVA exit /b
if not exist "%~1\" exit /b
for /f "delims=" %%D in ('dir /b /ad /o-n "%~1" 2^>nul') do call :TryJava "%~1\%%D\bin\java.exe"
exit /b

:TryJava
if defined LC_JAVA exit /b
if not exist "%~1" exit /b
for %%J in ("%~1") do set "LC_CANDIDATE_JAR=%%~dpJjar.exe"
if not exist "%LC_CANDIDATE_JAR%" exit /b
for /f "tokens=1,2,3" %%A in ('"%~1" -version 2^>^&1') do if "%%B"=="version" call :CheckVersion "%~1" "%%~C"
exit /b

:CheckVersion
set "LC_MAJOR="
for /f "tokens=1,2 delims=." %%M in ("%~2") do (
    set "LC_MAJOR=%%M"
    if "%%M"=="1" set "LC_MAJOR=%%N"
)
if not defined LC_MAJOR exit /b
rem Reject nonnumeric version strings before using a numeric comparison.
for /f "delims=0123456789" %%N in ("%LC_MAJOR%") do exit /b
if %LC_MAJOR% LSS 17 exit /b
set "LC_JAVA=%~1"
set "LC_JAR_TOOL=%LC_CANDIDATE_JAR%"
exit /b
