package com.zelvari.murmur;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Listen mode: hears the room through the phone's own microphone and shows what people say in
 * his language, a sentence or so at a time. Runs as a foreground service so it keeps going with
 * the screen off or in another app, and can read the translation into his earbuds.
 *
 * <p>Audio lives only in memory: each piece of speech is sent to the AI as it ends and then
 * dropped. Nothing is recorded or written to storage. The captions live in memory too, until he
 * taps Save.
 */
public class ListenService extends Service {
    static final String ACTION_STOP = "com.zelvari.murmur.LISTEN_STOP";
    private static final String CHANNEL = "listen";
    private static final int NOTE_ID = 4207;
    /** Longest stretch of speech sent in one go when pieces have queued up (20 s). */
    private static final int MAX_MERGE = ListenAudio.RATE * 20;
    /** While the connection is down, keep at most this much speech waiting (45 s); older is missed. */
    private static final int MAX_BACKLOG = ListenAudio.RATE * 45;
    /** Stop by itself after this long with nobody talking, to save battery and API use. */
    private static final long QUIET_STOP_MS = 10 * 60 * 1000;

    // ---- state the screen reads (main thread only, apart from the volatile fields) -----------

    /** One line of what was said. */
    static final class Caption {
        static final int HEARING = 0, TRANSLATING = 1, DONE = 2, MISSED = 3;
        final int id;
        final long at = System.currentTimeMillis();
        int state = HEARING;
        String original = "", language = "", english = "";
        /** Seconds of speech it covers. */
        double seconds;
        /** Which voice said it (0 = Voice A…), or -1 when unknown. */
        int speaker = -1;
        /** His own words from Talk back: original is what he said, english is it in their language. */
        boolean mine;

        Caption(int id) {
            this.id = id;
        }
    }

    /** The screen, while it's open. */
    interface Watcher {
        void onListenChanged();
    }

    static final ArrayList<Caption> CAPTIONS = new ArrayList<>();
    static volatile boolean listening;
    static volatile String status = "";
    /** True while the problem in {@link #status} needs him (key rejected, mic busy). */
    static volatile boolean statusIsProblem;
    private static Watcher watcher;
    private static volatile ListenService self;
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);
    /** Talk back: idle, hearing him, or translating what he said. */
    static final int TALK_IDLE = 0, TALK_HEARING = 1, TALK_SENDING = 2;
    static volatile int talkState = TALK_IDLE;
    /** His latest words in their language, for the cover screen. */
    static volatile String outText = "", outLanguage = "";
    /** True while listening runs on the phone itself (offline mode). */
    static volatile boolean offlineEngine;
    /** How many different voices have been heard this session (labels show once there are two). */
    static volatile int voicesSeen;
    private static volatile double offlineLevel;

    static void watch(Watcher w) {
        watcher = w;
    }

    /** How loud the room is now (0 to 1), and whether someone is talking, for the animation. */
    static double level() {
        ListenService s = self;
        if (s == null || !listening) return 0;
        ListenAudio.Utterance u = s.utterance;
        if (u != null) return u.level();
        if (offlineEngine) return offlineLevel;
        return s.segmenter == null ? 0 : s.segmenter.level();
    }

    static boolean hearingSomeone() {
        ListenService s = self;
        if (s == null || !listening) return false;
        if (offlineEngine) return s.liveCap != null;
        return s.segmenter != null && s.segmenter.talking();
    }

    /** Pieces of speech sent or waiting that haven't come back yet. */
    static int working() {
        ListenService s = self;
        return s == null ? 0 : s.inFlight.get();
    }

    static void clearCaptions() {
        synchronized (CAPTIONS) {
            CAPTIONS.clear();
        }
        notifyWatcher();
    }

    /** Captions change only on the main thread, under the list's lock, since workers read them. */
    private static void addCaption(Caption c) {
        synchronized (CAPTIONS) {
            CAPTIONS.add(c);
            while (CAPTIONS.size() > 400) CAPTIONS.remove(0);
        }
    }

    private static void removeCaption(Caption c) {
        synchronized (CAPTIONS) {
            CAPTIONS.remove(c);
        }
    }

    private static void notifyWatcher() {
        Watcher w = watcher;
        if (w != null) w.onListenChanged();
    }

    static void start(Context c) {
        Intent i = new Intent(c, ListenService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static void stop(Context c) {
        ListenService s = self;
        if (s != null) s.stopListening(null);
    }

    // ---- the service ------------------------------------------------------------------

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    /** A piece of speech waiting to be sent, and whose voice it is (-2 until worked out). */
    private static final class Piece {
        final short[] pcm;
        int speaker = -2;

        Piece(short[] pcm) {
            this.pcm = pcm;
        }
    }

    private final ArrayDeque<Piece> queue = new ArrayDeque<>();
    private final ListenAudio.Speakers speakers = new ListenAudio.Speakers();
    private final boolean[] voiceHeard = new boolean[ListenAudio.Speakers.MAX];
    private volatile ListenAudio.Utterance utterance;
    private ExecutorService talker;
    private volatile boolean playingOut;
    private ListenOffline offline;
    private Caption liveCap;
    private boolean autoOffline;
    private ConnectivityManager.NetworkCallback netWatch;
    private final Map<String, Long> lastAlert = new HashMap<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    private ExecutorService hearer, translator;
    private boolean hearerBusy;

    private volatile ListenAudio.Segmenter segmenter;
    private AudioRecord recorder;
    private Thread capture;
    private volatile boolean capturing;
    private volatile long lastSpeechAt;
    private volatile int failuresInARow;

    private final Runnable endService = this::stopSelf;
    private TextToSpeech tts;
    private volatile boolean ttsReady;
    private final AtomicInteger speaking = new AtomicInteger();
    /** Settings read when listening starts. */
    private volatile String key, base, stt, llm, from, to;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        self = this;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            if (listening) stopListening(null);
            else stopSelf();
            return START_NOT_STICKY;
        }
        // Android requires the notification first, within seconds, or it ends the app.
        try {
            Notification n = note("Listening · audio isn't recorded");
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTE_ID, n);
            }
        } catch (RuntimeException e) {
            // Android 14+ refuses a microphone service unless the mic is allowed and Murmur is on screen.
            fail("Couldn't start listening. Open Listen and tap Start again");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!listening) startListening();
        return START_NOT_STICKY;
    }

    private void startListening() {
        ui.removeCallbacks(endService);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopListening("Murmur needs the microphone to listen");
            return;
        }
        boolean wantOffline = Prefs.flag(this, Prefs.LISTEN_OFFLINE, false);
        key = Prefs.get(this, Prefs.API_KEY, "");
        if (key.isEmpty() && !wantOffline) {
            stopListening("Add your API key in Murmur's settings first");
            return;
        }
        String b = Prefs.get(this, Prefs.BASE_URL, Prefs.DEF_BASE_URL);
        base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        stt = Prefs.get(this, Prefs.STT_MODEL, Prefs.DEF_STT_MODEL);
        llm = Prefs.get(this, Prefs.LLM_MODEL, Prefs.DEF_LLM_MODEL);
        from = Prefs.get(this, Prefs.LISTEN_FROM, "");
        to = Translate.mine(this);

        hearer = Executors.newSingleThreadExecutor();
        translator = Executors.newSingleThreadExecutor();
        talker = Executors.newSingleThreadExecutor();
        speakers.clear();
        java.util.Arrays.fill(voiceHeard, false);
        voicesSeen = 0;
        lastAlert.clear();
        failuresInARow = 0;
        talkState = TALK_IDLE;
        autoOffline = false;
        listening = true;
        startTts();
        boolean ok = wantOffline ? startOffline() : startCapture();
        if (!ok) return;
        notifyWatcher();
    }

    /** Online: the phone's microphone, cut into pieces for the AI. Returns false if it couldn't. */
    private boolean startCapture() {
        int min = AudioRecord.getMinBufferSize(ListenAudio.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int size = Math.max(min, ListenAudio.RATE); // half a second of room
        recorder = makeRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, size);
        if (recorder == null) recorder = makeRecorder(MediaRecorder.AudioSource.MIC, size);
        if (recorder == null) {
            stopListening("Couldn't open the microphone. Another app may be using it");
            return false;
        }
        useBuiltInMic(recorder);
        try {
            recorder.startRecording();
        } catch (RuntimeException e) {
            releaseRecorder();
            stopListening("Couldn't open the microphone. Another app may be using it");
            return false;
        }
        if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            releaseRecorder();
            stopListening("The microphone is busy. Close any call or recorder and try again");
            return false;
        }
        offlineEngine = false;
        segmenter = new ListenAudio.Segmenter(this::onSegment);
        lastSpeechAt = SystemClock.elapsedRealtime();
        capturing = true;
        setStatus("Listening", false);

        final AudioRecord rec = recorder;
        capture = new Thread(() -> {
            short[] buf = new short[ListenAudio.FRAME * 5];
            while (capturing) {
                int n;
                try {
                    n = rec.read(buf, 0, buf.length);
                } catch (RuntimeException e) {
                    n = -1;
                }
                if (!capturing) return;
                if (n < 0) {
                    ui.post(() -> stopListening("The microphone stopped. Tap Start to listen again"));
                    return;
                }
                ListenAudio.Segmenter s = segmenter;
                if (s == null) continue;
                // Talk back: his turn goes to its own collector, not to the room's captions.
                ListenAudio.Utterance u = utterance;
                if (u != null) {
                    s.reset();
                    lastSpeechAt = SystemClock.elapsedRealtime();
                    if (u.feed(buf, n)) {
                        utterance = null;
                        final short[] said = u.pcm();
                        ExecutorService t = talker;
                        if (t != null && !t.isShutdown()) t.execute(() -> talkOnline(said));
                    }
                    continue;
                }
                // Murmur speaking aloud would hear itself; skip that. Talk back always plays on
                // the speaker, so it's skipped even with earbuds in.
                if (playingOut || (speaking.get() > 0 && !headphones())) {
                    s.reset();
                    lastSpeechAt = SystemClock.elapsedRealtime();
                    continue;
                }
                s.feed(buf, n);
                if (s.talking()) lastSpeechAt = SystemClock.elapsedRealtime();
                if (SystemClock.elapsedRealtime() - lastSpeechAt > QUIET_STOP_MS) {
                    ui.post(() -> stopListening("Stopped after 10 quiet minutes"));
                    return;
                }
            }
        }, "murmur-listen");
        capture.start();
        return true;
    }

    /** Stops the online microphone. {@code keep} sends what was being said before stopping. */
    private void stopCapture(boolean keep) {
        capturing = false;
        Thread t = capture;
        capture = null;
        if (t != null) {
            try {
                t.join(600);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        ListenAudio.Segmenter s = segmenter;
        if (s != null && keep) s.flush();
        segmenter = null;
        utterance = null;
        releaseRecorder();
    }

    // ---- offline mode -----------------------------------------------------------------------

    /** Offline: the phone's own speech recognition and translator. Returns false if it couldn't. */
    private boolean startOffline() {
        from = Prefs.get(this, Prefs.LISTEN_FROM, "");
        if (from.isEmpty()) {
            stopListening("Offline mode needs to know what they're speaking. Pick their language at the top");
            return false;
        }
        if (ListenOffline.mlCode(from) == null) {
            stopListening("Offline mode can't translate " + from + " yet");
            return false;
        }
        offlineEngine = true;
        offline = new ListenOffline(this, from, new ListenOffline.Listener() {
            @Override public void onPartial(String text) {
                if (!listening) return;
                if (liveCap == null) {
                    liveCap = new Caption(NEXT_ID.getAndIncrement());
                    liveCap.language = from;
                    addCaption(liveCap);
                }
                liveCap.original = text;
                lastSpeechAt = SystemClock.elapsedRealtime();
                notifyWatcher();
            }

            @Override public void onFinal(String text) {
                if (!listening) return;
                Caption cap = liveCap != null ? liveCap : new Caption(NEXT_ID.getAndIncrement());
                if (liveCap == null) addCaption(cap);
                liveCap = null;
                cap.original = text;
                cap.language = from;
                cap.state = Caption.TRANSLATING;
                lastSpeechAt = SystemClock.elapsedRealtime();
                notifyWatcher();
                runTranslate(() -> translateOffline(cap));
            }

            @Override public void onLevel(double level) {
                offlineLevel = level;
            }

            @Override public void onProblem(String message, boolean fatal) {
                if (fatal) {
                    if (liveCap != null) {
                        removeCaption(liveCap);
                        liveCap = null;
                    }
                    stopListening(message);
                } else {
                    setStatus(message, true);
                    notifyWatcher();
                }
            }
        });
        offline.start();
        lastSpeechAt = SystemClock.elapsedRealtime();
        setStatus(autoOffline ? "✈ No signal: listening offline" : "✈ Listening offline", false);
        ui.postDelayed(quietCheck, 30000);
        return true;
    }

    private final Runnable quietCheck = new Runnable() {
        @Override public void run() {
            if (!listening || !offlineEngine) return;
            if (SystemClock.elapsedRealtime() - lastSpeechAt > QUIET_STOP_MS) {
                stopListening("Stopped after 10 quiet minutes");
                return;
            }
            ui.postDelayed(this, 30000);
        }
    };

    private void stopOffline() {
        ui.removeCallbacks(quietCheck);
        ListenOffline o = offline;
        offline = null;
        if (o != null) o.stop();
        if (liveCap != null) {
            if (liveCap.original.isEmpty()) removeCaption(liveCap);
            else {
                Caption cap = liveCap;
                cap.state = Caption.TRANSLATING;
                runTranslate(() -> translateOffline(cap));
            }
            liveCap = null;
        }
        offlineEngine = false;
    }

    private void translateOffline(Caption cap) {
        String out;
        try {
            out = ListenOffline.translate(cap.original, cap.language, to);
        } catch (IOException e) {
            out = null;
            final String why = e.getMessage();
            ui.post(() -> setStatus(why, true));
        }
        final String english = out;
        ui.post(() -> finishCaption(cap, english));
    }

    /** Whether offline mode is ready for the language in the room (its packs were downloaded). */
    private boolean offlineReady() {
        String f = Prefs.get(this, Prefs.LISTEN_FROM, "");
        return !f.isEmpty() && f.equals(Prefs.get(this, Prefs.LISTEN_OFFLINE_READY, ""));
    }

    /** No signal: carries on with offline mode, and comes back online when the signal does. */
    private void goOfflineForNow() {
        if (!listening || offlineEngine || !offlineReady()) return;
        stopCapture(false);
        autoOffline = true;
        if (!startOffline()) return;
        watchForSignal();
        notifyWatcher();
    }

    private void watchForSignal() {
        if (Build.VERSION.SDK_INT < 24 || netWatch != null) return;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return;
            netWatch = new ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        ui.post(() -> {
                            if (listening && offlineEngine && autoOffline) switchEngine(false);
                        });
                    }
                }
            };
            cm.registerDefaultNetworkCallback(netWatch);
        } catch (RuntimeException e) {
            netWatch = null;
        }
    }

    private void unwatchSignal() {
        ConnectivityManager.NetworkCallback w = netWatch;
        netWatch = null;
        if (w == null) return;
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(w);
        } catch (RuntimeException ignored) {
        }
    }

    /** Switches between online and offline while listening. */
    private void switchEngine(boolean toOffline) {
        if (!listening || toOffline == offlineEngine) return;
        cancelTalk();
        if (toOffline) {
            stopCapture(true);
            autoOffline = false;
            unwatchSignal();
            startOffline();
        } else {
            stopOffline();
            autoOffline = false;
            unwatchSignal();
            if (Prefs.get(this, Prefs.API_KEY, "").isEmpty()) {
                stopListening("Add your API key in Murmur's settings first");
                return;
            }
            key = Prefs.get(this, Prefs.API_KEY, "");
            startCapture();
        }
        notifyWatcher();
    }

    /** Offline mode on or off from the screen; applies at once when listening. */
    static void setOffline(Context c, boolean on) {
        Prefs.sp(c).edit().putBoolean(Prefs.LISTEN_OFFLINE, on).apply();
        ListenService s = self;
        if (s != null && listening) s.switchEngine(on);
    }

    private AudioRecord makeRecorder(int source, int size) {
        try {
            AudioRecord r = new AudioRecord(source, ListenAudio.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, size * 2);
            if (r.getState() == AudioRecord.STATE_INITIALIZED) return r;
            r.release();
        } catch (RuntimeException ignored) {
            // try the next source
        }
        return null;
    }

    /**
     * Uses the phone's own microphone even with earbuds in: some earbuds would otherwise take
     * over the input and hear only him, not the room.
     */
    private void useBuiltInMic(AudioRecord r) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    r.setPreferredDevice(d);
                    return;
                }
            }
        } catch (RuntimeException ignored) {
            // the default input is fine
        }
    }

    /** Whether sound goes to earbuds or headphones rather than the phone's speaker. */
    boolean headphones() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return false;
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                switch (d.getType()) {
                    case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                    case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                    case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                    case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                    case AudioDeviceInfo.TYPE_USB_HEADSET:
                    case 23: // TYPE_HEARING_AID
                    case 26: // TYPE_BLE_HEADSET
                    case 27: // TYPE_BLE_SPEAKER
                        return true;
                    default:
                        break;
                }
            }
        } catch (RuntimeException ignored) {
            // assume the speaker
        }
        return false;
    }

    // ---- speech to captions ------------------------------------------------------------

    /** Called on the capture thread each time someone finishes a sentence (or talks 6 s on). */
    private void onSegment(short[] pcm, boolean forced) {
        boolean start;
        synchronized (lock) {
            queue.add(new Piece(pcm));
            // While the connection is down, keep only the newest stretch waiting.
            int total = 0;
            for (Piece p : queue) total += p.pcm.length;
            while (total > MAX_BACKLOG && queue.size() > 1) {
                total -= queue.removeFirst().pcm.length;
                inFlight.decrementAndGet();
            }
            start = !hearerBusy;
            if (start) hearerBusy = true;
        }
        inFlight.incrementAndGet();
        if (start) {
            ExecutorService h = hearer;
            if (h != null) h.execute(this::drain);
        }
    }

    /**
     * Sends what's waiting, one request at a time. When several pieces queued up (slow network,
     * a "slow down" from the AI service), they go together as one, so it catches up quickly and
     * stays under the service's request limits.
     */
    private void drain() {
        while (true) {
            List<Piece> waiting;
            synchronized (lock) {
                if (queue.isEmpty()) {
                    hearerBusy = false;
                    return;
                }
                waiting = new ArrayList<>(queue);
            }
            // Whose voice each piece is; pieces from one person go together, a new voice starts a new line.
            List<short[]> batch = new ArrayList<>();
            int speaker = -1;
            for (Piece p : waiting) {
                if (p.speaker == -2) p.speaker = speakers.assign(ListenAudio.voiceOf(p.pcm));
                if (!batch.isEmpty() && p.speaker >= 0 && speaker >= 0 && p.speaker != speaker) break;
                if (speaker < 0) speaker = p.speaker;
                batch.add(p.pcm);
            }
            short[][] joined = new short[1][];
            int pieces = ListenAudio.merge(batch, MAX_MERGE, joined);
            synchronized (lock) {
                for (int k = 0; k < pieces; k++) queue.removeFirst();
            }
            if (speaker >= 0 && speaker < voiceHeard.length && !voiceHeard[speaker]) {
                voiceHeard[speaker] = true;
                voicesSeen++;
            }
            hearOne(joined[0], pieces, speaker);
        }
    }

    private void hearOne(short[] pcm, int pieces, int speaker) {
        final Caption cap = new Caption(NEXT_ID.getAndIncrement());
        cap.seconds = pcm.length / (double) ListenAudio.RATE;
        cap.speaker = speaker;
        ui.post(() -> {
            addCaption(cap);
            notifyWatcher();
        });

        byte[] wav = ListenAudio.wav(ListenAudio.normalize(pcm));
        String prompt = ListenAudio.promptFrom(lastOriginal());
        // Read each time, so a change of language on the screen applies straight away.
        from = Prefs.get(this, Prefs.LISTEN_FROM, "");
        String lang = Translate.iso(from);
        AiClient.Heard heard = null;
        String problem = null;
        for (int attempt = 0; attempt < 4 && heard == null; attempt++) {
            try {
                heard = AiClient.hear(base, key, stt, wav, lang, prompt);
            } catch (AiClient.RateLimited e) {
                setStatus("Catching up…", false);
                sleep((long) (Math.min(20, e.waitSeconds) * 1000));
            } catch (IOException e) {
                if (rejected(e)) {
                    problem = e.getMessage();
                    break;
                }
                if (attempt >= 1) {
                    problem = "offline";
                    break;
                }
                sleep(1500);
            }
        }
        // The audio is done with: drop it.
        wav = null;
        inFlight.addAndGet(-pieces);

        if (heard == null) {
            final String p = problem;
            ui.post(() -> {
                if ("offline".equals(p) || p == null) {
                    cap.state = Caption.MISSED;
                    failuresInARow++;
                    setStatus(listening ? "No connection. Still listening, I'll catch up when it's back"
                            : "No connection", true);
                    // Packs downloaded for this language: carry on offline instead of missing more.
                    if (failuresInARow >= 2) goOfflineForNow();
                } else {
                    removeCaption(cap);
                    stopListening(p);
                }
                notifyWatcher();
            });
            return;
        }
        if (failuresInARow > 0 || status.startsWith("Catching")) {
            failuresInARow = 0;
            ui.post(() -> setStatus(listening ? "Listening" : "", false));
        }

        final String said = heard.text;
        String detected = ListenAudio.languageName(heard.language, Translate.LANGUAGES);
        if (detected.isEmpty()) detected = from;
        final String language = detected;
        if (said.isEmpty()) {
            ui.post(() -> {
                removeCaption(cap);
                notifyWatcher();
            });
            return;
        }
        ui.post(() -> {
            cap.original = said;
            cap.language = language;
            cap.state = Caption.TRANSLATING;
            notifyWatcher();
        });
        final String earlier = earlierContext();
        inFlight.incrementAndGet();
        runTranslate(() -> translate(cap, said, language, earlier));
    }

    private void runTranslate(Runnable job) {
        ExecutorService t = translator;
        if (t != null && !t.isShutdown()) t.execute(job);
        else new Thread(job).start();
    }

    private void translate(Caption cap, String said, String language, String earlier) {
        String out = null;
        boolean same = language.equalsIgnoreCase(to);
        if (same) {
            out = said;
        } else {
            for (int attempt = 0; attempt < 3 && out == null; attempt++) {
                try {
                    out = AiClient.listen(base, key, llm, said, language, to, earlier);
                } catch (AiClient.RateLimited e) {
                    sleep((long) (Math.min(15, e.waitSeconds) * 1000));
                } catch (IOException e) {
                    if (rejected(e) || attempt >= 1) break;
                    sleep(1200);
                }
            }
        }
        inFlight.decrementAndGet();
        final String english = out;
        ui.post(() -> finishCaption(cap, english));
    }

    /** Main thread: a caption's translation is back (null when it failed, "" when there were no words). */
    private void finishCaption(Caption cap, String english) {
        if (english == null) {
            // Show what was said, so nothing is lost; the translation can be retried by tapping.
            cap.english = "";
            cap.state = Caption.MISSED;
        } else if (english.isEmpty()) {
            removeCaption(cap);
        } else {
            cap.english = english;
            cap.state = Caption.DONE;
            speak(english);
            updateNote(english);
            checkAlert(cap);
        }
        notifyWatcher();
    }

    /** Tries a caption again (tapped after a dropped connection, when its words came back). */
    static void retry(Context c, Caption cap) {
        ListenService s = self;
        if (cap.original.isEmpty()) return;
        String key = Prefs.get(c, Prefs.API_KEY, "");
        String b = Prefs.get(c, Prefs.BASE_URL, Prefs.DEF_BASE_URL);
        final String base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        final String llm = Prefs.get(c, Prefs.LLM_MODEL, Prefs.DEF_LLM_MODEL);
        final String to = Translate.mine(c);
        cap.state = Caption.TRANSLATING;
        notifyWatcher();
        Handler h = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String out;
            try {
                if (cap.language.equalsIgnoreCase(to)) out = cap.original;
                else if (offlineEngine) out = ListenOffline.translate(cap.original, cap.language, to);
                else out = AiClient.listen(base, key, llm, cap.original, cap.language, to, "");
            } catch (IOException e) {
                out = null;
            }
            final String english = out;
            h.post(() -> {
                if (english == null) {
                    cap.state = Caption.MISSED;
                } else {
                    cap.english = english.isEmpty() ? cap.original : english;
                    cap.state = Caption.DONE;
                    if (s != null && listening) s.speak(cap.english);
                }
                notifyWatcher();
            });
        }).start();
    }

    private static boolean rejected(IOException e) {
        // Not a network hiccup: the key was refused, or the request itself was refused.
        if (e instanceof UnknownHostException || e instanceof SocketTimeoutException
                || e instanceof ConnectException || e instanceof InterruptedIOException) return false;
        String m = e.getMessage();
        return m != null && (m.contains("API key") || m.contains("does not exist")
                || m.contains("decommissioned") || m.contains("not found"));
    }

    private String lastOriginal() {
        final String[] out = {""};
        synchronized (CAPTIONS) {
            for (int i = CAPTIONS.size() - 1; i >= 0 && i >= CAPTIONS.size() - 3; i--) {
                Caption c = CAPTIONS.get(i);
                if (!c.mine && !c.original.isEmpty()) {
                    out[0] = c.original;
                    break;
                }
            }
        }
        return out[0];
    }

    /** The last few lines, so the AI keeps names and meaning straight across pieces. */
    private String earlierContext() {
        StringBuilder b = new StringBuilder();
        synchronized (CAPTIONS) {
            int from = Math.max(0, CAPTIONS.size() - 4);
            for (int i = from; i < CAPTIONS.size(); i++) {
                Caption c = CAPTIONS.get(i);
                if (c.state == Caption.DONE && !c.original.isEmpty()) {
                    b.append(c.original).append("\n");
                }
            }
        }
        return b.toString().trim();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- talk back --------------------------------------------------------------------

    /**
     * Talk back: tap once and say something in his language; it's said out loud in theirs, shown
     * on the cover screen, and added to the captions. Tap again to finish early.
     */
    static void talkBack() {
        ListenService s = self;
        if (s == null || !listening) return;
        s.toggleTalk();
    }

    private void toggleTalk() {
        if (talkState == TALK_SENDING) return;
        if (talkState == TALK_HEARING) {
            ListenAudio.Utterance u = utterance;
            if (u != null) u.finish();
            if (offline != null) offline.finishOnce();
            return;
        }
        stopSpeaking();
        talkState = TALK_HEARING;
        if (offlineEngine && offline != null) {
            offline.listenOnce(to, this::talkOffline);
        } else {
            utterance = new ListenAudio.Utterance();
        }
        notifyWatcher();
    }

    private void cancelTalk() {
        utterance = null;
        talkState = TALK_IDLE;
    }

    /** The language to answer the room in. */
    private String theirLanguage() {
        return answerLanguage(this);
    }

    /** The room's language, for talk back and the cover screen: picked, last heard, or the usual one. */
    static String answerLanguage(Context c) {
        String mine = Translate.mine(c);
        List<String> heard = new ArrayList<>();
        synchronized (CAPTIONS) {
            for (int i = CAPTIONS.size() - 1; i >= 0 && heard.size() < 12; i--) {
                Caption cap = CAPTIONS.get(i);
                if (!cap.mine && !cap.language.isEmpty()) heard.add(cap.language);
            }
        }
        return ListenAudio.theirLanguage(Prefs.get(c, Prefs.LISTEN_FROM, ""), heard, mine, Translate.theirs(c));
    }

    /** Worker thread: what he said, online. */
    private void talkOnline(short[] pcm) {
        if (pcm.length == 0) {
            ui.post(() -> talkDone("Didn't catch that. Tap Talk back and try again"));
            return;
        }
        ui.post(() -> {
            talkState = TALK_SENDING;
            notifyWatcher();
        });
        String theirs = theirLanguage();
        String said = null, out = null;
        try {
            byte[] wav = ListenAudio.wav(ListenAudio.normalize(pcm));
            AiClient.Heard h = AiClient.hear(base, key, stt, wav, Translate.iso(to), "");
            said = h.text;
            if (!said.isEmpty()) out = AiClient.interpret(base, key, llm, said, to, theirs, "");
        } catch (IOException e) {
            final String why = rejected(e) ? e.getMessage() : "No connection, so it wasn't translated";
            final String words = said;
            ui.post(() -> {
                if (words != null && !words.isEmpty()) addMine(words, "", theirs, false);
                talkDone(why);
            });
            return;
        }
        final String words = said, theirWords = out;
        ui.post(() -> {
            if (words == null || words.isEmpty()) {
                talkDone("Didn't catch that. Tap Talk back and try again");
                return;
            }
            addMine(words, theirWords == null ? "" : theirWords, theirs, true);
            talkDone(null);
        });
    }

    /** Main thread: what he said, offline. */
    private void talkOffline(String said) {
        if (said == null || said.isEmpty()) {
            talkDone("Didn't catch that. Tap Talk back and try again");
            return;
        }
        talkState = TALK_SENDING;
        notifyWatcher();
        final String theirs = theirLanguage();
        runTranslate(() -> {
            String out;
            try {
                out = ListenOffline.translate(said, to, theirs);
            } catch (IOException e) {
                out = null;
            }
            final String o = out;
            ui.post(() -> {
                addMine(said, o == null ? "" : o, theirs, o != null);
                talkDone(o == null ? "The offline " + theirs + " pack isn't downloaded" : null);
            });
        });
    }

    private void addMine(String said, String theirWords, String theirs, boolean ok) {
        Caption c = new Caption(NEXT_ID.getAndIncrement());
        c.mine = true;
        c.original = said;
        c.language = theirs;
        c.english = theirWords;
        c.state = ok && !theirWords.isEmpty() ? Caption.DONE : Caption.MISSED;
        addCaption(c);
        if (c.state == Caption.DONE) {
            outText = theirWords;
            outLanguage = theirs;
            sayOut(theirWords, theirs);
        }
    }

    private void talkDone(String problem) {
        talkState = TALK_IDLE;
        utterance = null;
        if (problem != null) setStatus(problem, true);
        else if (listening) setStatus(offlineEngine ? "✈ Listening offline" : "Listening", false);
        notifyWatcher();
    }

    /**
     * Says his words out loud in their language on the phone's own speaker, so the room hears it
     * even when his earbuds are in. Listening pauses meanwhile so Murmur doesn't hear itself.
     */
    private void sayOut(String text, String language) {
        if (!ttsReady || tts == null) return;
        Locale loc = Translate.locale(language);
        if (tts.isLanguageAvailable(loc) < TextToSpeech.LANG_AVAILABLE) {
            setStatus("This phone has no " + language + " voice. Show them the screen instead", true);
            return;
        }
        tts.setLanguage(loc);
        playingOut = true;
        if (offline != null) offline.pause();
        String id = "out-" + SystemClock.elapsedRealtime();
        if (!headphones()) {
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) outDone();
            return;
        }
        // Earbuds in: make the voice as a sound clip and play it on the speaker. The clip is the
        // phone's own voice saying his words (not a recording) and is deleted as soon as it plays.
        File clip = new File(getCacheDir(), "talk-back.wav");
        Bundle none = new Bundle();
        if (tts.synthesizeToFile(text, none, clip, "clip-" + id) != TextToSpeech.SUCCESS) outDone();
    }

    private void playOnSpeaker(File clip) {
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(clip.getPath());
            if (Build.VERSION.SDK_INT >= 28) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) {
                    for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                        if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                            mp.setPreferredDevice(d);
                            break;
                        }
                    }
                }
            }
            mp.setOnCompletionListener(p -> {
                p.release();
                //noinspection ResultOfMethodCallIgnored
                clip.delete();
                outDone();
            });
            mp.setOnErrorListener((p, what, extra) -> {
                p.release();
                //noinspection ResultOfMethodCallIgnored
                clip.delete();
                outDone();
                return true;
            });
            mp.prepare();
            mp.start();
        } catch (IOException | RuntimeException e) {
            mp.release();
            //noinspection ResultOfMethodCallIgnored
            clip.delete();
            outDone();
        }
    }

    private void outDone() {
        ui.postDelayed(() -> {
            playingOut = false;
            if (offline != null && talkState == TALK_IDLE) offline.resume();
        }, 250);
    }

    // ---- name alerts ---------------------------------------------------------------------

    private static final String ALERT_CHANNEL = "listen_alerts";
    private static final int ALERT_ID = 4208;

    /** Buzzes the phone and his Galaxy Watch when someone says his name or one of his words. */
    private void checkAlert(Caption cap) {
        if (cap.mine || !Prefs.flag(this, Prefs.LISTEN_ALERTS_ON, true)) return;
        List<String> words = ListenAudio.alertWords(Prefs.get(this, Prefs.LISTEN_ALERTS, Prefs.DEF_LISTEN_ALERTS));
        String hit = ListenAudio.alertIn(cap.original + "\n" + cap.english, words);
        if (hit == null) return;
        long now = SystemClock.elapsedRealtime();
        Long last = lastAlert.get(hit.toLowerCase(Locale.ROOT));
        if (last != null && now - last < 15000) return;
        lastAlert.put(hit.toLowerCase(Locale.ROOT), now);
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            long[] buzz = {0, 300, 150, 300};
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(ALERT_CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(ALERT_CHANNEL, "Listen mode name alerts",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("Buzzes when someone in the room says your name or a word you chose");
                ch.enableVibration(true);
                ch.setVibrationPattern(buzz);
                nm.createNotificationChannel(ch);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent open = PendingIntent.getActivity(this, 3,
                    new Intent(this, ListenActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
            String line = cap.english.isEmpty() ? cap.original : cap.english;
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, ALERT_CHANNEL) : new Notification.Builder(this);
            b.setSmallIcon(R.drawable.ic_mic)
                    .setContentTitle("🔔 Someone said \u201c" + hit + "\u201d")
                    .setContentText(line)
                    .setStyle(new Notification.BigTextStyle().bigText(line))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_MESSAGE)
                    .setColor(0xFFE046D6)
                    .setVisibility(Notification.VISIBILITY_PRIVATE);
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
                b.setVibrate(buzz);
            }
            nm.notify(ALERT_ID, b.build());
        } catch (RuntimeException ignored) {
            // alerts are a convenience
        }
        setStatus("🔔 Someone said \u201c" + hit + "\u201d", false);
    }

    // ---- reading aloud ----------------------------------------------------------------

    private void startTts() {
        if (tts != null) return;
        tts = new TextToSpeech(this, st -> {
            ttsReady = st == TextToSpeech.SUCCESS;
            if (!ttsReady) return;
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            tts.setSpeechRate(1.08f);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { done(id, true); }
                @Override public void onError(String id) { done(id, false); }
                @Override public void onStop(String id, boolean interrupted) { done(id, false); }
                private void done(String id, boolean ok) {
                    if (id != null && id.startsWith("clip-")) {
                        File clip = new File(getCacheDir(), "talk-back.wav");
                        if (ok) ui.post(() -> playOnSpeaker(clip));
                        else {
                            //noinspection ResultOfMethodCallIgnored
                            clip.delete();
                            outDone();
                        }
                        return;
                    }
                    if (id != null && id.startsWith("out-")) {
                        outDone();
                        return;
                    }
                    if (speaking.decrementAndGet() <= 0) {
                        speaking.set(0);
                        ui.post(() -> {
                            if (offline != null && !playingOut && talkState == TALK_IDLE) offline.resume();
                        });
                    }
                }
            });
        });
    }

    void speak(String text) {
        if (!Prefs.flag(this, Prefs.LISTEN_SPEAK, false) || !ttsReady || tts == null) return;
        Locale loc = Translate.locale(to);
        if (tts.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE) tts.setLanguage(loc);
        // Falling behind the room is worse than skipping: start fresh when two are already waiting.
        int mode = speaking.get() >= 2 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
        if (mode == TextToSpeech.QUEUE_FLUSH) speaking.set(0);
        speaking.incrementAndGet();
        // Offline, the phone's recognizer would hear the speaker too: it pauses while reading aloud.
        if (offline != null && !headphones()) offline.pause();
        if (tts.speak(text.replace("– ", ""), mode, null, "listen-" + SystemClock.elapsedRealtime())
                != TextToSpeech.SUCCESS) {
            speaking.decrementAndGet();
        }
    }

    static void stopSpeaking() {
        ListenService s = self;
        if (s != null && s.tts != null) {
            s.tts.stop();
            s.speaking.set(0);
        }
    }

    static boolean earbuds(Context c) {
        ListenService s = self;
        return s != null && s.headphones();
    }

    // ---- stopping ------------------------------------------------------------------

    /** Stops listening. Anything already heard still gets translated. */
    void stopListening(String why) {
        boolean was = listening;
        listening = false;
        cancelTalk();
        stopCapture(was);
        stopOffline();
        unwatchSignal();
        playingOut = false;
        if (hearer != null) hearer.shutdown();
        if (translator != null) translator.shutdown();
        if (talker != null) talker.shutdown();
        hearer = null;
        translator = null;
        talker = null;
        if (why != null) fail(why);
        else setStatus("", false);
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        // Let any last reading-aloud finish, then go.
        ui.postDelayed(endService, Prefs.flag(this, Prefs.LISTEN_SPEAK, false) ? 15000 : 4000);
        notifyWatcher();
    }

    private void releaseRecorder() {
        AudioRecord r = recorder;
        recorder = null;
        if (r == null) return;
        try {
            r.stop();
        } catch (RuntimeException ignored) {
        }
        try {
            r.release();
        } catch (RuntimeException ignored) {
        }
    }

    private static void fail(String why) {
        status = why;
        statusIsProblem = true;
        notifyWatcher();
    }

    private static void setStatus(String s, boolean problem) {
        status = s;
        statusIsProblem = problem;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (listening) stopListening(null);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (listening) stopListening(null);
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        if (self == this) self = null;
        super.onDestroy();
    }

    // ---- notification ----------------------------------------------------------------

    private Notification note(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Listen mode", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows while Murmur is listening to the room. Audio is never recorded.");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent open = PendingIntent.getActivity(this, 1,
                new Intent(this, ListenActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 2,
                new Intent(this, ListenService.class).setAction(ACTION_STOP), flags);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_mic)
                .setContentTitle("Murmur is listening")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setColor(0xFF22D3EE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(new Notification.Builder(this).setSmallIcon(R.drawable.ic_mic)
                        .setContentTitle("Murmur is listening").build())
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_LOW);
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private void updateNote(String latest) {
        if (!listening) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTE_ID, note(latest));
        } catch (RuntimeException ignored) {
            // the notification is a convenience
        }
    }
}
