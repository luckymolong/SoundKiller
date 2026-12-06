package com.soundkiller.core;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;

/** 铃声模式 + 勿扰（无中断）双保险。 */
public final class RingerGuard {

    private RingerGuard() {}

    public static void snapshot(Context c, Prefs p) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am != null && p.snapRinger() == Prefs.UNSET) {
            try { p.setSnapRinger(am.getRingerMode()); } catch (Throwable ignored) {}
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && p.snapDnd() == Prefs.UNSET) {
            try {
                if (nm.isNotificationPolicyAccessGranted()) {
                    p.setSnapDnd(nm.getCurrentInterruptionFilter());
                }
            } catch (Throwable ignored) {}
        }
    }

    /** 返回本轮纠正数量。 */
    public static int enforce(Context c, Prefs p) {
        int changed = 0;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            try {
                if (am.getRingerMode() != AudioManager.RINGER_MODE_SILENT) {
                    am.setRingerMode(AudioManager.RINGER_MODE_SILENT);
                    changed++;
                }
            } catch (Throwable t) {
                // 没有 DND 权限时 setRingerMode 会抛 SecurityException；
                // 用 FLAG_ALLOW_RINGER_MODES 走 AudioService internal 路径强制静音（绕过 DND 检查）
                try {
                    am.setStreamVolume(AudioManager.STREAM_RING, 0, AudioManager.FLAG_ALLOW_RINGER_MODES);
                    changed++;
                } catch (Throwable ignored) {}
            }
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                if (nm.isNotificationPolicyAccessGranted()
                        && nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_NONE) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE);
                    changed++;
                }
            } catch (Throwable ignored) {}
        }
        return changed;
    }

    public static void restore(Context c, Prefs p) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (am != null && p.snapRinger() != Prefs.UNSET) {
            try { am.setRingerMode(p.snapRinger()); } catch (Throwable ignored) {}
            p.setSnapRinger(Prefs.UNSET);
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && p.snapDnd() != Prefs.UNSET) {
            try {
                if (nm.isNotificationPolicyAccessGranted()) {
                    nm.setInterruptionFilter(p.snapDnd());
                }
            } catch (Throwable ignored) {}
            p.setSnapDnd(Prefs.UNSET);
        }
    }
}