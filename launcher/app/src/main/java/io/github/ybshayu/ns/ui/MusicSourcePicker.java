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
import io.github.ybshayu.ns.recv.FnMusicBridge;

/**
 * 播放控件右上角的五档音源切换菜单（v1.0.37 修正显示与档位索引错位）。
 *
 * <p>菜单顺序与 {@link #MODES} 一一对应，标签按档位值查表，不再用同一个下标
 * 索引两个不同顺序的数组：飞牛直连(2) / 飞牛控件(0) / 本地音乐(3) / 汽水控件(1) / 蓝牙音乐(4)。
 */
public final class MusicSourcePicker {

    public static final int[] MODES = {
            Prefs.MUSIC_SRC_DIRECT, Prefs.MUSIC_SRC_FN,
            Prefs.MUSIC_SRC_USB, Prefs.MUSIC_SRC_QS, Prefs.MUSIC_SRC_BT
    };
    /** 与 MODES 同序的显示长名。 */
    public static final String[] LABELS = {
            FnMusicBridge.ALL_NAMES[Prefs.MUSIC_SRC_DIRECT],
            FnMusicBridge.ALL_NAMES[Prefs.MUSIC_SRC_FN],
            FnMusicBridge.ALL_NAMES[Prefs.MUSIC_SRC_USB],
            FnMusicBridge.ALL_NAMES[Prefs.MUSIC_SRC_QS],
            FnMusicBridge.ALL_NAMES[Prefs.MUSIC_SRC_BT]
    };
    /** 与 MODES 同序的按钮短名。 */
    public static final String[] SHORT = {
            FnMusicBridge.ALL_SHORT[Prefs.MUSIC_SRC_DIRECT],
            FnMusicBridge.ALL_SHORT[Prefs.MUSIC_SRC_FN],
            FnMusicBridge.ALL_SHORT[Prefs.MUSIC_SRC_USB],
            FnMusicBridge.ALL_SHORT[Prefs.MUSIC_SRC_QS],
            FnMusicBridge.ALL_SHORT[Prefs.MUSIC_SRC_BT]
    };

    public interface Listener {
        void onSelect(int mode);
    }

    private MusicSourcePicker() {
    }

    /** 按档位值查短名，避免数组下标错位。 */
    public static String shortName(int mode) {
        if (mode >= 0 && mode < FnMusicBridge.ALL_SHORT.length) {
            return FnMusicBridge.ALL_SHORT[mode];
        }
        return FnMusicBridge.ALL_SHORT[Prefs.MUSIC_SRC_FN];
    }

    public static void show(Context c, int current, final Listener l) {
        if (c == null || l == null) return;
        final Dialog d = new Dialog(c, android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(34, 30, 34, 30);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xF21A2431);
        bg.setCornerRadius(24f);
        bg.setStroke(2, 0x33FFFFFF);
        try {
            GradientDrawable.class.getMethod("setAntiAlias", boolean.class).invoke(bg, true);
        } catch (Throwable ignored) {
        }
        root.setBackground(bg);

        TextView head = Ui.text(c, "播放音源", 26, Palette.TX, true);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, 0, 0, 22);
        root.addView(head, Ui.lp(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < MODES.length; i++) {
            final int mode = MODES[i];
            boolean on = mode == current;
            TextView row = Ui.text(c, (on ? "●  " : "    ") + LABELS[i],
                    22, on ? Palette.ACC : Palette.TX, on);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(22, 0, 22, 0);
            android.graphics.drawable.GradientDrawable item =
                    new android.graphics.drawable.GradientDrawable();
            item.setColor(on ? 0x344DA3FF : 0x0AFFFFFF);
            item.setCornerRadius(16f);
            try {
                GradientDrawable.class.getMethod("setAntiAlias", boolean.class).invoke(item, true);
            } catch (Throwable ignored) {
            }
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
            root.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, 76, 0, 0, 0, 0, 10));
        }
        d.setContentView(root);
        android.view.Window w = d.getWindow();
        if (w != null) {
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = 560;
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
