package com.zelvari.murmur;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The holographic AI core (shared look with Zelvari Pilot). A geodesic wireframe sphere turns in true perspective, its near edges
 * bright and its far edges faint, with colors flowing from cyan through violet to magenta. Inside it a smaller frame
 * turns the other way round a pulsing plasma core, and two tilted rings of particles orbit the whole thing. Green and
 * red nodes on the frame mark what Pilot found, and {@link #hit} lights a flash and a ripple where a laser strikes.
 */
final class Orb3D {
    static final int GREEN = 0xFF39FF88, RED = 0xFFFF3B5C, CYAN = 0xFF22D3EE;
    private static final int[] SPECTRUM = {0xFF22D3EE, 0xFF38BDF8, 0xFF6D7CFF, 0xFFA855F7, 0xFFE046D6, 0xFFFF4F9A};
    private static final int DEPTHS = 6;
    private static final PorterDuffXfermode SCREEN = new PorterDuffXfermode(PorterDuff.Mode.SCREEN);
    private static final float CAM = 4.2f;

    private final float d;
    // the outer frame: vertices, edges, and per-frame turned positions
    private final float[] vx, vy, vz, tx, ty, tz, sx, sy;
    private final int[] edges;
    private final float[] edgeHue;
    // the inner frame
    private final float[] ix, iy, iz, isx, isy, itz;
    private final int[] iedges;
    private final int[] nodeKind;
    private int[] links = new int[0];
    // batches for drawLines: [hue][depth]
    private final float[][][] batch = new float[SPECTRUM.length][DEPTHS * 2][];
    private final int[][] batchN = new int[SPECTRUM.length][DEPTHS * 2];

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF box = new RectF();
    private float lastR = -1, lastCx, lastCy;
    private int lastRim;
    private RadialGradient haloS, glassS, rimS;

    /** The accent of the halo, the core and the first ring. */
    int rim = CYAN;
    /** How fast it turns, in radians a second. */
    float spinRate = 0.32f;
    /** 1 normal, up to 3 for a brighter glow (thinking, listening). */
    float halo = 1f;

    private static final int HITS = 10;
    private final float[] hx = new float[HITS], hy = new float[HITS], ht = new float[HITS];
    private final int[] hc = new int[HITS];
    int hitNext; // how many hits so far (tests read it)

    Orb3D(float density, int cells) {
        d = density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        // a small orb gets a lighter frame
        List<float[]> v = new ArrayList<>();
        List<int[]> f = new ArrayList<>();
        icosphere(cells < 90 ? 2 : 3, v, f);
        int n = v.size();
        vx = new float[n]; vy = new float[n]; vz = new float[n]; tx = new float[n]; ty = new float[n]; tz = new float[n]; sx = new float[n]; sy = new float[n];
        for (int i = 0; i < n; i++) { vx[i] = v.get(i)[0]; vy[i] = v.get(i)[1]; vz[i] = v.get(i)[2]; }
        edges = edgesOf(f);
        edgeHue = new float[edges.length / 2];
        for (int e = 0; e < edgeHue.length; e++) {
            int a = edges[e * 2], b = edges[e * 2 + 1];
            float y = (vy[a] + vy[b]) / 2, lon = (float) Math.atan2((vz[a] + vz[b]) / 2, (vx[a] + vx[b]) / 2);
            edgeHue[e] = ((y + 1) * 0.42f + (float) (Math.sin(lon * 2) * 0.08 + 0.08)) % 1f;
        }
        nodeKind = new int[n];
        for (int h = 0; h < SPECTRUM.length; h++) for (int k = 0; k < DEPTHS * 2; k++) batch[h][k] = new float[edges.length * 2 + 8];

        List<float[]> v2 = new ArrayList<>();
        List<int[]> f2 = new ArrayList<>();
        icosphere(1, v2, f2);
        int m = v2.size();
        ix = new float[m]; iy = new float[m]; iz = new float[m]; isx = new float[m]; isy = new float[m]; itz = new float[m];
        for (int i = 0; i < m; i++) { ix[i] = v2.get(i)[0]; iy[i] = v2.get(i)[1]; iz[i] = v2.get(i)[2]; }
        iedges = edgesOf(f2);
        Arrays.fill(ht, -99);
    }

    private static void icosphere(int subdiv, List<float[]> v, List<int[]> f) {
        float p = (float) ((1 + Math.sqrt(5)) / 2);
        float[][] base = {{-1, p, 0}, {1, p, 0}, {-1, -p, 0}, {1, -p, 0}, {0, -1, p}, {0, 1, p}, {0, -1, -p}, {0, 1, -p}, {p, 0, -1}, {p, 0, 1}, {-p, 0, -1}, {-p, 0, 1}};
        for (float[] b : base) v.add(norm(b[0], b[1], b[2]));
        int[][] tri = {{0, 11, 5}, {0, 5, 1}, {0, 1, 7}, {0, 7, 10}, {0, 10, 11}, {1, 5, 9}, {5, 11, 4}, {11, 10, 2}, {10, 7, 6}, {7, 1, 8},
                {3, 9, 4}, {3, 4, 2}, {3, 2, 6}, {3, 6, 8}, {3, 8, 9}, {4, 9, 5}, {2, 4, 11}, {6, 2, 10}, {8, 6, 7}, {9, 8, 1}};
        for (int[] t : tri) f.add(t);
        for (int s = 0; s < subdiv; s++) {
            java.util.Map<Long, Integer> mid = new java.util.HashMap<>();
            List<int[]> nf = new ArrayList<>();
            for (int[] t : f) {
                int a = mid(v, mid, t[0], t[1]), b = mid(v, mid, t[1], t[2]), c = mid(v, mid, t[2], t[0]);
                nf.add(new int[]{t[0], a, c}); nf.add(new int[]{t[1], b, a}); nf.add(new int[]{t[2], c, b}); nf.add(new int[]{a, b, c});
            }
            f.clear(); f.addAll(nf);
        }
    }

    private static int mid(List<float[]> v, java.util.Map<Long, Integer> cache, int a, int b) {
        long key = a < b ? ((long) a << 32) | b : ((long) b << 32) | a;
        Integer got = cache.get(key);
        if (got != null) return got;
        float[] p = v.get(a), q = v.get(b);
        v.add(norm(p[0] + q[0], p[1] + q[1], p[2] + q[2]));
        cache.put(key, v.size() - 1);
        return v.size() - 1;
    }

    private static float[] norm(float x, float y, float z) {
        float l = (float) Math.sqrt(x * x + y * y + z * z);
        return new float[]{x / l, y / l, z / l};
    }

    private static int[] edgesOf(List<int[]> f) {
        Set<Long> seen = new HashSet<>();
        List<Integer> out = new ArrayList<>();
        for (int[] t : f) for (int k = 0; k < 3; k++) {
            int a = t[k], b = t[(k + 1) % 3];
            long key = a < b ? ((long) a << 32) | b : ((long) b << 32) | a;
            if (seen.add(key)) { out.add(a); out.add(b); }
        }
        int[] e = new int[out.size()];
        for (int i = 0; i < e.length; i++) e[i] = out.get(i);
        return e;
    }

    /** Lights nodes on the frame: red for what needs him, green for everything else, joined to their nearest neighbours. */
    Orb3D setNodes(int red, int green) {
        red = Math.max(0, Math.min(red, 16));
        green = Math.max(0, Math.min(green, 26));
        Arrays.fill(nodeKind, 0);
        int n = nodeKind.length;
        java.util.Random rnd = new java.util.Random(11);
        int placed = 0, tries = 0;
        while (placed < red + green && tries++ < 3000) {
            int i = rnd.nextInt(n);
            if (nodeKind[i] != 0) continue;
            nodeKind[i] = placed < red ? 2 : 1;
            placed++;
        }
        List<Integer> nodes = new ArrayList<>();
        for (int i = 0; i < n; i++) if (nodeKind[i] != 0) nodes.add(i);
        List<int[]> l = new ArrayList<>();
        for (int a : nodes) {
            int b1 = -1, b2 = -1; float d1 = 9, d2 = 9;
            for (int b : nodes) {
                if (b == a) continue;
                float dx = vx[a] - vx[b], dy = vy[a] - vy[b], dz = vz[a] - vz[b], dd = dx * dx + dy * dy + dz * dz;
                if (dd < d1) { d2 = d1; b2 = b1; d1 = dd; b1 = b; } else if (dd < d2) { d2 = dd; b2 = b; }
            }
            if (b1 >= 0 && a < b1 && d1 < 0.8f) l.add(new int[]{a, b1});
            if (b2 >= 0 && a < b2 && d2 < 0.8f) l.add(new int[]{a, b2});
        }
        links = new int[l.size() * 2];
        for (int i = 0; i < l.size(); i++) { links[i * 2] = l.get(i)[0]; links[i * 2 + 1] = l.get(i)[1]; }
        return this;
    }

    /** A laser strikes the core: (dx, dy) is the direction on screen from its center toward the hit, t the time. */
    void hit(float dx, float dy, int color, float t) {
        float l = (float) Math.sqrt(dx * dx + dy * dy);
        if (l < 1e-4f) { dx = -1; dy = 0; l = 1; }
        int i = hitNext++ % HITS;
        hx[i] = dx / l; hy[i] = dy / l; hc[i] = color; ht[i] = t;
    }

    /** Where on screen a hit in direction (dx, dy) lands on an orb of radius R at (cx, cy); a laser aims here. */
    static void hitPoint(float dx, float dy, float cx, float cy, float R, float[] out) {
        float l = (float) Math.sqrt(dx * dx + dy * dy);
        if (l < 1e-4f) { dx = -1; dy = 0; l = 1; }
        float ex = dx / l * 0.82f, ey = dy / l * 0.82f, ez = (float) Math.sqrt(Math.max(0, 1 - ex * ex - ey * ey));
        float s = persp(ez);
        out[0] = cx + ex * R * s; out[1] = cy + ey * R * s;
    }

    void draw(Canvas g, float cx, float cy, float R, float t, float a) {
        if (R < d * 6 || a <= 0.01f) return;
        if (a < 0.99f) {
            int save = g.saveLayerAlpha(cx - R * 1.7f, cy - R * 1.7f, cx + R * 1.7f, cy + R * 1.7f, (int) (255 * a));
            paint(g, cx, cy, R, t);
            g.restoreToCount(save);
        } else paint(g, cx, cy, R, t);
    }

    static int alpha(int color, float a) {
        return Color.argb(Math.round(255 * Math.max(0f, Math.min(1f, a))), Color.red(color), Color.green(color), Color.blue(color));
    }

    private static float persp(float z) { return CAM / (CAM - z); }

    private void shaders(float cx, float cy, float R) {
        if (R == lastR && cx == lastCx && cy == lastCy && rim == lastRim) return;
        lastR = R; lastCx = cx; lastCy = cy; lastRim = rim;
        haloS = new RadialGradient(cx, cy, R * 1.6f, new int[]{alpha(rim, 0.22f), alpha(0xFFA855F7, 0.14f), alpha(0xFFE046D6, 0.06f), 0},
                new float[]{0.2f, 0.55f, 0.8f, 1f}, Shader.TileMode.CLAMP);
        glassS = new RadialGradient(cx, cy, R * 1.05f, new int[]{0x00000000, 0x10101840, 0x553020A0}, new float[]{0f, 0.75f, 1f}, Shader.TileMode.CLAMP);
        rimS = new RadialGradient(cx, cy, R * 1.12f, new int[]{0, 0, alpha(rim, 0.55f), 0}, new float[]{0f, 0.86f, 0.9f, 1f}, Shader.TileMode.CLAMP);
    }

    private void paint(Canvas g, float cx, float cy, float R, float t) {
        shaders(cx, cy, R);
        float spin = t * spinRate, tilt = 0.38f + 0.1f * (float) Math.sin(t * 0.31f);
        float cs = (float) Math.cos(spin), sn = (float) Math.sin(spin), ct = (float) Math.cos(tilt), st = (float) Math.sin(tilt);
        int n = vx.length;
        for (int i = 0; i < n; i++) {
            float x = vx[i] * cs + vz[i] * sn, z = -vx[i] * sn + vz[i] * cs, y = vy[i];
            tx[i] = x; ty[i] = y * ct - z * st; tz[i] = y * st + z * ct;
            float s = persp(tz[i]);
            sx[i] = cx + tx[i] * R * s; sy[i] = cy + ty[i] * R * s;
        }
        // inner frame turns the other way, faster, on another axis
        float ri = 0.5f, s2 = -t * spinRate * 1.6f, c2 = (float) Math.cos(s2), n2 = (float) Math.sin(s2), t2 = 0.9f, ct2 = (float) Math.cos(t2), st2 = (float) Math.sin(t2);
        for (int i = 0; i < ix.length; i++) {
            float x = ix[i] * c2 + iz[i] * n2, z = -ix[i] * n2 + iz[i] * c2, y = iy[i];
            float yy = y * ct2 - z * st2, zz = y * st2 + z * ct2;
            itz[i] = zz;
            float s = persp(zz * ri);
            isx[i] = cx + x * R * ri * s; isy[i] = cy + yy * R * ri * s;
        }
        float pulse = 0.5f + 0.5f * (float) Math.sin(t * 2.6f);

        // halo and glass
        fill.setShader(haloS);
        fill.setAlpha((int) (255 * Math.min(1f, 0.6f + 0.25f * halo)));
        g.drawCircle(cx, cy, R * 1.6f, fill);
        fill.setAlpha(255);
        fill.setShader(glassS);
        g.drawCircle(cx, cy, R * 1.05f, fill);
        fill.setShader(null);

        rings(g, cx, cy, R, t, false);
        frame(g, R, t, false);

        // the plasma core, glowing through everything
        fill.setXfermode(SCREEN);
        for (int k = 0; k < 5; k++) {
            float ang = t * (0.9f + k * 0.23f) + k * 1.3f;
            float br = R * (0.42f + 0.05f * k);
            float bx = cx + (float) Math.cos(ang) * R * 0.12f, by = cy + (float) Math.sin(ang * 1.2f) * R * 0.1f;
            int col = k == 0 ? rim : SPECTRUM[(k * 2 + 1) % SPECTRUM.length];
            fill.setShader(new RadialGradient(bx, by, br, new int[]{alpha(col, 0.7f), alpha(col, 0.25f), 0}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            g.drawCircle(bx, by, br, fill);
        }
        float cr = R * (0.27f + 0.04f * pulse) * (0.9f + 0.1f * halo);
        fill.setShader(new RadialGradient(cx, cy, cr, new int[]{0xFFFFFFFF, alpha(0xFFE9D5FF, 0.9f), alpha(rim, 0.5f), 0}, new float[]{0f, 0.25f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        g.drawCircle(cx, cy, cr, fill);
        fill.setShader(null);
        fill.setXfermode(null);
        // energy arcs round the core
        line.setStrokeWidth(Math.max(1f, R * 0.012f));
        for (int k = 0; k < 3; k++) {
            float rr = R * (0.26f + 0.05f * k);
            box.set(cx - rr, cy - rr * 0.55f, cx + rr, cy + rr * 0.55f);
            g.save();
            g.rotate((float) Math.toDegrees(t * (0.8f + k * 0.5f) * (k % 2 == 0 ? 1 : -1)) + k * 60, cx, cy);
            line.setColor(alpha(k == 1 ? 0xFFE046D6 : rim, 0.55f + 0.3f * pulse));
            g.drawArc(box, 0, 110, false, line);
            g.drawArc(box, 180, 70, false, line);
            g.restore();
        }

        // inner frame
        line.setStrokeWidth(Math.max(0.8f, R * 0.006f));
        for (int e = 0; e + 1 < iedges.length; e += 2) {
            int a = iedges[e], b = iedges[e + 1];
            float z = (itz[a] + itz[b]) / 2;
            line.setColor(alpha(z > 0 ? 0xFFC4B5FD : 0xFF8B5CF6, z > 0 ? 0.6f : 0.25f));
            g.drawLine(isx[a], isy[a], isx[b], isy[b], line);
        }

        frame(g, R, t, true);
        fill.setXfermode(SCREEN);
        fill.setShader(new RadialGradient(cx, cy, cr * 1.6f, new int[]{alpha(Color.WHITE, 0.55f), alpha(rim, 0.25f), 0}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        g.drawCircle(cx, cy, cr * 1.6f, fill);
        fill.setXfermode(null);
        fill.setShader(rimS);
        g.drawCircle(cx, cy, R * 1.12f, fill);
        fill.setShader(null);

        // links and nodes
        line.setStrokeWidth(Math.max(1f, R * 0.009f));
        for (int l = 0; l + 1 < links.length; l += 2) {
            int a = links[l], b = links[l + 1];
            line.setColor(alpha(nodeKind[a] == 2 || nodeKind[b] == 2 ? 0xFFFF8AA0 : GREEN, 0.75f));
            arc(g, cx, cy, R * 1.03f, R, tx[a], ty[a], tz[a], tx[b], ty[b], tz[b], 10);
        }
        for (int i = 0; i < n; i++) {
            if (nodeKind[i] == 0 || tz[i] < 0.02f) continue;
            int col = nodeKind[i] == 2 ? RED : GREEN;
            float vis = Math.min(1f, tz[i] * 4), pz = 0.7f + 0.3f * (float) Math.sin(t * 4 + i);
            float nr = R * 0.035f * persp(tz[i]);
            fill.setColor(alpha(col, 0.3f * vis * pz));
            g.drawCircle(sx[i], sy[i], nr * 2.6f, fill);
            fill.setColor(alpha(col, vis));
            g.drawCircle(sx[i], sy[i], nr, fill);
            fill.setColor(alpha(Color.WHITE, 0.9f * vis));
            g.drawCircle(sx[i] - nr * 0.3f, sy[i] - nr * 0.3f, nr * 0.35f, fill);
        }

        hits(g, cx, cy, R, t);
        rings(g, cx, cy, R, t, true);
    }

    /** The geodesic frame, batched by color and depth: near edges bright and thick, far edges faint and thin. */
    private void frame(Canvas g, float R, float t, boolean front) {
        for (int h = 0; h < SPECTRUM.length; h++) Arrays.fill(batchN[h], 0);
        float drift = t * 0.04f;
        for (int e = 0; e < edgeHue.length; e++) {
            int a = edges[e * 2], b = edges[e * 2 + 1];
            float z = (tz[a] + tz[b]) / 2;
            if ((z >= 0) != front) continue;
            float hu = (edgeHue[e] + drift) % 1f;
            int h = (int) (hu * SPECTRUM.length) % SPECTRUM.length;
            int k = Math.max(0, Math.min(DEPTHS * 2 - 1, (int) ((z + 1) / 2 * DEPTHS * 2)));
            float[] arr = batch[h][k];
            int c = batchN[h][k];
            arr[c] = sx[a]; arr[c + 1] = sy[a]; arr[c + 2] = sx[b]; arr[c + 3] = sy[b];
            batchN[h][k] = c + 4;
        }
        for (int k = 0; k < DEPTHS * 2; k++) {
            float f = (k + 0.5f) / (DEPTHS * 2); // 0 far .. 1 near
            float w = R * (0.003f + 0.009f * f * f);
            float al = front ? 0.22f + 0.5f * f * f : 0.05f + 0.12f * f;
            for (int h = 0; h < SPECTRUM.length; h++) {
                int c = batchN[h][k];
                if (c == 0) continue;
                if (front && f > 0.55f) { // a soft glow under the nearest edges
                    line.setStrokeWidth(Math.max(1f, w * 3.2f));
                    line.setColor(alpha(SPECTRUM[h], al * 0.18f));
                    g.drawLines(batch[h][k], 0, c, line);
                }
                line.setStrokeWidth(Math.max(0.7f, w));
                line.setColor(alpha(SPECTRUM[h], al));
                g.drawLines(batch[h][k], 0, c, line);
            }
        }
        if (front) {
            // vertices glint where the frame faces you
            for (int i = 0; i < tz.length; i++) {
                if (tz[i] < 0.55f || nodeKind[i] != 0) continue;
                float f = (tz[i] - 0.55f) / 0.45f;
                fill.setColor(alpha(Color.WHITE, 0.2f + 0.5f * f));
                g.drawCircle(sx[i], sy[i], Math.max(0.8f, R * (0.006f + 0.01f * f)), fill);
            }
        }
    }

    private void hits(Canvas g, float cx, float cy, float R, float t) {
        for (int h = 0; h < HITS; h++) {
            float age = t - ht[h];
            if (age < 0 || age > 1.1f) continue;
            float f = age / 1.1f;
            float ex = hx[h] * 0.82f, ey = hy[h] * 0.82f, ez = (float) Math.sqrt(Math.max(0, 1 - ex * ex - ey * ey));
            float s = persp(ez);
            float X = cx + ex * R * s, Y = cy + ey * R * s;
            if (age < 0.3f) {
                float fl = 1 - age / 0.3f;
                fill.setShader(new RadialGradient(X, Y, R * 0.38f, new int[]{alpha(Color.WHITE, 0.95f * fl), alpha(hc[h], 0.6f * fl), 0}, new float[]{0f, 0.3f, 1f}, Shader.TileMode.CLAMP));
                g.drawCircle(X, Y, R * 0.38f, fill);
                fill.setShader(null);
            }
            // light up the frame's vertices near the hit as the ripple passes
            float front = f * 1.1f;
            for (int i = 0; i < tz.length; i++) {
                if (tz[i] < 0) continue;
                float dist = (float) Math.sqrt((tx[i] - ex) * (tx[i] - ex) + (ty[i] - ey) * (ty[i] - ey) + (tz[i] - ez) * (tz[i] - ez));
                float b = Math.max(0, 1 - Math.abs(dist - front) * 5) * (1 - f);
                if (b < 0.05f) continue;
                fill.setColor(alpha(hc[h], 0.9f * b));
                g.drawCircle(sx[i], sy[i], R * 0.022f * (0.6f + b), fill);
            }
            for (int ring = 0; ring < 2; ring++) {
                float rf = f - ring * 0.18f;
                if (rf <= 0) continue;
                float rr = R * (0.06f + 0.5f * rf);
                line.setStrokeWidth(Math.max(1f, R * 0.025f * (1 - rf)));
                line.setColor(alpha(hc[h], 0.9f * (1 - rf)));
                float ang = (float) Math.toDegrees(Math.atan2(ey, ex));
                g.save();
                g.translate(X, Y);
                g.rotate(ang);
                box.set(-rr * Math.max(0.25f, ez), -rr, rr * Math.max(0.25f, ez), rr);
                g.drawOval(box, line);
                g.restore();
            }
        }
    }

    /** Two tilted rings of particles orbiting the core, drawn half behind it and half in front. */
    private void rings(Canvas g, float cx, float cy, float R, float t, boolean front) {
        for (int k = 0; k < 2; k++) {
            float rr = R * (k == 0 ? 1.3f : 1.46f);
            float incl = k == 0 ? 0.34f : -0.24f, rot = k == 0 ? -20 : 26;
            int col = k == 0 ? rim : 0xFFE046D6;
            float ci = (float) Math.cos(rot * Math.PI / 180), si = (float) Math.sin(rot * Math.PI / 180);
            float sinI = (float) Math.sin(incl), cosI = (float) Math.cos(incl);
            // a faint track
            int steps = 72;
            float lx = 0, ly = 0; boolean has = false;
            line.setStrokeWidth(Math.max(0.8f, R * 0.006f));
            for (int s = 0; s <= steps; s++) {
                double u = s * Math.PI * 2 / steps;
                float x = (float) Math.cos(u), z = (float) Math.sin(u);
                float y = z * sinI, zz = z * cosI;
                float X = x * ci - y * si, Y = x * si + y * ci, p = persp(zz * rr / R);
                float px = cx + X * rr * p, py = cy + Y * rr * p;
                if (has && (zz > 0) == front) {
                    line.setColor(alpha(col, front ? 0.28f : 0.1f));
                    g.drawLine(lx, ly, px, py, line);
                }
                lx = px; ly = py; has = true;
            }
            // the particles, in a few streams that thin out behind their leaders
            int parts = 54;
            float speed = k == 0 ? 0.55f : -0.4f;
            for (int q = 0; q < parts; q++) {
                double u = t * speed + q * Math.PI * 2 / parts + Math.sin(q * 7.1) * 0.05;
                float x = (float) Math.cos(u), z = (float) Math.sin(u);
                float y = z * sinI, zz = z * cosI;
                if ((zz > 0) != front) continue;
                float X = x * ci - y * si, Y = x * si + y * ci, p = persp(zz * rr / R);
                float jitter = 1 + 0.03f * (float) Math.sin(q * 3.7 + t * 2);
                float px = cx + X * rr * p * jitter, py = cy + Y * rr * p * jitter;
                float lead = (q % 9) / 9f; // 0 = leader of a stream
                float size = R * (0.006f + 0.014f * (1 - lead)) * p;
                float al = (front ? 1f : 0.4f) * (0.35f + 0.65f * (1 - lead));
                if (lead == 0) {
                    fill.setColor(alpha(col, 0.35f * al));
                    g.drawCircle(px, py, size * 3.5f, fill);
                }
                fill.setColor(alpha(lead < 0.25f ? Color.WHITE : col, al));
                g.drawCircle(px, py, Math.max(0.8f, size), fill);
            }
        }
    }

    private void arc(Canvas g, float cx, float cy, float rr, float R, float ax, float ay, float az, float bx, float by, float bz, int steps) {
        path.reset();
        boolean pen = false;
        for (int s = 0; s <= steps; s++) {
            float f = s / (float) steps;
            float x = ax + (bx - ax) * f, y = ay + (by - ay) * f, z = az + (bz - az) * f;
            float len = (float) Math.sqrt(x * x + y * y + z * z);
            if (len < 1e-4f) { pen = false; continue; }
            x /= len; y /= len; z /= len;
            if (z < 0.02f) { pen = false; continue; }
            float p = persp(z * rr / R);
            float X = cx + x * rr * p, Y = cy + y * rr * p;
            if (!pen) { path.moveTo(X, Y); pen = true; } else path.lineTo(X, Y);
        }
        g.drawPath(path, line);
    }
}
