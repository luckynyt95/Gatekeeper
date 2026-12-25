package com.ronnie.gatekeeper;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.Map;

/**
 * Settings, per-app session state, and the daily scrolling counter.
 * Everything lives in SharedPreferences — fully offline, nothing
 * leaves the phone.
 *
 * Two guarded apps, each completely independent:
 *   APP_INSTAGRAM (com.instagram.android)
 *   APP_YOUTUBE   (com.google.android.youtube)
 *
 * THE RULES (v3.8, deliberately simple):
 *  - Every opening asks: "What are you here for?"
 *    Message/Story + Post/create (YouTube: specific/learn) or "Just scrolling".
 *    Every choice gets a picked time. Reels/Shorts open only
 *    when scrolling was picked.
 *  - When ANY picked time actually runs out, the WHOLE app is
 *    blocked for 45 wall-clock minutes. No entry during the
 *    block; it ends by itself and the next opening asks again.
 *  - Scrolling: pick 5 / 10 / 15 / 20 minutes. A daily
 *    scrolling cap he chooses per app (0 / 20 / 30 minutes,
 *    default 20) blocks Reels/Shorts for the rest of the day
 *    (till midnight) once reached; 0 means scrolling is off.
 *    Once chosen, the cap can be changed again only after
 *    24 hours (per app; remaining time is never shown).
 *  - Every session is accumulated in-app time: leaving pauses
 *    the clock, returning resumes with exactly the remaining
 *    time. Blocks persist across kills/restarts. Daily counters
 *    reset at local midnight. Apps are independent.
 *
 * Positioning: a tracker + doomscrolling guard. It tracks where
 * your Instagram/YouTube time goes (by intention, with a weekly
 * comparison like Digital Wellbeing) and guards Reels/Shorts.
 * "What are you here for?"
 */
final class Prefs {

    private static final String FILE = "gatekeeper";

    // Guarded apps
    static final int APP_INSTAGRAM = 0;
    static final int APP_YOUTUBE   = 1;
    static final int APP_COUNT     = 2;
    static final String[] APP_PACKAGES = {
            "com.instagram.android", "com.google.android.youtube"};
    static final String[] APP_NAMES = {"Instagram", "YouTube"};
    private static final String[] APP_KEYS = {"ig", "yt"};

    // Intentions (index 2 is always "Just scrolling")
    static final int INTENT_FIRST  = 0;
    static final int INTENT_SECOND = 1;
    static final int INTENT_SCROLL = 2;
    static final String[][] INTENT_EMOJI = {
            {"💬", "🎨", "🌀"},   // Instagram
            {"🎯", "📚", "🌀"},   // YouTube
    };
    static final String[][] INTENT_LABEL = {
            {"Message/Story", "Post / create", "Just scrolling"},
            {"Watch something specific", "Learn something", "Just scrolling"},
    };

    /** Short labels for the tracker split line. */
    static final String[][] INTENT_SHORT = {
            {"Message", "Create", "Scrolling"},
            {"Specific", "Learn", "Shorts"},
    };

    // The whole rulebook, in numbers.
    /** Scrolling choices, exactly these chips. */
    static final int[] SESSION_OPTIONS_MIN = {5, 10, 15, 20};
    /** Instagram choices: max 20 minutes for every intention. */
    static final int[] IG_REAL_SESSION_OPTIONS_MIN = {5, 10, 15, 20};
    /** YouTube Specific/Learn choices: max 45 minutes. */
    static final int[] REAL_SESSION_OPTIONS_MIN = {5, 10, 15, 20, 30, 45};
    static final int SCROLL_SESSION_MAX_MIN = 20;
    static final int IG_REAL_SESSION_MAX_MIN = 20;
    static final int REAL_SESSION_MAX_MIN = 45;
    /** Preselected Message/Story + Post/create (YT: Specific/Learn) time. */
    static final int DEFAULT_REAL_SESSION_MIN = 30;
    /** Whole-app block after ANY session's picked time runs out. */
    static final int APP_BLOCK_MIN = 45;
    /** Default daily scrolling cap; he can choose 0/20/30 per app. */
    static final int SCROLL_DAY_CAP_MIN = 20;
    /** Daily scrolling cap choices. 0 = off. Instagram caps
     *  at 20 minutes a day; YouTube keeps 0/20/30. */
    static final int[] IG_SCROLL_CAP_OPTIONS_MIN = {0, 10, 20};
    static final int[] SCROLL_CAP_OPTIONS_MIN = {0, 20, 30};

    static int[] scrollCapOptionsFor(int app) {
        return app == APP_INSTAGRAM
                ? IG_SCROLL_CAP_OPTIONS_MIN : SCROLL_CAP_OPTIONS_MIN;
    }
    /** v4.3: once chosen, the cap locks for 24 hours (per app). */
    static final long CAP_CHANGE_COOLDOWN_MS = 24L * 60 * 60_000L;
    /** What the short-form feed is called in each app. */
    static final String[] SHORT_FORM_NAME = {"Reels", "Shorts"};

    private static final String K_ONBOARDED = "onboarded";

    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        migrateFromV32();
        migrateToV36();
        migrateToV37();
        migrateToV38();
        migrateInstagramSessionCap();
    }

    /** Instagram sessions cap at 20 minutes for every choice. */
    private void migrateInstagramSessionCap() {
        if (sp.getBoolean("ig_session_cap_20", false)) return;
        SharedPreferences.Editor ed = sp.edit()
                .putBoolean("ig_session_cap_20", true)
                .remove("diagnostics_until_ms");
        int app = APP_INSTAGRAM;
        if (sp.getInt(stateKey(app, "scroll_cap_min"), 20) > 20) {
            ed.putInt(stateKey(app, "scroll_cap_min"), 20);
        }
        if (sp.getInt(stateKey(app, "last_real_minutes"), 0) > 20) {
            ed.putInt(stateKey(app, "last_real_minutes"), 20);
        }
        if (sp.getBoolean(stateKey(app, "session_active"), false)
                && sp.getLong(stateKey(app,
                        "session_remaining_ms"), 0) > 20 * 60_000L) {
            ed.putLong(stateKey(app, "session_remaining_ms"),
                    20 * 60_000L);
            if (sp.getInt(stateKey(app,
                    "session_planned_min"), 0) > 20) {
                ed.putInt(stateKey(app, "session_planned_min"), 20);
            }
        }
        ed.commit();
    }

    static int appForPackage(String pkg) {
        for (int i = 0; i < APP_COUNT; i++) {
            if (APP_PACKAGES[i].equals(pkg)) return i;
        }
        return -1;
    }

    /**
     * One-time cleanup of pre-3.3 state: the daily-total block,
     * allowance, and commitment lock no longer exist, so their
     * keys are dropped. A scrolling session keeps its remaining
     * time (clamped to the new caps); a real-reason session stays
     * active with no time limit.
     */
    private void migrateFromV32() {
        if (sp.getBoolean("v33_migrated", false)) return;
        SharedPreferences.Editor ed = sp.edit()
                .putBoolean("v33_migrated", true)
                .remove("commitment_lock")
                .remove("pending_gate_off_at")
                .remove("pending_limit_value")
                .remove("pending_limit_at")
                .remove("pending_lock_off_at")
                .remove("default_limit_min");
        for (int app = 0; app < APP_COUNT; app++) {
            ed.remove(stateKey(app, "cooldown_until"))
                    .remove(stateKey(app, "cooldown_total_ms"))
                    .remove(stateKey(app, "block_day"))
                    .remove(stateKey(app, "block_cap_ms"))
                    .remove(stateKey(app, "block_intention"))
                    .remove(stateKey(app, "block_planned_min"))
                    .remove(stateKey(app, "budget_day"))
                    .remove(stateKey(app, "budget_cap_ms"))
                    .remove(stateKey(app, "session_budget_day"))
                    .remove(stateKey(app, "session_budget_cap_ms"))
                    .remove(stateKey(app, "session_until"))
                    .remove(stateKey(app, "away_since"));
            // Old model: session existed iff planned minutes > 0.
            boolean hadSession = sp.getInt(
                    stateKey(app, "session_planned_min"), 0) > 0;
            ed.putBoolean(stateKey(app, "session_active"), hadSession);
            if (hadSession
                    && sp.getInt(stateKey(app, "session_intention"),
                            INTENT_SCROLL) == INTENT_SCROLL) {
                long remaining = Math.min(
                        sp.getLong(stateKey(app, "session_remaining_ms"), 0),
                        SCROLL_SESSION_MAX_MIN * 60_000L);
                ed.putLong(stateKey(app, "session_remaining_ms"), remaining);
            }
        }
        ed.commit();
    }

    /**
     * v3.6: no in-app disable/pause switch, and real-reason
     * sessions became timed. Drop the old gate_on key so a
     * previously paused gate can never stay off after updating.
     * A live pre-3.6 real-reason session (planned 0, remaining 0)
     * is given the last picked real-reason length (default 30m)
     * instead of expiring instantly on update.
     */
    private void migrateToV36() {
        if (sp.getBoolean("v36_migrated", false)) return;
        SharedPreferences.Editor ed = sp.edit()
                .putBoolean("v36_migrated", true)
                .remove("gate_on");
        for (int app = 0; app < APP_COUNT; app++) {
            if (sp.getBoolean(stateKey(app, "session_active"), false)
                    && sp.getInt(stateKey(app, "session_intention"),
                            INTENT_SCROLL) != INTENT_SCROLL
                    && sp.getLong(stateKey(app,
                            "session_remaining_ms"), 0) <= 0) {
                int mins = lastMinutes(app, INTENT_FIRST);
                ed.putInt(stateKey(app, "session_planned_min"), mins)
                        .putLong(stateKey(app, "session_remaining_ms"),
                                mins * 60_000L);
            }
        }
        ed.commit();
    }

    /**
     * v3.7: Message/Story + Post/create (YT: Specific/Learn) starts with
     * 30 minutes preselected on the gate and the blocked popup's
     * entry chips. Reset any older remembered real-reason
     * pick once; later choices are remembered as before.
     */
    private void migrateToV37() {
        if (sp.getBoolean("v37_migrated", false)) return;
        SharedPreferences.Editor ed = sp.edit()
                .putBoolean("v37_migrated", true);
        for (int app = 0; app < APP_COUNT; app++) {
            ed.putInt(stateKey(app, "last_real_minutes"),
                    DEFAULT_REAL_SESSION_MIN);
        }
        ed.commit();
    }

    /**
     * v3.8: the old Reels/Shorts-only rest becomes the whole-app
     * block. Preserve any remaining rest time as block time so an
     * update never lets a running restriction evaporate.
     */
    private void migrateToV38() {
        if (sp.getBoolean("v38_migrated", false)) return;
        long now = System.currentTimeMillis();
        SharedPreferences.Editor ed = sp.edit()
                .putBoolean("v38_migrated", true);
        for (int app = 0; app < APP_COUNT; app++) {
            long oldRestUntil = sp.getLong(
                    stateKey(app, "scroll_rest_until"), 0);
            long blockUntil = sp.getLong(
                    stateKey(app, "app_block_until"), 0);
            if (oldRestUntil > now && oldRestUntil > blockUntil) {
                ed.putLong(stateKey(app, "app_block_until"), oldRestUntil);
            }
            ed.remove(stateKey(app, "scroll_rest_until"));
        }
        ed.commit();
    }

    // ---------- settings ----------
    boolean onboarded() { return sp.getBoolean(K_ONBOARDED, false); }
    void setOnboarded() { sp.edit().putBoolean(K_ONBOARDED, true).apply(); }

    // ---------- v4.2: setup wizard (shown once) ----------
    /** Wizard shows on first launch only; dashboard can reopen it. */
    boolean wizardDone() { return onboarded(); }
    void setWizardDone() { setOnboarded(); }

    // ---------- v4.2: service-death warning ----------
    /**
     * Remember that the accessibility service was seen ON, so the
     * dashboard can say "was on, now off" (phone likely killed it)
     * instead of a generic "off". Checked on dashboard open/launch
     * only — a dead service cannot watch itself, and we claim no
     * more than that.
     */
    boolean serviceWasOn() { return sp.getBoolean("service_was_on", false); }
    void markServiceSeenOn() {
        if (!serviceWasOn()) {
            sp.edit().putBoolean("service_was_on", true).apply();
        }
    }

    // Setup permission attempts, so a button whose system dialog
    // no longer appears can fall back to the settings page where
    // the change can actually be made.
    boolean notificationsAsked() {
        return sp.getBoolean("notifications_asked", false);
    }
    void markNotificationsAsked() {
        sp.edit().putBoolean("notifications_asked", true).apply();
    }
    boolean batteryExemptionAsked() {
        return sp.getBoolean("battery_exemption_asked", false);
    }
    void markBatteryExemptionAsked() {
        sp.edit().putBoolean("battery_exemption_asked", true).apply();
    }


    /**
     * Pure parse of Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
     * (colon-separated flattened component names, long or short
     * form). Separable for JVM tests.
     */
    static boolean serviceEnabledInList(String enabledServices,
                                        String pkg, String cls) {
        if (enabledServices == null || enabledServices.isEmpty()) return false;
        String longForm = pkg + "/" + cls;
        String shortForm = pkg + "/." + cls.substring(
                cls.lastIndexOf('.') + 1);
        for (String part : enabledServices.split(":")) {
            String p = part.trim();
            if (p.equals(longForm) || p.equals(shortForm)) return true;
        }
        return false;
    }

    /**
     * Brand-specific keep-alive guidance: only the essential
     * steps that stop the phone closing Gatekeeper.
     * Shown in the setup wizard (prevention) and on the
     * dashboard if the service is off (rescue). Pass brand +
     * manufacturer so sub-brands (Redmi, Poco, iQOO, Realme)
     * get their own label and path.
     */
    static String autostartGuidance(String manufacturer) {
        String m = manufacturer == null ? ""
                : manufacturer.toLowerCase(Locale.US);
        if (m.contains("oppo") || m.contains("realme")
                || m.contains("oneplus")) {
            String brand = m.contains("realme") ? "Realme"
                    : m.contains("oneplus") ? "OnePlus" : "Oppo";
            return "On your " + brand + ":\n"
                    + "1. Settings \u2192 Apps \u2192 App management "
                    + "\u2192 Gatekeeper \u2192 Battery usage \u2192 "
                    + "turn ON \u201cAllow background activity\u201d.\n"
                    + "2. Settings \u2192 Apps \u2192 Auto launch "
                    + "\u2192 turn ON Gatekeeper. (On some versions "
                    + "Auto launch is on the Battery usage page.)";
        }
        if (m.contains("xiaomi") || m.contains("redmi")
                || m.contains("poco")) {
            String brand = m.contains("redmi") ? "Redmi"
                    : m.contains("poco") ? "Poco" : "Xiaomi";
            return "On your " + brand + " (HyperOS):\n"
                    + "1. Settings \u2192 Apps \u2192 Manage apps "
                    + "\u2192 Gatekeeper \u2192 Autostart \u2192 ON. "
                    + "(If Autostart isn't there: Settings \u2192 "
                    + "Apps \u2192 Permissions \u2192 Autostart "
                    + "\u2192 Gatekeeper \u2192 ON.)\n"
                    + "2. Same Gatekeeper page \u2192 Battery "
                    + "(some versions: Power, or Battery saver) "
                    + "\u2192 No restrictions.\n"
                    + "3. Open Recents, long-press Gatekeeper, "
                    + "and tap the lock (padlock) so it is not "
                    + "cleared when the screen locks.";
        }
        if (m.contains("vivo") || m.contains("iqoo")) {
            String brand = m.contains("iqoo") ? "iQOO" : "Vivo";
            return "On your " + brand + ":\n"
                    + "1. Settings \u2192 Battery \u2192 Background "
                    + "power consumption management \u2192 Gatekeeper "
                    + "\u2192 Don't restrict.\n"
                    + "2. Settings \u2192 Apps \u2192 Special app "
                    + "access \u2192 Autostart \u2192 turn ON "
                    + "Gatekeeper.";
        }
        if (m.contains("samsung")) {
            return "On your Samsung:\n"
                    + "1. Settings \u2192 Apps \u2192 Gatekeeper "
                    + "\u2192 Battery \u2192 Unrestricted.\n"
                    + "2. Settings \u2192 Battery \u2192 Background "
                    + "usage limits \u2192 add Gatekeeper to "
                    + "\u201cNever auto sleeping apps\u201d.";
        }
        if (m.contains("tecno") || m.contains("infinix")
                || m.contains("itel") || m.contains("transsion")) {
            String brand = m.contains("infinix") ? "Infinix"
                    : m.contains("itel") ? "itel" : "Tecno";
            return "On your " + brand + ":\n"
                    + "1. Open Phone Master \u2192 Auto-start "
                    + "management \u2192 turn ON Gatekeeper.\n"
                    + "2. Settings \u2192 Apps \u2192 Gatekeeper "
                    + "\u2192 Battery \u2192 Allow background "
                    + "activity (or Unrestricted).";
        }
        if (m.contains("honor") || m.contains("huawei")) {
            String brand = m.contains("huawei") ? "Huawei" : "Honor";
            return "On your " + brand + ":\n"
                    + "1. Settings \u2192 Apps \u2192 Gatekeeper "
                    + "\u2192 Battery \u2192 App launch \u2192 "
                    + "turn OFF \u201cManage automatically\u201d, "
                    + "then turn ON Auto-launch, Secondary launch "
                    + "and Run in background.";
        }
        return "On your phone:\n"
                + "1. Settings \u2192 Apps \u2192 Gatekeeper "
                + "\u2192 Battery \u2192 Unrestricted.";
    }

    /**
     * Daily scrolling cap for one app: Instagram 0, 10 or 20
     * minutes; YouTube 0, 20 or 30 minutes
     * (default 20), chosen in the dashboard, persisted per app.
     * Applies from the moment it changes: lowering it below
     * today's used scrolling blocks Reels/Shorts till midnight;
     * raising it makes them available again.
     *
     * v4.3: once chosen, the cap can be changed again only
     * after 24 hours, independently per app. The first-ever
     * choice is free; re-choosing the same value is a no-op and
     * neither starts nor extends the lock. The remaining time
     * is deliberately never exposed to the UI.
     */
    int scrollCapMin(int app) {
        int v = sp.getInt(stateKey(app, "scroll_cap_min"),
                SCROLL_DAY_CAP_MIN);
        for (int opt : scrollCapOptionsFor(app)) if (opt == v) return v;
        return SCROLL_DAY_CAP_MIN;
    }

    /** When this app's cap was last chosen; 0 = never chosen. */
    long scrollCapChosenAtMs(int app) {
        return sp.getLong(stateKey(app, "scroll_cap_chosen_at"), 0);
    }

    /** True while the 24-hour cap-change lock is running. */
    boolean scrollCapChangeLocked(int app, long nowMs) {
        long chosenAt = scrollCapChosenAtMs(app);
        return chosenAt > 0 && nowMs < chosenAt + CAP_CHANGE_COOLDOWN_MS;
    }

    /**
     * Choose a new daily scrolling cap. Returns true if applied.
     * Refused (false, nothing changes) when the value is not one
     * of 0/20/30, when it equals the current cap (no-op), or
     * while the 24-hour lock from the last choice is running.
     */
    boolean setScrollCapMin(int app, int minutes, long nowMs) {
        boolean valid = false;
        for (int opt : scrollCapOptionsFor(app)) {
            if (opt == minutes) valid = true;
        }
        if (!valid) return false;
        if (minutes == scrollCapMin(app)) return false;
        if (scrollCapChangeLocked(app, nowMs)) return false;
        sp.edit().putInt(stateKey(app, "scroll_cap_min"), minutes)
                .putLong(stateKey(app, "scroll_cap_chosen_at"), nowMs)
                .commit();
        return true;
    }

    // ---------- last choice (frictionless legit use) ----------
    int lastIntention(int app) {
        return clamp(sp.getInt(stateKey(app, "last_intention"),
                INTENT_FIRST), 0, 2);
    }
    /** Options for an app + intention. Instagram real reasons
     *  cap at 20 minutes; YouTube real reasons cap at 45. */
    static int[] optionsFor(int app, int intention) {
        if (intention == INTENT_SCROLL) return SESSION_OPTIONS_MIN;
        return app == APP_INSTAGRAM
                ? IG_REAL_SESSION_OPTIONS_MIN
                : REAL_SESSION_OPTIONS_MIN;
    }

    static int realSessionMaxMin(int app) {
        return app == APP_INSTAGRAM
                ? IG_REAL_SESSION_MAX_MIN : REAL_SESSION_MAX_MIN;
    }

    int lastMinutes(int app) {
        return lastMinutes(app, INTENT_SCROLL);
    }

    int lastMinutes(int app, int intention) {
        String key = stateKey(app, intention == INTENT_SCROLL
                ? "last_minutes" : "last_real_minutes");
        int v = sp.getInt(key, 0);
        for (int opt : optionsFor(app, intention)) if (opt == v) return v;
        return intention == INTENT_SCROLL ? 10
                : app == APP_INSTAGRAM ? 20 : DEFAULT_REAL_SESSION_MIN;
    }

    void recordLastChoice(int app, int intention, int minutes) {
        int[] options = optionsFor(app, intention);
        int chosen = options[0];
        for (int opt : options) {
            if (opt <= minutes) chosen = opt;
        }
        sp.edit()
                .putInt(stateKey(app, "last_intention"),
                        clamp(intention, 0, 2))
                .putInt(stateKey(app, intention == INTENT_SCROLL
                        ? "last_minutes" : "last_real_minutes"), chosen)
                .apply();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ---------- per-app session state (persisted) ----------
    private String stateKey(int app, String field) {
        return "state_" + APP_KEYS[app] + "_" + field;
    }

    boolean hasSession(int app) {
        return sp.getBoolean(stateKey(app, "session_active"), false);
    }
    int sessionIntention(int app) {
        return sp.getInt(stateKey(app, "session_intention"), INTENT_SCROLL);
    }
    int sessionPlannedMin(int app) {
        return sp.getInt(stateKey(app, "session_planned_min"), 0);
    }
    long sessionStartedMs(int app) {
        return sp.getLong(stateKey(app, "session_started_ms"), 0);
    }
    long sessionRemainingStoredMs(int app) {
        return sp.getLong(stateKey(app, "session_remaining_ms"), 0);
    }
    /** When the current foreground stretch began; 0 = paused (away). */
    long sessionRunningSince(int app) {
        return sp.getLong(stateKey(app, "session_running_since"), 0);
    }
    boolean sessionRunning(int app) {
        return hasSession(app) && sessionRunningSince(app) > 0;
    }
    /** Wall-clock end of the 45-minute whole-app block, or 0. */
    long appBlockUntil(int app) {
        return sp.getLong(stateKey(app, "app_block_until"), 0);
    }
    long appBlockRemainingMs(int app, long nowMs) {
        return Math.max(0, appBlockUntil(app) - nowMs);
    }
    boolean appBlockActive(int app, long nowMs) {
        return appBlockRemainingMs(app, nowMs) > 0;
    }

    // ---------- daily scrolling counter ----------
    static String dayKeyForMs(long ms) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ms);
        return dayKey(cal);
    }

    private static long nextMidnightMs(long ms) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ms);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        cal.add(Calendar.DAY_OF_YEAR, 1);
        return cal.getTimeInMillis();
    }

    /** Scrolling-intention ms counted toward the daily cap on a day. */
    long scrollUsedMs(String day, int app) {
        return sp.getLong(
                "stats_" + day + "_" + APP_KEYS[app] + "_scroll_ms", 0);
    }
    long scrollUsedTodayMs(int app, long nowMs) {
        return scrollUsedMs(dayKeyForMs(nowMs), app);
    }
    long scrollRemainingMs(int app, long nowMs) {
        return Math.max(0, scrollCapMin(app) * 60_000L
                - scrollUsedTodayMs(app, nowMs));
    }
    boolean scrollCapReached(int app, long nowMs) {
        return scrollRemainingMs(app, nowMs) <= 0;
    }

    /**
     * Reels/Shorts are allowed ONLY inside a scrolling session
     * with daily scrolling budget left and no whole-app block.
     * Identical for Instagram and YouTube: Message/Story + Post/create and
     * Specific/Learn sessions never allow Reels/Shorts — any
     * detected entry gets the blocked popup.
     */
    boolean shortFormAllowed(int app, long nowMs) {
        return hasSession(app)
                && sessionIntention(app) == INTENT_SCROLL
                && !scrollCapReached(app, nowMs)
                && !appBlockActive(app, nowMs);
    }

    /**
     * Longest session that may start now. Zero for every intention
     * during the whole-app block. Scrolling also clamps to the
     * 20-minute session cap and today's remaining scrolling
     * budget (zero after the daily scrolling cap). Real reasons
     * clamp to 20 minutes on Instagram, 45 on YouTube,
     * and have no daily cap.
     */
    long maxSessionMs(int app, int intention, long nowMs) {
        if (appBlockActive(app, nowMs)) return 0;
        if (intention != INTENT_SCROLL) {
            return realSessionMaxMin(app) * 60_000L;
        }
        return Math.min(SCROLL_SESSION_MAX_MIN * 60_000L,
                scrollRemainingMs(app, nowMs));
    }

    /**
     * Count a foreground stretch toward the tracker (per day, per
     * app, per intention), split at midnight. Scrolling stretches
     * also count toward the daily scrolling cap counter.
     */
    private void accrueTime(int app, int intention, long fromMs,
                            long toMs, boolean commit) {
        if (toMs <= fromMs) return;
        SharedPreferences.Editor ed = sp.edit();
        accrueInto(ed, app, intention, fromMs, toMs);
        if (commit) ed.commit(); else ed.apply();
    }

    /** Accrue into a caller-owned editor (atomic with its writes). */
    private void accrueInto(SharedPreferences.Editor ed, int app,
                            int intention, long fromMs, long toMs) {
        if (toMs <= fromMs) return;
        long cursor = fromMs;
        while (cursor < toMs) {
            long segEnd = Math.min(toMs, nextMidnightMs(cursor));
            String base = "stats_" + dayKeyForMs(cursor) + "_"
                    + APP_KEYS[app] + "_";
            String tKey = base + "t" + intention + "_ms";
            ed.putLong(tKey, sp.getLong(tKey, 0) + (segEnd - cursor));
            if (intention == INTENT_SCROLL) {
                String sKey = base + "scroll_ms";
                ed.putLong(sKey, sp.getLong(sKey, 0) + (segEnd - cursor));
            }
            cursor = segEnd;
        }
    }

    /**
     * Live remaining picked time at {@code nowMs}, for every
     * intention. A paused session's remaining never decreases,
     * however long he stays away.
     */
    long sessionRemainingMs(int app, long nowMs) {
        if (!hasSession(app)) return 0;
        long remaining = sessionRemainingStoredMs(app);
        long runningSince = sessionRunningSince(app);
        if (runningSince > 0 && nowMs > runningSince) {
            remaining -= (nowMs - runningSince);
        }
        return Math.max(0, remaining);
    }

    /**
     * Start a timed session (he is in the app). Every intention
     * picks a time: scrolling clamps to 20 minutes and today's
     * remaining scrolling budget (refused during the whole-app
     * block / after the daily scrolling cap); real reasons clamp
     * to 20 minutes on Instagram, 45 on YouTube, with
     * no daily cap.
     */
    boolean startSessionMs(int app, int intention, long durationMs,
                           long nowMs) {
        long allowed = maxSessionMs(app, intention, nowMs);
        long duration = Math.min(Math.max(0, durationMs), allowed);
        if (duration <= 0) return false;
        int plannedMin = (int) Math.max(1, (duration + 59_999) / 60_000);
        sp.edit()
                .putBoolean(stateKey(app, "session_active"), true)
                .putInt(stateKey(app, "session_intention"), intention)
                .putInt(stateKey(app, "session_planned_min"), plannedMin)
                .putLong(stateKey(app, "session_remaining_ms"), duration)
                .putLong(stateKey(app, "session_running_since"), nowMs)
                .putLong(stateKey(app, "session_started_ms"), nowMs)
                .commit();
        return true;
    }

    boolean startSession(int app, int intention, int minutes, long nowMs) {
        return startSessionMs(app, intention, minutes * 60_000L, nowMs);
    }

    /**
     * Picked time ran out in the app (the stretch is already
     * accrued up to {@code expiryMs}). EVERY intention imposes
     * the same consequence: the whole app is blocked for 45
     * wall-clock minutes from expiry. Scrolling that reaches the
     * daily cap also records the day-long Reels/Shorts block.
     * If the block already elapsed while the service/phone was
     * off, nothing remains to enforce and the gate returns.
     */
    private int finishSession(int app, int intention, long expiryMs,
                              long nowMs) {
        clearSession(app);
        String day = dayKeyForMs(expiryMs);
        if (intention == INTENT_SCROLL
                && scrollCapReached(app, expiryMs)) {
            sp.edit().putInt("stats_" + day + "_" + APP_KEYS[app]
                    + "_cap", 1).apply();
        }
        addStat(day, app, "blocks", 1);
        long blockUntil = expiryMs + APP_BLOCK_MIN * 60_000L;
        if (blockUntil <= nowMs) {
            sp.edit().putLong(stateKey(app, "app_block_until"), 0)
                    .commit();
            return STATE_FREE;
        }
        sp.edit().putLong(stateKey(app, "app_block_until"), blockUntil)
                .commit();
        return STATE_BLOCKED;
    }

    /**
     * He left the guarded app. Every session pauses the same
     * way: the stretch is accrued (tracker, plus the scrolling
     * cap counter for scrolling) and remaining picked time is
     * remembered exactly. Leaving never imposes the whole-app
     * block unless the picked time had already run out in the app.
     */
    int pauseSession(int app, long nowMs) {
        if (!hasSession(app)) return reconcileState(app, nowMs);
        int intention = sessionIntention(app);
        long runningSince = sessionRunningSince(app);
        if (runningSince <= 0) return STATE_SESSION; // already paused
        long remaining = sessionRemainingStoredMs(app);
        long elapsed = Math.max(0, nowMs - runningSince);
        if (elapsed >= remaining) {
            long expiryMs = runningSince + remaining;
            accrueTime(app, intention, runningSince, expiryMs, true);
            return finishSession(app, intention, expiryMs, nowMs);
        }
        SharedPreferences.Editor ed = sp.edit();
        accrueInto(ed, app, intention, runningSince, nowMs);
        ed.putLong(stateKey(app, "session_remaining_ms"),
                        remaining - elapsed)
                .putLong(stateKey(app, "session_running_since"), 0)
                .commit();
        return STATE_SESSION;
    }

    /** He is (back) in the app: resume a paused session clock. */
    int resumeSession(int app, long nowMs) {
        int state = reconcileState(app, nowMs);
        if (state == STATE_SESSION
                && sessionRunningSince(app) <= 0) {
            sp.edit()
                    .putLong(stateKey(app, "session_running_since"), nowMs)
                    .commit();
        }
        return state;
    }

    /**
     * The service (re)connected and found a session marked
     * "running" with a stale checkpoint — the service was dead,
     * so we cannot know when he actually left. Forgive the
     * unknown gap for every intention: pause with the remaining
     * time as of the last checkpoint rather than eating it (or
     * inventing tracked time) for time spent away.
     */
    void pauseStaleSession(int app, long nowMs, long staleMs) {
        long runningSince = sessionRunningSince(app);
        if (!hasSession(app) || runningSince <= 0
                || nowMs - runningSince <= staleMs) {
            return;
        }
        sp.edit()
                .putLong(stateKey(app, "session_running_since"), 0)
                .commit();
    }

    /**
     * Wall clock jumped by {@code driftMs} (user/NTP change) while
     * monotonic time did not. Shift running-session and block
     * anchors by the same amount so real elapsed time is unchanged:
     * setting the clock back can never stretch a session, setting
     * it forward can never expire one early.
     */
    void correctClockJump(int app, long driftMs) {
        if (driftMs == 0) return;
        SharedPreferences.Editor ed = sp.edit();
        long runningSince = sessionRunningSince(app);
        if (hasSession(app) && runningSince > 0) {
            ed.putLong(stateKey(app, "session_running_since"),
                    runningSince + driftMs);
        }
        long blockUntil = appBlockUntil(app);
        if (blockUntil > 0) {
            ed.putLong(stateKey(app, "app_block_until"),
                    blockUntil + driftMs);
        }
        ed.commit();
    }

    void clearSession(int app) {
        sp.edit()
                .putBoolean(stateKey(app, "session_active"), false)
                .putLong(stateKey(app, "session_remaining_ms"), 0)
                .putLong(stateKey(app, "session_running_since"), 0)
                .putLong(stateKey(app, "session_started_ms"), 0)
                .putInt(stateKey(app, "session_planned_min"), 0)
                .commit();
    }

    // ---------- state machine ----------
    static final int STATE_FREE = 0;
    static final int STATE_SESSION = 1;
    static final int STATE_BLOCKED = 2;

    /**
     * Idempotent reconciliation, driven purely by persisted
     * timestamps. An active whole-app block wins over everything
     * and clears itself when served. A paused session stays a
     * session — remaining picked time is remembered, for every
     * intention. A running one accrues into the tracker (and the
     * daily scrolling counter for scrolling), checkpointed with
     * commit(); pause/start/block use commit(). Picked time
     * running out imposes the 45-minute whole-app block.
     */
    int reconcileState(int app, long nowMs) {
        long blockUntil = appBlockUntil(app);
        if (blockUntil > 0) {
            if (nowMs < blockUntil) return STATE_BLOCKED;
            sp.edit().putLong(stateKey(app, "app_block_until"), 0)
                    .commit(); // block served; gate can ask again
        }
        if (!hasSession(app)) return STATE_FREE;
        int intention = sessionIntention(app);
        long runningSince = sessionRunningSince(app);
        if (runningSince <= 0) return STATE_SESSION; // paused: remembered
        long remaining = sessionRemainingStoredMs(app);
        long elapsed = Math.max(0, nowMs - runningSince);
        if (elapsed >= remaining) {
            long expiryMs = runningSince + remaining;
            accrueTime(app, intention, runningSince, expiryMs, true);
            return finishSession(app, intention, expiryMs, nowMs);
        }
        if (elapsed >= 10_000) {
            // commit(), not apply(): an async checkpoint lost to a
            // process kill would refund already-spent time on
            // reconnect (pauseStaleSession keeps stored remaining).
            // One editor = stats + remaining + checkpoint atomic.
            SharedPreferences.Editor ed = sp.edit();
            accrueInto(ed, app, intention, runningSince, nowMs);
            ed.putLong(stateKey(app, "session_remaining_ms"),
                            remaining - elapsed)
                    .putLong(stateKey(app, "session_running_since"), nowMs)
                    .commit();
        }
        return STATE_SESSION;
    }

    // ---------- stats (minimal: opens + intentions + resisted) ----------
    private static String dayKey(Calendar cal) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .format(cal.getTime());
    }

    static String todayKey() {
        return dayKey(Calendar.getInstance());
    }

    static String dayKeyDaysAgo(int daysAgo) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, -daysAgo);
        return dayKey(cal);
    }

    private int getStat(String day, int app, String field) {
        return sp.getInt("stats_" + day + "_" + APP_KEYS[app] + "_" + field, 0);
    }

    private void addStat(String day, int app, String field, int delta) {
        String k = "stats_" + day + "_" + APP_KEYS[app] + "_" + field;
        sp.edit().putInt(k, sp.getInt(k, 0) + delta).apply();
    }

    /** A gate was passed and a session started. */
    void recordOpen(int app, int intention) {
        String today = todayKey();
        addStat(today, app, "opens", 1);
        addStat(today, app, "i" + intention, 1);
    }

    /** He saw the gate and chose "Never mind". */
    void recordResisted(int app) {
        addStat(todayKey(), app, "resisted", 1);
    }

    int opens(String day, int app)    { return getStat(day, app, "opens"); }
    int resisted(String day, int app) { return getStat(day, app, "resisted"); }
    int intentionCount(String day, int app, int intention) {
        return getStat(day, app, "i" + intention);
    }

    // ---------- tracker: time invested, weekly comparison ----------
    /**
     * Tracked foreground ms for one day/app/intention. Scrolling
     * falls back to the cap counter so days from before v3.4
     * (which only counted scrolling) still show their scrolling.
     */
    long trackedMs(String day, int app, int intention) {
        long t = sp.getLong("stats_" + day + "_" + APP_KEYS[app]
                + "_t" + intention + "_ms", 0);
        if (intention == INTENT_SCROLL) {
            t = Math.max(t, scrollUsedMs(day, app));
        }
        return t;
    }

    long dayTotalMs(String day, int app) {
        long total = 0;
        for (int i = 0; i < 3; i++) total += trackedMs(day, app, i);
        return total;
    }

    /** Monday 00:00 local of the week containing {@code ms}. */
    static long weekStartMs(long ms) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ms);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        int dow = cal.get(Calendar.DAY_OF_WEEK); // Sun=1 .. Sat=7
        int sinceMonday = (dow + 5) % 7;         // Mon=0 .. Sun=6
        cal.add(Calendar.DAY_OF_YEAR, -sinceMonday);
        return cal.getTimeInMillis();
    }

    /** Day keys Mon..Sun for the week starting at {@code weekStart}. */
    static String[] weekDayKeys(long weekStart) {
        String[] keys = new String[7];
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(weekStart);
        for (int i = 0; i < 7; i++) {
            keys[i] = dayKey(cal);
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return keys;
    }

    /** Per-day totals Mon..Sun for one app. */
    long[] weekDayTotalsMs(int app, long weekStart) {
        String[] keys = weekDayKeys(weekStart);
        long[] totals = new long[7];
        for (int i = 0; i < 7; i++) totals[i] = dayTotalMs(keys[i], app);
        return totals;
    }

    long weekTotalMs(int app, long weekStart) {
        long total = 0;
        for (long d : weekDayTotalsMs(app, weekStart)) total += d;
        return total;
    }

    long weekIntentionMs(int app, int intention, long weekStart) {
        long total = 0;
        for (String day : weekDayKeys(weekStart)) {
            total += trackedMs(day, app, intention);
        }
        return total;
    }

    int weekOpens(int app, long weekStart) {
        int total = 0;
        for (String day : weekDayKeys(weekStart)) total += opens(day, app);
        return total;
    }

    int weekBlocks(int app, long weekStart) {
        int total = 0;
        for (String day : weekDayKeys(weekStart)) total += blocks(day, app);
        return total;
    }

    /**
     * Week-over-week change in percent. Sentinel
     * Integer.MAX_VALUE = last week was empty and this week is
     * not ("new this week"); both empty = 0.
     */
    static int weekChangePct(long thisWeekMs, long lastWeekMs) {
        if (lastWeekMs <= 0) {
            return thisWeekMs <= 0 ? 0 : Integer.MAX_VALUE;
        }
        return (int) Math.round(
                (thisWeekMs - lastWeekMs) * 100.0 / lastWeekMs);
    }

    /** Whole-app blocks; includes pre-3.8 Reels/Shorts rests. */
    int blocks(String day, int app) {
        return getStat(day, app, "blocks") + getStat(day, app, "rests");
    }
    boolean capReachedDay(String day, int app) {
        return getStat(day, app, "cap") > 0;
    }

    /** "3h 20m" / "40m" / "0m" — plain tracker words. */
    static String formatMs(long ms) {
        long mins = ms / 60_000L;
        if (mins < 60) return mins + "m";
        long h = mins / 60, m = mins % 60;
        return m == 0 ? h + "h" : h + "h " + m + "m";
    }

    // ---------- weekly report card + scrolling week ----------
    int weekIntentionCount(int app, int intention, long weekStart) {
        int total = 0;
        for (String day : weekDayKeys(weekStart)) {
            total += intentionCount(day, app, intention);
        }
        return total;
    }

    long weekScrollMs(int app, long weekStart) {
        long total = 0;
        for (String day : weekDayKeys(weekStart)) {
            total += scrollUsedMs(day, app);
        }
        return total;
    }

    /** Aggregated, tracked-only numbers for the shareable card. */
    static final class ReportData {
        long weekStartMs;
        final int[][] intentionCounts = new int[APP_COUNT][3];
        final long[] scrollMs = new long[APP_COUNT];
        final int[] capMin = new int[APP_COUNT];
        final int[] blocks = new int[APP_COUNT];
        final int[] noScrollStreak = new int[APP_COUNT];
        final long[] totalMs = new long[APP_COUNT];
        long combinedScrollMs = 0;
        boolean empty = true;
    }

    ReportData reportData(long nowMs) {
        ReportData r = new ReportData();
        r.weekStartMs = weekStartMs(nowMs);
        for (int app = 0; app < APP_COUNT; app++) {
            for (int i = 0; i < 3; i++) {
                r.intentionCounts[app][i] =
                        weekIntentionCount(app, i, r.weekStartMs);
                if (r.intentionCounts[app][i] > 0) r.empty = false;
            }
            r.scrollMs[app] = weekScrollMs(app, r.weekStartMs);
            r.capMin[app] = scrollCapMin(app);
            r.blocks[app] = weekBlocks(app, r.weekStartMs);
            r.noScrollStreak[app] = noScrollStreak(app, nowMs);
            r.totalMs[app] = weekTotalMs(app, r.weekStartMs);
            r.combinedScrollMs += r.scrollMs[app];
            if (r.totalMs[app] > 0 || r.blocks[app] > 0) r.empty = false;
        }
        return r;
    }

    /**
     * Earliest day (yyyy-MM-dd) with any tracked stat for an app,
     * or null. Zero-scrolling days never count days before
     * tracking began — no fake numbers for a new install.
     */
    String earliestTrackedDay(int app) {
        String suffix = "_" + APP_KEYS[app] + "_";
        String earliest = null;
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("stats_") && k.length() > 16
                    && k.substring(16).startsWith(suffix)) {
                String day = k.substring(6, 16);
                if (earliest == null || day.compareTo(earliest) < 0) {
                    earliest = day;
                }
            }
        }
        return earliest;
    }

    /**
     * No-scrolling streak (1.2): consecutive days with zero
     * scrolling — not even a minute — ending today. Today
     * counts while it is still zero; the moment scrolling
     * starts today the streak is 0. Five zero days = a
     * 5-day streak; scrolling the next day = back to 0.
     * Days before tracking began never count — tracked data
     * only, no fake numbers for a new install.
     */
    int noScrollStreak(int app, long nowMs) {
        String earliest = earliestTrackedDay(app);
        if (earliest == null) return 0;
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        int streak = 0;
        for (int i = 0; i < 366; i++) {
            String day = dayKey(cal);
            if (day.compareTo(earliest) < 0) break;
            if (scrollUsedMs(day, app) > 0) break;
            streak++;
            cal.add(Calendar.DAY_OF_YEAR, -1);
        }
        return streak;
    }

    /** "🔥 No-scrolling streak: 5 days" — plain, nothing extra. */
    static String noScrollStreakLabel(int days) {
        return "\uD83D\uDD25 No-scrolling streak: " + days
                + (days == 1 ? " day" : " days");
    }

    /** Total scrolling this week for one app, ms. */
    long scrollMsThisWeek(int app, long nowMs) {
        return weekScrollMs(app, weekStartMs(nowMs));
    }

    /** "0 min" / "1 min" / "37 min" — plain weekly total. */
    static String scrollMinutesLabel(long ms) {
        long mins = Math.round(ms / 60_000f);
        if (ms > 0 && mins == 0) mins = 1;
        return mins + " min";
    }

    /**
     * Gate scrolling-status opacity (1.1). The "Reels today:
     * X/20 min" line must not show on Message/Story + Post/create or
     * Specific/Learn — people take it as a task to finish.
     * It shows only on the scrolling card, very translucent;
     * when scrolling is unavailable (cap hit / off) it is
     * clear enough to understand. 0 = hidden.
     */
    static float gateScrollStatusAlpha(int intention,
                                       boolean scrollUnavailable) {
        if (intention != INTENT_SCROLL) return 0f;
        return scrollUnavailable ? 0.9f : 0.35f;
    }

    /**
     * Drop stat keys older than 60 days (over 8 weeks kept, so
     * weekly comparison always has its history).
     */
    void pruneOldStats() {
        String cutoff = dayKeyDaysAgo(60);
        SharedPreferences.Editor ed = null;
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            String k = e.getKey();
            if (k.startsWith("stats_") && k.length() > 16) {
                String day = k.substring(6, 16); // yyyy-MM-dd
                if (day.compareTo(cutoff) < 0) {
                    if (ed == null) ed = sp.edit();
                    ed.remove(k);
                }
            }
        }
        if (ed != null) ed.apply();
    }
}
