package com.soundkiller.core;

import android.content.Context;
import android.media.AudioManager;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 音量自定义控制器。支持每个音频流独立设置目标音量并锁定。
 * 无权限的流（VOICE_CALL/A11Y/ASSISTANT）用 root/Shizuku 写 settings 键兜底。
 */
public final class VolumeController {

    private static final Map<Integer, Integer> TARGETS = new ConcurrentHashMap<>();
    private static volatile boolean sLoaded;

    private VolumeController() {}

    private static synchronized void load(Prefs p) {
        if (sLoaded) return;
        String raw = p.volumeTargets();
        if (raw != null && !raw.isEmpty()) {
            for (String part : raw.split(";")) {
                String[] f = part.split(":");
                if (f.length == 2) {
                    try { TARGETS.put(Integer.parseInt(f[0]), Integer.parseInt(f[1])); } catch (Throwable ignored) {}
                }
            }
        }
        sLoaded = true;
    }

    public static Map<Integer, Integer> targets(Prefs p) {
        load(p);
        return TARGETS;
    }

    /** 设置目标音量（-1 表示不锁定/跟随系统）。 */
    public static synchronized void setTarget(Context c, int stream, int target) {
        Prefs p = Prefs.get(c);
        load(p);
        if (target < 0) TARGETS.remove(stream);
        else TARGETS.put(stream, target);
        save(p);
        applyOne(c, stream, target);
    }

    private static void save(Prefs p) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : TARGETS.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        p.setVolumeTargets(sb.toString());
    }

    /** 应用单个流的目标。 */
    public static void applyOne(Context c, int stream, int target) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int max = VolumeStreams.maxOf(am, stream);
        int v = Math.max(0, Math.min(max, target));
        try {
            // 关键：绝不能在 setStreamVolume 之后调用 ADJUST_UNMUTE。
            // 部分 ROM 把 index=0 视为静音，unmute 会把音量弹回最大值（"拖到最低又蹦到最高"），
            // 且 unmute 触发的广播会再次进入 enforce，形成 0↔max 死循环。
            // 直接设定绝对 index 即可，不需要也不应该动 mute 标志。
            am.setStreamVolume(stream, v, 0);
            int actual = VolumeStreams.volumeOf(am, stream);
            if (actual != v) {
                VolumeStreams.Stream def = VolumeStreams.find(stream);
                if (def != null && def.settingsKey != null) {
                    String cmd = "settings put system " + def.settingsKey + " " + v;
                    if (Su.hasRoot()) Su.exec(cmd);
                    else ShizukuBridge.exec(cmd);
                }
            }
        } catch (Throwable t) {
            Logs.add("设置音量失败 stream=" + stream + " -> " + t);
        }
    }

    /** 守护循环：把所有已配置的流压回目标值；返回纠正数量。 */
    public static int enforce(Context c, Prefs p) {
        if (!p.customVolumeEnabled()) return 0;
        load(p);
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return 0;
        int changed = 0;
        for (Map.Entry<Integer, Integer> e : TARGETS.entrySet()) {
            int stream = e.getKey();
            int target = e.getValue();
            try {
                int max = VolumeStreams.maxOf(am, stream);
                int v = Math.max(0, Math.min(max, target));
                if (VolumeStreams.volumeOf(am, stream) != v) {
                    am.setStreamVolume(stream, v, 0);
                    if (VolumeStreams.volumeOf(am, stream) == v) changed++;
                }
                // 不再做 ADJUST_UNMUTE：它会把设为 0 的流弹回最大值，且触发广播形成死循环。
                // 用户设定的绝对 index 就是目标，静音与否由该 index 决定，无需干预 mute 标志。
            } catch (Throwable ignored) {}
        }
        return changed;
    }

    public static void restoreAll(Context c, Prefs p) {
        TARGETS.clear();
        p.setVolumeTargets("");
        sLoaded = true;
    }
}
