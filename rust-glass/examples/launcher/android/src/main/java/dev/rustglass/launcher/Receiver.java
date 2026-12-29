package dev.rustglass.launcher;

import static dev.rustglass.launcher.QuickDropActivity.agree;
import static dev.rustglass.launcher.QuickDropActivity.close;
import static dev.rustglass.launcher.QuickDropActivity.key;
import static dev.rustglass.launcher.QuickDropActivity.message;
import static dev.rustglass.launcher.QuickDropActivity.reader;

import android.annotation.TargetApi;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.provider.MediaStore;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * One receiving of files: announces this phone, waits for a sender, asks
 * whether to accept, and saves what comes. Used by the QuickDrop screen and by
 * the service that receives while the phone is locked.
 */
@TargetApi(29)
final class Receiver {
    /** How it goes, told on the main thread. */
    interface Listener {
        void status(String message);

        /** A sender waits; put true or false into {@code choice} to answer. */
        void offer(QuickDropActivity.Person from, String about, BlockingQueue<Boolean> choice);

        /** A size below one means it is not known. */
        void progress(String message, long done, long size);

        /** Over, well or not. {@code last} is the last file saved, or null. */
        void done(String message, Uri last, String type);
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object watchdog = new Object();
    private volatile boolean stopped;
    /** A sender has connected, so this is no longer merely waiting. */
    private volatile boolean busy;

    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advertising;
    private volatile BluetoothServerSocket server;
    private volatile BluetoothSocket bluetooth;
    private volatile Socket socket;
    private WifiP2pManager wifi;
    private WifiP2pManager.Channel channel;
    private Uri lastUri;
    private String lastType;

    Receiver(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    boolean busy() {
        return busy;
    }

    /** Begins to wait. Returns what is wrong if it cannot, else null. */
    String start(boolean eager) {
        try {
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            advertiser = adapter == null ? null : adapter.getBluetoothLeAdvertiser();
            if (advertiser == null) return "This phone cannot receive. Try sending from it instead.";
            BluetoothServerSocket listening = adapter.listenUsingInsecureL2capChannel();
            server = listening;
            byte[] port = {(byte) (listening.getPsm() >> 8), (byte) listening.getPsm()};
            advertising = new AdvertiseCallback() {
                @Override
                public void onStartFailure(int error) {
                    finish("Bluetooth could not start (" + error + ")");
                }
            };
            advertiser.startAdvertising(
                    new AdvertiseSettings.Builder()
                            // Less often while waiting in the background, to spare the battery.
                            .setAdvertiseMode(eager
                                    ? AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
                                    : AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                            .setConnectable(true)
                            .setTimeout(0)
                            .build(),
                    new AdvertiseData.Builder()
                            .addServiceUuid(new ParcelUuid(QuickDropActivity.SERVICE)).build(),
                    new AdvertiseData.Builder()
                            .addManufacturerData(QuickDropActivity.COMPANY, port).build(),
                    advertising);
            new Thread(() -> answer(listening)).start();
            return null;
        } catch (IOException | SecurityException | IllegalStateException e) {
            stop();
            return "Cannot receive: " + e.getMessage();
        }
    }

    void stop() {
        stopped = true;
        main.removeCallbacksAndMessages(watchdog);
        stopAnnouncing();
        close(server);
        close(bluetooth);
        close(socket);
        // Only a network that this receiving joined is left.
        if (channel != null) {
            try {
                wifi.cancelConnect(channel, null);
                wifi.removeGroup(channel, null);
            } catch (SecurityException e) {
                // Without the permission there is no group.
            }
            channel.close();
            channel = null;
        }
    }

    private void stopAnnouncing() {
        try {
            if (advertiser != null) advertiser.stopAdvertising(advertising);
        } catch (IllegalStateException | SecurityException e) {
            // Bluetooth was turned off meanwhile.
        }
        advertiser = null;
    }

    private void onMain(Runnable r) {
        main.post(() -> {
            if (!stopped) r.run();
        });
    }

    private void say(String message) {
        onMain(() -> listener.status(message));
    }

    private void finish(String message) {
        onMain(() -> {
            stop();
            listener.done(message, lastUri, lastType);
        });
    }

    /** Bluetooth reads have no time limit of their own. */
    private void expect(long millis) {
        main.removeCallbacksAndMessages(watchdog);
        main.postAtTime(() -> finish("The other phone did not answer"), watchdog,
                SystemClock.uptimeMillis() + millis);
    }

    private void answer(BluetoothServerSocket listening) {
        try {
            BluetoothSocket s = listening.accept();
            bluetooth = s;
            if (stopped) {
                close(s);
                return;
            }
            busy = true;
            onMain(() -> {
                stopAnnouncing();
                listener.status("Connecting...");
                expect(20000);
            });
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            byte[] secret = agree(in, out);
            QuickDropActivity.Link link = new QuickDropActivity.Link(in, out, key(secret, 2), key(secret, 1));
            QuickDropActivity.Person other = QuickDropActivity.person(reader(link.receive()));
            DataInputStream offer = reader(link.receive());
            int count = offer.readInt();
            String about = offer.readUTF();
            if (count < 1 || count > QuickDropActivity.MAX_FILES) throw new IOException("bad offer");
            link.send(QuickDropActivity.profile(context));

            BlockingQueue<Boolean> choice = new ArrayBlockingQueue<>(1);
            onMain(() -> {
                main.removeCallbacksAndMessages(watchdog);
                listener.offer(other, about, choice);
            });
            Boolean accepted = choice.poll(90, TimeUnit.SECONDS);
            if (stopped) return;
            boolean yes = accepted != null && accepted;
            link.send(new byte[] {(byte) (yes ? 1 : 0)});
            if (!yes) {
                // Lets the answer leave before the channel closes.
                Thread.sleep(500);
                finish("Declined");
                return;
            }
            say("Connecting over Wi-Fi...");
            onMain(() -> expect(45000));
            DataInputStream network = reader(link.receive());
            String name = network.readUTF();
            String password = network.readUTF();
            int port = network.readInt();
            onMain(() -> join(secret, count, name, password, port));
        } catch (IOException | GeneralSecurityException | SecurityException e) {
            finish("Receiving failed: " + e.getMessage());
        } catch (InterruptedException e) {
            finish("Stopped");
        }
    }

    private void join(byte[] secret, int count, String network, String password, int port) {
        try {
            wifi = context.getSystemService(WifiP2pManager.class);
            channel = wifi == null ? null : wifi.initialize(context, Looper.getMainLooper(), null);
            if (channel == null) {
                finish("This phone has no Wi-Fi Direct");
                return;
            }
            WifiP2pConfig config = new WifiP2pConfig.Builder()
                    .setNetworkName(network)
                    .setPassphrase(password)
                    .build();
            wifi.removeGroup(channel, QuickDropActivity.after(() -> {
                if (stopped) return;
                try {
                    wifi.connect(channel, config, new WifiP2pManager.ActionListener() {
                        @Override
                        public void onSuccess() {
                            waitForNetwork(secret, count, port, 60);
                        }

                        @Override
                        public void onFailure(int reason) {
                            finish("Wi-Fi could not connect (" + reason + ")");
                        }
                    });
                } catch (SecurityException e) {
                    finish("QuickDrop lost a permission it needs");
                }
            }));
        } catch (IllegalArgumentException | SecurityException e) {
            finish("Could not join the other phone's network");
        }
    }

    /** Asks twice a second until the phones are on one network. */
    private void waitForNetwork(byte[] secret, int count, int port, int tries) {
        if (stopped) return;
        try {
            wifi.requestConnectionInfo(channel, info -> {
                if (stopped) return;
                if (info != null && info.groupFormed && !info.isGroupOwner && info.groupOwnerAddress != null) {
                    main.removeCallbacksAndMessages(watchdog);
                    InetAddress sender = info.groupOwnerAddress;
                    new Thread(() -> collect(secret, count, sender, port)).start();
                } else if (tries > 0) {
                    main.postDelayed(() -> waitForNetwork(secret, count, port, tries - 1), 500);
                } else {
                    finish("Could not reach the other phone. Keep them close and try again.");
                }
            });
        } catch (SecurityException e) {
            finish("QuickDrop lost a permission it needs");
        }
    }

    private void collect(byte[] secret, int count, InetAddress sender, int port) {
        try (Socket s = new Socket()) {
            socket = s;
            if (stopped) return;
            s.connect(new InetSocketAddress(sender, port), 10000);
            s.setSoTimeout(30000);
            QuickDropActivity.Link wire = new QuickDropActivity.Link(
                    new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536)),
                    new DataOutputStream(s.getOutputStream()), key(secret, 4), key(secret, 3));
            for (int i = 0; i < count; i++) {
                DataInputStream about = reader(wire.receive());
                String name = about.readUTF();
                String type = about.readUTF();
                long length = about.readLong();
                save(wire, name, type, length, "Receiving " + (i + 1) + " of " + count + ", ");
            }
            wire.send(new byte[] {1});
            // Gives the answer time to leave: the sender hangs up once it has it.
            try {
                s.getInputStream().read();
            } catch (IOException closed) {
                // As expected.
            }
            finish("Saved " + QuickDropActivity.count(count) + " in your QuickDrop folders");
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            finish("Receiving failed: " + e.getMessage());
        }
    }

    /** Pictures go to the gallery's folder, everything else to Downloads. */
    private void save(QuickDropActivity.Link wire, String name, String type, long length, String label)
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
        Uri uri = context.getContentResolver().insert(folder, values);
        if (uri == null) throw new IOException("cannot save " + name);
        boolean whole = false;
        try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("cannot save " + name);
            long done = 0;
            for (byte[] piece; (piece = wire.receive()).length > 0; ) {
                out.write(piece);
                done += piece.length;
                long so = done;
                onMain(() -> listener.progress(label + QuickDropActivity.size(so), so, length));
            }
            whole = true;
        } finally {
            if (!whole) context.getContentResolver().delete(uri, null, null);
        }
        ContentValues ready = new ContentValues();
        ready.put(MediaStore.MediaColumns.IS_PENDING, 0);
        context.getContentResolver().update(uri, ready, null, null);
        onMain(() -> {
            lastUri = uri;
            lastType = type;
        });
    }
}
