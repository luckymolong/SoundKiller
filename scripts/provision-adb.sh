#!/usr/bin/env bash
# =============================================================================
# 静音者 SoundKiller - PC 端 ADB 一键授权（macOS / Linux，bash 3.2+）
#
# 按顺序执行、逐条容错、可重复执行（幂等）：
#   1. 校验 adb 与设备（唯一设备或 --serial 指定，自动等待）
#   2. 检查 com.soundkiller 是否安装（可用 --apk 自动安装）
#   3. pm grant POST_NOTIFICATIONS（Android 13+，失败可忽略）
#   4. appops set com.soundkiller android:write_settings allow
#   5. cmd notification allow_dnd com.soundkiller
#   6. 合并写入 enabled_accessibility_services + accessibility_enabled 1
#   7. cmd deviceidle whitelist +com.soundkiller（失败回退 dumpsys）
#   8. am start -n com.soundkiller/.MainActivity
#
# 脚本只做授权与启动，不删除手机上的任何数据。
# 退出码：0 成功（可含 WARN）/ 1 关键步骤失败 / 2 未安装且未提供 APK /
#         3 未找到 adb / 4 无可用设备
# =============================================================================

PKG="com.soundkiller"
ACC_COMPONENT="com.soundkiller/com.soundkiller.core.KeyFilterService"
MAIN_ACTIVITY="com.soundkiller/.MainActivity"

SERIAL=""
APK=""
WAIT_SECONDS=25
NO_LAUNCH=0
ADB_BIN="adb"
ADB_PARAM=""
WIRELESS_FORCE=0
USB_FORCE=0
HOST_PARAM=""
PAIR_PORT_PARAM=""
PAIR_CODE_PARAM=""
PORT_PARAM=""
W_MODE_TEXT=""

OK_COUNT=0
SKIP_COUNT=0
WARN_COUNT=0
FAIL_COUNT=0
RESULTS_TMP="/tmp/soundkiller-provision.$$"
: > "$RESULTS_TMP"
trap 'rm -f "$RESULTS_TMP"' EXIT

ESC=$(awk 'BEGIN{printf "%c", 27}' 2>/dev/null)
if [ -t 1 ] && [ -n "$ESC" ]; then
  C_RESET="$ESC[0m"
  C_CYAN="$ESC[36m"
  C_GREEN="$ESC[32m"
  C_YELLOW="$ESC[33m"
  C_RED="$ESC[31m"
  C_GRAY="$ESC[90m"
else
  C_RESET=""
  C_CYAN=""
  C_GREEN=""
  C_YELLOW=""
  C_RED=""
  C_GRAY=""
fi

usage() {
  cat <<'USAGE'
用法：
  bash scripts/provision-adb.sh [选项]

默认流程：无线 ADB 优先（adb pair + adb connect，Android 11+）；
          已有一台在线设备时直接复用；非交互环境需显式传配对参数。

选项：
  -s, --serial <序列号>      指定目标设备（adb devices 第一列，也可直接传 ip:port）
  -a, --apk <路径>           包未安装时自动安装该 APK
  -w, --wait <秒>            等待设备/无线设备上线的最长秒数（默认 25）
      --wireless             强制走无线配对流程
      --usb                  保持旧版 USB/已连接设备行为（不尝试无线）
      --host, --ip <IP>      手机 IP；不传则 mDNS 发现或交互提示
      --pair-port <端口>     配对端口；不传则 mDNS 发现或交互提示
      --pair-code <配对码>   6 位配对码；非交互（CI）必须传
      --port <端口>          连接端口（也可用 --connect-port）；不传则 mDNS/交互提示
      --adb <路径>           指定 adb（或 mock adb）可执行文件，调试/测试用
      --no-launch            不自动启动 MainActivity
  -h, --help                 显示本帮助

示例：
  bash scripts/provision-adb.sh
  bash scripts/provision-adb.sh --pair-code 123456
  bash scripts/provision-adb.sh --host 192.168.1.23 --pair-port 37111 --pair-code 123456 --port 37123
  bash scripts/provision-adb.sh --usb
  bash scripts/provision-adb.sh --serial R58M123456 --apk app/build/outputs/apk/release/app-release.apk

退出码：0 成功（可含 WARN）/ 1 关键步骤失败 / 2 未安装且未提供 APK /
        3 未找到 adb / 4 设备不可用（USB/多设备/未授权）/ 5 无线配对或连接失败
安全：配对码一次性有效、脚本不保存；请仅在可信局域网使用，完成后可在开发者选项关闭无线调试。
USAGE
}

say() {
  for a in "$@"; do printf '%s' "$a"; done
  echo
}

step_title() {
  say ""
  say "$C_CYAN" "[$1] $2" "$C_RESET"
}

record() {
  echo "$1|$2" >> "$RESULTS_TMP"
  case "$1" in
    OK) OK_COUNT=$((OK_COUNT + 1)) ;;
    SKIP) SKIP_COUNT=$((SKIP_COUNT + 1)) ;;
    WARN) WARN_COUNT=$((WARN_COUNT + 1)) ;;
    FAIL) FAIL_COUNT=$((FAIL_COUNT + 1)) ;;
  esac
}

find_adb() {
  if [ -n "$ADB_PARAM" ]; then
    if [ -x "$ADB_PARAM" ] || [ -f "$ADB_PARAM" ]; then
      echo "$ADB_PARAM"
      return 0
    fi
    return 1
  fi
  if command -v adb >/dev/null 2>&1; then
    command -v adb
    return 0
  fi
  for c in "$ANDROID_HOME/platform-tools/adb" "$ANDROID_SDK_ROOT/platform-tools/adb" \
           "$HOME/Library/Android/sdk/platform-tools/adb" \
           "$HOME/Android/Sdk/platform-tools/adb" \
           "/usr/local/share/android-sdk/platform-tools/adb" \
           "/opt/android-sdk/platform-tools/adb"; do
    if [ -n "$c" ] && [ -x "$c" ]; then
      printf '%s\n' "$c"
      return 0
    fi
  done
  return 1
}

is_interactive() {
  [ -t 0 ]
}

prompt_plain() {
  if ! is_interactive; then
    return 0
  fi
  say "$C_YELLOW" "    $1" "$C_RESET" >&2
  REPLY=""
  read -r REPLY
  echo "$REPLY" | sed 's/[[:space:]]*$//'
}

prompt_secret() {
  if ! is_interactive; then
    return 0
  fi
  say "$C_YELLOW" "    $1" "$C_RESET" >&2
  REPLY=""
  read -r -s REPLY
  echo >&2
  echo "$REPLY" | sed 's/[[:space:]]*$//'
}

split_host() {
  echo "$1" | awk -F: 'NF>=2 {print $1}'
}

split_port() {
  echo "$1" | awk -F: 'NF>=2 {print $NF}'
}

mdns_discover() {
  MDNS_OUT=$(ad mdns services 2>&1)
  MDNS_RC=$?
  MDNS_PAIR_ADDR=""
  MDNS_CONNECT_ADDR=""
  if [ "$MDNS_RC" -ne 0 ]; then
    say "$C_YELLOW" "    adb mdns services 不可用（adb 版本过旧或无线调试未开启）" "$C_RESET"
    return 1
  fi
  MDNS_PAIR_ADDR=$(echo "$MDNS_OUT" | awk '$2 ~ /pairing/ {print $3; exit}')
  MDNS_CONNECT_ADDR=$(echo "$MDNS_OUT" | awk '$2 ~ /connect/ {print $3; exit}')
  if [ -z "$MDNS_PAIR_ADDR" ] && [ -z "$MDNS_CONNECT_ADDR" ]; then
    say "$C_YELLOW" "    mDNS 未发现无线调试服务（防火墙/AP 隔离/无线调试未开启）" "$C_RESET"
    return 1
  fi
  say "$C_GRAY" "    mDNS 发现：" "$C_RESET"
  echo "$MDNS_OUT" | sed 's/^/      /'
  return 0
}

wireless_diagnostics() {
  say ""
  say "$C_YELLOW" "无线 ADB 失败诊断（逐条排查）：" "$C_RESET"
  say "  1) 手机：开发者选项 → 无线调试 是否开启；与 PC 是否在同一 Wi-Fi（避免访客网络/AP 隔离）。"
  say "  2) 网络：关闭 VPN/代理；公司/酒店网络常禁止设备互访，改用手机热点或家用路由。"
  say "  3) mDNS 被拦：Linux 可用 avahi-browse 验证；也可手动传 --host/--pair-port/--port 跳过发现。"
  say "  4) adb 版本：adb version 需 platform-tools 30+（adb pair 依赖）；旧版请升级。"
  say "  5) 配对码：一次性且约 1 分钟有效；关闭「使用配对码配对设备」弹窗后重开可刷新。"
  say "  6) 端口变化：每次开关无线调试，连接端口都会变；以手机「无线调试」主界面显示为准。"
  say "  7) 端口占用：adb kill-server 后重试；macOS/Linux 检查 5037：lsof -i :5037"
  say "  8) Android 10 及以下无「无线调试」：先 USB 连接执行 adb tcpip 5555，再 adb connect <手机IP>:5555。"
  say "  9) 手动复现：adb mdns services；adb pair <IP>:<配对端口> <配对码>；adb connect <IP>:<连接端口>；adb devices"
  say "$C_GRAY" "  安全：配对码只用于本次配对，脚本不保存；请仅在可信局域网使用，完成后可在开发者选项关闭无线调试。" "$C_RESET"
}

wireless_fail() {
  say "$C_RED" "    [FAIL] $1" "$C_RESET"
  wireless_diagnostics
  exit 5
}

resolve_wireless() {
  say "$C_GRAY" "    无线模式：mDNS 发现 → 配对 → 连接 → 等待上线" "$C_RESET"
  mdns_discover
  W_MDNS_HOST=""
  W_MDNS_PAIR_PORT=""
  W_MDNS_CONNECT_PORT=""
  if [ -n "$MDNS_PAIR_ADDR" ]; then
    W_MDNS_HOST=$(split_host "$MDNS_PAIR_ADDR")
    W_MDNS_PAIR_PORT=$(split_port "$MDNS_PAIR_ADDR")
  fi
  if [ -n "$MDNS_CONNECT_ADDR" ]; then
    if [ -z "$W_MDNS_HOST" ]; then W_MDNS_HOST=$(split_host "$MDNS_CONNECT_ADDR"); fi
    W_MDNS_CONNECT_PORT=$(split_port "$MDNS_CONNECT_ADDR")
  fi

  W_HOST="$HOST_PARAM"
  if [ -z "$W_HOST" ]; then W_HOST="$W_MDNS_HOST"; fi
  if [ -z "$W_HOST" ]; then
    W_HOST=$(prompt_plain "请输入手机「无线调试」页面显示的 IP（例如 192.168.1.23）：")
  fi
  if [ -z "$W_HOST" ]; then
    wireless_fail "未能确定手机 IP。非交互环境请用 --host <IP> 指定。"
  fi

  W_NEED_PAIR=1
  if [ -z "$PAIR_PORT_PARAM" ] && [ -z "$PAIR_CODE_PARAM" ] && [ -z "$W_MDNS_PAIR_PORT" ]; then
    W_NEED_PAIR=0
    say "$C_GRAY" "    未发现配对服务（可能此前已配对），跳过配对直接连接。" "$C_RESET"
  fi

  if [ "$W_NEED_PAIR" -eq 1 ]; then
    W_PAIR_PORT="$PAIR_PORT_PARAM"
    if [ -z "$W_PAIR_PORT" ]; then W_PAIR_PORT="$W_MDNS_PAIR_PORT"; fi
    if [ -z "$W_PAIR_PORT" ]; then
      W_PAIR_PORT=$(prompt_plain "请输入配对端口（手机「使用配对码配对设备」弹窗中 IP:端口 的端口）：")
    fi
    if [ -z "$W_PAIR_PORT" ]; then
      wireless_fail "未能确定配对端口。非交互环境请用 --pair-port <端口> --pair-code <6位配对码> 重试。"
    fi
    W_PAIR_CODE="$PAIR_CODE_PARAM"
    if [ -z "$W_PAIR_CODE" ]; then
      W_PAIR_CODE=$(prompt_secret "请输入手机上的 6 位配对码（输入不回显）：")
    fi
    if [ -z "$W_PAIR_CODE" ]; then
      wireless_fail "缺少配对码。非交互环境（CI/管道）请用 --pair-code <6位配对码> 传入（一次性有效，显示在手机配对弹窗中）。"
    fi
    W_PAIR_TARGET="$W_HOST:$W_PAIR_PORT"
    show_cmd pair "$W_PAIR_TARGET" "<配对码>"
    run_adb pair "$W_PAIR_TARGET" "$W_PAIR_CODE"
    print_out
    case "$RUN_OUT" in
      *uccess*) say "$C_GREEN" "    [OK] 配对成功" "$C_RESET" ;;
      *"unknown command"*|*"usage: adb"*)
        wireless_fail "当前 adb 不支持 adb pair（需要 platform-tools 30+），请升级后重试。" ;;
      *)
        wireless_fail "配对失败：配对码错误或已过期（一次性、约 1 分钟有效），请关闭手机配对弹窗后重开并用新码重试。" ;;
    esac
  fi

  W_CONNECT_PORT="$PORT_PARAM"
  if [ -z "$W_CONNECT_PORT" ]; then W_CONNECT_PORT="$W_MDNS_CONNECT_PORT"; fi
  if [ -z "$W_CONNECT_PORT" ]; then
    W_CONNECT_ENDPOINT=$(prompt_plain "请输入手机「无线调试」主界面显示的 IP:端口（如 192.168.1.23:37123）：")
    if [ -n "$W_CONNECT_ENDPOINT" ]; then
      W_CONNECT_PORT=$(split_port "$W_CONNECT_ENDPOINT")
      W_HOST_TMP=$(split_host "$W_CONNECT_ENDPOINT")
      if [ -n "$W_HOST_TMP" ]; then W_HOST="$W_HOST_TMP"; fi
    fi
  fi
  if [ -z "$W_CONNECT_PORT" ]; then
    wireless_fail "未能确定连接端口。非交互环境请用 --port <端口> 重试（Android 10- 默认 5555）。"
  fi

  W_ENDPOINT="$W_HOST:$W_CONNECT_PORT"
  show_cmd connect "$W_ENDPOINT"
  run_adb connect "$W_ENDPOINT"
  print_out
  case "$RUN_OUT" in
    *"connected to"*|*"already connected"*) ;;
    *) wireless_fail "adb connect $W_ENDPOINT 失败：$RUN_OUT" ;;
  esac

  i=0
  while [ "$i" -le "$WAIT_SECONDS" ]; do
    run_adb devices
    if echo "$RUN_OUT" | grep -q "^$W_ENDPOINT"; then
      say "$C_GREEN" "    [OK] 无线设备已上线：$W_ENDPOINT" "$C_RESET"
      SERIAL="$W_ENDPOINT"
      W_MODE_TEXT="无线 ADB（配对 + 连接）"
      return 0
    fi
    sleep 1
    i=$((i + 1))
  done
  wireless_fail "adb connect 成功但设备 $W_ENDPOINT 未上线（adb devices 无 device 状态）。"
}

ad() {
  if [ -n "$SERIAL" ]; then
    "$ADB_BIN" -s "$SERIAL" "$@"
  else
    "$ADB_BIN" "$@"
  fi
}

RUN_OUT=""
RUN_RC=0

run_adb() {
  RUN_OUT=$(ad "$@" 2>&1)
  RUN_RC=$?
}

show_cmd() {
  if [ -n "$SERIAL" ]; then
    say "$C_GRAY" "    \$ adb -s $SERIAL $*" "$C_RESET"
  else
    say "$C_GRAY" "    \$ adb $*" "$C_RESET"
  fi
}

print_out() {
  if [ -n "$RUN_OUT" ]; then
    echo "$RUN_OUT" | sed 's/^/      /'
  fi
}

count() {
  if [ -z "$1" ]; then
    echo 0
  else
    echo "$1" | awk 'NF>0' | wc -l | tr -d ' '
  fi
}

device_snapshot() {
  SNAP_OUT=$(ad devices 2>&1)
  SNAP_RC=$?
  SNAP_LIST=$(echo "$SNAP_OUT" | awk 'NF>=2 && $0 !~ /^List of devices/ && $0 !~ /^[*]/ && $2 ~ /^(device|unauthorized|offline|recovery|sideload|bootloader)$/ {print $1 " " $2}')
  ONLINE=$(echo "$SNAP_LIST" | awk '$2=="device" {print $1}')
  UNAUTH=$(echo "$SNAP_LIST" | awk '$2=="unauthorized" {print $1}')
  OFFLINE=$(echo "$SNAP_LIST" | awk '$2=="offline" {print $1}')
}

resolve_device() {
  DEADLINE=$((SECONDS + WAIT_SECONDS))
  LAST_HINT=""
  while :; do
    device_snapshot
    if [ "$SNAP_RC" -ne 0 ]; then
      say "$C_RED" "    [FAIL] 执行 adb devices 失败（退出码 $SNAP_RC）" "$C_RESET"
      print_out
      exit 4
    fi
    N_TOTAL=$(count "$SNAP_LIST")
    N_ONLINE=$(count "$ONLINE")
    N_UNAUTH=$(count "$UNAUTH")
    N_OFFLINE=$(count "$OFFLINE")

    if [ -n "$SERIAL" ]; then
      if echo "$SNAP_LIST" | grep -q "^$SERIAL device$"; then
        return 0
      fi
      if [ "$N_TOTAL" -gt 0 ] && ! echo "$SNAP_LIST" | grep -q "^$SERIAL "; then
        say "$C_RED" "    [FAIL] 指定序列号 $SERIAL 不在设备列表中" "$C_RESET"
        echo "$SNAP_LIST" | sed 's/^/      /'
        say "    提示：adb devices 第一列即序列号；去掉 --serial 可自动选择唯一设备。"
        exit 4
      fi
    else
      if [ "$N_TOTAL" -eq 1 ] && [ "$N_ONLINE" -eq 1 ]; then
        SERIAL=$(echo "$ONLINE" | head -n 1)
        return 0
      fi
      if [ "$N_TOTAL" -gt 1 ]; then
        say "$C_RED" "    [FAIL] 检测到多台设备，无法自动选择" "$C_RESET"
        echo "$SNAP_LIST" | sed 's/^/      /'
        say "    请用 --serial <序列号> 指定目标设备。"
        exit 4
      fi
    fi

    HINT="尚未检测到设备：请用 USB 数据线连接手机，进入「开发者选项」打开「USB 调试」，并在手机上允许调试授权。"
    if [ "$N_UNAUTH" -gt 0 ]; then
      HINT="设备已连接但未授权（unauthorized）：请解锁手机，在「允许 USB 调试吗？」弹窗点「允许」。"
    elif [ "$N_OFFLINE" -gt 0 ]; then
      HINT="设备状态为 offline：请重新插拔数据线；如仍失败先执行 adb kill-server，再重新运行本脚本。"
    elif [ -n "$SERIAL" ]; then
      HINT="等待指定设备 $SERIAL 就绪……"
    fi
    if [ "$HINT" != "$LAST_HINT" ]; then
      say "$C_YELLOW" "    $HINT" "$C_RESET"
      LAST_HINT="$HINT"
    fi
    if [ "$SECONDS" -ge "$DEADLINE" ]; then
      say "$C_RED" "    [FAIL] 等待设备超时（$WAIT_SECONDS 秒）" "$C_RESET"
      say "    adb devices 输出："
      print_out
      exit 4
    fi
    sleep 1
  done
}

step_run() {
  ID="$1"
  MODE="$2"
  NAME="$3"
  shift 3
  step_title "$ID" "$NAME"
  show_cmd "$@"
  run_adb "$@"
  print_out
  if [ "$RUN_RC" -eq 0 ]; then
    say "$C_GREEN" "    [OK]" "$C_RESET"
    record OK "$NAME"
    return 0
  fi
  case "$MODE" in
    IGNORE)
      say "$C_GRAY" "    [SKIP] 该系统/ROM 不支持此步骤，可忽略" "$C_RESET"
      record SKIP "$NAME"
      return 1 ;;
    WARN)
      say "$C_YELLOW" "    [WARN] 退出码 $RUN_RC（非致命）" "$C_RESET"
      record WARN "$NAME"
      return 1 ;;
    *)
      say "$C_RED" "    [FAIL] 退出码 $RUN_RC" "$C_RESET"
      record FAIL "$NAME"
      return 1 ;;
  esac
}

step_accessibility() {
  step_title "5/8" "无障碍服务：音量键拦截（合并写入 enabled_accessibility_services）"
  show_cmd shell settings get secure enabled_accessibility_services
  run_adb shell settings get secure enabled_accessibility_services
  print_out
  if [ "$RUN_RC" -ne 0 ]; then
    say "$C_RED" "    [FAIL] 读取无障碍设置失败（退出码 $RUN_RC）" "$C_RESET"
    record FAIL "无障碍服务合并写入"
    return 1
  fi

  CUR=$(echo "$RUN_OUT" | head -n 1 | sed 's/[[:space:]]*$//')
  if [ "$CUR" = "null" ]; then
    CUR=""
  fi
  REL_COMPONENT="$PKG/.core.KeyFilterService"

  case ":$CUR:" in
    *":$ACC_COMPONENT:"*)
      say "$C_GRAY" "    [SKIP] 无障碍服务已在列表中（幂等，无需重复写入）" "$C_RESET"
      record SKIP "无障碍服务合并写入"
      return 0 ;;
    *":$REL_COMPONENT:"*)
      say "$C_GRAY" "    [SKIP] 无障碍服务已在列表中（相对类名形式）" "$C_RESET"
      record SKIP "无障碍服务合并写入"
      return 0 ;;
  esac

  if [ -z "$CUR" ]; then
    MERGED="$ACC_COMPONENT"
  else
    MERGED="$CUR:$ACC_COMPONENT"
  fi

  show_cmd shell settings put secure enabled_accessibility_services "$MERGED"
  run_adb shell settings put secure enabled_accessibility_services "$MERGED"
  print_out
  if [ "$RUN_RC" -ne 0 ]; then
    say "$C_RED" "    [FAIL] 写入失败（退出码 $RUN_RC）" "$C_RESET"
    record FAIL "无障碍服务合并写入"
    return 1
  fi

  run_adb shell settings get secure enabled_accessibility_services
  case "$(echo "$RUN_OUT" | head -n 1)" in
    *"$ACC_COMPONENT"*)
      say "$C_GREEN" "    [OK] 已写入：$MERGED" "$C_RESET"
      record OK "无障碍服务合并写入"
      return 0 ;;
  esac
  say "$C_RED" "    [FAIL] 写入后回读未包含目标服务" "$C_RESET"
  record FAIL "无障碍服务合并写入"
  return 1
}

step_deviceidle() {
  step_title "7/8" "电池优化白名单（deviceidle whitelist）"
  show_cmd shell cmd deviceidle whitelist "+$PKG"
  run_adb shell cmd deviceidle whitelist "+$PKG"
  print_out
  if [ "$RUN_RC" -eq 0 ]; then
    say "$C_GREEN" "    [OK]" "$C_RESET"
    record OK "电池优化白名单"
    return 0
  fi
  say "$C_YELLOW" "    主命令不可用，回退：dumpsys deviceidle whitelist +$PKG" "$C_RESET"
  show_cmd shell dumpsys deviceidle whitelist "+$PKG"
  run_adb shell dumpsys deviceidle whitelist "+$PKG"
  print_out
  if [ "$RUN_RC" -eq 0 ]; then
    say "$C_GREEN" "    [OK]（回退命令成功）" "$C_RESET"
    record OK "电池优化白名单"
  else
    say "$C_YELLOW" "    [WARN] 自动白名单失败（退出码 $RUN_RC）" "$C_RESET"
    say "    手动处理：设置 → 应用 → 静音者 → 电池 → 无限制"
    record WARN "电池优化白名单"
  fi
}

step_launch() {
  step_title "8/8" "启动 MainActivity"
  if [ "$NO_LAUNCH" -eq 1 ]; then
    say "$C_GRAY" "    [SKIP] 已指定 --no-launch" "$C_RESET"
    record SKIP "启动 MainActivity"
    return 0
  fi
  show_cmd shell am start -n "$MAIN_ACTIVITY"
  run_adb shell am start -n "$MAIN_ACTIVITY"
  print_out
  case "$RUN_OUT" in
    *Error*|*Exception*|*"does not exist"*)
      say "$C_YELLOW" "    [WARN] 启动未确认成功，请手动点桌面图标打开「静音者」" "$C_RESET"
      say "    HyperOS/MIUI 需允许「后台弹出界面」「自启动」。"
      record WARN "启动 MainActivity" ;;
    *)
      if [ "$RUN_RC" -eq 0 ]; then
        say "$C_GREEN" "    [OK]" "$C_RESET"
        record OK "启动 MainActivity"
      else
        say "$C_YELLOW" "    [WARN] 退出码 $RUN_RC，请手动打开 App" "$C_RESET"
        record WARN "启动 MainActivity"
      fi ;;
  esac
}

# ---------------------------------------------------------------------------
# 参数解析
# ---------------------------------------------------------------------------
while [ $# -gt 0 ]; do
  case "$1" in
    -s|--serial)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      SERIAL="$2"; shift 2 ;;
    -a|--apk)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      APK="$2"; shift 2 ;;
    -w|--wait)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      WAIT_SECONDS="$2"; shift 2 ;;
    --wireless)
      WIRELESS_FORCE=1; shift ;;
    --usb)
      USB_FORCE=1; shift ;;
    --host|--ip)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      HOST_PARAM="$2"; shift 2 ;;
    --pair-port)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      PAIR_PORT_PARAM="$2"; shift 2 ;;
    --pair-code)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      PAIR_CODE_PARAM="$2"; shift 2 ;;
    --port|--connect-port)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      PORT_PARAM="$2"; shift 2 ;;
    --adb)
      if [ $# -lt 2 ]; then say "错误：$1 需要一个值"; exit 64; fi
      ADB_PARAM="$2"; shift 2 ;;
    --no-launch)
      NO_LAUNCH=1; shift ;;
    -h|--help)
      usage; exit 0 ;;
    *)
      say "错误：未知参数 $1"
      usage
      exit 64 ;;
  esac
done

if [ "$WIRELESS_FORCE" -eq 1 ] && [ "$USB_FORCE" -eq 1 ]; then
  say "错误：--wireless 与 --usb 不能同时使用"
  exit 64
fi

case "$WAIT_SECONDS" in
  ''|*[!0-9]*) say "错误：--wait 需要整数秒"; exit 64 ;;
esac

# ---------------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------------
say ""
say "$C_CYAN" "============================================================" "$C_RESET"
say "$C_CYAN" "  静音者 SoundKiller · PC 端 ADB 一键授权（无线 ADB 优先）" "$C_RESET"
say "  包名：$PKG    脚本可重复执行（幂等）"
say "  默认无线配对；--usb 走 USB/已连接设备；--serial 指定设备"
say "$C_CYAN" "============================================================" "$C_RESET"

ADB_FOUND=$(find_adb)
if [ -z "$ADB_FOUND" ]; then
  say "$C_RED" "[FAIL] 未找到 adb" "$C_RESET"
  say "  请安装 Android SDK Platform-Tools 并加入 PATH，或设置 ANDROID_HOME。"
  exit 3
fi
ADB_BIN="$ADB_FOUND"
say "$C_GRAY" "adb：$ADB_BIN" "$C_RESET"

say ""
say "$C_CYAN" "[设备] 选择目标设备（默认无线优先）" "$C_RESET"

if [ -n "$SERIAL" ]; then
  if echo "$SERIAL" | grep -q ":"; then
    say "$C_GRAY" "    检测到 host:port 形式，先尝试 adb connect $SERIAL" "$C_RESET"
    run_adb connect "$SERIAL"
    print_out
  fi
  resolve_device
  say "$C_GREEN" "    [OK] 目标设备：$SERIAL（--serial 指定）" "$C_RESET"
else
  run_adb devices
  DEVICE_SCAN="$RUN_OUT"
  ONLINE_COUNT=$(echo "$DEVICE_SCAN" | awk '$2=="device" {print $1}' | wc -l | tr -d ' ')
  if [ "$ONLINE_COUNT" -gt 1 ]; then
    say "$C_RED" "    [FAIL] 检测到多台在线设备，无法自动选择" "$C_RESET"
    echo "$DEVICE_SCAN" | sed 's/^/      /'
    say "    请用 --serial <序列号> 指定目标设备。"
    exit 4
  fi
  SINGLE_LINE=$(echo "$DEVICE_SCAN" | awk '$2=="device" {print $1}')
  REUSE=1
  if [ "$WIRELESS_FORCE" -eq 1 ]; then
    case "$SINGLE_LINE" in
      *:*) REUSE=1 ;;
      *) REUSE=0 ;;
    esac
  fi
  if [ "$REUSE" -eq 1 ] && [ -n "$SINGLE_LINE" ]; then
    SERIAL="$SINGLE_LINE"
    say "$C_GREEN" "    [OK] 复用已连接设备：$SERIAL" "$C_RESET"
  elif [ "$USB_FORCE" -eq 1 ]; then
    resolve_device
    say "$C_GREEN" "    [OK] 目标设备（--usb）：$SERIAL" "$C_RESET"
  else
    resolve_wireless
    say "$C_GREEN" "    [OK] 目标设备（$W_MODE_TEXT）：$SERIAL" "$C_RESET"
  fi
fi
say "$C_GRAY" "    安全提示：配对码一次性有效，脚本不保存；请仅在可信局域网使用，完成后可在开发者选项关闭无线调试。" "$C_RESET"

run_adb shell getprop ro.product.model
MODEL=$(echo "$RUN_OUT" | head -n 1)
run_adb shell getprop ro.build.version.sdk
SDK=$(echo "$RUN_OUT" | tr -cd '0-9')
if [ -n "$MODEL" ]; then
  say "    机型：$MODEL，Android API：$SDK"
fi

# --- 1/8 安装检查 -----------------------------------------------------------
step_title "1/8" "检查应用安装状态（$PKG）"
show_cmd shell pm path "$PKG"
run_adb shell pm path "$PKG"
print_out
case "$RUN_OUT" in
  *package:*)
    say "$C_GREEN" "    [OK] 已安装" "$C_RESET"
    record OK "检查/安装应用" ;;
  *)
    say "$C_YELLOW" "    [WARN] 未检测到已安装的 $PKG" "$C_RESET"
    if [ -z "$APK" ]; then
      say "$C_RED" "    [FAIL] 应用未安装，且未提供 --apk" "$C_RESET"
      say "    请先构建 APK：./gradlew assembleRelease（或 assembleDebug）"
      say "    然后：bash scripts/provision-adb.sh --apk app/build/outputs/apk/release/app-release.apk"
      record FAIL "检查/安装应用"
      exit 2
    fi
    if [ ! -f "$APK" ]; then
      say "$C_RED" "    [FAIL] APK 不存在：$APK" "$C_RESET"
      record FAIL "检查/安装应用"
      exit 2
    fi
    say "    安装 APK：$APK"
    show_cmd install -r -g "$APK"
    run_adb install -r -g "$APK"
    print_out
    case "$RUN_OUT" in
      *Success*)
        say "$C_GREEN" "    [OK] 安装成功" "$C_RESET"
        record OK "检查/安装应用" ;;
      *)
        say "$C_RED" "    [FAIL] 安装失败（退出码 $RUN_RC）" "$C_RESET"
        case "$RUN_OUT" in
          *INSTALL_FAILED_UPDATE_INCOMPATIBLE*|*"signatures do not match"*)
            say "    签名不一致：需先在手机上卸载旧版 $PKG，再重新运行。" ;;
        esac
        record FAIL "检查/安装应用"
        exit 2 ;;
    esac
    i=0
    while [ "$i" -lt 15 ]; do
      run_adb shell pm path "$PKG"
      case "$RUN_OUT" in *package:*) break ;; esac
      sleep 1
      i=$((i + 1))
    done ;;
esac

# --- 2/8 通知权限 -----------------------------------------------------------
if [ -n "$SDK" ] && [ "$SDK" -lt 33 ]; then
  step_title "2/8" "通知权限 POST_NOTIFICATIONS（Android 13+）"
  say "$C_GRAY" "    [SKIP] Android API $SDK 低于 33，无该运行时权限" "$C_RESET"
  record SKIP "通知权限 POST_NOTIFICATIONS"
else
  step_run "2/8" IGNORE "通知权限 POST_NOTIFICATIONS" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
fi

# --- 3/8 WRITE_SETTINGS -----------------------------------------------------
step_run "3/8" FAIL "WRITE_SETTINGS 特殊权限（appops write_settings allow）" shell appops set "$PKG" android:write_settings allow
if [ "$RUN_RC" -ne 0 ]; then
  say "    手动处理：设置 → 应用 → 静音者 → 特殊权限 → 修改系统设置 → 允许"
fi

# --- 4/8 勿扰访问 -----------------------------------------------------------
step_run "4/8" WARN "勿扰访问权限（cmd notification allow_dnd）" shell cmd notification allow_dnd "$PKG"
if [ "$RUN_RC" -ne 0 ]; then
  say "    手动处理：设置 → 通知 → 勿扰访问（通知使用权）→ 允许「静音者」"
fi

# --- 5/8 无障碍服务合并 -----------------------------------------------------
step_accessibility

# --- 6/8 无障碍总开关 -------------------------------------------------------
step_run "6/8" WARN "无障碍总开关（accessibility_enabled=1）" shell settings put secure accessibility_enabled 1
if [ "$RUN_RC" -ne 0 ]; then
  say "    手动处理：设置 → 无障碍 → 打开「静音者 · 音量键拦截」"
fi

# --- 7/8 电池白名单 ---------------------------------------------------------
step_deviceidle

# --- 8/8 启动 App -----------------------------------------------------------
step_launch

# ---------------------------------------------------------------------------
# 汇总
# ---------------------------------------------------------------------------
if [ -s "$RESULTS_TMP" ]; then
  say ""
  say "$C_CYAN" "================== 汇总 ==================" "$C_RESET"
  while IFS='|' read -r ST NAME; do
    COLOR=""
    case "$ST" in
      OK) COLOR="$C_GREEN" ;;
      SKIP) COLOR="$C_GRAY" ;;
      WARN) COLOR="$C_YELLOW" ;;
      FAIL) COLOR="$C_RED" ;;
    esac
    say "  " "$COLOR" "[$ST]" "$C_RESET" " " "$NAME"
  done < "$RESULTS_TMP"
  say "  OK=$OK_COUNT  SKIP=$SKIP_COUNT  WARN=$WARN_COUNT  FAIL=$FAIL_COUNT"
  say "$C_CYAN" "==========================================" "$C_RESET"
fi

say ""
if [ "$FAIL_COUNT" -gt 0 ]; then
  say "下一步：请先修复上面标记 [FAIL] 的步骤，然后重新运行本脚本（所有步骤幂等，可安全重复执行）。"
  exit 1
fi

say "下一步：在手机 App 内打开总开关"
say "  1. 在手机桌面打开「静音者」（脚本已尝试启动 MainActivity）。"
say "  2. 打开总开关，确认状态面板显示前台服务已运行。"
say "  3. 首次使用建议点一次「诊断」逐项确认；用严格/核弹模式时，先在 App 内授予 Root 再点「一键 Root 部署」。"
say "  4. 若音量键拦截未生效：设置 → 无障碍 → 关闭再打开「静音者 · 音量键拦截」，或重启 App。"
exit 0
