# 静音者 SoundKiller · 技术调研报告（RESEARCH.md）

> 调研时间：2026-12-05 ｜ 目标设备：Xiaomi K60 / HyperOS / Android 13–16 / SukiSU-Magisk Root
> 方法：AOSP 源码原文（android.googlesource.com）、官方 API 文档、开源实现（GitHub/Codeberg）、社区帖（XDA / StackOverflow）
> 说明：本文件只做资料核实，未在真机执行任何命令；凡「待设备实测」条目必须先在 K60 上验证。

## 0. 置信度分级

| 标记 | 含义 |
|---|---|
| **【已核实】** | 已读到 AOSP 源码原文或官方文档原文，行为可在源码中直接对应 |
| **【已核实·机制】** | 机制由源码证实，但端到端效果（厂商 ROM 是否生效）仍需实测 |
| **【待设备实测】** | 只有社区来源或源码推断，必须在 K60 上跑一遍确认 |
| **【未核实】** | 本次没有可信来源，不要写进实现假设 |

---

## 1. 让所有应用无声、而应用不被杀

### 1.1 AudioManager 全 STREAM 归零 + ADJUST_MUTE 够不够？——不够，只能作第一层

**结论：`setStreamVolume(stream, 0, 0)` + `adjustStreamVolume(stream, ADJUST_MUTE, 0)` 是「软静音」，能显著降低音量，但覆盖不了全部发声路径，也拦不住应用/系统自己把音量调回来，必须由常驻服务周期性重复（SPEC 的 EnforcerService 思路正确）。**

已核实的关键源码行为（`services/core/java/com/android/server/audio/AudioService.java`、`media/java/android/media/AudioManager.java`）：

1. **`setStreamVolume` 对普通应用的拦截点是「静默 return」，不是抛异常**（`setStreamVolumeWithAttributionInt`）：
   - `STREAM_ACCESSIBILITY`：没有 `CHANGE_ACCESSIBILITY_VOLUME`（signature|privileged）→ 直接 return，**静默失败**；
   - `STREAM_VOICE_CALL` 且 `index == 0`：没有 `MODIFY_PHONE_STATE` → 直接 return，**静默失败**（BT SCO 经 `replaceBtScoStreamWithVoiceCall()` 归入 VOICE_CALL，同样受限）；
   - `STREAM_ASSISTANT`：没有 `MODIFY_AUDIO_ROUTING` → 直接 return。
   源码原文：`"Trying to call setStreamVolume() for STREAM_VOICE_CALL and index 0 without MODIFY_PHONE_STATE"`、`"Trying to call setStreamVolume() for a11y without CHANGE_ACCESSIBILITY_VOLUME"`。
2. **公开 javadoc 对 `setStreamVolume` 的异常约定只有一条**：「若音量变化会**切换勿扰状态**且调用方无通知策略权限 → 抛 `SecurityException`」。而 `setStreamVolume` 走 `onSetStreamVolume(...)`，其中改铃声模式用的是 `setRingerMode(..., external=false)`，**不经过 `setRingerModeExternal` 的 DND 检查**。因此 `setStreamVolume(STREAM_RING, 0, 0)` 在无 DND 权限时也不抛异常（【已核实·源码推断】，端到端待实测）。
3. **`adjustStreamVolume(stream, ADJUST_MUTE, 0)`** 才能把流真正置 mute（`ADJUST_MUTE = -100`；mute 与 index 独立、mute 请求可累加、**请求进程死亡会自动 unmute** → 必须常驻循环）。该路径会检查 appops（`STREAM_VOLUME_OPS[] → OP_AUDIO_*_VOLUME`）和 DND：`wouldToggleZenMode()` 为真且无 policy access → **抛 `SecurityException("Not allowed to change Do Not Disturb state")`**。
4. **`setRingerMode(RINGER_MODE_SILENT)` 需要通知策略权限**：`AudioService.setRingerModeExternal()` 中 `isAndroidNPlus(caller) && wouldToggleZenMode(ringerMode) && !mNm.isNotificationPolicyAccessGrantedForPackage(caller)` → 抛 `SecurityException("Not allowed to change Do Not Disturb state")`。即：**未授权 DND 时调 SILENT 会崩在调用处**。
5. **`setStreamMute()` 已 `@Deprecated`**，源码内部转成 `adjustStreamVolume(ADJUST_MUTE)`，不要再用。
6. **免 DND 的铃声静音旁路**：`setStreamVolume(STREAM_RING, 0, FLAG_ALLOW_RINGER_MODES)` 会在 `onSetStreamVolume` 里用 `setRingerMode(getNewRingerMode(...), ..., false /*external*/)` 把铃声模式切成 SILENT 且**绕过 DND 检查**（【已核实·源码，待设备实测】）。
7. **Android 17 风险预警**：`AudioService` 已有 `HardeningEnforcer.blockVolumeMethod(METHOD_AUDIO_MANAGER_SET_STREAM_VOLUME / SET_RINGER_MODE)`，音频硬化开启时上述 API 直接 return。K60 目前 13–16 不受影响，升 API 37+ 需实测。

**单靠 AudioManager 不覆盖的路径**：通知声道震动、系统触感（HapticFeedback）、充电提示、指纹/解锁反馈（属 VibratorManager + Settings，见第 2 节）；应用自带音量或自己把流调回；闹钟流在部分版本「直接 0」会被忽略【待设备实测】；固定音量设备（`isVolumeFixed()`）下全部无效。

shell 等价物（第一层软静音 + 铃声）：

    for k in volume_music volume_ring volume_alarm volume_notification volume_system \
             volume_voice volume_a11y volume_assistant volume_bluetooth_sco; do
      settings put system "$k" 0
    done

> **修正 SPEC §4**：音量键清单里的 `volume_accessibility` 在 AOSP 里叫 **`volume_a11y`**（`Settings.System.VOLUME_ACCESSIBILITY = "volume_a11y"`，【已核实】）。`volume_dtmf` 不是 `Settings.System` 常量（DTMF 走 `STREAM_DTMF`）【未核实，先 `settings list system | grep volume` 确认真实键名】。

### 1.2 静音模式与勿扰（DND total silence）

| 手段 | 权限 | 核实状态 |
|---|---|---|
| `NotificationManager.setInterruptionFilter(INTERRUPTION_FILTER_NONE)` | `ACCESS_NOTIFICATION_POLICY`（policy access，非普通权限；`isNotificationPolicyAccessGranted()` 必须为 true） | 【已核实·官方文档】 |
| `cmd notification set_dnd none`（= on），另有 `priority/alarms/all/off` | adb shell / root | 【已核实】AOSP `NotificationShellCmd.USAGE` 原文：`set_dnd [on|none (same as on)|priority|alarms|all|off (same as all)]` |
| `cmd notification allow_dnd <PACKAGE> [user_id]` | 仅 `ROOT_UID` / `SHELL_UID`（源码 `checkShellCommandPermission`） | 【已核实】usage 原文 `allow_dnd PACKAGE [user_id (current user if not specified)]`；配套 `disallow_dnd PACKAGE` |
| root 直接写 `settings put global zen_mode 2`（ZEN_MODE_NO_INTERRUPTIONS） | root | 【待设备实测】取值 0=off,1=priority,2=none,3=alarms；被 NotificationManagerService 条件提供者覆写的情况需实测 |

**Android 15+ 重要变化（【已核实·官方文档】）**：`NotificationManager.setInterruptionFilter()` 文档写明：targetSdk ≥ `VANILLA_ICE_CREAM`(35) 的应用（伴生设备管理等例外除外）**不能再改全局 interruption filter**，调用只会启用/停用本应用的 `AutomaticZenRule`。→ 本项目 targetSdk 34 **当前不受影响**；将来升 35 需改为「自建 ZenRule + root 兜底」。

### 1.3 `stop audioserver` 到底会发生什么（核弹模式风险，SPEC 措辞需改）

【已核实】AOSP `frameworks/av/media/audioserver/audioserver.rc` 原文要点：

    service audioserver /system/bin/audioserver
        class core
        user audioserver
        ...
        onrestart restart vendor.audio-hal
        onrestart restart vendor.audio-hal-aidl
        onrestart restart vendor.audio-effect-hal-aidl
    on property:vts.native_server.on=1
        stop audioserver        # VTS 测试就是用 stop 做静音
    on property:init.svc.audioserver=stopped
        stop vendor.audio-hal ... start vendor.audio-hal ...   # 停服务时同时重启 HAL
    on property:init.svc.audioserver=running
        start vendor.audio-hal ...

- `stop audioserver` 会把服务置为 disabled（init 不会自动重启，除非 `start` 或重启设备）；`setprop ctl.stop audioserver` 等价（ctl.stop 是 SIGKILL，社区记录「像崩溃一样的 SIGKILL」）。→ **恢复只有 `start audioserver` 或 `reboot`**，恢复路径必须写进 App（SPEC 已包含，正确）。
- **应用侧后果**：audioserver 死后 AudioFlinger binder 不可用，新建 AudioTrack 会失败；`AudioTrack` 源码里确有 `throw new UnsupportedOperationException("Cannot create AudioTrack, ...")` 分支，播放中的 app 会收到 `ERROR_DEAD_OBJECT`。**未 catch 的应用会抛异常甚至崩溃/被杀**，MediaPlayer 类通常优雅失败。
- **结论：SPEC「个别音频应用可能报错，但不会被杀」偏乐观**。建议改为：**「核弹模式停止 audioserver 后，任何正在初始化音频的应用可能抛异常甚至崩溃（进程被杀）；本模式默认关闭、需二次确认；恢复立即执行 `start audioserver`」**。
- 探测/操作：

      su -c 'getprop init.svc.audioserver'   # stopped 才算停掉
      su -c 'stop audioserver'
      su -c 'start audioserver'
      su -c 'getprop init.svc.audioserver; pidof audioserver'   # 恢复校验

### 1.4 设置类硬锁：AOSP 键名核实表

【已核实】以下常量存在于 `android.provider.Settings`（AOSP main）：

| SPEC 里的键 | AOSP 实际常量/键 | 结论 |
|---|---|---|
| vibrate_on | `Settings.System.VIBRATE_ON = "vibrate_on"` | ✅ |
| haptic_feedback_enabled | `Settings.System.HAPTIC_FEEDBACK_ENABLED` | ✅ |
| vibrate_when_ringing | `Settings.System.VIBRATE_WHEN_RINGING` | ✅ |
| sound_effects_enabled | `Settings.System.SOUND_EFFECTS_ENABLED` | ✅ |
| dtmf_tone | `Settings.System.DTMF_TONE_WHEN_DIALING = "dtmf_tone"` | ✅ 键名对 |
| charging_sounds_enabled | `Settings.System.CHARGING_SOUNDS_ENABLED` | ✅ |
| charging_vibration_enabled | `Settings.System.CHARGING_VIBRATION_ENABLED` | ✅ |
| lockscreen_sounds_enabled | `Settings.System.LOCKSCREEN_SOUNDS_ENABLED` | ✅ |
| power_sounds_enabled / low_battery_sound | 有同名常量（注意可能在 Global） | ✅ 建议先 `settings get` 确认 namespace |
| touch_sounds_enabled | **AOSP `Settings` 里找不到该常量** | 【未核实】设备可能有键，需实测 |
| lockscreen_sound_effects_enabled | **找不到该常量** | 【未核实】同上 |
| volume_accessibility | 实际是 `VOLUME_ACCESSIBILITY = "volume_a11y"` | ❌ **SPEC 要改** |
| volume_dtmf | **不是 Settings 常量** | 【未核实】先 `settings list system` 看真实键名 |

    for k in vibrate_on haptic_feedback_enabled vibrate_when_ringing sound_effects_enabled \
             dtmf_tone charging_sounds_enabled charging_vibration_enabled lockscreen_sounds_enabled; do
      settings put system "$k" 0
    done
    settings put system power_sounds_enabled 0
    settings put system low_battery_sound 0

> 注意：这些键写入后会触发系统重新注册监听（如 haptic），必须**周期复查**（SettingsGuard 的 snapshot/恢复逻辑正确）。

---

## 2. 振动硬杀

### 2.1 发现 vibrator HAL 服务名

【已核实】AOSP 参考实现 `hardware/interfaces/vibrator/aidl/default/vibrator-default.rc`：

    service vendor.vibrator-default /vendor/bin/hw/android.hardware.vibrator-service.example
        class hal
        user nobody
        group nobody

→ 服务名样例即 **`vendor.vibrator-default`**（不是 `vibrator`）。社区 Magisk 模块 `kveld9/anniVib`（自称 Android 8.1–16 实测）同时停三个：**`vendor.vibrator-legacy`、`vendor.vibrator-1-0`、`vendor.vibrator-default`**。小米/高通机型还可能是 `vendor.qti.vibrator` 之类，**必须设备发现**：

    # 1) init 服务状态发现（SPEC 的写法正确）
    getprop | grep -iE 'init\.svc\..*vibrat|init\.svc\..*haptic'
    # 2) 进程
    ps -A | grep -i vibrat
    # 3) shell 命令
    cmd -l | grep -i vibrat
    # 4) 框架侧
    dumpsys vibrator_manager

**`cmd vibrator` 不存在，只有 `cmd vibrator_manager`**【已核实】：`VibratorManagerService` 实现 `onShellCommand()`（`new VibratorManagerShellCommand(cb.getShellCallbackBinder())`），由 `SystemService.publishBinderService(Context.VIBRATOR_MANAGER_SERVICE, ...)` 注册，而 `VIBRATOR_MANAGER_SERVICE = "vibrator_manager"` → shell 是 `cmd vibrator_manager`。具体子命令**未核实**（源文件路径没取到）→ 真机先 `adb shell cmd vibrator_manager` 看 help。

### 2.2 sysfs 节点与 chmod 可行性

【已核实】AOSP 设备 HAL 里写死的节点（`device/google/marlin/vibrator/service.cpp`）：`/sys/class/timed_output/vibrator/enable`（ENABLE_PATH）、`/sys/class/timed_output/vibrator/voltage_level`（AMPLITUDE_PATH）。
【已核实】`anniVib` 的 `uninstall.sh` 恢复清单 = 它 harden 时 chmod 的清单：

    /sys/devices/virtual/timed_output/vibrator/enable
    /sys/class/timed_output/vibrator/enable
    /sys/class/leds/vibrator/activate
    /sys/class/leds/vibrator/duration

其它常见：`/sys/class/leds/vibrator/{brightness,trigger}`、`/sys/class/timed_output/vibrator/{duration,voltage_level}`、`/sys/devices/platform/.../vibrator/*`；Android 14+ 有些平台走 `haptic`/`aw8697`/`cs35l41` 等驱动目录。

**chmod 0444 够不够？**
- 【已核实·原理】HAL 进程以 `user nobody`（`class hal`）运行，无 `CAP_DAC_OVERRIDE`；去掉所有写位即可阻止 HAL 写 → 0444 在 DAC 层够用。
- 【社区实测】`anniVib` 用的是更彻底的 **`chmod 0000`**（不是 0444），注释「完全阻止硬件被激活」；卸载时恢复 `0644`。→ **建议从 0444 改为 0000**（或 0444 且同时 `echo 0`），原 mode 用 `stat -c %a` 记录（现有逻辑正确）。
- **SELinux**：chmod 是 inode 元数据操作，受 sysfs 标签的 `setattr` 约束；Magisk/KernelSU 的 su 域一般权限较大，但 OEM 可能新增 `sysfs_vibrator` 之类标签导致 `avc: denied { setattr }`。**必须实测**，排查：

      ls -lZ /sys/class/timed_output/vibrator/ /sys/class/leds/vibrator/ 2>/dev/null
      su -c 'chmod 0000 /sys/class/timed_output/vibrator/enable; echo rc=$?; ls -l /sys/class/timed_output/vibrator/enable'
      su -c 'dmesg | grep -i avc | tail -20'

- **chmod 失败时的降级顺序（建议写进 RootOps）**：① `echo 0 > node` → ② `chmod 0000` → ③ `setprop ctl.stop <vibrator-hal-svc>` → ④ **`appops set <pkg> android:vibrate ignore`**（推荐新增）→ ⑤ LSPosed hook → ⑥ 最后才 `setenforce 0`（**不推荐**：全局降级 SELinux，风险高，部分机型还被拒）。

### 2.3 新增推荐手段：`appops … VIBRATE ignore`（框架层，不用 sysfs）

【已核实】`AppOpsManager.OPSTR_VIBRATE = "android:vibrate"`；`appops` shell 命令支持大写 op 名（`AppOpsCommand.strOpToOp()` 先 `strOpToOp` 再回退 `strDebugOpToOp`，后者接受 `VIBRATE`）。
【社区实测】`anniVib` 对所有已安装包执行：

    appops set <pkg> VIBRATE ignore        # 卸载时 appops set <pkg> VIBRATE allow

价值：即使 sysfs/HAL 被 OEM 挡住，`VibratorManagerService.shouldIgnoreVibrationLocked()` 仍会按 appops 丢弃请求，覆盖普通应用与系统 UI 触感（少数 native/AudioEffect 震动可能漏，待实测）。批量：

    su -c 'pm list packages | cut -d: -f2 | while read p; do appops set "$p" android:vibrate ignore 2>/dev/null; done'

> 代价：装/卸应用后新包不在名单，看门狗需周期补刷；每包一次 binder 调用，包多时放后台（anniVib 也这么做）。

### 2.4 方案对比

| 方案 | 原理 | 可靠性 | 恢复 | 结论 |
|---|---|---|---|---|
| `chmod 0000` sysfs | HAL 写不进 | 中高（受 SELinux 标签影响） | chmod 原 mode | **推荐**（0444→0000） |
| `setprop ctl.stop <vibrator hal>` | HAL 停掉，全部振动失败 | 中（服务名因机型而异） | `start <svc>` | **推荐**（现有 `*.vibsvc` 记录正确） |
| `echo 0` 循环 | 反复清零 | 低-中（有写权限才有用） | 停循环 | 兜底（看门狗已做） |
| `appops set pkg VIBRATE ignore` | 框架层丢弃 | 高（不依赖 sysfs） | `appops … allow` | **强烈建议加入** |
| `cmd vibrator_manager` | 官方 shell | 未知（子命令未核实） | 未知 | 【待设备实测】 |
| LSPosed hook `Vibrator.vibrate` | Java 层 no-op | 很高 | 关模块重启 | 最干净但要求 LSPosed，与「零第三方依赖」冲突，仅文档方案 |
| `settings put` 各振动开关 | 系统设置 | 低（app 可直接 vibrate 绕过） | 回写 | 只作软层 |

### 2.5 恢复清单

    while read -r f m; do [ -n "$f" ] && [ -n "$m" ] && chmod "$m" "$f"; done < /data/local/tmp/soundkiller.vibstate
    for s in vendor.vibrator-default vendor.vibrator-1-0 vendor.vibrator-legacy; do start "$s" 2>/dev/null; done
    su -c 'pm list packages | cut -d: -f2 | while read p; do appops set "$p" android:vibrate allow 2>/dev/null; done'
    dumpsys vibrator_manager | head -40

---

## 3. 音量键拦截（无障碍）与「免 UI 开启无障碍」

### 3.1 机制（已核实 AOSP 原文）

- `AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS`（1<<5）javadoc：accessibility service 会「receive the key events **before applications**」；「Services that want to set this flag have to declare this capability in their meta-data by setting the attribute canRequestFilterKeyEvents to true, otherwise this flag will be ignored.」→ **manifest 的 `android:canRequestFilterKeyEvents="true"` 必需**；现有 `res/xml/accessibility_service_config.xml` 已有 `canRequestFilterKeyEvents="true"` + `accessibilityFlags="flagRequestFilterKeyEvents|flagDefault"` ✅ 写法正确。
- `AccessibilityService.onKeyEvent(KeyEvent)` javadoc：observe key events「before they are passed to the rest of the system... before they are passed to the device policy, the input method, or applications」；「@return If true then the event will be consumed and not delivered to applications.」→ **返回 true 即可吞掉 VOLUME_UP/DOWN/MUTE**。
- javadoc 两条约束：事件是**副本**，改它无效（只能过滤）；必须保证 down/up 成对流（只吞 down 不吞 up 会破坏事件流）→ **down 与 up 都要 return true**。
- 实际有效性：开源 `Key Mapper`（keymapperorg/KeyMapper）正靠同一机制重映射音量键【社区证据，待实测】；已知副作用是长按音量键的连续加速变单步（KeyMapper issue #2242），对本项目无影响。

    // KeyFilterService.onKeyEvent 要点
    @Override protected boolean onKeyEvent(KeyEvent e) {
        int c = e.getKeyCode();
        if (c == KeyEvent.KEYCODE_VOLUME_UP || c == KeyEvent.KEYCODE_VOLUME_DOWN
                || c == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return true;   // down 与 up 都吞
        }
        return false;
    }

### 3.2 免 UI 开启无障碍（Android 12–16）

【已核实·机制】`AccessibilityManagerService` 的服务列表**完全从 Secure 设置读取**：`readEnabledAccessibilityServicesLocked()` → `readComponentNamesFromSettingLocked(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, ...)`；值格式是**多个「包名/类全名」用冒号 : 分隔**；配套 `Settings.Secure.ACCESSIBILITY_ENABLED`（int 0/1），AMS 也会回写它（`updateAccessibilityEnabledSettingLocked`）。现有 `RootOps.ensureAccessibility()` 的拆分/合并/保留其它服务逻辑正确。

    # 幂等追加（保留已有服务）
    cur=$(settings get secure enabled_accessibility_services); [ "$cur" = "null" ] && cur=""
    case ":$cur:" in
      *":com.soundkiller/com.soundkiller.core.KeyFilterService:"*) ;;
      *) if [ -z "$cur" ]; then new="com.soundkiller/com.soundkiller.core.KeyFilterService"; else new="$cur:com.soundkiller/com.soundkiller.core.KeyFilterService"; fi
         settings put secure enabled_accessibility_services "$new" ;;
    esac
    settings put secure accessibility_enabled 1
    settings get secure enabled_accessibility_services
    dumpsys accessibility | grep -i -A2 soundkiller

- **Android 13+「受限设置」**只限制**从设置 UI 授权**这条路径（旁加载 app 需手动「允许受限设置」），直接写 Secure 设置通常可绕过【社区多来源 ADB 教程，待实测】。
- **OEM 风险（HyperOS 重点）**：开机/系统更新后可能重置无障碍列表，或 MIUI 省电策略关掉无障碍；→ 看门狗需周期复查 `settings get secure enabled_accessibility_services` 并补写（现有看门狗未含此项，建议加）。
- `cmd -l | grep -i access` 是否有 `cmd accessibility`：本次**未核实**，先别依赖。

---

## 4. Android 14/15：specialUse 与 BOOT_COMPLETED 启动

### 4.1 结论：targetSdk 34 允许从 BOOT_COMPLETED 启动 specialUse FGS

【已核实】AOSP `services/core/java/com/android/server/am/ActiveServices.java`：

    /**
     * Disables foreground service background starts from BOOT_COMPLETED broadcasts for all types
     * except: LOCATION / CONNECTED_DEVICE / REMOTE_MESSAGING / HEALTH /
     *         SYSTEM_EXEMPTED / SPECIAL_USE
     */
    @ChangeId
    @EnabledSince(targetSdkVersion = VERSION_CODES.VANILLA_ICE_CREAM)   // 只对 targetSdk>=35 生效
    public static final long FGS_BOOT_COMPLETED_RESTRICTIONS = 296558535L;

    private boolean shouldAllowBootCompletedStart(ServiceRecord r, int foregroundServiceType) {
        if (Flags.fgsBootCompleted()
                && CompatChanges.isChangeEnabled(FGS_BOOT_COMPLETED_RESTRICTIONS, r.appInfo.uid)
                && fgsStartReasonCode == PowerExemptionManager.REASON_BOOT_COMPLETED) {
            return ((foregroundServiceType & mAm.mConstants.FGS_BOOT_COMPLETED_ALLOWLIST) != 0);
        }
        return true;   // 非 BOOT_COMPLETED 场景
    }

双重保险：① 限制**只对 targetSdk ≥ 35** 生效，本项目 targetSdk 34 → 完全不受限；② 即使升 35，白名单**包含 SPECIAL_USE** → 仍允许。违规时异常文案（源码）：`throw new ForegroundServiceStartNotAllowedException("FGS type " + label + " not allowed to start from BOOT_COMPLETED!")`。

### 4.2 specialUse 的 manifest 硬性要求（【已核实】AOSP `ServiceInfo.java` javadoc 原文）

> 「The use of this foreground service type may be restricted. Additionally, apps must declare a service-level PackageManager.PROPERTY_SPECIAL_USE_FGS_SUBTYPE property in AndroidManifest.xml as a hint of what the exact use case here is.」

    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <service android:name=".core.EnforcerService"
             android:foregroundServiceType="specialUse">
        <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                  android:value="user-initiated global mute (keep device silent)" />
    </service>

→ 三件套：`FOREGROUND_SERVICE_SPECIAL_USE` 权限 + `foregroundServiceType="specialUse"` + **service 级 `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE">`**。该 property 运行时不强制校验（AOSP 只定义常量与文档要求），但被 Play 政策/系统审计使用，**建议照抄**。Android 14（API 34）起 FGS 必须声明类型与权限，否则 `startForeground` 抛 `MissingForegroundServiceTypeException`；Android 14 还需 `POST_NOTIFICATIONS`（缺了 FGS 仍能起，但通知不展示）。

### 4.3 被 OEM 杀的后台对抗

| 手段 | 命令 | 状态 |
|---|---|---|
| Doze 白名单 | `cmd deviceidle whitelist +com.soundkiller` / `dumpsys deviceidle whitelist +com.soundkiller` | 【多来源，待实测】官方 Doze 文档用 dumpsys 形式；开源脚本常两条都试 |
| 后台 appops | `appops set com.soundkiller RUN_IN_BACKGROUND allow` / `RUN_ANY_IN_BACKGROUND allow` | 【待实测】op 名以 `appops get` 回显为准；未知 op 会报错但不影响其它命令 |
| 电池优化白名单 | `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`（需 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`） | 【已核实·SDK 常识】侧载不影响 |
| OEM 自启动 | HyperOS：设置→应用设置→自启动/省电策略（无公开 ADB 接口） | 【待实测】root 看门狗是更可靠兜底 |
| root 看门狗 | `/data/local/tmp` 脚本 + `am start-foreground-service` | 现有实现方向正确，杀不死的一层 |
| FGS 类型 | `specialUse` | 已核实允许 BOOT_COMPLETED 启动 |

---

## 5. ADB/Root 授权命令核实表

| 命令 | 核实状态 | 依据 / 备注 |
|---|---|---|
| `appops set com.soundkiller android:write_settings allow` | **【已核实】** | `AppOpsManager.OPSTR_WRITE_SETTINGS = "android:write_settings"`；独立 `appops` 二进制仍在 `frameworks/base/cmds/appops` |
| `cmd notification allow_dnd com.soundkiller` | **【已核实】** | `NotificationShellCmd.USAGE` 原文 `allow_dnd PACKAGE [user_id]`；仅 ROOT/SHELL |
| `cmd notification set_dnd none` | **【已核实】** | 同上 USAGE 原文 |
| `pm grant com.soundkiller android.permission.POST_NOTIFICATIONS` | **【已核实·SDK 常识】** | API 33+ 运行时权限；manifest 必须声明；失败 stderr 报 not a changeable permission type |
| `cmd deviceidle whitelist +com.soundkiller` | **【待设备实测，多来源】** | 等价 `dumpsys deviceidle whitelist +pkg` |
| `settings put secure enabled_accessibility_services <pkg>/<cls>` + `settings put secure accessibility_enabled 1` | **【已核实·机制】** | AMS 从该 Secure 设置读取；冒号分隔；写需 WRITE_SECURE_SETTINGS（adb shell/root 有） |
| `settings put system volume_music 0` 等 | **【已核实·键名】** | 见 1.4；是 `volume_a11y` 不是 `volume_accessibility` |
| `stop audioserver` / `start audioserver` / `setprop ctl.stop audioserver` | **【已核实】** | audioserver.rc；ctl.stop = SIGKILL |
| `svc bluetooth disable|enable` | **【已核实】** | `/system/bin/svc` 是 shell 脚本：`svc bluetooth disable` → `cmd bluetooth_manager disable`；`svc wifi`→`cmd wifi set-wifi-enabled`，`svc data`→`cmd phone data` |
| `appops set <pkg> VIBRATE ignore` | **【已核实·op 名 + 社区实测】** | `OPSTR_VIBRATE = "android:vibrate"`；`strDebugOpToOp` 接受 `VIBRATE` |

**写法差异与坑**：
- `appops set pkg op mode` 与 `cmd appops set pkg op mode` 等价；建议统一 `cmd appops`（`appops` 二进制在新版本可能被裁）。
- `settings put <system|secure|global> <key> <value>`：**键名写错不报错**，只会安静创建无效键 → 必须 `settings get` 验证或用 `settings list | grep`。
- adb shell(uid shell) 与 root(uid 0) 权限不同：`cmd notification allow_dnd` 都行；写 `/sys` 必须 root。
- 验证要看 `dumpsys`/`settings get` 回显，别只看退出码（很多 shell 命令失败也返回 0）。

---

## 6. 可直接复制的整段脚本

严格模式（授权 + 设置锁 + 震动硬杀）：

    su -c '
    P=com.soundkiller
    appops set $P android:write_settings allow
    cmd notification allow_dnd $P
    pm grant $P android.permission.POST_NOTIFICATIONS
    cmd deviceidle whitelist +$P || dumpsys deviceidle whitelist +$P
    for k in volume_music volume_ring volume_alarm volume_notification volume_system \
             volume_voice volume_a11y volume_assistant volume_bluetooth_sco; do settings put system "$k" 0; done
    for k in vibrate_on haptic_feedback_enabled vibrate_when_ringing sound_effects_enabled \
             dtmf_tone charging_sounds_enabled charging_vibration_enabled lockscreen_sounds_enabled; do
      settings put system "$k" 0; done
    settings put global zen_mode 2
    V=/data/local/tmp/soundkiller
    : > $V.vibstate
    for f in /sys/class/timed_output/vibrator/enable /sys/class/timed_output/vibrator/duration \
             /sys/class/timed_output/vibrator/voltage_level \
             /sys/devices/virtual/timed_output/vibrator/enable \
             /sys/class/leds/vibrator/activate /sys/class/leds/vibrator/duration \
             /sys/class/leds/vibrator/brightness /sys/class/leds/vibrator/trigger; do
      [ -e "$f" ] || continue
      m=$(stat -c %a "$f" 2>/dev/null); [ -n "$m" ] && echo "$f $m" >> $V.vibstate
      chmod 0000 "$f" 2>/dev/null; echo 0 > "$f" 2>/dev/null
    done
    for s in $(getprop | sed -n "s/.*\[init\.svc\.\([^]]*vibrat[^]]*\)\].*/\1/p"); do
      echo "$s" >> $V.vibsvc; setprop ctl.stop "$s"
    done
    pm list packages | cut -d: -f2 | while read p; do appops set "$p" android:vibrate ignore 2>/dev/null; done
    '

核弹模式（有风险，应用可能崩）：

    su -c 'stop audioserver'          # 恢复：su -c 'start audioserver' 或重启

一键恢复：

    su -c '
    V=/data/local/tmp/soundkiller
    [ -f $V.vibstate ] && while read -r f m; do [ -n "$f" ] && [ -n "$m" ] && chmod "$m" "$f" 2>/dev/null; done < $V.vibstate
    for s in vendor.vibrator-default vendor.vibrator-1-0 vendor.vibrator-legacy; do start "$s" 2>/dev/null; done
    start audioserver
    pm list packages | cut -d: -f2 | while read p; do appops set "$p" android:vibrate allow 2>/dev/null; done
    settings put global zen_mode 0
    rm -f $V.vibstate $V.vibsvc
    '

---

## 7. 现有开源项目 / 成熟方案

| 项目 | 类型 | 可借鉴点与坑 |
|---|---|---|
| **kveld9/anniVib**（Codeberg, GPL-3.0） | Magisk/KernelSU/APatch 模块，硬件+HAL+框架三层禁振，自称 Android 8.1–16 | **最接近本项目**：`chmod 0000`（比 0444 彻底）、停 `vendor.vibrator-{default,1-0,legacy}`、`appops … VIBRATE ignore` 全包循环、等 `sys.boot_completed=1` 再 sleep 5 动手、卸载恢复 `0644` 与 `appops allow`。坑：全包循环慢（放后台）；只覆盖它列的节点名 |
| **johnvigl/disable_vibration**（GitHub） | Magisk 模块，指定前台应用时禁用全系统振动；Android 10/13 高通实测 | 「按前台应用决定是否硬杀」状态机可借鉴 |
| **keymapperorg/KeyMapper**（GitHub 开源） | 无障碍按键重映射 | 证明 `FLAG_REQUEST_FILTER_KEY_EVENTS + onKeyEvent` 能拦 VOLUME；issue #2242 记录长按变单步的副作用（本项目无影响） |
| qwIvan gist：service call audio 8 | 绕过 AudioService 的隐藏 AIDL 静音 | **不推荐**：事务码随版本变，Android 10+ 基本不可用 |
| hyperos3-optimization-adb-tool | HyperOS 批量优化脚本 | HyperOS 上 `cmd/dumpsys deviceidle whitelist` fallback 写法 |
| GrapheneOS os-issue-tracker #8333 | audioserver 崩溃牵连蓝牙案例 | 核弹模式风险佐证 |

> 备注：**没有**「一条 shell 命令直接禁用振动」的官方途径（无 `svc vibrator`、无 `cmd vibrator`）；硬杀只能走 sysfs / HAL / appops 三条路。

---

## 8. Skills / MCP 检索结论

### 8.1 会话 Skills
本会话 available-skills 共 11 个：`diagnose-windows-sandbox-acl`、`office`、`office-docx`、`office-pptx`、`office-xlsx`、`openviking-memory`、`openviking-rule-search`、`openviking-skills`、`ov-experience-memory`、`xiaomi-vela-band-app`。
- **没有任何 Android / ADB / 系统 root 相关 skill**。
- 唯一沾「小米」的 `xiaomi-vela-band-app` 是**小米手环快应用（Vela JS）**开发用，与本项目（Android 手机 + Root + accessibility）**无关**。

### 8.2 OpenViking（viking://~/skills）
- 已加载 `openviking-skills` skill，其推荐流程为 `find(query=..., context_type="skill")` 或 `tree(uri="viking://~/skills")`。
- **但本会话 OpenViking MCP 未连接**，实际返回：`ToolCallError: mcp-client(openviking): server is disconnected`；`windows-mcp` 同样 `server is disconnected`。→ **本次无法检索 viking://~/skills**，结论是「未检索到 Android skill（因服务离线，不等于确认不存在）」。
- 建议 OpenViking 恢复后复核：`find(query="android root shell adb accessibility vibrator", context_type="skill")` 与 `tree(uri="viking://~/skills", level_limit=1, include_abstract=true)`。

### 8.3 MCP 服务（可辅助 Android/ADB 调试，本次**不安装**）
本会话**未配置任何 Android/adb 相关 MCP**（已配置的 openviking、windows-mcp 均与 Android 无关且离线）。社区可选项：

| 名称 | 用途 | 安装方式（仅记录，未执行） |
|---|---|---|
| `android-mcp-server`（IngaleChinmay04，Python） | ADB 控制设备：截图、设备/包信息、home/back/power 键、音量增减、飞行模式等 | Python 3.10+ + `uv`；clone 后 `uv run`，在 MCP 客户端（Claude Desktop 等）配 stdio server，需 `adb` 在 PATH |
| `adb-mcp`（npm） | ADB 通用 MCP | `export ADB_PATH=... && npx adb-mcp` |
| `mobile-device-mcp`（srmorete，Android+iOS） | 设备发现、截图、UITree、tap/scroll/type、安装/启动/杀进程、on-device `run_code`（UIAutomator 驱动） | 首次使用自动 bootstrap 设备端 driver；功能最全 |
| `mcp-devices`（npm） | 移动/桌面/浏览器自动化 MCP，Node ≥ 20 | `npx mcp-devices` |

**结论：有可用的 Android/adb MCP 生态**（尤其 `mobile-device-mcp`/`adb-mcp` 适合让 AI 直接跑 adb 验证第 9 节清单），**但本会话没有安装也未配置**；如需接入需用户批准。

---

## 9. 待设备实测清单（K60 / HyperOS / SukiSU）

| # | 待验证 | 操作/命令 | 期望 | 失败对策 |
|---|---|---|---|---|
| 1 | 各流 `setStreamVolume(...,0)` 是否被静默拒绝 | App 内逐流调用后打印 `getStreamVolume(i)` | MUSIC/RING/ALARM/SYSTEM/NOTIF → 0；A11Y/VOICE_CALL(0)/ASSISTANT 可能不变 | root `settings put system volume_*` 兜底 |
| 2 | `setStreamVolume(RING,0,FLAG_ALLOW_RINGER_MODES)` 能否免 DND 切静音 | App 内调用 | 铃声模式变 SILENT 且不抛异常 | 改用 `settings put global zen_mode 2` |
| 3 | 无 DND 权限调 `setRingerMode(SILENT)` | try/catch | 抛 `SecurityException: Not allowed to change Do Not Disturb state` | provision 先 `cmd notification allow_dnd` |
| 4 | 音量键能否被 onKeyEvent 吞 | 开启后按音量键看音量条 | 音量不变 | 检查 `dumpsys accessibility`；HyperOS 省电策略 |
| 5 | vibrator HAL 真实服务名 | `getprop \| grep init.svc \| grep -i vibrat`；`ps -A \| grep -i vibrat` | 记录 1–2 个名字 | 现有动态发现逻辑 ✓ |
| 6 | sysfs 节点与 SELinux | `ls -lZ /sys/class/timed_output/vibrator/`；chmod 0000 的 rc | rc=0 且 `dmesg \| grep avc` 无新 denial | HAL stop + appops VIBRATE 兜底 |
| 7 | chmod 后振动是否真没了 | 来电/通知/输入法触感 | 无振动 | 加 `appops … VIBRATE ignore` |
| 8 | `cmd vibrator_manager` 存在与子命令 | `adb shell cmd vibrator_manager` | 打印 usage | 记录可用子命令 |
| 9 | `stop audioserver` 后谁崩 | 先放音乐/抖音/微信语音再 stop | 记录崩溃 app 清单 | 核弹默认关，README 写风险 |
| 10 | `start audioserver` 能否干净恢复 | stop→start 后播放 | 正常出声 | 不行则提示重启 |
| 11 | specialUse FGS 从 BOOT_COMPLETED 启动 | 重启后 `dumpsys activity services com.soundkiller` | running + 通知在 | 查 manifest 三件套 |
| 12 | 无障碍设置抗重启/更新 | 重启后 `settings get secure enabled_accessibility_services` | 仍含本服务 | 看门狗周期补写 |
| 13 | deviceidle whitelist 两种写法 | 都跑，`dumpsys deviceidle whitelist \| grep soundkiller` | 至少一条生效 | 用生效的那条 |
| 14 | settings 键是否存在 | `settings list system \| grep -E 'volume_\|sound\|vibrat'` | 记录真实键名 | 只写存在的键 |
| 15 | 谁在杀进程 | `adb logcat -b events \| grep am_kill` | 记录杀因 | 加强看门狗 + OEM 白名单 |

---

## 10. 对 SPEC.md 的修正建议（重要）

1. **§4 音量键清单**：`volume_accessibility` → **`volume_a11y`**；`volume_dtmf`/`touch_sounds_enabled`/`lockscreen_sound_effects_enabled` 需实测后再保留。
2. **§4 震动**：`chmod 0444` → **`chmod 0000`**（社区 Android 8.1–16 实测）；恢复用 `stat -c %a` 记录的原值（现有逻辑正确）。**新增 `appops set <pkg> android:vibrate ignore`** 作不依赖 sysfs 的框架层硬杀。
3. **§3 核弹模式**：「个别音频应用可能报错，但不会被杀」→ 改为 **「任何正在创建 AudioTrack 的应用可能抛异常甚至崩溃；本模式默认关闭并需二次确认；恢复需 `start audioserver` 或重启」**。
4. **`cmd vibrator`**：AOSP 不存在该服务名，只有 **`cmd vibrator_manager`**（子命令待实测）。
5. **§3 标准模式**：补充「A11Y / VOICE_CALL(0) / ASSISTANT 会被静默拒绝」；`setRingerMode(SILENT)` 必须先有 DND policy access，否则 `SecurityException` → provision 先 `cmd notification allow_dnd`。
6. **§4 授权**：`cmd deviceidle whitelist +pkg` 加 `dumpsys` fallback；`RUN_IN_BACKGROUND/RUN_ANY_IN_BACKGROUND` 的 op 名待实测（无效会报错，勿当致命）。
7. **manifest**：确认 `FOREGROUND_SERVICE_SPECIAL_USE` + `foregroundServiceType="specialUse"` + service 级 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 三件套齐全。
8. **无障碍 XML**：现有 `canRequestFilterKeyEvents` + `flagRequestFilterKeyEvents` 写法**正确**，勿删；`onKeyEvent` 对 down/up 都返回 true。

---

## 11. 来源清单（URL）

**AOSP 源码（本次逐文件读过）**
- AudioManager.java（setStreamVolume/setRingerMode/adjustStreamVolume/setStreamMute 源码与 javadoc）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/media/java/android/media/AudioManager.java
- AudioService.java（setStreamVolumeWithAttributionInt 静默 return、setRingerModeExternal DND SecurityException、STREAM_VOLUME_OPS、wouldToggleZenMode、HardeningEnforcer）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/audio/AudioService.java
- audioserver.rc（service audioserver / class core / VTS 用 stop / init.svc.audioserver=stopped 时重启 HAL）
  https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/media/audioserver/audioserver.rc
- NotificationShellCmd.java（allow_dnd / disallow_dnd / set_dnd USAGE 原文、shell/root 权限校验）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/notification/NotificationShellCmd.java
- AccessibilityService.java（onKeyEvent javadoc：before device policy / IME / applications；返回 true 消费）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/accessibilityservice/AccessibilityService.java
- AccessibilityServiceInfo.java（FLAG_REQUEST_FILTER_KEY_EVENTS）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/accessibilityservice/AccessibilityServiceInfo.java
- AccessibilityManagerService.java（从 Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES 读取）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/accessibility/java/com/android/server/accessibility/AccessibilityManagerService.java
- ActiveServices.java（FGS_BOOT_COMPLETED_RESTRICTIONS 白名单含 SPECIAL_USE、@EnabledSince(VANILLA_ICE_CREAM)、shouldAllowBootCompletedStart）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/am/ActiveServices.java
- ServiceInfo.java（specialUse 的 PROPERTY_SPECIAL_USE_FGS_SUBTYPE 要求原文）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/content/pm/ServiceInfo.java
- VibratorManagerService.java（VIBRATOR_MANAGER_SERVICE + onShellCommand → cmd vibrator_manager）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/vibrator/VibratorManagerService.java
- vibrator-default.rc（vendor.vibrator-default / android.hardware.vibrator-service.example / class hal / user nobody）
  https://android.googlesource.com/platform/hardware/interfaces/+/refs/heads/main/vibrator/aidl/default/vibrator-default.rc
- Settings.java（VIBRATE_ON / HAPTIC_FEEDBACK_ENABLED / DTMF_TONE_WHEN_DIALING / VOLUME_* = volume_a11y … / ACCESSIBILITY_ENABLED / ENABLED_ACCESSIBILITY_SERVICES）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/provider/Settings.java
- AppOpsManager.java（OPSTR_WRITE_SETTINGS = android:write_settings、OPSTR_VIBRATE = android:vibrate、strOpToOp）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/app/AppOpsManager.java
- svc.sh（svc bluetooth/wifi/data 的转译）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/cmds/svc/svc.sh
- cmds/appops（独立 appops 二进制）
  https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/cmds/appops/

**官方文档**
- AudioManager API 参考 https://developer.android.com/reference/android/media/AudioManager
- NotificationManager API 参考（setInterruptionFilter 需 policy access；targetSdk 35+ 受限） https://developer.android.com/reference/android/app/NotificationManager
- 音频输出/音量控制 https://developer.android.com/media/platform/output
- 音频调试 https://source.android.com/docs/core/audio/debugging

**开源实现 / 社区**
- kveld9/anniVib（Magisk/KernelSU/APatch 三层禁振，Android 8.1–16；已读 service.sh/uninstall.sh） https://codeberg.org/kveld9/anniVib
- johnvigl/disable_vibration（Magisk，Android 10/13 实测） https://github.com/johnvigl/disable_vibration
- KeyMapper issue #2242（无障碍 filter 拦音量键的副作用） https://github.com/keymapperorg/KeyMapper/issues/2242
- ADB 控制无障碍设置 gist https://gist.github.com/mrk-han/67a98616e43f86f8482c5ee6dd3faabe
- jtechforums：granting accessibility via ADB https://jtechforums.org/t/guide-granting-accessibility-via-adb/4162
- hyperos3-optimization-adb-tool（HyperOS 上 deviceidle whitelist fallback） https://github.com/Enki013/hyperos3-optimization-adb-tool/blob/main/hyperos3-optimizer.sh
- SO：How to turn off vibration in all apps via ADB https://stackoverflow.com/questions/63580501/how-to-turn-off-vibration-in-all-apps-via-adb
- SO：onKeyEvent & Accessibility Service https://stackoverflow.com/questions/25661861/onkeyevent-accessibility-service
- GrapheneOS os-issue-tracker #8333（audioserver 崩溃牵连案例） https://github.com/GrapheneOS/os-issue-tracker/issues/8333
- Android Terminal: Vibration command?（/sys/class/timed_output/vibrator/enable） https://android.stackexchange.com/questions/207411/android-terminal-vibration-command
- qwIvan gist：service call audio 8（不推荐的历史做法） https://gist.github.com/qwIvan/d0e3df8d70604454a5ceccd4a64e9cc7
- Magisk 内部细节（su/MAGISKTMP） https://topjohnwu.github.io/Magisk/details.html
- KernelSU 文档 https://kernelsu.org/guide/installation.html
- SukiSU https://sukisu.org/

**MCP / Skills**
- android-mcp-server https://github.com/IngaleChinmay04/android-mcp-server
- mobile-device-mcp https://github.com/srmorete/mobile-device-mcp
- adb-mcp (npm) https://www.npmjs.com/package/adb-mcp
- mcp-devices (npm) https://www.npmjs.com/package/mcp-devices

---

## 12. 一页摘要

- **软静音**：逐流 `setStreamVolume(流,0,0)` + 周期 `adjustStreamVolume(ADJUST_MUTE)`；A11Y/VOICE_CALL/ASSISTANT 会被静默拒绝 → root `settings put system volume_*`（注意 `volume_a11y`）兜底；`setRingerMode(SILENT)` 无 DND 权限会抛异常，先 `cmd notification allow_dnd`。
- **DND**：`cmd notification set_dnd none` / `allow_dnd <pkg>`（AOSP 原文已核）；targetSdk 34 用 API 没问题，升 35 要改 ZenRule。
- **核弹**：`stop audioserver` 真能全静音，但**会让正在建 AudioTrack 的应用抛异常甚至崩溃**；必须默认关、可一键 `start audioserver` 恢复。
- **震动**：HAL 服务名靠 `getprop | grep -i vibrat` 发现（样例 `vendor.vibrator-default`）；sysfs chmod **0000** + `echo 0` + `setprop ctl.stop`；**新增 `appops set <pkg> android:vibrate ignore`**；`cmd vibrator` 是错的，只有 `cmd vibrator_manager`（子命令待实测）。
- **音量键**：`canRequestFilterKeyEvents="true"` + `FLAG_REQUEST_FILTER_KEY_EVENTS` + `onKeyEvent` 对 down/up 都 true；免 UI 开无障碍靠写 Secure 设置（冒号分隔），机制已核实，HyperOS 需看门狗复写。
- **FGS**：targetSdk 34 + `specialUse` + `FOREGROUND_SERVICE_SPECIAL_USE` + service 级 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 三件套；**BOOT_COMPLETED 启动允许**（Android 15 限制仅 targetSdk≥35 且白名单含 SPECIAL_USE）。
- **ADB 授权**：`appops set … android:write_settings allow`、`cmd notification allow_dnd`、`pm grant POST_NOTIFICATIONS`、`cmd deviceidle whitelist +pkg`（备用 `dumpsys`）、写无障碍 Secure 设置——均有源码/文档依据；写设置键先用 `settings get` 验证存在。
