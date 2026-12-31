package com.h3mod.patcher;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The patcher's look: a dark kiosk screen with a slim top bar and big chunky tiles, drawn in code. */
final class Ui {
    static final int SCREEN = Color.rgb(15, 21, 32), BAR = Color.rgb(27, 42, 64), FRAME = Color.rgb(200, 204, 210);
    static final int TEXT = Color.rgb(226, 230, 238), DIM = Color.rgb(140, 150, 166), ACCENT = Color.rgb(246, 197, 49),
                     GOOD = Color.rgb(120, 200, 70), WARN = Color.rgb(255, 196, 80);
    // tile colours
    static final int MUSTARD = Color.rgb(212, 150, 16), KETCHUP = Color.rgb(128, 18, 34), RELISH = Color.rgb(64, 108, 58),
                     BLUE = Color.rgb(36, 76, 132), STEEL = Color.rgb(98, 104, 112), TEAL = Color.rgb(20, 96, 142);

    static Typeface heavy() { return Typeface.create("sans-serif-black", Typeface.NORMAL); }
    /** The title font: Fira Sans Compressed Heavy (patcher/fonts, SIL Open Font License), else the heaviest built-in one. */
    static Typeface title(Context c) {
        if (title == null) {
            try { title = Typeface.createFromAsset(c.getAssets(), "fonts/FiraSansCompressed-Heavy.ttf"); }
            catch (RuntimeException e) { title = heavy(); }
        }
        return title;
    }
    private static Typeface title;
    static Typeface condensed() { return Typeface.create("sans-serif-condensed", Typeface.BOLD); }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static int darker(int c, float f) {
        return Color.rgb((int) (Color.red(c) * f), (int) (Color.green(c) * f), (int) (Color.blue(c) * f));
    }
    static int lighter(int c, float f) {
        return Color.rgb(Math.min(255, (int) (Color.red(c) + (255 - Color.red(c)) * f)),
                         Math.min(255, (int) (Color.green(c) + (255 - Color.green(c)) * f)),
                         Math.min(255, (int) (Color.blue(c) + (255 - Color.blue(c)) * f)));
    }

    static GradientDrawable plate(Context c, int color, float radius) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {lighter(color, 0.08f), darker(color, 0.78f)});
        g.setCornerRadius(dp(c, radius));
        g.setStroke(dp(c, 2), darker(color, 0.6f));
        return g;
    }

    /** A big coloured tile: a heavy wordmark (e.g. PATCHR) and a line saying what it does right now. */
    static final class Tile extends LinearLayout {
        final TextView title, sub;
        Tile(Context c, String name, int color) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setPadding(dp(c, 14), dp(c, 14), dp(c, 14), dp(c, 12));
            setBackground(plate(c, color, 6));
            setClickable(true); setFocusable(true);
            title = new TextView(c);
            title.setText(name); title.setTextColor(Color.WHITE); title.setTextSize(34);
            title.setTypeface(heavy()); title.setLetterSpacing(0.04f); title.setGravity(Gravity.CENTER);
            title.setShadowLayer(dp(c, 2), 0, dp(c, 2), Color.argb(150, 0, 0, 0));
            sub = new TextView(c);
            sub.setTextColor(Color.argb(225, 255, 255, 255)); sub.setTextSize(15); sub.setGravity(Gravity.CENTER);
            sub.setTypeface(condensed());
            addView(title); addView(sub);
            setMinimumHeight(dp(c, 118));
        }
        /** The line under the wordmark. */
        void setText(CharSequence s) { sub.setText(s); }
        @Override public void setEnabled(boolean on) { super.setEnabled(on); setAlpha(on ? 1f : 0.38f); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (isEnabled()) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) { setScaleX(0.97f); setScaleY(0.97f); }
                else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) { setScaleX(1f); setScaleY(1f); }
            }
            return super.onTouchEvent(e);
        }
    }

    /** A small round icon button for the top bar, with its label underneath (Back, Exit). */
    static LinearLayout roundButton(Context c, String glyph, String label, android.view.View.OnClickListener click) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL); l.setGravity(Gravity.CENTER);
        l.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        TextView g = new TextView(c);
        g.setText(glyph); g.setTextSize(20); g.setTextColor(BAR); g.setGravity(Gravity.CENTER); g.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable circle = new GradientDrawable(); circle.setShape(GradientDrawable.OVAL); circle.setColor(Color.rgb(170, 180, 196));
        g.setBackground(circle);
        int s = dp(c, 38);
        l.addView(g, new LinearLayout.LayoutParams(s, s));
        TextView t = new TextView(c);
        t.setText(label); t.setTextSize(13); t.setTextColor(DIM); t.setTypeface(condensed()); t.setGravity(Gravity.CENTER);
        l.addView(t);
        l.setClickable(true);
        l.setOnClickListener(click);
        return l;
    }

    /** A flat button for lists and the mods page. */
    static Button flat(Context c, String text, int color) {
        Button b = new Button(c);
        b.setText(text); b.setAllCaps(false); b.setTextSize(15); b.setTextColor(Color.WHITE); b.setTypeface(condensed());
        b.setBackground(plate(c, color, 4));
        b.setPadding(dp(c, 16), dp(c, 6), dp(c, 16), dp(c, 6));
        b.setMinHeight(dp(c, 40)); b.setMinimumHeight(dp(c, 40));
        b.setStateListAnimator(null);
        return b;
    }
    static void enable(Button b, boolean on) { b.setEnabled(on); b.setAlpha(on ? 1f : 0.4f); }

    /** A rounded chip for the top bar's status (online, game state). */
    static TextView chip(Context c) {
        TextView t = new TextView(c);
        t.setTextSize(14); t.setTypeface(condensed()); t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 4));
        GradientDrawable g = new GradientDrawable(); g.setColor(Color.rgb(16, 26, 42)); g.setCornerRadius(dp(c, 6));
        t.setBackground(g);
        return t;
    }

    // ------------------------------------------------------------ dialogs
    static android.app.AlertDialog.Builder builder(android.app.Activity a, String title, CharSequence message) {
        return new android.app.AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title).setMessage(message);
    }
    /** A question with two answers; ok runs on the first. */
    static void confirm(android.app.Activity a, String title, CharSequence message, String okText, Runnable ok) {
        builder(a, title, message).setPositiveButton(okText, (d, w) -> ok.run()).setNegativeButton("Cancel", null).show();
    }
    /** Just a message. */
    static void tell(android.app.Activity a, String title, CharSequence message) {
        builder(a, title, message).setPositiveButton("OK", null).show();
    }
    /** A warning with a box to tick (e.g. "Don't warn me again"); ok gets whether it was ticked. */
    static void confirmWithBox(android.app.Activity a, String title, CharSequence message, String box, String okText,
                               java.util.function.Consumer<Boolean> ok) {
        android.widget.CheckBox cb = new android.widget.CheckBox(a);
        cb.setText(box); cb.setTextColor(TEXT);
        LinearLayout l = new LinearLayout(a); l.setPadding(dp(a, 20), dp(a, 4), dp(a, 20), 0); l.addView(cb);
        builder(a, title, message).setView(l).setPositiveButton(okText, (d, w) -> ok.accept(cb.isChecked())).setNegativeButton("Cancel", null).show();
    }
    /** A line of text to type. */
    static void prompt(android.app.Activity a, String title, CharSequence message, String hint, String start, String okText,
                       java.util.function.Consumer<String> ok) {
        android.widget.EditText e = new android.widget.EditText(a);
        e.setHint(hint); e.setSingleLine(true); e.setText(start); e.setTextColor(TEXT); e.setHintTextColor(DIM);
        LinearLayout l = new LinearLayout(a); l.setPadding(dp(a, 20), dp(a, 4), dp(a, 20), 0);
        l.addView(e, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        builder(a, title, message).setView(l).setPositiveButton(okText, (d, w) -> ok.accept(e.getText().toString().trim())).setNegativeButton("Cancel", null).show();
    }
    /** Pick one of several. */
    static void pick(android.app.Activity a, String title, String[] items, java.util.function.IntConsumer ok) {
        new android.app.AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title)
                .setItems(items, (d, w) -> ok.accept(w)).setNegativeButton("Cancel", null).show();
    }

    /** A dark text field for the mods page. */
    static android.widget.EditText field(Context c, String hint) {
        android.widget.EditText e = new android.widget.EditText(c);
        e.setHint(hint); e.setSingleLine(true); e.setTextSize(16); e.setTextColor(TEXT); e.setHintTextColor(DIM);
        GradientDrawable g = new GradientDrawable(); g.setColor(Color.rgb(16, 26, 42)); g.setCornerRadius(dp(c, 4)); g.setStroke(dp(c, 1), Color.rgb(44, 58, 80));
        e.setBackground(g); e.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        return e;
    }

    /** Runs a callback with the new text whenever a field changes (a named class: d8 refuses this javac's anonymous ones). */
    static final class Changed implements android.text.TextWatcher {
        final java.util.function.Consumer<String> f;
        Changed(java.util.function.Consumer<String> f) { this.f = f; }
        public void beforeTextChanged(CharSequence s, int st, int c, int af) { }
        public void onTextChanged(CharSequence s, int st, int b, int c) { }
        public void afterTextChanged(android.text.Editable e) { f.accept(e.toString()); }
    }
}
