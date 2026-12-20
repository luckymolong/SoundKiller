package com.soundkiller.core;

import android.app.NotificationManager;
import android.content.Context;
import android.util.Base64;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 所有需要 root 的硬操作：
 *  - 免 UI 授权（WRITE_SETTINGS / 勿扰 / 无障碍 / 电池白名单）
 *  - 批量写 system/global 声音与震动设置（只写设备上真实存在的键）
 *  - 震动硬杀：appops android:vibrate ignore（按原 mode 记录/恢复）+ 停止 vibrator HAL + chmod 0000 sysfs 节点
 *  - audioserver 停止（核弹模式，默认关）
 *  - root 看门狗（App 被杀自动拉起 + 持续压制 + 卸载后自恢复）
 *  - 生成"直接卸载"兜底恢复脚本 /data/local/tmp/soundkiller_restore.sh
 */
public final class RootOps {

    public static final String TMP = "/data/local/tmp/soundkiller";

    private static final String SETTINGS = "/system/bin/settings";

    private RootOps() {}

    // ------------------------------------------------------------------ 基础

    public static String b64(String s) {
        return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    /** 用 root 写文件：优先 base64 管道，失败则回退到 su cat 标准输入。 */
    public static boolean writeRootFile(String path, String content) {
        if (!Su.hasRoot()) return false;
        Su.exec("echo '" + b64(content) + "' | base64 -d > " + path + " 2>/dev/null");
        String size = Su.exec("wc -c < " + path + " 2>/dev/null").trim();
        boolean ok = false;
        try {
            ok = !size.isEmpty()
                    && Integer.parseInt(size) == content.getBytes(StandardCharsets.UTF_8).length;
        } catch (Throwable ignored) {}
        if (!ok) ok = writeViaStdin(path, content);
        return ok;
    }

    private static boolean writeViaStdin(String path, String content) {
        Process proc = null;
        try {
            proc = new ProcessBuilder(Su.suPath(), "-c", "cat > " + path).redirectErrorStream(true).start();
            OutputStream os = proc.getOutputStream();
            os.write(content.getBytes(StandardCharsets.UTF_8));
            os.flush();
            os.close();
            boolean done = proc.waitFor(15, TimeUnit.SECONDS);
            if (!done) { proc.destroyForcibly(); return false; }
            return true;
        } catch (Throwable t) {
            if (proc != null) try { proc.destroyForcibly(); } catch (Throwable ignored) {}
            return false;
        }
    }

    /** 合法的无障碍组件名（包名/类名，防止 su 超时输出污染 setting）。 */
    private static boolean isComponentName(String s) {
        if (s == null) return false;
        int slash = s.indexOf('/');
        if (slash <= 0 || slash >= s.length() - 1) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '/' || ch == '.' || ch == '_' || ch == '$'
                    || (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) continue;
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 授权

    public static boolean provision(Context c, Prefs p) {
        if (!Su.hasRoot()) return false;
        String pkg = c.getPackageName();
        String comp = pkg + "/" + KeyFilterService.class.getName();
        Su.exec("appops set " + pkg + " android:write_settings allow");
        Su.exec("cmd notification allow_dnd " + pkg);
        Su.exec("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS");
        Su.exec("cmd deviceidle whitelist +" + pkg);
        Su.exec("appops set " + pkg + " RUN_IN_BACKGROUND allow");
        Su.exec("appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow");
        ensureAccessibility(comp);
        // 授权后再补拍一次勿扰原始状态（服务 onCreate 的快照可能早于授权）
        RingerGuard.snapshot(c, p);
        p.setRootProvisioned(true);
        Logs.add("Root 部署完成：写入设置 / 勿扰 / 无障碍 / 电池白名单 / 通知 已授权");
        return true;
    }

    public static void ensureAccessibility(String comp) {
        Su.Result r = Su.exec(SETTINGS + " get secure enabled_accessibility_services");
        String cur = r.ok() ? r.trim() : "";
        if (cur.contains("[timeout]") || cur.contains("Error") || cur.contains("Exception")) cur = "";
        if ("null".equals(cur)) cur = "";
        List<String> items = new ArrayList<>();
        for (String s : cur.split(":")) {
            s = s.trim();
            if (isComponentName(s)) items.add(s);
        }
        boolean has = false;
        for (String s : items) if (s.equals(comp) || s.endsWith("KeyFilterService")) has = true;
        if (!has) items.add(comp);
        StringBuilder merged = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) merged.append(':');
            merged.append(items.get(i));
        }
        Su.exec(SETTINGS + " put secure enabled_accessibility_services '" + merged + "'");
        Su.exec(SETTINGS + " put secure accessibility_enabled 1");
    }

    /** 恢复时把本应用从无障碍列表里摘掉（保留其他 App 的服务）。 */
    public static void removeOwnAccessibility() {
        if (!Su.hasRoot()) return;
        Su.Result r = Su.exec(SETTINGS + " get secure enabled_accessibility_services");
        if (!r.ok()) return;
        String cur = r.trim();
        if (cur.contains("[timeout]") || cur.contains("Error") || cur.contains("Exception")) return;
        if ("null".equals(cur)) cur = "";
        List<String> keep = new ArrayList<>();
        for (String s : cur.split(":")) {
            s = s.trim();
            if (!isComponentName(s)) continue;
            if (s.contains("com.soundkiller")) continue;
            keep.add(s);
        }
        if (keep.isEmpty()) {
            Su.exec(SETTINGS + " put secure enabled_accessibility_services ''");
            Su.exec(SETTINGS + " put secure accessibility_enabled 0");
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < keep.size(); i++) {
                if (i > 0) sb.append(':');
                sb.append(keep.get(i));
            }
            Su.exec(SETTINGS + " put secure enabled_accessibility_services '" + sb + "'");
        }
    }

    // ------------------------------------------------------------ 设置硬锁

    public static void applySettings(Context c, Prefs p) {
        if (!Su.hasRoot()) return;
        SettingsGuard.snapshot(c, p);
        StringBuilder sb = new StringBuilder();
        // 只写设备上真实存在的键：settings put 写错键名不报错，只会创建垃圾键
        // 自定义音量模式下跳过 volume_* 键：这些键正是助手/无障碍/通话流的兜底通道，
        // 写 0 会破坏用户设定的目标音量。
        boolean custom = p.customVolumeEnabled();
        for (String k : SettingsGuard.existingSystemKeys(c)) {
            if (custom && k.startsWith("volume_")) continue;
            sb.append(SETTINGS).append(" put system ").append(k).append(" 0\n");
        }
        for (String k : SettingsGuard.existingGlobalKeys(c)) {
            sb.append(SETTINGS).append(" put global ").append(k).append(" 0\n");
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        boolean dnd = nm != null && nm.isNotificationPolicyAccessGranted();
        if (!dnd) {
            if (p.snapZen() == Prefs.UNSET) {
                Integer old = SettingsGuard.readGlobal(c, "zen_mode");
                if (old != null) p.setSnapZen(old);
            }
            // zen_mode 直写只是尽力（部分 ROM 会改回）；cmd notification 才是官方路径
            sb.append(SETTINGS).append(" put global zen_mode 2\n");
            sb.append("/system/bin/cmd notification set_dnd none\n");
        }
        Su.exec(sb.toString());
    }

    // -------------------------------------------------------------- 震动硬杀

    private static final String VIB_HARDEN = """
            T=/data/local/tmp/soundkiller
            : > "$T.vibnodes"
            for d in $(find -L /sys/class /sys/devices/virtual /sys/devices/platform /sys/bus -maxdepth 8 -iname '*vibrat*' 2>/dev/null); do
              if [ -d "$d" ]; then
                find -L "$d" -maxdepth 1 -type f 2>/dev/null >> "$T.vibnodes"
              else
                echo "$d" >> "$T.vibnodes"
              fi
            done
            for f in /sys/class/timed_output/vibrator/enable /sys/class/leds/vibrator/brightness /sys/class/leds/vibrator/duration /sys/class/leds/vibrator/activate /sys/class/leds/vibrator/trigger /sys/devices/virtual/timed_output/vibrator/enable; do
              [ -e "$f" ] && echo "$f" >> "$T.vibnodes"
            done
            sort -u "$T.vibnodes" -o "$T.vibnodes" 2>/dev/null
            [ -f "$T.vibstate" ] || : > "$T.vibstate"
            while read -r f; do
              case "$f" in
                */enable|*/brightness|*/duration|*/activate|*/trigger|*/state|*/gain|*/level)
                  if ! grep -qF "$f|" "$T.vibstate" 2>/dev/null; then
                    m=$(stat -c %a "$f" 2>/dev/null)
                    [ -n "$m" ] && echo "$f|$m" >> "$T.vibstate"
                  fi
                  chmod 0000 "$f" 2>/dev/null
                  echo 0 > "$f" 2>/dev/null
                  ;;
              esac
            done < "$T.vibnodes"
            wc -l < "$T.vibnodes" 2>/dev/null
            """;

    private static final String VIB_RESTORE = """
            T=/data/local/tmp/soundkiller
            if [ -f "$T.vibstate" ]; then
              while IFS='|' read -r f m; do
                [ -z "$f" ] && continue
                case "$m" in 0|00|000|0000|"") m=0644;; esac
                chmod "$m" "$f" 2>/dev/null
              done < "$T.vibstate"
            fi
            if [ -f "$T.vibsvc" ]; then
              while read -r s; do
                [ -n "$s" ] && setprop ctl.start "$s" 2>/dev/null
              done < "$T.vibsvc"
            fi
            rm -f "$T.vibnodes" "$T.vibstate" "$T.vibsvc"
            """;

    private static final String VIB_APPS_HARDEN = """
            T=/data/local/tmp/soundkiller
            [ -f "$T.vibapps" ] || : > "$T.vibapps"
            pm list packages 2>/dev/null | cut -d: -f2 | while read -r p; do
              [ -z "$p" ] && continue
              [ "$p" = "com.soundkiller" ] && continue
              grep -qF "$p|" "$T.vibapps" 2>/dev/null && continue
              cur=$(appops get "$p" android:vibrate 2>/dev/null | head -n 1)
              mode=default
              case "$cur" in
                *": "*) mode=$(echo "$cur" | sed 's/^.*: //' | tr -d '[:space:]') ;;
              esac
              [ -z "$mode" ] && mode=default
              echo "$p|$mode" >> "$T.vibapps"
              appops set "$p" android:vibrate ignore 2>/dev/null
            done
            wc -l < "$T.vibapps" 2>/dev/null
            """;

    private static final String VIB_APPS_RESTORE = """
            T=/data/local/tmp/soundkiller
            if [ -f "$T.vibapps" ]; then
              while IFS='|' read -r p m; do
                [ -z "$p" ] && continue
                [ -z "$m" ] && m=default
                appops set "$p" android:vibrate "$m" 2>/dev/null
              done < "$T.vibapps"
            fi
            rm -f "$T.vibapps"
            """;

    public static String hardenVibrator() {
        if (!Su.hasRoot()) return "无 root";
        Su.exec(VIB_HARDEN);
        List<String> svcs = new ArrayList<>();
        Su.Result props = Su.exec("getprop");
        for (String line : props.out.split("\n")) {
            if (!line.contains("[init.svc.")) continue;
            if (!line.toLowerCase().contains("vibrat")) continue;
            int a = line.indexOf("[init.svc.");
            int b = line.indexOf("]", a);
            if (a < 0 || b <= a) continue;
            String name = line.substring(a + "[init.svc.".length(), b).trim();
            if (!name.isEmpty() && !svcs.contains(name)) svcs.add(name);
        }
        int stopped = 0;
        if (!svcs.isEmpty()) {
            StringBuilder list = new StringBuilder();
            for (String s : svcs) list.append(s).append('\n');
            writeRootFile(TMP + ".vibsvc", list.toString());
            StringBuilder stop = new StringBuilder();
            for (String s : svcs) {
                stop.append("setprop ctl.stop ").append(s).append("\n");
                stopped++;
            }
            Su.exec(stop.toString());
        }
        String count = Su.exec("wc -l < " + TMP + ".vibnodes 2>/dev/null").trim();
        String summary = "震动硬杀：节点=" + (count.isEmpty() ? "?" : count) + " HAL服务=" + stopped;
        Logs.add(summary);
        return summary;
    }

    public static void restoreVibrator() {
        if (!Su.hasRoot()) return;
        Su.exec(VIB_RESTORE);
    }

    /** 框架层振动拦截（appops android:vibrate ignore），增量处理新包，按原 mode 记录。 */
    public static String applyVibrateAppOps() {
        if (!Su.hasRoot()) return "无 root";
        Su.exec(VIB_APPS_HARDEN);
        String count = Su.exec("wc -l < " + TMP + ".vibapps 2>/dev/null").trim();
        return count;
    }

    public static void restoreVibrateAppOps() {
        if (!Su.hasRoot()) return;
        Su.exec(VIB_APPS_RESTORE);
    }

    // -------------------------------------------------------- audioserver

    public static boolean isAudioServerRunning() {
        String s = Su.exec("getprop init.svc.audioserver").trim();
        if ("running".equals(s)) return true;
        return !Su.exec("pidof audioserver").trim().isEmpty();
    }

    public static void stopAudioServer() {
        if (!Su.hasRoot()) return;
        Su.exec("stop audioserver");
        Logs.add("已停止 audioserver（所有声音通路被掐断）");
    }

    public static void startAudioServer() {
        if (!Su.hasRoot()) return;
        Su.exec("start audioserver");
        Logs.add("已恢复 audioserver");
    }

    public static void ensureAudioServerStopped() {
        if (!Su.hasRoot()) return;
        if (isAudioServerRunning()) Su.exec("stop audioserver");
    }

    public static void ensureAudioServerRunning() {
        if (!Su.hasRoot()) return;
        if (!isAudioServerRunning()) Su.exec("start audioserver");
    }

    public static void setExtremeFlag(boolean on) {
        if (!Su.hasRoot()) return;
        if (on) Su.exec("echo 1 > " + TMP + ".extreme");
        else Su.exec("rm -f " + TMP + ".extreme");
    }

    // ------------------------------------------------------------- 蓝牙

    public static int btState() {
        String s = Su.exec(SETTINGS + " get global bluetooth_on").trim();
        return "1".equals(s) ? 1 : 0;
    }

    public static void setBt(boolean on) {
        if (!Su.hasRoot()) return;
        Su.exec("svc bluetooth " + (on ? "enable" : "disable"));
    }

    public static void applyBtPolicy(Prefs p, int mode) {
        if (!Su.hasRoot()) return;
        if (mode >= Prefs.MODE_NUCLEAR && p.killBt()) {
            if (p.snapBt() == Prefs.UNSET) p.setSnapBt(btState());
            if (btState() == 1) setBt(false);
        } else if (p.snapBt() != Prefs.UNSET) {
            if (p.snapBt() == 1) setBt(true);
            p.setSnapBt(Prefs.UNSET);
        }
    }

    // ----------------------------------------------------------- 看门狗

    private static final String WATCH_SCRIPT = """
            #!/system/bin/sh
            T=/data/local/tmp/soundkiller
            PKG=com.soundkiller
            COM=com.soundkiller/com.soundkiller.core.KeyFilterService
            HB=__HB__
            if [ -f "$T.pid" ]; then
              P=$(cat "$T.pid" 2>/dev/null)
              if [ -n "$P" ] && kill -0 "$P" 2>/dev/null; then exit 0; fi
            fi
            echo $$ > "$T.pid"
            if [ -f "$T.log" ]; then
              SZ=$(stat -c %s "$T.log" 2>/dev/null)
              if [ -n "$SZ" ] && [ "$SZ" -gt 65536 ]; then
                tail -c 32768 "$T.log" > "$T.log.tmp" 2>/dev/null
                mv -f "$T.log.tmp" "$T.log" 2>/dev/null
              fi
            fi
            echo "$(date '+%F %T') watchdog start pid=$$" >> "$T.log"
            N=0
            while [ -f "$T.run" ]; do
              NOW=$(date +%s)
              HBTS=0
              if [ -f "$HB" ]; then HBTS=$(stat -c %Y "$HB" 2>/dev/null); fi
              if [ -z "$HBTS" ]; then HBTS=0; fi
              AGE=$((NOW - HBTS))
              ALIVE=0
              if pidof "$PKG" >/dev/null 2>&1; then ALIVE=1; fi
              if [ "$ALIVE" = "0" ] || [ "$AGE" -gt 45 ]; then
                echo "$(date '+%F %T') restart service alive=$ALIVE age=$AGE" >> "$T.log"
                am start-foreground-service --user 0 -n "$PKG/.core.EnforcerService" >/dev/null 2>&1
                sleep 3
              fi
              if [ -f "$T.extreme" ]; then
                if pidof audioserver >/dev/null 2>&1; then
                  stop audioserver
                  echo "$(date '+%F %T') audioserver stopped" >> "$T.log"
                fi
              fi
              if [ -f "$T.vibnodes" ]; then
                while read -r f; do
                  [ -n "$f" ] && echo 0 > "$f" 2>/dev/null
                done < "$T.vibnodes"
              fi
              N=$((N + 1))
              if [ $((N % 15)) -eq 0 ]; then
                if ! pm path "$PKG" >/dev/null 2>&1; then
                  echo "$(date '+%F %T') package missing, running restore script then exit" >> "$T.log"
                  if [ -f "$T"_restore.sh ]; then
                    sh "$T"_restore.sh 2>/dev/null
                  fi
                  if [ -f "$T.vibstate" ]; then
                    while IFS='|' read -r vf vm; do
                      [ -z "$vf" ] && continue
                      case "$vm" in 0|00|000|0000|"") vm=0644;; esac
                      chmod "$vm" "$vf" 2>/dev/null
                    done < "$T.vibstate"
                  fi
                  if [ -f "$T.vibapps" ]; then
                    while IFS='|' read -r vp vm2; do
                      [ -z "$vp" ] && continue
                      [ -z "$vm2" ] && vm2=default
                      appops set "$vp" android:vibrate "$vm2" 2>/dev/null
                    done < "$T.vibapps"
                  fi
                  if [ -f "$T.vibsvc" ]; then
                    while read -r vs; do
                      [ -n "$vs" ] && setprop ctl.start "$vs" 2>/dev/null
                    done < "$T.vibsvc"
                  fi
                  if [ -f "$T.extreme" ]; then
                    start audioserver 2>/dev/null
                  fi
                  rm -f "$T.run" "$T.vibnodes" "$T.vibstate" "$T.vibsvc" "$T.vibapps" "$T.extreme" "$T.nofilter"
                  break
                fi
                if [ ! -f "$T.nofilter" ]; then
                  CUR=$(settings get secure enabled_accessibility_services 2>/dev/null)
                  case ":$CUR:" in
                    *":$COM:"*) ;;
                    *)
                      if [ -z "$CUR" ] || [ "$CUR" = "null" ]; then NEW="$COM"; else NEW="$CUR:$COM"; fi
                      settings put secure enabled_accessibility_services "$NEW"
                      settings put secure accessibility_enabled 1
                      ;;
                  esac
                fi
              fi
              sleep 2
            done
            rm -f "$T.pid"
            """;

    private static final String WATCH_START = """
            T=/data/local/tmp/soundkiller
            echo 1 > "$T.run"
            if [ -f "$T.pid" ]; then
              P=$(cat "$T.pid" 2>/dev/null)
              if [ -n "$P" ] && kill -0 "$P" 2>/dev/null; then exit 0; fi
            fi
            cd /data/local/tmp || exit 0
            nohup /system/bin/sh "$T"_watch.sh >/dev/null 2>&1 &
            """;

    private static final String WATCH_STOP = """
            T=/data/local/tmp/soundkiller
            rm -f "$T.run" "$T.extreme"
            if [ -f "$T.pid" ]; then
              P=$(cat "$T.pid" 2>/dev/null)
              [ -n "$P" ] && kill "$P" 2>/dev/null
            fi
            pkill -f soundkiller_watch.sh 2>/dev/null
            rm -f "$T.pid" "$T"_watch.sh
            """;

    public static void startWatchdog(Context c, Prefs p) {
        if (!Su.hasRoot()) return;
        String hb = c.getFilesDir().getAbsolutePath() + "/heartbeat";
        String script = WATCH_SCRIPT.replace("__HB__", hb);
        if (!writeRootFile(TMP + "_watch.sh", script)) {
            Logs.add("看门狗脚本写入失败（base64 与 stdin 回退均失败），仅保留前台服务守护");
            return;
        }
        Su.exec("chmod 755 " + TMP + "_watch.sh");
        // 用户关掉"音量键拦截"时，看门狗不得再把无障碍服务写回来
        Su.exec(p.filterKeys() ? "rm -f " + TMP + ".nofilter" : "echo 1 > " + TMP + ".nofilter");
        Su.exec(WATCH_START);
    }

    public static void stopWatchdog() {
        if (!Su.hasRoot()) return;
        Su.exec(WATCH_STOP);
    }

    // ---------------------------------------------------- 卸载兜底恢复脚本

    private static final String RESTORE_TEMPLATE = """
            #!/system/bin/sh
            T=/data/local/tmp/soundkiller
            # 1) settings 回写（App 首次开启时的快照）
            __SETTINGS__
            # 2) 勿扰恢复
            __DND__
            # 3) 蓝牙恢复
            __BT__
            # 4) appops 振动恢复（按原 mode）
            if [ -f "$T.vibapps" ]; then
              while IFS='|' read -r p m; do
                [ -z "$p" ] && continue
                [ -z "$m" ] && m=default
                appops set "$p" android:vibrate "$m" 2>/dev/null
              done < "$T.vibapps"
            fi
            # 5) 振动节点权限恢复（拒绝 000/444 这类被我们改过的值）
            if [ -f "$T.vibstate" ]; then
              while IFS='|' read -r f m; do
                [ -z "$f" ] && continue
                case "$m" in 0|00|000|0000|"") m=0644;; esac
                chmod "$m" "$f" 2>/dev/null
              done < "$T.vibstate"
            fi
            if [ -f "$T.vibsvc" ]; then
              while read -r s; do
                [ -n "$s" ] && setprop ctl.start "$s" 2>/dev/null
              done < "$T.vibsvc"
            fi
            if [ -f "$T.extreme" ]; then
              start audioserver 2>/dev/null
            fi
            # 6) 无障碍：只摘掉本应用，保留其他 App 的服务
            CUR=$(settings get secure enabled_accessibility_services 2>/dev/null)
            [ "$CUR" = "null" ] && CUR=""
            NEW=""
            OLDIFS=$IFS
            IFS=:
            for e in $CUR; do
              case "$e" in
                *com.soundkiller*) ;;
                *) [ -n "$e" ] && NEW="$NEW:$e" ;;
              esac
            done
            IFS=$OLDIFS
            NEW=${NEW#:}
            if [ -n "$NEW" ]; then
              settings put secure enabled_accessibility_services "$NEW"
            else
              settings put secure enabled_accessibility_services ''
              settings put secure accessibility_enabled 0
            fi
            # 7) 清理运行时文件
            rm -f "$T.run" "$T.pid" "$T"_watch.sh "$T.extreme" "$T.nofilter" "$T.vibnodes" "$T.vibstate" "$T.vibsvc" "$T.vibapps" "$T"_restore.sh
            """;

    private static String dndCmd(int filter) {
        switch (filter) {
            case 1: return "all";
            case 2: return "priority";
            case 3: return "none";
            case 4: return "alarms";
            default: return null;
        }
    }

    /** 生成"应用被直接卸载"时的兜底恢复脚本（settings / appops / 震动 / 无障碍 / audioserver）。 */
    public static String buildRestoreScript(Prefs p) {
        StringBuilder settings = new StringBuilder();
        String snap = p.snapSettings();
        if (snap != null) {
            for (String line : snap.split("\n")) {
                String[] f = line.split("\\|");
                if (f.length == 3) {
                    settings.append("settings put ").append(f[0]).append(' ').append(f[1]).append(' ').append(f[2]).append('\n');
                }
            }
        }
        String dnd = "";
        if (p.snapDnd() != Prefs.UNSET) {
            String cmd = dndCmd(p.snapDnd());
            if (cmd != null) dnd = "/system/bin/cmd notification set_dnd " + cmd + "\n";
        }
        String bt = p.snapBt() == 1 ? "svc bluetooth enable\n" : "";
        return RESTORE_TEMPLATE.replace("__SETTINGS__", settings.toString())
                .replace("__DND__", dnd)
                .replace("__BT__", bt);
    }

    public static void writeRestoreScript(Prefs p) {
        if (!Su.hasRoot()) return;
        try {
            String script = buildRestoreScript(p);
            if (writeRootFile(TMP + "_restore.sh", script)) {
                Su.exec("chmod 755 " + TMP + "_restore.sh");
            } else {
                Logs.add("卸载兜底恢复脚本写入失败（不影响 App 内恢复）");
            }
        } catch (Throwable t) {
            Logs.add("生成恢复脚本失败: " + t);
        }
    }

    public static void deleteRestoreScript() {
        if (!Su.hasRoot()) return;
        Su.exec("rm -f " + TMP + "_restore.sh");
    }

    // ------------------------------------------------------------- 模式切换清理

    /**
     * 从全静音切到自定义音量时，清掉全静音遗留的 root 痕迹，否则会导致自定义音量出不了声
     * 或被继续压制：恢复 audioserver / 清核弹标记 / 停看门狗 / 恢复振动节点与 appops / 摘无障碍。
     * 注意：不恢复音量与 settings 的 volume_* 值——那由 VolumeController 按用户目标接管。
     */
    public static void cleanupSilenceForCustomVolume(Context c, Prefs p) {
        if (!Su.hasRoot()) return;
        try {
            setExtremeFlag(false);
            // 看门狗会反复 stop audioserver / 写振动节点，必须先停掉
            stopWatchdog();
            ensureAudioServerRunning();
            restoreVibrator();
            restoreVibrateAppOps();
            removeOwnAccessibility();
            p.setSnapBt(Prefs.UNSET);
            Logs.add("已清理全静音残留（audioserver/看门狗/振动/无障碍），切换到自定义音量");
        } catch (Throwable t) {
            Logs.add("切换清理失败: " + t);
        }
    }

    // ------------------------------------------------------------- 综合

    public static void reapply(Context c, Prefs p) {
        if (!Su.hasRoot()) return;
        int mode = p.effectiveMode(true);
        applySettings(c, p);
        if (mode >= Prefs.MODE_STRICT) {
            hardenVibrator();
            applyVibrateAppOps();
            startWatchdog(c, p);
        }
        setExtremeFlag(mode >= Prefs.MODE_NUCLEAR);
        if (mode >= Prefs.MODE_NUCLEAR) ensureAudioServerStopped();
        else ensureAudioServerRunning();
        applyBtPolicy(p, mode);
        writeRestoreScript(p);
    }

    public static void restoreRoot(Context c, Prefs p) {
        if (!Su.hasRoot()) return;
        stopWatchdog();
        removeOwnAccessibility();
        ensureAudioServerRunning();
        if (p.snapBt() != Prefs.UNSET) {
            if (p.snapBt() == 1) setBt(true);
            p.setSnapBt(Prefs.UNSET);
        }
        restoreVibrator();
        restoreVibrateAppOps();
        SettingsGuard.restoreRoot(p);
        if (p.snapDnd() != Prefs.UNSET) {
            String cmd = dndCmd(p.snapDnd());
            if (cmd != null) Su.exec("/system/bin/cmd notification set_dnd " + cmd);
        }
        if (p.snapZen() != Prefs.UNSET) {
            Su.exec(SETTINGS + " put global zen_mode " + p.snapZen());
            p.setSnapZen(Prefs.UNSET);
        }
        deleteRestoreScript();
        Logs.add("Root 侧已恢复：设置 / 震动 / audioserver / 蓝牙 / 勿扰 / 看门狗");
    }

    // ------------------------------------------------------------- 诊断

    public static String diagnose(Context c, Prefs p) {
        StringBuilder sb = new StringBuilder();
        sb.append("设备: ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n');
        sb.append("系统: Android ").append(android.os.Build.VERSION.RELEASE)
                .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n");
        sb.append("Root: ").append(Su.hasRoot() ? "可用" : "不可用").append("  su=").append(Su.suPath()).append('\n');
        sb.append("id: ").append(Su.exec("id").trim()).append('\n');
        sb.append("audioserver: ").append(Su.exec("getprop init.svc.audioserver").trim())
                .append(" pid=").append(Su.exec("pidof audioserver").trim()).append('\n');
        sb.append("vibrator props:\n").append(Su.exec("getprop | grep -i vibrat").trim()).append('\n');
        sb.append("vibrator nodes:\n").append(Su.exec("cat " + TMP + ".vibnodes 2>/dev/null").trim()).append('\n');
        sb.append("vibrator nodes mode:\n").append(Su.exec("cat " + TMP + ".vibstate 2>/dev/null").trim()).append('\n');
        sb.append("vibrator hal stopped:\n").append(Su.exec("cat " + TMP + ".vibsvc 2>/dev/null").trim()).append('\n');
        sb.append("vibrate appops covered: ").append(Su.exec("wc -l < " + TMP + ".vibapps 2>/dev/null").trim()).append('\n');
        sb.append("watchdog pid: ").append(Su.exec("cat " + TMP + ".pid 2>/dev/null").trim()).append('\n');
        sb.append("watchdog log:\n").append(Su.exec("tail -n 15 " + TMP + ".log 2>/dev/null").trim()).append('\n');
        sb.append("restore script: ").append(Su.exec("[ -f " + TMP + "_restore.sh ] && echo yes || echo no").trim()).append('\n');
        sb.append("settings(global):\n")
                .append(Su.exec(SETTINGS + " list global | grep -E 'vibrate|sound|zen_mode|bluetooth_on'").trim()).append('\n');
        sb.append("settings(system):\n")
                .append(Su.exec(SETTINGS + " list system | grep -E 'vibrate|sound|haptic|volume_|dtmf|lockscreen'").trim()).append('\n');
        sb.append("accessibility: ")
                .append(Su.exec(SETTINGS + " get secure enabled_accessibility_services").trim()).append('\n');
        sb.append("appops write_settings: ")
                .append(Su.exec("appops get " + c.getPackageName() + " android:write_settings").trim()).append('\n');
        return sb.toString();
    }
}