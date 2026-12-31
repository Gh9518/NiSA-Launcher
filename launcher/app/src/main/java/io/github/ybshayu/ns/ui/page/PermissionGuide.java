package io.github.ybshayu.ns.ui.page;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;

import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.recv.FnMusicBridge;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 首次运行权限引导（v1.0.49 仅保留核心三项）。
 *
 * <ol>
 *   <li><b>通知使用权</b>（必需）：音乐播放控件读取歌名 / 播放状态并控制；</li>
 *   <li><b>定位权限</b>：天气自动定位与指南针；</li>
 *   <li><b>设为默认桌面</b>（推荐）：按 HOME 键回到 NiSA。</li>
 * </ol>
 *
 * <p>每项点「去开启」跳到对应系统页；返回后 {@link #refresh()} 自动检测并打勾。
 * API 23+ 的类型全部反射访问，编译基准仍为 android-4.4.2。
 */
public class PermissionGuide extends FrameLayout {

    public interface Listener {
        void onDismiss(boolean done);
    }

    private static final int KIND_NOTIFICATION = 0;
    private static final int KIND_LOCATION = 1;
    private static final int KIND_HOME = 2;

    private static final String[] TITLES = {
            "通知使用权（必需）",
            "定位权限",
            "设为默认桌面（推荐）"
    };
    private static final String[] DESCS = {
            "用于飞牛 / 汽水音乐播放控件：读取歌名、播放状态并控制播放",
            "用于天气自动定位与指南针航向",
            "按 HOME 键直接回到 NiSA 桌面"
    };

    private static final String HOME_SETTINGS_ACTION = "android.settings.HOME_SETTINGS";
    private static final String APP_DETAILS_ACTION = "android.settings.APPLICATION_DETAILS_SETTINGS";
    private static final String PERM_LOCATION = "android.permission.ACCESS_FINE_LOCATION";

    private final Context ctx;
    private final Prefs prefs;
    private final TextView subtitle;
    private final TextView doneBtn;
    private final Step[] steps = new Step[TITLES.length];
    private Listener listener;
    private boolean showing;

    private static final class Step {
        int kind;
        LinearLayout row;
        TextView badge;
        TextView status;
        TextView action;
        boolean granted;
    }

    public PermissionGuide(Context c, Prefs prefs) {
        super(c);
        this.ctx = c;
        this.prefs = prefs;
        setBackgroundColor(0xE6080B12);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);

        FrameLayout center = new FrameLayout(c);
        addView(center, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout card = Ui.col(c);
        card.setBackground(Ui.glass(22f, 0xF2141A24, 0x33FFFFFF));
        card.setPadding(28, 22, 28, 20);

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(c, "首次运行 · 权限引导", 24, Palette.TX, true);
        head.addView(title, Ui.lp(0, LayoutParams.WRAP_CONTENT, 1f));
        TextView skip = Ui.text(c, "稍后再说", 13, Palette.TX2, false);
        skip.setPadding(12, 6, 6, 6);
        skip.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismiss(true);
            }
        });
        head.addView(skip);
        card.addView(head);

        subtitle = Ui.text(c, "", 13, Palette.TX2, false);
        card.addView(subtitle, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 4, 0, 12));

        LinearLayout list = Ui.col(c);
        for (int i = 0; i < steps.length; i++) {
            steps[i] = buildStep(c, i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = 8;
            list.addView(steps[i].row, lp);
        }
        card.addView(list, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView foot = Ui.text(c, "点「去开启」跳到系统页，开启后按返回键回到桌面会自动检测并打勾；也可以随时在「设置 → 权限设置与引导」重新打开。",
                12, Palette.TX3, false);
        foot.setLineSpacing(3, 1f);
        card.addView(foot, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 2, 12, 2, 10));

        doneBtn = Ui.text(c, "完成", 15, Palette.TX, true);
        doneBtn.setGravity(Gravity.CENTER);
        doneBtn.setPadding(24, 12, 24, 12);
        doneBtn.setBackground(Ui.glass(12f, 0x334DA3FF, Palette.ACC));
        doneBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismiss(true);
            }
        });
        LinearLayout btnRow = Ui.row(c);
        btnRow.setGravity(Gravity.END);
        btnRow.addView(doneBtn);
        card.addView(btnRow, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        center.addView(card, new FrameLayout.LayoutParams(820,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }

    private Step buildStep(Context c, final int idx) {
        final Step s = new Step();
        s.kind = idx;
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(14, 10, 12, 10);
        row.setBackground(Ui.glass(12f, 0x10FFFFFF, 0x18FFFFFF));
        row.setClickable(true);
        row.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                act(s);
            }
        });
        s.row = row;

        s.badge = Ui.text(c, String.valueOf(idx + 1), 14, Palette.TX, true);
        s.badge.setGravity(Gravity.CENTER);
        s.badge.setBackground(Ui.oval(0x22FFFFFF, 0x44FFFFFF));
        row.addView(s.badge, Ui.lp(32, 32));

        LinearLayout texts = Ui.col(c);
        texts.addView(Ui.text(c, TITLES[idx], 16, Palette.TX, true));
        TextView d = Ui.text(c, DESCS[idx], 12, Palette.TX2, false);
        d.setAlpha(0.85f);
        texts.addView(d, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 2, 0, 0));
        row.addView(texts, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 14, 0, 10, 0));

        LinearLayout right = Ui.col(c);
        right.setGravity(Gravity.CENTER);
        s.status = Ui.text(c, "", 12, Palette.TX2, false);
        s.status.setGravity(Gravity.CENTER);
        right.addView(s.status);
        s.action = Ui.text(c, "去开启 ›", 12, Palette.TX, true);
        s.action.setGravity(Gravity.CENTER);
        s.action.setBackground(Ui.chip());
        s.action.setPadding(12, 5, 12, 5);
        right.addView(s.action, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                0, 0, 4, 0, 0));
        row.addView(right);
        return s;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public boolean isShowing() {
        return showing;
    }

    public void show() {
        showing = true;
        setVisibility(VISIBLE);
        refresh();
    }

    public void dismiss(boolean markDone) {
        if (markDone && prefs != null) prefs.setPermGuideDone(true);
        showing = false;
        setVisibility(GONE);
        if (listener != null) listener.onDismiss(markDone);
    }

    /** 重新检测各项权限状态并刷新界面（Activity.onResume 时调用）。 */
    public void refresh() {
        int done = 0;
        int current = -1;
        for (int i = 0; i < steps.length; i++) {
            Step s = steps[i];
            s.granted = granted(s.kind);
            if (s.granted) done++;
            else if (current < 0) current = i;
            style(s, i == current);
        }
        subtitle.setText("已开启 " + done + " / " + steps.length + " 项"
                + (current < 0 ? " · 全部就绪，可以开始使用" : " · 建议按顺序逐项开启"));
        doneBtn.setText(steps[KIND_NOTIFICATION].granted ? "开始使用" : "完成（稍后可再开启）");
    }

    private void style(Step s, boolean current) {
        if (s.granted) {
            s.badge.setText("✓");
            s.badge.setTextColor(Palette.GRN2);
            s.badge.setBackground(Ui.oval(0x2634C77B, 0x8034C77B));
            s.status.setText("已开启");
            s.status.setTextColor(Palette.GRN);
            s.action.setText("已完成");
            s.action.setTextColor(Palette.TX2);
            s.action.setAlpha(0.55f);
            s.action.setBackground(Ui.chip());
            s.row.setBackground(Ui.glass(12f, 0x0CFFFFFF, 0x14FFFFFF));
        } else {
            s.badge.setText(String.valueOf(s.kind + 1));
            s.badge.setTextColor(Palette.TX);
            s.badge.setBackground(Ui.oval(0x22FFFFFF, current ? 0x804DA3FF : 0x44FFFFFF));
            s.status.setText("未开启");
            s.status.setTextColor(current ? Palette.AMB : Palette.TX2);
            s.action.setText("去开启 ›");
            s.action.setTextColor(current ? Palette.TX : Palette.TX2);
            s.action.setAlpha(1f);
            s.action.setBackground(Ui.glass(9f, current ? 0x334DA3FF : 0x17FFFFFF,
                    current ? Palette.ACC : 0x1AFFFFFF));
            s.row.setBackground(Ui.glass(12f, current ? 0x1AFFFFFF : 0x0EFFFFFF,
                    current ? Palette.ACC : 0x14FFFFFF));
        }
    }

    private void act(Step s) {
        if (s.granted) return;
        switch (s.kind) {
            case KIND_NOTIFICATION:
                FnMusicBridge.openNotificationSettings(ctx);
                break;
            case KIND_LOCATION:
                requestPermissions(new String[]{PERM_LOCATION});
                break;
            case KIND_HOME:
                openHomeSettings();
                break;
            default:
                break;
        }
    }

    private boolean granted(int kind) {
        switch (kind) {
            case KIND_NOTIFICATION:
                return FnMusicBridge.isAuthorized(ctx);
            case KIND_LOCATION:
                return hasPermission(PERM_LOCATION);
            case KIND_HOME:
                return isDefaultHome();
            default:
                return false;
        }
    }

    private boolean hasPermission(String perm) {
        try {
            return ctx.checkPermission(perm, android.os.Process.myPid(),
                    android.os.Process.myUid()) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isDefaultHome() {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = ctx.getPackageManager().resolveActivity(i,
                    PackageManager.MATCH_DEFAULT_ONLY);
            return ri != null && ri.activityInfo != null
                    && ctx.getPackageName().equals(ri.activityInfo.packageName);
        } catch (Throwable t) {
            return false;
        }
    }

    private void openAppDetails() {
        try {
            Intent i = new Intent(APP_DETAILS_ACTION);
            String pkg = ctx.getPackageName();
            i.setData(android.net.Uri.parse("package:" + pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void openHomeSettings() {
        try {
            Intent i = new Intent(HOME_SETTINGS_ACTION);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(Settings.ACTION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void requestPermissions(String[] perms) {
        try {
            if (!(ctx instanceof Activity)) {
                openAppDetails();
                return;
            }
            Method m = Activity.class.getMethod("requestPermissions",
                    String[].class, int.class);
            m.invoke(ctx, perms, 1001);
        } catch (NoSuchMethodException e) {
            openAppDetails();
        } catch (Throwable t) {
            openAppDetails();
        }
    }
}
