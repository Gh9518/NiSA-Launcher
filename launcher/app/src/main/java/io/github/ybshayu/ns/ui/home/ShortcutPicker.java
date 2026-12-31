package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

/**
 * 主页 4 格快捷方式的应用选择器（v1.0.49，从已删除的两侧上滑快捷面板中独立出来）。
 *
 * <p>长按主页快捷格、点击空格，或在设置页点击「第 N 格」时打开；
 * 支持清空当前格。挂在 Activity 的 stage 层，保证全屏模态不被顶栏/底栏切割。
 */
public class ShortcutPicker extends FrameLayout implements AppRepo.Listener {

    public interface Listener {
        void onShortcutsChanged();
    }

    private final AppRepo repo;
    private final Prefs prefs;
    private LinearLayout list;
    private int slot = -1;
    private Listener listener;

    public ShortcutPicker(Context c, AppRepo repo, Prefs prefs) {
        super(c);
        this.repo = repo;
        this.prefs = prefs;
        setBackgroundColor(0xF205070A);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);
        repo.addListener(this);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public boolean isShowing() {
        return getVisibility() == VISIBLE;
    }

    public void show(int pos) {
        if (pos < 0 || pos >= Prefs.HOME_SHORTCUT_COUNT) return;
        slot = pos;
        Context c = getContext();
        removeAllViews();

        LinearLayout wrap = Ui.col(c);
        wrap.setPadding(48, 40, 48, 32);

        LinearLayout head = Ui.row(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(c, "选择桌面快捷应用（第 " + (slot + 1) + " 格）",
                18, Palette.TX, true));
        head.addView(Ui.spacer(c));
        TextView close = Ui.text(c, "取消", 14, Palette.TX, true);
        close.setBackground(Ui.glass(14f, 0x22FFFFFF, 0x33FFFFFF));
        close.setPadding(18, 8, 18, 8);
        close.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismiss();
            }
        });
        head.addView(close);
        wrap.addView(head, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 14, 0));

        list = Ui.col(c);
        android.widget.ScrollView sv = new android.widget.ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        sv.addView(list, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        wrap.addView(sv, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 0, 0, 0));

        addView(wrap, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        buildList();
        setVisibility(VISIBLE);
        bringToFront();
    }

    public void dismiss() {
        slot = -1;
        list = null;
        removeAllViews();
        setVisibility(GONE);
    }

    @Override
    public void onAppsChanged() {
        if (isShowing()) buildList();
    }

    private ArrayList<String> slots() {
        return prefs != null ? prefs.getHomeShortcuts()
                : new ArrayList<String>();
    }

    private void write(String pkg) {
        ArrayList<String> cur = slots();
        while (cur.size() < Prefs.HOME_SHORTCUT_COUNT) cur.add("");
        cur.set(slot, pkg);
        if (prefs != null) prefs.setHomeShortcuts(cur);
        if (listener != null) listener.onShortcutsChanged();
        dismiss();
    }

    private void buildList() {
        if (list == null) return;
        list.removeAllViews();
        Context c = getContext();
        String current = slot < slots().size() ? slots().get(slot) : "";

        if (current.length() > 0) {
            LinearLayout rm = Ui.row(c);
            rm.setGravity(Gravity.CENTER);
            rm.setPadding(14, 0, 14, 0);
            rm.setBackground(Ui.glass(12f, 0x2EB3261E, 0x66B3261E));
            LinearLayout inner = Ui.row(c);
            inner.setGravity(Gravity.CENTER_VERTICAL);
            inner.addView(Ui.icon(c, IconPaths.TRASH, 26, 0xFFFF9A90), Ui.lp(28, 28));
            inner.addView(Ui.text(c, "清空第 " + (slot + 1) + " 格（删除快捷应用）",
                    16, 0xFFFF9A90, true),
                    Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                            0, 12, 0, 0, 0));
            rm.addView(inner);
            rm.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    write("");
                }
            });
            list.addView(rm, Ui.lpm(LayoutParams.MATCH_PARENT, 60,
                    0, 0, 0, 14, 10));
        }

        List<AppRepo.Entry> all = repo.apps();
        if (all.isEmpty()) {
            TextView empty = Ui.text(c, "没有可选的应用", 14, Palette.TX, false);
            empty.setAlpha(0.5f);
            list.addView(empty, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 24, 0, 0));
            return;
        }
        for (int i = 0; i < all.size(); i++) {
            final AppRepo.Entry e = all.get(i);
            LinearLayout row = Ui.row(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(14, 10, 14, 10);
            row.setBackground(Ui.glass(12f, 0x14FFFFFF, 0x22FFFFFF));

            FrameLayout iconWrap = Ui.frame(c);
            Drawable d = repo.iconOf(e);
            if (d != null) {
                ImageView iv = new ImageView(c);
                iv.setImageDrawable(d);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconWrap.addView(iv, Ui.flGravity(36, 36, Gravity.CENTER));
            } else {
                iconWrap.addView(Ui.icon(c,
                        e.iconPath != null ? e.iconPath : IconPaths.GRID, 26, Palette.TX),
                        Ui.flGravity(36, 36, Gravity.CENTER));
            }
            row.addView(iconWrap, Ui.lp(40, 40));

            TextView n = Ui.text(c, e.label, 15, Palette.TX, true);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(n, Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, 12, 0, 0, 0));

            if (e.pkg.equals(current)) {
                row.addView(Ui.icon(c, IconPaths.CHECK, 18, 0xFF2E6BF0), Ui.lp(20, 20));
            }
            row.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    write(e.pkg);
                }
            });
            list.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT, 0, 0, 0, 0, 10));
        }
    }
}
