package com.zelvari.murmur;

/**
 * Which letter a tap meant when it lands near the line between two keys. A finger on a phone
 * screen misses by a few millimetres, so a tap on the edge of "g" next to "h" in "tg..." is far
 * more likely to have been "th". The key under the finger still wins whenever the tap is well
 * inside it: only the outer part of a key, next to a neighbour, can go to that neighbour, and
 * only when the word being typed goes on far more often with the neighbour's letter.
 * Pure Java so it can be tested off the phone.
 */
final class TapAim {
    private TapAim() {}

    /** Typical spread of a fingertip tap, in key widths (sideways) and row heights (up and down). */
    static final float SIGMA = 0.36f;
    /** The most the word can count for, in the same units as the distance term (natural log). */
    static final float CAP = 2.0f;

    /**
     * Picks the letter for a tap.
     *
     * @param tx     where the tap landed, in key widths from the left edge
     * @param ty     where the tap landed, in letter rows from the top of the first letter row
     * @param cx     centre of each candidate key, same units
     * @param cy     centre of each candidate key, same units
     * @param n      how many candidates
     * @param geo    the candidate the tap landed on (always one of them)
     * @param odds   for each candidate, ln of how common the word gets with that letter next
     *               ({@code Float.NEGATIVE_INFINITY} when no word goes on that way)
     * @param weight how much the word counts, 0 (not at all) to 1
     * @return the index of the chosen candidate
     */
    static int pick(float tx, float ty, float[] cx, float[] cy, int n, int geo, float[] odds, float weight) {
        if (odds == null || weight <= 0 || n < 2 || geo < 0 || geo >= n) return geo;
        float most = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) if (odds[i] > most) most = odds[i];
        // No word goes on with any of these letters (a name, a new word): go by the finger alone.
        if (most == Float.NEGATIVE_INFINITY) return geo;
        float twoS2 = 2 * SIGMA * SIGMA;
        float geoBias = bias(odds[geo], most) * weight;
        float best = spatial(tx, ty, cx[geo], cy[geo], twoS2) + geoBias;
        int pick = geo;
        for (int i = 0; i < n; i++) {
            if (i == geo) continue;
            float b = bias(odds[i], most) * weight;
            // Only a letter the word favours over the one under the finger can take the tap.
            if (b <= geoBias) continue;
            float s = spatial(tx, ty, cx[i], cy[i], twoS2) + b;
            if (s > best) {
                best = s;
                pick = i;
            }
        }
        return pick;
    }

    private static float bias(float odds, float most) {
        if (odds == Float.NEGATIVE_INFINITY) return -CAP;
        return Math.max(-CAP, odds - most);
    }

    private static float spatial(float tx, float ty, float cx, float cy, float twoS2) {
        float dx = tx - cx, dy = ty - cy;
        return -(dx * dx + dy * dy) / twoS2;
    }

    /** ln(10) / 100: turns the word list's frequency (log10 count × 100) into natural log units. */
    static final float FREQ_TO_LN = 0.0230259f;
}
