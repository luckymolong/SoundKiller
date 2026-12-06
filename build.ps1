# 静音者 SoundKiller - Windows 一键构建
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

# 优先使用 JDK 17（Gradle 9 / AGP 9 不支持 JDK 24+）
$candidates = @(
    "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.9-hotspot",
    "C:\Program Files\Java\jdk-17"
)
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    foreach ($c in $candidates) {
        if (Test-Path (Join-Path $c "bin\java.exe")) { $env:JAVA_HOME = $c; break }
    }
}
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    Write-Host "[!] 未找到 JDK 17，请设置 JAVA_HOME 指向 JDK 17" -ForegroundColor Red
    exit 1
}
Write-Host "[*] JAVA_HOME = $env:JAVA_HOME"

if (-not (Test-Path "local.properties")) {
    Write-Host "[!] 缺少 local.properties，请写入 sdk.dir=<Android SDK 路径>" -ForegroundColor Yellow
    exit 1
}

& .\gradlew.bat assembleDebug assembleRelease --console=plain
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$apk = "app\build\outputs\apk\release\app-release.apk"
Write-Host ""
Write-Host "[OK] APK: $PSScriptRoot\$apk" -ForegroundColor Green
Write-Host "[i] 安装: adb install -r '$apk'"
