package io.github.ybshayu.ns.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.LinearLayout.LayoutParams;
import android.widget.TextView;

import io.github.ybshayu.ns.data.Prefs;

/**
 * 顶栏左上角昼夜主题按钮的三档菜单：自动 / 白天 / 夜晚。
 */
public final class ThemePicker {

    public interface Listener {
        void onSelect(int mode);
    }

    private ThemePicker() {
    }

    public static String label(int mode) {
        switch (mode) {
            case Prefs.THEME_DAY:
                return "白天";
            case Prefs.THEME_NIGHT:
                return "夜晚";
            default:
                return "自动";
        }
    }

    public static void show(Context c, int current, final Listener l) {
        if (c == null || l == null) return;
        final Dialog d = new Dialog(c, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(30, 26, 30, 26);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF21A2431);
        bg.setCornerRadius(22f);
        bg.setStroke(2, 0x33FFFFFF);
        try {
            GradientDrawable.class.getMethod("setAntiAlias", boolean.class).invoke(bg, true);
        } catch (Throwable ignored) {
        }
        root.setBackground(bg);

        TextView head = Ui.text(c, "昼夜主题", 24, Palette.TX, true);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, 0, 0, 18);
        root.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        final int[] modes = {Prefs.THEME_AUTO, Prefs.THEME_DAY, Prefs.THEME_NIGHT};
        final String[] names = {"自动（车灯 / 时段）", "白天（晴空深蓝）", "夜晚（静夜墨蓝）"};
        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i];
            boolean on = mode == current;
            TextView row = Ui.text(c, (on ? "●  " : "    ") + names[i],
                    20, on ? Palette.ACC : Palette.TX, on);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(20, 0, 20, 0);
            GradientDrawable item = new GradientDrawable();
            item.setColor(on ? 0x344DA3FF : 0x0AFFFFFF);
            item.setCornerRadius(14f);
            row.setBackground(item);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        d.dismiss();
                    } catch (Throwable ignored) {
                    }
                    l.onSelect(mode);
                }
            });
            root.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, 66,
                    0, 0, 0, 0, 10));
        }
        root.addView(Ui.text(c, "顶栏图标可随时切换", 13, Palette.TX2, false),
                Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                        0, 6, 0, 0, 0));

        d.setContentView(root);
        android.view.Window w = d.getWindow();
        if (w != null) {
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = 520;
            lp.height = android.view.WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            lp.dimAmount = 0.35f;
            w.setAttributes(lp);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        try {
            d.show();
        } catch (Throwable ignored) {
        }
    }
}
