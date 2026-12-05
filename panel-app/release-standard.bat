@echo off
setlocal EnableExtensions
cd /d "%~dp0"
title Build Panel App - Standard Release
chcp 65001 >nul 2>&1

rem Read versionName from gradle/libs.versions.toml
set "APP_VERSION=unknown"
for /f "tokens=2 delims==" %%V in ('findstr /b /c:"versionName" "gradle\libs.versions.toml" 2^>nul') do set "APP_VERSION=%%V"
set "APP_VERSION=%APP_VERSION:"=%"
set "APP_VERSION=%APP_VERSION: =%"
if "%APP_VERSION%"=="" set "APP_VERSION=unknown"

rem Optional: release-standard.bat -Clean
set "CLEAN_TASK="
if /i "%~1"=="-Clean" set "CLEAN_TASK=clean"

echo ============================================
echo  Build standard (lite) release
echo  Version: %APP_VERSION%
echo  Output : %~dp0
echo ============================================
echo.

call gradlew.bat %CLEAN_TASK% :app:assembleStandardRelease --no-daemon
set "EXIT_CODE=%ERRORLEVEL%"
if not "%EXIT_CODE%"=="0" goto build_failed

set "APK_DIR=app\build\outputs\apk\standard\release"
if not exist "%APK_DIR%\*.apk" goto apk_missing

set "APK_SRC="
for %%F in ("%APK_DIR%\*.apk") do set "APK_SRC=%%~fF"
set "TARGET=%~dp0PanelApp-Standard-Release-v%APP_VERSION%.apk"

copy /y "%APK_SRC%" "%TARGET%" >nul
if errorlevel 1 goto copy_failed

for %%F in ("%TARGET%") do set "APK_SIZE=%%~zF"
echo.
echo [OK] APK copied to:
echo      %TARGET%
echo      Size: %APK_SIZE% bytes
echo.
pause
exit /b 0

:build_failed
echo.
echo [FAILED] Gradle build failed with exit code %EXIT_CODE%.
echo.
pause
exit /b %EXIT_CODE%

:apk_missing
echo.
echo [FAILED] Build succeeded but no APK found in %APK_DIR%.
echo.
pause
exit /b 1

:copy_failed
echo.
echo [FAILED] Could not copy APK to %TARGET%.
echo.
pause
exit /b 1
