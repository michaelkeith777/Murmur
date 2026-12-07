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
                {"isnt", "isn't"}, {"gling", "going"}, {"woek", "work"}, {"thks", "this"}, {"ismt", "isn't"}};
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
        String[] leave = {"Zelvari", "groq", "lol", "u", "ur", "im", "fo", "ot", "wafer", "looms", "jello", "vetting",
                "pater", "toady", "ilk", "dour", "minuet", "yurt", "thongs", "briny", "gonna", "realise", "tho"};
        int left = 0;
        for (String w : leave) {
            Corrector.Result r = Corrector.suggest(d, w, 3, null);
            if (r.sure == null) left++;
            else System.out.println("  changed: " + w + " -> " + r.sure);
        }
        check(left == leave.length, "words he means left alone: " + left + "/" + leave.length);

        // 3. No word in the list is changed except the known misspellings (every 4th word, for time).
        int changed = 0, seen = 0;
        for (int i = 0; i < all.size(); i += 4) {
            String w = all.get(i);
            seen++;
            Corrector.Result r = Corrector.suggest(d, w, 3, null);
            if (r.sure != null && !Corrector.isKnownMisspelling(w)) {
                changed++;
                System.out.println("  real word changed: " + w + " -> " + r.sure);
            }
        }
        check(changed == 0, "real words changed: " + changed + " of " + seen);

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
                        else if (r.sure != null) wrong++;
                    }
                }
            }
            check(wrong == 0 && ok >= tot * (f < 0.6f ? 0.97f : 0.9f),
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
