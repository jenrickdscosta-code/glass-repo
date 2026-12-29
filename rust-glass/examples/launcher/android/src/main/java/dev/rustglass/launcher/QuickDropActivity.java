package dev.rustglass.launcher;

import android.Manifest;
import android.widget.ProgressBar;
import android.util.TypedValue;
import android.text.TextUtils;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.content.ActivityNotFoundException;
import android.annotation.TargetApi;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Sends files to a phone held top to top with this one. The receiver announces
 * itself over Bluetooth; the sender connects once the signal is so strong that
 * the phones must be touching. They agree on a key, show each other's name and
 * photo, and after the receiver accepts, the files go over Wi-Fi Direct.
 */
@TargetApi(29)
public class QuickDropActivity extends Activity {
    private static final int PERMISSIONS = 1;
    private static final int WIFI_ON = 2;
    private static final int BLUETOOTH_ON = 3;
    private static final int PICK_FILES = 4;
    private static final int PICK_PHOTO = 5;
    private static final int CONNECT_PERMISSION = 6;
    private static final int BLUETOOTH_PROMPT = 7;

    private static final UUID SERVICE = UUID.fromString("7b1f0c52-9d0e-4f43-a0f1-5c2d9a7e1b10");
    /** Marks the two bytes of the port in the announcement; no real company. */
    private static final int COMPANY = 0xFFFF;
    /** Signal strength, in dBm, that counts as touching. */
    private static final int TOUCHING = -50;
    private static final int MAX_FILES = 100;
    private static final int CHUNK = 256 * 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean sending;
    /** Changes when a transfer ends, so its late callbacks are ignored. */
    private volatile int session;
    private boolean busy;
    private boolean resumed;
    /** On the first screen, where a sender close by starts receiving. */
    private boolean atHome;
    private Runnable watching;
    private List<Uri> files = new ArrayList<>();

    private TextView status;
    private ProgressBar bar;
    /** The buttons of the card, replaced by Cancel while files move. */
    private LinearLayout actions;
    /** The last file received, for the Open button. */
    private Uri lastUri;
    private String lastType;
    private WifiP2pManager wifi;
    private WifiP2pManager.Channel channel;
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advertising;
    private BluetoothLeScanner scanner;
    private ScanCallback scanning;
    private volatile BluetoothServerSocket bluetoothServer;
    private volatile BluetoothSocket bluetooth;
    private volatile ServerSocket server;
    private volatile Socket socket;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        wifi = getSystemService(WifiP2pManager.class);
        if (wifi != null) channel = wifi.initialize(this, getMainLooper(), null);
        Intent intent = getIntent();
        files = shared(intent);
        showHome(null);
        if (!files.isEmpty()) start(true);
        else if (intent.getBooleanExtra("receive", false)) start(false);
        else askForBluetooth();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        watch();
    }

    @Override
    protected void onPause() {
        resumed = false;
        stopWatching();
        super.onPause();
    }

    private void watch() {
        stopWatching();
        if (resumed && atHome && files.isEmpty()) watching = Nearby.watch(this, () -> start(false));
    }

    private void stopWatching() {
        if (watching != null) watching.run();
        watching = null;
    }

    /** The files of a Share from another app. */
    @SuppressWarnings("deprecation")
    private static List<Uri> shared(Intent intent) {
        List<Uri> found = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri one = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (one != null) found.add(one);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> many = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (many != null) {
                for (Uri u : many) {
                    if (u != null && found.size() < MAX_FILES) found.add(u);
                }
            }
        }
        // Only content other apps hand out, never a path into this app's own files.
        for (int i = found.size() - 1; i >= 0; i--) {
            if (!"content".equals(found.get(i).getScheme())) found.remove(i);
        }
        return found;
    }

    @Override
    protected void onStop() {
        // The radios are not kept while out of sight.
        if (busy) showHome("Stopped");
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        stopSession();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (busy) showHome(null);
        else super.onBackPressed();
    }

    // ----- screens -----

    // Night blue, white, and one light: the moment two phones touch.
    private static final int INK = 0xFF081028;
    private static final int TIDE = 0xFF17357E;
    private static final int GLASS = 0x24FFFFFF;
    private static final int SOFT = 0xB3FFFFFF;
    private static final int DONE = 0xFF6EF2B0;
    private static final int FAILED = 0xFFFFA99C;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable fade(int top, int bottom) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {top, bottom});
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        return l;
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(dp(2), 1);
        return t;
    }

    private static void strong(TextView t) {
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    /** A full-width button: solid white for the main action, glass for the rest. */
    private Button button(String label, boolean main, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(17);
        strong(b);
        b.setTextColor(main ? INK : Color.WHITE);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(main ? 0x33081028 : 0x40FFFFFF),
                round(main ? Color.WHITE : GLASS, dp(18)), null));
        b.setOnClickListener(click);
        return b;
    }

    private void add(LinearLayout to, View v, int height, int above) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, height);
        p.topMargin = dp(above);
        to.addView(v, p);
    }

    /**
     * Shows a screen clear of the system bars and keyboard, and no wider than
     * reads well on a tablet.
     */
    private void show(View background, View behind, LinearLayout content) {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(background.getBackground());
        if (behind != null) root.addView(behind, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout safe = new FrameLayout(this);
        int width = Math.min(getResources().getDisplayMetrics().widthPixels, dp(480));
        content.setPadding(dp(24), dp(16), dp(24), dp(20));
        safe.addView(content, new FrameLayout.LayoutParams(width, -1, Gravity.CENTER_HORIZONTAL));
        root.addView(safe, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            safe.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();
    }

    private View backdrop() {
        View v = new View(this);
        v.setBackground(fade(TIDE, INK));
        return v;
    }

    /** A round picture of a person: their photo, or else their initial. */
    private View face(String name, byte[] photo, int size) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(round(0xFF2B5BD7, size / 2f));
        f.setClipToOutline(true);
        TextView initial = text(initial(name), 1, Color.WHITE);
        initial.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.42f);
        initial.setGravity(Gravity.CENTER);
        f.addView(initial, new FrameLayout.LayoutParams(-1, -1));
        Bitmap b = decode(photo);
        if (b != null) {
            ImageView picture = new ImageView(this);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            picture.setImageBitmap(b);
            f.addView(picture, new FrameLayout.LayoutParams(-1, -1));
        }
        return f;
    }

    private static String initial(String name) {
        return name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase();
    }

    /** The first screen: what just happened, then Send and Receive. */
    private void showHome(String message) {
        stopSession();
        LinearLayout l = column();

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("QuickDrop", 30, Color.WHITE);
        strong(title);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        View me = face(myName(), myPhoto(), dp(48));
        me.setContentDescription("Your name and photo");
        me.setClickable(true);
        me.setFocusable(true);
        me.setOnClickListener(v -> showProfile());
        top.addView(me, new LinearLayout.LayoutParams(dp(48), dp(48)));
        // Below the other phone at the top of the picture.
        add(l, top, -2, 52);

        if (message != null) add(l, banner(message), -2, 16);

        l.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        boolean sharing = !files.isEmpty();
        TextView heading = text(sharing
                ? (files.size() == 1 ? name(files.get(0)) : files.size() + " files ready")
                : "Touch tops to share", 24, Color.WHITE);
        strong(heading);
        add(l, heading, -2, 0);
        add(l, text(sharing
                ? "Open QuickDrop on the other phone and tap Receive."
                : "One of you sends, the other receives. No internet needed.", 16, SOFT), -2, 8);

        add(l, button(sharing ? (files.size() == 1 ? "Send this file" : "Send these files") : "Send files",
                true, v -> {
                    if (files.isEmpty()) {
                        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("*/*")
                                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK_FILES);
                    } else {
                        start(true);
                    }
                }), dp(58), 24);
        add(l, button("Receive", false, v -> {
            files = new ArrayList<>();
            start(false);
        }), dp(58), 12);

        show(backdrop(), new Beam(this, false), l);
        atHome = true;
        watch();
    }

    /** How the last transfer ended. */
    private View banner(String message) {
        boolean good = message.startsWith("Sent") || message.startsWith("Saved");
        LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(16), dp(14), dp(12), dp(14));
        b.setBackground(round(GLASS, dp(18)));
        View dot = new View(this);
        dot.setBackground(round(good ? DONE : FAILED, dp(5)));
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(dp(10), dp(10));
        at.rightMargin = dp(12);
        b.addView(dot, at);
        b.addView(text(message, 15, Color.WHITE), new LinearLayout.LayoutParams(0, -2, 1));
        if (message.startsWith("Saved") && lastUri != null) {
            Uri uri = lastUri;
            String type = lastType;
            Button open = button("Open", false, v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, type)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                } catch (ActivityNotFoundException e) {
                    showHome("No app here can open that file. It is in the QuickDrop folder.");
                }
            });
            b.addView(open, new LinearLayout.LayoutParams(dp(84), dp(48)));
        }
        b.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return b;
    }

    private void showProfile() {
        atHome = false;
        stopWatching();
        LinearLayout l = column();
        TextView title = text("How others see you", 24, Color.WHITE);
        strong(title);
        add(l, title, -2, 8);

        View me = face(myName(), myPhoto(), dp(168));
        me.setContentDescription("Change your photo");
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(dp(168), dp(168));
        at.topMargin = dp(32);
        l.addView(me, at);

        EditText name = new EditText(this);
        name.setText(myName());
        name.setHint("Your name");
        name.setHintTextColor(SOFT);
        name.setTextColor(Color.WHITE);
        name.setTextSize(20);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        name.setBackground(round(GLASS, dp(18)));
        Runnable keep = () -> prefs().edit().putString("name", name.getText().toString().trim()).apply();
        View.OnClickListener choose = v -> {
            keep.run();
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*"), PICK_PHOTO);
        };
        me.setOnClickListener(choose);
        Button change = button("Change photo", false, choose);
        add(l, change, dp(48), 16);
        add(l, name, dp(58), 12);

        l.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        add(l, button("Save", true, v -> {
            keep.run();
            showHome(null);
        }), dp(58), 12);
        show(backdrop(), null, l);
    }

    /** Waiting for the other phone, under the light that shows where it goes. */
    private void showWaiting(String title, String message) {
        LinearLayout l = column();
        // The lower half is for words; the light has the upper one.
        l.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        TextView heading = text(title, 28, Color.WHITE);
        strong(heading);
        heading.setGravity(Gravity.CENTER);
        add(l, heading, -2, 0);
        status = text(message, 17, SOFT);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(l, status, -2, 8);
        if (sending && !files.isEmpty()) {
            TextView what = text(files.size() == 1 ? name(files.get(0)) : files.size() + " files", 15, Color.WHITE);
            what.setSingleLine(true);
            what.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            what.setPadding(dp(16), dp(10), dp(16), dp(10));
            what.setBackground(round(GLASS, dp(20)));
            LinearLayout.LayoutParams chip = new LinearLayout.LayoutParams(-2, -2);
            chip.topMargin = dp(20);
            l.addView(what, chip);
        }
        actions = column();
        add(l, actions, -2, 32);
        add(l, button("Cancel", false, v -> showHome(null)), dp(58), 12);
        show(backdrop(), new Beam(this, true), l);
    }

    /** The other person, filling the screen, with what can be done. */
    private void showCard(Person other, String about, Button... buttons) {
        FrameLayout card = new FrameLayout(this);
        View ground = new View(this);
        ground.setBackground(fade(0xFF2B5BD7, INK));
        Bitmap photo = decode(other.photo);
        if (photo != null) {
            ImageView picture = new ImageView(this);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            picture.setImageBitmap(photo);
            card.addView(picture, new FrameLayout.LayoutParams(-1, -1));
            // Darkens the foot of the photo so that the words can be read.
            View shade = new View(this);
            shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0x00081028, 0x33081028, 0xF2081028}));
            card.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        } else {
            TextView initial = text(initial(other.name), 180, 0x40FFFFFF);
            initial.setGravity(Gravity.CENTER);
            card.addView(initial, new FrameLayout.LayoutParams(-1, -1));
        }

        LinearLayout over = column();
        over.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        TextView name = text(other.name, 44, Color.WHITE);
        name.setTypeface(Typeface.create(Typeface.SERIF, Typeface.BOLD));
        name.setGravity(Gravity.CENTER);
        name.setShadowLayer(dp(8), 0, dp(2), 0x99000000);
        add(over, name, -2, 0);
        status = text(about, 17, Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(over, status, -2, 8);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(Beam.LIGHT));
        bar.setIndeterminateTintList(ColorStateList.valueOf(Beam.LIGHT));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x66FFFFFF));
        bar.setVisibility(View.INVISIBLE);
        add(over, bar, dp(8), 16);
        actions = column();
        for (Button b : buttons) add(actions, b, dp(58), 12);
        add(over, actions, -2, 8);

        // The card drops in from the top, where the other phone is.
        over.setTranslationY(-dp(48));
        over.setAlpha(0);
        show(ground, card, over);
        over.animate().translationY(0).alpha(1).setDuration(350).start();
        over.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    /** Files are moving: only Cancel is left to do. */
    private void transferring() {
        if (actions == null || bar == null) return;
        actions.removeAllViews();
        add(actions, button("Cancel", false, v -> showHome("Stopped before all files arrived")), dp(58), 12);
        bar.setVisibility(View.VISIBLE);
    }

    /** Where the current file is; a size below one means it is not known. */
    private void progress(int from, String message, long done, long size) {
        onMain(from, () -> {
            if (status != null) status.setText(message);
            if (bar != null) {
                bar.setIndeterminate(size <= 0);
                if (size > 0) bar.setProgress((int) Math.min(1000, done * 1000 / size));
            }
        });
    }

    // ----- profile -----

    private static final class Person {
        final String name;
        final byte[] photo;

        Person(String name, byte[] photo) {
            this.name = name;
            this.photo = photo;
        }
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("quickdrop", MODE_PRIVATE);
    }

    private String myName() {
        String name = prefs().getString("name", "");
        return name.isEmpty() ? Build.MODEL : name;
    }

    private byte[] myPhoto() {
        try (InputStream in = openFileInput("quickdrop_me.jpg")) {
            return readAll(in, 1 << 20);
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int n; (n = in.read(chunk)) > 0; ) {
            all.write(chunk, 0, n);
            if (all.size() > limit) throw new IOException("too large");
        }
        return all.toByteArray();
    }

    /** A picture no larger than about 1024 pixels, or null. */
    private static Bitmap decode(byte[] data) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1024) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    /** Keeps a small copy, quick to send over Bluetooth. */
    private void keepPhoto(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return;
            Bitmap b = decode(readAll(in, 32 << 20));
            if (b == null) return;
            float scale = Math.min(1, 480f / Math.max(b.getWidth(), b.getHeight()));
            Bitmap small = Bitmap.createScaledBitmap(b,
                    Math.max(1, Math.round(b.getWidth() * scale)),
                    Math.max(1, Math.round(b.getHeight() * scale)), true);
            try (FileOutputStream out = openFileOutput("quickdrop_me.jpg", MODE_PRIVATE)) {
                small.compress(Bitmap.CompressFormat.JPEG, 75, out);
            }
        } catch (IOException | SecurityException e) {
            android.util.Log.w("quickdrop", "cannot keep the photo", e);
        }
    }

    // ----- permissions and radios -----

    static String[] permissions() {
        List<String> wanted = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            wanted.add(Manifest.permission.BLUETOOTH_ADVERTISE);
            wanted.add(Manifest.permission.BLUETOOTH_CONNECT);
            wanted.add(Manifest.permission.BLUETOOTH_SCAN);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            wanted.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        } else {
            // Android 12 wants both kinds asked for together.
            wanted.add(Manifest.permission.ACCESS_FINE_LOCATION);
            wanted.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        return wanted.toArray(new String[0]);
    }

    /** Checks permissions and radios, then goes on to send or receive. */
    private void start(boolean send) {
        sending = send;
        if (Build.VERSION.SDK_INT < 29) {
            showHome("QuickDrop needs Android 10 or newer.");
            return;
        }
        for (String p : permissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(permissions(), PERMISSIONS);
                return;
            }
        }
        WifiManager radio = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        BluetoothAdapter adapter = adapter();
        if (channel == null || radio == null || adapter == null) {
            showHome("This phone lacks Wi-Fi Direct or Bluetooth.");
        } else if (!adapter.isEnabled()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), BLUETOOTH_ON);
        } else if (!radio.isWifiEnabled()) {
            startActivityForResult(new Intent(Settings.Panel.ACTION_WIFI), WIFI_ON);
        } else if (send) {
            find();
        } else {
            announce();
        }
    }

    /** Android's own popup to turn Bluetooth on, as soon as QuickDrop opens. */
    private void askForBluetooth() {
        BluetoothAdapter adapter = adapter();
        if (Build.VERSION.SDK_INT < 29 || adapter == null || adapter.isEnabled()) return;
        // Android 12 wants this permission before it shows the popup.
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, CONNECT_PERMISSION);
            return;
        }
        startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), BLUETOOTH_PROMPT);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == CONNECT_PERMISSION) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) askForBluetooth();
            return;
        }
        for (String p : permissions()) {
            // Approximate location alone does not let nearby phones be found.
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                showHome("QuickDrop needs those permissions. Allow them in App info.");
                return;
            }
        }
        start(sending);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == WIFI_ON) {
            // The panel gives no result.
            WifiManager radio = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (radio.isWifiEnabled()) start(sending);
            else showHome("Turn Wi-Fi on to use QuickDrop.");
            return;
        }
        if (result != RESULT_OK) {
            if (request == BLUETOOTH_ON || request == BLUETOOTH_PROMPT) {
                showHome("Turn Bluetooth on to use QuickDrop.");
            }
            return;
        }
        if (request == BLUETOOTH_ON) {
            start(sending);
        } else if (request == PICK_PHOTO && data != null && data.getData() != null) {
            keepPhoto(data.getData());
            showProfile();
        } else if (request == PICK_FILES && data != null) {
            files = new ArrayList<>();
            ClipData many = data.getClipData();
            if (many != null) {
                for (int i = 0; i < Math.min(many.getItemCount(), MAX_FILES); i++) {
                    files.add(many.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                files.add(data.getData());
            }
            if (!files.isEmpty()) start(true);
        }
    }

    private BluetoothAdapter adapter() {
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        return manager == null ? null : manager.getAdapter();
    }

    private void begin() {
        stopSession();
        busy = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void stopSession() {
        atHome = false;
        stopWatching();
        session++;
        busy = false;
        status = null;
        bar = null;
        actions = null;
        main.removeCallbacksAndMessages(null);
        stopAnnouncing();
        stopFinding();
        close(bluetoothServer);
        close(bluetooth);
        close(server);
        close(socket);
        bluetoothServer = null;
        bluetooth = null;
        server = null;
        socket = null;
        if (wifi != null && channel != null) {
            try {
                wifi.cancelConnect(channel, null);
                wifi.removeGroup(channel, null);
            } catch (SecurityException e) {
                // The permission is not there, so neither is a group.
            }
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void stopAnnouncing() {
        try {
            if (advertiser != null) advertiser.stopAdvertising(advertising);
        } catch (IllegalStateException | SecurityException e) {
            // Bluetooth was turned off meanwhile.
        }
        advertiser = null;
    }

    private void stopFinding() {
        try {
            if (scanner != null) scanner.stopScan(scanning);
        } catch (IllegalStateException | SecurityException e) {
            // Bluetooth was turned off meanwhile.
        }
        scanner = null;
    }

    private static void close(Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException e) {
            // Already closed.
        }
    }

    private void onMain(int from, Runnable r) {
        main.post(() -> {
            if (from == session) r.run();
        });
    }

    private void say(int from, String message) {
        onMain(from, () -> {
            if (status != null) status.setText(message);
        });
    }

    private void finishSession(int from, String message) {
        onMain(from, () -> {
            files = new ArrayList<>();
            showHome(message);
        });
    }

    // ----- the secured channel -----

    /** Messages sealed with a key for each direction, counted so none repeats. */
    private static final class Link {
        final DataInputStream in;
        final DataOutputStream out;
        private final byte[] sendKey;
        private final byte[] receiveKey;
        private long sent;
        private long received;
        /** The name of the person at the other end, for messages. */
        String peer = "";

        Link(DataInputStream in, DataOutputStream out, byte[] sendKey, byte[] receiveKey) {
            this.in = in;
            this.out = out;
            this.sendKey = sendKey;
            this.receiveKey = receiveKey;
        }

        void send(byte[] data, int length) throws IOException, GeneralSecurityException {
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, sendKey, sent++).doFinal(data, 0, length);
            out.writeInt(sealed.length);
            out.write(sealed);
            out.flush();
        }

        void send(byte[] data) throws IOException, GeneralSecurityException {
            send(data, data.length);
        }

        byte[] receive() throws IOException, GeneralSecurityException {
            int length = in.readInt();
            if (length < 16 || length > CHUNK + 16) throw new IOException("bad message");
            byte[] sealed = new byte[length];
            in.readFully(sealed);
            return cipher(Cipher.DECRYPT_MODE, receiveKey, received++).doFinal(sealed);
        }

        private static Cipher cipher(int mode, byte[] key, long count) throws GeneralSecurityException {
            byte[] iv = ByteBuffer.allocate(12).putInt(0).putLong(count).array();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            return c;
        }
    }

    /** Agrees on a secret with the other phone, which nobody listening learns. */
    private static byte[] agree(DataInputStream in, DataOutputStream out)
            throws IOException, GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair mine = generator.generateKeyPair();
        byte[] open = mine.getPublic().getEncoded();
        out.writeShort(open.length);
        out.write(open);
        out.flush();
        int length = in.readUnsignedShort();
        if (length > 512) throw new IOException("bad key");
        byte[] theirs = new byte[length];
        in.readFully(theirs);
        PublicKey other = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(theirs));
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(mine.getPrivate());
        agreement.doPhase(other, true);
        return agreement.generateSecret();
    }

    private static byte[] key(byte[] secret, int use) throws GeneralSecurityException {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        hash.update((byte) use);
        return hash.digest(secret);
    }

    private interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] message(Writer writer) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        writer.write(new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    private static DataInputStream reader(byte[] message) {
        return new DataInputStream(new ByteArrayInputStream(message));
    }

    private byte[] profile() throws IOException {
        String name = myName();
        byte[] photo = myPhoto();
        return message(out -> {
            out.writeUTF(name.substring(0, Math.min(40, name.length())));
            out.writeInt(photo.length);
            out.write(photo);
        });
    }

    private static Person person(DataInputStream in) throws IOException {
        String name = in.readUTF();
        int length = in.readInt();
        if (length < 0 || length > CHUNK) throw new IOException("bad photo");
        byte[] photo = new byte[length];
        in.readFully(photo);
        return new Person(name, photo);
    }

    // ----- sending -----

    /** Looks for a receiving phone, until one is so close it must be touching. */
    private void find() {
        begin();
        int from = session;
        showWaiting("Hold the tops together", "Tap Receive on the other phone");
        scanner = adapter().getBluetoothLeScanner();
        if (scanner == null) {
            showHome("Bluetooth is not ready");
            return;
        }
        Map<String, Integer> close = new HashMap<>();
        Map<String, Long> last = new HashMap<>();
        BluetoothDevice[] nearest = {null};
        int[] best = {Integer.MIN_VALUE, 0};
        scanning = new ScanCallback() {
            private boolean done;

            @Override
            public void onScanResult(int type, ScanResult result) {
                ScanRecord record = result.getScanRecord();
                byte[] data = record == null ? null : record.getManufacturerSpecificData(COMPANY);
                if (done || from != session || data == null || data.length < 2) return;
                int psm = (data[0] & 0xFF) << 8 | (data[1] & 0xFF);
                BluetoothDevice device = result.getDevice();
                if (result.getRssi() > best[0]) {
                    best[0] = result.getRssi();
                    best[1] = psm;
                    nearest[0] = device;
                }
                // Three strong signals in a row, not one lucky one.
                String id = device.getAddress();
                long now = System.currentTimeMillis();
                Long before = last.put(id, now);
                int run = result.getRssi() < TOUCHING ? 0
                        : before != null && now - before < 1500 ? close.getOrDefault(id, 0) + 1 : 1;
                close.put(id, run);
                if (run >= 3) {
                    done = true;
                    connect(from, device, psm);
                }
            }

            @Override
            public void onScanFailed(int error) {
                finishSession(from, "Bluetooth search failed (" + error + ")");
            }
        };
        scanner.startScan(
                Collections.singletonList(
                        new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build()),
                new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                scanning);
        // A Glass Launcher close by hears this and starts receiving.
        advertiser = adapter().getBluetoothLeAdvertiser();
        if (advertiser != null) {
            advertising = new AdvertiseCallback() {};
            advertiser.startAdvertising(
                    new AdvertiseSettings.Builder()
                            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                            .setConnectable(false)
                            .setTimeout(0)
                            .build(),
                    new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(Nearby.SENDING)).build(),
                    advertising);
        }
        // Phones differ in signal strength, so there is a way round.
        main.postDelayed(() -> {
            if (from != session || scanner == null || actions == null) return;
            add(actions, button("Not connecting? Use the nearest", true, v -> {
                if (nearest[0] == null) say(from, "No receiving phone found yet");
                else connect(from, nearest[0], best[1]);
            }), dp(58), 0);
        }, 8000);
    }

    private void connect(int from, BluetoothDevice device, int psm) {
        if (from != session || scanner == null) return;
        stopFinding();
        stopAnnouncing();
        say(from, "Connecting...");
        watchdog(from, 20000);
        List<Uri> chosen = new ArrayList<>(files);
        new Thread(() -> offer(from, device, psm, chosen)).start();
    }

    /** Bluetooth reads have no time limit of their own. */
    private void watchdog(int from, long millis) {
        main.removeCallbacksAndMessages("watchdog");
        main.postAtTime(() -> {
            if (from == session) showHome("The other phone did not answer");
        }, "watchdog", android.os.SystemClock.uptimeMillis() + millis);
    }

    private void offer(int from, BluetoothDevice device, int psm, List<Uri> chosen) {
        try {
            BluetoothSocket s = device.createInsecureL2capChannel(psm);
            bluetooth = s;
            if (from != session) {
                close(s);
                return;
            }
            s.connect();
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            byte[] secret = agree(in, out);
            Link link = new Link(in, out, key(secret, 1), key(secret, 2));

            List<String> names = new ArrayList<>();
            List<String> types = new ArrayList<>();
            for (Uri uri : chosen) {
                String type = getContentResolver().getType(uri);
                names.add(name(uri));
                types.add(type == null ? "application/octet-stream" : type);
            }
            String about = chosen.size() == 1 ? names.get(0) : chosen.size() + " files";
            link.send(profile());
            link.send(message(m -> {
                m.writeInt(chosen.size());
                m.writeUTF(about.substring(0, Math.min(80, about.length())));
            }));
            Person other = person(reader(link.receive()));
            link.peer = other.name;
            onMain(from, () -> {
                watchdog(from, 70000);
                showCard(other, "Waiting for them to accept " + about, button("Cancel", false, v -> showHome(null)));
            });
            if (reader(link.receive()).readByte() != 1) {
                finishSession(from, other.name + " declined");
                return;
            }
            onMain(from, () -> {
                main.removeCallbacksAndMessages("watchdog");
                transferring();
                if (bar != null) bar.setIndeterminate(true);
                say(from, "Starting Wi-Fi...");
                host(from, link, secret, chosen, names, types);
            });
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            finishSession(from, "Could not connect: " + e.getMessage());
        }
    }

    /** Makes the Wi-Fi Direct network and tells the receiver how to join it. */
    private void host(int from, Link link, byte[] secret, List<Uri> chosen,
            List<String> names, List<String> types) {
        SecureRandom random = new SecureRandom();
        // Wi-Fi Direct names must begin with DIRECT- and two characters.
        String network = "DIRECT-qd-" + word(random, 8);
        String password = word(random, 16);
        WifiP2pConfig config = new WifiP2pConfig.Builder()
                .setNetworkName(network)
                .setPassphrase(password)
                .build();
        // A group left over from before would make the new one fail.
        then(() -> wifi.removeGroup(channel, after(() -> {
            if (from != session) return;
            then(() -> wifi.createGroup(channel, config, new WifiP2pManager.ActionListener() {
                @Override
                public void onSuccess() {
                    if (from != session) return;
                    new Thread(() -> transmit(from, link, secret, network, password, chosen, names, types))
                            .start();
                }

                @Override
                public void onFailure(int reason) {
                    finishSession(from, "Wi-Fi Direct could not start (" + reason
                            + "). Turn the hotspot off, and Wi-Fi off and on.");
                }
            }));
        })));
    }

    private void transmit(int from, Link link, byte[] secret, String network, String password,
            List<Uri> chosen, List<String> names, List<String> types) {
        try {
            ServerSocket listening = new ServerSocket(0);
            server = listening;
            if (from != session) {
                close(listening);
                return;
            }
            listening.setSoTimeout(45000);
            link.send(message(m -> {
                m.writeUTF(network);
                m.writeUTF(password);
                m.writeInt(listening.getLocalPort());
            }));
            try (Socket s = listening.accept()) {
                socket = s;
                s.setSoTimeout(30000);
                Link wire = new Link(new DataInputStream(new BufferedInputStream(s.getInputStream())),
                        new DataOutputStream(s.getOutputStream()), key(secret, 3), key(secret, 4));
                byte[] chunk = new byte[CHUNK];
                for (int i = 0; i < chosen.size(); i++) {
                    String name = names.get(i);
                    String type = types.get(i);
                    long length = length(chosen.get(i));
                    wire.send(message(m -> {
                        m.writeUTF(name);
                        m.writeUTF(type);
                        m.writeLong(length);
                    }));
                    try (InputStream file = getContentResolver().openInputStream(chosen.get(i))) {
                        if (file == null) throw new IOException("cannot open " + name);
                        long done = 0;
                        for (int n; (n = file.read(chunk)) >= 0; ) {
                            if (n == 0) continue;
                            wire.send(chunk, n);
                            done += n;
                            progress(from, "Sending " + (i + 1) + " of " + chosen.size() + ", " + size(done), done, length);
                        }
                    }
                    // An empty piece ends the file, so a cut one is noticed.
                    wire.send(chunk, 0);
                }
                if (wire.receive().length != 1) throw new IOException("the other phone stopped");
                finishSession(from, "Sent " + count(chosen.size()) + " to " + link.peer);
            }
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            finishSession(from, "Sending failed: " + e.getMessage());
        }
    }

    // ----- receiving -----

    /** Announces this phone, then waits for a sender to connect. */
    private void announce() {
        begin();
        int from = session;
        showWaiting("Ready to receive", "Hold the top of the other phone to the top of this one");
        try {
            BluetoothAdapter adapter = adapter();
            advertiser = adapter.getBluetoothLeAdvertiser();
            if (advertiser == null) {
                showHome("This phone cannot receive. Try sending from it instead.");
                return;
            }
            BluetoothServerSocket listening = adapter.listenUsingInsecureL2capChannel();
            bluetoothServer = listening;
            byte[] port = {(byte) (listening.getPsm() >> 8), (byte) listening.getPsm()};
            advertising = new AdvertiseCallback() {
                @Override
                public void onStartFailure(int error) {
                    finishSession(from, "Bluetooth could not start (" + error + ")");
                }
            };
            advertiser.startAdvertising(
                    new AdvertiseSettings.Builder()
                            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                            .setConnectable(true)
                            .setTimeout(0)
                            .build(),
                    new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build(),
                    new AdvertiseData.Builder().addManufacturerData(COMPANY, port).build(),
                    advertising);
            new Thread(() -> answer(from, listening)).start();
        } catch (IOException | SecurityException e) {
            showHome("Cannot receive: " + e.getMessage());
        }
    }

    private void answer(int from, BluetoothServerSocket listening) {
        try {
            BluetoothSocket s = listening.accept();
            bluetooth = s;
            if (from != session) {
                close(s);
                return;
            }
            onMain(from, () -> {
                stopAnnouncing();
                say(from, "Connecting...");
                watchdog(from, 20000);
            });
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            byte[] secret = agree(in, out);
            Link link = new Link(in, out, key(secret, 2), key(secret, 1));
            Person other = person(reader(link.receive()));
            DataInputStream offer = reader(link.receive());
            int count = offer.readInt();
            String about = offer.readUTF();
            if (count < 1 || count > MAX_FILES) throw new IOException("bad offer");
            link.send(profile());

            BlockingQueue<Boolean> choice = new ArrayBlockingQueue<>(1);
            onMain(from, () -> {
                main.removeCallbacksAndMessages("watchdog");
                showCard(other, "wants to send you " + about,
                        button("Accept", true, v -> {
                            transferring();
                            if (bar != null) bar.setIndeterminate(true);
                            choice.offer(true);
                        }),
                        button("Decline", false, v -> choice.offer(false)));
            });
            Boolean accepted = choice.poll(60, TimeUnit.SECONDS);
            if (from != session) return;
            boolean yes = accepted != null && accepted;
            link.send(new byte[] {(byte) (yes ? 1 : 0)});
            if (!yes) {
                // Lets the answer leave before the channel closes.
                Thread.sleep(500);
                finishSession(from, "Declined");
                return;
            }
            say(from, "Connecting over Wi-Fi...");
            onMain(from, () -> watchdog(from, 45000));
            DataInputStream network = reader(link.receive());
            String name = network.readUTF();
            String password = network.readUTF();
            int port = network.readInt();
            onMain(from, () -> join(from, secret, count, name, password, port));
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            finishSession(from, "Receiving failed: " + e.getMessage());
        } catch (InterruptedException e) {
            finishSession(from, "Stopped");
        }
    }

    private void join(int from, byte[] secret, int count, String network, String password, int port) {
        try {
            WifiP2pConfig config = new WifiP2pConfig.Builder()
                    .setNetworkName(network)
                    .setPassphrase(password)
                    .build();
            then(() -> wifi.removeGroup(channel, after(() -> {
                if (from != session) return;
                then(() -> wifi.connect(channel, config, new WifiP2pManager.ActionListener() {
                    @Override
                    public void onSuccess() {
                        waitForNetwork(from, secret, count, port, 60);
                    }

                    @Override
                    public void onFailure(int reason) {
                        finishSession(from, "Wi-Fi could not connect (" + reason + ")");
                    }
                }));
            })));
        } catch (IllegalArgumentException e) {
            showHome("Bad network from the other phone");
        }
    }

    /** Asks twice a second until the phones are on one network. */
    private void waitForNetwork(int from, byte[] secret, int count, int port, int tries) {
        if (from != session) return;
        then(() -> wifi.requestConnectionInfo(channel, info -> {
            if (from != session) return;
            if (info != null && info.groupFormed && !info.isGroupOwner && info.groupOwnerAddress != null) {
                main.removeCallbacksAndMessages("watchdog");
                InetAddress sender = info.groupOwnerAddress;
                new Thread(() -> collect(from, secret, count, sender, port)).start();
            } else if (tries > 0) {
                main.postDelayed(() -> waitForNetwork(from, secret, count, port, tries - 1), 500);
            } else {
                showHome("Could not reach the other phone. Keep them close and try again.");
            }
        }));
    }

    private void collect(int from, byte[] secret, int count, InetAddress sender, int port) {
        try (Socket s = new Socket()) {
            socket = s;
            if (from != session) return;
            s.connect(new InetSocketAddress(sender, port), 10000);
            s.setSoTimeout(30000);
            Link wire = new Link(new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536)),
                    new DataOutputStream(s.getOutputStream()), key(secret, 4), key(secret, 3));
            for (int i = 0; i < count; i++) {
                DataInputStream about = reader(wire.receive());
                String name = about.readUTF();
                String type = about.readUTF();
                long length = about.readLong();
                save(from, wire, name, type, length, "Receiving " + (i + 1) + " of " + count + ", ");
            }
            wire.send(new byte[] {1});
            // Gives the answer time to leave: the sender hangs up once it has it.
            try {
                s.getInputStream().read();
            } catch (IOException closed) {
                // As expected.
            }
            finishSession(from, "Saved " + count(count) + " in your QuickDrop folders");
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            finishSession(from, "Receiving failed: " + e.getMessage());
        }
    }

    /** Pictures go to the gallery's folder, everything else to Downloads. */
    private void save(int from, Link wire, String name, String type, long length, String label)
            throws IOException, GeneralSecurityException {
        boolean picture = type.startsWith("image/");
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name.replaceAll("[/\\\\]", "_"));
        values.put(MediaStore.MediaColumns.MIME_TYPE, type);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                (picture ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_DOWNLOADS) + "/QuickDrop");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri folder = picture
                ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        Uri uri = getContentResolver().insert(folder, values);
        if (uri == null) throw new IOException("cannot save " + name);
        boolean whole = false;
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("cannot save " + name);
            long done = 0;
            for (byte[] piece; (piece = wire.receive()).length > 0; ) {
                out.write(piece);
                done += piece.length;
                progress(from, label + size(done), done, length);
            }
            whole = true;
        } finally {
            if (!whole) getContentResolver().delete(uri, null, null);
        }
        ContentValues ready = new ContentValues();
        ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
        getContentResolver().update(uri, ready, null, null);
        onMain(from, () -> {
            lastUri = uri;
            lastType = type;
        });
    }

    // ----- small things -----

    private String name(Uri uri) {
        String[] column = {OpenableColumns.DISPLAY_NAME};
        try (Cursor c = getContentResolver().query(uri, column, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) {
                String name = c.getString(0);
                // The end holds the extension.
                return name.length() > 120 ? name.substring(name.length() - 120) : name;
            }
        }
        return "file";
    }

    private long length(Uri uri) {
        String[] column = {OpenableColumns.SIZE};
        try (Cursor c = getContentResolver().query(uri, column, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        }
        return -1;
    }

    private static String count(int files) {
        return files == 1 ? "1 file" : files + " files";
    }

    private static String size(long bytes) {
        return bytes < 1 << 20 ? (bytes >> 10) + " KB" : String.format("%.1f MB", bytes / 1048576.0);
    }

    /** Runs a Wi-Fi call, which throws if a permission was taken away. */
    private void then(Runnable call) {
        try {
            call.run();
        } catch (SecurityException e) {
            showHome("QuickDrop lost a permission it needs.");
        }
    }

    /** Goes on whether or not there was something to do. */
    private static WifiP2pManager.ActionListener after(Runnable next) {
        return new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                next.run();
            }

            @Override
            public void onFailure(int reason) {
                next.run();
            }
        };
    }

    private static String word(SecureRandom random, int length) {
        String letters = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < length; i++) s.append(letters.charAt(random.nextInt(letters.length())));
        return s.toString();
    }
}
