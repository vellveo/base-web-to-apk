@echo off
setlocal
echo Checking Gradle and JDK...
where gradle >nul 2>nul
if %errorlevel% neq 0 (
    echo [ERROR] Gradle not found in PATH.
    echo Install JDK 17 + Android SDK + Gradle, or open this folder in Android Studio,
    echo or upload this project to GitHub to build via GitHub Actions automatically.
    pause
    exit /b 1
)
echo Building Release APK...
call gradle assembleRelease
if %errorlevel% neq 0 (
    echo [ERROR] Gradle build failed.
    pause
    exit /b 1
)
echo Build complete! Output: app\build\outputs\apk\release\
copy /Y app\build\outputs\apk\release\app-release*.apk ..\base\base-webview.apk >nul 2>nul
echo Copied to ..\base\base-webview.apk if present.
pause
