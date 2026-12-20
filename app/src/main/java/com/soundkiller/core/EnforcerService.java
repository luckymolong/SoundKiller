package com.soundkiller.core;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;

import com.soundkiller.MainActivity;
import com.soundkiller.R;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 常驻守护：后台线程每 200ms 把音量/铃声/勿扰压回去，每 5s 走一次 root 加固与看门狗维护。
 * 关键点（针对代码评审 P0/P1）：
 *  - onStartCommand 不再无条件 enabled=true；用户关掉后遗留拉起会立即自停
 *  - 恢复流程期间（Recovery.isRestoring()）tick / root 任务 / 自重启全部退出
 *  - 音量广播按 Android 14+ 要求注册（RECEIVER_NOT_EXPORTED）
 */
public class EnforcerService extends Service {

    public static final String CHANNEL_ID = "soundkiller_enforce";
    public static final int NOTIF_ID = 1001;

    private static final long TICK_MS = 200;
    private static final int RESTART_REQUEST = 7;

    private static volatile boolean sRunning;

    private HandlerThread tickThread;
    private Handler tickHandler;
    private AudioManager am;
    private Prefs prefs;
    private PowerManager.WakeLock wakeLock;
    private ExecutorService rootExec;
    private final AtomicBoolean rootBusy = new AtomicBoolean(false);

    private long tick = 0;
    private long lastRootApply = 0;
    private long lastVib = 0;
    private long lastWatchdog = 0;
    private long lastAccess = 0;
    private long lastExtreme = 0;
    private long lastHeartbeat = 0;
    private long lastAppOps = 0;

    public static boolean isRunning() { return sRunning; }

    /** 标准静音或自定义音量锁定，任一开启即需要守护服务存活。 */
    private boolean isActive() { return prefs != null && (prefs.enabled() || prefs.customVolumeEnabled()); }

    public static void start(Context c) {
        Intent i = new Intent(c, EnforcerService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            Logs.add("启动服务失败: " + t);
        }
    }

    public static void stop(Context c) {
        try { c.stopService(new Intent(c, EnforcerService.class)); } catch (Throwable ignored) {}
    }

    private static PendingIntent restartIntent(Context c) {
        Intent i = new Intent(c, EnforcerService.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        if (Build.VERSION.SDK_INT >= 26) return PendingIntent.getForegroundService(c, RESTART_REQUEST, i, flags);
        return PendingIntent.getService(c, RESTART_REQUEST, i, flags);
    }

    /** 取消 4s 自动重启闹钟（恢复/关闭时必须调用，否则会自己又开起来）。 */
    public static void cancelRestart(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(ALARM_SERVICE);
            if (am != null) am.cancel(restartIntent(c));
        } catch (Throwable ignored) {}
    }

    private final BroadcastReceiver volumeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            // 恢复流程期间不压制，否则会把刚恢复的音量又压回 0
            if (!isActive() || Recovery.isRestoring()) return;
            if (prefs.customVolumeEnabled()) {
                // 自定义音量模式：立即把被改动的流锁回用户设定值，绝不能走全静音
                VolumeController.enforce(EnforcerService.this, prefs);
            } else if (am != null) {
                // 全静音模式：把被调大的流压回 0
                VolumeGuard.enforce(am);
            }
        }
    };

    private final Runnable tickRunnable = new Runnable() {
        @Override public void run() {
            try {
                if (!isActive() || Recovery.isRestoring()) {
                    stopSelf();
                    return;
                }
                if (prefs.customVolumeEnabled()) {
                    // 自定义音量模式：把各流压回用户设定值（不再强制全静音）
                    int changed = VolumeController.enforce(EnforcerService.this, prefs);
                    if (changed > 0 && tick % 50 == 0) Logs.add("检测到音量被改动，已恢复自定义音量");
                } else if (am != null) {
                    int changed = VolumeGuard.enforce(am);
                    if (changed > 0 && tick % 50 == 0) Logs.add("检测到音量被调大，已重新归零");
                }
                // 自定义音量模式：不执行全静音的铃声/勿扰/settings 写零，避免与用户设定的目标音量冲突
                if (!prefs.customVolumeEnabled()) {
                    if (tick % 10 == 0) RingerGuard.enforce(EnforcerService.this, prefs);
                    if (tick % 10 == 0) SettingsGuard.applyApp(EnforcerService.this, prefs);
                }
                long now = System.currentTimeMillis();
                if (now - lastHeartbeat > 5000) { lastHeartbeat = now; writeHeartbeat(); }
                if (tick % 25 == 0) requestRootWork();
                tick++;
            } catch (Throwable t) {
                Logs.add("守护循环异常: " + t);
            }
            if (tickHandler != null) tickHandler.postDelayed(this, TICK_MS);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        sRunning = true;
        prefs = Prefs.get(this);
        am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        rootExec = Executors.newSingleThreadExecutor();
        tickThread = new HandlerThread("sk-tick");
        tickThread.start();
        tickHandler = new Handler(tickThread.getLooper());

        createChannel();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (prefs.keepAwake()) {
            try {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SoundKiller::enforce");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            } catch (Throwable ignored) {}
        }

        IntentFilter f = new IntentFilter();
        f.addAction("android.media.VOLUME_CHANGED_ACTION");
        f.addAction("android.media.RINGER_MODE_CHANGED");
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(volumeReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(volumeReceiver, f);
            }
        } catch (Throwable t) {
            Logs.add("注册音量广播失败: " + t);
            try { registerReceiver(volumeReceiver, f); } catch (Throwable ignored) {}
        }

        VolumeGuard.snapshot(am, prefs);
        RingerGuard.snapshot(this, prefs);
        SettingsGuard.snapshot(this, prefs);
        writeHeartbeat();
        Logs.add("守护服务已启动（后台线程每 200ms 压制一次）");
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // 用户已经关闭总开关：任何遗留拉起（看门狗/闹钟/磁贴）都不允许把状态写回 true
        if (!isActive()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundCompat();
        boolean custom = prefs.customVolumeEnabled();
        if (custom) {
            VolumeController.enforce(this, prefs);
        } else if (am != null) {
            VolumeGuard.enforce(am);
        }
        if (!custom) RingerGuard.enforce(this, prefs);
        if (tickHandler != null) {
            tickHandler.removeCallbacks(tickRunnable);
            tickHandler.post(tickRunnable);
        }
        rootExec.execute(this::initialRootApply);
        return START_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        if (isActive() && !Recovery.isRestoring()) scheduleRestart();
    }

    @Override public void onDestroy() {
        sRunning = false;
        try { if (tickHandler != null) tickHandler.removeCallbacksAndMessages(null); } catch (Throwable ignored) {}
        try { if (tickThread != null) tickThread.quitSafely(); } catch (Throwable ignored) {}
        try { unregisterReceiver(volumeReceiver); } catch (Throwable ignored) {}
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Throwable ignored) {}
        }
        try { rootExec.shutdownNow(); } catch (Throwable ignored) {}
        if (isActive() && !Recovery.isRestoring()) {
            Logs.add("守护服务被杀，准备自动重启");
            scheduleRestart();
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    // ------------------------------------------------------------- 内部

    private void initialRootApply() {
        try {
            if (!isActive() || Recovery.isRestoring()) return;
            if (!Su.hasRoot()) return;
            // 自定义音量模式：root 加固（settings 写零/震动硬杀/看门狗/停 audioserver）全属于
            // 全静音语义，执行会破坏用户设定的目标音量，这里整体跳过。
            if (prefs.customVolumeEnabled()) return;
            RootOps.reapply(this, prefs);
            lastRootApply = System.currentTimeMillis();
        } catch (Throwable t) {
            Logs.add("初始 ROOT 加固失败: " + t);
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "静音守护", NotificationManager.IMPORTANCE_LOW);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_silent)
                .setContentTitle("静音守护中")
                .setContentText("所有声音与震动已被掐死 · 点击打开")
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setPriority(Notification.PRIORITY_LOW);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private void startForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, buildNotification());
            }
        } catch (Throwable t) {
            Logs.add("前台服务启动失败（将停止自身，避免 RemoteServiceException 崩溃）: " + t);
            stopSelf();
        }
    }

    private void writeHeartbeat() {
        try {
            File f = new File(getFilesDir(), "heartbeat");
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(String.valueOf(System.currentTimeMillis()).getBytes());
            fos.close();
            f.setLastModified(System.currentTimeMillis());
        } catch (Throwable ignored) {}
    }

    private void scheduleRestart() {
        try {
            AlarmManager mgr = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (mgr == null) return;
            PendingIntent pi = restartIntent(this);
            long at = System.currentTimeMillis() + 4000;
            if (Build.VERSION.SDK_INT >= 31 && mgr.canScheduleExactAlarms()) {
                mgr.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                mgr.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Throwable ignored) {}
    }

    private void requestRootWork() {
        try {
            rootExec.execute(this::doRootWork);
        } catch (Throwable ignored) {}
    }

    private void doRootWork() {
        if (!rootBusy.compareAndSet(false, true)) return;
        try {
            if (!isActive() || Recovery.isRestoring()) return;
            if (!Su.hasRoot()) return;
            // 自定义音量模式：root 加固全部属于全静音语义（settings 写零/停 audioserver/
            // 停振动/看门狗），执行会破坏用户目标音量；锁音量由 VolumeController 负责。
            if (prefs.customVolumeEnabled()) return;
            int mode = prefs.effectiveMode(true);
            long now = System.currentTimeMillis();
            if (mode >= Prefs.MODE_STRICT && now - lastRootApply > 15000) {
                lastRootApply = now;
                RootOps.applySettings(this, prefs);
            }
            if (mode >= Prefs.MODE_STRICT && prefs.hardVibrate() && now - lastVib > 300000) {
                lastVib = now;
                RootOps.hardenVibrator();
            }
            if (mode >= Prefs.MODE_STRICT && now - lastAppOps > 600000) {
                lastAppOps = now;
                RootOps.applyVibrateAppOps();
            }
            if (mode >= Prefs.MODE_STRICT && now - lastWatchdog > 60000) {
                lastWatchdog = now;
                RootOps.startWatchdog(this, prefs);
            }
            if (mode >= Prefs.MODE_STRICT && now - lastAccess > 60000) {
                lastAccess = now;
                if (prefs.filterKeys()) {
                    RootOps.ensureAccessibility(getPackageName() + "/" + KeyFilterService.class.getName());
                } else {
                    RootOps.removeOwnAccessibility();
                }
            }
            RootOps.setExtremeFlag(mode >= Prefs.MODE_NUCLEAR);
            if (mode >= Prefs.MODE_NUCLEAR) {
                if (now - lastExtreme > 5000) {
                    lastExtreme = now;
                    RootOps.ensureAudioServerStopped();
                    RootOps.applyBtPolicy(prefs, mode);
                }
            } else {
                if (now - lastExtreme > 30000) {
                    lastExtreme = now;
                    RootOps.ensureAudioServerRunning();
                    RootOps.applyBtPolicy(prefs, mode);
                }
            }
        } catch (Throwable t) {
            Logs.add("ROOT 任务异常: " + t);
        } finally {
            rootBusy.set(false);
        }
    }
}