package dev.rustglass.launcher;

import android.annotation.TargetApi;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import java.util.concurrent.BlockingQueue;

/**
 * Receives QuickDrops while QuickDrop is not on screen, also with the phone
 * locked. A sender's offer arrives as a notification with Accept and Decline;
 * accepting needs the phone unlocked.
 */
@TargetApi(29)
public class ReceiveService extends Service {
    private static final int WAITING = 4;
    private static final int OFFER = 5;
    private static final int RESULT = 6;
    private static final String ACCEPT = "accept";
    private static final String DECLINE = "decline";
    private static final String REFRESH = "refresh";

    /** Set while QuickDrop is on screen, which then receives by itself. */
    static volatile boolean screenOpen;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Receiver receiver;
    private BlockingQueue<Boolean> choice;
    private String offer = "";
    private int percent = -1;

    private final BroadcastReceiver radio = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF);
            if (state == BluetoothAdapter.STATE_ON) listen();
            else drop();
        }
    };

    static boolean enabled(Context context) {
        return context.getSharedPreferences("quickdrop", MODE_PRIVATE).getBoolean("background", true);
    }

    static void set(Context context, boolean on) {
        context.getSharedPreferences("quickdrop", MODE_PRIVATE).edit().putBoolean("background", on).apply();
        sync(context);
    }

    /** Starts, refreshes or stops the service to match the setting. */
    static void sync(Context context) {
        if (Build.VERSION.SDK_INT < 29) return;
        Intent service = new Intent(context, ReceiveService.class).setAction(REFRESH);
        boolean allowed = true;
        for (String p : QuickDropActivity.permissions()) {
            allowed &= context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
        }
        if (!enabled(context) || !allowed) {
            context.stopService(service);
            return;
        }
        try {
            context.startForegroundService(service);
        } catch (IllegalStateException | SecurityException e) {
            Log.w("quickdrop", "cannot wait in the background now", e);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager notes = getSystemService(NotificationManager.class);
        notes.createNotificationChannel(
                new NotificationChannel("waiting", "Ready to receive", NotificationManager.IMPORTANCE_MIN));
        notes.createNotificationChannel(
                new NotificationChannel("offer", "Files offered to you", NotificationManager.IMPORTANCE_HIGH));
        registerReceiver(radio, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification waiting = note("waiting")
                .setContentTitle("QuickDrop is ready to receive")
                .setContentText("Also while the phone is locked")
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, QuickDropActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build();
        try {
            startForeground(WAITING, waiting, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (IllegalStateException | SecurityException e) {
            Log.w("quickdrop", "not allowed to wait", e);
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent == null ? null : intent.getAction();
        if (ACCEPT.equals(action)) accept();
        else if (DECLINE.equals(action)) answer(false);
        else if (screenOpen && receiver != null && !receiver.busy()) drop();
        else listen();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(radio);
        main.removeCallbacksAndMessages(null);
        drop();
        super.onDestroy();
    }

    private Notification.Builder note(String channel) {
        return new Notification.Builder(this, channel)
                .setSmallIcon(android.R.drawable.stat_sys_download);
    }

    private void post(int id, Notification n) {
        getSystemService(NotificationManager.class).notify(id, n);
    }

    private void clearOffer() {
        choice = null;
        getSystemService(NotificationManager.class).cancel(OFFER);
    }

    private void drop() {
        if (receiver != null) receiver.stop();
        receiver = null;
        clearOffer();
    }

    private void listen() {
        if (receiver != null || screenOpen) return;
        Receiver next = new Receiver(this, new Receiver.Listener() {
            @Override
            public void status(String message) {}

            @Override
            public void offer(QuickDropActivity.Person from, String about, BlockingQueue<Boolean> answer) {
                choice = answer;
                offer = from.name + " wants to send you " + about;
                // Our glass lock screen would hide the notification.
                LockActivity.dismiss();
                showOffer(null);
            }

            @Override
            public void progress(String message, long done, long size) {
                int now = size > 0 ? (int) (done * 100 / size) : 0;
                if (now == percent) return;
                percent = now;
                post(OFFER, note("waiting")
                        .setContentTitle(message)
                        .setProgress(100, now, size <= 0)
                        .setOngoing(true)
                        .setOnlyAlertOnce(true)
                        .build());
            }

            @Override
            public void done(String message, Uri last, String type) {
                receiver = null;
                boolean offered = !offer.isEmpty();
                clearOffer();
                offer = "";
                if (offered && !message.equals("Declined")) {
                    Notification.Builder b = note("offer").setContentTitle(message).setAutoCancel(true);
                    if (last != null) {
                        b.setContentText("Tap to open").setContentIntent(PendingIntent.getActivity(
                                ReceiveService.this, 1,
                                new Intent(Intent.ACTION_VIEW).setDataAndType(last, type)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
                    }
                    post(RESULT, b.build());
                }
                // Waits for the next one, after a moment so that a failure cannot spin.
                main.postDelayed(ReceiveService.this::listen, 3000);
            }
        });
        if (next.start(false) == null) receiver = next;
    }

    private PendingIntent action(String which, int code) {
        return PendingIntent.getService(this, code,
                new Intent(this, ReceiveService.class).setAction(which), PendingIntent.FLAG_IMMUTABLE);
    }

    private void showOffer(String hint) {
        Notification.Action.Builder accept = new Notification.Action.Builder(null, "Accept", action(ACCEPT, 2));
        // Android asks for the PIN or fingerprint before it acts.
        if (Build.VERSION.SDK_INT >= 31) accept.setAuthenticationRequired(true);
        post(OFFER, note("offer")
                .setContentTitle(offer)
                .setContentText(hint == null ? "Unlock to accept" : hint)
                .setStyle(new Notification.BigTextStyle().bigText(hint == null ? "Unlock to accept" : hint))
                .setCategory(Notification.CATEGORY_CALL)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .addAction(accept.build())
                .addAction(new Notification.Action.Builder(null, "Decline", action(DECLINE, 3)).build())
                .build());
    }

    private void accept() {
        if (choice == null) return;
        if (getSystemService(KeyguardManager.class).isDeviceLocked()) {
            showOffer("Unlock the phone, then tap Accept");
            return;
        }
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifi != null && !wifi.isWifiEnabled()) {
            showOffer("Turn Wi-Fi on, then tap Accept");
            return;
        }
        percent = -1;
        post(OFFER, note("waiting").setContentTitle("Connecting...").setProgress(0, 0, true)
                .setOngoing(true).build());
        answer(true);
    }

    private void answer(boolean yes) {
        if (choice != null) choice.offer(yes);
        choice = null;
        if (!yes) getSystemService(NotificationManager.class).cancel(OFFER);
    }
}
