package com.ronnie.gatekeeper;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Tracker dashboard + first-run setup wizard + privacy page.
 * Dashboard: where your Instagram/YouTube time goes (today +
 * weekly comparison, both apps equally), no-scrolling
 * streak + weekly scrolling totals, shareable
 * weekly report card, service status with a loud OFF warning,
 * block status and setup. No in-app disable/pause switch — by
 * design. Simple, one glance. Fully offline, no internet permission.
 */
public class MainActivity extends Activity {

    private static final int SCREEN_DASH = 0;
    private static final int SCREEN_WIZARD = 1;
    private static final int SCREEN_PRIVACY = 2;

    private Prefs prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int screen = SCREEN_DASH;
    private int wizardStep = 0;

    private LinearLayout statusCard;
    private TextView statusText;
    private TextView statusGuidance;
    private TextView wizardStatus;
    private TextView wizardSettingsStatus;
    private TextView wizardNotifButton;
    private TextView wizardBatteryButton;
    private final TextView[] appStatus = new TextView[Prefs.APP_COUNT];
    private final TextView[] todayTime = new TextView[Prefs.APP_COUNT];
    private final TextView[] scrollWeekLine = new TextView[Prefs.APP_COUNT];
    private final TextView[] weekTotal = new TextView[Prefs.APP_COUNT];
    private final TextView[] weekDelta = new TextView[Prefs.APP_COUNT];
    private final TextView[] weekSplit = new TextView[Prefs.APP_COUNT];
    private final TextView[] weekMeta = new TextView[Prefs.APP_COUNT];
    private final WeekBarsView[] weekBars = new WeekBarsView[Prefs.APP_COUNT];
    private TextView weekScrollCombined;
    private TextView diagStatus;
    private TextView diagToggle;
    private final TextView[][] capChips =
            new TextView[Prefs.APP_COUNT][Prefs.SCROLL_CAP_OPTIONS_MIN.length];

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        if (prefs.wizardDone()) showDashboard();
        else showWizard(0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        handler.removeCallbacks(refresher);
        handler.postDelayed(refresher, 1000);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (screen == SCREEN_WIZARD && wizardStep > 0) {
            showWizard(wizardStep - 1);
        } else if (screen != SCREEN_DASH) {
            showDashboard();
        } else {
            super.onBackPressed();
        }
    }

    private void showDashboard() {
        screen = SCREEN_DASH;
        wizardStatus = null;
        wizardSettingsStatus = null;
        wizardNotifButton = null;
        wizardBatteryButton = null;
        diagStatus = null;
        diagToggle = null;
        setContentView(buildUi());
        refresh();
    }

    private void showWizard(int step) {
        screen = SCREEN_WIZARD;
        wizardStep = step;
        setContentView(wizardView(step));
        refresh();
    }

    private void showPrivacy() {
        screen = SCREEN_PRIVACY;
        wizardStatus = null;
        wizardSettingsStatus = null;
        wizardNotifButton = null;
        wizardBatteryButton = null;
        setContentView(privacyView());
    }

    // ------------------------------------------------------------------
    // First-run setup wizard: 4 simple screens. Shown once on
    // first launch; reopenable from the dashboard ("Setup guide").
    // ------------------------------------------------------------------
    private View wizardView(int step) {
        LinearLayout col = page();
        col.addView(headerCard());

        // Progress dots.
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < 4; i++) {
            TextView d = Ui.text(this, "●", 13,
                    i == step ? Ui.PINK : Ui.CARD_LINE, false);
            d.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
            dots.addView(d);
        }
        col.addView(dots, topMargin(18));

        LinearLayout c = card();
        if (step == 0) {
            c.addView(Ui.logoView(this, 72));
            TextView big = Ui.text(this, "What are you here for?",
                    26, Ui.TEXT, true);
            Ui.center(big);
            c.addView(big, topMargin(10));
            c.addView(bodyText(
                    "Every time you open Instagram or YouTube, "
                            + "Gatekeeper asks why — Message/Story, Create, "
                            + "or Just scrolling — and you pick a time.\n\n"
                            + "Reels/Shorts open only if you pick "
                            + "scrolling (5–20 min, with a daily limit "
                            + "you choose: 0, 20 or 30 min — once "
                            + "changed, locked for 24 hours).\n\n"
                            + "When your picked time ends, the whole "
                            + "app locks for " + Prefs.APP_BLOCK_MIN
                            + " minutes. No exceptions. "
                            + "That lock is the point."));
        } else if (step == 1) {
            TextView big = Ui.text(this, "Why Accessibility?",
                    26, Ui.TEXT, true);
            c.addView(big);
            c.addView(bodyText(
                    "Gatekeeper needs Android's Accessibility "
                            + "service to notice when Instagram/YouTube "
                            + "open and to spot the Reels/Shorts viewer.\n\n"
                            + "It checks screen structure only — view "
                            + "names, never your messages, never text, "
                            + "never content.\n\n"
                            + "No internet permission. Nothing leaves "
                            + "your phone. Everything is stored on the "
                            + "phone only."));
        } else if (step == 2) {
            TextView big = Ui.text(this, "Turn it on", 26, Ui.TEXT, true);
            c.addView(big);
            wizardStatus = Ui.text(this, "", 17, Ui.TEXT, true);
            c.addView(wizardStatus, topMargin(12));
            c.addView(bodyText(
                    "1. Tap the button below. Find Gatekeeper under "
                            + "\u201cInstalled apps\u201d (some phones "
                            + "call it \u201cDownloaded services\u201d) "
                            + "and switch it on.\n\n"
                            + "Leave any \u201cShortcut\u201d / "
                            + "accessibility button toggle OFF \u2014 "
                            + "Gatekeeper doesn't need it; it only adds "
                            + "a floating button.\n\n"
                            + "2. If the switch is greyed out or shows "
                            + "\u201cRestricted setting\u201d, this is "
                            + "expected for apps installed outside the "
                            + "Play Store. Return here, tap "
                            + "\u201cOpen Gatekeeper app info\u201d "
                            + "below \u2192 tap \u22ee (top right) "
                            + "\u2192 \u201cAllow restricted "
                            + "settings\u201d \u2192 confirm with PIN "
                            + "or fingerprint. Then do step 1 again."));
            TextView open = bigButton("Open Accessibility settings");
            Ui.springy(open, v -> openAccessibilitySettings());
            c.addView(open, topMargin(14));
            TextView info = bigButton("Open Gatekeeper app info");
            Ui.springy(info, v -> openAppInfoSettings());
            c.addView(info, topMargin(12));
            c.addView(bodyText(
                    "Then come back here \u2014 this screen checks "
                            + "by itself."));
        } else {
            TextView big = Ui.text(this, "Keep Gatekeeper running",
                    26, Ui.TEXT, true);
            c.addView(big);
            wizardStatus = Ui.text(this, "", 17, Ui.TEXT, true);
            c.addView(wizardStatus, topMargin(12));
            c.addView(bodyText(
                    "Some phones close background apps to save "
                            + "battery, which would stop the gate from "
                            + "appearing. Complete these steps once:\n\n"
                            + Prefs.autostartGuidance(
                                    Build.BRAND + " "
                                            + Build.MANUFACTURER)));
            TextView info = bigButton("Open Gatekeeper app info");
            Ui.springy(info, v -> openAppInfoSettings());
            c.addView(info, topMargin(14));
            wizardNotifButton = bigButton("Allow notifications");
            Ui.springy(wizardNotifButton,
                    v -> requestNotifications());
            c.addView(wizardNotifButton, topMargin(12));
            c.addView(bodyText(
                    "Skip if you like."));
            wizardBatteryButton = bigButton(
                    "Allow unrestricted battery");
            Ui.springy(wizardBatteryButton,
                    v -> requestBatteryExemption());
            c.addView(wizardBatteryButton, topMargin(12));
            wizardSettingsStatus = Ui.text(this, "", 15,
                    Ui.MUTED, false);
            wizardSettingsStatus.setLineSpacing(0, 1.35f);
            c.addView(wizardSettingsStatus, topMargin(12));
            // Demo preview of the gate.
            LinearLayout demo = new LinearLayout(this);
            demo.setOrientation(LinearLayout.VERTICAL);
            demo.setGravity(Gravity.CENTER_HORIZONTAL);
            demo.setBackground(Ui.gradient(new int[]{
                    Color.parseColor("#833AB4"),
                    Color.parseColor("#E1306C"),
                    Color.parseColor("#F77737")}, 22, this));
            int pad = Ui.dp(this, 18);
            demo.setPadding(pad, pad, pad, pad);
            demo.addView(Ui.logoView(this, 44));
            TextView q = Ui.text(this, "What are you here for?",
                    20, Ui.TEXT, true);
            Ui.center(q);
            demo.addView(q, topMargin(8));
            TextView opts = Ui.text(this,
                    "\uD83D\uDCAC Message/Story   \u00B7   "
                            + "\uD83C\uDFA8 Create   \u00B7   "
                            + "\uD83C\uDF00 Scrolling",
                    15, Ui.TEXT, true);
            Ui.center(opts);
            demo.addView(opts, topMargin(8));
            TextView cap = Ui.text(this,
                    "This is the gate you'll see on every opening.",
                    13, Color.parseColor("#F5F0FF"), false);
            Ui.center(cap);
            demo.addView(cap, topMargin(6));
            c.addView(demo, topMargin(16));
            TextView test = Ui.text(this,
                    "Test the gate: open Instagram", 16, Ui.CYAN, true);
            Ui.center(test);
            test.setPadding(0, Ui.dp(this, 14), 0, 0);
            Ui.springy(test, v -> openGuardedApp(Prefs.APP_INSTAGRAM));
            c.addView(test);
        }
        col.addView(c, topMargin(16));

        // Back / Next (or Done).
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        if (step > 0) {
            TextView back = Ui.text(this, "Back", 16, Ui.MUTED, true);
            Ui.center(back);
            back.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 16));
            back.setBackground(Ui.roundedStroke(
                    Ui.CARD, Ui.CARD_LINE, 18, this));
            Ui.springy(back, v -> showWizard(step - 1));
            row.addView(back, Ui.lp(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        TextView next = bigButton(step < 3 ? "Next" : "Done");
        Ui.springy(next, v -> {
            if (step < 3) {
                showWizard(step + 1);
            } else {
                prefs.setWizardDone();
                showDashboard();
            }
        });
        LinearLayout.LayoutParams np = Ui.lp(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 2f);
        if (step > 0) np.leftMargin = Ui.dp(this, 12);
        row.addView(next, np);
        col.addView(row, topMargin(20));
        return scrollWrap(col);
    }

    private TextView bodyText(String s) {
        TextView body = Ui.text(this, s, 16, Ui.TEXT, false);
        body.setLineSpacing(0, 1.35f);
        body.setPadding(0, Ui.dp(this, 14), 0, 0);
        return body;
    }

    // ------------------------------------------------------------------
    // Privacy page: one screen, plain words.
    // ------------------------------------------------------------------
    private View privacyView() {
        LinearLayout col = page();
        col.addView(headerCard());
        LinearLayout c = card();
        c.addView(Ui.text(this, "Privacy, in plain words",
                24, Ui.TEXT, true));
        c.addView(bodyText(
                "• No internet. Gatekeeper has no internet "
                        + "permission at all — it cannot send "
                        + "anything anywhere.\n\n"
                        + "• Inside Instagram and YouTube only, it "
                        + "checks screen structure (view names) to "
                        + "spot the Reels/Shorts viewer. It never "
                        + "reads your messages, text, or content, "
                        + "and it never looks at other apps.\n\n"
                        + "• Diagnostic capture is off unless "
                                + "you start it on the dashboard. "
                                + "It records screen structure "
                                + "only and is shared only if you "
                                + "tap Share.\n\n"
                        + "• Your times and choices are "
                        + "stored only on this phone. The weekly "
                        + "report card is made on the phone and "
                        + "shared only if you tap Share.\n\n"
                        + "• Only two permissions: unrestricted "
                        + "battery, so the phone is less likely "
                        + "to close Gatekeeper when the screen "
                        + "locks, and notifications, which are "
                        + "never permanent. No "
                        + "internet, no contacts, no location, no "
                        + "storage. To turn Gatekeeper "
                        + "off, switch it off in Settings → "
                        + "Accessibility. To remove it, uninstall "
                        + "it like any app — its data goes with it."));
        col.addView(c, topMargin(16));
        TextView back = bigButton("Back");
        Ui.springy(back, v -> showDashboard());
        col.addView(back, topMargin(20));
        return scrollWrap(col);
    }

    // ------------------------------------------------------------------
    // Dashboard
    // ------------------------------------------------------------------
    private View buildUi() {
        LinearLayout col = page();
        col.addView(headerCard());

        // Service status: loud red OFF warning (service-death).
        statusCard = card();
        statusText = Ui.text(this, "", 19, Ui.TEXT, true);
        statusCard.addView(statusText);
        statusGuidance = Ui.text(this, "", 14, Ui.MUTED, false);
        statusGuidance.setLineSpacing(0, 1.35f);
        statusCard.addView(statusGuidance, topMargin(8));
        TextView open = bigButton("Open Accessibility settings");
        Ui.springy(open, v -> openAccessibilitySettings());
        statusCard.addView(open, topMargin(14));
        col.addView(statusCard, topMargin(16));

        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            LinearLayout a = card();
            a.addView(Ui.text(this, Prefs.APP_NAMES[app], 18, Ui.TEXT, true));
            appStatus[app] = Ui.text(this, "", 16, Ui.MUTED, false);
            a.addView(appStatus[app], topMargin(6));
            todayTime[app] = Ui.text(this, "", 15, Ui.TEXT, false);
            a.addView(todayTime[app], topMargin(6));
            scrollWeekLine[app] = Ui.text(this, "", 15, Ui.AMBER, true);
            scrollWeekLine[app].setLineSpacing(0, 1.35f);
            a.addView(scrollWeekLine[app], topMargin(6));
            // Daily scrolling limit: 0 / 20 / 30 minutes, per app.
            TextView capLabel = Ui.text(this,
                    Prefs.SHORT_FORM_NAME[app] + " limit per day",
                    15, Ui.TEXT, true);
            a.addView(capLabel, topMargin(14));
            LinearLayout capRow = new LinearLayout(this);
            capRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < Prefs.SCROLL_CAP_OPTIONS_MIN.length; i++) {
                final int capMin = Prefs.SCROLL_CAP_OPTIONS_MIN[i];
                final int targetApp = app;
                TextView chip = Ui.text(this,
                        capMin == 0 ? "0 · off" : capMin + " min",
                        15, Ui.TEXT, true);
                Ui.center(chip);
                chip.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
                LinearLayout.LayoutParams cp = Ui.lp(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) cp.leftMargin = Ui.dp(this, 8);
                capRow.addView(chip, cp);
                capChips[app][i] = chip;
                Ui.springy(chip, v -> {
                    prefs.setScrollCapMin(targetApp, capMin,
                            System.currentTimeMillis());
                    refresh();
                });
            }
            a.addView(capRow, topMargin(8));
            // Plain small warning, not highlighted. The remaining
            // lock time is hidden on purpose.
            TextView capNote = Ui.text(this,
                    "Once changed, locked for 24 hours.",
                    13, Ui.MUTED, false);
            a.addView(capNote, topMargin(8));
            final int target = app;
            TextView test = Ui.text(this,
                    "Test: open " + Prefs.APP_NAMES[app], 15, Ui.CYAN, true);
            test.setPadding(0, Ui.dp(this, 12), 0, 0);
            Ui.springy(test, v -> openGuardedApp(target));
            a.addView(test);
            col.addView(a, topMargin(16));
        }

        LinearLayout w = card();
        w.addView(Ui.text(this, "Your week", 20, Ui.TEXT, true));
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            weekTotal[app] = Ui.text(this, "", 17, Ui.TEXT, true);
            row.addView(weekTotal[app], Ui.lp(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            weekDelta[app] = Ui.text(this, "", 15, Ui.MUTED, true);
            LinearLayout.LayoutParams dp = Ui.lp(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            dp.leftMargin = Ui.dp(this, 10);
            row.addView(weekDelta[app], dp);
            w.addView(row, topMargin(app == 0 ? 14 : 22));
            weekBars[app] = new WeekBarsView(app);
            LinearLayout.LayoutParams bp = Ui.lp(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 92));
            bp.topMargin = Ui.dp(this, 8);
            w.addView(weekBars[app], bp);
            weekSplit[app] = Ui.text(this, "", 15, Ui.MUTED, false);
            w.addView(weekSplit[app], topMargin(8));
            weekMeta[app] = Ui.text(this, "", 14, Ui.MUTED, false);
            w.addView(weekMeta[app], topMargin(4));
        }
        weekScrollCombined = Ui.text(this, "", 15, Ui.TEXT, true);
        w.addView(weekScrollCombined, topMargin(16));
        col.addView(w, topMargin(16));

        // Weekly report card: preview + share.
        LinearLayout rc = card();
        rc.addView(Ui.text(this, "Weekly report card", 20, Ui.TEXT, true));
        TextView rcSub = Ui.text(this,
                "Your week on one card. Share it if you like — "
                        + "made on your phone, from your real numbers.",
                14, Ui.MUTED, false);
        rcSub.setLineSpacing(0, 1.35f);
        rc.addView(rcSub, topMargin(6));
        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setContentDescription("Weekly report card preview");
        try {
            preview.setImageBitmap(ReportCard.render(
                    this, prefs, System.currentTimeMillis()));
        } catch (Exception ignored) {}
        LinearLayout.LayoutParams pp = Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 14);
        rc.addView(preview, pp);
        TextView share = bigButton("Share my week");
        Ui.springy(share, v -> shareReportCard());
        rc.addView(share, topMargin(14));
        col.addView(rc, topMargin(16));

        // Diagnostic capture: user-started, structural only.
        LinearLayout diag = card();
        diag.addView(Ui.text(this, "Diagnostics", 20, Ui.TEXT, true));
        TextView diagSub = Ui.text(this,
                "If Reels/Shorts blocking misbehaves, start a "
                        + "capture, open Search, a Reel preview, "
                        + "the feed and a story for a few seconds "
                        + "each, then share the file. It records "
                        + "screen structure only — no text, names "
                        + "or messages — and stops by itself after "
                        + "10 minutes.",
                14, Ui.MUTED, false);
        diagSub.setLineSpacing(0, 1.35f);
        diag.addView(diagSub, topMargin(6));
        diagStatus = Ui.text(this, "", 14, Ui.AMBER, true);
        diag.addView(diagStatus, topMargin(10));
        diagToggle = bigButton("Start diagnostic capture");
        Ui.springy(diagToggle, v -> toggleDiagnostics());
        diag.addView(diagToggle, topMargin(12));
        TextView diagShare = bigButton("Share diagnostic file");
        Ui.springy(diagShare, v -> shareDiagnostics());
        diag.addView(diagShare, topMargin(12));
        TextView diagClear = Ui.text(this, "Clear diagnostic file",
                15, Ui.CYAN, true);
        diagClear.setPadding(0, Ui.dp(this, 12), 0, 0);
        Ui.springy(diagClear, v -> {
            new File(getCacheDir(), Diagnostics.FILE_NAME).delete();
            Toast.makeText(this, "Diagnostic file cleared",
                    Toast.LENGTH_SHORT).show();
            refresh();
        });
        diag.addView(diagClear);
        col.addView(diag, topMargin(16));

        // Setup guide + privacy entries.
        LinearLayout links = card();
        TextView setup = Ui.text(this, "Setup guide", 16, Ui.CYAN, true);
        Ui.springy(setup, v -> showWizard(0));
        links.addView(setup);
        TextView privacy = Ui.text(this, "Privacy", 16, Ui.CYAN, true);
        privacy.setPadding(0, Ui.dp(this, 14), 0, 0);
        Ui.springy(privacy, v -> showPrivacy());
        links.addView(privacy);
        col.addView(links, topMargin(16));

        return scrollWrap(col);
    }

    private void shareReportCard() {
        try {
            Bitmap bmp = ReportCard.render(
                    this, prefs, System.currentTimeMillis());
            File f = new File(getCacheDir(), ReportProvider.FILE_NAME);
            FileOutputStream out = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            out.close();
            Uri uri = ReportProvider.reportUri();
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("image/png");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_TEXT,
                    "My Gatekeeper week — what are you here for?");
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share my week"));
        } catch (Exception e) {
            Toast.makeText(this, "Could not make the report card",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void toggleDiagnostics() {
        long now = System.currentTimeMillis();
        if (prefs.diagnosticsOn(now)) {
            prefs.setDiagnosticsUntilMs(0);
            Toast.makeText(this, "Diagnostic capture stopped",
                    Toast.LENGTH_SHORT).show();
        } else {
            try {
                File f = new File(getCacheDir(),
                        Diagnostics.FILE_NAME);
                FileOutputStream out = new FileOutputStream(f);
                out.write(Diagnostics.header("1.18", 43,
                        Build.BRAND, Build.MODEL,
                        Build.VERSION.SDK_INT).getBytes("UTF-8"));
                out.close();
            } catch (Exception ignored) {}
            prefs.setDiagnosticsUntilMs(now + Diagnostics.CAPTURE_MS);
            Toast.makeText(this,
                    "Capture on for 10 minutes — open Search, "
                            + "a Reel preview, feed and a story",
                    Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    private void shareDiagnostics() {
        File f = new File(getCacheDir(), Diagnostics.FILE_NAME);
        if (!f.exists() || f.length() == 0) {
            Toast.makeText(this,
                    "No diagnostic file yet — start a capture first",
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_STREAM,
                    ReportProvider.diagnosticsUri());
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send,
                    "Share diagnostic file"));
        } catch (Exception e) {
            Toast.makeText(this, "Could not share the file",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(
                    Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception e) {
            Toast.makeText(this,
                    "Open Settings → Accessibility manually",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openAppInfoSettings() {
        try {
            startActivity(new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            Toast.makeText(this,
                    "Open Settings \u2192 Apps \u2192 Gatekeeper "
                            + "manually",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void openGuardedApp(int app) {
        Intent launch = getPackageManager()
                .getLaunchIntentForPackage(Prefs.APP_PACKAGES[app]);
        if (launch != null) startActivity(launch);
        else Toast.makeText(this, "App not found",
                Toast.LENGTH_SHORT).show();
    }

    private void refresh() {
        if (prefs == null) return;
        boolean enabled = isServiceEnabled();
        if (enabled) prefs.markServiceSeenOn();
        if (screen == SCREEN_WIZARD) {
            if (wizardStatus != null) {
                wizardStatus.setText(enabled
                        ? "Gatekeeper is ON ✅"
                        : "Gatekeeper is OFF — switch it on below");
                wizardStatus.setTextColor(enabled ? Ui.GREEN : Ui.RED);
            }
            refreshSettingsButtons();
            return;
        }
        if (screen != SCREEN_DASH || statusText == null) return;
        long now = System.currentTimeMillis();
        if (enabled) {
            statusText.setText("Gate is on ✅");
            statusCard.setBackground(Ui.roundedStroke(
                    Ui.CARD, Ui.CARD_LINE, 22, this));
            statusGuidance.setText(
                    "Checked just now. If the gate ever stops "
                            + "appearing, open Gatekeeper — this card "
                            + "will say so.");
        } else {
            // Service-death warning: loud, red, tap-to-fix.
            statusText.setText(prefs.serviceWasOn()
                    ? "⚠️ Gatekeeper is OFF — it was on before"
                    : "⚠️ Gatekeeper is OFF");
            statusCard.setBackground(Ui.roundedStroke(
                    Color.parseColor("#3B0A14"), Ui.RED, 22, this));
            statusGuidance.setText(
                    (prefs.serviceWasOn()
                            ? "Your phone may have killed it in the "
                                    + "background. "
                            : "")
                            + "Tap below and switch Gatekeeper on in "
                            + "Accessibility. "
                            + Prefs.autostartGuidance(
                                    Build.BRAND + " "
                                            + Build.MANUFACTURER)
                            + " (Gatekeeper can only check this when "
                            + "you open it — a switched-off service "
                            + "can't watch itself.)");
        }
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            if (appStatus[app] == null) continue;
            prefs.reconcileState(app, now);
            String name = Prefs.SHORT_FORM_NAME[app];
            String line;
            if (prefs.appBlockActive(app, now)) {
                long mins = Math.max(1,
                        (prefs.appBlockRemainingMs(app, now) + 59_999) / 60_000);
                line = Prefs.APP_NAMES[app] + " blocked — back in "
                        + mins + " min.";
            } else if (prefs.scrollCapMin(app) == 0) {
                line = name + " off. Gate still asks.";
            } else if (prefs.scrollCapReached(app, now)) {
                line = name + " blocked for today. Gate still asks.";
            } else if (prefs.hasSession(app)) {
                int intention = prefs.sessionIntention(app);
                line = Prefs.INTENT_SHORT[app][intention] + ": "
                        + GateService.mmss(prefs.sessionRemainingMs(app, now))
                        + " left.";
            } else {
                int capMin = prefs.scrollCapMin(app);
                long capMs = capMin * 60_000L;
                line = name + " today: "
                        + GateService.displayMin(
                                prefs.scrollUsedTodayMs(app, now), capMs)
                        + "/" + capMin + " min.";
            }
            appStatus[app].setText(line);
            if (scrollWeekLine[app] != null) {
                scrollWeekLine[app].setText(
                        Prefs.noScrollStreakLabel(
                                prefs.noScrollStreak(app, now))
                                + "\nScrolling this week: "
                                + Prefs.scrollMinutesLabel(
                                        prefs.scrollMsThisWeek(app, now)));
            }
            // Cap chips: disabled while the 24-hour change lock
            // runs (selected stays lit, others dim). No countdown
            // is shown anywhere — remaining time stays hidden.
            boolean capLocked = prefs.scrollCapChangeLocked(app, now);
            for (int i = 0; i < capChips[app].length; i++) {
                TextView chip = capChips[app][i];
                if (chip == null) continue;
                boolean sel = Prefs.SCROLL_CAP_OPTIONS_MIN[i]
                        == prefs.scrollCapMin(app);
                Ui.Theme theme = Ui.themeFor(app);
                chip.setBackground(sel
                        ? Ui.gradient(new int[]{theme.primary,
                                theme.secondary}, 14, this)
                        : Ui.roundedStroke(Ui.CARD, Ui.CARD_LINE, 14, this));
                chip.setTextColor(sel ? Ui.TEXT : Ui.MUTED);
                chip.setEnabled(!capLocked);
                chip.setAlpha(capLocked && !sel ? 0.35f : 1f);
            }

            String today = Prefs.dayKeyForMs(now);
            if (todayTime[app] != null) {
                todayTime[app].setText("Today: "
                        + Prefs.formatMs(prefs.dayTotalMs(today, app))
                        + splitLine(app, today, -1));
            }
            if (weekTotal[app] != null) {
                long thisWeek = Prefs.weekStartMs(now);
                long lastWeek = Prefs.weekStartMs(thisWeek - 1);
                long cur = prefs.weekTotalMs(app, thisWeek);
                long prev = prefs.weekTotalMs(app, lastWeek);
                weekTotal[app].setText(Prefs.APP_NAMES[app] + "  "
                        + Prefs.formatMs(cur));
                int pct = Prefs.weekChangePct(cur, prev);
                if (pct == Integer.MAX_VALUE) {
                    weekDelta[app].setText("new this week");
                    weekDelta[app].setTextColor(Ui.MUTED);
                } else if (pct == 0) {
                    weekDelta[app].setText("same as last week");
                    weekDelta[app].setTextColor(Ui.MUTED);
                } else {
                    weekDelta[app].setText((pct > 0 ? "↑ " : "↓ ")
                            + Math.abs(pct) + "% vs last week");
                    weekDelta[app].setTextColor(pct > 0 ? Ui.AMBER : Ui.GREEN);
                }
                weekBars[app].setData(
                        prefs.weekDayTotalsMs(app, thisWeek), now);
                weekSplit[app].setText(splitLine(app, null, thisWeek)
                        .substring(3)); // drop leading " · "
                int opens = prefs.weekOpens(app, thisWeek);
                int blocks = prefs.weekBlocks(app, thisWeek);
                weekMeta[app].setText(opens + " opens · " + blocks
                        + " " + Prefs.APP_BLOCK_MIN + "-min blocks this week");
            }
        }
        if (diagStatus != null) {
            boolean on = prefs.diagnosticsOn(now);
            File df = new File(getCacheDir(), Diagnostics.FILE_NAME);
            diagStatus.setText(on
                    ? "Capture is ON — open Search, a Reel "
                            + "preview, the feed and a story."
                    : df.exists() && df.length() > 0
                            ? "Capture off. A diagnostic file is "
                                    + "ready to share."
                            : "Capture is off.");
            if (diagToggle != null) {
                diagToggle.setText(on
                        ? "Stop diagnostic capture"
                        : "Start diagnostic capture");
            }
        }
        if (weekScrollCombined != null) {
            long combined = 0;
            for (int app = 0; app < Prefs.APP_COUNT; app++) {
                combined += prefs.scrollMsThisWeek(app, now);
            }
            weekScrollCombined.setText(
                    "Scrolling this week, both apps: "
                            + Prefs.scrollMinutesLabel(combined));
        }
    }

    /** " · Message 40m · Create 25m · Scrolling 2h 15m" (day or week). */
    private String splitLine(int app, String day, long weekStart) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            long ms = day != null
                    ? prefs.trackedMs(day, app, i)
                    : prefs.weekIntentionMs(app, i, weekStart);
            sb.append(" · ").append(Prefs.INTENT_SHORT[app][i])
                    .append(' ').append(Prefs.formatMs(ms));
        }
        return sb.toString();
    }

    /**
     * Mon–Sun bars for one app, Digital Wellbeing style. Today is
     * highlighted; future days are faint stubs.
     */
    private final class WeekBarsView extends View {
        private final int app;
        private long[] totals = new long[7];
        private long nowMs;
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        WeekBarsView(int app) {
            super(MainActivity.this);
            this.app = app;
            labelPaint.setTextAlign(Paint.Align.CENTER);
            labelPaint.setTextSize(Ui.dp(MainActivity.this, 12));
        }

        void setData(long[] dayTotals, long now) {
            totals = dayTotals;
            nowMs = now;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            long max = 1;
            for (long t : totals) max = Math.max(max, t);
            int todayIdx = (int) ((nowMs - Prefs.weekStartMs(nowMs))
                    / 86_400_000L);
            String[] days = {"M", "T", "W", "T", "F", "S", "S"};
            float slot = w / 7f;
            float barW = Math.min(slot * 0.52f, Ui.dp(MainActivity.this, 30));
            float labelH = Ui.dp(MainActivity.this, 18);
            float chartH = h - labelH;
            Ui.Theme theme = Ui.themeFor(app);
            for (int i = 0; i < 7; i++) {
                float cx = slot * i + slot / 2f;
                float frac = totals[i] / (float) max;
                float barH = Math.max(Ui.dp(MainActivity.this, 4),
                        chartH * frac);
                barPaint.setColor(i == todayIdx
                        ? theme.primary
                        : (i > todayIdx ? Ui.CARD_LINE : theme.secondary));
                RectF r = new RectF(cx - barW / 2f, chartH - barH,
                        cx + barW / 2f, chartH);
                float rad = Math.min(barW / 2f, Ui.dp(MainActivity.this, 8));
                canvas.drawRoundRect(r, rad, rad, barPaint);
                labelPaint.setColor(i == todayIdx ? Ui.TEXT : Ui.MUTED);
                canvas.drawText(days[i], cx, h - Ui.dp(MainActivity.this, 3),
                        labelPaint);
            }
        }
    }

    private boolean notificationsAllowed() {
        if (Build.VERSION.SDK_INT < 33) return true;
        try {
            return checkSelfPermission(
                    "android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager
                            .PERMISSION_GRANTED;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean batteryUnrestricted() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(
                    getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Button labels and status always reflect the real system
     * state, re-checked on resume and every second while the
     * wizard is open — returning from Settings updates them.
     */
    private void refreshSettingsButtons() {
        if (wizardNotifButton != null) {
            wizardNotifButton.setText(notificationsAllowed()
                    ? "Notifications allowed ✓"
                    : prefs.notificationsAsked()
                            ? "Open notification settings"
                            : "Allow notifications");
        }
        if (wizardBatteryButton != null) {
            wizardBatteryButton.setText(batteryUnrestricted()
                    ? "Battery unrestricted ✓"
                    : prefs.batteryExemptionAsked()
                            ? "Open battery settings"
                            : "Allow unrestricted battery");
        }
        if (wizardSettingsStatus != null) {
            wizardSettingsStatus.setText(
                    "Notifications: "
                            + (notificationsAllowed()
                                    ? "allowed" : "not allowed")
                            + "\nBattery: "
                            + (batteryUnrestricted()
                                    ? "unrestricted"
                                    : "restricted — complete the "
                                            + "steps above"));
        }
    }

    /** Skipping changes nothing, blocks nothing. */
    private void requestNotifications() {
        if (notificationsAllowed()) {
            Toast.makeText(this, "Notifications already allowed",
                    Toast.LENGTH_SHORT).show();
            refreshSettingsButtons();
            return;
        }
        // Once the system dialog has been shown and denied, it
        // may never appear again; sending the user to the app's
        // notification settings page is the only route that can
        // actually change the setting.
        if (prefs.notificationsAsked()
                && !shouldShowRequestPermissionRationale(
                        "android.permission.POST_NOTIFICATIONS")) {
            openNotificationSettings();
            return;
        }
        prefs.markNotificationsAsked();
        try {
            requestPermissions(new String[]{
                    "android.permission.POST_NOTIFICATIONS"}, 1001);
        } catch (Exception e) {
            openNotificationSettings();
        }
    }

    private void openNotificationSettings() {
        try {
            Intent intent = new Intent(
                    Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE,
                    getPackageName());
            startActivity(intent);
        } catch (Exception e) {
            openAppInfoSettings();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions,
                grantResults);
        refreshSettingsButtons();
    }

    private void requestBatteryExemption() {
        if (batteryUnrestricted()) {
            Toast.makeText(this,
                    "Battery already unrestricted",
                    Toast.LENGTH_SHORT).show();
            refreshSettingsButtons();
            return;
        }
        // First tap: the system exemption dialog. If the setting
        // is still restricted after that (some phones dismiss the
        // dialog without applying it), later taps open the
        // battery-optimisation list where Gatekeeper can be set
        // to unrestricted directly.
        if (prefs.batteryExemptionAsked()) {
            openBatterySettings();
            return;
        }
        prefs.markBatteryExemptionAsked();
        try {
            Intent intent = new Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            openBatterySettings();
        }
    }

    private void openBatterySettings() {
        try {
            startActivity(new Intent(
                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (Exception e) {
            openAppInfoSettings();
        }
    }

    private boolean isServiceEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return Prefs.serviceEnabledInList(enabled, getPackageName(),
                GateService.class.getName());
    }

    private LinearLayout page() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        col.setPadding(pad, pad, pad, Ui.dp(this, 36));
        return col;
    }

    private View scrollWrap(LinearLayout col) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private LinearLayout.LayoutParams topMargin(int dp) {
        LinearLayout.LayoutParams p = Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, dp);
        return p;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.roundedStroke(Ui.CARD, Ui.CARD_LINE, 22, this));
        int pad = Ui.dp(this, 20);
        c.setPadding(pad, pad, pad, pad);
        return c;
    }

    private View headerCard() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER_HORIZONTAL);
        header.setBackground(Ui.gradient(new int[]{
                Color.parseColor("#833AB4"), Color.parseColor("#E1306C"),
                Color.parseColor("#F77737"), Color.parseColor("#DC2626")},
                26, this));
        int pad = Ui.dp(this, 24);
        header.setPadding(pad, pad, pad, pad);
        header.addView(Ui.logoView(this, 84));
        TextView name = Ui.text(this, "Gatekeeper", 32, Ui.TEXT, true);
        Ui.center(name);
        header.addView(name, topMargin(6));
        TextView sub = Ui.text(this,
                "Tracks your time. Guards Reels & Shorts.",
                15, Color.parseColor("#F5F0FF"), false);
        Ui.center(sub);
        header.addView(sub, topMargin(4));
        return header;
    }

    private TextView bigButton(String label) {
        TextView b = Ui.text(this, label, 17, Ui.TEXT, true);
        Ui.center(b);
        b.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 16));
        b.setBackground(Ui.gradient(new int[]{Ui.VIOLET, Ui.PINK}, 18, this));
        return b;
    }
}
