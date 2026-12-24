package com.ronnie.gatekeeper;

import java.util.List;

/**
 * Pure logic for the getWindows() foreground fallback (v4.0).
 *
 * Why this exists: on some phones the YouTube gate sometimes
 * never appeared on opening, while Instagram was smooth. The
 * event-driven path can miss YouTube entry when ColorOS drops or
 * coalesces the window-state event (splash -> main transitions,
 * opening from recents/notifications, returning from PiP), and
 * passive watching fires no click/scroll to recover with. The
 * ticker therefore also asks the system which application window
 * is actually active, and this class picks the foreground package
 * from that snapshot. It is only ever used to detect YouTube
 * entry; Instagram's working event path is untouched.
 *
 * v4.1: the arbiter must also fail toward GONE. Device testing showed the
 * blocked gate linger after closing YouTube: a stale/inactive
 * YouTube window (or its PiP window) could keep "proving"
 * YouTube foreground forever, refreshing the watchdog's
 * confirmation every second. So PiP windows never count, an
 * inactive+unfocused window proves nothing, and a leaving event
 * is only treated as transient churn shortly after the overlay
 * appeared — a later leave is genuine and dismisses at once.
 */
final class ForegroundPicker {

    // AccessibilityWindowInfo types (values fixed by Android).
    static final int TYPE_APPLICATION = 1;
    static final int TYPE_INPUT_METHOD = 2;
    static final int TYPE_SYSTEM = 3;
    static final int TYPE_ACCESSIBILITY_OVERLAY = 4;

    /** One window from AccessibilityService.getWindows(). */
    static final class Win {
        final String pkg;
        final int type;
        final boolean active;
        final boolean focused;
        final int layer;
        final boolean pip;

        Win(String pkg, int type, boolean active, boolean focused,
            int layer) {
            this(pkg, type, active, focused, layer, false);
        }

        Win(String pkg, int type, boolean active, boolean focused,
            int layer, boolean pip) {
            this.pkg = pkg;
            this.type = type;
            this.active = active;
            this.focused = focused;
            this.layer = layer;
            this.pip = pip;
        }
    }

    /**
     * How long after an overlay appears a leaving event may be
     * treated as secondary-window churn. YouTube's churn fires
     * ~1s after entry; a leave later than this is the user
     * actually closing/leaving the app and must dismiss even if
     * a stale window snapshot still names the guarded app.
     */
    static final long TRANSIENT_WINDOW_MS = 5_000;

    private ForegroundPicker() {}

    /**
     * The foreground application package, or null if none can be
     * determined. Only application windows count: system bars,
     * keyboards, our own accessibility overlay, and PiP/system
     * windows never prove an app is in front. Among application
     * windows the active one wins, then the focused one, then the
     * highest layer (topmost).
     */
    static String pick(List<Win> windows, String ownPackage) {
        if (windows == null) return null;
        Win best = null;
        for (Win w : windows) {
            if (w == null || w.pkg == null || w.pkg.isEmpty()) continue;
            if (w.type != TYPE_APPLICATION) continue;
            // A picture-in-picture mini-player floats over other
            // apps: it never proves its app is in front, and
            // counting it kept the YouTube gate alive on the
            // home screen after closing YouTube (v4.1).
            if (w.pip) continue;
            if (w.pkg.equals(ownPackage)) continue;
            if (w.pkg.equals("android")
                    || w.pkg.equals("com.android.systemui")) continue;
            if (best == null || better(w, best)) best = w;
        }
        // An inactive, unfocused window is a kept-alive task
        // window, not proof of foreground. Returning it let a
        // closed YouTube keep "proving" itself foreground and
        // the overlay lingered; no proof -> null (fail to gone).
        if (best == null || (!best.active && !best.focused)) {
            return null;
        }
        return best.pkg;
    }

    private static boolean better(Win a, Win b) {
        if (a.active != b.active) return a.active;
        if (a.focused != b.focused) return a.focused;
        return a.layer > b.layer;
    }

    /**
     * Should the fallback treat this as a YouTube entry? Only when
     * the windows snapshot proves YouTube is the foreground app and
     * our event-driven state does not already know that. Anything
     * else (Instagram, launcher, unknown) is a no-op, so the
     * working Instagram path cannot be disturbed.
     */
    /**
     * A leaving event is transient (ignore it) when an overlay is
     * up for the guarded app and the windows snapshot still proves
     * that app is the foreground application. YouTube fires
     * secondary window events (player/PiP/system sub-windows)
     * ~1s after entry that flip event-driven foreground state and
     * dismissed a gate that had just appeared; the snapshot is
     * the arbiter. A genuine leave picks the launcher/other app,
     * so dismissal still happens immediately then.
     */
    static boolean isTransientLeave(String pickedPkg,
                                    String leavingPkg,
                                    boolean overlayUpForLeavingApp,
                                    long overlayAgeMs) {
        return overlayUpForLeavingApp
                && overlayAgeMs >= 0
                && overlayAgeMs <= TRANSIENT_WINDOW_MS
                && leavingPkg != null
                && leavingPkg.equals(pickedPkg);
    }

    static boolean isYouTubeEntry(String pickedPkg,
                                  String knownForegroundPkg) {
        return Prefs.APP_PACKAGES[Prefs.APP_YOUTUBE].equals(pickedPkg)
                && !Prefs.APP_PACKAGES[Prefs.APP_YOUTUBE]
                        .equals(knownForegroundPkg);
    }

    /** Guarded app proven foreground but not yet known (either app). */
    static boolean isGuardedEntry(String pickedPkg,
                                  String knownForegroundPkg) {
        return Prefs.appForPackage(pickedPkg) >= 0
                && !pickedPkg.equals(knownForegroundPkg);
    }

    /** Package of a picture-in-picture window, or null. */
    static String pipPackage(List<Win> windows) {
        if (windows == null) return null;
        for (Win w : windows) {
            if (w != null && w.pip && w.pkg != null
                    && Prefs.appForPackage(w.pkg) >= 0) {
                return w.pkg;
            }
        }
        return null;
    }

    /**
     * PiP is watching, so it is allowed only inside a live timed
     * session (and then the timer keeps running). No session or
     * whole-app block = PiP must be closed/covered, never a bypass.
     */
    static boolean pipWatchAllowed(int state) {
        return state == Prefs.STATE_SESSION;
    }
}
