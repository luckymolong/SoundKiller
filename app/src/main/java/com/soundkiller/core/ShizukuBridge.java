package com.soundkiller.core;

import android.content.Context;
import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import rikka.shizuku.Shizuku;

/**
 * Shizuku 桥接：把授权动作交给 Shizuku 的 shell（uid 2000，等价无线 ADB，但不需要电脑）。
 *
 * 说明：
 *  - Shizuku 官方从 API 13.1.1 起把 newProcess 改为非公开方法，这里用反射调用；
 *    运行在 Shizuku shell 里执行的命令与 adb shell 完全等价。
 *  - 权限请求沿用 Shizuku 的 OnRequestPermissionResultListener。
 *  - Shizuku 需先用「无线调试启动（Android 11+）」或 root 启动，无需电脑配对。
 */
public final class ShizukuBridge {

    public static final int REQUEST_CODE = 1001;

    private static Method sNewProcess;

    static {
        try {
            sNewProcess = Shizuku.class.getDeclaredMethod(
                    "newProcess", String[].class, String[].class, String.class);
            sNewProcess.setAccessible(true);
        } catch (Throwable ignored) {}
    }

    public static final class Result {
        public final int code;
        public final String out;

        public Result(int code, String out) { this.code = code; this.out = out == null ? "" : out; }
        public boolean ok() { return code == 0; }
        public String trim() { return out.trim(); }
        @Override public String toString() { return "code=" + code + " out=" + trim(); }
    }

    private ShizukuBridge() {}

    // ----------------------------------------------------------- 状态

    /** Shizuku 服务是否已启动（binder 可用）。 */
    public static boolean available() {
        try {
            return Shizuku.getVersion() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Shizuku 是否已授予本应用权限。 */
    public static boolean authorized() {
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static int uid() {
        try {
            return Shizuku.getUid();
        } catch (Throwable t) {
            return -1;
        }
    }

    public static void requestPermission(int code) {
        try {
            Shizuku.requestPermission(code);
        } catch (Throwable t) {
            Logs.add("Shizuku 请求权限失败: " + t);
        }
    }

    public static void addPermissionListener(Shizuku.OnRequestPermissionResultListener l) {
        try {
            Shizuku.addRequestPermissionResultListener(l);
        } catch (Throwable ignored) {}
    }

    public static void removePermissionListener(Shizuku.OnRequestPermissionResultListener l) {
        try {
            Shizuku.removeRequestPermissionResultListener(l);
        } catch (Throwable ignored) {}
    }

    /** Shizuku 的权限结果接口（v11+）。 */
    public interface OnPermissionResultListener extends Shizuku.OnRequestPermissionResultListener {}

    // ----------------------------------------------------------- 执行命令

    /** 以 Shizuku shell 身份执行一段 shell 命令（可多行）。 */
    public static Result exec(String cmd) {
        try {
            String[] argv = {"sh", "-c", cmd};
            Process p = newProcess(argv, null, null);
            if (p == null) return new Result(-1, "Shizuku newProcess 不可用（API 版本不兼容）");
            try { p.getOutputStream().close(); } catch (Throwable ignored) {}

            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final ByteArrayOutputStream err = new ByteArrayOutputStream();
            InputStream is = p.getInputStream();
            InputStream es = p.getErrorStream();
            Thread r = readThread(is, out);
            Thread e = readThread(es, err);
            r.setDaemon(true); e.setDaemon(true);
            r.start(); e.start();

            boolean done = p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
            }
            r.join(1200); e.join(1200);
            String combined = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (err.size() > 0) {
                combined += new String(err.toByteArray(), StandardCharsets.UTF_8);
            }
            if (!done) return new Result(-1, combined + "\n[timeout]");
            return new Result(p.exitValue(), combined);
        } catch (Throwable t) {
            return new Result(-1, "exec failed: " + t);
        }
    }

    private static Process newProcess(String[] argv, String[] env, String dir) {
        try {
            return (Process) sNewProcess.invoke(null, argv, env, dir);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Thread readThread(InputStream is, final ByteArrayOutputStream buf) {
        return new Thread(() -> {
            try {
                byte[] b = new byte[8192];
                int n;
                while ((n = is.read(b)) > 0) buf.write(b, 0, n);
            } catch (Throwable ignored) {} finally {
                try { is.close(); } catch (Throwable ignored) {}
            }
        });
    }

    // ----------------------------------------------------------- 一键授权

    /** 用 Shizuku shell 完成全部授权（等价 PC 端无线 ADB 脚本，免电脑）。 */
    public static Result provision(Context c) {
        if (!available() || !authorized()) {
            return new Result(-1, "Shizuku 未授权或未启动");
        }
        String pkg = c.getPackageName();
        String comp = pkg + "/" + KeyFilterService.class.getName();

        StringBuilder batch = new StringBuilder();
        batch.append("appops set ").append(pkg).append(" android:write_settings allow\n");
        batch.append("cmd notification allow_dnd ").append(pkg).append("\n");
        batch.append("pm grant ").append(pkg).append(" android.permission.POST_NOTIFICATIONS\n");
        batch.append("appops set ").append(pkg).append(" RUN_IN_BACKGROUND allow\n");
        batch.append("appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND allow\n");
        batch.append("cmd deviceidle whitelist +").append(pkg).append("\n");

        // 无障碍：先读后合并，保留其他 App
        String cur = exec("settings get secure enabled_accessibility_services").trim();
        if (cur.contains("[timeout]") || cur.contains("Error")) cur = "";
        if ("null".equals(cur)) cur = "";
        List<String> items = new ArrayList<>();
        for (String s : cur.split(":")) {
            s = s.trim();
            if (!s.isEmpty()) items.add(s);
        }
        boolean has = false;
        for (String s : items) if (s.equals(comp) || s.endsWith("KeyFilterService")) has = true;
        if (!has) items.add(comp);
        StringBuilder merged = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) merged.append(':');
            merged.append(items.get(i));
        }
        batch.append("settings put secure enabled_accessibility_services '").append(merged).append("'\n");
        batch.append("settings put secure accessibility_enabled 1\n");

        Result r = exec(batch.toString());
        Logs.add("Shizuku 一键授权执行完成：" + (r.ok() ? "成功" : "失败"));
        if (!r.ok()) Logs.add("Shizuku 授权输出：" + r.trim());
        return r;
    }
}