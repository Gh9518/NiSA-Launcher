package io.github.ybshayu.ns.data;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;

/**
 * 飞牛音乐 FN Connect 直连的本地私有配置（v1.0.37 改用 FN Connect 自动发现）。
 *
 * <p>凭据只写本应用私有 SharedPreferences（MODE_PRIVATE）：明文密码不落盘，
 * 只存 SHA-256（登录请求本身就只发送密码摘要）；token 与连接方式/地址/账号/设备/
 * 密码摘要绑定，任一项变化即失效。飞行日志绝不输出密码、token、访问码或签名。
 *
 * <p>两种连接方式：
 * <ul>
 *   <li>{@link #MODE_FNID}：填 FN ID（或完整 FN Connect 域名），
 *       通过 {@code https://5ddd.com/api/v1/fn/con} 获取内网/公网/中继候选地址并分层探测，
 *       中继链路自动附加 {@code mode=relay}。</li>
 *   <li>{@link #MODE_MANUAL}：直接填 NAS 地址（IP 或 DDNS 域名）。</li>
 * </ul>
 */
public final class FnDirectConfig {

    private static final String FILE = "nisa_fndirect";
    private static final String K_FNID = "fnId";
    private static final String K_MODE = "mode";
    private static final String K_BASE = "base";
    private static final String K_RELAY = "relay";
    private static final String K_ACCESS = "accessCode";
    private static final String K_USER = "user";
    private static final String K_PWD_SHA = "pwdSha";
    private static final String K_DEVICE = "deviceId";
    private static final String K_TOKEN = "token";
    private static final String K_TOKEN_BIND = "tokenBind";
    private static final String K_REMEMBER = "remember";

    /** FN Connect（FN ID 自动发现）或手动地址。 */
    public static final int MODE_FNID = 0;
    public static final int MODE_MANUAL = 1;

    public static final String API_PREFIX = "/music/api/v1";

    private final SharedPreferences sp;

    public FnDirectConfig(Context c) {
        sp = c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** 0=FN ID 自动发现，1=手动 NAS 地址；旧配置无 mode 时按有无 fnId 推断。 */
    public int mode() {
        if (!sp.contains(K_MODE)) return sp.getString(K_FNID, "").length() > 0
                ? MODE_FNID : MODE_MANUAL;
        int v = sp.getInt(K_MODE, MODE_MANUAL);
        return v == MODE_FNID || v == MODE_MANUAL ? v : MODE_MANUAL;
    }

    public void setMode(int mode) {
        sp.edit().putInt(K_MODE, mode == MODE_FNID ? MODE_FNID : MODE_MANUAL).apply();
        clearToken();
    }

    public String fnId() {
        return normalizeFnId(sp.getString(K_FNID, ""));
    }

    public void setFnId(String s) {
        sp.edit().putString(K_FNID, normalizeFnId(s)).apply();
        clearToken();
    }

    /** 探测得到的实际服务器根地址（不含 /music/api/v1）；FN ID 模式下为自动缓存。 */
    public String base() {
        return normalizeBase(sp.getString(K_BASE, ""));
    }

    public void setBase(String s) {
        String next = normalizeBase(s);
        if (next.equals(base()) && next.equals(sp.getString(K_BASE, ""))) return;
        sp.edit().putString(K_BASE, next).apply();
        clearToken();
    }

    /** 当前是否走 FN Connect 中继链路（需 Cookie: mode=relay）。 */
    public boolean relay() {
        return sp.getBoolean(K_RELAY, false);
    }

    public void setRelay(boolean on) {
        if (relay() == on) return;
        sp.edit().putBoolean(K_RELAY, on).apply();
        clearToken();
    }

    /** 飞牛「访问码」（可选）：x-access-code / x-access-source。 */
    public String accessCode() {
        return sp.getString(K_ACCESS, "");
    }

    public void setAccessCode(String s) {
        sp.edit().putString(K_ACCESS, s == null ? "" : s.trim()).apply();
    }

    public String user() {
        return sp.getString(K_USER, "");
    }

    public void setUser(String s) {
        String next = s == null ? "" : s.trim();
        if (next.equals(user())) return;
        sp.edit().putString(K_USER, next).apply();
        clearToken();
    }

    /** 是否记住密码并开机自动登录播放（默认开；关闭即清除已保存凭据）。 */
    public boolean rememberPassword() {
        return sp.getBoolean(K_REMEMBER, true);
    }

    public void setRememberPassword(boolean on) {
        boolean changed = rememberPassword() != on;
        SharedPreferences.Editor ed = sp.edit().putBoolean(K_REMEMBER, on);
        if (!on) ed.remove(K_PWD_SHA);
        ed.apply();
        if (!on || changed) clearToken();
    }

    public boolean hasSavedPassword() {
        return sp.getString(K_PWD_SHA, "").length() > 0;
    }

    /** 只保存 SHA-256，明文密码不落盘；留空表示沿用已保存密码。 */
    public void setPassword(String plain) {
        if (plain == null || plain.length() == 0) return;
        String sha = sha256Hex(plain);
        if (sha.length() == 0 || sha.equals(sp.getString(K_PWD_SHA, ""))) return;
        sp.edit().putString(K_PWD_SHA, sha).apply();
        clearToken();
    }

    public boolean hasCredentials() {
        String endpoint = mode() == MODE_FNID ? fnId() : base();
        return endpoint.length() > 0 && user().length() > 0 && hasSavedPassword();
    }

    /** 只保存的 SHA-256 摘要，不保留明文。 */
    public String passwordHash() {
        return hasSavedPassword() ? sp.getString(K_PWD_SHA, "") : "";
    }

    public String deviceId() {
        String d = sp.getString(K_DEVICE, "");
        if (d.length() == 0) {
            d = UUID.randomUUID().toString().replace("-", "");
            sp.edit().putString(K_DEVICE, d).apply();
        }
        return d;
    }

    public String token() {
        String t = sp.getString(K_TOKEN, "");
        if (t.length() == 0) return "";
        if (!bindKey().equals(sp.getString(K_TOKEN_BIND, ""))) {
            clearToken();
            return "";
        }
        return t;
    }

    public void setToken(String t) {
        sp.edit().putString(K_TOKEN, t == null ? "" : t)
                .putString(K_TOKEN_BIND, bindKey()).apply();
    }

    public void clearToken() {
        sp.edit().remove(K_TOKEN).remove(K_TOKEN_BIND).apply();
    }

    private String bindKey() {
        return sha256Hex(mode() + "|" + fnId() + "|" + base() + "|" + relay()
                + "|" + user() + "|" + deviceId() + "|" + passwordHash());
    }

    /** FN ID 规范化：去协议、端口、路径与 .5ddd.com / .fnos.net 后缀，支持直接使用完整中继域名。 */
    public static String normalizeFnId(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceFirst("(?i)^https?://", "");
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int colon = s.lastIndexOf(':');
        if (colon > 0 && s.substring(colon + 1).matches("\\d+")) s = s.substring(0, colon);
        s = s.replaceFirst("(?i)\\.(5ddd\\.com|fnos\\.net)$", "");
        return s.trim();
    }

    /** 地址规范化：统一 HTTPS；NAS 直连走 5667，FN Connect 中继域名走标准 443。 */
    public static String normalizeBase(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("/+$", "");
        for (int i = 0; i < 3 && s.length() > 0; i++) {
            String lo = s.toLowerCase(Locale.US);
            if (lo.endsWith(API_PREFIX)) s = s.substring(0, s.length() - API_PREFIX.length());
            else if (lo.endsWith("/music")) s = s.substring(0, s.length() - "/music".length());
            else break;
            s = s.replaceAll("/+$", "");
        }
        if (s.length() == 0 || s.equalsIgnoreCase("http://") || s.equalsIgnoreCase("https://")) {
            return "";
        }
        if (s.startsWith("http://")) s = "https://" + s.substring(7);
        else if (!s.startsWith("https://")) s = "https://" + s.split("/")[0];
        String authority = s.substring(8).split("/")[0];
        String host = authority.replaceFirst(":\\d+$", "");
        String hostLo = host.toLowerCase(Locale.US);
        boolean relay = hostLo.endsWith(".fnos.net") || hostLo.endsWith(".5ddd.com")
                || hostLo.equals("fnos.net") || hostLo.equals("5ddd.com");
        if (relay) {
            /* FN Connect 中继域名由探测得到（HTTPS 443），纠正旧版误补的 :5667：
             * 中继 IP 常只开放 443，探测可用而登录连 5667 失败。 */
            if (authority.endsWith(":5666") || authority.endsWith(":5667")) {
                s = "https://" + host + s.substring(8 + authority.length());
            }
        } else if (!authority.contains(":") && !authority.startsWith("[")) {
            s += ":5667";
        } else if (authority.endsWith(":5666")) {
            s = s.substring(0, s.length() - 1) + "7";
        }
        return s;
    }

    public static String sha256Hex(String s) {
        return digest("SHA-256", s);
    }

    public static String md5Hex(String s) {
        return digest("MD5", s);
    }

    private static String digest(String alg, String s) {
        try {
            MessageDigest md = MessageDigest.getInstance(alg);
            byte[] b = md.digest(s.getBytes("UTF-8"));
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
}
