package io.github.ybshayu.ns;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Apps;
import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.ThemePicker;
import io.github.ybshayu.ns.ui.ScalingRoot;
import io.github.ybshayu.ns.ui.Ui;
import io.github.ybshayu.ns.ui.WallpaperView;
import io.github.ybshayu.ns.ui.home.DockBar;
import io.github.ybshayu.ns.ui.home.StatusBar;
import io.github.ybshayu.ns.ui.home.HomeScreen;
import io.github.ybshayu.ns.ui.page.AppsPage;
import io.github.ybshayu.ns.ui.page.Page;
import io.github.ybshayu.ns.ui.page.PermissionGuide;
import io.github.ybshayu.ns.ui.page.SettingsPage;

import java.util.Calendar;

/**
 * NiSA桌面（UI设计规范 v1.0 实现）。
 *
 * 一棵 Activity：ScalingRoot 把 1280×720 设计空间缩放到实屏，
 * stage 里依次是壁纸 → 主页 → 内页 → 悬浮窗 → toast。
 * 数据全部来自 DataHub（HSAE binder + 高德广播），UI 只读快照。
 */
public class HomeActivity extends Activity implements ThemeState.Listener {

    /* 内页索引 */
    /* v1.7.7：导航 Hub 页已删除，导航入口直接打开高德 App。 */
    /* v2.5.7：取消方控后「方向盘按键」页整页删除，内页从 5 个变 4 个，索引整体 -1。 */
    private static final int PAGE_APPS = 0;
    private static final int PAGE_SETTINGS = 1;
    private static final int PAGE_COUNT = 2;

    private DataHub hub;
    private Prefs prefs;
    private AppRepo appRepo;

    private ScalingRoot scalingRoot;
    private FrameLayout stage;
    private WallpaperView wallpaper;
    private HomeScreen home;
    private DockBar dock;
    /* v2.2.0：顶栏挂在 stage 层（页面之上、toast 之下），所有页面常驻。 */
    private StatusBar statusBar;
    private TextView toast;
    /* v2.1.1：超速边缘红光层（纯显示，见 EdgeFlashView）。 */
    private io.github.ybshayu.ns.ui.EdgeFlashView edgeFlash;
    /* v1.0.49：主页 4 格快捷方式的应用选择器（挂 stage，toast 之下）。 */
    private io.github.ybshayu.ns.ui.home.ShortcutPicker shortcutPicker;
    /* v1.0.20：首次运行权限引导（参照氢桌面逐项引导 + 返回自动检测）。 */
    private PermissionGuide permGuide;

    /* Dock 几何：内页常驻，所以放在 Activity 的 stage 层（页面之上、toast 之下）。
     * 内页底部要给 Dock 让出位置，见 ui/page/Page 的 wrap 内边距。 */
    private static final int DOCK_MARGIN = 26;
    private static final int DOCK_BOTTOM = 16;
    private static final int DOCK_HEIGHT = 72;

    private final Page[] pages = new Page[PAGE_COUNT];
    private int current = -1;

    private final Handler main = new Handler(Looper.getMainLooper());

    /**
     * v2.7.21：内存采样，每 60 秒一条。
     *
     * <p>为什么要加：车机只有 384MB，但之前整份飞行日志里<b>一条内存记录都没有</b>，
     * 老爷问"还扛得住吗"，我根本没法回答 —— 只能靠猜，那不行。
     *
     * <p>三项要一起看：
     * <ul>
     *   <li><b>java</b>：Dalvik 堆。持续上涨通常是 View / 集合泄漏</li>
     *   <li><b>native</b>：Skia 位图与 JNI 缓冲。壁纸、应用图标解码都落在这里</li>
     *   <li><b>系统可用</b>：这才是决定会不会被 LMK 杀的指标，java 堆没满也可能先被杀</li>
     * </ul>
     */
    private final Runnable memTask = new Runnable() {
        public void run() {
            sampleMemory();
            main.postDelayed(this, 60000L);
        }
    };

    private void sampleMemory() {
        try {
            Runtime rt = Runtime.getRuntime();
            long max = rt.maxMemory();
            long used = rt.totalMemory() - rt.freeMemory();
            long nat = android.os.Debug.getNativeHeapAllocatedSize();
            String avail = "?";
            String total = "?";
            String low = "";
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                avail = mb(mi.availMem);
                total = mb(mi.totalMem);
                low = mi.lowMemory ? " ★低内存" : "";
            }
            io.github.ybshayu.ns.diag.FlightLog.get(this).log("MEM",
                    "java " + mb(used) + "/" + mb(max)
                            + " · native " + mb(nat)
                            + " · 系统可用 " + avail + "/" + total + low);
        } catch (Throwable t) {
            io.github.ybshayu.ns.diag.FlightLog.get(this).log("MEM", "采样失败 " + t);
        }
    }

    private static String mb(long bytes) {
        return (bytes / 1048576L) + "MB";
    }

    /* v1.9.29：刷新合并。
     * 导航中高德 10001/10019/60073/13011 合计 ~10 条/秒，原来每条都 post 一次
     * 全量 refresh()，主线程被车道/路况视图重建占满，表现就是导航显示滞后、
     * 卡住不动。这里同一时刻只保留一个 pending，80ms 内到达的多次请求合并成一次。 */
    private boolean refreshPending;
    private final Runnable refreshTask = new Runnable() {
        public void run() {
            refreshPending = false;
            refresh();
        }
    };

    /* v1.9.29：回家/公司失败提示。命令发出后仍没有新的导航帧，
     * 说明高德没接（未设置地址/未运行），只提示，不自动打开高德。 */
    private int routeToken;

    /* v2.1.1：上次按回家/公司的时刻，1.5 秒防抖（实车出现过 216ms 双击）。 */
    private long lastRoutePressMs;

    /* v2.1.5：用户最后一次「主动跳到别的应用」的时刻（点回家/公司、点应用图标）。
     * 开机窗口内的 8/20/35 秒复位是为了压掉车机自带高德的抢前台，
     * 但用户自己跳走时不能抢——否则刚点开的导航会被顶掉。 */
    private long lastUserJumpMs;

    /* v2.1.0：开机后把桌面拉回前台（车机自己的高德自启动会抢焦点）。 */
    private final Runnable bootReassertTask = new Runnable() {
        public void run() {
            bringToFront();
        }
    };

    /* v1.9.29：性能观测（只有飞行日志开启时才会落盘）。 */
    private long perfLastLog, perfCount, perfSum, perfMax;

    /** v2.6.0：导航压暗层（壁纸之上、内容之下）。 */
    private View navDimLayer;
    private boolean navDimShown;

    private final Runnable tick = new Runnable() {
        public void run() {
            updateClock();
            applyTheme();
            requestRefresh();
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        /* v1.0.39：不再设置 FLAG_FULLSCREEN。车机 8.1 上该窗口标志会让带 EditText
         * 的页面无法唤起输入法；视觉全屏由 SystemUiVisibility 隐藏状态栏实现，
         * 且不隐藏导航栏，保证软键盘有显示区域。 */
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyFullscreenUi();

        hub = DataHub.get(this);
        prefs = hub.prefs();
        hub.start();

        /* 应用仓库：PackageManager 动态查询 + 安装/卸载广播同步 */
        appRepo = new AppRepo(this);
        appRepo.start();

        /* 保活服务：把进程优先级抬到前台级，防低内存车机 LMK 杀桌面 */
        try {
            startService(new Intent(this, io.github.ybshayu.ns.data.KeepAliveService.class));
        } catch (Throwable ignored) {
        }

        buildUi();
        /* 冷启动刷一次顶栏主题。 */
        updateTopbarTheme();

        /* v2.7.21：内存采样在启动 3 秒后先记一条，之后每 60 秒一条。
         * onDestroy 里的 removeCallbacksAndMessages(null) 会一并清掉。 */
        main.postDelayed(memTask, 3000L);

        ThemeState.addListener(this);
        hub.addNavListener(new DataHub.NavListener() {
            public void onNav() {
                requestRefresh();
            }
        });
        hub.addMusicListener(new DataHub.MusicListener() {
            public void onMusic() {
                requestRefresh();
            }
        });
        hub.addCarListener(new DataHub.CarListener() {
            public void onCar() {
                requestRefresh();
            }
        });
        hub.addConnListener(new DataHub.ConnListener() {
            public void onConn() {
                requestRefresh();
            }
        });
        hub.addWeatherListener(new DataHub.WeatherListener() {
            public void onWeather() {
                requestRefresh();
            }
        });
        /* v2.5.7：方控（方向盘按键）整体取消 —— 按键监听已移除，见 CHANGELOG。 */

        /* 用户自定义配色：默认全 0，等于规范原样 */
        Palette.loadUserColors(prefs.getUserColors());

        /* v2.1.0：车道推荐已改成只信 13012 的 trafficLaneAdvised，
         * 不再需要后台扫描 84 张 land_N 图片判断“红色占比”，启动时省掉这次扫描。 */

        applyTheme();
        showPage(-1);
        updateClock();
        applyColors();

        /* v1.0.20：首次运行弹出权限引导（只自动弹一次，之后可从设置页重新打开）。 */
        if (!prefs.isPermGuideDone()) {
            main.postDelayed(new Runnable() {
                public void run() {
                    showPermissionGuide();
                }
            }, 700L);
        }

        /* v2.1.0：开机窗口内把桌面拉回前台。实车 2026-10-20 反馈：开机后桌面出来一下，
         * 车机自己的高德自启动又盖上来，必须手动按 Home。这里在 8/20/35 秒各复位一次。 */
        boolean bootWindow = (getIntent() != null
                && getIntent().getBooleanExtra("fromBoot", false))
                || SystemClock.elapsedRealtime() < 60000;
        if (bootWindow) {
            main.postDelayed(bootReassertTask, 8000);
            main.postDelayed(bootReassertTask, 20000);
            main.postDelayed(bootReassertTask, 35000);
        }
    }

    /** v1.0.39：隐藏状态栏实现视觉全屏，但不设 FLAG_FULLSCREEN / HIDE_NAVIGATION，
     * 以免车机 ROM 拒绝显示软键盘。窗口重新获焦时重放一次，防止系统栏复位。 */
    private void applyFullscreenUi() {
        if (getWindow() == null || getWindow().getDecorView() == null) return;
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LOW_PROFILE
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyFullscreenUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyFullscreenUi();
        hub.setUiMuted(false);
        hub.notifyAllUi();
        if (permGuide != null && permGuide.isShowing()) permGuide.refresh();
        refresh();
        main.removeCallbacks(tick);
        main.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        hub.setUiMuted(true);
        main.removeCallbacks(tick);
        main.removeCallbacks(refreshTask);
        refreshPending = false;
    }

    @Override
    protected void onDestroy() {
        ThemeState.removeListener(this);
        if (appRepo != null) appRepo.stop();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /* ================= UI 搭建 ================= */

    private void buildUi() {
        scalingRoot = new ScalingRoot(this);
        setContentView(scalingRoot);

        stage = new FrameLayout(this);
        scalingRoot.addView(stage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* 昼夜推荐背景铺底 */
        wallpaper = new WallpaperView(this);
        wallpaper.setPreset(effectiveNight() ? WallpaperView.NIGHT_DEEP : WallpaperView.DAY_CLEAR);
        stage.addView(wallpaper, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* 导航中压暗 30%（设置页开关控制），不吞掉上层卡片/内页的点击。 */
        navDimLayer = new View(this);
        navDimLayer.setBackgroundColor(0x4D000000);     // 黑 30%
        navDimLayer.setClickable(false);
        navDimLayer.setFocusable(false);
        navDimLayer.setVisibility(View.GONE);
        stage.addView(navDimLayer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* 主页。v2.2.0：顶栏实例由这里创建并挂到 stage，HomeScreen 只持引用刷数据。 */
        statusBar = new StatusBar(this);
        home = new HomeScreen(this, appRepo, prefs, statusBar);
        home.setListener(new HomeScreen.Listener() {
            public void onToggleDayNight() {
                showThemePicker();
            }

            public void onOpenHome() {
                showPage(-1);       // 顶栏首页图标 = 回桌面
            }

            public void onOpenNav() {
                openApp(Apps.ALL[0]);   // 导航入口 = 直接开高德
            }

            public void onOpenApps() {
                showPage(PAGE_APPS);
            }

            public void onOpenSettings() {
                showPage(PAGE_SETTINGS);
            }

            public void onSearch() {
                openApp(Apps.ALL[0]);   // 高德
            }

            public void onGoHome() {
                startAmapRoute(true);
            }

            public void onGoCompany() {
                startAmapRoute(false);
            }

            public void onMusicToggle() {
                hub.musicPlayPause();
                refresh();
            }

            public void onMusicPrev() {
                hub.logPublic("MUSIC", "按钮 上一曲, 源=" + hub.currentSource());
                hub.musicPrev();
            }

            public void onMusicNext() {
                hub.logPublic("MUSIC", "按钮 下一曲, 源=" + hub.currentSource());
                hub.musicNext();
            }

            public void onShortcutApp(AppRepo.Entry e) {
                launchPkg(e.pkg, e.label);
            }

            public void onPickShortcut(int slot) {
                if (shortcutPicker != null) shortcutPicker.show(slot);
            }

            public void onWeatherRefresh() {
                refreshWeather(true);
            }

            public void onToggle(int which, boolean on) {
                onConnToggle(which, on);
            }
        });
        stage.addView(home, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* 内页 */
        buildPages();

        /* v2.2.0：顶栏加在内页之后 → 盖在内页之上；在 Dock 之前 → Dock 仍能点。
         * 这样主页（含极简页）和 5 个内页都常驻顶栏，不会再被 HomeScreen 的 GONE 带走。 */
        stage.addView(statusBar, Ui.flpm(FrameLayout.LayoutParams.MATCH_PARENT, 60,
                Gravity.TOP, 0, 0, 0, 0));

        /* Dock：加在内页之后 → 盖在内页之上，任何页面都看得见、点得到。
         * toast 在它之后添加，仍然是最上层。 */
        buildDock();

        /* v2.1.1：超速边缘红光层——盖在 Dock 之上、toast 之下，纯显示、不拦截触摸。 */
        edgeFlash = new io.github.ybshayu.ns.ui.EdgeFlashView(this);
        stage.addView(edgeFlash, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* v1.0.20：权限引导层（盖在主页之上、toast 之下）。 */
        permGuide = new PermissionGuide(this, prefs);
        permGuide.setListener(new PermissionGuide.Listener() {
            public void onDismiss(boolean done) {
                refresh();
            }
        });
        stage.addView(permGuide, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* v1.0.49：主页 4 格快捷方式选择器。 */
        shortcutPicker = new io.github.ybshayu.ns.ui.home.ShortcutPicker(this, appRepo, prefs);
        shortcutPicker.setListener(new io.github.ybshayu.ns.ui.home.ShortcutPicker.Listener() {
            public void onShortcutsChanged() {
                home.refreshShortcuts();
            }
        });
        stage.addView(shortcutPicker, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        /* toast */
        toast = Ui.shadowText(this, "", 15, Palette.TX, false);
        toast.setBackground(Ui.glass(13f, 0xEB080A0F, 0x28FFFFFF));
        toast.setPadding(24, 11, 24, 11);
        toast.setAlpha(0f);
        toast.setVisibility(View.GONE);
        stage.addView(toast, Ui.flpm(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0, 0, 0, 200));
    }

    /**
     * 常驻 Dock（v1.6.0）。
     *
     * 以前 Dock 挂在 HomeScreen 里，进内页就跟着主页一起隐藏；现在挂在 stage 上，
     * 内页也一直可见——车机上"回首页 / 切页面 / 控制音乐"这三件事任何一屏都该够得着。
     * 内页内容给 Dock 让位（见 Page 的底部内边距），不会互相压住。
     */
    private void buildDock() {
        dock = new DockBar(this);
        dock.setListener(new DockBar.Listener() {
            public void onMusicToggle() {
                hub.musicPlayPause();
                refresh();
            }

            public void onPrev() {
                hub.musicPrev();
            }

            public void onNext() {
                hub.musicNext();
            }

            public void onGoHome() {
                startAmapRoute(true);
            }

            public void onGoCompany() {
                startAmapRoute(false);
            }

            public void onSeek(float ratio) {
                DataHub.Music m = hub.now;
                if (m.durationMs > 0) {
                    hub.seekTo((long) (ratio * m.durationMs));
                    refresh();
                }
            }
        });
        stage.addView(dock, Ui.flpm(FrameLayout.LayoutParams.MATCH_PARENT, DOCK_HEIGHT,
                Gravity.BOTTOM, DOCK_MARGIN, 0, DOCK_MARGIN, DOCK_BOTTOM));
    }

    private void buildPages() {
        Page.Host host = new Page.Host() {
            public void onBack() {
                showPage(-1);
            }

            public void toast(String msg) {
                HomeActivity.this.toast(msg);
            }

            public android.view.ViewGroup overlayHost() {
                return stage;
            }
        };

        final AppsPage ap = new AppsPage(this, appRepo, prefs);
        final SettingsPage stp = new SettingsPage(this);

        pages[PAGE_APPS] = ap;
        pages[PAGE_SETTINGS] = stp;

        ap.setListener(new AppsPage.Listener() {
            public void onApp(String pkg, String label) {
                launchPkg(pkg, label);
            }

            public void onFavChanged() {
                /* 极简模式已删除，应用收藏变化不再影响主页。 */
            }
        });

        stp.bind(prefs);
        stp.setListener(new SettingsPage.Listener() {
            /** 「显示导航 / 巡航信息」开关，改完立刻生效。 */
            public void onNavInfoChanged() {
                if (home != null) home.applyNavInfoSwitches();
                refresh();
            }

            public void onWeatherCity(int adcode, String name) {
                if (hub.weather() == null) return;
                hub.weather().setManualCity(adcode, name);
                toast(adcode == 0 ? "天气城市：自动定位" : "天气城市：" + name);
            }

            public void onWeatherRefresh() {
                refreshWeather(true);
            }

            public void onPickShortcut(int slot) {
                showPage(-1);
                if (shortcutPicker != null) shortcutPicker.show(slot);
            }

            /** v1.0.20：设置页「权限设置与引导」入口。 */
            public void onOpenPermissionGuide() {
                showPermissionGuide();
            }

            public void onThemeModeChanged() {
                applyTheme();
            }

            public void toast(String msg) {
                HomeActivity.this.toast(msg);
            }
        });

        for (Page p : pages) {
            /* v1.0.17：场景助手已随车辆功能移除，PAGE_SCENARIO 是 null 占位 —— 必须判空，
             * 否则 onCreate → buildUi → buildPages 直接 NPE，表现为"装得上、点开就停止运行"。 */
            if (p == null) continue;
            p.setHost(host);
            p.setVisibility(View.GONE);
            stage.addView(p, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        /* toast 要在最上层 */
        if (toast != null) toast.bringToFront();
    }

    /** Dock 只在内页显示；主页自带音乐播放控件。 */
    private void updateDockVisibility() {
        if (dock == null) return;
        dock.setVisibility(current >= 0 ? View.VISIBLE : View.GONE);
    }

    private void showPage(int index) {
        /* v1.0.17：场景助手已移除（索引 2 为 null 占位），指向空页一律退回主页 */
        if (index >= pages.length || (index >= 0 && pages[index] == null)) index = -1;
        current = index;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == null) continue;
            pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        home.setVisibility(index < 0 ? View.VISIBLE : View.GONE);
        updateDockVisibility();
        updateTopbarTheme();
        // 离开应用页时收起卸载浮层，防误长按跨页残留
        if (index != PAGE_APPS && pages[PAGE_APPS] instanceof AppsPage) {
            ((AppsPage) pages[PAGE_APPS]).dismissUninstallOverlay();
        }
        // 设置页的城市选择 / 网络诊断浮层
        if (index != PAGE_SETTINGS && pages[PAGE_SETTINGS] instanceof SettingsPage) {
            ((SettingsPage) pages[PAGE_SETTINGS]).dismissOverlays();
        }
        if (index >= 0 && toast != null) toast.bringToFront();
        refresh();
    }

    /**
     * v2.6.0：导航中压暗壁纸（设置页「导航时压暗壁纸」开关）。
     *
     * <p>只用于导航时把背景压暗、减少干扰，平铺 30% 黑而不是渐变。
     * 层级在 stage 里紧跟壁纸之后，内页/顶栏/Dock 全在它上面，天然不受影响。
     */
    private void applyNavDim() {
        if (navDimLayer == null) return;
        boolean want = hub != null && hub.navigating() && prefs != null && prefs.getNavDim();
        if (want == navDimShown) return;
        navDimShown = want;
        navDimLayer.animate().cancel();
        if (want) {
            navDimLayer.setVisibility(View.VISIBLE);
            navDimLayer.setAlpha(0f);
            navDimLayer.animate().alpha(1f).setDuration(280).start();
        } else {
            navDimLayer.animate().alpha(0f).setDuration(280)
                    .withEndAction(new Runnable() {
                        public void run() {
                            if (!navDimShown) navDimLayer.setVisibility(View.GONE);
                        }
                    }).start();
        }
    }

    private void updateTopbarTheme() {
        if (statusBar == null) return;
        statusBar.setActive(current);
        statusBar.setThemeMode(prefs != null ? prefs.getThemeMode() : Prefs.THEME_AUTO,
                effectiveNight());
        if (home != null) home.setNavTextLight(false);
    }

    /* ================= 数据刷新 ================= */

    /**
     * v1.9.29：合并刷新请求。
     *
     * <p>导航中 10001/10019/60073/13011 合计约 10 条/秒，每个回调都直接 refresh()
     * 会把主线程占满。这里 80ms 内只保留一次，且用 postDelayed 让同一批广播先到齐。
     */
    private void requestRefresh() {
        if (refreshPending) return;
        refreshPending = true;
        main.postDelayed(refreshTask, 80);
    }

    /**
     * 回家/公司。<b>v2.1.3：按用户要求改为“点一下就拉起高德车机版，
     * 并在高德里自动开始回家/公司导航”。</b>
     *
     * <p>流程：openApp 拉起高德 → 900ms 后发 10045→10040（AmapControl，
     * 已不含 10031）。先拉起再发的原因：高德的协议接收器是运行时动态注册的，
     * 高德进程冷启动头一秒广播会丢；先拉起最稳。
     *
     * <p>不再发 10031（GoBackground）、不再自动回桌面——用户要留在高德里看导航。
     * 保留 1.5 秒防抖（2026-10-25 实车出现过 216ms 双击）与 25 秒失败提示。
     */
    private void startAmapRoute(final boolean home) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRoutePressMs < 1500) return;
        lastRoutePressMs = now;
        final int token = ++routeToken;
        final long before = hub.guide.updatedMs;
        toast(home ? "正在导航回家" : "正在导航去公司");
        hub.logPublic("NAV", (home ? "回家" : "公司")
                + " → 拉起高德车机版 + 900ms 后发 10045/10040");
        openApp(io.github.ybshayu.ns.data.Apps.ALL[0]);
        main.postDelayed(new Runnable() {
            public void run() {
                if (token != routeToken) return;
                if (home) io.github.ybshayu.ns.data.AmapControl.startHomeNavigation(HomeActivity.this);
                else io.github.ybshayu.ns.data.AmapControl.startCompanyNavigation(HomeActivity.this);
            }
        }, 900);
        main.postDelayed(new Runnable() {
            public void run() {
                if (token != routeToken) return;
                DataHub.Guide g = hub.guide;
                /* 巡航时 routeRemainDis 恒为 -1；导航中有正数。只看这一项即可，
                 * icon 在直行段可能是 0，不能拿来判失败。 */
                boolean started = g.updatedMs > before && g.routeRemainDis > 0;
                if (!started) toast("未发起导航：请确认高德已设置家/公司地址");
            }
        }, 25000);
    }

    /**
     * 把桌面任务拉回前台（API 19 可用）。先试 ActivityManager.moveTaskToFront，
     * 失败再 startActivity；两者都是幂等的，桌面已在前台时不会多开实例。
     *
     * <p>v2.1.5：用户刚主动跳去别的应用（点回家/公司、点应用图标）时不抢——
     * 开机窗口内的 8/20/35 秒复位只用来对付车机自带高德的开机自启，
     * 不能把用户自己打开的导航顶掉（v2.1.3 明确要求「人留在高德里看导航」）。
     */
    private void bringToFront() {
        if (SystemClock.elapsedRealtime() - lastUserJumpMs < 90000) return;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            if (am != null) am.moveTaskToFront(getTaskId(), 0);
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(this, HomeActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    /* ================= v1.0.8：高德悬浮地图 ================= */

    /** v1.0.20：打开权限引导层（首次运行自动调用；设置页也可再次打开）。 */
    private void showPermissionGuide() {
        if (permGuide == null) return;
        permGuide.show();
    }

    private void refresh() {
        if (home == null) return;
        long t0 = SystemClock.elapsedRealtime();
        home.updateNav(hub);
        home.updateCar(hub);
        home.updateWeather(hub);
        home.updateCapsule(hub);
        home.updateLocation(hub);   // v2.0.0：顶栏 km/h 后的定位城市
        home.updateMusic(hub);
        updateDock();
        applyNavDim();

        if (pages[PAGE_SETTINGS] != null && pages[PAGE_SETTINGS].getVisibility() == View.VISIBLE) {
            ((SettingsPage) pages[PAGE_SETTINGS]).setWeatherState(weatherStateText());
            ((SettingsPage) pages[PAGE_SETTINGS]).refreshFnStatus();
            ((SettingsPage) pages[PAGE_SETTINGS]).refreshPermStatus();
        }

        /* v1.9.29 性能观测：60 秒一条，只有飞行日志开启时才落盘。 */
        long dt = SystemClock.elapsedRealtime() - t0;
        perfCount++;
        perfSum += dt;
        if (dt > perfMax) perfMax = dt;
        long now = SystemClock.elapsedRealtime();
        if (perfLastLog == 0) perfLastLog = now;
        if (now - perfLastLog >= 60000) {
            hub.logPublic("PERF", "refresh " + perfCount + " 次 · 平均 "
                    + (perfCount > 0 ? perfSum / perfCount : 0) + "ms · 最大 " + perfMax + "ms");
            perfLastLog = now;
            perfCount = 0;
            perfSum = 0;
            perfMax = 0;
        }
    }

    /** 设置页天气行的副标题：城市 + 数据状态。 */
    private String weatherStateText() {
        DataHub.Weather w = hub.weather;
        String city = w.usable() ? w.city : "";
        String head = prefs.getWeatherManualAdcode() > 0
                ? "手动 · " + prefs.getWeatherManualName()
                : (city.length() > 0 ? "自动定位 · " + city : "自动定位");
        if (w.usable()) {
            String t = w.reportTime != null && w.reportTime.length() >= 16
                    ? w.reportTime.substring(11, 16) : "";
            return head + " · " + w.temp + "° " + w.text + (t.length() > 0 ? " · " + t + " 更新" : "");
        }
        if (w.loading) return head + " · 获取中…";
        return head + " · 暂无数据（点开可手动选城市）";
    }

    /** Dock 的音乐区（原来在 HomeScreen 里，Dock 搬到 Activity 后跟着搬）。 */
    private void updateDock() {
        if (dock == null) return;
        DataHub.Music m = hub.now;
        // 歌手后面拼专辑名（本车 A2DP 会推 album 字段）。
        // 两者各自可能为空，用 " · " 拼接时要跳过空项，否则会出现「· 清流」这种前导分隔符。
        String shortName = io.github.ybshayu.ns.recv.FnMusicBridge.sourceShort(this);
        dock.setIdleLabel(shortName + " · 未在播放");
        StringBuilder ab = new StringBuilder();
        if (m.source == DataHub.SRC_FN_MUSIC) ab.append(shortName);
        if (m.artist != null && m.artist.length() > 0) {
            if (ab.length() > 0) ab.append(" · ");
            ab.append(m.artist);
        }
        if (m.album != null && m.album.length() > 0) {
            if (ab.length() > 0) ab.append(" · ");
            ab.append(m.album);
        }
        dock.setMusic(m.title, ab.toString(), m.playing);
        dock.setLyric(m.lyricLine);
        /* v2.8.0：FM 没有进度概念 → 传 -1 让 Dock 把进度条整条隐藏。
         * USB 有回调推的真实进度；蓝牙继续用估算（progressSec 内部区分）。 */
        if (m.source == 1) {
            dock.setProgress(-1f);
        } else {
            int dur = (int) (m.durationMs / 1000L);
            int pos = m.progressSec();
            dock.setProgress(dur > 0 ? Math.min(1f, pos / (float) dur) : 0f);
        }
        dock.setMusicConnected(m.source == DataHub.SRC_FN_MUSIC
                || m.hasData() || hub.isBtMusicConnected());
    }

    /** 手动刷天气（出行卡点提示 / 设置页按钮）。 */
    private void refreshWeather(boolean toastResult) {
        if (hub.weather() == null) return;
        hub.weather().refreshNow(toastResult ? new io.github.ybshayu.ns.data.WeatherProvider.Done() {
            public void onDone(boolean ok, String msg) {
                refresh();
                toast(msg);
            }
        } : null);
    }

    private void updateClock() {
        Calendar c = Calendar.getInstance();
        String hhmm = pad(c.get(Calendar.HOUR_OF_DAY)) + ":" + pad(c.get(Calendar.MINUTE));
        home.updateClock(hhmm, dateOnlyOf(c), weekOf(c));
        for (Page p : pages) {
            if (p != null) p.setClock(hhmm);
        }
    }

    /** "10月14日 周三"——顶栏时间下面那一行。 */
    private static String weekdayOf(Calendar c) {
        String[] W = {"日", "一", "二", "三", "四", "五", "六"};
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日 周"
                + W[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    /** 只取"10月14日"——日期行不带星期（星期已在前一行）。 */
    private static String dateOnlyOf(Calendar c) {
        return (c.get(Calendar.MONTH) + 1) + "月" + c.get(Calendar.DAY_OF_MONTH) + "日";
    }

    /** 只取"周三"。 */
    private static String weekOf(Calendar c) {
        String[] W = {"日", "一", "二", "三", "四", "五", "六"};
        return "周" + W[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    private static String pad(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    /* ================= 昼夜主题（自动 / 白天 / 夜晚三档） ================= */

    /** 顶栏左上角主题按钮：打开三档菜单，选择后立即生效并持久化。 */
    private void showThemePicker() {
        ThemePicker.show(this,
                prefs != null ? prefs.getThemeMode() : Prefs.THEME_AUTO,
                new ThemePicker.Listener() {
                    public void onSelect(int mode) {
                        if (prefs != null) prefs.setThemeMode(mode);
                        applyTheme();
                        String label = ThemePicker.label(mode);
                        String hint = mode == Prefs.THEME_AUTO
                                ? "（车灯 / 时段）" : "";
                        toast("昼夜主题：" + label + hint
                                + " · 当前" + (effectiveNight() ? "夜间" : "白天"));
                        if (hub != null) {
                            hub.logPublic("THEME", "手动选择 -> " + label
                                    + " 生效=" + (effectiveNight() ? "夜间" : "白天")
                                    + " 车灯=" + hub.car.lights);
                        }
                    }
                });
    }

    /**
     * 自动档判据：车灯诊断字节若有效则优先（0=白天、非 0=夜间），
     * 未接诊断通道时按本地时段 06:00–18:00 白天、18:00–06:00 夜间；
     * 每秒 tick 复核一次。手动白天 / 夜晚档直接固定。
     */
    private boolean effectiveNight() {
        int mode = prefs != null ? prefs.getThemeMode() : Prefs.THEME_AUTO;
        if (mode == Prefs.THEME_DAY) return false;
        if (mode == Prefs.THEME_NIGHT) return true;
        if (hub != null && hub.car.lights >= 0) return hub.car.lights != 0;
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return hour >= 18 || hour < 6;
    }

    /** 昼夜切换：按主题档位计算，壁纸与顶栏图标同步更新。 */
    private void applyTheme() {
        boolean night = effectiveNight();
        if (ThemeState.isNight() != night) {
            ThemeState.setNight(night);
            if (hub != null) hub.logPublic("THEME", "切换 -> " + (night ? "夜间" : "白天")
                    + " 车灯=" + hub.car.lights);
        }
        if (wallpaper != null) {
            wallpaper.setPreset(night ? WallpaperView.NIGHT_DEEP : WallpaperView.DAY_CLEAR);
        }
        updateTopbarTheme();
    }

    @Override
    public void onThemeChanged(boolean night) {
        applyTheme();
        applyColors();
    }

    /* ================= 用户配色 ================= */

    private int lastHomeTxt = Palette.TX;
    private int lastPageTxt = Palette.TX;

    /**
     * 把用户自定义色刷到现有 View 上。
     *
     * v5 的文字色是构造期写死的，没有主题对象；这里按"原本是默认色"做替换，
     * 语义色（强调蓝 / 红 / 绿 / 琥珀）不动。
     */
    private void applyColors() {
        if (home == null) return;
        int newHome = Palette.homeTxt();
        int newPage = Palette.pageTxt();
        Ui.retintText(home, lastHomeTxt, newHome);
        // Dock 常驻在 stage 上（不在 home 里），所以单独刷一遍
        if (dock != null) Ui.retintText(dock, lastHomeTxt, newHome);
        lastHomeTxt = newHome;
        for (Page p : pages) {
            if (p != null) Ui.retintText(p, lastPageTxt, newPage);
        }
        lastPageTxt = newPage;

        Ui.retintCards(home, Palette.card(), Palette.CARD_BD);
        for (Page p : pages) {
            if (p != null) Ui.retintCards(p, Palette.card(), Palette.CARD_BD);
        }
    }

    /**
     * 状态栏三个开关：切换 WiFi / 热点 / 蓝牙，并把这次用户操作写进飞行日志
     * （和 ConnectivityProvider 的状态变化行配对）。
     */
    private void onConnToggle(int which, boolean on) {
        if (hub == null || hub.connectivity() == null) return;
        String what = which == StatusBar.TOGGLE_WIFI ? "WiFi"
                : which == StatusBar.TOGGLE_HOTSPOT ? "热点" : "蓝牙";
        boolean ok;
        if (which == StatusBar.TOGGLE_WIFI) ok = hub.connectivity().setWifi(on);
        else if (which == StatusBar.TOGGLE_HOTSPOT) ok = hub.connectivity().setHotspot(on);
        else ok = hub.connectivity().setBluetooth(on);
        hub.logPublic("CONN", "用户开关 " + what + " → " + (on ? "开" : "关")
                + (ok ? "" : "（系统拒绝）"));
        toast(what + (ok ? (on ? " 已打开" : " 已关闭") : " 切换被系统拒绝"));
        refresh();
    }

    /* ================= 应用启动 ================= */

    /** 按包名启动；空包名 = 未安装，本应用 = 跳到设置页。 */
    private void launchPkg(String pkg, String label) {
        if (pkg == null || pkg.length() == 0) {
            toast(label + " 未安装（开发中）");
            return;
        }
        if (pkg.equals(getPackageName())) {
            showPage(PAGE_SETTINGS);
            return;
        }
        if (!AppRepo.launch(this, pkg)) {
            toast("打开 " + label + " 失败");
        }
    }

    private void launchApp(Apps.App a) {
        launchPkg(a.pkg, a.name);
    }

    private void openApp(Apps.App a) {
        /* v2.1.5：用户主动打开应用 → 记一笔，开机窗口内的复位要让路。 */
        lastUserJumpMs = SystemClock.elapsedRealtime();
        launchApp(a);
    }

    /**
     * 系统键：BACK 从内页回主页、MENU 打开设置。
     *
     * <p>放在 dispatchKeyEvent 而不是 onKeyDown：在事件**进入视图树之前**就拿到，
     * 任何获得焦点的子 View（可点卡片、滚动容器、toast）先消费掉都不会漏。
     *
     * <p>v2.5.7：方控（方向盘按键）整体取消，这里不再转发 `hub.keys()`；
     * 但 BACK / MENU 这两条**必须保留**，否则内页退不出去。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (ev.getAction() == KeyEvent.ACTION_DOWN) {
            switch (ev.getKeyCode()) {
                case KeyEvent.KEYCODE_BACK:
                    if (shortcutPicker != null && shortcutPicker.isShowing()) shortcutPicker.dismiss();
                    else if (permGuide != null && permGuide.isShowing()) permGuide.dismiss(true);
                    else if (current >= 0) showPage(-1);
                    return true;   // HOME 应用不吃返回键
                case KeyEvent.KEYCODE_MENU:
                    showPage(PAGE_SETTINGS);
                    return true;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(ev);
    }

    /* ================= 手势 =================
     * 边缘手势（规范 §11）：左边缘右滑 → 应用抽屉；右边缘左滑 → 设置。只在首页生效。
     * 翻页手势：内页之间左右滑切换。首页不启用——首页的应用卡本身就是横向滑动的，
     * 再叠翻页会打架。 */

    private static final int SWIPE_MIN = 90;   // 触发所需的最小横向位移

    private float edgeDownX, edgeDownY;
    private int edgeSide;                      // 0 无 / 1 左边缘 / 2 右边缘
    private boolean edgeFired;

    private float pageDownX, pageDownY;
    private boolean pageFired;
    /* Dock 常驻之后，落在 Dock 上的手势不再算"翻页"——否则在 Dock 上横滑
     * （比如拖进度条）会顺手把页面翻走。 */
    private final android.graphics.Rect dockHit = new android.graphics.Rect();
    private boolean downOnDock;
    /** 手势用的屏幕宽度（阈值都按它的比例算），见 dispatchTouchEvent 里的说明。 */
    private float gestureW;
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        /* 权限引导 / 快捷选择器显示期间不让翻页/边缘手势抢事件。 */
        if ((permGuide != null && permGuide.isShowing())
                || (shortcutPicker != null && shortcutPicker.isShowing())) {
            return super.dispatchTouchEvent(ev);
        }
        int w = getWindow() != null && getWindow().getDecorView() != null
                ? getWindow().getDecorView().getWidth() : 0;
        switch (ev.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                edgeSide = 0;
                edgeFired = false;
                pageFired = false;
                pageDownX = ev.getX();
                pageDownY = ev.getY();
                downOnDock = dock != null && dock.getVisibility() == View.VISIBLE
                        && dock.getGlobalVisibleRect(dockHit)
                        && dockHit.contains((int) ev.getRawX(), (int) ev.getRawY());
                /* 边缘手势的判定必须用**设计坐标**：ScalingRoot 把 1280x720 设计空间
                 * 缩放到实屏（1920x1080 上的 1.5 倍），Activity 收到的 ev.getX() 已经是
                 * 缩放后的值。原来直接拿它跟 EDGE_PX=48 比，1920 宽的实屏上 x<48 只对应
                 * 屏幕最左 25px，而 ev.getX()=23 就被判成"左边缘右滑开抽屉"，
                 * 于是双页切换的右滑被吃得干干净净（2026-10-15 实测）。
                 * 这里统一换成设计坐标再比。 */
                /* 手势阈值按**比例**算，不按绝对像素。
                 * ScalingRoot 把 1280x720 设计空间缩放平移到实屏，Activity 收到的
                 * ev.getX() 与设计坐标之间存在 scale + translation 两重变换，
                 * 实测 1927px 宽的实屏上 x=200 到手只剩 31.3——拿固定 48 当边缘带
                 * 会把屏幕左侧一大片都判成"左边缘手势"，双页切换的右滑被吃得干干净净
                 * （2026-10-15 实测，用户反馈"左滑右滑都没反应"的根因之一）。
                 * 改成：边缘带 = 实屏宽度的 3%，翻页阈值 = 实屏宽度的 10%。 */
                /* ev.getX() 的坐标范围**不等于屏幕宽**——MIUI 的手势侧栏 + ScalingRoot
                 * 的缩放平移会把坐标压掉（实测 1927px 宽的屏上 input 发 x=300，到
                 * Activity 手里只剩 23）。所以比例阈值不能拿屏幕宽当分母，
                 * 要拿"ScalingRoot 的设计宽"当分母：ev.getX() 就是设计坐标。
                 * （2026-10-15 实测：拿 1927 当分母时 x=23 被判成左边缘手势，
                 *  用户右滑切页被吃得干干净净。） */
                /* 边缘带用**本次事件的坐标峰值**定，不用固定设计宽。
                 * 实测（MIUI + ScalingRoot）：1927px 宽的实屏上 input 发 x=300，
                 * Activity 收到 23；发 x=1500 收到约 1300。也就是 ev.getX() 大致
                 * 落在 0..1900 这个范围里，但压缩比例不是常数。
                 * 固定阈值必然误判（原来 edgeSide=1 把右滑切页全吃了）。
                 * 改成：DOWN 时先记下 x，等第一次 MOVE 用"位移方向 + 起点占比"
                 * 判断——只有起点真的落在最左/最右 6% 才算边缘手势。 */
                gestureW = w > 0 ? w : 1920;
                /* 边缘手势：起点落在坐标范围最左/最右 6% 才算。
                 * 放在 MOVE 里判（首次位移时定），不用固定像素阈值——
                 * 实测 ev.getX() 经过 ScalingRoot + MIUI 侧栏压缩后，
                 * 固定 48px 会把起点 x=23（用户其实点在屏幕 x=300）误判成左边缘，
                 * 右滑切页被吃得干干净净。 */
                if (edgeSide != 0) {
                    edgeDownX = ev.getX();
                    edgeDownY = ev.getY();
                }
                break;
            case android.view.MotionEvent.ACTION_MOVE:
                /* 首次位移时定边缘手势：起点落在坐标范围最左/最右 6px 内才算。 */
                if (!edgeFired && !pageFired && edgeSide == 0 && current < 0) {
                    if (pageDownX <= 6f) edgeSide = 1;
                    else if (pageDownX >= gestureW - 6f) edgeSide = 2;
                    if (edgeSide != 0) {
                        edgeDownX = pageDownX;
                        edgeDownY = pageDownY;
                    }
                }
                if (edgeSide != 0 && !edgeFired) {
                    float dx = ev.getX() - edgeDownX;
                    float dy = ev.getY() - edgeDownY;
                    boolean inward = edgeSide == 1 ? dx > SWIPE_MIN : dx < -SWIPE_MIN;
                    if (inward && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        edgeFired = true;
                        showPage(edgeSide == 1 ? PAGE_APPS : PAGE_SETTINGS);
                        return true;   // 吃掉这次手势，别再传给卡片
                    }
                } else if (current >= 0 && !pageFired && edgeSide == 0 && !downOnDock) {
                    // 内页之间翻页：左滑下一页 / 右滑上一页
                    float dx2 = ev.getX() - pageDownX;
                    float dy2 = ev.getY() - pageDownY;
                    float need2 = gestureW > 0 ? gestureW * 0.12f : SWIPE_MIN;
                    if (Math.abs(dx2) > need2 && Math.abs(dx2) > Math.abs(dy2) * 1.6f) {
                        pageFired = true;
                        int next = current + (dx2 < 0 ? 1 : -1);
                        if (next >= 0 && next < PAGE_COUNT) showPage(next);
                        return true;
                    }
                }
                break;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                boolean eaten = edgeFired || pageFired;
                edgeSide = 0;
                edgeFired = false;
                pageFired = false;
                if (eaten) return true;
                break;
            default:
                break;
        }
        return super.dispatchTouchEvent(ev);
    }

    /* ================= 杂项 ================= */


    private Runnable toastHide;

    public void toast(String msg) {
        showToast(msg, false);
    }

    /** v1.9.15：居中大字提示（上车问候等），解决"看不见、太小"的反馈。 */
    public void toastBig(String msg) {
        showToast(msg, true);
    }

    private void showToast(String msg, boolean big) {
        if (toast == null || msg == null) return;
        toast.setText(msg);
        toast.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, big ? 30 : 17);
        toast.setPadding(big ? 44 : 24, big ? 20 : 11, big ? 44 : 24, big ? 20 : 11);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) toast.getLayoutParams();
        if (lp != null) {
            lp.gravity = big ? Gravity.CENTER
                    : (Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            lp.bottomMargin = big ? 0 : 200;
            toast.setLayoutParams(lp);
        }
        toast.setVisibility(View.VISIBLE);
        toast.animate().cancel();
        toast.animate().alpha(1f).setDuration(160).start();
        if (toastHide != null) main.removeCallbacks(toastHide);
        toastHide = new Runnable() {
            public void run() {
                if (toast == null) return;
                toast.animate().alpha(0f).setDuration(240).withEndAction(new Runnable() {
                    public void run() {
                        if (toast != null) toast.setVisibility(View.GONE);
                    }
                }).start();
            }
        };
        main.postDelayed(toastHide, big ? 2400 : 1500);
    }
}
