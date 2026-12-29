package dev.rustglass.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Build;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** The photos chosen for the home and lock screens, kept as the app's own copies. */
final class Wallpapers {
    /** The longer side of a copy, in pixels: sharp enough, and quick to load. */
    private static final int LONG = 1600;

    private Wallpapers() {}

    /** Raw pixels, which the Rust side reads without a decoder. */
    static File home(Context context) {
        return new File(context.getFilesDir(), "wall_home.rgba");
    }

    static File lock(Context context) {
        return new File(context.getFilesDir(), "wall_lock.jpg");
    }

    static void keep(Context context, Uri photo, boolean forLock) throws IOException {
        Bitmap b = decode(context, photo);
        File target = forLock ? lock(context) : home(context);
        File next = new File(target.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(next)) {
            if (forLock) {
                b.compress(Bitmap.CompressFormat.JPEG, 92, out);
            } else {
                // Width and height, then the pixels.
                out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(b.getWidth()).putInt(b.getHeight()).array());
                ByteBuffer pixels = ByteBuffer.allocate(b.getWidth() * b.getHeight() * 4);
                b.copyPixelsToBuffer(pixels);
                out.write(pixels.array());
            }
        }
        if (!next.renameTo(target)) throw new IOException("cannot keep the photo");
    }

    private static Bitmap decode(Context context, Uri photo) throws IOException {
        Bitmap b;
        if (Build.VERSION.SDK_INT >= 28) {
            // Turns the picture the way the camera held it.
            b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), photo),
                    (decoder, info, source) -> {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        int longest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                        if (longest > LONG) {
                            decoder.setTargetSize(
                                    Math.max(1, info.getSize().getWidth() * LONG / longest),
                                    Math.max(1, info.getSize().getHeight() * LONG / longest));
                        }
                    });
        } else {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = context.getContentResolver().openInputStream(photo)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > LONG) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            try (InputStream in = context.getContentResolver().openInputStream(photo)) {
                b = BitmapFactory.decodeStream(in, null, o);
            }
        }
        if (b == null) throw new IOException("not a picture");
        return b.getConfig() == Bitmap.Config.ARGB_8888 ? b : b.copy(Bitmap.Config.ARGB_8888, false);
    }
}
