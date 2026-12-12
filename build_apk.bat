@echo off
chcp 65001 >nul
rem SRT 송출기 설치 파일 만들기. 결과: 이 폴더의 SRT송출기.apk
set "DEV=%LOCALAPPDATA%\TTRecorderDev"
set "JAVA_HOME=%DEV%\jdk"
set "GRADLE_USER_HOME=%DEV%\gradle-home"
set "ANDROID_USER_HOME=%DEV%\android-home"
cd /d "%~dp0"
call "%DEV%\gradle-8.11.1\bin\gradle.bat" assembleRelease
if errorlevel 1 (pause & exit /b 1)
copy /y "app\build\outputs\apk\release\app-arm64-v8a-release.apk" "SRT송출기.apk" >nul
copy /y "app\build\outputs\apk\release\app-armeabi-v7a-release.apk" "SRT송출기_옛휴대폰.apk" >nul
echo 만들었습니다: %~dp0SRT송출기.apk
pause
