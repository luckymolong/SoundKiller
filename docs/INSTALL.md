# 静音者 SoundKiller · 安装与授权指南（初稿）

> 适用：Android 8.0+（minSdk 26 / targetSdk 34），目标机型 Xiaomi K60（SukiSU/Magisk Root，HyperOS，Android 13~16）。
> 三档模式（标准 / 严格 / 核弹）、组件与 root 命令的完整定义见 [SPEC.md](SPEC.md)；PC 端脚本细节见 [../scripts/README.md](../scripts/README.md)。

本文覆盖：安装 APK → 三种授权方式（Root / ADB / 纯手动）→ 如何验证生效 → 如何完全恢复 → 卸载前注意事项与清理命令。

---

## 1. 安装 APK

### 1.1 构建产物

在项目根目录（SoundKiller）执行：

    ./gradlew assembleRelease

产物路径：

    app/build/outputs/apk/release/app-release.apk

调试包为 app/build/outputs/apk/debug/app-debug.apk。release 使用工程内 keystore/soundkiller.jks 签名，直接安装即可。

### 1.2 安装方式

方式 A：手机文件管理器点击 APK 安装（需允许「安装未知应用」）。

方式 B：adb 安装：

    adb install -r -g app/build/outputs/apk/release/app-release.apk

参数 -r 允许覆盖安装，-g 安装时直接授予运行时权限（含通知权限），省一步手动授权。

方式 C：先装 APK 再跑授权脚本（脚本可带 -ApkPath / --apk 自动安装）。

安装后桌面出现「静音者」图标。首次打开建议先阅读 App 内状态面板，确认包名显示为 com.soundkiller。

---

## 2. 三种授权方式

「授权」指让 App 获得以下系统能力（按模式不同，所需项不同）：

| 权限 / 能力 | 用途 | 标准 | 严格 | 核弹 |
| --- | --- | --- | --- | --- |
| 无障碍服务（音量键拦截） | 拦截 VOLUME_UP/DOWN/MUTE，立即重新归零 | 需要 | 需要 | 需要 |
| 修改系统设置（WRITE_SETTINGS） | 清零系统触感/触摸音/充电音等设置键 | 需要 | 需要 | 需要 |
| 勿扰访问（ACCESS_NOTIFICATION_POLICY） | 勿扰切「无中断」，铃声静音 | 需要 | 需要 | 需要 |
| 通知权限 POST_NOTIFICATIONS | 前台服务常驻通知 | Android 13+ | Android 13+ | Android 13+ |
| 电池优化白名单 | 防止后台被杀 | 建议 | 需要 | 需要 |
| Root（su） | 系统设置批量锁定、震动 HAL/sysfs 硬杀、看门狗、audioserver 停摆 | 不需要 | 需要 | 需要 |

### 2.1 Root 授权（推荐；严格 / 核弹模式的完整形态）

适用：已 Root 的 K60 / HyperOS 设备，需要「彻底无声 + 无振动」以及开机自恢复、看门狗守护。

步骤：

1. 确认 Root 管理器（SukiSU / Magisk）工作正常。
2. 打开「静音者」，App 请求 Root 时允许（Root 管理器弹窗中勾选「记住选择」）。
3. 在 App 内选择模式：严格（推荐）或核弹（极端）。
4. 点「一键 Root 部署」。App 会依次完成 SPEC 第 4 节所列操作，包括：
    - 授权：appops write_settings allow、cmd notification allow_dnd、pm grant POST_NOTIFICATIONS、电池白名单；
    - 无障碍：合并写入 enabled_accessibility_services 并开启 accessibility_enabled；
    - 设置锁：把 vibrate_on、haptic_feedback_enabled、sound_effects_enabled、dtmf_tone、touch_sounds_enabled、charging_sounds_enabled、lockscreen_sound_effects_enabled 等 system/global 键清零；
    - 音量兜底：把 volume_music、volume_ring、volume_alarm、volume_notification、volume_system 等置 0；
    - 震动硬杀：stop 振动 HAL 服务（getprop 中 init.svc.*vibrat*），并把 /sys 下 vibrat 节点的 enable/brightness/duration 等改为只读后周期写 0；
    - 看门狗：写入 /data/local/tmp/soundkiller_watch.sh，心跳超时 45 秒自动拉起前台服务；
    - 核弹模式额外 stop audioserver（必要时关蓝牙）。
5. 部署完成后回到主界面打开总开关，观察状态面板全部为正常。

注意：Root 部署会改写系统设置与震动节点权限，属于「有副作用」的操作；App 内会记录原始值用于恢复，因此**不要跳过 App 的恢复流程直接卸载**（见第 4、5 节）。

若不想用 App 的一键部署，也可用 adb + su 手动执行同等授权（与 2.2 节的命令相同，只在前面加 su -c）：

    adb shell su -c "appops set com.soundkiller android:write_settings allow"
    adb shell su -c "cmd notification allow_dnd com.soundkiller"
    adb shell su -c "pm grant com.soundkiller android.permission.POST_NOTIFICATIONS"
    adb shell su -c "settings put secure enabled_accessibility_services com.soundkiller/com.soundkiller.core.KeyFilterService"
    adb shell su -c "settings put secure accessibility_enabled 1"
    adb shell su -c "cmd deviceidle whitelist +com.soundkiller"

手动方式不会写震动节点、也不会装看门狗，严格/核弹模式的完整效果仍需 App 一键部署。

### 2.1.1 Shizuku 授权（免电脑，推荐）

适用：不想用电脑，手机装了 Shizuku（Android 11+ 用无线调试启动，已 Root 用 root 启动）。

1. 安装 [Shizuku](https://shizuku.rikka.app/download/)。
2. 启动 Shizuku：设置 → 开发者选项 → 无线调试 → 在 Shizuku 内「通过无线调试启动」；已 Root 设备也可「通过 root 启动」。
3. 打开静音者，状态面板确认「Shizuku：✅ 已授权（uid=2000）」。
4. 点【Shizuku 一键授权（免电脑）】；如弹授权请求，在 Shizuku 里允许，App 会自动执行全部授权命令。
5. 授权完成后在 App 内打开总开关即可（标准模式）。

> Shizuku 只有 shell 权限：震动 HAL 硬杀 / 看门狗 / audioserver 核弹仍需 Root 一键部署（见 2.1）。
> 完整说明：[docs/SHIZUKU.md](SHIZUKU.md)。

### 2.2 无线 ADB 授权（PC 端一键，无 Root 也可用；Android 11+ 推荐）

适用：手机与 PC 连同一个 Wi-Fi，不想插线。只完成授权，不做 Root 才有的硬杀。

#### 2.2.1 手机端准备

1. 设置 → 关于手机 → 连点「版本号」开启开发者选项。
2. 设置 → 系统 → 开发者选项 → 打开 **无线调试**（Wireless debugging，Android 11+）。
3. 首次连接：点「使用配对码配对设备」，屏幕会显示：
   - `IP 地址和配对端口`（如 `192.168.1.23:37123`）
   - 6 位配对码（如 `123456`，一次性）
4. 保持该页面或回到「无线调试」主页面，记下主页显示的 `IP 地址和端口`（如 `192.168.1.23:5555`，**连接端口通常与配对端口不同**）。

> 手机与 PC 必须在同一局域网；若路由器开启 AP 隔离/访客网络，无线 ADB 会连不上。

#### 2.2.2 PC 端配对与连接

    adb pair 192.168.1.23:37123 123456
    adb connect 192.168.1.23:5555
    adb devices          # 应出现 192.168.1.23:5555  device

若已连接过、手机重启或换了网络，只需重新 `adb connect`；配对只需一次（清除配对/换设备时重新配对）。
可用 `adb mdns services` 自动发现 `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`（脚本内部会尝试）。

#### 2.2.3 一键授权（无线优先）

    # Windows
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/provision-adb.ps1 -PairCode 123456
    # macOS/Linux
    bash scripts/provision-adb.sh --pair-code 123456

- 脚本流程：mDNS 发现（或提示输入 IP/端口 + 配对码）→ `adb pair` → `adb connect` → 等待设备上线 → 执行 8 步授权。
- 若已有唯一在线设备（USB 或无线），默认直接复用，不再配对；多设备用 `-Serial / --serial`。
- 未安装 App 时可加 `-ApkPath / --apk` 自动安装；非交互场景必须传 `--pair-code`（脚本不会卡住等输入）。
- 失败会自动打印诊断（同 Wi-Fi/AP 隔离、防火墙拦 mDNS、配对码过期、端口变化等）。

#### 2.2.4 Android 10 及以下（无「无线调试」）

先 USB 连一次，把 adbd 切到 TCP 模式，再拔线：

    adb usb
    adb tcpip 5555
    adb connect <手机IP>:5555

之后同样跑脚本并加 `--serial <手机IP>:5555`（需与手机同一 Wi-Fi）。

#### 2.2.5 等价手动命令（无脚本时逐条执行）

先 `set SERIAL=192.168.1.23:5555`（macOS/Linux：`export SERIAL=192.168.1.23:5555`），然后：

    adb -s %SERIAL% shell pm path com.soundkiller
    adb -s %SERIAL% shell pm grant com.soundkiller android.permission.POST_NOTIFICATIONS
    adb -s %SERIAL% shell appops set com.soundkiller android:write_settings allow
    adb -s %SERIAL% shell cmd notification allow_dnd com.soundkiller
    adb -s %SERIAL% shell settings get secure enabled_accessibility_services
    adb -s %SERIAL% shell settings put secure enabled_accessibility_services <现有值>:com.soundkiller/com.soundkiller.core.KeyFilterService
    adb -s %SERIAL% shell settings put secure accessibility_enabled 1
    adb -s %SERIAL% shell cmd deviceidle whitelist +com.soundkiller
    adb -s %SERIAL% shell am start -n com.soundkiller/.MainActivity

其中 enabled_accessibility_services 一行务必「先读后合并」：把 <现有值> 替换为读取结果（若输出为 null 则直接写目标服务），不要覆盖其他 App 的无障碍配置。脚本已内置该合并逻辑。

安全提示：配对码是一次性凭证；不要在公共 Wi-Fi 上开启无线调试；授权完成后可在开发者选项关闭「无线调试」，需要时再打开。

### 2.3 纯手动授权（无 Root、无 PC；标准模式）

适用：临时借用设备，只想让媒体/铃声静音，不接受 PC 操作。

逐项打开（路径因 ROM 略有差异，以下以 HyperOS 为例）：

1. 设置 → 无障碍 → 「静音者 · 音量键拦截」→ 开启并确认。
2. 设置 → 应用 → 静音者 → 特殊权限 → 修改系统设置 → 允许。
3. 设置 → 通知 → 勿扰访问（或「通知使用权」）→ 允许「静音者」。
4. 设置 → 应用 → 静音者 → 通知 → 允许通知（Android 13+ 必须）。
5. 设置 → 应用 → 静音者 → 电池 → 无限制 / 允许后台运行；HyperOS 另需允许「自启动」。
6. 回到 App 打开总开关。

局限：标准模式靠 AudioManager 归零 + 设置键清零 + 音量键拦截，**无法**停止振动 HAL、无法停 audioserver、无看门狗与开机自恢复；部分应用（尤其是绕过 AudioManager 直接走底层通道的）仍可能发出声音或震动。需要彻底静音请用 Root 严格/核弹模式。

---

## 3. 如何验证是否生效

授权完成后按以下顺序验证。

### 3.1 音量键测试

1. 打开 App，确认总开关为开、前台服务通知存在。
2. 连续按「音量 +」与「音量 -」：音量条不应升高；在无障碍服务生效时按键会被拦截并立即归零。
3. 也可在 App 的「诊断」页面查看音量键拦截状态与最近日志。

预期：音量条不上升或按下后立即回落；状态面板无红色异常项。

### 3.2 播放音乐测试

1. 用任意音乐/视频应用播放一段音频。
2. 打开系统音量面板：媒体音量应为 0；听不到声音；播放进度仍正常前进（App 不被杀、不被拦截启动）。
3. 核弹模式：所有应用均无声；**正在初始化音频的应用可能报错甚至崩溃（进程被杀），属预期副作用**，切回严格或恢复即执行 start audioserver。

预期：有播放动作、无声音输出；退出 App 后请重新确认，避免误判静音时机。

### 3.3 震动测试

1. 让手机收到一条通知或来电（可让另一台手机拨打）。
2. 测试输入法键盘触感、系统触摸音、充电提示音与充电震动。
3. 严格/核弹模式：来电、通知、键盘触感均无振动（振动 HAL / sysfs 已被硬杀）。
4. 标准模式：仅系统触感/触摸音/充电音等设置键被清零；无 Root 时无法阻止部分应用直接调用 Vibrator API 的振动。

### 3.4 勿扰与铃声

- 来电铃声应静音，通知无声；状态栏勿扰图标出现（App 把勿扰切到「无中断」）。
- 若勿扰未生效，检查「勿扰访问」权限是否被系统回收。

### 3.5 开机自恢复（严格/核弹 + Root）

重启手机后，BootReceiver 应自动恢复静音配置，前台服务通知重新出现；若未恢复，检查自启动权限与电池白名单。

### 3.6 App 内诊断

打开 App 点「诊断」，逐项核对：前台服务、无障碍、修改系统设置、勿扰访问、通知、Root、电池白名单。任一项异常按提示补授权后重新诊断。

---

## 4. 如何完全恢复（关闭静音、还原系统状态）

恢复顺序很重要，**必须在卸载 App 之前完成**：

1. 打开「静音者」→ 点「恢复所有声音」（App 会回写原始音量快照、铃声模式、勿扰过滤器、被清零的设置键，并恢复振动 HAL/sysfs 权限、启动 audioserver、恢复蓝牙、删除 root 看门狗）。
2. 等 App 提示恢复完成，再关闭总开关。
3. Root 模式下确认看门狗已停止（App 会删除 /data/local/tmp/soundkiller_watch.sh、.run、.pid）。
4. 确认铃声、媒体音量、振动均已恢复。
5. 之后才可卸载 App 或停止授权。

如果恢复按钮异常，或以 root 方式手工改过系统，请按 4.1~4.4 手动回写。

### 4.1 恢复 audioserver 与蓝牙（核弹模式）

    adb shell su -c "start audioserver"
    adb shell su -c "svc bluetooth enable"

非 root 设备核弹模式不可用；若曾用 adb 触发 stop audioserver 而未恢复，重启手机也可恢复。

### 4.2 执行/清理 root 看门狗残留

严格/核弹模式会在 `/data/local/tmp` 下创建：`soundkiller_watch.sh`（脚本）、`soundkiller.pid`、`soundkiller.run`（开关）、`soundkiller.log`。

**优先执行自动恢复脚本**（App 生成，含 settings/appops/振动/无障碍/audioserver 的完整回写）：

    adb shell su -c "sh /data/local/tmp/soundkiller_restore.sh"

若脚本不存在（被手动清理过），再手工停看门狗：

    adb shell su -c "rm -f /data/local/tmp/soundkiller.run"
    adb shell su -c "pkill -f soundkiller_watch.sh"
    adb shell su -c "rm -f /data/local/tmp/soundkiller.pid /data/local/tmp/soundkiller_watch.sh /data/local/tmp/soundkiller.log"

若不确定是否还有残留：重启手机后 `/data/local/tmp` 下的脚本本身不会自动运行，删除文件即可。

### 4.3 恢复震动节点权限（严格/核弹模式）

App 的恢复按钮会按快照把 /sys 下 vibrat 节点权限改回原值。若已卸载 App 才想起恢复：

    adb shell su -c "getprop | grep -i vibrat"
    adb shell su -c "find /sys -maxdepth 4 -iname '*vibrat*' 2>/dev/null | head -n 50"
    adb shell su -c "chmod 0644 <上面找到的节点>"
    adb shell su -c "setprop ctl.start <init.svc.xxx 振动服务名>"

注意：节点路径与权限因机型/内核而异（本例针对 K60），不确认原值时不要盲目 chmod；优先重启手机 + 使用 App 恢复。

### 4.4 恢复无障碍、appops 与白名单

先关无障碍总开关并清空无障碍服务列表（会同时停用其他 App 的无障碍，请按需操作）：

    adb shell settings put secure enabled_accessibility_services ''
    adb shell settings put secure accessibility_enabled 0

只想移除静音者、保留其他 App 的无障碍：重新读取列表，在列表中去掉 com.soundkiller/com.soundkiller.core.KeyFilterService 后再写回（恢复脚本会自动做这件事；不要写字符串 null）。

恢复 appops 与电池白名单：

    adb shell appops set com.soundkiller android:write_settings default
    adb shell cmd deviceidle whitelist -com.soundkiller

关闭勿扰访问（Android 12+ 支持 disallow_dnd；不支持时在 设置 → 通知 → 勿扰访问 中手动关闭）：

    adb shell cmd notification disallow_dnd com.soundkiller

### 4.5 恢复音量、铃声、勿扰与设置键

App 的「恢复所有声音」会按快照回写：音量、铃声模式、勿扰过滤器（root 下另用 `cmd notification set_dnd` 兜底）、system/global 下被清零的设置键（vibrate_on、haptic_feedback_enabled、vibrate_when_ringing、sound_effects_enabled、dtmf_tone、touch_sounds_enabled、charging_sounds_enabled、lockscreen_sound_effects_enabled、volume_* 等），并恢复 appops 振动与振动节点权限。

如果 App 已卸载：root 看门狗会在 60s 内自动执行 `/data/local/tmp/soundkiller_restore.sh`；也可手动执行。只有该脚本也被删掉时，才需要逐项手工回写（注意：重启手机不会恢复 settings/appops，只恢复 sysfs 节点权限）。

若 App 已卸载、快照丢失，可逐项手动恢复：系统设置里把音量/铃声/振动重新调回，或对已知键执行 settings delete 恢复系统默认值（谨慎，先记录当前值）：

    adb shell settings get system volume_music
    adb shell settings put system volume_music 8

---

## 5. 卸载前注意事项（重要）

**先点「恢复所有声音」，再卸载。** 卸载 App 会清掉应用内保存的原始快照；虽然 root 看门狗在发现包被卸载后会自动执行 `/data/local/tmp/soundkiller_restore.sh` 兜底，但这是最后一道保险，仍建议先手动恢复并确认。

卸载前检查清单：

- [ ] App 内已点「恢复所有声音」，并看到完成提示。
- [ ] 总开关已关闭，前台服务通知消失。
- [ ] 铃声、媒体音量、振动已恢复正常（可拨打自己的号码 / 播放音乐 / 按键测试）。
- [ ] 核弹模式：audioserver 已启动、蓝牙已恢复。
- [ ] Root 用户：看门狗进程与 /data/local/tmp 下脚本已清理。
- [ ] 无障碍列表已移除静音者（或确认系统会随卸载自动清理）。
- [ ] 电池白名单、appops、勿扰访问已回收或确认无害（若不再安装）。
- [ ] 手机已重启过一次，行为正常。

卸载命令：

    adb uninstall com.soundkiller

若已误卸载、出现残留，按 4.1~4.5 清理；其中「无障碍已开启」「振动节点只读」「root 看门狗」三项最容易被忽略，务必逐一确认。

---

## 6. 常见问题（安装与授权）

| 现象 | 原因 / 处理 |
| --- | --- |
| 脚本提示 device unauthorized | 手机上未允许调试授权；解锁后点「允许」，或开发者选项中撤销授权后重连 |
| 脚本提示 offline | 数据线/接口问题；adb kill-server 后重连，优先直连 USB 2.0 口 |
| 多台设备无法自动选择 | 用 -Serial / --serial 指定序列号 |
| 无障碍写入成功但音量键仍有效 | 设置 → 无障碍 → 关闭再打开该服务；重启 App；HyperOS 允许自启动/后台弹出界面 |
| App 提示无写入设置权限 | 2.1/2.2/2.3 中「修改系统设置」未授权，或 appops 被系统重置；重跑脚本或手动授权 |
| Root 部署失败 | Root 管理器未授权、su 被拒绝、或系统分区只读；查看 App 内日志与 SPEC 第 4 节命令逐条排查 |
| 核弹模式某些应用报错 | stop audioserver 属预期副作用；退出核弹模式执行恢复即可 |
| 无法开机自恢复 | 自启动/电池白名单未允许；HyperOS 需在应用信息中允许「自启动」 |

PC 端脚本的详细参数、退出码与逐条失败处理见 [../scripts/README.md](../scripts/README.md)。

---

## 7. 风险与边界

- 本工具的目标是「让会发声的应用继续运行但出不了声、振不了动」，不杀进程、不禁用应用。
- 核弹模式 stop audioserver 会让整个音频子系统停摆，属于可逆的高风险操作；恢复命令：app 内恢复或 adb shell su -c "start audioserver"。
- 严格/核弹模式改写系统设置与 /sys 节点权限，务必保留 App 的恢复快照，或按第 5 节清单手动回写。
- 标准模式（无 Root）能力有限：无法硬杀振动 HAL，无法阻止部分绕过 AudioManager 的应用发声。
- 请只在自有设备上使用；Root 操作有变砖风险，操作前建议备份。