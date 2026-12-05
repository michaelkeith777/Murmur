// Off-phone checks for Listen mode. Run: javac against an android-all jar plus the app and shared sources, then java com.zelvari.murmur.ListenTest
package com.zelvari.murmur;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.sound.sampled.*;

public class ListenTest {
    static int pass, fail;
    static void check(String name, boolean ok) { if (ok) pass++; else { fail++; System.out.println("FAIL " + name); } }

    static Random rnd = new Random(7);
    /** Room hum plus speech: syllables (~5/s) of voiced sound. */
    static void noise(List<Short> out, double sec, double rms) {
        int n = (int) (sec * 16000);
        for (int i = 0; i < n; i++) out.add((short) Math.max(-32768, Math.min(32767, rnd.nextGaussian() * rms)));
    }
    static void speech(List<Short> out, double sec, double rms, double hum) {
        int n = (int) (sec * 16000);
        for (int i = 0; i < n; i++) {
            double t = i / 16000.0;
            double env = 0.55 + 0.45 * Math.sin(2 * Math.PI * 4.5 * t); // syllables
            double v = Math.sin(2 * Math.PI * 180 * t) + 0.5 * Math.sin(2 * Math.PI * 360 * t) + 0.3 * rnd.nextGaussian();
            out.add((short) Math.max(-32768, Math.min(32767, v * env * rms * 1.25 + rnd.nextGaussian() * hum)));
        }
    }
    static List<short[]> run(List<Short> audio, List<Boolean> forced) {
        List<short[]> segs = new ArrayList<>();
        ListenAudio.Segmenter s = new ListenAudio.Segmenter((pcm, f) -> { segs.add(pcm); forced.add(f); });
        short[] buf = new short[1600];
        int k = 0;
        for (short v : audio) { buf[k++] = v; if (k == buf.length) { s.feed(buf, k); k = 0; } }
        if (k > 0) s.feed(buf, k);
        s.flush();
        return segs;
    }
    static double sec(short[] s) { return s.length / 16000.0; }
    /** A voice at pitch f0: harmonics that fall off, a little wobble, syllable rhythm. */
    static short[] voice(double secs, double f0, double rms) {
        int n = (int) (secs * 16000);
        short[] out = new short[n];
        double ph = 0;
        for (int i = 0; i < n; i++) {
            double t = i / 16000.0;
            double f = f0 * (1 + 0.02 * Math.sin(2 * Math.PI * 3 * t));
            ph += 2 * Math.PI * f / 16000.0;
            double v = 0;
            for (int h = 1; h <= 8; h++) v += Math.sin(h * ph) / h;
            double env = 0.5 + 0.5 * Math.abs(Math.sin(2 * Math.PI * 2.2 * t));
            out[i] = (short) Math.max(-32768, Math.min(32767, v * env * rms + rnd.nextGaussian() * 80));
        }
        return out;
    }
    static short[] hum(double secs) {
        short[] out = new short[(int) (secs * 16000)];
        for (int i = 0; i < out.length; i++) out[i] = (short) (rnd.nextGaussian() * 60);
        return out;
    }
    /** Feeds audio to a talk-back turn until it ends; returns the samples fed. */
    static int feedUtterance(ListenAudio.Utterance u, List<Short> audio) {
        short[] buf = new short[1600];
        int k = 0, fed = 0;
        for (short v : audio) {
            buf[k++] = v;
            if (k == buf.length) { fed += k; if (u.feed(buf, k)) return fed; k = 0; }
        }
        if (k > 0) { fed += k; u.feed(buf, k); }
        return fed;
    }

    public static void main(String[] a) throws Exception {
        // 1. Ordinary room: two sentences with a pause, then a long talker, then quiet.
        List<Short> au = new ArrayList<>();
        noise(au, 2, 150); speech(au, 1.6, 2500, 150); noise(au, 1.0, 150); speech(au, 2.8, 2500, 150);
        noise(au, 1.5, 150); speech(au, 14, 2500, 150); noise(au, 3, 150);
        List<Boolean> f = new ArrayList<>();
        List<short[]> segs = run(au, f);
        System.out.println("room: " + segs.size() + " pieces " + lens(segs) + " forced " + f);
        check("first sentence alone", segs.size() >= 4 && Math.abs(sec(segs.get(0)) - (1.6 + 0.3 + 0.2)) < 0.25);
        check("second sentence alone", Math.abs(sec(segs.get(1)) - (2.8 + 0.3 + 0.2)) < 0.25);
        check("long talk cut into <=6s pieces", segs.stream().allMatch(s -> sec(s) <= 6.01));
        double total = 0; for (int i = 2; i < segs.size(); i++) total += sec(segs.get(i));
        check("long talk fully kept (no loss)", total > 14 && total < 14 + 0.9);
        check("cuts marked forced", f.contains(true) && !f.get(0) && !f.get(1));

        // 2. Pure hum, a cough, a door bang: nothing sent.
        au = new ArrayList<>(); f = new ArrayList<>();
        noise(au, 4, 200); speech(au, 0.15, 6000, 200); noise(au, 2, 200); speech(au, 0.08, 15000, 200); noise(au, 3, 200);
        segs = run(au, f);
        check("hum/cough/bang send nothing", segs.isEmpty());

        // 3. Noisy restaurant: hum 900, voices 3500.
        au = new ArrayList<>(); f = new ArrayList<>();
        noise(au, 3, 900); speech(au, 2.0, 3500, 900); noise(au, 1.2, 900); speech(au, 1.5, 3500, 900); noise(au, 2, 900);
        segs = run(au, f);
        System.out.println("restaurant: " + lens(segs));
        check("restaurant: two sentences", segs.size() == 2);

        // 4. Quiet, far-off speaker: hum 90, voice 600.
        au = new ArrayList<>(); f = new ArrayList<>();
        noise(au, 2, 90); speech(au, 2.0, 600, 90); noise(au, 2, 90);
        segs = run(au, f);
        System.out.println("far: " + lens(segs));
        check("far-off speech heard", segs.size() == 1 && sec(segs.get(0)) > 2.0);
        short[] norm = ListenAudio.normalize(segs.get(0));
        int pk = 0; for (short v : norm) pk = Math.max(pk, Math.abs((int) v));
        int pk0 = 0; for (short v : segs.get(0)) pk0 = Math.max(pk0, Math.abs((int) v));
        check("quiet speech raised, no clipping", pk > pk0 * 2 && pk <= 32767);
        check("loud speech left alone", ListenAudio.normalize(new short[]{30000, -30000}).length == 2
                && ListenAudio.normalize(new short[]{30000, -30000})[0] == 30000);

        // 5. Start latency: piece ends ~0.7s after speech ends.
        au = new ArrayList<>(); f = new ArrayList<>();
        noise(au, 1, 150); speech(au, 1.0, 2500, 150);
        int speechEnd = au.size();
        final int[] firedAt = {-1};
        final int[] fed = {0};
        ListenAudio.Segmenter s = new ListenAudio.Segmenter((pcm, ff) -> firedAt[0] = fed[0]);
        noise(au, 2, 150);
        short[] one = new short[320];
        for (int i = 0; i + 320 <= au.size(); i += 320) { for (int j = 0; j < 320; j++) one[j] = au.get(i + j); fed[0] = i + 320; s.feed(one, 320); }
        double lag = (firedAt[0] - speechEnd) / 16000.0;
        System.out.println("end-of-sentence detection lag: " + lag + " s");
        check("sentence sent within 0.8 s of its end", firedAt[0] > 0 && lag <= 0.8);

        // 6. WAV in memory is valid.
        byte[] wav = ListenAudio.wav(new short[16000]);
        AudioInputStream ais = AudioSystem.getAudioInputStream(new ByteArrayInputStream(wav));
        AudioFormat af = ais.getFormat();
        check("wav valid 16k mono 16-bit", af.getSampleRate() == 16000 && af.getChannels() == 1 && af.getSampleSizeInBits() == 16 && ais.getFrameLength() == 16000);

        // 7. Merge.
        short[][] out = new short[1][];
        int used = ListenAudio.merge(Arrays.asList(new short[16000], new short[16000], new short[16000 * 30]), 16000 * 20, out);
        check("merge stops at cap", used == 2 && out[0].length == 16000 * 2 + 3200);
        used = ListenAudio.merge(Arrays.asList(new short[16000 * 30]), 16000 * 20, out);
        check("merge always takes at least one", used == 1);

        // 8. Noise words.
        check("drop credits", !ListenAudio.keepPiece("Thanks for watching!", 0.1, -0.2, 1.2));
        check("drop amara", !ListenAudio.keepPiece("Subtítulos realizados por la comunidad de Amara.org", 0.1, -0.2, 1.2));
        check("keep confident gracias", ListenAudio.keepPiece("¡Gracias!", 0.05, -0.2, 1.0));
        check("drop shaky gracias", !ListenAudio.keepPiece("Gracias.", 0.4, -0.3, 1.0));
        check("drop no-speech", !ListenAudio.keepPiece("Hola cómo estás", 0.9, -0.3, 1.0));
        check("drop repetition loop", !ListenAudio.keepPiece("sí sí sí sí sí sí sí sí sí sí sí", 0.1, -0.3, 3.1));
        check("keep normal sentence", ListenAudio.keepPiece("¿Dónde está la estación de tren?", 0.02, -0.25, 1.1));

        // 9. Languages.
        String[][] L = Translate.LANGUAGES;
        check("spanish", ListenAudio.languageName("spanish", L).equals("Spanish"));
        check("es", ListenAudio.languageName("es", L).equals("Spanish"));
        check("chinese", ListenAudio.languageName("chinese", L).equals("Chinese (Simplified)"));
        check("tagalog", ListenAudio.languageName("tagalog", L).equals("Tagalog"));
        check("english", ListenAudio.languageName("English", L).equals("English"));
        check("unknown greek", ListenAudio.languageName("greek", L).equals("Greek"));
        check("tag", ListenAudio.languageTag("Spanish", L).equals("ES") && ListenAudio.languageTag("Greek", L).equals("GR"));
        check("prompt tail", ListenAudio.promptFrom("a ".repeat(300)).length() <= 200);

        // 10. Retry-after.
        check("retry header", AiClient.retryAfter("3", "") == 3);
        check("retry msg s", Math.abs(AiClient.retryAfter(null, "Please try again in 2.35s. Visit") - 2.35) < 1e-6);
        check("retry msg ms", Math.abs(AiClient.retryAfter(null, "try again in 450ms") - 0.5) < 1e-6);
        check("retry msg m", Math.abs(AiClient.retryAfter(null, "try again in 1m3.5s") - 63.5) < 1e-6);

        // 11. Against a stand-in AI server: the real request code, end to end.
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final List<String> got = new ArrayList<>();
        final int[] calls = {0};
        srv.createContext("/v1/audio/transcriptions", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            String head = new String(body, 0, Math.min(body.length, 2000), StandardCharsets.ISO_8859_1);
            got.add(head);
            calls[0]++;
            String resp; int code = 200;
            if (calls[0] == 1) { code = 429; ex.getResponseHeaders().add("retry-after", "1"); resp = "{\"error\":{\"message\":\"Rate limit reached. Please try again in 1s\"}}"; }
            else resp = "{\"text\":\" ¿Dónde está el baño? Thanks for watching!\",\"language\":\"spanish\",\"segments\":["
                    + "{\"text\":\" ¿Dónde está el baño?\",\"no_speech_prob\":0.01,\"avg_logprob\":-0.2,\"compression_ratio\":1.1},"
                    + "{\"text\":\" Thanks for watching!\",\"no_speech_prob\":0.7,\"avg_logprob\":-0.9,\"compression_ratio\":1.0}]}";
            byte[] r = resp.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, r.length); ex.getResponseBody().write(r); ex.close();
        });
        final String[] chatReq = {""};
        srv.createContext("/v1/chat/completions", ex -> {
            chatReq[0] = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String content = chatReq[0].contains("mmm") ? "<none>" : "Where is the bathroom?";
            String resp = "{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}]}";
            byte[] r = resp.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, r.length); ex.getResponseBody().write(r); ex.close();
        });
        srv.start();
        String base = "http://127.0.0.1:" + srv.getAddress().getPort() + "/v1";
        byte[] w = ListenAudio.wav(ListenAudio.normalize(segs.size() > 0 ? segs.get(0) : new short[8000]));
        boolean limited = false;
        try { AiClient.hear(base, "k", "whisper-large-v3", w, "", ""); } catch (AiClient.RateLimited e) { limited = e.waitSeconds == 1; }
        check("429 becomes RateLimited with wait", limited);
        AiClient.Heard h = AiClient.hear(base, "k", "whisper-large-v3", w, "es", "previous words");
        check("heard text keeps speech, drops invented", h.text.equals("¿Dónde está el baño?") && h.dropped == 1);
        check("heard language", ListenAudio.languageName(h.language, L).equals("Spanish"));
        String req = got.get(got.size() - 1);
        check("request asks verbose_json, language, prompt, wav", req.contains("verbose_json") && req.contains("name=\"language\"\r\n\r\nes")
                && req.contains("previous words") && req.contains("audio/wav") && req.contains("RIFF"));
        String en = AiClient.listen(base, "k", "openai/gpt-oss-120b", h.text, "Spanish", "English", "Hola.");
        check("translation", en.equals("Where is the bathroom?"));
        check("context sent as earlier, target named", chatReq[0].contains("<earlier>") && chatReq[0].contains("Target language: English") && chatReq[0].contains("reasoning_effort"));
        check("<none> becomes empty", AiClient.listen(base, "k", "m", "mmm", "", "English", "").isEmpty());
        // 2.4: explain, ask the room, recap go to the AI with the right pieces.
        AiClient.explain(base, "k", "m", "Me estás tomando el pelo", "You're pulling my hair", "Spanish", "Hola.", "English");
        check("explain sends line, translation, context, his language", chatReq[0].contains("tomando el pelo")
                && chatReq[0].contains("<translation>") && chatReq[0].contains("<earlier>") && chatReq[0].contains("explanation in English"));
        AiClient.ask(base, "k", "m", "[2:14] Voice A: We meet at 6", "What time?", "English");
        check("ask sends transcript and question", chatReq[0].contains("We meet at 6") && chatReq[0].contains("<question>What time?")
                && chatReq[0].contains("Answer only from the transcript"));
        AiClient.recap(base, "k", "m", "[2:14] You: Sounds good", "English");
        check("recap asks for summary and action items", chatReq[0].contains("Action items") && chatReq[0].contains("Sounds good"));
        srv.stop(0);

        // 12. Transcript text for Save.
        ListenService.Caption c1 = new ListenService.Caption(1); c1.state = ListenService.Caption.DONE; c1.original = "Hola"; c1.english = "Hi"; c1.language = "Spanish";
        ListenService.Caption c2 = new ListenService.Caption(2); c2.state = ListenService.Caption.MISSED;
        ListenService.Caption c3 = new ListenService.Caption(3); c3.state = ListenService.Caption.MISSED; c3.original = "Bonjour"; c3.language = "French";
        String tr = ListenActivity.transcript(Arrays.asList(c1, c2, c3), "English");
        check("transcript has both, skips empty miss", tr.contains("Hi\n   Said: Hola") && tr.contains("Bonjour   (not translated)") && tr.split("\\[").length == 3);

        // 13. Who's talking: voices at different pitches get their own colour, the same voice keeps it.
        double[] pitches = {110, 210, 300};
        ListenAudio.Speakers spk = new ListenAudio.Speakers();
        int[] ids = new int[3];
        for (int i = 0; i < 3; i++) {
            ListenAudio.Voice v = ListenAudio.voiceOf(voice(2.0, pitches[i], 2500));
            System.out.println("voice " + pitches[i] + " Hz read as " + Math.round(v.pitch) + " Hz");
            check("pitch " + pitches[i] + " read within 8%", Math.abs(v.pitch - pitches[i]) / pitches[i] < 0.08);
            ids[i] = spk.assign(v);
        }
        check("three voices, three speakers", ids[0] != ids[1] && ids[1] != ids[2] && ids[0] != ids[2]);
        check("same low voice again, same speaker", spk.assign(ListenAudio.voiceOf(voice(1.5, 114, 1800))) == ids[0]);
        check("same high voice again, same speaker", spk.assign(ListenAudio.voiceOf(voice(1.5, 292, 3000))) == ids[2]);
        check("hum alone, no speaker", spk.assign(ListenAudio.voiceOf(hum(1.0))) == -1);
        check("voice labels", ListenAudio.voiceLabel(0).equals("Voice A") && ListenAudio.voiceLabel(2).equals("Voice C") && ListenAudio.voiceLabel(-1).isEmpty());

        // 14. Name alerts: whole words, any case or accent, never inside another word.
        List<String> words = ListenAudio.alertWords("Michael, Mike;  José ,x");
        check("alert words parsed", words.equals(Arrays.asList("Michael", "Mike", "José")));
        check("name in a sentence", "Michael".equals(ListenAudio.alertIn("¿Dónde está michael?", words)));
        check("accent-free match", "José".equals(ListenAudio.alertIn("jose said hi", words)));
        check("not inside a word", ListenAudio.alertIn("Michaelson and mikes", words) == null);
        check("other script ok", ListenAudio.alertIn("マイク Mike!", words) != null);

        // 15. Talk back: his turn ends after a pause, not at a short breath; 20 s cap; silence gives nothing.
        ListenAudio.Utterance u = new ListenAudio.Utterance();
        List<Short> turn = new ArrayList<>();
        noise(turn, 0.4, 120); speech(turn, 1.5, 2500, 120); noise(turn, 0.5, 120); speech(turn, 1.0, 2500, 120); noise(turn, 3, 120);
        int fedTurn = feedUtterance(u, turn);
        double endAt = fedTurn / 16000.0;
        check("short breath doesn't end his turn", endAt > 3.4);
        check("turn ends about 1.2 s after he stops", endAt < 3.4 + 1.5);
        check("his words kept from the start", u.pcm().length / 16000.0 > 3.0);
        ListenAudio.Utterance quiet = new ListenAudio.Utterance();
        List<Short> nothing = new ArrayList<>(); noise(nothing, 10, 120);
        feedUtterance(quiet, nothing);
        check("nothing said: gives up, sends nothing", quiet.done() && !quiet.heardSpeech() && quiet.pcm().length == 0);
        ListenAudio.Utterance tapped = new ListenAudio.Utterance();
        List<Short> some = new ArrayList<>(); speech(some, 1.0, 2500, 100);
        feedUtterance(tapped, some); tapped.finish();
        check("Done tap ends the turn", tapped.done() && tapped.pcm().length > 8000);
        check("their language: picked first", ListenAudio.theirLanguage("French", Arrays.asList("Spanish"), "English", "Spanish").equals("French"));
        check("their language: last heard, not mine", ListenAudio.theirLanguage("", Arrays.asList("English", "Italian", "Spanish"), "English", "Spanish").equals("Italian"));
        check("their language: fallback", ListenAudio.theirLanguage("", Arrays.asList("English"), "English", "Spanish").equals("Spanish"));

        // 16. What Ask and Recap read: times, voices, his own lines, only finished ones.
        ListenService.voicesSeen = 2;
        ListenService.Caption v1 = new ListenService.Caption(10); v1.state = ListenService.Caption.DONE; v1.english = "We meet at 6"; v1.speaker = 0;
        ListenService.Caption v2 = new ListenService.Caption(11); v2.state = ListenService.Caption.DONE; v2.mine = true; v2.original = "Sounds good"; v2.english = "Me parece bien";
        ListenService.Caption v3 = new ListenService.Caption(12); v3.state = ListenService.Caption.TRANSLATING; v3.original = "y luego";
        String ai = ListenActivity.forAi(Arrays.asList(v1, v2, v3));
        check("AI transcript", ai.contains("Voice A: We meet at 6") && ai.contains("You: Sounds good") && !ai.contains("y luego"));
        String saved = ListenActivity.transcript(Arrays.asList(v1, v2), "English");
        check("saved transcript has voices and your lines", saved.contains("Voice A") && saved.contains("You (said in") && saved.contains("Me parece bien"));
        check("cover text sizes shrink with length", FaceOff.bigText(10) > FaceOff.bigText(100) && FaceOff.bigText(100) > FaceOff.bigText(400));

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
    static String lens(List<short[]> s) { StringBuilder b = new StringBuilder(); for (short[] x : s) b.append(String.format("%.2f ", sec(x))); return b.toString(); }
}
