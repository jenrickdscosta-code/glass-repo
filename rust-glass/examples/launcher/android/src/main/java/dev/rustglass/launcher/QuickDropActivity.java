package dev.rustglass.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Sends photos from one phone to another over Wi-Fi Direct, which needs no
 * router and no internet. The sender shows a code with its front camera on;
 * the receiver scans it with its back camera. The code carries the network to
 * join, the port and the key that encrypts the photos.
 */
public class QuickDropActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final int PERMISSIONS = 1;
    private static final int WIFI_ON = 2;
    private static final int PICK = 3;
    private static final int MAX_PHOTOS = 50;
    private static final int MAX_BYTES = 64 * 1024 * 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean sending;
    /** Changes when a transfer ends, so its late callbacks are ignored. */
    private volatile int session;
    private List<Uri> photos = new ArrayList<>();

    private TextView status;
    private TextureView preview;
    private Camera camera;
    private WifiP2pManager wifi;
    private WifiP2pManager.Channel channel;
    private ServerSocket server;
    private volatile Socket socket;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        wifi = getSystemService(WifiP2pManager.class);
        if (wifi != null) channel = wifi.initialize(this, getMainLooper(), null);
        showChooser(null);
    }

    @Override
    protected void onStop() {
        // The camera and the radio are not kept while out of sight.
        if (preview != null) showChooser("Stopped");
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (preview != null) showChooser(null);
        else super.onBackPressed();
    }

    // ----- screens -----

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(24), dp(24), dp(24), dp(24));
        l.setBackgroundColor(Color.BLACK);
        return l;
    }

    private TextView text(String s, int size) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(12), 0, dp(12));
        return t;
    }

    private void showChooser(String message) {
        stopSession();
        LinearLayout l = column();
        l.addView(text("QuickDrop", 32));
        if (message != null) l.addView(text(message, 16));
        Button send = new Button(this);
        send.setText("Send photos");
        send.setOnClickListener(v -> start(true));
        Button receive = new Button(this);
        receive.setText("Receive photos");
        receive.setOnClickListener(v -> start(false));
        l.addView(send, new LinearLayout.LayoutParams(dp(240), dp(64)));
        l.addView(receive, new LinearLayout.LayoutParams(dp(240), dp(64)));
        setContentView(l);
    }

    /** Checks permissions and Wi-Fi, then goes on to send or receive. */
    private void start(boolean send) {
        sending = send;
        if (Build.VERSION.SDK_INT < 29) {
            showChooser("QuickDrop needs Android 10 or newer.");
            return;
        }
        // Before Android 13, finding nearby devices counted as using location,
        // and Android 12 wants both kinds asked for together.
        String[] wanted = Build.VERSION.SDK_INT >= 33
                ? new String[] {Manifest.permission.CAMERA, Manifest.permission.NEARBY_WIFI_DEVICES}
                : new String[] {
                    Manifest.permission.CAMERA,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                };
        for (String p : wanted) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(wanted, PERMISSIONS);
                return;
            }
        }
        WifiManager radio = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (channel == null || radio == null) {
            showChooser("This phone has no Wi-Fi Direct.");
        } else if (!radio.isWifiEnabled()) {
            startActivityForResult(new Intent(Settings.Panel.ACTION_WIFI), WIFI_ON);
        } else if (send) {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("image/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(pick, PICK);
        } else {
            receive();
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        for (int r : results) {
            if (r != PackageManager.PERMISSION_GRANTED) {
                showChooser("QuickDrop needs those permissions. Allow them in App info.");
                return;
            }
        }
        if (results.length > 0) start(sending);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == WIFI_ON) {
            WifiManager radio = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (radio.isWifiEnabled()) start(sending);
            else showChooser("Turn Wi-Fi on to use QuickDrop.");
            return;
        }
        if (result != RESULT_OK) return;
        if (request == PICK && data != null) {
            photos = new ArrayList<>();
            ClipData many = data.getClipData();
            if (many != null) {
                for (int i = 0; i < Math.min(many.getItemCount(), MAX_PHOTOS); i++) {
                    photos.add(many.getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                photos.add(data.getData());
            }
            if (!photos.isEmpty()) send();
        }
    }

    /** The camera picture above a line of status text. */
    private LinearLayout cameraScreen(int width, String message) {
        LinearLayout l = column();
        preview = new TextureView(this);
        preview.setSurfaceTextureListener(this);
        l.addView(preview, new LinearLayout.LayoutParams(dp(width), dp(width * 4 / 3)));
        status = text(message, 16);
        l.addView(status);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        return l;
    }

    private void say(int from, String message) {
        main.post(() -> {
            if (from == session && status != null) status.setText(message);
        });
    }

    private void finishSession(int from, String message) {
        main.post(() -> {
            if (from == session) showChooser(message);
        });
    }

    private void stopSession() {
        session++;
        main.removeCallbacksAndMessages(null);
        stopCamera();
        preview = null;
        status = null;
        if (wifi != null && channel != null) {
            try {
                wifi.cancelConnect(channel, null);
                wifi.removeGroup(channel, null);
            } catch (SecurityException e) {
                // The permission was taken away meanwhile.
            }
        }
        close(server);
        close(socket);
        server = null;
        socket = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private static void close(java.io.Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException e) {
            // Already closed.
        }
    }

    // ----- sending -----

    private void send() {
        stopSession();
        int from = session;
        LinearLayout l = cameraScreen(200, "Starting Wi-Fi...");
        ImageView code = new ImageView(this);
        l.addView(code, new LinearLayout.LayoutParams(dp(260), dp(260)));
        setContentView(l);

        SecureRandom random = new SecureRandom();
        byte[] key = new byte[32];
        random.nextBytes(key);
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
                    try {
                        server = new ServerSocket(0);
                        String secret = Base64.encodeToString(key, Base64.NO_WRAP | Base64.URL_SAFE);
                        code.setImageBitmap(qr("quickdrop|" + network + "|" + password + "|"
                                + server.getLocalPort() + "|" + secret));
                        status.setText("Point the other phone's camera at this code");
                        ServerSocket listening = server;
                        List<Uri> chosen = new ArrayList<>(photos);
                        new Thread(() -> transmit(from, listening, chosen, key)).start();
                    } catch (IOException | WriterException e) {
                        showChooser("Cannot send: " + e.getMessage());
                    }
                }

                @Override
                public void onFailure(int reason) {
                    finishSession(from, "Wi-Fi Direct could not start (" + reason
                            + "). Turn Wi-Fi off and on, and hotspot off.");
                }
            }));
        })));
    }

    /** Runs a Wi-Fi call, which throws if a permission was taken away. */
    private void then(Runnable call) {
        try {
            call.run();
        } catch (SecurityException e) {
            showChooser("QuickDrop lost a permission it needs.");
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

    private void transmit(int from, ServerSocket listening, List<Uri> chosen, byte[] key) {
        try (Socket s = listening.accept()) {
            if (from != session) return;
            socket = s;
            s.setSoTimeout(30000);
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            out.writeInt(chosen.size());
            for (int i = 0; i < chosen.size(); i++) {
                Uri uri = chosen.get(i);
                String type = getContentResolver().getType(uri);
                byte[] iv = new byte[12];
                new SecureRandom().nextBytes(iv);
                byte[] sealed = cipher(Cipher.ENCRYPT_MODE, key, iv).doFinal(read(uri));
                out.writeUTF(name(uri));
                out.writeUTF(type == null ? "image/jpeg" : type);
                out.write(iv);
                out.writeInt(sealed.length);
                int shown = -1;
                for (int at = 0; at < sealed.length; at += 65536) {
                    out.write(sealed, at, Math.min(65536, sealed.length - at));
                    int percent = (int) (at * 100L / sealed.length);
                    if (percent != shown) {
                        shown = percent;
                        say(from, "Sending " + (i + 1) + " of " + chosen.size() + "  " + percent + "%");
                    }
                }
                out.flush();
            }
            // Waits for the other phone, so closing cuts nothing off.
            if (s.getInputStream().read() != 1) throw new IOException("the other phone stopped");
            finishSession(from, "Sent " + chosen.size() + " photo(s)");
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            finishSession(from, "Sending failed: " + e.getMessage());
        }
    }

    private byte[] read(Uri uri) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("cannot open a photo");
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] chunk = new byte[65536];
            for (int n; (n = in.read(chunk)) > 0; ) {
                all.write(chunk, 0, n);
                if (all.size() > MAX_BYTES - 16) throw new IOException("a photo is larger than 64 MB");
            }
            return all.toByteArray();
        }
    }

    private String name(Uri uri) {
        String[] column = {OpenableColumns.DISPLAY_NAME};
        try (Cursor c = getContentResolver().query(uri, column, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        }
        return "photo.jpg";
    }

    private static Cipher cipher(int mode, byte[] key, byte[] iv) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return c;
    }

    private static Bitmap qr(String content) throws WriterException {
        BitMatrix bits = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 600, 600);
        int[] pixels = new int[600 * 600];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = bits.get(i % 600, i / 600) ? Color.BLACK : Color.WHITE;
        }
        return Bitmap.createBitmap(pixels, 600, 600, Bitmap.Config.ARGB_8888);
    }

    // ----- receiving -----

    private void receive() {
        stopSession();
        setContentView(cameraScreen(300, "Scan the code on the sending phone"));
    }

    /** Looks for a code in one camera picture, again and again until found. */
    private void scan(int from) {
        if (from != session || camera == null) return;
        camera.setOneShotPreviewCallback((data, cam) -> {
            Camera.Size size = cam.getParameters().getPreviewSize();
            new Thread(() -> {
                try {
                    PlanarYUVLuminanceSource light = new PlanarYUVLuminanceSource(
                            data, size.width, size.height, 0, 0, size.width, size.height, false);
                    String found = new QRCodeReader()
                            .decode(new BinaryBitmap(new HybridBinarizer(light)))
                            .getText();
                    if (found.startsWith("quickdrop|")) {
                        main.post(() -> find(from, found));
                        return;
                    }
                } catch (ReaderException e) {
                    // No code in this picture.
                }
                main.postDelayed(() -> scan(from), 150);
            }).start();
        });
    }

    /** Joins the sender's network named by the code. */
    private void find(int from, String code) {
        if (from != session) return;
        try {
            String[] parts = code.split("\\|");
            int port = Integer.parseInt(parts[3]);
            byte[] key = Base64.decode(parts[4], Base64.URL_SAFE);
            WifiP2pConfig config = new WifiP2pConfig.Builder()
                    .setNetworkName(parts[1])
                    .setPassphrase(parts[2])
                    .build();
            status.setText("Connecting...");
            then(() -> wifi.removeGroup(channel, after(() -> {
                if (from != session) return;
                then(() -> wifi.connect(channel, config, new WifiP2pManager.ActionListener() {
                    @Override
                    public void onSuccess() {
                        waitForNetwork(from, port, key, 60);
                    }

                    @Override
                    public void onFailure(int reason) {
                        finishSession(from, "Could not connect (" + reason + "). Turn Wi-Fi off and on.");
                    }
                }));
            })));
        } catch (RuntimeException e) {
            showChooser("Cannot receive: " + e.getMessage());
        }
    }

    /** Asks twice a second until the phones are on one network. */
    private void waitForNetwork(int from, int port, byte[] key, int tries) {
        if (from != session) return;
        then(() -> wifi.requestConnectionInfo(channel, info -> {
            if (from != session) return;
            if (info != null && info.groupFormed && !info.isGroupOwner && info.groupOwnerAddress != null) {
                InetAddress sender = info.groupOwnerAddress;
                new Thread(() -> collect(from, sender, port, key)).start();
            } else if (tries > 0) {
                main.postDelayed(() -> waitForNetwork(from, port, key, tries - 1), 500);
            } else {
                showChooser("Could not reach the other phone. Keep them close and try again.");
            }
        }));
    }

    private void collect(int from, InetAddress sender, int port, byte[] key) {
        try (Socket s = new Socket()) {
            if (from != session) return;
            socket = s;
            s.connect(new InetSocketAddress(sender, port), 10000);
            s.setSoTimeout(30000);
            DataInputStream in = new DataInputStream(s.getInputStream());
            int count = in.readInt();
            if (count < 1 || count > MAX_PHOTOS) throw new IOException("bad transfer");
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                String type = in.readUTF();
                byte[] iv = new byte[12];
                in.readFully(iv);
                int length = in.readInt();
                if (length < 16 || length > MAX_BYTES || !type.startsWith("image/")) {
                    throw new IOException("bad transfer");
                }
                byte[] sealed = new byte[length];
                for (int at = 0; at < length; ) {
                    int n = in.read(sealed, at, Math.min(65536, length - at));
                    if (n < 0) throw new IOException("connection lost");
                    at += n;
                    say(from, "Receiving " + (i + 1) + " of " + count + "  " + (at * 100L / length) + "%");
                }
                save(name, type, cipher(Cipher.DECRYPT_MODE, key, iv).doFinal(sealed));
            }
            OutputStream out = s.getOutputStream();
            out.write(1);
            out.flush();
            // Gives the answer time to leave before the channel closes.
            try {
                s.getInputStream().read();
            } catch (IOException closed) {
                // The sender hangs up once it has the answer.
            }
            finishSession(from, "Saved " + count + " photo(s) to Pictures/QuickDrop");
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            finishSession(from, "Receiving failed: " + e.getMessage());
        }
    }

    private void save(String name, String type, byte[] photo) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name.replaceAll("[/\\\\]", "_"));
        values.put(MediaStore.MediaColumns.MIME_TYPE, type);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/QuickDrop");
        Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("cannot save the photo");
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("cannot save the photo");
            out.write(photo);
        } catch (IOException e) {
            getContentResolver().delete(uri, null, null);
            throw e;
        }
    }

    // ----- camera -----

    @SuppressWarnings("deprecation")
    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        int facing = sending ? Camera.CameraInfo.CAMERA_FACING_FRONT : Camera.CameraInfo.CAMERA_FACING_BACK;
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing != facing) continue;
            try {
                camera = Camera.open(i);
                Camera.Parameters p = camera.getParameters();
                // A 4:3 picture near 1280 wide: sharp enough to read a code.
                Camera.Size best = p.getPreviewSize();
                for (Camera.Size s : p.getSupportedPreviewSizes()) {
                    if (s.width * 3 == s.height * 4 && s.width <= 1280
                            && (best.width * 3 != best.height * 4 || best.width > 1280 || s.width > best.width)) {
                        best = s;
                    }
                }
                p.setPreviewSize(best.width, best.height);
                if (p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                    p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                }
                camera.setParameters(p);
                // The activity is always upright.
                camera.setDisplayOrientation(facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                        ? (360 - info.orientation) % 360
                        : info.orientation);
                camera.setPreviewTexture(surface);
                camera.startPreview();
                if (!sending) scan(session);
            } catch (IOException | RuntimeException e) {
                stopCamera();
                if (status != null) status.setText("The camera is not available");
            }
            return;
        }
    }

    private void stopCamera() {
        if (camera == null) return;
        camera.setOneShotPreviewCallback(null);
        camera.stopPreview();
        camera.release();
        camera = null;
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {}

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        stopCamera();
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
}
