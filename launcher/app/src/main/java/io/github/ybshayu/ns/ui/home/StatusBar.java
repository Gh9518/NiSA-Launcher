package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.diag.FlightLog;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

import java.util.ArrayList;

/**
 * 顶栏（浮在壁纸上的透明细条，全页面常驻）。
 *
 * <p>v2.2.0 改版：
 * <ul>
 *   <li>删掉 P R N D 档位、顶栏车速、原车品牌文字</li>
 *   <li>左 = 5 个图标 + 分隔线 + 定位城市：首页 / 应用 / 壁纸 / 设置（原底部 Dock 的入口搬来）
 *       + 昼夜指示图标（自动切换，仅显示当前昼/夜状态）</li>
 *   <li>中 = 时间 + 日期星期</li>
 *   <li>右 = 状态胶囊 + WiFi / 热点 / 蓝牙 合并成一个胶囊</li>
 *   <li>挂到 Activity 的 stage 层，三个主页 + 五个内页都常驻</li>
 * </ul>
 */
public class StatusBar extends FrameLayout {

    public interface Listener {
        /** 顶栏 3 个页面入口（原 DockBar 的回调）。 */
        void onHome();
        void onApps();
        void onSettings();
        /** 左上角主题按钮 = 打开自动 / 白天 / 夜晚三档菜单。 */
        void onToggleDayNight();
        /** WiFi / 热点 / 蓝牙 开关。 */
        void onToggle(int which, boolean on);
    }

    public static final int TOGGLE_WIFI = 0;
    public static final int TOGGLE_HOTSPOT = 1;
    public static final int TOGGLE_BLUETOOTH = 2;
    private static final String[] TOGGLE_NAMES = {"WiFi", "热点", "蓝牙"};
    private static final String[] TOGGLE_ICONS =
            {IconPaths.WIFI, IconPaths.HOTSPOT, IconPaths.BT};

    /** 太阳（IconPaths 里只有 MOON，这里补一个同样 24×24 描边路径）。 */
    private static final String SUN =
            "M12 7.2a4.8 4.8 0 1 0 0 9.6 4.8 4.8 0 0 0 0-9.6Z"
            + "M12 2v2.2M12 19.8V22M22 12h-2.2M4.2 12H2"
            + "M19.1 4.9l-1.6 1.6M6.5 17.5l-1.6 1.6M19.1 19.1l-1.6-1.6M6.5 6.5 4.9 4.9";
    private static final String PIN =
            "M12 21s7-6.2 7-11a7 7 0 1 0-14 0c0 4.8 7 11 7 11Z";

    private static final int WRAP = LayoutParams.WRAP_CONTENT;

    private final TextView location;
    private final TextView clock;
    private final TextView date;
    private final LinearLayout capsule;
    private final TextView capsuleText;
    private final Toggle[] toggles = new Toggle[3];
    private final IconView dayNightIcon;
    private final TextView themeModeLabel;
    private final IconView[] navIcons = new IconView[3];
    private final IconView pinIcon;

    private final ArrayList<TextView> textViews = new ArrayList<TextView>();
    private final ArrayList<IconView> icons = new ArrayList<IconView>();
    private final ArrayList<View> separators = new ArrayList<View>();
    private final LinearLayout togglesPill;

    private Listener listener;
    private boolean night;
    private int themeMode = io.github.ybshayu.ns.data.Prefs.THEME_AUTO;
    private int activePage = -99;

    public StatusBar(Context c) {
        super(c);
        setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, 60));
        /* v2.7.21：左内边距 38→32，用于补偿图标热区从 40 放大到 52 后首个图标的视觉位移。
         * 净效果：**图标视觉中心一个像素都不动**，只是点击热区变大了。 */
        setPadding(32, 0, 32, 0);

        /* ---- 左：5 个图标 + 分隔线 + 定位 ----
         * v2.2.2：图标尺寸与间距按界面基准比例设置
         * （内容宽 1842px 里图标 30~34px、中心距 81px、首图标距左边界 68px）。
         * v2.4.8：① 房子/四格/齿轮改为**实心**，1.7 线条在同尺寸下白色像素只有一半，
         * 所以看着"小"；② 左留白 44→46、图标间距 14→17
         * （中心距 54 设计 = 81 实屏）。 */
        LinearLayout left = Ui.row(c);
        left.setGravity(Gravity.CENTER_VERTICAL);

        final String[] paths = {IconPaths.HOUSE_FILL, IconPaths.GRID_FILL,
                IconPaths.GEAR_FILL};
        final boolean[] filled = {true, true, true};
        final int[] sizes = {26, 26, 26};
        final String[] titles = {"首页", "应用", "设置"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            final int sz = sizes[i];
            FrameLayout box = Ui.frame(c);
            IconView iv = filled[i]
                    ? Ui.iconFill(c, paths[i], sz, Palette.TX)
                    : Ui.icon(c, paths[i], sz, Palette.TX);
            iv.setAlpha(0.95f);
            box.addView(iv, Ui.flGravity(sz, sz, Gravity.CENTER));
            box.setContentDescription(titles[i]);
            box.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (listener == null) return;
                    /* v2.7.21：点一下就记一条。用户报"要点好几次才跳"，这条日志是唯一能分辨
                     * 「没点中（无记录）」和「点中了但没响应（有记录却没跳）」的证据。 */
                    logTouch(titles[idx]);
                    switch (idx) {
                        case 0: listener.onHome(); break;
                        case 1: listener.onApps(); break;
                        case 2: listener.onSettings(); break;
                    }
                }
            });
            addPressFeedback(box);
            navIcons[i] = iv;
            icons.add(iv);
            /* v2.7.21：热区 40×40 → 52×52，图标间距 18 → 6。
             * 中心距仍是 58 设计（52+6 = 40+18），所以**图标位置不变**；
             * 死区从 18 设计（≈27 实屏 px）降到 6 —— 原来点在两个图标中间完全没反应，
             * 这就是"要点好几次才跳"的主因。 */
            left.addView(box, Ui.lpm(52, 52, 0, i == 0 ? 0 : 6, 0, 0, 0));
        }

        left.addView(separator(c), Ui.lpm(1, 22, 0, 16, 0, 16, 0));

        /* 第 4 个：主题按钮。显示当前档位（自动 / 白天 / 夜晚）与太阳/月亮图标，点击开三档菜单。 */
        FrameLayout dnBox = Ui.frame(c);
        dayNightIcon = Ui.icon(c, SUN, 24, 0xFFFFD479);
        dnBox.addView(dayNightIcon, Ui.flGravity(24, 24, Gravity.CENTER));
        dnBox.setContentDescription("切换昼夜主题");
        dnBox.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                logTouch("切换昼夜主题");
                if (listener != null) listener.onToggleDayNight();
            }
        });
        addPressFeedback(dnBox);
        left.addView(dnBox, Ui.lpm(46, 52, 0, 0, 0, 0, 0));
        themeModeLabel = Ui.text(c, "自动", 12, Palette.TX, true);
        themeModeLabel.setAlpha(0.82f);
        textViews.add(themeModeLabel);
        left.addView(themeModeLabel, Ui.lpm(42, LayoutParams.WRAP_CONTENT,
                0, 2, 0, 0, 0));

        left.addView(separator(c), Ui.lpm(1, 22, 0, 16, 0, 16, 0));

        pinIcon = Ui.icon(c, PIN, 16, Palette.TX);
        pinIcon.setAlpha(0.9f);
        icons.add(pinIcon);
        left.addView(pinIcon, Ui.lpm(16, 16, 0, 0, 0, 8, 0));

        location = addText(c, left, "", 17, false);
        location.setAlpha(0.95f);
        location.setSingleLine(true);
        location.setEllipsize(android.text.TextUtils.TruncateAt.END);
        location.setMaxWidth(180);
        location.setVisibility(GONE);

        addView(left, Ui.flGravity(WRAP, WRAP, Gravity.START | Gravity.CENTER_VERTICAL));

        /* ---- 中：时间 + 日期星期 ---- */
        LinearLayout mid = Ui.row(c);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        clock = addText(c, mid, "--:--", 29, true);
        date = addText(c, mid, "", 19, false);
        date.setAlpha(0.9f);
        ((LinearLayout.LayoutParams) date.getLayoutParams()).leftMargin = 12;
        addView(mid, Ui.flGravity(WRAP, WRAP, Gravity.CENTER));

        /* ---- 右：状态胶囊 + 合并后的开关胶囊 ---- */
        LinearLayout right = Ui.row(c);
        right.setGravity(Gravity.CENTER_VERTICAL);

        capsule = Ui.row(c);
        capsule.setGravity(Gravity.CENTER_VERTICAL);
        capsule.setBackground(Ui.glass(999f, 0x33FFFFFF, 0));
        capsule.setPadding(12, 5, 14, 5);
        capsule.setVisibility(GONE);
        View dot = new View(c);
        dot.setBackground(Ui.oval(Palette.GRN, 0));
        capsule.addView(dot, Ui.lp(7, 7));
        capsuleText = addText(c, capsule, "导航中", 13, true);
        ((LinearLayout.LayoutParams) capsuleText.getLayoutParams()).leftMargin = 7;
        right.addView(capsule, Ui.lpm(WRAP, WRAP, 0, 0, 0, 10, 0));

        /* v2.2.0：三个独立小胶囊 → 一个胶囊，内部 3 项带状态点。 */
        togglesPill = Ui.row(c);
        togglesPill.setGravity(Gravity.CENTER_VERTICAL);
        togglesPill.setBackground(Ui.glass(999f, 0x1AFFFFFF, 0x3DFFFFFF));
        togglesPill.setPadding(16, 6, 16, 6);
        for (int i = 0; i < toggles.length; i++) {
            toggles[i] = new Toggle(c, i);
            togglesPill.addView(toggles[i], Ui.lpm(WRAP, WRAP, 0, i == 0 ? 0 : 16, 0, 0, 0));
        }
        right.addView(togglesPill, Ui.lpm(WRAP, WRAP, 0, 0, 0, 0, 0));

        addView(right, Ui.flGravity(WRAP, WRAP, Gravity.END | Gravity.CENTER_VERTICAL));
    }

    private View separator(Context c) {
        View v = new View(c);
        v.setBackgroundColor(0x4DFFFFFF);
        separators.add(v);
        return v;
    }

    /**
     * v2.7.21：按下变淡、松手复原。
     *
     * <p>原来点图标**没有任何视觉变化**，加上热区之间还有 18 设计 px 的死区，
     * 用户点了没反应就以为没点上，于是反复点 —— 这就是"要多点几次才跳"的真实体验来源之一。
     * 有反馈之后，至少能立刻区分"点到了"和"没点到"。
     */
    private void addPressFeedback(View box) {
        box.setOnTouchListener(new OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    v.setAlpha(0.45f);
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.setAlpha(1f);
                }
                return false;   // 不消费，onClick 照常触发
            }
        });
    }

    /**
     * v2.7.21：顶栏点击打点。
     *
     * <p>这条日志是为了把"点不灵"拆成两种完全不同的故障：
     * <ul>
     *   <li>点了但<b>没有</b> TOUCH 记录 → 没点中（热区问题）</li>
     *   <li>有 TOUCH 记录但<b>页面没跳</b> → 事件到了、动作没执行（逻辑问题）</li>
     * </ul>
     * 否则只能靠人回忆"我点了几下"，没法定位。
     */
    private void logTouch(String name) {
        try {
            FlightLog.get(getContext()).log("TOUCH", "顶栏 " + name);
        } catch (Throwable ignored) {
        }
    }

    /**
     * v2.7.4：顶栏文字**不再用阴影**。
     *
     * <p>之前是 {@code Ui.shadowText}（2.5px 投影）。投影在字周围铺一圈半透明边，
     * 小字号 + 缩放渲染时看起来就是"糊"，而且它只是提高局部对比度，救不了"字色选错"。
     * 现在推荐背景顶部就是低亮深蓝，白字本身够清楚，
     * 阴影纯属负收益，直接去掉 —— 笔画边缘立刻变干净。
     */
    private TextView addText(Context c, LinearLayout parent, String s, float size, boolean bold) {
        TextView t = Ui.text(c, s, size, Palette.TX, bold);
        parent.addView(t);
        textViews.add(t);
        return t;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /* ---------- 图标 / 开关 ---------- */

    /** 胶囊里的一项：图标 + 文字 + 状态点。 */
    private final class Toggle extends LinearLayout {
        final int idx;
        final IconView icon;
        final TextView label;
        final View dot;
        boolean on;

        Toggle(Context c, int idx) {
            super(c);
            this.idx = idx;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);

            icon = Ui.icon(c, TOGGLE_ICONS[idx], 14, Palette.TX);
            addView(icon, Ui.lpm(14, 14, 0, 0, 0, 6, 0));
            label = Ui.text(c, TOGGLE_NAMES[idx], 13, Palette.TX, true);
            addView(label, Ui.lpm(WRAP, WRAP, 0, 0, 0, 6, 0));
            dot = new View(c);
            addView(dot, Ui.lpm(5, 5, 0, 0, 0, 0, 0));

            setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    setOn(!on);
                    if (listener != null) listener.onToggle(Toggle.this.idx, on);
                }
            });
            setOn(false);
        }

        void setOn(boolean v) {
            on = v;
            /* v2.7.4：关闭态原来用 TX2(#9EA8B8) 再乘 0.7 透明度 —— 深底上基本看不见
             * （"蓝牙"这两个字就是这么糊掉的）。改成主文字色 + 0.78 透明度：
             * 仍然是"暗一点"的层级感，但笔画清楚。 */
            int fg = Palette.TX;
            label.setTextColor(fg);
            icon.setColor(fg);
            dot.setBackground(Ui.oval(v ? Palette.GRN : 0x66FFFFFF, 0));
            setAlpha(v ? 1f : 0.78f);
        }
    }

    public void setToggle(int which, boolean on) {
        if (which >= 0 && which < toggles.length && toggles[which] != null) {
            toggles[which].setOn(on);
        }
    }

    public boolean isToggleOn(int which) {
        return which >= 0 && which < toggles.length && toggles[which] != null && toggles[which].on;
    }

    /** 当前页高亮：3 个页面入口（首页 / 应用 / 设置），第 4 个昼夜指示不参与。 */
    public void setActive(int index) {
        activePage = index;
        /* 与 HomeActivity 的 PAGE_APPS(0) / PAGE_SETTINGS(1) 对齐；主页用 -1。 */
        int[] pageOf = {-1, 0, 1};
        for (int i = 0; i < navIcons.length; i++) {
            if (navIcons[i] == null) continue;
            boolean on = index == pageOf[i];
            navIcons[i].setColor(on ? Palette.ACC : Palette.TX);
            navIcons[i].setAlpha(on ? 1f : 0.95f);
        }
    }

    /* ---------- 昼夜 / 三档主题 ---------- */

    /**
     * 同步主题档位与实际昼夜状态。自动档用太阳/月亮 +「自动」文字，
     * 手动白天/夜晚档用对应图标 + 档位文字，点击均可重选。
     */
    public void setThemeMode(int mode, boolean isNight) {
        boolean changed = themeMode != mode || night != isNight;
        themeMode = mode;
        night = isNight;
        String label = io.github.ybshayu.ns.ui.ThemePicker.label(mode);
        Ui.setText(themeModeLabel, label);
        dayNightIcon.setPath(isNight ? IconPaths.MOON : SUN,
                IconPaths.VB, IconPaths.VB, IconPaths.STROKE);
        dayNightIcon.setColor(mode == io.github.ybshayu.ns.data.Prefs.THEME_AUTO
                ? Palette.ACC : (isNight ? 0xFFA9CDFF : 0xFFFFD479));
        if (changed) pulseDayNight();
    }

    /** 兼容旧调用：仅刷新昼夜图标。 */
    public void setNight(boolean n) {
        setThemeMode(themeMode, n);
    }

    /** 昼夜图标的点击反馈（原 pulseBrand）。 */
    public void pulseDayNight() {
        dayNightIcon.animate().cancel();
        dayNightIcon.setAlpha(0.35f);
        dayNightIcon.animate().alpha(1f).setDuration(420).start();
    }

    private void applyTint() {
        /* 背景由壁纸顶部补黑保证，顶栏固定白字。 */
        for (TextView t : textViews) t.setTextColor(Palette.TX);
        for (IconView iv : icons) iv.setColor(Palette.TX);
        for (View s : separators) s.setBackgroundColor(0x4DFFFFFF);
        togglesPill.setBackground(Ui.glass(999f, 0x1AFFFFFF, 0x3DFFFFFF));
        for (Toggle t : toggles) if (t != null) t.setOn(t.on);
        /* v2.7.19：这里原来写 setActive(activePage + 1); setActive(activePage);
         * 是为了绕过 setActive 的 early return。现在 setActive 每次都重刷，一次就够。 */
        setActive(activePage);
    }

    /* ---------- 时钟 / 车况 / 状态胶囊 ---------- */

    public void setClockVisible(boolean v) {
        clock.setVisibility(v ? VISIBLE : GONE);
        date.setVisibility(v ? VISIBLE : GONE);
    }

    public void setClock(String hhmm, String dateText) {
        if (!hhmm.equals(clock.getText().toString())) clock.setText(hhmm);
        if (dateText != null && !dateText.equals(date.getText().toString())) date.setText(dateText);
    }

    /** v2.2.0：档位已移除，保留空实现避免调用方改动。 */
    public void setGear(int gearIdx) { }

    /** v2.2.0：顶栏车速已移除（导航卡 / 信息页仍有车速）。 */
    public void setSpeed(int kmh) { }

    /** 定位城市（天气城市，跨城跟随）。空字符串则隐藏整块。 */
    public void setLocation(String city) {
        if (city == null) city = "";
        if (!city.equals(location.getText().toString())) location.setText(city);
        boolean show = city.length() > 0;
        location.setVisibility(show ? VISIBLE : GONE);
        pinIcon.setVisibility(show ? VISIBLE : GONE);
    }

    /** 状态胶囊：0 = 隐藏，1 = 导航中（绿），2 = 巡航中（蓝）。 */
    public void setCapsule(int mode) {
        if (mode == 0) {
            capsule.setVisibility(GONE);
            return;
        }
        capsule.setVisibility(VISIBLE);
        capsuleText.setText(mode == 1 ? "导航中" : "巡航中");
        capsule.setBackground(Ui.glass(999f,
                mode == 1 ? 0x3334C77B : 0x334DA3FF, 0));
        View dot = capsule.getChildAt(0);
        dot.setBackground(Ui.oval(mode == 1 ? Palette.GRN : Palette.ACC, 0));
    }
}
