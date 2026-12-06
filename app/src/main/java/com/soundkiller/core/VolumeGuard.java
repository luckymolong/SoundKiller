package com.soundkiller.core;

import android.media.AudioManager;

/**
 * 音频流级别静音：所有能出声的 stream 归零并 MUTE。
 * 应用设置音量后由守护服务在 200ms 内改回，基本没有可听泄漏。
 */
public final class VolumeGuard {

    /** AudioManager.STREAM_ASSISTANT 在部分 SDK 上不可直接引用，用数值 11。 */
    private static final int STREAM_ASSISTANT = 11;

    public static final int[] STREAMS = {
            AudioManager.STREAM_VOICE_CALL,
            AudioManager.STREAM_SYSTEM,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_ALARM,
            AudioManager.STREAM_NOTIFICATION,
            6,  // STREAM_BLUETOOTH_SCO（SDK 36 已从公开常量移除）
            AudioManager.STREAM_DTMF,
            9,  // STREAM_TTS
            AudioManager.STREAM_ACCESSIBILITY,
            STREAM_ASSISTANT
    };

    private VolumeGuard() {}

    /**
     * 返回本轮被纠正的数量（0 表示本来就已经全静音）。
     * 注意：普通应用对 STREAM_VOICE_CALL(index=0) / STREAM_ACCESSIBILITY / STREAM_ASSISTANT
     * 的 setStreamVolume 会被 AudioService 静默拒绝（需要系统权限），这里用「设置后回读」判定，
     * 避免把失败当成已纠正如，误报"检测到音量被调大"。这三条流只能靠 root settings / 核弹兜底。
     */
    public static int enforce(AudioManager am) {
        if (am == null) return 0;
        int changed = 0;
        for (int s : STREAMS) {
            try {
                if (am.getStreamVolume(s) != 0) {
                    am.setStreamVolume(s, 0, 0);
                    if (am.getStreamVolume(s) == 0) changed++;
                }
            } catch (Throwable ignored) {}
            try {
                if (!am.isStreamMute(s)) {
                    am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0);
                    if (am.isStreamMute(s)) changed++;
                }
            } catch (Throwable ignored) {}
        }
        return changed;
    }

    public static void snapshot(AudioManager am, Prefs p) {
        if (am == null || p.snapVolumes() != null) return;
        StringBuilder sb = new StringBuilder();
        for (int s : STREAMS) {
            try {
                int v = am.getStreamVolume(s);
                boolean muted = am.isStreamMute(s);
                sb.append(s).append(':').append(v).append(':').append(muted ? 1 : 0).append(';');
            } catch (Throwable ignored) {}
        }
        p.setSnapVolumes(sb.toString());
    }

    public static void restore(AudioManager am, Prefs p) {
        String sv = p.snapVolumes();
        if (am == null || sv == null) return;
        for (String part : sv.split(";")) {
            if (part.isEmpty()) continue;
            String[] f = part.split(":");
            if (f.length < 3) continue;
            try {
                int s = Integer.parseInt(f[0]);
                int v = Integer.parseInt(f[1]);
                boolean muted = "1".equals(f[2]);
                am.setStreamVolume(s, v, 0);
                if (muted) am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0);
                else am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0);
            } catch (Throwable ignored) {}
        }
        p.setSnapVolumes(null);
    }
}