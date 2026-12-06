@echo off
setlocal EnableExtensions
set "STATE=%TEMP%\soundkiller-mock.state"
set "ACCSTATE=%TEMP%\soundkiller-mock.acc"
if "%MOCK_ADB_MODE%"=="" (set "MODE=existing") else (set "MODE=%MOCK_ADB_MODE%")

:strip
if /i "%~1"=="-s" (
  shift
  shift
  goto :strip
)
set "CMD=%~1"
if "%CMD%"=="" exit /b 0
shift

if /i "%CMD%"=="version" (
  echo Android Debug Bridge version 1.0.41
  exit /b 0
)
if /i "%CMD%"=="start-server" exit /b 0
if /i "%CMD%"=="kill-server" exit /b 0
if /i "%CMD%"=="devices" goto :devices
if /i "%CMD%"=="mdns" goto :mdns
if /i "%CMD%"=="pair" goto :pair
if /i "%CMD%"=="connect" goto :connect
if /i "%CMD%"=="install" (
  echo Success
  exit /b 0
)
if /i "%CMD%"=="shell" goto :shell
exit /b 0

:devices
echo List of devices attached
if /i "%MODE%"=="existing" (
  echo MOCKDEVICE device
) else (
  if exist "%STATE%" (
    for /f "usebackq delims=" %%L in ("%STATE%") do echo %%L device
  )
)
exit /b 0

:mdns
if /i not "%~1"=="services" exit /b 0
echo List of discovered mdns services
echo adb-MOCK-1 _adb-tls-pairing._tcp 192.168.1.50:37111
echo adb-MOCK-1 _adb-tls-connect._tcp 192.168.1.50:37123
exit /b 0

:pair
echo Successfully paired to %~1
exit /b 0

:connect
if /i "%MODE%"=="connectfail" (
  echo failed to connect to %~1: Connection refused 1>&2
  exit /b 1
)
> "%STATE%" echo %~1
echo connected to %~1
exit /b 0

:shell
if /i "%~1"=="getprop" (
  if /i "%~2"=="ro.build.version.sdk" (
    echo 34
  ) else (
    echo Mock Phone
  )
  exit /b 0
)
if /i "%~1"=="pm" (
  echo package:/data/app/mock/base.apk
  exit /b 0
)
if /i "%~1"=="settings" goto :settings
if /i "%~1"=="appops" exit /b 0
if /i "%~1"=="cmd" exit /b 0
if /i "%~1"=="am" (
  echo Starting: Intent { cmp=com.soundkiller/.MainActivity }
  exit /b 0
)
exit /b 0

:settings
if /i "%~2"=="get" (
  if exist "%ACCSTATE%" (
    type "%ACCSTATE%"
  ) else (
    echo null
  )
  exit /b 0
)
if /i "%~2"=="put" (
  if /i "%~3"=="secure" if /i "%~4"=="enabled_accessibility_services" (
    > "%ACCSTATE%" echo %~5
  )
)
exit /b 0
