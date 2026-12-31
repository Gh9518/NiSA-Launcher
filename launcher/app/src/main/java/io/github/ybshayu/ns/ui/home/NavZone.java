package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.ui.IconAssets;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.LaneStripView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.StrokeTextView;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 主页右上「巡航 / 导航」区（v1.0.47：放大至 818×355 区域）。
 *
 * <p>版式与原作者 v1.0.3 的信息页导航区一致，只是整体缩放进主页右列上半：
 * <pre>
 *   左列 300 宽：红绿灯条（72）+ 车道卡（车道行 64 / 路况条 26 / 建议车道 16）
 *   右列 502 宽：大导航条（图标框 104，动作 34 号白字深描边，距离/剩余 20 号）
 *                + 下方居中的电子眼红条（21 号，红边玻璃）
 * </pre>
 *
 * <p>导航 / 巡航 / 空闲三态由 {@link #navVisibility} 状态机决定；
 * 车道卡、红绿灯、路况条、电子眼卡每帧照常更新。
 */
public class NavZone extends FrameLayout {

    public interface Listener {
        void onOpenNav();
    }

    /* ---------- v1.0.47：818×355 区域内的坐标与字号（整体放大便于观看） ---------- */
    private static final int LANE_W = 316;
    private static final int RIGHT_X = 334;
    private static final int RIGHT_W = 484;

    private static final int LAMP_H = 84;
    private static final int LANE_ROW_H = 74;
    private static final int TMC_H = 28;

    private static final int TS_NAV_ACT = 38;
    private static final int TS_NAV_DIST = 22;
    private static final int TS_INFO = 23;
    private static final int TS_LANE_TIP = 18;

    private static final int ICON_BOX = 114;
    private static final int ICON_SIZE = 84;

    private final ImageView navIcon;
    /** 导航条整块（空闲时隐藏）。 */
    private final LinearLayout navStrip;
    /** 导航文字列（白字 + 深描边，原作者方案 B）。 */
    private final LinearLayout navTxt;
    /** 三行导航文字是描边控件；infoCard 在红色玻璃底上，仍是普通 TextView。 */
    private final StrokeTextView navAct, navDist, navRemain;
    private final TextView infoCard;
    private final TrafficSignalStrip lamp;
    private final LinearLayout leftStack;
    private final LinearLayout laneBox;
    private final LaneStripView laneRow;
    private final TextView laneTip;
    private final TmcBarView tmcBar;

    private Listener listener;
    private int lastNavIconRes = Integer.MIN_VALUE;
    private int lastTmcHash = Integer.MIN_VALUE;

    public NavZone(Context c) {
        super(c);

        /* ---- 左列：红绿灯条 + 车道卡（原作者竖列收拢） ---- */
        leftStack = Ui.col(c);
        addView(leftStack, Ui.flpm(LANE_W, LinearLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL, 0, 0, 0, 0));
        lamp = new TrafficSignalStrip(c);
        lamp.setVisibility(GONE);
        leftStack.addView(lamp, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT, LAMP_H));

        laneBox = Ui.col(c);
        laneBox.setGravity(Gravity.CENTER_HORIZONTAL);
        laneBox.setBackground(Ui.glass(16f, Palette.card(), Palette.CARD_BD));
        laneBox.setPadding(14, 10, 14, 10);
        laneBox.setVisibility(GONE);

        laneRow = new LaneStripView(c);
        laneRow.setIconSize(64f, 1f);
        laneBox.addView(laneRow, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                LANE_ROW_H, 0, 0, 0, 0, 0));

        tmcBar = new TmcBarView(c);
        laneBox.addView(tmcBar, Ui.lpm(LinearLayout.LayoutParams.MATCH_PARENT,
                TMC_H, 0, 0, 6, 0, 0));

        /* v1.0.47：导航建议车道文字用琥珀金高亮芯片，与推荐车道箭头/底块一致。 */
        laneTip = Ui.text(c, "", TS_LANE_TIP, Palette.laneAdvColor(), true);
        laneTip.setBackground(Ui.glass(10f, Palette.alpha(Palette.laneAdvColor(), 0x1E),
                Palette.alpha(Palette.laneAdvColor(), 0x55)));
        laneTip.setPadding(10, 4, 10, 4);
        laneBox.addView(laneTip, Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));

        leftStack.addView(laneBox, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        /* ---- 右列：大导航条 + 电子眼红条 ---- */
        LinearLayout rightStack = Ui.col(c);
        addView(rightStack, Ui.flpm(RIGHT_W, LinearLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL, RIGHT_X, 0, 0, 0));

        LinearLayout nav = Ui.row(c);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout navIconBox = Ui.frame(c);
        navIconBox.setBackground(Ui.glass(22f, Palette.card(), Palette.CARD_BD));
        navIcon = new ImageView(c);
        navIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        navIcon.setImageResource(IconAssets.hero(9));
        navIconBox.addView(navIcon, Ui.flGravity(ICON_SIZE, ICON_SIZE, Gravity.CENTER));
        nav.addView(navIconBox, Ui.lpm(ICON_BOX, ICON_BOX, 0, 0, 0, 14, 0));

        navTxt = Ui.col(c);
        navTxt.setGravity(Gravity.CENTER_VERTICAL);
        /* 方案 B：白字 + 深色实心描边（原作者拍板，Google Maps 标注风格）。
         * 副文字用 85% 白填充色而不是 View alpha（避免连描边一起淡化）。 */
        navAct = strokeText(c, "未在导航", TS_NAV_ACT, true, 0xFFFFFFFF);
        navAct.setSingleLine(true);
        navAct.setEllipsize(android.text.TextUtils.TruncateAt.END);
        navTxt.addView(navAct);
        navDist = strokeText(c, "点击进入导航", TS_NAV_DIST, false, 0xD9F2F5F9);
        navDist.setSingleLine(true);
        navDist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        navTxt.addView(navDist, Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));
        navRemain = strokeText(c, "", TS_NAV_DIST, false, 0xD9F2F5F9);
        navRemain.setSingleLine(true);
        navRemain.setEllipsize(android.text.TextUtils.TruncateAt.END);
        navRemain.setVisibility(GONE);
        navTxt.addView(navRemain, Ui.lpm(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0, 0, 4, 0, 0));
        nav.addView(navTxt, Ui.lpm(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f, 18, 0, 0, 0));

        nav.setClickable(true);
        nav.setFocusable(true);
        nav.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onOpenNav();
            }
        });
        navStrip = nav;
        rightStack.addView(navStrip, Ui.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        /* ---- 电子眼 / 巡航信息红条（右列下方水平居中） ---- */
        infoCard = Ui.shadowText(c, "", TS_INFO, Palette.TX, true);
        infoCard.setBackground(Ui.glass(14f, 0x59FF3B30, Palette.RED));
        infoCard.setPadding(22, 11, 22, 11);
        infoCard.setVisibility(GONE);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = 10;
        ilp.gravity = Gravity.CENTER_HORIZONTAL;
        rightStack.addView(infoCard, ilp);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /**
     * 导航 / 巡航 / 空闲三态 + 车道 + 红绿灯 + 路况 + 电子眼。
     *
     * <p>导航条（大图标 + 路名那块）由状态机控制可见性 ——「进入看内容、退出看车动」：
     * <ul>
     *   <li>没开高德 → 从未激活 → 整块隐藏（不再出现「未导航 / 巡航中」占位）</li>
     *   <li>行驶中广播断流 → <b>不消失</b>（车还在动就保持最后一帧）</li>
     *   <li>车停满 10 秒 / 熄火 / 断流 3 分钟且高德明确非巡航 → 隐藏</li>
     * </ul>
     * 车道卡、红绿灯卡、路况条、电子眼卡的判据一个都没动，都在本方法末尾每帧执行。
     */
    public void updateNav(DataHub hub) {
        if (!userEnabled) return;          // 用户关掉了这一页的导航信息
        DataHub.Guide g = hub.guide;
        boolean navigating = hub.navigating();

        /* ---- 导航条：可见性 / 陈旧淡化，由状态机决定 ---- */
        int vis = navVisibility(hub, g);
        navStrip.setVisibility(vis < 0 ? GONE : VISIBLE);
        navStrip.setAlpha(vis == 0 ? 0.7f : 1f);

        if (vis > 0 && navigating) {
            boolean arriving = g.icon == 15;
            String dis = fmtDis(g.segRemainDis);
            if (arriving) {
                setNavIcon(IconAssets.hero(9));
                Ui.setText(navAct, "即将到达 " + n(g.nextRoad));
                Ui.setText(navDist, dis.length() > 0 ? "前方 " + dis : "");
            } else {
                int navI = g.newIcon >= 0 ? g.newIcon : g.icon;
                int rb = IconAssets.roundabout(navI, g.roundaboutNum);
                if (rb != 0) {
                    /* 环岛出口：RoundaboutPainter 绘制 */
                    setNavIconBitmap(io.github.ybshayu.ns.ui.RoundaboutPainter.bitmap(
                            g.roundaboutNum, navIconSizePx(), navIconTint()));
                } else {
                    setNavIcon(IconAssets.hero(navI));
                }
                String rbTxt = IconPaths.roundaboutText(navI, g.roundaboutNum);
                Ui.setText(navAct, "进入 " + n(g.nextRoad) + (rbTxt.length() > 0 ? " · " + rbTxt : ""));
                StringBuilder sb = new StringBuilder();
                if (dis.length() > 0) sb.append("前方 ").append(dis);
                if (n(g.curRoad).length() > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append(g.curRoad);
                }
                if (n(g.nextNextRoad).length() > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append("随后 · ").append(g.nextNextRoad);
                }
                Ui.setText(navDist, sb.toString());
            }
        } else if (vis > 0) {
            /* 巡航态：有路名才更新；没有就保留上一帧，绝不写「未导航」占位。 */
            String road = g.cruiseRoadFresh() && n(g.cruiseRoad).length() > 0
                    ? g.cruiseRoad : n(g.curRoad);
            if (road.length() > 0) {
                setNavIcon(IconAssets.hero(9));
                Ui.setText(navAct, road);
                Ui.setText(navDist, "巡航中");
            }
        }

        if (vis > 0) {
            String rt = routeRemainText(g);
            Ui.setText(navRemain, rt);
            navRemain.setVisibility(navigating && rt.length() > 0 ? VISIBLE : GONE);
        }

        /* ---- 以下四项与导航条无关：无论导航条显不显示，每帧都要跑 ---- */
        setInfoCard(cameraTip(hub));
        updateLanes(hub);
        updateLamp(hub);
        /* v1.0.34：路况条不再只在 navigating 时更新，巡航下若 13011 到达同样显示。 */
        updateTmc(hub);
        syncLeftStack();

        /* v1.0.32：10 秒一条导航区诊断，真机「红绿灯/路口不提示」时可直接分辨
         * 是设置开关关闭、广播未到达、还是状态机/判据未命中。
         * v1.0.35：补 KEY_TYPE 帧数/距今秒数，一次日志即可区分「车机未广播」与「判据未命中」。 */
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastNavUiLogAt >= 10000L) {
            lastNavUiLogAt = now;
            synchronized (hub.tl) {
                hub.logPublic("NAVUI", "启用=" + userEnabled + " 导航条=" + vis
                        + " 导航=" + navigating + " 行驶=" + hub.driving()
                        + " 巡航态=" + (g.amapState == 40 && now - g.amapStateAt < AMAP_STATE_WINDOW_MS)
                        + " 引导新鲜=" + g.fresh() + " 巡航路=" + n(g.cruiseRoad)
                        + " 灯条=" + (lamp.isVisible() ? "显示" : "隐藏")
                        + " 单灯=" + hub.tl.status + "/" + hub.tl.leftNow()
                        + " 多灯=" + hub.tlMultiVisible()
                        + " 车道=" + laneRow.getLaneCount()
                        + " 路况=" + (tmcBar.getVisibility() == VISIBLE ? "显示" : "隐藏")
                        + " 建议=" + (laneTip.getVisibility() == VISIBLE ? "有" : "无")
                        + " 电子眼=" + (infoCard.getVisibility() == VISIBLE ? "有" : "无")
                        + " 巡航灯帧=" + hub.cruiseLightFrames
                        + " 帧[60073=" + hub.keyTypeStat(60073)
                        + " 12205=" + hub.keyTypeStat(12205)
                        + " 13011=" + hub.keyTypeStat(13011)
                        + " 13012=" + hub.keyTypeStat(13012)
                        + " 10019=" + hub.keyTypeStat(10019) + "]");
            }
        }
    }

    private long lastNavUiLogAt;

    /* ================= 导航条可见性状态机（原作者 v2.4.0） ================= */

    private static final int ST_IDLE = 0, ST_ACTIVE = 1;
    /** 内容陈旧阈值（与 Guide.fresh 的 30 秒对齐）：超过就淡化。 */
    private static final long STALE_AFTER_MS = 30000L;
    /** 车停多久才判退出（避免红灯 60 秒就把导航条收掉）。 */
    private static final long STOP_EXIT_MS = 10000L;
    /** v1.0.34：巡航态（高德仍报 40）临时停车的退出阈值，避免停车时巡航条偶尔消失。 */
    private static final long CRUISE_STOP_EXIT_MS = 180000L;
    /** 强退兜底：断流 3 分钟 + 高德明确说不在导航/巡航。 */
    private static final long HARD_EXIT_MS = 180000L;
    /** 低于这个车速算「没在动」。 */
    private static final int MOVE_KMH = 3;
    /** 10019 状态帧有效期（导航 15 / 巡航 40 共用）。 */
    private static final long AMAP_STATE_WINDOW_MS = 60000L;

    /* 用户在设置里关掉「显示导航/巡航信息」时整块不显示也不刷新。 */
    private boolean userEnabled = true;

    /** 设置页开关：整块导航区（导航条 + 红绿灯 + 车道 + 路况 + 电子眼）是否显示。 */
    public void setUserEnabled(boolean on) {
        userEnabled = on;
        if (!on) hideAll();
    }

    /** 关闭时把所有子块收掉（否则会停在最后一次可见的状态）。 */
    private void hideAll() {
        navStrip.setVisibility(GONE);
        lamp.setVisibility(GONE);
        lamp.hide();
        infoCard.setVisibility(GONE);
        laneBox.setVisibility(GONE);
        tmcBar.hide();
        tmcBar.setVisibility(GONE);
        navRemain.setVisibility(GONE);
        laneRow.setLanes(null);
        lastTmcHash = Integer.MIN_VALUE;
        navState = ST_IDLE;
        stoppedSince = 0;
        syncLeftStack();
    }

    /** 壁纸上半屏偏亮时切深色（方案 B 白字描边后为空操作，保留供 Activity 调用）。 */
    private boolean textLight;

    public void setTextLight(boolean light) {
        textLight = light;
    }

    /**
     * 导航文字 = 白字 + 深色实心描边（原作者方案 B）。
     * 描边功率：主行 3px、副行 2px（设计空间），描边色 0xFF080C12。
     */
    private StrokeTextView strokeText(Context c, String s, float px, boolean bold, int fill) {
        StrokeTextView t = new StrokeTextView(c);
        t.setText(s);
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
        t.setTextColor(fill);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setIncludeFontPadding(false);
        t.setStroke(0xFF080C12, bold ? 3f : 2f);
        return t;
    }

    private int navState = ST_IDLE;
    private long lastContentAt;
    private long stoppedSince;

    /**
     * 导航条可见性：「进入看内容，退出看车动」。
     *
     * @return -1 = 隐藏；0 = 保持但陈旧（文字不动、alpha 0.7）；1 = 新鲜，照常更新文字
     */
    private int navVisibility(DataHub hub, DataHub.Guide g) {
        long now = android.os.SystemClock.elapsedRealtime();

        boolean hasNav = g.fresh() && (g.icon > 0 || g.routeRemainDis > 0);
        boolean hasCruise = g.cruiseRoadFresh() && g.cruiseRoad != null && g.cruiseRoad.length() > 0;
        /* 10019 的显式状态作为第三路进入条件：只认 15(导航中)，不再认 40(巡航)。 */
        boolean amapActive = g.amapState == 15
                && now - g.amapStateAt < AMAP_STATE_WINDOW_MS;
        boolean hasContent = hasNav || hasCruise || amapActive;

        boolean moving = hub.car.speed >= MOVE_KMH
                || (g.fresh() && g.curSpeed >= MOVE_KMH);
        boolean accOff = hub.car.updatedMs > 0 && !hub.car.acc;

        if (hasContent) {
            navState = ST_ACTIVE;
            lastContentAt = now;
            stoppedSince = 0;
            return 1;
        }
        if (navState == ST_IDLE) return -1;

        /* 高德 10019 仍报巡航(40)：只用于维持已激活的巡航条，不作首次进入条件，
         * 避免启动头两分钟没推路名时出现「未在导航」占位（原作者 v2.8.0 约束）。 */
        boolean amapCruising = g.amapState == 40 && now - g.amapStateAt < AMAP_STATE_WINDOW_MS;

        /* ---- 已激活但没有新内容：先看车还动不动 ---- */
        if (accOff) {
            navState = ST_IDLE;
            stoppedSince = 0;
            return -1;
        }
        if (moving) {
            stoppedSince = 0;               // 车在动 → 保持，不因广播断流消失
        } else {
            if (stoppedSince == 0) stoppedSince = now;
            long stopLimit = amapCruising ? CRUISE_STOP_EXIT_MS : STOP_EXIT_MS;
            if (now - stoppedSince >= stopLimit) {
                navState = ST_IDLE;
                stoppedSince = 0;
                return -1;
            }
        }

        /* 强退兜底：断流够久，且高德明确报了「不在导航也不在巡航」。 */
        boolean amapSaysOff = g.amapState >= 0 && g.amapState != 15 && g.amapState != 40
                && now - g.amapStateAt < AMAP_STATE_WINDOW_MS;
        if (now - lastContentAt >= HARD_EXIT_MS && amapSaysOff) {
            navState = ST_IDLE;
            stoppedSince = 0;
            return -1;
        }

        /* 巡航停车期间不淡化：路名仍有效，只因高德暂停推送而陈旧。 */
        return now - lastContentAt >= STALE_AFTER_MS && !amapCruising ? 0 : 1;
    }

    private void setNavIcon(int res) {
        if (res != lastNavIconRes) {
            lastNavIconRes = res;
            navIcon.setImageBitmap(null);
            navIcon.setImageResource(res);
        }
    }

    private void setNavIconBitmap(android.graphics.Bitmap bmp) {
        lastNavIconRes = -1;
        navIcon.setImageBitmap(bmp);
    }

    /** 环岛位图尺寸：跟随 navIcon 的布局尺寸（首帧后有效；首帧前用 200 缺省）。 */
    private int navIconSizePx() {
        int s = navIcon.getWidth();
        return s > 0 ? s : 200;
    }

    private int navIconTint() {
        return Palette.TX;
    }

    private static String fmtDis(int m) {
        if (m <= 0) return "";
        return m >= 1000 ? String.format(java.util.Locale.US, "%.1fkm", m / 1000.0) : m + "m";
    }

    /** 全程剩余：「剩余 59.8km · 预计 58 分钟」；没有数据返回空串。 */
    private static String routeRemainText(DataHub.Guide g) {
        if (g == null || g.routeRemainDis <= 0) return "";
        String dist = fmtDis(g.routeRemainDis);
        StringBuilder sb = new StringBuilder("剩余 ").append(dist);
        if (g.routeRemainTime > 0) {
            sb.append(" · 预计 ").append(Math.max(1, g.routeRemainTime / 60)).append(" 分钟");
        }
        return sb.toString();
    }

    private static String n(String s) {
        return s == null ? "" : s;
    }

    private int laneTipColor;

    private void updateLanes(DataHub hub) {
        int adv = Palette.laneAdvColor();
        laneRow.setColors(Palette.laneColor(), adv, 0x2EFFFFFF);
        if (adv != laneTipColor) {
            laneTipColor = adv;
            laneTip.setTextColor(adv);
            laneTip.setBackground(Ui.glass(10f, Palette.alpha(adv, 0x1E),
                    Palette.alpha(adv, 0x55)));
        }
        laneRow.setLanes(hub.laneVisible() ? hub.lanes : null);
        laneBox.setVisibility(laneRow.getLaneCount() > 0 ? VISIBLE : GONE);
        String recommendation = laneRow.getRecommendation();
        Ui.setText(laneTip, recommendation);
        laneTip.setVisibility(recommendation.length() > 0 ? VISIBLE : GONE);
    }

    private void updateLamp(DataHub hub) {
        lamp.update(hub);
    }

    /** v1.0.34：巡航态也允许显示 13011 路况条，不再把 navigating 当唯一门槛。 */
    private void updateTmc(DataHub hub) {
        DataHub.Tmc t = hub.tmc;
        if (!hub.driving() || !t.fresh() || !t.enabled || t.segs == null || t.segs.length == 0) {
            hideTmc();
            return;
        }
        int n = t.segs.length;
        int h = t.residualDis;
        for (int i = 0; i < n; i++) {
            DataHub.TmcSeg seg = t.segs[i];
            h = h * 31 + seg.status * 7 + seg.percent * 13 + seg.number;
        }
        if (h == lastTmcHash) {
            tmcBar.setVisibility(VISIBLE);
            return;
        }
        lastTmcHash = h;
        int[] st = new int[n];
        float[] ra = new float[n];
        float sum = 0f;
        int worst = 0;
        for (int i = 0; i < n; i++) {
            DataHub.TmcSeg seg = t.segs[i];
            st[i] = seg.status;
            ra[i] = seg.percent > 0 ? seg.percent : Math.max(1, seg.distance);
            sum += ra[i];
            if (seg.status >= 1 && seg.status <= 4 && seg.status > worst) worst = seg.status;
        }
        if (sum <= 0f) {
            hideTmc();
            return;
        }
        tmcBar.setVisibility(VISIBLE);
        tmcBar.setSegments(st, ra, tmcTip(worst, t.residualDis));
    }

    private void hideTmc() {
        tmcBar.hide();
        tmcBar.setVisibility(GONE);
        lastTmcHash = Integer.MIN_VALUE;
    }

    private void syncLeftStack() {
        boolean hasLamp = lamp.getVisibility() == VISIBLE;
        setTopMargin(laneBox, hasLamp ? 10 : 0);
    }

    private void setTopMargin(View view, int margin) {
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) view.getLayoutParams();
        if (params.topMargin == margin) return;
        params.topMargin = margin;
        view.setLayoutParams(params);
    }

    private static String tmcTip(int worst, int residualDis) {
        String kind = worst >= 3 ? "前方拥堵" : worst == 2 ? "前方缓行" : "一路畅通";
        String d = fmtDis(residualDis);
        return d.length() > 0 ? d + " · " + kind : kind;
    }

    private void setInfoCard(String text) {
        if (text == null || text.length() == 0) {
            if (infoCard.getVisibility() != GONE) {
                infoCard.setText("");
                infoCard.setVisibility(GONE);
            }
            return;
        }
        if (!text.equals(infoCard.getText().toString())) infoCard.setText(text);
        infoCard.setVisibility(VISIBLE);
    }

    /** 原作者版电子眼红条：车速 · 前方测速/监控/电子眼 + 距离 + 限速。 */
    private static String cameraTip(DataHub hub) {
        DataHub.Guide g = hub.guide;
        if (!hub.driving()) return "";
        if (!g.cameraFresh() && g.curSpeed < 0) return "";
        StringBuilder sb = new StringBuilder();
        if (g.curSpeed >= 0) sb.append("车速 ").append(g.curSpeed);
        if (g.cameraFresh()) {
            if (sb.length() > 0) sb.append(" · ");
            String kind;
            if (g.cameraType == 1015) kind = "前方测速";
            else if (g.cameraType == 1017) kind = "前方监控";
            else kind = "前方电子眼";
            sb.append(kind);
            String cd = fmtDis(g.cameraDist);
            if (cd.length() > 0) sb.append(' ').append(cd);
            if (g.limitedSpeed > 0) sb.append(" · 限速").append(g.limitedSpeed);
        }
        return sb.toString();
    }
}
