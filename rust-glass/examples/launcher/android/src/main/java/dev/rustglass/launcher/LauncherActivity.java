package dev.rustglass.launcher;

import android.Manifest;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.widget.Toast;
import android.provider.Settings;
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
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class LauncherActivity extends GlassActivity {
    /** Width and height of an icon in pixels, as in lib.rs. */
    private static final int ICON = 144;
    private static final String QUICKDROP = "quickdrop";

    @Override
    protected void onCreate(Bundle state) {
        writeApps();
        writeDock();
        super.onCreate(state);
        askToBeDefault();
    }

    /** Asks once, on the first start, to be the phone's home app. */
    private void askToBeDefault() {
        SharedPreferences prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        if (prefs.getBoolean("asked_default", false)) return;
        prefs.edit().putBoolean("asked_default", true).apply();
        if (Build.VERSION.SDK_INT >= 29) {
            // Android's own popup. It only shows when started for a result.
            RoleManager roles = getSystemService(RoleManager.class);
            if (roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) {
                startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), 1);
            }
            return;
        }
        // Older Android has no popup for this, so ask and open the setting.
        new AlertDialog.Builder(this)
                .setMessage("Do you want to make Glass Launcher your default home app?")
                .setPositiveButton("Yes", (d, w) -> startActivity(new Intent(Settings.ACTION_HOME_SETTINGS)))
                .setNegativeButton("Not now", null)
                .show();
    }

    private void writeApps() {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        Collections.sort(apps, new ResolveInfo.DisplayNameComparator(pm));
        // This package holds two activities: the launcher, which does not list
        // itself, and QuickDrop, which goes first so that it is on Home.
        List<ResolveInfo> own = new ArrayList<>();
        for (Iterator<ResolveInfo> it = apps.iterator(); it.hasNext(); ) {
            ResolveInfo r = it.next();
            if (!r.activityInfo.packageName.equals(getPackageName())) continue;
            if (r.activityInfo.name.equals(QuickDropActivity.class.getName())) own.add(r);
            it.remove();
        }
        apps.addAll(0, own);
        try (PrintWriter list = new PrintWriter(getFilesDir() + "/apps.tsv", "UTF-8")) {
            for (ResolveInfo r : apps) {
                String pkg = key(r);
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
        writeLibrary(pm, apps);
    }

    /** What the launcher calls an app: its package, except for QuickDrop. */
    private String key(ResolveInfo r) {
        return r.activityInfo.packageName.equals(getPackageName()) ? QUICKDROP : r.activityInfo.packageName;
    }

    /** The folders of the App Library: a name, then its packages, with tabs. */
    private void writeLibrary(PackageManager pm, List<ResolveInfo> apps) {
        Map<String, ApplicationInfo> all = new LinkedHashMap<>();
        for (ResolveInfo r : apps) {
            all.put(key(r), r.activityInfo.applicationInfo);
        }
        // QuickDrop has no package of its own to ask about.
        boolean drop = all.remove(QUICKDROP) != null;

        Map<String, Long> installed = new HashMap<>();
        for (String pkg : all.keySet()) {
            try {
                installed.put(pkg, pm.getPackageInfo(pkg, 0).firstInstallTime);
            } catch (PackageManager.NameNotFoundException e) {
                installed.put(pkg, 0L);
            }
        }
        // Most opened first, then newest.
        SharedPreferences opens = getSharedPreferences("opens", MODE_PRIVATE);
        List<String> suggested = new ArrayList<>(all.keySet());
        Collections.sort(suggested, (a, b) -> {
            int used = Integer.compare(opens.getInt(b, 0), opens.getInt(a, 0));
            return used != 0 ? used : Long.compare(installed.get(b), installed.get(a));
        });
        // Only apps the user installed count as added.
        List<String> recent = new ArrayList<>();
        for (Map.Entry<String, ApplicationInfo> app : all.entrySet()) {
            if ((app.getValue().flags & ApplicationInfo.FLAG_SYSTEM) == 0) recent.add(app.getKey());
        }
        Collections.sort(recent, (a, b) -> Long.compare(installed.get(b), installed.get(a)));

        Map<String, List<String>> folders = new LinkedHashMap<>();
        folders.put("Suggestions", suggested.subList(0, Math.min(4, suggested.size())));
        folders.put("Recently Added", recent.subList(0, Math.min(7, recent.size())));
        for (String name : new String[] {"Social", "Entertainment", "Creativity",
                "Productivity & Finance", "Games", "News & Travel", "Utilities"}) {
            folders.put(name, new ArrayList<>());
        }
        for (Map.Entry<String, ApplicationInfo> app : all.entrySet()) {
            folders.get(folderOf(app.getKey(), app.getValue())).add(app.getKey());
        }
        if (drop) folders.get("Utilities").add(0, QUICKDROP);
        try (PrintWriter out = new PrintWriter(getFilesDir() + "/library.tsv", "UTF-8")) {
            for (Map.Entry<String, List<String>> folder : folders.entrySet()) {
                out.println(folder.getKey() + "\t" + String.join("\t", folder.getValue()));
            }
        } catch (IOException e) {
            android.util.Log.e("launcher", "cannot write the library", e);
        }
    }

    /** By the category the app declares, else by words in its package name. */
    private static String folderOf(String pkg, ApplicationInfo app) {
        if (Build.VERSION.SDK_INT >= 26) {
            switch (app.category) {
                case ApplicationInfo.CATEGORY_GAME: return "Games";
                case ApplicationInfo.CATEGORY_AUDIO:
                case ApplicationInfo.CATEGORY_VIDEO: return "Entertainment";
                case ApplicationInfo.CATEGORY_IMAGE: return "Creativity";
                case ApplicationInfo.CATEGORY_SOCIAL: return "Social";
                case ApplicationInfo.CATEGORY_PRODUCTIVITY: return "Productivity & Finance";
                case ApplicationInfo.CATEGORY_NEWS:
                case ApplicationInfo.CATEGORY_MAPS: return "News & Travel";
                default: break;
            }
        }
        if (pkg.matches(".*(dialer|contacts|messag|mms|whatsapp|telegram|instagram|discord|snapchat).*")) {
            return "Social";
        }
        if (pkg.matches(".*(camera|gallery|photo|editor).*")) return "Creativity";
        if (pkg.matches(".*(music|video|player|youtube|netflix|spotify).*")) return "Entertainment";
        if (pkg.matches(".*(bank|pay|wallet|mail|\\.gm$|calendar|docs|notes|drive|office).*")) {
            return "Productivity & Finance";
        }
        return "Utilities";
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

    // What the island shows, written once a second while the launcher is up.
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String written = "";
    private final Runnable status = new Runnable() {
        @Override
        public void run() {
            writeStatus();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(status);
        ReceiveService.sync(this);
        LockService.sync(this);
        // Someone close by is sharing: open QuickDrop ready to receive.
        watching = Nearby.watch(this, () -> startActivity(new Intent(this, QuickDropActivity.class)
                .putExtra("receive", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)));
        SensorManager sensors = (SensorManager) getSystemService(SENSOR_SERVICE);
        Sensor gravity = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        if (gravity == null) gravity = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (gravity != null) sensors.registerListener(twist, gravity, SensorManager.SENSOR_DELAY_UI);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(status);
        if (watching != null) watching.run();
        ((SensorManager) getSystemService(SENSOR_SERVICE)).unregisterListener(twist);
        twisted = 0;
        super.onPause();
    }

    private static final int NEARBY = 2;
    private Runnable watching;
    private int twists;
    /** When the phone was last turned far enough, or 0. */
    private long twisted;

    /** Counts a turn of about 45 degrees to either side and back upright. */
    private final SensorEventListener twist = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            float x = event.values[0];
            float y = event.values[1];
            // Lying nearly flat, the angle of the screen means nothing.
            if (Math.hypot(x, y) < 5) {
                twisted = 0;
                return;
            }
            double angle = Math.abs(Math.toDegrees(Math.atan2(x, y)));
            long now = SystemClock.elapsedRealtime();
            if (angle > 75) {
                // Turned to landscape: not this gesture.
                twisted = 0;
            } else if (angle > 35) {
                twisted = now;
            } else if (angle < 12 && twisted != 0) {
                if (now - twisted < 3000) {
                    twists++;
                    writeStatus();
                }
                twisted = 0;
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        // Once the launcher is in front, so no other popup is in the way.
        if (focused) {
            askToReceive();
            askToNotify();
        }
    }

    /** Asks once, so that a QuickDrop can show itself while the phone is locked. */
    private void askToNotify() {
        SharedPreferences prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT < 33 || prefs.getBoolean("asked_notify", false)) return;
        // After the nearby permissions, so that two popups do not collide.
        for (String p : QuickDropActivity.permissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return;
        }
        prefs.edit().putBoolean("asked_notify", true).apply();
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 4);
        }
    }

    /** Asks once for what receiving a QuickDrop needs, so QuickDrop need not be opened first. */
    private void askToReceive() {
        SharedPreferences prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT < 29 || prefs.getBoolean("asked_nearby", false)) return;
        prefs.edit().putBoolean("asked_nearby", true).apply();
        for (String p : QuickDropActivity.permissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(QuickDropActivity.permissions(), NEARBY);
                return;
            }
        }
        askForBluetooth();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if (request == NEARBY) askForBluetooth();
    }

    /** Android's own popup, if QuickDrop may use Bluetooth and it is off. */
    private void askForBluetooth() {
        for (String p : QuickDropActivity.permissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return;
        }
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter != null && !adapter.isEnabled()) {
            // Started for a result so that the popup knows which app asks.
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 3);
        }
    }

    private static final int PICK_HOME = 11;
    private static final int PICK_LOCK = 12;

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != PICK_HOME && request != PICK_LOCK) || result != RESULT_OK || data == null) return;
        Uri photo = data.getData();
        // A large photo takes a moment; the launcher stays responsive.
        new Thread(() -> {
            try {
                Wallpapers.keep(this, photo, request == PICK_LOCK);
                handler.post(this::writeStatus);
            } catch (IOException | SecurityException e) {
                handler.post(() -> Toast.makeText(this, "That photo could not be used", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void toggleLock() {
        boolean on = !LockService.enabled(this);
        LockService.set(this, on);
        if (on && !Settings.canDrawOverlays(this)) {
            // It starts when the launcher is back with the permission.
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        }
        writeStatus();
    }

    private void writeStatus() {
        StringBuilder out = new StringBuilder();
        out.append("twist\t").append(twists).append('\n');
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery != null) {
            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / Math.max(scale, 1);
            boolean plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            out.append("battery\t").append(level).append('\t').append(plugged ? 1 : 0).append('\n');
        }
        MediaController player = player();
        out.append("access\t").append(hasAccess ? 1 : 0).append('\n');
        MediaMetadata data = player == null ? null : player.getMetadata();
        if (data != null) {
            out.append("media\t").append(isPlaying(player) ? 1 : 0)
                    .append('\t').append(player.getPackageName())
                    .append('\t').append(field(data, MediaMetadata.METADATA_KEY_TITLE))
                    .append('\t').append(field(data, MediaMetadata.METADATA_KEY_ARTIST))
                    .append('\n');
        }
        out.append("lock\t").append(LockService.enabled(this) ? 1 : 0).append('\n');
        out.append("wall\t").append(Wallpapers.home(this).lastModified()).append('\n');
        Date time = new Date();
        out.append("clock\t")
                .append(DateFormat.getTimeFormat(this).format(time).replaceAll("(?i) ?[ap]\\.?m\\.?", ""))
                .append('\t').append(DateFormat.format("EEE, d MMM", time)).append('\n');
        String now = out.toString();
        if (now.equals(written)) return;
        File next = new File(getFilesDir(), "island.tmp");
        try (PrintWriter file = new PrintWriter(next, "UTF-8")) {
            file.write(now);
        } catch (IOException e) {
            android.util.Log.e("launcher", "cannot write the island", e);
            return;
        }
        // Replaced in one step, so the reader never sees half a file.
        if (next.renameTo(new File(getFilesDir(), "island.txt"))) written = now;
    }

    private static String field(MediaMetadata data, String key) {
        String s = data.getString(key);
        return s == null ? "" : s.replaceAll("[\t\n\r]", " ");
    }

    private static boolean isPlaying(MediaController c) {
        PlaybackState state = c.getPlaybackState();
        return state != null && state.getState() == PlaybackState.STATE_PLAYING;
    }

    private boolean hasAccess;

    /** The session that plays, else the latest one. Needs notification access. */
    private MediaController player() {
        try {
            MediaSessionManager manager = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            List<MediaController> all = manager.getActiveSessions(new ComponentName(this, MediaListener.class));
            hasAccess = true;
            for (MediaController c : all) {
                if (isPlaying(c)) return c;
            }
            return all.isEmpty() ? null : all.get(0);
        } catch (SecurityException e) {
            hasAccess = false;
            return null;
        }
    }

    private void control(String command) {
        MediaController c = player();
        if (c == null) return;
        MediaController.TransportControls t = c.getTransportControls();
        if (command.equals("media:previous")) t.skipToPrevious();
        else if (command.equals("media:next")) t.skipToNext();
        else if (isPlaying(c)) t.pause();
        else t.play();
    }

    public void openApp(String pkg) {
        runOnUiThread(() -> {
            if (pkg.equals("wall:home") || pkg.equals("wall:lock")) {
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*"), pkg.equals("wall:lock") ? PICK_LOCK : PICK_HOME);
                return;
            }
            if (pkg.equals("wall:reset")) {
                Wallpapers.home(this).delete();
                Wallpapers.lock(this).delete();
                writeStatus();
                return;
            }
            if (pkg.equals("lock:toggle")) {
                toggleLock();
                return;
            }
            if (pkg.startsWith("media:")) {
                control(pkg);
                return;
            }
            Intent i = pkg.equals("notifications:")
                    ? new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    : pkg.equals(QUICKDROP)
                    ? new Intent(this, QuickDropActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    : getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return;
            if (!pkg.equals("notifications:")) {
                SharedPreferences opens = getSharedPreferences("opens", MODE_PRIVATE);
                opens.edit().putInt(pkg, opens.getInt(pkg, 0) + 1).apply();
            }
            startActivity(i);
        });
    }
}
