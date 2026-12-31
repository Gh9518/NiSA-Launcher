package io.github.ybshayu.ns.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

import java.util.Random;

/**
 * v1.0.35：昼夜自动切换的推荐背景，程序化绘制、无自定义图片/视频通道。
 *
 * <p>两套都是「低干扰深蓝」基调，卡片与白字压上去不刺眼、不影响驾驶观看：
 * <ul>
 *   <li>昼间「晴空深蓝」：顶部深蓝 → 中段湖蓝 → 底部墨蓝，柔和天光晕 + 远山剪影；</li>
 *   <li>夜间「静夜墨蓝」：整体再压低一档，微弱星点不抢视线。</li>
 * </ul>
 * 切换完全由 {@code HomeActivity.effectiveNight()}（车灯优先、时段兜底）自动驱动。
 */
public final class WallpaperView extends View {

    public static final int DAY_CLEAR = 1;
    public static final int NIGHT_DEEP = 3;

    public static final String[] NAMES = {"晴空深蓝", "静夜墨蓝"};

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private int preset = DAY_CLEAR;

    /* 星点在夜间绘制；固定种子保证每次布局一致（不闪烁）。 */
    private final float[] starX, starY, starR;
    private static final int STARS = 42;

    public WallpaperView(Context c) {
        super(c);
        Random r = new Random(20261014L);
        starX = new float[STARS];
        starY = new float[STARS];
        starR = new float[STARS];
        for (int i = 0; i < STARS; i++) {
            starX[i] = r.nextFloat();
            starY[i] = r.nextFloat() * 0.58f;
            starR[i] = 0.8f + r.nextFloat() * 1.4f;
        }
    }

    public void setPreset(int which) {
        if (which != DAY_CLEAR && which != NIGHT_DEEP) return;
        if (preset == which) return;
        preset = which;
        invalidate();
    }

    public int preset() {
        return preset;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        if (preset == NIGHT_DEEP) {
            drawSky(canvas, w, h, new int[]{
                    0xFF07131F, 0xFF0B1D2E, 0xFF091624, 0xFF040B12},
                    new float[]{0f, 0.38f, 0.72f, 1f});
            drawGlow(canvas, w, h, 0.46f, 0.52f, 0.52f, 0x142C4A);
            drawStars(canvas, w, h);
            drawRidge(canvas, w, h, 0.76f, 0.07f, 0xFF06101A);
            drawScrim(canvas, w, h, 0.10f);
        } else {
            drawSky(canvas, w, h, new int[]{
                    0xFF2D5F82, 0xFF1C4464, 0xFF10293F, 0xFF0A1828},
                    new float[]{0f, 0.38f, 0.72f, 1f});
            drawGlow(canvas, w, h, 0.46f, 0.52f, 0.55f, 0x2A6B90);
            drawRidge(canvas, w, h, 0.76f, 0.07f, 0xFF0C2032);
            drawScrim(canvas, w, h, 0.08f);
        }
    }

    private void drawSky(Canvas c, int w, int h, int[] colors, float[] pos) {
        p.setShader(new LinearGradient(0, 0, 0, h, colors, pos, Shader.TileMode.CLAMP));
        p.setStyle(Paint.Style.FILL);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    /** 中央柔光：让大面积深蓝不死板，又不抬高顶栏亮度。 */
    private void drawGlow(Canvas c, int w, int h, float cx, float cy, float rw, int color) {
        float x = cx * w, y = cy * h, r = rw * w;
        p.setShader(new RadialGradient(x, y, r,
                new int[]{color, 0x00000000},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    /** 远山剪影：低对比轮廓，不抢卡片内容。 */
    private void drawRidge(Canvas c, int w, int h, float baseY, float amp, int color) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        path.reset();
        path.moveTo(0, h * (baseY + amp));
        int n = 9;
        for (int i = 0; i < n; i++) {
            path.lineTo(w * (i + 0.5f) / n,
                    h * (baseY - amp * (((i * 7) % 5) - 2) / 2f));
        }
        path.lineTo(w, h * (baseY + amp));
        path.lineTo(w, h);
        path.lineTo(0, h);
        path.close();
        c.drawPath(path, p);
    }

    private void drawStars(Canvas c, int w, int h) {
        float k = Math.max(0.35f, h / 720f);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < STARS; i++) {
            float x = starX[i] * w, y = starY[i] * h, r = starR[i] * k;
            p.setColor(0x14FFFFFF);
            c.drawCircle(x, y, r * 2.0f, p);
            p.setColor(0x55FFFFFF);
            c.drawCircle(x, y, r, p);
        }
    }

    private void drawScrim(Canvas c, int w, int h, float alpha) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.BLACK);
        p.setAlpha((int) (255 * alpha));
        c.drawRect(0, 0, w, h, p);
        p.setAlpha(255);
    }
}
