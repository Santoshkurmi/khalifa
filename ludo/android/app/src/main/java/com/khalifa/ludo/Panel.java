package com.khalifa.ludo;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.Consumer;

/** A scrollable native panel shared by the lobby, player picker, menu and recovery screens. */
final class Panel extends Dialog {
    static final int LIGHT = 0xfff7f6ff, MUTED = 0xffc1c3e0, GOLD = 0xffffd566;
    static final int[] COLORS = {0xffff788b, 0xff6ee6ae, 0xffffd566, 0xff90bdff};
    private final Activity activity;
    private final LinearLayout body;
    private final float scale;

    Panel(Activity activity, String title) {
        super(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
        this.activity = activity;
        scale = activity.getResources().getDisplayMetrics().density;
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(.45f);
        ScrollView scroll = new ScrollView(activity);
        scroll.setBackground(shape(0xfa171932, 0x558c96ca, 28));
        scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(18), dp(18), dp(20));
        scroll.addView(body);
        setContentView(scroll);
        text(title, 24, LIGHT, true);
    }

    @Override public void show() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        super.show();
        int width = Math.min(dp(442), activity.getResources().getDisplayMetrics().widthPixels - dp(22));
        getWindow().setLayout(width, -2);
    }

    int dp(float size) { return Math.round(size * scale); }

    private GradientDrawable shape(int fill, int edge, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(radius));
        g.setColor(fill);
        g.setStroke(dp(1), edge);
        return g;
    }

    void add(View v, int height) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, height < 0 ? -2 : dp(height));
        lp.topMargin = dp(8);
        body.addView(v, lp);
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView v = new TextView(activity);
        v.setText(text);
        v.setTextColor(color);
        v.setTextSize(size);
        v.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    TextView text(String text, int size, int color, boolean bold) {
        TextView v = label(text, size, color, bold);
        add(v, -1);
        return v;
    }

    TextView note(String text) { return text(text, 15, MUTED, false); }

    EditText input(String hint, String value, int limit) {
        EditText field = new EditText(activity);
        field.setSingleLine();
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        field.setTextColor(LIGHT);
        field.setHintTextColor(MUTED);
        field.setPadding(dp(14),0,dp(14),0);
        field.setBackground(shape(0xff101129, 0xff51527c, 14));
        field.setHint(hint);
        field.setText(value);
        field.setSelection(field.length());
        add(field, 54);
        return field;
    }

    private Button makeButton(String text, boolean primary, Runnable click) {
        Button b = new Button(activity);
        b.setAllCaps(false);
        b.setLetterSpacing(0);
        b.setText(text);
        b.setTextSize(primary ? 17 : 15);
        b.setTextColor(primary ? 0xff251c39 : LIGHT);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackgroundResource(primary ? R.drawable.action : R.drawable.tool);
        b.setPadding(dp(8),dp(7),dp(8),dp(primary ? 11 : 7));
        b.setMinHeight(dp(primary ? 56 : 48));
        b.setOnClickListener(v -> click.run());
        return b;
    }

    Button button(String text, boolean primary, Runnable click) {
        Button b = makeButton(text,primary,click);
        add(b,-1);
        return b;
    }

    void pair(String left, Runnable a, String right, Runnable b) {
        LinearLayout row = new LinearLayout(activity);
        row.addView(makeButton(left,false,a),new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,-2,1);
        lp.setMarginStart(dp(7));
        row.addView(makeButton(right,false,b),lp);
        add(row,-1);
    }

    /** The whole coloured row is tappable, with a separate optional bot button. */
    void seat(int index, String face, String title, String detail, Runnable click, Runnable bot) {
        int c = COLORS[index];
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(shape(0x19000000 | c & 0xffffff, 0x80000000 | c & 0xffffff, 17));
        row.setPadding(dp(12),dp(8),dp(9),dp(8));
        row.addView(label(face, 25, LIGHT, false),dp(43),dp(42));
        LinearLayout lines = new LinearLayout(activity);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.addView(label(title,17,c,true));
        lines.addView(label(detail,13,MUTED,false));
        row.addView(lines, new LinearLayout.LayoutParams(0,-2,1));
        if (bot != null) row.addView(makeButton("+ Bot", false, bot),dp(72),dp(48));
        else if (click != null) row.addView(label("›",24,c,true),dp(16),dp(36));
        if (click != null) {
            row.setOnClickListener(v -> click.run());
            row.setForeground(activity.getDrawable(android.R.drawable.list_selector_background));
        }
        add(row,-1);
    }

    void choices(String[] items, int columns, int selected, Consumer<Integer> click) {
        TextView[] choices = new TextView[items.length];
        LinearLayout row = null;
        for (int i = 0; i < items.length; i++) {
            int slot = i;
            if (i % columns == 0) {
                row = new LinearLayout(activity);
                add(row,48);
            }
            TextView b = choices[i] = label(items[i], 24, LIGHT, true);
            b.setGravity(Gravity.CENTER);
            if (selected == i) b.setBackground(shape(0x38ffcc60, GOLD, 14));
            b.setOnClickListener(v -> {
                for (TextView t : choices) t.setBackground(null);
                v.setBackground(shape(0x38ffcc60, GOLD, 14));
                click.accept(slot);
            });
            row.addView(b,new LinearLayout.LayoutParams(0,-1,1));
        }
    }
}
