package com.joykeyboard.ime;

import android.inputmethodservice.InputMethodService;
import android.view.View;
import android.view.ViewGroup;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/** Android system IME service. The keyboard sends text through InputConnection. */
public class JoyImeService extends InputMethodService {
    private JoyKeyboardView keyboardView;

    @Override
    public View onCreateInputView() {
        keyboardView = new JoyKeyboardView(this);
        updateKeyboardWindowHeight(keyboardView.getPreferredHeightPx());
        return keyboardView;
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
    }

    /** Uppercase the first English letter in a field and after sentence boundaries. */
    boolean shouldCapitalizeNextEnglishLetter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return false;
        CharSequence before = ic.getTextBeforeCursor(64, 0);
        if (before == null || before.length() == 0) return true;
        int i = before.length() - 1;
        while (i >= 0 && Character.isWhitespace(before.charAt(i))) i--;
        if (i < 0) return true;
        char previous = before.charAt(i);
        return previous == '.' || previous == '!' || previous == '?'
                || previous == '।' || previous == '\\n';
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
