#!/usr/bin/env bash
# 静音者 SoundKiller - mock adb（冒烟测试用，不连真机、不产生任何写操作）
# 场景由 MOCK_ADB_MODE 控制：existing（已有一台设备）/ wireless（mDNS+pair+connect）/ connectfail（connect 失败）
STATE="${MOCK_ADB_STATE:-/tmp/soundkiller-mock-adb.state}"
ACCSTATE="$STATE.acc"
MODE="${MOCK_ADB_MODE:-existing}"

if [ "${1:-}" = "-s" ]; then
  shift
  shift
fi
CMD="${1:-}"
if [ -z "$CMD" ]; then
  exit 0
fi
shift

case "$CMD" in
  version) echo "Android Debug Bridge version 1.0.41" ;;
  start-server|kill-server) ;;
  devices)
    echo "List of devices attached"
    if [ "$MODE" = "existing" ]; then
      echo "MOCKDEVICE device"
    fi
    if [ -f "$STATE" ]; then
      cat "$STATE"
    fi
    ;;
  mdns)
    if [ "${1:-}" = "services" ]; then
      echo "List of discovered mdns services"
      echo "adb-MOCK-1 _adb-tls-pairing._tcp 192.168.1.50:37111"
      echo "adb-MOCK-1 _adb-tls-connect._tcp 192.168.1.50:37123"
    fi
    ;;
  pair) echo "Successfully paired to ${1:-}" ;;
  connect)
    if [ "$MODE" = "connectfail" ]; then
      echo "failed to connect to ${1:-}: Connection refused" >&2
      exit 1
    fi
    echo "${1:-} device" > "$STATE"
    echo "connected to ${1:-}"
    ;;
  install) echo "Success" ;;
  shell)
    SUB="${1:-}"
    case "$SUB" in
      getprop)
        if [ "${2:-}" = "ro.build.version.sdk" ]; then echo 34; else echo "Mock Phone"; fi
        ;;
      pm) echo "package:/data/app/mock/base.apk" ;;
      settings)
        if [ "${2:-}" = "get" ]; then
          if [ -f "$ACCSTATE" ]; then cat "$ACCSTATE"; else echo null; fi
        elif [ "${2:-}" = "put" ] && [ "${4:-}" = "enabled_accessibility_services" ]; then
          echo "${5:-}" > "$ACCSTATE"
        fi
        ;;
      appops|cmd) ;;
      am) echo "Starting: Intent { cmp=com.soundkiller/.MainActivity }" ;;
    esac
    ;;
esac
exit 0
