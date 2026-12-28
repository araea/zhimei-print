package com.zhimei.print;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

import java.util.Random;

/**
 * 纸面底纹：暖纸纵向渐变 + 很轻的纸纤维 + 岁末/新岁的梅枝与金屑。
 *
 * <p>全部是低透明度装饰，不参与朗读也不拦截触摸；只在根布局重绘时画一次，
 * 不随列表滚动重绘。颜色来自 {@link Ink}，浅/深与四套主色自动适配。</p>
 */
final class Backdrop extends Drawable {
    private static final int FIBERS = 46;

    private final Ink ui;
    private final Festival.Info festival;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private final float[] fibers;
    private final float[] stars;

    Backdrop(Ink ui, Festival.Info festival) {
        this.ui = ui;
        this.festival = festival == null ? Festival.OFF : festival;
        density = ui.context.getResources().getDisplayMetrics().density;
        Random random = new Random(0x5A4D5052L);
        fibers = new float[FIBERS * 4];
        for (int i = 0; i < FIBERS; i++) {
            fibers[i * 4] = random.nextFloat();
            fibers[i * 4 + 1] = random.nextFloat();
            fibers[i * 4 + 2] = 0.03f + random.nextFloat() * 0.10f;
            fibers[i * 4 + 3] = random.nextFloat();
        }
        stars = new float[7 * 3];
        for (int i = 0; i < 7; i++) {
            stars[i * 3] = random.nextFloat();
            stars[i * 3 + 1] = random.nextFloat();
            stars[i * 3 + 2] = 0.5f + random.nextFloat();
        }
    }

    @Override
    public void draw(Canvas canvas) {
        int w = getBounds().width();
        int h = getBounds().height();
        if (w <= 0 || h <= 0) return;
        // 纵向暖纸渐变
        paint.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                ui.surface, Ink.mix(ui.surface, ui.surfaceContainer, 0.55f),
                android.graphics.Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        // 纸纤维：极淡的横向短丝，给整屏一点手工纸的厚度
        paint.setStrokeWidth(Math.max(1f, density * 0.6f));
        for (int i = 0; i < FIBERS; i++) {
            float x = fibers[i * 4] * w;
            float y = fibers[i * 4 + 1] * h;
            float length = (18f + fibers[i * 4 + 2] * 260f) * density;
            boolean light = (i & 1) == 0;
            paint.setColor(Ink.withAlpha(light ? ui.surfaceLow : ui.onSurface,
                    light ? 0.16f : 0.018f));
            canvas.drawLine(x, y, Math.min(w, x + length), y, paint);
        }

        if (festival.active()) drawNewYear(canvas, w, h);
    }

    private void drawNewYear(Canvas canvas, int w, int h) {
        float dp = density;
        // 从状态栏下方探出，避免和系统状态栏图标打架。
        float top = dp * 58;
        int blossom = festival.phase == Festival.Phase.NEW_YEAR ? ui.gold : ui.tertiary;
        int branchColor = Ink.withAlpha(ui.dark ? ui.onSurface : ui.onSurfaceVariant, 0.16f);

        // 右上角探出的梅枝：只占右侧一小段，绕开状态栏与标题
        float sx = w + dp * 4;
        float sy = top + dp * 8;
        path.reset();
        path.moveTo(sx, sy + dp * 28);
        path.cubicTo(sx - dp * 32, sy + dp * 13, sx - dp * 62, sy + dp * 24,
                sx - dp * 98, sy + dp * 8);
        path.cubicTo(sx - dp * 118, sy, sx - dp * 132, sy + dp * 12,
                sx - dp * 150, sy + dp * 4);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp * 2.0f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(branchColor);
        canvas.drawPath(path, paint);
        path.reset();
        path.moveTo(sx - dp * 52, sy + dp * 17);
        path.quadTo(sx - dp * 68, sy - dp * 6, sx - dp * 86, sy - dp * 9);
        paint.setStrokeWidth(dp * 1.4f);
        canvas.drawPath(path, paint);
        path.reset();
        path.moveTo(sx - dp * 108, sy + dp * 6);
        path.quadTo(sx - dp * 112, sy + dp * 22, sx - dp * 122, sy + dp * 32);
        canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.FILL);

        // 梅花：五瓣 + 金色花心
        float[][] flowers = {
                {sx - dp * 98, sy + dp * 8, 0.95f},
                {sx - dp * 144, sy + dp * 4, 0.74f},
                {sx - dp * 86, sy - dp * 9, 0.68f},
                {sx - dp * 122, sy + dp * 32, 0.62f},
                {sx - dp * 60, sy - dp * 18, 0.0f},
        };
        for (float[] f : flowers) {
            if (f[2] <= 0) {
                // 花苞：一粒圆点
                paint.setColor(Ink.withAlpha(blossom, 0.34f));
                canvas.drawCircle(f[0], f[1], dp * 2.4f, paint);
                continue;
            }
            drawBlossom(canvas, f[0], f[1], dp * 6.8f * f[2], blossom);
        }

        // 金色四角星屑：报头与底部各几粒
        for (int i = 0; i < 7; i++) {
            float x = stars[i * 3] * w;
            float y = (i < 4 ? 0.075f + stars[i * 3 + 1] * 0.10f
                    : 0.62f + stars[i * 3 + 1] * 0.33f) * h;
            // 中间区域让给纸单，星屑只落在两侧边缘
            if (x > w * 0.22f && x < w * 0.78f) x = x < w / 2f ? w * 0.07f : w * 0.93f;
            drawStar(canvas, x, y, dp * (3.2f + stars[i * 3 + 2] * 3.4f), i);
        }
    }

    private void drawBlossom(Canvas canvas, float cx, float cy, float radius, int color) {
        paint.setColor(Ink.withAlpha(color, 0.36f));
        for (int i = 0; i < 5; i++) {
            double angle = -Math.PI / 2 + i * Math.PI * 2 / 5;
            float px = cx + (float) Math.cos(angle) * radius * 0.58f;
            float py = cy + (float) Math.sin(angle) * radius * 0.58f;
            canvas.drawCircle(px, py, radius * 0.46f, paint);
        }
        paint.setColor(Ink.withAlpha(ui.gold, 0.72f));
        canvas.drawCircle(cx, cy, radius * 0.26f, paint);
    }

    private void drawStar(Canvas canvas, float x, float y, float r, int index) {
        boolean gold = festival.phase == Festival.Phase.NEW_YEAR || (index % 2 == 0);
        paint.setColor(Ink.withAlpha(gold ? ui.gold : ui.tertiary, 0.46f));
        float inner = r * 0.24f;
        path.reset();
        for (int i = 0; i < 8; i++) {
            double angle = Math.PI / 4 * i;
            float radius = (i & 1) == 0 ? r : inner;
            float px = x + (float) Math.cos(angle) * radius;
            float py = y + (float) Math.sin(angle) * radius;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        path.close();
        canvas.drawPath(path, paint);
    }

    @Override
    public void setAlpha(int alpha) {
        // 底色始终不透明；装饰透明度在内部已按角色调低。
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        // 不需要滤镜。
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }

    /** 供报头装饰等复用：把颜色混合成更淡的一层。 */
    static int fade(int color, float alpha) {
        return Color.argb(Math.round(255 * alpha), Color.red(color), Color.green(color),
                Color.blue(color));
    }
}
