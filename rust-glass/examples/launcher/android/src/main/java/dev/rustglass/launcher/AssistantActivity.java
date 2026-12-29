package dev.rustglass.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * An assistant in a card over whatever is on screen. Simple phone commands are
 * done here; other questions go to Google's Gemini with the user's own key.
 */
public class AssistantActivity extends Activity {
    private static final int MICROPHONE = 1;
    private static final int WAKE = 2;
    /** Whether the card is on screen, for the wake word listener. */
    static volatile boolean visible;
    private static final String MODEL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent";
    private static final String KEY_PAGE = "https://aistudio.google.com/apikey";

    private final Handler main = new Handler(Looper.getMainLooper());
    /** The talk so far, so that a follow-up makes sense. */
    private final List<JSONObject> history = new ArrayList<>();

    private Orb orb;
    private TextView asked;
    private TextView answer;
    private ScrollView scroll;
    private EditText input;
    private Button mic;
    private SpeechRecognizer recognizer;
    private TextToSpeech voice;
    private boolean voiceReady;
    /** Changes with each question, so a late answer to an old one is dropped. */
    private int asking;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(0.3f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        voice = new TextToSpeech(this, status -> voiceReady = status == TextToSpeech.SUCCESS);
        showCard();
        if (spoken(getIntent())) listen();
    }

    /** Opened as the phone's assistant: start listening at once. */
    private static boolean spoken(Intent intent) {
        return intent.getBooleanExtra("wake", false)
                || Intent.ACTION_ASSIST.equals(intent.getAction())
                || Intent.ACTION_VOICE_COMMAND.equals(intent.getAction());
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        WakeService.assistantOpen = true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Back from the settings that the wake word needs.
        WakeService.sync(this);
    }

    @Override
    protected void onStop() {
        visible = false;
        WakeService.assistantOpen = false;
        stopListening();
        if (voice != null) voice.stop();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        asking++;
        if (recognizer != null) recognizer.destroy();
        if (voice != null) voice.shutdown();
        super.onDestroy();
    }

    // ----- the card -----

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setLineSpacing(dp(2), 1);
        return t;
    }

    private Button button(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(Color.WHITE);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x40FFFFFF), round(0x2EFFFFFF, dp(24)), null));
        b.setOnClickListener(click);
        return b;
    }

    private EditText field(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0x99FFFFFF);
        e.setTextColor(Color.WHITE);
        e.setTextSize(16);
        e.setSingleLine(true);
        e.setPadding(dp(18), 0, dp(18), 0);
        e.setBackground(round(0x24FFFFFF, dp(24)));
        return e;
    }

    /** A frosted card at the bottom; a tap above it closes the assistant. */
    private LinearLayout card() {
        FrameLayout root = new FrameLayout(this);
        root.setContentDescription("Close the assistant");
        root.setOnClickListener(v -> finish());

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xE61C2552, 0xF2121733});
        glass.setCornerRadius(dp(32));
        glass.setStroke(dp(1), 0x55FFFFFF);
        card.setBackground(glass);
        card.setClickable(true);

        int width = Math.min(getResources().getDisplayMetrics().widthPixels - dp(16), dp(520));
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(width, -2,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(card, at);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            // Above the navigation bar and the keyboard.
            at.bottomMargin = insets.getSystemWindowInsetBottom() + dp(8);
            card.setLayoutParams(at);
            return insets;
        });
        setContentView(root);
        card.setTranslationY(dp(80));
        card.setAlpha(0);
        card.animate().translationY(0).alpha(1).setDuration(250).start();
        return card;
    }

    private void showCard() {
        LinearLayout card = card();

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        orb = new Orb(this);
        top.addView(orb, new LinearLayout.LayoutParams(dp(44), dp(44)));
        asked = text("How can I help?", 17, Color.WHITE);
        asked.setPadding(dp(12), 0, dp(8), 0);
        top.addView(asked, new LinearLayout.LayoutParams(0, -2, 1));
        Button settings = button("Key", v -> showKeySetup(null));
        settings.setContentDescription("Change the AI key");
        top.addView(settings, new LinearLayout.LayoutParams(-2, dp(48)));
        card.addView(top);

        // Long answers scroll, in a card that stays below the top of the screen.
        scroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int width, int height) {
                int most = getResources().getDisplayMetrics().heightPixels * 2 / 5;
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST));
            }
        };
        answer = text("", 18, Color.WHITE);
        answer.setTextIsSelectable(true);
        answer.setPadding(dp(4), dp(12), dp(4), dp(4));
        answer.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        scroll.addView(answer);
        card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        input = field("Ask anything");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setOnEditorActionListener((v, action, event) -> {
            String question = input.getText().toString().trim();
            if (!question.isEmpty()) {
                input.setText("");
                ask(question, false);
            }
            return true;
        });
        row.addView(input, new LinearLayout.LayoutParams(0, dp(48), 1));
        mic = button("Talk", v -> {
            if (recognizer == null) listen();
            else stopListening();
        });
        LinearLayout.LayoutParams beside = new LinearLayout.LayoutParams(-2, dp(48));
        beside.leftMargin = dp(8);
        row.addView(mic, beside);
        LinearLayout.LayoutParams below = new LinearLayout.LayoutParams(-1, -2);
        below.topMargin = dp(12);
        card.addView(row, below);

        Button wake = button(WakeService.enabled(this) ? "Hey Ultron is on" : "Turn on Hey Ultron", null);
        wake.setOnClickListener(v -> toggleWake(wake));
        LinearLayout.LayoutParams last = new LinearLayout.LayoutParams(-1, dp(48));
        last.topMargin = dp(8);
        card.addView(wake, last);
    }

    // ----- the wake word -----

    private void toggleWake(Button wake) {
        boolean on = !WakeService.enabled(this);
        prefs().edit().putBoolean("wake", on).apply();
        wake.setText(on ? "Hey Ultron is on" : "Turn on Hey Ultron");
        if (!on) {
            WakeService.sync(this);
            answer.setText("Hey Ultron is off.");
            return;
        }
        List<String> missing = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (missing.isEmpty()) startWake();
        else requestPermissions(missing.toArray(new String[0]), WAKE);
    }

    private void startWake() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            answer.setText("Hey Ultron needs the microphone. Allow it in App info.");
            return;
        }
        WakeService.sync(this);
        if (Settings.canDrawOverlays(this)) {
            answer.setText("Close this card, then say Hey Ultron.");
        } else {
            answer.setText("Allow Glass Launcher to display over other apps, so it can pop up.");
            open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    // ----- the key -----

    private SharedPreferences prefs() {
        return getSharedPreferences("assistant", MODE_PRIVATE);
    }

    private String key() {
        return prefs().getString("key", "");
    }

    private void showKeySetup(String problem) {
        stopListening();
        asking++;
        LinearLayout card = card();
        card.addView(text("Add your Google AI key", 20, Color.WHITE));
        TextView why = text((problem == null ? "" : problem + "\n\n")
                + "It is free. Your questions go to Google, which may use them to improve its products"
                + " on the free plan. The key stays on this device.", 15, 0xCCFFFFFF);
        why.setPadding(0, dp(8), 0, dp(12));
        card.addView(why);
        EditText key = field("Paste the key here");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        card.addView(key, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(12), 0, 0);
        row.addView(button("Get a key", v -> open(new Intent(Intent.ACTION_VIEW, Uri.parse(KEY_PAGE)))),
                new LinearLayout.LayoutParams(-2, dp(48)));
        LinearLayout.LayoutParams beside = new LinearLayout.LayoutParams(-2, dp(48));
        beside.leftMargin = dp(8);
        row.addView(button("Save key", v -> {
            String typed = key.getText().toString().trim();
            if (!typed.isEmpty()) prefs().edit().putString("key", typed).apply();
            showCard();
        }), beside);
        card.addView(row);
    }

    // ----- voice -----

    private void listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, MICROPHONE);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            answer.setText("This device has no speech service. Type your question instead.");
            return;
        }
        stopListening();
        if (voice != null) voice.stop();
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onPartialResults(Bundle results) {
                String heard = first(results);
                if (heard != null) asked.setText(heard);
            }

            @Override
            public void onResults(Bundle results) {
                String heard = first(results);
                stopListening();
                if (heard != null) ask(heard, true);
            }

            @Override
            public void onError(int error) {
                stopListening();
                asked.setText("How can I help?");
                answer.setText(error == SpeechRecognizer.ERROR_NO_MATCH
                        || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        ? "I did not catch that. Tap Talk to try again."
                        : "Listening failed (" + error + "). You can type instead.");
            }

            @Override
            public void onReadyForSpeech(Bundle params) {}

            @Override
            public void onBeginningOfSpeech() {}

            @Override
            public void onRmsChanged(float rms) {}

            @Override
            public void onBufferReceived(byte[] buffer) {}

            @Override
            public void onEndOfSpeech() {}

            @Override
            public void onEvent(int type, Bundle params) {}
        });
        asked.setText("Listening...");
        answer.setText("");
        mic.setText("Stop");
        orb.setBusy(true);
        recognizer.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true));
    }

    private static String first(Bundle results) {
        ArrayList<String> all = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return all == null || all.isEmpty() || all.get(0).isEmpty() ? null : all.get(0);
    }

    private void stopListening() {
        if (recognizer == null) return;
        recognizer.destroy();
        recognizer = null;
        mic.setText("Talk");
        orb.setBusy(false);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request == WAKE) startWake();
        else if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) listen();
        else answer.setText("Allow the microphone in App info to talk, or type instead.");
    }

    // ----- answering -----

    private void ask(String question, boolean aloud) {
        stopListening();
        int mine = ++asking;
        asked.setText(question);
        String done = command(question);
        if (done != null) {
            reply(done, aloud);
            return;
        }
        if (key().isEmpty()) {
            showKeySetup("A question like that needs the AI.");
            return;
        }
        answer.setText("Thinking...");
        orb.setBusy(true);
        String key = key();
        JSONObject turn = turn("user", question);
        List<JSONObject> talk = new ArrayList<>(history);
        talk.add(turn);
        new Thread(() -> {
            String text = null;
            String problem = null;
            boolean badKey = false;
            try {
                HttpURLConnection web = (HttpURLConnection) new URL(MODEL).openConnection();
                web.setConnectTimeout(15000);
                web.setReadTimeout(60000);
                web.setRequestProperty("Content-Type", "application/json");
                web.setRequestProperty("x-goog-api-key", key);
                web.setDoOutput(true);
                String today = new SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.US).format(new Date());
                JSONObject body = new JSONObject()
                        .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(
                                new JSONObject().put("text", "You are a voice assistant on a phone. Answer in a few"
                                        + " short sentences of plain text, with no Markdown. It is " + today + "."))))
                        .put("contents", new JSONArray(talk));
                try (OutputStream out = web.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int status = web.getResponseCode();
                if (status == 200) {
                    text = textOf(new JSONObject(read(web.getInputStream())));
                } else {
                    String error = read(web.getErrorStream());
                    badKey = status == 401 || status == 403 || error.contains("API_KEY_INVALID");
                    problem = status == 429
                            ? "The free limit is used up for now. Try again later."
                            : "Google could not answer (" + status + "). Try again.";
                }
            } catch (IOException e) {
                problem = "No connection. Check the internet and try again.";
            } catch (JSONException e) {
                problem = "The answer could not be read. Try again.";
            }
            String said = text;
            String failed = problem;
            boolean wrong = badKey;
            main.post(() -> {
                if (mine != asking) return;
                orb.setBusy(false);
                if (wrong) {
                    showKeySetup("Google did not accept that key.");
                } else if (said != null) {
                    history.add(turn);
                    history.add(turn("model", said));
                    while (history.size() > 12) history.remove(0);
                    reply(said, aloud);
                } else {
                    answer.setText(failed);
                }
            });
        }).start();
    }

    private void reply(String text, boolean aloud) {
        orb.setBusy(false);
        answer.setText(text);
        scroll.scrollTo(0, 0);
        if (aloud && voiceReady) voice.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer");
    }

    private static JSONObject turn(String role, String text) {
        try {
            return new JSONObject().put("role", role)
                    .put("parts", new JSONArray().put(new JSONObject().put("text", text)));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String textOf(JSONObject response) throws JSONException {
        JSONArray parts = response.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts");
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            if (!parts.getJSONObject(i).optBoolean("thought")) all.append(parts.getJSONObject(i).optString("text"));
        }
        if (all.length() == 0) throw new JSONException("empty answer");
        return all.toString().trim();
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream from = in) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            for (int n; (n = from.read(chunk)) > 0; ) all.write(chunk, 0, n);
            return new String(all.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // ----- commands done on the phone -----

    private static final Pattern TIMER = Pattern.compile(
            "(?:set |start )?(?:a )?timer (?:for )?(\\d{1,3}) ?(second|minute|hour)s?");
    private static final Pattern ALARM = Pattern.compile(
            "(?:set |create )?(?:an )?alarm (?:for |at )?(\\d{1,2})(?:[:. ](\\d{2}))? ?(a\\.?m\\.?|p\\.?m\\.?)?");

    /** Does what was asked if it is a phone command, and says so; else null. */
    private String command(String question) {
        String q = question.toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").trim();
        if (q.matches("(turn |switch )?(on )?(the )?(flashlight|torch)( on)?|(turn|switch) on (the )?(flashlight|torch)")) {
            return torch(true);
        }
        if (q.matches("(turn |switch )?off (the )?(flashlight|torch)|(flashlight|torch) off|turn (the )?(flashlight|torch) off")) {
            return torch(false);
        }
        Matcher m = TIMER.matcher(q);
        if (m.matches()) {
            int seconds = Integer.parseInt(m.group(1))
                    * (m.group(2).equals("hour") ? 3600 : m.group(2).equals("minute") ? 60 : 1);
            return open(new Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                    ? "Timer started." : "No clock app can set that timer.";
        }
        m = ALARM.matcher(q);
        if (m.matches()) {
            int hour = Integer.parseInt(m.group(1));
            int minute = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            if (m.group(3) != null) hour = hour % 12 + (m.group(3).startsWith("p") ? 12 : 0);
            if (hour > 23 || minute > 59) return null;
            return open(new Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                    ? String.format(Locale.US, "Alarm set for %02d:%02d.", hour, minute)
                    : "No clock app can set that alarm.";
        }
        if (q.matches("(pause|stop)( the)?( music| song)?")) return media(KeyEvent.KEYCODE_MEDIA_PAUSE, "Paused.");
        if (q.matches("(play|resume)( the)?( music| song)?")) return media(KeyEvent.KEYCODE_MEDIA_PLAY, "Playing.");
        if (q.matches("(next|skip)( the)?( song| track)?")) return media(KeyEvent.KEYCODE_MEDIA_NEXT, "Next song.");
        if (q.startsWith("open ") || q.startsWith("launch ")) return launch(q.substring(q.indexOf(' ') + 1).trim());
        return null;
    }

    /** Opens the app of that name, or returns null so that the AI answers. */
    private String launch(String wanted) {
        PackageManager pm = getPackageManager();
        Intent every = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ResolveInfo best = null;
        for (ResolveInfo app : pm.queryIntentActivities(every, 0)) {
            String name = app.loadLabel(pm).toString().toLowerCase(Locale.ROOT);
            if (name.equals(wanted)) {
                best = app;
                break;
            }
            if (best == null && name.startsWith(wanted)) best = app;
        }
        if (best == null) return null;
        Intent start = new Intent(every)
                .setClassName(best.activityInfo.packageName, best.activityInfo.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (!open(start)) return null;
        String name = best.loadLabel(pm).toString();
        finish();
        return "Opening " + name + ".";
    }

    private boolean open(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    private String torch(boolean on) {
        CameraManager cameras = getSystemService(CameraManager.class);
        try {
            for (String id : cameras.getCameraIdList()) {
                if (Boolean.TRUE.equals(cameras.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) {
                    cameras.setTorchMode(id, on);
                    return on ? "Flashlight on." : "Flashlight off.";
                }
            }
        } catch (CameraAccessException | IllegalArgumentException e) {
            return "The flashlight is in use.";
        }
        return "This device has no flashlight.";
    }

    private String media(int code, String said) {
        AudioManager audio = getSystemService(AudioManager.class);
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        return said;
    }
}
