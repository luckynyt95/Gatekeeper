package com.ronnie.gatekeeper;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared UI helpers + per-app themes. */
final class Ui {

    // Dashboard palette — vibrant on deep indigo.
    static final int BG        = Color.parseColor("#12101F");
    static final int CARD      = Color.parseColor("#1E1B33");
    static final int CARD_LINE = Color.parseColor("#322C55");
    static final int TEXT      = Color.parseColor("#FFFFFF");
    static final int MUTED     = Color.parseColor("#B9B3D9");
    static final int VIOLET    = Color.parseColor("#7C3AED");
    static final int PINK      = Color.parseColor("#EC4899");
    static final int AMBER     = Color.parseColor("#F59E0B");
    static final int CYAN      = Color.parseColor("#06B6D4");
    static final int GREEN     = Color.parseColor("#22C55E");
    static final int RED       = Color.parseColor("#F43F5E");

    private Ui() {}

    /**
     * Per-app majestic theme. Instagram: signature purple -> pink -> orange.
     * YouTube: black / red / white with play-button motifs.
     */
    static final class Theme {
        final int[] gradient;      // flowing background stops
        final int[] accents;       // per-intention accent colors
        final int primary;         // main action color
        final int secondary;
        final boolean playMotifs;  // draw play triangles instead of rings

        Theme(int[] gradient, int[] accents, int primary, int secondary,
              boolean playMotifs) {
            this.gradient = gradient;
            this.accents = accents;
            this.primary = primary;
            this.secondary = secondary;
            this.playMotifs = playMotifs;
        }
    }

    static Theme themeFor(int app) {
        if (app == Prefs.APP_YOUTUBE) {
            return new Theme(
                    new int[]{Color.parseColor("#0A0A0A"),
                            Color.parseColor("#2B0505"),
                            Color.parseColor("#7F1D1D"),
                            Color.parseColor("#DC2626")},
                    new int[]{Color.parseColor("#FF3B30"),
                            Color.parseColor("#F5F5F5"),
                            Color.parseColor("#F59E0B")},
                    Color.parseColor("#FF0000"),
                    Color.parseColor("#991B1B"),
                    true);
        }
        // Instagram signature gradient.
        return new Theme(
                new int[]{Color.parseColor("#405DE6"),
                        Color.parseColor("#833AB4"),
                        Color.parseColor("#C13584"),
                        Color.parseColor("#E1306C"),
                        Color.parseColor("#F77737"),
                        Color.parseColor("#FCAF45")},
                new int[]{Color.parseColor("#06B6D4"),
                        Color.parseColor("#EC4899"),
                        Color.parseColor("#F59E0B")},
                Color.parseColor("#E1306C"),
                Color.parseColor("#F77737"),
                false);
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable rounded(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static GradientDrawable roundedStroke(int color, int strokeColor, float radiusDp, Context c) {
        GradientDrawable d = rounded(color, radiusDp, c);
        d.setStroke(dp(c, 1.5f), strokeColor);
        return d;
    }

    static GradientDrawable gradient(int[] colors, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, colors);
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }


    /** The Gatekeeper mark — same logo as launcher icon and ad video. */
    static ImageView logoView(Context c, float sizeDp) {
        ImageView v = new ImageView(c);
        v.setImageResource(R.drawable.gatekeeper_logo);
        v.setContentDescription("Gatekeeper logo");
        int px = dp(c, sizeDp);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(px, px);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        v.setLayoutParams(p);
        return v;
    }

    static TextView text(Context c, String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    static LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p,
                                             int l, int t, int r, int b) {
        p.setMargins(l, t, r, b);
        return p;
    }

    static void center(TextView t) {
        t.setGravity(Gravity.CENTER);
    }

    /**
     * Springy press: squashes under the finger, springs back with overshoot.
     * Wraps the existing click listener — call after setOnClickListener,
     * or pass the click action here directly.
     */
    static void springy(final View v, final View.OnClickListener click) {
        v.setClickable(true);
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.94f).scaleY(0.94f)
                            .setDuration(90).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    ObjectAnimator sx = ObjectAnimator.ofFloat(view, "scaleX", 1f);
                    sx.setDuration(320);
                    sx.setInterpolator(new OvershootInterpolator(2.4f));
                    sx.start();
                    ObjectAnimator sy = ObjectAnimator.ofFloat(view, "scaleY", 1f);
                    sy.setDuration(320);
                    sy.setInterpolator(new OvershootInterpolator(2.4f));
                    sy.start();
                    break;
            }
            return false; // let click handling proceed
        });
        if (click != null) v.setOnClickListener(click);
    }
}
