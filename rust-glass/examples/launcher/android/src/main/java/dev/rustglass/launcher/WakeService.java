package dev.rustglass.launcher;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;
import com.k2fsa.sherpa.onnx.KeywordSpotter;
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;

/**
 * Listens for "Hey Ultron" and opens the assistant. The sound is matched on the
 * device and goes nowhere else. The microphone is let go while the screen is
 * off and while the assistant is open.
 */
public class WakeService extends Service {
    private static final int RATE = 16000;
    private static final int NOTE = 1;

    /** Set while the assistant is on screen, which needs the microphone. */
    static volatile boolean assistantOpen;

    private volatile boolean running;
    private Thread listener;

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) stopListening();
            else listen();
        }
    };

    static boolean enabled(Context context) {
        return context.getSharedPreferences("assistant", MODE_PRIVATE).getBoolean("wake", false);
    }

    /**
     * Starts or stops the service to match the setting. Android only lets the
     * microphone be taken while the app is on screen, so call it from there.
     */
    static void sync(Context context) {
        Intent service = new Intent(context, WakeService.class);
        if (!enabled(context) || context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            context.stopService(service);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service);
            else context.startService(service);
        } catch (IllegalStateException | SecurityException e) {
            Log.w("wake", "cannot start listening now", e);
        }
    }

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
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTE, note());
            }
        } catch (IllegalStateException | SecurityException e) {
            Log.w("wake", "not allowed to listen", e);
            stopSelf();
            return START_NOT_STICKY;
        }
        PowerManager power = getSystemService(PowerManager.class);
        if (power.isInteractive()) listen();
        // Android would not let a restarted service use the microphone; the
        // launcher starts it again when it is next on screen.
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(screen);
        stopListening();
        super.onDestroy();
    }

    private Notification note() {
        Intent open = new Intent(this, AssistantActivity.class);
        PendingIntent tap = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("wake", "Hey Ultron", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "wake");
        } else {
            b = new Notification.Builder(this);
        }
        return b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Listening for \"Hey Ultron\"")
                .setContentText("Tap to open the assistant")
                .setContentIntent(tap)
                .setOngoing(true)
                .build();
    }

    private synchronized void listen() {
        if (running) return;
        running = true;
        listener = new Thread(this::hear, "wake");
        listener.start();
    }

    private synchronized void stopListening() {
        running = false;
        if (listener == null) return;
        listener.interrupt();
        try {
            listener.join(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        listener = null;
    }

    private KeywordSpotter spotter() {
        KeywordSpotterConfig config = new KeywordSpotterConfig();
        config.getModelConfig().getTransducer().setEncoder("kws/encoder.onnx");
        config.getModelConfig().getTransducer().setDecoder("kws/decoder.onnx");
        config.getModelConfig().getTransducer().setJoiner("kws/joiner.onnx");
        config.getModelConfig().setTokens("kws/tokens.txt");
        config.getModelConfig().setNumThreads(1);
        config.setKeywordsFile("kws/keywords.txt");
        // Found with computer voices: more are heard this way than with the
        // defaults, and other phrases still are not.
        config.setKeywordsScore(2.5f);
        config.setKeywordsThreshold(0.1f);
        return new KeywordSpotter(getAssets(), config);
    }

    private void hear() {
        KeywordSpotter spotter = null;
        OnlineStream stream = null;
        AudioRecord mic = null;
        try {
            spotter = spotter();
            stream = spotter.createStream("");
            short[] heard = new short[RATE / 10];
            while (running) {
                if (assistantOpen) {
                    release(mic);
                    mic = null;
                    Thread.sleep(300);
                    continue;
                }
                if (mic == null) mic = open();
                int n = mic.read(heard, 0, heard.length);
                if (n <= 0) throw new IllegalStateException("microphone read " + n);
                float[] wave = new float[n];
                for (int i = 0; i < n; i++) wave[i] = heard[i] / 32768f;
                stream.acceptWaveform(wave, RATE);
                while (spotter.isReady(stream)) {
                    spotter.decode(stream);
                    if (!spotter.getResult(stream).getKeyword().isEmpty()) {
                        spotter.reset(stream);
                        // Frees the microphone first, for the assistant to use.
                        release(mic);
                        mic = null;
                        wake();
                    }
                }
            }
        } catch (InterruptedException e) {
            // Asked to stop.
        } catch (RuntimeException e) {
            Log.e("wake", "stopped listening", e);
            running = false;
        } finally {
            release(mic);
            if (stream != null) stream.release();
            if (spotter != null) spotter.release();
        }
    }

    private AudioRecord open() {
        int size = Math.max(AudioRecord.getMinBufferSize(
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE);
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
            mic.release();
            throw new IllegalStateException("no microphone");
        }
        mic.startRecording();
        return mic;
    }

    private static void release(AudioRecord mic) {
        if (mic != null) mic.release();
    }

    /** "Display over other apps" is what lets this open from the background. */
    private void wake() throws InterruptedException {
        assistantOpen = true;
        startActivity(new Intent(this, AssistantActivity.class)
                .putExtra("wake", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        // Should the card not appear, listening goes on after a while.
        Thread.sleep(4000);
        if (!AssistantActivity.visible) assistantOpen = false;
    }
}
