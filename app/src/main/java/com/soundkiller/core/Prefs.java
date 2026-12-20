package com.soundkiller.core;

import android.content.Context;
import android.content.SharedPreferences;

/** 所有持久化配置与"原始状态"快照。 */
public final class Prefs {

    public static final int MODE_STANDARD = 0;
    public static final int MODE_STRICT = 1;
    public static final int MODE_NUCLEAR = 2;

    public static final int UNSET = -100;

    private static final String NAME = "sk_prefs";
    private static Prefs sInstance;

    private final SharedPreferences sp;

    private Prefs(Context c) {
        sp = c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static synchronized Prefs get(Context c) {
        if (sInstance == null) sInstance = new Prefs(c);
        return sInstance;
    }

    public boolean enabled() { return sp.getBoolean("enabled", false); }
    public void setEnabled(boolean v) { sp.edit().putBoolean("enabled", v).apply(); }

    public int mode() { return sp.getInt("mode", MODE_STANDARD); }
    public void setMode(int m) {
        int v = Math.max(MODE_STANDARD, Math.min(MODE_NUCLEAR, m));
        sp.edit().putInt("mode", v).apply();
    }
    /** 没有 root 时只可能处于标准模式。 */
    public int effectiveMode(boolean root) { return root ? mode() : MODE_STANDARD; }

    public boolean hardVibrate() { return sp.getBoolean("hard_vibrate", true); }
    public void setHardVibrate(boolean v) { sp.edit().putBoolean("hard_vibrate", v).apply(); }

    public boolean filterKeys() { return sp.getBoolean("filter_keys", true); }
    public void setFilterKeys(boolean v) { sp.edit().putBoolean("filter_keys", v).apply(); }

    public boolean bootStart() { return sp.getBoolean("boot_start", true); }
    public void setBootStart(boolean v) { sp.edit().putBoolean("boot_start", v).apply(); }

    public boolean killBt() { return sp.getBoolean("kill_bt", false); }
    public void setKillBt(boolean v) { sp.edit().putBoolean("kill_bt", v).apply(); }

    public boolean keepAwake() { return sp.getBoolean("keep_awake", true); }
    public void setKeepAwake(boolean v) { sp.edit().putBoolean("keep_awake", v).apply(); }

    public boolean rootProvisioned() { return sp.getBoolean("root_provisioned", false); }
    public void setRootProvisioned(boolean v) { sp.edit().putBoolean("root_provisioned", v).apply(); }

    // ---------- 自定义音量 ----------
    public boolean customVolumeEnabled() { return sp.getBoolean("custom_volume_enabled", false); }
    public void setCustomVolumeEnabled(boolean v) { sp.edit().putBoolean("custom_volume_enabled", v).apply(); }

    public String volumeTargets() { return sp.getString("volume_targets", ""); }
    public void setVolumeTargets(String v) { sp.edit().putString("volume_targets", v).apply(); }

    // ---------- 原始状态快照 ----------
    public String snapVolumes() { return sp.getString("snap_volumes", null); }
    public void setSnapVolumes(String v) { sp.edit().putString("snap_volumes", v).apply(); }

    public int snapRinger() { return sp.getInt("snap_ringer", UNSET); }
    public void setSnapRinger(int v) { sp.edit().putInt("snap_ringer", v).apply(); }

    public int snapDnd() { return sp.getInt("snap_dnd", UNSET); }
    public void setSnapDnd(int v) { sp.edit().putInt("snap_dnd", v).apply(); }

    public int snapZen() { return sp.getInt("snap_zen", UNSET); }
    public void setSnapZen(int v) { sp.edit().putInt("snap_zen", v).apply(); }

    public int snapBt() { return sp.getInt("snap_bt", UNSET); }
    public void setSnapBt(int v) { sp.edit().putInt("snap_bt", v).apply(); }

    public String snapSettings() { return sp.getString("snap_settings", null); }
    public void setSnapSettings(String v) { sp.edit().putString("snap_settings", v).apply(); }

    public void clearAllSnapshots() {
        sp.edit()
                .remove("snap_volumes").remove("snap_ringer").remove("snap_dnd")
                .remove("snap_zen").remove("snap_bt").remove("snap_settings")
                .apply();
    }
}