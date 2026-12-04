package com.zelvari.murmur;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/**
 * Listen mode's holographic AI core (the same look as Zelvari Pilot): a wireframe globe of cyan,
 * violet and magenta around a pulsing core, with orbiting particle rings. Under it a sound bar
 * shows the room; while someone talks, lasers fire from the sound into the core, and a burst
 * fires each time a new line comes back.
 */
final class HoloCoreView extends View {
    private static final int[] COLORS = {0xFF22D3EE, 0xFFA855F7, 0xFFE046D6, 0xFF38BDF8};
    private static final int BARS = 24;
    private static final int MAX_BOLTS = 24;
    private static final float FLY = 0.38f;

    private final float d;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Orb3D orb;
    private boolean running;

    /** Bolts in flight: where along the sound bar each starts (0 to 1), its colour and launch time. */
    private final float[] boltX = new float[MAX_BOLTS], boltT = new float[MAX_BOLTS];
    private final int[] boltC = new int[MAX_BOLTS];
    private final boolean[] boltHit = new boolean[MAX_BOLTS];
    private int nextBolt;
    private float lastAuto;
    private final float[] bars = new float[BARS];
    private final float[] hit = new float[2];
    private float smooth;

    HoloCoreView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        java.util.Arrays.fill(boltT, -99);
    }

    /** A new line came back: a burst of lasers into the core. */
    void burst() {
        float t = now();
        for (int k = 0; k < 4; k++) launch(0.15f + 0.7f * (float) Math.random(), t + k * 0.06f);
    }

    private void launch(float x, float t) {
        int i = nextBolt++ % MAX_BOLTS;
        boltX[i] = x;
        boltT[i] = t;
        boltC[i] = COLORS[(int) (Math.random() * COLORS.length)];
        boltHit[i] = false;
    }

    private static float now() {
        return SystemClock.uptimeMillis() / 1000f;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        boolean was = running;
        running = visibility == VISIBLE && isAttachedToWindow();
        if (running && !was) postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas g) {
        float t = now();
        float W = getWidth(), H = getHeight();
        boolean live = ListenService.listening;
        float level = (float) ListenService.level();
        smooth += (level - smooth) * 0.25f;
        boolean talking = ListenService.hearingSomeone();
        boolean thinking = ListenService.working() > 0;

        float barH = Math.min(d * 34, H * 0.2f);
        float barTop = H - barH;
        float R = Math.min(W * 0.36f, (barTop - d * 8) * 0.42f);
        float cx = W / 2f, cy = (barTop - d * 4) / 2f + d * 2;

        if (orb == null) orb = new Orb3D(d, R < d * 70 ? 60 : 120).setNodes(0, live ? 5 : 3);
        orb.rim = live ? 0xFF22D3EE : 0xFF6D7CFF;
        orb.spinRate = live ? (thinking ? 0.85f : 0.5f) : 0.22f;
        orb.halo = live ? 1f + Math.min(2f, smooth * 3.2f + (thinking ? 0.5f : 0f)) : 0.8f;
        // A gentle breath, bigger with the room's loudness.
        float pulse = 1f + 0.03f * (float) Math.sin(t * 2.4) + (live ? smooth * 0.08f : 0f);
        orb.draw(g, cx, cy, R * pulse, t, live ? 1f : 0.6f);

        // The sound bar: the room's loudness, the thing being "read" into the core.
        float left = W * 0.12f, right = W * 0.88f, step = (right - left) / BARS;
        for (int i = 0; i < BARS; i++) {
            float shape = 0.35f + 0.65f * (float) Math.abs(Math.sin(t * 7 + i * 0.9) * Math.cos(t * 3.1 + i * 0.37));
            float target = live ? Math.max(0.08f, Math.min(1f, smooth * 2.2f * shape + 0.06f)) : 0.06f;
            bars[i] += (target - bars[i]) * 0.3f;
            float h = bars[i] * barH * 0.9f, x = left + step * (i + 0.5f), yMid = barTop + barH / 2f;
            int col = COLORS[i * COLORS.length / BARS];
            line.setStrokeWidth(Math.max(d * 2, step * 0.45f));
            line.setColor(Orb3D.alpha(col, live ? 0.25f : 0.12f));
            g.drawLine(x, yMid - h / 2 - d * 2, x, yMid + h / 2 + d * 2, line);
            line.setStrokeWidth(Math.max(d * 1.2f, step * 0.22f));
            line.setColor(Orb3D.alpha(col, live ? 0.9f : 0.35f));
            g.drawLine(x, yMid - h / 2, x, yMid + h / 2, line);
        }

        // While someone talks, a steady stream of lasers from the sound into the core.
        if (live && talking && t - lastAuto > 0.16f) {
            lastAuto = t;
            launch(0.1f + 0.8f * (float) Math.random(), t);
        }
        for (int i = 0; i < MAX_BOLTS; i++) {
            float p = (t - boltT[i]) / FLY;
            if (p < 0 || p > 1.35f) continue;
            float sx = left + (right - left) * boltX[i], sy = barTop + barH * 0.3f;
            Orb3D.hitPoint(sx - cx, sy - cy, cx, cy, R * 0.92f, hit);
            float bx = hit[0], by = hit[1];
            if (p >= 1) {
                if (!boltHit[i]) {
                    boltHit[i] = true;
                    orb.hit(bx - cx, by - cy, boltC[i], t);
                }
                continue;
            }
            float q = Math.max(0, p - 0.4f);
            float hx = sx + (bx - sx) * p, hy = sy + (by - sy) * p;
            float qx = sx + (bx - sx) * q, qy = sy + (by - sy) * q;
            line.setStrokeWidth(d * 7);
            line.setColor(Orb3D.alpha(boltC[i], 0.22f));
            g.drawLine(qx, qy, hx, hy, line);
            line.setStrokeWidth(d * 3);
            line.setColor(Orb3D.alpha(boltC[i], 0.95f));
            g.drawLine(qx, qy, hx, hy, line);
            line.setStrokeWidth(d * 1.2f);
            line.setColor(Orb3D.alpha(Color.WHITE, 0.95f));
            g.drawLine(qx + (hx - qx) * 0.3f, qy + (hy - qy) * 0.3f, hx, hy, line);
        }

        if (running) postInvalidateOnAnimation();
    }
}
