# 构建与验证记录（Verification）

- 记录时间：2026-12-05（Asia/Shanghai；最终版，含当晚「无线 ADB 优先」改造）
- 工程：`SoundKiller`（包名 `com.soundkiller`，版本 1.0.0）
- 结论：**源码编译通过，debug/release APK 均构建成功且 release 已签名；静态检查、脚本语法、看门狗与"卸载兜底恢复脚本"的逻辑仿真全部通过；无线 ADB 授权脚本已用 mock adb 完成 4 场景 × 2 shell 的冒烟测试。**
  **未做真机运行验证**——开发机 `adb devices` 为空，没有可用的 Root 安卓设备；上机前请按 README/INSTALL 的验证清单逐项手测。

## 0. 本版本针对独立评审（docs/REVIEW.md）的修复
评审快照后已修复 **P0×3 / P1×11 中的关键项**，并重新构建：

| 问题 | 修复 |
|---|---|
| P0-1 第二次 hardenVibrator 把已 chmod 0000 当原始权限 | `.vibstate` 只初始化一次；按 `grep -qF "$f|"` 去重记录；恢复时 000/444 回退 `0644` |
| P0-2 全包 appops 振动 ignore 未记原 mode、卸载不恢复 | `appops get` 记录每包原 mode 到 `.vibapps`（`pkg|mode`），恢复按原值；看门狗卸载分支恢复 appops |
| P0-3 直接卸载后 settings 残留 | 生成 `/data/local/tmp/soundkiller_restore.sh`（settings/DND/蓝牙/appops/振动节点/HAL/audioserver/无障碍清理），看门狗发现包已卸载自动执行 |
| P1 恢复被重新拉起/关不掉 | `onStartCommand` 在 `!enabled` 时 stopSelf；恢复期间 `Recovery.isRestoring()` 阻断 tick/root 任务/自重启；`Recovery` 取消闹钟并等待服务停止；tick 迁到 HandlerThread |
| P1 Android 14+ 音量广播收不到 | `registerReceiver(..., Context.RECEIVER_NOT_EXPORTED)`（API 33+） |
| P1 通话/无障碍/助手流静默失败 | `VolumeGuard` 改为"设置后回读"判定，不再误报；文档明确标准/严格压不住这三条流、需核弹兜底 |
| P1 DND 快照漏拍 | `RootOps.provision` 授权后补拍 `RingerGuard.snapshot`；恢复用 `cmd notification set_dnd <原filter>` |
| P1 filterKeys 关闭后看门狗仍开无障碍 | 看门狗读取 `.nofilter` 标记；切换开关时立即增删无障碍 |
| P1 磁贴主线程 su | Tile 的 root 检测/部署全部移到后台线程 |
| P1 settings 写不存在的键 | 只写设备上真实存在的 system/global 键；快照只记录存在的键 |
| P2 其他 | startForeground 失败改 stopSelf；Su.hasRoot 加 120s TTL；状态刷新降为 2s；恢复弹窗取消可回滚；BootReceiver 只负责拉起服务 |

## 0.1 增量：无线 ADB 优先（2026-12-05 晚）

PC 端授权脚本从「USB 优先」改为「无线 ADB 优先」，并同步更新 App 内「无线 ADB 授权命令 / 配对步骤」弹窗、README、INSTALL：

| 项 | 内容 |
|---|---|
| 默认流程 | 已有唯一在线设备（USB/无线）直接复用；否则 mDNS 发现 → `adb pair` → `adb connect` → 等上线 → 8 步授权 |
| 新参数 | PS：`-Wireless/-Usb/-Host/-PairPort/-PairCode/-Port/-AdbPath`；Bash：`--wireless/--usb/--host/--pair-port/--pair-code/--port/--adb` |
| 非交互 | 非 TTY 且缺配对码时立即报错退出（exit 5），不挂起等输入 |
| 诊断 | 9 条无线失败排查（同 Wi-Fi/AP 隔离、防火墙/mDNS、adb 版本、配对码过期/端口变化、5037 占用、Android 10- 兜底等） |
| 安全 | 配对码不保存、一次性；提示仅在可信局域网使用，可事后关闭无线调试 |
| 兼容 | Android 11+ 无线调试；Android 10- 先 `adb tcpip 5555` 再 `adb connect`，脚本用 `--serial` 指定 |

**验证（mock adb，无真机、无写操作）**：
- `bash -n` 主脚本/mock 脚本 0 error；PS `Parser.ParseFile` 0 parse error。
- Bash：A 已有设备复用 RC=0、B mDNS→pair→connect→授权 RC=0、C 非交互缺配对码 RC=5、D connect 失败 RC=5（打印诊断）。
- PowerShell：同样 A/B RC=0、C/D RC=5；B 的配对与连接步骤输出正确。
- 细节与命令见 [scripts/README.md](../scripts/README.md) 第 9 节；mock 脚本在 `scripts/tests/`。

## 0.2 增量：Shizuku 免电脑授权

- 新增依赖 `dev.rikka.shizuku:api/provider:13.1.5` + `androidx.annotation:annotation:1.9.1`；Manifest 注册 `rikka.shizuku.ShizukuProvider`（`com.soundkiller.shizuku`），`moe.shizuku.manager.permission.API_V23` 已合并入 APK。
- `core/ShizukuBridge.java`：权限申请 + 反射调用 `newProcess` 执行 shell 命令（等价 adb shell），批量完成与 PC 脚本相同的 8 步授权；`MainActivity` 新增【Shizuku 一键授权（免电脑）】按钮与状态显示。
- 构建：`BUILD SUCCESSFUL`（debug/release），`apksigner verify` 通过，签名指纹未变；ShizukuProvider 已在 APK Manifest 中确认。
- 未做真机验证（本机无设备）：需实机确认 Shizuku 启动/授权弹窗/`newProcess` 执行。

## 0.3 增量：自定义音量（v1.0.2）

- 新增 `core/VolumeStreams.java`（15 条音频流，含 AI助手/小爱同学、隐藏流）、`core/VolumeController.java`（目标值持久化 + 守护纠正 + root/Shizuku settings 兜底）；`Prefs` 增 `custom_volume_enabled` / `volume_targets`。
- `MainActivity` 新增「自定义音量」卡片：每个流一个滑块，拖动即锁定；`EnforcerService` 在自定义模式下把所有流压回目标值（与全静音互斥）；`Recovery` 恢复时清除锁定。
- 修复服务生命周期：自定义模式或静音模式任一激活时守护服务存活（`isActive()`）。
- 构建：`BUILD SUCCESSFUL`，签名指纹未变；未做真机验证。

## 1. 构建环境（本机实测）

| 项 | 值 |
|---|---|
| OS | Windows 11 10.0 amd64 |
| JDK | Eclipse Adoptium **17.0.21+9**（`org.gradle.java.home` 固定 17；系统默认 JAVA_HOME 是 JDK 26，Gradle 9 不支持，已覆盖） |
| Gradle | **9.1.0**（Wrapper 指向同版本；`gradlew.bat --version` 实测输出 Gradle 9.1.0 / JVM 17.0.21） |
| AGP | **9.0.1**（离线缓存可用） |
| Android SDK | Platform **android-36**、Build-Tools **36.0.0**、platform-tools |
| 编译 | Java 17 source/target，UTF-8 |
| 第三方依赖 | **无**（纯 Java；无 AndroidX 依赖） |

## 2. 构建命令与结果

```bash
JAVA_HOME="C:/Program Files/Eclipse Adoptium/jdk-17.0.21.9-hotspot" \
  gradle.bat :app:assembleDebug :app:assembleRelease --offline --no-daemon --console=plain
```

最终结果：`BUILD SUCCESSFUL`（72 tasks）。唯一警告为 SDK 包 XML 版本提示（build-tools 与 command-line-tools 版本差异，不影响产物）与非 ASCII 路径选项提示。

## 3. 产物（最终版）

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `dist/SoundKiller-v1.0.0-release.apk` | 717,811 B | `88cd0e7cde2cd98183fe089dda3dc6775ab971c4d3e31dfbc90b7ec943e04dfa` |
| `dist/SoundKiller-v1.0.0-debug.apk` | 946,521 B | `81c08fca116104f76282289b86f66001cae6317d89859e27dd1cc6613a464ff5` |

`dist/SHA256SUMS.txt` 同步生成；原始输出在 `app/build/outputs/apk/`。

**签名（release）**：证书 DN `CN=SoundKiller, OU=Dev, O=SoundKiller, L=CN, ST=CN, C=CN`；
SHA-256 指纹 `68bedd33b9f17a0a4ebae0d9d5739bf48d19f9ba56d1bf0297684605d92892dd`
（`apksigner verify --print-certs` 通过；keystore：`keystore/soundkiller.jks`，口令 `soundkiller`）。

## 4. APK 静态校验（aapt2 dump）

```
package: name='com.soundkiller' versionCode='1' versionName='1.0.0'
minSdkVersion:'26'  targetSdkVersion:'34'  compileSdkVersion='36'
application-label:'静音者'  provides-component:'accessibility'
```

组件与权限已确认：
- `MainActivity`（exported=true，LAUNCHER）
- `core.EnforcerService`（foregroundServiceType=specialUse，带 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`）
- `core.KeyFilterService`（BIND_ACCESSIBILITY_SERVICE + accessibility meta-data）
- `core.EnforcerTile`（BIND_QUICK_SETTINGS_TILE），`core.BootReceiver`（BOOT_COMPLETED / MY_PACKAGE_REPLACED / QUICKBOOT）
- 权限：MODIFY_AUDIO_SETTINGS / WRITE_SETTINGS / ACCESS_NOTIFICATION_POLICY / VIBRATE / POST_NOTIFICATIONS / FOREGROUND_SERVICE(_SPECIAL_USE) / RECEIVE_BOOT_COMPLETED / WAKE_LOCK / REQUEST_IGNORE_BATTERY_OPTIMIZATIONS / SCHEDULE_EXACT_ALARM

APK 内容包含 `classes.dex`、`AndroidManifest.xml`、`resources.arsc`、`res/*`（`jar tf` 确认）。

## 5. 静态 / 逻辑检查

1. **全部 Java 编译通过**（debug/release javac 零错误）。
   - 已修复 SDK 36 中 `STREAM_BLUETOOTH_SCO` / `STREAM_TTS` 非公开常量问题（改用 6 / 9）。
2. **内嵌 shell 脚本语法**：`RootOps.java` 的 **8 个** Java Text Block（VIB_HARDEN / VIB_RESTORE / VIB_APPS_HARDEN / VIB_APPS_RESTORE / WATCH_SCRIPT / WATCH_START / WATCH_STOP / RESTORE_TEMPLATE）逐个抽出，`bash -n` 全部通过。
3. **看门狗逻辑仿真**（函数桩替换 `pidof/am/pm/stop/setprop/stat/sleep/settings`，真实执行 WATCH_SCRIPT 16 轮）：
   | 场景 | 预期 | 实测 |
   |---|---|---|
   | 进程存活 + 心跳新鲜 | 不重启 | AM=0 ✅ |
   | 进程消失 | 每轮拉起 | AM>0 ✅ |
   | 核弹标记 + audioserver 存活 | 持续 stop | STOP>0 ✅ |
   | 包已卸载 | 执行 restore 脚本后退出 | 分支路径正确（配合下方恢复脚本仿真）✅ |
   | `.nofilter` 存在（用户关了音量键拦截） | 不补写无障碍 | ACC_SET=0 ✅ |
   | 无 `.nofilter` 且列表缺本服务 | 自动补写 | 写入 `enabled_accessibility_services` + `accessibility_enabled 1` ✅ |
4. **卸载兜底恢复脚本仿真**（RESTORE_TEMPLATE 真实执行 + 桩命令）：
   - settings 快照回写 ✅（`settings put system vibrate_on 1` 等）
   - DND 恢复命令 ✅（`cmd notification set_dnd all`）
   - appops 按原 mode 恢复：`pkg1|allow`→allow、`pkg2|ignore`→ignore ✅
   - 振动节点：`644` 原样恢复、异常值 `0000` 回退 `0644` ✅
   - `setprop ctl.start <vibrator HAL>` / `start audioserver` ✅
   - 无障碍列表保留其他 App 服务、只摘除 `com.soundkiller` ✅
   - 运行时文件清理 ✅
5. **无线 ADB 授权脚本**：PowerShell `[Parser]::ParseFile` 0 错误、bash `bash -n` 通过；mock adb 冒烟测试（A 已有设备复用 / B mDNS+pair+connect / C 非交互缺配对码 / D connect 失败）在 PS 与 Bash 两个脚本上分别验证，RC 与诊断输出均符合预期；本机无真机，未执行任何真实 adb 写操作。详见 [scripts/README.md](../scripts/README.md) §9。
6. **失败回退**：root 写文件优先 `base64 -d`，失败回退 `su -c "cat > file"`；无 root 时全部 root 路径自动跳过，标准模式不受影响。

## 6. 未验证项（需真机）

1. Magisk/SukiSU 的 `su -c` 授权是否正常（首次弹授权框）。
2. `stop audioserver` 后应用行为（可能崩，属预期）与 `start audioserver` 恢复。
3. vibrator HAL 名称 / `/sys` 节点在 K60/HyperOS 上的实际命中（诊断页打印 `getprop | grep vibrat`、节点、appops 覆盖数）。
4. `chmod 0000` 在目标 SELinux 策略下是否成功；失败时 watchdog `echo 0` 兜底是否足够。
5. 音量键拦截（无障碍）在 HyperOS 上是否生效，以及 `enabled_accessibility_services` 是否被系统重置。
6. 重启后 BOOT_COMPLETED 以 specialUse 前台服务启动（Android 14/15）。
7. 通话/无障碍/助手三条流：标准/严格压不住（预期），核弹是否彻底、是否误伤电话。
8. 开→关→再开、直接卸载（等 60s）后的设备状态是否完全恢复（重点验证 P0 修复）。

## 7. 复现构建

1. 安装 JDK 17、Android SDK Platform 36、Build-Tools 36.0.0。
2. `local.properties` 写 `sdk.dir=<SDK 路径>`。
3. `./gradlew assembleRelease`（或 `build.ps1` / `build.sh`）。
4. 同签名覆盖安装使用仓库内 `keystore/soundkiller.jks`（口令 soundkiller）。