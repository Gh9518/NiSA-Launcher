package io.github.ybshayu.ns.recv;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.FnDirectConfig;
import io.github.ybshayu.ns.diag.FlightLog;

/**
 * 飞牛音乐 FN Connect 直连播放器（v1.0.37 重构）：
 * 通过 FN ID 调用 {@code https://5ddd.com/api/v1/fn/con} 自动发现内网 / 公网 / 中继候选地址，
 * 分层探测可用线路后用音乐账号登录音乐服务，调用服务端「漫游」随机接口
 * （{@code /track/roam-start}、{@code /track/roam-next}）连续随机播放，
 * 同步 LRC 逐行歌词与进度到 {@link DataHub#directSlot}；漫游接口不可用时回退全库洗牌。
 *
 * <p>协议参考社区开源实现（Apache-2.0 / GPL，均非官方公开 API，仅供个人非商用学习交流，
 * 可能随服务端升级失效）：
 * <a href="https://github.com/XDORG-N1/FnMusic">XDORG-N1/FnMusic</a>、
 * <a href="https://github.com/kuilei0926/FeiNiuMusic">kuilei0926/FeiNiuMusic</a>。
 * 登录 {@code POST /music/api/v1/user/password-login}（密码仅提交 SHA-256），
 * 会话 {@code Cookie: music-token=}（中继另带 {@code mode=relay}），
 * 流 {@code /track/stream?guid=}，歌词 {@code /lyric/list?trackGUID=}，
 * 仅 FN Connect 地址发现接口使用 {@code authx} 签名。
 *
 * <p>v1.0.41 音频通道重构：Android 8.1 MediaPlayer 原生 HTTP 栈对自定义 Cookie /
 * 访问码 / HTTPS / 重定向支持不完整，实测每 5~8 秒报 {@code MediaPlayer -38/0}
 * （INVALID_OPERATION），表现为无声、卡顿、连续切歌。改用应用内回环流代理
 * （{@link StreamProxy}）：Java 层 HttpURLConnection 带完整鉴权头拉取音频，
 * 支持重定向、Range 续传与断线自动重连，转发给 MediaPlayer 播放。
 *
 * <p>全程 HTTPS 5667 + 标准证书校验（不放开自签证书、不走局域网 HTTP）。
 *
 * <p>凭据安全：明文密码不落盘、不写日志；密码摘要持久化支持开机自动登录；
 * token 绑定连接方式/地址/账号/设备/密码摘要；
 * 所有日志只记主机、曲数、歌名与错误码，绝不输出密码、token、访问码或签名。
 */
public final class FnDirectClient {

    private static final String TAG = "FnDirect";
    /** FN Connect 地址发现接口与社区互证的签名常量（仅用于 5ddd.com，音乐服务本身无需 authx）。 */
    private static final String FN_CONNECT_HOST = "https://5ddd.com";
    private static final String FN_CONNECT_PATH = "/api/v1/fn/con";
    private static final String FN_AUTHX_PREFIX = "NDzZTVxnRKP8Z0jXg1VAMonaG8akvh";
    /** 与社区两个独立实现互证并经 5ddd.com 实测签名通过；旧 UUID 会返回 invalid sign。 */
    private static final String FN_AUTHX_KEY = "zIGtkc3dqZnJpd29qZXJqa2w7c";
    private static volatile FnDirectClient inst;

    public static FnDirectClient get(Context c) {
        if (inst == null) {
            synchronized (FnDirectClient.class) {
                if (inst == null) inst = new FnDirectClient(c);
            }
        }
        return inst;
    }

    public static final class Track {
        public String guid = "";
        public String title = "";
        public String artist = "";
        public long durationMs;
        public String roamId = "";
    }

    private final Context ctx;
    private final DataHub hub;
    private final FnDirectConfig cfg;
    /** v1.0.47：复用同一会话实例，避免每次 playAt/LRC 请求重建并触发登录风暴。 */
    private Session session;
    private String sessionKey = "";
    private final HandlerThread thread;
    private final Handler worker;
    private final Random rnd = new Random();
    private final ArrayList<Track> queue = new ArrayList<Track>();
    private final ArrayList<Integer> history = new ArrayList<Integer>();
    /** v1.0.40：给「飞牛控件」模式按当前歌名匹配曲库 LRC，填充极简七行上下预显。 */
    private final java.util.HashMap<String, LrcData> lrcCache =
            new java.util.HashMap<String, LrcData>();
    private final java.util.HashSet<String> lrcPending = new java.util.HashSet<String>();
    /** v1.0.46：LRC 拉取失败的记录时间，60 秒后允许重试，避免一次失败永久无下方歌词。 */
    private final java.util.HashMap<String, Long> lrcFailAt =
            new java.util.HashMap<String, Long>();

    public static final class LrcData {
        public String[] lines = new String[0];
        public int[] atMs = new int[0];
    }

    public interface LyricsCallback {
        void onLyrics(String songKey, LrcData data);
    }
    private MediaPlayer mp;
    private StreamProxy proxy;
    /** 每次释放/重建播放器递增：使已投递的旧 onError(-38/0) 回调作废，不再误杀新播放。 */
    private int playSeq;
    /** 仅 onPrepared 后置 true：PREPARING 期间查询位置/时长会触发 MediaPlayer -38/0。 */
    private volatile boolean playerReady;
    private AudioManager audioManager;
    private int cursor = -1;
    private String[] lrcLines;
    private int[] lrcAtMs;
    private int lrcIndex = -1;
    private String currentGuid = "";
    private String currentRoamId = "";
    private boolean roamMode;
    private boolean active;
    private int failStreak;
    private long lastErrLogAt;
    /** v1.0.48：开机联网慢时的启动退避重试次数与等待态标记。 */
    private int bootRetry;
    private boolean waitingNetwork;

    private FnDirectClient(Context c) {
        ctx = c.getApplicationContext();
        hub = DataHub.get(ctx);
        cfg = new FnDirectConfig(ctx);
        thread = new HandlerThread("fn-direct");
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    public String[] lrcLines() {
        return lrcLines;
    }

    public int lrcIndex() {
        return lrcIndex;
    }

    public boolean isPlaying() {
        try {
            return active && playerReady && mp != null && mp.isPlaying();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 供设置页显示的连接状态（不含任何凭据）。 */
    public String status() {
        if (!cfg.hasCredentials()) return "未配置 FN ID / NAS 地址或音乐账号";
        String where = cfg.mode() == FnDirectConfig.MODE_FNID
                ? "FN ID " + cfg.fnId() + (cfg.base().length() > 0
                        ? " → " + hostOf(cfg.base()) + (cfg.relay() ? "（中继）" : "") : "")
                : hostOf(cfg.base());
        return where + " · 队列 " + queue.size() + " 首"
                + (active ? (isPlaying() ? " · 漫游播放中" : " · 已连接") : " · 未启动");
    }

    /** 输入是 FN ID（或完整 FN Connect 域名）还是手动 NAS 地址。 */
    public static boolean isFnIdInput(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.length() == 0) return false;
        String norm = FnDirectConfig.normalizeFnId(s);
        if (norm.length() == 0) return false;
        if (!norm.matches("[A-Za-z0-9_-]+")) return false;
        if (s.contains("://")) return false;
        return !(norm.contains(".") || norm.contains(":"));
    }

    /** 在设置页点击「测试连接」时同步执行：FN Connect 发现 + 账号登录 + 漫游/曲库校验。 */
    public static String testConnection(Context c, String input, String user, String plainPwd,
                                        String accessCode) {
        String raw = input == null ? "" : input.trim();
        String acc = accessCode == null ? "" : accessCode.trim();
        if (raw.length() == 0) return "请填写 FN ID 或 NAS 地址";
        if (user == null || user.trim().length() == 0) return "请填写音乐账号";
        FnDirectConfig saved = new FnDirectConfig(c);
        /* 密码留空时沿用已保存的密码摘要，支持只改 FN ID 或开机自动登录。 */
        String sha = (plainPwd == null || plainPwd.length() == 0)
                ? saved.passwordHash() : FnDirectConfig.sha256Hex(plainPwd);
        if (sha.length() == 0) return "请填写密码";
        try {
            /* 开机联网慢：先等网络栈就绪再测，避免设置页立刻弹「无法连接」。 */
            for (int i = 0; i < 10 && !networkReadyStatic(c); i++) {
                if (i == 0) diag(c, "网络未就绪，等待联网（最多 20 秒）");
                Thread.sleep(2000L);
            }
            boolean fnId = isFnIdInput(raw);
            diag(c, "测试开始 模式=" + (fnId ? "FNID" : "手动地址")
                    + " 账号=" + safe(user.trim())
                    + " HTTPS=安全连接"
                    + " 密码=" + ((plainPwd == null || plainPwd.length() == 0)
                            ? "沿用已保存" : "本次输入")
                    + (acc.length() > 0 ? " 访问码=已填" : " 访问码=无"));
            Resolved r;
            if (fnId) {
                r = resolveFnConnect(c, FnDirectConfig.normalizeFnId(raw), acc);
                if (r.err != null) {
                    diag(c, "FN Connect 失败：" + safe(r.err));
                    return r.err;
                }
            } else {
                String norm = FnDirectConfig.normalizeBase(raw);
                if (norm.length() == 0) return "地址格式不正确";
                r = new Resolved(norm, false, null);
            }
            diag(c, "线路选定 " + hostOf(r.base) + (r.relay ? "（中继）" : "（直连）"));
            Session s = new Session(c, r.base, user.trim(), sha, r.relay, acc);
            String err = s.login();
            if (err != null) {
                diag(c, "登录失败：" + safe(err));
                return err;
            }
            diag(c, "登录成功 " + hostOf(r.base) + " 账号=" + safe(user.trim()));
            Track t = s.roamStart();
            if (t != null && t.guid.length() > 0) {
                diag(c, "服务端漫游就绪");
                /* 缓存本次探测到的线路：切换直连时无需重复遍历 8 条候选（约 15 秒）。 */
                saved.setBase(r.base);
                saved.setRelay(r.relay);
                return "连接成功 · " + (fnId ? "FN Connect " + (r.relay ? "中继" : "直连") : "NAS 地址")
                        + " · 漫游随机就绪";
            }
            int total = s.libraryTotal();
            diag(c, "漫游不可用，曲库 total=" + total);
            if (total <= 0) return "登录成功，但曲库为空（请先在飞牛音乐中扫描音乐库）";
            saved.setBase(r.base);
            saved.setRelay(r.relay);
            return "连接成功 · " + (fnId ? "FN Connect " + (r.relay ? "中继" : "直连") : "NAS 地址")
                    + " · 曲库共 " + total + " 首";
        } catch (Throwable t) {
            diag(c, "测试异常：" + brief(t));
            return "连接失败：" + brief(t);
        }
    }

    /** 切到「直连飞牛」：等待网络就绪 → FN Connect 发现 → 登录 → 服务端漫游随机播放。 */
    public void start() {
        active = true;
        worker.removeCallbacksAndMessages(null);
        bootRetry = 0;
        waitingNetwork = false;
        worker.post(new Runnable() {
            public void run() {
                if (active) startInternal();
            }
        });
    }

    /** 一次完整连接尝试；仅网络类失败进入退避重试，不弹「无法连接」。 */
    private void startInternal() {
        if (!active) return;
        releasePlayer();   /* 重复调用 start（设置页保存后）时避免双路播放 */
        failStreak = 0;
        /* 开机联网慢：网络栈就绪前不发起请求，避免立刻报「无法连接」。 */
        if (!waitForNetwork(45000L)) {
            scheduleStartRetry("开机后网络尚未就绪");
            return;
        }
        /* v1.0.40：FNID 模式的实际服务器地址在探测后才写入 cfg.base，
         * 不能再像旧版那样先用 currentSession() 判 base 非空直接退回
         * 「未配置 FN ID / NAS 地址或音乐账号」（登录测试已成功却切不过来）。 */
        if (!cfg.hasCredentials()) {
            publishIdle("未配置 FN ID / NAS 地址或音乐账号，请到设置页填写");
            return;
        }
        if (cfg.mode() == FnDirectConfig.MODE_FNID && cfg.base().length() == 0) {
            Resolved r = resolveFnConnect(ctx, cfg.fnId(), cfg.accessCode());
            if (r.err != null) {
                log("FN Connect 失败：" + safe(r.err));
                if (isNetworkErr(r.err)) {
                    scheduleStartRetry(r.err);
                    return;
                }
                publishIdle("FN Connect：" + r.err);
                return;
            }
            cfg.setBase(r.base);
            cfg.setRelay(r.relay);
            log("FN Connect 探测成功 " + hostOf(r.base)
                    + (r.relay ? "（中继）" : "（直连）"));
        }
        Session s = currentSession();
        if (s == null) {
            publishIdle("未配置 FN ID / NAS 地址或音乐账号，请到设置页填写");
            return;
        }
        String err = s.login();
        if (err != null && cfg.mode() == FnDirectConfig.MODE_FNID) {
            /* 缓存线路失效时重探一次，避免中继 IP/域名切换后一直连不上。 */
            Resolved r = resolveFnConnect(ctx, cfg.fnId(), cfg.accessCode());
            if (r.err == null) {
                cfg.setBase(r.base);
                cfg.setRelay(r.relay);
                log("线路重探 " + hostOf(r.base)
                        + (r.relay ? "（中继）" : "（直连）"));
                s = currentSession();
                err = s == null ? "配置丢失" : s.login();
            }
        }
        if (err != null) {
            log("登录失败：" + safe(err));
            if (isNetworkErr(err)) {
                scheduleStartRetry(err);
                return;
            }
            publishIdle("飞牛直连：" + err);
            return;
        }
        bootRetry = 0;
        waitingNetwork = false;
        log("登录成功 账号=" + safe(cfg.user()));
        Track first = s.roamStart();
        if (first != null && first.guid.length() > 0) {
            synchronized (queue) {
                queue.clear();
                queue.add(first);
            }
            history.clear();
            cursor = 0;
            roamMode = true;
            log("服务端漫游就绪 随机=是");
            playAt(0, true);
            return;
        }
        roamMode = false;
        String listErr = loadLibrary(s);
        if (listErr != null || queue.isEmpty()) {
            if (isNetworkErr(listErr)) {
                scheduleStartRetry(listErr == null ? "曲库为空" : listErr);
                return;
            }
            publishIdle("飞牛直连：" + (listErr == null ? "曲库为空" : listErr));
            return;
        }
        log("漫游队列就绪 曲库=" + queue.size() + " 随机=是（本地洗牌回退）");
        playAt(0, true);
    }

    /** 离开「直连飞牛」：停止播放但保留随机队列，下次切回可续听。 */
    public void stop() {
        active = false;
        worker.removeCallbacksAndMessages(null);
        worker.post(new Runnable() {
            public void run() {
                releasePlayer();
            }
        });
    }

    public void toggle() {
        worker.post(new Runnable() {
            public void run() {
                if (!active) return;
                if (!playerReady || mp == null) {
                    if (cursor < 0) start();
                    else playAt(cursor, false);
                    return;
                }
                try {
                    if (mp.isPlaying()) {
                        mp.pause();
                        syncSlot(false);
                    } else {
                        mp.start();
                        syncSlot(true);
                    }
                } catch (Throwable t) {
                    onPlayError("toggle " + brief(t));
                }
            }
        });
    }

    public void play() {
        worker.post(new Runnable() {
            public void run() {
                if (!active) return;
                if (!playerReady || mp == null) {
                    if (cursor < 0) start();
                    else playAt(cursor, false);
                    return;
                }
                try {
                    mp.start();
                    syncSlot(true);
                } catch (Throwable t) {
                    onPlayError("play " + brief(t));
                }
            }
        });
    }

    public void pause() {
        worker.post(new Runnable() {
            public void run() {
                if (!playerReady || mp == null) return;
                try {
                    mp.pause();
                    syncSlot(false);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public void next() {
        worker.post(new Runnable() {
            public void run() {
                if (!active) return;
                failStreak = 0;
                /* 服务端漫游链优先：按上一首 roamId 取下一首真随机曲目。 */
                if (roamMode && currentRoamId.length() > 0) {
                    Session s = currentSession();
                    if (s != null) {
                        Track nt = s.roamNext(currentRoamId);
                        if (nt != null && nt.guid.length() > 0) {
                            synchronized (queue) {
                                queue.add(nt);
                                if (queue.size() > 96) {
                                    queue.clear();
                                    queue.add(nt);
                                }
                            }
                            playAt(queue.size() - 1, false);
                            return;
                        }
                    }
                    roamMode = false;   /* 漫游接口失效：回退本地随机队列 */
                    log("漫游接口不可用，回退本地随机队列");
                }
                int idx = cursor + 1;
                if (idx >= queue.size()) {
                    reshuffle();
                    idx = 0;
                }
                playAt(idx, false);
            }
        });
    }

    public void prev() {
        worker.post(new Runnable() {
            public void run() {
                if (!active) return;
                failStreak = 0;
                if (playerReady && mp != null && mp.getCurrentPosition() > 4000) {
                    try {
                        mp.seekTo(0);
                        return;
                    } catch (Throwable ignored) {
                    }
                }
                int idx;
                if (!history.isEmpty()) {
                    idx = history.remove(history.size() - 1).intValue();
                } else {
                    idx = cursor - 1;
                    if (idx < 0) idx = queue.size() - 1;
                }
                playAt(idx, false);
            }
        });
    }

    /** 由 DataHub 仲裁每秒调用：刷新进度、LRC 行索引，并在播完时切下一首。 */
    public void tick() {
        if (!active) return;
        worker.post(new Runnable() {
            public void run() {
                /* v1.0.45：playerReady 门控——跳过 PREPARING 期间积压的 tick，
                 * 避免 getCurrentPosition/getDuration 触发原生 -38/0 并掐断刚打开的流。 */
                if (!active || !playerReady || mp == null) return;
                try {
                    DataHub.Music m = hub.directSlot;
                    m.realPosMs = mp.getCurrentPosition();
                    m.realPosAt = SystemClock.elapsedRealtime();
                    int dur = mp.getDuration();
                    if (dur > 0) m.durationMs = dur;
                    m.playing = mp.isPlaying();
                    updateLrcIndex((int) m.realPosMs);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    // ------------------------------------------------------------------ playback (worker)

    private Session currentSession() {
        if (!cfg.hasCredentials()) return null;
        /* FNID 模式下 base 允许为空：start() 会先做 FN Connect 探测写回 base。
         * 其它调用方（播放/切歌/LRC 查询）仅在已启动、base 就绪后使用本方法。
         * v1.0.47：仅在连接参数变化时重建会话；token 在会话与配置中均复用，
         * 消除日志中每 2 秒一次 POST /user/password-login 的登录风暴。 */
        String key = cfg.base() + "|" + cfg.user() + "|" + cfg.passwordHash()
                + "|" + cfg.relay() + "|" + cfg.accessCode();
        if (session == null || !key.equals(sessionKey)) {
            session = new Session(ctx, cfg.base(), cfg.user(), cfg.passwordHash(),
                    cfg.relay(), cfg.accessCode());
            sessionKey = key;
        }
        return session;
    }

    /** 开机后网络栈常比桌面晚就绪：有可用连接才继续，最多等待 45 秒。 */
    private boolean waitForNetwork(long maxMs) {
        long deadline = SystemClock.elapsedRealtime() + maxMs;
        int check = 0;
        while (active && SystemClock.elapsedRealtime() < deadline) {
            if (networkReady()) {
                if (waitingNetwork) {
                    waitingNetwork = false;
                    log("网络已就绪，继续连接");
                }
                return true;
            }
            check++;
            if (!waitingNetwork) {
                waitingNetwork = true;
                publishWaiting("正在等待网络就绪，联网后自动播放");
            }
            log("网络未就绪，等待重试（第 " + check + " 次）");
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException ie) {
                return false;
            }
        }
        return networkReady();
    }

    private boolean networkReady() {
        return networkReadyStatic(ctx);
    }

    private static boolean networkReadyStatic(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;   // 无法判定时交给实际请求
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isAvailable() && ni.isConnected();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 网络类异常（开机未联网 / DNS 未就绪 / 中继切换）可延迟重试；配置与鉴权错误不可重试。 */
    private static boolean isNetworkErr(String err) {
        if (err == null) return false;
        String s = err.toLowerCase(Locale.US);
        return s.contains("unknownhost")
                || s.contains("timeout")
                || s.contains("failed to connect")
                || s.contains("connection refused")
                || s.contains("network is unreachable")
                || s.contains("socketexception")
                || s.contains("ssl")
                || s.contains("certificate")
                || s.contains("eofexception")
                || s.contains("connection reset");
    }

    private void publishWaiting(String hint) {
        DataHub.Music m = hub.directSlot;
        if (!hint.equals(m.title)) {
            m.title = hint;
            m.artist = "";
            m.lyricLine = "";
            m.durationMs = 0;
            m.realPosMs = -1;
            m.realPosAt = 0;
            m.playing = false;
            hub.notifyMusicFromBridge();
        }
        log(hint);
    }

    /** 网络类失败退避重试（2/4/8/16 秒），期间只显示等待提示，不弹「无法连接」。 */
    private void scheduleStartRetry(String reason) {
        if (!active) return;
        if (bootRetry >= 4) {
            waitingNetwork = false;
            publishIdle("飞牛直连：" + safe(reason) + "，联网后请切回直连飞牛重试");
            return;
        }
        bootRetry++;
        long delay = 2000L << (bootRetry - 1);
        waitingNetwork = true;
        publishWaiting("网络较慢，正在自动重连（" + bootRetry + "/4）");
        log("网络类失败，准备重试 " + safe(reason));
        worker.postDelayed(new Runnable() {
            public void run() {
                if (active) startInternal();
            }
        }, delay);
    }

    private void publishIdle(String hint) {
        DataHub.Music m = hub.directSlot;
        m.title = hint;
        m.artist = "";
        m.lyricLine = "";
        m.durationMs = 0;
        m.realPosMs = -1;
        m.realPosAt = 0;
        m.playing = false;
        lrcLines = null;
        lrcAtMs = null;
        lrcIndex = -1;
        log(hint);
        if (hub != null) hub.notifyMusicFromBridge();
    }

    private void reshuffle() {
        Collections.shuffle(queue, rnd);
        history.clear();
        cursor = -1;
        log("漫游重新洗牌 曲库=" + queue.size());
    }

    private void playAt(int idx, boolean reset) {
        if (!active || queue.isEmpty()) return;
        if (idx < 0 || idx >= queue.size()) {
            reshuffle();
            idx = 0;
        }
        Track t = queue.get(idx);
        currentRoamId = roamMode ? t.roamId : "";
        if (cursor >= 0 && cursor != idx) history.add(Integer.valueOf(cursor));
        if (history.size() > 64) history.remove(0);
        cursor = idx;
        releasePlayer();
        final int seq = playSeq;
        currentGuid = t.guid;
        lrcLines = null;
        lrcAtMs = null;
        lrcIndex = -1;

        DataHub.Music m = hub.directSlot;
        m.title = decodeMeta(t.title).length() > 0 ? decodeMeta(t.title) : "未命名曲目";
        m.artist = decodeMeta(t.artist);
        m.lyricLine = "";
        m.durationMs = t.durationMs;
        m.realPosMs = 0;
        m.realPosAt = SystemClock.elapsedRealtime();
        m.playing = false;
        hub.selectDirectMusic();
        log("播放 " + safe(t.title) + " / " + safe(t.artist)
                + " 位置=" + (idx + 1) + "/" + queue.size());

        Session s = currentSession();
        if (s == null) {
            publishIdle("未配置音乐账号");
            return;
        }
        if (s.token().length() == 0) {
            String err = s.login();
            if (err != null) {
                publishIdle("飞牛登录：" + err);
                return;
            }
        }
        /* LRC 获取失败不阻断播放：保留上一首歌词为空，不伪造。 */
        try {
            String lrc = s.lyrics(t.guid);
            if (lrc != null && lrc.length() > 0) parseLrc(lrc);
        } catch (Throwable ignored) {
        }
        try {
            Map<String, String> headers = s.headers("GET");
            String url = s.base + FnDirectConfig.API_PREFIX + "/track/stream?guid="
                    + enc(t.guid);
            /* v1.0.41：不再把带 Cookie/访问码的 HTTPS URL 直接交给 MediaPlayer 原生 HTTP 栈，
             * 改用本地回环代理转发 Java 层 HttpURLConnection 的流，解决 -38/0 无声与卡顿。
             * v1.0.43：MediaPlayer 回调按 seq + 实例双重校验，避免旧实例迟到的 -38/0 误杀新播放。 */
            proxy = new StreamProxy(url, headers);
            final StreamProxy activeProxy = proxy;
            mp = new MediaPlayer();
            final MediaPlayer player = mp;
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDataSource(activeProxy.url());
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(MediaPlayer p) {
                    if (!active || seq != playSeq || p != player || mp != player) return;
                    try {
                        playerReady = true;
                        requestFocus();
                        p.start();
                        syncSlot(true);
                        log("流就绪 " + activeProxy.diag());
                    } catch (Throwable e) {
                        onPlayError("start " + brief(e));
                    }
                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                public void onCompletion(MediaPlayer p) {
                    if (active && seq == playSeq && p == player && mp == player) next();
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer p, int what, int extra) {
                    if (!active || seq != playSeq || p != player || mp != player) {
                        log("忽略旧播放器回调 seq=" + seq + "/当前=" + playSeq
                                + " what=" + what + "/" + extra + " " + activeProxy.diag());
                        return true;
                    }
                    onPlayError("MediaPlayer " + what + "/" + extra);
                    return true;
                }
            });
            log("流打开 seq=" + seq + " " + activeProxy.url());
            player.prepareAsync();
        } catch (Throwable t2) {
            if (seq == playSeq) onPlayError("打开流 " + brief(t2));
        }
    }

    private String proxyDiag() {
        StreamProxy p = proxy;
        return p == null ? "" : p.diag();
    }

    /** Android 8.1 MediaPlayer 原生解码器不支持的音频封装，避免整曲重试与无声卡顿。 */
    private static boolean unsupportedAudio(String ct) {
        String s = ct == null ? "" : ct.toLowerCase(Locale.US);
        return s.contains("ape") || s.contains("wma") || s.contains("alac")
                || s.contains("dsf") || s.contains("dff") || s.contains("tak");
    }

    private void onPlayError(String reason) {
        String ct = proxy != null ? proxy.contentType : "";
        String diag = proxyDiag();
        logErr("播放失败：" + safe(reason) + " " + diag);
        releasePlayer();
        if (!active) return;
        /* v1.0.48：日志中 audio/x-ape 触发 3 次重试 + Broken pipe 仍无声；
         * 这类系统解码器不支持的格式直接跳下一首，不重登、不重复拉取整曲。 */
        if (unsupportedAudio(ct)) {
            log("跳过不支持的音频格式 " + ct + "（系统解码器不支持）");
            next();
            return;
        }
        failStreak++;
        if (failStreak <= 3) {
            /* 流临时抖动或 token 失效：重登后重试当前曲目，不立刻跳歌。 */
            final int retry = failStreak;
            worker.postDelayed(new Runnable() {
                public void run() {
                    if (!active) return;
                    /* v1.0.47：只有明确的鉴权失败才清 token 重登；
                     * 状态机/瞬时断流错误直接复用已有会话重试，不再每秒重登。 */
                    if (reason.contains("HTTP 401") || reason.contains("HTTP 403")) {
                        cfg.clearToken();
                        Session s = currentSession();
                        if (s != null) s.login();
                    }
                    playAt(Math.max(0, cursor), false);
                }
            }, 500L * retry);
            return;
        }
        if (failStreak <= 6) {
            int idx = cursor + 1;
            if (idx >= queue.size()) {
                reshuffle();
                idx = 0;
            }
            playAt(idx, false);
            return;
        }
        cursor = -1;
        publishIdle("飞牛音频流读取失败：" + safe(reason)
                + "，请检查 HTTPS 连接 / 账号，或切换飞牛控件");
    }

    private void requestFocus() {
        if (audioManager == null) {
            audioManager = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        }
        if (audioManager == null) return;
        try {
            audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
        } catch (Throwable ignored) {
        }
    }

    private void abandonFocus() {
        if (audioManager == null) return;
        try {
            audioManager.abandonAudioFocus(null);
        } catch (Throwable ignored) {
        }
    }

    private void releasePlayer() {
        playSeq++;
        playerReady = false;
        MediaPlayer old = mp;
        StreamProxy oldProxy = proxy;
        mp = null;
        proxy = null;
        if (old != null) {
            try { old.setOnPreparedListener(null); } catch (Throwable ignored) {}
            try { old.setOnCompletionListener(null); } catch (Throwable ignored) {}
            try { old.setOnErrorListener(null); } catch (Throwable ignored) {}
            try { old.reset(); } catch (Throwable ignored) {}
            try { old.release(); } catch (Throwable ignored) {}
        }
        if (oldProxy != null) oldProxy.close();
        abandonFocus();
    }

    private void syncSlot(boolean playing) {
        DataHub.Music m = hub.directSlot;
        try {
            if (playerReady && mp != null) {
                int dur = mp.getDuration();
                if (dur > 0) m.durationMs = dur;
                m.realPosMs = mp.getCurrentPosition();
                m.realPosAt = SystemClock.elapsedRealtime();
            }
        } catch (Throwable ignored) {
        }
        m.playing = playing;
        if (!playing) m.lyricLine = "";
        hub.notifyMusicFromBridge();
    }

    private void updateLrcIndex(int posMs) {
        if (lrcAtMs == null || lrcAtMs.length == 0) return;
        int idx = 0;
        for (int i = 0; i < lrcAtMs.length; i++) {
            if (lrcAtMs[i] <= posMs + 120) idx = i;
            else break;
        }
        if (idx != lrcIndex && idx < lrcLines.length) {
            lrcIndex = idx;
            hub.directSlot.lyricLine = lrcLines[idx];
            hub.notifyMusicFromBridge();
        }
    }

    private void parseLrc(String raw) {
        LrcData d = parseLrcStatic(raw);
        lrcLines = d.lines;
        lrcAtMs = d.atMs;
        lrcIndex = -1;
    }

    private static LrcData parseLrcStatic(String raw) {
        if (raw == null || raw.length() == 0) return new LrcData();
        String[] src = raw.replace("\r", "").split("\n");
        ArrayList<String> texts = new ArrayList<String>();
        ArrayList<Integer> times = new ArrayList<Integer>();
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
        for (int i = 0; i < src.length; i++) {
            String line = src[i].trim();
            if (line.length() == 0) continue;
            java.util.regex.Matcher m = p.matcher(line);
            ArrayList<Integer> ats = new ArrayList<Integer>();
            while (m.find()) {
                int min = Integer.parseInt(m.group(1));
                int sec = Integer.parseInt(m.group(2));
                String frac = m.group(3);
                int ms = 0;
                if (frac != null) {
                    if (frac.length() == 1) ms = Integer.parseInt(frac) * 100;
                    else if (frac.length() == 2) ms = Integer.parseInt(frac) * 10;
                    else ms = Integer.parseInt(frac.substring(0, 3));
                }
                ats.add(Integer.valueOf((min * 60 + sec) * 1000 + ms));
            }
            /* 先剥掉全部时间戳再取正文，避免 [00:12][00:30]歌词 首行混入 "[00:30]" 垃圾。 */
            String text = m.replaceAll("").trim();
            if (ats.isEmpty() || text.length() == 0) continue;
            for (int j = 0; j < ats.size(); j++) {
                texts.add(text);
                times.add(ats.get(j));
            }
        }
        /* 按时间排序，保证 [00:12][00:30] 这种多时间戳行不会乱序。 */
        ArrayList<Integer> order = new ArrayList<Integer>();
        for (int i = 0; i < times.size(); i++) order.add(Integer.valueOf(i));
        Collections.sort(order, new java.util.Comparator<Integer>() {
            public int compare(Integer a, Integer b) {
                return times.get(a.intValue()).intValue() - times.get(b.intValue()).intValue();
            }
        });
        LrcData out = new LrcData();
        out.lines = new String[order.size()];
        out.atMs = new int[order.size()];
        for (int i = 0; i < order.size(); i++) {
            int o = order.get(i).intValue();
            out.lines[i] = texts.get(o);
            out.atMs[i] = times.get(o).intValue();
        }
        return out;
    }

    /** 取已缓存的成功 LRC；失败不缓存空占位，由 requestLyrics 60 秒节流重试。 */
    public LrcData cachedLyrics(String songKey) {
        if (songKey == null) return null;
        synchronized (lrcCache) {
            LrcData d = lrcCache.get(songKey);
            return (d != null && d.lines.length > 0) ? d : null;
        }
    }

    /**
     * v1.0.40：为「飞牛控件」模式按歌名/歌手在 NAS 曲库中匹配 GUID 并拉取完整 LRC，
     * 使极简七行歌词窗口上下各 3 行都能显示真实歌词（上渐隐、下渐现）。
     * v1.0.46：先走官方搜索接口 /search/track?q= 精准定位 GUID，失败再扫 /track/list；
     * 每步写飞行日志，失败 60 秒后可重试。仅在已配置并登录过音乐账号时工作。
     */
    public void requestLyrics(final String title, final String artist, final String songKey,
                              final LyricsCallback cb) {
        if (title == null || title.trim().length() == 0 || songKey == null || cb == null) return;
        synchronized (lrcCache) {
            LrcData hit = lrcCache.get(songKey);
            if (hit != null && hit.lines.length > 0) {
                final LrcData cached = hit;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() {
                        cb.onLyrics(songKey, cached);
                    }
                });
                return;
            }
            Long failed = lrcFailAt.get(songKey);
            if (failed != null && SystemClock.elapsedRealtime() - failed.longValue() < 60000L) {
                return;
            }
            if (!lrcPending.add(songKey)) return;
        }
        final String qTitle = title.trim();
        final String qArtist = artist == null ? "" : artist.trim();
        log("LRC 请求 歌名=" + safe(qTitle) + " 歌手=" + safe(qArtist));
        worker.post(new Runnable() {
            public void run() {
                LrcData out = null;
                String why = "未配置音乐账号";
                try {
                    if (cfg.hasCredentials() && cfg.base().length() > 0) {
                        Session s = currentSession();
                        String loginErr = s.login();
                        if (loginErr != null) {
                            why = "登录失败 " + safe(loginErr);
                        } else {
                            Track t = findTrack(s, qTitle, qArtist);
                            if (t == null) {
                                why = "曲库未匹配到曲目";
                            } else {
                                String raw = s.lyrics(t.guid);
                                out = parseLrcStatic(raw);
                                if (out == null || out.lines.length == 0) {
                                    why = "服务器无 LRC（命中 " + safe(t.title) + "）";
                                    out = null;
                                } else {
                                    log("LRC 命中 " + safe(t.title) + " 行数=" + out.lines.length);
                                }
                            }
                        }
                    }
                } catch (Throwable e) {
                    why = "异常 " + brief(e);
                }
                synchronized (lrcCache) {
                    lrcPending.remove(songKey);
                    if (out != null && out.lines.length > 0) {
                        lrcCache.put(songKey, out);
                        lrcFailAt.remove(songKey);
                    } else {
                        lrcFailAt.put(songKey, Long.valueOf(SystemClock.elapsedRealtime()));
                        log("LRC 未就绪：" + why);
                    }
                }
                final LrcData result = out;
                if (result != null && result.lines.length > 0) {
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        public void run() {
                            cb.onLyrics(songKey, result);
                        }
                    });
                }
            }
        });
    }

    private static String normSong(String s) {
        if (s == null) return "";
        return s.toLowerCase(java.util.Locale.US).replaceAll("[\\s\\-_/·、，,（）()\\[\\]【】]", "");
    }

    /** 按歌名（优先同时匹配歌手）查 GUID：先官方搜索接口，失败再分页扫曲库。 */
    private static Track findTrack(Session s, String title, String artist) {
        String tn = normSong(title);
        String an = normSong(artist);
        if (tn.length() == 0) return null;
        /* v1.0.46：官方搜索接口 GET /search/track?q=...，社区实测契约
         * （javycoder/fnos_music_ext）：{"code":0,"data":{"list":[trackVO...]}}。 */
        String[] queries = an.length() > 0
                ? new String[]{ title + " " + artist, title } : new String[]{ title };
        for (int qi = 0; qi < queries.length; qi++) {
            Map<String, String> q = new HashMap<String, String>();
            q.put("q", queries[qi]);
            q.put("page", "1");
            q.put("size", "50");
            JSONObject data = s.get("/search/track", q, true);
            if (data == null) continue;
            JSONArray arr = data.optJSONArray("list");
            if (arr == null) arr = data.optJSONArray("tracks");
            Track hit = matchTrack(arr, tn, an);
            if (hit != null) return hit;
        }
        for (int page = 1; page <= 12; page++) {
            Map<String, String> q = new HashMap<String, String>();
            q.put("page", String.valueOf(page));
            q.put("size", "200");
            q.put("sort", "createdAt,asc");
            JSONObject data = s.get("/track/list", q, true);
            if (data == null) break;
            JSONArray arr = data.optJSONArray("list");
            if (arr == null) arr = data.optJSONArray("tracks");
            if (arr == null || arr.length() == 0) break;
            Track hit = matchTrack(arr, tn, an);
            if (hit != null) return hit;
            int total = data.optInt("total", -1);
            if (total > 0 && page * 200 >= total) break;
            if (arr.length() < 200) break;
        }
        return null;
    }

    /** 在一页 track VO 中匹配歌名与歌手；精确匹配优先，否则保留首个宽松命中。 */
    private static Track matchTrack(JSONArray arr, String tn, String an) {
        if (arr == null) return null;
        Track fallback = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String guid = o.optString("guid", "");
            String name = o.optString("title", o.optString("name", ""));
            if (guid.length() == 0 || name.length() == 0) continue;
            String nn = normSong(name);
            if (!nn.equals(tn) && !nn.contains(tn) && !tn.contains(nn)) continue;
            String a = o.optString("artist", "");
            JSONArray artists = o.optJSONArray("artists");
            if (artists != null && artists.length() > 0) {
                StringBuilder ab = new StringBuilder();
                for (int j = 0; j < artists.length(); j++) {
                    JSONObject ao = artists.optJSONObject(j);
                    String aname = ao == null ? "" : ao.optString("name", "");
                    if (aname.length() > 0) {
                        if (ab.length() > 0) ab.append(" / ");
                        ab.append(aname);
                    }
                }
                if (ab.length() > 0) a = ab.toString();
            }
            String na = normSong(a);
            Track tr = new Track();
            tr.guid = guid;
            tr.title = name;
            tr.artist = a;
            if (nn.equals(tn) && (an.length() == 0 || na.equals(an)
                    || na.contains(an) || an.contains(na))) return tr;
            if (fallback == null) fallback = tr;
        }
        return fallback;
    }

    private String loadLibrary(Session s) {
        ArrayList<Track> all = new ArrayList<Track>();
        int total = -1;
        for (int page = 1; page <= 100; page++) {
            Map<String, String> q = new HashMap<String, String>();
            q.put("page", String.valueOf(page));
            q.put("size", "200");
            q.put("sort", "createdAt,asc");
            JSONObject data = s.get("/track/list", q, true);
            if (data == null) return "曲库读取失败，请检查账号与网络";
            total = data.optInt("total", -1);
            JSONArray arr = data.optJSONArray("list");
            if (arr == null) arr = data.optJSONArray("tracks");
            if (arr == null || arr.length() == 0) break;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String guid = o.optString("guid", "");
                if (guid.length() == 0) continue;
                Track t = new Track();
                t.guid = guid;
                t.title = decodeMeta(o.optString("title", ""));
                JSONArray artists = o.optJSONArray("artists");
                if (artists != null && artists.length() > 0) {
                    StringBuilder ab = new StringBuilder();
                    for (int j = 0; j < artists.length(); j++) {
                        JSONObject a = artists.optJSONObject(j);
                        String name = a == null ? "" : a.optString("name", "");
                        if (name.length() > 0) {
                            if (ab.length() > 0) ab.append(" / ");
                            ab.append(name);
                        }
                    }
                    t.artist = decodeMeta(ab.toString());
                } else if (o.has("artist")) {
                    t.artist = decodeMeta(o.optString("artist", ""));
                }
                long dur = o.optLong("duration", o.optLong("durationMs", 0));
                t.durationMs = dur < 10000000000L ? dur : 0;   /* 秒值防御：曲库毫秒约 1e5~1e7 */
                all.add(t);
            }
            if (total > 0 && all.size() >= total) break;
            if (arr.length() < 200) break;
        }
        if (all.isEmpty()) return "曲库为空，请先在飞牛音乐中扫描音乐库";
        synchronized (queue) {
            queue.clear();
            queue.addAll(all);
            Collections.shuffle(queue, rnd);
        }
        history.clear();
        cursor = -1;
        return null;
    }

    private void log(String s) {
        diag(ctx, s);
    }

    /** 直连全链路诊断（静态入口供 testConnection / FN Connect 探测使用；绝不含密码/token/访问码）。 */
    private static void diag(Context c, String s) {
        try {
            FlightLog.get(c.getApplicationContext()).log("FNMUSIC", "DIRECT " + s);
        } catch (Throwable ignored) {
        }
    }

    private void logErr(String s) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastErrLogAt < 5000L) return;
        lastErrLogAt = now;
        FlightLog.get(ctx).log("FNMUSIC", "DIRECT " + s);
    }

    /**
     * 服务端部分曲库元数据以 GBK 字节返回，经 JSON 解码成 Latin-1 字符
     * （如 "蝴蝶 / 刘若英" 变成 "ºûµû / ÁõÈôÓ¢"）。仅在无汉字且含多个 Latin-1
     * 扩展字符时尝试还原，且要求 GBK 往返字节一致，避免误伤正常外文歌名。
     */
    private static String decodeMeta(String s) {
        if (s == null || s.length() < 2) return s == null ? "" : s;
        int latin1 = 0;
        boolean cjk = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 0x80 && ch <= 0xFF) latin1++;
            else if (ch >= 0x4E00 && ch <= 0x9FFF) cjk = true;
        }
        if (latin1 < 2 || cjk) return s;
        byte[] b = new byte[s.length()];
        for (int i = 0; i < s.length(); i++) b[i] = (byte) s.charAt(i);
        try {
            String gbk = new String(b, "GBK");
            int han = 0;
            for (int i = 0; i < gbk.length(); i++) {
                char ch = gbk.charAt(i);
                if (ch >= 0x4E00 && ch <= 0x9FFF) han++;
            }
            if (han >= 2 && java.util.Arrays.equals(gbk.getBytes("GBK"), b)) return gbk;
        } catch (Throwable ignored) {
        }
        return s;
    }

    private static String safe(String s) {
        if (s == null) return "";
        return s.length() > 60 ? s.substring(0, 60) + ".." : s;
    }

    private static String brief(Throwable t) {
        String m = t == null ? "" : String.valueOf(t.getMessage());
        if (m.length() > 120) m = m.substring(0, 120);
        return m.length() > 0 ? m : String.valueOf(t);
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("*", "%2A")
                    .replace("%7E", "~");
        } catch (Throwable ignored) {
            return s;
        }
    }

    // -------------------------------------------------------------- streaming proxy

    /**
     * 回环音频流代理：MediaPlayer 只连 {@code http://127.0.0.1:<port>/audio}，
     * 真正的鉴权、HTTPS、重定向与 Range 续传全部由 Java 层 HttpURLConnection 完成。
     * 上游中途断开时按已收字节数带 Range 自动重连（最多 4 次），显著减少车机弱网卡顿与 -38 错误。
     */
    private static final class StreamProxy {
        final String targetUrl;
        final Map<String, String> headers;
        final ServerSocket server;
        final Thread thread;
        volatile boolean closed;
        volatile int accepts;
        volatile int httpCode = -1;
        volatile int bytesSent;
        volatile String contentType = "";
        volatile String lastErr = "";

        StreamProxy(String target, Map<String, String> h) throws IOException {
            targetUrl = target;
            headers = new HashMap<String, String>(h);
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1);
            thread = new Thread(new Runnable() {
                public void run() {
                    serve();
                }
            }, "fn-stream-proxy");
            thread.setDaemon(true);
            thread.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort() + "/audio";
        }

        String diag() {
            return "代理接入=" + accepts + " HTTP=" + httpCode
                    + " 类型=" + (contentType.length() > 0 ? contentType : "?")
                    + " 字节=" + bytesSent
                    + (lastErr.length() > 0 ? " 断因=" + safe(lastErr) : "");
        }

        void close() {
            closed = true;
            try {
                server.close();
            } catch (Throwable ignored) {
            }
            thread.interrupt();
        }

        /** 持续 accept：MediaPlayer seek 时会关闭旧连接并新建 TCP 连接，必须逐条服务。 */
        private void serve() {
            try {
                while (!closed) {
                    Socket client = null;
                    try {
                        client = server.accept();
                        if (closed) {
                            client.close();
                            break;
                        }
                        accepts++;
                        handleClient(client);
                    } catch (Throwable t) {
                        if (!closed) lastErr = brief(t);
                    } finally {
                        if (client != null) try {
                            client.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable t) {
                if (!closed) lastErr = brief(t);
            }
        }

        private void handleClient(Socket client) {
            long total = 0;
            try {
                client.setSoTimeout(0);
                long seekStart = parseSeekStart(readRange(client.getInputStream()));
                if (closed) return;
                OutputStream out = client.getOutputStream();
                for (int attempt = 0; attempt < 4 && !closed; attempt++) {
                    HttpURLConnection up = null;
                    try {
                        long offset = seekStart + total;
                        String range = offset > 0 ? "bytes=" + offset + "-" : null;
                        up = openUpstream(range);
                        int code = up.getResponseCode();
                        httpCode = code;
                        String ct = up.getHeaderField("Content-Type");
                        if (ct != null && ct.length() > 0) contentType = ct;
                        long declared = parseLen(up.getHeaderField("Content-Length"));
                        String contentRange = up.getHeaderField("Content-Range");
                        long totalLen = code == 206
                                ? parseRangeTotal(contentRange, declared) : declared;
                        if (code >= 400) {
                            lastErr = "上游 HTTP " + code;
                            if (total == 0) writeHeader(out, code, ct, -1, null);
                            return;
                        }
                        if (total == 0) {
                            writeHeader(out, code == 206 ? 206 : 200, ct, declared, contentRange);
                        } else if (code == 200) {
                            /* 上游不支持 Range：跳过已转发字节，保证解码流连续。 */
                            InputStream skip = up.getInputStream();
                            long left = offset;
                            while (left > 0) {
                                long n = skip.skip(left);
                                if (n <= 0) break;
                                left -= n;
                            }
                        }
                        InputStream in = up.getInputStream();
                        byte[] buf = new byte[32768];
                        int n;
                        while (!closed && (n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            total += n;
                            bytesSent = (int) Math.min(total, Integer.MAX_VALUE);
                        }
                        if (closed || totalLen <= 0 || seekStart + total >= totalLen) break;
                        lastErr = "流中断，续传 " + (seekStart + total) + "/" + totalLen;
                    } catch (Throwable e) {
                        if (!closed) lastErr = brief(e);
                    } finally {
                        if (up != null) try {
                            up.disconnect();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (closed) break;
                    try {
                        Thread.sleep(150L);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            } catch (Throwable t) {
                if (!closed) lastErr = brief(t);
            } finally {
                bytesSent = (int) Math.min(total, Integer.MAX_VALUE);
            }
        }

        private HttpURLConnection openUpstream(String range) throws IOException {
            HttpURLConnection c = (HttpURLConnection) new URL(targetUrl).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(10000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            if (range != null) c.setRequestProperty("Range", range);
            return c;
        }

        private static void writeHeader(OutputStream out, int code, String ct,
                                        long length, String contentRange) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 ").append(code)
                    .append(code == 206 ? " Partial Content" : code >= 400 ? " Error" : " OK")
                    .append("\r\n");
            sb.append("Content-Type: ").append(ct == null || ct.length() == 0
                    ? "application/octet-stream" : ct).append("\r\n");
            if (length > 0) sb.append("Content-Length: ").append(length).append("\r\n");
            if (contentRange != null && contentRange.length() > 0) {
                sb.append("Content-Range: ").append(contentRange).append("\r\n");
            }
            sb.append("Accept-Ranges: bytes\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n");
            out.write(sb.toString().getBytes("US-ASCII"));
            out.flush();
        }

        private static String readRange(InputStream in) throws IOException {
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "US-ASCII"), 512);
            String line, range = null;
            while ((line = r.readLine()) != null && line.length() > 0) {
                if (line.toLowerCase(Locale.US).startsWith("range:")) {
                    range = line.substring(6).trim();
                }
            }
            return range;
        }

        private static long parseSeekStart(String range) {
            if (range == null) return 0;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("bytes=(\\d+)-").matcher(range);
            if (!m.find()) return 0;
            try {
                return Long.parseLong(m.group(1));
            } catch (Throwable ignored) {
                return 0;
            }
        }
    }

    private static long parseLen(String s) {
        if (s == null || s.length() == 0) return -1;
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** Content-Range: bytes 100-999/1000 → 全长 1000（206 的 Content-Length 只是剩余字节）。 */
    private static long parseRangeTotal(String contentRange, long fallback) {
        if (contentRange == null) return fallback;
        java.util.regex.Matcher m = java.util.regex.Pattern
               .compile("/(\\d+)\\s*$").matcher(contentRange);
        if (!m.find()) return fallback;
        try {
            return Long.parseLong(m.group(1));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    // -------------------------------------------------------------- HTTP session (worker)

    /** 一次登录会话；明文密码从不进入本对象，只有输入时传入的 SHA-256。 */
    private static final class Session {
        final Context ctx;
        final String base, user, pwdSha, deviceId, accessCode;
        final boolean relay;
        String token;

        Session(Context c, String base, String user, String pwdSha,
                boolean relay, String accessCode) {
            this.ctx = c.getApplicationContext();
            this.base = base;
            this.user = user;
            this.pwdSha = pwdSha;
            this.relay = relay;
            this.accessCode = accessCode == null ? "" : accessCode.trim();
            this.deviceId = new FnDirectConfig(ctx).deviceId();
        }

        String token() {
            if (token != null && token.length() > 0) return token;
            String saved = new FnDirectConfig(ctx).token();
            token = saved;
            return saved;
        }

        /** 服务端「漫游」随机：开始一条漫游链，返回 data.current 里的曲目。 */
        Track roamStart() {
            JSONObject d = get("/track/roam-start", query("deviceId", deviceId), true);
            if (d == null) return null;
            JSONObject cur = d.optJSONObject("current");
            if (cur == null) cur = d;
            return trackFrom(cur);
        }

        /** 服务端「漫游」随机：按上一首 roamId 接续同一条漫游链。 */
        Track roamNext(String relativeRoamId) {
            JSONObject d = get("/track/roam-next",
                    query("deviceId", deviceId, "relativeRoamId", relativeRoamId), true);
            if (d == null) return null;
            JSONObject cur = d.optJSONObject("current");
            if (cur == null) cur = d;
            return trackFrom(cur);
        }

        /** 兼容 FNOS 漫游响应：current = {roamId, track:{guid,...}} 或曲目对象本身。 */
        private Track trackFrom(JSONObject o) {
            if (o == null) return null;
            String roamId = first(o, "roamId", "roamID");
            JSONObject t = o.optJSONObject("track");
            if (t != null) o = t;
            String guid = first(o, "guid", "GUID", "trackGUID");
            if (guid.length() == 0) return null;
            Track tr = new Track();
            tr.guid = guid;
            tr.roamId = roamId.length() > 0 ? roamId : first(o, "roamId", "roamID");
            tr.title = decodeMeta(first(o, "title", "name", "musicName"));
            tr.artist = decodeMeta(first(o, "artist", "artistName"));
            JSONArray artists = o.optJSONArray("artists");
            if (artists != null && artists.length() > 0) {
                StringBuilder ab = new StringBuilder();
                for (int j = 0; j < artists.length(); j++) {
                    JSONObject a = artists.optJSONObject(j);
                    String nm = a == null ? "" : first(a, "name", "artistName");
                    if (nm.length() > 0) {
                        if (ab.length() > 0) ab.append(" / ");
                        ab.append(nm);
                    }
                }
                if (ab.length() > 0) tr.artist = decodeMeta(ab.toString());
            }
            long dur = o.optLong("duration", o.optLong("durationMs", 0));
            tr.durationMs = dur < 10000000000L ? dur : 0;
            return tr;
        }

        private static String first(JSONObject o, String... keys) {
            if (o == null) return "";
            for (int i = 0; i < keys.length; i++) {
                String v = o.optString(keys[i], "");
                if (v != null && v.length() > 0) return v;
            }
            return "";
        }

        String login() {
            JSONObject body = new JSONObject();
            try {
                body.put("username", user);
                body.put("password", pwdSha);
                body.put("deviceId", deviceId);
            } catch (Throwable ignored) {
            }
            String err = post("/user/password-login", body.toString(), false);
            if (err == null && token != null && token.length() > 0) {
                new FnDirectConfig(ctx).setToken(token);
                return null;
            }
            return err == null ? "未获取到登录凭证" : err;
        }

        int libraryTotal() {
            JSONObject d = get("/track/list", query("page", "1", "size", "1"), false);
            return d == null ? -1 : d.optInt("total", -1);
        }

        String lyrics(String guid) {
            JSONObject d = get("/lyric/list", query("trackGUID", guid), false);
            if (d == null) return "";
            JSONArray arr = d.optJSONArray("list");
            if (arr == null || arr.length() == 0) return "";
            String preferred = d.optString("preferred", "");
            String best = "";
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String content = o.optString("content",
                        o.optString("lrc", o.optString("lyric", "")));
                if (o.optString("guid", "").equals(preferred) && content.length() > 0) return content;
                if (best.length() == 0 || (o.optBoolean("isLRC", false) && !best.contains("[0"))) {
                    best = content;
                }
            }
            return best;
        }

        /** 统一 JSON 请求；token 失效（HTTP 401 或 code 99999/120001）自动重登一次。 */
        JSONObject get(String path, Map<String, String> q, boolean retry) {
            HttpURLConnection c = null;
            try {
                String url = base + FnDirectConfig.API_PREFIX + path
                        + (q == null || q.isEmpty() ? "" : "?" + canonicalQuery(q));
                c = open("GET", url, headers("GET"));
                int code = c.getResponseCode();
                String txt = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream(), 1 << 20);
                if (code == 401 && retry) {
                    new FnDirectConfig(ctx).clearToken();
                    token = "";
                    if (login() == null) return get(path, q, false);
                    return null;
                }
                JSONObject env = new JSONObject(txt);
                int ec = env.optInt("code", -1);
                if (ec == 99999 || ec == 120001) {
                    if (retry) {
                        new FnDirectConfig(ctx).clearToken();
                        token = "";
                        if (login() == null) return get(path, q, false);
                    }
                    return null;
                }
                if (ec != 0 && ec != 200) {
                    Log.w(TAG, "api " + path + " code=" + ec + " msg=" + safe(env.optString("msg", "")));
                    return null;
                }
                return env.optJSONObject("data");
            } catch (Throwable t) {
                Log.w(TAG, "api " + path + " failed: " + brief(t));
                return null;
            } finally {
                if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }

        /** 登录专用 POST，返回 null 表示成功；非 null 为给用户看的错误原因。 */
        String post(String path, String body, boolean retry) {
            HttpURLConnection c = null;
            try {
                String url = base + FnDirectConfig.API_PREFIX + path;
                c = open("POST", url, headers("POST"));
                c.setDoOutput(true);
                OutputStream os = c.getOutputStream();
                os.write(body.getBytes("UTF-8"));
                os.close();
                int code = c.getResponseCode();
                String txt = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream(), 1 << 20);
                diag(ctx, "POST " + safe(path) + " HTTP " + code
                        + (txt == null || txt.trim().startsWith("{") ? "" : " 非JSON响应"));
                JSONObject env = new JSONObject(txt);
                int ec = env.optInt("code", -1);
                if (ec == 0 || ec == 200) {
                    JSONObject d = env.optJSONObject("data");
                    String tk = d == null ? "" : d.optString("token",
                            d.optString("userToken", ""));
                    if (path.contains("password-login")) {
                        if (tk.length() == 0) return "服务器未返回登录凭证";
                        token = tk;
                    }
                    return null;
                }
                String msg = env.optString("msg", "");
                String reason = (ec == 99999 || ec == 120001) ? "账号或密码不正确"
                        : (msg.length() > 0 ? safe(msg) : "服务器拒绝（code " + ec + "）");
                diag(ctx, "POST " + safe(path) + " code=" + ec + " " + reason);
                return reason;
            } catch (Throwable t) {
                diag(ctx, "POST " + safe(path) + " 异常 " + brief(t));
                return "连不上 NAS：" + brief(t);
            } finally {
                if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }

        /** FNOS 音乐 API 鉴权：Cookie music-token，中继合并 mode=relay，不附加 authx。 */
        Map<String, String> headers(String method) {
            Map<String, String> h = new HashMap<String, String>();
            h.put("Accept", "application/json");
            h.put("Accept-Language", "zh-CN");
            String tk = token();
            if (tk.length() > 0) {
                h.put("Cookie", "music-token=" + enc(tk) + (relay ? "; mode=relay" : ""));
            } else if (relay) {
                h.put("Cookie", "mode=relay");
            }
            accessHeaders(h, accessCode);
            if ("POST".equals(method)) h.put("Content-Type", "application/json");
            return h;
        }

        private HttpURLConnection open(String method, String url, Map<String, String> headers)
                throws Exception {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            return c;
        }
    }

    private static Map<String, String> query(String... kv) {
        Map<String, String> q = new HashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) q.put(kv[i], kv[i + 1]);
        return q;
    }

    private static String canonicalRaw(Map<String, String> q) {
        if (q == null || q.isEmpty()) return "";
        List<String> keys = new ArrayList<String>(q.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            String v = q.get(k);
            if (v == null) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(k).append('=').append(v);
        }
        return sb.toString();
    }

    private static String canonicalQuery(Map<String, String> q) {
        if (q == null || q.isEmpty()) return "";
        List<String> keys = new ArrayList<String>(q.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            String v = q.get(k);
            if (v == null) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(k)).append('=').append(enc(v));
        }
        return sb.toString();
    }

    private static String md5(String s) {
        try {
            MessageDigest d = MessageDigest.getInstance("MD5");
            byte[] b = d.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(b.length * 2);
            for (int i = 0; i < b.length; i++) {
                sb.append(Character.forDigit((b[i] >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readAll(InputStream in, int maxBytes) {
        if (in == null) return "";
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0 && total < maxBytes) {
                bo.write(buf, 0, n);
                total += n;
            }
            return bo.toString("UTF-8");
        } catch (Throwable ignored) {
            return "";
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static final class Resolved {
        final String base;
        final boolean relay;
        final String err;

        Resolved(String base, boolean relay, String err) {
            this.base = base;
            this.relay = relay;
            this.err = err;
        }
    }

    private static final class Candidate {
        final String url;
        final boolean relay;

        Candidate(String url, boolean relay) {
            this.url = url;
            this.relay = relay;
        }
    }

    /** FN Connect 地址发现：POST https://5ddd.com/api/v1/fn/con（authx 签名）。 */
    private static Resolved resolveFnConnect(Context c, String fnId, String accessCode) {
        String body = "{\"fnId\":\"" + fnId.replace("\\", "").replace("\"", "") + "\"}";
        HttpURLConnection con = null;
        String err = null;
        JSONObject data = null;
        try {
            con = (HttpURLConnection) new URL(FN_CONNECT_HOST + FN_CONNECT_PATH).openConnection();
            con.setRequestMethod("POST");
            con.setConnectTimeout(8000);
            con.setReadTimeout(10000);
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("authx", fnConnectAuthx(body));
            OutputStream os = con.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();
            int code = con.getResponseCode();
            String txt = readAll(code >= 400 ? con.getErrorStream() : con.getInputStream(), 1 << 20);
            JSONObject env = new JSONObject(txt);
            int ec = env.optInt("code", -1);
            if (code != 200 || ec != 0) {
                String msg = safe(env.optString("msg", ""));
                String reason = "FN ID 查询失败"
                        + (msg.length() > 0 ? "：" + msg : "（code " + ec + "）");
                diag(c, "FN Connect " + reason + " HTTP " + code);
                return new Resolved(null, false, reason);
            }
            data = env.optJSONObject("data");
            diag(c, "FN Connect 查询成功 候选组 ipv4="
                    + (data == null ? 0 : data.optJSONArray("ipv4") == null
                            ? 0 : data.optJSONArray("ipv4").length())
                    + " relay=" + (data == null || data.optJSONArray("fn") == null));
        } catch (Throwable t) {
            err = "FN Connect 服务不可达：" + brief(t);
        } finally {
            if (con != null) try { con.disconnect(); } catch (Throwable ignored) {}
        }
        if (data == null) {
            String msg = err == null ? "FN Connect 无响应" : err;
            diag(c, "FN Connect 查询失败：" + safe(msg));
            return new Resolved(null, false, msg);
        }
        ArrayList<Candidate> list = candidatesFrom(fnId, data);
        if (list.isEmpty()) return new Resolved(null, false, "FN Connect 未返回可用线路");

        String lastErr = "";
        int failed = 0;
        for (int i = 0; i < list.size(); i++) {
            Candidate cd = list.get(i);
            String probeErr = probeHealth(cd, accessCode);
            if (probeErr == null) {
                Log.i(TAG, "FN Connect ok " + hostOf(cd.url) + (cd.relay ? " relay" : " direct"));
                diag(c, "线路可用 " + hostOf(cd.url) + (cd.relay ? "（中继）" : "（直连）")
                        + " 已试 " + failed + " 条");
                return new Resolved(cd.url, cd.relay, null);
            }
            if (lastErr.length() == 0) lastErr = probeErr;
            failed++;
        }
        diag(c, "全部线路不可达 共 " + list.size() + " 条 首个原因=" + safe(lastErr));
        return new Resolved(null, false,
                "FN Connect 探测失败（已尝试 " + list.size() + " 条线路：" + lastErr + "）");
    }

    /** 社区互证的 authx：raw = prefix_apiPath_nonce_ts_md5(body)_key。 */
    private static String fnConnectAuthx(String body) {
        String nonce = String.valueOf(100000 + new Random().nextInt(900000));
        String ts = String.valueOf(System.currentTimeMillis());
        String raw = FN_AUTHX_PREFIX + "_" + FN_CONNECT_PATH + "_" + nonce + "_" + ts
                + "_" + md5(body) + "_" + FN_AUTHX_KEY;
        return "nonce=" + nonce + "&timestamp=" + ts + "&sign=" + md5(raw);
    }

    /** 按社区优先级构造候选：内网 IP → 公网 IPv6 → 公网 IPv4 → 中继；全部走 HTTPS 5667。 */
    private static ArrayList<Candidate> candidatesFrom(String fnId, JSONObject d) {
        ArrayList<Candidate> out = new ArrayList<Candidate>();
        JSONObject port = d.optJSONObject("port");
        int httpsPort = port == null ? 5667 : port.optInt("httpsPort", 5667);
        addIpCandidates(out, d.optJSONArray("ipv4"), httpsPort);
        addIpCandidates(out, d.optJSONArray("publicIpv6"), httpsPort);
        addIpCandidates(out, d.optJSONArray("publicIpv4"), httpsPort);
        JSONArray relay = d.optJSONArray("fn");
        if (relay == null || relay.length() == 0) {
            out.add(new Candidate("https://" + fnId + ".fnos.net", true));
        } else {
            for (int i = 0; i < relay.length(); i++) {
                String a = relay.optString(i, "");
                int colon = a.lastIndexOf(':');
                if (colon > 0 && a.substring(colon + 1).matches("\\d+")) a = a.substring(0, colon);
                if (a.length() > 0) out.add(new Candidate("https://" + a, true));
            }
        }
        return out;
    }

    private static void addIpCandidates(ArrayList<Candidate> out, JSONArray arr, int httpsPort) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            String ip = arr.optString(i, "");
            if (ip.length() == 0) continue;
            String host = ip.contains(":") && !ip.startsWith("[") ? "[" + ip + "]" : ip;
            out.add(new Candidate("https://" + host + ":" + httpsPort, false));
        }
    }

    /**
     * 探测真实音乐 API；返回 null 表示链路可用，否则返回简短原因。
     * 不用 /health：中继域名的 /health 会回落为前端 index.html（HTTP 200），
     * 而 /track/list 返回 JSON；401 + code 99999/120001（未登录）同样证明 API 可达。
     */
    private static String probeHealth(Candidate cd, String accessCode) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(cd.url + FnDirectConfig.API_PREFIX
                    + "/track/list?page=1&size=1").openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(3500);
            c.setReadTimeout(4500);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            if (cd.relay) c.setRequestProperty("Cookie", "mode=relay");
            accessHeaders(c, accessCode);
            int code = c.getResponseCode();
            String txt = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream(), 1 << 16);
            if (txt != null && txt.trim().startsWith("{")) {
                try {
                    int ec = new JSONObject(txt).optInt("code", -1);
                    if ((code == 200 || code == 401)
                            && (ec == 0 || ec == 200 || ec == 99999 || ec == 120001)) return null;
                    return "HTTP " + code + " code=" + ec;
                } catch (Throwable ignored) {
                }
            }
            return "非音乐 API（HTTP " + code + "）";
        } catch (Throwable t) {
            return brief(t);
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
        }
    }

    private static void accessHeaders(Map<String, String> h, String accessCode) {
        if (accessCode == null || accessCode.trim().length() == 0) return;
        String b64;
        try {
            b64 = android.util.Base64.encodeToString(
                    accessCode.trim().getBytes("UTF-8"), android.util.Base64.NO_WRAP);
        } catch (Throwable ignored) {
            return;
        }
        h.put("x-access-code", b64);
        h.put("x-access-source", "app");
    }

    private static void accessHeaders(HttpURLConnection c, String accessCode) {
        Map<String, String> h = new HashMap<String, String>();
        accessHeaders(h, accessCode);
        for (Map.Entry<String, String> e : h.entrySet()) {
            c.setRequestProperty(e.getKey(), e.getValue());
        }
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Throwable ignored) {
            return url;
        }
    }
}
