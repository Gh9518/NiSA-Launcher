package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * v1.0.26：音乐播放控件里的细进度线（4px 高，圆角）。
 *
 * <p>两页音乐卡共用：底轨半透明白、已播部分强调蓝；只负责按比例绘制，
 * 时间文本由卡片自己排版。
 */
public class PlayProgressView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float ratio;
    private int trackColor = 0x33FFFFFF;
    private int fillColor = Palette.ACC;

    public PlayProgressView(Context c) {
        super(c);
    }

    public void setColors(int track, int fill) {
        if (trackColor == track && fillColor == fill) return;
        trackColor = track;
        fillColor = fill;
        invalidate();
    }

    public void setRatio(float r) {
        if (Float.isNaN(r) || r < 0f) r = 0f;
        if (r > 1f) r = 1f;
        if (Math.abs(r - ratio) < 0.001f) return;
        ratio = r;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = h * 0.5f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(trackColor);
        rect.set(0f, 0f, w, h);
        canvas.drawRoundRect(rect, r, r, paint);
        if (ratio > 0f) {
            paint.setColor(fillColor);
            float fw = Math.min(w, Math.max(h, w * ratio));
            rect.set(0f, 0f, fw, h);
            canvas.drawRoundRect(rect, r, r, paint);
        }
    }
}
