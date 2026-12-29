package dev.rustglass.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * The privacy screen: black over every app while the phone leans to one side,
 * clear again when it is held straight. Leaning back, as when reading, does
 * not count. A long press on the black, or the notification, turns it off.
 */
public class PrivacyService extends Service implements SensorEventListener {
    private static final int NOTE = 2;
    private static final String OFF = "off";
    /** Degrees of sideways lean that black the screen, and that clear it. */
    private static final int DARK = 25;
    private static final int CLEAR = 15;

    private TextView cover;

    static boolean enabled(Context context) {
        return context.getSharedPreferences("privacy", MODE_PRIVATE).getBoolean("on", false);
    }

    static void set(Context context, boolean on) {
        context.getSharedPreferences("privacy", MODE_PRIVATE).edit().putBoolean("on", on).apply();
        sync(context);
    }

    /** Starts or stops the service to match the setting. */
    static void sync(Context context) {
        Intent service = new Intent(context, PrivacyService.class);
        if (!enabled(context) || !Settings.canDrawOverlays(context)) {
            context.stopService(service);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service);
            else context.startService(service);
        } catch (IllegalStateException | SecurityException e) {
            Log.w("privacy", "cannot start now", e);
        }
    }

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) rest();
            else watch();
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screen, filter);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTE, note());
        }
        if (intent != null && OFF.equals(intent.getAction())) {
            set(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (getSystemService(PowerManager.class).isInteractive()) watch();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(screen);
        rest();
        super.onDestroy();
    }

    private Notification note() {
        PendingIntent off = PendingIntent.getService(this, 0,
                new Intent(this, PrivacyService.class).setAction(OFF), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("privacy", "Privacy screen", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "privacy");
        } else {
            b = new Notification.Builder(this);
        }
        return b.setSmallIcon(android.R.drawable.ic_secure)
                .setContentTitle("Privacy screen is on")
                .setContentText("Tap to turn it off")
                .setContentIntent(off)
                .setOngoing(true)
                .build();
    }

    private void watch() {
        SensorManager sensors = getSystemService(SensorManager.class);
        sensors.unregisterListener(this);
        Sensor gravity = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        if (gravity == null) gravity = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (gravity != null) sensors.registerListener(this, gravity, SensorManager.SENSOR_DELAY_UI);
    }

    private void rest() {
        getSystemService(SensorManager.class).unregisterListener(this);
        uncover();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onSensorChanged(SensorEvent event) {
        float x = event.values[0];
        float y = event.values[1];
        float z = event.values[2];
        // Sideways is along the short edge when upright, the long one when turned.
        int turned = getSystemService(WindowManager.class).getDefaultDisplay().getRotation();
        boolean landscape = turned == Surface.ROTATION_90 || turned == Surface.ROTATION_270;
        float side = landscape ? y : x;
        float rest = landscape ? x : y;
        double lean = Math.abs(Math.toDegrees(Math.atan2(side, Math.hypot(rest, z))));
        if (lean > DARK) cover();
        else if (lean < CLEAR) uncover();
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @SuppressWarnings("deprecation")
    private void cover() {
        if (cover != null || !Settings.canDrawOverlays(this)) return;
        TextView black = new TextView(this);
        black.setBackgroundColor(Color.BLACK);
        black.setTextColor(0x66FFFFFF);
        black.setText("Hold the phone straight\nLong press to turn off");
        black.setGravity(Gravity.CENTER);
        black.setOnLongClickListener(v -> {
            set(this, false);
            return true;
        });
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE);
        if (Build.VERSION.SDK_INT >= 30) p.setFitInsetsTypes(0);
        getSystemService(WindowManager.class).addView(black, p);
        cover = black;
    }

    private void uncover() {
        if (cover == null) return;
        getSystemService(WindowManager.class).removeView(cover);
        cover = null;
    }
}
