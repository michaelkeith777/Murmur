package com.zelvari.murmur;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Listen mode's screen: one big button to start and stop, the holographic core while it hears
 * the room, and what people say in his language as large captions, newest at the bottom.
 * Folding or unfolding the phone redraws the layout without stopping anything.
 */
public class ListenActivity extends Activity implements ListenService.Watcher, FaceOff.Changed {
    private static final int REQ_MIC = 31;
    private static final int BG = 0xFF060A16, CARD = 0xFF0E1428, LINE = 0xFF1E2A47;
    private static final int CYAN = 0xFF22D3EE, VIOLET = 0xFFA855F7, MAGENTA = 0xFFE046D6;
    private static final int TEXT = 0xFFF1F5FF, DIM = 0xFF8C9AC0;
    /** A colour for each voice: Voice A, B, C… His own words are violet. */
    static final int[] VOICE_COLORS = {0xFF22D3EE, 0xFFFBBF24, 0xFF34D399, 0xFFF472B6, 0xFF60A5FA, 0xFFFB923C};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<Integer, View> rows = new HashMap<>();
    private LinearLayout list;
    private ScrollView scroll;
    private TextView empty, status, go, talk, speakBtn, fromChip, latestPill, offlineBtn, alertBtn, faceBtn;
    private FaceOff faceOff;
    /** The big "show them" card on this screen, when the cover screen can't be used. */
    private FrameLayout showThem;
    private TextView showWords, showLabel;
    private boolean showing, flipped;
    private FrameLayout rootView;
    private HoloCoreView core;
    private boolean wantStartAfterPermission;
    private int lastDone = -1;
    private String shownStatus = null;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(BG);
            getWindow().setNavigationBarColor(BG);
        }
        faceOff = new FaceOff(this, this);
        buildUi();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        // Folded or unfolded: a layout for the new screen, same captions, still listening.
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ListenService.watch(this);
        faceOff.watch();
        refresh();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ListenService.watch(null);
        faceOff.unwatch();
        ui.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) faceOff.stop();
        super.onDestroy();
    }

    @Override
    public void onFaceOffChanged() {
        runOnUiThread(this::refresh);
    }

    @Override
    public void onListenChanged() {
        runOnUiThread(this::refresh);
    }

    /** Status lines can change on a worker thread without a call; check a few times a second. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            paintStatus();
            ui.postDelayed(this, 400);
        }
    };

    // ---- layout ------------------------------------------------------------------------

    private void buildUi() {
        rows.clear();
        Configuration c = getResources().getConfiguration();
        boolean wide = c.screenWidthDp >= 600;
        boolean small = c.screenWidthDp < 400 || c.screenHeightDp < 560;

        FrameLayout root = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF0A1024, BG, 0xFF080616});
        root.setBackground(bg);

        core = new HoloCoreView(this);
        View top = topBar();
        status = text(small ? 13 : 14, DIM, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(12), dp(4), dp(12), dp(4));
        status.setMaxLines(2);

        go = text(small ? 19 : 21, Color.WHITE, true);
        go.setGravity(Gravity.CENTER);
        go.setLetterSpacing(0.04f);
        go.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (ListenService.listening) ListenService.stop(this);
            else startListening();
        });
        talk = text(small ? 17 : 19, Color.WHITE, true);
        talk.setGravity(Gravity.CENTER);
        talk.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            ListenService.talkBack();
            refresh();
        });
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.addView(go, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f);
        tlp.setMargins(dp(8), 0, 0, 0);
        buttons.addView(talk, tlp);

        View tools = toolRow(small);
        View tools2 = toolRow2(small);
        TextView notice = text(11.5f, 0xFF7C89AD, false);
        notice.setText("🔒 Audio is never recorded or saved. Text stays only on this screen unless you tap Save.");
        notice.setGravity(Gravity.CENTER);
        notice.setPadding(dp(10), dp(4), dp(10), dp(6));

        View captions = captionArea(small);

        if (wide) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            left.setPadding(dp(12), dp(8), dp(6), dp(10));
            left.addView(top);
            left.addView(core, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            left.addView(status);
            left.addView(buttons, buttonParams(64));
            left.addView(tools);
            left.addView(tools2);
            left.addView(notice);
            row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));
            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setPadding(dp(6), dp(12), dp(14), dp(12));
            right.addView(captions, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            row.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f));
            root.addView(row);
        } else {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(10), dp(6), dp(10), dp(10));
            col.addView(top);
            int coreH = Math.round(c.screenHeightDp * (small ? 0.22f : 0.27f));
            coreH = Math.max(110, Math.min(coreH, 280));
            col.addView(core, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(coreH)));
            col.addView(status);
            col.addView(captions, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            col.addView(notice);
            col.addView(tools);
            col.addView(tools2);
            col.addView(buttons, buttonParams(small ? 58 : 64));
            root.addView(col);
        }
        rootView = root;
        showThem = null;
        setContentView(root);
        if (showing) openShowThem();
        lastDone = -1;
        shownStatus = null;
        refresh();
    }

    private LinearLayout.LayoutParams buttonParams(int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h));
        lp.setMargins(dp(4), dp(6), dp(4), dp(2));
        return lp;
    }

    private View topBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(4), dp(2), dp(4));

        TextView title = text(19, TEXT, true);
        title.setText("Listen");
        title.setLetterSpacing(0.06f);
        bar.addView(title);

        fromChip = text(13, TEXT, true);
        fromChip.setGravity(Gravity.CENTER);
        fromChip.setPadding(dp(12), 0, dp(12), 0);
        fromChip.setBackground(stroke(0x221E293B, CYAN, 16));
        fromChip.setSingleLine(true);
        fromChip.setEllipsize(TextUtils.TruncateAt.END);
        fromChip.setOnClickListener(v -> pickLanguage());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1);
        lp.setMargins(dp(12), 0, dp(8), 0);
        bar.addView(fromChip, lp);

        TextView close = text(18, DIM, true);
        close.setText("✕");
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(v -> finish());
        bar.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
        return bar;
    }

    private View toolRow(boolean small) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, dp(2), 0, dp(2));
        speakBtn = tool(row, "", v -> toggleSpeak(), 1.6f);
        tool(row, "A−", v -> textSize(-2), 0.8f);
        tool(row, "A+", v -> textSize(2), 0.8f);
        tool(row, small ? "💾" : "💾 Save", v -> save(), small ? 0.8f : 1.2f);
        tool(row, small ? "🗑" : "🗑 Clear", v -> clearAll(), small ? 0.8f : 1.2f);
        return row;
    }

    private View toolRow2(boolean small) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, dp(4), 0, dp(2));
        tool(row, small ? "❓" : "❓ Ask", v -> askTheRoom(), 1f);
        tool(row, small ? "📝" : "📝 Recap", v -> recap(), 1.1f);
        alertBtn = tool(row, "🔔", v -> alertSettings(), 0.8f);
        offlineBtn = tool(row, small ? "✈" : "✈ Offline", v -> offlineSettings(), small ? 0.8f : 1.1f);
        faceBtn = tool(row, small ? "⇆" : "⇆ Show them", v -> faceOffTapped(), small ? 0.8f : 1.4f);
        return row;
    }

    private TextView tool(LinearLayout row, String label, View.OnClickListener click, float weight) {
        TextView b = text(13.5f, TEXT, true);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setBackground(stroke(CARD, LINE, 14));
        b.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            click.onClick(v);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), weight);
        lp.setMargins(dp(3), 0, dp(3), 0);
        row.addView(b, lp);
        return b;
    }

    private View captionArea(boolean small) {
        FrameLayout box = new FrameLayout(this);
        box.setBackground(stroke(0x99091024, LINE, 20));

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(24));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(small ? 12 : 16), dp(10), dp(small ? 12 : 16), dp(14));
        scroll.addView(list);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> paintLatestPill());
        box.addView(scroll);

        empty = text(small ? 16 : 18, DIM, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(16), dp(24), dp(16));
        empty.setText("Tap Start. Murmur hears the room and shows what people say in "
                + Translate.mine(this) + ", a sentence or so at a time.\n\nKeep the phone face up between the people talking. Tap any line to have it explained.");
        box.addView(empty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        latestPill = text(13, Color.WHITE, true);
        latestPill.setText("↓ Latest");
        latestPill.setPadding(dp(14), dp(6), dp(14), dp(6));
        latestPill.setBackground(fill(0xE60891B2, 16));
        latestPill.setOnClickListener(v -> scroll.fullScroll(View.FOCUS_DOWN));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(10);
        box.addView(latestPill, lp);
        latestPill.setVisibility(View.GONE);
        return box;
    }

    // ---- showing what's happening --------------------------------------------------------

    private void refresh() {
        if (list == null) return;
        boolean live = ListenService.listening;
        boolean narrow = getResources().getConfiguration().screenWidthDp < 400;
        go.setText(live ? (narrow ? "■  Stop" : "■   Stop") : "▶   Start listening");
        go.setBackground(live ? gradient(0xFFDC2626, 0xFFE046D6, 22) : gradient(CYAN, VIOLET, 22));
        talk.setVisibility(live ? View.VISIBLE : View.GONE);
        int ts = ListenService.talkState;
        String theirs = ListenService.answerLanguage(this);
        if (ts == ListenService.TALK_HEARING) {
            talk.setText("✓  Done talking");
            talk.setBackground(gradient(0xFF7C3AED, 0xFFE046D6, 22));
        } else if (ts == ListenService.TALK_SENDING) {
            talk.setText("…  Translating");
            talk.setBackground(stroke(CARD, VIOLET, 22));
        } else {
            talk.setText(narrow ? "🗣 Talk back" : "🗣  Talk back in " + theirs);
            talk.setBackground(stroke(0x337C3AED, VIOLET, 22));
        }
        talk.setSingleLine(true);
        talk.setEllipsize(TextUtils.TruncateAt.END);
        talk.setPadding(dp(8), 0, dp(8), 0);
        if (live) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String from = Prefs.get(this, Prefs.LISTEN_FROM, "");
        fromChip.setText((from.isEmpty() ? "🌐 Any language" : "🌐 " + from) + "  →  " + Translate.mine(this) + " ▾");
        boolean speak = Prefs.flag(this, Prefs.LISTEN_SPEAK, false);
        speakBtn.setText(speak ? "🔊 Read aloud" : "🔇 Read aloud");
        speakBtn.setBackground(speak ? stroke(0x3322D3EE, CYAN, 14) : stroke(CARD, LINE, 14));
        boolean alerts = Prefs.flag(this, Prefs.LISTEN_ALERTS_ON, true);
        alertBtn.setText(alerts ? "🔔" : "🔕");
        alertBtn.setBackground(alerts ? stroke(0x33E046D6, MAGENTA, 14) : stroke(CARD, LINE, 14));
        boolean off = Prefs.flag(this, Prefs.LISTEN_OFFLINE, false) || ListenService.offlineEngine;
        offlineBtn.setBackground(off ? stroke(0x3360A5FA, 0xFF60A5FA, 14) : stroke(CARD, LINE, 14));
        boolean face = faceOff.onCoverScreen() || showing;
        faceBtn.setBackground(face ? stroke(0x33A855F7, VIOLET, 14) : stroke(CARD, LINE, 14));
        faceOff.show(ListenService.outText, ListenService.outLanguage);
        paintShowThem();

        paintCaptions();
        paintStatus();
    }

    private void paintCaptions() {
        List<ListenService.Caption> caps;
        synchronized (ListenService.CAPTIONS) {
            caps = new ArrayList<>(ListenService.CAPTIONS);
        }
        boolean atBottom = nearBottom();
        java.util.HashSet<Integer> keep = new java.util.HashSet<>();
        int newestDone = -1;
        for (ListenService.Caption cap : caps) {
            keep.add(cap.id);
            if (cap.state == ListenService.Caption.DONE && !cap.mine) newestDone = cap.id;
        }
        // Drop rows whose captions are gone.
        for (java.util.Iterator<Map.Entry<Integer, View>> it = rows.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, View> e = it.next();
            if (!keep.contains(e.getKey())) {
                list.removeView(e.getValue());
                it.remove();
            }
        }
        int index = 0;
        for (ListenService.Caption cap : caps) {
            View row = rows.get(cap.id);
            if (row == null) {
                row = makeRow(cap);
                rows.put(cap.id, row);
                list.addView(row, index);
            }
            fillRow(row, cap, cap.id == newestDone || cap.state != ListenService.Caption.DONE);
            index++;
        }
        empty.setVisibility(caps.isEmpty() ? View.VISIBLE : View.GONE);
        if (newestDone > lastDone) {
            if (lastDone >= 0 && core != null) core.burst();
            lastDone = newestDone;
        }
        if (atBottom) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        paintLatestPill();
    }

    private View makeRow(ListenService.Caption cap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(2), dp(8), dp(2), dp(10));
        View bar = new View(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(4), ViewGroup.LayoutParams.MATCH_PARENT);
        blp.setMargins(0, dp(2), dp(10), dp(2));
        row.addView(bar, blp);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        TextView who = text(12.5f, DIM, true);
        who.setLetterSpacing(0.03f);
        TextView main = text(size(), TEXT, true);
        main.setTextIsSelectable(false);
        main.setLineSpacing(0, 1.12f);
        TextView meta = text(13, DIM, false);
        meta.setPadding(0, dp(3), 0, 0);
        body.addView(who);
        body.addView(main);
        body.addView(meta);
        row.addView(body, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setTag(new View[]{main, meta, who, bar});
        row.setOnClickListener(v -> {
            if (cap.state == ListenService.Caption.MISSED && !cap.original.isEmpty() && !cap.mine) {
                ListenService.retry(this, cap);
            } else if (cap.state == ListenService.Caption.DONE && !cap.mine) {
                explain(cap);
            }
        });
        return row;
    }

    private void fillRow(View row, ListenService.Caption cap, boolean newest) {
        View[] t = (View[]) row.getTag();
        TextView main = (TextView) t[0], meta = (TextView) t[1], who = (TextView) t[2];
        View bar = t[3];
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, size());
        String tag = cap.language.isEmpty() ? "" : ListenAudio.languageTag(cap.language, Translate.LANGUAGES);
        int color = cap.mine ? VIOLET : cap.speaker >= 0 ? VOICE_COLORS[cap.speaker % VOICE_COLORS.length] : 0xFF334165;
        boolean showVoices = ListenService.voicesSeen >= 2;
        bar.setBackground(fill(cap.mine || (showVoices && cap.speaker >= 0) ? color : 0xFF1E2A47, 2));
        if (cap.mine) {
            who.setText("YOU  →  " + cap.language.toUpperCase(Locale.ROOT));
            who.setTextColor(VIOLET);
        } else if (showVoices && cap.speaker >= 0) {
            who.setText(ListenAudio.voiceLabel(cap.speaker).toUpperCase(Locale.ROOT));
            who.setTextColor(color);
        } else {
            who.setText("");
        }
        who.setVisibility(who.getText().length() == 0 ? View.GONE : View.VISIBLE);

        if (cap.mine) {
            // His own words: what he said, and what the room heard.
            if (cap.state == ListenService.Caption.DONE) {
                main.setText(cap.english);
                main.setTextColor(0xFFE9D5FF);
                meta.setText(time(cap.at) + "  ·  You said: " + cap.original);
            } else {
                main.setText(cap.original);
                main.setTextColor(0xFFFBBF24);
                meta.setText(time(cap.at) + "  ·  ⚠ Couldn't translate this one");
            }
        } else {
            switch (cap.state) {
                case ListenService.Caption.HEARING:
                    if (cap.original.isEmpty()) {
                        main.setText("• • •");
                        main.setTextColor(CYAN);
                    } else {
                        main.setText(cap.original);
                        main.setTextColor(0xFF6E7BA3);
                    }
                    meta.setText("Hearing…");
                    break;
                case ListenService.Caption.TRANSLATING:
                    main.setText(cap.original);
                    main.setTextColor(0xFF6E7BA3);
                    meta.setText(tag + "  ·  Translating…");
                    break;
                case ListenService.Caption.MISSED:
                    if (cap.original.isEmpty()) {
                        main.setText("⚠ Missed a part (no connection)");
                        meta.setText("");
                    } else {
                        main.setText(cap.original);
                        meta.setText(tag + "  ·  ⚠ Couldn't translate. Tap to try again");
                    }
                    main.setTextColor(0xFFFBBF24);
                    break;
                default:
                    main.setText(cap.english);
                    main.setTextColor(newest ? TEXT : 0xFFC3CCE6);
                    boolean same = cap.language.equalsIgnoreCase(Translate.mine(this));
                    meta.setText(same ? tag + "  ·  " + time(cap.at) : tag + "  ·  " + time(cap.at) + "  ·  " + cap.original);
                    break;
            }
        }
        meta.setVisibility(meta.getText().length() == 0 ? View.GONE : View.VISIBLE);
        meta.setMaxLines(newest ? 4 : 2);
        meta.setEllipsize(TextUtils.TruncateAt.END);
    }

    private boolean nearBottom() {
        if (scroll == null || list == null) return true;
        int bottom = list.getHeight() - scroll.getHeight() - scroll.getScrollY();
        return bottom < dp(120);
    }

    private void paintLatestPill() {
        if (latestPill == null) return;
        boolean show = list.getChildCount() > 0 && !nearBottom();
        latestPill.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void paintStatus() {
        if (status == null) return;
        String s = ListenService.status;
        boolean problem = ListenService.statusIsProblem;
        if (ListenService.listening && ListenService.talkState == ListenService.TALK_HEARING) {
            s = "🗣 Go ahead, say it in " + Translate.mine(this) + ". It's said out loud in "
                    + ListenService.answerLanguage(this) + ". Tap Done when you finish.";
            problem = false;
        } else if (ListenService.listening && !problem) {
            if (ListenService.hearingSomeone()) s = "Hearing someone…";
            else if (s.isEmpty() || s.equals("Listening")) s = "Listening · audio isn't recorded";
            if (faceOff.onCoverScreen()) s += "\n⇆ Your words show on the outside screen";
            if (Prefs.flag(this, Prefs.LISTEN_SPEAK, false) && !ListenService.earbuds(this)) {
                s += "\nReading aloud on the speaker pauses listening. Earbuds let it do both.";
            }
        }
        if (s == null) s = "";
        if (s.equals(shownStatus)) return;
        shownStatus = s;
        status.setText(s);
        status.setTextColor(problem ? 0xFFFBBF24 : ListenService.listening ? CYAN : DIM);
        status.setVisibility(s.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    // ---- actions -----------------------------------------------------------------------

    private void startListening() {
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !Prefs.flag(this, "listen_asked_notes", false)) {
            // Only asked once: the notification is how he stops it from anywhere, but it's optional.
            need.add(Manifest.permission.POST_NOTIFICATIONS);
            Prefs.sp(this).edit().putBoolean("listen_asked_notes", true).apply();
        }
        if (!need.isEmpty()) {
            wantStartAfterPermission = true;
            requestPermissions(need.toArray(new String[0]), REQ_MIC);
            return;
        }
        if (Prefs.get(this, Prefs.API_KEY, "").isEmpty()) {
            ListenService.status = "Add your API key in Murmur's settings first";
            ListenService.statusIsProblem = true;
            paintStatus();
            return;
        }
        ListenService.status = "Starting…";
        ListenService.statusIsProblem = false;
        try {
            ListenService.start(this);
        } catch (RuntimeException e) {
            ListenService.status = "Couldn't start listening. Try again";
            ListenService.statusIsProblem = true;
        }
        paintStatus();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_MIC) return;
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (mic && wantStartAfterPermission) {
            wantStartAfterPermission = false;
            startListening();
        } else if (!mic) {
            wantStartAfterPermission = false;
            if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                new AlertDialog.Builder(this)
                        .setTitle("Microphone is off for Murmur")
                        .setMessage("Listen mode needs the microphone to hear the room. Turn it on in Murmur's app settings under Permissions.")
                        .setPositiveButton("Open settings", (d, w) -> {
                            try {
                                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", getPackageName(), null)));
                            } catch (RuntimeException ignored) {
                            }
                        })
                        .setNegativeButton("Not now", null)
                        .show();
            } else {
                ListenService.status = "Listen mode needs the microphone";
                ListenService.statusIsProblem = true;
                paintStatus();
            }
        }
    }

    private void pickLanguage() {
        String mine = Translate.mine(this);
        List<String> names = new ArrayList<>();
        names.add("Any language (detect it)");
        for (String[] l : Translate.LANGUAGES) if (!l[0].equals(mine)) names.add(l[0]);
        new AlertDialog.Builder(this)
                .setTitle("What are they speaking?")
                .setItems(names.toArray(new String[0]), (d, i) -> {
                    Prefs.sp(this).edit().putString(Prefs.LISTEN_FROM, i == 0 ? "" : names.get(i)).apply();
                    refresh();
                })
                .show();
    }

    private void toggleSpeak() {
        boolean on = !Prefs.flag(this, Prefs.LISTEN_SPEAK, false);
        Prefs.sp(this).edit().putBoolean(Prefs.LISTEN_SPEAK, on).apply();
        if (!on) ListenService.stopSpeaking();
        shownStatus = null;
        refresh();
    }

    private float size() {
        return Prefs.sp(this).getInt(Prefs.LISTEN_SIZE, 24);
    }

    private void textSize(int by) {
        int s = Math.max(16, Math.min(40, Math.round(size()) + by));
        Prefs.sp(this).edit().putInt(Prefs.LISTEN_SIZE, s).apply();
        paintCaptions();
    }

    private void clearAll() {
        boolean any;
        synchronized (ListenService.CAPTIONS) {
            any = !ListenService.CAPTIONS.isEmpty();
        }
        if (!any) return;
        new AlertDialog.Builder(this)
                .setMessage("Clear everything on the screen? Nothing was saved unless you tapped Save.")
                .setPositiveButton("Clear", (d, w) -> {
                    ListenService.clearCaptions();
                    lastDone = -1;
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---- explain, ask, recap ------------------------------------------------------------

    /** Runs an AI request off the main thread, showing a small waiting dialog, then the answer. */
    private interface AiJob {
        String run(String base, String key, String model) throws java.io.IOException;
    }

    private void aiDialog(String title, String waiting, AiJob job) {
        String key = Prefs.get(this, Prefs.API_KEY, "");
        if (key.isEmpty()) {
            new AlertDialog.Builder(this).setTitle(title).setMessage("Add your API key in Murmur's settings first.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        String b = Prefs.get(this, Prefs.BASE_URL, Prefs.DEF_BASE_URL);
        String base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        String model = Prefs.get(this, Prefs.LLM_MODEL, Prefs.DEF_LLM_MODEL);
        TextView body = text(17, TEXT, false);
        body.setPadding(dp(22), dp(14), dp(22), dp(6));
        body.setLineSpacing(0, 1.15f);
        body.setTextIsSelectable(true);
        body.setText(waiting);
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(title).setView(sv)
                .setPositiveButton("Done", null).show();
        Executors.newSingleThreadExecutor().execute(() -> {
            String out;
            try {
                out = job.run(base, key, model);
                if (out == null || out.trim().isEmpty()) out = "Nothing to say about that one.";
            } catch (java.io.IOException e) {
                out = "Couldn't reach the AI. " + (e.getMessage() == null ? "Check your connection." : e.getMessage());
            }
            final String answer = out.trim();
            ui.post(() -> {
                if (d.isShowing()) body.setText(answer);
            });
        });
    }

    /** Taps on a line: what it really means (slang, idioms, tone, the joke). */
    private void explain(ListenService.Caption cap) {
        List<ListenService.Caption> caps = snapshot();
        StringBuilder earlier = new StringBuilder();
        int at = caps.indexOf(cap);
        for (int i = Math.max(0, at - 4); i < at; i++) {
            ListenService.Caption c = caps.get(i);
            if (c.state == ListenService.Caption.DONE) earlier.append(c.mine ? c.english : c.original).append('\n');
        }
        String mine = Translate.mine(this);
        String said = cap.original, english = cap.english, lang = cap.language;
        aiDialog("Explain that", "“" + english + "”\n\nLooking into it…",
                (base, key, model) -> "“" + english + "”\n\n"
                        + AiClient.explain(base, key, model, said, english, lang, earlier.toString().trim(), mine));
    }

    /** Asks a question about what's been said ("what time did they say?"). */
    private void askTheRoom() {
        String transcript = forAi(snapshot());
        if (transcript.isEmpty()) {
            note("Start listening first. Ask works on what's been said.");
            return;
        }
        EditText q = new EditText(this);
        q.setHint("What time did they say we're meeting?");
        q.setSingleLine(false);
        q.setMaxLines(3);
        q.setImeOptions(EditorInfo.IME_ACTION_DONE);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(q);
        new AlertDialog.Builder(this)
                .setTitle("Ask about the conversation")
                .setMessage("Answered only from what's been said so far.")
                .setView(box)
                .setPositiveButton("Ask", (d, w) -> {
                    String question = q.getText().toString().trim();
                    if (question.isEmpty()) return;
                    String mine = Translate.mine(this);
                    aiDialog("❓ " + question, "Reading the conversation…",
                            (base, key, model) -> AiClient.ask(base, key, model, transcript, question, mine));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** One tap: what was talked about and what was agreed. */
    private void recap() {
        String transcript = forAi(snapshot());
        if (transcript.isEmpty()) {
            note("Nothing to sum up yet.");
            return;
        }
        String mine = Translate.mine(this);
        aiDialog("📝 Recap", "Summing it up…", (base, key, model) -> AiClient.recap(base, key, model, transcript, mine));
    }

    /** The conversation as the AI reads it: times, who spoke, and the translated words. Newest kept. */
    static String forAi(List<ListenService.Caption> caps) {
        StringBuilder b = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("h:mm", Locale.US);
        boolean voices = ListenService.voicesSeen >= 2;
        for (ListenService.Caption c : caps) {
            if (c.state != ListenService.Caption.DONE) continue;
            b.append('[').append(f.format(new Date(c.at))).append("] ");
            if (c.mine) b.append("You: ").append(c.original);
            else {
                if (voices && c.speaker >= 0) b.append(ListenAudio.voiceLabel(c.speaker)).append(": ");
                b.append(c.english);
            }
            b.append('\n');
        }
        String t = b.toString().trim();
        // Keep it to the latest ~12,000 characters (about the last hour of talk).
        return t.length() > 12000 ? t.substring(t.length() - 12000) : t;
    }

    private List<ListenService.Caption> snapshot() {
        synchronized (ListenService.CAPTIONS) {
            return new ArrayList<>(ListenService.CAPTIONS);
        }
    }

    private void note(String message) {
        ListenService.status = message;
        ListenService.statusIsProblem = false;
        shownStatus = null;
        paintStatus();
    }

    // ---- name alerts ----------------------------------------------------------------

    private void alertSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText words = new EditText(this);
        words.setText(Prefs.get(this, Prefs.LISTEN_ALERTS, Prefs.DEF_LISTEN_ALERTS));
        words.setHint("Michael, Mike, meeting");
        box.addView(words);
        TextView how = text(13, 0xFF6B7280, false);
        how.setText("Your phone and Galaxy Watch buzz when someone says one of these, in any language. "
                + "For the watch, allow Murmur's notifications in the Galaxy Wearable app.");
        how.setPadding(dp(4), dp(8), dp(4), 0);
        box.addView(how);
        boolean on = Prefs.flag(this, Prefs.LISTEN_ALERTS_ON, true);
        new AlertDialog.Builder(this)
                .setTitle("🔔 Buzz me when someone says…")
                .setView(box)
                .setPositiveButton(on ? "Save" : "Save and turn on", (d, w) -> {
                    String v = words.getText().toString().trim();
                    Prefs.sp(this).edit().putString(Prefs.LISTEN_ALERTS, v.isEmpty() ? Prefs.DEF_LISTEN_ALERTS : v)
                            .putBoolean(Prefs.LISTEN_ALERTS_ON, true).apply();
                    refresh();
                })
                .setNeutralButton(on ? "Turn off" : "Keep off", (d, w) -> {
                    Prefs.sp(this).edit().putBoolean(Prefs.LISTEN_ALERTS_ON, false).apply();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---- offline mode ------------------------------------------------------------------

    private void offlineSettings() {
        String from = Prefs.get(this, Prefs.LISTEN_FROM, "");
        String mine = Translate.mine(this);
        boolean on = Prefs.flag(this, Prefs.LISTEN_OFFLINE, false);
        String ready = Prefs.get(this, Prefs.LISTEN_OFFLINE_READY, "");
        if (from.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("✈ Offline mode")
                    .setMessage("Offline mode works with no signal, using this phone's own speech recognition and "
                            + "translator. It needs to know the language first: pick what they're speaking.")
                    .setPositiveButton("Pick language", (d, w) -> pickLanguage())
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        boolean packs = from.equals(ready);
        String msg = "Uses this phone's own speech recognition and translator, so it works on a plane or with no "
                + "signal. It's a bit less accurate than online, and Ask, Recap and Explain need signal.\n\n"
                + (packs ? "✓ " + from + " ↔ " + mine + " packs are on this phone."
                : "First, while you have signal, download the " + from + " ↔ " + mine + " packs (about 30–60 MB).")
                + "\n\nWith the packs downloaded, Murmur also switches to offline by itself when the signal drops, "
                + "and back when it returns.";
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("✈ Offline mode").setMessage(msg);
        if (!packs) b.setPositiveButton("Download packs", (d, w) -> preparePacks(from, mine));
        else b.setPositiveButton(on ? "Turn off" : "Use offline now", (d, w) -> {
            ListenService.setOffline(this, !on);
            refresh();
        });
        if (packs) b.setNeutralButton("Refresh packs", (d, w) -> preparePacks(from, mine));
        b.setNegativeButton("Close", null).show();
    }

    private void preparePacks(String from, String mine) {
        TextView body = text(16, TEXT, false);
        body.setPadding(dp(22), dp(14), dp(22), dp(6));
        AlertDialog d = new AlertDialog.Builder(this).setTitle("✈ Getting offline packs").setView(body)
                .setPositiveButton("OK", null).show();
        ListenOffline.prepare(this, from, mine, new ListenOffline.Prep() {
            @Override public void onStep(String message) {
                body.setText(message);
            }

            @Override public void onDone(boolean ok, String message) {
                if (ok) Prefs.sp(ListenActivity.this).edit().putString(Prefs.LISTEN_OFFLINE_READY, from).apply();
                body.setText(ok ? "✓ " + message + "\n\nTap ✈ Offline again to use it now, or keep listening "
                        + "online and it takes over when the signal drops." : "⚠ " + message);
                if (!d.isShowing()) note(ok ? "✈ Offline packs ready for " + from : message);
                refresh();
            }
        });
    }

    // ---- face-off: his words for the other person ------------------------------------------

    private void faceOffTapped() {
        if (faceOff.onCoverScreen()) {
            faceOff.stop();
        } else if (showing) {
            closeShowThem();
        } else if (faceOff.coverScreenReady() && faceOff.start()) {
            note("⇆ Your words show on the outside screen. Tap Talk back to speak.");
        } else {
            // Folded, or this phone doesn't offer the outside screen: a big card to show them instead.
            showing = true;
            openShowThem();
        }
        refresh();
    }

    private void openShowThem() {
        if (rootView == null) return;
        if (showThem != null) rootView.removeView(showThem);
        showThem = new FrameLayout(this);
        showThem.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF0A1024, 0xFF060A16, 0xFF120826}));
        showThem.setClickable(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(22), dp(22), dp(22), dp(22));
        showLabel = text(15, CYAN, true);
        showLabel.setGravity(Gravity.CENTER);
        showWords = text(36, Color.WHITE, true);
        showWords.setGravity(Gravity.CENTER);
        showWords.setLineSpacing(0, 1.1f);
        col.addView(showLabel);
        col.addView(showWords);
        showThem.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(12), dp(12), dp(12), dp(16));
        TextView flip = text(15, TEXT, true);
        flip.setText("↻ Flip");
        flip.setGravity(Gravity.CENTER);
        flip.setBackground(stroke(CARD, LINE, 18));
        flip.setOnClickListener(v -> {
            flipped = !flipped;
            paintShowThem();
        });
        TextView speakNow = text(15, Color.WHITE, true);
        speakNow.setText("🗣 Talk back");
        speakNow.setGravity(Gravity.CENTER);
        speakNow.setBackground(gradient(0xFF7C3AED, 0xFFE046D6, 18));
        speakNow.setOnClickListener(v -> {
            if (!ListenService.listening) {
                note("Tap Start first, then Talk back.");
                closeShowThem();
                return;
            }
            ListenService.talkBack();
            refresh();
        });
        TextView close = text(15, TEXT, true);
        close.setText("✕ Close");
        close.setGravity(Gravity.CENTER);
        close.setBackground(stroke(CARD, LINE, 18));
        close.setOnClickListener(v -> {
            closeShowThem();
            refresh();
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(50), 1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(50), 1.4f);
        lp2.setMargins(dp(8), 0, dp(8), 0);
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, dp(50), 1);
        bar.addView(flip, lp1);
        bar.addView(speakNow, lp2);
        bar.addView(close, lp3);
        showThem.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        rootView.addView(showThem, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        paintShowThem();
    }

    private void paintShowThem() {
        if (showThem == null || showWords == null) return;
        String theirs = ListenService.outText.isEmpty() ? ListenService.answerLanguage(this) : ListenService.outLanguage;
        String words = ListenService.outText;
        int ts = ListenService.talkState;
        if (ts == ListenService.TALK_HEARING) words = "🎙 …";
        else if (words.isEmpty()) words = "🗣";
        showWords.setText(words);
        showWords.setTextSize(TypedValue.COMPLEX_UNIT_SP, FaceOff.bigText(words.length()));
        showLabel.setText(ListenService.outText.isEmpty()
                ? "Tap Talk back and speak " + Translate.mine(this) + ". They read it here in " + theirs + "."
                : "Murmur · " + theirs);
        // Flipped so the person across the table reads it the right way up.
        View col = (View) showWords.getParent();
        col.setRotation(flipped ? 180 : 0);
    }

    private void closeShowThem() {
        showing = false;
        if (showThem != null && rootView != null) rootView.removeView(showThem);
        showThem = null;
        showWords = null;
        showLabel = null;
    }

    @Override
    public void onBackPressed() {
        if (showing) {
            closeShowThem();
            refresh();
            return;
        }
        super.onBackPressed();
    }

    /** Saves the captions as a text file in Downloads/Murmur, then offers to share it. */
    private void save() {
        List<ListenService.Caption> caps;
        synchronized (ListenService.CAPTIONS) {
            caps = new ArrayList<>(ListenService.CAPTIONS);
        }
        String text = transcript(caps, Translate.mine(this));
        if (text.isEmpty()) {
            ListenService.status = "Nothing to save yet";
            ListenService.statusIsProblem = false;
            shownStatus = null;
            paintStatus();
            return;
        }
        String name = "Murmur Listen " + new SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(new Date()) + ".txt";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        String where;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Murmur");
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new java.io.IOException("no file");
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new java.io.IOException("no file");
                    out.write(bytes);
                }
                where = "Downloads › Murmur";
            } else {
                File dir = new File(getExternalFilesDir(null), "Listen");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
                    out.write(bytes);
                }
                where = "Murmur's files";
            }
        } catch (Exception e) {
            ListenService.status = "Couldn't save the text";
            ListenService.statusIsProblem = true;
            shownStatus = null;
            paintStatus();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Saved")
                .setMessage("\"" + name + "\" is in " + where + ". Only the text was saved, no audio.")
                .setPositiveButton("Share", (d, w) -> {
                    Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, name.replace(".txt", ""))
                            .putExtra(Intent.EXTRA_TEXT, text);
                    try {
                        startActivity(Intent.createChooser(send, "Share transcript"));
                    } catch (RuntimeException ignored) {
                    }
                })
                .setNegativeButton("OK", null)
                .show();
    }

    /** The saved text: each line in his language, with what was said under it. */
    static String transcript(List<ListenService.Caption> caps, String mine) {
        StringBuilder b = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("h:mm:ss a", Locale.US);
        for (ListenService.Caption c : caps) {
            if (c.state != ListenService.Caption.DONE && c.original.isEmpty()) continue;
            if (b.length() == 0) {
                b.append("Murmur Listen · ").append(new SimpleDateFormat("EEE, MMM d yyyy", Locale.US)
                        .format(new Date(c.at))).append("\n\n");
            }
            b.append('[').append(f.format(new Date(c.at))).append("]");
            if (c.mine) {
                b.append(" You (said in ").append(c.language).append(")\n");
                b.append(c.original).append('\n');
                if (!c.english.isEmpty()) b.append("   In ").append(c.language).append(": ").append(c.english).append('\n');
                b.append('\n');
                continue;
            }
            if (ListenService.voicesSeen >= 2 && c.speaker >= 0) b.append(' ').append(ListenAudio.voiceLabel(c.speaker));
            if (!c.language.isEmpty()) b.append(" (").append(c.language).append(')');
            b.append('\n');
            if (c.state == ListenService.Caption.DONE) {
                b.append(c.english).append('\n');
                if (!c.language.equalsIgnoreCase(mine)) b.append("   Said: ").append(c.original).append('\n');
            } else {
                b.append(c.original).append("   (not translated)\n");
            }
            b.append('\n');
        }
        return b.toString().trim();
    }

    private static String time(long at) {
        return new SimpleDateFormat("h:mm", Locale.US).format(new Date(at));
    }

    // ---- small helpers -------------------------------------------------------------------

    private TextView text(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private GradientDrawable fill(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable stroke(int color, int edge, int radiusDp) {
        GradientDrawable g = fill(color, radiusDp);
        g.setStroke(Math.max(1, dp(1)), edge);
        return g;
    }

    private GradientDrawable gradient(int a, int b, int radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{a, b});
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
