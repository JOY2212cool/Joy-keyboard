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
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import androidx.emoji2.text.EmojiCompat;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * JOY Keyboard custom IME view.
 * Emoji inventory: Unicode Emoji 18.0 fully-qualified RGI sequences.
 */
public class JoyKeyboardView extends View {
    private static final int BAN = 0, JAP = 1, ENG = 2;
    // Desh-inspired dark teal palette.
    private static final int BG = 0xFF071A18;
    private static final int KEY = 0xFF263637;
    private static final int KEY_PRESSED = 0xFF3B6662;
    private static final int KEY_SPECIAL = 0xFF102725;
    private static final int KEY_ACCENT = 0xFF4E8981;
    private static final int WHITE = 0xFFF5F5FA;
    private static final int PURPLE = 0xFFC5C4FF;

    private static final String[] EMOJI_GROUPS = {
        "Recent", "Smileys & Emotion", "People & Body", "Animals & Nature",
        "Food & Drink", "Travel & Places", "Activities", "Objects", "Symbols", "Flags"
    };
    private static final String[] EMOJI_TAB_ICONS = {
        "◷", "😀", "👋", "🐻", "🍔", "🚗", "⚽", "💡", "❤️", "🏳️"
    };
    private static final String RECENT_PREF = "recent_emojis";
    private static final int MAX_RECENT = 48;

    private final JoyImeService service;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint emojiPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<List<Key>> rows = new ArrayList<>();
    private final List<Key> allKeys = new ArrayList<>();
    private final List<EmojiItem> emojiCatalog = new ArrayList<>();
    private final Map<String, EmojiItem> emojiByGlyph = new HashMap<>();
    private final List<EmojiItem> visibleEmojis = new ArrayList<>();
    private final List<RectF> emojiCells = new ArrayList<>();
    private final List<RectF> emojiTabs = new ArrayList<>();
    private final RectF[] suggestionBounds = {new RectF(), new RectF(), new RectF()};
    private final String[] suggestionWords = {"", "", ""};
    private final RectF emojiBackBounds = new RectF();
    private final float density;

    private int language = ENG;
    private boolean shift;
    private boolean japaneseInputMode = true;
    private boolean japaneseEngineReady;
    private boolean japaneseCandidatesActive;
    private final int[] japaneseCandidateIds = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
    private boolean numbers;
    private boolean emojiPicker;
    private int emojiCategory;
    private int emojiFirstIndex;
    private int emojiColumns = 8;
    private float emojiGridTop;
    private float emojiCellHeight;
    private float emojiDownY;
    private int emojiDownFirst;
    private boolean emojiMoved;
    private EditorInfoHolder editorInfoHolder;
    private Key pressedKey;
    private Key activeKana;
    private boolean kanaLongPressed;
    private Key activePunctuation;
    private boolean punctuationLongPressed;
    private boolean keyHandledOnDown;
    private boolean capitalizeNext;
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
            service.commitJoyText(toKatakana(activeKana.value));
            invalidate();
        }
    };
    private final Runnable punctuationHold = new Runnable() {
        @Override public void run() {
            if (activePunctuation == null) return;
            punctuationLongPressed = true;
            if (language == JAP && service.isJapaneseInputMode()) service.sendJapanesePunctuation("、");
            else service.commitJoyText(language == JAP ? "、" : ",");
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
        language = service.getSharedPreferences("joy_keyboard", Context.MODE_PRIVATE)
                .getInt("language", ENG);
        loadEmojiCatalog();
        rebuildRows();
    }

    private static final class EmojiItem {
        final String group;
        final String glyph;
        final String name;
        EmojiItem(String group, String glyph, String name) {
            this.group = group;
            this.glyph = glyph;
            this.name = name;
        }
    }

    private void loadEmojiCatalog() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getResources().openRawResource(R.raw.emoji_catalog), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                String[] parts = line.split("\\t", 3);
                if (parts.length != 3) continue;
                EmojiItem item = new EmojiItem(parts[0], parts[1], parts[2]);
                emojiCatalog.add(item);
                emojiByGlyph.put(item.glyph, item);
            }
        } catch (Exception ignored) {
            // Keyboard remains usable even if a future build accidentally omits the optional catalog.
        }
    }

    void setEditorInfo(android.view.inputmethod.EditorInfo info) {
        int inputType = info == null ? InputType.TYPE_CLASS_TEXT : info.inputType;
        editorInfoHolder = new EditorInfoHolder(inputType);
        boolean numericField = isNumericEditor();
        if (numbers != numericField) {
            numbers = numericField;
            rebuildRows();
        }
        capitalizeNext = service.shouldCapitalizeNextEnglishLetter();
        service.updateKeyboardWindowHeight(getPreferredHeightPx());
        invalidate();
    }

    void setJapaneseEngineReady(boolean ready) {
        japaneseEngineReady = ready;
        invalidate();
    }

    void setJapaneseInputMode(boolean enabled) {
        japaneseInputMode = enabled;
        if (!enabled) setJapaneseCandidates(new String[0], new int[0]);
        invalidate();
    }

    void setJapaneseCandidates(String[] words, int[] ids) {
        japaneseCandidatesActive = language == JAP && words != null && words.length > 0;
        for (int i = 0; i < suggestionWords.length; i++) {
            suggestionWords[i] = words != null && i < words.length && words[i] != null
                    ? words[i] : "";
            japaneseCandidateIds[i] = ids != null && i < ids.length ? ids[i] : Integer.MIN_VALUE;
        }
        invalidate();
    }

    void setSuggestionWords(String[] words) {
        japaneseCandidatesActive = false;
        for (int i = 0; i < suggestionWords.length; i++) {
            suggestionWords[i] = words != null && i < words.length && words[i] != null
                    ? words[i] : "";
            japaneseCandidateIds[i] = Integer.MIN_VALUE;
        }
        invalidate();
    }

    void onKeyboardHidden() {
        stopDeleteHold();
        cancelKanaHold();
        cancelPunctuationHold();
        pressedKey = null;
        emojiPicker = false;
        invalidate();
    }

    int getPreferredHeightPx() {
        float desiredDp;
        if (emojiPicker) {
            desiredDp = 350f;
        } else {
            float rowHeight = language == ENG ? 58f : language == BAN ? 39f : 36f;
            desiredDp = 40f + 6f + 3f * Math.max(0, rows.size() - 1)
                    + rowHeight * rows.size();
        }
        return Math.round(desiredDp * density);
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

    private enum Kind { CHAR, SHIFT, NUMBERS, BIN, GLOBE, SPACE, ENTER, KANA, ABC, EMOJI, PUNCT, JAPANESE_INPUT }

    private static final class Key {
        final String label;
        final String value;
        final Kind kind;
        final float weight;
        final boolean special;
        final boolean small;
        RectF bounds = new RectF();
        Key(String label, String value, Kind kind, float weight, boolean special, boolean small) {
            this.label = label;
            this.value = value;
            this.kind = kind;
            this.weight = weight;
            this.special = special;
            this.small = small;
        }
    }

    private Key k(String label) {
        return new Key(label, label, Kind.CHAR, 1f, false, false);
    }

    private Key k(String label, String value, Kind kind, float weight, boolean special, boolean small) {
        return new Key(label, value, kind, weight, special, small);
    }

    private void row(Key... keys) {
        List<Key> list = new ArrayList<>();
        for (Key key : keys) list.add(key);
        rows.add(list);
    }

    private void rebuildRows() {
        rows.clear();
        allKeys.clear();
        if (language == ENG) buildEnglish();
        else if (language == BAN) buildBangla();
        else buildJapanese();
        for (List<Key> line : rows) allKeys.addAll(line);
        requestLayout();
        invalidate();
    }

    private void addCharacters(String[] chars) {
        Key[] items = new Key[chars.length];
        for (int i = 0; i < chars.length; i++) items[i] = k(chars[i]);
        row(items);
    }

    private void buildEnglish() {
        // Standard number row stays visible above QWERTY.
        addCharacters(new String[]{"1","2","3","4","5","6","7","8","9","0"});
        if (numbers) {
            addCharacters(new String[]{"@","#","$","%","&","-","+","(",")","/"});
            row(k("*"), k("'"), k(":"), k(";"), k("!"), k("?"), k("="));
        } else {
            addCharacters(new String[]{"q","w","e","r","t","y","u","i","o","p"});
            addCharacters(new String[]{"a","s","d","f","g","h","j","k","l"});
            Key[] third = new Key[9];
            third[0] = k("⇧", "", Kind.SHIFT, 1.0f, true, false);
            String[] letters = {"z","x","c","v","b","n","m"};
            for (int i = 0; i < letters.length; i++) third[i + 1] = k(letters[i]);
            third[8] = k("⌫", "", Kind.BIN, 1.0f, true, false);
            row(third);
        }
        addBottomRow();
    }

    private void buildBangla() {
        addCharacters(new String[]{"1","2","3","4","5","6","7","8","9","0"});
        if (numbers) addCharacters(new String[]{"১","২","৩","৪","৫","৬","৭","৮","৯","০"});
        String[][] banglaRows = {
            {"অ","আ","ই","ঈ","উ","ঊ","ঋ","এ","ঐ","ও"},
            {"ঔ","ক","খ","গ","ঘ","ঙ","চ","ছ","জ","ঝ"},
            {"ঞ","ট","ঠ","ড","ঢ","ণ","ত","থ","দ","ধ"},
            {"ন","প","ফ","ব","ভ","ম","য","র","ল","শ"},
            {"ষ","স","হ","ড়","ঢ়","য়","ং","ঃ","ঁ","ৎ"},
            {"া","ি","ী","ু","ূ","ৃ","ে","ৈ","ো","ৌ"},
            {"্","্য","্র","ক্ষ","জ্ঞ","ত্র"}
        };
        for (String[] line : banglaRows) addCharacters(line);
        addBottomRow();
    }

    private void buildJapanese() {
        // Japanese mode uses the same familiar QWERTY geometry as Desh Keyboard.
        // The Japanese conversion engine will handle Romaji-to-Kana/Kanji separately.
        addCharacters(new String[]{"1","2","3","4","5","6","7","8","9","0"});
        if (numbers) {
            addCharacters(new String[]{"@","#","$","%","&","-","+","(",")","/"});
            row(k("*"), k("'"), k(":"), k(";"), k("!"), k("?"), k("="));
        } else {
            addCharacters(new String[]{"q","w","e","r","t","y","u","i","o","p"});
            addCharacters(new String[]{"a","s","d","f","g","h","j","k","l"});
            Key[] third = new Key[9];
            third[0] = k("⇧", "", Kind.SHIFT, 1.0f, true, false);
            String[] letters = {"z","x","c","v","b","n","m"};
            for (int i = 0; i < letters.length; i++) third[i + 1] = k(letters[i]);
            third[8] = k("⌫", "", Kind.BIN, 1.0f, true, false);
            row(third);
        }
        addBottomRow();
    }

    private void addBottomRow() {
        String punctuation = language == BAN ? "।" : language == JAP ? "。" : ".";
        String punctuationLabel = language == BAN ? "।," : language == JAP ? "。" + "," : ".,";
        if (language == JAP && !numbers) {
            row(
                k("?123", "", Kind.NUMBERS, 1.02f, true, true),
                k("☺", "", Kind.EMOJI, 0.60f, true, false),
                k("🌐", "", Kind.GLOBE, 0.78f, true, false),
                k(japaneseInputMode ? "あ" : "A", "", Kind.JAPANESE_INPUT, 0.70f, true, false),
                k("space", " ", Kind.SPACE, 1.90f, true, true),
                k(punctuationLabel, punctuation, Kind.PUNCT, 0.68f, true, true),
                k("↵", "\n", Kind.ENTER, 0.72f, true, false)
            );
        } else if (language == BAN || numbers) {
            row(
                k(numbers ? "ABC" : "?123", "", Kind.NUMBERS, 1.08f, true, true),
                k("☺", "", Kind.EMOJI, 0.62f, true, false),
                k("🌐", "", Kind.GLOBE, 0.88f, true, false),
                k("space", " ", Kind.SPACE, 2.05f, true, true),
                k(punctuationLabel, punctuation, Kind.PUNCT, 0.70f, true, true),
                k("↵", "\n", Kind.ENTER, 0.78f, true, false),
                k("⌫", "", Kind.BIN, 0.86f, true, false)
            );
        } else {
            row(
                k("?123", "", Kind.NUMBERS, 1.08f, true, true),
                k("☺", "", Kind.EMOJI, 0.62f, true, false),
                k("🌐", "", Kind.GLOBE, 0.88f, true, false),
                k("space", " ", Kind.SPACE, 2.05f, true, true),
                k(punctuationLabel, punctuation, Kind.PUNCT, 0.70f, true, true),
                k("↵", "\n", Kind.ENTER, 0.78f, true, false)
            );
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (width <= 0) width = (int) dp(360);
        topArea = dp(40);
        rowGap = dp(3);
        int heightMode = MeasureSpec.getMode(heightMeasureSpec);
        int heightSize = MeasureSpec.getSize(heightMeasureSpec);
        int desiredHeight = getPreferredHeightPx();
        int resolvedHeight = heightMode == MeasureSpec.UNSPECIFIED
                ? desiredHeight : heightMode == MeasureSpec.AT_MOST
                ? Math.min(desiredHeight, heightSize) : heightSize;

        if (emojiPicker) {
            keyHeight = 0;
        } else {
            float fixedHeight = topArea + dp(6) + rowGap * Math.max(0, rows.size() - 1);
            float available = Math.max(dp(18) * rows.size(), resolvedHeight - fixedHeight);
            keyHeight = available / Math.max(1, rows.size());
        }
        setMeasuredDimension(width, resolvedHeight);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(BG);
        drawHeader(canvas);
        if (emojiPicker) {
            drawEmojiPicker(canvas);
            return;
        }

        float y = topArea;
        float side = dp(4);
        float gap = dp(3);
        for (List<Key> line : rows) {
            float availableWidth = getWidth() - side * 2 - gap * (line.size() - 1);
            float totalWeight = 0;
            for (Key key : line) totalWeight += key.weight;
            float x = side;
            float widthForLine = availableWidth;
            if (language == ENG && line.size() == 9) {
                x += dp(12);
                widthForLine -= dp(24);
            }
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
        if (emojiPicker) {
            paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            paint.setTextSize(dp(17));
            paint.setColor(WHITE);
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText("EMOJI", dp(12), dp(25), paint);
            emojiBackBounds.set(getWidth() - dp(42), dp(5), getWidth() - dp(8), dp(35));
            paint.setColor(KEY_SPECIAL);
            canvas.drawRoundRect(emojiBackBounds, dp(7), dp(7), paint);
            paint.setColor(WHITE);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(dp(21));
            Paint.FontMetrics fm = paint.getFontMetrics();
            canvas.drawText("⌨", emojiBackBounds.centerX(),
                    emojiBackBounds.centerY() - (fm.ascent + fm.descent) / 2, paint);
            return;
        }

        // Replace the old JOY KEYBOARD title with a conventional three-word suggestion strip.
        float width = getWidth() / 3f;
        for (int i = 0; i < 3; i++) {
            RectF bounds = suggestionBounds[i];
            bounds.set(i * width, dp(4), (i + 1) * width, topArea - dp(4));
            paint.setColor(BG);
            canvas.drawRect(bounds, paint);
            if (i > 0) {
                paint.setColor(0xFF30323C);
                canvas.drawRect(i * width, dp(10), i * width + dp(1), topArea - dp(10), paint);
            }
            String word = suggestionWords[i];
            if (!word.isEmpty()) {
                paint.setColor(WHITE);
                paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(dp(15));
                Paint.FontMetrics fm = paint.getFontMetrics();
                canvas.drawText(word, bounds.centerX(),
                        bounds.centerY() - (fm.ascent + fm.descent) / 2, paint);
            }
        }
    }

    private void drawKey(Canvas canvas, Key key, boolean pressed) {
        int color = pressed ? KEY_PRESSED : key.kind == Kind.ENTER ? KEY_ACCENT
                : key.special ? KEY_SPECIAL : KEY;
        paint.setColor(0x66101014);
        canvas.drawRoundRect(key.bounds.left, key.bounds.top + dp(1), key.bounds.right,
                key.bounds.bottom + dp(1), dp(6), dp(6), paint);
        paint.setColor(color);
        canvas.drawRoundRect(key.bounds, dp(6), dp(6), paint);
        paint.setColor(WHITE);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));

        float font = key.small ? dp(15) : dp(23);
        if (key.label.length() > 2 && !key.label.equals("?123")) font = dp(14);
        if (key.label.equals("space")) font = dp(14);
        if (key.kind == Kind.PUNCT) font = dp(17);
        if (key.kind == Kind.EMOJI || key.label.equals("🌐") || key.label.equals("↵")
                || key.kind == Kind.SHIFT || key.kind == Kind.BIN) font = dp(22);
        if (key.kind == Kind.JAPANESE_INPUT) font = dp(19);
        if (language == JAP && key.kind == Kind.KANA) font = dp(21);
        if (language == BAN && key.kind == Kind.CHAR) font = dp(21);

        paint.setTextSize(Math.min(font, keyHeight * 0.78f));
        paint.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float centerY = key.bounds.centerY() - (fm.ascent + fm.descent) / 2;
        String label = key.label;
        if (language == ENG && key.kind == Kind.CHAR && key.value.length() == 1
                && (shift || capitalizeNext || service.shouldCapitalizeNextEnglishLetter())) {
            label = key.value.toUpperCase(Locale.ROOT);
        }
        if (key.kind == Kind.JAPANESE_INPUT) {
            label = japaneseInputMode && !isPasswordField() ? "あ" : "A";
            paint.setColor(japaneseEngineReady ? WHITE : 0xFF9AA6A4);
        }
        canvas.drawText(label, key.bounds.centerX(), centerY, paint);
    }

    private void drawEmojiPicker(Canvas canvas) {
        emojiTabs.clear();
        emojiCells.clear();

        float tabTop = topArea + dp(3);
        float tabHeight = dp(34);
        float tabWidth = getWidth() / (float) EMOJI_GROUPS.length;
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        for (int i = 0; i < EMOJI_GROUPS.length; i++) {
            RectF tab = new RectF(i * tabWidth + dp(1), tabTop,
                    (i + 1) * tabWidth - dp(1), tabTop + tabHeight);
            emojiTabs.add(tab);
            paint.setColor(i == emojiCategory ? KEY_SPECIAL : BG);
            canvas.drawRoundRect(tab, dp(6), dp(6), paint);
            paint.setColor(i == emojiCategory ? WHITE : 0xFFB7B8C3);
            paint.setTextSize(dp(18));
            paint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = paint.getFontMetrics();
            canvas.drawText(EMOJI_TAB_ICONS[i], tab.centerX(),
                    tab.centerY() - (fm.ascent + fm.descent) / 2, paint);
        }

        emojiColumns = 8;
        float side = dp(5);
        float usableWidth = getWidth() - side * 2;
        float cellWidth = usableWidth / emojiColumns;
        emojiCellHeight = dp(42);
        emojiGridTop = tabTop + tabHeight + dp(4);
        int visibleRows = Math.max(1, (int) ((getHeight() - emojiGridTop - dp(4)) / emojiCellHeight));
        int limit = Math.min(visibleEmojis.size(), emojiFirstIndex + visibleRows * emojiColumns);

        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        paint.setTextSize(dp(25));
        for (int i = emojiFirstIndex; i < limit; i++) {
            int slot = i - emojiFirstIndex;
            int col = slot % emojiColumns;
            int row = slot / emojiColumns;
            RectF cell = new RectF(side + col * cellWidth + dp(1),
                    emojiGridTop + row * emojiCellHeight,
                    side + (col + 1) * cellWidth - dp(1),
                    emojiGridTop + (row + 1) * emojiCellHeight - dp(1));
            emojiCells.add(cell);
            paint.setColor(0xFF171920);
            canvas.drawRoundRect(cell, dp(5), dp(5), paint);
            paint.setColor(WHITE);
            EmojiItem item = visibleEmojis.get(i);
            drawEmojiGlyph(canvas, item.glyph, cell);
        }

        if (visibleEmojis.isEmpty()) {
            paint.setColor(0xFF9294A3);
            paint.setTextSize(dp(14));
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("Your recently used emojis will appear here",
                    getWidth() / 2f, emojiGridTop + dp(42), paint);
        }
    }

    private void drawEmojiGlyph(Canvas canvas, String glyph, RectF cell) {
        emojiPaint.setColor(WHITE);
        emojiPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        emojiPaint.setTextSize(dp(25));
        emojiPaint.setTextAlign(Paint.Align.LEFT);
        try {
            CharSequence processed = EmojiCompat.get().process(glyph);
            int width = Math.max(1, (int) cell.width());
            StaticLayout layout = StaticLayout.Builder
                    .obtain(processed, 0, processed.length(), emojiPaint, width)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setIncludePad(false)
                    .setMaxLines(1)
                    .build();
            canvas.save();
            canvas.translate(cell.left, cell.centerY() - layout.getHeight() / 2f);
            layout.draw(canvas);
            canvas.restore();
        } catch (RuntimeException notReady) {
            paint.setColor(WHITE);
            paint.setTextSize(dp(25));
            paint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics fm = paint.getFontMetrics();
            canvas.drawText(glyph, cell.centerX(),
                    cell.centerY() - (fm.ascent + fm.descent) / 2, paint);
        }
    }

    private void setEmojiCategory(int category) {
        emojiCategory = Math.max(0, Math.min(EMOJI_GROUPS.length - 1, category));
        visibleEmojis.clear();
        if (emojiCategory == 0) {
            for (String glyph : getRecentEmojiGlyphs()) {
                EmojiItem item = emojiByGlyph.get(glyph);
                if (item != null) visibleEmojis.add(item);
            }
        } else {
            String group = EMOJI_GROUPS[emojiCategory];
            for (EmojiItem item : emojiCatalog) {
                if (group.equals(item.group)) visibleEmojis.add(item);
            }
        }
        emojiFirstIndex = 0;
        invalidate();
    }

    private List<String> getRecentEmojiGlyphs() {
        String stored = service.getSharedPreferences("joy_keyboard", Context.MODE_PRIVATE)
                .getString(RECENT_PREF, "");
        List<String> result = new ArrayList<>();
        if (stored == null || stored.isEmpty()) return result;
        String[] parts = stored.split(String.valueOf('\u001F'));
        for (String part : parts) if (!part.isEmpty()) result.add(part);
        return result;
    }

    private void rememberEmoji(String glyph) {
        List<String> recent = getRecentEmojiGlyphs();
        recent.remove(glyph);
        recent.add(0, glyph);
        if (recent.size() > MAX_RECENT) recent = new ArrayList<>(recent.subList(0, MAX_RECENT));
        StringBuilder saved = new StringBuilder();
        for (String item : recent) {
            if (saved.length() > 0) saved.append('\u001F');
            saved.append(item);
        }
        service.getSharedPreferences("joy_keyboard", Context.MODE_PRIVATE).edit()
                .putString(RECENT_PREF, saved.toString()).apply();
    }

    private void enterEmojiPicker() {
        if (isPasswordField()) return;
        emojiPicker = true;
        setEmojiCategory(emojiCategory);
        service.updateKeyboardWindowHeight(getPreferredHeightPx());
        requestLayout();
        invalidate();
    }

    private void exitEmojiPicker() {
        emojiPicker = false;
        service.updateKeyboardWindowHeight(getPreferredHeightPx());
        requestLayout();
        invalidate();
    }

    private void handleEmojiTouch(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                emojiDownY = y;
                emojiDownFirst = emojiFirstIndex;
                emojiMoved = false;
                return;
            case MotionEvent.ACTION_MOVE:
                if (y < emojiGridTop) return;
                float diff = emojiDownY - y;
                if (Math.abs(diff) > dp(8)) {
                    emojiMoved = true;
                    int rowsToMove = Math.round(diff / emojiCellHeight);
                    int maxFirst = visibleEmojis.isEmpty() ? 0
                            : ((visibleEmojis.size() - 1) / emojiColumns) * emojiColumns;
                    emojiFirstIndex = Math.max(0, Math.min(maxFirst,
                            emojiDownFirst + rowsToMove * emojiColumns));
                    invalidate();
                }
                return;
            case MotionEvent.ACTION_UP:
                if (emojiBackBounds.contains(x, y)) {
                    exitEmojiPicker();
                    return;
                }
                if (emojiMoved) return;
                for (int i = 0; i < emojiTabs.size(); i++) {
                    if (emojiTabs.get(i).contains(x, y)) {
                        setEmojiCategory(i);
                        return;
                    }
                }
                for (int i = 0; i < emojiCells.size(); i++) {
                    if (emojiCells.get(i).contains(x, y)) {
                        int itemIndex = emojiFirstIndex + i;
                        if (itemIndex >= 0 && itemIndex < visibleEmojis.size()) {
                            EmojiItem item = visibleEmojis.get(itemIndex);
                            service.commitJoyText(item.glyph);
                            rememberEmoji(item.glyph);
                        }
                        return;
                    }
                }
                return;
            case MotionEvent.ACTION_CANCEL:
                emojiMoved = false;
                return;
            default:
                return;
        }
    }

    private Key keyAt(float x, float y) {
        // Resolve Delete first using a forgiving touch target. The visual icon can
        // occupy only the centre of its keycap; every point on/near the cap should
        // still activate the same delete gesture in Bangla, Japanese and English.
        for (Key key : allKeys) {
            if (key.kind == Kind.BIN) {
                RectF hit = new RectF(key.bounds);
                hit.inset(-dp(12), -dp(10));
                if (hit.contains(x, y)) return key;
            }
        }
        for (Key key : allKeys) if (key.bounds.contains(x, y)) return key;
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (emojiPicker) {
            handleEmojiTouch(event);
            return true;
        }

        float x = event.getX();
        float y = event.getY();
        int action = event.getActionMasked();

        // Suggestion selection is always explicit; no automatic word replacement.
        if (action == MotionEvent.ACTION_DOWN && y < topArea) {
            for (int i = 0; i < suggestionBounds.length; i++) {
                if (suggestionBounds[i].contains(x, y) && !suggestionWords[i].isEmpty()) {
                    if (language == JAP && japaneseCandidatesActive) {
                        service.selectJapaneseCandidate(japaneseCandidateIds[i]);
                    } else {
                        service.replaceCurrentWord(suggestionWords[i]);
                    }
                    return true;
                }
            }
            return true;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                pressedKey = keyAt(x, y);
                keyHandledOnDown = false;
                if (pressedKey == null) return true;
                if (pressedKey.kind == Kind.BIN) {
                    startDeleteHold();
                    keyHandledOnDown = true;
                } else if (pressedKey.kind == Kind.KANA) {
                    activeKana = pressedKey;
                    kanaLongPressed = false;
                    handler.removeCallbacks(kanaHold);
                    handler.postDelayed(kanaHold, 500);
                } else if (pressedKey.kind == Kind.PUNCT) {
                    activePunctuation = pressedKey;
                    punctuationLongPressed = false;
                    handler.removeCallbacks(punctuationHold);
                    handler.postDelayed(punctuationHold, 400);
                } else {
                    handleKey(pressedKey);
                    keyHandledOnDown = true;
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (pressedKey != null) {
                    // Once Delete is pressed, keep its repeat active until the finger
                    // is lifted or the gesture is cancelled. Small finger drift must
                    // not cancel long-press, regardless of the active language layout.
                    if (pressedKey.kind != Kind.BIN && !pressedKey.bounds.contains(x, y)) {
                        if (pressedKey.kind == Kind.KANA) cancelKanaHold();
                        if (pressedKey.kind == Kind.PUNCT) cancelPunctuationHold();
                        pressedKey = null;
                        invalidate();
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
                getParent().requestDisallowInterceptTouchEvent(false);
                Key released = pressedKey;
                if (released != null) {
                    if (released.kind == Kind.KANA) {
                        handler.removeCallbacks(kanaHold);
                        if (!kanaLongPressed && activeKana != null)
                            service.commitJoyText(activeKana.value);
                    } else if (released.kind == Kind.PUNCT) {
                        handler.removeCallbacks(punctuationHold);
                        if (!punctuationLongPressed) {
                            if (language == JAP && service.isJapaneseInputMode() && !isPasswordField()) service.sendJapanesePunctuation(released.value);
                            else service.commitJoyText(released.value);
                            if (language == ENG) capitalizeNext = service.shouldCapitalizeNextEnglishLetter();
                        }
                    } else if (released.kind == Kind.BIN) {
                        stopDeleteHold();
                    } else if (!keyHandledOnDown) {
                        handleKey(released);
                    }
                }
                pressedKey = null;
                activeKana = null;
                kanaLongPressed = false;
                activePunctuation = null;
                punctuationLongPressed = false;
                keyHandledOnDown = false;
                invalidate();
                performClick();
                return true;

            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                stopDeleteHold();
                cancelKanaHold();
                cancelPunctuationHold();
                pressedKey = null;
                activeKana = null;
                keyHandledOnDown = false;
                invalidate();
                return true;

            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    private void startDeleteHold() {
        stopDeleteHold();
        deleting = true;
        service.deleteJoyText();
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

    private void cancelPunctuationHold() {
        handler.removeCallbacks(punctuationHold);
        activePunctuation = null;
        punctuationLongPressed = false;
    }

    private void handleKey(Key key) {
        switch (key.kind) {
            case CHAR:
                String value = key.value;
                if (language == JAP) {
                    if (service.isJapaneseInputMode() && !isPasswordField()
                            && value.length() == 1 && Character.isLetter(value.charAt(0))) {
                        service.sendJapaneseRomaji(value.toLowerCase(Locale.ROOT));
                    } else {
                        service.commitJoyText(shift ? value.toUpperCase(Locale.ROOT) : value);
                    }
                    shift = false;
                    break;
                }
                if (language == ENG && value.length() == 1 && Character.isLetter(value.charAt(0))) {
                    if (shift || capitalizeNext || service.shouldCapitalizeNextEnglishLetter()) {
                        value = value.toUpperCase(Locale.ROOT);
                    }
                    shift = false;
                    capitalizeNext = false;
                }
                service.commitJoyText(value);
                if (language == ENG) capitalizeNext = service.shouldCapitalizeNextEnglishLetter();
                break;
            case PUNCT:
                if (language == JAP && service.isJapaneseInputMode() && !isPasswordField()) {
                    service.sendJapanesePunctuation(key.value);
                } else {
                    service.commitJoyText(key.value);
                }
                if (language == ENG) capitalizeNext = service.shouldCapitalizeNextEnglishLetter();
                break;
            case SHIFT:
                shift = !shift;
                break;
            case NUMBERS:
                numbers = !numbers;
                rebuildRows();
                service.updateKeyboardWindowHeight(getPreferredHeightPx());
                break;
            case ABC:
                numbers = false;
                rebuildRows();
                service.updateKeyboardWindowHeight(getPreferredHeightPx());
                break;
            case GLOBE:
                if (language == JAP) service.setJapaneseInputMode(false);
                language = (language + 1) % 3;
                if (language == JAP) {
                    service.setJapaneseInputMode(true);
                    japaneseInputMode = true;
                }
                numbers = isNumericEditor();
                shift = false;
                service.getSharedPreferences("joy_keyboard", Context.MODE_PRIVATE).edit()
                        .putInt("language", language).apply();
                rebuildRows();
                setSuggestionWords(new String[0]);
                service.refreshSuggestions(language == ENG);
                service.updateKeyboardWindowHeight(getPreferredHeightPx());
                break;
            case EMOJI:
                enterEmojiPicker();
                break;
            case SPACE:
                if (language == JAP && service.isJapaneseInputMode() && !isPasswordField()) service.sendJapaneseSpace();
                else service.commitJoyText(" ");
                break;
            case ENTER:
                if (language == JAP && service.hasJapaneseComposition()) service.submitJapaneseComposition();
                else service.performJoyEnter();
                break;
            case JAPANESE_INPUT:
                if (language == JAP) {
                    service.toggleJapaneseInputMode();
                    japaneseInputMode = service.isJapaneseInputMode();
                    rebuildRows();
                }
                break;
            default:
                break;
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

    static int previousGraphemeLength(String text) {
        if (text == null || text.isEmpty()) return 0;
        int end = text.length();
        int start;
        if (Build.VERSION.SDK_INT >= 24) {
            android.icu.text.BreakIterator it =
                    android.icu.text.BreakIterator.getCharacterInstance(Locale.ROOT);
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
