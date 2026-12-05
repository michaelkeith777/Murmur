package com.zelvari.murmur;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.RecognitionSupportCallback;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Listen mode with no signal: the phone's own on-device speech recognition hears the room, and
 * Google's on-device translator (ML Kit) turns it into his language. Both need their language
 * packs downloaded once while online; after that nothing leaves the phone.
 *
 * <p>Whisper itself can't run here: its models are hundreds of megabytes and need native code,
 * so offline mode uses what the phone already has. It's a little less accurate than online.
 */
final class ListenOffline {
    /** What the recognizer heard. Called on the main thread. */
    interface Listener {
        void onPartial(String text);

        void onFinal(String text);

        void onLevel(double level);

        /** A problem; {@code fatal} means offline listening can't go on. */
        void onProblem(String message, boolean fatal);
    }

    /** One turn heard in his own language, for talk back. Called on the main thread. */
    interface Once {
        void onHeard(String text);
    }

    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private String language;
    private SpeechRecognizer recognizer;
    private boolean running, paused;
    private int errorsInARow;
    private Once once;
    private String onceLanguage;

    ListenOffline(Context c, String language, Listener listener) {
        this.app = c.getApplicationContext();
        this.language = language;
        this.listener = listener;
    }

    static boolean onDeviceAvailable(Context c) {
        return Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(c);
    }

    // ---- continuous listening (main thread) ---------------------------------------------

    void start() {
        running = true;
        paused = false;
        errorsInARow = 0;
        begin();
    }

    void stop() {
        running = false;
        ui.removeCallbacksAndMessages(null);
        destroy();
    }

    /** Stops hearing the room for a moment (while Murmur speaks or he talks back). */
    void pause() {
        paused = true;
        ui.removeCallbacksAndMessages(null);
        if (recognizer != null) {
            try {
                recognizer.cancel();
            } catch (RuntimeException ignored) {
            }
        }
    }

    void resume() {
        if (!running || once != null) return;
        paused = false;
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(this::begin, 150);
    }

    /** Hears one turn in {@code lang} (his language), then goes back to hearing the room. */
    void listenOnce(String lang, Once cb) {
        once = cb;
        onceLanguage = lang;
        paused = true;
        ui.removeCallbacksAndMessages(null);
        if (recognizer != null) {
            try {
                recognizer.cancel();
            } catch (RuntimeException ignored) {
            }
        }
        ui.postDelayed(this::begin, 120);
    }

    /** Ends his talk-back turn now. */
    void finishOnce() {
        if (once != null && recognizer != null) {
            try {
                recognizer.stopListening();
            } catch (RuntimeException ignored) {
            }
        }
    }

    boolean hearingOnce() {
        return once != null;
    }

    private void begin() {
        if (!running) return;
        if (paused && once == null) return;
        try {
            if (recognizer == null) {
                recognizer = onDeviceAvailable(app) ? SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
                        : SpeechRecognizer.createSpeechRecognizer(app);
                recognizer.setRecognitionListener(new Heard());
            }
            recognizer.startListening(intent(once != null ? onceLanguage : language, once != null));
        } catch (RuntimeException e) {
            fail("This phone's offline speech recognition isn't available", true);
        }
    }

    static Intent intent(String language, boolean oneTurn) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Translate.locale(language).toLanguageTag());
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, oneTurn ? 1500 : 900);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, oneTurn ? 1200 : 700);
        return i;
    }

    private void destroy() {
        SpeechRecognizer r = recognizer;
        recognizer = null;
        if (r != null) {
            try {
                r.destroy();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void again(long delay) {
        if (!running) return;
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(this::begin, delay);
    }

    private void fail(String message, boolean fatal) {
        Once o = once;
        once = null;
        if (o != null) o.onHeard("");
        listener.onProblem(message, fatal);
        if (fatal) stop();
    }

    private final class Heard implements RecognitionListener {
        @Override public void onReadyForSpeech(Bundle params) {}

        @Override public void onBeginningOfSpeech() {}

        @Override public void onRmsChanged(float db) {
            listener.onLevel(Math.max(0, Math.min(1, (db + 2) / 12.0)));
        }

        @Override public void onBufferReceived(byte[] buffer) {}

        @Override public void onEndOfSpeech() {}

        @Override public void onError(int error) {
            if (!running) return;
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    errorsInARow = 0;
                    if (once != null) {
                        Once o = once;
                        once = null;
                        o.onHeard("");
                        paused = false;
                    }
                    again(60);
                    return;
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                case SpeechRecognizer.ERROR_CLIENT:
                case 10: // ERROR_TOO_MANY_REQUESTS
                case 11: // ERROR_SERVER_DISCONNECTED
                    destroy();
                    if (++errorsInARow > 8) {
                        fail("Offline listening keeps stopping. Tap Stop and Start to try again", true);
                    } else {
                        again(400);
                    }
                    return;
                case 12: // ERROR_LANGUAGE_NOT_SUPPORTED
                case 13: // ERROR_LANGUAGE_UNAVAILABLE
                    fail("Offline speech for " + (once != null ? onceLanguage : language)
                            + " isn't on this phone yet. Tap ✈ Offline while you have signal to get it", true);
                    return;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    fail("Murmur needs the microphone to listen", true);
                    return;
                case SpeechRecognizer.ERROR_NETWORK:
                case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                case SpeechRecognizer.ERROR_SERVER:
                    fail("This phone's speech recognition needs signal for " + language
                            + ". Tap ✈ Offline while online to download it", true);
                    return;
                default:
                    destroy();
                    if (++errorsInARow > 4) fail("The microphone stopped. Tap Start to listen again", true);
                    else again(500);
            }
        }

        @Override public void onResults(Bundle results) {
            errorsInARow = 0;
            String text = best(results);
            if (once != null) {
                Once o = once;
                once = null;
                paused = false;
                o.onHeard(text);
            } else if (!text.isEmpty()) {
                listener.onFinal(text);
            }
            again(40);
        }

        @Override public void onPartialResults(Bundle partial) {
            if (once != null) return;
            String text = best(partial);
            if (!text.isEmpty()) listener.onPartial(text);
        }

        @Override public void onEvent(int eventType, Bundle params) {}
    }

    private static String best(Bundle b) {
        if (b == null) return "";
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0).trim();
    }

    // ---- translating on the phone (worker threads only) ---------------------------------------

    private static final Map<String, Translator> TRANSLATORS = new HashMap<>();

    /** ML Kit's code for a language, or null when it can't translate it. */
    static String mlCode(String language) {
        String iso = Translate.iso(language);
        return iso.isEmpty() ? null : TranslateLanguage.fromLanguageTag(iso);
    }

    private static synchronized Translator translator(String from, String to) throws IOException {
        String a = mlCode(from), b = mlCode(to);
        if (a == null || b == null) throw new IOException("Offline translation doesn't cover " + (a == null ? from : to));
        String k = a + ">" + b;
        Translator t = TRANSLATORS.get(k);
        if (t == null) {
            t = Translation.getClient(new TranslatorOptions.Builder().setSourceLanguage(a).setTargetLanguage(b).build());
            TRANSLATORS.put(k, t);
        }
        return t;
    }

    /** Translates on the phone. Blocks; never call on the main thread. */
    static String translate(String text, String from, String to) throws IOException {
        if (text.isEmpty() || from.equalsIgnoreCase(to)) return text;
        Translator t = translator(from, to);
        try {
            // Instant when the packs are already on the phone; fails without signal when they aren't.
            Tasks.await(t.downloadModelIfNeeded(new DownloadConditions.Builder().build()), 20, TimeUnit.SECONDS);
            return Tasks.await(t.translate(text), 20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IOException("The offline " + from + " pack isn't downloaded yet");
        }
    }

    // ---- getting the packs (while online) ----------------------------------------------------

    /** Progress while getting the packs. Called on the main thread. */
    interface Prep {
        void onStep(String message);

        void onDone(boolean ok, String message);
    }

    /**
     * Downloads what offline mode needs for {@code theirs} and {@code mine}: the translator packs,
     * and (on Android 13+) the on-device speech packs, which Android downloads in the background.
     */
    static void prepare(Context c, String theirs, String mine, Prep prep) {
        Context app = c.getApplicationContext();
        Handler ui = new Handler(Looper.getMainLooper());
        prep.onStep("Downloading the " + theirs + " ↔ " + mine + " translator…");
        Executors.newSingleThreadExecutor().execute(() -> {
            String problem = null;
            try {
                for (String[] pair : new String[][]{{theirs, mine}, {mine, theirs}}) {
                    Translator t = translator(pair[0], pair[1]);
                    Tasks.await(t.downloadModelIfNeeded(new DownloadConditions.Builder().build()), 5, TimeUnit.MINUTES);
                }
            } catch (Exception e) {
                problem = "Couldn't download the translator. Check your connection and try again";
            }
            final String p = problem;
            ui.post(() -> {
                if (p != null) {
                    prep.onDone(false, p);
                    return;
                }
                speechPacks(app, theirs, mine, prep);
            });
        });
    }

    private static void speechPacks(Context app, String theirs, String mine, Prep prep) {
        if (!onDeviceAvailable(app)) {
            prep.onDone(true, "Translator ready. This phone has no separate on-device speech engine, so "
                    + "offline mode uses its regular one, which may need signal for some languages");
            return;
        }
        if (Build.VERSION.SDK_INT < 33) {
            prep.onDone(true, "Translator ready. For speech, turn on offline " + theirs
                    + " in your phone's voice input settings");
            return;
        }
        prep.onStep("Checking the phone's offline speech packs…");
        SpeechRecognizer r;
        try {
            r = SpeechRecognizer.createOnDeviceSpeechRecognizer(app);
        } catch (RuntimeException e) {
            prep.onDone(true, "Translator ready, but the phone's offline speech couldn't be checked");
            return;
        }
        List<String> want = new ArrayList<>();
        want.add(theirs);
        if (!mine.equalsIgnoreCase(theirs)) want.add(mine);
        checkNext(app, r, want, 0, new ArrayList<>(), new ArrayList<>(), prep);
    }

    /** Checks each language's speech pack in turn, asking Android to download the missing ones. */
    private static void checkNext(Context app, SpeechRecognizer r, List<String> want, int i,
                                  List<String> ready, List<String> coming, Prep prep) {
        if (i >= want.size()) {
            try {
                r.destroy();
            } catch (RuntimeException ignored) {
            }
            StringBuilder m = new StringBuilder("Translator ready.");
            if (!ready.isEmpty()) m.append(" Speech ready for ").append(String.join(" and ", ready)).append('.');
            if (!coming.isEmpty()) m.append(" Android is downloading speech for ").append(String.join(" and ", coming))
                    .append("; give it a few minutes on Wi-Fi.");
            prep.onDone(true, m.toString());
            return;
        }
        String lang = want.get(i);
        Intent in = intent(lang, false);
        try {
            r.checkRecognitionSupport(in, Executors.newSingleThreadExecutor(), new RecognitionSupportCallback() {
                @Override public void onSupportResult(RecognitionSupport s) {
                    new Handler(Looper.getMainLooper()).post(() -> {
                        String tag = Translate.locale(lang).toLanguageTag();
                        if (has(s.getInstalledOnDeviceLanguages(), tag)) {
                            ready.add(lang);
                        } else if (has(s.getSupportedOnDeviceLanguages(), tag) || has(s.getPendingOnDeviceLanguages(), tag)) {
                            try {
                                r.triggerModelDownload(in);
                            } catch (RuntimeException ignored) {
                            }
                            coming.add(lang);
                        }
                        checkNext(app, r, want, i + 1, ready, coming, prep);
                    });
                }

                @Override public void onError(int error) {
                    new Handler(Looper.getMainLooper()).post(() -> {
                        try {
                            r.triggerModelDownload(in);
                            coming.add(lang);
                        } catch (RuntimeException ignored) {
                        }
                        checkNext(app, r, want, i + 1, ready, coming, prep);
                    });
                }
            });
        } catch (RuntimeException e) {
            checkNext(app, r, want, i + 1, ready, coming, prep);
        }
    }

    private static boolean has(List<String> tags, String tag) {
        if (tags == null) return false;
        String base = tag.split("-")[0];
        for (String t : tags) {
            if (t == null) continue;
            if (t.equalsIgnoreCase(tag) || t.split("[-_]")[0].equalsIgnoreCase(base)) return true;
        }
        return false;
    }
}
