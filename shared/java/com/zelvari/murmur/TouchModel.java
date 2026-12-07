package com.zelvari.murmur;

import java.util.Locale;

/**
 * Learns where this person's finger actually lands on each letter, so the keyboard can read a
 * tap the way they meant it. Every word they finish as typed (a real word, nothing fixed) says
 * which key each tap was for; the average miss for each key, and overall, is kept per screen
 * (the Fold's cover screen and its inside screen are learned apart).
 *
 * Offsets are in key units: x in key widths, y in letter-row heights. A key with only a few
 * taps leans on the overall average until it has its own.
 */
final class TouchModel {
    static final int SCREENS = 2;
    /** Taps needed before any shift is used. */
    static final int READY = 40;
    /** How many taps a key needs before its own average counts as much as the overall one. */
    static final float KEY_WEIGHT = 15f;
    /** The most a tap is ever moved, in key units. */
    static final float MAX_X = 0.4f, MAX_Y = 0.35f;
    /** Older taps fade out, so a new grip or case shows up within a few hundred taps. */
    static final int MEMORY_ALL = 400, MEMORY_KEY = 60;

    private final float[][] gx = new float[SCREENS][2];
    private final int[] gn = new int[SCREENS];
    private final float[][][] kx = new float[SCREENS][26][2];
    private final int[][] kn = new int[SCREENS][26];
    private int learned;

    /** How far to move a tap that landed on letter {@code c}: {dx, dy}, or zeros. */
    synchronized float[] offset(int screen, char c) {
        float[] out = new float[2];
        if (screen < 0 || screen >= SCREENS || gn[screen] < READY) return out;
        int i = c - 'a';
        float w = 0f;
        if (i >= 0 && i < 26) w = kn[screen][i] / (kn[screen][i] + KEY_WEIGHT);
        for (int a = 0; a < 2; a++) {
            float own = i >= 0 && i < 26 ? kx[screen][i][a] : 0f;
            float v = w * own + (1 - w) * gx[screen][a];
            float max = a == 0 ? MAX_X : MAX_Y;
            out[a] = Math.max(-max, Math.min(max, v));
        }
        return out;
    }

    /** A tap meant for letter {@code c} landed {@code dx, dy} key units from its centre. */
    synchronized void learn(int screen, char c, float dx, float dy) {
        int i = c - 'a';
        if (screen < 0 || screen >= SCREENS || i < 0 || i >= 26) return;
        // A tap more than most of a key away was something else (a slip the word hid).
        if (Math.abs(dx) > 0.9f || Math.abs(dy) > 0.9f) return;
        int n = Math.min(gn[screen] + 1, MEMORY_ALL);
        gx[screen][0] += (dx - gx[screen][0]) / n;
        gx[screen][1] += (dy - gx[screen][1]) / n;
        gn[screen] = Math.min(gn[screen] + 1, 1_000_000);
        int m = Math.min(kn[screen][i] + 1, MEMORY_KEY);
        kx[screen][i][0] += (dx - kx[screen][i][0]) / m;
        kx[screen][i][1] += (dy - kx[screen][i][1]) / m;
        kn[screen][i] = Math.min(kn[screen][i] + 1, 1_000_000);
        learned++;
    }

    /** Taps learned since the last save. */
    synchronized int unsaved() {
        return learned;
    }

    synchronized String save() {
        learned = 0;
        StringBuilder sb = new StringBuilder("t1");
        for (int s = 0; s < SCREENS; s++) {
            sb.append(';').append(gn[s]).append(',').append(f(gx[s][0])).append(',').append(f(gx[s][1]));
            for (int i = 0; i < 26; i++) {
                sb.append(',').append(kn[s][i]).append(',').append(f(kx[s][i][0])).append(',').append(f(kx[s][i][1]));
            }
        }
        return sb.toString();
    }

    static TouchModel load(String saved) {
        TouchModel m = new TouchModel();
        if (saved == null || !saved.startsWith("t1;")) return m;
        try {
            String[] screens = saved.substring(3).split(";");
            for (int s = 0; s < Math.min(SCREENS, screens.length); s++) {
                String[] v = screens[s].split(",");
                if (v.length != 3 + 26 * 3) continue;
                m.gn[s] = Integer.parseInt(v[0]);
                m.gx[s][0] = clamp(Float.parseFloat(v[1]));
                m.gx[s][1] = clamp(Float.parseFloat(v[2]));
                for (int i = 0; i < 26; i++) {
                    m.kn[s][i] = Integer.parseInt(v[3 + i * 3]);
                    m.kx[s][i][0] = clamp(Float.parseFloat(v[4 + i * 3]));
                    m.kx[s][i][1] = clamp(Float.parseFloat(v[5 + i * 3]));
                }
            }
        } catch (RuntimeException e) {
            return new TouchModel();
        }
        return m;
    }

    private static float clamp(float v) {
        return Float.isNaN(v) ? 0f : Math.max(-0.9f, Math.min(0.9f, v));
    }

    private static String f(float v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
