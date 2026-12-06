package com.soundkiller.core;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

/**
 * 系统设置层面的声音/触感开关。应用自身有 WRITE_SETTINGS 时写 system 命名空间；
 * global / secure 命名空间由 RootOps 用 root 批量写。
 */
public final class SettingsGuard {

    /** system 命名空间里所有会发声/振动的开关，统一置 0。 */
    public static final String[] SYSTEM_KEYS = {
            "vibrate_on",
            "haptic_feedback_enabled",
            "vibrate_when_ringing",
            "sound_effects_enabled",
            "dtmf_tone",
            "dtmf_tone_type",
            "lockscreen_sounds_enabled",
            "lockscreen_sound_effects_enabled",
            "touch_sounds_enabled",
            "charging_sounds_enabled",
            "charging_vibration_enabled",
            "power_sounds_enabled",
            "volume_music",
            "volume_ring",
            "volume_alarm",
            "volume_notification",
            "volume_system",
            "volume_voice",
            "volume_a11y",          // AOSP 键名（volume_accessibility 不存在）
            "volume_assistant",
            "volume_bluetooth_sco",
            "volume_dtmf"
    };

    /** global 命名空间（需 root / WRITE_SECURE_SETTINGS）。 */
    public static final String[] GLOBAL_KEYS = {
            "vibrate_on",
            "low_battery_sound",
            "charging_sounds_enabled",
            "power_sounds_enabled",
            "dock_sounds_enabled"
    };

    private SettingsGuard() {}

    /** 首次开启前记录原始值（只记录一次）。 */
    public static void snapshot(Context c, Prefs p) {
        if (p.snapSettings() != null) return;
        StringBuilder sb = new StringBuilder();
        ContentResolver cr = c.getContentResolver();
        for (String k : SYSTEM_KEYS) {
            try {
                int v = Settings.System.getInt(cr, k, Integer.MIN_VALUE);
                if (v != Integer.MIN_VALUE) sb.append("system|").append(k).append('|').append(v).append('\n');
            } catch (Throwable ignored) {}
        }
        for (String k : GLOBAL_KEYS) {
            try {
                int v = Settings.Global.getInt(cr, k, Integer.MIN_VALUE);
                if (v != Integer.MIN_VALUE) sb.append("global|").append(k).append('|').append(v).append('\n');
            } catch (Throwable ignored) {}
        }
        p.setSnapSettings(sb.toString());
    }

    /** 应用层可做的部分（需要 WRITE_SETTINGS）。只动本来就存在的键，避免制造垃圾键；返回改动条数。 */
    public static int applyApp(Context c, Prefs p) {
        if (!Settings.System.canWrite(c)) return 0;
        snapshot(c, p);
        ContentResolver cr = c.getContentResolver();
        int changed = 0;
        for (String k : SYSTEM_KEYS) {
            try {
                int v = Settings.System.getInt(cr, k, Integer.MIN_VALUE);
                if (v != Integer.MIN_VALUE && v != 0) {
                    Settings.System.putInt(cr, k, 0);
                    changed++;
                }
            } catch (Throwable ignored) {}
        }
        return changed;
    }

    /** 设备上真实存在的 system 键（用于 root 批量写，避免 settings put 创建无效键）。 */
    public static String[] existingSystemKeys(Context c) {
        ContentResolver cr = c.getContentResolver();
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String k : SYSTEM_KEYS) {
            try {
                if (Settings.System.getInt(cr, k, Integer.MIN_VALUE) != Integer.MIN_VALUE) out.add(k);
            } catch (Throwable ignored) {}
        }
        return out.toArray(new String[0]);
    }

    public static String[] existingGlobalKeys(Context c) {
        ContentResolver cr = c.getContentResolver();
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String k : GLOBAL_KEYS) {
            try {
                if (Settings.Global.getInt(cr, k, Integer.MIN_VALUE) != Integer.MIN_VALUE) out.add(k);
            } catch (Throwable ignored) {}
        }
        return out.toArray(new String[0]);
    }

    public static void restoreApp(Context c, Prefs p) {
        String snap = p.snapSettings();
        if (snap == null || !Settings.System.canWrite(c)) return;
        ContentResolver cr = c.getContentResolver();
        for (String line : snap.split("\n")) {
            String[] f = line.split("\\|");
            if (f.length != 3 || !"system".equals(f[0])) continue;
            try { Settings.System.putInt(cr, f[1], Integer.parseInt(f[2])); } catch (Throwable ignored) {}
        }
    }

    /** 用 root 恢复 global/system 快照。 */
    public static void restoreRoot(Prefs p) {
        String snap = p.snapSettings();
        if (snap == null || !Su.hasRoot()) return;
        StringBuilder sb = new StringBuilder();
        for (String line : snap.split("\n")) {
            String[] f = line.split("\\|");
            if (f.length != 3) continue;
            sb.append("/system/bin/settings put ").append(f[0]).append(' ').append(f[1]).append(' ').append(f[2]).append('\n');
        }
        if (sb.length() > 0) Su.exec(sb.toString());
    }

    public static Integer readGlobal(Context c, String key) {
        try {
            int v = Settings.Global.getInt(c.getContentResolver(), key, Integer.MIN_VALUE);
            return v == Integer.MIN_VALUE ? null : v;
        } catch (Throwable t) {
            return null;
        }
    }
}