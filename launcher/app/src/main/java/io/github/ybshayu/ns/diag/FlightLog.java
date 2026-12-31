package io.github.ybshayu.ns.diag;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;

/**
 * 飞行日志（诊断用）：写入应用私有外部目录
 * {@code Android/data/<包名>/files/nisalog/log-<日期>.txt}，无需存储权限。
 * 默认关闭，设置页可随时开关；14 天自动清理。
 */
public final class FlightLog {

    private static final String TAG = "FlightLog";
    private static final String DIR = "nisalog";
    private static final int PENDING_MAX = 3000;
    private static final long AUTO_FLUSH_MS = 5000;

    private volatile long mainBeatAt = SystemClock.elapsedRealtime();
    private long lastWatchdogLogAt;

    private static FlightLog sInstance;

    private final SimpleDateFormat ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS");
    private final SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd");
    private final Deque<String> pending = new ArrayDeque<String>(PENDING_MAX);
    private final Object lock = new Object();
    private final Context ctx;

    private final java.util.concurrent.ExecutorService io =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile boolean logEnabled = false;
    private long lastFlush;
    private boolean reportedFail;

    private FlightLog(Context c) {
        ctx = c.getApplicationContext();
        startAutoFlush();
        cleanupOldLogs();
    }

    public static synchronized FlightLog get(Context c) {
        if (sInstance == null) sInstance = new FlightLog(c);
        return sInstance;
    }

    public boolean isLogEnabled() {
        return logEnabled;
    }

    public void setLogEnabled(boolean en) {
        if (en) {
            logEnabled = true;
            logSync("FLIGHT", "日志记录已开启");
            logSync("FLIGHT", "版本 v" + ver());
        } else {
            logSync("FLIGHT", "日志记录已关闭");
            logEnabled = false;
        }
    }

    /** 立即清理全部日志（设置页按钮）。 */
    public void cleanNow() {
        submit(new Runnable() {
            @Override
            public void run() {
                deleteAllLogs(baseDir());
            }
        });
    }

    private File baseDir() {
        try {
            File base = ctx.getExternalFilesDir(null);
            if (base == null) base = ctx.getFilesDir();
            if (!base.exists()) base.mkdirs();
            return new File(base, DIR);
        } catch (Throwable t) {
            return null;
        }
    }

    private void cleanupOldLogs() {
        submit(new Runnable() {
            @Override
            public void run() {
                File dir = baseDir();
                if (dir == null) return;
                File[] fs = dir.listFiles();
                if (fs == null) return;
                long cutoff = System.currentTimeMillis() - 14L * 24 * 3600 * 1000;
                java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("yyyyMMdd");
                for (File f : fs) {
                    String n = f.getName();
                    if (!n.startsWith("log-") || !n.endsWith(".txt")) continue;
                    try {
                        df.setLenient(false);
                        java.util.Date d = df.parse(n.substring(4, n.length() - 4));
                        if (d.getTime() < cutoff && f.delete()) {
                            Log.i(TAG, "deleted old log " + n);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    private static void deleteAllLogs(File dir) {
        try {
            File[] fs = dir == null ? null : dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                String n = f.getName();
                if (n.startsWith("log-") && n.endsWith(".txt") && f.delete()) {
                    Log.i(TAG, "cleaned log " + n);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void startAutoFlush() {
        try {
            java.util.concurrent.ScheduledExecutorService s =
                    java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
            s.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    poll();
                }
            }, AUTO_FLUSH_MS, AUTO_FLUSH_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
            final android.os.Handler main =
                    new android.os.Handler(android.os.Looper.getMainLooper());
            final Thread mainThread = android.os.Looper.getMainLooper().getThread();
            s.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    long now = SystemClock.elapsedRealtime();
                    long lag = now - mainBeatAt;
                    if (lag > 8000 && now - lastWatchdogLogAt > 60000) {
                        lastWatchdogLogAt = now;
                        StringBuilder sb = new StringBuilder("主线程 ")
                                .append(lag / 1000).append("s 未响应（疑似卡顿/ANR）栈:");
                        StackTraceElement[] st = mainThread.getStackTrace();
                        for (int i = 0; i < st.length && i < 20; i++) {
                            sb.append(" | ").append(st[i].toString());
                        }
                        log("WATCHDOG", sb.toString());
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            mainBeatAt = SystemClock.elapsedRealtime();
                        }
                    });
                }
            }, 5000, 5000, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    private String ver() {
        try {
            android.content.pm.PackageInfo pi =
                    ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable t) {
            return "?";
        }
    }

    public void log(String tag, String msg) {
        if (!logEnabled) return;
        enqueue(tag, msg);
        poll();
    }

    private void enqueue(String tag, String msg) {
        String line = "[" + ts.format(new Date()) + "][" + tag + "] " + msg;
        synchronized (lock) {
            if (pending.size() >= PENDING_MAX) pending.pollFirst();
            pending.addLast(line);
        }
    }

    private void submit(final Runnable r) {
        try {
            io.execute(r);
        } catch (Throwable t) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    private void poll() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastFlush < 10000 && pending.size() < 200) return;
        submit(new Runnable() {
            @Override
            public void run() {
                doFlush();
            }
        });
    }

    /** 同步落盘（启动、开关切换使用）。 */
    public void logSync(String tag, String msg) {
        log(tag, msg);
        doFlush();
    }

    public String versionName() {
        return ver();
    }

    /** 崩溃兜底：绕过日志开关与队列直接写文件。 */
    public void crash(Thread thread, Throwable e) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('\n')
                .append("========== [CRASH] ==========\n")
                .append("[CRASH] v").append(ver()).append(" 运行 ")
                .append((SystemClock.elapsedRealtime() - mainBeatAt) / 1000)
                .append("s 线程=").append(thread == null ? "?" : thread.getName())
                .append('\n')
                .append("[CRASH] ").append(String.valueOf(e)).append('\n');
        if (e != null) {
            java.io.StringWriter sw = new java.io.StringWriter();
            java.io.PrintWriter pw = new java.io.PrintWriter(sw);
            e.printStackTrace(pw);
            pw.flush();
            sb.append(sw.toString());
        }
        sb.append("========== [CRASH END] ==========\n");
        try {
            File f = resolveFile();
            if (f != null) {
                FileOutputStream out = new FileOutputStream(f, true);
                out.write(sb.toString().getBytes("UTF-8"));
                out.flush();
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }

    public void flush() {
        doFlush();
    }

    private File resolveFile() {
        try {
            File base = baseDir();
            if (base == null) return null;
            return new File(base, "log-" + day.format(new Date()) + ".txt");
        } catch (Throwable t) {
            return null;
        }
    }

    private void doFlush() {
        lastFlush = SystemClock.elapsedRealtime();
        String[] lines;
        synchronized (lock) {
            if (pending.isEmpty()) return;
            lines = pending.toArray(new String[pending.size()]);
            pending.clear();
        }
        File f = resolveFile();
        if (f == null) {
            requeue(lines);
            return;
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f, true);
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append('\n');
            out.write(sb.toString().getBytes("UTF-8"));
            out.flush();
            reportedFail = false;
        } catch (Throwable t) {
            if (!reportedFail) {
                Log.e(TAG, "flush failed: " + t);
                reportedFail = true;
            }
            requeue(lines);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void requeue(String[] lines) {
        synchronized (lock) {
            for (int i = lines.length - 1; i >= 0; i--) {
                if (pending.size() >= PENDING_MAX) break;
                pending.addFirst(lines[i]);
            }
        }
    }
}
