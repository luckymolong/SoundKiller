package com.soundkiller.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 应用升级后自动恢复守护；重活交给前台服务（避免 BroadcastReceiver 超时）。 */
public class BootReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        Prefs p = Prefs.get(app);
        String action = intent == null ? "" : intent.getAction();
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action);
        if (boot && !p.bootStart()) return;
        // 全静音或自定义音量锁定任一开启，都需要守护服务存活
        if (!p.enabled() && !p.customVolumeEnabled()) return;
        EnforcerService.start(app);
        // root 加固由服务的 initialRootApply 在后台线程完成
    }
}
