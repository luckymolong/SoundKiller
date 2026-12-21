package com.soundkiller.core;

import android.media.AudioManager;

/**
 * Android 全部音频流定义（含隐藏流、助手流、厂商流）。
 * 每条流给出：id / 显示名 / Settings.System 键（root 兜底用）。
 */
public final class VolumeStreams {

    public static final class Stream {
        public final int id;
        public final String label;
        public final String settingsKey;
        public final boolean canControl;

        Stream(int id, String label, String settingsKey, boolean canControl) {
            this.id = id;
            this.label = label;
            this.settingsKey = settingsKey;
            this.canControl = canControl;
        }
    }

    // 标准公开流
    public static final Stream VOICE_CALL = new Stream(0, "通话音量", "volume_voice", true);
    public static final Stream SYSTEM = new Stream(1, "系统音量（副音量）", "volume_system", true);
    public static final Stream RING = new Stream(2, "铃声音量", "volume_ring", true);
    public static final Stream MUSIC = new Stream(3, "主音量/媒体音量", "volume_music", true);
    public static final Stream ALARM = new Stream(4, "闹钟音量", "volume_alarm", true);
    public static final Stream NOTIFICATION = new Stream(5, "通知音量", "volume_notification", true);
    public static final Stream BLUETOOTH_SCO = new Stream(6, "蓝牙通话音量", "volume_bluetooth_sco", true);
    public static final Stream DTMF = new Stream(8, "拨号音(DTMF)", "volume_dtmf", true);
    public static final Stream TTS = new Stream(9, "语音播报(TTS)", "volume_tts", true);
    public static final Stream ACCESSIBILITY = new Stream(10, "无障碍音量", "volume_a11y", true);
    public static final Stream ASSISTANT = new Stream(11, "AI助手/小爱同学", "volume_assistant", true);

    // 隐藏 / 厂商流（AudioManager 常量不可直接引用，用数值；部分机型无效）
    public static final Stream SYSTEM_ENFORCED = new Stream(7, "强制系统音", "volume_system_enforced", false);
    public static final Stream FM = new Stream(12, "FM收音机", "volume_fm", false);
    public static final Stream MIUI_AUDIO = new Stream(13, "厂商扩展流1", "volume_miui_1", false);
    public static final Stream MIUI_AUDIO2 = new Stream(14, "厂商扩展流2", "volume_miui_2", false);

    public static final Stream[] ALL = {
            MUSIC, SYSTEM, RING, ALARM, NOTIFICATION, VOICE_CALL,
            BLUETOOTH_SCO, DTMF, TTS, ACCESSIBILITY, ASSISTANT,
            SYSTEM_ENFORCED, FM, MIUI_AUDIO, MIUI_AUDIO2
    };

    private VolumeStreams() {}

    public static String nameOf(int id) {
        for (Stream s : ALL) if (s.id == id) return s.label;
        return "流 " + id;
    }

    public static Stream find(int id) {
        for (Stream s : ALL) if (s.id == id) return s;
        return null;
    }

    public static int maxOf(AudioManager am, int id) {
        if (am == null) return 15;
        try {
            int m = am.getStreamMaxVolume(id);
            // 部分机型对非法/隐藏流返回 0 或负数而非抛异常，SeekBar.setMax(0) 会导致滑块完全拖不动。
            return m > 0 ? m : 15;
        } catch (Throwable t) { return 15; }
    }

    /** 安全读取当前音量：非法/隐藏流（FM/厂商扩展流）会抛 IllegalArgumentException，这里兜底为 0。 */
    public static int volumeOf(AudioManager am, int id) {
        if (am == null) return 0;
        try { return am.getStreamVolume(id); } catch (Throwable t) { return 0; }
    }
}