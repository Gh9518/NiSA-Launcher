package io.github.ybshayu.ns.recv;

import android.app.Notification;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.diag.FlightLog;

/**
 * Reads playback metadata and transport actions from the officially installed
 * FnMusic app's media notification, and registers a RemoteController on API 19
 * for duration / progress / accurate play state.
 *
 * <p>Enabling this listener once in system Settings - Security - Notification
 * access is the only setup required on the head unit; no network credentials
 * are handled by NiSA itself.
 */
public class FnMusicListenerService extends NotificationListenerService {

    private static final String TAG = "FnMusicListener";
    private static volatile FnMusicListenerService instance;
    private Object remote19;
    private FnMusicSession21 session21;
    private static long lastExtrasLogAt;
    private static long lastScanLogAt;
    private static long lastOtherLogAt;

    /** v1.0.37：切换回飞牛/汽水控件时立即重扫活动通知，恢复当前歌名与歌词。 */
    public static void rescanActive() {
        FnMusicListenerService s = instance;
        if (s != null) s.scanActive();
    }

    @Override
    public void onCreate() {
        instance = this;
        super.onCreate();
        FnMusicBridge.setListenerBound(true);
        fnLog("ON_CREATE api=" + Build.VERSION.SDK_INT);
        try {
            FnMusicBridge.setHub(DataHub.get(this));
        } catch (Throwable t) {
            Log.w(TAG, "DataHub.get failed: " + t);
        }
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                session21 = new FnMusicSession21(this);
                FnMusicBridge.attachSession(session21);
                session21.start();
                Log.i(TAG, "MediaSession bridge started");
                fnLog("SESSION_BRIDGE started");
            } catch (Throwable t) {
                Log.w(TAG, "MediaSession bridge unavailable: " + t);
                fnLog("SESSION_BRIDGE failed: " + t);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            try {
                remote19 = new FnMusicRemote19(this);
                FnMusicBridge.attachRemote19(remote19);
            } catch (Throwable t) {
                Log.w(TAG, "RemoteController unavailable: " + t);
            }
        }
        android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            public void run() {
                scanActive();
            }
        }, 800L);
        h.postDelayed(new Runnable() {
            public void run() {
                scanActive();
                if (session21 != null) session21.kick();
            }
        }, 3000L);
    }

    /**
     * API 21+ 回调（编译基准 4.4.2 没有该方法，因此不加 @Override；
     * 在 Android 8.1 上系统会按签名回调）。
     */
    public void onListenerConnected() {
        Log.i(TAG, "listener connected");
        FnMusicBridge.setListenerBound(true);
        fnLog("CONNECTED");
        if (session21 != null) session21.kick();
        FnMusicBridge.diagnose(getApplicationContext(), true);
        scanActive();
    }

    /**
     * API 19 has no onListenerConnected(); scan active notifications once bound.
     * v1.0.35：除解析目标音乐通知外，抽样列出全部活跃通知与媒体会话包名，
     * 以识别「改名的飞牛音乐」并在日志里区分「通知没到」与「包名不匹配」。
     */
    private void scanActive() {
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < active.length; i++) {
                StatusBarNotification sbn = active[i];
                String pkg = sbn.getPackageName();
                Notification n = sbn.getNotification();
                String title = n == null || n.extras == null ? ""
                        : String.valueOf(n.extras.get(Notification.EXTRA_TITLE));
                boolean media = n != null && n.extras != null
                        && n.extras.containsKey("android.mediaSession");
                if (FnMusicBridge.isActivePackage(pkg)) {
                    parse(sbn);
                } else if (media) {
                    FnMusicBridge.rememberDynamicPackage(getApplicationContext(), pkg, title);
                }
                if (sb.length() < 300) {
                    sb.append(pkg).append(media ? "*" : "").append(' ');
                }
            }
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastScanLogAt > 15000L) {
                lastScanLogAt = now;
                fnLog("ACTIVE_NOTIFY n=" + active.length + " " + sb);
            }
        } catch (Throwable t) {
            Log.w(TAG, "initial scan failed: " + t);
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        if (FnMusicBridge.isActivePackage(sbn.getPackageName())) {
            try {
                parse(sbn);
            } catch (Throwable t) {
                Log.w(TAG, "parse notification failed: " + t);
            }
            return;
        }
        /* 非白名单包发的媒体通知：可用于发现改名安装的飞牛分支。 */
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null || !n.extras.containsKey("android.mediaSession")) return;
        String title = String.valueOf(n.extras.get(Notification.EXTRA_TITLE));
        if (FnMusicBridge.rememberDynamicPackage(getApplicationContext(),
                sbn.getPackageName(), title)) {
            parse(sbn);
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastOtherLogAt > 30000L) {
            lastOtherLogAt = now;
            fnLog("OTHER_MEDIA pkg=" + sbn.getPackageName() + " title=" + safe(title));
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) return;
        FnMusicBridge.onNotificationRemoved(sbn.getPackageName());
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        FnMusicBridge.setListenerBound(false);
        fnLog("ON_DESTROY");
        if (session21 != null) {
            try {
                session21.stop();
            } catch (Throwable ignored) {
            }
            session21 = null;
            FnMusicBridge.attachSession(null);
        }
        if (remote19 != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            try {
                ((FnMusicRemote19) remote19).close(this);
            } catch (Throwable ignored) {
            }
            remote19 = null;
            FnMusicBridge.attachRemote19(null);
        }
        super.onDestroy();
    }

    private void parse(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n == null) return;
        Bundle ex = n.extras;
        String title = firstNonEmpty(ex, Notification.EXTRA_TITLE_BIG,
                Notification.EXTRA_TITLE);
        String text = ex == null ? null : ex.getString(Notification.EXTRA_TEXT);
        String sub = ex == null ? null : ex.getString(Notification.EXTRA_SUB_TEXT);

        if (isBlank(title) && n.tickerText != null) {
            title = n.tickerText.toString();
        }
        String artist = "";
        String album = "";
        String lyric = "";
        /* v1.0.40：飞牛音乐车机版把当前歌词写在 android.text，歌名/歌手写在
         * android.title（如 title="在草地上肆意奔跑 - 傅如乔"、text="要肆意奔跑白天到晚上"）。
         * 旧实现把 text 一律当 artist，且仅在苛刻的「同曲逐行变化 + 专辑为空」时才
         * 认作歌词，导致播放控件只显示歌名、歌词行长期为空。 */
        boolean titleHasArtist = title != null
                && (title.contains(" - ") || title.contains(" / "));
        if (text != null && (titleHasArtist || text.indexOf('\n') >= 0)) {
            String[] rows = text.split("\n");
            String last = "";
            for (int i = 0; i < rows.length; i++) {
                String r = rows[i].trim();
                if (r.length() > 0) last = r;
            }
            lyric = last.length() > 0 ? last : text.trim();
            if (titleHasArtist) {
                int sep = title.indexOf(" - ");
                if (sep <= 0) sep = title.indexOf(" / ");
                if (sep > 0) {
                    artist = title.substring(sep + 3).trim();
                    title = title.substring(0, sep).trim();
                }
            }
        } else if (text != null) {
            int dash = text.indexOf(" - ");
            if (dash > 0) {
                artist = text.substring(0, dash).trim();
                album = text.substring(dash + 3).trim();
            } else {
                artist = text.trim();
            }
        }
        if (isBlank(artist) && sub != null) artist = sub.trim();
        title = cleanTitle(title);

        boolean ongoing = (n.flags & (Notification.FLAG_ONGOING_EVENT
                | Notification.FLAG_FOREGROUND_SERVICE)) != 0;
        Object[] actions = n.actions == null ? null : n.actions;
        /* v1.0.30：媒体通知常带 MediaSession.Token，从它直接取时长与播放位置，
         * 补齐 MediaSessionManager 未覆盖 / 元数据缺 DURATION 时的时间栏。 */
        long[] timing = mediaSessionTiming(n);
        logExtras(ex, timing[0], timing[1]);
        FnMusicBridge.onNotification(sbn.getPackageName(), title, artist, album,
                ongoing, actions, Math.max(0L, timing[0]), timing[1], lyric);
    }

    /** 从通知 extras 的 android.mediaSession token 反射读取 DURATION 与 PlaybackState.position。 */
    private long[] mediaSessionTiming(Notification n) {
        long[] out = new long[]{-1L, -1L};
        if (Build.VERSION.SDK_INT < 21 || n.extras == null) return out;
        try {
            Object token = n.extras.getParcelable("android.mediaSession");
            if (token == null) return out;
            Class<?> ctrlCls = Class.forName("android.media.session.MediaController");
            Class<?> tokenCls = Class.forName("android.media.session.MediaSession$Token");
            Object ctrl = ctrlCls.getConstructor(Context.class, tokenCls)
                    .newInstance(getApplicationContext(), token);
            try {
                Object meta = ctrlCls.getMethod("getMetadata").invoke(ctrl);
                if (meta != null) {
                    Object d = meta.getClass().getMethod("getLong", String.class)
                            .invoke(meta, "android.media.metadata.DURATION");
                    if (d instanceof Number) out[0] = ((Number) d).longValue();
                }
                Object st = ctrlCls.getMethod("getPlaybackState").invoke(ctrl);
                if (st != null) {
                    Object p = st.getClass().getMethod("getPosition").invoke(st);
                    if (p instanceof Number) {
                        long pos = ((Number) p).longValue();
                        Object s = st.getClass().getMethod("getState").invoke(st);
                        int state = s instanceof Number ? ((Number) s).intValue() : 0;
                        Object sp = st.getClass().getMethod("getPlaybackSpeed").invoke(st);
                        float speed = sp instanceof Number ? ((Number) sp).floatValue() : 0f;
                        if (state == 3 && speed > 0f) {
                            Object u = st.getClass().getMethod("getLastPositionUpdateTime").invoke(st);
                            if (u instanceof Number) {
                                long dt = android.os.SystemClock.elapsedRealtime()
                                        - ((Number) u).longValue();
                                if (dt > 0 && dt < 600000L) pos += (long) (dt * (double) speed);
                            }
                        }
                        out[1] = Math.max(0L, pos);
                    }
                }
            } finally {
                try { ctrlCls.getMethod("release").invoke(ctrl); } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private void fnLog(String msg) {
        try {
            FlightLog.get(getApplicationContext()).log("FNMUSIC", msg);
        } catch (Throwable ignored) {
        }
        Log.i(TAG, msg);
    }

    private static String safe(String s) {
        return s == null ? "" : (s.length() > 80 ? s.substring(0, 80) : s);
    }

    /** 15 秒节流记录通知 extras 键名与读到的时长/位置，便于真机核对协议。 */
    private void logExtras(Bundle ex, long dur, long pos) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastExtrasLogAt < 15000L) return;
        lastExtrasLogAt = now;
        StringBuilder sb = new StringBuilder();
        if (ex != null) {
            for (String k : ex.keySet()) sb.append(k).append(',');
        }
        fnLog("NOTIFY_EXTRAS dur=" + dur + " pos=" + pos + " keys=" + sb);
    }

    private static String firstNonEmpty(Bundle ex, String a, String b) {
        if (ex == null) return null;
        String v = ex.getString(a);
        if (!isBlank(v)) return v;
        return ex.getString(b);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().length() == 0;
    }

    private static String cleanTitle(String s) {
        if (s == null) return "";
        s = s.trim();
        String[] prefixes = {"正在播放：", "正在播放:", "播放中：", "播放中:"};
        for (int i = 0; i < prefixes.length; i++) {
            if (s.startsWith(prefixes[i])) s = s.substring(prefixes[i].length()).trim();
        }
        return s;
    }
}
