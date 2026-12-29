package dev.rustglass.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.text.format.DateFormat;
import android.view.View;
import java.util.Date;
import java.util.Locale;

/** The wallpaper, the date and a large clock made of glass. */
final class LockView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint clock = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Bitmap photo;
    /** A soft copy of the screen, seen through the digits. */
    private Bitmap soft;
    private Bitmap sharp;

    LockView(Context context, Bitmap photo) {
        super(context);
        this.photo = photo;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        sharp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        paintWallpaper(new Canvas(sharp), w, h);
        // Shrunk far and drawn large again, which blurs it.
        soft = Bitmap.createScaledBitmap(sharp, Math.max(1, w / 24), Math.max(1, h / 24), true);
    }

    private void paintWallpaper(Canvas canvas, int w, int h) {
        if (photo != null) {
            // Fills the screen; what does not fit is cut off evenly.
            float scale = Math.max((float) w / photo.getWidth(), (float) h / photo.getHeight());
            Matrix m = new Matrix();
            m.setScale(scale, scale);
            m.postTranslate((w - photo.getWidth() * scale) / 2, (h - photo.getHeight() * scale) / 2);
            canvas.drawBitmap(photo, m, paint);
            return;
        }
        // Without a photo: large glassy discs in blue and teal.
        paint.setShader(new LinearGradient(0, 0, w, h, 0xFF0B2A8F, 0xFF061338, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        disc(canvas, w * 1.05f, h * 0.22f, h * 0.34f, 0xFF5B8CFF, 0xFF1B3FC4);
        disc(canvas, -w * 0.2f, h * 0.52f, h * 0.33f, 0xFFB8F1E8, 0xFF2AA7C9);
        disc(canvas, w * 0.75f, h * 0.92f, h * 0.38f, 0xFF35D0E8, 0xFF0C4FB0);
        paint.setShader(null);
    }

    private void disc(Canvas canvas, float x, float y, float r, int light, int dark) {
        paint.setShader(new RadialGradient(x - r * 0.35f, y - r * 0.35f, r * 1.5f, light, dark,
                Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, r, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3);
        paint.setColor(0x66FFFFFF);
        canvas.drawCircle(x, y, r, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFFFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float d = getResources().getDisplayMetrics().density;
        float w = getWidth();
        float h = getHeight();
        canvas.drawBitmap(sharp, 0, 0, paint);

        Date now = new Date();
        boolean full = DateFormat.is24HourFormat(getContext());
        String time = new java.text.SimpleDateFormat(full ? "HH:mm" : "h:mm", Locale.getDefault()).format(now);
        String date = DateFormat.format("EEE d MMM", now).toString();
        Typeface heavy = Build.VERSION.SDK_INT >= 28
                ? Typeface.create(Typeface.SANS_SERIF, 700, false)
                : Typeface.create("sans-serif", Typeface.BOLD);
        float top = h * 0.11f;

        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextSize(20 * d);
        paint.setColor(0xF2FFFFFF);
        paint.setShadowLayer(6 * d, 0, d, 0x66000000);
        canvas.drawText(date, w / 2, top, paint);
        paint.clearShadowLayer();

        clock.setTextAlign(Paint.Align.CENTER);
        clock.setTypeface(heavy);
        clock.setTextSize(100 * d);
        // As wide as most of the screen, but never taller than a sixth of it.
        float fit = 100 * d * (w * 0.82f) / Math.max(1, clock.measureText(time));
        clock.setTextSize(Math.min(fit, h * 0.19f));
        float base = top + clock.getTextSize() * 0.92f;

        // The glass: the blurred picture through the digits, a wash of white
        // that fades downwards, and a bright rim.
        BitmapShader through = new BitmapShader(soft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix up = new Matrix();
        up.setScale(w / soft.getWidth(), h / soft.getHeight());
        // Shifted a little, as a thick pane bends what is behind it.
        up.postTranslate(0, -10 * d);
        through.setLocalMatrix(up);
        clock.setStyle(Paint.Style.FILL);
        clock.setShader(through);
        canvas.drawText(time, w / 2, base, clock);
        clock.setShader(new LinearGradient(0, base - clock.getTextSize(), 0, base,
                0xCCFFFFFF, 0x66FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawText(time, w / 2, base, clock);
        clock.setStyle(Paint.Style.STROKE);
        clock.setStrokeWidth(1.5f * d);
        clock.setShader(new LinearGradient(0, base - clock.getTextSize(), w, base,
                0xFFFFFFFF, 0x55FFFFFF, Shader.TileMode.MIRROR));
        canvas.drawText(time, w / 2, base, clock);
        clock.setShader(null);
    }
}
