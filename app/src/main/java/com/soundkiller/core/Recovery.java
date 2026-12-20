package com.soundkiller.core;

import android.content.Context;
import android.media.AudioManager;

/**
 * 关闭守护并把设备状态恢复原样。
 * 关键点（评审 P1）：置 restoring 标志 → 取消重启闹钟 → 停服务并等待 → 再恢复；
 * 恢复期间 tick / root 任务都会退出，避免"刚恢复又被压制/又被拉起"。
 */
public final class Recovery {

    private static volatile boolean sRestoring;

    public static boolean isRestoring() { return sRestoring; }

    private Recovery() {}

    public static void restoreAll(Context c, Prefs p) {
        sRestoring = true;
        boolean ok = true;
        try {
            p.setEnabled(false);
            // 自定义音量与全静音互斥：恢复时必须一并关闭，并清除已锁定的目标值，
            // 否则下次开机/重启守护会把音量又锁回旧值，且界面开关状态不一致。
            p.setCustomVolumeEnabled(false);
            VolumeController.restoreAll(c, p);
            EnforcerService.cancelRestart(c);
            EnforcerService.stop(c);
            sleep(500);
            if (Su.hasRoot()) {
                try {
                    RootOps.restoreRoot(c, p);
                } catch (Throwable t) {
                    ok = false;
                    Logs.add("恢复 Root 状态失败: " + t);
                }
            }
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            VolumeGuard.restore(am, p);
            RingerGuard.restore(c, p);
            try {
                SettingsGuard.restoreApp(c, p);
            } catch (Throwable t) {
                ok = false;
                Logs.add("恢复系统设置失败: " + t);
            }
            if (!ok) {
                Logs.add("恢复部分失败：已保留快照，可再次点【恢复所有声音】或查看诊断");
            } else {
                p.clearAllSnapshots();
                Logs.add("已恢复：音量 / 铃声 / 勿扰 / 系统设置 / 震动 / 音频服务");
            }
        } catch (Throwable t) {
            Logs.add("恢复流程异常: " + t);
        } finally {
            sRestoring = false;
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (Throwable ignored) {}
    }

    public static void restoreAllAsync(final Context c, final Prefs p) {
        Thread t = new Thread(() -> {
            try {
                restoreAll(c, p);
            } catch (Throwable e) {
                Logs.add("恢复失败: " + e);
            }
        }, "sk-restore");
        t.setDaemon(true);
        t.start();
    }
}