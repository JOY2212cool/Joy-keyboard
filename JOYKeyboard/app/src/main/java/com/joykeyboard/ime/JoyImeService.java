package com.joykeyboard.ime;

import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.textservice.SpellCheckerSession;
import android.view.textservice.SpellCheckerSession.SpellCheckerSessionListener;
import android.view.textservice.SuggestionsInfo;
import android.view.textservice.TextInfo;
import android.view.textservice.TextServicesManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import android.view.ViewGroup;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/** Android system IME service. The keyboard sends text through InputConnection. */
public class JoyImeService extends InputMethodService implements SpellCheckerSessionListener {
    private JoyKeyboardView keyboardView;
    private SpellCheckerSession spellCheckerSession;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile String requestedWord = "";

    @Override
    public void onCreate() {
        super.onCreate();
        TextServicesManager manager = (TextServicesManager) getSystemService(TEXT_SERVICES_MANAGER_SERVICE);
        if (manager != null) {
            spellCheckerSession = manager.newSpellCheckerSession(null, Locale.ENGLISH, this, false);
        }
    }

    @Override
    public View onCreateInputView() {
        keyboardView = new JoyKeyboardView(this);
        updateKeyboardWindowHeight(keyboardView.getPreferredHeightPx());
        return keyboardView;
    }

    @Override
    public void onDestroy() {
        if (spellCheckerSession != null) {
            spellCheckerSession.close();
            spellCheckerSession = null;
        }
        super.onDestroy();
    }

    /** Resize the IME window to the active layout so no unused black strip remains. */
    void updateKeyboardWindowHeight(int requestedHeightPx) {
        if (getWindow() == null || getWindow().getWindow() == null) return;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        int maxHeight = Math.round(screenHeight * 0.55f);
        int height = Math.min(requestedHeightPx, maxHeight);
        getWindow().getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height);
    }

    @Override
    public void onStartInputView(EditorInfo attribute, boolean restarting) {
        super.onStartInputView(attribute, restarting);
        if (keyboardView != null) {
            keyboardView.setEditorInfo(attribute);
            updateKeyboardWindowHeight(keyboardView.getPreferredHeightPx());
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        if (keyboardView != null) keyboardView.onKeyboardHidden();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    void commitJoyText(String text) {
        if (text == null || text.isEmpty()) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        boolean batch = false;
        try {
            batch = ic.beginBatchEdit();
            ic.commitText(text, 1);
        } finally {
            if (batch) ic.endBatchEdit();
        }
        boolean english = getSharedPreferences("joy_keyboard", MODE_PRIVATE)
                .getInt("language", 2) == 2;
        refreshSuggestions(english);
    }

    private String getCurrentWord() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return "";
        CharSequence before = ic.getTextBeforeCursor(80, 0);
        if (before == null || before.length() == 0) return "";
        int start = before.length();
        while (start > 0) {
            char ch = before.charAt(start - 1);
            if (Character.isLetter(ch) || ch == '\\'') start--;
            else break;
        }
        return before.subSequence(start, before.length()).toString();
    }

    void refreshSuggestions(boolean english) {
        if (keyboardView == null) return;
        if (!english) {
            requestedWord = "";
            keyboardView.setSuggestionWords(new String[0]);
            return;
        }
        String word = getCurrentWord();
        requestedWord = word;
        if (word.isEmpty()) {
            keyboardView.setSuggestionWords(new String[0]);
            return;
        }
        // Suggestions are only shown for selection; typed text is never auto-replaced.
        keyboardView.setSuggestionWords(new String[]{word});
        if (spellCheckerSession != null) {
            spellCheckerSession.getSuggestions(new TextInfo(word), 3);
        }
    }

    @Override
    public void onGetSuggestions(SuggestionsInfo[] results) {
        final String expected = requestedWord;
        final List<String> candidates = new ArrayList<>();
        if (results != null) {
            for (SuggestionsInfo info : results) {
                if (info == null) continue;
                for (int i = 0; i < info.getSuggestionsCount() && candidates.size() < 3; i++) {
                    String suggestion = info.getSuggestionAt(i);
                    if (suggestion != null && !suggestion.isEmpty() && !candidates.contains(suggestion)) {
                        candidates.add(suggestion);
                    }
                }
            }
        }
        if (candidates.isEmpty() && !expected.isEmpty()) candidates.add(expected);
        mainHandler.post(() -> {
            if (keyboardView != null && expected.equals(getCurrentWord())) {
                keyboardView.setSuggestionWords(candidates.toArray(new String[0]));
            }
        });
    }

    @Override
    public void onGetSentenceSuggestions(android.view.textservice.SentenceSuggestionsInfo[] results) {
        // Word-level candidates are used; there is no automatic replacement.
    }

    void replaceCurrentWord(String replacement) {
        if (replacement == null || replacement.isEmpty()) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        String word = getCurrentWord();
        boolean batch = false;
        try {
            batch = ic.beginBatchEdit();
            if (!word.isEmpty()) ic.deleteSurroundingText(word.length(), 0);
            ic.commitText(replacement, 1);
        } finally {
            if (batch) ic.endBatchEdit();
        }
        refreshSuggestions(true);
    }

    /** Uppercase the first English letter in a field and after sentence boundaries. */
    boolean shouldCapitalizeNextEnglishLetter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return true;
        CharSequence before = ic.getTextBeforeCursor(64, 0);
        if (before == null || before.length() == 0) return true;
        int i = before.length() - 1;
        while (i >= 0 && Character.isWhitespace(before.charAt(i))) i--;
        if (i < 0) return true;
        char previous = before.charAt(i);
        return previous == '.' || previous == '!' || previous == '?'
                || previous == '।' || previous == '\n';
    }

    void deleteJoyText() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) {
            ic.commitText("", 1);
            return;
        }
        CharSequence before = ic.getTextBeforeCursor(64, 0);
        if (before == null || before.length() == 0) {
            ic.deleteSurroundingText(1, 0);
            return;
        }
        int count = JoyKeyboardView.previousGraphemeLength(before.toString());
        if (count > 0) ic.deleteSurroundingText(count, 0);
    }

    void performJoyEnter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        EditorInfo info = getCurrentInputEditorInfo();
        if (info != null) {
            int action = info.imeOptions & EditorInfo.IME_MASK_ACTION;
            if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
                if (ic.performEditorAction(action)) return;
                sendKeyChar('\n');
                return;
            }
            int inputType = info.inputType;
            boolean multiline = (inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
            if (multiline) {
                ic.commitText("\n", 1);
                return;
            }
        }
        sendKeyChar('\n');
    }
}
