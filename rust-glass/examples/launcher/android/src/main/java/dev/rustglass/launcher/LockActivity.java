package dev.rustglass.launcher;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.List;

/**
 * A lock screen over Android's own. It protects nothing by itself: swiping up
 * leads to the phone's PIN or fingerprint as before. Press and hold to change
 * the wallpaper.
 */
public class LockActivity extends Activity {
    private static final int PICK = 1;
    private static LockActivity showing;

    /** Steps aside, so that Android's lock screen shows a notification. */
    static void dismiss() {
        if (showing != null) showing.finish();
    }

    private LockView view;
    private TextView battery;
    private LinearLayout music;
    private TextView song;
    private TextView play;
    private float from;
    private boolean torch;
    /** The phone really locked while this was up, so a later unlock is one. */
    private boolean wasLocked;

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Unlocked by fingerprint: get out of the way. Android also says the
            // user is present when the screen wakes before the phone has locked.
            if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
                if (wasLocked) finish();
            } else {
                noteLock();
                update();
            }
        }
    };

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        show();
        IntentFilter filter = new IntentFilter(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(events, filter);
        showing = this;
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(events);
        if (showing == this) showing = null;
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        noteLock();
        update();
    }

    private void noteLock() {
        if (getSystemService(KeyguardManager.class).isDeviceLocked()) wasLocked = true;
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        // Only swiping up leaves.
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable glass(float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(0x40000000);
        d.setCornerRadius(radius);
        d.setStroke(2, 0x66FFFFFF);
        return d;
    }

    private TextView text(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private TextView control(String label, String spoken, View.OnClickListener click) {
        TextView t = text(label, 22);
        t.setContentDescription(spoken);
        t.setOnClickListener(click);
        t.setFocusable(true);
        return t;
    }

    private void show() {
        Bitmap photo = BitmapFactory.decodeFile(Wallpapers.lock(this).getPath());
        FrameLayout root = new FrameLayout(this);
        view = new LockView(this, photo);
        view.setOnLongClickListener(v -> {
            customize();
            return true;
        });
        // Swipe up to unlock; the long press still works.
        view.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) from = e.getRawY();
            // A finger that is swiping is not one that is holding still.
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && Math.abs(from - e.getRawY()) > dp(16)) {
                v.cancelLongPress();
            }
            // The whole screen follows the finger up, and springs back if let go early.
            View whole = (View) v.getParent();
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                whole.setTranslationY(Math.min(0, e.getRawY() - from));
            }
            if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                if (from - e.getRawY() > dp(120)) {
                    unlock();
                }
                whole.animate().translationY(0).setDuration(380)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(1.4f)).start();
            }
            return false;
        });
        view.setContentDescription("Lock screen. Swipe up to unlock, press and hold to change the wallpaper.");
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) {
                    unlock();
                    return true;
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        foot.setPadding(dp(24), 0, dp(24), dp(44));

        music = new LinearLayout(this);
        music.setOrientation(LinearLayout.VERTICAL);
        music.setPadding(dp(16), dp(12), dp(16), dp(8));
        music.setBackground(glass(dp(28)));
        song = text("", 15);
        song.setSingleLine(true);
        music.addView(song);
        LinearLayout keys = new LinearLayout(this);
        play = control("\u25B6", "Play or pause", v -> media(0));
        keys.addView(control("\u23EE", "Previous", v -> media(-1)), new LinearLayout.LayoutParams(0, dp(48), 1));
        keys.addView(play, new LinearLayout.LayoutParams(0, dp(48), 1));
        keys.addView(control("\u23ED", "Next", v -> media(1)), new LinearLayout.LayoutParams(0, dp(48), 1));
        music.addView(keys);
        foot.addView(music, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(20), 0, 0);
        TextView light = control("\uD83D\uDD26", "Flashlight", v -> toggleTorch());
        light.setBackground(glass(dp(28)));
        row.addView(light, new LinearLayout.LayoutParams(dp(56), dp(56)));
        battery = text("", 14);
        row.addView(battery, new LinearLayout.LayoutParams(0, -2, 1));
        TextView camera = control("\uD83D\uDCF7", "Camera", v -> {
            try {
                startActivity(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE));
            } catch (ActivityNotFoundException | SecurityException e) {
                Toast.makeText(this, "No camera app can open here", Toast.LENGTH_SHORT).show();
            }
        });
        camera.setBackground(glass(dp(28)));
        row.addView(camera, new LinearLayout.LayoutParams(dp(56), dp(56)));
        foot.addView(row, new LinearLayout.LayoutParams(-1, -2));

        int width = Math.min(getResources().getDisplayMetrics().widthPixels, dp(480));
        root.addView(foot, new FrameLayout.LayoutParams(width, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        setContentView(root);
        update();
    }

    private void update() {
        if (view == null) return;
        view.invalidate();
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b != null) {
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100
                    / Math.max(1, b.getIntExtra(BatteryManager.EXTRA_SCALE, 100));
            boolean plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            battery.setText((plugged ? "Charging " : "") + level + "%\nSwipe up to unlock");
        }
        MediaController player = player();
        MediaMetadata data = player == null ? null : player.getMetadata();
        music.setVisibility(data == null ? View.GONE : View.VISIBLE);
        if (data == null) return;
        String title = data.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = data.getString(MediaMetadata.METADATA_KEY_ARTIST);
        song.setText((title == null ? "" : title) + (artist == null ? "" : ", " + artist));
        play.setText(playing(player) ? "\u23F8" : "\u25B6");
    }

    private static boolean playing(MediaController c) {
        PlaybackState s = c.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_PLAYING;
    }

    /** Needs the notification access that the island asks for. */
    private MediaController player() {
        try {
            MediaSessionManager manager = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            List<MediaController> all = manager.getActiveSessions(new ComponentName(this, MediaListener.class));
            for (MediaController c : all) {
                if (playing(c)) return c;
            }
            return all.isEmpty() ? null : all.get(0);
        } catch (SecurityException e) {
            return null;
        }
    }

    private void media(int step) {
        MediaController c = player();
        if (c == null) return;
        if (step < 0) c.getTransportControls().skipToPrevious();
        else if (step > 0) c.getTransportControls().skipToNext();
        else if (playing(c)) c.getTransportControls().pause();
        else c.getTransportControls().play();
        view.postDelayed(this::update, 400);
    }

    private void toggleTorch() {
        CameraManager cameras = getSystemService(CameraManager.class);
        try {
            for (String id : cameras.getCameraIdList()) {
                if (Boolean.TRUE.equals(cameras.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                    cameras.setTorchMode(id, !torch);
                    torch = !torch;
                    return;
                }
            }
        } catch (CameraAccessException | IllegalArgumentException e) {
            Toast.makeText(this, "The flashlight is in use", Toast.LENGTH_SHORT).show();
        }
    }

    private void unlock() {
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (Build.VERSION.SDK_INT >= 26 && keyguard.isKeyguardLocked()) {
            keyguard.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() {
                    finish();
                }
            });
        } else {
            finish();
        }
    }

    /** Choosing a photo needs the phone unlocked. */
    private void customize() {
        if (getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            Toast.makeText(this, "Unlock first, then use Lock screen photo in the launcher", Toast.LENGTH_LONG).show();
            return;
        }
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*"), PICK);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK || result != RESULT_OK || data == null) return;
        Uri photo = data.getData();
        try {
            Wallpapers.keep(this, photo, true);
            show();
        } catch (IOException | SecurityException e) {
            Toast.makeText(this, "That photo could not be used", Toast.LENGTH_SHORT).show();
        }
    }
}
