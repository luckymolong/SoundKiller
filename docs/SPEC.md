# 静音者 SoundKiller · 实现规范（v1.0）

> 目标：在 **已 Root / 有 ADB / 有 Accessibility** 的 Android 设备上，把一切“能发出声音/振动的路径”全部掐死；
> 会发声的应用仍然照常运行（不杀进程、不禁用应用、不拦截启动），只是出不了声、振不了动。

## 1. 设备与工程信息
- 工程目录：`E:/文档/deepseek-harness/default-workspace/SoundKiller`
- 包名 / applicationId：`com.soundkiller`
- minSdk 26 / targetSdk 34 / compileSdk 36 / Java 17（纯 Java，零第三方依赖）
- 构建：Gradle 9.1.0 + AGP 9.0.1 + JDK 17（本机离线可构建，见 README）
- 目标设备：Xiaomi K60（SukiSU / Magisk Root，HyperOS，Android 13~16 通用）

## 2. 组件一览
| 组件 | 类名 | 说明 |
|---|---|---|
| 主界面 | `com.soundkiller.MainActivity` | 状态面板、总开关、模式、一键 Root 部署、授权、诊断、恢复 |
| 静音前台服务 | `com.soundkiller.core.EnforcerService` | 常驻循环：音量归零/静音、铃声静音、勿扰、设置锁、心跳 |
| 按键拦截无障碍 | `com.soundkiller.core.KeyFilterService` | 拦截音量键（VOLUME_UP/DOWN/MUTE），立即重新归零 |
| 快捷开关 | `com.soundkiller.core.EnforcerTile` | 通知栏磁贴一键开关 |
| 开机自启 | `com.soundkiller.core.BootReceiver` | BOOT_COMPLETED / 应用升级后恢复 |
| 核心工具 | `core.Su` `core.RootOps` `core.VolumeGuard` `core.RingerGuard` `core.SettingsGuard` `core.Prefs` `core.Logs` `core.ShizukuBridge` | 见文件注释；ShizukuBridge 提供免电脑 shell 授权 |

Shizuku 路径：以 `dev.rikka.shizuku:api/provider:13.1.5` 接入，Manifest 注册 `ShizukuProvider`；`ShizukuBridge` 通过反射调用 `newProcess` 执行与 ADB 脚本相同的授权命令（shell uid 2000，非 root，不能硬杀震动/HAL/audioserver）。详见 [SHIZUKU.md](SHIZUKU.md)。

## 3. 三档模式
- **标准**（无 Root 也可用）：`AudioManager` 全部音频流归零并 MUTE；铃声静音；勿扰“无中断”；系统触感/触摸音/充电音/DTMF 等设置键清零（有 WRITE_SETTINGS 时）；音量键拦截。
- **严格**（推荐，需 Root）：标准 + 用 root 批量写 system/global 设置 + **震动 HAL / sysfs 硬杀** + root 看门狗守护（App 被杀自动拉起）+ 无障碍/电池白名单自动授权。
- **核弹**（极端，需 Root，默认关）：严格 + `stop audioserver`（音频子系统整体停摆，彻底无声；**正在初始化音频的应用可能抛异常甚至崩溃，需二次确认**）+ 可选关闭蓝牙。

## 4. 必须实现的 root 命令（`RootOps`）
- 授权：`appops set com.soundkiller android:write_settings allow`；`cmd notification allow_dnd com.soundkiller`；`pm grant com.soundkiller android.permission.POST_NOTIFICATIONS`；`cmd deviceidle whitelist +com.soundkiller`；`settings put secure enabled_accessibility_services <pkg>/<cls>` + `settings put secure accessibility_enabled 1`。
- 设置锁：`settings put system|global <key> 0`（vibrate_on / haptic_feedback_enabled / vibrate_when_ringing / sound_effects_enabled / dtmf_tone / touch_sounds_enabled / charging_sounds_enabled / charging_vibration_enabled / lockscreen_sound_effects_enabled / lockscreen_sounds_enabled / low_battery_sound / power_sounds_enabled …）。
- 音量兜底：`settings put system volume_music|volume_ring|volume_alarm|volume_notification|volume_system|volume_voice|volume_dtmf|volume_a11y|volume_assistant|volume_bluetooth_sco 0`。
- 震动：`appops set <pkg> android:vibrate ignore`（框架层）+ `getprop | grep -i vibrat` 找到 `init.svc.*vibrat*` 后 `setprop ctl.stop <svc>`；并把 `/sys/**/*vibrat*` 下 enable/brightness/duration/activate/trigger 等节点 `chmod 0000` + 周期写 0；记录原 mode 以便恢复。
- 核弹：`stop audioserver` / `start audioserver`；`svc bluetooth disable|enable`。
- 看门狗：写入 `/data/local/tmp/soundkiller_watch.sh`，检测心跳文件（App 私有目录 heartbeat，>45s 视为假死）→ `am start-foreground-service`；核弹模式下保持 audioserver 停止；脚本 pid 写入 `.pid`，停止时 `rm .run` + kill；发现应用已卸载则执行 `/data/local/tmp/soundkiller_restore.sh` 兜底恢复后退出。
- 卸载兜底：开启时生成 `/data/local/tmp/soundkiller_restore.sh`（settings 快照回写 + DND + 蓝牙 + appops 振动原 mode + 振动节点权限 + HAL + audioserver + 无障碍移除本应用），供直接卸载时由看门狗自动执行。
- 恢复：全部 settings 回写原值、`start audioserver`、恢复 vibrator HAL / sysfs 权限、`svc bluetooth enable`、删除看门狗、恢复音量与铃声模式/勿扰状态。

## 5. 关键配置（SharedPreferences `sk_prefs`）
enabled / mode / hardVibrate / filterKeys / bootStart / killBt / rootProvisioned / 原始音量快照 / 原始铃声模式 / 原始勿扰过滤器 / 原始设置键快照。

## 6. 交付物
- 源码：`app/src/main/**`
- 构建：`build.ps1` / `build.sh`，产物 `app/build/outputs/apk/**`
- 脚本：`scripts/provision-adb.ps1` / `scripts/provision-adb.sh`（PC 端**无线 ADB 优先**一键授权：mDNS 发现 → adb pair → adb connect → 8 步授权；USB/已连接设备自动复用，Android 10- 走 adb tcpip 兜底）
- 文档：`README.md` `docs/INSTALL.md` `docs/RESEARCH.md` `docs/SPEC.md`