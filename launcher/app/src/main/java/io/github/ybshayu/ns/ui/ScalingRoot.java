package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

public class ScalingRoot extends FrameLayout {

    public static final float DESIGN_W = 1280f;
    public static final float DESIGN_H = 720f;
    private static final float[] DISPLAY_SCALES = {0.9f, 1f, 1.15f};
    private int displaySize = 1;
    private float contentScale = 1f;

    public ScalingRoot(Context c) {
        super(c);
    }

    public void setDisplaySize(int size) {
        int next = size >= 0 && size < DISPLAY_SCALES.length ? size : 1;
        if (displaySize == next) return;
        displaySize = next;
        requestLayout();
    }

    public float getContentScale() {
        return contentScale;
    }

    @Override
    protected void onMeasure(int wms, int hms) {
        int w = MeasureSpec.getSize(wms);
        int h = MeasureSpec.getSize(hms);
        View child = getChildCount() > 0 ? getChildAt(0) : null;
        if (child != null) {
            float scale = Math.min(w / DESIGN_W, h / DESIGN_H) * DISPLAY_SCALES[displaySize];
            scale = Math.min(scale, Math.min(w / 1100f, h / 620f));
            contentScale = scale > 0f ? scale : 1f;
            int childW = w > 0 ? (int) Math.ceil(w / (double) contentScale) : 0;
            int childH = h > 0 ? (int) Math.ceil(h / (double) contentScale) : 0;
            child.measure(
                    MeasureSpec.makeMeasureSpec(childW, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(childH, MeasureSpec.EXACTLY));
            child.setPivotX(0);
            child.setPivotY(0);
            child.setScaleX(contentScale);
            child.setScaleY(contentScale);
            child.setTranslationX(0f);
            child.setTranslationY(0f);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        View child = getChildCount() > 0 ? getChildAt(0) : null;
        if (child != null) {
            child.layout(0, 0, child.getMeasuredWidth(), child.getMeasuredHeight());
        }
    }
}
