package dev.rustglass.launcher;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.ParcelUuid;
import android.os.SystemClock;
import java.util.Collections;
import java.util.UUID;

/** Notices a phone close by that is sharing with QuickDrop. */
@TargetApi(29)
final class Nearby {
    /** Announced by a phone for as long as it looks for a receiver. */
    static final UUID SENDING = UUID.fromString("7b1f0c52-9d0e-4f43-a0f1-5c2d9a7e1b11");
    /** In dBm: close, though not yet as close as the transfer asks for. */
    private static final int CLOSE = -60;
    /** A sender noticed once is left alone this long, so that Back works. */
    private static final long QUIET = 30000;

    private static long noticed = -QUIET;

    private Nearby() {}

    /**
     * Calls {@code found} once when a sender comes close. It asks for nothing:
     * without the permissions or with Bluetooth off it does nothing. Returns
     * what stops the search.
     */
    static Runnable watch(Activity activity, Runnable found) {
        Runnable nothing = () -> {};
        if (Build.VERSION.SDK_INT < 29) return nothing;
        for (String p : QuickDropActivity.permissions()) {
            if (activity.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return nothing;
        }
        BluetoothManager manager = activity.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        BluetoothLeScanner scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        if (scanner == null) return nothing;
        ScanCallback callback = new ScanCallback() {
            private int strong;

            @Override
            public void onScanResult(int type, ScanResult result) {
                long now = SystemClock.elapsedRealtime();
                if (result.getRssi() < CLOSE || now - noticed < QUIET || ++strong < 2) return;
                noticed = now;
                found.run();
            }
        };
        try {
            scanner.startScan(
                    Collections.singletonList(
                            new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SENDING)).build()),
                    new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(),
                    callback);
        } catch (SecurityException | IllegalStateException e) {
            return nothing;
        }
        return () -> {
            try {
                scanner.stopScan(callback);
            } catch (SecurityException | IllegalStateException e) {
                // Bluetooth was turned off meanwhile.
            }
        };
    }
}
