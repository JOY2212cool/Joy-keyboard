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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    private volatile int suggestionSequence;
    private final List<String> englishFrequencyWords = new ArrayList<>();

    // Mozc is native and must be accessed serially. Initialization is queued first, so early
    // keystrokes wait behind it rather than falling back to literal Romaji.
    private final ExecutorService japaneseExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "JOY-Mozc");
        thread.setDaemon(true);
        return thread;
    });
    private JapaneseConversionEngine japaneseEngine;
    private volatile boolean japaneseEngineReady;
    private volatile boolean japaneseInputMode = true;
    private volatile boolean japaneseHasComposition;
    private volatile String japanesePreedit = "";

    @Override
    public void onCreate() {
        super.onCreate();
        loadEnglishFrequencyWords();
        TextServicesManager manager = (TextServicesManager) getSystemService(TEXT_SERVICES_MANAGER_SERVICE);
        if (manager != null) {
            spellCheckerSession = manager.newSpellCheckerSession(null, Locale.ENGLISH, this, false);
        }
        japaneseExecutor.execute(() -> {
            JapaneseConversionEngine engine = new JapaneseConversionEngine(getApplicationContext());
            boolean ready = engine.initialize();
            japaneseEngine = engine;
            japaneseEngineReady = ready;
            mainHandler.post(() -> {
                if (keyboardView != null) keyboardView.setJapaneseEngineReady(ready);
            });
        });
    }

    private void loadEnglishFrequencyWords() {
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(getResources().openRawResource(R.raw.english_frequency),
                        java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                String word = line.substring(0, tab).trim().toLowerCase(Locale.ROOT);
                if (!word.isEmpty()) englishFrequencyWords.add(word);
            }
        } catch (Exception ignored) {
            // SpellCheckerSession remains available if the bundled completion list cannot be read.
        }
    }

    @Override
    public View onCreateInputView() {
        keyboardView = new JoyKeyboardView(this);
        keyboardView.setJapaneseEngineReady(japaneseEngineReady);
        keyboardView.setJapaneseInputMode(japaneseInputMode);
        updateKeyboardWindowHeight(keyboardView.getPreferredHeightPx());
        return keyboardView;
    }

    @Override
    public void onDestroy() {
        if (spellCheckerSession != null) {
            spellCheckerSession.close();
            spellCheckerSession = null;
        }
        japaneseExecutor.execute(() -> {
            if (japaneseEngine != null) japaneseEngine.close();
        });
        japaneseExecutor.shutdown();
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
        finishJapaneseComposition();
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

    boolean isJapaneseInputMode() { return japaneseInputMode; }
    boolean isJapaneseEngineReady() { return japaneseEngineReady; }
    boolean hasJapaneseComposition() { return japaneseHasComposition; }

    void setJapaneseInputMode(boolean enabled) {
        if (japaneseInputMode == enabled) return;
        if (!enabled) finishJapaneseComposition();
        japaneseInputMode = enabled;
        if (keyboardView != null) keyboardView.setJapaneseInputMode(enabled);
    }

    void toggleJapaneseInputMode() {
        setJapaneseInputMode(!japaneseInputMode);
    }

    private void applyJapaneseState(JapaneseConversionEngine.State state) {
        if (state == null) return;
        mainHandler.post(() -> {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) {
                boolean batch = false;
                try {
                    batch = ic.beginBatchEdit();
                    if (!state.committedText.isEmpty()) {
                        ic.commitText(state.committedText, 1);
                    }
                    // Keep Mozc's live kana/kanji composition visible in the host text field.
                    if (!state.preedit.isEmpty()) {
                        ic.setComposingText(state.preedit, 1);
                    } else if (state.committedText.isEmpty()) {
                        ic.finishComposingText();
                    }
                } finally {
                    if (batch) ic.endBatchEdit();
                }
            }
            japaneseHasComposition = state.hasComposition();
            japanesePreedit = state.preedit;
            if (keyboardView != null) {
                List<String> words = new ArrayList<>();
                List<Integer> ids = new ArrayList<>();
                if (japaneseInputMode) {
                    for (JapaneseConversionEngine.Candidate candidate : state.candidates) {
                        if (words.size() == 3) break;
                        words.add(candidate.text);
                        ids.add(candidate.id);
                    }
                    if (words.isEmpty() && !state.preedit.isEmpty()) {
                        words.add(state.preedit);
                        ids.add(Integer.MIN_VALUE); // submit the visible reading unchanged
                    }
                }
                String[] labels = words.toArray(new String[0]);
                int[] candidateIds = new int[ids.size()];
                for (int i = 0; i < ids.size(); i++) candidateIds[i] = ids.get(i);
                keyboardView.setJapaneseCandidates(labels, candidateIds);
            }
        });
    }

    private void commitJapaneseTextDirect(String text) {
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
    }

    void sendJapaneseRomaji(String romaji) {
        if (!japaneseInputMode || romaji == null || romaji.isEmpty()) return;
        japaneseHasComposition = true;
        japaneseExecutor.execute(() -> {
            if (japaneseEngine == null || !japaneseEngineReady) {
                mainHandler.post(() -> {
                    japaneseHasComposition = false;
                    if (keyboardView != null) keyboardView.setJapaneseEngineReady(false);
                    // Do not swallow user input if the native engine is unavailable.
                    commitJapaneseTextDirect(romaji);
                });
                return;
            }
            applyJapaneseState(japaneseEngine.sendRomaji(romaji.toLowerCase(Locale.ROOT)));
        });
    }

    void sendJapaneseSpace() {
        if (!japaneseInputMode || !japaneseHasComposition) {
            commitJapaneseTextDirect(" ");
            return;
        }
        japaneseExecutor.execute(() -> {
            if (japaneseEngine != null && japaneseEngineReady) {
                JapaneseConversionEngine.State state = japaneseEngine.sendSpecial(
                        org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.KeyEvent.SpecialKey.SPACE);
                if (state == null || (!state.consumed && !state.hasComposition()
                        && state.committedText.isEmpty())) {
                    mainHandler.post(() -> commitJapaneseTextDirect(" "));
                } else {
                    applyJapaneseState(state);
                }
            } else {
                mainHandler.post(() -> commitJapaneseTextDirect(" "));
            }
        });
    }

    void sendJapaneseBackspace() {
        if (!japaneseInputMode || !japaneseHasComposition) {
            deleteJoyTextDirect();
            return;
        }
        japaneseExecutor.execute(() -> {
            if (japaneseEngine != null && japaneseEngineReady) {
                applyJapaneseState(japaneseEngine.sendSpecial(
                        org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.KeyEvent.SpecialKey.BACKSPACE));
            } else {
                mainHandler.post(this::deleteJoyTextDirect);
            }
        });
    }

    void selectJapaneseCandidate(int candidateId) {
        if (!japaneseInputMode || !japaneseHasComposition) return;
        japaneseExecutor.execute(() -> {
            if (japaneseEngine == null || !japaneseEngineReady) return;
            JapaneseConversionEngine.State state = candidateId == Integer.MIN_VALUE
                    ? japaneseEngine.submit() : japaneseEngine.selectCandidate(candidateId);
            applyJapaneseState(state);
        });
    }

    void submitJapaneseComposition() {
        if (!japaneseInputMode || !japaneseHasComposition) return;
        japaneseExecutor.execute(() -> {
            if (japaneseEngine != null && japaneseEngineReady) {
                applyJapaneseState(japaneseEngine.submit());
            }
        });
    }

    void finishJapaneseComposition() {
        if (!japaneseHasComposition) return;
        japaneseExecutor.execute(() -> {
            if (japaneseEngine != null && japaneseEngineReady) {
                applyJapaneseState(japaneseEngine.submit());
            }
        });
    }

    void sendJapanesePunctuation(String punctuation) {
        if (!japaneseInputMode || !japaneseHasComposition) {
            commitJapaneseTextDirect(punctuation);
            return;
        }
        japaneseExecutor.execute(() -> {
            JapaneseConversionEngine.State state = japaneseEngine != null && japaneseEngineReady
                    ? japaneseEngine.submit() : null;
            mainHandler.post(() -> {
                if (state != null) {
                    if (!state.committedText.isEmpty()) commitJapaneseTextDirect(state.committedText);
                    japaneseHasComposition = false;
                    japanesePreedit = "";
                    if (keyboardView != null) keyboardView.setJapaneseCandidates(new String[0], new int[0]);
                }
                commitJapaneseTextDirect(punctuation);
            });
        });
    }

    private void deleteJoyTextDirect() {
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

    private String getCurrentWord() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return "";
        CharSequence before = ic.getTextBeforeCursor(80, 0);
        if (before == null || before.length() == 0) return "";
        int start = before.length();
        while (start > 0) {
            char ch = before.charAt(start - 1);
            if (Character.isLetter(ch) || ch == 39) start--;
            else break;
        }
        return before.subSequence(start, before.length()).toString();
    }

    private String preserveSuggestionCase(String typedWord, String candidate) {
        if (typedWord != null && !typedWord.isEmpty()
                && Character.isUpperCase(typedWord.charAt(0)) && !candidate.isEmpty()) {
            return candidate.substring(0, 1).toUpperCase(Locale.ROOT) + candidate.substring(1);
        }
        return candidate;
    }

    private List<String> getPrefixSuggestions(String typedWord) {
        List<String> result = new ArrayList<>();
        if (typedWord == null || typedWord.isEmpty()) return result;
        String prefix = typedWord.toLowerCase(Locale.ROOT);
        for (String candidate : englishFrequencyWords) {
            if (candidate.startsWith(prefix)) {
                String display = preserveSuggestionCase(typedWord, candidate);
                if (!result.contains(display)) result.add(display);
                if (result.size() == 3) break;
            }
        }
        return result;
    }

    private List<String> mergeSuggestions(String typedWord, List<String> spellCheckerCandidates) {
        List<String> merged = new ArrayList<>();
        for (String candidate : spellCheckerCandidates) {
            String display = preserveSuggestionCase(typedWord, candidate);
            if (!display.isEmpty() && !merged.contains(display)) merged.add(display);
            if (merged.size() == 3) return merged;
        }
        for (String candidate : getPrefixSuggestions(typedWord)) {
            if (!merged.contains(candidate)) merged.add(candidate);
            if (merged.size() == 3) break;
        }
        if (merged.isEmpty() && typedWord != null && !typedWord.isEmpty()) merged.add(typedWord);
        return merged;
    }

    void refreshSuggestions(boolean english) {
        if (keyboardView == null) return;
        if (!english) {
            requestedWord = "";
            suggestionSequence++;
            keyboardView.setSuggestionWords(new String[0]);
            return;
        }
        String word = getCurrentWord();
        requestedWord = word;
        int sequence = ++suggestionSequence;
        if (word.isEmpty()) {
            keyboardView.setSuggestionWords(new String[0]);
            return;
        }
        // Candidates are displayed only; no automatic replacement takes place.
        List<String> candidates = mergeSuggestions(word, new ArrayList<>());
        keyboardView.setSuggestionWords(candidates.toArray(new String[0]));
        if (spellCheckerSession != null) {
            spellCheckerSession.getSuggestions(new TextInfo(word, 0, sequence), 3);
        }
    }

    @Override
    public void onGetSuggestions(SuggestionsInfo[] results) {
        final String expected = requestedWord;
        final int expectedSequence = suggestionSequence;
        final List<String> spellCandidates = new ArrayList<>();
        if (results != null) {
            for (SuggestionsInfo info : results) {
                if (info == null || info.getSequence() != expectedSequence) continue;
                for (int i = 0; i < info.getSuggestionsCount() && spellCandidates.size() < 3; i++) {
                    String suggestion = info.getSuggestionAt(i);
                    if (suggestion != null && !suggestion.isEmpty() && !spellCandidates.contains(suggestion)) {
                        spellCandidates.add(suggestion);
                    }
                }
            }
        }
        final List<String> candidates = mergeSuggestions(expected, spellCandidates);
        mainHandler.post(() -> {
            if (keyboardView != null && expectedSequence == suggestionSequence
                    && expected.equals(getCurrentWord())) {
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
        if (japaneseInputMode && japaneseHasComposition) {
            sendJapaneseBackspace();
            return;
        }
        deleteJoyTextDirect();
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
