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
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

        Caption(int id) {
            this.id = id;
        }
    }

    /** The screen, while it's open. */
    interface Watcher {
        void onListenChanged();
    }

    static final ArrayList<Caption> CAPTIONS = new ArrayList<>();
    /**
     * Every line since he last tapped Clear, for Recap. The screen keeps only the newest 400;
     * this keeps the whole conversation (text only, in memory, never audio), so he can leave the
     * phone listening for hours and still get a recap of all of it. Guarded by CAPTIONS' lock.
     */
    static final ArrayList<Caption> SESSION = new ArrayList<>();
    private static final int SESSION_MAX = 20000;
    static volatile boolean listening;
    static volatile String status = "";
    /** True while the problem in {@link #status} needs him (key rejected, mic busy). */
    static volatile boolean statusIsProblem;
    private static Watcher watcher;
    private static volatile ListenService self;
    private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

    static void watch(Watcher w) {
        watcher = w;
    }

    /** How loud the room is now (0 to 1), and whether someone is talking, for the animation. */
    static double level() {
        ListenService s = self;
        return s == null || s.segmenter == null || !listening ? 0 : s.segmenter.level();
    }

    static boolean hearingSomeone() {
        ListenService s = self;
        return s != null && s.segmenter != null && listening && s.segmenter.talking();
    }

    /** Pieces of speech sent or waiting that haven't come back yet. */
    static int working() {
        ListenService s = self;
        return s == null ? 0 : s.inFlight.get();
    }

    static void clearCaptions() {
        synchronized (CAPTIONS) {
            CAPTIONS.clear();
            SESSION.clear();
        }
        notifyWatcher();
    }

    /** Captions change only on the main thread, under the list's lock, since workers read them. */
    private static void addCaption(Caption c) {
        synchronized (CAPTIONS) {
            CAPTIONS.add(c);
            while (CAPTIONS.size() > 400) CAPTIONS.remove(0);
            SESSION.add(c);
            if (SESSION.size() > SESSION_MAX) SESSION.subList(0, SESSION.size() - SESSION_MAX).clear();
        }
    }

    private static void removeCaption(Caption c) {
        synchronized (CAPTIONS) {
            CAPTIONS.remove(c);
            SESSION.remove(c);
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
    private final ArrayDeque<short[]> queue = new ArrayDeque<>();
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
        key = Prefs.get(this, Prefs.API_KEY, "");
        if (key.isEmpty()) {
            stopListening("Add your API key in Murmur's settings first");
            return;
        }
        String b = Prefs.get(this, Prefs.BASE_URL, Prefs.DEF_BASE_URL);
        base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        stt = Prefs.get(this, Prefs.STT_MODEL, Prefs.DEF_STT_MODEL);
        llm = Prefs.get(this, Prefs.LLM_MODEL, Prefs.DEF_LLM_MODEL);
        from = Prefs.get(this, Prefs.LISTEN_FROM, "");
        to = Translate.mine(this);

        int min = AudioRecord.getMinBufferSize(ListenAudio.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int size = Math.max(min, ListenAudio.RATE); // half a second of room
        recorder = makeRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, size);
        if (recorder == null) recorder = makeRecorder(MediaRecorder.AudioSource.MIC, size);
        if (recorder == null) {
            stopListening("Couldn't open the microphone. Another app may be using it");
            return;
        }
        useBuiltInMic(recorder);
        try {
            recorder.startRecording();
        } catch (RuntimeException e) {
            releaseRecorder();
            stopListening("Couldn't open the microphone. Another app may be using it");
            return;
        }
        if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            releaseRecorder();
            stopListening("The microphone is busy. Close any call or recorder and try again");
            return;
        }

        hearer = Executors.newSingleThreadExecutor();
        translator = Executors.newSingleThreadExecutor();
        segmenter = new ListenAudio.Segmenter(this::onSegment);
        failuresInARow = 0;
        lastSpeechAt = SystemClock.elapsedRealtime();
        listening = true;
        capturing = true;
        setStatus("Listening", false);
        startTts();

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
                if (n < 0) {
                    ui.post(() -> stopListening("The microphone stopped. Tap Start to listen again"));
                    return;
                }
                ListenAudio.Segmenter s = segmenter;
                if (s == null) continue;
                // Murmur reading aloud through the phone's speaker would hear itself; skip that.
                if (speaking.get() > 0 && !headphones()) {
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
        notifyWatcher();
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
            queue.add(pcm);
            // While the connection is down, keep only the newest stretch waiting.
            int total = 0;
            for (short[] p : queue) total += p.length;
            while (total > MAX_BACKLOG && queue.size() > 1) {
                total -= queue.removeFirst().length;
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
            List<short[]> batch = new ArrayList<>();
            int pieces;
            synchronized (lock) {
                if (queue.isEmpty()) {
                    hearerBusy = false;
                    return;
                }
                batch.addAll(queue);
            }
            short[][] joined = new short[1][];
            pieces = ListenAudio.merge(batch, MAX_MERGE, joined);
            synchronized (lock) {
                for (int k = 0; k < pieces; k++) queue.removeFirst();
            }
            hearOne(joined[0], pieces);
        }
    }

    private void hearOne(short[] pcm, int pieces) {
        final Caption cap = new Caption(NEXT_ID.getAndIncrement());
        cap.seconds = pcm.length / (double) ListenAudio.RATE;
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
        ExecutorService t = translator;
        Runnable job = () -> translate(cap, said, language, earlier);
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
        ui.post(() -> {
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
            }
            notifyWatcher();
        });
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
                out = cap.language.equalsIgnoreCase(to) ? cap.original
                        : AiClient.listen(base, key, llm, cap.original, cap.language, to, "");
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
                if (!c.original.isEmpty()) {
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
                @Override public void onDone(String id) { done(); }
                @Override public void onError(String id) { done(); }
                @Override public void onStop(String id, boolean interrupted) { done(); }
                private void done() {
                    if (speaking.decrementAndGet() < 0) speaking.set(0);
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
        if (s != null && was) s.flush();
        segmenter = null;
        releaseRecorder();
        if (hearer != null) hearer.shutdown();
        if (translator != null) translator.shutdown();
        hearer = null;
        translator = null;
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
