# SoundKiller · PC 端 ADB 授权脚本（无线 ADB 优先）

本目录提供两份功能等价的「一键授权」脚本：默认走 **无线 ADB**（Android 11+ 的「无线调试」，adb pair + adb connect），已有在线设备时直接复用，USB/已连接设备兜底。授权完成后仍需在手机 App 内打开总开关。

| 文件 | 平台 | 说明 |
| --- | --- | --- |
| scripts/provision-adb.ps1 | Windows | Windows PowerShell 5.1+ / PowerShell 7+，UTF-8 with BOM |
| scripts/provision-adb.sh | macOS / Linux | bash 3.2+，无第三方依赖 |
| scripts/tests/mock-adb.cmd | 测试 | Windows mock adb（冒烟测试用，不连真机、无任何写操作） |
| scripts/tests/mock-adb.sh | 测试 | macOS/Linux mock adb（同上） |
| scripts/README.md | - | 本文档 |

完整的安装、三种授权方式、恢复与卸载说明见 [docs/INSTALL.md](../docs/INSTALL.md)；实现规范见 [docs/SPEC.md](../docs/SPEC.md)。

---

## 1. 前置条件

1. 手机：Android 8.0+（minSdk 26），已安装「静音者」APK（也可用脚本参数自动安装）。
2. 手机开启调试：设置 → 关于手机 → 连点「版本号」7 次打开开发者选项。
3. **无线优先（Android 11+）**：开发者选项 → 无线调试 打开；手机与 PC 连同一个 Wi-Fi（不要用访客网络）。
4. **USB 兜底**：开发者选项 → USB 调试 打开，数据线连接并允许「USB 调试」弹窗。
5. PC 已安装 adb（Android SDK Platform-Tools 30+，adb pair 需要 30.0.0 以上）并在 PATH 中；或设置 ANDROID_HOME / ANDROID_SDK_ROOT。
6. Windows 若提示「禁止运行脚本」，使用示例中的 -ExecutionPolicy Bypass。
7. 脚本不 root 手机、不卸载/清除应用数据，只做授权、安装（可选）和启动。

---

## 2. 默认流程（无线优先）

脚本先扫描 adb devices：

| 当前状态 | 脚本行为 |
| --- | --- |
| 恰有 1 台 state=device 的在线设备（USB 或已连上的无线设备） | 直接复用，进入 8 步授权 |
| -Wireless 且已有 1 台无线设备（序列号含冒号） | 直接复用，不再重复配对 |
| 0 台在线设备 | 走无线流程：mDNS 发现 → adb pair → adb connect → 等待上线 → 8 步授权 |
| 多台在线设备 | 报错退出码 4，要求用 -Serial 指定 |
| -Usb | 保持旧行为：等待 USB/已连接设备，不尝试配对 |
| -Serial 指定（含 ip:port） | 优先使用该设备；ip:port 形式会先尝试 adb connect |

无线流程细则：

1. adb mdns services 自动发现 _adb-tls-pairing._tcp 与 _adb-tls-connect._tcp（解析 IP 和端口）；adb 版本不支持 mDNS 时跳过并提示。
2. 配对：adb pair <IP>:<配对端口> <6位配对码>。端口/配对码可用参数传入；未传且运行在交互终端时提示输入（配对码隐藏输入）。非交互（CI/管道）环境缺配对码时立即报错，不会卡住。
3. 连接：adb connect <IP>:<连接端口>（端口优先 mDNS，其次交互输入）。
4. 等待 adb devices 出现 <IP>:<端口> 的 device 状态（默认最长 25 秒，-WaitSeconds/--wait 可调）。
5. 成功后统一用 -s <serial> 执行 8 步授权；pair/connect 本身不依赖 SERIAL。

8 步授权（幂等，可重复执行）：

| # | 步骤 | 命令 | 失败处理 |
| --- | --- | --- | --- |
| 1 | 安装检查 | adb shell pm path com.soundkiller | 未装则提示；传 APK 参数则 adb install -r -g |
| 2 | 通知权限 | adb shell pm grant ... POST_NOTIFICATIONS | Android 13+；失败 SKIP 可忽略 |
| 3 | 修改系统设置权 | adb shell appops set ... android:write_settings allow | 关键步骤，失败退出码 1 |
| 4 | 勿扰访问权 | adb shell cmd notification allow_dnd com.soundkiller | WARN + 手动路径 |
| 5 | 无障碍服务 | 读取并合并 enabled_accessibility_services 后写回 | 关键步骤；只追加不覆盖其他 App |
| 6 | 无障碍总开关 | adb shell settings put secure accessibility_enabled 1 | WARN + 手动提示 |
| 7 | 电池白名单 | cmd deviceidle whitelist +com.soundkiller（失败回退 dumpsys） | WARN + 手动提示 |
| 8 | 启动 App | adb shell am start -n com.soundkiller/.MainActivity | WARN（后台限制） |

---

## 3. 手机端：Android 11+ 无线调试与配对

1. 手机与 PC 连接**同一个** Wi-Fi（热点也可，但 PC 需连该热点）。
2. 设置 → 开发者选项 → **无线调试** → 打开。
3. 点「无线调试」进入子页面，页面顶部会显示 **IP 地址与端口**（如 192.168.1.23:37123），这是连接端口。
4. 点「使用配对码配对设备」：
   - 弹出窗口显示 **6 位配对码**（一次性，约 1 分钟有效）；
   - 同时显示 **IP:端口**，该端口是配对端口（与连接端口不同）。
5. 保持弹窗打开，在 PC 上运行脚本：
   - 交互终端：按提示依次输入 IP、配对端口、配对码（隐藏输入）、连接端口（可自动从 mDNS 获取）；
   - 非交互（CI/脚本）：显式传参数，见 §4/§5 示例。
6. 配对成功后弹窗自动关闭，脚本自动 adb connect 并继续 8 步授权。
7. 授权完成后可在手机开发者选项中**关闭无线调试**（不影响已完成的授权；重启手机后需要重新开启无线调试才能再次无线连接）。

Android 10 及以下没有「无线调试」：用 USB 连接后执行以下命令，再把出现的 ip:port 交给脚本（-Serial / --serial）：

    adb tcpip 5555
    adb connect 192.168.1.23:5555
    adb devices

---

## 4. Windows 用法（PowerShell）

默认无线优先（无在线设备时自动发现/提示配对）：

    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1

非交互传入全部无线参数（CI、远程执行）：

    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Host 192.168.1.23 -PairPort 37111 -PairCode 123456 -Port 37123

只提供配对码，其余交给 mDNS：

    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -PairCode 123456

USB/已连接设备（保持旧行为）：

    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Usb

强制无线（即使插着 USB）：

    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Wireless -PairCode 123456

指定设备/自动安装 APK：

    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Serial R58M123456 -ApkPath app/build/outputs/apk/release/app-release.apk
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -Serial 192.168.1.23:37123

参数：

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| -Wireless | 关 | 强制无线配对流程（已在线无线设备仍复用） |
| -Usb | 关 | 旧版 USB/已连接设备行为，不尝试无线；与 -Wireless 互斥 |
| -Host / -Ip | 空 | 手机 IP；不传则 mDNS 或交互提示 |
| -PairPort | 空 | 配对端口；不传则 mDNS 或交互提示 |
| -PairCode | 空 | 6 位配对码；非交互环境必传 |
| -Port | 空 | 连接端口；不传则 mDNS 或交互提示（Android 10- 常见 5555） |
| -Serial | 空 | 目标设备（序列号或 ip:port）；指定后不做自动发现 |
| -ApkPath | 空 | 未安装时自动安装的 APK |
| -WaitSeconds | 25 | 等待设备/无线设备上线的最长秒数 |
| -NoLaunch | 关 | 跳过启动 MainActivity |
| -AdbPath | 空 | 指定 adb 或 mock adb 路径（调试/测试用） |

---

## 5. macOS / Linux 用法（bash）

    chmod +x scripts/provision-adb.sh
    bash scripts/provision-adb.sh

非交互传入全部无线参数：

    bash scripts/provision-adb.sh --host 192.168.1.23 --pair-port 37111 --pair-code 123456 --port 37123

USB 兜底 / 强制无线 / 指定设备：

    bash scripts/provision-adb.sh --usb
    bash scripts/provision-adb.sh --wireless --pair-code 123456
    bash scripts/provision-adb.sh --serial 192.168.1.23:37123
    bash scripts/provision-adb.sh --apk app/build/outputs/apk/release/app-release.apk

参数：

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| --wireless | 关 | 强制无线配对流程 |
| --usb | 关 | 旧版 USB/已连接设备行为；与 --wireless 互斥 |
| --host / --ip | 空 | 手机 IP；不传则 mDNS 或交互提示 |
| --pair-port | 空 | 配对端口 |
| --pair-code | 空 | 6 位配对码；非交互环境必传 |
| --port / --connect-port | 空 | 连接端口 |
| -s, --serial | 空 | 目标设备（序列号或 ip:port） |
| -a, --apk | 空 | 未安装时自动安装的 APK |
| -w, --wait | 25 | 等待设备/无线设备上线的最长秒数 |
| --no-launch | 关 | 跳过启动 MainActivity |
| --adb | 空 | 指定 adb 或 mock adb 路径（调试/测试用） |
| -h, --help | - | 显示帮助 |

---

## 6. 幂等性与安全性

- 可重复执行：已完成的授权不会重复或报错；无障碍列表已包含目标服务时标记 SKIP。
- 只追加、不覆盖：写 enabled_accessibility_services 前读取现有值并合并，不清掉其他 App 的无障碍服务。
- 不做破坏性操作：不卸载应用、不清数据、不改系统分区；唯一可能改变应用状态的是 APK 参数触发的覆盖安装。
- **配对码安全**：配对码一次性、约 1 分钟有效；脚本只把它用于 adb pair，不写入磁盘、不打印明文（命令回显中用 <配对码> 占位）。
- **网络要求**：配对/连接只在可信局域网进行；不要在公共 Wi-Fi、公司访客网络下开无线调试。
- 完成后建议在手机开发者选项**关闭无线调试**；脚本不会自动关闭。
- 本工具无 Root 也可用；严格/核弹模式的 Root 部分（震动 HAL、看门狗等）仍需 App 内「一键 Root 部署」。

---

## 7. 退出码

| 退出码 | 含义 |
| --- | --- |
| 0 | 成功（可能包含 SKIP/WARN 等非致命项） |
| 1 | 关键步骤失败：安装检查、WRITE_SETTINGS、无障碍合并写入之一失败 |
| 2 | 应用未安装且未提供 APK（或 APK 路径不存在、安装失败） |
| 3 | 未找到 adb |
| 4 | 设备不可用：USB 未连接 / unauthorized / offline / 多设备未指定 -Serial |
| 5 | 无线配对或连接失败（含非交互环境缺配对码） |
| 64 | （仅 bash）命令行参数错误，如 --wireless 与 --usb 同时使用 |

---

## 8. 常见失败与排查

### 8.1 无线流程失败（脚本会打印 9 条诊断）

1. 手机与 PC 不在同一 Wi-Fi：改连同一路由器（避免访客网络/AP 隔离），或 PC 连手机热点。
2. VPN/代理/防火墙拦截：关闭 VPN；Windows 防火墙需允许 adb.exe（专用网络），mDNS 使用 UDP 5353。
3. adb 版本过旧：adb version 需 platform-tools 30+；adb mdns services 不存在即版本太旧，升级后重试。
4. 无线调试未开启或已关闭：设置 → 开发者选项 → 无线调试。
5. 配对码过期/输错：配对码一次性约 1 分钟；关闭手机配对弹窗后重新打开，用新码。
6. 端口变化：每次开关无线调试，连接端口都会变；以「无线调试」页面显示为准。mDNS 发现不到时手动传 --pair-port/--port。
7. 端口/服务异常：adb kill-server 后重试；Windows 查 5037 占用：netstat -ano | findstr :5037；macOS/Linux：lsof -i :5037。
8. 系统 mDNS 被禁：Linux 安装/启动 avahi；Windows 确认「功能发现」相关服务；也可完全手动传 4 个参数跳过发现。
9. 手动复现（定位问题）：

    adb mdns services
    adb pair 192.168.1.23:37111 123456
    adb connect 192.168.1.23:37123
    adb devices -l

### 8.2 device unauthorized / offline

- unauthorized：解锁手机，在「允许 USB 调试吗？」点允许；无线调试场景重启无线调试后重新配对。
- offline：adb kill-server 后重连；USB 优先用直连 USB 2.0 口、换数据线。

### 8.3 多台设备

脚本报「检测到多台在线设备」并以退出码 4 结束：用 -Serial / --serial 指定，先 adb devices 查看序列号。

### 8.4 非交互环境直接报「缺少配对码」

CI/管道环境无法交互输入，必须显式传 -PairCode / --pair-code（同时建议传 -Host/-PairPort/-Port，避免 mDNS 被禁时再报错）。这是刻意设计：不会卡在等待输入。

### 8.5 未安装应用 / APK 安装失败

- 未装且未传 APK：脚本退出码 2，提示先构建安装。
- INSTALL_FAILED_UPDATE_INCOMPATIBLE：手机上旧版签名不同，先卸载旧版再安装（会清除应用内恢复快照，见 INSTALL.md 卸载注意事项）。

### 8.6 授权成功但音量键无效

设置 → 无障碍 → 关闭再打开「静音者 · 音量键拦截」；重启 App；HyperOS/MIUI 允许自启动、后台弹出界面。

---

## 9. 验证记录（本机实测：语法校验 + mock adb 冒烟测试）

校验时间：2026-12-05。
环境：Windows 主机；Windows PowerShell 5.1.26100.9711（本机未安装 PowerShell 7 / pwsh，故用 5.1 实测；脚本按 5.1 保守语法编写，兼容 5.1/7）；GNU bash 5.3.15（x86_64-pc-cygwin）；adb 1.0.41。
本机当前无真机连接，因此**未执行任何 adb 写操作**；无线/USB 流程用 scripts/tests 下的 mock adb 验证。

### 9.1 静态语法校验

PowerShell（Parser.ParseFile，0 error）：

    powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -Command '$errs=$null; $tokens=$null; [void][System.Management.Automation.Language.Parser]::ParseFile("SoundKiller/scripts/provision-adb.ps1", [ref]$tokens, [ref]$errs); if ($errs.Count -eq 0) { Write-Output "SYNTAX OK" } else { $errs | ForEach-Object { Write-Output ("ERR: " + $_.ToString()) }; exit 1 }'

结果：SYNTAX OK，PS_PARSE_EXIT=0。

bash（bash -n，0 error）：

    bash -n SoundKiller/scripts/provision-adb.sh
    bash -n SoundKiller/scripts/tests/mock-adb.sh

结果：两条命令均无输出，BASH_N_MAIN=0、BASH_N_MOCK=0。

### 9.2 mock adb 冒烟测试

mock adb 说明：scripts/tests/mock-adb.cmd（Windows）与 scripts/tests/mock-adb.sh（macOS/Linux）只回显固定输出，不连接设备、不执行任何 adb 写操作。场景由环境变量 MOCK_ADB_MODE 控制：

| MOCK_ADB_MODE | 模拟行为 |
| --- | --- |
| existing | adb devices 返回 1 台在线设备 MOCKDEVICE（模拟已有 USB/无线设备） |
| wireless | adb devices 初始为空；mdns services 返回配对端口 192.168.1.50:37111 与连接端口 192.168.1.50:37123；pair 成功；connect 成功后 devices 出现该 ip:port |
| connectfail | 同 wireless，但 adb connect 返回 Connection refused（退出码 1） |

测试命令（PowerShell）：

    powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File SoundKiller/scripts/provision-adb.ps1 -AdbPath SoundKiller/scripts/tests/mock-adb.cmd -WaitSeconds 2 -NoLaunch
    powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File SoundKiller/scripts/provision-adb.ps1 -AdbPath SoundKiller/scripts/tests/mock-adb.cmd -WaitSeconds 2 -NoLaunch -PairCode 123456

测试命令（bash）：

    MOCK_ADB_MODE=wireless bash SoundKiller/scripts/provision-adb.sh --adb SoundKiller/scripts/tests/mock-adb.sh --wait 2 --no-launch --pair-code 123456

四个用例（PS 与 bash 各跑一遍，输入均以 </dev/null 模拟非交互）：

| 用例 | 场景 | 期望结果 | PowerShell 实测 | bash 实测 |
| --- | --- | --- | --- | --- |
| A | 已有单设备（existing）直接授权 | 复用它完成 8 步，退出码 0 | 退出码 0，复用 MOCKDEVICE，OK=7 SKIP=1 WARN=0 FAIL=0 | 退出码 0，复用 MOCKDEVICE，OK=7 SKIP=1 WARN=0 FAIL=0 |
| B | mDNS 发现 + pair + connect + 授权（wireless + 配对码 123456） | 配对/连接成功并完成 8 步，退出码 0 | 退出码 0，配对成功，无线设备已连接 192.168.1.50:37123，OK=7 SKIP=1 | 退出码 0，配对成功，无线设备已上线 192.168.1.50:37123，OK=7 SKIP=1 |
| C | 非交互且缺配对码（wireless，无配对码，stdin 重定向） | 明确报错并退出码 5，不卡住 | 退出码 5，提示「缺少配对码。非交互环境（CI/管道）请用 -PairCode <6位配对码> 传入」 | 退出码 5，提示「缺少配对码。非交互环境（CI/管道）请用 --pair-code <6位配对码> 传入」 |
| D | 无线 connect 失败（connectfail + 配对码） | 报错 + 打印无线诊断并退出码 5 | 退出码 5，打印「adb connect ... 失败：Connection refused」及 9 条诊断 | 退出码 5，打印「adb connect ... 失败：Connection refused」及 9 条诊断 |

测试中发现并修复的问题：脚本变量 $wireless 与参数 [switch]$Wireless 大小写不敏感同名，赋值 PSCustomObject 时触发 SwitchParameter 类型转换错误；已把局部变量改名为 $wirelessResult，B/C/D 用例复测通过。

真实授权流程（安装/授权/无障碍写入/白名单/启动）仍需连接真机验证；本次交付环境无设备，故仅完成语法校验与 mock 冒烟测试。
