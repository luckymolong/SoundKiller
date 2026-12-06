package com.soundkiller.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** su 调用封装：优先常见路径，失败回退 PATH 中的 su。 */
public final class Su {

    public static final class Result {
        public final int code;
        public final String out;

        public Result(int code, String out) { this.code = code; this.out = out == null ? "" : out; }
        public boolean ok() { return code == 0; }
        public String trim() { return out.trim(); }
        @Override public String toString() { return "code=" + code + " out=" + trim(); }
    }

    private static final String[] CANDIDATES = {
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su",
            "/data/adb/magisk/su"
    };

    private static volatile String sSuPath;
    private static volatile Boolean sRoot;
    private static volatile long sCheckedAt;

    private Su() {}

    public static synchronized String suPath() {
        if (sSuPath != null) return sSuPath;
        for (String p : CANDIDATES) {
            try {
                File f = new File(p);
                if (f.exists() && f.canExecute()) { sSuPath = p; return p; }
            } catch (Throwable ignored) {}
        }
        sSuPath = "su";
        return sSuPath;
    }

    /** 是否有可用 root（结果缓存；未获得 root 时 20 秒后允许重试）。 */
    public static boolean hasRoot() {
        Boolean r = sRoot;
        if (r != null) {
            long ttl = r ? 120000 : 20000;
            if (System.currentTimeMillis() - sCheckedAt < ttl) return r;
        }
        synchronized (Su.class) {
            if (sRoot != null) {
                long ttl = sRoot ? 120000 : 20000;
                if (System.currentTimeMillis() - sCheckedAt < ttl) return sRoot;
            }
            Result res = runRaw(Arrays.asList(suPath(), "-c", "id"), 20000);
            boolean ok = res.out.contains("uid=0");
            if (!ok) {
                Result shell = runRaw(Arrays.asList("/system/bin/sh", "-c", "id"), 5000);
                ok = shell.out.contains("uid=0");
            }
            sRoot = ok;
            sCheckedAt = System.currentTimeMillis();
            return ok;
        }
    }

    public static void invalidateRootCache() { sRoot = null; sCheckedAt = 0; }

    public static Result exec(String cmd) { return exec(cmd, 25000); }

    public static Result exec(String cmd, int timeoutMs) {
        List<String> args = new ArrayList<>();
        args.add(suPath());
        args.add("-c");
        args.add(cmd);
        return runRaw(args, timeoutMs);
    }

    private static Result runRaw(List<String> args, int timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(args).redirectErrorStream(true);
            p = pb.start();
            try { p.getOutputStream().close(); } catch (Throwable ignored) {}
            final ByteArrayOutputStream buf = new ByteArrayOutputStream();
            final InputStream is = p.getInputStream();
            Thread reader = new Thread(() -> {
                try {
                    byte[] b = new byte[8192];
                    int n;
                    while ((n = is.read(b)) > 0) buf.write(b, 0, n);
                } catch (Throwable ignored) {
                } finally {
                    try { is.close(); } catch (Throwable ignored) {}
                }
            });
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(Math.max(1000, timeoutMs), TimeUnit.MILLISECONDS);
            if (!done) {
                try { p.destroyForcibly(); } catch (Throwable ignored) {}
                reader.join(800);
                return new Result(-1, buf.toString("UTF-8") + "\n[timeout]");
            }
            reader.join(1200);
            return new Result(p.exitValue(), buf.toString(StandardCharsets.UTF_8.name()));
        } catch (Throwable t) {
            if (p != null) try { p.destroyForcibly(); } catch (Throwable ignored) {}
            return new Result(-1, "exec failed: " + t);
        }
    }
}