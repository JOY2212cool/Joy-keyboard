package com.joykeyboard.ime;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small setup screen for enabling and selecting JOY Keyboard as an Android IME. */
public class MainActivity extends Activity {
    private final int bg = Color.rgb(16, 17, 22);
    private final int panel = Color.rgb(41, 43, 54);
    private final int accent = Color.rgb(85, 80, 165);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(28), dp(22), dp(24));
        root.setBackgroundColor(bg);

        TextView title = new TextView(this);
        title.setText("JOY KEYBOARD");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Bangla  ·  Japanese  ·  English");
        sub.setTextColor(0xFFC5C4FF);
        sub.setTextSize(14);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = dp(8);
        subLp.bottomMargin = dp(26);
        root.addView(sub, subLp);

        TextView info = new TextView(this);
        info.setText("Set up JOY Keyboard\n\n1. Enable JOY Keyboard in Android's keyboard settings.\n2. Select JOY Keyboard as your current keyboard.\n3. Open any app with a text field and start typing.\n\nThe keyboard includes Bangla, Japanese, English, and a Unicode Emoji 18.0 picker with a Recently Used section.");
        info.setTextColor(0xFFE8E8EF);
        info.setTextSize(16);
        info.setLineSpacing(dp(5), 1f);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(-1, -2);
        infoLp.bottomMargin = dp(24);
        root.addView(info, infoLp);

        Button enable = makeButton("1. Enable JOY Keyboard", accent);
        enable.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
            } catch (Exception ignored) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
        root.addView(enable, buttonLp());

        Button select = makeButton("2. Select JOY Keyboard", panel);
        select.setOnClickListener(v -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showInputMethodPicker();
        });
        root.addView(select, buttonLp());

        TextView note = new TextView(this);
        note.setText("Note: Android may show a system warning when enabling a third-party keyboard. Review it and enable only if you trust the app.");
        note.setTextColor(0xFF9294A3);
        note.setTextSize(12);
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(-1, -2);
        noteLp.topMargin = dp(20);
        root.addView(note, noteLp);

        setContentView(root);
    }

    private Button makeButton(String text, int color) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        return b;
    }

    private LinearLayout.LayoutParams buttonLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(54));
        lp.bottomMargin = dp(12);
        return lp;
    }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
