package dev.rustglass.launcher;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.provider.Settings;
import android.os.Bundle;
import dev.rustglass.GlassActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;

public class LauncherActivity extends GlassActivity {
    @Override
    protected void onCreate(Bundle state) {
        writeApps();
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
                // Draw an icon only when it is new or its app was updated.
                File file = new File(getFilesDir(), pkg + ".rgba");
                long changed = new File(r.activityInfo.applicationInfo.sourceDir).lastModified();
                if (file.length() != 96 * 96 * 4 || file.lastModified() < changed) {
                    Bitmap b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
                    Drawable icon = r.loadIcon(pm);
                    icon.setBounds(0, 0, 96, 96);
                    icon.draw(new Canvas(b));
                    ByteBuffer px = ByteBuffer.allocate(96 * 96 * 4);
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

    public void openApp(String pkg) {
        runOnUiThread(() -> {
            Intent i = pkg.equals("settings:")
                    ? new Intent(Settings.ACTION_SETTINGS)
                    : getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) startActivity(i);
        });
    }
}
