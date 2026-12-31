package io.github.ybshayu.ns.recv;

import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Android 5.0+（API 21，含真机 Android 8.1 / API 27）的 MediaSession 桥。
 *
 * <p>飞牛音乐车机版随进程创建标准 MediaSession，切到后台后仍可通过
 * {@code MediaSessionManager.getActiveSessions()} 读到歌曲元数据、播放状态与进度，
 * 并通过 {@code MediaController.TransportControls} 下发播放 / 暂停 / 切歌。
 * 这也是氢桌面在 Android 5.0+ 上「通知权限 + 通用音乐协议」的实现方式。
 *
 * <p>编译基准仍是 android-4.4.2，所有 API 21 类型都通过反射访问，
 * 本类自身不引用任何 API 21 符号，因此在 4.4 设备上加载也安全。
 */
final class FnMusicSession21 {

    private static final String TAG = "FnMusicSession21";
    private static final long POLL_MS = 700L;
    /** 连续几次查不到会话才判定为结束（约 2.1 秒，避开切歌/短暂重建）。 */
    private static final int LOST_MISSES = 3;

    private static final String KEY_TITLE = "android.media.metadata.TITLE";
    private static final String KEY_DISPLAY_TITLE = "android.media.metadata.DISPLAY_TITLE";
    private static final String KEY_DISPLAY_SUBTITLE = "android.media.metadata.DISPLAY_SUBTITLE";
    private static final String KEY_ARTIST = "android.media.metadata.ARTIST";
    private static final String KEY_ALBUM_ARTIST = "android.media.metadata.ALBUM_ARTIST";
    private static final String KEY_ALBUM = "android.media.metadata.ALBUM";
    private static final String KEY_DURATION = "android.media.metadata.DURATION";

    private final ComponentName listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Object manager;
    private Class<?> controllerClass;
    private Class<?> transportClass;
    private Method mGetActiveSessions;
    private Method mGetPackageName;
    private Method mGetMetadata;
    private Method mGetPlaybackState;
    private Method mGetTransportControls;
    private Method mMetaGetString;
    private Method mMetaGetLong;
    private Method mStateGetState;
    private Method mStateGetPosition;
    private Method mStateGetSpeed;
    private Method mStateGetUpdateTime;
    private boolean unavailable;

    private Object activeController;
    private int missCount;
    private long lastErrorLogAt;
    private long lastSessionScanLogAt;
    private boolean started;

    FnMusicSession21(Context serviceContext) {
        listener = new ComponentName(serviceContext, FnMusicListenerService.class);
        try {
            Class<?> managerClass = Class.forName("android.media.session.MediaSessionManager");
            Class<?> metadataClass = Class.forName("android.media.MediaMetadata");
            Class<?> stateClass = Class.forName("android.media.PlaybackState");
            controllerClass = Class.forName("android.media.session.MediaController");
            transportClass = Class.forName("android.media.session.MediaController$TransportControls");
            manager = serviceContext.getSystemService("media_session");
            if (manager == null) throw new IllegalStateException("MediaSessionManager null");
            mGetActiveSessions = managerClass.getMethod("getActiveSessions", ComponentName.class);
            mGetPackageName = controllerClass.getMethod("getPackageName");
            mGetMetadata = controllerClass.getMethod("getMetadata");
            mGetPlaybackState = controllerClass.getMethod("getPlaybackState");
            mGetTransportControls = controllerClass.getMethod("getTransportControls");
            mMetaGetString = metadataClass.getMethod("getString", String.class);
            mMetaGetLong = metadataClass.getMethod("getLong", String.class);
            mStateGetState = stateClass.getMethod("getState");
            mStateGetPosition = stateClass.getMethod("getPosition");
            mStateGetSpeed = stateClass.getMethod("getPlaybackSpeed");
            mStateGetUpdateTime = stateClass.getMethod("getLastPositionUpdateTime");
        } catch (Throwable t) {
            unavailable = true;
            Log.w(TAG, "MediaSessionManager unavailable: " + t);
        }
    }

    void start() {
        if (unavailable || started) return;
        started = true;
        handler.post(poll);
    }

    /** 监听服务重新连上 / 切来源后立即刷新一次。 */
    void kick() {
        if (unavailable || !started) return;
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    void stop() {
        started = false;
        handler.removeCallbacks(poll);
        activeController = null;
        missCount = 0;
    }

    /** 切换音乐来源：丢掉旧来源的控制器，下个周期重新挑选。 */
    void reset() {
        activeController = null;
        missCount = 0;
        if (started) kick();
    }

    boolean hasController() {
        return activeController != null;
    }

    private final Runnable poll = new Runnable() {
        public void run() {
            try {
                pollOnce();
            } catch (Throwable t) {
                Log.w(TAG, "poll failed: " + t);
            }
            if (started) handler.postDelayed(this, POLL_MS);
        }
    };

    private void pollOnce() {
        List<?> sessions;
        try {
            sessions = (List<?>) mGetActiveSessions.invoke(manager, listener);
        } catch (Throwable t) {
            noteError(t);
            return;
        }

        Object prev = activeController;
        Object best = null;
        String bestPkg = null;
        int bestScore = -1;
        int count = sessions == null ? 0 : sessions.size();
        long now = SystemClock.elapsedRealtime();
        boolean logScan = now - lastSessionScanLogAt > 15000L;
        StringBuilder scan = logScan ? new StringBuilder() : null;
        for (int i = 0; i < count; i++) {
            Object c = sessions.get(i);
            if (c == null) continue;
            String pkg = packageOf(c);
            boolean playing = isPlaying(c);
            boolean activePkg = pkg != null && FnMusicBridge.isActivePackage(pkg);
            if (scan != null) {
                if (scan.length() > 0) scan.append(' ');
                scan.append(pkg).append(playing ? ":play" : ":idle")
                        .append(activePkg ? "" : ":skip");
            }
            if (!activePkg) continue;
            boolean hasTitle = titleOf(c).length() > 0;
            /* v1.0.29：同一来源可能有多个 MediaSession（旧会话未及时释放）。
             * 打分：正在播放 > 有标题 > 与上一轮相同（同分粘滞），
             * 避免每 700ms 在多个会话间来回跳导致歌名串曲。 */
            int score = (playing ? 4 : 0) + (hasTitle ? 2 : 0) + (c == prev ? 1 : 0);
            if (score > bestScore) {
                best = c;
                bestPkg = pkg;
                bestScore = score;
            }
        }
        if (logScan) {
            lastSessionScanLogAt = now;
            FnMusicBridge.log("SESSIONS n=" + count + " "
                    + (scan == null ? "" : scan.toString()));
        }

        if (best == null) {
            if (activeController != null || FnMusicBridge.isSessionAlive()) {
                missCount++;
                if (missCount >= LOST_MISSES) {
                    activeController = null;
                    missCount = 0;
                    FnMusicBridge.onSessionLost();
                }
            }
            return;
        }

        missCount = 0;
        activeController = best;

        Object meta = metadataOf(best);
        Object st = stateOf(best);
        String title = metaString(meta, KEY_TITLE);
        if (title.length() == 0) title = metaString(meta, KEY_DISPLAY_TITLE);
        String artist = metaString(meta, KEY_ARTIST);
        if (artist.length() == 0) artist = metaString(meta, KEY_ALBUM_ARTIST);
        if (artist.length() == 0) artist = metaString(meta, KEY_DISPLAY_SUBTITLE);
        String album = metaString(meta, KEY_ALBUM);
        long duration = metaLong(meta, KEY_DURATION);

        int state = stateInt(st);
        float speed = stateSpeed(st);
        boolean playing = state == 3
                || (state != 0 && state != 1 && state != 2 && state != 10 && speed > 0f);
        long pos = statePosition(st, state, speed);
        FnMusicBridge.onMediaSession(bestPkg, title, artist, album, duration,
                playing, pos, state);
    }

    private void noteError(Throwable t) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastErrorLogAt < 30000L) return;
        lastErrorLogAt = now;
        Log.w(TAG, "getActiveSessions failed: " + t);
        FnMusicBridge.onSessionAccessError(String.valueOf(t));
    }

    private String packageOf(Object c) {
        try {
            Object v = mGetPackageName.invoke(c);
            return v == null ? null : v.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Object metadataOf(Object c) {
        try {
            return mGetMetadata.invoke(c);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Object stateOf(Object c) {
        try {
            return mGetPlaybackState.invoke(c);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String titleOf(Object c) {
        Object meta = metadataOf(c);
        String title = metaString(meta, KEY_TITLE);
        return title.length() > 0 ? title : metaString(meta, KEY_DISPLAY_TITLE);
    }

    private boolean isPlaying(Object c) {
        Object st = stateOf(c);
        int state = stateInt(st);
        float speed = stateSpeed(st);
        return state == 3
                || (state != 0 && state != 1 && state != 2 && state != 10 && speed > 0f);
    }

    private String metaString(Object meta, String key) {
        if (meta == null) return "";
        try {
            Object v = mMetaGetString.invoke(meta, key);
            return v == null ? "" : v.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private long metaLong(Object meta, String key) {
        if (meta == null) return -1L;
        try {
            Object v = mMetaGetLong.invoke(meta, key);
            if (v instanceof Number) return ((Number) v).longValue();
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private int stateInt(Object st) {
        if (st == null) return 0;
        try {
            Object v = mStateGetState.invoke(st);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private float stateSpeed(Object st) {
        if (st == null) return 0f;
        try {
            Object v = mStateGetSpeed.invoke(st);
            if (v instanceof Number) return ((Number) v).floatValue();
        } catch (Throwable ignored) {
        }
        return 0f;
    }

    private long statePosition(Object st, int state, float speed) {
        if (st == null) return -1L;
        try {
            Object v = mStateGetPosition.invoke(st);
            long pos = v instanceof Number ? ((Number) v).longValue() : 0L;
            if (pos < 0) pos = 0;
            if (state == 3 && speed > 0f) {
                Object t = mStateGetUpdateTime.invoke(st);
                long update = t instanceof Number ? ((Number) t).longValue() : 0L;
                long now = SystemClock.elapsedRealtime();
                if (update > 0 && now > update) {
                    pos += (long) ((now - update) * (double) speed);
                }
            }
            return pos;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    /** 通过 TransportControls 下发上一曲 / 播放暂停 / 下一曲。 */
    boolean control(int cmd) {
        Object controller = activeController;
        if (unavailable || controller == null) return false;
        try {
            Object tc = mGetTransportControls.invoke(controller);
            if (tc == null) return false;
            if (cmd == FnMusicBridge.CMD_PREV) {
                transportClass.getMethod("skipToPrevious").invoke(tc);
            } else if (cmd == FnMusicBridge.CMD_NEXT) {
                transportClass.getMethod("skipToNext").invoke(tc);
            } else if (FnMusicBridge.isLastPlaying()) {
                transportClass.getMethod("pause").invoke(tc);
            } else {
                transportClass.getMethod("play").invoke(tc);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "transport control cmd=" + cmd + " failed: " + t);
            return false;
        }
    }
}
