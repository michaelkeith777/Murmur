package com.zelvari.murmur;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Listen mode's sound handling, in plain Java so it can be tested off the phone.
 *
 * <p>The microphone feeds 20 ms frames into {@link Segmenter}, which finds where people are
 * talking and cuts the speech into short pieces at natural pauses (or, when someone talks on
 * without a pause, at the quietest moment between words). Each piece goes to the AI in memory
 * as a WAV; nothing is ever written to storage.
 */
final class ListenAudio {
    private ListenAudio() {}

    static final int RATE = 16000;
    /** 20 ms of audio. */
    static final int FRAME = RATE / 50;

    /** Receives each finished piece of speech. */
    interface Sink {
        void onSegment(short[] pcm, boolean forced);
    }

    /** Finds speech in the room and cuts it into short pieces at pauses. */
    static final class Segmenter {
        /** Silence that ends a piece: short, so each sentence comes through fast. */
        static final int END_SILENCE_FRAMES = 35;      // 700 ms
        /** Speech kept from just before talking was noticed, so first syllables aren't lost. */
        static final int PRE_ROLL_FRAMES = 15;         // 300 ms
        /** Quiet kept at the end of a piece. */
        static final int TAIL_FRAMES = 10;             // 200 ms
        /** A piece needs at least this much speech, or it was a cough, a bump or a door. */
        static final int MIN_VOICED_FRAMES = 12;       // 240 ms
        /** Longest piece before it's cut anyway, so a long talker still comes through quickly. */
        static final int MAX_FRAMES = 300;             // 6 s
        /** When a piece is cut mid-talk, it's cut at the quietest moment in this last stretch. */
        static final int CUT_SEARCH_FRAMES = 75;       // 1.5 s
        /** Quietest loudness (RMS of 16-bit samples) that ever counts as someone talking. */
        static final double MIN_SPEECH_RMS = 320;

        private final Sink sink;
        private final ArrayList<short[]> pre = new ArrayList<>();
        private final ArrayList<short[]> cur = new ArrayList<>();
        private final ArrayList<Double> curRms = new ArrayList<>();
        private boolean inSpeech;
        private int startRun, silenceRun, voiced;
        private double floor = -1;
        private volatile double level;

        Segmenter(Sink sink) {
            this.sink = sink;
        }

        /** How loud the room is right now, 0 to 1, for the animation. */
        double level() {
            return level;
        }

        /** Whether someone is talking right now. */
        boolean talking() {
            return inSpeech;
        }

        /** Drops whatever was being collected (used while Murmur itself speaks aloud). */
        void reset() {
            pre.clear();
            cur.clear();
            curRms.clear();
            inSpeech = false;
            startRun = silenceRun = voiced = 0;
            level = 0;
        }

        /** The loudness that counts as speech now: well above the room's own hum. */
        double threshold() {
            return Math.max(MIN_SPEECH_RMS, floor < 0 ? MIN_SPEECH_RMS : floor * 2.6);
        }

        /** Feeds samples of any length; they're split into 20 ms frames. */
        private short[] partial = new short[FRAME];
        private int partialLen;

        void feed(short[] buf, int len) {
            int i = 0;
            while (i < len) {
                int n = Math.min(FRAME - partialLen, len - i);
                System.arraycopy(buf, i, partial, partialLen, n);
                partialLen += n;
                i += n;
                if (partialLen == FRAME) {
                    frame(partial);
                    partial = new short[FRAME];
                    partialLen = 0;
                }
            }
        }

        /** Ends whatever is being said now (when listening stops). */
        void flush() {
            if (inSpeech && voiced >= MIN_VOICED_FRAMES) emit(cur.size(), false);
            reset();
        }

        private void frame(short[] f) {
            double rms = rms(f);
            level = Math.min(1.0, rms / 4000.0);
            // The room's own hum: falls fast to quiet moments, rises slowly so talking doesn't raise it.
            if (floor < 0) floor = Math.max(60, rms);
            else if (!inSpeech || rms < floor) {
                floor = rms < floor ? floor * 0.85 + rms * 0.15 : floor * 0.995 + rms * 0.005;
            }
            boolean loud = rms > threshold();

            if (!inSpeech) {
                pre.add(f);
                if (pre.size() > PRE_ROLL_FRAMES) pre.remove(0);
                startRun = loud ? startRun + 1 : 0;
                if (startRun >= 3) {
                    inSpeech = true;
                    for (short[] p : pre) {
                        cur.add(p);
                        curRms.add(rms(p));
                    }
                    pre.clear();
                    voiced = startRun;
                    silenceRun = 0;
                }
                return;
            }

            cur.add(f);
            curRms.add(rms);
            if (loud) {
                voiced++;
                silenceRun = 0;
            } else {
                silenceRun++;
            }

            if (silenceRun >= END_SILENCE_FRAMES) {
                int keep = cur.size() - silenceRun + TAIL_FRAMES;
                if (voiced >= MIN_VOICED_FRAMES) emit(keep, false);
                reset();
                return;
            }
            if (cur.size() >= MAX_FRAMES) {
                // Still talking: cut between words, at the quietest moment of the last stretch.
                int from = cur.size() - CUT_SEARCH_FRAMES, best = cur.size() - 1;
                double low = Double.MAX_VALUE;
                for (int k = from; k < cur.size(); k++) {
                    // Average over three frames so a single click doesn't look like a gap.
                    double v = curRms.get(k);
                    if (k > 0) v += curRms.get(k - 1);
                    if (k + 1 < cur.size()) v += curRms.get(k + 1);
                    if (v < low) {
                        low = v;
                        best = k;
                    }
                }
                ArrayList<short[]> rest = new ArrayList<>(cur.subList(best + 1, cur.size()));
                ArrayList<Double> restRms = new ArrayList<>(curRms.subList(best + 1, curRms.size()));
                emit(best + 1, true);
                cur.clear();
                curRms.clear();
                cur.addAll(rest);
                curRms.addAll(restRms);
                voiced = 0;
                for (double v : restRms) if (v > threshold()) voiced++;
                silenceRun = 0;
            }
        }

        private void emit(int frames, boolean forced) {
            frames = Math.max(0, Math.min(frames, cur.size()));
            short[] out = new short[frames * FRAME];
            for (int k = 0; k < frames; k++) System.arraycopy(cur.get(k), 0, out, k * FRAME, FRAME);
            if (out.length > 0) sink.onSegment(out, forced);
        }
    }

    static double rms(short[] f) {
        double sum = 0;
        for (short s : f) sum += (double) s * s;
        return Math.sqrt(sum / Math.max(1, f.length));
    }

    /** Joins queued pieces with a short gap, up to {@code maxSamples}. Returns how many were used. */
    static int merge(List<short[]> pieces, int maxSamples, short[][] out) {
        int gap = RATE / 5; // 200 ms
        int total = 0, used = 0;
        for (short[] p : pieces) {
            int add = p.length + (used > 0 ? gap : 0);
            if (used > 0 && total + add > maxSamples) break;
            total += add;
            used++;
        }
        short[] joined = new short[total];
        int at = 0;
        for (int k = 0; k < used; k++) {
            if (k > 0) at += gap;
            short[] p = pieces.get(k);
            System.arraycopy(p, 0, joined, at, p.length);
            at += p.length;
        }
        out[0] = joined;
        return used;
    }

    /** Raises quiet, far-away speech to a clear level (at most 6x), without clipping. */
    static short[] normalize(short[] pcm) {
        int peak = 1;
        for (short s : pcm) peak = Math.max(peak, Math.abs((int) s));
        double gain = Math.min(6.0, 0.9 * 32767 / peak);
        if (gain <= 1.05) return pcm;
        short[] out = new short[pcm.length];
        for (int i = 0; i < pcm.length; i++) {
            int v = (int) Math.round(pcm[i] * gain);
            out[i] = (short) Math.max(-32768, Math.min(32767, v));
        }
        return out;
    }

    /** A 16 kHz mono 16-bit WAV, built in memory. */
    static byte[] wav(short[] pcm) {
        int data = pcm.length * 2;
        byte[] b = new byte[44 + data];
        put(b, 0, "RIFF");
        le32(b, 4, 36 + data);
        put(b, 8, "WAVE");
        put(b, 12, "fmt ");
        le32(b, 16, 16);
        le16(b, 20, 1);
        le16(b, 22, 1);
        le32(b, 24, RATE);
        le32(b, 28, RATE * 2);
        le16(b, 32, 2);
        le16(b, 34, 16);
        put(b, 36, "data");
        le32(b, 40, data);
        for (int i = 0; i < pcm.length; i++) {
            b[44 + 2 * i] = (byte) (pcm[i] & 0xFF);
            b[45 + 2 * i] = (byte) ((pcm[i] >> 8) & 0xFF);
        }
        return b;
    }

    private static void put(byte[] b, int at, String s) {
        for (int i = 0; i < 4; i++) b[at + i] = (byte) s.charAt(i);
    }

    private static void le32(byte[] b, int at, int v) {
        b[at] = (byte) v;
        b[at + 1] = (byte) (v >> 8);
        b[at + 2] = (byte) (v >> 16);
        b[at + 3] = (byte) (v >> 24);
    }

    private static void le16(byte[] b, int at, int v) {
        b[at] = (byte) v;
        b[at + 1] = (byte) (v >> 8);
    }

    // ---- what came back ----------------------------------------------------------

    /**
     * Lines speech-to-text is known to invent from noise or silence (credits and sign-offs from
     * the videos it learned on). A piece that is nothing but one of these is always dropped.
     */
    private static final String[] INVENTED = {
            "thanks for watching", "thank you for watching", "please subscribe", "subscribe",
            "like and subscribe", "thank you for watching and please subscribe",
            "gracias por ver", "gracias por ver el video", "suscríbete", "suscribete",
            "subtítulos realizados por la comunidad de amara.org", "subtitulos por la comunidad de amara.org",
            "sous-titres réalisés para la communauté d'amara.org", "sous-titrage st' 501",
            "untertitel der amara.org-community", "untertitel im auftrag des zdf",
            "продолжение следует", "спасибо за просмотр", "ご視聴ありがとうございました", "字幕",
            "請不吝點贊 訂閱 轉發 打賞支持明鏡與點點欄目", "obrigado por assistir",
            "mbc 뉴스", "시청해주셔서 감사합니다", "amara.org",
    };

    /**
     * Short words it also invents from noise, but that people really say. These are dropped only
     * when speech-to-text itself wasn't sure it heard speech.
     */
    private static final String[] SHAKY = {
            "thank you", "thank you very much", "thanks", "you", "bye", "bye bye", "okay", "ok",
            "gracias", "muchas gracias", "merci", "danke", "grazie", "obrigado", "obrigada", "спасибо",
            "hmm", "mm", "uh", "um", "ah", "oh",
    };

    private static String plain(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}¡¿。、！？…]+", " ").trim();
    }

    private static boolean oneOf(String text, String[] list) {
        String t = plain(text);
        for (String s : list) if (t.equals(plain(s))) return true;
        return false;
    }

    /** True when a whole piece is one of the lines speech-to-text invents from noise. */
    static boolean invented(String text) {
        return plain(text).isEmpty() || oneOf(text, INVENTED);
    }

    /**
     * Whether one piece of what speech-to-text returned is real speech. Pieces it was unsure held
     * any speech at all, or that repeat themselves over and over, are noise it made words from.
     */
    static boolean keepPiece(String text, double noSpeech, double avgLogprob, double compression) {
        if (text == null || text.trim().isEmpty()) return false;
        if (noSpeech > 0.6 && avgLogprob < -0.7) return false;
        if (noSpeech > 0.85) return false;
        if (compression > 2.4) return false;
        if (avgLogprob < -1.2) return false;
        if (invented(text)) return false;
        return !(oneOf(text, SHAKY) && (noSpeech > 0.25 || avgLogprob < -0.45));
    }

    /** Turns what speech-to-text calls a language ("spanish", "es", "Spanish") into Murmur's name. */
    static String languageName(String reported, String[][] languages) {
        if (reported == null) return "";
        String r = reported.trim();
        if (r.isEmpty()) return "";
        for (String[] l : languages) {
            if (l[1].equalsIgnoreCase(r) || l[0].equalsIgnoreCase(r)) return l[0];
            if (l[0].toLowerCase(Locale.ROOT).startsWith(r.toLowerCase(Locale.ROOT) + " ")) return l[0];
        }
        if (r.equalsIgnoreCase("tagalog") || r.equalsIgnoreCase("filipino")) return "Tagalog";
        if (r.equalsIgnoreCase("haitian creole") || r.equalsIgnoreCase("haitian")) return "Haitian Creole";
        if (r.equalsIgnoreCase("zh") || r.equalsIgnoreCase("mandarin")) return "Chinese (Simplified)";
        if (r.length() <= 3) return r.toUpperCase(Locale.ROOT);
        return Character.toUpperCase(r.charAt(0)) + r.substring(1).toLowerCase(Locale.ROOT);
    }

    /** Short tag shown next to each caption ("ES"). */
    static String languageTag(String name, String[][] languages) {
        for (String[] l : languages) if (l[0].equals(name)) return l[1];
        if (name == null || name.isEmpty()) return "??";
        return name.length() <= 3 ? name.toUpperCase(Locale.ROOT)
                : name.substring(0, 2).toUpperCase(Locale.ROOT);
    }

    /** The end of what was said last, given to speech-to-text so names and context carry over. */
    static String promptFrom(String previous) {
        if (previous == null) return "";
        String p = previous.trim();
        if (p.length() <= 200) return p;
        int cut = p.indexOf(' ', p.length() - 200);
        return p.substring(cut < 0 ? p.length() - 200 : cut + 1);
    }

    // ---- who's talking ---------------------------------------------------------------

    /**
     * A rough voiceprint of one piece of speech: its typical pitch (Hz, 0 when none was found)
     * and how bright the voice is (zero-crossing rate). Enough to tell most voices apart in a
     * small group; it is a best guess, not identification, and nothing is kept after listening.
     */
    static final class Voice {
        final double pitch, bright;

        Voice(double pitch, double bright) {
            this.pitch = pitch;
            this.bright = bright;
        }
    }

    static Voice voiceOf(short[] pcm) {
        int win = RATE / 25; // 40 ms
        int minLag = RATE / 400, maxLag = RATE / 70;
        ArrayList<Double> pitches = new ArrayList<>(), zcrs = new ArrayList<>();
        double loudest = 0;
        for (int at = 0; at + win + maxLag <= pcm.length; at += win) loudest = Math.max(loudest, rms(pcm, at, win));
        if (loudest < 1) return new Voice(0, 0);
        for (int at = 0; at + win + maxLag <= pcm.length; at += win) {
            double r = rms(pcm, at, win);
            if (r < loudest * 0.35) continue; // only the voiced, louder parts
            int z = 0;
            for (int k = at + 1; k < at + win; k++) if ((pcm[k] >= 0) != (pcm[k - 1] >= 0)) z++;
            zcrs.add(z / (double) win);
            double e0 = 0;
            for (int k = at; k < at + win; k++) e0 += (double) pcm[k] * pcm[k];
            double best = 0;
            int bestLag = 0;
            for (int lag = minLag; lag <= maxLag; lag++) {
                double c = 0, e1 = 0;
                for (int k = at; k < at + win; k++) {
                    c += (double) pcm[k] * pcm[k + lag];
                    e1 += (double) pcm[k + lag] * pcm[k + lag];
                }
                double n = c / Math.sqrt(e0 * e1 + 1e-9);
                if (n > best) {
                    best = n;
                    bestLag = lag;
                }
            }
            // Prefer the shortest lag that is nearly as good, so a voice isn't read an octave low.
            if (best > 0.55) {
                for (int div = 4; div >= 2; div--) {
                    int l = bestLag / div;
                    if (l < minLag) continue;
                    double c = 0, e1 = 0;
                    for (int k = at; k < at + win; k++) {
                        c += (double) pcm[k] * pcm[k + l];
                        e1 += (double) pcm[k + l] * pcm[k + l];
                    }
                    if (c / Math.sqrt(e0 * e1 + 1e-9) > best * 0.92) {
                        bestLag = l;
                        break;
                    }
                }
                pitches.add(RATE / (double) bestLag);
            }
        }
        return new Voice(median(pitches), median(zcrs));
    }

    private static double rms(short[] pcm, int at, int n) {
        double sum = 0;
        for (int k = at; k < at + n; k++) sum += (double) pcm[k] * pcm[k];
        return Math.sqrt(sum / n);
    }

    private static double median(List<Double> v) {
        if (v.size() < 3) return 0;
        ArrayList<Double> s = new ArrayList<>(v);
        java.util.Collections.sort(s);
        return s.get(s.size() / 2);
    }

    /** Groups pieces of speech by voice, so each person gets a colour. */
    static final class Speakers {
        static final int MAX = 6;
        private final ArrayList<double[]> centers = new ArrayList<>(); // {log pitch, bright, count}

        /** The speaker number (0 to 5) for this voice, or -1 when it can't tell. */
        synchronized int assign(Voice v) {
            if (v.pitch <= 0) return -1;
            double lp = Math.log(v.pitch);
            int best = -1;
            double bestD = Double.MAX_VALUE;
            for (int i = 0; i < centers.size(); i++) {
                double[] c = centers.get(i);
                double d = Math.abs(lp - c[0]) / 0.16 + Math.abs(v.bright - c[1]) / 0.06;
                if (d < bestD) {
                    bestD = d;
                    best = i;
                }
            }
            if (best >= 0 && (bestD < 1.0 || centers.size() >= MAX)) {
                double[] c = centers.get(best);
                double w = Math.min(c[2], 8);
                c[0] = (c[0] * w + lp) / (w + 1);
                c[1] = (c[1] * w + v.bright) / (w + 1);
                c[2]++;
                return best;
            }
            centers.add(new double[]{lp, v.bright, 1});
            return centers.size() - 1;
        }

        synchronized void clear() {
            centers.clear();
        }
    }

    // ---- name alerts -------------------------------------------------------------------

    /** The alert words in a setting like "Michael, Mike, boss". */
    static List<String> alertWords(String setting) {
        ArrayList<String> out = new ArrayList<>();
        if (setting == null) return out;
        for (String w : setting.split("[,;\\n]")) {
            String t = w.trim();
            if (t.length() >= 2) out.add(t);
        }
        return out;
    }

    private static String fold(String s) {
        String n = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return n.toLowerCase(Locale.ROOT);
    }

    /** The first alert word said in {@code text} (as a whole word, any case or accent), or null. */
    static String alertIn(String text, List<String> words) {
        if (text == null || text.isEmpty()) return null;
        String t = fold(text);
        for (String w : words) {
            String f = fold(w);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?<![\\p{L}\\p{N}])" + java.util.regex.Pattern.quote(f) + "(?![\\p{L}\\p{N}])").matcher(t);
            if (m.find()) return w;
        }
        return null;
    }

    // ---- talk back ---------------------------------------------------------------------

    /**
     * Collects what he says after tapping Talk back: one turn, ended by a 1.2 s pause once he has
     * spoken, by tapping Done, or at 20 s. Kept separate from the room's {@link Segmenter} so a
     * thinking pause mid-sentence doesn't cut him off.
     */
    static final class Utterance {
        static final int END_SILENCE_FRAMES = 60;   // 1.2 s
        static final int MAX_FRAMES = 1000;         // 20 s
        /** Gives up when he says nothing at all for this long. */
        static final int NOTHING_FRAMES = 400;      // 8 s
        static final int MIN_VOICED_FRAMES = 10;    // 200 ms

        private final ArrayList<short[]> frames = new ArrayList<>();
        private short[] partial = new short[FRAME];
        private int partialLen, voiced, silence, lastLoud = -1;
        private double floor = -1;
        private boolean done;
        private volatile double level;

        /** Feeds samples; returns true once the turn is over. */
        boolean feed(short[] buf, int len) {
            int i = 0;
            while (i < len && !done) {
                int n = Math.min(FRAME - partialLen, len - i);
                System.arraycopy(buf, i, partial, partialLen, n);
                partialLen += n;
                i += n;
                if (partialLen == FRAME) {
                    frame(partial);
                    partial = new short[FRAME];
                    partialLen = 0;
                }
            }
            return done;
        }

        private void frame(short[] f) {
            double r = rms(f);
            level = Math.min(1.0, r / 4000.0);
            if (floor < 0 || r < floor) floor = Math.max(40, r);
            boolean loud = r > Math.max(Segmenter.MIN_SPEECH_RMS, floor * 2.6);
            frames.add(f);
            if (loud) {
                voiced++;
                silence = 0;
                lastLoud = frames.size() - 1;
            } else {
                silence++;
            }
            if (voiced >= MIN_VOICED_FRAMES && silence >= END_SILENCE_FRAMES) done = true;
            if (frames.size() >= MAX_FRAMES) done = true;
            if (voiced < 3 && frames.size() >= NOTHING_FRAMES) done = true;
        }

        void finish() {
            done = true;
        }

        boolean done() {
            return done;
        }

        double level() {
            return level;
        }

        /** Whether he said anything worth sending. */
        boolean heardSpeech() {
            return voiced >= MIN_VOICED_FRAMES;
        }

        /** What he said, trimmed to just before he started and just after he stopped. */
        short[] pcm() {
            if (!heardSpeech() || lastLoud < 0) return new short[0];
            int first = 0;
            int end = Math.min(frames.size(), lastLoud + 1 + Segmenter.TAIL_FRAMES);
            int n = (end - first) * FRAME;
            short[] out = new short[n];
            for (int k = first; k < end; k++) System.arraycopy(frames.get(k), 0, out, (k - first) * FRAME, FRAME);
            return out;
        }
    }

    /**
     * The language to answer the room in: the one he picked, else the newest one heard that isn't
     * his own, else {@code fallback}.
     */
    static String theirLanguage(String picked, List<String> heardNewestFirst, String mine, String fallback) {
        if (picked != null && !picked.isEmpty() && !picked.equalsIgnoreCase(mine)) return picked;
        if (heardNewestFirst != null) {
            for (String l : heardNewestFirst) {
                if (l != null && !l.isEmpty() && !l.equalsIgnoreCase(mine)) return l;
            }
        }
        return fallback;
    }

    /** Short label for a voice: "Voice A", "Voice B"… */
    static String voiceLabel(int speaker) {
        return speaker < 0 ? "" : "Voice " + (char) ('A' + speaker);
    }
}
