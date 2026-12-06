<#
.SYNOPSIS
  静音者 SoundKiller - PC 端 ADB 一键授权（Windows PowerShell 5.1+ / PowerShell 7+）

.DESCRIPTION
  目标设备：已开启「无线调试」（Android 11+）或「USB 调试」的 Android 手机（Android 8.0+，minSdk 26）。
  默认流程：无线 ADB 优先（adb pair + adb connect），USB/已连接设备兜底。
  脚本按顺序完成（逐条容错、可重复执行）：
    1) 选择目标设备：已有在线设备 → 直接复用；否则 mDNS 发现 → pair → connect → 等待上线
    2) 检查 com.soundkiller 是否已安装（可用 -ApkPath 自动安装）
    3) pm grant POST_NOTIFICATIONS（Android 13+，失败可忽略）
    4) appops set com.soundkiller android:write_settings allow
    5) cmd notification allow_dnd com.soundkiller
    6) 合并写入 enabled_accessibility_services + accessibility_enabled 1
    7) cmd deviceidle whitelist +com.soundkiller（失败回退 dumpsys）
    8) am start -n com.soundkiller/.MainActivity

  幂等：可重复执行；无障碍服务列表只追加、不覆盖其他 App 的服务；不会删除手机上的任何数据。

.PARAMETER Wireless
  强制走无线流程（adb pair + adb connect）；已在线且序列号含冒号的无线设备仍会直接复用。

.PARAMETER Usb
  保持旧版 USB/已连接设备行为，不尝试无线配对。与 -Wireless 互斥。

.PARAMETER Host
  手机 IP（别名 -Ip）。不传则用 mDNS 自动发现；交互终端会提示输入。

.PARAMETER PairPort
  配对端口（手机「使用配对码配对设备」弹窗中 IP:端口 的端口）。不传则用 mDNS 或交互提示。

.PARAMETER PairCode
  6 位配对码。非交互（CI/管道）环境必须传入；脚本不保存配对码。

.PARAMETER Port
  连接端口（手机「无线调试」主界面 IP:端口 的端口）。不传则用 mDNS 或交互提示；Android 10- 常见 5555。

.PARAMETER Serial
  目标设备序列号（adb devices 第一列，也可直接传 ip:port）。指定后忽略自动发现与无线配对；host:port 会先尝试 adb connect。

.PARAMETER ApkPath
  应用未安装时自动安装的 APK 路径（可选）。

.PARAMETER WaitSeconds
  等待设备/无线设备上线的最长秒数，默认 25。

.PARAMETER NoLaunch
  跳过最后一步启动 MainActivity。

.PARAMETER AdbPath
  指定 adb（或 mock adb）可执行文件路径，仅用于调试/测试；默认从 PATH 查找。

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -PairCode 123456

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Host 192.168.1.23 -PairPort 37111 -PairCode 123456 -Port 37123

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Usb

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Serial R58M123456 -ApkPath app/build/outputs/apk/release/app-release.apk

.NOTES
  退出码：0 成功（可含 WARN）/ 1 关键步骤失败 / 2 未安装且未提供 APK / 3 未找到 adb /
          4 设备不可用（USB/多设备/unauthorized/offline）/ 5 无线配对或连接失败。
  安全：配对码一次性有效、脚本不保存；请仅在可信局域网使用，完成后可在开发者选项关闭无线调试。
  本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 会把中文按 ANSI 解读。
#>
[CmdletBinding()]
param(
    [switch]$Wireless,
    [switch]$Usb,
    [Alias('Host', 'Ip')]
    [string]$HostName = '',
    [string]$PairPort = '',
    [string]$PairCode = '',
    [string]$Port = '',
    [string]$Serial = '',
    [string]$ApkPath = '',
    [ValidateRange(0, 600)]
    [int]$WaitSeconds = 25,
    [switch]$NoLaunch,
    [string]$AdbPath = ''
)

try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
try { $OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$ErrorActionPreference = 'Stop'

$PackageName = 'com.soundkiller'
$AccessibilityComponent = 'com.soundkiller/com.soundkiller.core.KeyFilterService'
$MainActivity = 'com.soundkiller/.MainActivity'
$NewLine = [Environment]::NewLine

$AdbPathParam = $AdbPath
$script:AdbSerial = ''
$script:AdbPath = 'adb'
$script:Steps = @()
$script:CountOk = 0
$script:CountSkip = 0
$script:CountWarn = 0
$script:CountFail = 0
$script:Interactive = $false
try {
    $script:Interactive = [Environment]::UserInteractive -and (-not [Console]::IsInputRedirected)
} catch {
    $script:Interactive = $false
}

# ---------------------------------------------------------------------------
# 输出辅助
# ---------------------------------------------------------------------------
function Write-Banner {
    Write-Host ''
    Write-Host '============================================================' -ForegroundColor Cyan
    Write-Host '  静音者 SoundKiller · PC 端 ADB 一键授权（无线 ADB 优先）' -ForegroundColor Cyan
    Write-Host ('  包名: ' + $PackageName + '    脚本可重复执行（幂等）') -ForegroundColor DarkGray
    Write-Host '  默认无线配对；-Usb 走 USB/已连接设备；-Serial 指定设备' -ForegroundColor DarkGray
    Write-Host '============================================================' -ForegroundColor Cyan
}

function Write-StepTitle([string]$Id, [string]$Title) {
    Write-Host ''
    Write-Host ('[' + $Id + '] ' + $Title) -ForegroundColor Cyan
}

function Print-Indented([string[]]$Lines) {
    foreach ($line in $Lines) {
        if (([string]$line).Trim() -ne '') {
            Write-Host ('      ' + $line)
        }
    }
}

function Add-Result([string]$Name, [string]$Status, [string]$Detail) {
    $script:Steps += [pscustomobject]@{ Name = $Name; Status = $Status; Detail = $Detail }
    if ($Status -eq 'OK') { $script:CountOk++ }
    elseif ($Status -eq 'SKIP') { $script:CountSkip++ }
    elseif ($Status -eq 'WARN') { $script:CountWarn++ }
    elseif ($Status -eq 'FAIL') { $script:CountFail++ }
}

function Show-Summary {
    Write-Host ''
    Write-Host '================== 汇总 ==================' -ForegroundColor Cyan
    foreach ($step in $script:Steps) {
        $color = 'White'
        if ($step.Status -eq 'OK') { $color = 'Green' }
        elseif ($step.Status -eq 'SKIP') { $color = 'DarkGray' }
        elseif ($step.Status -eq 'WARN') { $color = 'Yellow' }
        elseif ($step.Status -eq 'FAIL') { $color = 'Red' }
        Write-Host ('  [' + $step.Status.PadRight(4) + '] ' + $step.Name) -ForegroundColor $color
    }
    Write-Host ('  OK=' + $script:CountOk + '  SKIP=' + $script:CountSkip + '  WARN=' + $script:CountWarn + '  FAIL=' + $script:CountFail) -ForegroundColor Cyan
    Write-Host '==========================================' -ForegroundColor Cyan
}

# ---------------------------------------------------------------------------
# adb 封装
# ---------------------------------------------------------------------------
function Find-Adb {
    if ($AdbPathParam -ne '') {
        if (Test-Path -LiteralPath $AdbPathParam) {
            return (Resolve-Path -LiteralPath $AdbPathParam).Path
        }
        return $null
    }
    $found = Get-Command adb -ErrorAction SilentlyContinue
    if ($null -ne $found) {
        if ($found.Source) { return $found.Source }
        return $found.Path
    }
    $candidates = @()
    if ($env:ANDROID_HOME) {
        $dir = Join-Path $env:ANDROID_HOME 'platform-tools'
        $candidates += (Join-Path $dir 'adb.exe')
    }
    if ($env:ANDROID_SDK_ROOT) {
        $dir = Join-Path $env:ANDROID_SDK_ROOT 'platform-tools'
        $candidates += (Join-Path $dir 'adb.exe')
    }
    if ($env:LOCALAPPDATA) {
        $dir = Join-Path $env:LOCALAPPDATA 'Android'
        $dir = Join-Path $dir 'Sdk'
        $dir = Join-Path $dir 'platform-tools'
        $candidates += (Join-Path $dir 'adb.exe')
    }
    foreach ($candidate in $candidates) {
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    return $null
}

function Get-AdbDevices {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $raw = & $script:AdbPath devices 2>&1
        $code = $LASTEXITCODE
    } catch {
        $raw = @("$($_.Exception.Message)")
        $code = 127
    } finally {
        $ErrorActionPreference = $prev
    }
    $lines = @()
    foreach ($item in $raw) { $lines += [string]$item }
    $rawText = ''
    if ($lines.Count -gt 0) { $rawText = ($lines -join $NewLine).Trim() }
    $devices = @()
    $separators = [char[]]@(9, 32)
    foreach ($line in $lines) {
        $trimmed = ([string]$line).Trim()
        if ($trimmed -eq '') { continue }
        $parts = $trimmed.Split($separators, [System.StringSplitOptions]::RemoveEmptyEntries)
        if ($parts.Count -lt 2) { continue }
        $state = $parts[1].ToLowerInvariant()
        if ($state -eq 'device' -or $state -eq 'unauthorized' -or $state -eq 'offline' -or $state -eq 'recovery' -or $state -eq 'sideload' -or $state -eq 'bootloader') {
            $devices += [pscustomobject]@{ Serial = $parts[0]; State = $state }
        }
    }
    return [pscustomobject]@{ Ok = ($code -eq 0); ExitCode = $code; Output = $rawText; Devices = $devices }
}

function Test-HostPort([string]$Value) {
    if ($Value -eq '') { return $false }
    $idx = $Value.LastIndexOf(':')
    if ($idx -lt 1 -or $idx -ge ($Value.Length - 1)) { return $false }
    $portText = $Value.Substring($idx + 1)
    $port = 0
    if (-not [int]::TryParse($portText, [ref]$port)) { return $false }
    if ($port -lt 1 -or $port -gt 65535) { return $false }
    $hostPart = $Value.Substring(0, $idx)
    if ($hostPart -eq '') { return $false }
    return $true
}

function Split-Endpoint([string]$Endpoint) {
    $idx = $Endpoint.LastIndexOf(':')
    if ($idx -lt 1) {
        return [pscustomobject]@{ Host = $Endpoint; Port = '' }
    }
    return [pscustomobject]@{ Host = $Endpoint.Substring(0, $idx); Port = $Endpoint.Substring($idx + 1) }
}

function Get-MdnsServices {
    $services = @()
    $result = Invoke-Adb -Arguments @('mdns', 'services')
    if ($result.ExitCode -ne 0) { return $services }
    $separators = [char[]]@(9, 32)
    foreach ($line in $result.Output) {
        $trimmed = ([string]$line).Trim()
        if ($trimmed -eq '') { continue }
        $parts = $trimmed.Split($separators, [System.StringSplitOptions]::RemoveEmptyEntries)
        if ($parts.Count -lt 3) { continue }
        $type = $parts[1].TrimEnd('.')
        if ($type -ne '_adb-tls-pairing._tcp' -and $type -ne '_adb-tls-connect._tcp') { continue }
        $ep = Split-Endpoint $parts[2]
        $services += [pscustomobject]@{ Name = $parts[0]; Type = $type; Host = $ep.Host; Port = $ep.Port; Endpoint = $parts[2] }
    }
    return $services
}

function Read-PlainPrompt([string]$PromptText) {
    if (-not $script:Interactive) { return '' }
    Write-Host ('    ' + $PromptText) -ForegroundColor Yellow
    $value = Read-Host
    if ($null -eq $value) { return '' }
    return $value.Trim()
}

function Read-SecretPrompt([string]$PromptText) {
    if (-not $script:Interactive) { return '' }
    Write-Host ('    ' + $PromptText) -ForegroundColor Yellow
    $secure = Read-Host -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        $plain = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
    if ($null -eq $plain) { return '' }
    return $plain.Trim()
}

function Show-WirelessDiagnostics {
    Write-Host ''
    Write-Host '无线 ADB 失败诊断（逐条排查）：' -ForegroundColor Yellow
    Write-Host '  1) 手机：开发者选项 → 无线调试 是否开启；与 PC 是否在同一 Wi-Fi（避免访客网络/AP 隔离）。'
    Write-Host '  2) 网络：关闭 VPN/代理；公司/酒店网络常禁止设备互访，改用手机热点或家用路由。'
    Write-Host '  3) mDNS 被拦：Windows 防火墙需允许 adb.exe（专用网络）；也可手动传 -Host/-PairPort/-Port 跳过发现。'
    Write-Host '  4) adb 版本：adb version 需 platform-tools 30+（adb pair 依赖）；旧版请升级。'
    Write-Host '  5) 配对码：一次性且约 1 分钟有效；关闭「使用配对码配对设备」弹窗后重开可刷新。'
    Write-Host '  6) 端口变化：每次开关无线调试，连接端口都会变；以手机「无线调试」主界面显示为准。'
    Write-Host '  7) 端口/服务异常：adb kill-server 后重试；检查本机 5037 端口占用：netstat -ano | findstr :5037'
    Write-Host '  8) Android 10 及以下无「无线调试」：先 USB 连接执行 adb tcpip 5555，再 adb connect <手机IP>:5555。'
    Write-Host '  9) 手动复现：adb mdns services；adb pair <IP>:<配对端口> <配对码>；adb connect <IP>:<连接端口>；adb devices'
    Write-Host '  安全：配对码只用于本次配对，脚本不保存；请仅在可信局域网使用，完成后可在开发者选项关闭无线调试。' -ForegroundColor DarkGray
}

function Resolve-WirelessTarget {
    param(
        [string]$HostParam,
        [string]$PairPortParam,
        [string]$PairCodeParam,
        [string]$ConnectPortParam,
        [int]$WaitSeconds
    )

    $result = [pscustomobject]@{ Ok = $false; Serial = ''; Message = '' }
    $mdns = Get-MdnsServices
    $mdnsHost = ''
    $mdnsPairPort = ''
    $mdnsConnectPort = ''
    if ($mdns.Count -gt 0) {
        Write-Host '    mDNS 发现：' -ForegroundColor DarkGray
        foreach ($service in $mdns) {
            Write-Host ('      ' + $service.Type + '  ' + $service.Endpoint) -ForegroundColor DarkGray
            if ($service.Type -eq '_adb-tls-pairing._tcp') {
                $mdnsPairPort = $service.Port
                if ($mdnsHost -eq '') { $mdnsHost = $service.Host }
            }
            if ($service.Type -eq '_adb-tls-connect._tcp') {
                $mdnsConnectPort = $service.Port
                if ($mdnsHost -eq '') { $mdnsHost = $service.Host }
            }
        }
    } else {
        Write-Host '    mDNS 未发现无线调试服务（adb 版本过旧、防火墙拦截、AP 隔离或无线调试未开启都可能导致）。' -ForegroundColor Yellow
    }

    $wirelessHost = $HostParam
    if ($wirelessHost -eq '') { $wirelessHost = $mdnsHost }
    if ($wirelessHost -eq '') {
        $wirelessHost = Read-PlainPrompt '请输入手机「无线调试」页面显示的 IP（例如 192.168.1.23）：'
    }
    if ($wirelessHost -eq '') {
        $result.Message = '未能确定手机 IP。非交互环境请用 -Host <IP> 指定；Android 11+ 也可在手机「无线调试」主界面查看 IP:端口。'
        return $result
    }

    $needPair = $true
    if ($PairPortParam -eq '' -and $PairCodeParam -eq '' -and $mdnsPairPort -eq '') {
        $needPair = $false
        Write-Host '    未发现配对服务（可能此前已配对），跳过配对，直接尝试连接。' -ForegroundColor DarkGray
    }

    if ($needPair) {
        $pairPort = $PairPortParam
        if ($pairPort -eq '') { $pairPort = $mdnsPairPort }
        if ($pairPort -eq '') {
            $pairPort = Read-PlainPrompt '请输入配对端口（手机「使用配对码配对设备」弹窗中 IP:端口 的端口）：'
        }
        if ($pairPort -eq '') {
            $result.Message = '未能确定配对端口。非交互环境请用 -PairPort <端口> -PairCode <6位配对码> 重试。'
            return $result
        }
        $pairCode = $PairCodeParam
        if ($pairCode -eq '') {
            $pairCode = Read-SecretPrompt '请输入手机上的 6 位配对码（输入不回显）：'
        }
        if ($pairCode -eq '') {
            $result.Message = '缺少配对码。非交互环境（CI/管道）请用 -PairCode <6位配对码> 传入；配对码显示在手机「使用配对码配对设备」弹窗中，一次性有效。'
            return $result
        }
        $pairTarget = $wirelessHost + ':' + $pairPort
        Write-Host ('    $ adb pair ' + $pairTarget + ' <配对码>') -ForegroundColor DarkGray
        $pair = Invoke-Adb -Arguments @('pair', $pairTarget, $pairCode)
        Print-Indented $pair.Output
        if ($pair.ExitCode -ne 0 -or $pair.Text -notmatch '(?i)success') {
            if ($pair.Text -match '(?i)unknown command|usage: adb pair') {
                $result.Message = '当前 adb 不支持 adb pair（需要 Android SDK Platform-Tools 30.0.0+）。请升级 platform-tools 后重试。'
            } elseif ($pair.Text -match '(?i)wrong|incorrect|failed|timed out|timeout|unable') {
                $result.Message = '配对失败：配对码错误或已过期（一次性、约 1 分钟有效）。请关闭手机配对弹窗后重开，用新配对码重试。'
            } else {
                $result.Message = '配对失败（退出码 ' + $pair.ExitCode + '）。请确认手机「无线调试」已开启、与 PC 在同一 Wi-Fi，并重试。'
            }
            return $result
        }
        Write-Host '    [OK] 配对成功' -ForegroundColor Green
    }

    $connectPort = $ConnectPortParam
    if ($connectPort -eq '') { $connectPort = $mdnsConnectPort }
    if ($connectPort -eq '') {
        $connectEndpoint = Read-PlainPrompt '请输入手机「无线调试」主界面显示的 IP:端口（含端口，如 192.168.1.23:37123）：'
        if ($connectEndpoint -ne '') {
            $ep = Split-Endpoint $connectEndpoint
            if ($ep.Port -ne '') { $connectPort = $ep.Port }
            if ($ep.Host -ne '') { $wirelessHost = $ep.Host }
        }
    }
    if ($connectPort -eq '') {
        $result.Message = '未能确定连接端口。非交互环境请用 -Port <端口> 重试（Android 11+ 在「无线调试」主界面可见；Android 10- 默认 5555）。'
        return $result
    }

    $endpoint = $wirelessHost + ':' + $connectPort
    Write-Host ('    $ adb connect ' + $endpoint) -ForegroundColor DarkGray
    $connect = Invoke-Adb -Arguments @('connect', $endpoint)
    Print-Indented $connect.Output
    if ($connect.ExitCode -ne 0 -or $connect.Text -notmatch '(?i)connected to|already connected') {
        $result.Message = 'adb connect ' + $endpoint + ' 失败：' + $connect.Text
        return $result
    }

    $deadline = (Get-Date).AddSeconds([Math]::Max(0, $WaitSeconds))
    while ($true) {
        $online = $false
        $scan = Get-AdbDevices
        foreach ($device in @($scan.Devices)) {
            if ($device.Serial -eq $endpoint -and $device.State -eq 'device') { $online = $true }
        }
        if ($online) { break }
        if ((Get-Date) -ge $deadline) {
            $result.Message = ('adb connect 成功但设备 ' + $endpoint + ' 未上线（adb devices 中无 device 状态）。')
            return $result
        }
        Start-Sleep -Seconds 1
    }

    $result.Ok = $true
    $result.Serial = $endpoint
    return $result
}

function Resolve-TargetDevice {
    param([string]$RequestedSerial, [int]$WaitSeconds)

    if ($RequestedSerial -ne '' -and (Test-HostPort $RequestedSerial)) {
        Write-Host ('    检测到 host:port 形式，先尝试 adb connect ' + $RequestedSerial) -ForegroundColor DarkGray
        $connectTry = Invoke-Adb -Arguments @('connect', $RequestedSerial)
        if ($connectTry.Text -ne '') { Write-Host ('    ' + $connectTry.Text) -ForegroundColor DarkGray }
    }

    $deadline = (Get-Date).AddSeconds([Math]::Max(0, $WaitSeconds))
    $lastHint = ''
    $lastOutput = ''
    $lastScan = $null

    while ($true) {
        $lastScan = Get-AdbDevices
        $lastOutput = $lastScan.Output
        if (-not $lastScan.Ok) {
            return [pscustomobject]@{ Ok = $false; Code = 4; Message = ('执行 adb devices 失败（退出码 ' + $lastScan.ExitCode + '）：' + $lastScan.Output); Remedy = '请确认 adb 可用：在命令行执行 adb version 应输出版本号。' }
        }
        $all = @($lastScan.Devices)
        $online = @($all | Where-Object { $_.State -eq 'device' })
        $unauthorized = @($all | Where-Object { $_.State -eq 'unauthorized' })
        $offline = @($all | Where-Object { $_.State -eq 'offline' })
        $matched = @()

        if ($RequestedSerial -ne '') {
            $matched = @($all | Where-Object { $_.Serial -eq $RequestedSerial })
            if ($matched.Count -eq 1 -and $matched[0].State -eq 'device') {
                return [pscustomobject]@{ Ok = $true; Serial = $RequestedSerial; Message = ''; Remedy = '' }
            }
            if ($all.Count -gt 0 -and $matched.Count -eq 0) {
                $list = ($all | ForEach-Object { $_.Serial + ' [' + $_.State + ']' }) -join '  '
                return [pscustomobject]@{ Ok = $false; Code = 4; Message = ('指定序列号 ' + $RequestedSerial + ' 不在设备列表中（当前：' + $list + '）'); Remedy = '请核对序列号（adb devices 第一列），或去掉 -Serial 让脚本自动选择唯一设备。' }
            }
        } elseif ($online.Count -eq 1 -and $all.Count -eq 1) {
            return [pscustomobject]@{ Ok = $true; Serial = $online[0].Serial; Message = ''; Remedy = '' }
        } elseif ($all.Count -gt 1) {
            $list = ($all | ForEach-Object { $_.Serial + ' [' + $_.State + ']' }) -join '  '
            return [pscustomobject]@{ Ok = $false; Code = 4; Message = ('检测到多台设备，无法自动选择：' + $list); Remedy = '请用 -Serial <序列号> 指定目标设备（序列号取 adb devices 第一列）。' }
        }

        $hint = '尚未检测到设备：请用 USB 数据线连接手机，进入「开发者选项」打开「USB 调试」，并在手机上点「允许 USB 调试」。'
        if ($RequestedSerial -ne '') {
            if ($matched.Count -eq 1 -and $matched[0].State -eq 'unauthorized') {
                $hint = '设备已连接但未授权（unauthorized）：请解锁手机，在「允许 USB 调试吗？」弹窗点「允许」。'
            } elseif ($matched.Count -eq 1 -and $matched[0].State -eq 'offline') {
                $hint = '设备状态为 offline：请重新插拔数据线；如仍失败，先执行 adb kill-server，再重新运行本脚本。'
            } else {
                $hint = ('等待指定设备 ' + $RequestedSerial + ' 就绪……')
            }
        } elseif ($unauthorized.Count -gt 0) {
            $hint = '设备已连接但未授权（unauthorized）：请解锁手机，在「允许 USB 调试吗？」弹窗点「允许」，脚本会自动继续。'
        } elseif ($offline.Count -gt 0) {
            $hint = '设备状态为 offline：请重新插拔数据线；如仍失败，先执行 adb kill-server，再重新运行本脚本。'
        }

        if ($hint -ne $lastHint) {
            Write-Host ('    ' + $hint) -ForegroundColor Yellow
            $lastHint = $hint
        }

        if ((Get-Date) -ge $deadline) {
            $msg = '等待设备超时（' + [Math]::Max(0, $WaitSeconds) + ' 秒）。最后状态：' + $hint
            return [pscustomobject]@{ Ok = $false; Code = 4; Message = $msg; Remedy = ('adb devices 输出：' + $NewLine + $lastOutput) }
        }
        Start-Sleep -Seconds 1
    }
}

function Invoke-Adb {
    param([Parameter(Mandatory = $true)][string[]]$Arguments)

    $full = @()
    if ($script:AdbSerial -ne '') { $full += @('-s', $script:AdbSerial) }
    $full += $Arguments

    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $raw = & $script:AdbPath @full 2>&1
        $code = $LASTEXITCODE
    } catch {
        $raw = @("$($_.Exception.Message)")
        $code = 127
    } finally {
        $ErrorActionPreference = $prev
    }

    $lines = @()
    foreach ($item in $raw) { $lines += [string]$item }
    $text = ''
    if ($lines.Count -gt 0) { $text = (($lines -join $NewLine)).Trim() }

    $cmd = 'adb'
    if ($script:AdbSerial -ne '') { $cmd += ' -s ' + $script:AdbSerial }
    $cmd += ' ' + (($Arguments | ForEach-Object { "$_" }) -join ' ')

    return [pscustomobject]@{ ExitCode = $code; Output = $lines; Text = $text; Command = $cmd }
}

function Invoke-Step {
    param(
        [string]$Id,
        [string]$Name,
        [string[]]$Arguments,
        [string]$Mode = 'FAIL'
    )
    Write-StepTitle $Id $Name
    $result = Invoke-Adb -Arguments $Arguments
    Write-Host ('    $ ' + $result.Command) -ForegroundColor DarkGray
    Print-Indented $result.Output

    if ($result.ExitCode -eq 0) {
        Write-Host '    [OK]' -ForegroundColor Green
        Add-Result $Name 'OK' ''
        return $result
    }
    if ($Mode -eq 'IGNORE') {
        Write-Host '    [SKIP] 该系统/ROM 不支持此步骤，可忽略' -ForegroundColor DarkGray
        Add-Result $Name 'SKIP' $result.Text
        return $result
    }
    if ($Mode -eq 'WARN') {
        Write-Host ('    [WARN] 退出码 ' + $result.ExitCode + '（非致命）') -ForegroundColor Yellow
        Add-Result $Name 'WARN' $result.Text
        return $result
    }
    Write-Host ('    [FAIL] 退出码 ' + $result.ExitCode) -ForegroundColor Red
    Add-Result $Name 'FAIL' $result.Text
    return $result
}

function Get-NormalizedComponent([string]$Value) {
    if ($Value -eq '') { return '' }
    $idx = $Value.IndexOf('/')
    if ($idx -lt 1) { return $Value }
    $pkg = $Value.Substring(0, $idx)
    $cls = $Value.Substring($idx + 1)
    if ($cls.StartsWith('.')) { $cls = $pkg + $cls }
    return $pkg + '/' + $cls
}

# ---------------------------------------------------------------------------
# 分步实现（需要自定义逻辑的步骤）
# ---------------------------------------------------------------------------
function Step-Accessibility {
    Write-StepTitle '5/8' '无障碍服务：音量键拦截（合并写入 enabled_accessibility_services）'
    $get = Invoke-Adb -Arguments @('shell', 'settings', 'get', 'secure', 'enabled_accessibility_services')
    Write-Host ('    $ ' + $get.Command) -ForegroundColor DarkGray
    Print-Indented $get.Output
    if ($get.ExitCode -ne 0) {
        Write-Host ('    [FAIL] 读取无障碍设置失败（退出码 ' + $get.ExitCode + '）') -ForegroundColor Red
        Add-Result '无障碍服务合并写入' 'FAIL' $get.Text
        return $false
    }

    $current = $get.Text
    if ($current -eq 'null') { $current = '' }
    $entries = @()
    if ($current -ne '') {
        foreach ($part in $current.Split(':')) {
            if ($part.Trim() -ne '') { $entries += $part.Trim() }
        }
    }

    $already = $false
    foreach ($entry in $entries) {
        if ((Get-NormalizedComponent $entry) -eq $AccessibilityComponent) { $already = $true }
    }
    if ($already) {
        Write-Host '    [SKIP] 无障碍服务已在列表中（幂等，无需重复写入）' -ForegroundColor DarkGray
        Add-Result '无障碍服务合并写入' 'SKIP' 'already present'
        return $true
    }

    $merged = (($entries + @($AccessibilityComponent)) -join ':')
    $put = Invoke-Adb -Arguments @('shell', 'settings', 'put', 'secure', 'enabled_accessibility_services', $merged)
    Write-Host ('    $ ' + $put.Command) -ForegroundColor DarkGray
    Print-Indented $put.Output
    if ($put.ExitCode -ne 0) {
        Write-Host ('    [FAIL] 写入失败（退出码 ' + $put.ExitCode + '）') -ForegroundColor Red
        Add-Result '无障碍服务合并写入' 'FAIL' $put.Text
        return $false
    }

    $verify = Invoke-Adb -Arguments @('shell', 'settings', 'get', 'secure', 'enabled_accessibility_services')
    $verified = $false
    foreach ($entry in $verify.Text.Split(':')) {
        if ((Get-NormalizedComponent $entry.Trim()) -eq $AccessibilityComponent) { $verified = $true }
    }
    if ($verified) {
        Write-Host ('    [OK] 已写入：' + $merged) -ForegroundColor Green
        Add-Result '无障碍服务合并写入' 'OK' $merged
        return $true
    }
    Write-Host '    [FAIL] 写入后回读未包含目标服务' -ForegroundColor Red
    Add-Result '无障碍服务合并写入' 'FAIL' $verify.Text
    return $false
}

function Step-DeviceIdle {
    Write-StepTitle '7/8' '电池优化白名单（deviceidle whitelist）'
    $primary = Invoke-Adb -Arguments @('shell', 'cmd', 'deviceidle', 'whitelist', ('+' + $PackageName))
    Write-Host ('    $ ' + $primary.Command) -ForegroundColor DarkGray
    Print-Indented $primary.Output
    if ($primary.ExitCode -eq 0) {
        Write-Host '    [OK]' -ForegroundColor Green
        Add-Result '电池优化白名单' 'OK' ''
        return
    }
    Write-Host ('    主命令不可用，回退：dumpsys deviceidle whitelist +' + $PackageName) -ForegroundColor Yellow
    $fallback = Invoke-Adb -Arguments @('shell', 'dumpsys', 'deviceidle', 'whitelist', ('+' + $PackageName))
    Write-Host ('    $ ' + $fallback.Command) -ForegroundColor DarkGray
    Print-Indented $fallback.Output
    if ($fallback.ExitCode -eq 0 -and $fallback.Text -notmatch '^Error') {
        Write-Host '    [OK]（回退命令成功）' -ForegroundColor Green
        Add-Result '电池优化白名单' 'OK' 'fallback dumpsys'
        return
    }
    Write-Host ('    [WARN] 自动白名单失败（退出码 ' + $fallback.ExitCode + '）') -ForegroundColor Yellow
    Write-Host '    手动处理：设置 → 应用 → 静音者 → 电池 → 无限制' -ForegroundColor Yellow
    Add-Result '电池优化白名单' 'WARN' $fallback.Text
}

function Step-Launch {
    Write-StepTitle '8/8' '启动 MainActivity'
    if ($NoLaunch.IsPresent) {
        Write-Host '    [SKIP] 已指定 -NoLaunch' -ForegroundColor DarkGray
        Add-Result '启动 MainActivity' 'SKIP' '-NoLaunch'
        return
    }
    $result = Invoke-Adb -Arguments @('shell', 'am', 'start', '-n', $MainActivity)
    Write-Host ('    $ ' + $result.Command) -ForegroundColor DarkGray
    Print-Indented $result.Output
    if ($result.ExitCode -eq 0 -and $result.Text -notmatch '(?i)Error|Exception|does not exist') {
        Write-Host '    [OK]' -ForegroundColor Green
        Add-Result '启动 MainActivity' 'OK' ''
        return
    }
    Write-Host '    [WARN] 启动命令未确认成功，请手动点桌面图标打开「静音者」' -ForegroundColor Yellow
    Write-Host '    HyperOS/MIUI 需允许「后台弹出界面」「自启动」；也可直接在手机上点击 App 图标。' -ForegroundColor Yellow
    Add-Result '启动 MainActivity' 'WARN' $result.Text
}

# ---------------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------------
Write-Banner

$adb = Find-Adb
if ($null -eq $adb) {
    Write-Host '[FAIL] 未找到 adb。' -ForegroundColor Red
    Write-Host '  请安装 Android SDK Platform-Tools 并把所在目录加入 PATH，或设置 ANDROID_HOME / ANDROID_SDK_ROOT。' -ForegroundColor Yellow
    Write-Host '  下载：https://developer.android.com/tools/releases/platform-tools' -ForegroundColor Yellow
    exit 3
}
$script:AdbPath = $adb
Write-Host ('adb: ' + $script:AdbPath) -ForegroundColor DarkGray

Write-Host ''
Write-Host '[设备] 选择目标设备（默认无线优先）' -ForegroundColor Cyan

if ($Wireless -and $Usb) {
    Write-Host '    [FAIL] -Wireless 与 -Usb 不能同时使用。' -ForegroundColor Red
    exit 4
}

$targetSerial = ''
$modeText = ''
$successText = ''

if ($Serial -ne '') {
    $modeText = '-Serial 指定'
    $device = Resolve-TargetDevice -RequestedSerial $Serial -WaitSeconds $WaitSeconds
    if (-not $device.Ok) {
        Write-Host ('    [FAIL] ' + $device.Message) -ForegroundColor Red
        if ($device.Remedy -ne '') { Write-Host ('    ' + $device.Remedy) -ForegroundColor Yellow }
        exit 4
    }
    $targetSerial = $device.Serial
} else {
    $scan = Get-AdbDevices
    $scanAll = @($scan.Devices)
    $scanOnline = @($scanAll | Where-Object { $_.State -eq 'device' })
    if ($scanOnline.Count -gt 1) {
        $list = ($scanAll | ForEach-Object { $_.Serial + ' [' + $_.State + ']' }) -join '  '
        Write-Host ('    [FAIL] 检测到多台在线设备，无法自动选择：' + $list) -ForegroundColor Red
        Write-Host '    请用 -Serial <序列号> 指定目标设备。' -ForegroundColor Yellow
        exit 4
    }
    $reuse = $false
    if ($scanOnline.Count -eq 1) {
        if (-not $Wireless) {
            $reuse = $true
        } elseif ($scanOnline[0].Serial.IndexOf(':') -ge 0) {
            $reuse = $true
        }
    }
    if ($reuse) {
        $targetSerial = $scanOnline[0].Serial
        $modeText = '已连接设备（USB 或已有无线连接）'
    } elseif ($Usb) {
        $modeText = 'USB（-Usb）'
        Write-Host '    按 USB/已连接设备方式等待（-Usb）……' -ForegroundColor DarkGray
        $device = Resolve-TargetDevice -RequestedSerial '' -WaitSeconds $WaitSeconds
        if (-not $device.Ok) {
            Write-Host ('    [FAIL] ' + $device.Message) -ForegroundColor Red
            if ($device.Remedy -ne '') { Write-Host ('    ' + $device.Remedy) -ForegroundColor Yellow }
            Write-Host '    Android 11+ 可去掉 -Usb 使用无线配对；Android 10 及以下先 USB 执行 adb tcpip 5555 再 adb connect <ip>:5555。' -ForegroundColor Yellow
            exit 4
        }
        $targetSerial = $device.Serial
    } else {
        $modeText = '无线 ADB（配对 + 连接）'
        $wirelessResult = Resolve-WirelessTarget -HostParam $HostName -PairPortParam $PairPort -PairCodeParam $PairCode -ConnectPortParam $Port -WaitSeconds $WaitSeconds
        if (-not $wirelessResult.Ok) {
            Write-Host ('    [FAIL] ' + $wirelessResult.Message) -ForegroundColor Red
            Show-WirelessDiagnostics
            exit 5
        }
        $targetSerial = $wirelessResult.Serial
        $successText = '    [OK] 无线设备已连接：' + $targetSerial
    }
}

$script:AdbSerial = $targetSerial
if ($successText -ne '') {
    Write-Host $successText -ForegroundColor Green
} else {
    Write-Host ('    [OK] 目标设备：' + $targetSerial + '（' + $modeText + '）') -ForegroundColor Green
}
Write-Host '    安全提示：配对码一次性有效，脚本不保存；请仅在可信局域网使用，完成后可在开发者选项关闭无线调试。' -ForegroundColor DarkGray

$modelInfo = Invoke-Adb -Arguments @('shell', 'getprop', 'ro.product.model')
$sdkInfo = Invoke-Adb -Arguments @('shell', 'getprop', 'ro.build.version.sdk')
$model = $modelInfo.Text.Trim()
$sdk = 0
$sdkDigits = ($sdkInfo.Text -replace '[^0-9]', '')
if ($sdkDigits -ne '') { [void][int]::TryParse($sdkDigits, [ref]$sdk) }
if ($model -ne '') {
    Write-Host ('    机型：' + $model + '，Android API：' + $sdk) -ForegroundColor DarkGray
}

# --- 1/8 安装检查 -----------------------------------------------------------
Write-StepTitle '1/8' '检查应用安装状态（com.soundkiller）'
$pmPath = Invoke-Adb -Arguments @('shell', 'pm', 'path', $PackageName)
Write-Host ('    $ ' + $pmPath.Command) -ForegroundColor DarkGray
Print-Indented $pmPath.Output
$installed = ($pmPath.Text -match 'package:')
if ($installed) {
    Write-Host '    [OK] 已安装' -ForegroundColor Green
    Add-Result '检查/安装应用' 'OK' ''
} else {
    Write-Host '    [WARN] 未检测到已安装的 com.soundkiller' -ForegroundColor Yellow
    if ($ApkPath -ne '') {
        $resolved = Resolve-Path -LiteralPath $ApkPath -ErrorAction SilentlyContinue
        if ($null -eq $resolved) {
            Write-Host ('    [FAIL] APK 不存在：' + $ApkPath) -ForegroundColor Red
            Add-Result '检查/安装应用' 'FAIL' 'apk not found'
            Show-Summary
            exit 2
        }
        $apkFull = $resolved.Path
        Write-Host ('    安装 APK：' + $apkFull) -ForegroundColor Yellow
        $install = Invoke-Adb -Arguments @('install', '-r', '-g', $apkFull)
        Write-Host ('    $ ' + $install.Command) -ForegroundColor DarkGray
        Print-Indented $install.Output
        if ($install.ExitCode -eq 0 -and $install.Text -match 'Success') {
            Write-Host '    [OK] 安装成功' -ForegroundColor Green
            Add-Result '检查/安装应用' 'OK' 'installed from apk'
        } else {
            Write-Host ('    [FAIL] 安装失败（退出码 ' + $install.ExitCode + '）') -ForegroundColor Red
            if ($install.Text -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match') {
                Write-Host '    签名不一致：需先在手机上卸载旧版 com.soundkiller，再重新运行本脚本。' -ForegroundColor Yellow
            }
            Add-Result '检查/安装应用' 'FAIL' $install.Text
            Show-Summary
            exit 2
        }
    } else {
        Write-Host '    [FAIL] 应用未安装，且未提供 -ApkPath。' -ForegroundColor Red
        Write-Host '    请先构建 APK（gradlew assembleRelease 或 assembleDebug），然后例如：' -ForegroundColor Yellow
        Write-Host '      powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -ApkPath app/build/outputs/apk/release/app-release.apk' -ForegroundColor Yellow
        Add-Result '检查/安装应用' 'FAIL' 'not installed'
        Show-Summary
        exit 2
    }
}

# --- 2/8 通知权限 -----------------------------------------------------------
if ($sdk -gt 0 -and $sdk -lt 33) {
    Write-StepTitle '2/8' '通知权限 POST_NOTIFICATIONS（Android 13+）'
    Write-Host ('    [SKIP] Android API ' + $sdk + ' 低于 33，无该运行时权限') -ForegroundColor DarkGray
    Add-Result '通知权限 POST_NOTIFICATIONS' 'SKIP' 'Android < 13'
} else {
    [void](Invoke-Step '2/8' '通知权限 POST_NOTIFICATIONS' @('shell', 'pm', 'grant', $PackageName, 'android.permission.POST_NOTIFICATIONS') 'IGNORE')
}

# --- 3/8 WRITE_SETTINGS -----------------------------------------------------
$appops = Invoke-Step '3/8' 'WRITE_SETTINGS 特殊权限（appops write_settings allow）' @('shell', 'appops', 'set', $PackageName, 'android:write_settings', 'allow') 'FAIL'
if ($appops.ExitCode -ne 0) {
    Write-Host '    手动处理：设置 → 应用 → 静音者 → 特殊权限 → 修改系统设置 → 允许' -ForegroundColor Yellow
}

# --- 4/8 勿扰访问 -----------------------------------------------------------
$dnd = Invoke-Step '4/8' '勿扰访问权限（cmd notification allow_dnd）' @('shell', 'cmd', 'notification', 'allow_dnd', $PackageName) 'WARN'
if ($dnd.ExitCode -ne 0) {
    Write-Host '    手动处理：设置 → 通知 → 勿扰访问（通知使用权）→ 允许「静音者」' -ForegroundColor Yellow
}

# --- 5/8 无障碍服务合并 -----------------------------------------------------
[void](Step-Accessibility)

# --- 6/8 无障碍总开关 -------------------------------------------------------
$accEnabled = Invoke-Step '6/8' '无障碍总开关（settings put secure accessibility_enabled 1）' @('shell', 'settings', 'put', 'secure', 'accessibility_enabled', '1') 'WARN'
if ($accEnabled.ExitCode -ne 0) {
    Write-Host '    手动处理：设置 → 无障碍 → 打开「静音者 · 音量键拦截」' -ForegroundColor Yellow
}

# --- 7/8 电池白名单 ---------------------------------------------------------
Step-DeviceIdle

# --- 8/8 启动 App -----------------------------------------------------------
Step-Launch

Show-Summary

Write-Host ''
if ($script:CountFail -gt 0) {
    Write-Host '下一步：请先修复上面标记 [FAIL] 的步骤，然后重新运行本脚本（所有步骤幂等，可安全重复执行）。' -ForegroundColor Yellow
    exit 1
}

Write-Host '下一步：在手机 App 内打开总开关' -ForegroundColor Green
Write-Host '  1. 在手机桌面打开「静音者」（脚本已尝试启动 MainActivity）。'
Write-Host '  2. 打开总开关，确认状态面板显示前台服务已运行。'
Write-Host '  3. 首次使用建议点一次「诊断」逐项确认；用严格/核弹模式时，先在 App 内授予 Root 再点「一键 Root 部署」。'
Write-Host '  4. 若音量键拦截未生效：设置 → 无障碍 → 关闭再打开「静音者 · 音量键拦截」，或重启 App。'
exit 0
