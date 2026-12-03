package com.albumtostory.android;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class StoryUi {
    static final int PAPER=0xfff5f6f5, INK=0xff172026, FADE=0xff52636b, ACCENT=0xff245f7a,
        WHITE=0xffffffff, SURFACE=0xffedf0f1, SEA_MIST=0xffe5eff2, BORDER=0xffdce3e5;
    static int dp(Context c, int size) { return Math.round(size * c.getResources().getDisplayMetrics().density); }
    static GradientDrawable background(Context c, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(c, radius));
        return shape;
    }
    static GradientDrawable outlined(Context c, int color, int border, int radius) {
        GradientDrawable shape = background(c, color, radius);
        shape.setStroke(dp(c, 1), border);
        return shape;
    }
    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    static TextView text(Context c, String copy, int size, int color, boolean bold) {
        TextView text = new TextView(c);
        text.setText(copy);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.setPadding(0, dp(c, 3), 0, dp(c, 4));
        return text;
    }
    static Button button(Context c, String value, boolean main, Runnable click) {
        Button button = new Button(c);
        button.setAllCaps(false);
        button.setText(value);
        button.setTextSize(15);
        button.setTextColor(main ? WHITE : INK);
        button.setBackground(main ? background(c, INK, 9) : outlined(c, WHITE, BORDER, 9));
        button.setMinHeight(dp(c, 46));
        button.setPadding(dp(c, 15), dp(c, 8), dp(c, 15), dp(c, 8));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(c, 9);
        params.topMargin = dp(c, 4);
        button.setLayoutParams(params);
        button.setOnClickListener(v -> click.run());
        return button;
    }
    static TextView pill(Context c, String value, int fill) {
        TextView badge = text(c, value, 12, INK, true);
        badge.setBackground(background(c, fill, 30));
        badge.setPadding(dp(c,10), dp(c,4), dp(c,10), dp(c,4));
        badge.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        return badge;
    }
    static void insets(Context c, View parent, View content) {
        int outer = dp(c, 19);
        content.setPadding(outer, outer, outer, outer);
        parent.setOnApplyWindowInsetsListener((view, value) -> {
            content.setPadding(outer + value.getSystemWindowInsetLeft(), outer + value.getSystemWindowInsetTop(),
                outer + value.getSystemWindowInsetRight(), outer + value.getSystemWindowInsetBottom());
            return value;
        });
    }
}
