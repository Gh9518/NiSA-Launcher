package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 卡片主页右上「时间 + 天气」卡（v1.0.11：与信息页右上卡完全一致的四行居中版式）。
 *
 * <p>版式（v1.0.23：快捷卡缩为 1 行 3 列后，卡片占满左列余高 392×522；
 * 时间块与天气块各占一半权重居中，字号按 522 高再放大一档）：
 * <ul>
 *   <li>第一行：大号时间（100 号，居中）；</li>
 *   <li>第二行：日期 星期 · 城市（28 号，居中）；</li>
 *   <li>第三行：天气图标（72）+ 温度（68 号）+ 天气现象（28 号，居中）；</li>
 *   <li>第四行：温度区间 · 风向风力 · 更新时间（17 号，居中）；</li>
 *   <li>底部：搜索 / 回家 / 公司三个 chip（v1.0.31 放大为 56 高、20 号字 / 24 号图标，
 *       与 100 号时钟 / 68 号温度更协调，仍与下方快捷格同列等宽）。</li>
 * </ul>
 *
 * <p>主信息（时间、日期、天气）字号全面加大并居中，次要信息（风速、更新）退到第四行，
 * 让两页视觉统一、层次分明；没有可用天气数据时保留时间/日期，
 * 第四行退化为可点的重试提示，不留 `--°` 占位。
 */
public class TravelCard extends FrameLayout {

    public interface Listener {
        void onSearch();
        void onHome();
        void onCompany();
        void onWeatherRefresh();
    }

    private final LinearLayout weatherBox;
    private final LinearLayout headWeather;
    private final IconView weatherIcon;
    private final TextView temp;
    private final TextView cond;
    private final TextView detail;
    private final TextView timeText;
    private final TextView dateText;

    private String dateOnly = "";
    private String week = "";
    private String city = "";

    private Listener listener;

    public TravelCard(Context c) {
        super(c);
        setBackground(Ui.cardTagged(this));
        setPadding(14, 14, 14, 14);

        LinearLayout col = Ui.col(c);
        addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        /* v1.0.21：天气卡占左列 2/3 高 —— 时间块与天气块各占一半权重、各自垂直居中，
         * 底部 chips 贴底，避免卡片加高后内容全挤在上半部。 */
        LinearLayout timeBlk = Ui.col(c);
        timeBlk.setGravity(Gravity.CENTER);

        /* 第一行：大号时间（居中，v1.0.23 按 392×522 卡片放大到 100） */
        timeText = Ui.text(c, "--:--", 100, Palette.TX, true);
        timeText.setIncludeFontPadding(false);
        timeText.setGravity(Gravity.CENTER);
        timeBlk.addView(timeText, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        /* 第二行：日期 星期 · 城市（居中） */
        dateText = Ui.text(c, "", 28, Palette.TX, false);
        dateText.setAlpha(0.82f);
        dateText.setGravity(Gravity.CENTER);
        dateText.setSingleLine(true);
        dateText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        timeBlk.addView(dateText, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        col.addView(timeBlk, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout wxBlk = Ui.col(c);
        wxBlk.setGravity(Gravity.CENTER);

        /* 第三行：天气图标 + 温度 + 现象（居中） */
        weatherBox = Ui.row(c);
        weatherBox.setGravity(Gravity.CENTER);

        headWeather = Ui.row(c);
        headWeather.setGravity(Gravity.CENTER_VERTICAL);
        weatherIcon = Ui.icon(c, IconPaths.W_CLOUD, 72, Palette.TX);
        headWeather.addView(weatherIcon, Ui.lp(72, 72));
        temp = Ui.text(c, "", 68, Palette.TX, true);
        temp.setIncludeFontPadding(false);
        headWeather.addView(temp, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 10, 0, 0, 0));
        weatherBox.addView(headWeather);

        cond = Ui.text(c, "", 28, Palette.TX, true);
        weatherBox.addView(cond, Ui.lpm(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, 0, 10, 0, 0, 0));

        wxBlk.addView(weatherBox, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 10, 0, 0));

        /* 第四行：温度区间 · 风向风力 · 更新时间（次要信息，居中） */
        detail = Ui.text(c, "", 17, Palette.TX, false);
        detail.setAlpha(0.55f);
        detail.setGravity(Gravity.CENTER);
        detail.setSingleLine(true);
        detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        wxBlk.addView(detail, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 3, 0, 0));
        col.addView(wxBlk, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));

        /* 没有天气时的提示：复用第四行，整行可点立即重取。 */
        detail.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onWeatherRefresh();
            }
        });

        /* 三个导航快捷（回家/公司与 Dock 重复，但用户明确要求保留）。
         * v1.0.31：40→56 高、16→20 号字、18→24 号图标，
         * 与天气卡 100 号时钟 / 68 号温度的视觉份量更和谐；
         * 间距 14 与左右内边距 14 不变，仍与下方快捷卡三格严格同列等宽。 */
        LinearLayout chips = Ui.row(c);
        chips.addView(chip(c, IconPaths.SEARCH, "搜索", new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onSearch();
            }
        }), Ui.lp(0, 56, 1f));
        chips.addView(chip(c, IconPaths.HOUSE, "回家", new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onHome();
            }
        }), Ui.lpm(0, 56, 1f, 14, 0, 0, 0));
        chips.addView(chip(c, IconPaths.CASE, "公司", new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onCompany();
            }
        }), Ui.lpm(0, 56, 1f, 14, 0, 0, 0));
        col.addView(chips, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 12, 0, 0));
    }

    private View chip(Context c, String icon, String label, OnClickListener l) {
        LinearLayout box = Ui.row(c);
        box.setGravity(Gravity.CENTER);
        /* v1.0.32：56 高配 20 圆角 + 抗锯齿，圆角更饱满平滑（底色描边与 Palette.chip 一致）。 */
        box.setBackground(Ui.glass(20f, Palette.CHIP_BG, Palette.CHIP_BD));
        box.setOnClickListener(l);
        box.addView(Ui.icon(c, icon, 24, Palette.TX));
        TextView t = Ui.text(c, label, 20, Palette.TX, true);
        box.addView(t, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 8, 0, 0, 0));
        return box;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 顶栏同源的时钟：时间 + 日期 + 星期（与城市拼成第二行）。 */
    public void setClock(String hhmm, String dateOnly, String week) {
        if (hhmm != null && !hhmm.equals(timeText.getText().toString())) timeText.setText(hhmm);
        this.dateOnly = dateOnly == null ? "" : dateOnly;
        this.week = week == null ? "" : week;
        refreshDateCity();
    }

    private void refreshDateCity() {
        StringBuilder sb = new StringBuilder();
        if (dateOnly.length() > 0) sb.append(dateOnly);
        if (week.length() > 0) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(week);
        }
        if (city.length() > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(city);
        }
        String s = sb.toString();
        if (!s.equals(dateText.getText().toString())) dateText.setText(s);
    }

    /* ================= 天气 ================= */

    /** 按 DataHub 快照刷新；没有可用数据时退化成提示。 */
    public void update(DataHub hub) {
        DataHub.Weather w = hub.weather;
        if (w.usable()) {
            city = w.city == null ? "" : w.city;
            refreshDateCity();
            headWeather.setVisibility(VISIBLE);
            weatherIcon.setPath(io.github.ybshayu.ns.ui.IconPaths.weather(w.code),
                    IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
            weatherIcon.setColor(Palette.TX);

            String t = w.temp + "°";
            if (!t.equals(temp.getText().toString())) temp.setText(t);
            cond.setText(w.text == null ? "" : w.text);
            cond.setVisibility(VISIBLE);

            StringBuilder sb = new StringBuilder();
            if (w.tempMin != Integer.MIN_VALUE && w.tempMax != Integer.MIN_VALUE) {
                sb.append(w.tempMin).append('~').append(w.tempMax).append('°');
            }
            if (w.windDir != null && w.windDir.length() > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(w.windDir);
                if (w.windPower != null && w.windPower.length() > 0) {
                    sb.append(' ').append(w.windPower).append("级");
                }
            }
            String upd = updateTime(w.reportTime);
            if (upd.length() > 0) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(upd);
            }
            detail.setGravity(Gravity.CENTER);
            detail.setAlpha(0.55f);
            detail.setText(sb);
            return;
        }

        /* 没有可用数据：保留时间/日期，第四行换成可点重试提示，不留 --° 占位 */
        city = "";
        refreshDateCity();
        headWeather.setVisibility(GONE);
        cond.setVisibility(GONE);
        detail.setGravity(Gravity.CENTER);
        detail.setAlpha(0.55f);
        detail.setText(w.loading ? "天气获取中…" : "暂无天气 · 点此重试");
    }

    /** "2026-10-14 19:20:00" → "19:20 更新"。 */
    private static String updateTime(String reportTime) {
        if (reportTime == null || reportTime.length() < 16) return "";
        return reportTime.substring(11, 16) + " 更新";
    }
}
