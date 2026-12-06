package com.soundkiller.core;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** 简单的内存日志，供界面展示与复制。 */
public final class Logs {

    public interface Listener { void onLog(String line); }

    private static final int MAX = 500;
    private static final LinkedList<String> LINES = new LinkedList<>();
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private Logs() {}

    public static synchronized void add(String msg) {
        if (msg == null) return;
        String[] parts = msg.split("\n");
        long now = System.currentTimeMillis();
        for (String p : parts) {
            String line = "[" + FMT.format(new Date(now)) + "] " + p;
            LINES.add(line);
            while (LINES.size() > MAX) LINES.removeFirst();
            Log.i("SoundKiller", line);
            for (Listener l : LISTENERS) {
                try { l.onLog(line); } catch (Throwable ignored) {}
            }
        }
    }

    public static void add(String tag, String msg) { add("[" + tag + "] " + msg); }

    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        for (String l : LINES) sb.append(l).append('\n');
        return sb.toString();
    }

    public static synchronized void clear() { LINES.clear(); }

    public static void addListener(Listener l) { if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l); }
    public static void removeListener(Listener l) { LISTENERS.remove(l); }
}
