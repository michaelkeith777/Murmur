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

/**
 * Listen mode's screen: one big button to start and stop, the holographic core while it hears
 * the room, and what people say in his language as large captions, newest at the bottom.
 * Folding or unfolding the phone redraws the layout without stopping anything.
 */
public class ListenActivity extends Activity implements ListenService.Watcher {
    private static final int REQ_MIC = 31;
    private static final int BG = 0xFF060A16, CARD = 0xFF0E1428, LINE = 0xFF1E2A47;
    private static final int CYAN = 0xFF22D3EE, VIOLET = 0xFFA855F7, MAGENTA = 0xFFE046D6;
    private static final int TEXT = 0xFFF1F5FF, DIM = 0xFF8C9AC0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<Integer, View> rows = new HashMap<>();
    private LinearLayout list;
    private ScrollView scroll;
    private TextView empty, status, go, speakBtn, fromChip, latestPill;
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
        refresh();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ListenService.watch(null);
        ui.removeCallbacks(tick);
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

        View tools = toolRow(small);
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
            left.addView(go, buttonParams(64));
            left.addView(tools);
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
            col.addView(go, buttonParams(small ? 58 : 64));
            root.addView(col);
        }
        setContentView(root);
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
        TextView recap = tool(row, small ? "📝" : "📝 Recap", v -> recap(), small ? 0.8f : 1.3f);
        recap.setBackground(gradient(0x5522D3EE, 0x558B5CF6, 14));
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
                + Translate.mine(this) + ", a sentence or so at a time.\n\nKeep the phone face up between the people talking.");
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
        go.setText(live ? "■   Stop listening" : "▶   Start listening");
        go.setBackground(live ? gradient(0xFFDC2626, 0xFFE046D6, 22) : gradient(CYAN, VIOLET, 22));
        if (live) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String from = Prefs.get(this, Prefs.LISTEN_FROM, "");
        fromChip.setText((from.isEmpty() ? "🌐 Any language" : "🌐 " + from) + "  →  " + Translate.mine(this) + " ▾");
        boolean speak = Prefs.flag(this, Prefs.LISTEN_SPEAK, false);
        speakBtn.setText(speak ? "🔊 Read aloud" : "🔇 Read aloud");
        speakBtn.setBackground(speak ? stroke(0x3322D3EE, CYAN, 14) : stroke(CARD, LINE, 14));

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
            if (cap.state == ListenService.Caption.DONE) newestDone = cap.id;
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
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(2), dp(8), dp(2), dp(10));
        TextView main = text(size(), TEXT, true);
        main.setTextIsSelectable(false);
        main.setLineSpacing(0, 1.12f);
        TextView meta = text(13, DIM, false);
        meta.setPadding(0, dp(3), 0, 0);
        row.addView(main);
        row.addView(meta);
        row.setTag(new TextView[]{main, meta});
        row.setOnClickListener(v -> {
            if (cap.state == ListenService.Caption.MISSED && !cap.original.isEmpty()) {
                ListenService.retry(this, cap);
            }
        });
        return row;
    }

    private void fillRow(View row, ListenService.Caption cap, boolean newest) {
        TextView[] t = (TextView[]) row.getTag();
        TextView main = t[0], meta = t[1];
        main.setTextSize(TypedValue.COMPLEX_UNIT_SP, size());
        String tag = cap.language.isEmpty() ? "" : ListenAudio.languageTag(cap.language, Translate.LANGUAGES);
        switch (cap.state) {
            case ListenService.Caption.HEARING:
                main.setText("• • •");
                main.setTextColor(CYAN);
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
        if (ListenService.listening && !problem) {
            if (ListenService.hearingSomeone()) s = "Hearing someone…";
            else if (s.isEmpty() || s.equals("Listening")) s = "Listening · audio isn't recorded";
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
                .setMessage("Clear everything on the screen? Recap will start fresh too. Nothing was saved unless you tapped Save.")
                .setPositiveButton("Clear", (d, w) -> {
                    ListenService.clearCaptions();
                    lastDone = -1;
                })
                .setNegativeButton("Cancel", null)
                .show();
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

    // ---- Recap ---------------------------------------------------------------------------

    /** Lines since the last Clear, as "[h:mm] what was said" in his language, for the recap. */
    static String recapText(List<ListenService.Caption> caps, String mine) {
        StringBuilder b = new StringBuilder();
        for (ListenService.Caption c : caps) {
            String line;
            if (c.state == ListenService.Caption.DONE) {
                line = c.english.isEmpty() ? c.original : c.english;
            } else if (!c.original.isEmpty()) {
                line = c.original + " (not translated)";
            } else {
                continue;
            }
            line = line.replace('\n', ' ').trim();
            if (line.isEmpty()) continue;
            if (b.length() > 0) b.append('\n');
            b.append('[').append(time(c.at)).append("] ").append(line);
        }
        return b.toString();
    }

    private void recap() {
        boolean any;
        synchronized (ListenService.CAPTIONS) {
            any = !recapText(ListenService.SESSION, Translate.mine(this)).isEmpty()
                    || ListenService.working() > 0;
        }
        if (!any) {
            ListenService.status = "Nothing to recap yet";
            ListenService.statusIsProblem = false;
            shownStatus = null;
            paintStatus();
            return;
        }
        if (Prefs.get(this, Prefs.API_KEY, "").isEmpty()) {
            ListenService.status = "Add your API key in Murmur's settings first";
            ListenService.statusIsProblem = true;
            shownStatus = null;
            paintStatus();
            return;
        }
        if (!Prefs.flag(this, "listen_asked_name", false)) {
            askName();
            return;
        }
        showRecap();
    }

    /** Once: the name people call him, so the recap can pick out what was said to or about him. */
    private void askName() {
        android.widget.EditText in = new android.widget.EditText(this);
        in.setSingleLine(true);
        in.setHint("Your first name");
        in.setText(Prefs.get(this, "listen_name", ""));
        FrameLayout pad = new FrameLayout(this);
        pad.setPadding(dp(20), dp(4), dp(20), 0);
        pad.addView(in);
        new AlertDialog.Builder(this)
                .setTitle("What do people call you?")
                .setMessage("The recap uses it to find what was said to you or about you.")
                .setView(pad)
                .setPositiveButton("Recap", (d, w) -> {
                    Prefs.sp(this).edit().putString("listen_name", in.getText().toString().trim())
                            .putBoolean("listen_asked_name", true).apply();
                    showRecap();
                })
                .setNegativeButton("Skip", (d, w) -> {
                    Prefs.sp(this).edit().putBoolean("listen_asked_name", true).apply();
                    showRecap();
                })
                .show();
    }

    private void showRecap() {
        TextView body = text(15.5f, TEXT, false);
        body.setTextIsSelectable(true);
        body.setLineSpacing(dp(3), 1f);
        body.setText(ListenService.working() > 0 ? "Finishing the last thing said…" : "Recapping…");
        ScrollView sv = new ScrollView(this);
        sv.setPadding(dp(22), dp(8), dp(22), dp(4));
        sv.addView(body);
        final String[] result = {null};
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("📝 Recap")
                .setView(sv)
                .setPositiveButton("Share", null)
                .setNegativeButton("Close", null)
                .create();
        dialog.setOnShowListener(x -> {
            View share = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            share.setEnabled(false);
            share.setOnClickListener(v -> {
                if (result[0] == null) return;
                String title = "Murmur Listen recap " + new SimpleDateFormat("MMM d, h:mm a", Locale.US).format(new Date());
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, title)
                        .putExtra(Intent.EXTRA_TEXT, title + "\n\n" + result[0]);
                try {
                    startActivity(Intent.createChooser(send, "Share recap"));
                } catch (RuntimeException ignored) {
                }
            });
        });
        dialog.show();
        waitThenRecap(dialog, body, result, System.currentTimeMillis() + 30000);
    }

    /** Waits (up to 30 s) for pieces still being heard or translated, then writes the recap. */
    private void waitThenRecap(AlertDialog dialog, TextView body, String[] result, long deadline) {
        if (!dialog.isShowing()) return;
        if (ListenService.working() > 0 && System.currentTimeMillis() < deadline) {
            ui.postDelayed(() -> waitThenRecap(dialog, body, result, deadline), 500);
            return;
        }
        String mine = Translate.mine(this);
        String text;
        int lines;
        synchronized (ListenService.CAPTIONS) {
            text = recapText(ListenService.SESSION, mine);
            lines = ListenService.SESSION.size();
        }
        if (text.isEmpty()) {
            body.setText("Nothing was said yet, so there's nothing to recap.");
            return;
        }
        body.setText(lines > 300 ? "Recapping a long conversation (" + lines + " lines)…" : "Recapping…");
        String key = Prefs.get(this, Prefs.API_KEY, "");
        String b = Prefs.get(this, Prefs.BASE_URL, Prefs.DEF_BASE_URL);
        String base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
        String model = Prefs.get(this, Prefs.LLM_MODEL, Prefs.DEF_LLM_MODEL);
        String name = Prefs.get(this, "listen_name", "");
        new Thread(() -> {
            String out, err = null;
            try {
                out = AiClient.recap(base, key, model, text, mine, name).trim();
                if (out.isEmpty()) err = "The recap came back empty. Try again.";
            } catch (Exception e) {
                out = null;
                err = "Couldn't write the recap: " + (e.getMessage() == null ? "no connection" : e.getMessage())
                        + "\n\nYour captions are still here. Try Recap again, or tap Save to keep the text.";
            }
            final String done = out, problem = err;
            ui.post(() -> {
                if (isFinishing() || !dialog.isShowing()) return;
                if (problem != null) {
                    body.setText(problem);
                    return;
                }
                result[0] = done;
                body.setText(done);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
            });
        }, "murmur-recap").start();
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
