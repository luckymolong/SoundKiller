# 静音者 SoundKiller · 独立代码评审（REVIEW.md）

- 评审性质：只读代码评审；未改任何源码/gradle/manifest/脚本；未执行任何 adb 写操作（评审机无设备）。
- 评审快照：2026-12-05 17:19 Asia/Shanghai。评审期间代码被并行修改（16:57–17:10），本评审已按最新快照复核；关键文件 MD5：RootOps=34e90080b72fb4986fc848b5cfe548e4，EnforcerService=776c2882d07f871a3bd1e9ec95fd6d93，MainActivity=d86ce75cfc34e02d1828519ba430e091，VolumeGuard=65952e38492df4c6e95c6da0fa409782，RingerGuard=f34b24b18f8717f5e2991ba61e36552c，SettingsGuard=c688368ef8b183fad1b2c43cfdc2aa87，Recovery=3066cc6ce81901130f22610ab3b08465，KeyFilterService=c19d87bb762dbba04a08cafe1b7da0e8，EnforcerTile=36c95ceb785f8d57e4abd0ede8557dd5，Su=35973b6ff98796fa74d1ecc65e9597ce。若继续修改，请按行号/MD5 复核。
- 已读：docs/SPEC.md、README.md、docs/INSTALL.md、docs/RESEARCH.md、docs/VERIFICATION.md、AndroidManifest.xml、MainActivity.java、core 下 12 个类、accessibility_service_config.xml、strings.xml、app/build.gradle.kts、gradle.properties、local.properties、scripts/provision-adb.sh/.ps1、build.sh、release output-metadata。
- 核实：AOSP 源码/官方文档/社区实测（见文末来源）。未真机运行；标『待实测』的不要当成已成立。

---

## 总体结论（能否上机使用）

结论：可以安装、可以做只读/标准模式验证；但不建议按设计直接当『声音/振动总闸』日常使用，严格/核弹模式必须先修 P0 再上机。

1. 开→关闭环不成立（P0/P1）：恢复不保证恢复振动节点权限（P0-1）；看门狗/前台服务存在恢复后被重新拉起并强制 enabled=true 的竞态（P1-3/P1-7）。用户点恢复后可能仍无声/无振动，甚至几秒后自己又静音。
2. 卸载兜底不足（P0-2/P0-3）：全包 appops VIBRATE ignore 与 system/global 设置键清零都依赖 App 私有快照/看门狗恢复；直接卸载后全机振动停在 ignore、系统提示音/触感停在 0，README/INSTALL 的清理命令不足以恢复（重启只恢复 sysfs 权限，恢复不了 settings/appops）。
3. 核心目标未全覆盖（P1-1/P1-8）：STREAM_VOICE_CALL / STREAM_ACCESSIBILITY / STREAM_ASSISTANT 的 setStreamVolume(...,0) 对普通应用是静默失败（需 MODIFY_PHONE_STATE / CHANGE_ACCESSIBILITY_VOLUME / MODIFY_AUDIO_ROUTING），通话听筒压不住；标准模式无勿扰权限时 setRingerMode(SILENT) 抛 SecurityException，新增 FLAG_ALLOW_RINGER_MODES 旁路仅源码推断、未实测。
4. targetSdk 34 有一处确定性失效（P1-2）：registerReceiver 未带 RECEIVER_NOT_EXPORTED，Android 14+ 抛 SecurityException 被 catch 吞掉，VOLUME_CHANGED_ACTION 即时纠正完全不工作（仅剩 200ms 轮询兜底）。
5. 正面：manifest 的 specialUse/FGS/开机自启/无障碍声明正确（FOREGROUND_SERVICE_SPECIAL_USE + foregroundServiceType=specialUse + PROPERTY_SPECIAL_USE_FGS_SUBTYPE；targetSdk 34 从 BOOT_COMPLETED 启动 specialUse 合法）。KeyFilterService 的 enabled 门控、removeOwnAccessibility、核弹二次确认方向正确；但 chmod 0000 与全包 appops 两处新引入了 P0 恢复问题（P0-1/P0-2）。
6. 本快照只有构建/静态校验（VERIFICATION.md：APK 构建成功、release 已签名、bash -n 通过、看门狗用桩仿真过），没有任何真机结论；下文 8 项手测即最低门槛。

### 最关键的 6 条
1. P0-1：第二次 hardenVibrator 把已 chmod 0000 的节点当原始权限写入 .vibstate → 恢复后振动节点永久 0000（严格模式跑满 5 分钟必现）。
2. P0-2：appops set 所有包 android:vibrate ignore 不保存原 mode、看门狗卸载分支不恢复 .vibapps → 直接卸载后全机振动永久失效。
3. P0-3：settings 快照只活在私有 SharedPreferences、卸载兜底不恢复 settings；rm -f /data/local/tmp/soundkiller* 清理命令远远不够。
4. P1-1：VOICE_CALL/A11Y/ASSISTANT 被系统静默拒绝，通话听筒在严格模式仍响，且轮询每 10s 误报『已重新归零』。
5. P1-3+P1-7：onStartCommand 无条件 setEnabled(true)、遗留 4s 闹钟重启、watchdog 与恢复竞态 → 关不掉/自己又开。
6. P1-2：Android 14+ registerReceiver 缺 flag → 音量变化广播收不到（宣称的即时纠正在 14/15/16 目标机上不成立）。

### 评级
- P0（必炸/必须修复后才能上机）：必现或高概率导致无法恢复、设备状态被永久改写、核心承诺失效，且无简单自愈路径。
- P1（功能失效）：宣称能力不生效、恢复不完整、ANR/竞态、在目标 Android 版本上确定失效。
- P2（建议）：性能/耗电/兼容性/健壮性/构建与文档问题。

---

## P0（必须修复后才能上机）

- [P0] RootOps.java:171（: > $T.vibstate）+ RootOps.java:175-179 + EnforcerService.java:255-258 — 每次 hardenVibrator 都清空 .vibstate 并重新记录当前权限；首次 harden 已把节点 chmod 0000，5 分钟后第二次 harden 会把 000 当原始权限写入快照，恢复时 VIB_RESTORE（RootOps.java:187-200）按快照 chmod 000 — 后果：严格模式正常使用 ≥5 分钟后点【恢复所有声音】，振动节点保持 0000（HAL 虽被 ctl.start 拉起但写不进节点），来电/通知/键盘触感全无振动，必须重启或手工 chmod 644 才能修，恢复承诺失效（必现） — 建议：.vibstate 只初始化一次（[ -f $T.vibstate ] || : > $T.vibstate），记录前 grep -q 跳过已记录节点，harden 对已记录节点不再 chmod/echo；恢复前校验记录值不是 000/444，否则回退 0644。置信度：高（纯代码路径，必现）。

- [P0] RootOps.java:202-223（VIB_APPS_HARDEN/RESTORE）+ RootOps.java:388-404（看门狗包已卸载分支）+ EnforcerService.java:263-266 — 对 pm list packages 的每个包执行 appops set <pkg> android:vibrate ignore（.vibapps 只记包名、不记原 mode），恢复统一回写 allow；看门狗卸载分支只恢复 sysfs/HAL/audioserver，不恢复 .vibapps — 后果：① 严格模式直接卸载（未点恢复）→ 全机所有 App 的 android:vibrate 永久停在 ignore（振动全灭，只能逐包 appops set ... allow 或重置系统）；② 正常恢复也会把原本 default/deny 的包改成 allow，越权并破坏用户既有设置；③ 每 10 分钟约 200 次 appops 进程 fork，在唯一 rootExec 线程上阻塞数十秒，设置锁/看门狗/无障碍补写全部排队 — 建议：先 appops get <pkg> android:vibrate 记录原 mode 再按原值恢复；看门狗卸载分支加 .vibapps 恢复；把包循环合并进一段 shell 脚本一次 su 执行，并只处理新增包。置信度：高（代码路径必现；android:vibrate 与 VibratorManagerService 判定已核实）。

- [P0] SettingsGuard.java:51-69 + RootOps.java:132-153 + RootOps.java:388-404 + MainActivity.java:574-594 — 声音/触感设置键快照只存 App 私有 SharedPreferences（卸载即删）；看门狗包已卸载分支不恢复 system/global settings；App 内卸载前清理只给 rm -f /data/local/tmp/soundkiller* — 后果：严格模式直接卸载/清数据后 vibrate_on / haptic_feedback_enabled / sound_effects_enabled / charging_sounds_enabled / volume_* 等仍为 0；README §7『无障碍与设置项……或重启手机恢复』对 settings 不成立（重启只重建 sysfs 节点），用户按文档清理后系统提示音/触感/音量仍被关着，需逐键 settings put/delete 手工修 — 建议：每次 applySettings 后把完整恢复脚本（settings 回写 + vibstate/vibsvc + .vibapps + 无障碍 + DND/zen）写到 /data/local/tmp/soundkiller_restore.sh，看门狗卸载分支执行它；README/INSTALL 清理命令改为执行该脚本；恢复部分失败时不要 clearAllSnapshots（Recovery.java:25）。置信度：高（代码路径；文档 §4/§5 也承认需手动，但给出的命令不足）。

---

## P1（功能失效/必须修复）

- [P1] VolumeGuard.java:14-26、31-43 — STREAM_VOICE_CALL、STREAM_ACCESSIBILITY、STREAM_ASSISTANT(=11) 被放进全部归零+MUTE 清单，但普通应用 setStreamVolume(...,0) 对这三条流是静默 return（分别缺 MODIFY_PHONE_STATE / CHANGE_ACCESSIBILITY_VOLUME / MODIFY_AUDIO_ROUTING）；ADJUST_MUTE 路径还会因 wouldToggleZenMode 抛 SecurityException；本轮 changed 对这三条流恒 >0 — 后果：通话听筒/免提声音在标准/严格模式下压不住（核弹可），日志每 10s 误报『检测到音量被调大，已重新归零』；蓝牙 SCO 经别名同样归入 VOICE_CALL 受限 — 建议：维护可静音流能力表并跳过无权限流、不计数；voice/a11y/assistant 改用 root settings put system volume_voice|volume_a11y|volume_assistant 0 兜底；UI/文档明确通话音频需核弹或系统级权限。置信度：高（CTS testSetVoiceCallVolumeToZeroPermission + AOSP 源码）。

- [P1] EnforcerService.java:116-119 — registerReceiver(volumeReceiver, f) 在 targetSdk 34 下未指定 RECEIVER_NOT_EXPORTED/EXPORTED；VOLUME_CHANGED_ACTION 不是 protected broadcast，Android 14+ 抛 SecurityException: One of RECEIVER_EXPORTED or RECEIVER_NOT_EXPORTED should be specified…，被 catch (Throwable ignored) 吞掉 — 后果：目标机（HyperOS Android 14/15/16）上音量变化即时纠正完全不生效，只剩 200ms 主线程轮询，息屏/Doze 时漏音窗口变大且无日志可查 — 建议：API 33+ 用 registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)（系统广播可用该 flag），失败写日志。置信度：高（Android 14 行为变更官方文档 + 同类社区崩溃案例）。

- [P1] EnforcerService.java:130 + 146-159 + 219-235 + RootOps.java:421-457 — onStartCommand 无条件 if (!prefs.enabled()) prefs.setEnabled(true)；onDestroy/onTaskRemoved 会排 4 秒后的 FGS 闹钟；WATCH_START 可与恢复流程交错；Recovery 不取消已排 PendingIntent — 后果：用户点恢复/关闭总开关后，任何遗留拉起（4s 闹钟、watchdog 的 am start-foreground-service、rootExec 排队任务、磁贴）都会把 enabled 写回 true 并重新静音（关不掉/过几秒自己又开）；且 setAndAllowWhileIdle 是非精确闹钟，而 Android 12+ 后台启动 FGS 豁免只覆盖精确闹钟，该自启大概率抛 ForegroundServiceStartNotAllowedException（被 catch 成一条日志） — 建议：onStartCommand 先判 !prefs.enabled() 则 stopSelf；加全局 restoring 标志让 tick/doRootWork/startWatchdog 立即退出；stop 时 AlarmManager.cancel 该 PendingIntent；自启若需可靠改精确闹钟（SCHEDULE_EXACT_ALARM）或 JobScheduler/看门狗。置信度：高（代码路径）/ 中高（FGS 豁免需 exact alarm，官方文档+待真机）。

- [P1] RingerGuard.java:18-24、59-74 + RootOps.java:144-151、488-491 — DND 快照只在服务 onCreate 时已有勿扰访问才记录；root 一键部署顺序是先 start 服务（onCreate 快照）→ 再 io 线程 cmd notification allow_dnd，首装首启必然漏拍，恢复时 snapDnd==UNSET 跳过 setInterruptionFilter；无 DND 权限时 root 兜底 cmd notification set_dnd none（RootOps.java:150）有效，但恢复只用 settings put global zen_mode <snapZen> 回写，社区实测直写 zen_mode 不生效/被改回 — 后果：首装用户点恢复后设备可能一直停在无中断（通知全静音、来电被挡） — 建议：provision 成功后补一次 RingerGuard.snapshot；恢复时无论 snapDnd 是否为 UNSET 都用 root cmd notification set_dnd all（或快照值）兜底，不依赖 settings put zen_mode。置信度：高（时序确定）/ 中（zen_mode 直写无效为社区实测，端到端待真机）。

- [P1] RootOps.java:406-414（看门狗每 30s 补写无障碍） — 脚本无条件 settings put secure enabled_accessibility_services + accessibility_enabled 1，不看 Prefs.filterKeys()；doRootWork 虽在 filterKeys=false 时跳过 ensureAccessibility，但看门狗仍会把服务写回去 — 后果：用户关闭音量键拦截选项后，无障碍服务 30s 内被重新启用，音量键继续被吞、VolumeGuard 继续全流归零（选项形同虚设） — 建议：startWatchdog 生成脚本时按 filterKeys 注入开关（或写 .nofilter 标记），关闭该选项时主动 removeOwnAccessibility()。置信度：高（代码路径）。

- [P1] EnforcerTile.java:23 — onClick() 在 TileService 主线程调用 Su.hasRoot()（内部起 su -c id，最长等 20s，授权弹窗未点会拖满） — 后果：点磁贴可能 ANR/长时间无响应；随后又在独立线程做 provision+reapply，状态无同步 — 建议：只在后台线程做 root 检测与操作，onClick 内用缓存值；失败时 updateTile 回滚。置信度：高。

- [P1] Recovery.java:11-27 + EnforcerService.java:78-96、237-292 — 恢复顺序 setEnabled(false) → stopService（异步）→ 后台线程 restoreRoot（多次 su）；期间主线程 tick 仍在跑可把刚恢复的音量再归零；rootExec 中已排队的 doRootWork 仍可能 applySettings/startWatchdog；stopWatchdog 只按 .pid kill，若 WATCH_START 在之后执行会重新写 .run 让看门狗复活；Recovery 在 restoreApp 因 canWrite 被拒/异常时仍 clearAllSnapshots() — 后果：恢复后可能又被压制/又被拉起，快照被清后无法重试（恢复不可信的另一半） — 建议：引入 quiesce()（置标志+移除 tick+等待 rootExec idle）后再恢复；停止看门狗用删 .run + pkill -f soundkiller_watch.sh + 删脚本并回读校验；恢复期间禁止 reapply/startWatchdog；只有全部成功才清快照。置信度：高（竞态代码路径，概率随 su/IO 延迟升高）。

- [P1] RingerGuard.java:37-43 — 无 DND 权限时新增的旁路 setStreamVolume(STREAM_RING,0,FLAG_ALLOW_RINGER_MODES) 只有 AOSP 源码推断（RESEARCH.md 自标待实测）；且 VolumeGuard 对 RING 走 ADJUST_MUTE 时 wouldToggleZenMode 为真且无 policy access 会抛 SecurityException（每 2s 一次被吞） — 后果：标准模式（纯手动、未授权勿扰访问）是否真能铃声静音未验证，若旁路不成立标准模式核心承诺打折 — 建议：上机验证后决定是否保留；标准模式把勿扰访问列为强依赖并在 UI 明示；RING 的 ADJUST_MUTE 先检查 isNotificationPolicyAccessGranted。置信度：中（需真机）。

- [P1] SettingsGuard.java:14-38、52-69 + RootOps.java:136-141 — 键表里 touch_sounds_enabled、lockscreen_sound_effects_enabled、volume_dtmf 在 AOSP Settings.System 中不存在（volume_a11y 才是正确键名，本轮已改对，但 volume_dtmf 重复出现两次：SettingsGuard.java:34、37）；settings put 写错键名不报错只会创建无效键；snapshot 只记录当时存在的键，而 apply 对所有键写 0 — 后果：恢复只回写快照中存在的键，原本不存在的键被创建后永久留 0（低电量提示音、充电音、部分 volume_* 行），恢复所有声音不完整 — 建议：只对 settings get 实际存在的键写入；恢复时对快照没有但被创建的键执行 settings delete；删重复项；以设备实测键名为准。置信度：高（AOSP 键名表 + 写错键静默）。

- [P1] RootOps.java:83-128（ensure/removeOwnAccessibility） — 用 su -c settings get 的字符串做 merge，只过滤 Error/Exception，但 Su 超时返回的 out 含 [timeout]，会被当服务名写进 enabled_accessibility_services；removeOwnAccessibility 在 keep 为空时写空串并 accessibility_enabled 0 — 后果：su 偶发超时即可污染无障碍列表，可能连带其它 App 的无障碍服务失效 — 建议：以 Su.Result.ok() 判定成功，解析前用 pkg/Class 正则校验每一项；空列表写 null 而非空串；写后回读校验并重试。置信度：中（取决于 su 超时概率）。

- [P1] EnforcerService.java:78-96、98-126 — 主线程 200ms 循环：每秒 5 轮 × 11 流 × (getStreamVolume+isStreamMute+set/adjust) 约 100+ 次 binder，外加每 2s 22 个 settings 读、每 5s 心跳写文件；onCreate 还在主线程做 3 次 snapshot — 后果：低端机/锁屏时主线程抖动掉帧、耗电；核弹模式 audioserver 停止期间这些调用可能变慢/刷异常，放大主线程负载 — 建议：TICK 改 300–500ms 只处理关键流；settings 写移入 root 侧低频任务；snapshot 移到 rootExec；对已归零状态短路。置信度：中（需真机 profile）。

---

## P2（建议修复/优化）

- [P2] EnforcerService.java:197-208 — startForeground 失败只记日志不降级：系统 5s 内收不到 startForeground 会抛 RemoteServiceException 崩溃/循环拉活；建议 catch 后 stopSelf 并把失败暴露到 UI。置信度：高。
- [P2] EnforcerService.java:110-113 + Prefs.java:52-53 — keepAwake 默认 true 且 wakeLock.acquire() 无超时 → 常驻 PARTIAL_WAKE_LOCK 耗电；建议默认 false / acquire(timeout) 并在 onStartCommand 续期。
- [P2] EnforcerService.java:220-235 — 重启依赖 setAndAllowWhileIdle 非精确闹钟（见 P1-3）；若保留需精确闹钟权限或接受 Doze 下数分钟延迟。
- [P2] EnforcerTile.java:17-19 — 关闭路径先 setEnabled(false) 再异步恢复，restoreAllAsync 失败时无回滚 → 显示关但设备仍静音；建议失败回滚 enabled 并提示。
- [P2] Su.java:50-65 — root 结果一旦为 true 永不失效；root 被撤销后每次 su 白等 25s，恢复/诊断可卡几分钟；建议 TTL（如 60s）+ 连续失败失效。置信度：高。
- [P2] Su.java:79-111 — 输出读取 reader.join(1200) 后直接 exitValue，长输出（settings list、getprop）可能截断；su 无全局并发限制，多线程 exec 超时会互相放大；建议读线程 join 到 EOF 或统一串行队列。置信度：中。
- [P2] BootReceiver.java:20-29 — goAsync 线程里 Su.hasRoot() 最长 20s，可能超过 BroadcastReceiver 时限（前台 10s/后台 60s）；建议 receiver 只 startForegroundService，重活交给服务/JobScheduler。
- [P2] MainActivity.java:484-508 — 关闭总开关的确认弹窗可被返回键/点外部取消，但没设 setOnCancelListener 回滚 → 开关显示关而 prefs.enabled 仍 true；恢复线程完成前开关一直显示开。建议统一走 syncUi() 回滚。
- [P2] MainActivity.java:120-123 — onDestroy 里 io.shutdownNow，但排队任务仍可能 ui.post(→refreshStatus/toast) 到已销毁 Activity（引用泄漏/Toast 在死 Activity 上）；建议 isDestroyed() 判断或 WeakReference。
- [P2] MainActivity.java:388-415 — statusTicker 每秒 6+ 次 binder（4×getStreamVolume、isNotificationPolicyAccessGranted、isIgnoringBatteryOptimizations、无障碍 Secure 读）；建议 2–3s 或缓存结果。
- [P2] RootOps.java:67-81 — provision 串行 9 次 su（每次 fork）；首次授权 Magisk 弹窗未确认会连续超时（每步最长 25s）→ 用户看到卡住；建议合并成一段 shell 脚本一次 su -c 执行并回读校验。
- [P2] RootOps.java:430-440（WATCH_STOP）/348-351（pid 守护） — 只按 .pid kill，不做 pkill -f；pid 复用/陈旧会让 WATCH_START 误判已在运行而不启动，也会让 STOP 杀不到；建议 pkill -f soundkiller_watch.sh 双保险 + pid 文件带启动时间戳校验。
- [P2] RootOps.java:353-358 — 看门狗日志只在脚本启动时裁剪，反复被杀时 .log 可能无界增长；WATCH_STOP 也不删 .log；建议循环内周期裁剪 + 停止时清理。
- [P2] RootOps.java:157-185 — VIB_HARDEN 的 find -L … -maxdepth 8 / stat -c / tail -c 依赖 toybox 选项（Android 8+ 一般支持，OEM 有差异）；建议脚本开头自检 command -v、stat -c 能力并降级。
- [P2] RootOps.java:319-322 — btState() 用 settings get global bluetooth_on 判断，部分 ROM 该键不同步；建议以 dumpsys bluetooth_manager / cmd bluetooth_manager get-state 为准。
- [P2] RootOps.java:144-151、488-491 — settings put global zen_mode 2 直写被社区实测证明无效/会被改回；既然已加 cmd notification set_dnd none，建议删掉 zen_mode 直写（或明确为尽力），恢复统一走 cmd notification set_dnd all。
- [P2] KeyFilterService.java:31-45 — onKeyEvent 里调用整套 VolumeGuard.enforce（约 20+ binder）在无障碍按键回调线程；按键回调有系统时延预算，建议只对 RING/MUSIC 等关键流归零或异步执行。
- [P2] VolumeGuard.java:45-56 — snapshot 用 isStreamMute 记录 mute，但对不支持 mute 的流（VOICE_CALL/SCO 等）永远 false，而 ADJUST_MUTE 对它们会被拒 → 恢复时 mute 判定不可靠；建议快照只记 index，mute 仅在确认可用的流上处理。
- [P2] Logs.java:25-38 — 500 行内存上限会丢掉早期 root 失败原因（诊断关键信息）；建议落盘 getFilesDir()/sk.log 或单独保留 root 错误；监听器在锁内回调建议移出锁。
- [P2] AndroidManifest.xml:34-42 / app/build.gradle.kts:17 — specialUse 三件套正确（已核实）；但 targetSdk 34 在 Android 15+：若升 targetSdk 35，setInterruptionFilter 只能操作本应用 ZenRule（RESEARCH §1.2），BOOT FGS 限制只对 targetSdk≥35 且 SPECIAL_USE 仍白名单；manifest 不能申请 MODIFY_PHONE_STATE，通话流限制应写进 README 而不是默认能静音。
- [P2] app/build.gradle.kts:22-29、43-46 + gradle.properties:2,6 + README.md:158 — release keystore 与口令提交在仓库、isMinifyEnabled=false、lint.abortOnError=false、org.gradle.java.home 硬编码本机 JDK 路径、依赖 android.overridePathCheck；个人侧载可接受，但第三方拿到仓库即可签出同名更新包，换机/CI 也无法直接构建。建议 keystore/口令外置、CI 恢复 lint abortOnError。
- [P2] 文档不一致 — ① README §7 称恢复会自动把本应用从无障碍列表摘掉：仅 root 路径（RootOps.removeOwnAccessibility）成立，无 root 不会；② INSTALL §4.2 看门狗路径写成 /data/local/tmp/soundkiller_watch.pid|.run，实际是 soundkiller.pid|.run；③ INSTALL §4.4 写 enabled_accessibility_services null，实现用空串（null 在部分版本会被当字符串服务名，建议用空串/空列表）；④ README §7『重启手机恢复』只对 sysfs 节点成立，对 settings/appops 不成立；⑤ SPEC §4 音量键表 volume_accessibility 应改 volume_a11y（代码已改，SPEC 未改）。置信度：高（与源码逐行对照）。

---

## 上机前必须手测的 8 项（最低门槛）

> 前提：K60 / HyperOS / SukiSU-Magisk；su -c 用设备真实 root 管理器执行。任何一项失败都不要开严格/核弹日常用。

1. 恢复闭环（核心）：总开关开→确认静音→点【恢复所有声音】→用音量键调大媒体音量；root 已授权/未授权各做一次；再 adb shell settings get secure enabled_accessibility_services。预期：恢复后音量能调大且不再被归零；无障碍列表里本应用被摘除（root 路径）或至少 KeyFilterService 不再吞键。失败含义：P0-1/P1-7，恢复不可信。
2. 振动节点权限（P0-1）：严格模式开满 6 分钟（触发第二次 harden）→点恢复→su -c 'cat /data/local/tmp/soundkiller.vibstate'；su -c 'stat -c %a /sys/class/leds/vibrator/* /sys/class/timed_output/vibrator/enable 2>/dev/null'；来电/输入法触感实测。预期：.vibstate 是原始 644/664 等而非 000，恢复后节点权限非 000、振动恢复。失败含义：P0-1 必现，恢复后振动永久失效。
3. 卸载残留（P0-2/P0-3）：严格模式开 10 分钟后直接 adb uninstall com.soundkiller，等约 90 秒；检查 su -c 'appops get android android:vibrate'、settings get system vibrate_on、settings get system haptic_feedback_enabled、settings get global low_battery_sound、settings get secure enabled_accessibility_services、getprop init.svc.audioserver；再做振动/充电音/调节音量实测。预期：看门狗应恢复振动/audioserver，settings/appops 应回到原值（当前预期：不会）。失败含义：P0-2/P0-3 成立，直接卸载会把手机留在全机无振动+提示音关闭。
4. 通话/语音流（P1-1）：拨打 10086 / 微信语音（听筒+免提各一次）/蓝牙耳机；对照核弹模式；同时 dumpsys audio | grep -iE 'STREAM_VOICE_CALL|STREAM_BLUETOOTH_SCO' 与 settings get system volume_voice。预期：严格模式听筒应仍可闻（预期漏音），核弹模式无声。失败含义：P1-1 成立，严格模式无法静通话，UI/文档不要承诺通话静音。
5. Android 14/15/16 广播与 FGS（P1-2/P1-3）：adb logcat -s SoundKiller 找 registerReceiver/SecurityException；锁屏播放音乐后按音量+ 看是否 200ms 内回落；再 adb shell am start-foreground-service -n com.soundkiller/.core.EnforcerService（shell/root 各一次）。预期：无 SecurityException，音量秒回落，shell/root 都能合法拉起 specialUse FGS。失败含义：有 SecurityException → P1-2；root 拉不起 → watchdog 的 am start-foreground-service 不可用，需换拉起方式。
6. 看门狗停止与复活（P1-5/P1-7）：开启严格模式→su -c 'am force-stop com.soundkiller' 观察 5–10s 是否拉起（cat /data/local/tmp/soundkiller.log）；然后点恢复，60s 内观察是否还有 restart service 日志、.run/.pid 是否删除、无障碍是否被重新写回。预期：被杀应被拉起；恢复后看门狗彻底停止、无障碍不再被补写。失败含义：P1-5/P1-7，关不掉。
7. 核弹模式安全与恢复：播放抖音/音乐/微信语音时切核弹（二次确认），记录哪些 App 崩溃/被杀（adb logcat -b crash）；立刻点恢复/切严格，检查 getprop init.svc.audioserver=running、pidof audioserver 非空、能正常出声；再重启一次确认无残留。预期：只有正在初始化音频的 App 异常，恢复后音频完整。失败含义：系统/电话也被牵连 → 核弹默认关闭并强化警告。
8. 开机自启/OEM 与 DND 快照（P1-4）：首次安装后先开总开关再授权 root（制造快照漏拍）→恢复→检查 settings get global zen_mode 与勿扰状态、来电是否仍被挡；重启（HyperOS 自启动/电池无限制）后检查 dumpsys activity services com.soundkiller、settings get secure enabled_accessibility_services、通知是否回来。预期：恢复后勿扰回原状态（不应停在无中断），重启后服务/无障碍/静音自动恢复。失败含义：停在无中断 → P1-4 成立（恢复需 cmd notification set_dnd all 兜底）。

---

## 来源与置信度（本次新增核实）

| 结论 | 来源 | 置信度 |
|---|---|---|
| 普通应用 setStreamVolume(STREAM_VOICE_CALL,0,0) 被静默拒绝（需 MODIFY_PHONE_STATE） | CTS AudioManagerTest.testSetVoiceCallVolumeToZeroPermission：https://android.googlesource.com/platform/cts/+/android11-release/tests/tests/media/src/android/media/cts/AudioManagerTest.java ；AOSP AudioService.checkMuteAffectedStreams() 注释 | 高 |
| setRingerMode(SILENT) 无通知策略权限被拒（Android N+） | https://developer.android.com/reference/android/media/AudioManager#setRingerMode(int) ；https://stackoverflow.com/questions/43123650 | 高 |
| targetSdk 34 动态注册 VOLUME_CHANGED_ACTION 缺 RECEIVER 标志会 SecurityException（Android 14+） | https://developer.android.com/about/versions/14/behavior-changes-14 ；同类崩溃：https://b4x.com/android/forum/threads/one-of-receiver_exported-or-receiver_not_exported-should-be-specified-when-a-receiver-isnt-being-registered-exclusively-for-system-broadcasts.169604/ ；https://github.com/kivy/python-for-android/issues/3399 | 高 |
| settings put global zen_mode 2 不生效/被改回；cmd notification set_dnd 才是官方路径 | https://android.stackexchange.com/questions/188720/how-do-i-toggle-do-not-disturb-via-adb ；https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/notification/NotificationShellCmd.java | 中（社区实测，端到端待真机） |
| 非精确闹钟不享受 Android 12+ 后台 FGS 启动豁免（exact alarm 才是豁免项） | https://developer.android.com/about/versions/12/foreground-services | 中高 |
| appops set <pkg> VIBRATE ignore 由框架层丢弃振动；op 名 android:vibrate 有效 | AOSP AppOpsManager.OPSTR_VIBRATE / VibratorManagerService.shouldIgnoreVibrationLocked()（RESEARCH.md 已引源码）；https://xdaforums.com/t/mini-review-different-perspective.4267463/ | 高 |
| targetSdk 34 + specialUse 从 BOOT_COMPLETED 启动合法（限制仅 targetSdk≥35 且 SPECIAL_USE 白名单） | AOSP ActiveServices.FGS_BOOT_COMPLETED_RESTRICTIONS/ALLOWLIST（RESEARCH.md 引源码）；https://developer.android.com/about/versions/15/behavior-changes-15 | 高 |
| Android 15+（targetSdk≥35）setInterruptionFilter 只能操作本应用 ZenRule | NotificationManager 文档（RESEARCH.md §1.2 引） | 高 |
| am start-foreground-service 从 shell/root 可启动（root 对非 exported 组件放行） | https://stackoverflow.com/questions/76101169 ；AOSP ActivityManager.checkComponentPermission 对 root/system uid 放行 —— 仍需真机确认 | 中 |
| settings put system volume_* 会更新设置库并反映到 getStreamVolume，但物理输出未必改变（部分 ROM） | https://xdaforums.com/t/rom-official-gunnar-16-lineageos-23.4783245/post-90676508 | 中 |
| svc bluetooth / cmd deviceidle whitelist / appops android:write_settings / 无障碍 Secure 写入等命令语法 | RESEARCH.md §5（AOSP svc.sh/appops/AccessibilityManagerService 源码 + 多来源社区） | 中高（HyperOS 端到端待实测） |

> 以上社区/文档结论只用于判断风险与给修复方向，最终以 K60 真机复测为准。

---

## 只读约束说明

本文件只包含评审结论与修复建议；评审过程未修改任何 app/**、scripts/**、build.gradle.kts、AndroidManifest.xml、gradle.properties，未执行任何 adb 写操作（评审机无设备）。评审期间代码被并行修改（16:57–17:10），已按最新快照复核；若后续继续修改，请以本文顶部 MD5 为基线确认差异。
