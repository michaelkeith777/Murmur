package com.zelvari.murmur;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The typing keys, drawn on one canvas so nothing gets rebuilt while you type.
 * Letters go in the moment a finger touches down (no waiting for it to lift), every finger is
 * tracked on its own so fast two-thumb typing never drops or doubles a key, and the nearest
 * key wins even when a tap lands in a gap. Sliding across the letters draws a trail and spells
 * a word (swipe typing).
 */
public class KeyboardView extends View {

    /** What the keys do; the keyboard service decides what that means for the text. */
    public interface Listener {
        void onKeyChar(String s);

        void onKeySpace();

        void onKeyEnter();

        void onKeyDelete();

        void onKeyShift();

        void onKeyMode();

        /** The "123" key on the letters or the "ABC" key on the number pad. */
        void onKeyPad();

        void onKeySwitch();

        void onKeyPicker();

        /** Held the "." key: it becomes ".com". */
        void onKeyDotCom();

        /** A swipe began on the letter whose tap was just typed; take that letter back. */
        void onSwipeStart();

        /** The finished swipe, in key units: x / key width, y / letter row height from row 1. */
        void onSwipe(float[] xs, float[] ys, int n);

        /** Sliding along the space bar: move the cursor one character left (-1) or right (+1). */
        void onCursorMove(int dir);

        /** Sliding left from backspace: select this many words back (0 = none). */
        void onDeleteSlide(int words);

        /** The backspace slide ended; delete what's selected if {@code commit}. */
        void onDeleteSlideEnd(boolean commit);
    }

    /** What the keys ask about the word being typed, to read taps and swipes the way it was meant. */
    public interface Typing {
        /**
         * For each of {@code letters}, ln of how common the word gets with that letter next
         * ({@code Float.NEGATIVE_INFINITY} when no word goes on that way). Returns how much that
         * should count, 0 (not at all, nothing to go by) to 1.
         */
        float odds(char[] letters, int n, float[] out);

        /** Letters of a word have been typed and no space or symbol since. */
        boolean midWord();
    }

    static final int CHAR = 0, SHIFT = 1, DEL = 2, MODE = 3, SWITCH = 4, SPACE = 5, ENTER = 6, PAD = 7;
    static final int SHIFT_OFF = 0, SHIFT_ONCE = 1, SHIFT_LOCK = 2;

    private static final class Key {
        final int kind;
        final String out;
        final String label;
        final float weight;
        final boolean small;
        final RectF hit = new RectF();
        final RectF face = new RectF();
        int row;

        Key(int kind, String out, String label, float weight, boolean small) {
            this.kind = kind;
            this.out = out;
            this.label = label;
            this.weight = weight;
            this.small = small;
        }
    }

    private static final String NUMBERS = "1234567890";
    private static final String[] LETTERS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    private static final String[] SYMBOLS = {"@#$%&-+()/", "*\"':;!?=_", "<>[]{}|\\"};
    /**
     * The phone-style number pad (2.3.7): a big 3x4 dial pad in the middle, + - . / down the left
     * and right, delete, space, the way back to letters and Enter. Digits carry their phone letters.
     */
    private static final String[][] PAD_ROWS = {
            {"+", "1", "2", "3"},
            {"-", "4", "5", "6"},
            {".", "7", "8", "9"},
            {null, "*", "0", "#"}};
    private static final String[] PAD_LETTERS = {"", "", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ"};
    /** Width of a digit next to the side keys on the pad. */
    private static final float PAD_DIGIT = 1.35f;

    private final List<Key> keys = new ArrayList<>();
    private final float density;
    private float radius;
    private float rowNum, rowLetter, gap, gapX;
    /** Bigger letters on narrow screens. */
    private float labelScale = 1f;
    /** Number row height when shown; rowNum is 0 while the number row is hidden. */
    private float rowNumShown;
    private boolean showNumbers = true;
    private float keyW = 1;
    private float lettersTop;
    private final float[] letterX = new float[26], letterY = new float[26];

    private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();
    private final Path trail = new Path();

    private int colorKey = 0xFF262A33, colorMod = 0xFF1A1D24, colorPressed = 0xFF3A3F4B;
    private int colorText = 0xFFF2F3F5, colorDim = 0xFF9AA0AC, accent = 0xFF7C5CFF;

    private Listener listener;
    private Typing typing;
    private boolean symbols;
    /** The number pad is showing in place of the letters. */
    private boolean pad;
    /** Height of one number pad row: the pad fills the same space as the letters. */
    private float rowPad;
    /** The box takes an address: 0 no, 1 an email address, 2 a web address. */
    private int address;
    private int shift = SHIFT_OFF;
    private boolean swipeOn = true, hapticsOn = true, soundOn;
    private AudioManager audio;

    // One entry per finger on the keys.
    private static final class Touch {
        Key key;
        float downX, downY;
        long downAt;
        boolean longFired;
        boolean upActionDone;
        boolean sliding;
        int slideSteps;
        /** Came right after another key (fast typing): never the start of a swipe. */
        boolean noSwipe;
        /** A word was being typed when this finger came down. */
        boolean midWord;
    }

    private final SparseArray<Touch> touches = new SparseArray<>();
    private boolean swiping;
    private int swipePointer = -1;
    private final ArrayList<float[]> swipePts = new ArrayList<>();
    private Key preview;
    private float trailAlpha;

    private final Runnable deleteRepeat = new Runnable() {
        @Override
        public void run() {
            if (listener != null) listener.onKeyDelete();
            postDelayed(this, 50);
        }
    };

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            for (int i = 0; i < touches.size(); i++) {
                Touch t = touches.valueAt(i);
                if (t.longFired || t.upActionDone || t.key == null) continue;
                boolean dot = isDot(t.key);
                if (t.key.kind != SPACE && t.key.kind != SWITCH && !dot) continue;
                if (SystemClock.uptimeMillis() - t.downAt < LONG_MS - 20) continue;
                t.longFired = true;
                buzz();
                if (listener == null) continue;
                if (dot) listener.onKeyDotCom();
                else listener.onKeyPicker();
            }
        }
    };

    private final Runnable hidePreview = () -> {
        preview = null;
        invalidate();
    };

    private final Runnable fadeTrail = new Runnable() {
        @Override
        public void run() {
            trailAlpha -= 0.15f;
            if (trailAlpha <= 0) {
                trailAlpha = 0;
                trail.reset();
            } else {
                postDelayed(this, 16);
            }
            invalidate();
        }
    };

    private static final long LONG_MS = 450;
    /** A finger that lands this soon after the last key is typing, not starting a swipe. */
    private static final long SWIPE_COOLDOWN_MS = 250;
    private long lastDownAt;
    private final char[] candChars = new char[8];
    private final float[] candX = new float[8], candY = new float[8], candOdds = new float[8];
    private final Key[] candKeys = new Key[8];
    /** How far above the touch point a letter tap is aimed, in letter rows. */
    static final float AIM_UP = 0.12f;
    private float lastTapX, lastTapY, lastRawX, lastRawY;
    private boolean lastTapLetter;
    private TouchModel touchModel;

    /**
     * Where the last letter tap landed, in key units (key centres at whole numbers, like
     * {@link Corrector}'s map), or null when the last tap wasn't a letter. Items 2 and 3 are
     * where the finger itself landed, before the learned shift, for {@link #learnWord}.
     */
    float[] lastTap() {
        return lastTapLetter ? new float[]{lastTapX, lastTapY, lastRawX, lastRawY} : null;
    }

    /** Where this person's taps land on each key, learned as they type. */
    void setTouchModel(TouchModel m) {
        touchModel = m;
    }

    /** 0 on a narrow screen (the Fold's cover screen), 1 on a wide one: learned apart. */
    private int screenClass() {
        return getWidth() / Math.max(1f, density) < 500 ? 0 : 1;
    }

    /**
     * A word finished just as typed: each tap's distance from the centre of the letter it typed
     * teaches the touch model. {@code taps} are this word's {@link #lastTap()} values.
     */
    void learnWord(String word, float[][] taps) {
        if (touchModel == null || taps == null || taps.length != word.length() || keyW <= 0) return;
        int screen = screenClass();
        for (int i = 0; i < word.length(); i++) {
            float[] t = taps[i];
            if (t == null || t.length < 4) continue;
            Key k = letterKey(Character.toLowerCase(word.charAt(i)));
            if (k == null) continue;
            float dx = t[2] - k.face.centerX() / keyW;
            float dy = t[3] - (k.face.centerY() - lettersTop) / rowLetter;
            touchModel.learn(screen, Character.toLowerCase(word.charAt(i)), dx, dy);
        }
    }

    private Key letterKey(char c) {
        for (Key k : keys) if (isLetter(k) && k.out.charAt(0) == c) return k;
        return null;
    }

    public KeyboardView(Context context) {
        this(context, null);
    }

    public KeyboardView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        rowNumShown = rowNum = 42 * density;
        rowLetter = 52 * density;
        gapX = gap = 2.5f * density;
        radius = 9 * density;
        textPaint.setTextAlign(Paint.Align.CENTER);
        trailPaint.setStyle(Paint.Style.STROKE);
        trailPaint.setStrokeCap(Paint.Cap.ROUND);
        trailPaint.setStrokeJoin(Paint.Join.ROUND);
        trailPaint.setStrokeWidth(6 * density);
        setSoundEffectsEnabled(false);
        setHapticFeedbackEnabled(true);
        setContentDescription("Keyboard");
        try {
            audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        } catch (RuntimeException ignored) {
            audio = null;
        }
        buildKeys();
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setTyping(Typing t) {
        typing = t;
    }

    void setColors(int key, int mod, int pressed, int text, int dim) {
        colorKey = key;
        colorMod = mod;
        colorPressed = pressed;
        colorText = text;
        colorDim = dim;
        invalidate();
    }

    void setAccent(int color) {
        accent = color;
        invalidate();
    }

    void setOptions(boolean swipe, boolean haptics, boolean sound) {
        swipeOn = swipe;
        hapticsOn = haptics;
        soundOn = sound;
    }

    void setShift(int s) {
        if (s == shift) return;
        shift = s;
        invalidate();
    }

    void setSymbols(boolean on) {
        if (on == symbols) return;
        symbols = on;
        buildKeys();
        requestLayout();
        layoutKeys();
        invalidate();
    }

    /**
     * Sizes the keys. The full-size layout (wide screens) is 42dp numbers and 52dp letters;
     * narrow screens like a foldable's cover screen pass their own scale and number row choice.
     */
    void setSizing(boolean narrow, float scale, boolean numbers, int screenHeightPx) {
        float num = (narrow ? 38 : 42) * density * scale;
        float letter = 52 * density * scale;
        float g = (narrow ? 2f : 2.5f) * density;
        float gx = (narrow ? 1.5f : 2.5f) * density;
        float r = (narrow ? 7 : 9) * density;
        float ls = narrow ? Math.max(1f, scale) * 1.12f : 1f;
        if (narrow && screenHeightPx > 0) {
            // Never let the keys take more than about 40% of a tall, narrow screen.
            float total = (numbers ? num : 0) + 4 * letter;
            float max = screenHeightPx * 0.40f;
            if (total > max) {
                float f = max / total;
                num *= f;
                letter *= f;
            }
        }
        boolean numbersWas = showNumbers;
        if (num == rowNumShown && letter == rowLetter && g == gap && gx == gapX && numbers == numbersWas) return;
        rowNumShown = num;
        rowLetter = letter;
        gap = g;
        gapX = gx;
        radius = r;
        labelScale = ls;
        showNumbers = numbers;
        buildKeys();
        requestLayout();
        layoutKeys();
        invalidate();
    }

    /**
     * Email and web-address boxes get ".com" on the bottom row and "@" or "/" in place of ",".
     * Everywhere else the bottom row has no ".com" key (hold "." for it), so the space bar stays
     * wide and where the thumb expects it. 1.9.6 put ".com" on every bottom row, which pushed the
     * space bar left and made it narrower.
     */
    void setAddress(int kind) {
        if (kind == address) return;
        address = kind;
        buildKeys();
        layoutKeys();
        invalidate();
    }

    int address() {
        return address;
    }

    boolean symbols() {
        return symbols;
    }

    /** Shows the phone-style number pad (true) or the letters (false), same height either way. */
    void setPad(boolean on) {
        if (on == pad) return;
        pad = on;
        touches.clear();
        removeCallbacks(deleteRepeat);
        removeCallbacks(longPress);
        preview = null;
        buildKeys();
        requestLayout();
        layoutKeys();
        invalidate();
    }

    boolean pad() {
        return pad;
    }

    /** Letter centres in key units, for the swipe decoder. */
    float[][] letterGeometry() {
        return new float[][]{letterX.clone(), letterY.clone()};
    }

    // ---- layout -------------------------------------------------------------------

    private void buildKeys() {
        keys.clear();
        if (pad) {
            buildPad();
            return;
        }
        // Hiding the number row only hides it on the letters; the symbols page keeps its digits.
        rowNum = showNumbers || symbols ? rowNumShown : 0;
        if (showNumbers || symbols) for (char c : NUMBERS.toCharArray()) add(0, new Key(CHAR, String.valueOf(c), String.valueOf(c), 1, true));
        String[] rows = symbols ? SYMBOLS : LETTERS;
        for (char c : rows[0].toCharArray()) add(1, charKey(c));
        for (char c : rows[1].toCharArray()) add(2, charKey(c));
        add(3, symbols ? new Key(CHAR, "…", "…", 1.5f, true) : new Key(SHIFT, null, "⇧", 1.5f, false));
        for (char c : rows[2].toCharArray()) add(3, charKey(c));
        add(3, new Key(DEL, null, "⌫", 1.5f, false));
        // 2.3.7: "123" opens the number pad in one tap; the symbols key is "?!#" so the two don't
        // look alike. In address boxes the bottom row is already full, so no "123" there.
        boolean padKey = !symbols && address == 0;
        add(4, new Key(MODE, null, symbols ? "ABC" : "?!#", padKey ? 1.1f : 1.4f, true));
        if (padKey) add(4, new Key(PAD, null, "123", 1.1f, true));
        add(4, new Key(SWITCH, null, "🌐", 1f, true));
        String c = address == 1 ? "@" : address == 2 ? "/" : ",";
        add(4, new Key(CHAR, c, c, 1f, false));
        // The period sits left of the space bar, so space is out toward the right thumb
        // (his ask, 2.1). In a chat the space bar is wide: from a little left of the middle to ⏎.
        add(4, new Key(CHAR, ".", ".", 1f, false));
        add(4, new Key(SPACE, " ", "space", address == 0 ? 3.6f : 3.2f, true));
        // One tap for the end of an email or web address, in the boxes that take one.
        if (address != 0) add(4, new Key(CHAR, ".com", ".com", 1.3f, true));
        add(4, new Key(ENTER, null, "⏎", padKey ? 1.35f : 1.5f, false));
    }

    /** Rows 1 to 4, each as tall as a quarter of the letters page (number row included). */
    private void buildPad() {
        rowNum = 0;
        float lettersH = (showNumbers ? rowNumShown : 0) + 4 * rowLetter;
        rowPad = lettersH / 4f;
        for (int r = 0; r < 4; r++) {
            String[] row = PAD_ROWS[r];
            if (row[0] == null) add(r + 1, new Key(PAD, null, "ABC", 1f, true));
            else add(r + 1, new Key(CHAR, row[0], row[0], 1f, false));
            for (int i = 1; i < 4; i++) add(r + 1, new Key(CHAR, row[i], row[i], PAD_DIGIT, false));
            if (r == 0) add(1, new Key(DEL, null, "⌫", 1f, false));
            else if (r == 1) add(2, new Key(SPACE, " ", "␣", 1f, false));
            else if (r == 2) add(3, new Key(CHAR, "/", "/", 1f, false));
            else add(4, new Key(ENTER, null, "⏎", 1f, false));
        }
    }

    private static boolean isDigitKey(Key k) {
        return k.kind == CHAR && k.out != null && k.out.length() == 1 && k.out.charAt(0) >= '0' && k.out.charAt(0) <= '9';
    }

    private static Key charKey(char c) {
        String s = String.valueOf(c);
        return new Key(CHAR, s, s, 1, false);
    }

    private void add(int row, Key k) {
        k.row = row;
        keys.add(k);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = Math.round(pad ? 4 * rowPad : rowNum + 4 * rowLetter);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        layoutKeys();
    }

    private void layoutKeys() {
        float w = getWidth();
        if (w <= 0) return;
        keyW = w / 10f;
        lettersTop = rowNum;
        for (int row = 0; row < 5; row++) {
            float top = pad ? (row - 1) * rowPad : row == 0 ? 0 : rowNum + (row - 1) * rowLetter;
            float bottom = pad ? top + rowPad : row == 0 ? rowNum : top + rowLetter;
            float total = 0;
            int count = 0;
            for (Key k : keys) {
                if (k.row != row) continue;
                total += k.weight;
                count++;
            }
            if (count == 0) continue;
            // Rows with fewer than ten keys are centred (the "asdf" row sits half a key in),
            // but the edge keys still catch taps all the way to the edge.
            float unit = row == 4 || pad ? w / total : keyW;
            float x = (w - unit * total) / 2f;
            int i = 0;
            for (Key k : keys) {
                if (k.row != row) continue;
                float right = x + unit * k.weight;
                k.face.set(x + gapX, top + gap, right - gapX, bottom - gap);
                k.hit.set(i == 0 ? 0 : x, top, i == count - 1 ? w : right, bottom);
                x = right;
                i++;
            }
        }
        // Letter centres for the swipe decoder (letters layout only, any mode).
        for (int r = 0; r < 3; r++) {
            float off = r == 0 ? 0f : r == 1 ? 0.5f : 1.5f;
            for (int i = 0; i < LETTERS[r].length(); i++) {
                int c = LETTERS[r].charAt(i) - 'a';
                letterX[c] = off + i + 0.5f;
                letterY[c] = r + 0.5f;
            }
        }
    }

    // ---- drawing ------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        for (Key k : keys) {
            boolean down = isDown(k);
            int fill;
            if (k.kind == ENTER) fill = accent;
            else if (pad) fill = isDigitKey(k) ? colorKey : colorMod;
            else if (k.kind == CHAR && k.row > 0 || k.kind == SPACE) fill = colorKey;
            else fill = colorMod;
            if (k.kind == SHIFT && shift != SHIFT_OFF) fill = blend(colorMod, accent, 0.45f);
            if (down) fill = k.kind == ENTER ? blend(accent, 0xFFFFFFFF, 0.25f) : colorPressed;
            keyPaint.setColor(fill);
            canvas.drawRoundRect(k.face, radius, radius, keyPaint);
            drawLabel(canvas, k);
        }
        if (trailAlpha > 0 && !trail.isEmpty()) {
            trailPaint.setColor(accent);
            trailPaint.setAlpha(Math.round(220 * trailAlpha));
            canvas.drawPath(trail, trailPaint);
        }
        if (preview != null && !swiping && !pad) drawPreview(canvas, preview);
    }

    private void drawLabel(Canvas c, Key k) {
        String label = labelOf(k);
        boolean word = label.length() > 1 && (k.kind != CHAR || label.length() > 2);
        float size = k.kind == SPACE ? 13 : word ? 14 : k.small ? 17 : 22;
        if (pad) size = isDigitKey(k) ? 27 : k.kind == PAD ? 16 : k.kind == SPACE ? 22 : 24;
        textPaint.setTextSize(size * density * (k.kind == CHAR ? labelScale : 1f));
        textPaint.setTypeface(k.kind == SHIFT && shift == SHIFT_LOCK ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        int color = k.kind == SPACE ? colorDim : k.kind == ENTER ? 0xFFFFFFFF : colorText;
        if (k.kind == SHIFT && shift == SHIFT_LOCK) color = 0xFFFFFFFF;
        textPaint.setColor(color);
        if (k.kind == SHIFT && shift == SHIFT_LOCK) label = "⇪";
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float y = k.face.centerY() - (fm.ascent + fm.descent) / 2f;
        String sub = pad && isDigitKey(k) ? PAD_LETTERS[k.out.charAt(0) - '0'] : "";
        // The phone letters sit under the digit when the key is tall enough for both.
        boolean roomForSub = !sub.isEmpty() && k.face.height() > 40 * density;
        if (roomForSub) y -= 6 * density;
        c.drawText(label, k.face.centerX(), y, textPaint);
        if (roomForSub) {
            textPaint.setTextSize(9.5f * density);
            textPaint.setTypeface(Typeface.DEFAULT);
            textPaint.setColor(colorDim);
            c.drawText(sub, k.face.centerX(), y + 14 * density, textPaint);
        }
        if (isDot(k) && address == 0) {
            // A small ".com" at the top says what holding "." does.
            textPaint.setTextSize(9 * density);
            textPaint.setColor(colorDim);
            c.drawText(".com", k.face.centerX(), k.face.top + 11 * density, textPaint);
        }
    }

    private String labelOf(Key k) {
        if (k.kind == CHAR && shift != SHIFT_OFF && Character.isLetter(k.label.charAt(0))) {
            return k.label.toUpperCase(Locale.ROOT);
        }
        return k.label;
    }

    private void drawPreview(Canvas c, Key k) {
        if (k.kind != CHAR) return;
        float w = k.face.width() * 1.25f;
        float h = rowLetter * 1.05f;
        float cx = k.face.centerX();
        float bottom = k.face.top - 2 * density;
        float top = bottom - h;
        if (top < 0) {
            // Top row: no room above, so the bubble sits over the key itself.
            top = k.face.top;
            bottom = top + h;
        }
        float left = Math.max(0, Math.min(getWidth() - w, cx - w / 2f));
        tmp.set(left, top, left + w, bottom);
        bubblePaint.setColor(blend(colorKey, 0xFFFFFFFF, 0.18f));
        bubblePaint.setShadowLayer(6 * density, 0, 2 * density, 0x66000000);
        c.drawRoundRect(tmp, radius * 1.2f, radius * 1.2f, bubblePaint);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(30 * density);
        textPaint.setColor(colorText);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        c.drawText(labelOf(k), tmp.centerX(), tmp.centerY() - (fm.ascent + fm.descent) / 2f, textPaint);
    }

    private boolean isDown(Key k) {
        for (int i = 0; i < touches.size(); i++) {
            Touch t = touches.valueAt(i);
            if (t.key == k && !(swiping && touches.keyAt(i) == swipePointer)) return true;
        }
        return false;
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000 | (Math.round(ar + (br - ar) * t) << 16)
                | (Math.round(ag + (bg - ag) * t) << 8) | Math.round(ab + (bb - ab) * t);
    }

    // ---- touch --------------------------------------------------------------------

    private Key keyAt(float x, float y) {
        Key best = null;
        float bestD = Float.MAX_VALUE;
        for (Key k : keys) {
            if (k.hit.contains(x, y)) return k;
            float dx = Math.max(0, Math.max(k.hit.left - x, x - k.hit.right));
            float dy = Math.max(0, Math.max(k.hit.top - y, y - k.hit.bottom));
            float d = dx * dx + dy * dy;
            if (d < bestD) {
                bestD = d;
                best = k;
            }
        }
        return best;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = e.getActionIndex();
                int id = e.getPointerId(idx);
                if (swiping) return true; // a second finger mid-swipe is ignored
                // Rolling presses: a new finger finishes the keys still held down.
                finishHeldKeys();
                float x = e.getX(idx), y = e.getY(idx);
                Key k = keyAt(x, y);
                if (k == null) return true;
                if (isLetter(k)) {
                    // A fingertip lands a little below where it's aimed, so on the letters the
                    // tap counts a bit higher up. Only between letter rows: never onto the number
                    // row, and the space row and shift / ⌫ keys stay as they are.
                    Key up = keyAt(x, y - rowLetter * AIM_UP);
                    if (up != null && isLetter(up)) {
                        k = up;
                        y -= rowLetter * AIM_UP;
                    }
                    lastRawX = x / keyW;
                    lastRawY = (y - lettersTop) / rowLetter;
                    // Where this person's finger tends to land on that key, learned as they type.
                    if (touchModel != null) {
                        float[] o = touchModel.offset(screenClass(), k.out.charAt(0));
                        if (o[0] != 0f || o[1] != 0f) {
                            float sx = x - o[0] * keyW, sy = y - o[1] * rowLetter;
                            Key moved = keyAt(sx, sy);
                            if (moved != null && isLetter(moved)) {
                                k = moved;
                                x = sx;
                                y = sy;
                            }
                        }
                    }
                    // Near the line between two letters, the word being typed decides.
                    k = aim(k, x, y);
                    lastTapX = x / keyW - 0.5f;
                    lastTapY = (y - lettersTop) / rowLetter - 0.5f;
                    lastTapLetter = true;
                } else {
                    lastTapLetter = false;
                }
                Touch t = new Touch();
                t.key = k;
                t.downX = x;
                t.downY = y;
                t.downAt = SystemClock.uptimeMillis();
                t.noSwipe = t.downAt - lastDownAt < SWIPE_COOLDOWN_MS;
                t.midWord = typing != null && typing.midWord();
                lastDownAt = t.downAt;
                touches.put(id, t);
                press(k);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (swiping) {
                    int idx = e.findPointerIndex(swipePointer);
                    if (idx >= 0) {
                        for (int h = 0; h < e.getHistorySize(); h++) {
                            addSwipePoint(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h));
                        }
                        addSwipePoint(e.getX(idx), e.getY(idx));
                    }
                    return true;
                }
                if (touches.size() == 1 && slide(e)) return true;
                if (!swipeOn || symbols || pad || touches.size() != 1) return true;
                int id = touches.keyAt(0);
                Touch t = touches.valueAt(0);
                int idx = e.findPointerIndex(id);
                if (idx < 0 || t.key == null || !isLetter(t.key) || t.noSwipe) return true;
                float x = e.getX(idx), y = e.getY(idx);
                float dx = x - t.downX, dy = y - t.downY;
                // A tap's fingertip can roll a little; a swipe goes well past the next key. In the
                // middle of a typed word a swipe is rare and a slipping tap is not, so it takes more.
                float far = Math.max(t.midWord ? keyW * 1.5f : keyW * 0.85f, 20 * density);
                if (dx * dx + dy * dy > far * far) {
                    Key now = keyAt(x, y);
                    if (now != t.key) startSwipe(id, t, e, idx);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = e.getActionIndex();
                int id = e.getPointerId(idx);
                if (swiping && id == swipePointer) {
                    addSwipePoint(e.getX(idx), e.getY(idx));
                    endSwipe();
                    touches.remove(id);
                    return true;
                }
                Touch t = touches.get(id);
                touches.remove(id);
                if (t != null) release(t);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                for (int i = 0; i < touches.size(); i++) {
                    Touch t = touches.valueAt(i);
                    if (t.sliding && t.key != null && t.key.kind == DEL && listener != null) {
                        listener.onDeleteSlideEnd(false);
                    }
                }
                touches.clear();
                swiping = false;
                swipePointer = -1;
                removeCallbacks(deleteRepeat);
                removeCallbacks(longPress);
                trail.reset();
                preview = null;
                invalidate();
                return true;
            }
            default:
                return true;
        }
    }

    /**
     * Space bar and backspace slides. Space: slide sideways to move the cursor. Backspace:
     * slide left to select whole words, then lift to delete them. Returns true while sliding.
     */
    private boolean slide(MotionEvent e) {
        int id = touches.keyAt(0);
        Touch t = touches.valueAt(0);
        if (t.key == null || (t.key.kind != SPACE && t.key.kind != DEL)) return false;
        int idx = e.findPointerIndex(id);
        if (idx < 0) return false;
        float x = e.getX(idx);
        float dx = x - t.downX;
        if (t.key.kind == SPACE) {
            if (!t.sliding) {
                if (Math.abs(dx) < keyW * 0.45f) return false;
                t.sliding = true;
                t.upActionDone = true; // no space when the finger lifts
                removeCallbacks(longPress);
            }
            float step = Math.max(keyW * 0.32f, 8 * density);
            int steps = (int) (dx / step);
            while (t.slideSteps != steps && listener != null) {
                int dir = steps > t.slideSteps ? 1 : -1;
                t.slideSteps += dir;
                listener.onCursorMove(dir);
                if (hapticsOn) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            return true;
        }
        // Backspace
        if (!t.sliding) {
            if (dx > -keyW * 0.7f) return false;
            t.sliding = true;
            removeCallbacks(deleteRepeat);
        }
        float back = -dx;
        int words = back < keyW * 0.35f ? 0 : 1 + (int) Math.max(0, (back - keyW * 0.7f) / (keyW * 0.75f));
        if (words != t.slideSteps && listener != null) {
            t.slideSteps = words;
            listener.onDeleteSlide(words);
            if (hapticsOn) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        return true;
    }

    /**
     * The letter a tap at (x, y) meant: the key under the finger, unless the tap is out near a
     * neighbouring letter and the word being typed goes on far more often with that letter.
     */
    private Key aim(Key k, float x, float y) {
        if (typing == null || symbols || pad || k == null || !isLetter(k)) return k;
        float tx = x / keyW, ty = (y - lettersTop) / rowLetter;
        int n = 0, geo = -1;
        for (Key c : keys) {
            if (!isLetter(c) || n >= candKeys.length) continue;
            float cx = c.face.centerX() / keyW, cy = (c.face.centerY() - lettersTop) / rowLetter;
            if (c != k && (Math.abs(cx - tx) > 1.3f || Math.abs(cy - ty) > 1.3f)) continue;
            if (c == k) geo = n;
            candKeys[n] = c;
            candChars[n] = c.out.charAt(0);
            candX[n] = cx;
            candY[n] = cy;
            n++;
        }
        if (geo < 0 || n < 2) return k;
        float weight;
        try {
            weight = typing.odds(candChars, n, candOdds);
        } catch (RuntimeException e) {
            return k;
        }
        int pick = TapAim.pick(tx, ty, candX, candY, n, geo, candOdds, weight);
        return candKeys[pick];
    }

    private static boolean isDot(Key k) {
        return k != null && k.kind == CHAR && ".".equals(k.out) && k.row == 4;
    }

    private static boolean isLetter(Key k) {
        return k.kind == CHAR && k.out != null && k.out.length() == 1
                && k.out.charAt(0) >= 'a' && k.out.charAt(0) <= 'z';
    }

    /** Down: letters, symbols, delete, shift and mode act right away. */
    private void press(Key k) {
        buzz();
        click(k.kind);
        switch (k.kind) {
            case CHAR:
                preview = k;
                removeCallbacks(hidePreview);
                if (listener != null) listener.onKeyChar(labelOf(k));
                if (isDot(k)) {
                    removeCallbacks(longPress);
                    postDelayed(longPress, LONG_MS);
                }
                break;
            case DEL:
                if (listener != null) listener.onKeyDelete();
                removeCallbacks(deleteRepeat);
                postDelayed(deleteRepeat, 380);
                break;
            case SHIFT:
                if (listener != null) listener.onKeyShift();
                break;
            case MODE:
                if (listener != null) listener.onKeyMode();
                break;
            case PAD:
                if (listener != null) listener.onKeyPad();
                break;
            case SPACE:
            case SWITCH:
                removeCallbacks(longPress);
                postDelayed(longPress, LONG_MS);
                break;
            default:
                break;
        }
        invalidate();
    }

    /** Up: space, enter and the keyboard switch act when the finger lifts. */
    private void release(Touch t) {
        if (t.key.kind == DEL) removeCallbacks(deleteRepeat);
        if (t.sliding && t.key.kind == DEL && listener != null) listener.onDeleteSlideEnd(true);
        if (t.key == preview) {
            removeCallbacks(hidePreview);
            postDelayed(hidePreview, 60);
        }
        upAction(t);
    }

    private void upAction(Touch t) {
        if (t.upActionDone || t.longFired) {
            t.upActionDone = true;
            return;
        }
        t.upActionDone = true;
        if (listener == null) return;
        switch (t.key.kind) {
            case SPACE:
                listener.onKeySpace();
                break;
            case ENTER:
                listener.onKeyEnter();
                break;
            case SWITCH:
                listener.onKeySwitch();
                break;
            default:
                break;
        }
    }

    private void finishHeldKeys() {
        for (int i = 0; i < touches.size(); i++) {
            Touch t = touches.valueAt(i);
            if (t.key == null) continue;
            if (t.key.kind == SPACE || t.key.kind == ENTER) upAction(t);
            if (t.key.kind == DEL) removeCallbacks(deleteRepeat);
        }
    }

    private void startSwipe(int id, Touch t, MotionEvent e, int idx) {
        swiping = true;
        swipePointer = id;
        preview = null;
        swipePts.clear();
        trail.reset();
        trailAlpha = 1f;
        removeCallbacks(fadeTrail);
        if (listener != null) listener.onSwipeStart();
        addSwipePoint(t.downX, t.downY);
        for (int h = 0; h < e.getHistorySize(); h++) {
            addSwipePoint(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h));
        }
        addSwipePoint(e.getX(idx), e.getY(idx));
    }

    private void addSwipePoint(float x, float y) {
        if (swipePts.size() > 600) return;
        if (swipePts.isEmpty()) {
            trail.moveTo(x, y);
        } else {
            float[] last = swipePts.get(swipePts.size() - 1);
            if (Math.abs(last[0] - x) < 1 && Math.abs(last[1] - y) < 1) return;
            trail.quadTo(last[0], last[1], (last[0] + x) / 2f, (last[1] + y) / 2f);
        }
        swipePts.add(new float[]{x, y});
        invalidate();
    }

    private void endSwipe() {
        swiping = false;
        swipePointer = -1;
        int n = swipePts.size();
        float[] xs = new float[n], ys = new float[n];
        for (int i = 0; i < n; i++) {
            xs[i] = swipePts.get(i)[0] / keyW;
            ys[i] = (swipePts.get(i)[1] - lettersTop) / rowLetter;
        }
        removeCallbacks(fadeTrail);
        postDelayed(fadeTrail, 60);
        if (listener != null && n >= 2) listener.onSwipe(xs, ys, n);
        invalidate();
    }

    private void buzz() {
        if (hapticsOn) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }

    private void click(int kind) {
        if (!soundOn || audio == null) return;
        int fx = kind == DEL ? AudioManager.FX_KEYPRESS_DELETE
                : kind == SPACE ? AudioManager.FX_KEYPRESS_SPACEBAR
                : kind == ENTER ? AudioManager.FX_KEYPRESS_RETURN
                : AudioManager.FX_KEYPRESS_STANDARD;
        try {
            audio.playSoundEffect(fx, -1);
        } catch (RuntimeException ignored) {
            // no sound, no problem
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(deleteRepeat);
        removeCallbacks(longPress);
        removeCallbacks(fadeTrail);
        removeCallbacks(hidePreview);
        super.onDetachedFromWindow();
    }
}
