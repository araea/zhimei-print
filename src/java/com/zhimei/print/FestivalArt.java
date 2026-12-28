package com.zhimei.print;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * 空态里的岁末/新岁小画：一枝横斜的梅枝、几朵朱砂梅花与金色星屑。
 * 纯装饰，不参与触摸与朗读；颜色跟随当前主题与主色。
 */
final class FestivalArt extends View {
    private final Ink ui;
    private final float density;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    FestivalArt(Ink ui) {
        super(ui.context);
        this.ui = ui;
        density = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setFocusable(false);
        setClickable(false);
    }

    private float dp(float value) {
        return value * density;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(width, Math.round(dp(88)));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f;
        int blossom = ui.tertiary;
        int branch = Ink.withAlpha(ui.onSurfaceVariant, 0.42f);

        // 主枝：从左下向中上再挑向右上
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(dp(2.2f));
        paint.setColor(branch);
        path.reset();
        path.moveTo(cx - dp(66), h * 0.82f);
        path.cubicTo(cx - dp(36), h * 0.62f, cx - dp(18), h * 0.38f,
                cx + dp(6), h * 0.30f);
        path.cubicTo(cx + dp(22), h * 0.24f, cx + dp(40), h * 0.26f,
                cx + dp(60), h * 0.12f);
        canvas.drawPath(path, paint);
        // 细枝
        paint.setStrokeWidth(dp(1.4f));
        path.reset();
        path.moveTo(cx - dp(18), h * 0.50f);
        path.quadTo(cx - dp(34), h * 0.36f, cx - dp(52), h * 0.30f);
        canvas.drawPath(path, paint);
        path.reset();
        path.moveTo(cx + dp(28), h * 0.27f);
        path.quadTo(cx + dp(36), h * 0.42f, cx + dp(50), h * 0.46f);
        canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.FILL);

        // 梅花
        drawBlossom(canvas, cx + dp(6), h * 0.30f, dp(10.5f), blossom);
        drawBlossom(canvas, cx - dp(52), h * 0.30f, dp(8f), blossom);
        drawBlossom(canvas, cx + dp(52), h * 0.46f, dp(7.5f), blossom);
        drawBlossom(canvas, cx - dp(30), h * 0.62f, dp(6f), blossom);
        drawBlossom(canvas, cx + dp(60), h * 0.12f, dp(6.5f), blossom);
        // 花苞
        paint.setColor(Ink.withAlpha(ui.tertiary, 0.55f));
        canvas.drawCircle(cx - dp(64), h * 0.80f, dp(2.8f), paint);
        canvas.drawCircle(cx + dp(38), h * 0.20f, dp(2.4f), paint);

        // 金色星屑
        drawStar(canvas, cx - dp(40), h * 0.14f, dp(6f), ui.gold, 0.8f);
        drawStar(canvas, cx + dp(24), h * 0.70f, dp(5f), ui.gold, 0.7f);
        drawStar(canvas, cx - dp(8), h * 0.86f, dp(4f), ui.tertiary, 0.6f);
    }

    private void drawBlossom(Canvas canvas, float cx, float cy, float radius, int color) {
        paint.setColor(Ink.withAlpha(color, 0.56f));
        for (int i = 0; i < 5; i++) {
            double angle = -Math.PI / 2 + i * Math.PI * 2 / 5;
            float px = cx + (float) Math.cos(angle) * radius * 0.58f;
            float py = cy + (float) Math.sin(angle) * radius * 0.58f;
            canvas.drawCircle(px, py, radius * 0.46f, paint);
        }
        paint.setColor(Ink.withAlpha(ui.gold, 0.85f));
        canvas.drawCircle(cx, cy, radius * 0.25f, paint);
    }

    private void drawStar(Canvas canvas, float x, float y, float r, int color, float alpha) {
        paint.setColor(Ink.withAlpha(color, alpha));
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
}
