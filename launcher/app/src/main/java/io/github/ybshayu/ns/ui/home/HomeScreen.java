package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 唯一主页容器（v1.0.48 起删除极简模式，仅保留主页）。
 *
 * <p>右侧 2/3：上 818×355 巡航/导航区（红绿灯 + 车道 + 路况 + 建议车道 +
 * 大导航条 + 电子眼），下 818×255 音乐播放控件（中间显示歌词）；
 * 左侧 1/3：时间天气卡占余高 + 底部 1 行 4 列快捷。
 *
 * <p>顶栏、壁纸、Dock 都挂在更上层，由 HomeActivity 统一管理。
 */
public class HomeScreen extends FrameLayout {

    public interface Listener {
        /** 顶栏主题按钮点击（自动 / 白天 / 夜晚三档）。 */
        void onToggleDayNight();
        void onToggle(int which, boolean on);
        void onOpenHome();
        void onOpenNav();
        void onOpenApps();
        void onOpenSettings();
        void onSearch();
        void onGoHome();
        void onGoCompany();
        void onMusicToggle();
        void onMusicPrev();
        void onMusicNext();
        void onShortcutApp(AppRepo.Entry e);
        void onPickShortcut(int slot);
        void onWeatherRefresh();
    }

    private static final int MARGIN = 26;
    private static final int SIDE_W = 392;
    private static final int RIGHT_W = 818;
    private static final int RIGHT_X = MARGIN + SIDE_W + 18;  // 436
    private static final int COL_TOP = 72;
    private static final int COL_BOTTOM = 26;
    private static final int COL_H = (int) io.github.ybshayu.ns.ui.ScalingRoot.DESIGN_H - COL_TOP - COL_BOTTOM; // 622
    private static final int SIDE_GAP = 12;
    private static final int SHORTCUT_H = 88;                    // 1 行 4 列快捷卡固定高
    /** v1.0.47：导航区 305→355，音乐播放控件占余高 255。 */
    private static final int CRUISE_H = 355;

    private final StatusBar statusBar;
    private final Prefs prefs;
    private final TravelCard travelCard;
    private final MusicCard musicCard;
    private final ShortcutCard shortcutCard;
    private final NavZone homeNavZone;
    private Listener listener;

    public HomeScreen(Context c, AppRepo repo, Prefs prefs) {
        this(c, repo, prefs, new StatusBar(c));
    }

    /** 由 Activity 传入挂在 stage 层的顶栏实例。 */
    public HomeScreen(Context c, AppRepo repo, Prefs prefs, StatusBar bar) {
        super(c);
        statusBar = bar;
        this.prefs = prefs;

        travelCard = new TravelCard(c);
        musicCard = new MusicCard(c);
        shortcutCard = new ShortcutCard(c, repo, prefs);
        homeNavZone = new NavZone(c);
        LinearLayout rightCol = Ui.col(c);
        rightCol.addView(homeNavZone, Ui.lp(LayoutParams.MATCH_PARENT, CRUISE_H));
        rightCol.addView(musicCard, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, SIDE_GAP, 0, 0));
        LinearLayout leftCol = Ui.col(c);
        leftCol.addView(travelCard, Ui.lp(LayoutParams.MATCH_PARENT, 0, 1f));
        leftCol.addView(shortcutCard, Ui.lpm(LayoutParams.MATCH_PARENT, SHORTCUT_H,
                0, 0, SIDE_GAP, 0, 0));
        addView(leftCol, Ui.flpm(SIDE_W, COL_H, android.view.Gravity.TOP | android.view.Gravity.START,
                MARGIN, COL_TOP, 0, COL_BOTTOM));
        addView(rightCol, Ui.flpm(RIGHT_W, COL_H, android.view.Gravity.TOP | android.view.Gravity.START,
                RIGHT_X, COL_TOP, 0, 0));
        statusBar.setClockVisible(true);
        applyNavInfoSwitches();
    }

    public void setListener(final Listener l) {
        listener = l;
        statusBar.setListener(new StatusBar.Listener() {
            public void onHome() { l.onOpenHome(); }
            public void onApps() { l.onOpenApps(); }
            public void onSettings() { l.onOpenSettings(); }
            public void onToggleDayNight() { l.onToggleDayNight(); }
            public void onToggle(int which, boolean on) { l.onToggle(which, on); }
        });
        travelCard.setListener(new TravelCard.Listener() {
            public void onSearch() { l.onSearch(); }
            public void onHome() { l.onGoHome(); }
            public void onCompany() { l.onGoCompany(); }
            public void onWeatherRefresh() { l.onWeatherRefresh(); }
        });
        musicCard.setListener(new MusicCard.Listener() {
            public void onMusicPrev() { l.onMusicPrev(); }
            public void onMusicToggle() { l.onMusicToggle(); }
            public void onMusicNext() { l.onMusicNext(); }
        });
        shortcutCard.setListener(new ShortcutCard.Listener() {
            public void onApp(AppRepo.Entry e) { l.onShortcutApp(e); }
            public void onPick(int slot) { l.onPickShortcut(slot); }
        });
        homeNavZone.setListener(new NavZone.Listener() {
            public void onOpenNav() { l.onOpenNav(); }
        });
    }

    public StatusBar status() {
        return statusBar;
    }

    /** 壁纸上半屏偏亮 → 主页导航区大字切深色。 */
    public void setNavTextLight(boolean light) {
        homeNavZone.setTextLight(light);
    }

    /** 设置页开关统一控制导航/巡航信息区。 */
    public void applyNavInfoSwitches() {
        if (prefs == null) return;
        homeNavZone.setUserEnabled(prefs.getNavInfoOn());
    }

    /** 主页 4 格自定义快捷方式改了之后即时刷新。 */
    public void refreshShortcuts() {
        shortcutCard.refresh();
    }

    /** 顶栏时间 + 完整日期星期；同步刷新主页天气卡。 */
    public void updateClock(String hhmm, String dateOnly, String week) {
        statusBar.setClock(hhmm, dateOnly + " " + week);
        travelCard.setClock(hhmm, dateOnly, week);
    }

    /** 档位由车况推导，车速回落到高德 10001 的 CUR_SPEED。 */
    public void updateCar(DataHub hub) {
        DataHub.Car c = hub.car;
        int gear;
        if (c.parkState == 1) gear = 0;              // P
        else if (c.speed >= 3) gear = 3;             // D
        else if (c.acc) gear = 2;                    // N
        else gear = -1;                              // 未知
        int sp = c.speed >= 0 ? c.speed
                : (hub.guide.fresh() ? hub.guide.curSpeed : -1);
        statusBar.setSpeed(sp);
        statusBar.setGear(gear);
        bindConn(hub);
    }

    private void bindConn(DataHub hub) {
        DataHub.Conn c = hub.conn;
        boolean btConnected = c.phoneConnected || hub.isBtMusicConnected();
        statusBar.setToggle(StatusBar.TOGGLE_WIFI, c.wifi);
        statusBar.setToggle(StatusBar.TOGGLE_HOTSPOT, c.hotspot);
        statusBar.setToggle(StatusBar.TOGGLE_BLUETOOTH, c.bluetooth || btConnected);
    }

    public void updateWeather(DataHub hub) {
        travelCard.update(hub);
    }

    public void updateMusic(DataHub hub) {
        musicCard.update(hub);
    }

    /** 顶栏 km/h 后面的定位城市（跟随天气城市）。 */
    public void updateLocation(DataHub hub) {
        DataHub.Weather w = hub.weather;
        statusBar.setLocation(w.usable() ? w.city : "");
    }

    /** 状态胶囊：导航中绿 / 巡航中蓝 / 无状态隐藏。 */
    public void updateCapsule(DataHub hub) {
        statusBar.setCapsule(hub.navigating() ? 1 : hub.cruising() ? 2 : 0);
    }

    public void updateNav(DataHub hub) {
        homeNavZone.updateNav(hub);
    }
}
