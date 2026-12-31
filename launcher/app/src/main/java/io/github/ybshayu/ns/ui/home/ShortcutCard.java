package io.github.ybshayu.ns.ui.home;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.ybshayu.ns.data.AppRepo;
import io.github.ybshayu.ns.data.Prefs;
import io.github.ybshayu.ns.ui.IconPaths;
import io.github.ybshayu.ns.ui.Palette;
import io.github.ybshayu.ns.ui.Ui;

import java.util.ArrayList;
import java.util.List;

/**
 * 主页左列底部「1 行 4 列自定义应用快捷方式」（v1.0.48 起 3→4 格，固定 88 高，其余高度让给天气卡）。
 *
 * <p>固定 1×4 网格、不横滑：点击 = 直接启动应用；长按 = 从已安装应用里选一个替换该格
 * （由 {@link ShortcutPicker} 提供）；空格显示「添加」，点击同样打开选择器。
 * 配置落在 {@link Prefs#getHomeShortcuts()}，默认高德 / 123云盘 / 飞牛音乐 / 酷我音乐，
 * 旧 2 / 3 / 6 / 9 格配置自动按序兼容；未安装的默认项回落为空槽。
 *
 * <p>按整数像素精确等分，五段间距（左右内边距 + 三处格间距）严格同为 {@link #GAP}，
 * 彻底消除 LinearLayout weight + margin 在真机上造成的宽度/间距漂移。
 */
public class ShortcutCard extends FrameLayout implements AppRepo.Listener {

    public interface Listener {
        void onApp(AppRepo.Entry e);
        void onPick(int slot);
    }

    private static final int COLS = Prefs.HOME_SHORTCUT_COUNT;
    /** 格间距 = 左右内边距 = 外框圆角 = 12。 */
    private static final int GAP = 12;

    private final AppRepo repo;
    private final Prefs prefs;
    private final View[] cells = new View[COLS];
    private Listener listener;

    public ShortcutCard(Context c, AppRepo repo, Prefs prefs) {
        super(c);
        this.repo = repo;
        this.prefs = prefs;
        /* 外框圆角 = 左右内边距，大圆角弧线不切进格子蒙版。 */
        setBackground(Ui.cardTagged(this, GAP));
        setPadding(GAP, 6, GAP, 6);

        repo.addListener(this);
        build();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void refresh() {
        build();
    }

    @Override
    public void onAppsChanged() {
        build();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        int contentW = w - getPaddingLeft() - getPaddingRight();
        int contentH = h - getPaddingTop() - getPaddingBottom();
        int cellW = Math.max(0, (contentW - GAP * (COLS - 1)) / COLS);
        int cw = MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY);
        int ch = MeasureSpec.makeMeasureSpec(Math.max(0, contentH), MeasureSpec.EXACTLY);
        for (int i = 0; i < COLS; i++) {
            if (cells[i] != null) cells[i].measure(cw, ch);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        /* v1.0.30：子 View 的 layout() 坐标是相对本 View 的（从 0 起），
         * 不能把 onLayout 传入的父坐标 l/t 再加一遍 —— 上一版因此把三格
         * 全部推到卡片外，表现为「快捷方式与蒙版消失、无法设置」。 */
        int w = r - l, h = b - t;
        int padL = getPaddingLeft(), padR = getPaddingRight();
        int padT = getPaddingTop(), padB = getPaddingBottom();
        int contentW = w - padL - padR;
        int cellW = Math.max(0, (contentW - GAP * (COLS - 1)) / COLS);
        for (int i = 0; i < COLS; i++) {
            View v = cells[i];
            if (v == null) continue;
            int left = padL + i * (cellW + GAP);
            /* 最后一格吸收 1~3px 除不尽余数，保证五段间距严格等于 GAP，
             * 相邻格宽度最多差 1px，肉眼不可辨。 */
            int right = i == COLS - 1 ? (w - padR) : (left + cellW);
            v.layout(left, padT, right, h - padB);
        }
    }

    private void build() {
        removeAllViews();
        Context c = getContext();
        ArrayList<String> saved = prefs != null ? prefs.getHomeShortcuts() : new ArrayList<String>();
        List<AppRepo.Entry> all = repo.apps();
        AppRepo.Entry[] entries = new AppRepo.Entry[Prefs.HOME_SHORTCUT_COUNT];
        for (int slot = 0; slot < Prefs.HOME_SHORTCUT_COUNT; slot++) {
            entries[slot] = resolve(slot, saved, all, entries);
        }
        for (int col = 0; col < COLS; col++) {
            cells[col] = tile(c, col, entries[col]);
            addView(cells[col], new LayoutParams(0, 0));
        }
        requestLayout();
    }

    /** 已保存的包名优先；为空或已卸载时按默认槽位回落，仍不可用则留空槽（「添加」）。 */
    private AppRepo.Entry resolve(int slot, ArrayList<String> saved,
                                  List<AppRepo.Entry> all, AppRepo.Entry[] chosen) {
        String pkg = slot < saved.size() ? saved.get(slot) : "";
        AppRepo.Entry e = find(all, pkg);
        if (e != null && !alreadyUsed(chosen, e)) return e;

        String[] defs = Prefs.DEFAULT_SHORTCUTS;
        if (slot < defs.length) {
            e = find(all, defs[slot]);
            if (e != null && !alreadyUsed(chosen, e)) return e;
        }
        /* 前两格沿用旧行为：默认应用没装时给一个已安装且未占用的，避免首页显得空。 */
        if (slot < 2) {
            for (AppRepo.Entry cand : all) {
                if (!alreadyUsed(chosen, cand)) return cand;
            }
        }
        return null;
    }

    private static boolean alreadyUsed(AppRepo.Entry[] chosen, AppRepo.Entry e) {
        if (e == null) return false;
        for (AppRepo.Entry c : chosen) {
            if (c != null && c.pkg != null && c.pkg.equals(e.pkg)) return true;
        }
        return false;
    }

    private static AppRepo.Entry find(List<AppRepo.Entry> all, String pkg) {
        if (pkg == null || pkg.length() == 0) return null;
        for (AppRepo.Entry e : all) {
            if (pkg.equals(e.pkg)) return e;
        }
        return null;
    }

    private View tile(Context c, final int slot, final AppRepo.Entry e) {
        FrameLayout cell = Ui.frame(c);
        /* 固定半透明蒙版，不打 TAG_CARD；换色时不被 retintCards 覆盖。
         * 圆角 16 配合 Ui.glass 抗锯齿，真机上是平滑圆角而非折线倒角。 */
        cell.setBackground(Ui.glass(16f, 0x24FFFFFF, 0x33FFFFFF));

        LinearLayout col = Ui.col(c);
        col.setGravity(Gravity.CENTER);
        cell.addView(col, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        FrameLayout iconWrap = Ui.frame(c);
        if (e != null) {
            Drawable d = repo.iconOf(e);
            if (d != null) {
                ImageView iv = new ImageView(c);
                iv.setImageDrawable(d);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconWrap.addView(iv, Ui.flGravity(34, 34, Gravity.CENTER));
            } else {
                iconWrap.addView(Ui.icon(c,
                        e.iconPath != null ? e.iconPath : IconPaths.GRID, 30, Palette.TX),
                        Ui.flGravity(34, 34, Gravity.CENTER));
            }
        } else {
            TextView add = Ui.text(c, "+", 24, Palette.TX, false);
            add.setAlpha(0.35f);
            add.setGravity(Gravity.CENTER);
            iconWrap.addView(add, Ui.flGravity(34, 34, Gravity.CENTER));
        }
        col.addView(iconWrap, Ui.lp(36, 36));

        TextView name = Ui.text(c, e != null ? e.label : "添加应用", 12, Palette.TX, true);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (e == null) name.setAlpha(0.45f);
        col.addView(name, Ui.lpm(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                0, 0, 4, 0, 0));

        cell.setOnClickListener(new OnClickListener() {
            public void onClick(View v) {
                if (e == null) {
                    if (listener != null) listener.onPick(slot);
                } else if (listener != null) {
                    listener.onApp(e);
                }
            }
        });
        cell.setOnLongClickListener(new OnLongClickListener() {
            public boolean onLongClick(View v) {
                if (listener != null) listener.onPick(slot);
                return true;
            }
        });
        return cell;
    }
}
