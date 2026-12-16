package com.ronnie.gatekeeper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

/**
 * The shareable weekly report card: a 1080x1350 canvas bitmap
 * drawn from tracked data only — sessions by intention,
 * no-scrolling streak, weekly scrolling total, blocks served.
 * No invented stats; an empty week says so plainly.
 */
final class ReportCard {

    private ReportCard() {}

    static Bitmap render(Context c, Prefs prefs, long nowMs) {
        Prefs.ReportData r = prefs.reportData(nowMs);
        int w = 1080, h = 1350;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Deep-indigo background with a warm gradient header band.
        p.setColor(Ui.BG);
        cv.drawRect(0, 0, w, h, p);
        p.setShader(new LinearGradient(0, 0, w, 340,
                new int[]{Color.parseColor("#833AB4"),
                        Color.parseColor("#E1306C"),
                        Color.parseColor("#F77737"),
                        Color.parseColor("#DC2626")},
                null, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, 340, p);
        p.setShader(null);

        // Logo + title + week range.
        Bitmap logo = BitmapFactory.decodeResource(c.getResources(),
                R.drawable.gatekeeper_logo);
        if (logo != null) {
            cv.drawBitmap(logo, null,
                    new RectF(w / 2f - 85, 36, w / 2f + 85, 206), p);
        }
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(64);
        cv.drawText("My Gatekeeper week", w / 2f, 272, p);
        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(36);
        p.setColor(Color.parseColor("#F5F0FF"));
        cv.drawText(weekRange(r.weekStartMs), w / 2f, 318, p);

        float y = 420;
        if (r.empty) {
            p.setColor(Ui.TEXT);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(44);
            cv.drawText("No sessions yet this week.", w / 2f, y + 120, p);
            p.setTypeface(Typeface.DEFAULT);
            p.setTextSize(36);
            p.setColor(Ui.MUTED);
            cv.drawText("Your first gate starts the story.",
                    w / 2f, y + 185, p);
        } else {
            for (int app = 0; app < Prefs.APP_COUNT; app++) {
                y = appSection(cv, p, r, app, y);
                y += 36;
            }
            p.setColor(Ui.TEXT);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(36);
            p.setTextAlign(Paint.Align.CENTER);
            cv.drawText("Scrolling this week, both apps: "
                    + Prefs.scrollMinutesLabel(r.combinedScrollMs),
                    w / 2f, y + 34, p);
        }

        // Footer.
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(Ui.MUTED);
        p.setTextSize(32);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        cv.drawText("What are you here for?", w / 2f, h - 86, p);
        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(28);
        cv.drawText("Gatekeeper · free · works without internet",
                w / 2f, h - 40, p);
        return bmp;
    }

    private static float appSection(Canvas cv, Paint p,
                                    Prefs.ReportData r, int app, float y) {
        int w = 1080;
        Ui.Theme theme = Ui.themeFor(app);
        // Card.
        p.setColor(Ui.CARD);
        cv.drawRoundRect(new RectF(56, y, w - 56, y + 330), 36, 36, p);
        p.setColor(theme.primary);
        cv.drawRoundRect(new RectF(56, y, 72, y + 330), 8, 8, p);

        p.setTextAlign(Paint.Align.LEFT);
        p.setColor(Ui.TEXT);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(46);
        cv.drawText(Prefs.APP_NAMES[app], 108, y + 64, p);
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTextSize(33);
        p.setColor(Ui.AMBER);
        cv.drawText(Prefs.noScrollStreakLabel(r.noScrollStreak[app]),
                w - 96, y + 64, p);

        // Sessions by intention.
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Typeface.DEFAULT);
        p.setTextSize(37);
        p.setColor(Ui.TEXT);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            if (i > 0) sb.append("   ·   ");
            sb.append(Prefs.INTENT_SHORT[app][i]).append(' ')
                    .append(r.intentionCounts[app][i]);
        }
        cv.drawText(sb.toString(), 108, y + 138, p);
        p.setColor(Ui.MUTED);
        p.setTextSize(32);
        cv.drawText("sessions by intention", 108, y + 182, p);

        // Scrolling vs limit + blocks.
        p.setColor(Ui.TEXT);
        p.setTextSize(37);
        String scrollLine = "Scrolling this week: "
                + Prefs.scrollMinutesLabel(r.scrollMs[app])
                + (r.capMin[app] == 0
                        ? " · " + Prefs.SHORT_FORM_NAME[app] + " off"
                        : " · limit " + r.capMin[app] + "/day");
        cv.drawText(scrollLine, 108, y + 246, p);
        p.setColor(Ui.MUTED);
        p.setTextSize(32);
        cv.drawText(r.blocks[app] + " " + Prefs.APP_BLOCK_MIN
                        + "-min blocks served · total "
                + Prefs.formatMs(r.totalMs[app]), 108, y + 292, p);
        return y + 330;
    }

    static String weekRange(long weekStartMs) {
        SimpleDateFormat fmt = new SimpleDateFormat("d MMM", Locale.US);
        Calendar start = Calendar.getInstance();
        start.setTimeInMillis(weekStartMs);
        Calendar end = (Calendar) start.clone();
        end.add(Calendar.DAY_OF_YEAR, 6);
        return fmt.format(start.getTime()) + " – "
                + fmt.format(end.getTime());
    }
}
