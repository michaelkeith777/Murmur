package com.zelvari.murmur;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Binder;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.util.Consumer;
import androidx.window.area.WindowAreaCapability;
import androidx.window.area.WindowAreaController;
import androidx.window.area.WindowAreaInfo;
import androidx.window.area.WindowAreaPresentationSessionCallback;
import androidx.window.area.WindowAreaSessionPresenter;
import androidx.window.java.area.WindowAreaControllerCallbackAdapter;

import java.util.List;

/**
 * Fold face-off: with the Fold open, the outside (cover) screen faces the other person and shows
 * his words in their language, while he reads theirs inside. Uses Android's rear display
 * presentation; on phones or moments where that isn't offered (folded, or not supported), the
 * screen falls back to a big "show them" card on the main screen.
 *
 * <p>Every call into the window library is guarded: it's new, and a phone without it simply
 * doesn't get the cover screen.
 */
final class FaceOff {
    interface Changed {
        void onFaceOffChanged();
    }

    private final Activity activity;
    private final Changed changed;
    private WindowAreaControllerCallbackAdapter adapter;
    private Consumer<List<WindowAreaInfo>> watcher;
    private volatile Binder rearToken;
    private WindowAreaSessionPresenter session;
    private TextView words, label;
    private String text = "", language = "";
    private boolean wanted;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.concurrent.Executor main = handler::post;

    FaceOff(Activity a, Changed changed) {
        this.activity = a;
        this.changed = changed;
    }

    /** Starts watching for the cover screen (call in onResume). */
    void watch() {
        try {
            adapter = new WindowAreaControllerCallbackAdapter(WindowAreaController.getOrCreate());
            watcher = infos -> {
                Binder found = null;
                for (WindowAreaInfo info : infos) {
                    WindowAreaCapability cap = info.getCapability(WindowAreaCapability.Operation.OPERATION_PRESENT_ON_AREA);
                    WindowAreaCapability.Status st = cap == null ? null : cap.getStatus();
                    if (WindowAreaCapability.Status.WINDOW_AREA_STATUS_AVAILABLE.equals(st)
                            || WindowAreaCapability.Status.WINDOW_AREA_STATUS_ACTIVE.equals(st)) {
                        found = info.getToken();
                    }
                }
                rearToken = found;
                if (found == null && session != null) session = null;
                changed.onFaceOffChanged();
            };
            adapter.addWindowAreaInfoListListener(main, watcher);
        } catch (Throwable t) {
            adapter = null;
            rearToken = null;
        }
    }

    /** Stops watching (call in onPause). Keeps a running cover-screen session. */
    void unwatch() {
        try {
            if (adapter != null && watcher != null) adapter.removeWindowAreaInfoListListener(watcher);
        } catch (Throwable ignored) {
        }
        adapter = null;
        watcher = null;
    }

    /** Whether the cover screen can show his words right now (the Fold is open). */
    boolean coverScreenReady() {
        return rearToken != null;
    }

    boolean onCoverScreen() {
        return session != null;
    }

    /** Shows his words on the cover screen. Returns false when it couldn't. */
    boolean start() {
        Binder token = rearToken;
        if (token == null) return false;
        wanted = true;
        try {
            WindowAreaController.getOrCreate().presentContentOnWindowArea(token, activity, main,
                    new WindowAreaPresentationSessionCallback() {
                        @Override public void onSessionStarted(WindowAreaSessionPresenter s) {
                            session = s;
                            try {
                                s.setContentView(view(s.getContext()));
                            } catch (Throwable t) {
                                session = null;
                            }
                            changed.onFaceOffChanged();
                        }

                        @Override public void onSessionEnded(Throwable t) {
                            session = null;
                            words = null;
                            label = null;
                            wanted = false;
                            changed.onFaceOffChanged();
                        }

                        @Override public void onContainerVisibilityChanged(boolean visible) {
                        }
                    });
            return true;
        } catch (Throwable t) {
            wanted = false;
            return false;
        }
    }

    void stop() {
        wanted = false;
        WindowAreaSessionPresenter s = session;
        session = null;
        words = null;
        label = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
        changed.onFaceOffChanged();
    }

    boolean wanted() {
        return wanted || session != null;
    }

    /** Updates what the other person reads. */
    void show(String text, String language) {
        this.text = text == null ? "" : text;
        this.language = language == null ? "" : language;
        if (words != null) paint();
    }

    private View view(android.content.Context c) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        int pad = Math.round(18 * c.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        box.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF0A1024, 0xFF060A16, 0xFF120826}));
        label = new TextView(c);
        label.setTextColor(0xFF22D3EE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        label.setGravity(Gravity.CENTER);
        words = new TextView(c);
        words.setTextColor(Color.WHITE);
        words.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        words.setGravity(Gravity.CENTER);
        words.setLineSpacing(0, 1.1f);
        box.addView(label);
        box.addView(words);
        paint();
        return box;
    }

    private void paint() {
        if (words == null) return;
        String t = text.isEmpty() ? "🎙 …" : text;
        words.setText(t);
        words.setTextSize(TypedValue.COMPLEX_UNIT_SP, bigText(t.length()));
        label.setText(language.isEmpty() ? "Murmur" : "Murmur · " + language);
    }

    /** Text size that fills the screen without spilling: big for a few words, smaller for a lot. */
    static float bigText(int chars) {
        if (chars <= 30) return 40;
        if (chars <= 70) return 32;
        if (chars <= 140) return 26;
        if (chars <= 240) return 21;
        return 18;
    }
}
