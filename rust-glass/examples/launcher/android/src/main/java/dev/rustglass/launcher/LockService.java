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
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.media.AudioManager;
import android.util.Log;

/** Puts the lock screen up as the screen turns off, ready for the next look. */
public class LockService extends Service {
    private static final int NOTE = 3;

    static boolean enabled(Context context) {
        return context.getSharedPreferences("lock", MODE_PRIVATE).getBoolean("on", false);
    }

    static void set(Context context, boolean on) {
        context.getSharedPreferences("lock", MODE_PRIVATE).edit().putBoolean("on", on).apply();
        sync(context);
    }

    /** Starts or stops the service to match the setting. */
    static void sync(Context context) {
        Intent service = new Intent(context, LockService.class);
        // "Display over other apps" is what lets it open from the background.
        if (!enabled(context) || !Settings.canDrawOverlays(context)) {
            context.stopService(service);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service);
            else context.startService(service);
        } catch (IllegalStateException | SecurityException e) {
            Log.w("lock", "cannot start now", e);
        }
    }

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Not over a call: the screen also goes dark against the ear.
            int mode = getSystemService(AudioManager.class).getMode();
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                    || mode == AudioManager.MODE_RINGTONE) {
                return;
            }
            startActivity(new Intent(LockService.this, LockActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        registerReceiver(screen, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTE, note());
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(screen);
        super.onDestroy();
    }

    private Notification note() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, LauncherActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("lock", "Lock screen", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, "lock");
        } else {
            b = new Notification.Builder(this);
        }
        return b.setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Glass lock screen is on")
                .setContentText("Turn it off in the launcher's customization")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }
}
