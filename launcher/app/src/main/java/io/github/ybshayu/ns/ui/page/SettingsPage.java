package io.github.ybshayu.ns.ui.page;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.FnDirectConfig;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.data.WeatherCities;
import io.github.ybshayu.ns.diag.FlightLog;
import io.github.ybshayu.ns.recv.FnDirectClient;
import io.github.ybshayu.ns.recv.FnMusicBridge;
import io.github.ybshayu.ns.ui.MusicSourcePicker;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;


/**
 * 设置页（v1.0.48：仅保留主页，系统自检移至左栏，删除更新记录与极简相关设置）。
 *
 * 左栏：桌面 / 系统自检 / 关于（仅版本号）。
 * 右栏：音乐播放控件（五档音源与飞牛 FN Connect）/ 飞行日志。
 */
public class SettingsPage extends Page {

    public interface Listener {

        /** 导航信息显示开关变了，主页要立即生效。 */
        void onNavInfoChanged();
        void onWeatherCity(int adcode, String name);
        void onWeatherRefresh();
        /** 打开主页 4 格快捷方式选择器。 */
        void onPickShortcut(int slot);
        /** 打开权限引导层。 */
        void onOpenPermissionGuide();
        /** 昼夜主题档位（自动 / 白天 / 夜晚）变更后刷新 Activity。 */
        void onThemeModeChanged();
        void toast(String msg);
    }

    /* 槽位 0：导航压暗；1：主页导航信息 */
    private final View[] switches = new View[2];

    private Prefs prefs;
    private Listener listener;

    /* v2.1.5：系统自检面板。每 2 秒刷一次，但只在页面可见时才真的更新。 */
    private TextView healthAmap, healthWeather, healthNet, healthGps, healthLog;
    /** v1.0.7：音乐播放控件来源切换行的两个选项。 */
    private TextView musicSrcLabel, musicSrcStatus;
    /** v1.0.19：音乐控件连接状态副标题（实时刷新）。 */
    private TextView fnStatus;
    /** v1.0.20：权限设置与引导行副标题。 */
    private TextView permDesc;
    private final Runnable healthRefresh = new Runnable() {
        public void run() {
            if (isShown()) refreshHealth();
            postDelayed(this, 2000);
        }
    };

    public SettingsPage(Context c) {
        super(c, "设置", "桌面设置 · 飞牛音乐 · 飞行日志");

        LinearLayout wrap = Ui.row(c);
        body.addView(wrap, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        /* ================= 左栏 ================= */
        ScrollView ls = new ScrollView(c);
        ls.setVerticalScrollBarEnabled(false);
        ls.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout left = Ui.col(c);
        /* v2.5.2：底部留呼吸位，否则最后一行（天气）滚到底仍贴着 Dock。 */
        left.setPadding(0, 0, 0, 18);
        ls.addView(left, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(ls, Ui.lpm(0, LayoutParams.MATCH_PARENT, 1f, 0, 0, 8, 0));

        /* 桌面开关 */
        FrameLayout p1 = panel(c);
        LinearLayout c1 = Ui.col(c);
        p1.addView(c1, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        left.addView(p1, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        c1.addView(panelTitle(c, "桌面"));
        c1.addView(permissionRow(c));
        /* v1.0.35：昼夜主题固定自动切换（车灯/时段），自定义壁纸页已删除。 */
        c1.addView(rowToggle(c, 0, "导航时压暗背景", "导航中降低背景亮度"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(rowToggle(c, 1, "显示导航 / 巡航信息", "导航条 · 红绿灯 · 车道 · 路况 · 高德实景地图"),
                Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        c1.addView(themeRow(c));
        c1.addView(weatherRow(c));
        c1.addView(shortcutRow(c));

        /* ---------- 左栏第 2 块：系统自检 ----------
         * 只列桌面自身能判断的链路：高德 / 天气 / 网络 / 定位 / 飞行日志。 */
        FrameLayout pHealth = panel(c);
        LinearLayout cH = Ui.col(c);
        pHealth.addView(cH, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        left.addView(pHealth, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));
        cH.addView(panelTitle(c, "系统自检"));
        healthAmap = healthRow(c, cH, "高德导航");
        healthWeather = healthRow(c, cH, "天气");
        healthNet = healthRow(c, cH, "网络");
        healthGps = healthRow(c, cH, "定位");
        healthLog = healthRow(c, cH, "飞行日志");
        TextView healthHint = Ui.text(c, "每 30 秒自动巡检，服务重启后会自动重连",
                11, Palette.TX2, false);
        healthHint.setAlpha(0.45f);
        cH.addView(healthHint, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 10, 0, 0));

        /* 关于：仅版本号，不再内置更新记录浮层 */
        FrameLayout p4 = panel(c);
        LinearLayout c4 = Ui.col(c);
        p4.addView(c4, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        left.addView(p4, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));
        c4.addView(panelTitle(c, "关于"));
        c4.addView(prow(c, "版本", "v" + appVersionName() + " (" + appVersionCode() + ")",
                Palette.TX), Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* ================= 右栏：音乐播放控件 / 飞行日志 ================= */
        ScrollView rs = new ScrollView(c);
        rs.setVerticalScrollBarEnabled(false);
        rs.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout right = Ui.col(c);
        right.setPadding(0, 0, 0, 18);
        rs.addView(right, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(rs, Ui.lpm(0, LayoutParams.MATCH_PARENT, 1.08f, 8, 0, 0, 0));

        /* ================= 右栏第 1 块：音乐播放控件（五档音源 + 飞牛 FN Connect） ================= */
        FrameLayout pMusic = panel(c);
        LinearLayout cM = Ui.col(c);
        pMusic.addView(cM, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        right.addView(pMusic, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));
        cM.addView(panelTitle(c, "音乐播放控件"));
        cM.addView(fnMusicRow(c));
        cM.addView(musicControlRow(c));
        cM.addView(fnDirectRow(c), Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 6, 0, 0));

        /* 飞行日志 */
        FrameLayout p2 = panel(c);
        LinearLayout c2 = Ui.col(c);
        p2.addView(c2, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        right.addView(p2, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 14, 0, 0));

        c2.addView(panelTitle(c, "飞行日志"));
        final FlightLog fl = FlightLog.get(c.getApplicationContext());
        final TextView logBtn = Ui.text(c, "", 14, Palette.TX, true);
        logBtn.setBackground(Ui.chip());
        logBtn.setPadding(18, 11, 18, 11);
        logBtn.setGravity(Gravity.CENTER);
        logBtn.setText(logLabel(fl));
        logBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                boolean en = !fl.isLogEnabled();
                fl.setLogEnabled(en);
                logBtn.setText(logLabel(fl));
                if (listener != null) {
                    listener.toast(en ? "日志已开启" : "日志已关闭");
                }
            }
        });
        c2.addView(logBtn, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        /* v2.8.1：音源自检入口已移除。
         * 它的任务（验证 IRadioManager.next() 能否真切台）已于 2026-11-09 18:22
         * 实车完成，6/6 成功、0 失败，卡片三键确认可用。
         * 代码里的 DataHub.diagRadioNext() 保留着 —— 以后要复测，在这里加回一行按钮即可，
         * 不必重新写判定逻辑。日常不显示，免得设置页多一个只有排查时才用的入口。 */

        LinearLayout logRow = Ui.row(c);
        logRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView clean = Ui.text(c, "立即清理全部日志", 13, Palette.TX, false);
        clean.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        clean.setPadding(14, 8, 14, 8);
        clean.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                fl.cleanNow();
                if (listener != null) listener.toast("日志已清理");
            }
        });
        logRow.addView(clean);
        TextView logHint = Ui.text(c, "默认关闭，排查问题时再打开", 11, Palette.TX, false);
        logHint.setAlpha(0.45f);
        logRow.addView(logHint, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 14, 0, 0, 0));
        c2.addView(logRow, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        TextView logPath = Ui.text(c, "日志位置：Android/data/" + c.getPackageName()
                + "/files/nisalog/log-<日期>.txt（14 天自动清理）",
                11, Palette.TX, false);
        logPath.setAlpha(0.4f);
        logPath.setLineSpacing(0, 1.5f);
        c2.addView(logPath, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

        refreshHealth();
        postDelayed(healthRefresh, 2000);

    }

    private static String logLabel(FlightLog fl) {
        return "飞行日志：" + (fl.isLogEnabled() ? "开" : "关");
    }

    /* ---------- 通用行 ---------- */

    private View rowToggle(Context c, final int which, String key, String desc) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, key, 14, Palette.TX, false));
        TextView d = Ui.text(c, desc, 11, Palette.TX, false);
        d.setAlpha(0.4f);
        texts.addView(d, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        switches[which] = toggle(c, false, new OnClickListener() {
            public void onClick(View v) {
                boolean on = !toggleOn(v);
                setToggleState(v, on);
                apply(which, on);
            }
        });
        r.addView(switches[which], Ui.lp(46, 26));

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    private void apply(int which, boolean on) {
        if (prefs == null) return;
        switch (which) {
            case 0:
                prefs.setNavDim(on);
                break;
            case 1:
                prefs.setNavInfoOn(on);
                if (listener != null) listener.onNavInfoChanged();
                break;
        }
        if (listener != null) {
            listener.toast("已保存");
        }
    }

    /* ---------- 昼夜主题三档 ---------- */

    private TextView[] themeChips;

    /** 与顶栏左上角主题按钮同源的三档切换。 */
    private View themeRow(final Context c) {
        LinearLayout col = Ui.col(c);
        col.setPadding(2, 11, 2, 11);
        col.addView(Ui.text(c, "昼夜主题", 14, Palette.TX, false));
        TextView desc = Ui.text(c, "自动（车灯 / 时段）· 白天晴空深蓝 · 夜晚静夜墨蓝",
                11, Palette.TX, false);
        desc.setAlpha(0.4f);
        col.addView(desc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));

        final int[] modes = {Prefs.THEME_AUTO, Prefs.THEME_DAY, Prefs.THEME_NIGHT};
        final String[] names = {"自动", "白天", "夜晚"};
        LinearLayout chips = Ui.row(c);
        themeChips = new TextView[modes.length];
        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i];
            TextView chip = Ui.text(c, names[i], 13, Palette.TX, true);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(16, 8, 16, 8);
            chip.setTag("theme" + mode);
            chip.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (prefs == null) return;
                    prefs.setThemeMode(mode);
                    refreshThemeChips();
                    if (listener != null) listener.onThemeModeChanged();
                }
            });
            themeChips[i] = chip;
            chips.addView(chip, Ui.lpm(90, LayoutParams.WRAP_CONTENT,
                    0, 0, i == 0 ? 8 : 10, 0, 0));
        }
        col.addView(chips, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        FrameLayout box = Ui.frame(c);
        box.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        refreshThemeChips();
        return box;
    }

    /** 按当前档位高亮三枚芯片。 */
    private void refreshThemeChips() {
        if (themeChips == null || prefs == null) return;
        int cur = prefs.getThemeMode();
        for (int i = 0; i < themeChips.length; i++) {
            boolean on = cur == i;
            themeChips[i].setTextColor(on ? Palette.ACC : Palette.TX);
            themeChips[i].setBackground(Ui.glass(13f,
                    on ? 0x3D4DA3FF : Palette.CHIP_BG,
                    on ? Palette.ACC : Palette.CHIP_BD));
        }
    }

    /* ---------- 权限引导（v1.0.20） ---------- */

    /** 权限设置与引导入口：点开与首次运行相同的权限向导。 */
    private View permissionRow(final Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenPermissionGuide();
            }
        });
        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, "权限设置与引导", 14, Palette.TX, false));
        permDesc = Ui.text(c, "", 11, Palette.TX, false);
        permDesc.setAlpha(0.4f);
        permDesc.setSingleLine(true);
        permDesc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(permDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = Ui.text(c, "去开启 ›", 13, Palette.TX, false);
        arrow.setAlpha(0.55f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** 权限行副标题（由 Activity 的 refresh 喂）：通知使用权 / 定位 / 默认桌面状态。 */
    public void refreshPermStatus() {
        if (permDesc == null) return;
        Context c = getContext();
        boolean notif = FnMusicBridge.isAuthorized(c);
        boolean loc = c.checkPermission(android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.os.Process.myPid(), android.os.Process.myUid())
                == PackageManager.PERMISSION_GRANTED;
        String s = "通知使用权 " + (notif ? "已开启" : "未开启")
                + " · 定位 " + (loc ? "已开启" : "未开启");
        if (!s.equals(permDesc.getText().toString())) permDesc.setText(s);
    }

    /* ---------- 天气 ---------- */

    private TextView weaDesc;
    private FrameLayout cityOverlay;

    /** 天气行：显示当前城市/数据状态，点开选城市。 */
    private View weatherRow(Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                showCityPicker();
            }
        });

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, "天气", 14, Palette.TX, false));
        weaDesc = Ui.text(c, "自动定位", 11, Palette.TX, false);
        weaDesc.setAlpha(0.4f);
        texts.addView(weaDesc, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** 天气行副标题（由 Activity 的 refresh 喂）。 */
    public void setWeatherState(String s) {
        if (weaDesc != null && s != null) weaDesc.setText(s);
    }

    /** 音乐控件连接状态（由 Activity 的 refresh 喂，仅设置页可见时调用）。 */
    public void refreshFnStatus() {
        if (fnStatus == null) return;
        String s = FnMusicBridge.status(getContext());
        if (!s.equals(fnStatus.getText().toString())) fnStatus.setText(s);
    }

    /** 城市选择浮层（内嵌 View，车机上 PopupWindow / Dialog 会渲染成黑块）。 */
    private void showCityPicker() {
        if (cityOverlay != null) {
            cityOverlay.setVisibility(VISIBLE);
            return;
        }
        final Context c = getContext();
        FrameLayout scrim = Ui.frame(c);
        scrim.setBackgroundColor(0xE6080B12);
        scrim.setPadding(30, 30, 30, 30 + DOCK_SPACE);
        scrim.setClickable(true);

        LinearLayout col = Ui.col(c);
        scrim.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "天气城市", 20, Palette.TX, true));
        TextView hint = Ui.text(c, "高德天气 · 不用 key · 默认自动定位（GPS / 网络）",
                11, Palette.TX, false);
        hint.setAlpha(0.45f);
        head.addView(hint, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        head.addView(Ui.spacer(c));

        TextView refresh = Ui.text(c, "立即刷新", 14, Palette.TX, true);
        refresh.setBackground(Ui.glass(13f, 0x3D4DA3FF, Palette.ACC));
        refresh.setPadding(20, 10, 20, 10);
        refresh.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onWeatherRefresh();
            }
        });
        head.addView(refresh);

        TextView close = Ui.text(c, "关闭", 14, Palette.TX, false);
        close.setBackground(Ui.glass(12f, 0x0FFFFFFF, 0x28FFFFFF));
        close.setPadding(18, 10, 18, 10);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                cityOverlay.setVisibility(GONE);
            }
        });
        head.addView(close, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 12, 0, 0, 0));
        col.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout grid = Ui.col(c);
        sv.addView(grid, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        col.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        /* 自动定位 + 城市（6 列，够大点） */
        java.util.ArrayList<String[]> items = new java.util.ArrayList<String[]>();
        items.add(new String[]{"自动定位", "0"});
        for (String[] city : WeatherCities.LIST) items.add(city);

        final int cols = 6;
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < cols; j++) {
                int idx = i + j;
                if (idx < items.size()) {
                    row.addView(cityChip(c, items.get(idx)),
                            Ui.lpm(0, 40, 1f, j == 0 ? 0 : 8, 0, 0, 0));
                } else {
                    row.addView(Ui.spacer(c), Ui.lpm(0, 1, 1f, j == 0 ? 0 : 8, 0, 0, 0));
                }
            }
            grid.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, 40, 0, 0, i == 0 ? 0 : 8, 0, 0));
        }

        addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        cityOverlay = scrim;
        refreshCityChips();
    }

    /* ---------- 关于 ---------- */

    private String appVersionName() {
        try {
            PackageInfo pi = getContext().getPackageManager()
                    .getPackageInfo(getContext().getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private int appVersionCode() {
        try {
            PackageInfo pi = getContext().getPackageManager()
                    .getPackageInfo(getContext().getPackageName(), 0);
            return pi.versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    private View cityChip(final Context c, final String[] item) {
        final TextView t = Ui.text(c, item[0], 14, Palette.TX, false);
        t.setGravity(Gravity.CENTER);
        t.setTag(item);
        t.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                int adcode = 0;
                try {
                    adcode = Integer.parseInt(item[1]);
                } catch (Throwable ignored) {
                }
                if (listener != null) {
                    listener.onWeatherCity(adcode, adcode == 0 ? "" : item[0]);
                }
                refreshCityChips();
            }
        });
        return t;
    }

    private void refreshCityChips() {
        if (cityOverlay == null || prefs == null) return;
        int cur = prefs.getWeatherManualAdcode();
        ViewGroup grid = (ViewGroup) ((ViewGroup) cityOverlay.getChildAt(0)).getChildAt(1);
        retintCityChips(grid, cur);
    }

    private void retintCityChips(View v, int cur) {
        if (v instanceof TextView && v.getTag() instanceof String[]) {
            String[] item = (String[]) v.getTag();
            int adcode = 0;
            try {
                adcode = Integer.parseInt(item[1]);
            } catch (Throwable ignored) {
            }
            boolean on = adcode == cur;
            ((TextView) v).setTextColor(on ? Palette.ACC : Palette.TX);
            v.setBackground(Ui.glass(13f, on ? 0x3D4DA3FF : Palette.CHIP_BG,
                    on ? Palette.ACC : Palette.CHIP_BD));
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) retintCityChips(g.getChildAt(i), cur);
        }
    }

    /* ---------------- v2.1.5：系统自检 ---------------- */

    /** 一行「名称 …… 状态」，返回右侧状态 TextView 供刷新。 */
    private TextView healthRow(Context c, LinearLayout parent, String key) {
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = Ui.text(c, key, 13, Palette.TX, false);
        k.setAlpha(0.85f);
        TextView v = Ui.text(c, "--", 13, Palette.TX2, true);
        row.addView(k, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 0, 0, 12, 0));
        row.addView(v);
        parent.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 9, 0, 0));
        return v;
    }

    private static void setHealth(TextView v, String text, int color) {
        if (v == null) return;
        if (!text.equals(v.getText().toString())) v.setText(text);
        v.setTextColor(color);
    }

    private static boolean pkgInstalled(Context c, String pkg) {
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 现场探一次并刷新全部行。不缓存结果——点开看到的必须是此刻的状态。 */
    private void refreshHealth() {
        Context c = getContext();
        if (c == null) return;
        DataHub hub = DataHub.get(c);

        /* 高德：装没装 + 最近一帧导航数据多久以前 */
        if (!pkgInstalled(c, "com.autonavi.amapauto")) {
            setHealth(healthAmap, "未安装", Palette.RED);
        } else {
            long age = hub.guide.updatedMs == 0 ? -1
                    : (SystemClock.elapsedRealtime() - hub.guide.updatedMs) / 1000;
            if (age < 0) {
                setHealth(healthAmap, "已安装 · 暂无数据", Palette.TX2);
            } else if (age < 60) {
                setHealth(healthAmap, "已安装 · " + age + " 秒前", Palette.GRN);
            } else {
                setHealth(healthAmap, "已安装 · " + (age / 60) + " 分钟前", Palette.AMB);
            }
        }

        /* 天气：城市 + 温度 + 数据年龄 */
        DataHub.Weather w = hub.weather;
        if (w.usable()) {
            long min = w.fetchedAtMs > 0
                    ? (System.currentTimeMillis() - w.fetchedAtMs) / 60000 : -1;
            String s = (w.city == null || w.city.length() == 0 ? "" : w.city + " ")
                    + w.temp + "°";
            if (min >= 0) s += " · " + min + " 分钟前";
            setHealth(healthWeather, s, min > 30 ? Palette.AMB : Palette.GRN);
        } else {
            setHealth(healthWeather, "不可用", Palette.AMB);
        }

        /* 网络 / 定位 / 日志 */
        DataHub.Conn conn = hub.conn;
        String net = conn.wifi ? "WiFi" : conn.hotspot ? "热点" : "无网络";
        if (conn.bluetooth) net += " · 蓝牙开";
        setHealth(healthNet, net, (conn.wifi || conn.hotspot) ? Palette.GRN : Palette.AMB);

        boolean pos = hub.carPos.valid();
        setHealth(healthGps, pos ? "已定位（高德）" : "无定位",
                pos ? Palette.GRN : Palette.TX2);

        boolean logOn = FlightLog.get(c.getApplicationContext()).isLogEnabled();
        setHealth(healthLog, logOn ? "已开启" : "已关闭",
                logOn ? Palette.GRN : Palette.TX2);
    }

    /** 飞牛音乐播放控件（单一方案）：显示官方 App 与通知读取授权状态。 */
    private View fnMusicRow(final Context c) {
        LinearLayout r = Ui.row(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(2, 11, 2, 11);
        r.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (FnMusicBridge.installedPackage(c) == null) {
                    if (listener != null) listener.toast("未检测到"
                            + FnMusicBridge.sourceShort(c) + "，请先安装官方版");
                    return;
                }
                FnMusicBridge.openNotificationSettings(c);
            }
        });
        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, FnMusicBridge.sourceName(c) + " · 通知读取授权", 14, Palette.TX, false));
        TextView d = Ui.text(c, FnMusicBridge.status(c), 11, Palette.TX, false);
        d.setAlpha(0.4f);
        texts.addView(d, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));
        fnStatus = d;
        r.addView(texts, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = Ui.text(c, "›", 18, Palette.TX, false);
        arrow.setAlpha(0.35f);
        r.addView(arrow);

        FrameLayout box = Ui.frame(c);
        box.addView(r, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** v1.0.36：五档音源切换入口（主页 / 极简播放控件右上角亦可切换）。 */
    private View musicControlRow(final Context c) {
        LinearLayout col = Ui.col(c);
        col.setPadding(2, 16, 2, 16);
        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "当前音源", 14, Palette.TX, true));
        TextView hint = Ui.text(c, "五档切换 · 播放控件右上角同步", 11, Palette.TX, false);
        hint.setAlpha(0.4f);
        head.addView(hint, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 10, 0, 0, 0));
        col.addView(head);

        musicSrcLabel = Ui.text(c, FnMusicBridge.sourceName(getContext()), 17, Palette.ACC, true);
        col.addView(musicSrcLabel, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 12, 0, 4));
        musicSrcStatus = Ui.text(c, FnMusicBridge.status(getContext()), 11, Palette.TX, false);
        musicSrcStatus.setAlpha(0.55f);
        col.addView(musicSrcStatus, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 12));

        TextView pick = Ui.text(c, "切换音源 ▾", 14, Palette.ACC, true);
        pick.setGravity(Gravity.CENTER);
        pick.setBackground(Ui.chip());
        pick.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                MusicSourcePicker.show(c,
                        FnMusicBridge.currentSource(c),
                        new MusicSourcePicker.Listener() {
                            public void onSelect(int mode) {
                                DataHub.get(c).selectMusicSource(mode);
                                refreshMusicSource();
                                if (listener != null) {
                                    listener.toast("已切换为" + FnMusicBridge.sourceName(c));
                                }
                            }
                        });
            }
        });
        col.addView(pick, Ui.lp(LayoutParams.MATCH_PARENT, 48));

        FrameLayout box = Ui.frame(c);
        box.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** v1.0.39：音乐账号登录（与官方 App 三项对齐：FN ID / 音乐账号 / 密码）。 */
    private View fnDirectRow(final Context c) {
        final FnDirectConfig cfg = new FnDirectConfig(c);
        LinearLayout col = Ui.col(c);
        col.setPadding(2, 16, 2, 16);
        col.addView(Ui.text(c, "音乐账号（FN Connect）", 15, Palette.TX, true));
        TextView sub = Ui.text(c, "与飞牛音乐 App 一致：FN ID · 音乐账号 · 密码", 11, Palette.TX, false);
        sub.setAlpha(0.45f);
        col.addView(sub, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 12));

        String initial = cfg.mode() == FnDirectConfig.MODE_FNID
                ? cfg.fnId() : cfg.base();
        final EditText endpoint = directInput(c, initial,
                "FN ID 或 NAS 地址", false);
        final EditText user = directInput(c, cfg.user(), "音乐账号", false);
        final EditText pwd = directInput(c, "", cfg.hasSavedPassword()
                ? "密码（已保存，留空沿用）" : "密码", true);
        col.addView(endpoint, Ui.lpm(LayoutParams.MATCH_PARENT, 50, 0, 0, 0, 0, 12));
        col.addView(user, Ui.lpm(LayoutParams.MATCH_PARENT, 50, 0, 0, 0, 0, 12));
        col.addView(pwd, Ui.lpm(LayoutParams.MATCH_PARENT, 50, 0, 0, 0, 0, 4));

        final TextView pwdHint = Ui.text(c, "", 11, Palette.TX, false);
        pwdHint.setAlpha(0.45f);
        pwdHint.setText(cfg.hasSavedPassword()
                ? "密码已保存（仅摘要，明文不落盘）· 留空沿用，开机自动登录播放"
                : "登录成功后保存密码摘要，下次开机自动连接并直接播放");
        col.addView(pwdHint, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 4));

        final CheckBox remember = new CheckBox(c);
        remember.setText("保存密码并自动连接播放");
        remember.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 13);
        remember.setTextColor(Palette.TX);
        remember.setChecked(cfg.rememberPassword());
        col.addView(remember, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 0));

        final LinearLayout adv = Ui.col(c);
        final EditText access = directInput(c, cfg.accessCode(),
                "访问码（仅 FN Connect 开启访问码时填）", false);
        adv.addView(access, Ui.lpm(LayoutParams.MATCH_PARENT, 48, 0, 0, 10, 0, 0));
        adv.setVisibility(GONE);

        final TextView more = Ui.text(c, "高级选项（访问码）▾", 12, Palette.TX, false);
        more.setAlpha(0.6f);
        col.addView(more, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 12, 0, 0));
        more.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                boolean open = adv.getVisibility() != VISIBLE;
                adv.setVisibility(open ? VISIBLE : GONE);
                more.setText(open ? "收起高级选项 ▴" : "高级选项（访问码）▾");
            }
        });
        col.addView(adv, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 0));

        TextView save = Ui.text(c, "登录并保存", 15, Palette.ACC, true);
        save.setGravity(Gravity.CENTER);
        save.setBackground(Ui.chip());
        col.addView(save, Ui.lpm(LayoutParams.MATCH_PARENT, 48, 0, 0, 12, 0, 0));

        TextView note = Ui.text(c,
                "自动探测可用线路（强制 HTTPS 安全连接），登录后播放服务端「漫游」随机列表并同步歌词。"
                + "明文密码不落盘、不写日志。",
                11, Palette.TX, false);
        note.setAlpha(0.5f);
        note.setLineSpacing(0, 1.4f);
        col.addView(note, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        /* v1.0.39：车机 ROM 可能未启用输入法，给一键入口避免输入框不可用却无解。 */
        TextView imeHelp = Ui.text(c, "无法输入？开启系统输入法 ›", 11, Palette.ACC, false);
        imeHelp.setAlpha(0.75f);
        col.addView(imeHelp, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        imeHelp.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                try {
                    c.startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
                } catch (Throwable t) {
                    if (listener != null) listener.toast("无法打开系统输入法设置");
                }
            }
        });

        save.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                final String ep = endpoint.getText().toString().trim();
                final String u = user.getText().toString().trim();
                final String p = pwd.getText().toString();
                final String acc = access.getText().toString().trim();
                final boolean keep = remember.isChecked();
                save.setEnabled(false);
                new Thread(new Runnable() {
                    public void run() {
                        final String result = FnDirectClient.testConnection(
                                c, ep, u, p, acc);
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            public void run() {
                                save.setEnabled(true);
                                if (result.startsWith("连接成功")) {
                                    if (FnDirectClient.isFnIdInput(ep)) {
                                        cfg.setMode(FnDirectConfig.MODE_FNID);
                                        cfg.setFnId(ep);
                                    } else {
                                        cfg.setMode(FnDirectConfig.MODE_MANUAL);
                                        cfg.setBase(ep);
                                        cfg.setRelay(false);
                                    }
                                    cfg.setAccessCode(acc);
                                    cfg.setRememberPassword(keep);
                                    cfg.setUser(u);
                                    if (keep && p.length() > 0) cfg.setPassword(p);
                                    pwd.setText("");
                                    pwd.setHint(keep && cfg.hasSavedPassword()
                                            ? "密码（已保存，留空沿用）" : "密码");
                                    pwdHint.setText(keep && cfg.hasSavedPassword()
                                            ? "密码已保存（仅摘要，明文不落盘）· 留空沿用，开机自动登录播放"
                                            : "未保存密码 · 下次启动需重新登录");
                                    refreshMusicSource();
                                    /* 登录即切到「直连飞牛」并立刻启动漫游播放，无需再来回切换。 */
                                    DataHub.get(c).selectMusicSource(Prefs.MUSIC_SRC_DIRECT);
                                }
                                if (listener != null) listener.toast(result);
                            }
                        });
                    }
                }).start();
            }
        });

        FrameLayout box = Ui.frame(c);
        box.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /**
     * v1.0.39：登录表单输入框。车机 8.1 上点击 EditText 不一定自动弹出软键盘，
     * 这里显式申请焦点并调用 IME；若系统未启用输入法则给出明确引导。
     */
    private static EditText directInput(Context c, String value, String hint, boolean password) {
        final EditText e = new EditText(c);
        e.setText(value == null ? "" : value);
        e.setHint(hint);
        e.setHintTextColor(0x66FFFFFF);
        e.setTextColor(Palette.TX);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 14);
        e.setSingleLine(true);
        e.setFocusable(true);
        e.setFocusableInTouchMode(true);
        e.setClickable(true);
        e.setPadding(16, 8, 16, 8);
        e.setInputType(password
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT);
        e.setBackground(Ui.glass(12f, 0x18FFFFFF, 0x22FFFFFF));
        e.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_UP) showIme(e);
                return false;
            }
        });
        e.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean focused) {
                if (focused) showIme(e);
            }
        });
        return e;
    }

    private static final long IME_HINT_INTERVAL = 8000L;
    private static long lastImeHintAt;

    /** 显式唤起软键盘；系统没有可用输入法时提示用户先去启用。 */
    private static void showIme(final EditText e) {
        final Context c = e.getContext();
        final InputMethodManager imm = (InputMethodManager) c
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) return;
        java.util.List<InputMethodInfo> imes = imm.getEnabledInputMethodList();
        if (imes == null || imes.isEmpty()) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastImeHintAt > IME_HINT_INTERVAL) {
                lastImeHintAt = now;
                Toast.makeText(c, "系统未启用输入法，请点表单下方「开启系统输入法」",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        e.requestFocus();
        imm.showSoftInput(e, InputMethodManager.SHOW_FORCED);
        /* 车机首次获焦常和窗口聚焦竞争，延迟补一次，确保键盘稳定弹出。 */
        e.postDelayed(new Runnable() {
            public void run() {
                if (e.isFocused()) imm.showSoftInput(e, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 150);
    }

    private void refreshMusicSource() {
        if (musicSrcLabel != null) {
            musicSrcLabel.setText(FnMusicBridge.sourceName(getContext()));
        }
        if (musicSrcStatus != null) {
            musicSrcStatus.setText(FnMusicBridge.status(getContext()));
        }
    }

    /** 主页 1 行 2 列自定义快捷方式：点槽位直接进应用选择器（长按卡片亦可）。 */
    private View shortcutRow(final Context c) {
        LinearLayout col = Ui.col(c);
        col.setPadding(2, 11, 2, 11);
        col.addView(Ui.text(c, "主页快捷方式（" + Prefs.HOME_SHORTCUT_COUNT + " 个）",
                14, Palette.TX, false));
        TextView d = Ui.text(c, "1 行 4 列小图标 · 仅主页显示 · 点击选择应用 · 长按卡片亦可更换",
                11, Palette.TX, false);
        d.setAlpha(0.4f);
        col.addView(d, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 2, 0, 0));

        for (int row = 0; row < 1; row++) {
            LinearLayout chips = Ui.row(c);
            for (int colI = 0; colI < Prefs.HOME_SHORTCUT_COUNT; colI++) {
                final int slot = row * Prefs.HOME_SHORTCUT_COUNT + colI;
                TextView chip = Ui.text(c, "第 " + (slot + 1) + " 格 ›", 12, Palette.TX, true);
                chip.setBackground(Ui.chip());
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(8, 8, 8, 8);
                chip.setOnClickListener(new OnClickListener() {
                    public void onClick(View v) {
                        if (listener != null) listener.onPickShortcut(slot);
                    }
                });
                chips.addView(chip, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f,
                        0, 0, colI == 0 ? 0 : 6, 0));
            }
            col.addView(chips, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, row == 0 ? 8 : 6, 0, 0, 0));
        }

        FrameLayout box = Ui.frame(c);
        box.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        View line = new View(c);
        line.setBackgroundColor(0x12FFFFFF);
        box.addView(line, Ui.flpm(LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM, 0, 0, 0, 0));
        return box;
    }

    /** 离开页面时收起城市选择浮层。 */
    public void dismissOverlays() {
        if (cityOverlay != null) cityOverlay.setVisibility(GONE);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void bind(Prefs p) {
        prefs = p;
        setToggleState(switches[0], p.getNavDim());
        setToggleState(switches[1], p.getNavInfoOn());
        refreshThemeChips();
        refreshCityChips();
        refreshMusicSource();
    }
}
