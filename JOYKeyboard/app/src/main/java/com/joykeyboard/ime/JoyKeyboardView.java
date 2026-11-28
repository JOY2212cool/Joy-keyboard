package com.joykeyboard.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Custom-drawn native keyboard. The English layout is exactly four key rows;
 * the only language switcher is the globe in the bottom row, and the bin is
 * the only delete control. No external permissions or network access are used.
 */
public class JoyKeyboardView extends View {
    private static final int BAN = 0, JAP = 1, ENG = 2;
    private static final int BG = 0xFF101116;
    private static final int KEY = 0xFF292B36;
    private static final int KEY_PRESSED = 0xFF454858;
    private static final int KEY_SPECIAL = 0xFF414452;
    private static final int WHITE = 0xFFF5F5FA;
    private static final int MUTED = 0xFF9294A3;
    private static final int PURPLE = 0xFFC5C4FF;

    private final JoyImeService service;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<List<Key>> rows = new ArrayList<>();
    private final List<Key> allKeys = new ArrayList<>();
    private final float density;

    private int language = ENG;
    private boolean shift;
    private boolean numbers;
    private EditorInfoHolder editorInfoHolder;
    private Key pressedKey;
    private Key activeKana;
    private boolean kanaLongPressed;
    private boolean deleting;
    private float keyHeight;
    private float rowGap;
    private float topArea;

    private final Runnable deleteRepeat = new Runnable() {
        @Override public void run() {
            if (!deleting) return;
            service.deleteJoyText();
            handler.postDelayed(this, 82);
        }
    };
    private final Runnable deleteHoldStart = () -> {
        if (deleting) handler.post(deleteRepeat);
    };
    private final Runnable kanaHold = new Runnable() {
        @Override public void run() {
            if (activeKana == null) return;
            kanaLongPressed = true;
            String katakana = toKatakana(activeKana.value);
            service.commitJoyText(katakana);
            invalidate();
        }
    };

    public JoyKeyboardView(Context context) { this(context, null); }
    public JoyKeyboardView(Context context, AttributeSet attrs) {
        super(context, attrs);
        service = (JoyImeService) context;
        density = getResources().getDisplayMetrics().density;
        setFocusable(true);
        setFocusableInTouchMode(true);
        language = service.getSharedPreferences("joy_keyboard", Context.MODE_PRIVATE).getInt("language", ENG);
        numbers = false;
        rebuildRows();
    }

    void setEditorInfo(android.view.inputmethod.EditorInfo info) {
        int inputType = info == null ? InputType.TYPE_CLASS_TEXT : info.inputType;
        editorInfoHolder = new EditorInfoHolder(inputType);
        boolean numericField = isNumericEditor();
        if (numbers != numericField) {
            numbers = numericField;
            rebuildRows();
        } else {
            invalidate();
        }
    }

    /** Cancel repeating gestures when Android hides or replaces the IME view. */
    void onKeyboardHidden() {
        stopDeleteHold();
        cancelKanaHold();
        pressedKey = null;
        invalidate();
    }

    private boolean isNumericEditor() {
        if (editorInfoHolder == null) return false;
        int inputClass = editorInfoHolder.inputType & InputType.TYPE_MASK_CLASS;
        return inputClass == InputType.TYPE_CLASS_NUMBER
                || inputClass == InputType.TYPE_CLASS_PHONE
                || inputClass == InputType.TYPE_CLASS_DATETIME;
    }

    private boolean isPasswordField() {
        if (editorInfoHolder == null) return false;
        int type = editorInfoHolder.inputType;
        int inputClass = type & InputType.TYPE_MASK_CLASS;
        int variation = type & InputType.TYPE_MASK_VARIATION;
        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        return inputClass == InputType.TYPE_CLASS_NUMBER
                && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }

    private float dp(float value) { return value * density; }

    private static final class EditorInfoHolder {
        final int inputType;
        EditorInfoHolder(int inputType) { this.inputType = inputType; }
    }

    private enum Kind { CHAR, SHIFT, NUMBERS, BIN, GLOBE, SPACE, ENTER, KANA, ABC }
    private static final class Key {
        final String label;
        final String value;
        final Kind kind;
        final float weight;
        final boolean special;
        final boolean small;
        RectF bounds = new RectF();
        Key(String label, String value, Kind kind, float weight, boolean special, boolean small) {
            this.label = label; this.value = value; this.kind = kind;
            this.weight = weight; this.special = special; this.small = small;
        }
    }

    private Key k(String label) { return new Key(label, label, Kind.CHAR, 1f, false, false); }
    private Key k(String label, String value, Kind kind, float weight, boolean special, boolean small) {
        return new Key(label, value, kind, weight, special, small);
    }
    private void row(Key... keys) {
        List<Key> list = new ArrayList<>();
        for (Key key : keys) list.add(key);
        rows.add(list);
    }

    private void rebuildRows() {
        rows.clear(); allKeys.clear();
        if (language == ENG) buildEnglish();
        else if (language == BAN) buildBangla();
        else buildJapanese();
        for (List<Key> line : rows) allKeys.addAll(line);
        requestLayout(); invalidate();
    }

    private void addCharacters(String[] chars) {
        Key[] items = new Key[chars.length];
        for (int i = 0; i < chars.length; i++) items[i] = k(chars[i]);
        row(items);
    }

    private void buildEnglish() {
        if (numbers) {
            addCharacters(new String[]{"1","2","3","4","5","6","7","8","9","0"});
            addCharacters(new String[]{"@","#","$","%","&","-","+","(",")","/"});
            Key[] third = new Key[]{k("*"), k("\""), k(":"), k(";"), k("!"), k("?"), k("=")};
            row(third);
        } else {
            addCharacters(new String[]{"q","w","e","r","t","y","u","i","o","p"});
            addCharacters(new String[]{"a","s","d","f","g","h","j","k","l"});
            Key[] third = new Key[8];
            third[0] = k("⇧", "", Kind.SHIFT, 1.5f, true, false);
            String[] letters = {"z","x","c","v","b","n","m"};
            for (int i = 0; i < letters.length; i++) third[i + 1] = k(letters[i]);
            row(third);
        }
        addBottomRow();
    }

    private void buildBangla() {
        if (numbers) addCharacters(new String[]{"১","২","৩","৪","৫","৬","৭","৮","৯","০"});
        String[][] banglaRows = {
            {"অ","আ","ই","ঈ","উ","ঊ","ঋ","এ","ঐ","ও"},
            {"ঔ","ক","খ","গ","ঘ","ঙ","চ","ছ","জ","ঝ"},
            {"ঞ","ট","ঠ","ড","ঢ","ণ","ত","থ","দ","ধ"},
            {"ন","প","ফ","ব","ভ","ম","য","র","ল","শ"},
            {"ষ","স","হ","ড়","ঢ়","য়","ং","ঃ","ঁ","ৎ"},
            {"া","ি","ী","ু","ূ","ৃ","ে","ৈ","ো","ৌ"}
        };
        for (String[] line : banglaRows) addCharacters(line);
        addCharacters(new String[]{"্","্য","্র","ঁ","ং","ঃ"});
        addBottomRow();
    }

    private void buildJapanese() {
        if (numbers) addCharacters(new String[]{"1","2","3","4","5","6","7","8","9","0"});
        String[][] kanaRows = {
            {"あ","い","う","え","お","か","き","く","け","こ"},
            {"さ","し","す","せ","そ","た","ち","つ","て","と"},
            {"な","に","ぬ","ね","の","は","ひ","ふ","へ","ほ"},
            {"ま","み","む","め","も","や","ゆ","よ","ら","り"},
            {"る","れ","ろ","わ","を","ん","が","ぎ","ぐ","げ"},
            {"ご","ざ","じ","ず","ぜ","ぞ","だ","ぢ","づ","で"},
            {"ど","ば","び","ぶ","べ","ぼ","ぱ","ぴ","ぷ","ぺ"},
            {"ぽ"}
        };
        for (String[] line : kanaRows) {
            Key[] lineKeys = new Key[line.length];
            for (int i = 0; i < line.length; i++) lineKeys[i] = k(line[i], line[i], Kind.KANA, 1f, false, false);
            row(lineKeys);
        }
        addBottomRow();
    }

    private void addBottomRow() {
        String punctuation = language == BAN ? "।" : language == JAP ? "。" : ".";
        row(
            k(numbers ? "ABC" : "?123", "", Kind.NUMBERS, 1.35f, true, true),
            k("🌐", "", Kind.GLOBE, 1.25f, true, false),
            k("space", " ", Kind.SPACE, 2.45f, true, true),
            k(punctuation, punctuation, Kind.CHAR, 0.72f, true, false),
            k("↵", "\n", Kind.ENTER, 0.90f, true, false),
            k("🗑", "", Kind.BIN, 1.05f, true, false)
        );
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (width <= 0) width = (int) dp(360);
        topArea = dp(56);
        rowGap = dp(4);
        float screenDp = getResources().getDisplayMetrics().heightPixels / density;
        // Use a taller IME canvas so keycaps and glyphs remain comfortably tappable.
        float maxKeyboardHeight = Math.min(screenDp * 0.40f, dp(360));
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        if (heightMode != MeasureSpec.UNSPECIFIED) {
            maxKeyboardHeight = Math.min(maxKeyboardHeight, heightSize);
        }
        float fixedHeight = topArea + dp(8) + rowGap * Math.max(0, rows.size() - 1);
        float available = Math.max(dp(18) * rows.size(), maxKeyboardHeight - fixedHeight);
        keyHeight = Math.min(dp(48), available / Math.max(1, rows.size()));
        int desiredHeight = (int) (fixedHeight + rows.size() * keyHeight);
        int resolvedHeight = resolveSize(desiredHeight, heightMeasureSpec);
        if (resolvedHeight < desiredHeight) {
            float actualAvailable = Math.max(dp(18) * rows.size(), resolvedHeight - fixedHeight);
            keyHeight = actualAvailable / Math.max(1, rows.size());
        }
        setMeasuredDimension(width, resolvedHeight);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(BG);
        drawHeader(canvas);
        float y = topArea;
        float side = dp(9);
        float gap = dp(5);
        for (List<Key> line : rows) {
            float availableWidth = getWidth() - side * 2 - gap * (line.size() - 1);
            float totalWeight = 0;
            for (Key key : line) totalWeight += key.weight;
            float x = side;
            if (language == ENG && line.size() == 9) x += dp(14); // subtle home-row inset, like the approved reference
            float widthForLine = availableWidth;
            if (language == ENG && line.size() == 9) widthForLine -= dp(28);
            float eachUnit = widthForLine / totalWeight;
            for (Key key : line) {
                float w = eachUnit * key.weight;
                key.bounds.set(x, y, x + w, y + keyHeight);
                drawKey(canvas, key, key == pressedKey);
                x += w + gap;
            }
            y += keyHeight + rowGap;
        }
    }

    private void drawHeader(Canvas canvas) {
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(dp(17)); paint.setColor(WHITE); paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("JOY", dp(12), dp(22), paint);
        paint.setColor(0xFF9992FF);
        canvas.drawText("KEYBOARD", dp(48), dp(22), paint);
        paint.setTextAlign(Paint.Align.RIGHT); paint.setTextSize(dp(12)); paint.setColor(PURPLE);
        String lang = language == BAN ? "Ban" : language == JAP ? "Jap" : "Eng";
        canvas.drawText(lang, getWidth() - dp(12), dp(21), paint);

        if (isPasswordField()) return;
        float y = dp(31), x = dp(10);
        String[] chips = {"JOY", "Suggestions", "⋯"};
        float[] widths = {dp(46), dp(98), dp(30)};
        for (int i = 0; i < chips.length; i++) {
            paint.setColor(0xFF242630);
            canvas.drawRoundRect(x, y, x + widths[i], y + dp(27), dp(8), dp(8), paint);
            paint.setColor(0xFFB4B5C0); paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(dp(12)); paint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = paint.getFontMetrics();
            canvas.drawText(chips[i], x + widths[i] / 2, y + dp(12.5f) - (fm.ascent + fm.descent) / 2, paint);
            x += widths[i] + dp(7);
        }
    }

    private void drawKey(Canvas canvas, Key key, boolean pressed) {
        int color = pressed ? KEY_PRESSED : key.special ? KEY_SPECIAL : KEY;
        paint.setColor(0x66101014);
        canvas.drawRoundRect(key.bounds.left, key.bounds.top + dp(2), key.bounds.right, key.bounds.bottom + dp(2), dp(9), dp(9), paint);
        paint.setColor(color);
        canvas.drawRoundRect(key.bounds, dp(9), dp(9), paint);
        paint.setColor(WHITE);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        float font = key.small ? dp(17) : dp(26);
        if (key.label.length() > 2 && !key.label.equals("?123")) font = dp(16);
        if (key.label.equals("space")) font = dp(16);
        if (key.label.equals("🗑") || key.label.equals("🌐") || key.label.equals("↵")) font = dp(27);
        if (language == JAP && key.kind == Kind.KANA) font = dp(25);
        // Use more of each keycap for the glyph while keeping it inside the key.
        paint.setTextSize(Math.min(font, keyHeight * 0.82f));
        paint.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float centerY = key.bounds.centerY() - (fm.ascent + fm.descent) / 2;
        String label = key.label;
        if (language == ENG && shift && key.kind == Kind.CHAR && key.value.length() == 1) label = key.value.toUpperCase(Locale.ROOT);
        canvas.drawText(label, key.bounds.centerX(), centerY, paint);
    }

    private Key keyAt(float x, float y) {
        for (Key key : allKeys) if (key.bounds.contains(x, y)) return key;
        return null;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedKey = keyAt(x, y);
                if (pressedKey == null) return true;
                if (pressedKey.kind == Kind.BIN) startDeleteHold();
                if (pressedKey.kind == Kind.KANA) {
                    activeKana = pressedKey;
                    kanaLongPressed = false;
                    handler.removeCallbacks(kanaHold);
                    handler.postDelayed(kanaHold, 1000);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressedKey != null && !pressedKey.bounds.contains(x, y)) {
                    if (pressedKey.kind == Kind.BIN) stopDeleteHold();
                    if (pressedKey.kind == Kind.KANA) cancelKanaHold();
                    pressedKey = null;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                Key released = pressedKey;
                if (released != null) {
                    if (released.kind == Kind.KANA) {
                        handler.removeCallbacks(kanaHold);
                        if (!kanaLongPressed && activeKana != null) service.commitJoyText(activeKana.value);
                    } else if (released.kind == Kind.BIN) {
                        stopDeleteHold();
                    } else {
                        handleKey(released);
                    }
                }
                pressedKey = null; activeKana = null; kanaLongPressed = false;
                invalidate(); performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                stopDeleteHold(); cancelKanaHold(); pressedKey = null; activeKana = null;
                invalidate(); return true;
        }
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    private void startDeleteHold() {
        stopDeleteHold(); deleting = true;
        service.deleteJoyText(); // one deletion immediately on tap/down
        handler.postDelayed(deleteHoldStart, 360);
    }
    private void stopDeleteHold() {
        deleting = false;
        handler.removeCallbacks(deleteHoldStart);
        handler.removeCallbacks(deleteRepeat);
    }
    private void cancelKanaHold() {
        handler.removeCallbacks(kanaHold);
        activeKana = null;
        kanaLongPressed = false;
    }

    private void handleKey(Key key) {
        switch (key.kind) {
            case CHAR:
                String value = key.value;
                if (language == ENG && shift) { value = value.toUpperCase(Locale.ROOT); shift = false; }
                service.commitJoyText(value); break;
            case SHIFT:
                shift = !shift; break;
            case NUMBERS:
                numbers = !numbers; rebuildRows(); break;
            case ABC:
                numbers = false; rebuildRows(); break;
            case GLOBE:
                language = (language + 1) % 3;
                numbers = isNumericEditor(); shift = false;
                service.getSharedPreferences("joy_keyboard", Context.MODE_PRIVATE).edit().putInt("language", language).apply();
                rebuildRows(); break;
            case SPACE:
                service.commitJoyText(" "); break;
            case ENTER:
                service.performJoyEnter(); break;
            default: break;
        }
        invalidate();
    }

    private String toKatakana(String hiragana) {
        if (hiragana == null || hiragana.isEmpty()) return hiragana;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < hiragana.length(); i++) {
            char c = hiragana.charAt(i);
            if (c >= '\u3041' && c <= '\u3096') out.append((char) (c + 0x60));
            else out.append(c);
        }
        return out.toString();
    }

    /** Returns UTF-16 code-unit length of the previous grapheme cluster. */
    static int previousGraphemeLength(String text) {
        if (text == null || text.isEmpty()) return 0;
        int end = text.length();
        int start;
        if (Build.VERSION.SDK_INT >= 24) {
            android.icu.text.BreakIterator it = android.icu.text.BreakIterator.getCharacterInstance(Locale.ROOT);
            it.setText(text);
            start = it.preceding(end);
        } else {
            BreakIterator it = BreakIterator.getCharacterInstance(Locale.ROOT);
            it.setText(text);
            start = it.preceding(end);
        }
        if (start == BreakIterator.DONE || start < 0 || start >= end) {
            int cp = text.codePointBefore(end);
            return Character.charCount(cp);
        }
        return end - start;
    }
}
