package dev.rustglass.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;

/**
 * The file, carried in a bubble of liquid glass. While the phones look for each
 * other it floats and reaches for the other phone at the top edge. A sent file
 * leaves it drop by drop upwards; a received one arrives the same way and fills
 * it. When all is there it bursts.
 */
final class Bubble extends View {
    static final int SENDING = 0;
    static final int RECEIVING = 1;

    private static final int DROPS = 6;
    private static final float BURST = 700;

    // Kept apart so that it can be tried outside the phone.
    // AGSL-START
    private static final String GLASS = ""
            + "uniform shader backdrop;\n"
            + "uniform shader content;\n"
            + "uniform float time;\n"
            + "uniform float2 center;\n"
            + "uniform float radius;\n"
            + "uniform float wobble;\n"
            + "uniform float level;\n"
            + "uniform float side;\n"
            + "uniform float4 tab;\n"
            + "uniform float3 drops[6];\n"
            + "float smin(float a, float b, float k) {\n"
            + "  float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);\n"
            + "  return mix(b, a, h) - k * h * (1.0 - h);\n"
            + "}\n"
            + "float scene(float2 p) {\n"
            + "  float2 q = p - center;\n"
            + "  float a = atan(q.y, q.x);\n"
            + "  float r = radius * (1.0 + wobble * (0.016 * sin(3.0 * a + time * 2.3)\n"
            + "      + 0.010 * sin(5.0 * a - time * 3.1) + 0.011 * sin(2.0 * a + time * 1.4)));\n"
            + "  float d = length(q) - r;\n"
            + "  for (int i = 0; i < 6; i++) {\n"
            + "    if (drops[i].z > 0.5) d = smin(d, length(p - drops[i].xy) - drops[i].z, radius * 0.34 + 1.0);\n"
            + "  }\n"
            // The top edge of the other phone, which the liquid clings to.
            + "  float2 t = abs(p - float2(tab.x, tab.y - 400.0)) - float2(tab.z, 400.0) + tab.w;\n"
            + "  float edge = length(max(t, 0.0)) + min(max(t.x, t.y), 0.0) - tab.w;\n"
            + "  return smin(d, edge, radius * 0.36 + 1.0);\n"
            + "}\n"
            + "half4 main(float2 p) {\n"
            + "  float d = scene(p);\n"
            + "  half4 behind = backdrop.eval(p);\n"
            + "  if (d > 40.0) return behind;\n"
            + "  float3 outside = float3(behind.rgb) * (1.0 - 0.20 * exp(-max(d, 0.0) / 14.0));\n"
            + "  if (d > 1.0) return half4(half3(outside), 1.0);\n"
            + "  float2 n = float2(scene(p + float2(2.0, 0.0)) - scene(p - float2(2.0, 0.0)),\n"
            + "                    scene(p + float2(0.0, 2.0)) - scene(p - float2(0.0, 2.0)));\n"
            // Where two edges are equally near there is no direction, and so no bend.
            + "  float sure = clamp((length(n) - 1.0) / 2.5, 0.0, 1.0);\n"
            + "  n = n / max(length(n), 0.001);\n"
            + "  float depth = clamp(-d / (radius * 0.55 + 1.0), 0.0, 1.0);\n"
            + "  float bend = (1.0 - depth) * (1.0 - depth) * sure;\n"
            // A lens: what is behind is pulled inwards near the rim, each colour a little differently.
            + "  float2 shift = -n * bend * radius * 0.55;\n"
            + "  float3 c = float3(backdrop.eval(p + shift * 1.16).r, backdrop.eval(p + shift).g,\n"
            + "                    backdrop.eval(p + shift * 0.84).b);\n"
            + "  c = c * 1.08 + 0.055;\n"
            + "  if (level > 0.001) {\n"
            + "    float top = center.y + radius - 2.0 * radius * level\n"
            + "        + sin(p.x * 0.030 + time * 3.2) * 7.0 + sin(p.x * 0.017 - time * 2.1) * 5.0;\n"
            + "    float wet = smoothstep(top - 1.5, top + 1.5, p.y);\n"
            + "    c = mix(c, float3(0.20, 0.72, 1.0), wet * 0.42);\n"
            + "    c += float3(0.55) * exp(-abs(p.y - top) / 3.0);\n"
            + "  }\n"
            + "  float2 at = p - center + shift * 0.30;\n"
            + "  float2 box = abs(at) - float2(side * 0.5 - side * 0.24);\n"
            + "  float corner = length(max(box, 0.0)) + min(max(box.x, box.y), 0.0) - side * 0.24;\n"
            + "  if (side > 1.0 && corner < 1.0) {\n"
            + "    half4 thing = content.eval(at + float2(side * 0.5));\n"
            + "    float shown = clamp(0.5 - corner, 0.0, 1.0);\n"
            + "    c = mix(c, float3(thing.rgb) + c * (1.0 - float(thing.a)), shown * 0.97);\n"
            + "  }\n"
            + "  float2 light = normalize(float2(-0.55, -0.85));\n"
            + "  float rim = smoothstep(-9.0, 0.0, d);\n"
            + "  c += rim * (0.16 + 0.55 * pow(max(dot(n, light), 0.0), 2.0) + 0.30 * pow(max(dot(n, -light), 0.0), 3.0));\n"
            // A thin film of colour, as on soap, only at the very edge.
            + "  float film = smoothstep(-radius * 0.22 - 1.0, 0.0, d);\n"
            + "  float turn = atan(n.y, n.x) * 2.0 + time * 0.9;\n"
            + "  c += film * film * 0.13 * (cos(float3(0.0, 2.1, 4.2) + turn));\n"
            + "  float2 glint = p - center - float2(-0.40, -0.52) * radius;\n"
            + "  glint = float2(glint.x * 0.8 + glint.y * 0.6, -glint.x * 0.6 + glint.y * 0.8);\n"
            + "  c += 0.80 * exp(-dot(glint * float2(1.0, 2.3), glint * float2(1.0, 2.3)) / (radius * radius * 0.055 + 1.0));\n"
            + "  float2 low = p - center - float2(0.42, 0.50) * radius;\n"
            + "  c += 0.35 * exp(-dot(low, low) / (radius * radius * 0.012 + 1.0));\n"
            + "  return half4(half3(mix(outside, clamp(c, 0.0, 1.0), clamp(0.5 - d, 0.0, 1.0))), 1.0);\n"
            + "}\n";
    // AGSL-END

    private final int role;
    private final Bitmap content;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    /** People who turned animations off get a still bubble. */
    private final boolean still;
    private final float[] drops = new float[DROPS * 3];

    private RuntimeShader glass;
    private Bitmap backdrop;
    private float progress = -1;
    private boolean moving;
    private float shownProgress;
    private long burstAt;
    private Runnable burst;
    private long last;
    // A spring for the size, so that changes arrive with a little give.
    private float size;
    private float speed;
    private float poke;
    private float pokeX;
    private float pokeY;

    Bubble(Context context, int role, Bitmap content) {
        super(context);
        this.role = role;
        this.content = content;
        still = Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /** Files are moving now; below zero the amount is not known. */
    void setProgress(float part) {
        moving = true;
        progress = part;
        invalidate();
    }

    /** Bursts, then runs {@code after}. */
    void burst(Runnable after) {
        if (still) {
            after.run();
            return;
        }
        burstAt = SystemClock.uptimeMillis();
        burst = after;
        invalidate();
    }

    /** A finger makes it quiver. */
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN || e.getActionMasked() == MotionEvent.ACTION_MOVE) {
            poke = 1;
            pokeX = e.getX();
            pokeY = e.getY();
            invalidate();
            return true;
        }
        return super.onTouchEvent(e);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (w <= 0 || h <= 0) return;
        backdrop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        paintBackdrop(new Canvas(backdrop), w, h);
        if (Build.VERSION.SDK_INT < 33) return;
        glass = new RuntimeShader(GLASS);
        glass.setInputShader("backdrop",
                new BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
    }

    /** Deep water with a few soft lights, which gives the glass something to bend. */
    private void paintBackdrop(Canvas canvas, int w, int h) {
        paint.setShader(new LinearGradient(0, 0, 0, h, 0xFF1B3F96, 0xFF060C22, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        light(canvas, w * 0.12f, h * 0.20f, w * 0.55f, 0x885AD7FF);
        light(canvas, w * 0.95f, h * 0.40f, w * 0.60f, 0x77775BFF);
        light(canvas, w * 0.40f, h * 0.55f, w * 0.45f, 0x44FF6BB5);
        paint.setShader(null);
    }

    private void light(Canvas canvas, float x, float y, float r, int colour) {
        paint.setShader(new RadialGradient(x, y, r, colour, colour & 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, r, paint);
    }

    private static float ease(float t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    private void drop(int i, float x, float y, float r) {
        drops[i * 3] = x;
        drops[i * 3 + 1] = y;
        drops[i * 3 + 2] = r;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (backdrop == null) return;
        float d = getResources().getDisplayMetrics().density;
        float w = getWidth();
        float h = getHeight();
        long now = SystemClock.uptimeMillis();
        float step = last == 0 ? 0.016f : Math.min(0.05f, (now - last) / 1000f);
        last = now;
        float time = still ? 0.6f : (now % 600000) / 1000f;

        WindowInsets insets = getRootWindowInsets();
        float tip = (insets == null ? 0 : insets.getSystemWindowInsetTop()) + 40 * d;
        float full = Math.min(w * 0.27f, h * 0.15f);
        float x = w / 2;
        float home = Math.max(tip + full * 1.55f, h * 0.34f);
        float y = home + (still ? 0 : (float) Math.sin(time * 1.6f) * 7 * d);

        if (moving && progress >= 0) shownProgress += (progress - shownProgress) * Math.min(1, step * 8);
        float part = moving ? (progress < 0 ? 0.5f : shownProgress) : 0;
        float wanted = full;
        for (int i = 0; i < DROPS; i++) drop(i, 0, 0, 0);

        if (moving) {
            // What leaves a sender shrinks it; what reaches a receiver grows it.
            wanted = full * (role == SENDING ? 1 - 0.34f * part : 0.66f + 0.34f * part);
            for (int i = 0; i < 5 && !still; i++) {
                float t = (time * 0.62f + i / 5f) % 1;
                float along = role == SENDING ? ease(t) : 1 - ease(t);
                float from = y - wanted * 0.6f;
                float sway = (float) Math.sin(i * 2.4f + time * 2) * full * 0.20f * (float) Math.sin(t * Math.PI);
                drop(i, x + sway, from + (tip - 6 * d - from) * along,
                        full * 0.15f * (float) Math.sin(Math.PI * (0.12f + 0.76f * t)));
            }
        } else if (!still) {
            float beat = (time % 2.8f) / 2.8f;
            float reach = (float) Math.pow(Math.sin(Math.PI * beat), 4);
            if (role == SENDING) {
                // Stretches a finger of liquid up to the other phone, and lets go.
                drop(0, x, y - full * (0.75f + 0.55f * reach), full * 0.30f * reach);
                drop(1, x, y - full - (y - full - tip) * reach * 0.8f, full * 0.16f * reach);
            } else {
                // A drop hangs from the other phone, swells, and draws back.
                drop(0, x, tip + full * (0.05f + 0.50f * reach), full * (0.14f + 0.12f * reach));
            }
            drop(2, x + (float) Math.cos(time * 0.9f) * full * 1.22f,
                    y + (float) Math.sin(time * 0.9f) * full * 0.80f, full * 0.11f);
            drop(3, x + (float) Math.cos(time * 0.6f + 3) * full * 1.30f,
                    y + (float) Math.sin(time * 0.6f + 3) * full * 0.95f, full * 0.07f);
        }

        if (size == 0) size = still ? wanted : wanted * 0.2f;
        speed += (wanted - size) * 140 * step;
        speed *= (float) Math.exp(-9 * step);
        size = still ? wanted : size + speed * step;
        float radius = size;
        float side = radius * 1.12f;
        float level = moving && role == RECEIVING && progress >= 0 ? shownProgress : 0;

        if (burstAt != 0) {
            float t = Math.min(1, (now - burstAt) / BURST);
            // A last breath in, then apart.
            radius = size * (t < 0.25f ? 1 + 0.6f * t : 1.15f * (1 - ease((t - 0.25f) / 0.45f)));
            side = t < 0.25f ? radius * 1.12f : 0;
            float out = ease((t - 0.2f) / 0.8f);
            for (int i = 0; i < DROPS; i++) {
                float a = (float) (i * Math.PI * 2 / DROPS + 0.5);
                float far = size * (0.3f + 2.0f * out);
                drop(i, x + (float) Math.cos(a) * far, y + (float) Math.sin(a) * far + 40 * d * out * out,
                        t < 0.2f ? 0 : size * 0.26f * (1 - out));
            }
            if (t >= 1 && burst != null) {
                Runnable after = burst;
                burst = null;
                post(after);
            }
        }

        poke = Math.max(0, poke - step * 1.4f);
        if (poke > 0 && Math.hypot(pokeX - x, pokeY - y) < full * 1.8f && drops[5 * 3 + 2] < 1) {
            drop(5, x + (pokeX - x) * 0.85f, y + (pokeY - y) * 0.85f, full * 0.24f * poke);
        }
        float wobble = still ? 0 : 1 + 2.2f * poke + Math.min(2, Math.abs(speed) / (full + 1));
        float phone = Math.min(150 * d, w * 0.42f);

        if (Build.VERSION.SDK_INT >= 33 && glass != null) {
            glass.setFloatUniform("time", time);
            glass.setFloatUniform("center", x, y);
            glass.setFloatUniform("radius", Math.max(1, radius));
            glass.setFloatUniform("wobble", wobble);
            glass.setFloatUniform("level", level);
            glass.setFloatUniform("tab", x, tip, phone / 2, 26 * d);
            glass.setFloatUniform("drops", drops);
            glass.setFloatUniform("side", content == null ? 0 : Math.max(0, side));
            glass.setInputShader("content", picture(Math.max(2, side)));
            paint.setShader(glass);
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
        } else {
            drawPlain(canvas, x, y, radius, side, tip, phone, d);
        }
        if (!still) postInvalidateOnAnimation();
    }

    /** The picture inside, sized to a square of {@code side} pixels. */
    private Shader picture(float side) {
        Bitmap b = content != null ? content : backdrop;
        BitmapShader s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        float scale = side / Math.min(b.getWidth(), b.getHeight());
        m.setScale(scale, scale);
        m.postTranslate((side - b.getWidth() * scale) / 2, (side - b.getHeight() * scale) / 2);
        s.setLocalMatrix(m);
        return s;
    }

    /** Before Android 13 there is no shader to bend light with: a simpler bubble. */
    private void drawPlain(Canvas canvas, float x, float y, float radius, float side, float tip,
            float phone, float d) {
        canvas.drawBitmap(backdrop, 0, 0, null);
        paint.setColor(0x33FFFFFF);
        canvas.drawRoundRect(x - phone / 2, -40 * d, x + phone / 2, tip, 26 * d, 26 * d, paint);
        canvas.drawCircle(x, y, radius, paint);
        for (int i = 0; i < DROPS; i++) {
            if (drops[i * 3 + 2] >= 1) canvas.drawCircle(drops[i * 3], drops[i * 3 + 1], drops[i * 3 + 2], paint);
        }
        if (content != null && side > 1) {
            paint.setColor(0xFFFFFFFF);
            canvas.drawBitmap(content, null, new RectF(x - side / 2, y - side / 2, x + side / 2, y + side / 2),
                    paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * d);
        paint.setColor(0x99FFFFFF);
        canvas.drawCircle(x, y, radius, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
    }
}
