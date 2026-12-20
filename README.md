# 静音者 SoundKiller

> 一个面向 **已 Root / 有 ADB / 有 Accessibility** 的 Android 设备的"声音与震动总闸"：
> 把所有能发出声音、产生震动的路径全部掐死；**会发声的应用照常运行**（不杀进程、不禁用应用、不拦启动），只是它出不了声、振不了动。

- 包名：`com.soundkiller`　版本：1.0.0
- 最低 Android 8.0（minSdk 26），目标 SDK 34，compileSdk 36
- 纯 Java、零第三方依赖；本机已验证可离线构建（Gradle 9.1.0 + AGP 9.0.1 + JDK 17 + Android SDK 36）
- 产物：`app/build/outputs/apk/release/app-release.apk`（release 已签名，可直接侧载）

---

## 1. 它到底"掐死"了什么

| 层 | 手段 | 覆盖范围 | 需要 |
|---|---|---|---|
| ① 音频流总闸 | 所有 `AudioManager` stream 音量归零 + MUTE（通话/系统/铃声/媒体/闹钟/通知/蓝牙SCO/DTMF/TTS/无障碍/助手），200ms 一轮 + `VOLUME_CHANGED` 广播即时纠正。注意：无特权时 `STREAM_ACCESSIBILITY` / `STREAM_VOICE_CALL(index=0)` / `STREAM_ASSISTANT` 会被系统静默忽略，需 root 写 `settings`+核弹兜底 | 应用自己调音量、系统提示音、游戏、TTS、相机快门声等 | 无 |
| ② 铃声/勿扰 | 强制 `RINGER_MODE_SILENT`；有勿扰权限时 `INTERRUPTION_FILTER_NONE` | 来电铃声、通知音、闹钟（音量层已归零）、免打扰 | 勿扰权限（Root 一键 / ADB 自动授权） |
| ③ 系统设置硬锁 | `vibrate_on / haptic_feedback_enabled / vibrate_when_ringing / sound_effects_enabled / dtmf_tone / touch_sounds / charging_sounds / charging_vibration / lockscreen_sounds / low_battery_sound ...` 全部写 0；root 还会写 global 命名空间 | 触感反馈、按键音、充电音、锁屏音、低电量提示等 | WRITE_SETTINGS（App 侧）+ Root（global 侧） |
| ④ 震动硬杀（Root） | ① `appops set <pkg> android:vibrate ignore`（框架层丢弃，覆盖所有已装应用，周期补刷新装应用）② 停止 `init.svc.*vibrat*` 的 vibrator HAL ③ 把 `/sys/**/*vibrat*` 节点 `chmod 0000` 并写 0，原权限记录后恢复 | App 直接调 `Vibrator.vibrate()`、通知震动、按键震动、来电震动 | Root |
| ⑤ audioserver 核弹（Root，可选，默认关） | `stop audioserver`，整个音频子系统停摆 | 一切能出声的路径（含绕过音量的路径）；**正在初始化音频的应用可能抛异常甚至崩溃，需二次确认** | Root + 核弹模式 |
| ⑥ 看门狗（Root） | `/data/local/tmp/soundkiller_watch.sh`：心跳 >45s 或进程消失就 `am start-foreground-service` 拉起；核弹下保持 audioserver 停摆；持续写振动节点 0；App 被卸载后自动退出 | App 被杀 / 被 OEM 清理 / 重启后自动恢复 | Root |
| ⑦ 音量键拦截 | AccessibilityService `flagRequestFilterKeyEvents` 拦截 VOLUME_UP/DOWN/MUTE，按下即归零 | 用户按音量键把声音调回来 | 无障碍（Root 一键 / ADB / 手动开启） |

**应用照常运行**：以上手段都作用在"输出端"（音频流、系统设置、振动 HAL、音频服务），不冻结、不卸载、不拦截任何第三方应用进程；核弹模式停 audioserver 后，个别音频类 App 可能报"音频设备不可用"错误，但进程仍在运行、界面照常使用。

## 2. 三档模式

| 模式 | 需要 | 行为 |
|---|---|---|
| **标准** | 无（有 WRITE_SETTINGS / 勿扰更好） | ①+②+③（App 可见部分）+⑦ |
| **严格**（推荐，Root） | Root | 标准 + ③ global 设置 + ④ 震动硬杀 + ⑥ 看门狗 + 无障碍/电池白名单自动授权 |
| **核弹**（极端，Root） | Root | 严格 + ⑤ 停止 audioserver（可选同时关蓝牙） |

> 无 Root 时选"严格/核弹"会自动降级为标准模式（界面会提示）。

## 3. 目录结构

```
SoundKiller/
├─ app/src/main/
│  ├─ AndroidManifest.xml
│  ├─ java/com/soundkiller/
│  │  ├─ MainActivity.java              # 主界面（状态 / 总开关 / 模式 / 部署 / 诊断 / 恢复）
│  │  └─ core/
│  │     ├─ EnforcerService.java        # 常驻前台守护（200ms 压制 + root 加固调度 + 心跳）
│  │     ├─ KeyFilterService.java       # 无障碍：音量键拦截
│  │     ├─ EnforcerTile.java           # 通知栏磁贴
│  │     ├─ BootReceiver.java           # 开机 / 应用升级自动恢复
│  │     ├─ VolumeGuard.java            # 全音频流归零 + MUTE + 快照/恢复
│  │     ├─ RingerGuard.java            # 铃声静音 + 勿扰
│  │     ├─ SettingsGuard.java          # 系统声音/触感设置键 + 快照/恢复
│  │     ├─ RootOps.java                # 全部 root 命令（授权/设置/震动/audioserver/看门狗/诊断）
│  │     ├─ Recovery.java               # 一键恢复原状
│  │     ├─ VolumeStreams.java / VolumeController.java  # 全音量流定义与调节
│  │     ├─ ShizukuBridge.java       # Shizuku 免电脑授权
│  │     ├─ Su.java / Prefs.java / Logs.java
│  │ └─ res/{values,drawable,xml}
├─ scripts/                             # PC 端 ADB 一键授权脚本（PS1 + Bash）+ 用法
├─ docs/                                # SPEC / INSTALL / RESEARCH
├─ keystore/soundkiller.jks             # release 签名（口令 soundkiller，仅供本项目）
├─ build.ps1 / build.sh                 # 一键构建
└─ gradlew / gradlew.bat                # Gradle Wrapper 9.1.0
```

## 4. 构建

环境：**JDK 17**（不要用 24+）、Android SDK Platform 36 + Build-Tools 36.0.0、Gradle 9.1.0（Wrapper 已带）。

Windows：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

macOS / Linux：

```bash
bash ./build.sh
```

手动：

```bash
./gradlew assembleRelease        # 产物 app/build/outputs/apk/release/app-release.apk
./gradlew assembleDebug          # 调试版
```

> 工程路径含中文时已通过 `android.overridePathCheck=true` 支持；若你移动了工程目录，请把 `local.properties` 里的 `sdk.dir` 改成自己的 Android SDK 路径。
> `gradle.properties` 里固定了本机的 `org.gradle.java.home`；换机器时改成你的 JDK 17 路径（或删掉该行并用 `JAVA_HOME` 指向 JDK 17）。

## 5. 新功能：自定义音量（v1.0.2）

除了全静音，还可以**逐个调节并锁定 Android 所有音频流**（媒体/系统/铃声/闹钟/通知/通话/蓝牙SCO/DTMF/TTS/无障碍/AI助手/小爱同学/隐藏流）。在「自定义音量」卡片打开锁定并拖动滑块即可。详见 [docs/VOLUME.md](docs/VOLUME.md)。

## 5. 安装 + 授权（三种任选其一）

详见 [docs/INSTALL.md](docs/INSTALL.md) 与 [scripts/README.md](scripts/README.md)。

### 5.1 Root（最省事，功能最全）
1. 安装 APK（`adb install -r app-release.apk` 或直接点击安装）。
2. 打开 App → **Root 一键部署**（自动授权 WRITE_SETTINGS / 勿扰 / 无障碍 / 通知 / 电池白名单）。
3. 打开 **总开关**；模式选 **严格**（要彻底静音再选 **核弹**）。

### 5.1.1 Shizuku（免电脑，推荐）

在手机上安装并启动 [Shizuku](https://shizuku.rikka.app/download/)：Android 11+ 用「无线调试启动」（无需电脑），已 Root 设备用「root 启动」。
然后打开本 App 点 **【Shizuku 一键授权（免电脑）】** → 在 Shizuku 弹窗点允许即可完成全部授权（等价 ADB 脚本，详见 [docs/SHIZUKU.md](docs/SHIZUKU.md)）。

> Shizuku 是 shell 权限：标准模式完全够用；**震动硬杀 / 核弹 / 看门狗仍需 Root 一键部署**。

### 5.2 无线 ADB（备选，PC 端）（无 Root 也能拿到关键权限，推荐 Android 11+）

手机与电脑连**同一个 Wi-Fi**，全程不用数据线。

1. 手机：设置 → 开发者选项 → **无线调试** → 打开。
2. **首次连接**：点「使用配对码配对设备」，记下手机显示的 `IP:配对端口` 和 6 位配对码。
3. 电脑（需 platform-tools）：
   ```bash
   adb pair 192.168.1.23:37123 123456     # 换成手机屏幕上的 IP:配对端口 和 配对码
   # 配对成功后，用“无线调试”主界面的 IP:端口 连接（连接端口通常不是配对端口）
   adb connect 192.168.1.23:5555
   adb devices                            # 看到 192.168.1.23:5555  device 即成功
   ```
4. 无线一键授权（**无线优先**：脚本自动做 mDNS 发现 → 配对 → 连接 → 8 步授权；配对码也可交互输入）：

   Windows：
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\provision-adb.ps1 -PairCode 123456
   ```
   macOS/Linux：
   ```bash
   bash scripts/provision-adb.sh --pair-code 123456
   ```

   脚本会逐项执行 `pm grant POST_NOTIFICATIONS`、`appops set … android:write_settings allow`、`cmd notification allow_dnd`、无障碍服务合并写入、`cmd deviceidle whitelist`、拉起 App，并打印每步结果；已连接的单台设备（USB 或无线）会直接复用，多设备用 `-Serial / --serial` 指定。

> Android 10 及以下没有「无线调试」：先 USB 连一次执行 `adb tcpip 5555`，再 `adb connect <手机IP>:5555`，然后加 `--serial <手机IP>:5555` 跑脚本。
> ADB 只能授权"App 自己能做"的部分；**震动硬杀 / audioserver 核弹 / 看门狗仍需 Root**。
> 配对码一次性、只在可信局域网使用；完成后可在手机开发者选项关闭无线调试。

### 5.3 纯手动
App 内 **手动授予必要权限**：写入系统设置 → 勿扰访问 → 无障碍服务 → 电池优化白名单 → 通知权限，然后打开总开关（标准模式）。

## 6. 验证是否真的掐死了

在 App 内点 **系统诊断**，日志区会输出 Root / audioserver 状态 / 振动节点与 HAL / 看门狗 / settings / 无障碍 / appops 等原始结果，可 **复制** 发给开发者排障。人工验证：

1. 播放音乐/视频、按音量键、换铃声：应当始终无声（音量键会被吃，音量停在 0）。
2. 开启"显示触摸操作"后点按/长按：触感反馈应消失（严格/核弹模式）。
3. 让来电/通知/闹钟响：无声无振动。
4. 用系统相机拍照：无快门声。
5. 严格/核弹模式下强杀 App（最近任务划掉）：几秒内看门狗会把守护服务拉回来。
6. 重启手机：开机解锁后应自动恢复静音（严格模式且授予了开机自启）。

## 7. 恢复与卸载（重要）

- App 内点 **恢复所有声音**：先置 restoring 标志、取消自动重启闹钟、等待服务停止，然后恢复音量、铃声模式、勿扰（含 `cmd notification set_dnd` 兜底）、系统声音/触感设置、振动节点权限与 HAL、appops 振动、audioserver、蓝牙，最后移除看门狗并删除兜底脚本。
- **卸载前务必先点"恢复所有声音"**。若已直接卸载：
  - 严格/核弹模式下，root 看门狗发现应用已卸载后会**自动执行** `/data/local/tmp/soundkiller_restore.sh`（settings / DND / 蓝牙 / appops 振动 / 振动节点 / HAL / audioserver / 无障碍清理），约 60s 内完成；也可手动执行：
    ```bash
    adb shell su -c "sh /data/local/tmp/soundkiller_restore.sh"
    ```
  - 若脚本已被清理：按 [docs/INSTALL.md](docs/INSTALL.md) §4 逐项恢复。注意**重启手机只能恢复 sysfs 节点权限，恢复不了 settings 与 appops**。
- 恢复时会自动把本应用从无障碍服务列表里摘掉（不影响其他 App 的无障碍服务）；无 Root 时也可手动在系统设置里关闭。
- 手动清理残留（脚本不存在时）：
  ```bash
  adb shell su -c "pkill -f soundkiller_watch.sh; rm -f /data/local/tmp/soundkiller*"
  adb shell settings put secure enabled_accessibility_services ''
  adb shell settings put secure accessibility_enabled 0
  ```

## 8. 已知限制 / 注意

- **关机/开机动画声音**：系统在 App 启动前就已播放，无法拦截；解锁后守护才生效。
- **通话**：归零 `STREAM_VOICE_CALL` 通常能静音听筒/扬声器，但个别机型通话音频走固定增益通路，需实测；如需彻底可用核弹模式。
- **蓝牙耳机/音箱**：手机侧音量为 0 时通常无声；若设备使用独立音量且不响应绝对音量，可在核弹模式勾选"关闭蓝牙"。
- **OEM 后台清理**（HyperOS/ColorOS 等）：严格/核弹模式下 root 看门狗会自动拉起；也建议在系统电池设置中允许自启动/无限制。
- **Android 14+ 前台服务类型**：使用 `specialUse` 并声明了 subtype；从 BOOT_COMPLETED 启动受限类型不含 specialUse。
- **无障碍被系统关闭**：严格模式下服务会周期性（60s）用 root 重新打开；标准模式需手动开启。
- **"应用照常运行"**：标准/严格模式下所有手段都在输出端，应用不受影响。**核弹模式是例外**：停止 audioserver 后，任何正在创建 AudioTrack 的应用可能抛异常甚至崩溃（AOSP 源码会 `throw UnsupportedOperationException`），请只在需要绝对无声时临时使用；切回严格或恢复即 `start audioserver`。
- **标准/严格压不住的少数通路**：无障碍音量（TalkBack）、通话语音、助手音量在无特权时会被 AudioManager 静默忽略（不报错）；严格模式用 root 写 `volume_a11y/volume_voice/volume_assistant` 设置兜底，仍不彻底时用核弹模式。
- **耗电**：开启"保持唤醒"后守护循环常驻，耗电会略增；关闭后息屏期间靠音量状态保持，但 App 在息屏时改音量可能延迟到亮屏才纠正（严格模式下 root 看门狗仍会写设置兜底）。
- **安全**：本项目会申请 root/无障碍等高权限，请仅在自己的设备上使用；不要安装来源不明的二次打包版本。

## 9. 交付物

- APK：`dist/SoundKiller-v1.0.0-release.apk`（release 签名，可直接装；同目录有 debug 版与 `SHA256SUMS.txt`）
- 源码：`app/src/main/**`
- 构建脚本：`build.ps1` / `build.sh` / Gradle Wrapper
- 一键授权脚本：`scripts/provision-adb.ps1` / `scripts/provision-adb.sh`（**无线 ADB 优先**：mDNS → `adb pair` → `adb connect` → 8 步授权；含 mock 测试 `scripts/tests/`）
- 文档：[docs/SPEC.md](docs/SPEC.md)（实现规范）、[docs/INSTALL.md](docs/INSTALL.md)（安装/恢复）、[docs/VERIFICATION.md](docs/VERIFICATION.md)（构建与验证记录）、[docs/VOLUME.md](docs/VOLUME.md)（自定义音量）、[docs/SHIZUKU.md](docs/SHIZUKU.md)（Shizuku 免电脑授权）、[docs/RESEARCH.md](docs/RESEARCH.md)（技术调研与出处）、[docs/REVIEW.md](docs/REVIEW.md)（独立评审）、[scripts/README.md](scripts/README.md)
- 签名：`keystore/soundkiller.jks`（store/key 口令均为 `soundkiller`，别名 `soundkiller`；仅供本项目调试/侧载，勿用于正式上架）

## 10. 开发与排障

- 应用日志：App 内日志区可复制；`adb logcat -s SoundKiller` 也能看到。
- 看门狗日志：`adb shell su -c "cat /data/local/tmp/soundkiller.log"`
- 状态文件：`/data/local/tmp/soundkiller.vibnodes`（振动节点）、`.vibstate`（原权限）、`.vibsvc`（被停的 HAL）、`.vibapps`（appops 原 mode）、`.nofilter`（用户关闭音量键拦截的标记）、`.pid`、`.run`、`.extreme`、`_restore.sh`（直接卸载时的兜底恢复脚本）
- 重新构建前可 `./gradlew clean`。