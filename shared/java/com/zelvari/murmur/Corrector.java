package com.zelvari.murmur;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Autocorrect and the suggestion strip: finds the words the user most likely meant, scoring
 * each by how common it is and how far it is from what was typed, where hitting a key next
 * to the right one costs less than a far miss. Pure Java so it can be tested off the phone.
 */
final class Corrector {
    private Corrector() {}

    static final class Result {
        /** Best first, written the way the user typed (case). Never includes the typed word. */
        final List<String> suggestions = new ArrayList<>();
        /** What a space would turn the word into, or null to leave it. */
        String autocorrect;
        /** The typed word is a known word. */
        boolean valid;
        /**
         * The careful fix for "Fix obvious misspellings": only for a word that isn't in the word
         * list, and only when one common word is clearly what was meant. Null otherwise.
         */
        String sure;
    }

    // QWERTY key centres in key units (row 2 starts half a key in, row 3 one and a half).
    private static final float[] KX = new float[26], KY = new float[26];
    static {
        String[] rows = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
        float[] off = {0f, 0.5f, 1.5f};
        for (int r = 0; r < 3; r++) {
            for (int i = 0; i < rows[r].length(); i++) {
                int c = rows[r].charAt(i) - 'a';
                KX[c] = off[r] + i;
                KY[c] = r;
            }
        }
    }

    static boolean adjacent(char a, char b) {
        if (a < 'a' || a > 'z' || b < 'a' || b > 'z') return false;
        float dx = KX[a - 'a'] - KX[b - 'a'], dy = KY[a - 'a'] - KY[b - 'a'];
        return dx * dx + dy * dy <= 1.6f;
    }

    private static final float SUB_NEAR = 0.5f, SUB_FAR = 1f, INDEL = 1f, DOUBLE = 0.3f, SWAP = 0.6f;
    /**
     * A letter left out costs less than one typed extra: on a phone a skipped letter ("tht",
     * "abot") is the commoner slip of the two.
     */
    private static final float MISS = 0.75f, EXTRA = INDEL;
    private static final float WEIGHT = 2.4f;

    /** Edit distance where neighbouring-key slips, doubled letters and swaps are cheap. */
    static float distance(String a, String b, float limit) {
        return distance(a, b, limit, null);
    }

    /**
     * What swapping the typed letter for {@code cb} costs, given where the finger landed
     * ({@code tap}, in key units, or null). A tap near the edge of two keys makes the other
     * key cheap; a tap in the middle of its key makes it dearer than a plain neighbour slip.
     */
    static float subCost(char ca, char cb, float[] tap) {
        if (ca == cb) return 0f;
        if (tap == null || cb < 'a' || cb > 'z') return adjacent(ca, cb) ? SUB_NEAR : SUB_FAR;
        float dx = tap[0] - KX[cb - 'a'], dy = tap[1] - KY[cb - 'a'];
        float d = (float) Math.sqrt(dx * dx + dy * dy);
        if (d > 1.6f) return SUB_FAR;
        return Math.max(0.1f, Math.min(SUB_FAR, 0.1f + 0.8f * (d - 0.45f)));
    }

    /** As above, with each typed letter's tap point ({@code taps[i]} for {@code a.charAt(i)}). */
    static float distance(String a, String b, float limit, float[][] taps) {
        if (taps != null && taps.length != a.length()) taps = null;
        int n = a.length(), m = b.length();
        if (Math.abs(n - m) > limit + 0.01f) return Float.MAX_VALUE;
        float[][] d = new float[n + 1][m + 1];
        for (int i = 0; i <= n; i++) d[i][0] = i * INDEL;
        for (int j = 0; j <= m; j++) d[0][j] = j * INDEL;
        for (int i = 1; i <= n; i++) {
            float rowMin = Float.MAX_VALUE;
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                char cb = b.charAt(j - 1);
                float sub = subCost(ca, cb, taps == null ? null : taps[i - 1]);
                float best = d[i - 1][j - 1] + sub;
                // Typed an extra letter (a doubled one is the cheap, common case).
                float del = i > 1 && a.charAt(i - 2) == ca ? DOUBLE : EXTRA;
                best = Math.min(best, d[i - 1][j] + del);
                // Missed a letter (again, a doubled one is cheap).
                float ins = j > 1 && b.charAt(j - 2) == cb ? DOUBLE : MISS;
                best = Math.min(best, d[i][j - 1] + ins);
                if (i > 1 && j > 1 && ca == b.charAt(j - 2) && a.charAt(i - 2) == cb) {
                    best = Math.min(best, d[i - 2][j - 2] + SWAP);
                }
                d[i][j] = best;
                if (best < rowMin) rowMin = best;
            }
            if (rowMin > limit) return Float.MAX_VALUE;
        }
        return d[n][m];
    }

    private static float limitFor(int len) {
        if (len <= 2) return 0.6f;
        if (len == 3) return 1.0f;
        if (len <= 5) return 1.5f;
        return 2.0f;
    }

    private static final class Cand {
        final Dict.Entry e;
        final float dist;
        final float score;
        final boolean completion;

        Cand(Dict.Entry e, float dist, float score, boolean completion) {
            this.e = e;
            this.dist = dist;
            this.score = score;
            this.completion = completion;
        }
    }

    static Result suggest(Dict dict, String typed, int max) {
        return suggest(dict, typed, max, null);
    }

    /** {@code taps}: where each letter of the word was tapped (see {@link #subCost}), or null. */
    static Result suggest(Dict dict, String typed, int max, float[][] taps) {
        Result r = new Result();
        String key = Dict.keyOf(typed);
        if (key.isEmpty()) return r;
        boolean plain = typed.matches("[\\p{L}']+");
        List<Cand> best = new ArrayList<>();
        Dict.Entry exact;
        synchronized (dict) {
            exact = dict.lookup(typed);
            r.valid = exact != null;
            float limit = Math.max(limitFor(key.length()), 1.0f);
            char first = key.charAt(0);
            for (int b = 0; b < 26; b++) {
                char fc = (char) ('a' + b);
                if (fc != first && !adjacent(fc, first)) continue;
                for (Dict.Entry e : dict.byFirst[b]) {
                    if (e.quiet) continue;
                    String k = e.key;
                    float score;
                    float dist;
                    boolean completion = false;
                    if (k.length() > key.length() && fc == first && k.startsWith(key)) {
                        // Finishing the word: cheap, more so the less is left to type.
                        dist = 0f;
                        completion = true;
                        score = e.freq / 100f - 0.12f * (k.length() - key.length()) - 0.6f;
                    } else {
                        if (Math.abs(k.length() - key.length()) > limit) continue;
                        dist = distance(key, k, limit, taps);
                        if (dist == Float.MAX_VALUE) continue;
                        score = e.freq / 100f - WEIGHT * dist;
                    }
                    insert(best, new Cand(e, dist, score, completion), max + 3);
                }
            }
        }

        for (Cand c : best) {
            String w = Dict.matchCase(typed, c.e.word);
            if (w.equals(typed)) continue;
            if (!r.suggestions.contains(w)) r.suggestions.add(w);
            if (r.suggestions.size() >= max) break;
        }

        // Nothing close: offer the words the start of it is heading for, so the bar never goes
        // blank in the middle of a word ("becaux" still shows "because").
        if (r.suggestions.isEmpty() && key.length() >= 3) heading(dict, typed, key, r, max);

        if (!plain) return r;
        r.sure = sureFix(dict, typed, key, best, exact);
        if (exact != null) {
            // "i" → "I", "i'm" → "I'm": same word, the list knows how to write it.
            if (!exact.word.equals(typed) && exact.word.equalsIgnoreCase(typed)
                    && !exact.word.equals(exact.word.toLowerCase(Locale.ROOT))
                    && !Character.isUpperCase(typed.charAt(0))) {
                r.autocorrect = Dict.matchCase(typed, exact.word);
                return r;
            }
            // A rare spelling right next to a very common word is usually a slip ("helo").
            Cand top = firstCorrection(best);
            if (top != null && exact.freq < 290 && !exact.user && top.dist <= 0.7f
                    && top.e.freq - exact.freq >= 230 && !best.get(0).completion
                    && top.e.key.charAt(0) == key.charAt(0)) {
                r.autocorrect = Dict.matchCase(typed, top.e.word);
            }
            return r;
        }
        // Single letters ("u", "k") and word starts the user is keeping ("Zel") stay as typed.
        if (key.length() < 2 || best.isEmpty() || best.get(0).completion) return r;
        Cand top = firstCorrection(best);
        if (top != null && top.dist <= limitFor(key.length())) {
            r.autocorrect = Dict.matchCase(typed, top.e.word);
        }
        return r;
    }

    /** Common enough that fixing to it is safe: about the 25,000 most used words. */
    static final int SURE_FREQ = 280;
    /** How far ahead of the next guess the fix has to be (score units). */
    static final float SURE_MARGIN = 0.5f;
    /** Common misspellings the word list holds as words because people type them so often. */
    private static final java.util.Map<String, String> MISSPELLED = new java.util.HashMap<>();
    static {
        String[][] pairs = {
                {"alot", "a lot"}, {"untill", "until"}, {"tommorow", "tomorrow"}, {"comming", "coming"},
                {"realy", "really"}, {"seperate", "separate"}, {"occured", "occurred"}, {"happend", "happened"},
                {"wich", "which"}, {"belive", "believe"}, {"goverment", "government"}, {"begining", "beginning"},
                {"helo", "hello"}, {"yhe", "the"}, {"rhe", "the"},
                // Typos the subtitle counts picked up as words (all far rarer than the word meant).
                {"mok", "mom"}, {"iive", "I've"}, {"sais", "said"}, {"sant", "want"}, {"bly", "boy"},
                {"sau", "say"}, {"fromm", "from"}, {"sion", "soon"}, {"tali", "talk"}, {"alo", "all"},
                {"bim", "him"}, {"mert", "meet"}, {"gona", "gonna"}, {"itt", "it"}, {"tthe", "the"},
                {"yim", "him"}, {"hef", "her"}, {"ook", "ok"}, {"yiu", "you"}, {"doss", "does"},
                {"bax", "bad"}, {"thr", "the"}, {"geet", "get"}, {"ome", "one"}, {"daya", "days"},
                {"affraid", "afraid"}, {"gott", "got"}, {"tbe", "the"}, {"mich", "much"}, {"iss", "is"},
                {"xan", "can"}, {"ane", "and"}, {"persson", "person"}, {"inder", "under"}, {"ler", "let"},
                {"loy", "lot"}, {"tlak", "talk"}, {"waa", "was"}, {"gota", "gotta"}, {"miney", "money"},
                {"meep", "keep"}, {"tto", "to"}, {"uuh", "uh"}, {"handa", "hands"}, {"sont", "don't"},
                {"deen", "seen"}, {"tye", "the"}, {"mang", "many"}, {"cann", "can"}, {"loong", "long"},
                {"thay", "that"}, {"mim", "mom"}, {"kean", "mean"}, {"wilk", "will"}, {"gis", "his"},
                {"anny", "any"}, {"mab", "man"}, {"ard", "are"}, {"beej", "been"}, {"dint", "don't"},
                {"mase", "made"}, {"weng", "went"}, {"shere", "where"}, {"hus", "his"}, {"kida", "kids"},
                {"hin", "him"}, {"satch", "watch"},
        };
        for (String[] p : pairs) MISSPELLED.put(p[0], p[1]);
    }

    /**
     * The careful autocorrect ("Fix obvious misspellings"). Fixes a word only when all of these
     * hold: it isn't a word (or it's one of the well-known misspellings and typos that the
     * word list counts as words); his own words and names are never touched;
     * it's three letters or more, all small letters after the first; the fix is one slip away
     * (a neighbouring key, a swap, a doubled or missed letter); the fix is a common word; and no
     * other word comes close. A slip on the first letter ("fhe" for "the") needs a more common
     * fix and a clearer lead. Anything else stays as typed, with the fixes above the keys.
     */
    /** One of the misspellings above (for tests). */
    static boolean isKnownMisspelling(String w) {
        return MISSPELLED.containsKey(Dict.keyOf(w));
    }

    private static String sureFix(Dict dict, String typed, String key, List<Cand> best, Dict.Entry exact) {
        if (key.length() < 3 || key.length() != typed.replace("'", "").length()) return null;
        for (int i = 1; i < typed.length(); i++) if (Character.isUpperCase(typed.charAt(i))) return null;
        List<Cand> others = new ArrayList<>(best.size());
        for (Cand c : best) if (c.e != exact) others.add(c);
        if (exact != null) {
            if (exact.user) return null;
            String m = MISSPELLED.get(key);
            if (m != null) return Dict.matchCase(typed, m);
            return formOfKnownWord(dict, key) ? null : slipOntoRareWord(typed, key, exact, others);
        }
        if (others.isEmpty() || others.get(0).completion) return null;
        Cand top = others.get(0);
        // Up to one full edit in a short word, a little more in a long one; past a plain slip the
        // winner has to be clear (below).
        float most = key.length() <= 4 ? 1.0f : 1.3f;
        if (top.dist > most + 0.001f || top.e.quiet) return null;
        String k = top.e.key;
        boolean sameStart = k.charAt(0) == key.charAt(0)
                || (k.length() > 1 && k.charAt(0) == key.charAt(1) && k.charAt(1) == key.charAt(0));
        int needFreq = SURE_FREQ;
        float margin = SURE_MARGIN;
        if (!sameStart) {
            if (!adjacent(k.charAt(0), key.charAt(0))) return null;
            needFreq = key.length() == 3 ? 550 : 350;
            margin = key.length() == 3 ? 1.2f : 0.9f;
        }
        // Past a plain slip (an extra letter in a short word, two slips in a long one) only a
        // clear winner is taken.
        float plain = key.length() <= 4 ? 0.76f : 1.0f;
        if (top.dist > plain + 0.001f) {
            margin = Math.max(margin, 1.2f);
            needFreq = Math.max(needFreq, 350);
        }
        if (top.e.freq < needFreq) return null;
        // "tht": "that" is one missed letter, "the" a far key; the nearer common word wins.
        if (sameStart && top.dist <= plain + 0.001f && top.e.freq >= 500 && others.size() > 1
                && others.get(1).dist >= top.dist + 0.25f) margin = Math.min(margin, 0.2f);
        if (others.size() > 1 && top.score - others.get(1).score < margin) return null;
        return Dict.matchCase(typed, top.e.word);
    }

    /** The commonest words that start the way {@code key} does, longest matching start first. */
    private static void heading(Dict dict, String typed, String key, Result r, int max) {
        synchronized (dict) {
            int b = key.charAt(0) - 'a';
            if (b < 0 || b >= 26) return;
            for (int len = key.length() - 1; len >= 2 && r.suggestions.isEmpty(); len--) {
                String p = key.substring(0, len);
                List<Dict.Entry> top = new ArrayList<>();
                for (Dict.Entry e : dict.byFirst[b]) {
                    if (e.quiet || !e.key.startsWith(p)) continue;
                    int at = top.size();
                    while (at > 0 && top.get(at - 1).freq < e.freq) at--;
                    if (at < max) {
                        top.add(at, e);
                        if (top.size() > max) top.remove(top.size() - 1);
                    }
                }
                for (Dict.Entry e : top) {
                    String w = Dict.matchCase(typed, e.word);
                    if (!w.equals(typed) && !r.suggestions.contains(w)) r.suggestions.add(w);
                }
            }
        }
    }

    /** A typed word this rare (outside about the 30,000 commonest) can still be a slip. */
    private static final int RARE_MAX = 300;
    /** ...onto a word at least this common, and this much commoner. */
    private static final int SLIP_TARGET = 450, SLIP_GAP = 200;
    /** One slip at most (a neighbouring key, a doubled letter, two letters swapped). */
    private static final float SLIP = 0.6f, SLIP_MARGIN = 0.3f;

    /**
     * A typo that happens to spell a rare word ("hou", "thr", "sith", "dor") is still a typo:
     * when one slip away is a far commoner word and nothing else is close, that's the fix.
     */
    private static String slipOntoRareWord(String typed, String key, Dict.Entry exact, List<Cand> others) {
        if (exact.freq >= RARE_MAX || exact.quiet) return null;
        Cand top = null;
        int at = 0;
        for (; at < others.size(); at++) {
            if (!others.get(at).completion) {
                top = others.get(at);
                break;
            }
        }
        if (top == null || top.e.quiet || top.dist > SLIP + 0.001f) return null;
        if (top.e.freq < SLIP_TARGET || top.e.freq - exact.freq < SLIP_GAP) return null;
        String k = top.e.key;
        if (k.length() < 2) return null;
        boolean sameStart = k.charAt(0) == key.charAt(0)
                || (k.charAt(0) == key.charAt(1) && k.charAt(1) == key.charAt(0));
        if (!sameStart && (!adjacent(k.charAt(0), key.charAt(0)) || top.e.freq - exact.freq < SLIP_GAP + 70)) return null;
        for (int i = at + 1; i < others.size(); i++) {
            Cand c = others.get(i);
            if (c.completion) continue;
            if (top.score - c.score < SLIP_MARGIN) return null;
            break;
        }
        return Dict.matchCase(typed, top.e.word);
    }

    /**
     * "chanted", "stooped", "eyed", "hops", "threes": a rare word built from a known word with an
     * ordinary ending reads as meant, so it isn't treated as a slip onto a commoner word.
     */
    static boolean formOfKnownWord(Dict dict, String key) {
        String[] ends = {"s", "es", "ed", "d", "ing", "er", "ers", "est", "ly"};
        for (String end : ends) {
            if (!key.endsWith(end)) continue;
            String base = key.substring(0, key.length() - end.length());
            if (base.length() < 3) continue;
            if (known(dict, base)) return true;
            if (end.equals("ing") || end.equals("ed") || end.equals("er") || end.equals("est")) {
                if (known(dict, base + "e")) return true;
                int n = base.length();
                if (n >= 4 && base.charAt(n - 1) == base.charAt(n - 2) && known(dict, base.substring(0, n - 1))) return true;
            }
        }
        return false;
    }

    private static boolean known(Dict dict, String w) {
        Dict.Entry e = dict.lookup(w);
        return e != null && !e.quiet && e.freq >= 250;
    }

    private static Cand firstCorrection(List<Cand> best) {
        for (Cand c : best) if (!c.completion) return c;
        return null;
    }

    private static void insert(List<Cand> best, Cand c, int cap) {
        int at = best.size();
        while (at > 0 && best.get(at - 1).score < c.score) at--;
        if (at >= cap) return;
        for (Cand o : best) if (o.e.word.equals(c.e.word)) return;
        best.add(at, c);
        if (best.size() > cap) best.remove(best.size() - 1);
    }
}
