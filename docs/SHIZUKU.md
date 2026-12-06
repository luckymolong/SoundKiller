# Shizuku 授权（免电脑，替代无线 ADB）

> 静音者 v1.0.0 起支持 **Shizuku**：App 内一键调用 Shizuku 的 shell 身份（uid 2000，等价 ADB）完成全部授权，
> **全程不需要电脑、不需要 adb pair / adb connect**。Android 11+ 可在手机上直接用「无线调试」启动 Shizuku。

## 1. 它和无线 ADB 的关系

| 方式 | 原理 | 需要电脑 | 需要 Root |
|---|---|---|---|
| 无线 ADB（旧） | PC 执行 `adb pair` + `adb connect` + 8 步授权 | ✅ | ❌ |
| **Shizuku（新，推荐）** | 手机上 Shizuku 以 ADB shell 身份运行，本 App 通过 Shizuku API 执行等价命令 | ❌ | ❌ |
| Root 一键部署 | 本 App 直接 `su -c` | ❌ | ✅ |

三种方式执行的授权命令完全相同（WRITE_SETTINGS / 勿扰 / 无障碍 / 通知 / 电池白名单）。
Shizuku 拿到的是 **shell（ADB）权限**，不是 root：因此**震动 HAL 硬杀 / audioserver 核弹 / root 看门狗仍需 Root 一键部署**。

## 2. 前置条件

1. 安装 **Shizuku**：https://shizuku.rikka.app/download/ （或 GitHub `RikkaApps/Shizuku`）。
2. 启动 Shizuku（二选一）：
   - **Android 11+（无线，无需电脑）**：设置 → 开发者选项 → 打开「无线调试」→ 在 Shizuku 内选择「通过无线调试启动」，按引导配对。
   - **已 Root 设备**：在 Shizuku 内选择「通过 root 启动」（Magisk/SukiSU 授权）。
3. 打开本 App → 看到状态面板「Shizuku：✅ 已授权（uid=2000）」即为就绪。

## 3. 使用

在 App 主界面操作区点 **【Shizuku 一键授权（免电脑）】**：

- 若 Shizuku 未启动 → 弹窗引导打开 Shizuku，按第 2 节启动。
- 若已启动但未授权 → App 调用 `Shizuku.requestPermission()`，在 Shizuku 弹窗点「允许」；授权结果回调后自动执行全部授权命令。
- 若已授权 → 直接在后台线程执行，日志区输出与 PC 脚本一致的逐步结果。

执行内容（`ShizukuBridge.provision()`）：
```
appops set com.soundkiller android:write_settings allow
cmd notification allow_dnd com.soundkiller
pm grant com.soundkiller android.permission.POST_NOTIFICATIONS
appops set com.soundkiller RUN_IN_BACKGROUND allow
appops set com.soundkiller RUN_ANY_IN_BACKGROUND allow
cmd deviceidle whitelist +com.soundkiller
settings put secure enabled_accessibility_services <合并后列表>
settings put secure accessibility_enabled 1
```

与 PC 脚本一样「先读后合并」无障碍列表，不会覆盖其他 App 的无障碍服务。

## 4. 实现细节

- 依赖：`dev.rikka.shizuku:api:13.1.5` + `dev.rikka.shizuku:provider:13.1.5`；Manifest 注册 `rikka.shizuku.ShizukuProvider`（authorities 为 `<包名>.shizuku`）。
- `core/ShizukuBridge.java`：
  - 通过 `Shizuku.checkSelfPermission()` / `requestPermission()` 处理授权；
  - 通过反射调用 Shizuku 的 `newProcess(String[], String[], String)`（官方 13.1.1 起标记为内部 API，用 `sh -c` 执行命令，等价于 adb shell）；
  - 命令批量在 shell 里执行，输出回读显示到 App 日志。
- 兼容 Sui（Magisk 模块）：ShizukuProvider v12.1.0+ 会自动初始化 Sui，Root 用户装 Sui 也可直接用本功能。

## 5. 已知限制

- Shizuku shell（uid 2000）权限有限：**不能**停 vibrator HAL / chmod `/sys` 节点 / `stop audioserver`（这些需要 root）。要「振动彻底硬杀 + 看门狗 + 核弹」仍需在 App 内点【Root 一键部署】。
- Shizuku 未启动时，`getVersion()` 不可用，App 状态显示「❌ 未启动」，【Shizuku 一键授权】会引导启动。
- Shizuku 用「无线调试」启动的设备，重启后需重新在 Shizuku 内启动一次（Android 11+ 可在设备上完成，无需电脑）。
- `newProcess` 是 Shizuku 内部 API，未来 Shizuku 版本若移除，需要迁移到 UserService（需 AIDL）；当前 13.1.5 验证可用。
