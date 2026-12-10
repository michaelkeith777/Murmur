package com.zelvari.murmur;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/**
 * The 123 key and the phone-style number pad (2.3.7): every key types what it says, the pad is
 * as tall as the letters on the Fold's cover and inside screens, and sliding across it never
 * starts a swipe word. Pictures of each layout go to app/build/pad-shots.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w900dp-h900dp-xxhdpi", application = android.app.Application.class)
public class PadTest {
    final List<String> log = new ArrayList<>();

    KeyboardView.Listener listener = new KeyboardView.Listener() {
        public void onKeyChar(String s) { log.add("char:" + s); }
        public void onKeySpace() { log.add("space"); }
        public void onKeyEnter() { log.add("enter"); }
        public void onKeyDelete() { log.add("del"); }
        public void onKeyShift() { log.add("shift"); }
        public void onKeyMode() { log.add("mode"); }
        public void onKeyPad() { log.add("pad"); }
        public void onKeySwitch() { log.add("switch"); }
        public void onKeyPicker() { log.add("picker"); }
        public void onKeyDotCom() { log.add("dotcom"); }
        public void onSwipeStart() { log.add("swipestart"); }
        public void onSwipe(float[] xs, float[] ys, int n) { log.add("swipe"); }
        public void onCursorMove(int dir) {}
        public void onDeleteSlide(int words) {}
        public void onDeleteSlideEnd(boolean commit) {}
    };

    KeyboardView make(int widthPx, boolean narrow, boolean numbers, int screenH) {
        KeyboardView k = new KeyboardView(RuntimeEnvironment.getApplication());
        k.setListener(listener);
        k.setSizing(narrow, 1f, numbers, screenH);
        lay(k, widthPx);
        return k;
    }

    void lay(KeyboardView k, int w) {
        k.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        k.layout(0, 0, w, k.getMeasuredHeight());
    }

    @SuppressWarnings("unchecked")
    List<Object> keys(KeyboardView k) throws Exception {
        Field f = KeyboardView.class.getDeclaredField("keys");
        f.setAccessible(true);
        return (List<Object>) f.get(k);
    }

    static Object field(Object o, String n) throws Exception {
        Field f = o.getClass().getDeclaredField(n);
        f.setAccessible(true);
        return f.get(o);
    }

    String describe(KeyboardView k) throws Exception {
        StringBuilder sb = new StringBuilder();
        int row = -1;
        for (Object key : keys(k)) {
            int r = (int) field(key, "row");
            if (r != row) { sb.append("\n  row ").append(r).append(":"); row = r; }
            android.graphics.RectF face = (android.graphics.RectF) field(key, "face");
            sb.append(" [").append(field(key, "label")).append(" ").append(Math.round(face.width())).append("x").append(Math.round(face.height())).append("]");
        }
        return sb.toString();
    }

    void tap(KeyboardView k, String label) throws Exception {
        for (Object key : keys(k)) {
            if (!label.equals(field(key, "label"))) continue;
            android.graphics.RectF face = (android.graphics.RectF) field(key, "face");
            long t = SystemClock.uptimeMillis();
            k.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, face.centerX(), face.centerY(), 0));
            k.onTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, face.centerX(), face.centerY(), 0));
            SystemClock.sleep(300);
            return;
        }
        fail("no key " + label);
    }

    static java.io.File shotFile(String name) {
        java.io.File dir = new java.io.File("build/pad-shots");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new java.io.File(dir, name + ".png");
    }

    void shot(KeyboardView k, String name) throws Exception {
        k.setColors(0xFF262A33, 0xFF1A1D24, 0xFF3A3F4B, 0xFFF2F3F5, 0xFF9AA0AC);
        k.setAccent(0xFF7C5CFF);
        Bitmap b = Bitmap.createBitmap(k.getWidth(), k.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFF12141A);
        k.draw(c);
        try (FileOutputStream o = new FileOutputStream(shotFile(name))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
    }

    void run(String name, int widthDp, boolean narrow, boolean numbers, int screenHdp) throws Exception {
        float d = RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density;
        int w = Math.round(widthDp * d);
        KeyboardView k = make(w, narrow, numbers, Math.round(screenHdp * d));
        int hLetters = k.getHeight();
        System.out.println(name + " letters " + hLetters + "px:" + describe(k));
        shot(k, name + "-letters");
        log.clear();
        tap(k, "123");
        assertEquals("pad", log.get(0));
        k.setPad(true);
        lay(k, w);
        System.out.println(name + " pad " + k.getHeight() + "px:" + describe(k));
        assertEquals("pad keeps the keyboard height", hLetters, k.getHeight(), 1);
        shot(k, name + "-pad");
        log.clear();
        for (String s : new String[]{"5", "5", "5", "1", "2", "3", "4", "+", "-", ".", "/", "*", "0", "#", "7", "8", "9", "6"}) tap(k, s);
        tap(k, "⌫");
        tap(k, "␣");
        tap(k, "⏎");
        tap(k, "ABC");
        System.out.println(name + " taps: " + log);
        assertEquals("[char:5, char:5, char:5, char:1, char:2, char:3, char:4, char:+, char:-, char:., char:/, char:*, char:0, char:#, char:7, char:8, char:9, char:6, del, space, enter, pad]", log.toString());
        // A slide across the digits must not start a swipe word.
        log.clear();
        List<Object> ks = keys(k);
        android.graphics.RectF a = (android.graphics.RectF) field(ks.get(1), "face");
        android.graphics.RectF z = (android.graphics.RectF) field(ks.get(3), "face");
        long t = SystemClock.uptimeMillis() + 1000;
        k.onTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, a.centerX(), a.centerY(), 0));
        k.onTouchEvent(MotionEvent.obtain(t, t + 100, MotionEvent.ACTION_MOVE, z.centerX(), z.centerY(), 0));
        k.onTouchEvent(MotionEvent.obtain(t, t + 200, MotionEvent.ACTION_UP, z.centerX(), z.centerY(), 0));
        assertFalse(log.toString(), log.contains("swipestart") || log.contains("swipe"));
        k.setPad(false);
        lay(k, w);
        assertEquals(hLetters, k.getHeight(), 1);
        // Address boxes keep their full bottom row, no 123 key.
        k.setAddress(1);
        assertFalse(describe(k).contains("[123 "));
        k.setAddress(0);
        assertTrue(describe(k).contains("[123 "));
        k.setSymbols(true);
        assertFalse(describe(k).contains("[123 "));
    }

    @Test public void coverScreen() throws Exception { run("cover", 344, true, true, 882); }
    @Test public void coverNoNumberRow() throws Exception { run("cover-nonum", 344, true, false, 882); }
    @Test public void insideScreen() throws Exception { run("inside", 600, false, true, 760); }
}
