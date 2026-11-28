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
        // Give the custom keyboard enough vertical room for full-size keycaps.
        float density = getResources().getDisplayMetrics().density;
        float screenDp = getResources().getDisplayMetrics().heightPixels / density;
        int desiredHeight = Math.round(Math.min(screenDp * 0.40f, 360f) * density);
        if (getWindow() != null && getWindow().getWindow() != null) {
            getWindow().getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, desiredHeight);
        }
        return keyboardView;
    }

    @Override
    public void onStartInputView(EditorInfo attribute, boolean restarting) {
        super.onStartInputView(attribute, restarting);
        if (keyboardView != null) keyboardView.setEditorInfo(attribute);
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        if (keyboardView != null) keyboardView.onKeyboardHidden();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        // Keep the target application's text field visible above the keyboard.
        return false;
    }

    void commitJoyText(String text) {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.commitText(text, 1);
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
        // Some secure/custom editors intentionally refuse cursor-text inspection.
        // Keep deletion functional there, with Android's single UTF-16-unit fallback.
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
        // InputMethodService handles Enter correctly for editor-specific actions and fields.
        sendKeyChar('\n');
    }
}
