package dev.rustglass.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;

/** A ball of turning colours: it spins and breathes while the assistant is busy. */
final class Orb extends View {
    private static final int[] COLOURS = {0xFF5AD7FF, 0xFF7C6BFF, 0xFFFF6BB5, 0xFF5AD7FF};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix turn = new Matrix();
    private boolean busy;
    private SweepGradient colours;

    Orb(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setBusy(boolean now) {
        // Stays still for people who turned animations off.
        busy = now && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled());
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float x = getWidth() / 2f;
        float y = getHeight() / 2f;
        float beat = busy ? (float) Math.sin(SystemClock.uptimeMillis() / 220.0) : 0;
        float r = Math.min(x, y) * (0.82f + 0.12f * beat);
        if (colours == null) colours = new SweepGradient(x, y, COLOURS, null);
        turn.setRotate(busy ? (SystemClock.uptimeMillis() % 3000) * 0.12f : 30, x, y);
        colours.setLocalMatrix(turn);
        paint.setShader(colours);
        canvas.drawCircle(x, y, r, paint);
        // A highlight near the top makes it a ball of glass.
        paint.setShader(new RadialGradient(x - r * 0.3f, y - r * 0.4f, r,
                0xCCFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, r, paint);
        if (busy) postInvalidateOnAnimation();
    }
}
