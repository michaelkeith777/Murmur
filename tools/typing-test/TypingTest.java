package com.zelvari.murmur;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Off-phone checks for tap aiming (TapAim) and the careful typo fixer (Corrector.sureFix).
 *
 *   javac -d /tmp/tt shared/java/com/zelvari/murmur/{Dict,Corrector,TapAim}.java tools/typing-test/TypingTest.java
 *   java -cp /tmp/tt com.zelvari.murmur.TypingTest app/src/main/assets/words.txt
 */
public class TypingTest {
    static final String[] ROWS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    static final float[] OFF = {0f, 0.5f, 1.5f};
    static final float[] KX = new float[26], KY = new float[26];
    static {
        for (int r = 0; r < 3; r++) {
            for (int i = 0; i < ROWS[r].length(); i++) {
                int c = ROWS[r].charAt(i) - 'a';
                KX[c] = OFF[r] + i + 0.5f;
                KY[c] = r + 0.5f;
            }
        }
    }
    static int pass, fail;

    static void check(boolean ok, String what) {
        if (ok) pass++;
        else fail++;
        System.out.println((ok ? "PASS " : "FAIL ") + what);
    }

    /** Taps for a word from a finger that lands low and short of the edges, with jitter. */
    static float[][] fingerTaps(String w, Random r, float down, float inward) {
        float[][] t = new float[w.length()][];
        for (int j = 0; j < w.length(); j++) {
            int c = w.charAt(j) - 'a';
            float edge = (KX[c] - 5f) / 5f;
            t[j] = new float[]{KX[c] - inward * edge + (float) r.nextGaussian() * 0.24f,
                    KY[c] + down + (float) r.nextGaussian() * 0.2f};
        }
        return t;
    }

    /** The tap moved by what the model learned for the key under it, as KeyboardView does. */
    static float[] shifted(TouchModel m, int screen, float[] tap) {
        float[] o = m.offset(screen, (char) ('a' + geo(tap[0], tap[1])));
        float[] s = {tap[0] - o[0], tap[1] - o[1]};
        if (s[1] < 0 || s[1] >= 3) return tap;
        return s;
    }

    /** The key a tap lands on, as the keyboard's rows lay them out. */
    static int geo(float x, float y) {
        int r = Math.max(0, Math.min(2, (int) Math.floor(y)));
        int i = Math.max(0, Math.min(ROWS[r].length() - 1, (int) Math.floor(x - OFF[r])));
        return ROWS[r].charAt(i) - 'a';
    }

    public static void main(String[] args) throws Exception {
        String path = args.length > 0 ? args[0] : "app/src/main/assets/words.txt";
        Dict d = Dict.load(new FileInputStream(path));
        List<String> all = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("#")) continue;
                String w = line.split("\t")[0].replace("!", "");
                if (w.matches("[a-z]+")) all.add(w);
            }
        }

        // 1. Obvious typos are fixed on space.
        String[][] fixes = {{"teh", "the"}, {"thw", "the"}, {"tge", "the"}, {"fhe", "the"}, {"yhe", "the"},
                {"rhe", "the"}, {"becuase", "because"}, {"recieve", "receive"}, {"definately", "definitely"},
                {"tommorow", "tomorrow"}, {"wierd", "weird"}, {"thier", "their"}, {"untill", "until"},
                {"jsut", "just"}, {"waht", "what"}, {"dont", "don't"}, {"taht", "that"}, {"adn", "and"},
                {"snd", "and"}, {"knwo", "know"}, {"yuo", "you"}, {"ypu", "you"}, {"hwo", "how"},
                {"gpod", "good"}, {"wprk", "work"}, {"agian", "again"}, {"freind", "friend"}, {"goign", "going"},
                {"realy", "really"}, {"comming", "coming"}, {"Teh", "The"}, {"ckme", "come"}, {"yhey", "they"},
                {"qith", "with"}, {"ghink", "think"}, {"noney", "money"},
                // Typed by Michael in Gmail search, Dec 7.
                {"isnt", "isn't"}, {"gling", "going"}, {"woek", "work"}, {"thks", "this"}, {"ismt", "isn't"},
                // Typos that happen to spell a rare word are still typos (Dec 7).
                {"hou", "you"}, {"thr", "the"}, {"dor", "for"}, {"sith", "with"}, {"xan", "can"}, {"fet", "get"},
                {"bim", "him"}, {"tou", "you"}, {"aol", "all"}, {"tht", "that"}, {"abot", "about"}, {"lke", "like"},
                {"thhe", "the"}, {"jello", "hello"}, {"toady", "today"}, {"wafer", "water"}};
        int fixed = 0;
        for (String[] f : fixes) {
            Corrector.Result r = Corrector.suggest(d, f[0], 3, null);
            if (f[1].equals(r.sure)) fixed++;
            else System.out.println("  not fixed: " + f[0] + " -> " + r.sure);
        }
        check(fixed == fixes.length, "obvious typos fixed: " + fixed + "/" + fixes.length);

        // 2. Words the user means are left alone: names, slang, short words, real words.
        // His own words (vocabulary, kept words) are in the list, so they're never touched.
        d.setUserWords(java.util.Arrays.asList("Groq", "Zelvari"));
        String[] leave = {"Zelvari", "groq", "lol", "u", "ur", "im", "fo", "ot", "gonna", "realise", "tho",
                "chanted", "stooped", "eyed", "hops", "threes", "dripped", "plated", "thongs", "looms", "vetting",
                "lmao", "bruh", "tbh", "ngl", "fr", "idk", "smh", "Hostinger", "TikTok", "FedEx"};
        int left = 0;
        for (String w : leave) {
            Corrector.Result r = Corrector.suggest(d, w, 3, null);
            if (r.sure == null) left++;
            else System.out.println("  changed: " + w + " -> " + r.sure);
        }
        check(left == leave.length, "words he means left alone: " + left + "/" + leave.length);

        // 3. No common word is ever changed (every 4th word, for time). A rare word that is one slip
        // from a far commoner one ("jello", "fet") may be read as that slip, but only rarely.
        int changed = 0, seen = 0, rareChanged = 0, rareSeen = 0;
        for (int i = 0; i < all.size(); i += 4) {
            String w = all.get(i);
            Dict.Entry e = d.lookup(w);
            boolean common = e != null && e.freq >= 300;
            if (common) seen++; else rareSeen++;
            Corrector.Result r = Corrector.suggest(d, w, 3, null);
            if (r.sure != null && !Corrector.isKnownMisspelling(w)) {
                if (common) {
                    changed++;
                    System.out.println("  common word changed: " + w + " -> " + r.sure);
                } else rareChanged++;
            }
        }
        check(changed == 0, "common words changed: " + changed + " of " + seen);
        check(rareChanged < rareSeen * 0.02, "rare words read as a slip: " + rareChanged + " of " + rareSeen);

        // 4. One-key slips in common words, tapped near the line between the keys or on the wrong key.
        String[] common = ("the and you that have with this what your just know like there they will about would "
                + "going think people really good time work home love come back want need tonight morning tomorrow "
                + "because something thanks today right where when call later dinner pretty sorry maybe still thing "
                + "great night happy friend money").split(" ");
        for (float f : new float[]{0.55f, 1.0f}) {
            int tot = 0, ok = 0, wrong = 0;
            for (String w : common) {
                for (int pos = 0; pos < w.length(); pos++) {
                    char c = w.charAt(pos);
                    for (char n = 'a'; n <= 'z'; n++) {
                        if (n == c || !Corrector.adjacent(c, n)) continue;
                        String typed = w.substring(0, pos) + n + w.substring(pos + 1);
                        if (d.lookup(typed) != null) continue;
                        float[][] taps = new float[w.length()][];
                        for (int i = 0; i < w.length(); i++) {
                            int k = typed.charAt(i) - 'a';
                            taps[i] = new float[]{KX[k] - 0.5f, KY[k] - 0.5f};
                        }
                        int ci = c - 'a', ni = n - 'a';
                        taps[pos] = new float[]{KX[ci] - 0.5f + (KX[ni] - KX[ci]) * f, KY[ci] - 0.5f + (KY[ni] - KY[ci]) * f};
                        Corrector.Result r = Corrector.suggest(d, typed, 3, taps);
                        tot++;
                        if (w.equals(r.sure)) ok++;
                        else if (r.sure != null) { wrong++; System.out.println("  wrong fix: " + typed + " -> " + r.sure + " (meant " + w + ")"); }
                    }
                }
            }
            // Dead centre on the wrong key can also be an extra letter ("latee" is "late" as much as "later").
            check(wrong <= (f < 0.6f ? 0 : 1) && ok >= tot * (f < 0.6f ? 0.97f : 0.9f),
                    String.format("one-key slips (tap %.0f%% of the way to the wrong key): fixed %d/%d, wrong fixes %d", f * 100, ok, tot, wrong));
        }

        // 5. Tap aiming: a tap in the middle of a key always types that key, whatever the word says.
        boolean centred = true;
        for (int c = 0; c < 26; c++) {
            for (int other = 0; other < 26; other++) {
                if (other == c) continue;
                float[] cx = {KX[c], KX[other]}, cy = {KY[c], KY[other]};
                float[] odds = {Float.NEGATIVE_INFINITY, 20f};
                for (float dx = -0.2f; dx <= 0.2f; dx += 0.1f) {
                    if (TapAim.pick(KX[c] + dx, KY[c], cx, cy, 2, 0, odds, 1f) != 0) centred = false;
                }
            }
        }
        check(centred, "a tap within 20% of a key's centre always types that key");

        // 6. Tap aiming on noisy fingers: more words come out right, names don't suffer.
        Dict.Prefixes p = d.prefixes();
        List<String> words = all.subList(0, 3000);
        List<String> names = new ArrayList<>();
        for (String s : "zelvari byron murmur groq bayron julios tiktok hostinger fedex toro penny sentry oath".split(" ")) names.add(s);
        Random rnd = new Random(7);
        int[] w = run(words, p, rnd, 0.28f, 3);
        int[] nm = run(names, p, rnd, 0.28f, 300);
        double letGeo = 100.0 * w[0] / w[4], letAim = 100.0 * w[1] / w[4];
        double wGeo = 100.0 * w[2] / w[5], wAim = 100.0 * w[3] / w[5];
        double nGeo = 100.0 * nm[0] / nm[4], nAim = 100.0 * nm[1] / nm[4];
        System.out.printf("  words: letters %.1f%% -> %.1f%%, whole words %.1f%% -> %.1f%%; names: letters %.1f%% -> %.1f%%%n",
                letGeo, letAim, wGeo, wAim, nGeo, nAim);
        check(wAim > wGeo + 10, "aiming gets more whole words right");
        check(nAim >= nGeo - 0.5, "aiming doesn't hurt names and new words");

        // 8. The suggestion bar doesn't go blank partway through a word: extra letters on the end
        // still leave the words it was heading for ("becaux" still offers "because").
        Random r4 = new Random(3);
        int blank = 0, triesBar = 0;
        for (int i = 0; i < 400; i++) {
            String wd = words.get(r4.nextInt(1500));
            if (wd.length() < 4) continue;
            StringBuilder sb = new StringBuilder(wd);
            int extra = 1 + r4.nextInt(3);
            for (int e = 0; e < extra; e++) sb.append((char) ('a' + r4.nextInt(26)));
            String t = sb.toString();
            if (d.lookup(t) != null) continue;
            triesBar++;
            if (Corrector.suggest(d, t, 3, null).suggestions.isEmpty()) blank++;
        }
        check(blank == 0, "suggestions stay up with extra letters typed: blank " + blank + " of " + triesBar);

        // 7. Learning where his finger lands (TouchModel). A thumb that lands a third of a row low
        // and short of the edge keys: after a few hundred words the keyboard reads it as meant.
        for (int screen = 0; screen < 2; screen++) {
            float down = screen == 0 ? 0.33f : 0.22f, inward = screen == 0 ? 0.18f : 0.10f;
            TouchModel tm = new TouchModel();
            Random r2 = new Random(11 + screen);
            int learnedWords = 0;
            for (int i = 0; learnedWords < 400 && i < 5000; i++) {
                String wd = words.get(r2.nextInt(1500));
                float[][] tp = fingerTaps(wd, r2, down, inward);
                boolean right = true;
                for (int j = 0; j < wd.length(); j++) if (geo(shifted(tm, screen, tp[j])[0], shifted(tm, screen, tp[j])[1]) != wd.charAt(j) - 'a') right = false;
                if (!right) continue; // a word that came out wrong isn't learned from
                learnedWords++;
                for (int j = 0; j < wd.length(); j++) {
                    int c = wd.charAt(j) - 'a';
                    tm.learn(screen, wd.charAt(j), tp[j][0] - KX[c], tp[j][1] - KY[c]);
                }
            }
            TouchModel saved = TouchModel.load(tm.save());
            int before = 0, after = 0, wb = 0, wa2 = 0, nlet = 0, nwd = 0;
            for (int i = 0; i < 3000; i++) {
                String wd = words.get(r2.nextInt(3000));
                float[][] tp = fingerTaps(wd, r2, down, inward);
                boolean okb = true, oka = true;
                for (int j = 0; j < wd.length(); j++) {
                    int c = wd.charAt(j) - 'a';
                    float[] sh = shifted(saved, screen, tp[j]);
                    if (geo(tp[j][0], tp[j][1]) == c) before++; else okb = false;
                    if (geo(sh[0], sh[1]) == c) after++; else oka = false;
                    nlet++;
                }
                nwd++;
                if (okb) wb++;
                if (oka) wa2++;
            }
            System.out.printf("  %s screen, learned from %d words: letters %.1f%% -> %.1f%%, whole words %.1f%% -> %.1f%%%n",
                    screen == 0 ? "cover" : "inside", learnedWords, 100.0 * before / nlet, 100.0 * after / nlet,
                    100.0 * wb / nwd, 100.0 * wa2 / nwd);
            check(after > before && wa2 > wb + nwd / 20, (screen == 0 ? "cover" : "inside") + " screen: learning his taps gets more letters and words right");
        }
        // A finger that lands dead centre learns nothing that moves it.
        TouchModel still = new TouchModel();
        Random r3 = new Random(5);
        for (int i = 0; i < 2000; i++) still.learn(1, (char) ('a' + r3.nextInt(26)), (float) r3.nextGaussian() * 0.2f, (float) r3.nextGaussian() * 0.2f);
        float[] o = still.offset(1, 'g');
        check(Math.abs(o[0]) < 0.05f && Math.abs(o[1]) < 0.05f, "accurate taps aren't moved");

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    static int[] run(List<String> words, Dict.Prefixes p, Random rnd, float sig, int reps) {
        int lg = 0, la = 0, wg = 0, wa = 0, nl = 0, nw = 0;
        char[] ch = new char[8];
        float[] cx = new float[8], cy = new float[8], od = new float[8];
        for (int rep = 0; rep < reps; rep++) {
            for (String word : words) {
                boolean okg = true, oka = true;
                StringBuilder typed = new StringBuilder();
                for (int i = 0; i < word.length(); i++) {
                    int c = word.charAt(i) - 'a';
                    float x = KX[c] + (float) rnd.nextGaussian() * sig, y = KY[c] + (float) rnd.nextGaussian() * sig;
                    int g = geo(x, y);
                    int n = 0, gi = -1;
                    for (int k = 0; k < 26 && n < 8; k++) {
                        if (k != g && (Math.abs(KX[k] - x) > 1.3f || Math.abs(KY[k] - y) > 1.3f)) continue;
                        if (k == g) gi = n;
                        ch[n] = (char) ('a' + k);
                        cx[n] = KX[k];
                        cy[n] = KY[k];
                        n++;
                    }
                    String pre = typed.toString();
                    boolean any = false;
                    for (int j = 0; j < n; j++) {
                        int f = p.maxFreq(pre + ch[j]);
                        od[j] = f < 0 ? Float.NEGATIVE_INFINITY : f * TapAim.FREQ_TO_LN;
                        any |= f >= 0;
                    }
                    float wt = !any ? 0 : pre.isEmpty() ? 0.5f : 1f;
                    int ac = gi < 0 ? g : ch[TapAim.pick(x, y, cx, cy, n, gi, od, wt)] - 'a';
                    if (g == c) lg++;
                    else okg = false;
                    if (ac == c) la++;
                    else oka = false;
                    nl++;
                    typed.append((char) ('a' + ac));
                }
                nw++;
                if (okg) wg++;
                if (oka) wa++;
            }
        }
        return new int[]{lg, la, wg, wa, nl, nw};
    }
}
