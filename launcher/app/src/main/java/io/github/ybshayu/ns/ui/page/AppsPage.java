package io.github.ybshayu.ns.ui.page;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.IconView;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

import java.util.List;

/**
 * 应用抽屉（v1.0.49 删除编辑/排序/隐藏态，仅保留浏览、启动、长按卸载与设为常用）。
 *
 * - 应用清单来自 PackageManager 动态查询（装了什么显示什么）
 * - 安装/卸载/更新广播实时同步列表
 * - 点按打开；长按弹出内嵌卸载与设为常用按钮
 * - 顶部「全部 / 用户应用 / 系统应用」分类过滤
 */
public class AppsPage extends Page implements AppRepo.Listener {

    public interface Listener {
        void onApp(String pkg, String label);
        /** 常用应用改了，主页要重排。 */
        void onFavChanged();
    }

    private static final int COLS = 6;

    private final LinearLayout grid;
    private final AppRepo repo;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Listener listener;
    private View uninstallOverlay;
    private Runnable uninstallAutoHide;
    private int category = 0;
    private ScrollView svScroll;
    private View svFade;

    /** 视口底边渐隐：还有内容可滚就显示，滚到底就淡出。 */
    private void updateFade() {
        if (svScroll == null || svFade == null) return;
        View child = svScroll.getChildAt(0);
        if (child == null || child.getHeight() <= 0) return;
        int remain = child.getBottom() - svScroll.getHeight() - svScroll.getScrollY();
        svFade.setAlpha(remain > 8 ? 1f : 0f);
    }

    public AppsPage(Context c, AppRepo repo, Prefs prefs) {
        super(c, "应用", "点按打开 · 长按卸载");
        this.repo = repo;
        this.prefs = prefs;

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(OVER_SCROLL_NEVER);
        grid = Ui.col(c);
        grid.setPadding(0, 0, 0, 24);
        sv.addView(grid, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        svScroll = sv;

        FrameLayout svBox = Ui.frame(c);
        svBox.addView(sv, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        svFade = new View(c);
        svFade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x0005070A, 0x6605070A, 0xE605070A}));
        svFade.setClickable(false);
        svFade.setFocusable(false);
        svBox.addView(svFade, Ui.flpm(LayoutParams.MATCH_PARENT, 56, Gravity.BOTTOM, 0, 0, 0, 0));
        sv.getViewTreeObserver().addOnScrollChangedListener(
                new ViewTreeObserver.OnScrollChangedListener() {
                    public void onScrollChanged() {
                        updateFade();
                    }
                });
        sv.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    public void onGlobalLayout() {
                        updateFade();
                    }
                });
        sv.post(new Runnable() {
            public void run() {
                updateFade();
            }
        });
        body.addView(svBox, Ui.lpm(LayoutParams.MATCH_PARENT, 0, 1f, 0, 14, 0, 0));

        repo.addListener(this);
        buildCategoryRow();
        buildGrid();
    }

    /* ---------- 分类行（全部 / 用户应用 / 系统应用） ---------- */

    private void buildCategoryRow() {
        Context c = getContext();
        LinearLayout row = Ui.row(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        String[] names = {"全部", "用户应用", "系统应用"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView chip = Ui.text(c, names[i], 14, Palette.TX, true);
            chip.setTag("cat" + i);
            chip.setPadding(20, 9, 20, 9);
            chip.setOnClickListener(new OnClickListener() {
                public void onClick(View v) {
                    if (category == idx) return;
                    category = idx;
                    paintCategoryChips();
                    buildGrid();
                }
            });
            row.addView(chip, Ui.lpm(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT, 0, i == 0 ? 0 : 10, 0, 0, 0));
        }
        row.addView(Ui.spacer(c));
        body.addView(row, 0, Ui.lpm(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT, 0, 0, 0, 8, 0));
        paintCategoryChips();
    }

    private void paintCategoryChips() {
        for (int i = 0; i < 3; i++) {
            View v = findViewWithTag("cat" + i);
            if (v == null) continue;
            boolean on = category == i;
            v.setBackground(Ui.glass(15f, on ? 0xFF2E6BF0 : 0x1FFFFFFF,
                    on ? 0x802E6BF0 : 0x33FFFFFF));
            v.setAlpha(on ? 1f : 0.75f);
        }
    }

    public void setListener(Listener l) {
        listener = l;
    }

    /** 页面离开时收起卸载浮层（防误长按跨页残留）。 */
    public void dismissUninstallOverlay() {
        if (uninstallAutoHide != null) {
            main.removeCallbacks(uninstallAutoHide);
            uninstallAutoHide = null;
        }
        if (uninstallOverlay != null) {
            ViewGroup p = (ViewGroup) uninstallOverlay.getParent();
            if (p != null) p.removeView(uninstallOverlay);
            uninstallOverlay = null;
        }
    }

    @Override
    public void onAppsChanged() {
        buildGrid();
    }

    /* ---------- 网格 ---------- */

    private void buildGrid() {
        dismissUninstallOverlay();
        grid.removeAllViews();
        Context c = getContext();

        List<AppRepo.Entry> all = repo.apps();
        java.util.ArrayList<AppRepo.Entry> visible = new java.util.ArrayList<AppRepo.Entry>();
        for (AppRepo.Entry e : all) {
            if (category == 1 && e.system) continue;
            if (category == 2 && !e.system) continue;
            visible.add(e);
        }
        setChip((category == 1 ? "用户应用 " : category == 2 ? "系统应用 " : "")
                + "共 " + visible.size() + " 个 · 点按打开 · 长按卸载");
        if (visible.isEmpty()) {
            TextView empty = Ui.text(c,
                    category == 1 ? "没有用户应用"
                            : category == 2 ? "没有系统应用" : "没有找到可启动的应用",
                    14, Palette.TX, false);
            empty.setAlpha(0.5f);
            empty.setGravity(Gravity.CENTER);
            grid.addView(empty, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, 60, 0, 0));
            return;
        }

        for (int i = 0; i < visible.size(); i += COLS) {
            LinearLayout row = Ui.row(c);
            for (int j = 0; j < COLS; j++) {
                int idx = i + j;
                if (idx < visible.size()) {
                    row.addView(item(c, visible.get(idx)),
                            Ui.lpm(0, LayoutParams.WRAP_CONTENT, 1f, j == 0 ? 0 : 14, 0, 0, 0));
                } else {
                    row.addView(Ui.spacer(c), Ui.lpm(0, 1, 1f, j == 0 ? 0 : 14, 0, 0, 0));
                }
            }
            grid.addView(row, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                    0, 0, i == 0 ? 0 : 14, 0, 0));
        }
    }

    private View item(Context c, final AppRepo.Entry e) {
        FrameLayout tile = Ui.frame(c);
        tile.setTag(Ui.TAG_CARD);
        tile.setBackground(Ui.glass(18f, Palette.card(), Palette.CARD_BD));
        tile.setPadding(8, 16, 8, 16);

        LinearLayout col = Ui.col(c);
        col.setGravity(Gravity.CENTER);
        tile.addView(col, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout iconWrap = Ui.frame(c);
        iconWrap.setBackground(Ui.glass(14f, 0x1FFFFFFF, 0x14FFFFFF));
        Drawable sysIcon = repo.iconOf(e);
        if (sysIcon != null) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(sysIcon);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconWrap.addView(iv, Ui.flpm(34, 34, Gravity.CENTER, 0, 0, 0, 0));
        } else {
            IconView iv = Ui.icon(c, e.iconPath != null ? e.iconPath : IconPaths.GRID,
                    34, Palette.TX);
            iconWrap.addView(iv, Ui.flGravity(34, 34, Gravity.CENTER));
        }
        col.addView(iconWrap, Ui.lp(50, 50));

        TextView n = Ui.text(c, e.label, 13, Palette.TX, true);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        n.setGravity(Gravity.CENTER);
        col.addView(n, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 8, 0, 0));

        TextView d = Ui.text(c, e.desc != null && e.desc.length() > 0 ? e.desc : shortPkg(e.pkg),
                11, Palette.TX, false);
        d.setAlpha(0.45f);
        d.setGravity(Gravity.CENTER);
        d.setSingleLine(true);
        d.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(d, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 0, 0, 3, 0, 0));

        tile.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (listener != null) listener.onApp(e.pkg, e.label);
            }
        });
        tile.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) {
                showUninstallOverlay(e);
                return true;
            }
        });
        return tile;
    }

    private static String shortPkg(String pkg) {
        if (pkg == null) return "";
        int i = pkg.lastIndexOf('.');
        return i >= 0 && i + 1 < pkg.length() ? pkg.substring(i + 1) : pkg;
    }

    /* ---------- 长按浮层（内嵌 View，不用 PopupWindow —— 车机 ROM 上会渲染成黑块） ---------- */

    private void showUninstallOverlay(final AppRepo.Entry e) {
        dismissUninstallOverlay();
        Context c = getContext();

        final FrameLayout scrim = new FrameLayout(c);
        scrim.setBackgroundColor(0x99000000);
        scrim.setClickable(true);

        LinearLayout bar = Ui.row(c);
        bar.setGravity(Gravity.CENTER);

        final boolean fav = prefs != null && prefs.isFav(e.pkg);
        LinearLayout favBtn = menuBtn(c, fav ? IconPaths.CHECK : IconPaths.PIN,
                fav ? "取消常用" : "设为常用", fav ? 0xE52E6BF0 : 0xE53A4450, 0xFFFFFFFF);
        favBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissUninstallOverlay();
                if (prefs == null) return;
                boolean nowFav = prefs.toggleFav(e.pkg);
                if (host != null) {
                    host.toast(nowFav ? e.label + " 已设为常用" : e.label + " 已取消常用");
                }
                if (listener != null) listener.onFavChanged();
            }
        });
        bar.addView(favBtn, Ui.lpm(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, 0, 0, 10, 0));

        LinearLayout delBtn = menuBtn(c, IconPaths.TRASH, "卸载", 0xE5B3261E, 0xFFFFFFFF);
        delBtn.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissUninstallOverlay();
                performUninstall(e);
            }
        });
        bar.addView(delBtn);

        scrim.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                dismissUninstallOverlay();
            }
        });
        scrim.addView(bar, Ui.flGravity(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        addView(scrim, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        uninstallOverlay = scrim;

        uninstallAutoHide = new Runnable() {
            public void run() {
                dismissUninstallOverlay();
            }
        };
        main.postDelayed(uninstallAutoHide, 5000);
    }

    private static LinearLayout menuBtn(Context c, String icon, String label,
                                        int fill, int fg) {
        LinearLayout btn = Ui.row(c);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(20f);
        bg.setColor(fill);
        bg.setStroke(2, 0x33FFFFFF);
        btn.setBackground(bg);
        btn.setPadding(24, 13, 24, 13);
        btn.addView(Ui.icon(c, icon, 20, fg), Ui.lpm(20, 20, 0, 0, 0, 8, 0));
        btn.addView(Ui.text(c, label, 19, fg, true));
        return btn;
    }

    private void performUninstall(final AppRepo.Entry e) {
        if (host != null) host.toast("正在卸载 " + e.label);
        final Context app = getContext().getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                final boolean triedRoot = AppRepo.uninstallSilently(app, e.pkg);
                final boolean gone = triedRoot && AppRepo.isGone(app, e.pkg);
                main.post(new Runnable() {
                    public void run() {
                        if (gone) {
                            if (host != null) host.toast("已卸载 " + e.label);
                            repo.reload();
                            buildGrid();
                        } else if (!triedRoot) {
                            try {
                                AppRepo.openSystemUninstaller(getContext(), e.pkg);
                                if (host != null) host.toast("请在弹出的页面确认卸载");
                            } catch (Throwable t) {
                                if (host != null) host.toast("无法卸载该应用");
                            }
                        } else {
                            if (host != null) host.toast("root 卸载失败：" + e.label);
                        }
                    }
                });
            }
        }, "uninstall").start();
    }
}
