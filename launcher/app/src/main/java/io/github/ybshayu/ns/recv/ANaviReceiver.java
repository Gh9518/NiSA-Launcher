package io.github.ybshayu.ns.recv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import io.github.ybshayu.ns.data.DataHub;
import io.github.ybshayu.ns.data.TrafficSignal;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * AUTONAVI_STANDARD_BROADCAST_SEND dispatcher.
 *
 * Verified against the 0910 real-car log:
 *   60073  traffic light  {dir, greenLightLastSecond, redLightCountDownSeconds,
 *                          trafficLightStatus, waitRound}
 *   10001  nav guide      {CUR_ROAD_NAME, CUR_SPEED, ICON, NEW_ICON,
 *                          NEXT_ROAD_NAME, NEXT_SEG_REMAIN_DIS/TIME,
 *                          ROUTE_REMAIN_DIS/TIME, LIMITED_SPEED, CAMERA_*}
 *   13012  lane guidance  {EXTRA_DRIVE_WAY = {"drive_way_info":[
 *                          {drive_way_number, trafficLaneType,
 *                           trafficLaneAdvised, ...}]}}
 */
public class ANaviReceiver extends BroadcastReceiver {

    public static final String ACTION = "AUTONAVI_STANDARD_BROADCAST_SEND";

    /**
     * v1.0.26：修改版高德（包名 com.autonavi.amapautp.yh）巡航红绿灯广播。
     * extra {@code data} 是 JSON 字符串：{@code {"ts":毫秒,"lights":[{direction,status,
     * countdown,waitNum,showType}]}}；标准版高德巡航时不发红绿灯，只有这条链路有数据。
     * 方向枚举（该协议实测核对）：1=左 2=直 3=右；灯色：0=红 1=绿。
     */
    public static final String ACTION_CRUISE_LIGHT = "NAVITOOL_CRUISE_TRAFFIC_LIGHTS";

    private static final int KEY_TRAFFIC_LIGHT = 60073;
    private static final int KEY_GUIDE = 10001;
    private static final int KEY_LANE = 13012;
    // v3.3.3: TMC segment (traffic on the route ahead) - arrives 25~60 times a
    // minute while navigating and was previously dropped entirely
    private static final int KEY_TMC = 13011;
    // v2.6.0 (verified in the 0910/0911 real-car probe logs):
    // 60021 cruise road name {curRoadName} - pushed while cruising only
    // 10019 Amap state machine {EXTRA_STATE} - 40 = cruising, 15 = navigating
    private static final int KEY_CRUISE_ROAD = 60021;
    private static final int KEY_AMAP_STATE = 10019;
    /** v1.0.47：巡航高频帧（实测 55~60 帧/分钟），探测其是否携带红绿灯字段。 */
    private static final int KEY_CRUISE_INFO = 12205;

    private final DataHub hub;

    // v3.5.4: raw-frame sampling. The parsed fields are only as good as the
    // guessed field names - the 60073 "dir" semantics are STILL unproven and
    // the 13012 disabled-frame shape is unknown, so both payloads land in the
    // log (throttled) for debugging.
    private long lastTlRawAt, lastLaneRawAt;
    private long lastCruiseRawAt, lastUnknownRawAt, lastCruiseRoadRawAt;
    private long lastCruiseInfoRawAt;

    public ANaviReceiver(DataHub hub) {
        this.hub = hub;
    }

    private static String dumpExtras(Intent it) {
        try {
            android.os.Bundle b = it.getExtras();
            if (b == null) return "null";
            StringBuilder sb = new StringBuilder();
            for (String k : b.keySet()) {
                if (sb.length() > 0) sb.append(' ');
                String s = String.valueOf(b.get(k));
                if (s.length() > 80) s = s.substring(0, 80) + "..";
                sb.append(k).append('=').append(s);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "dump:" + t;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        /* v1.0.26：修改版高德巡航红绿灯（独立 action）。 */
        if (ACTION_CRUISE_LIGHT.equals(intent.getAction())) {
            handleCruiseLights(intent);
            return;
        }
        int keyType = intExtra(intent, "KEY_TYPE", -1);
        /* v1.0.25: KEY_TYPE 缺失/类型异常时按载荷字段兜底识别，避免整类帧被 -1 丢弃。 */
        if (keyType == -1) keyType = inferKeyType(intent);
        hub.countKeyType(keyType);   // 60s histogram in FlightLog
        if (keyType == -1) {
            /* v1.0.26：完全不认识的帧抽样落日志，便于核对高德实际协议。 */
            long now = SystemClock.elapsedRealtime();
            if (now - lastUnknownRawAt > 15000) {
                lastUnknownRawAt = now;
                hub.logPublic("TL", "未知帧 " + dumpExtras(intent));
            }
            return;
        }
        if (keyType == KEY_TRAFFIC_LIGHT) {
            // v3.5.4: raw 60073 sample (max once per 5 s - the frame itself
            // arrives at most ~13/min) for the dir-semantics evidence drive
            long now = SystemClock.elapsedRealtime();
            if (now - lastTlRawAt > 5000) {
                lastTlRawAt = now;
                hub.logPublic("TL", "原始 " + dumpExtras(intent));
            }
            /* v1.0.26：定制高德把多方向数组塞进 60073（lightsData / clearLights），
             * 这一帧就按多方向处理，不再用它的单灯兼容字段覆盖单灯状态。 */
            if (handleMultiPayload(intent)) return;
            // v3.3.3: tolerant extras. getIntExtra returned the default
            // (-1 = "no light") whenever the value arrived as a string, which
            // actively blanked a lamp we already knew about.
            hub.updateTrafficLight(
                    intExtra(intent, "trafficLightStatus", -1),
                    intExtra(intent, "redLightCountDownSeconds", 0),
                    intExtra(intent, "greenLightLastSecond", 0),
                    intExtra(intent, "dir", 0),
                    intExtra(intent, "waitRound", 0));
        } else if (keyType == KEY_GUIDE) {
            // v3.3.3: this Amap build delivers the usable distance in
            // SEG_REMAIN_DIS - NEXT_SEG_REMAIN_DIS stays 0 for the whole first
            // leg, which is why the banner read "前方 0m"; SEG_REMAIN_DIS
            // carries the usable distance in that case.
            int seg = intExtra(intent, "NEXT_SEG_REMAIN_DIS", -1);
            int segAlt = intExtra(intent, "SEG_REMAIN_DIS", -1);
            if (seg <= 0 && segAlt > 0) seg = segAlt;
            /* v1.9.11：个别高德版本用 65/66 表示左前/右前 */
            int icon = intExtra(intent, "ICON", -1);
            int newIcon = intExtra(intent, "NEW_ICON", -1);
            if (icon == 65) icon = 4; else if (icon == 66) icon = 5;
            if (newIcon == 65) newIcon = 4; else if (newIcon == 66) newIcon = 5;
            /* v1.9.11：CAMERA_SPEED < 20 视为无效，别拿 0/1 当限速显示 */
            int camSpeed = intExtra(intent, "CAMERA_SPEED", -1);
            if (camSpeed < 20) camSpeed = -1;
            /* v1.9.30：高德 10001 自带车辆经纬度（CAR_LATITUDE/CAR_LONGITUDE），
             * 天气跟随城市优先用它；实车是否带值由下一次日志确认。 */
            double carLat = doubleExtra(intent, "CAR_LATITUDE", Double.NaN);
            double carLon = doubleExtra(intent, "CAR_LONGITUDE", Double.NaN);
            if (!Double.isNaN(carLat) && !Double.isNaN(carLon)) {
                hub.updateCarPosition(carLat, carLon);
            }
            hub.updateGuide(
                    intent.getStringExtra("CUR_ROAD_NAME"),
                    intent.getStringExtra("NEXT_ROAD_NAME"),
                    intent.getStringExtra("NEXT_NEXT_ROAD_NAME"),
                    icon,
                    newIcon,
                    intExtra(intent, "NEXT_NEXT_TURN_ICON", -1),
                    seg,
                    intExtra(intent, "NEXT_SEG_REMAIN_TIME", -1),
                    intExtra(intent, "ROUTE_REMAIN_DIS", -1),
                    intExtra(intent, "ROUTE_REMAIN_TIME", -1),
                    intExtra(intent, "LIMITED_SPEED", 0),
                    intExtra(intent, "CAMERA_DIST", -1),
                    intExtra(intent, "CAMERA_TYPE", -1),
                    camSpeed,
                    intExtra(intent, "CUR_SPEED", -1),
                    intExtra(intent, "CAR_DIRECTION", -1),
                    intExtra(intent, "ROUTE_ALL_DIS", -1),
                    intExtra(intent, "ROUTE_ALL_TIME", -1),
                    intExtra(intent, "ROUNG_ABOUT_NUM", 0));
        } else if (keyType == KEY_LANE) {
            // v3.5.4: raw 13012 sample (max once per 10 s) - shows what the
            // disabled/invalid frames really look like
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - lastLaneRawAt > 10000) {
                lastLaneRawAt = now;
                String laneJson = intent.getStringExtra("EXTRA_DRIVE_WAY");
                hub.logPublic("LANE", "原始 " + (laneJson == null ? "null"
                        : laneJson.length() > 400 ? laneJson.substring(0, 400) + ".."
                        : laneJson));
            }
            parseLanes(intent.getStringExtra("EXTRA_DRIVE_WAY"));
        } else if (keyType == KEY_TMC) {
            parseTmc(intent.getStringExtra("EXTRA_TMC_SEGMENT"));
        } else if (keyType == KEY_CRUISE_ROAD) {
            /* v1.0.26：60021 巡航帧除路名外可能还带灯态/车速字段（各版本不同），抽样落日志。 */
            android.os.Bundle b = intent.getExtras();
            if (b != null && b.size() > 1) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastCruiseRoadRawAt > 15000) {
                    lastCruiseRoadRawAt = now;
                    hub.logPublic("TL", "60021原始 " + dumpExtras(intent));
                }
            }
            hub.updateCruiseRoad(intent.getStringExtra("curRoadName"));
        } else if (keyType == KEY_AMAP_STATE) {
            hub.updateAmapState(intExtra(intent, "EXTRA_STATE", -1));
        } else if (keyType == KEY_CRUISE_INFO) {
            handleCruiseInfo(intent);
        }
    }

    // ------------------------------------------------- v1.0.26 multi-direction lights

    /** 倒计时字段名在不同高德版本里不一致，按优先级逐个尝试。 */
    private static final String[] COUNTDOWN_KEYS = {
            "countdown", "countdownSeconds", "leftSecond", "leftSeconds",
            "remainSeconds", "seconds", "second",
            "redLightCountDownSeconds", "greenLightLastSecond"
    };

    /**
     * 60073 帧里带多方向数组（定制高德）时按多方向处理并返回 true；
     * 普通单灯帧返回 false 交给原单灯逻辑。
     */
    private boolean handleMultiPayload(Intent it) {
        android.os.Bundle b = it.getExtras();
        if (b == null) return false;
        Object clear = b.get("clearLights");
        if (clear == null) clear = b.get("EXTRA_CLEAR_LIGHTS");
        boolean cleared = truthy(clear);
        if (cleared) hub.updateTrafficLightMulti(null);
        Object ld = b.get("lightsData");
        if (ld == null) return cleared;
        /* 只有真正解析出有效多方向灯才接管这一帧；解析失败时仍回落到
         * 原作者的 60073 单灯判据，避免异常附加字段吞掉正常倒计时。 */
        return parseLightArray(ld, "dir") || cleared;
    }

    /**
     * 修改版高德（yh）巡航红绿灯：action NAVITOOL_CRUISE_TRAFFIC_LIGHTS，extra data 为 JSON。
     *
     * <p>v1.0.34：空数组 / 字段不匹配 / 单帧解析失败<b>不再立即清空</b>，交给
     * {@code tlMultiVisible()} 的 10 秒新鲜度自然过期——避免高德偶发空帧把
     * 正在倒计时的灯条直接吞掉（只认显式 clear 标记清空）。
     */
    private void handleCruiseLights(Intent it) {
        long now = SystemClock.elapsedRealtime();
        hub.cruiseLightFrames++;
        String data = null;
        try {
            data = it.getStringExtra("data");
        } catch (Throwable ignored) {
        }
        if (now - lastCruiseRawAt > 5000) {
            lastCruiseRawAt = now;
            hub.logPublic("TL", "巡航原始 " + (data == null ? "null"
                    : data.length() > 400 ? data.substring(0, 400) + ".." : data));
        }
        if (data == null || data.trim().length() == 0) return;
        try {
            JSONObject root = new JSONObject(data);
            if (truthy(root.opt("clear")) || truthy(root.opt("clearLights"))) {
                hub.updateTrafficLightMulti(null);
                return;
            }
            JSONArray arr = root.optJSONArray("lights");
            if (arr == null || arr.length() == 0) return;
            java.util.ArrayList<DataHub.MultiLight> out = parseLights(arr, "direction");
            if (out.isEmpty()) return;
            hub.updateTrafficLightMulti(out.toArray(new DataHub.MultiLight[out.size()]));
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "cruise light parse: " + t);
        }
    }

    /**
     * v1.0.47：巡航阶段 12205 高频帧的灯态探测。标准高德巡航不发 60073，
     * 但 12205 每秒到达一次；若该帧携带红绿灯字段则直接驱动灯条，
     * 否则仅按 30 秒节流落原始载荷，绝不伪造灯态。
     */
    private void handleCruiseInfo(Intent it) {
        long now = SystemClock.elapsedRealtime();
        android.os.Bundle b = it.getExtras();
        if (b == null) return;
        if (now - lastCruiseInfoRawAt > 30000L) {
            lastCruiseInfoRawAt = now;
            hub.logPublic("TL", "12205原始 " + dumpExtras(it));
        }
        Object ld = b.get("lightsData");
        if (ld == null) ld = b.get("lights");
        if (ld == null) ld = b.get("trafficLights");
        if (ld != null && parseLightArray(ld, "direction")) return;
        if (b.containsKey("trafficLightStatus") || b.containsKey("redLightCountDownSeconds")
                || b.containsKey("greenLightLastSecond")) {
            hub.updateTrafficLight(intExtra(it, "trafficLightStatus", -1),
                    intExtra(it, "redLightCountDownSeconds", 0),
                    intExtra(it, "greenLightLastSecond", 0),
                    intExtra(it, "dir", 0), intExtra(it, "waitRound", 0));
        }
    }

    /**
     * 解析 lightsData：JSON 数组字符串（或单个对象里的 lights/lightsData 数组）。
     * 字段：{@code status 0=红 1=绿}、{@code countdown}、{@code dir/direction 1=左 2=直 3=右}。
     * v1.0.34：空数组 / 解析不出灯态时保留上一帧，不主动清空。
     */
    private boolean parseLightArray(Object raw, String dirKey) {
        try {
            JSONArray arr = null;
            if (raw instanceof JSONArray) {
                arr = (JSONArray) raw;
            } else if (raw != null) {
                String s = String.valueOf(raw).trim();
                if (s.startsWith("[")) {
                    arr = new JSONArray(s);
                } else if (s.startsWith("{")) {
                    JSONObject o = new JSONObject(s);
                    arr = o.optJSONArray("lightsData");
                    if (arr == null) arr = o.optJSONArray("lights");
                }
            }
            if (arr == null || arr.length() == 0) return false;
            java.util.ArrayList<DataHub.MultiLight> out = parseLights(arr, dirKey);
            if (out.isEmpty()) return false;
            hub.updateTrafficLightMulti(out.toArray(new DataHub.MultiLight[out.size()]));
            return true;
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "lightsData parse: " + t);
            return false;
        }
    }

    /** 统一解析多方向灯数组；未知灯色跳过，倒计时按字段名容错。 */
    private static java.util.ArrayList<DataHub.MultiLight> parseLights(JSONArray arr, String dirKey) {
        java.util.ArrayList<DataHub.MultiLight> out = new java.util.ArrayList<DataHub.MultiLight>();
        for (int i = 0; i < arr.length() && out.size() < 16; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            int dir = optInt(o, -1, dirKey, "direction", "dir");
            int st = optInt(o, -1, "status");
            /* 少数定制高德直接用 60073 的 trafficLightStatus（1=红 4=绿）。 */
            int s;
            if (st >= 0) {
                /* yh 协议：0=红 1=绿；2 在其浮窗里也画绿色但含义未核实，保持中性不显示。 */
                s = st == 0 ? 1 : st == 1 ? 4 : -1;
            } else {
                int legacy = optInt(o, -1, "trafficLightStatus");
                s = legacy == 1 ? 1 : legacy == 4 ? 4 : -1;
            }
            if (s < 0) continue;
            int cd = optInt(o, -1, COUNTDOWN_KEYS);
            int d = dir == 1 ? TrafficSignal.LEFT : dir == 2 ? TrafficSignal.STRAIGHT
                    : dir == 3 ? TrafficSignal.RIGHT : TrafficSignal.UNKNOWN;
            out.add(new DataHub.MultiLight(d, s, cd > 0 ? cd : -1));
        }
        return out;
    }

    private static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).trim();
            return "true".equalsIgnoreCase(s) || "1".equals(s);
        }
        return false;
    }

    // ---------------------------------------------------------------- extras

    /**
     * v1.0.25: KEY_TYPE 缺失或无法转换时，按各帧独有的 extras 字段回推类型。
     * 只认各协议的特征键，命中即路由；都不命中返回 -1（维持原样忽略）。
     */
    private static int inferKeyType(Intent it) {
        android.os.Bundle b = it.getExtras();
        if (b == null) return -1;
        if (b.containsKey("trafficLightStatus") || b.containsKey("redLightCountDownSeconds")
                || b.containsKey("greenLightLastSecond")) return KEY_TRAFFIC_LIGHT;
        if (b.containsKey("EXTRA_DRIVE_WAY")) return KEY_LANE;
        if (b.containsKey("EXTRA_TMC_SEGMENT")) return KEY_TMC;
        if (b.containsKey("ICON") || b.containsKey("NEW_ICON") || b.containsKey("CUR_ROAD_NAME")
                || b.containsKey("ROUTE_REMAIN_DIS") || b.containsKey("SEG_REMAIN_DIS")) {
            return KEY_GUIDE;
        }
        if (b.containsKey("EXTRA_STATE")) return KEY_AMAP_STATE;
        if (b.containsKey("curRoadName")) return KEY_CRUISE_ROAD;
        return -1;
    }

    /**
     * v3.3.3: extras arrive as int, string or float depending on the build.
     *
     * <p>v1.0.25：原来 try/catch 兜底永远走不到——Bundle.getInt() 遇到 String/Float/Long
     * extra 只打 typeWarning 并静默返回默认值，不抛异常，结果 60073/13012/10001 全部被当
     * 成无效帧（红绿灯、车道条、导航条一起消失）。改成直接读原始 Bundle 值再按类型转换。
     */
    private static int intExtra(Intent it, String key, int def) {
        try {
            android.os.Bundle b = it.getExtras();
            if (b == null) return def;
            Object v = b.get(key);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                String s = ((String) v).trim();
                if (s.length() > 0) return (int) Float.parseFloat(s);
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    /** v1.9.30: double extras (CAR_LATITUDE/CAR_LONGITUDE) - string/double/float/int tolerant. */
    private static double doubleExtra(Intent it, String key, double def) {
        /* 先试字符串：getDoubleExtra 遇到字符串 extra 会直接返回默认值而不抛异常，
         * 如果放在前面，字符串分支就永远走不到。 */
        try {
            String s = it.getStringExtra(key);
            if (s != null) return Double.parseDouble(s.trim());
        } catch (Throwable ignored) {
        }
        try {
            return it.getDoubleExtra(key, def);
        } catch (Throwable ignored) {
        }
        try {
            return it.getFloatExtra(key, (float) def);
        } catch (Throwable ignored) {
        }
        try {
            return it.getIntExtra(key, (int) def);
        } catch (Throwable ignored) {
        }
        return def;
    }

    // ---------------------------------------------------------------- TMC

    /**
     * v3.3.3: 13011 EXTRA_TMC_SEGMENT - per-segment traffic on the route ahead.
     * Field names support snake/camel fallbacks; the raw payload is logged
     * by DataHub.updateTmc so a real-car run can confirm them.
     */
    private boolean tmcRawLogged;

    private void parseTmc(String json) {
        if (json == null || json.length() == 0) return;
        if (!tmcRawLogged) {
            // one-off: pins the real field names down from a car log
            tmcRawLogged = true;
            hub.logPublic("TMC", "原始 " + (json.length() > 400
                    ? json.substring(0, 400) + "…" : json));
        }
        try {
            JSONObject root = new JSONObject(json);
            boolean enabled = optBool(root, true,
                    "tmc_segment_enabled", "tmcSegmentEnabled");
            int finish = optInt(root, -1, "finish_distance", "finishDistance");
            int residual = optInt(root, -1, "residual_distance", "residualDistance");
            int total = optInt(root, -1, "total_distance", "totalDistance");
            DataHub.TmcSeg[] segs = new DataHub.TmcSeg[0];
            if (enabled) {
                JSONArray arr = root.optJSONArray("tmc_info");
                if (arr == null) arr = root.optJSONArray("tmcInfo");
                if (arr != null) {
                    segs = new DataHub.TmcSeg[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        DataHub.TmcSeg s = new DataHub.TmcSeg();
                        if (o != null) {
                            s.distance = optInt(o, 0, "tmc_segment_distance",
                                    "tmcSegmentDistance");
                            s.percent = optInt(o, 0, "tmc_segment_percent",
                                    "tmcSegmentPercent");
                            s.status = optInt(o, 0, "tmc_status", "tmcStatus",
                                    "tmc_segment_status");
                            s.number = optInt(o, 0, "tmc_segment_number",
                                    "tmcSegmentNumber");
                        }
                        segs[i] = s;
                    }
                }
            }
            hub.updateTmc(enabled, finish, residual, total, segs);
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "tmc parse: " + t);
        }
    }

    private static int optInt(JSONObject o, int def, String... keys) {
        for (String k : keys) {
            Object v = o.opt(k);
            if (v instanceof Number) return ((Number) v).intValue();
            if (v instanceof String) {
                try {
                    return (int) Float.parseFloat(((String) v).trim());
                } catch (Throwable ignored) {
                }
            }
        }
        return def;
    }

    private static boolean optBool(JSONObject o, boolean def, String... keys) {
        for (String k : keys) {
            Object v = o.opt(k);
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof String) return Boolean.parseBoolean(((String) v).trim());
        }
        return def;
    }

    private void parseLanes(String json) {
        if (json == null) return;
        try {
            JSONObject root = new JSONObject(json);
            // v2.6.0 (DUOGU parity): the payload carries a master switch.
            // v3.5.4: a disabled frame no longer wipes the bar - real-car
            // log-20260916 shows valid/disabled frames alternating every
            // 20~60 s, and wiping on each disabled frame is what made the
            // lane card blink away. The 120 s freshness gate in HomeActivity
            // is the single place that hides the card.
            if (!root.optBoolean("drive_way_enabled", true)) {
                /* v1.0.35：禁用帧保留上一帧，由 laneLive() 新鲜度隐藏；
                 * 抽样落日志以区分「高德暂停给车道」与「解析丢弃」。 */
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastLaneRawAt > 30000L) {
                    lastLaneRawAt = now;
                    hub.logPublic("LANE", "禁用帧（保留上一帧，由新鲜度收起）");
                }
                return;
            }
            JSONArray arr = root.getJSONArray("drive_way_info");
            /* v1.0.25: 空数组帧不代表路口没有车道（多为切换段/禁用过渡帧），
             * 保留上一帧，交给 laneLive() 的新鲜度判断。 */
            if (arr == null || arr.length() == 0) return;
            DataHub.Lane[] lanes = new DataHub.Lane[arr.length()];
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                DataHub.Lane l = new DataHub.Lane();
                l.number = o.optInt("drive_way_number", i);
                l.type = o.optInt("trafficLaneType", -1);
                // v2.4.0: the real per-lane turn icon (trafficLaneType is
                // useless on this Amap build - only ever -1/0)
                String back = o.optString("drive_way_lane_Back_icon", "-1");
                try {
                    l.backIcon = Integer.parseInt(back.trim());
                } catch (NumberFormatException e) {
                    l.backIcon = -1;
                }
                l.advised = o.optBoolean("trafficLaneAdvised", false);
                l.updatedMs = android.os.SystemClock.elapsedRealtime();
                lanes[i] = l;
            }
            // v2.6.0 (DUOGU parity): render in road order, not payload order
            java.util.Arrays.sort(lanes, new java.util.Comparator<DataHub.Lane>() {
                public int compare(DataHub.Lane a, DataHub.Lane b) {
                    return a.number - b.number;
                }
            });
            hub.updateLanes(lanes);
        } catch (Throwable t) {
            android.util.Log.w("ANavi", "lane parse: " + t);
        }
    }
}
