package dev.rustglass.launcher;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import dev.rustglass.GlassActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class LauncherActivity extends GlassActivity {
    /** Width and height of an icon in pixels, as in lib.rs. */
    private static final int ICON = 144;

    @Override
    protected void onCreate(Bundle state) {
        writeApps();
        writeDock();
        super.onCreate(state);
    }

    private void writeApps() {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        Collections.sort(apps, new ResolveInfo.DisplayNameComparator(pm));
        try (PrintWriter list = new PrintWriter(getFilesDir() + "/apps.tsv", "UTF-8")) {
            for (ResolveInfo r : apps) {
                String pkg = r.activityInfo.packageName;
                // Draw an icon only when it is new, or its app or the launcher
                // was updated.
                File file = new File(getFilesDir(), pkg + ".rgba");
                long changed = Math.max(
                        new File(r.activityInfo.applicationInfo.sourceDir).lastModified(),
                        new File(getApplicationInfo().sourceDir).lastModified());
                if (file.length() != ICON * ICON * 4 || file.lastModified() < changed) {
                    Bitmap b = drawIcon(r.loadIcon(pm));
                    ByteBuffer px = ByteBuffer.allocate(ICON * ICON * 4);
                    b.copyPixelsToBuffer(px);
                    b.recycle();
                    try (FileOutputStream out = new FileOutputStream(file)) {
                        out.write(px.array());
                    }
                }
                list.println(pkg + "\t" + r.loadLabel(pm).toString().replaceAll("[\t\n]", " "));
            }
        } catch (IOException e) {
            android.util.Log.e("launcher", "cannot list apps", e);
        }
    }

    /**
     * A full square picture of an icon; the launcher rounds the corners.
     * Adaptive icons are drawn from their layers, without the phone's mask.
     * Older icons have their own shape, so they sit on a white square.
     */
    private Bitmap drawIcon(Drawable icon) {
        Bitmap b = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        canvas.drawColor(Color.WHITE);
        if (Build.VERSION.SDK_INT >= 26 && icon instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) icon;
            // The layers are half as large again as the part that shows.
            for (Drawable layer : new Drawable[] {adaptive.getBackground(), adaptive.getForeground()}) {
                if (layer == null) continue;
                layer.setBounds(-ICON / 4, -ICON / 4, ICON + ICON / 4, ICON + ICON / 4);
                layer.draw(canvas);
            }
        } else {
            int edge = ICON / 10;
            icon.setBounds(edge, edge, ICON - edge, ICON - edge);
            icon.draw(canvas);
        }
        return b;
    }

    /** The phone's own dialer, browser, messages and music apps, one per line. */
    private void writeDock() {
        Intent[] wanted = {
            new Intent(Intent.ACTION_DIAL),
            new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC),
        };
        PackageManager pm = getPackageManager();
        try (PrintWriter list = new PrintWriter(getFilesDir() + "/dock.tsv", "UTF-8")) {
            for (Intent want : wanted) {
                // The default app first, then any other that can do the job.
                List<ResolveInfo> found = new ArrayList<>();
                ResolveInfo preferred = pm.resolveActivity(want, PackageManager.MATCH_DEFAULT_ONLY);
                if (preferred != null) found.add(preferred);
                found.addAll(pm.queryIntentActivities(want, 0));
                for (ResolveInfo r : found) {
                    String pkg = r.activityInfo.packageName;
                    // Skips the system's "open with" chooser, which cannot be launched.
                    if (pm.getLaunchIntentForPackage(pkg) != null) {
                        list.println(pkg);
                        break;
                    }
                }
            }
        } catch (IOException e) {
            android.util.Log.e("launcher", "cannot write the dock", e);
        }
    }

    public void openApp(String pkg) {
        runOnUiThread(() -> {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) startActivity(i);
        });
    }
}
