@echo off
setlocal
cd /d "%~dp0"

set "SDK=%LOCALAPPDATA%\Android\Sdk"
set "ADB=%SDK%\platform-tools\adb.exe"
set "EMU=%SDK%\emulator\emulator.exe"
set "GRADLE=%USERPROFILE%\.gradle\gradle-8.7\bin\gradle.bat"
set "APK=%~dp0CleanTVMobile\app\build\outputs\apk\debug\app-debug.apk"

echo [1/4] Kiem tra may ao medium_phone...
"%ADB%" devices | findstr /R "emulator-[0-9]*" >nul
if errorlevel 1 (
    echo Dang khoi dong may ao medium_phone...
    start "" "%EMU%" -avd medium_phone -dns-server 8.8.8.8
) else (
    echo May ao da chay san.
)

echo [2/4] Dang doi may ao khoi dong xong...
"%ADB%" wait-for-device
:waitboot
for /f "delims=" %%a in ('"%ADB%" shell getprop sys.boot_completed 2^>nul') do set "BOOT=%%a"
if not "%BOOT%"=="1" (
    timeout /t 2 /nobreak >nul
    goto waitboot
)

echo [3/4] Build ban APK moi nhat...
set "ANDROID_HOME=%SDK%"
call "%GRADLE%" -p "%~dp0CleanTVMobile" assembleDebug --no-daemon
if errorlevel 1 (
    echo Loi build APK!
    pause
    exit /b 1
)

echo [4/4] Cai dat va mo CleanTV Mobile...
"%ADB%" install -r "%APK%"
"%ADB%" shell am start -n com.cleantv.mobile/.MainActivity
echo Hoan tat!
