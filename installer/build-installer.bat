@echo off
setlocal EnableExtensions DisableDelayedExpansion

cd /d "%~dp0.."
set "APP_NAME=Xunlian"
set "APP_VERSION=2.1.0"
set "WIX_HOME="

rem Prefer the bundled JDK 17 location, then JAVA_HOME, then PATH.
if exist "%ProgramFiles%\Java\jdk-17.0.14\bin\jpackage.exe" set "JAVA_HOME=%ProgramFiles%\Java\jdk-17.0.14"
if defined JAVA_HOME if not exist "%JAVA_HOME%\bin\jpackage.exe" set "JAVA_HOME="
if not defined JAVA_HOME for /f "delims=" %%J in ('where jpackage.exe 2^>nul') do call :SetJavaHome "%%~dpJ.."
if not defined JAVA_HOME (
    echo JDK 17 or newer with jpackage.exe was not found.
    exit /b 1
)

rem Locate WiX 3.x, required by JDK 17 jpackage for EXE generation.
if exist "%ProgramFiles(x86)%\WiX Toolset v3.14\bin\candle.exe" set "WIX_HOME=%ProgramFiles(x86)%\WiX Toolset v3.14"
if not defined WIX_HOME for /f "delims=" %%W in ('where candle.exe 2^>nul') do call :SetWixHome "%%~dpW.."
if not defined WIX_HOME (
    echo WiX Toolset 3.x with candle.exe and light.exe was not found.
    exit /b 1
)

set "PATH=%JAVA_HOME%\bin;%WIX_HOME%\bin;%PATH%"
set "INPUT_DIR=target\installer-input"
set "OUTPUT_DIR=target\installer-%APP_VERSION%"

echo Building the latest application JAR...
call mvn -DskipTests package
if errorlevel 1 exit /b %errorlevel%

if not exist "%INPUT_DIR%" mkdir "%INPUT_DIR%"
if not exist "%OUTPUT_DIR%" mkdir "%OUTPUT_DIR%"
copy /y "target\xunlian.jar" "%INPUT_DIR%\xunlian.jar" >nul

rem Every rendered scan requires the pinned Firefox runtime.
if not exist "browser\firefox142\core\firefox.exe" (
    echo Pinned Firefox 142 runtime is missing.
    exit /b 1
)
if not exist "browser\geckodriver.exe" exit /b 1
xcopy /e /i /y "browser" "%INPUT_DIR%\browser" >nul
if errorlevel 1 exit /b 1

echo Creating %APP_NAME%-%APP_VERSION%.exe ...
jpackage --type exe --name "%APP_NAME%" --app-version "%APP_VERSION%" ^
  --input "%INPUT_DIR%" --main-jar xunlian.jar ^
  --main-class io.github.xunlian.Xunlian ^
  --dest "%OUTPUT_DIR%" --runtime-image "%JAVA_HOME%" ^
  --icon "installer\xunlian.ico" --vendor "xunlian" ^
  --description "Xunlian Website Link Inspector" --win-dir-chooser ^
  --win-menu --win-menu-group "xunlian" --win-shortcut

if errorlevel 1 exit /b %errorlevel%
echo.
echo Installer created: %CD%\%OUTPUT_DIR%\%APP_NAME%-%APP_VERSION%.exe
exit /b 0

:SetJavaHome
if not defined JAVA_HOME if exist "%~1\bin\jpackage.exe" set "JAVA_HOME=%~1"
exit /b 0

:SetWixHome
if not defined WIX_HOME if exist "%~1\bin\candle.exe" if exist "%~1\bin\light.exe" set "WIX_HOME=%~1"
exit /b 0
