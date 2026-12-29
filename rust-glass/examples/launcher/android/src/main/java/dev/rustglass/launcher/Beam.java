package dev.rustglass.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowInsets;

/**
 * Where the other phone goes: its top edge reaching in from the top of the
 * screen, with light spreading from the place they touch. Moving while the
 * phones look for each other, still otherwise.
 */
final class Beam extends View {
    static final int LIGHT = 0xFF5AD7FF;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean moving;

    Beam(Context context, boolean searching) {
        super(context);
        // Stays still for people who turned animations off.
        moving = searching && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled());
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        float w = getWidth();
        float h = getHeight();
        float x = w / 2;
        float phone = Math.min(150 * d, w * 0.42f);
        // The other phone shows below the status bar, not under it.
        WindowInsets insets = getRootWindowInsets();
        float tip = (insets == null ? 0 : insets.getSystemWindowInsetTop()) + Math.min(44 * d, h * 0.2f);
        // The light fades out before it reaches the words below.
        float reach = h * 0.55f - tip;

        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new RadialGradient(x, tip, Math.max(1, h * 0.6f),
                0x665AD7FF, 0x005AD7FF, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);

        // Arcs that travel down and fade.
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float time = moving ? (SystemClock.uptimeMillis() % 2400) / 2400f : 0.35f;
        for (int i = 0; i < 3; i++) {
            float t = (time + i / 3f) % 1;
            float r = phone * 0.55f + t * Math.max(0, reach - phone * 0.55f);
            if (r <= 0) continue;
            paint.setColor(LIGHT);
            paint.setAlpha((int) (210 * (1 - t) * Math.min(1, t * 5)));
            paint.setStrokeWidth((4 - 2.5f * t) * d);
            canvas.drawArc(x - r, tip - r, x + r, tip + r, 35, 110, false, paint);
        }

        // The other phone, mostly out of the picture.
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(255);
        paint.setShader(new LinearGradient(0, 0, 0, tip, 0x14FFFFFF, 0x66FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(x - phone / 2, -40 * d, x + phone / 2, tip, 26 * d, 26 * d, paint);
        paint.setShader(null);
        paint.setColor(0xFFFFFFFF);
        canvas.drawRoundRect(x - phone / 4, tip - 2 * d, x + phone / 4, tip + 2 * d, 2 * d, 2 * d, paint);

        if (moving) postInvalidateOnAnimation();
    }
}
