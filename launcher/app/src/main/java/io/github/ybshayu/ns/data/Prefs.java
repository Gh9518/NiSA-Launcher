package io.github.ybshayu.ns.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

/**
 * 桌面持久化：主题模式、用户配色、常用应用、主页快捷方式与天气设置。
 */
public final class Prefs {

    private static final String FILE = "nisa_prefs";

    private static final String K_NAV_MODE = "navWallpaperMode";

    private final SharedPreferences sp;

    public Prefs(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /* ---------- 常用应用 ---------- */

    private static final String K_FAV = "favApps";

    /** 用户固定的常用应用包名，按固定顺序。 */
    public java.util.ArrayList<String> getFavApps() {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(sp.getString(K_FAV, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i);
                if (p != null && p.length() > 0) out.add(p);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public void setFavApps(java.util.ArrayList<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) arr.put(s);
        sp.edit().putString(K_FAV, arr.toString()).apply();
    }

    /** 切换常用状态；返回 true 表示切换后处于"已固定"。 */
    public boolean toggleFav(String pkg) {
        java.util.ArrayList<String> list = getFavApps();
        boolean added;
        if (list.contains(pkg)) {
            list.remove(pkg);
            added = false;
        } else {
            list.add(pkg);
            added = true;
        }
        setFavApps(list);
        return added;
    }

    public boolean isFav(String pkg) {
        return getFavApps().contains(pkg);
    }

    /* ---------- 昼夜主题模式：自动 / 白天 / 夜晚 ---------- */

    private static final String K_THEME_MODE = "themeMode";
    public static final int THEME_AUTO = 0;
    public static final int THEME_DAY = 1;
    public static final int THEME_NIGHT = 2;

    public int getThemeMode() {
        int v = sp.getInt(K_THEME_MODE, THEME_AUTO);
        return v >= THEME_AUTO && v <= THEME_NIGHT ? v : THEME_AUTO;
    }

    public void setThemeMode(int mode) {
        int v = mode >= THEME_AUTO && mode <= THEME_NIGHT ? mode : THEME_AUTO;
        sp.edit().putInt(K_THEME_MODE, v).apply();
    }

    /* ---------- 用户自定义颜色（10 个槽位，0 = 默认） ---------- */
    private static final String K_USER_COLOR = "userColors";

    public int[] getUserColors() {
        int[] out = new int[10];
        try {
            JSONArray arr = new JSONArray(sp.getString(K_USER_COLOR, "[]"));
            for (int i = 0; i < out.length && i < arr.length(); i++) {
                out[i] = arr.optInt(i, 0);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public void setUserColors(int[] colors) {
        JSONArray arr = new JSONArray();
        for (int c : colors) arr.put(c);
        sp.edit().putString(K_USER_COLOR, arr.toString()).apply();
    }

    /* ---------- 导航壁纸模式（导航时压暗壁纸） ---------- */

    public boolean getNavDim() {
        return sp.getBoolean(K_NAV_MODE, false);
    }

    public void setNavDim(boolean on) {
        sp.edit().putBoolean(K_NAV_MODE, on).apply();
    }

    /* ---------- 导航/巡航信息显示开关 ---------- */

    private static final String K_NAVINFO_CARDS = "navInfoCards";

    public boolean getNavInfoOn() {
        return sp.getBoolean(K_NAVINFO_CARDS, true);
    }

    public void setNavInfoOn(boolean on) {
        sp.edit().putBoolean(K_NAVINFO_CARDS, on).apply();
    }

    /* ---------- 首次运行权限引导（v1.0.20） ---------- */

    private static final String K_PERM_GUIDE_DONE = "permGuideDone";

    /** 首次运行权限引导是否已展示/关闭过。 */
    public boolean isPermGuideDone() {
        return sp.getBoolean(K_PERM_GUIDE_DONE, false);
    }

    public void setPermGuideDone(boolean done) {
        sp.edit().putBoolean(K_PERM_GUIDE_DONE, done).apply();
    }

    /* ---------- 桌面音乐播放控件来源（v1.0.7：飞牛 / 汽水） ---------- */

    private static final String K_MUSIC_SOURCE = "musicSource";
    public static final int MUSIC_SRC_FN = 0;
    public static final int MUSIC_SRC_QS = 1;
    /* v1.0.36：播放控件右上角五档音源；保留旧值 0/1 语义不变。 */
    public static final int MUSIC_SRC_DIRECT = 2;
    public static final int MUSIC_SRC_USB = 3;
    public static final int MUSIC_SRC_BT = 4;

    /** 0 飞牛控件 / 1 汽水控件 / 2 直连飞牛 / 3 本地音乐 / 4 蓝牙音乐。 */
    public int getMusicSource() {
        int v = sp.getInt(K_MUSIC_SOURCE, MUSIC_SRC_FN);
        return v >= MUSIC_SRC_FN && v <= MUSIC_SRC_BT ? v : MUSIC_SRC_FN;
    }

    public void setMusicSource(int src) {
        int v = src >= MUSIC_SRC_FN && src <= MUSIC_SRC_BT ? src : MUSIC_SRC_FN;
        sp.edit().putInt(K_MUSIC_SOURCE, v).apply();
    }

    /* ---------- 主页 1 行 4 列自定义应用快捷方式（v1.0.48 起 3→4） ---------- */

    private static final String K_HOME_SHORTCUTS = "homeShortcuts";
    /** 快捷方式槽位数：1 行 × 4 列（旧 2 / 3 / 6 / 9 格配置自动按序取前 4 个）。 */
    public static final int HOME_SHORTCUT_COUNT = 4;
    /** 默认槽位：车机常用应用，未安装的默认项回落为空槽由用户添加。 */
    public static final String[] DEFAULT_SHORTCUTS = {
            "com.autonavi.amapauto", "com.mfcloudcalculate.networkdisk",
            "com.trim.music", "cn.kuwo.kwmusiccar",
            "com.hsae.d531mc.bluetooth.music", "com.hsae.d531mc.radio",
            "com.hsae.d531mc.systemsetting", "com.tencent.qqmusic",
            "com.netease.cloudmusic", "com.hsae.d531mc.bluetooth.phone"};

    /** 固定 4 格包名，空串 = 未设置（界面显示「添加」，点按选择应用）。 */
    public java.util.ArrayList<String> getHomeShortcuts() {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(sp.getString(K_HOME_SHORTCUTS, "[]"));
            for (int i = 0; i < HOME_SHORTCUT_COUNT; i++) {
                String p = arr.optString(i, "");
                out.add(p == null ? "" : p);
            }
        } catch (Throwable ignored) {
        }
        while (out.size() < HOME_SHORTCUT_COUNT) out.add("");
        return out;
    }

    public void setHomeShortcuts(java.util.ArrayList<String> list) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < HOME_SHORTCUT_COUNT; i++) {
            String s = list != null && i < list.size() ? list.get(i) : "";
            arr.put(s == null ? "" : s);
        }
        sp.edit().putString(K_HOME_SHORTCUTS, arr.toString()).apply();
    }

    /* ---------- 天气（高德官网接口，见 WeatherProvider） ---------- */
    private static final String K_WEA_MANUAL_ADCODE = "weaManualAdcode";
    private static final String K_WEA_MANUAL_NAME = "weaManualName";
    private static final String K_WEA_ADCODE = "weaAdcode";
    private static final String K_WEA_CITY = "weaCity";
    private static final String K_WEA_CACHE = "weaCache";

    /** 用户手动指定的城市（0 = 自动定位）。 */
    public int getWeatherManualAdcode() {
        return sp.getInt(K_WEA_MANUAL_ADCODE, 0);
    }

    public String getWeatherManualName() {
        return sp.getString(K_WEA_MANUAL_NAME, "");
    }

    public void setWeatherManual(int adcode, String name) {
        sp.edit().putInt(K_WEA_MANUAL_ADCODE, adcode)
                .putString(K_WEA_MANUAL_NAME, name == null ? "" : name).apply();
    }

    /** 最近一次解析成功、且天气接口认的 adcode（定位失败时的兜底）。 */
    public int getWeatherAdcode() {
        return sp.getInt(K_WEA_ADCODE, 0);
    }

    public void setWeatherAdcode(int adcode) {
        sp.edit().putInt(K_WEA_ADCODE, adcode).apply();
    }

    public String getWeatherCity() {
        return sp.getString(K_WEA_CITY, "");
    }

    public void setWeatherCity(String city) {
        sp.edit().putString(K_WEA_CITY, city == null ? "" : city).apply();
    }

    /** 上次成功的天气快照（JSON），冷启动先拿它垫着，不用干等网络。 */
    public String getWeatherCache() {
        return sp.getString(K_WEA_CACHE, "");
    }

    public void setWeatherCache(String json) {
        sp.edit().putString(K_WEA_CACHE, json == null ? "" : json).apply();
    }
}
