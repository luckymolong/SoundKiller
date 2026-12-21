package com.soundkiller;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.soundkiller.core.EnforcerService;
import com.soundkiller.core.KeyFilterService;
import com.soundkiller.core.Logs;
import com.soundkiller.core.Prefs;
import com.soundkiller.core.VolumeController;
import com.soundkiller.core.VolumeStreams;
import com.soundkiller.core.Recovery;
import com.soundkiller.core.RingerGuard;
import com.soundkiller.core.RootOps;
import com.soundkiller.core.SettingsGuard;
import com.soundkiller.core.ShizukuBridge;
import com.soundkiller.core.Su;

import rikka.shizuku.Shizuku;
import com.soundkiller.core.VolumeGuard;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int BG = 0xFF0F1115;
    private static final int CARD = 0xFF181E26;
    private static final int CARD2 = 0xFF232B36;
    private static final int TEXT = 0xFFE6EDF3;
    private static final int MUTED = 0xFF9AA4AF;
    private static final int ACCENT = 0xFF59E0B0;
    private static final int DANGER = 0xFFFF6B6B;

    private Prefs prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private volatile Boolean rootKnown;
    private boolean updatingUi;

    private Switch master;
    private TextView statusView;
    private TextView logView;
    private ScrollView logScroll;
    private RadioGroup modeGroup;
    private int idStandard;
    private int idStrict;
    private int idNuclear;
    private Switch swHardVib;
    private Switch swFilterKeys;
    private Switch swKeepAwake;
    private Switch swBoot;
    private Switch swKillBt;
    private Switch swCustom;

    private final Logs.Listener logListener = line -> ui.post(() -> appendLog(line));

    private volatile boolean shizukuKnown = false;
    private final Shizuku.OnRequestPermissionResultListener shizukuPermissionListener =
            (requestCode, grantResult) -> {
                    if (requestCode != ShizukuBridge.REQUEST_CODE) return;
                    shizukuKnown = true;
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        toast("Shizuku 授权成功，正在执行授权…");
                        try { io.execute(MainActivity.this::runShizukuProvision); } catch (Throwable ignored) {}
                    } else {
                        Logs.add("Shizuku 授权被拒绝");
                        toast("Shizuku 授权被拒绝");
                    }
                };

    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            refreshStatus();
            if (!isFinishing()) ui.postDelayed(this, 2000);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);
        setContentView(buildUi());
        ShizukuBridge.addPermissionListener(shizukuPermissionListener);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        Logs.add("界面已打开");
    }

    @Override protected void onStart() {
        super.onStart();
        Logs.addListener(logListener);
        setLogText(Logs.dump());
    }

    @Override protected void onResume() {
        super.onResume();
        syncUi();
        refreshRootAsync();
        ui.removeCallbacks(statusTicker);
        ui.post(statusTicker);
    }

    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(statusTicker);
    }

    @Override protected void onStop() {
        super.onStop();
        Logs.removeListener(logListener);
    }

    @Override protected void onDestroy() {
        ShizukuBridge.removePermissionListener(shizukuPermissionListener);
        super.onDestroy();
        io.shutdownNow();
    }

    // ------------------------------------------------------------ UI 构建

    /**
     * 稳定的页面滚动容器：只有输入框(EditText)获得焦点时才允许页面自动滚动到可见，
     * 其余子 View（日志区、滑块、开关、按钮）抢焦点时一律忽略，避免页面滚动位置乱跳。
     * 典型触发：日志区 fullScroll 抢焦点 → 外层页面被系统自动滚到日志区。
     */
    private static class StableScrollView extends ScrollView {
        StableScrollView(Context c) { super(c); }
        @Override public void requestChildFocus(View child, View focused) {
            if (focused instanceof EditText) super.requestChildFocus(child, focused);
            // 其它焦点一律不触发页面滚动
        }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect rect) {
            // 系统因“让子 View 可见”计算的自动滚动量：仅输入框给真实值，其余返回 0，
            // 防止日志区 logView 可聚焦(setTextIsSelectable)时把页面滚走。
            View focus = findFocus();
            if (focus instanceof EditText) return super.computeScrollDeltaToGetChildRectOnScreen(rect);
            return 0;
        }
    }

    private View buildUi() {
        ScrollView scroll = new StableScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, dp(28), pad, dp(28));
        scroll.addView(root);

        root.addView(text("静音者 SoundKiller", 24, TEXT, true));
        TextView sub = text("禁用一切声音 / 震动 / 系统提示音，但应用照常运行", 12, MUTED, false);
        sub.setPadding(0, dp(6), 0, dp(18));
        root.addView(sub);

        LinearLayout masterCard = card(null);
        LinearLayout masterRow = new LinearLayout(this);
        masterRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout masterCol = new LinearLayout(this);
        masterCol.setOrientation(LinearLayout.VERTICAL);
        masterCol.addView(text("总开关", 19, TEXT, true));
        masterCol.addView(text("开启后立即掐灭全部声音并持续压制", 12, MUTED, false));
        masterRow.addView(masterCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        master = new Switch(this);
        master.setChecked(prefs.enabled());
        master.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingUi) return;
            onMaster(isChecked);
        });
        masterRow.addView(master);
        masterCard.addView(masterRow);
        root.addView(masterCard, cardLp());

        LinearLayout statusCard = card("状态");
        statusView = text("检测中…", 12, TEXT, false);
        statusView.setLineSpacing(dp(3), 1f);
        statusCard.addView(statusView);
        root.addView(statusCard, cardLp());

        LinearLayout modeCard = card("工作模式");
        modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.HORIZONTAL);
        idStandard = View.generateViewId();
        idStrict = View.generateViewId();
        idNuclear = View.generateViewId();
        modeGroup.addView(radio(idStandard, "标准"));
        modeGroup.addView(radio(idStrict, "严格"));
        modeGroup.addView(radio(idNuclear, "核弹"));
        int cm = prefs.mode();
        modeGroup.check(cm == Prefs.MODE_STRICT ? idStrict : cm == Prefs.MODE_NUCLEAR ? idNuclear : idStandard);
        modeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (updatingUi) return;
            int m = checkedId == idStrict ? Prefs.MODE_STRICT : checkedId == idNuclear ? Prefs.MODE_NUCLEAR : Prefs.MODE_STANDARD;
            if (m == Prefs.MODE_NUCLEAR) {
                new AlertDialog.Builder(this)
                        .setTitle("启用核弹模式？")
                        .setMessage("核弹模式会执行 stop audioserver：音频子系统整体停摆，能压掉一切绕过音量的声音，但任何正在初始化音频的应用可能抛异常，甚至崩溃（进程被杀），数据不受影响。\n\n可随时切回严格模式或点【恢复所有声音】执行 start audioserver。")
                        .setPositiveButton("仍然启用", (d, w) -> applyMode(m))
                        .setNegativeButton("取消", (d, w) -> syncModeRadio())
                        .setOnCancelListener(d -> syncModeRadio())
                        .show();
            } else {
                applyMode(m);
            }
        });
        modeCard.addView(modeGroup);
        TextView modeNote = text("标准：无需 Root，音量全零+静音+勿扰。\n严格（推荐）：Root，另加振动 HAL/sysfs/appops 硬杀 + root 看门狗。\n核弹：再停止 audioserver，彻底无声；正在初始化音频的应用可能报错甚至崩溃，需二次确认。", 11, MUTED, false);
        modeNote.setPadding(0, dp(8), 0, 0);
        modeNote.setLineSpacing(dp(3), 1f);
        modeCard.addView(modeNote);
        root.addView(modeCard, cardLp());

        LinearLayout optCard = card("选项");
        swHardVib = switchRow(optCard, "震动硬杀", "Root：停 vibrator HAL + 锁 sysfs 节点；无 Root 仅改系统触感开关", prefs.hardVibrate(), (b, c) -> {
            if (updatingUi) return;
            prefs.setHardVibrate(c);
            restartServiceIfOn();
        });
        swFilterKeys = switchRow(optCard, "音量键拦截", "无障碍服务拦截音量键，按下的瞬间重新归零", prefs.filterKeys(), (b, c) -> {
            if (updatingUi) return;
            prefs.setFilterKeys(c);
            final boolean filterOn = c;
            final String comp = getPackageName() + "/" + KeyFilterService.class.getName();
            try {
                io.execute(() -> {
                    try {
                        if (filterOn) RootOps.ensureAccessibility(comp);
                        else RootOps.removeOwnAccessibility();
                    } catch (Throwable ignored) {}
                });
            } catch (Throwable ignored) {}
            restartServiceIfOn();
        });
        swKeepAwake = switchRow(optCard, "保持唤醒", "锁屏/息屏下也持续压制（耗电略增）", prefs.keepAwake(), (b, c) -> {
            if (updatingUi) return;
            prefs.setKeepAwake(c);
            restartServiceIfOn();
        });
        swBoot = switchRow(optCard, "开机自启", "重启后自动恢复静音守护", prefs.bootStart(), (b, c) -> {
            if (updatingUi) return;
            prefs.setBootStart(c);
        });
        swKillBt = switchRow(optCard, "核弹时关闭蓝牙", "仅核弹模式生效，防止蓝牙耳机/音箱出声", prefs.killBt(), (b, c) -> {
            if (updatingUi) return;
            prefs.setKillBt(c);
            restartServiceIfOn();
        });
        root.addView(optCard, cardLp());

        LinearLayout volCard = card("自定义音量（全部音频流）");
        swCustom = switchRow(volCard, "启用自定义音量锁定", "开启后守护服务会把各流音量保持在你设定的值，而不是全静音", prefs.customVolumeEnabled(), (b, c) -> {
            if (updatingUi) return;
            prefs.setCustomVolumeEnabled(c);
            if (c) {
                prefs.setEnabled(false);
                // 清理全静音遗留的 root 痕迹（停掉的 audioserver/看门狗/振动节点等），
                // 否则切过来后根本出不了声、音量还会被继续压制。
                try {
                    io.execute(() -> RootOps.cleanupSilenceForCustomVolume(getApplicationContext(), prefs));
                } catch (Throwable ignored) {}
                EnforcerService.start(this);
            } else {
                EnforcerService.stop(this);
            }
            toast(c ? "自定义音量已启用：请调节下方滑块" : "已关闭自定义音量");
        });
        for (final VolumeStreams.Stream s : VolumeStreams.ALL) {
            addVolumeRow(this, volCard, s);
        }
        root.addView(volCard, cardLp());

        LinearLayout actCard = card("操作");
        actCard.addView(button("Root 一键部署（授权 + 硬杀 + 看门狗）", true, v -> onDeploy()), buttonLp());
        actCard.addView(button("手动授予必要权限", false, v -> onPermissions()), buttonLp());
        actCard.addView(button("Shizuku 一键授权（免电脑）", true, v -> onShizuku()), buttonLp());
        actCard.addView(button("无线 ADB 授权命令 / 配对步骤", false, v -> onAdb()), buttonLp());
        actCard.addView(button("系统诊断（输出到日志）", false, v -> onDiagnose()), buttonLp());
        actCard.addView(button("恢复所有声音（关闭守护）", false, v -> onRestore()), buttonLp());
        root.addView(actCard, cardLp());

        LinearLayout logCard = card(null);
        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setOrientation(LinearLayout.HORIZONTAL);
        TextView logTitle = text("运行日志", 13, ACCENT, true);
        logHeader.addView(logTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        logHeader.addView(smallButton("复制", v -> copyToClipboard(Logs.dump(), "已复制日志")));
        logHeader.addView(smallButton("清空", v -> { Logs.clear(); setLogText(""); }));
        logCard.addView(logHeader);
        logScroll = new ScrollView(this);
        logScroll.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(300)));
        logView = text("", 10, 0xFFC9D1D9, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setLineSpacing(dp(2), 1f);
        logScroll.addView(logView);
        logCard.addView(logScroll);
        root.addView(logCard, cardLp());

        TextView footer = text("提示：卸载前请先点【恢复所有声音】，否则 root 看门狗/振动节点权限/无障碍服务会残留（README 提供清理命令）。", 11, MUTED, false);
        footer.setLineSpacing(dp(3), 1f);
        footer.setPadding(0, dp(4), 0, 0);
        root.addView(footer);
        return scroll;
    }

    private LinearLayout card(String heading) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(CARD);
        gd.setCornerRadius(dp(16));
        card.setBackground(gd);
        int p = dp(16);
        card.setPadding(p, p, p, p);
        if (heading != null) {
            TextView h = text(heading, 13, ACCENT, true);
            h.setPadding(0, 0, 0, dp(10));
            card.addView(h);
        }
        return card;
    }

    private LinearLayout.LayoutParams cardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        return lp;
    }

    private LinearLayout.LayoutParams buttonLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        return lp;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(tv.getTypeface(), Typeface.BOLD);
        return tv;
    }

    private RadioButton radio(int id, String label) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id);
        rb.setText(label);
        rb.setTextSize(14);
        rb.setTextColor(TEXT);
        rb.setButtonTintList(ColorStateList.valueOf(ACCENT));
        return rb;
    }

    private Switch switchRow(LinearLayout card, String label, String hint, boolean checked,
                             CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(label, 15, TEXT, false));
        if (hint != null) {
            TextView h = text(hint, 11, MUTED, false);
            h.setPadding(0, dp(2), 0, 0);
            h.setLineSpacing(dp(2), 1f);
            col.addView(h);
        }
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(listener);
        row.addView(sw);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.addView(row, lp);
        return sw;
    }

    private Button button(String label, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(primary ? 0xFF06120D : TEXT);
        b.setBackgroundTintList(ColorStateList.valueOf(primary ? ACCENT : CARD2));
        b.setOnClickListener(l);
        return b;
    }

    private Button smallButton(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setTextColor(MUTED);
        b.setBackgroundTintList(ColorStateList.valueOf(0x00000000));
        b.setPadding(dp(10), dp(2), dp(10), dp(2));
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // ------------------------------------------------------------ 状态刷新

    private void addVolumeRow(final Activity ctx, LinearLayout parent, final VolumeStreams.Stream stream) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        final int max = VolumeStreams.maxOf(am, stream.id);
        int cur = VolumeStreams.volumeOf(am, stream.id);
        Integer target = VolumeController.targets(prefs).get(stream.id);
        final int value = target != null ? Math.max(0, Math.min(target, max)) : Math.max(0, Math.min(cur, max));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(8), 0, dp(4));
        TextView label = text(stream.label + (stream.canControl ? "" : "（部分机型不可用）"), 13, TEXT, false);
        row.addView(label);

        // 滑块 + 数字输入框 + 锁定按钮（同一行）
        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setGravity(Gravity.CENTER_VERTICAL);
        final android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax(max);
        sb.setProgress(value);
        ctrl.addView(sb, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(value));
        input.setTextSize(13);
        input.setTextColor(TEXT);
        input.setGravity(Gravity.CENTER);
        input.setSelectAllOnFocus(true);
        input.setBackgroundTintList(ColorStateList.valueOf(CARD2));
        input.setPadding(dp(8), dp(6), dp(8), dp(6));
        ctrl.addView(input, new LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.WRAP_CONTENT));

        final TextView val = text("当前 " + value + " / " + max, 11, MUTED, false);
        final Runnable commit = () -> {
            int v;
            try {
                v = Integer.parseInt(input.getText().toString().trim());
            } catch (Throwable t) {
                input.setText(String.valueOf(sb.getProgress()));
                toast("请输入 0 ~ " + max + " 的数字");
                return;
            }
            v = Math.max(0, Math.min(max, v));
            input.setText(String.valueOf(v));
            sb.setProgress(v);
            VolumeController.setTarget(ctx, stream.id, v);
            val.setText("已锁定 " + v + " / " + max);
        };

        Button lockBtn = smallButton("锁定", v -> commit.run());
        ctrl.addView(lockBtn);
        row.addView(ctrl);

        input.setOnEditorActionListener((v, actionId, event) -> {
            commit.run();
            return true;
        });

        row.addView(val);
        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    input.setText(String.valueOf(progress));
                    val.setText("设为 " + progress + " / " + seekBar.getMax());
                }
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar seekBar) {
                int v = seekBar.getProgress();
                input.setText(String.valueOf(v));
                VolumeController.setTarget(ctx, stream.id, v);
                val.setText("已锁定 " + v + " / " + seekBar.getMax());
                toast(stream.label + " → " + v);
            }
        });
        parent.addView(row);
    }

    private void syncUi() {
        updatingUi = true;
        if (master != null) master.setChecked(prefs.enabled());
        if (modeGroup != null) {
            int m = prefs.mode();
            modeGroup.check(m == Prefs.MODE_STRICT ? idStrict : m == Prefs.MODE_NUCLEAR ? idNuclear : idStandard);
        }
        if (swHardVib != null) swHardVib.setChecked(prefs.hardVibrate());
        if (swFilterKeys != null) swFilterKeys.setChecked(prefs.filterKeys());
        if (swKeepAwake != null) swKeepAwake.setChecked(prefs.keepAwake());
        if (swBoot != null) swBoot.setChecked(prefs.bootStart());
        if (swKillBt != null) swKillBt.setChecked(prefs.killBt());
        if (swCustom != null) swCustom.setChecked(prefs.customVolumeEnabled());
        updatingUi = false;
    }

    private void refreshRootAsync() {
        try {
            io.execute(() -> {
                Boolean r;
                try { r = Su.hasRoot(); } catch (Throwable t) { r = Boolean.FALSE; }
                rootKnown = r;
                ui.post(this::refreshStatus);
            });
        } catch (Throwable ignored) {}
    }

    private void refreshStatus() {
        if (statusView == null) return;
        boolean root = Boolean.TRUE.equals(rootKnown);
        StringBuilder sb = new StringBuilder();
        sb.append("Root 权限：").append(rootKnown == null ? "检测中…" : root ? "✅ 已获得" : "❌ 未获得（仅标准模式）").append('\n');
        sb.append("写入系统设置：").append(Settings.System.canWrite(this) ? "✅" : "❌").append('\n');
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        sb.append("勿扰访问：").append(nm != null && nm.isNotificationPolicyAccessGranted() ? "✅" : "❌").append('\n');
        sb.append("音量键拦截：").append(isAccessibilityEnabled() ? "✅ 已开启" : "❌ 未开启").append('\n');
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        sb.append("电池白名单：").append(pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()) ? "✅" : "❌").append('\n');
        sb.append("前台守护服务：").append(EnforcerService.isRunning() ? "✅ 运行中" : "⏹ 未运行").append('\n');
        try {
            sb.append("Shizuku：").append(ShizukuBridge.available()
                    ? (ShizukuBridge.authorized() ? "✅ 已授权（uid=" + ShizukuBridge.uid() + "）" : "⚠ 已启动未授权")
                    : "❌ 未启动（请在 Shizuku 中用无线调试启动）").append('\n');
        } catch (Throwable ignored) {}
        sb.append("当前模式：").append(prefs.customVolumeEnabled() ? "自定义音量" : modeName(prefs.effectiveMode(root)));
        if (!root && prefs.mode() != Prefs.MODE_STANDARD) sb.append("（无 Root 自动降级）");
        sb.append('\n');
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            sb.append("当前音量 媒体/铃声/闹钟/通知：");
            sb.append(am.getStreamVolume(AudioManager.STREAM_MUSIC)).append(" / ");
            sb.append(am.getStreamVolume(AudioManager.STREAM_RING)).append(" / ");
            sb.append(am.getStreamVolume(AudioManager.STREAM_ALARM)).append(" / ");
            sb.append(am.getStreamVolume(AudioManager.STREAM_NOTIFICATION));
            sb.append('\n');
            int rm = am.getRingerMode();
            sb.append("铃声模式：").append(rm == AudioManager.RINGER_MODE_SILENT ? "静音" : rm == AudioManager.RINGER_MODE_VIBRATE ? "振动" : "响铃");
        }
        statusView.setText(sb.toString());
    }

    private boolean isAccessibilityEnabled() {
        String svc = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (svc == null || svc.isEmpty()) return false;
        String comp = getPackageName() + "/" + KeyFilterService.class.getName();
        return svc.contains(comp) || svc.contains("KeyFilterService");
    }

    private void applyMode(int m) {
        prefs.setMode(m);
        Logs.add("模式切换为：" + modeName(m));
        if (m >= Prefs.MODE_STRICT && !Boolean.TRUE.equals(rootKnown)) {
            toast("未检测到 Root：该模式会退化为标准模式");
        }
        if (prefs.enabled()) {
            EnforcerService.stop(this);
            EnforcerService.start(this);
        }
        refreshStatus();
    }

    private void syncModeRadio() {
        updatingUi = true;
        int m = prefs.mode();
        if (modeGroup != null) {
            modeGroup.check(m == Prefs.MODE_STRICT ? idStrict : m == Prefs.MODE_NUCLEAR ? idNuclear : idStandard);
        }
        updatingUi = false;
    }

    private void rollbackMasterSwitch() {
        updatingUi = true;
        if (master != null) master.setChecked(prefs.enabled());
        updatingUi = false;
        refreshStatus();
    }

    private String modeName(int m) {
        return m == Prefs.MODE_NUCLEAR ? "核弹" : m == Prefs.MODE_STRICT ? "严格" : "标准";
    }

    private void restartServiceIfOn() {
        if (prefs.enabled()) {
            EnforcerService.stop(this);
            EnforcerService.start(this);
        }
    }

    // ------------------------------------------------------------ 操作

    private void onMaster(boolean on) {
        if (on) {
            // 与自定义音量互斥：开全静音时清掉自定义音量锁定，避免守护循环仍走自定义分支
            prefs.setCustomVolumeEnabled(false);
            VolumeController.restoreAll(this, prefs);
            prefs.setEnabled(true);
            requestNotifPermission();
            EnforcerService.start(this);
            Logs.add("总开关：开启");
            toast("已开启：正在掐灭全部声音");
            try {
                io.execute(() -> {
                    boolean root = Su.hasRoot();
                    rootKnown = root;
                    try {
                        if (root) {
                            RootOps.provision(this, prefs);
                            RootOps.reapply(this, prefs);
                        }
                    } catch (Throwable t) {
                        Logs.add("开启时 root 操作失败: " + t);
                    }
                    ui.post(() -> {
                        refreshStatus();
                        if (!root) showNoRootHint();
                    });
                });
            } catch (Throwable ignored) {}
        } else {
            new AlertDialog.Builder(this)
                    .setTitle("恢复所有声音？")
                    .setMessage("会恢复：音量、铃声模式、勿扰、系统提示音/触感设置、震动 HAL 与节点权限、audioserver、蓝牙、控制看门狗。")
                    .setPositiveButton("恢复", (d, w) -> {
                        try {
                            io.execute(() -> {
                                Recovery.restoreAll(this, prefs);
                                ui.post(() -> {
                                    updatingUi = true;
                                    if (master != null) master.setChecked(false);
                                    updatingUi = false;
                                    refreshStatus();
                                    toast("已恢复所有声音");
                                });
                            });
                        } catch (Throwable ignored) {}
                    })
                    .setNegativeButton("取消", (d, w) -> rollbackMasterSwitch())
                    .setOnCancelListener(d -> rollbackMasterSwitch())
                    .show();
        }
    }

    private void onShizuku() {
        try {
            if (!ShizukuBridge.available()) {
                new AlertDialog.Builder(this)
                        .setTitle("Shizuku 未启动")
                        .setMessage("请先安装并启动 Shizuku：打开 Shizuku →「无线调试启动」→ 同意配对（Android 11+ 全程无需电脑；已 Root 设备也可在 Shizuku 内用 root 启动）。启动完成后回到本应用，再点【Shizuku 一键授权】。")
                        .setPositiveButton("打开 Shizuku", (d, w) -> {
                            try {
                                Intent i = getPackageManager().getLaunchIntentForPackage("dev.rikka.shizuku");
                                if (i != null) startActivity(i);
                            } catch (Throwable ignored) {}
                        })
                        .setNegativeButton("关闭", null)
                        .show();
                return;
            }
            if (ShizukuBridge.authorized()) {
                toast("正在通过 Shizuku 授权…");
                try { io.execute(this::runShizukuProvision); } catch (Throwable ignored) {}
            } else {
                shizukuKnown = true;
                ShizukuBridge.requestPermission(ShizukuBridge.REQUEST_CODE);
                toast("请在 Shizuku 弹窗中允许授权");
            }
        } catch (Throwable t) {
            toast("Shizuku 操作失败: " + t);
        }
    }

    private void runShizukuProvision() {
        ShizukuBridge.Result r = ShizukuBridge.provision(this);
        Logs.add("Shizuku 一键授权" + (r.ok() ? "成功" : "失败"));
        if (!r.ok()) Logs.add("Shizuku 输出：\n" + r.trim());
        ui.post(() -> {
            refreshStatus();
            toast(r.ok() ? "Shizuku 授权完成" : "Shizuku 授权失败，请查看日志");
        });
    }

    private void onDeploy() {
        toast("正在执行 Root 部署…");
        try {
            io.execute(() -> {
                boolean root = Su.hasRoot();
                rootKnown = root;
                if (root) {
                    boolean ok = RootOps.provision(this, prefs);
                    RootOps.reapply(this, prefs);
                    Logs.add("Root 一键部署" + (ok ? "成功" : "失败"));
                    Logs.add(RootOps.diagnose(this, prefs));
                } else {
                    Logs.add("未检测到 Root。可改用 ADB 脚本或手动授权，标准模式依然有效。");
                }
                ui.post(() -> {
                    refreshStatus();
                    toast(root ? "Root 部署完成" : "未检测到 Root");
                });
            });
        } catch (Throwable ignored) {}
    }

    private void onPermissions() {
        String[] items = {
                "① 写入系统设置（必须）",
                "② 勿扰访问（必须）",
                "③ 无障碍服务 · 音量键拦截（强烈建议）",
                "④ 电池优化白名单（建议）",
                "⑤ 通知权限（Android 13+）"
        };
        new AlertDialog.Builder(this)
                .setTitle("手动授予权限")
                .setItems(items, (d, which) -> {
                    try {
                        switch (which) {
                            case 0:
                                startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                                        Uri.parse("package:" + getPackageName())));
                                break;
                            case 1:
                                startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
                                break;
                            case 2:
                                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                                break;
                            case 3:
                                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:" + getPackageName())));
                                break;
                            case 4:
                                requestNotifPermission();
                                break;
                            default:
                                break;
                        }
                    } catch (Throwable t) {
                        toast("无法打开设置页: " + t);
                    }
                })
                .setMessage("有 Root 时点【Root 一键部署】可自动完成以上授权。")
                .show();
    }

    private void onAdb() {
        String cmds = "# 静音者 · 无线 ADB 授权（手机与电脑连同一个 Wi-Fi）\n"
                + "# 手机：设置 → 开发者选项 → 无线调试 → 打开（Android 11+）\n"
                + "# 首次连接：点“使用配对码配对设备”，手机显示 IP:配对端口 和 6 位配对码\n"
                + "adb pair 192.168.1.23:37123 123456\n"
                + "\n"
                + "# 配对成功后，用“无线调试”主界面的 IP:端口 连接（连接端口通常与配对端口不同）\n"
                + "adb connect 192.168.1.23:5555\n"
                + "adb devices                        # 确认出现 192.168.1.23:5555  device\n"
                + "\n"
                + "# 后续授权命令都带 -s <IP:端口>（Windows 示例；macOS/Linux 用 $SERIAL）\n"
                + "set SERIAL=192.168.1.23:5555\n"
                + "adb -s %SERIAL% install -r SoundKiller.apk\n"
                + "adb -s %SERIAL% shell pm grant com.soundkiller android.permission.POST_NOTIFICATIONS\n"
                + "adb -s %SERIAL% shell appops set com.soundkiller android:write_settings allow\n"
                + "adb -s %SERIAL% shell cmd notification allow_dnd com.soundkiller\n"
                + "adb -s %SERIAL% shell settings put secure enabled_accessibility_services com.soundkiller/com.soundkiller.core.KeyFilterService\n"
                + "adb -s %SERIAL% shell settings put secure accessibility_enabled 1\n"
                + "adb -s %SERIAL% shell cmd deviceidle whitelist +com.soundkiller\n"
                + "adb -s %SERIAL% shell am start -n com.soundkiller/.MainActivity\n"
                + "\n"
                + "# 一键脚本（无线优先：自动 mDNS 发现 / 配对 / 连接 + 8 步授权）\n"
                + "powershell -File scripts\\provision-adb.ps1 -PairCode 123456\n"
                + "bash scripts/provision-adb.sh --pair-code 123456\n"
                + "\n"
                + "# 提示：adb mdns services 可查看 _adb-tls-pairing / _adb-tls-connect；\n"
                + "# Android 10 及以下：先 USB 执行 adb tcpip 5555，再 adb connect <IP>:5555\n"
                + "# 安全：配对码一次性，仅在可信局域网使用；完成后可在手机开发者选项关闭无线调试";
        new AlertDialog.Builder(this)
                .setTitle("无线 ADB 授权命令")
                .setMessage(cmds)
                .setPositiveButton("复制全部", (d, w) -> copyToClipboard(cmds, "已复制无线 ADB 命令"))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void onDiagnose() {
        toast("正在收集诊断信息…");
        try {
            io.execute(() -> {
                Logs.add("===== 系统诊断开始 =====");
                try {
                    Logs.add(RootOps.diagnose(this, prefs));
                } catch (Throwable t) {
                    Logs.add("root 诊断失败: " + t);
                }
                Logs.add(appDiagnose());
                Logs.add("===== 系统诊断结束（可点日志区【复制】） =====");
                ui.post(this::refreshStatus);
            });
        } catch (Throwable ignored) {}
    }

    private String appDiagnose() {
        StringBuilder sb = new StringBuilder();
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        sb.append("写设置权限: ").append(Settings.System.canWrite(this)).append('\n');
        sb.append("勿扰权限: ").append(nm != null && nm.isNotificationPolicyAccessGranted()).append('\n');
        sb.append("无障碍: ").append(isAccessibilityEnabled()).append('\n');
        sb.append("电池白名单: ").append(pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())).append('\n');
        sb.append("服务运行: ").append(EnforcerService.isRunning()).append('\n');
        sb.append("Shizuku: ").append(ShizukuBridge.available()
                ? (ShizukuBridge.authorized() ? "已授权 uid=" + ShizukuBridge.uid() : "未授权")
                : "未启动").append('\n');
        sb.append("按键拦截服务: ").append(KeyFilterService.isConnected()).append('\n');
        if (am != null) {
            sb.append("音量 music=").append(am.getStreamVolume(AudioManager.STREAM_MUSIC))
                    .append(" ring=").append(am.getStreamVolume(AudioManager.STREAM_RING))
                    .append(" alarm=").append(am.getStreamVolume(AudioManager.STREAM_ALARM))
                    .append(" notif=").append(am.getStreamVolume(AudioManager.STREAM_NOTIFICATION))
                    .append(" system=").append(am.getStreamVolume(AudioManager.STREAM_SYSTEM)).append('\n');
            sb.append("铃声模式: ").append(am.getRingerMode()).append('\n');
        }
        sb.append("模式: ").append(modeName(prefs.mode())).append("  enabled=").append(prefs.enabled()).append('\n');
        sb.append("rootProvisioned=").append(prefs.rootProvisioned()).append('\n');
        sb.append("快照: volumes=").append(prefs.snapVolumes() != null)
                .append(" settings=").append(prefs.snapSettings() != null)
                .append(" ringer=").append(prefs.snapRinger())
                .append(" dnd=").append(prefs.snapDnd())
                .append(" zen=").append(prefs.snapZen())
                .append(" bt=").append(prefs.snapBt()).append('\n');
        return sb.toString();
    }

    private void onRestore() {
        new AlertDialog.Builder(this)
                .setTitle("恢复所有声音？")
                .setMessage("将恢复音量、铃声、勿扰、提示音、震动、audioserver 与蓝牙，并移除 root 看门狗。")
                .setPositiveButton("恢复", (d, w) -> {
                    try {
                        io.execute(() -> {
                            Recovery.restoreAll(this, prefs);
                            ui.post(() -> {
                                updatingUi = true;
                                if (master != null) master.setChecked(false);
                                updatingUi = false;
                                refreshStatus();
                                toast("已恢复");
                            });
                        });
                    } catch (Throwable ignored) {}
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showNoRootHint() {
        new AlertDialog.Builder(this)
                .setTitle("未检测到 Root，当前为标准模式")
                .setMessage("标准模式仍然会把所有音频流归零并强制静音、开启勿扰，但无法硬杀震动 HAL、无法在 App 被杀后自启。\n\n想要彻底效果：\n1) 在 Magisk/SukiSU 中给本应用授权 root，再点【Root 一键部署】；\n2) 或用电脑执行 ADB 授权脚本（见应用内【显示 ADB 授权命令】）。")
                .setPositiveButton("查看 ADB 命令", (d, w) -> onAdb())
                .setNegativeButton("知道了", null)
                .show();
    }

    private void requestNotifPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 100);
            }
        } catch (Throwable ignored) {}
    }

    private void copyToClipboard(String s, String tip) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("soundkiller", s));
            toast(tip);
        } catch (Throwable t) {
            toast("复制失败: " + t);
        }
    }

    private void appendLog(String line) {
        if (logView == null) return;
        logView.append(line);
        logView.append("\n");
        if (logView.length() > 60000) logView.setText(Logs.dump());
        // 用 scrollTo 而非 fullScroll：fullScroll 会 requestFocus，焦点传播到外层页面
        // 会让整个页面自动滚到日志区（用户看到的“界面乱跳”）。scrollTo 不碰焦点。
        scrollLogToBottom();
    }

    /** 仅滚动日志区自身到底部，不请求焦点、不影响外层页面滚动位置。 */
    private void scrollLogToBottom() {
        if (logScroll == null || logView == null) return;
        try {
            int target = Math.max(0, logView.getHeight() - logScroll.getHeight());
            logScroll.scrollTo(0, target);
        } catch (Throwable ignored) {}
    }

    private void setLogText(String text) {
        if (logView == null) return;
        logView.setText(text == null ? "" : text);
        logScroll.post(this::scrollLogToBottom);
    }

    private void toast(String msg) {
        ui.post(() -> {
            try { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) {}
        });
    }
}