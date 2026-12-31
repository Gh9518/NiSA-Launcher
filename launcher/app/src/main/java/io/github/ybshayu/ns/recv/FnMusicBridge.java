package io.github.ybshayu.ns.recv;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.diag.FlightLog;

/**
 * Bridge between the installed official FnMusic app and {@link DataHub}.
 *
 * <p>Data path:
 * <ol>
 *   <li><b>Android 5.0+（含真机 8.1 / API 27）</b>：{@link FnMusicSession21} 通过
 *       {@code MediaSessionManager.getActiveSessions()} 读取飞牛音乐 MediaSession 的
 *       歌曲元数据、播放状态、进度，并用 {@code TransportControls} 下发控制。
 *       飞牛音乐车机版随进程创建 MediaSession，切到后台仍保持，所以后台播放也能显示与控制。
 *       通知监听（{@link FnMusicListenerService}）继续作为元数据 / 控制兜底。</li>
 *   <li><b>Android 4.4（API 19）</b>：通知监听解析媒体通知，{@link FnMusicRemote19}
 *       （RemoteController）补充时长 / 进度。</li>
 *   <li>控制优先走 MediaSession TransportControls，其次通知 Action 的 PendingIntent，
 *       再次 RemoteController 媒体键，最后 {@code AudioManager} 媒体键兜底。</li>
 * </ol>
 *
 * <p>所有 API 21+ 类型都在 {@link FnMusicSession21} 内反射访问，本类与全工程编译基准
 * 仍然是 android-4.4.2。
 */
public final class FnMusicBridge {

    public static final String TAG = "FnMusicBridge";
    public static final String SERVICE_CLASS =
            "io.github.ybshayu.ns.recv.FnMusicListenerService";
    public static final String SETTINGS_ACTION =
            "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS";
    public static final String ENABLED_LISTENERS = "enabled_notification_listeners";

    /**
     * 支持的桌面音乐控件来源（v1.0.7）：
     * 0 = 飞牛音乐播放控件（官方 com.trim.music / 社区安卓 4.x 分支），
     * 1 = 汽水音乐播放控件（官方车机版 com.luna.music）。
     */
    public static final String[] PACKAGES_FN = {
            "com.trim.music",
            "com.tzge.miyintv.a4"
    };
    public static final String[] PACKAGES_QS = {
            "com.luna.music"
    };
    public static final String[] SOURCE_NAMES = {
            "飞牛音乐播放控件",
            "汽水音乐播放控件"
    };
    public static final String[] SOURCE_SHORT = {
            "飞牛音乐",
            "汽水音乐"
    };
    /** v1.0.36：播放控件右上角五档音源（与 Prefs.MUSIC_SRC_* 同序：2 直连 3 本地 4 蓝牙）。 */
    public static final String[] ALL_NAMES = {
            "飞牛音乐播放控件", "汽水音乐播放控件",
            "飞牛直连（漫游随机）", "本地音乐（USB）", "蓝牙音乐"
    };
    public static final String[] ALL_SHORT = {
            "飞牛控件", "汽水控件", "直连飞牛", "本地音乐", "蓝牙音乐"
    };

    /** 兼容旧调用：默认飞牛包名表。 */
    public static final String[] PACKAGES = PACKAGES_FN;

    public static final int CMD_TOGGLE = 0;
    public static final int CMD_PREV = 1;
    public static final int CMD_NEXT = 2;

    /** Only trust RemoteController updates while FnMusic notification is recent. */
    private static final long REMOTE_WINDOW_MS = 8000L;

    private static volatile DataHub hub;
    private static volatile Object remote19;
    private static volatile FnMusicSession21 session21;
    private static volatile Object[] notificationActions;
    private static volatile long lastNotificationMs = -1L;
    private static volatile long lastSessionMs = -1L;
    private static volatile boolean lastPlaying;
    private static volatile String lastTitle = "";
    private static volatile String sourcePackage = "";
    /**
     * 飞牛音乐把「当前歌词行」直接写进 MediaSession 的 ARTIST 字段并清空 ALBUM
     * （车机 / 蓝牙 AVRCP 没有独立歌词位，只能借用歌手位）。
     * 判据：同一首歌内（TITLE 不变）、ALBUM 为空、ARTIST 逐行变化 → 进入歌词模式。
     */
    private static volatile boolean artistIsLyric;
    private static volatile String lastArtistRaw = "";

    /** 通知路径存活标记（未拿到 MediaSession 时的兜底生命周期）。 */
    private static volatile boolean notifAlive;
    /** 是否已经通过 MediaSession 拿到过飞牛/汽水的数据。 */
    private static volatile boolean sessionSeen;
    /** MediaSession 当前是否在线（后台播放时持续为 true）。 */
    private static volatile boolean sessionAlive;
    private static volatile String sessionError = "";
    private static volatile boolean sessionLogged;
    private static volatile long lastSessionPosLogAt;

    /** 动态发现的飞牛系包名（应用名含「飞牛」或包名含 trim.music / feiniu 等）。 */
    private static volatile String[] fnExtra = null;
    private static volatile long fnExtraScanAt = 0L;
    /** 通知监听服务是否已绑定到系统（用于区分「未授权 / 未绑定」与「无媒体会话」）。 */
    private static volatile boolean listenerBound;
    private static volatile long lastDiagAt;

    private FnMusicBridge() {
    }

    public static void setHub(DataHub h) {
        hub = h;
    }

    public static DataHub getHub(Context c) {
        if (hub == null) hub = DataHub.get(c);
        return hub;
    }

    public static void attachRemote19(Object rc) {
        remote19 = rc;
    }

    static void attachSession(FnMusicSession21 s) {
        session21 = s;
    }

    /** 当前选中的音乐播放控件来源（0 飞牛 / 1 汽水），默认飞牛。 */
    public static int currentSource(Context c) {
        try {
            return new Prefs(c.getApplicationContext()).getMusicSource();
        } catch (Throwable ignored) {
            return Prefs.MUSIC_SRC_FN;
        }
    }

    public static String[] packagesFor(int source) {
        return source == Prefs.MUSIC_SRC_QS ? PACKAGES_QS : PACKAGES_FN;
    }

    public static String sourceName(Context c) {
        int s = currentSource(c);
        return s >= 0 && s < ALL_NAMES.length ? ALL_NAMES[s] : SOURCE_NAMES[0];
    }

    public static String sourceShort(Context c) {
        int s = currentSource(c);
        return s >= 0 && s < ALL_SHORT.length ? ALL_SHORT[s] : SOURCE_SHORT[0];
    }

    /** 旧调用兼容：默认来源的包名判定。 */
    public static boolean isFnMusicPackage(String pkg) {
        return contains(PACKAGES_FN, pkg);
    }

    /** 通知监听服务绑定状态由 Service 的 onCreate/onDestroy 维护。 */
    public static void setListenerBound(boolean bound) {
        if (listenerBound == bound) return;
        listenerBound = bound;
        log("LISTENER " + (bound ? "已绑定" : "已解绑"));
    }

    public static boolean isListenerBound() {
        return listenerBound;
    }

    /**
     * v1.0.35：从系统活跃通知里识别出飞牛系包名后立即纳入白名单，
     * 覆盖「改名分支 / 非标准包名」的安装包（动态包名缓存立即失效重扫）。
     */
    public static boolean rememberDynamicPackage(Context c, String pkg, String hint) {
        if (pkg == null || pkg.length() == 0) return false;
        String lower = pkg.toLowerCase(Locale.US);
        String h = hint == null ? "" : hint.toLowerCase(Locale.US);
        boolean hit = lower.contains("trim.music") || lower.contains("feiniu")
                || lower.contains("fnmusic") || lower.contains("miyintv")
                || h.contains("飞牛") || h.contains("fnmusic") || h.contains("feiniu");
        if (!hit) return false;
        synchronized (FnMusicBridge.class) {
            String[] old = fnExtra;
            if (old != null && contains(old, pkg)) return true;
            java.util.ArrayList<String> out = new java.util.ArrayList<String>();
            if (old != null) {
                for (int i = 0; i < old.length; i++) out.add(old[i]);
            }
            out.add(pkg);
            fnExtra = out.toArray(new String[out.size()]);
            fnExtraScanAt = 0L;
        }
        log("DISCOVER pkg=" + pkg + " hint=" + safe(hint));
        return true;
    }

    /** 当前选中的来源是否包含该包名（含动态发现的飞牛系包名）。 */
    public static boolean isActivePackage(String pkg) {
        if (pkg == null) return false;
        Context c = getContext();
        if (c != null) {
            int src = currentSource(c);
            /* v1.0.36：直连 / 本地 / 蓝牙为显式档，不让飞牛/汽水通知抢占播放控件。 */
            if (src >= Prefs.MUSIC_SRC_DIRECT) return false;
            if (contains(packagesFor(src), pkg)) return true;
            if (src == Prefs.MUSIC_SRC_FN) return contains(fnExtraPackages(c), pkg);
            return false;
        }
        return contains(PACKAGES_FN, pkg) || contains(PACKAGES_QS, pkg);
    }

    private static boolean contains(String[] arr, String pkg) {
        if (pkg == null || arr == null) return false;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equals(pkg)) return true;
        }
        return false;
    }

    /**
     * 官方包名优先；若本机装的是改名分支 / 不同包名，再按应用名含「飞牛」或
     * 包名含 trim.music / feiniu / fnmusic / miyintv 兜底发现（结果缓存）。
     */
    private static String[] fnExtraPackages(Context c) {
        long now = SystemClock.elapsedRealtime();
        String[] cached = fnExtra;
        if (cached != null && (cached.length > 0 || now - fnExtraScanAt < 30000L)) return cached;
        synchronized (FnMusicBridge.class) {
            now = SystemClock.elapsedRealtime();
            cached = fnExtra;
            if (cached != null && (cached.length > 0 || now - fnExtraScanAt < 30000L)) return cached;
            ArrayList<String> out = new ArrayList<String>();
            try {
                PackageManager pm = c.getPackageManager();
                List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                for (int i = 0; i < apps.size(); i++) {
                    ApplicationInfo ai = apps.get(i);
                    if (ai == null || ai.packageName == null) continue;
                    String pkg = ai.packageName;
                    String lower = pkg.toLowerCase(Locale.US);
                    boolean hit = lower.contains("trim.music") || lower.contains("feiniu")
                            || lower.contains("fnmusic") || lower.contains("miyintv");
                    if (!hit) {
                        try {
                            String label = String.valueOf(pm.getApplicationLabel(ai));
                            hit = label.contains("飞牛");
                        } catch (Throwable ignored) {
                        }
                    }
                    if (hit && !out.contains(pkg)) out.add(pkg);
                }
            } catch (Throwable ignored) {
            }
            fnExtra = out.toArray(new String[out.size()]);
            fnExtraScanAt = SystemClock.elapsedRealtime();
            return fnExtra;
        }
    }

    public static String installedPackage(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            int src = currentSource(c);
            String[] pkgs = packagesFor(src);
            for (int i = 0; i < pkgs.length; i++) {
                try {
                    pm.getPackageInfo(pkgs[i], 0);
                    return pkgs[i];
                } catch (PackageManager.NameNotFoundException ignored) {
                }
            }
            if (src == Prefs.MUSIC_SRC_FN) {
                String[] extra = fnExtraPackages(c);
                for (int i = 0; i < extra.length; i++) {
                    try {
                        pm.getPackageInfo(extra[i], 0);
                        return extra[i];
                    } catch (PackageManager.NameNotFoundException ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static boolean isAuthorized(Context c) {
        try {
            String enabled = Settings.Secure.getString(
                    c.getContentResolver(), ENABLED_LISTENERS);
            if (enabled != null) {
                String expect = c.getPackageName() + "/" + SERVICE_CLASS;
                if (enabled.contains(expect) || enabled.contains(SERVICE_CLASS)) return true;
            }
        } catch (Throwable ignored) {
        }
        // Android 8.x 兜底：直接问 NotificationManager 是否已授权本监听服务
        try {
            Object nm = c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                java.lang.reflect.Method m = nm.getClass().getMethod(
                        "isNotificationListenerAccessGranted", ComponentName.class);
                Object ok = m.invoke(nm, new ComponentName(c, FnMusicListenerService.class));
                if (Boolean.TRUE.equals(ok)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 安装更新后让系统尽快重绑通知监听服务（API 24+）。 */
    public static void requestRebindIfNeeded(Context c) {
        if (Build.VERSION.SDK_INT < 24) return;
        try {
            if (!isAuthorized(c)) return;
            Class<?> cls = Class.forName("android.service.notification.NotificationListenerService");
            java.lang.reflect.Method m = cls.getMethod("requestRebind", ComponentName.class);
            m.invoke(null, new ComponentName(c, FnMusicListenerService.class));
            log("REQUEST_REBIND");
        } catch (Throwable ignored) {
        }
    }

    public static void openNotificationSettings(Context c) {
        try {
            Intent i = new Intent(SETTINGS_ACTION);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "open notification settings failed: " + t);
        }
    }

    /** One-line status for the settings page and flight log. */
    public static String status(Context c) {
        int mode = currentSource(c);
        if (mode == Prefs.MUSIC_SRC_DIRECT) return FnDirectClient.get(c).status();
        if (mode == Prefs.MUSIC_SRC_USB) return "本地音乐（USB）· 车机音源直显";
        if (mode == Prefs.MUSIC_SRC_BT) return "蓝牙音乐 · 车机音源直显";
        String pkg = installedPackage(c);
        if (pkg == null) return "未检测到" + sourceShort(c);
        if (!isAuthorized(c)) return "已安装 " + pkg + " · 未开启通知读取";
        if (!listenerBound) return "已安装 " + pkg + " · 通知监听未绑定";
        if (sessionError.length() > 0) {
            return "已安装 " + pkg + " · 通知读取未生效";
        }
        if (sessionAlive) return "已连接 " + pkg + " · 播放信息已就绪";
        if (lastSessionMs > 0L || lastNotificationMs > 0L) return "已连接 " + pkg + " · 等待播放";
        return "已连接 " + pkg + " · 等待播放";
    }

    /**
     * v1.0.35：启动/巡检时把「授权、服务绑定、包名、会话」四项一次性写进日志，
     * 避免「后台播放识别不了」时日志里连 FNMUSIC 一行都没有、无从归因。
     */
    public static void diagnose(Context c, boolean force) {
        if (c == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastDiagAt < 60000L) return;
        lastDiagAt = now;
        boolean auth = isAuthorized(c);
        String pkg = installedPackage(c);
        log("DIAG 授权=" + auth + " 服务绑定=" + listenerBound
                + " 包名=" + (pkg == null ? "未安装" : pkg)
                + " 会话=" + sessionAlive + " 播放=" + lastPlaying);
        if (auth && !listenerBound) requestRebindIfNeeded(c);
    }

    /** 设置页切换来源后：清空旧来源的播放状态，等待新来源通知 / 媒体会话。 */
    public static void onSourceChanged() {
        DataHub h = hub;
        lastNotificationMs = -1L;
        lastSessionMs = -1L;
        notificationActions = null;
        lastPlaying = false;
        lastTitle = "";
        sourcePackage = "";
        notifAlive = false;
        sessionSeen = false;
        sessionAlive = false;
        sessionError = "";
        sessionLogged = false;
        artistIsLyric = false;
        lastArtistRaw = "";
        FnMusicSession21 s = session21;
        if (s != null) s.reset();
        if (h != null) {
            synchronized (h.fnSlot) {
                h.fnSlot.title = "";
                h.fnSlot.artist = "";
                h.fnSlot.album = "";
                h.fnSlot.lyricLine = "";
                h.fnSlot.durationMs = 0;
                h.fnSlot.realPosMs = -1;
                h.fnSlot.realPosAt = 0;
                h.fnSlot.playing = false;
            }
            h.clearFnMusic("切换音乐播放控件来源");
        }
        log("SOURCE_CHANGED");
    }

    /** v1.0.37：切回飞牛/汽水控件后主动重扫当前活动通知，恢复歌名与歌词。 */
    public static void rescanActive() {
        try {
            FnMusicListenerService.rescanActive();
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.0.47：通知 android.text 直出歌词行时直接写入 lyricLine。
     * 飞牛部分通知会把歌手名写进 android.text，按元数据排重，避免「lyric=杨丞琳」被当歌词。
     */
    private static boolean applyInlineLyric(DataHub.Music m, String lyricInline,
                                            String artist, String album) {
        String s = lyricInline == null ? "" : lyricInline.trim();
        if (s.length() == 0) return false;
        if (sameMeta(s, m.title) || sameMeta(s, artist) || sameMeta(s, album)) return false;
        if (!s.equals(m.lyricLine)) {
            m.lyricLine = s;
            return true;
        }
        return false;
    }

    private static boolean sameMeta(String a, String b) {
        if (a == null || b == null) return false;
        return a.trim().equalsIgnoreCase(b.trim());
    }

    /**
     * 把元数据里的 ARTIST 落到 fnSlot：正常是歌手；命中「同曲内 ALBUM 为空且 ARTIST 变化」时
     * 视为飞牛写入的当前歌词行，写入 lyricLine 并清空 artist（避免歌词串到歌手位）。
     *
     * @return lyricLine 是否发生变化（调用方据此决定是否 notifyMusicFromBridge）
     */
    private static boolean applyArtist(DataHub.Music m, String artist, String album,
                                       boolean titleChanged) {
        String a = artist == null ? "" : artist.trim();
        String al = album == null ? "" : album.trim();
        if (titleChanged) {
            artistIsLyric = false;
            lastArtistRaw = "";
            m.artist = "";
            m.lyricLine = "";
        }
        if (a.length() == 0) {
            if (!artistIsLyric && al.length() > 0) m.album = al;
            return false;
        }
        if (!artistIsLyric && al.length() == 0
                && lastArtistRaw.length() > 0 && !a.equals(lastArtistRaw)) {
            artistIsLyric = true;
            m.artist = "";
            log("LYRIC_MODE ARTIST 同曲逐行变化，按歌词处理: " + safe(a));
        }
        boolean changed = false;
        if (artistIsLyric) {
            if (!a.equals(m.lyricLine)) {
                m.lyricLine = a;
                changed = true;
            }
        } else {
            if (!a.equals(m.artist)) m.artist = a;
            if (al.length() > 0) m.album = al;
        }
        lastArtistRaw = a;
        return changed;
    }

    /** Called by FnMusicListenerService.onNotificationPosted（兼容旧签名）。 */
    public static void onNotification(String pkg, String title, String artist,
                                      String album, boolean ongoing, Object[] actions,
                                      long durationMs, long posMs) {
        onNotification(pkg, title, artist, album, ongoing, actions, durationMs, posMs, "");
    }

    /**
     * v1.0.40：增加通知直出的当前歌词行（飞牛音乐写在 android.text）。
     * 通知直接给出歌词时优先落到 lyricLine，不再依赖「同曲逐行变化」的间接推断。
     */
    public static void onNotification(String pkg, String title, String artist,
                                      String album, boolean ongoing, Object[] actions,
                                      long durationMs, long posMs, String lyricInline) {
        DataHub h = hub;
        if (h == null || !isActivePackage(pkg)) return;
        long now = SystemClock.elapsedRealtime();
        /* v1.0.29：MediaSession 是元数据权威。通知事件可能滞后于会话轮询到达，
         * 带着上一首的标题/歌手覆盖当前曲目（「偶尔显示不是正在播放的歌名」）。
         * 会话新鲜时通知只更新控制动作，不写任何元数据。 */
        boolean sessionFresh = sessionSeen && sessionAlive
                && lastSessionMs > 0 && now - lastSessionMs < 3000L;
        notificationActions = actions;
        lastNotificationMs = now;
        if (!sessionSeen) notifAlive = true;
        sourcePackage = pkg;
        h.selectFnMusic();
        if (sessionFresh) {
            log("NOTIFY pkg=" + pkg + " (会话权威，仅更新 actions="
                    + (actions == null ? 0 : actions.length) + ")");
            return;
        }

        Boolean hint = inferPlaying(actions);
        String cleanTitle = title == null ? "" : title;
        boolean titleChanged = cleanTitle.length() > 0 && !cleanTitle.equals(lastTitle);
        boolean stateChanged;
        boolean lyricChanged;
        boolean playingNow;
        synchronized (h.fnSlot) {
            DataHub.Music m = h.fnSlot;
            m.source = DataHub.SRC_FN_MUSIC;
            if (cleanTitle.length() > 0) m.title = cleanTitle;
            if (titleChanged) {
                m.playedMs = 0;
                m.realPosMs = posMs >= 0 ? posMs : -1;
                m.realPosAt = posMs >= 0 ? now : 0;
                m.durationMs = durationMs > 0 ? durationMs : 0;
                m.trackStartMs = now;
            }
            if (durationMs > 0) m.durationMs = durationMs;
            if (posMs >= 0) {
                m.realPosMs = posMs;
                m.realPosAt = now;
            }
            if (titleChanged) {
                artistIsLyric = false;
                lastArtistRaw = "";
                m.artist = "";
                m.lyricLine = "";
            }
            lyricChanged = applyInlineLyric(m, lyricInline, artist, album);
            if (!lyricChanged) lyricChanged = applyArtist(m, artist, album, false);
            boolean before = m.playing;
            // 通知上的 ONGOING 只是前台服务标记，不代表正在播放；
            // 有 MediaSession 时以会话状态为准，没有时再按动作文字 / ONGOING 推断。
            if (hint != null) m.playing = hint.booleanValue();
            else if (lastSessionMs <= 0L) m.playing = ongoing;
            stateChanged = before != m.playing;
            playingNow = m.playing;
            m.lastMetaAt = now;
        }
        lastPlaying = playingNow;
        if (titleChanged) lastTitle = cleanTitle;
        log("NOTIFY pkg=" + pkg + " playing=" + playingNow + " title=" + safe(cleanTitle)
                + " artist=" + safe(artist) + " lyric=" + safe(h.fnSlot.lyricLine)
                + " dur=" + durationMs + " pos=" + posMs
                + " actions=" + (actions == null ? 0 : actions.length));
        if (titleChanged || stateChanged || lyricChanged) h.notifyMusicFromBridge();
    }

    /** Called when the selected music app's media notification is removed. */
    public static void onNotificationRemoved(String pkg) {
        if (!isActivePackage(pkg)) return;
        DataHub h = hub;
        notificationActions = null;
        // API 21+ 且已有 MediaSession：通知移除（例如暂停/刷新）不立刻清空，
        // 由会话存活状态决定，避免后台播放时卡片闪退成「未播放」。
        if (Build.VERSION.SDK_INT >= 21 && (sessionSeen || sessionAlive)) {
            log("NOTIFY_REMOVED pkg=" + pkg + " (交给媒体会话判定)");
            return;
        }
        notifAlive = false;
        lastNotificationMs = -1L;
        lastPlaying = false;
        log("NOTIFY_REMOVED pkg=" + pkg);
        if (h != null) h.clearFnMusic("通知已移除");
    }

    /** Called by FnMusicSession21 when a MediaSession snapshot is available. */
    public static void onMediaSession(String pkg, String title, String artist, String album,
                                      long durationMs, boolean playing, long posMs, int state) {
        DataHub h = hub;
        if (h == null || !isActivePackage(pkg)) return;
        long now = SystemClock.elapsedRealtime();
        sessionSeen = true;
        sessionAlive = true;
        lastSessionMs = now;
        lastNotificationMs = now;
        sessionError = "";
        sourcePackage = pkg;
        String t = title == null ? "" : title.trim();
        boolean titleChanged = t.length() > 0 && !t.equals(lastTitle);
        boolean stateChanged;
        boolean lyricChanged;
        boolean playingNow;
        synchronized (h.fnSlot) {
            DataHub.Music m = h.fnSlot;
            m.source = DataHub.SRC_FN_MUSIC;
            if (t.length() > 0) m.title = t;
            if (titleChanged) {
                /* v1.0.29：换曲必须一并清掉上一首的时长与进度采样，
                 * 否则「新歌名 + 旧时长/旧进度」会让时间栏错乱或不推进。 */
                m.playedMs = 0;
                m.realPosMs = posMs >= 0 ? posMs : -1;
                m.realPosAt = posMs >= 0 ? now : 0;
                m.durationMs = durationMs > 0 ? durationMs : 0;
                m.trackStartMs = now;
            }
            lyricChanged = applyArtist(m, artist, album, titleChanged);
            if (durationMs > 0) m.durationMs = durationMs;
            if (posMs >= 0) {
                /* v1.0.29：部分车机音乐 App 的 PlaybackState.position 停在采样点不递增。
                 * 位置/播放态未变时不重置采样时刻，让 progressSec() 本地继续外推；
                 * 位置前进或暂停/恢复时才重新校准，避免时间栏卡在 00:00。 */
                boolean unchanged = m.realPosMs == posMs && m.playing == playing
                        && m.realPosAt > 0;
                m.realPosMs = posMs;
                if (!unchanged) m.realPosAt = now;
            }
            stateChanged = m.playing != playing;
            m.playing = playing;
            m.lastMetaAt = now;
            playingNow = m.playing;
        }
        if (titleChanged) lastTitle = t;
        lastPlaying = playingNow;
        boolean logNow = titleChanged || stateChanged || !sessionLogged
                || (durationMs > 0 && posMs >= 0 && now - lastSessionPosLogAt > 10000L);
        if (logNow) {
            sessionLogged = true;
            lastSessionPosLogAt = now;
            log("SESSION pkg=" + pkg + " playing=" + playing + " state=" + state
                    + " title=" + safe(t) + " artist=" + safe(artist)
                    + " dur=" + durationMs + " pos=" + posMs);
        }
        h.selectFnMusic();
        if (titleChanged || stateChanged || lyricChanged) h.notifyMusicFromBridge();
    }

    static void onSessionLost() {
        boolean wasAlive = sessionAlive || sessionSeen;
        sessionAlive = false;
        sessionSeen = false;
        notifAlive = false;
        sessionLogged = false;
        lastSessionMs = -1L;
        lastNotificationMs = -1L;
        lastPlaying = false;
        lastTitle = "";
        sourcePackage = "";
        artistIsLyric = false;
        lastArtistRaw = "";
        notificationActions = null;
        log("SESSION_LOST");
        DataHub h = hub;
        if (h == null) return;
        synchronized (h.fnSlot) {
            h.fnSlot.title = "";
            h.fnSlot.artist = "";
            h.fnSlot.album = "";
            h.fnSlot.lyricLine = "";
            h.fnSlot.durationMs = 0;
            h.fnSlot.realPosMs = -1;
            h.fnSlot.realPosAt = 0;
            h.fnSlot.playing = false;
        }
        if (wasAlive) h.clearFnMusic("媒体会话已结束");
    }

    static void onSessionAccessError(String msg) {
        String m = safe(msg);
        if (m.equals(sessionError)) return;
        sessionError = m;
        log("SESSION_ERROR " + m);
    }

    public static boolean isSessionAlive() {
        return sessionAlive;
    }

    /** 飞牛/汽水控件数据源是否仍然在线（后台播放期间由 MediaSession 轮询续命）。 */
    public static boolean isLive() {
        return sessionSeen ? sessionAlive : notifAlive;
    }

    public static boolean isLastPlaying() {
        return lastPlaying;
    }

    public static boolean isRecent() {
        long t = lastNotificationMs;
        return t > 0 && SystemClock.elapsedRealtime() - t < REMOTE_WINDOW_MS;
    }

    /** Called by FnMusicRemote19.onClientMetadataUpdate. */
    public static void onRemoteMetadata(String title, String artist, String album,
                                        long durationMs, Object artwork) {
        if (!isRecent()) return;
        DataHub h0 = hub;
        /* v1.0.29：MediaSession 有歌名但没给时长时，允许 RemoteController 仅补时长，
         * 不碰会话权威的歌名/歌手/进度。 */
        if (sessionAlive) {
            if (durationMs > 0 && h0 != null) {
                synchronized (h0.fnSlot) {
                    if (h0.fnSlot.durationMs <= 0) h0.fnSlot.durationMs = durationMs;
                }
            }
            return;
        }
        DataHub h = hub;
        if (h == null) return;
        boolean titleChanged = title != null && title.length() > 0
                && !title.equals(h.fnSlot.title);
        boolean lyricChanged;
        synchronized (h.fnSlot) {
            DataHub.Music m = h.fnSlot;
            m.source = DataHub.SRC_FN_MUSIC;
            if (title != null && title.length() > 0) m.title = title;
            if (durationMs > 0) m.durationMs = durationMs;
            if (titleChanged) {
                m.playedMs = 0;
                m.realPosMs = -1;
                m.realPosAt = 0;
                m.durationMs = durationMs > 0 ? durationMs : 0;
                m.trackStartMs = SystemClock.elapsedRealtime();
            }
            lyricChanged = applyArtist(m, artist, album, titleChanged);
        }
        if (titleChanged) lastTitle = title;
        log("REMOTE_META title=" + safe(title) + " dur=" + durationMs
                + " art=" + (artwork != null));
        h.selectFnMusic();
        if (titleChanged || lyricChanged) h.notifyMusicFromBridge();
    }

    /** Called by FnMusicRemote19.onClientPlaybackStateUpdate. */
    public static void onRemotePlayback(boolean playing, long posMs) {
        if (sessionAlive) return;
        if (!isRecent()) return;
        DataHub h = hub;
        if (h == null) return;
        if (lastPlaying == playing && posMs < 0) return;
        lastPlaying = playing;
        synchronized (h.fnSlot) {
            DataHub.Music m = h.fnSlot;
            m.source = DataHub.SRC_FN_MUSIC;
            m.playing = playing;
            if (posMs >= 0) {
                m.realPosMs = posMs;
                m.realPosAt = SystemClock.elapsedRealtime();
                m.trackStartMs = m.realPosAt;
            }
        }
        log("REMOTE_STATE playing=" + playing + " pos=" + posMs);
        h.selectFnMusic();
    }

    public static void onRemoteCleared() {
        // Do not clear on every client switch: the notification / session is the source of truth.
    }

    /** Route a transport command from the desktop music card to the music app. */
    public static void control(int cmd) {
        FnMusicSession21 s = session21;
        if (s != null && s.control(cmd)) {
            log("CONTROL cmd=" + cmd + " via=media_session");
            afterControl(cmd);
            return;
        }
        Object[] actions = notificationActions;
        if (actions != null) {
            Object match = findAction(actions, cmd);
            if (match != null && invokePendingIntent(match)) {
                int idx = -1;
                for (int i = 0; i < actions.length; i++) {
                    if (actions[i] == match) { idx = i; break; }
                }
                log("CONTROL cmd=" + cmd + " via=notification_action idx=" + idx
                        + " label=" + safe(actionLabel(match))
                        + " icon=" + safe(iconName(match)));
                afterControl(cmd);
                return;
            }
        }
        if (sendRemoteKey(cmd)) {
            log("CONTROL cmd=" + cmd + " via=remote_controller");
            afterControl(cmd);
            return;
        }
        if (dispatchMediaKey(cmd)) {
            log("CONTROL cmd=" + cmd + " via=audio_manager");
            afterControl(cmd);
            return;
        }
        log("CONTROL cmd=" + cmd + " via=none (failed)");
    }

    /** 播放/暂停先乐观更新图标，下一轮 MediaSession 轮询会校正真实状态。 */
    private static void afterControl(int cmd) {
        if (cmd != CMD_TOGGLE) return;
        DataHub h = hub;
        boolean p = !lastPlaying;
        lastPlaying = p;
        if (h == null) return;
        synchronized (h.fnSlot) {
            h.fnSlot.source = DataHub.SRC_FN_MUSIC;
            h.fnSlot.playing = p;
        }
        h.notifyMusicFromBridge();
    }

    /**
     * v1.0.27：通知动作按语义<strong>互斥</strong>匹配。
     *
     * <p>原来 CMD_NEXT 只判 {@code key.contains("skip")}，而飞牛/汽水 MediaStyle 的
     * 「上一曲」图标资源名通常是 {@code ic_skip_previous / skip_prev}，于是点「下一曲」
     * 会命中「上一曲」按钮；反过来若 keys 顺序不同也会串。现在先按方向关键词判定，
     * 两个方向互相排除；不再用宽泛的 {@code skip} 单独代表下一曲。
     */
    private static Object findAction(Object[] actions, int cmd) {
        for (int i = 0; i < actions.length; i++) {
            Object a = actions[i];
            if (a == null) continue;
            String label = actionLabel(a);
            String icon = iconName(a);
            String key = ((label == null ? "" : label) + " " + icon)
                    .toLowerCase(Locale.US).trim();
            if (key.length() == 0) continue;
            boolean isPrev = isPrevKey(key);
            boolean isNext = isNextKey(key);
            /* 同时带两个方向词的动作（如 "skip_to_next_previous"）不可信，跳过。 */
            if (isPrev && isNext) continue;
            if (cmd == CMD_TOGGLE) {
                if (!isPrev && !isNext && matchToggle(key)) return a;
            } else if (cmd == CMD_PREV) {
                if (isPrev && !isNext) return a;
            } else if (cmd == CMD_NEXT) {
                if (isNext && !isPrev) return a;
            }
        }
        // 三个无标题图标按钮：MediaStyle 常规顺序 [上一曲, 播放/暂停, 下一曲]；
        // 先用图标名核对方向，若顺序被音乐 App 反过来则按语义交换。
        if (actions.length == 3
                && isBlank(actionLabel(actions[0]))
                && isBlank(actionLabel(actions[1]))
                && isBlank(actionLabel(actions[2]))) {
            String k0 = safeKey(iconName(actions[0]));
            String k2 = safeKey(iconName(actions[2]));
            int prevIdx = 0, nextIdx = 2;
            if ((isNextKey(k0) || isPrevKey(k2)) && !isPrevKey(k0) && !isNextKey(k2)) {
                prevIdx = 2;
                nextIdx = 0;
            }
            if (cmd == CMD_PREV) return actions[prevIdx];
            if (cmd == CMD_NEXT) return actions[nextIdx];
            return actions[1];
        }
        return null;
    }

    private static String safeKey(String s) {
        return s == null ? "" : s.toLowerCase(Locale.US);
    }

    private static boolean isPrevKey(String key) {
        return key.contains("prev") || key.contains("previous")
                || key.contains("backward") || key.contains("上一")
                || key.contains("前一首");
    }

    private static boolean isNextKey(String key) {
        return key.contains("next") || key.contains("forward")
                || key.contains("下一") || key.contains("后一首")
                || (key.contains("skip") && !isPrevKey(key));
    }

    private static boolean matchToggle(String key) {
        if (key.contains("暂停") || key.contains("暫停") || key.contains("pause")) return true;
        return key.equals("播放") || key.equals("play") || key.equals("play/pause")
                || key.equals("pause/play") || key.equals("继续播放") || key.equals("resume");
    }

    private static Boolean inferPlaying(Object[] actions) {
        if (actions == null) return null;
        boolean sawPlay = false;
        for (int i = 0; i < actions.length; i++) {
            String label = actionLabel(actions[i]);
            if (label == null) continue;
            String s = label.trim().toLowerCase(Locale.US);
            if (s.length() == 0) continue;
            if (s.contains("暂停") || s.contains("暫停") || s.contains("pause")) return Boolean.TRUE;
            if (s.equals("播放") || s.equals("play") || s.contains("继续播放")
                    || s.equals("resume")) sawPlay = true;
        }
        return sawPlay ? Boolean.FALSE : null;
    }

    private static String actionLabel(Object action) {
        if (action == null) return null;
        try {
            java.lang.reflect.Method m = action.getClass().getMethod("getTitle");
            Object v = m.invoke(action);
            return v == null ? null : v.toString();
        } catch (Throwable ignored) {
        }
        try {
            java.lang.reflect.Field f = action.getClass().getField("title");
            Object v = f.get(action);
            return v == null ? null : v.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String iconName(Object action) {
        try {
            java.lang.reflect.Field f = action.getClass().getField("icon");
            int id = f.getInt(action);
            if (id == 0) return "";
            Context c = getContext();
            if (c == null) return "";
            String name = "";
            try {
                name = c.getResources().getResourceEntryName(id);
            } catch (Throwable ignored) {
            }
            if (name.length() == 0) {
                String pkg = sourcePackage;
                if (pkg != null && pkg.length() > 0) {
                    name = c.getPackageManager().getResourcesForApplication(pkg)
                            .getResourceEntryName(id);
                }
            }
            return name == null ? "" : name;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Context getContext() {
        DataHub h = hub;
        return h == null ? null : h.getContext();
    }

    private static boolean invokePendingIntent(Object action) {
        try {
            Object pi = null;
            try {
                pi = action.getClass().getMethod("getActionIntent").invoke(action);
            } catch (Throwable ignored) {
            }
            if (pi == null) {
                try {
                    pi = action.getClass().getField("actionIntent").get(action);
                } catch (Throwable ignored) {
                }
            }
            if (pi == null) return false;
            pi.getClass().getMethod("send").invoke(pi);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "action PendingIntent.send failed: " + t);
            return false;
        }
    }

    private static boolean sendRemoteKey(int cmd) {
        Object rc = remote19;
        if (rc == null) return false;
        try {
            java.lang.reflect.Method m = rc.getClass().getMethod("sendKey", int.class);
            return Boolean.TRUE.equals(m.invoke(rc, Integer.valueOf(cmd)));
        } catch (Throwable t) {
            Log.w(TAG, "remote sendKey failed: " + t);
            return false;
        }
    }

    private static boolean dispatchMediaKey(int cmd) {
        Context c = getContext();
        if (c == null) return false;
        int code = cmd == CMD_PREV ? 88 : (cmd == CMD_NEXT ? 87 : 85);
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            java.lang.reflect.Method m = am.getClass().getMethod(
                    "dispatchMediaKeyEvent", android.view.KeyEvent.class);
            long t = SystemClock.uptimeMillis();
            android.view.KeyEvent down = new android.view.KeyEvent(
                    t, t, android.view.KeyEvent.ACTION_DOWN, code, 0);
            android.view.KeyEvent up = new android.view.KeyEvent(
                    t, t, android.view.KeyEvent.ACTION_UP, code, 0);
            m.invoke(am, down);
            m.invoke(am, up);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void log(String msg) {
        try {
            Context c = getContext();
            if (c != null) FlightLog.get(c).log("FNMUSIC", msg);
        } catch (Throwable ignored) {
        }
        Log.i(TAG, msg);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().length() == 0;
    }

    private static String safe(String s) {
        return s == null ? "" : (s.length() > 80 ? s.substring(0, 80) : s);
    }
}
