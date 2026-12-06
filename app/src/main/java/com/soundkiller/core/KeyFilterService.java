package com.soundkiller.core;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.media.AudioManager;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/** 拦截音量键，按下瞬间重新归零（需要系统开启无障碍服务）。 */
public class KeyFilterService extends AccessibilityService {

    private static volatile boolean sConnected;

    public static boolean isConnected() { return sConnected; }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        sConnected = true;
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                setServiceInfo(info);
            }
        } catch (Throwable t) {
            Logs.add("无障碍配置失败: " + t);
        }
        Logs.add("音量键拦截服务已连接");
    }

    @Override public boolean onKeyEvent(KeyEvent event) {
        // 总开关关闭后本服务保持"挂载但不生效"，不再吞音量键、不再归零
        if (!Prefs.get(this).enabled()) return super.onKeyEvent(event);
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                VolumeGuard.enforce(am);
            } catch (Throwable ignored) {}
            return true;
        }
        return super.onKeyEvent(event);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        sConnected = false;
        super.onDestroy();
    }
}