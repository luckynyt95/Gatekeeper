package com.ronnie.gatekeeper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.util.Log;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The gatekeeper itself. Guards Instagram and YouTube independently.
 *
 * Rules (Ronnie's v3.8, deliberately simple):
 *  - Every opening asks: message/create (YouTube: specific/learn)
 *    or "Just scrolling", and every choice picks a time.
 *    Reels/Shorts only when scrolling picked.
 *  - When ANY picked time runs out, the WHOLE app is blocked
 *    for 45 minutes. No entry during the block; it ends by
 *    itself and the next opening asks again.
 *  - Scrolling: pick 5/10/15/20 minutes. The daily scrolling
 *    cap he chooses per app (0/20/30 min, default 20) blocks
 *    Reels/Shorts till midnight once reached; 0 = scrolling off.
 *  - Leaving pauses any session clock; remaining is remembered.
 *    State persists across kills/restarts. Apps are independent.
 *    There is no in-app disable/pause switch.
 *
 * Reels/Shorts detection: inside Instagram/YouTube ONLY, the
 * service checks screen STRUCTURE (view IDs / class names /
 * short-form content descriptions — never text, messages, or
 * content) to tell whether the Reels/Shorts viewer is open; see
 * ShortFormDetector. The snapshot is discarded immediately after
 * the check; nothing is stored or sent anywhere. Other apps'
 * screens are never inspected. Fully offline, no internet permission.
 */
public class GateService extends AccessibilityService {

    private static final int STATE_FREE = Prefs.STATE_FREE;
    private static final int STATE_SESSION = Prefs.STATE_SESSION;
    private static final int STATE_BLOCKED = Prefs.STATE_BLOCKED;

    private static final int OVERLAY_NONE = 0;
    private static final int OVERLAY_GATE = 1;
    private static final int OVERLAY_CELEBRATE = 2;
    private static final int OVERLAY_REELS = 3;
    private static final int OVERLAY_APP_BLOCK = 4;
    private static final int OVERLAY_PIP_BLOCK = 5;

    /** Flip to true for on-device diagnosis; never user-facing. */
    private static final boolean DEBUG_LOG = false;

    private WindowManager wm;
    private Prefs prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Unlock recovery (v1.9): some phones freeze/kill this service
    // on screen lock and never send a fresh app-open event after
    // unlock. On screen-on / user-present, re-check the real
    // foreground app for BOTH guarded apps and resume state.
    private boolean unlockReceiverRegistered;
    private final BroadcastReceiver unlockReceiver =
            new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            KeepAliveService.startIfNeeded(context);
            handler.postDelayed(() -> recoverForeground(true), 700);
        }
    };

    private String foregroundPkg;
    private long lastForegroundAtMs;
    private int tickCount;
    private final boolean[] appForeground = new boolean[Prefs.APP_COUNT];
    private final long[] warnedForSessionStarted = new long[Prefs.APP_COUNT];
    private final long[] lastForegroundTickMs = new long[Prefs.APP_COUNT];
    private long lastTickWallMs;
    private long lastTickElapsedMs;
    private String lastPipPkg;
    private long lastPipCloseAttemptMs;

    // Overlay state (at most one overlay, for the foreground app)
    private OverlayRoot overlayRoot;
    private int overlayApp = -1;
    private int overlayKind = OVERLAY_NONE;
    private long overlayShownAtMs;
    private long lastConfirmAtMs;     // guarded app provably in front
    private long lastInteractionAtMs; // last touch on the overlay
    // After an escape / stale auto-dismiss, the overlay stays down
    // until the user leaves and re-enters, or interacts with the
    // guarded app (click/scroll) — never re-shown by the ticker
    // trusting stale foreground info.
    private boolean overlaySuppressed;
    private long overlaySuppressedAtMs;
    // Auto-exit: chosen Message/Story + Post/create (etc.) while the app restored
    // him onto Reels/Shorts -> BACK him out to normal surface
    // instead of walling him with the blocked popup.
    private final long[] enteredAtMs = new long[Prefs.APP_COUNT];
    private final long[] sessionChosenAtMs = new long[Prefs.APP_COUNT];
    private final int[] autoExitAttempts = new int[Prefs.APP_COUNT];
    private int celebrateToken;
    private String lastParamsSig = "";
    // NOTE (1.4): simple and native, like Instagram. The
    // overlay window fills the whole screen exactly up to
    // the real system bar edges (exact insets, no added
    // minimum strips): no exposed gap to tap through, and
    // the nav bar area stays system-owned so nav keys are
    // visible and work natively. No touch mapping.
    private TextView blockBody;
    private TextView gateScrollSub;
    private Runnable gateRefresh;
    // Best-effort Reels/Shorts presence, from event class names only.
    private final boolean[] shortForm = new boolean[Prefs.APP_COUNT];
    // Per-app: a Go-back/auto-exit in one app must never
    // suppress the Reels/Shorts popup in the other.
    private final long[] suppressReelsUntilMs =
            new long[Prefs.APP_COUNT];
    // Throttled structure scans (see scheduleShortFormScan).
    private int pendingScanApp = -1;
    private final long[] lastScanAtMs = new long[Prefs.APP_COUNT];
    private final Runnable scanRunnable = () -> {
        int app = pendingScanApp;
        pendingScanApp = -1;
        if (app >= 0) scanShortForm(app);
    };

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            onTick();
            handler.postDelayed(this, OverlaySafety.WATCHDOG_INTERVAL_MS);
        }
    };

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------
    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = new Prefs(this);
        prefs.pruneOldStats();
        // A session left marked "running" by a dead service has a
        // stale checkpoint: pause it forgiving the unknown gap, so
        // time away can never eat remaining time or trigger a block.
        // Then reconcile from persisted timestamps.
        long now = System.currentTimeMillis();
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            prefs.pauseStaleSession(app, now, 3_000);
            reconcile(app);
        }
        // Intercept BACK while an overlay is up (the overlay window
        // itself is NOT focusable, so system navigation always works;
        // see overlayParams()). Set programmatically as well as in the
        // config XML so it applies even if the service was enabled
        // before this update.
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                // Never request an accessibility button (1.6):
                // the floating "Shortcut" button is useless for
                // Gatekeeper. Absent from the config XML too;
                // cleared here so no older config can revive it.
                info.flags &= ~AccessibilityServiceInfo
                        .FLAG_REQUEST_ACCESSIBILITY_BUTTON;
                // FLAG_REPORT_VIEW_IDS is CRITICAL: without it
                // viewIdResourceName is always null and Reels/Shorts
                // detection is blind (the v3.4 bug Ronnie hit).
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
                // Set explicitly (not just XML) so an update applies
                // the current event set even if the service was
                // enabled under an older version, on every Android
                // version from 8 (API 26) up.
                info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                        | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                        | AccessibilityEvent.TYPE_VIEW_CLICKED
                        | AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                        | AccessibilityEvent.TYPE_VIEW_SCROLLED
                        | AccessibilityEvent.TYPE_VIEW_SELECTED;
                info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
                info.notificationTimeout = 0;
                setServiceInfo(info);
            }
        } catch (Exception ignored) {}
        KeepAliveService.start(this);
        if (!unlockReceiverRegistered) {
            try {
                IntentFilter filter = new IntentFilter();
                filter.addAction(Intent.ACTION_SCREEN_ON);
                filter.addAction(Intent.ACTION_USER_PRESENT);
                registerReceiver(unlockReceiver, filter);
                unlockReceiverRegistered = true;
            } catch (Exception ignored) {}
        }
        lastTickWallMs = System.currentTimeMillis();
        lastTickElapsedMs = SystemClock.elapsedRealtime();
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, OverlaySafety.WATCHDOG_INTERVAL_MS);
        // Service (re)connected while a guarded app may already be
        // in front (e.g. revived after a kill): recover state
        // instead of waiting for an event that may never come.
        handler.postDelayed(() -> recoverForeground(true), 700);
    }

    /**
     * Reconcile with the real foreground window after unlock or
     * service reconnect. If Instagram/YouTube is in front, treat
     * it as a fresh entry: ensureOverlay resumes the session
     * timer, re-blocks Reels/Shorts for non-scrolling choices,
     * or shows the gate/block the state requires.
     */
    private void recoverForeground(boolean clearSuppression) {
        if (prefs == null) return;
        String picked = pickForegroundFromWindows();
        if (picked == null) return;
        int app = Prefs.appForPackage(picked);
        if (app >= 0) {
            if (clearSuppression) overlaySuppressed = false;
            if (overlaySuppressed) return;
            int leaving = foregroundPkg == null ? -1
                    : Prefs.appForPackage(foregroundPkg);
            foregroundPkg = picked;
            lastForegroundAtMs = System.currentTimeMillis();
            lastConfirmAtMs = lastForegroundAtMs;
            if (leaving >= 0 && leaving != app) onLeaveApp(leaving);
            onEnterApp(app);
        } else {
            int leaving = foregroundPkg == null ? -1
                    : Prefs.appForPackage(foregroundPkg);
            if (leaving >= 0) {
                onLeaveApp(leaving);
                foregroundPkg = picked;
            }
        }
    }

    @Override public void onInterrupt() {}

    /**
     * BACK while an overlay is up = leave to home (Reels popup:
     * back in-app). State persists, so re-opening re-shows the
     * gate/popup — that is correct. No overlay = keys untouched.
     * If key filtering ever fails on a device, BACK falls through to
     * the guarded app, which exits/navigates and the resulting
     * foreground change dismisses the overlay — never a trap.
     */
    @Override
    public boolean onKeyEvent(KeyEvent event) {
        if (overlayRoot != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (overlayKind == OVERLAY_REELS) goBackFromReels();
                else goHome(); // PiP block: goHome closes PiP first
            }
            return true;
        }
        return false;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Rotation / bar change: re-apply exact-inset bounds.
        // If re-applying fails, refresh dismisses the overlay
        // — never leave stale bounds over the nav bar.
        refreshOverlayParamsIfChanged();
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        shutdown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private void shutdown() {
        if (unlockReceiverRegistered) {
            try { unregisterReceiver(unlockReceiver); }
            catch (Exception ignored) {}
            unlockReceiverRegistered = false;
        }
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(scanRunnable);
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            // Accrue up to now and pause: remaining time remembered.
            if (prefs != null) prefs.pauseSession(app, System.currentTimeMillis());
        }
        dismissOverlay();
    }

    // ------------------------------------------------------------------
    // Core state machine. All transitions funnel through reconcile(),
    // which is idempotent and driven purely by persisted timestamps —
    // so it gives the right answer after kills and restarts too.
    // ------------------------------------------------------------------
    private int reconcile(int app) {
        return prefs.reconcileState(app, System.currentTimeMillis());
    }

    // ------------------------------------------------------------------
    // Foreground detection
    // ------------------------------------------------------------------
    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        CharSequence clsCs = event.getClassName();
        String cls = clsCs == null ? "" : clsCs.toString();
        int type = event.getEventType();

        // The keyboard is a window over the guarded app, not leaving
        // it (typing a comment is still in-app time, and closing the
        // keyboard may not re-fire an app event).
        if (isInputMethod(pkg, cls)) return;
        // Our own overlay/dashboard touches are not foreground proof.
        if (pkg.equals(getPackageName())
                && type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }

        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            // Structure changed inside a guarded app (e.g. swiped
            // into Reels/Shorts): re-check, debounced. Other apps'
            // content events are ignored completely.
            int app = Prefs.appForPackage(pkg);
            if (app >= 0 && pkg.equals(foregroundPkg)) {
                lastConfirmAtMs = System.currentTimeMillis();
                scheduleShortFormScan(app);
            }
            return;
        }
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_SCROLLED
                || type == AccessibilityEvent.TYPE_VIEW_SELECTED) {
            // Tab selection (Reels/Shorts tab tapped) is a strong
            // navigation signal: foreground proof + urgent scan.
            onInteractionEvent(pkg, cls);
            if (type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED) {
                // Long-press opens the small preview/peek window
                // (v1.10): it animates in after the event, so
                // re-scan once it has settled. The detector only
                // flags Reel/video previews — photo/post previews
                // stay allowed.
                final int app = Prefs.appForPackage(pkg);
                if (app >= 0) {
                    handler.postDelayed(() -> {
                        lastScanAtMs[app] = 0;
                        scheduleShortFormScanUrgent(app);
                    }, 450);
                    handler.postDelayed(() -> {
                        lastScanAtMs[app] = 0;
                        scheduleShortFormScanUrgent(app);
                    }, 1_000);
                }
            }
            return;
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;

        // Picture-in-picture (YouTube mini-player over the home
        // screen): never "app in front", and it means he LEFT the
        // app. Record a sentinel foreground so re-opening YouTube
        // is a genuine transition (gate shows) instead of a
        // "duplicate" event swallowed by stale state — a cause of
        // the inconsistent YouTube gate.
        if (cls.contains("PictureInPicture")) {
            int pipApp = Prefs.appForPackage(pkg);
            // YouTube can fire PiP-class window events while its
            // main window is still the foreground app (mini-player
            // churn as the gate appears). If getWindows() proves
            // the app is still in front, this is not leaving —
            // treating it as leaving dismissed the gate ~1s after
            // it popped up (Ronnie's v3.9 YouTube bug).
            if (pipApp >= 0 && pkg.equals(foregroundPkg)
                    && pkg.equals(pickForegroundFromWindows())) {
                lastConfirmAtMs = System.currentTimeMillis();
                return;
            }
            if (pipApp >= 0 && pkg.equals(foregroundPkg)) {
                onLeaveApp(pipApp);
                foregroundPkg = "pip:" + pkg;
                lastForegroundAtMs = System.currentTimeMillis();
                // PiP is still watching: enforce within ~300ms —
                // resume the timer inside a session, close/cover
                // it after session end / during the block.
                handler.postDelayed(() -> guardedForegroundFallback(
                        System.currentTimeMillis()), 300);
            }
            return;
        }

        if (pkg.equals(getPackageName())) {
            // Our overlay window fires own-package events: ignore
            // those. But our dashboard (MainActivity) coming to the
            // front IS leaving the guarded app — fall through so the
            // overlay is dismissed.
            if (!cls.contains("MainActivity")) return;
        }

        int entering = Prefs.appForPackage(pkg);
        if (entering >= 0) {
            lastConfirmAtMs = System.currentTimeMillis();
            updateShortForm(entering, cls, true);
        }

        if (pkg.equals(foregroundPkg)) {
            // Duplicate event for the app already in front (e.g.
            // shade closed). Re-ensure the right overlay state
            // instead of assuming it is already correct — unless the
            // user just escaped it; then it stays down until he
            // leaves/re-enters or interacts with the app.
            if (entering >= 0) {
                appForeground[entering] = true;
                // Suppression (escape / go-home) must not swallow
                // the gate forever: if he is provably still in the
                // app 10s later with no session, the gate returns.
                // This closes the "YouTube gate sometimes never
                // appears" hole.
                if (overlaySuppressed
                        && System.currentTimeMillis()
                                - overlaySuppressedAtMs > 10_000
                        && !prefs.hasSession(entering)) {
                    overlaySuppressed = false;
                }
                if (!overlaySuppressed) ensureOverlay(entering);
            }
            return;
        }

        int leaving = foregroundPkg == null ? -1 : Prefs.appForPackage(foregroundPkg);
        // Transient secondary window event (YouTube player/system
        // sub-window ~1s after entry): if an overlay is up for the
        // guarded app and getWindows() still proves that app is
        // foreground, ignore the event — the gate must stay until
        // he chooses, genuinely leaves, or escapes. A genuine
        // leave picks launcher/other app and dismisses as before.
        if (leaving >= 0 && entering < 0 && overlayRoot != null
                && overlayApp == leaving
                && ForegroundPicker.isTransientLeave(
                        pickForegroundFromWindows(), foregroundPkg, true,
                        System.currentTimeMillis() - overlayShownAtMs)) {
            lastConfirmAtMs = System.currentTimeMillis();
            if (DEBUG_LOG) Log.d("Gatekeeper",
                    "transient leave ignored: " + pkg + " cls=" + cls);
            return;
        }
        foregroundPkg = pkg;
        lastForegroundAtMs = System.currentTimeMillis();
        // A genuine foreground transition clears escape suppression:
        // suppression only holds while he stays in the app he escaped
        // from. (Bug fixed in v3.2: suppression used to survive a
        // direct Instagram -> YouTube switch, so YouTube never got
        // its gate until a click/scroll event happened to fire.)
        overlaySuppressed = false;

        // ANY other foreground — launcher, recents, shade, lock
        // screen, incoming call, crash dialog, settings, another
        // app, our dashboard — means the overlay must go NOW.
        // (Previously systemui/android events were swallowed, so
        // leaving via recents never dismissed the overlay.)
        if (leaving >= 0 && leaving != entering) {
            onLeaveApp(leaving);
        } else if (overlayRoot != null && overlayApp != entering) {
            dismissOverlay();
        }
        if (entering >= 0) onEnterApp(entering);
    }

    /**
     * Click/scroll events are used ONLY as foreground proof (package
     * name only; content is never read). They close the one gap
     * window-state events cannot: a leaving event dropped by the
     * system. If the user is tapping/scrolling another app, the
     * overlay comes down; if he interacts with the guarded app after
     * an escape/auto-dismiss, the gate/popup returns immediately.
     */
    private void onInteractionEvent(String pkg, String cls) {
        int app = Prefs.appForPackage(pkg);
        if (app >= 0) {
            lastConfirmAtMs = System.currentTimeMillis();
            updateShortForm(app, cls, false);
            // Every tap/scroll/tab-select inside IG/YT while
            // Reels/Shorts are not allowed gets a fast re-check:
            // entering the viewer must be caught immediately.
            if (shortFormAllowed(app, lastConfirmAtMs)) {
                scheduleShortFormScan(app);
            } else {
                scheduleShortFormScanUrgent(app);
            }
            if (overlaySuppressed || !pkg.equals(foregroundPkg)
                    || (shortForm[app] && overlayRoot == null)) {
                // Proof the guarded app is really in front again
                // (after an escape, a stale auto-dismiss, or a
                // dropped entering event): gate/popup returns.
                overlaySuppressed = false;
                foregroundPkg = pkg;
                lastForegroundAtMs = lastConfirmAtMs;
                appForeground[app] = true;
                ensureOverlay(app);
            }
            return;
        }
        // Transient interaction from a system/sub-window while the
        // gate is up and getWindows() proves the guarded app is
        // still foreground: not leaving, ignore (YouTube churn).
        if (overlayRoot != null && overlayApp >= 0
                && ForegroundPicker.isTransientLeave(
                        pickForegroundFromWindows(),
                        Prefs.APP_PACKAGES[overlayApp], true,
                        System.currentTimeMillis() - overlayShownAtMs)) {
            lastConfirmAtMs = System.currentTimeMillis();
            return;
        }
        int fgApp = foregroundPkg == null ? -1
                : Prefs.appForPackage(foregroundPkg);
        boolean sessionAtRisk = fgApp >= 0 && prefs.sessionRunning(fgApp);
        if (overlayRoot != null || sessionAtRisk) {
            // Interacting with something else proves the guarded app
            // is not in front (dropped leaving event): overlay down,
            // session paused — never linger, never eat remaining time.
            int wasApp = overlayApp >= 0 ? overlayApp : fgApp;
            foregroundPkg = pkg;
            lastForegroundAtMs = System.currentTimeMillis();
            overlaySuppressed = false;
            if (wasApp >= 0) onLeaveApp(wasApp);
            else dismissOverlay();
        }
    }

    // ---- Reels/Shorts detection ----
    // Layer 1 (fallback): event class-name hints below.
    // Layer 2 (main, v3.2): throttled screen-STRUCTURE scans inside
    // Instagram/YouTube only — view IDs, class names, and short-form
    // content descriptions, never text/messages/content. The
    // snapshot is checked by ShortFormDetector and discarded.
    // Gate-level budgets enforce the rules regardless.
    private static final String[][] SHORT_FORM_CLASS_HINTS = {
            // IG Reels/Clips. "reels" (plural) is safe: Stories
            // classes are ReelViewer* (singular), never Reels*.
            {"clips", "reels"},
            // YouTube Shorts player (Reel* = Shorts internally).
            {"shorts", "reel"},
    };
    private static final String[] NON_SHORT_CLASS_HINTS = {
            "mainactivity", "homeactivity", "watchwhile",
            "directinbox", "searchactivity", "profileactivity",
            "settingsactivity", "browseractivity",
            // Profile/channel surfaces (v4.1): browsing a profile
            // or channel is never Reels/Shorts, whatever markers
            // its grid carries.
            "profilefragment", "userprofile", "channelfragment",
            "channelactivity", "browsechannel",
    };

    private boolean isShortFormClass(int app, String cls) {
        String c = cls.toLowerCase(Locale.US);
        for (String hint : SHORT_FORM_CLASS_HINTS[app]) {
            if (c.contains(hint)) return true;
        }
        return false;
    }

    /**
     * Track short-form presence. A matching class name sets it;
     * a known non-short window (feed/home/watch activity) clears
     * it. Generic view classes on click/scroll never clear it —
     * scrolling inside Reels fires those constantly.
     */
    private void updateShortForm(int app, String cls, boolean windowState) {
        String c = cls.toLowerCase(Locale.US);
        if (windowState) {
            // Known non-short surfaces win first: a profile/channel
            // class must clear, never set, short-form presence.
            for (String hint : NON_SHORT_CLASS_HINTS) {
                if (c.contains(hint)) { shortForm[app] = false; return; }
            }
        }
        if (isShortFormClass(app, cls)) {
            shortForm[app] = true;
        }
    }

    /**
     * Reels/Shorts are allowed only inside a scrolling session with
     * scrolling budget left.
     */
    private boolean shortFormAllowed(int app, long nowMs) {
        return prefs.shortFormAllowed(app, nowMs);
    }

    /**
     * Debounced structure scan: content-change events can fire in
     * bursts (video playing), so coalesce to one scan ~350ms after
     * the last trigger, and never scan more than ~3x/second.
     */
    private void scheduleShortFormScan(int app) {
        scheduleShortFormScan(app, 150, 250);
    }

    /** Fast re-check after taps / gate START / tab selection. */
    private void scheduleShortFormScanUrgent(int app) {
        scheduleShortFormScan(app, 60, 120);
    }

    private void scheduleShortFormScan(int app, long debounceMs,
                                       long minIntervalMs) {
        if (overlayKind == OVERLAY_GATE
                || overlayKind == OVERLAY_CELEBRATE
                || overlayKind == OVERLAY_APP_BLOCK) {
            return; // he can't navigate under these; nothing to check
        }
        pendingScanApp = app;
        handler.removeCallbacks(scanRunnable);
        long sinceLast = System.currentTimeMillis() - lastScanAtMs[app];
        handler.postDelayed(scanRunnable,
                Math.max(debounceMs, minIntervalMs - sinceLast));
    }

    /**
     * Snapshot the guarded app's view structure (IDs/classes and
     * short-form content descriptions only — getText() is never
     * called), check it for Reels/Shorts markers, discard it.
     * Capped nodes/depth, every node recycled, other apps never
     * touched: the root package must be the guarded app itself.
     */
    private void scanShortForm(int app) {
        if (!isForeground(app) || overlaySuppressed) return;
        if (overlayKind == OVERLAY_GATE
                || overlayKind == OVERLAY_CELEBRATE
                || overlayKind == OVERLAY_APP_BLOCK) return;
        // Scan EVERY active/focused window of the guarded app,
        // not just the main one (v1.10): the long-press preview
        // is a separate small window over Search/Explore, and
        // getRootInActiveWindow() can keep returning the grid
        // behind it — which is how Reel previews slipped past.
        // Other apps' windows (keyboard, our overlay, PiP) are
        // never inspected.
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w == null) continue;
                    AccessibilityNodeInfo root = null;
                    try { root = w.getRoot(); }
                    catch (Exception ignored) {}
                    boolean keep = false;
                    if (root != null) {
                        try {
                            CharSequence rp = root.getPackageName();
                            keep = rp != null
                                    && Prefs.APP_PACKAGES[app]
                                            .equals(rp.toString())
                                    && (w.isActive() || w.isFocused())
                                    && !w.isInPictureInPictureMode();
                        } catch (Exception ignored) {}
                    }
                    if (keep) roots.add(root);
                    else if (root != null) {
                        try { root.recycle(); }
                        catch (Exception ignored) {}
                    }
                    try { w.recycle(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
        if (roots.isEmpty()) {
            AccessibilityNodeInfo root = null;
            try { root = getRootInActiveWindow(); }
            catch (Exception ignored) {}
            if (root != null) {
                CharSequence rp = null;
                try { rp = root.getPackageName(); }
                catch (Exception ignored) {}
                if (rp != null && Prefs.APP_PACKAGES[app]
                        .equals(rp.toString())) {
                    roots.add(root);
                } else {
                    try { root.recycle(); }
                    catch (Exception ignored) {}
                }
            }
        }
        if (roots.isEmpty()) return;
        try {
            lastScanAtMs[app] = System.currentTimeMillis();
            int verdict = -1;
            for (AccessibilityNodeInfo root : roots) {
                int v = ShortFormDetector.scan(app,
                        snapshotTree(root));
                if (v == 1) { verdict = 1; break; }
                if (v == 0) verdict = 0;
            }
            if (verdict < 0) return; // inconclusive: keep prior belief
            boolean was = shortForm[app];
            shortForm[app] = verdict == 1;
            long nowMs = System.currentTimeMillis();
            if (shortForm[app] && !shortFormAllowed(app, nowMs)
                    && shouldAutoExit(app, nowMs)) {
                // He just chose Message/Story + Post/create (or just re-entered
                // with a real-reason session) and the app restored
                // him onto Reels/Shorts. Don't wall him with the
                // blocked popup — BACK him out to the normal
                // surface so he can actually do what he chose.
                // Popup only if he actively re-enters afterwards
                // or BACK fails to leave the viewer.
                autoExitAttempts[app]++;
                suppressReelsUntilMs[app] = nowMs + 1_600;
                performGlobalAction(GLOBAL_ACTION_BACK);
                handler.postDelayed(() -> {
                    lastScanAtMs[app] = 0;
                    scheduleShortFormScanUrgent(app);
                }, 900);
                return;
            }
            if (shortForm[app] != was || shortForm[app]) {
                // Entering Reels/Shorts, leaving them, or still in
                // them after a Go-back suppression window: make the
                // overlay match. ensureOverlay shows the blocked
                // popup when not allowed and dismisses it when the
                // viewer is gone.
                ensureOverlay(app);
            }
        } catch (Exception ignored) {
            // Detection must never crash the gate.
        } finally {
            for (AccessibilityNodeInfo root : roots) {
                try { root.recycle(); } catch (Exception ignored) {}
            }
        }
    }

    /** Iterative snapshot with caps; recycles every child node. */
    private ShortFormDetector.Node snapshotTree(AccessibilityNodeInfo root) {
        ShortFormDetector.Node rootNode = snapshotNode(root);
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{root, rootNode, 0});
        int visited = 0;
        while (!stack.isEmpty() && visited < ShortFormDetector.MAX_NODES) {
            Object[] frame = stack.pop();
            AccessibilityNodeInfo info = (AccessibilityNodeInfo) frame[0];
            ShortFormDetector.Node node = (ShortFormDetector.Node) frame[1];
            int depth = (Integer) frame[2];
            visited++;
            if (depth >= ShortFormDetector.MAX_DEPTH) {
                if (info != root) {
                    try { info.recycle(); } catch (Exception ignored) {}
                }
                continue;
            }
            int count = 0;
            try { count = info.getChildCount(); } catch (Exception ignored) {}
            for (int i = 0; i < count
                    && visited + stack.size() < ShortFormDetector.MAX_NODES;
                    i++) {
                AccessibilityNodeInfo child = null;
                try { child = info.getChild(i); } catch (Exception ignored) {}
                if (child == null) continue;
                ShortFormDetector.Node childNode = snapshotNode(child);
                node.add(childNode);
                stack.push(new Object[]{child, childNode, depth + 1});
            }
            // Children infos are recycled when popped... except the
            // root, recycled by the caller. Recycle non-root here
            // only after its children were read: that is exactly
            // this pop. Root is frame depth 0 with info == root.
            if (info != root) {
                try { info.recycle(); } catch (Exception ignored) {}
            }
        }
        // Recycle anything left unvisited due to caps.
        while (!stack.isEmpty()) {
            AccessibilityNodeInfo info =
                    (AccessibilityNodeInfo) stack.pop()[0];
            if (info != root) {
                try { info.recycle(); } catch (Exception ignored) {}
            }
        }
        return rootNode;
    }

    private ShortFormDetector.Node snapshotNode(AccessibilityNodeInfo info) {
        String id = "", cls = "", desc = "";
        try {
            String r = info.getViewIdResourceName();
            if (r != null) id = r;
        } catch (Exception ignored) {}
        try {
            CharSequence c = info.getClassName();
            if (c != null) cls = c.toString();
        } catch (Exception ignored) {}
        try {
            CharSequence d = info.getContentDescription();
            if (d != null) {
                String dl = d.toString().toLowerCase(Locale.US);
                // Keep ONLY short-form mentions; every other
                // description is dropped on the spot.
                if (dl.contains("reel") || dl.contains("shorts")
                        || dl.contains("clips")) {
                    desc = dl;
                }
            }
        } catch (Exception ignored) {}
        boolean visible = true;
        boolean selected = false;
        try { visible = info.isVisibleToUser(); } catch (Exception ignored) {}
        try { selected = info.isSelected(); } catch (Exception ignored) {}
        return new ShortFormDetector.Node(id, cls, desc, visible, selected);
    }

    /**
     * Auto-exit window: within 8s of entering the app or choosing
     * a real-reason intention, at most 2 BACK attempts, and only
     * when Reels/Shorts are not allowed. Later detections are
     * active re-entry and get the blocked popup.
     */
    private boolean shouldAutoExit(int app, long nowMs) {
        if (overlayKind == OVERLAY_REELS) return false;
        if (!prefs.hasSession(app)
                || prefs.sessionIntention(app) == Prefs.INTENT_SCROLL) {
            return false;
        }
        if (autoExitAttempts[app] >= 2) return false;
        long anchor = Math.max(enteredAtMs[app], sessionChosenAtMs[app]);
        return anchor > 0 && nowMs - anchor < 8_000;
    }

    private boolean isInputMethod(String pkg, String cls) {
        String p = pkg.toLowerCase(Locale.US);
        return p.contains("inputmethod")
                || p.contains(".input.")
                || p.contains("swiftkey")
                || p.contains("keyboard")
                || cls.contains("InputMethod");
    }

    /** True only if this guarded app is the known foreground app. */
    private boolean isForeground(int app) {
        return appForeground[app]
                && Prefs.APP_PACKAGES[app].equals(foregroundPkg);
    }

    /**
     * Make the overlay match the app's state, but only while that app
     * is actually in front. Idempotent; safe to call on every event
     * and every tick.
     */
    private void ensureOverlay(int app) {
        if (overlaySuppressed) return;
        if (!isForeground(app)) return;
        int state = reconcile(app);
        long now = System.currentTimeMillis();
        if (state == STATE_BLOCKED) {
            // Whole-app block: popup directly, no gate, no entry.
            if (!(overlayRoot != null && overlayApp == app
                    && overlayKind == OVERLAY_APP_BLOCK)) {
                showAppBlock(app, false);
            } else {
                updateAppBlockText(app, now);
            }
            return;
        }
        if (state == STATE_SESSION) {
            // Back in the app: resume from the remembered remaining.
            prefs.resumeSession(app, now);
            if (shortForm[app] && !shortFormAllowed(app, now)
                    && now >= suppressReelsUntilMs[app]) {
                if (!(overlayRoot != null && overlayApp == app
                        && overlayKind == OVERLAY_REELS)) {
                    showReelsBlock(app);
                }
            } else if (overlayRoot != null && overlayApp == app
                    && overlayKind != OVERLAY_CELEBRATE) {
                dismissOverlay();
            }
            return;
        }
        if (overlayRoot != null && overlayApp == app
                && (overlayKind == OVERLAY_GATE
                        || overlayKind == OVERLAY_CELEBRATE)) return;
        // Not blocked and no session: gate asks intention. At the
        // scrolling cap its scrolling card reads done-today while
        // Message/Story + Post/create remain choosable.
        showGate(app);
    }

    private void onEnterApp(int app) {
        KeepAliveService.startIfNeeded(this);
        appForeground[app] = true;
        enteredAtMs[app] = System.currentTimeMillis();
        autoExitAttempts[app] = 0;
        ensureOverlay(app);
        scheduleShortFormScanUrgent(app);
    }

    private void onLeaveApp(int app) {
        appForeground[app] = false;
        shortForm[app] = false;
        // Leaving pauses any session clock (remaining remembered).
        // It imposes the block only if picked time already ran out.
        prefs.pauseSession(app, System.currentTimeMillis());
        if (overlayRoot != null && overlayApp == app) {
            dismissOverlay(); // never linger over other apps; re-shows on return
        }
    }

    // ------------------------------------------------------------------
    // 1-second ticker: expiry, countdown, stats, warnings
    // ------------------------------------------------------------------
    private void onTick() {
        long now = System.currentTimeMillis();
        tickCount++;
        // Wall-clock jump correction: monotonic elapsedRealtime
        // is truth. If the wall clock was set back/forward, shift
        // session/block anchors so real time is unchanged — the
        // timer can neither stretch nor expire early.
        long elapsed = SystemClock.elapsedRealtime();
        if (lastTickWallMs > 0 && lastTickElapsedMs > 0) {
            long drift = (now - lastTickWallMs)
                    - (elapsed - lastTickElapsedMs);
            if (Math.abs(drift) > 2_000) {
                for (int app = 0; app < Prefs.APP_COUNT; app++) {
                    prefs.correctClockJump(app, drift);
                }
            }
        }
        lastTickWallMs = now;
        lastTickElapsedMs = elapsed;
        // Guarded-app entry + PiP fallback, once a second.
        if (tickCount % 2 == 0) guardedForegroundFallback(now);
        // Keep-alive retry: if the FGS was refused/killed, revive
        // it (unlock/entry/app-open are the other retry points).
        if (tickCount % 120 == 0) KeepAliveService.startIfNeeded(this);

        // Watchdog (every 500ms) + self-healing foreground flags: an
        // overlay must NEVER be visible while its app is not in
        // front, even if a leaving event was dropped/coalesced by
        // the system. Fail-safe is always DISMISS:
        //  - known wrong foreground  -> dismiss immediately;
        //  - 60s with no interaction and no confirming event ->
        //    foreground is unconfirmed, dismiss and suppress until
        //    a fresh entry/interaction proves the app is in front.
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            appForeground[app] = Prefs.APP_PACKAGES[app].equals(foregroundPkg);
        }
        if (overlayRoot != null && overlayKind == OVERLAY_PIP_BLOCK) {
            refreshOverlayParamsIfChanged(); // fallback owns its life
        } else if (overlayRoot != null) {
            int decision = OverlaySafety.watchdogDecision(
                    true, isForeground(overlayApp), now,
                    overlayShownAtMs, lastConfirmAtMs, lastInteractionAtMs);
            if (decision == OverlaySafety.DISMISS_WRONG_FOREGROUND) {
                // Confirm with getWindows() before dismissing: if
                // the overlay's app is still the real foreground
                // app, event state was flipped by a transient
                // secondary window — restore it, keep the gate.
                String picked = pickForegroundFromWindows();
                if (overlayApp >= 0
                        && now - overlayShownAtMs
                                <= ForegroundPicker.TRANSIENT_WINDOW_MS
                        && Prefs.APP_PACKAGES[overlayApp].equals(picked)) {
                    foregroundPkg = picked;
                    appForeground[overlayApp] = true;
                    lastConfirmAtMs = now;
                } else {
                    dismissOverlay();
                }
            } else if (decision == OverlaySafety.DISMISS_STALE) {
                int wasApp = overlayApp;
                dismissOverlay();
                overlaySuppressed = true;
                overlaySuppressedAtMs = now;
                foregroundPkg = null; // unconfirmed: trust nothing stale
                if (wasApp >= 0) {
                    appForeground[wasApp] = false;
                    prefs.pauseSession(wasApp, now);
                }
            } else {
                refreshOverlayParamsIfChanged();
            }
        }
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            if (appForeground[app]) {
                lastForegroundTickMs[app] = now;
            } else if (Prefs.APP_PACKAGES[app].equals(lastPipPkg)) {
                lastForegroundTickMs[app] = now; // PiP watching counts
            } else if (prefs.sessionRunning(app)) {
                // Missed leaving event: pause at the last moment we
                // actually saw the app in front, never later — time
                // away must not eat remaining scrolling time.
                long pauseAt = lastForegroundTickMs[app] > 0
                        ? Math.min(now, lastForegroundTickMs[app] + 500)
                        : prefs.sessionRunningSince(app);
                prefs.pauseSession(app, pauseAt);
            }
        }
        // Suppression expiry: escaped gate must not mean no gate
        // forever. Still in the app, no session, 20s on -> gate.
        if (overlaySuppressed && overlayRoot == null
                && now - overlaySuppressedAtMs > 20_000) {
            for (int app = 0; app < Prefs.APP_COUNT; app++) {
                if (appForeground[app] && !prefs.hasSession(app)) {
                    overlaySuppressed = false;
                    ensureOverlay(app);
                    break;
                }
            }
        }
        // Periodic structure check while a guarded app is in front
        // and no gate/popup covers it: entering Reels/Shorts by
        // autoplay/swipe may fire no click/scroll. Faster when
        // Reels/Shorts are not allowed.
        long scanEveryMs = 1_500;
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            if (appForeground[app] && !shortFormAllowed(app, now)) {
                scanEveryMs = 700;
                break;
            }
        }
        if (overlayRoot == null && !overlaySuppressed) {
            for (int app = 0; app < Prefs.APP_COUNT; app++) {
                if (appForeground[app]
                        && now - lastScanAtMs[app] > scanEveryMs) {
                    scheduleShortFormScan(app);
                    break;
                }
            }
        }
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            int state = reconcile(app);
            boolean present = appForeground[app]
                    || Prefs.APP_PACKAGES[app].equals(lastPipPkg);
            if (!present) continue;

            if (state == STATE_SESSION) {
                // In the app (or PiP) the clock runs — even under
                // the Reels/Shorts popup. resumeSession is a no-op
                // when already running, so no double-count.
                prefs.resumeSession(app, now);
            }

            // Any picked time running out imposes the whole-app
            // block popup immediately. While blocked, keep its
            // countdown live; when it ends, reconcile returns FREE
            // and the gate asks again.
            if (state == STATE_BLOCKED && isForeground(app)
                    && !overlaySuppressed) {
                if (overlayKind == OVERLAY_APP_BLOCK
                        && overlayApp == app) {
                    updateAppBlockText(app, now);
                } else if (overlayKind != OVERLAY_PIP_BLOCK) {
                    showAppBlock(app, false);
                }
            } else if (state == STATE_FREE && isForeground(app)
                    && !overlaySuppressed
                    && !(overlayApp == app
                            && (overlayKind == OVERLAY_GATE
                                    || overlayKind == OVERLAY_CELEBRATE))) {
                showGate(app);
            }

            // Live scrolling-card status on the gate.
            if (overlayKind == OVERLAY_GATE && overlayApp == app) {
                if (gateScrollSub != null) {
                    gateScrollSub.setText(scrollCardSub(app, now));
                }
                if (gateRefresh != null) gateRefresh.run();
            }
            if (overlayKind == OVERLAY_REELS && overlayApp == app
                    && state == STATE_SESSION) {
                updateReelsBlockText(app, now);
            }

            // Reels/Shorts enforcement inside a session.
            if (state == STATE_SESSION && isForeground(app)
                    && !overlaySuppressed) {
                if (shortForm[app] && !shortFormAllowed(app, now)
                        && now >= suppressReelsUntilMs[app]
                        && !(overlayKind == OVERLAY_REELS
                                && overlayApp == app)
                        && overlayKind != OVERLAY_CELEBRATE) {
                    showReelsBlock(app);
                } else if (overlayKind == OVERLAY_REELS
                        && overlayApp == app
                        && (!shortForm[app]
                                || shortFormAllowed(app, now))) {
                    dismissOverlay();
                }
            }

            // One-minute warning, every timed session.
            if (state == STATE_SESSION) {
                long leftMs = prefs.sessionRemainingMs(app, now);
                long started = prefs.sessionStartedMs(app);
                if (leftMs <= 60_000 && leftMs > 0
                        && warnedForSessionStarted[app] != started) {
                    warnedForSessionStarted[app] = started;
                    String msg = "⏰ 1 minute left — then "
                            + Prefs.APP_NAMES[app]
                            + " is blocked for " + Prefs.APP_BLOCK_MIN + " minutes";
                    if (prefs.sessionIntention(app)
                            == Prefs.INTENT_SCROLL
                            && prefs.scrollRemainingMs(app, now)
                                    <= 90_000) {
                        msg += " and " + Prefs.SHORT_FORM_NAME[app]
                                + " are done for today";
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                }
            }
        }
    }


    /**
     * YouTube gate fallback (v4.0). Ronnie's test: Instagram gate
     * smooth, YouTube initial popup sometimes never comes. The
     * event path can miss YouTube entry when the window-state
     * event is dropped/coalesced (ColorOS, splash transitions,
     * recents/notification opens, PiP return), and passive
     * watching fires no click/scroll to recover with — content
     * events are ignored when foreground state is stale, so the
     * gate never appears. Once a second, ask the system which
     * application window is actually active (getWindows); if it
     * proves YouTube is in front and our state does not know,
     * treat it as a genuine entry. Instagram is deliberately
     * untouched: this only ever acts on YouTube proof, and is a
     * no-op when state is already correct.
     */

    /**
     * Foreground application package per getWindows(), or null.
     * Arbiter when event-driven foreground state disagrees with
     * reality (YouTube secondary/PiP/system window events).
     */
    private String pickForegroundFromWindows() {
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null) return null;
            List<ForegroundPicker.Win> snapshot =
                    new ArrayList<>(windows.size());
            for (AccessibilityWindowInfo w : windows) {
                if (w == null) continue;
                String pkg = null;
                AccessibilityNodeInfo root = null;
                try {
                    root = w.getRoot();
                    if (root != null && root.getPackageName() != null) {
                        pkg = root.getPackageName().toString();
                    }
                } catch (Exception ignored) {}
                if (root != null) {
                    try { root.recycle(); } catch (Exception ignored) {}
                }
                boolean pip = false;
                try { pip = w.isInPictureInPictureMode(); }
                catch (Exception ignored) {}
                snapshot.add(new ForegroundPicker.Win(pkg, w.getType(),
                        w.isActive(), w.isFocused(), w.getLayer(), pip));
                try { w.recycle(); } catch (Exception ignored) {}
            }
            lastPipPkg = ForegroundPicker.pipPackage(snapshot);
            return ForegroundPicker.pick(snapshot, getPackageName());
        } catch (Exception ignored) {
            return null; // must never crash the gate
        }
    }

    private void guardedForegroundFallback(long now) {
        String picked = pickForegroundFromWindows();
        // ---- PiP enforcement (either guarded app) ----
        int pipApp = Prefs.appForPackage(lastPipPkg);
        if (pipApp >= 0) {
            int state = reconcile(pipApp);
            if (ForegroundPicker.pipWatchAllowed(state)) {
                // Watching inside a session: clock keeps running.
                prefs.resumeSession(pipApp, now);
                if (overlayKind == OVERLAY_PIP_BLOCK) dismissOverlay();
            } else {
                // After session end / during block / no session:
                // PiP must not be a bypass. Try to close it via
                // its own close control; cover it until it is gone.
                if (now - lastPipCloseAttemptMs > 3_000) {
                    lastPipCloseAttemptMs = now;
                    closePipWindow(pipApp);
                }
                if (!(overlayKind == OVERLAY_PIP_BLOCK
                        && overlayApp == pipApp)) {
                    showAppBlock(pipApp, true);
                } else {
                    updateAppBlockText(pipApp, now);
                }
            }
        } else if (overlayKind == OVERLAY_PIP_BLOCK) {
            dismissOverlay(); // PiP gone: cover comes down
        }
        if (picked == null) return;
        if (DEBUG_LOG) {
            Log.d("Gatekeeper", "windows pick=" + picked
                    + " known=" + foregroundPkg
                    + " pip=" + lastPipPkg
                    + " suppressed=" + overlaySuppressed);
        }
        // Genuine-leave proof: overlay up but windows prove a
        // DIFFERENT app is foreground. Dismiss — never linger.
        // (PiP block overlay is exempt: it lives over home.)
        if (overlayRoot != null && overlayApp >= 0
                && overlayKind != OVERLAY_PIP_BLOCK
                && !Prefs.APP_PACKAGES[overlayApp].equals(picked)) {
            int wasApp = overlayApp;
            foregroundPkg = picked;
            lastForegroundAtMs = now;
            overlaySuppressed = false;
            onLeaveApp(wasApp);
            return;
        }
        int app = Prefs.appForPackage(picked);
        if (app < 0) return;
        if (overlayRoot == null
                || now - overlayShownAtMs
                        <= ForegroundPicker.TRANSIENT_WINDOW_MS) {
            lastConfirmAtMs = now;
        }
        if (ForegroundPicker.isGuardedEntry(picked, foregroundPkg)) {
            int leaving = foregroundPkg == null ? -1
                    : Prefs.appForPackage(foregroundPkg);
            foregroundPkg = picked;
            lastForegroundAtMs = now;
            overlaySuppressed = false;
            if (leaving >= 0 && leaving != app) {
                onLeaveApp(leaving);
            } else if (overlayRoot != null && overlayApp != app
                    && overlayKind != OVERLAY_PIP_BLOCK) {
                dismissOverlay();
            }
            onEnterApp(app);
            return;
        }
        // Already known foreground: paused session resumes, and
        // with no session the gate/block must be showing. This
        // now covers Instagram too (passive watching after a
        // dropped return event previously left its timer paused).
        appForeground[app] = true;
        if (prefs.hasSession(app)) {
            prefs.resumeSession(app, now);
        } else if (overlayRoot == null) {
            if (overlaySuppressed
                    && now - overlaySuppressedAtMs > 10_000) {
                overlaySuppressed = false;
            }
            if (!overlaySuppressed) ensureOverlay(app);
        }
    }

    /**
     * Best-effort close of a guarded app's PiP window via its own
     * close/dismiss control (content description only, never
     * text). Returns true if a click was performed. If the system
     * exposes no such control, the PiP block overlay covers the
     * window until the user dismisses it — no trap either way.
     */
    private boolean closePipWindow(int app) {
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null) return false;
            for (AccessibilityWindowInfo w : windows) {
                if (w == null) continue;
                AccessibilityNodeInfo root = null;
                try {
                    if (!w.isInPictureInPictureMode()) continue;
                    root = w.getRoot();
                    if (root == null || root.getPackageName() == null
                            || !Prefs.APP_PACKAGES[app].equals(
                                    root.getPackageName().toString())) {
                        continue;
                    }
                    if (clickCloseNode(root, 0, new int[]{0})) {
                        return true;
                    }
                } catch (Exception ignored) {
                } finally {
                    if (root != null) {
                        try { root.recycle(); } catch (Exception ignored) {}
                    }
                    try { w.recycle(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean clickCloseNode(AccessibilityNodeInfo node,
                                   int depth, int[] budget) {
        if (node == null || depth > 8 || budget[0]++ > 200) return false;
        try {
            CharSequence desc = node.getContentDescription();
            String d = desc == null ? ""
                    : desc.toString().toLowerCase(java.util.Locale.US);
            if ((d.contains("close") || d.contains("dismiss"))
                    && node.isClickable()) {
                return node.performAction(
                        AccessibilityNodeInfo.ACTION_CLICK);
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                boolean done = clickCloseNode(child, depth + 1, budget);
                try { child.recycle(); } catch (Exception ignored) {}
                if (done) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void goHome() {
        if (overlayKind == OVERLAY_PIP_BLOCK && overlayApp >= 0) {
            closePipWindow(overlayApp);
        }
        leaveViaGlobal(GLOBAL_ACTION_HOME);
    }

    /**
     * Leave the guarded app via a system global action (HOME /
     * RECENTS): overlay down first, suppression so the ticker
     * cannot instantly re-show it from stale foreground info.
     * Session/block state is untouched; re-opening the app
     * re-shows the gate/block.
     */
    private void leaveViaGlobal(final int action) {
        overlaySuppressed = true;
        overlaySuppressedAtMs = System.currentTimeMillis();
        final String wasPkg = foregroundPkg;
        dismissOverlay(); // first: even if it fails, he is not trapped
        if (!performGlobalAction(action)) {
            handler.postDelayed(() -> performGlobalAction(action), 300);
        }
        // If no leaving event arrives (OEM dropped it), forget the
        // stale foreground so re-opening the app is a genuine
        // transition and the gate shows — YouTube consistency.
        handler.postDelayed(() -> {
            if (wasPkg != null && wasPkg.equals(foregroundPkg)
                    && overlaySuppressed) {
                int app = Prefs.appForPackage(wasPkg);
                if (app >= 0) onLeaveApp(app);
                foregroundPkg = null;
            }
        }, 1_500);
    }

    static String durationLabel(int minutes) {
        if (minutes == 60) return "1 hour";
        if (minutes % 60 == 0) return (minutes / 60) + " hours";
        return minutes + " minutes";
    }

    static String mmss(long ms) {
        long sec = Math.max(0, (ms + 999) / 1000);
        if (sec >= 3600) {
            return String.format(Locale.US, "%d:%02d:%02d",
                    sec / 3600, (sec % 3600) / 60, sec % 60);
        }
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    // ------------------------------------------------------------------
    // Overlay plumbing
    // ------------------------------------------------------------------
    /**
     * Overlay root: finger-glow background, interaction tracking for
     * the watchdog, and the guaranteed escape hatch — long-press
     * (2s) any corner dismisses the overlay and goes home, whatever
     * else has gone wrong. Escape never touches block/session state;
     * re-opening the app re-shows the gate/popup.
     */
    private final class OverlayRoot extends FrameLayout {
        final Views.AnimatedBackground bg;
        ScrollView contentScroll;
        private float downX, downY;
        private final Runnable escapeRunnable = () -> escapeHatch();
        private final Runnable escapeHintRunnable = () ->
                Toast.makeText(GateService.this,
                        "Keep holding to exit…", Toast.LENGTH_SHORT).show();

        OverlayRoot(Context c, Ui.Theme theme) {
            super(c);
            // Opaque backstop (1.6): even before the animated
            // background's first frame, no edge of the window
            // can let the guarded app bleed through.
            setBackgroundColor(Color.rgb(10, 8, 22));
            bg = new Views.AnimatedBackground(c, theme);
            addView(bg, new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            // Deliberately NOT focusable: the window must never steal
            // key/navigation handling from the system.
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN: {
                    lastInteractionAtMs = System.currentTimeMillis();
                    downX = ev.getX();
                    downY = ev.getY();
                    int cornerPx = Ui.dp(GateService.this,
                            OverlaySafety.ESCAPE_CORNER_DP);
                    if (OverlaySafety.isEscapeCorner(ev.getX(), ev.getY(),
                            getWidth(), getHeight(), cornerPx)) {
                        handler.postDelayed(escapeHintRunnable, 700);
                        handler.postDelayed(escapeRunnable,
                                OverlaySafety.ESCAPE_LONG_PRESS_MS);
                    }
                    bg.setTouch(ev.getX(), ev.getY());
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    lastInteractionAtMs = System.currentTimeMillis();
                    if (Math.abs(ev.getX() - downX)
                                    > Ui.dp(GateService.this, 24)
                            || Math.abs(ev.getY() - downY)
                                    > Ui.dp(GateService.this, 24)) {
                        cancelEscape();
                    }
                    bg.setTouch(ev.getX(), ev.getY());
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    bg.clearTouch();
                    cancelEscape();
                    break;
                }
                default:
                    break;
            }
            return super.dispatchTouchEvent(ev);
        }

        private void cancelEscape() {
            handler.removeCallbacks(escapeRunnable);
            handler.removeCallbacks(escapeHintRunnable);
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelEscape();
            super.onDetachedFromWindow();
        }
    }

    /** Escape hatch: overlay down + home, state untouched. */
    private void escapeHatch() {
        goHome();
    }

    private OverlayRoot newOverlayRoot(int app) {
        return new OverlayRoot(this, Ui.themeFor(app));
    }

    private LinearLayout overlayContent(OverlayRoot root) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(this, 26);
        col.setPadding(pad, pad, pad, pad);
        // Scrollable content: in landscape, on small screens, or
        // with large font scaling the gate is taller than the
        // window — START / Go home must always be reachable by
        // scrolling, never clipped off-screen. fillViewport keeps
        // the centered look when everything fits.
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.addView(col, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        root.contentScroll = scroll;
        return col;
    }

    /**
     * Window params, simple and native like Instagram (1.4),
     * coverage-accurate (1.6): the overlay fills the whole
     * allowed area EXACTLY — full width, status bar bottom
     * edge to nav bar top edge — with zero slivers of the
     * guarded app showing inside it. Three over-subtraction
     * sources removed after Ronnie's screenshot:
     *  - displayCutout is NOT in the inset union: a cutout
     *    inset taller than the status bar shrank the window
     *    below the bar edge, leaving a gap. The bars alone
     *    define the allowed area, like a normal app window.
     *  - maximum-metrics bounds are cross-checked against
     *    the real display size (resolveScreenSize): bounds
     *    that already exclude the bars must not have the
     *    insets subtracted a second time.
     *  - FLAG_LAYOUT_NO_LIMITS stops WindowManager clamping
     *    or shifting the window to its display frame; x/y/
     *    width/height land exactly as computed.
     * The nav bar area itself stays system-owned, so nav
     * keys are visible and work natively. No immersive
     * flags, no touch mapping, no swipe drama.
     *
     * FLAG_NOT_FOCUSABLE: we never steal keys; BACK is
     * handled by the service's onKeyEvent. Corner escape,
     * watchdog and dismissal are unchanged.
     */
    private WindowManager.LayoutParams overlayParams() {
        int screenW = 0, screenH = 0;
        int insetL = 0, insetT = 0, insetR = 0, insetB = 0;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowMetrics metrics = wm.getMaximumWindowMetrics();
                Rect bounds = metrics.getBounds();
                android.graphics.Insets insets = metrics.getWindowInsets()
                        .getInsetsIgnoringVisibility(
                                WindowInsets.Type.statusBars()
                                        | WindowInsets.Type.navigationBars());
                int realW = 0, realH = 0;
                try {
                    DisplayMetrics dm = new DisplayMetrics();
                    wm.getDefaultDisplay().getRealMetrics(dm);
                    realW = dm.widthPixels;
                    realH = dm.heightPixels;
                } catch (Exception ignored) {}
                int[] size = OverlaySafety.resolveScreenSize(
                        bounds.width(), bounds.height(), realW, realH);
                screenW = size[0];
                screenH = size[1];
                insetL = insets.left;
                insetT = insets.top;
                insetR = insets.right;
                insetB = insets.bottom;
            }
        } catch (Exception ignored) {}
        if (screenW <= 0 || screenH <= 0) {
            // Android 8-10 (API 26-29): display size plus the
            // system bar dimens, exactly as reported.
            // getDefaultDisplay/getRealMetrics are the correct
            // APIs there; newer versions use the metrics above.
            if (Build.VERSION.SDK_INT < 30) {
                try {
                    DisplayMetrics dm = new DisplayMetrics();
                    wm.getDefaultDisplay().getRealMetrics(dm);
                    screenW = dm.widthPixels;
                    screenH = dm.heightPixels;
                } catch (Exception ignored) {}
            }
            insetT = systemDimen("status_bar_height");
            if (screenW > screenH && screenH > 0) {
                // Landscape: nav bar sits on a screen edge.
                // Rotation says which one; its thickness is the
                // system navigation_bar_height dimen.
                int side = systemDimen("navigation_bar_height");
                int rotation = android.view.Surface.ROTATION_90;
                try {
                    rotation = wm.getDefaultDisplay().getRotation();
                } catch (Exception ignored) {}
                if (rotation == android.view.Surface.ROTATION_270) {
                    insetL = side;
                } else {
                    insetR = side;
                }
            } else {
                insetB = systemDimen("navigation_bar_height");
            }
        }
        if (screenW <= 0 || screenH <= 0) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            screenW = dm.widthPixels;
            screenH = dm.heightPixels;
        }
        int[] b = OverlaySafety.computeBounds(screenW, screenH,
                insetL, insetT, insetR, insetB);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                b[2], b[3],
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.START;
        p.x = b[0];
        p.y = b[1];
        lastParamsSig = screenW + "x" + screenH + ":"
                + b[0] + "," + b[1] + "," + b[2] + "," + b[3];
        return p;
    }

    /**
     * Rotation / bar change while the overlay is up: recompute
     * bounds on the watchdog tick and re-apply only if they
     * changed, so the window always ends exactly at the real
     * bar edges even if no configuration callback reaches the
     * service. If re-applying fails, dismiss — never leave
     * stale bounds covering the nav bar.
     */
    private void refreshOverlayParamsIfChanged() {
        if (overlayRoot == null || wm == null) return;
        String before = lastParamsSig;
        WindowManager.LayoutParams p = overlayParams();
        if (!lastParamsSig.equals(before)) {
            try {
                wm.updateViewLayout(overlayRoot, p);
            } catch (Exception ignored) { dismissOverlay(); }
        }
    }

    private int systemDimen(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private void showOverlay(OverlayRoot root, int app, int kind) {
        showOverlay(root, app, kind, false);
    }

    private void showOverlay(OverlayRoot root, int app, int kind,
                             boolean overPip) {
        // Last-moment re-confirmation: never show over another app,
        // the launcher, recents, or the home screen. If the app is
        // not provably in front, any existing overlay comes down too
        // — fail-safe is always no overlay. Sole exception: the PiP
        // block, which must cover a PiP window floating over home.
        if (!overPip && (overlaySuppressed || !isForeground(app))) {
            dismissOverlay();
            return;
        }
        dismissOverlay();
        overlayRoot = root;
        overlayApp = app;
        overlayKind = kind;
        overlayShownAtMs = System.currentTimeMillis();
        lastInteractionAtMs = overlayShownAtMs;
        try {
            wm.addView(root, overlayParams());
        } catch (Exception e) {
            // Never leave phantom overlay state behind: a failed
            // addView must not block future gates or fake a trap.
            overlayRoot = null;
            overlayApp = -1;
            overlayKind = OVERLAY_NONE;
            blockBody = null;
            gateScrollSub = null;
            gateRefresh = null;
                return;
        }
        // Grand staggered entrance: content children rise in sequence.
        View content = root.getChildAt(1);
        if (content instanceof ScrollView
                && ((ScrollView) content).getChildAt(0)
                        instanceof LinearLayout) {
            LinearLayout col = (LinearLayout)
                    ((ScrollView) content).getChildAt(0);
            for (int i = 0; i < col.getChildCount(); i++) {
                View child = col.getChildAt(i);
                child.setAlpha(0f);
                child.setTranslationY(Ui.dp(this, 56));
                child.animate().alpha(1f).translationY(0f)
                        .setStartDelay(90L + i * 85L)
                        .setDuration(520)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            }
        }
    }

    private void dismissOverlay() {
        if (overlayRoot != null && wm != null) {
            try { wm.removeView(overlayRoot); } catch (Exception ignored) {}
        }
        overlayRoot = null;
        overlayApp = -1;
        overlayKind = OVERLAY_NONE;
        blockBody = null;
        gateScrollSub = null;
        gateRefresh = null;
    }

    private TextView bigButton(String label, Ui.Theme theme) {
        TextView b = Ui.text(this, label, 19, Ui.TEXT, true);
        Ui.center(b);
        b.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 18));
        b.setBackground(Ui.gradient(
                new int[]{theme.primary, theme.secondary}, 26, this));
        return b;
    }

    private void setEnabled(TextView b, boolean enabled) {
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1f : 0.45f);
    }

    /** Whole minutes for display, rounded, never above the cap. */
    static int displayMin(long ms, long capMs) {
        long m = Math.round(ms / 60_000f);
        long cap = Math.round(capMs / 60_000f);
        return (int) Math.max(0, Math.min(cap, m));
    }

    /** Scrolling card subtitle. */
    String scrollCardSub(int app, long nowMs) {
        if (prefs.scrollCapMin(app) == 0) return "Scrolling off";
        if (prefs.scrollCapReached(app, nowMs)) return "Blocked for today";
        return Prefs.SHORT_FORM_NAME[app];
    }

    /** The one small status line on the gate. */
    String statusLine(int app, long nowMs) {
        int capMin = prefs.scrollCapMin(app);
        if (capMin == 0) {
            return Prefs.SHORT_FORM_NAME[app] + " off";
        }
        if (prefs.scrollCapReached(app, nowMs)) {
            return Prefs.SHORT_FORM_NAME[app] + " blocked for today";
        }
        long capMs = capMin * 60_000L;
        return Prefs.SHORT_FORM_NAME[app] + " today: "
                + displayMin(prefs.scrollUsedTodayMs(app, nowMs), capMs)
                + "/" + capMin + " min";
    }

    /** Plain-words whole-app block popup. */
    String appBlockText(int app, long nowMs) {
        return Prefs.APP_NAMES[app]
                + " is blocked for " + Prefs.APP_BLOCK_MIN
                        + " minutes.\nBack in "
                + mmss(prefs.appBlockRemainingMs(app, nowMs)) + ".";
    }

    private void updateAppBlockText(int app, long nowMs) {
        if (blockBody != null) {
            blockBody.setText(appBlockText(app, nowMs));
        }
    }

    /** Plain-words reason on the Reels/Shorts blocked popup. */
    String reelsBlockText(int app, long nowMs) {
        if (prefs.scrollCapMin(app) == 0) {
            return "Scrolling is off.\n"
                    + Prefs.SHORT_FORM_NAME[app]
                    + " stay blocked. Change it in Gatekeeper.";
        }
        if (prefs.scrollCapReached(app, nowMs)) {
            return prefs.scrollCapMin(app)
                    + " minutes of scrolling done today.\n"
                    + Prefs.SHORT_FORM_NAME[app]
                    + " are blocked till tomorrow.";
        }
        if (prefs.hasSession(app)) {
            int intention = prefs.sessionIntention(app);
            return "You came here to "
                    + (app == Prefs.APP_YOUTUBE
                            ? (intention == Prefs.INTENT_FIRST
                                    ? "watch something specific."
                                    : "learn something.")
                            : (intention == Prefs.INTENT_FIRST
                                    ? "message."
                                    : "create."))
                    + "\n" + Prefs.SHORT_FORM_NAME[app]
                    + " only open when you pick scrolling.";
        }
        return Prefs.SHORT_FORM_NAME[app]
                + " only open when you pick scrolling.";
    }

    private void updateReelsBlockText(int app, long nowMs) {
        if (blockBody != null) {
            blockBody.setText(reelsBlockText(app, nowMs));
        }
    }

    // ------------------------------------------------------------------
    // The intention gate. Minimal: question, 3 choices, time chips
    // for every choice, START, one small status line.
    // ------------------------------------------------------------------
    private void showGate(final int app) {
        final Ui.Theme theme = Ui.themeFor(app);
        final long now = System.currentTimeMillis();
        OverlayRoot root = newOverlayRoot(app);
        LinearLayout col = overlayContent(root);

        col.addView(Ui.logoView(this, 48));
        TextView kicker = Ui.text(this, "G A T E K E E P E R", 13,
                Color.argb(200, 255, 255, 255), true);
        Ui.center(kicker);
        col.addView(kicker, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 6), 0, 0));

        TextView title = Ui.text(this, "What are you here for?",
                31, Ui.TEXT, true);
        Ui.center(title);
        title.setLineSpacing(0, 1.08f);
        col.addView(title, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 12), 0, 0));

        // Scrolling status line (1.1): hidden on Message/Story + Post/create
        // and Specific/Learn (people take "X/20 min" as a task);
        // shown only on the scrolling card, very translucent.
        // INVISIBLE (not GONE) keeps the layout from jumping
        // while swiping between cards. refreshStart sets it.
        final TextView status = Ui.text(this, statusLine(app, now),
                14, Color.argb(200, 255, 255, 255), true);
        status.setVisibility(View.INVISIBLE);
        Ui.center(status);
        col.addView(status, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 14), 0, Ui.dp(this, 14)));

        // Intention cards.
        View[] cards = new View[3];
        TextView scrollSubView = null;
        for (int i = 0; i < 3; i++) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(Ui.dp(this, 22), Ui.dp(this, 30),
                    Ui.dp(this, 22), Ui.dp(this, 30));
            card.setBackground(Ui.roundedStroke(
                    Color.rgb(18, 16, 31), theme.accents[i], 30, this));
            TextView emoji = Ui.text(this, Prefs.INTENT_EMOJI[app][i], 52, Ui.TEXT, false);
            Ui.center(emoji);
            card.addView(emoji);
            TextView label = Ui.text(this, Prefs.INTENT_LABEL[app][i], 22, Ui.TEXT, true);
            Ui.center(label);
            card.addView(label, Ui.margins(Ui.lp(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 12), 0, 0));
            boolean scrollUnavailable = i == Prefs.INTENT_SCROLL
                    && prefs.scrollCapReached(app, now);
            TextView sub = Ui.text(this, i == Prefs.INTENT_SCROLL
                    ? scrollCardSub(app, now)
                    : "No " + Prefs.SHORT_FORM_NAME[app], 14, Ui.MUTED, false);
            if (i == Prefs.INTENT_SCROLL) scrollSubView = sub;
            if (scrollUnavailable) card.setAlpha(0.5f);
            Ui.center(sub);
            card.addView(sub, Ui.margins(Ui.lp(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 6), 0, 0));
            cards[i] = card;
        }
        final Views.CardPager pager = new Views.CardPager(this, cards);
        col.addView(pager, Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 196)));

        // Dots.
        final LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        final TextView[] dotViews = new TextView[3];
        for (int i = 0; i < 3; i++) {
            dotViews[i] = Ui.text(this, "●", 11, Color.argb(90, 255, 255, 255), false);
            dotViews[i].setPadding(Ui.dp(this, 5), 0, Ui.dp(this, 5), 0);
            dots.addView(dotViews[i]);
        }
        col.addView(dots, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 4), 0, Ui.dp(this, 16)));

        // Time chips for EVERY choice: scrolling exactly
        // 5/10/15/20; Instagram real reasons 5/10/15/20/30,
        // YouTube real reasons up to 45. Six chip
        // views; refresh relabels/hides them per intention, and
        // each intention family remembers its own last pick.
        final int[] scrollMinutes = {prefs.lastMinutes(app)};
        final int[] realMinutes = {
                prefs.lastMinutes(app, Prefs.INTENT_FIRST)};
        final LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] chipViews =
                new TextView[Prefs.REAL_SESSION_OPTIONS_MIN.length];
        for (int i = 0; i < chipViews.length; i++) {
            TextView chip = Ui.text(this, "", 16, Ui.TEXT, true);
            Ui.center(chip);
            chip.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
            chipViews[i] = chip;
            LinearLayout.LayoutParams cp = Ui.lp(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) cp.leftMargin = Ui.dp(this, 8);
            chips.addView(chip, cp);
        }
        col.addView(chips);

        final TextView startBtn = bigButton("", theme);
        col.addView(startBtn, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 18), 0, 0));

        TextView neverMind = Ui.text(this, "Never mind", 16,
                Color.argb(220, 255, 255, 255), true);
        Ui.center(neverMind);
        neverMind.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        col.addView(neverMind);

        // Wiring. Every intention is timed. Scrolling chips are
        // capped by today's remaining scrolling budget and START
        // is off after the daily scrolling cap. Any time running
        // out imposes the 45-minute whole-app block.
        final Runnable refreshStart = () -> {
            int intention = pager.current();
            long refreshNow = System.currentTimeMillis();
            boolean scrolling = intention == Prefs.INTENT_SCROLL;
            float statusAlpha = Prefs.gateScrollStatusAlpha(
                    intention, prefs.scrollCapReached(app, refreshNow));
            status.setVisibility(statusAlpha > 0f
                    ? View.VISIBLE : View.INVISIBLE);
            status.setAlpha(statusAlpha);
            status.setText(statusAlpha > 0f
                    ? statusLine(app, refreshNow) : "");
            int[] options = Prefs.optionsFor(app, intention);
            int[] selected = scrolling ? scrollMinutes : realMinutes;
            long allowedMs = prefs.maxSessionMs(app, intention, refreshNow);
            int allowedMin = (int) (allowedMs / 60_000);
            if (selected[0] > allowedMin && allowedMin > 0) {
                int best = options[0];
                for (int opt : options) {
                    if (opt <= allowedMin) best = opt;
                }
                selected[0] = best;
            }
            boolean canStart = allowedMs > 0;
            setEnabled(startBtn, canStart);
            startBtn.setText(canStart ? "START"
                    : prefs.appBlockActive(app, refreshNow)
                            ? Prefs.APP_NAMES[app].toUpperCase(Locale.US)
                                    + " BLOCKED"
                            : scrolling && prefs.scrollCapMin(app) == 0
                                    ? "SCROLLING OFF"
                                    : Prefs.SHORT_FORM_NAME[app]
                                            .toUpperCase(Locale.US)
                                            + " BLOCKED TODAY");
            for (int i = 0; i < 3; i++) {
                dotViews[i].setTextColor(i == intention
                        ? Color.WHITE : Color.argb(90, 255, 255, 255));
            }
            for (int i = 0; i < chipViews.length; i++) {
                if (i >= options.length) {
                    chipViews[i].setVisibility(View.GONE);
                    continue;
                }
                chipViews[i].setVisibility(View.VISIBLE);
                chipViews[i].setText(options[i] + "m");
                boolean chipAllowed = options[i] <= allowedMin;
                boolean sel = chipAllowed && options[i] == selected[0];
                chipViews[i].setEnabled(chipAllowed);
                chipViews[i].setAlpha(chipAllowed ? 1f : 0.35f);
                chipViews[i].setBackground(sel
                        ? Ui.gradient(new int[]{theme.primary, theme.secondary}, 16, this)
                        : Ui.roundedStroke(Color.rgb(24, 21, 42),
                                Color.argb(120, 255, 255, 255), 16, this));
                chipViews[i].setTextColor(sel ? Ui.TEXT
                        : Color.argb(200, 255, 255, 255));
            }
        };
        pager.setOnPage(index -> refreshStart.run());
        for (int i = 0; i < chipViews.length; i++) {
            final int index = i;
            Ui.springy(chipViews[i], v -> {
                if (!chipViews[index].isEnabled()) return;
                int intention = pager.current();
                int[] options = Prefs.optionsFor(app, intention);
                if (index >= options.length) return;
                if (intention == Prefs.INTENT_SCROLL) {
                    scrollMinutes[0] = options[index];
                } else {
                    realMinutes[0] = options[index];
                }
                refreshStart.run();
            });
        }
        Ui.springy(startBtn, v -> {
            int intention = pager.current();
            long startNow = System.currentTimeMillis();
            long allowedMs = prefs.maxSessionMs(app, intention, startNow);
            if (allowedMs <= 0) {
                refreshStart.run();
                return;
            }
            int chosenMin = intention == Prefs.INTENT_SCROLL
                    ? scrollMinutes[0] : realMinutes[0];
            long durationMs = Math.min(chosenMin * 60_000L, allowedMs);
            overlaySuppressed = false;
            if (prefs.startSessionMs(app, intention, durationMs, startNow)) {
                prefs.recordOpen(app, intention);
                prefs.recordLastChoice(app, intention, chosenMin);
                warnedForSessionStarted[app] = 0;
                sessionChosenAtMs[app] = startNow;
                enteredAtMs[app] = startNow;
                autoExitAttempts[app] = 0;
                dismissOverlay();
                // If the app restores him onto Reels/Shorts under a
                // real-reason choice, catch it fast and BACK out.
                handler.postDelayed(
                        () -> scheduleShortFormScanUrgent(app), 250);
                handler.postDelayed(
                        () -> scheduleShortFormScanUrgent(app), 1_000);
            } else {
                refreshStart.run();
            }
        });
        Ui.springy(neverMind, v -> {
            prefs.recordResisted(app);
            showCelebrate(app, "Nice one. 💪",
                    "Future-you says thanks.", this::goHome);
        });

        int preselect = prefs.lastIntention(app);
        if (preselect == Prefs.INTENT_SCROLL
                && prefs.scrollCapReached(app, now)) {
            preselect = Prefs.INTENT_FIRST;
        }
        pager.goTo(preselect, false);
        refreshStart.run();
        showOverlay(root, app, OVERLAY_GATE);
        // Publish live-update refs after showOverlay: its internal
        // dismiss of any previous overlay clears these fields.
        if (overlayKind == OVERLAY_GATE && overlayApp == app) {
            gateScrollSub = scrollSubView;
            gateRefresh = refreshStart;
        }
    }

    // ------------------------------------------------------------------
    // Block overlays. Whole-app block: after ANY session, Go home
    // only — no entry options. Reels/Shorts block: detected inside
    // a real-reason session (or at the daily scrolling cap), Go
    // back / Go home. Same nav-safe plumbing, same escape hatch.
    // ------------------------------------------------------------------
    private void showAppBlock(final int app, final boolean pip) {
        final Ui.Theme theme = Ui.themeFor(app);
        OverlayRoot root = newOverlayRoot(app);
        LinearLayout col = overlayContent(root);

        col.addView(Ui.logoView(this, 58));
        TextView title = Ui.text(this,
                Prefs.APP_NAMES[app] + " is blocked",
                34, Ui.TEXT, true);
        Ui.center(title);
        col.addView(title, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 16), 0, 0));

        long now = System.currentTimeMillis();
        TextView body = Ui.text(this, appBlockText(app, now), 18,
                Color.argb(235, 255, 255, 255), false);
        Ui.center(body);
        body.setLineSpacing(0, 1.35f);
        col.addView(body, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 16), 0, 0));

        TextView homeBtn = bigButton(
                pip ? "Close video" : "Go home", theme);
        Ui.springy(homeBtn, v -> goHome());
        col.addView(homeBtn, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 28), 0, 0));

        showOverlay(root, app,
                pip ? OVERLAY_PIP_BLOCK : OVERLAY_APP_BLOCK, pip);
        if ((overlayKind == OVERLAY_APP_BLOCK
                || overlayKind == OVERLAY_PIP_BLOCK)
                && overlayApp == app) {
            blockBody = body;
        }
    }

    private void showReelsBlock(final int app) {
        final Ui.Theme theme = Ui.themeFor(app);
        OverlayRoot root = newOverlayRoot(app);
        LinearLayout col = overlayContent(root);

        col.addView(Ui.logoView(this, 58));
        TextView title = Ui.text(this,
                Prefs.SHORT_FORM_NAME[app] + " are blocked",
                34, Ui.TEXT, true);
        Ui.center(title);
        col.addView(title, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 16), 0, 0));

        long now = System.currentTimeMillis();
        TextView body = Ui.text(this, reelsBlockText(app, now), 18,
                Color.argb(235, 255, 255, 255), false);
        Ui.center(body);
        body.setLineSpacing(0, 1.35f);
        col.addView(body, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 16), 0, 0));

        TextView backBtn = bigButton("Go back", theme);
        Ui.springy(backBtn, v -> goBackFromReels());
        col.addView(backBtn, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 28), 0, 0));

        TextView homeBtn = Ui.text(this, "Go home", 16,
                Color.argb(220, 255, 255, 255), true);
        Ui.center(homeBtn);
        homeBtn.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        Ui.springy(homeBtn, v -> goHome());
        col.addView(homeBtn);

        showOverlay(root, app, OVERLAY_REELS);
        if (overlayKind == OVERLAY_REELS && overlayApp == app) {
            blockBody = body;
        }
    }

    /**
     * Leave the Reels/Shorts surface without leaving the app:
     * overlay down first (never trapped), then a system BACK.
     * Suppressed briefly so it doesn't instantly re-show while
     * the back navigation settles; if he is still in Reels/Shorts
     * after that, detection re-shows it.
     */
    private void goBackFromReels() {
        final int app = overlayApp;
        if (app >= 0) suppressReelsUntilMs[app] =
                System.currentTimeMillis() + 2_500;
        dismissOverlay();
        if (app >= 0) {
            // If he is still in Reels/Shorts once back-navigation
            // settles, the popup returns.
            handler.postDelayed(() -> scheduleShortFormScan(app), 2_600);
        }
        if (!performGlobalAction(GLOBAL_ACTION_BACK)) {
            handler.postDelayed(
                    () -> performGlobalAction(GLOBAL_ACTION_BACK), 300);
        }
    }

    // ------------------------------------------------------------------
    // Confetti celebration (resisted the gate / block ended).
    // ------------------------------------------------------------------
    private void showCelebrate(final int app, String headline, String sub,
                               final Runnable after) {
        final Ui.Theme theme = Ui.themeFor(app);
        OverlayRoot root = newOverlayRoot(app);
        LinearLayout col = overlayContent(root);

        TextView title = Ui.text(this, headline, 36, Ui.TEXT, true);
        Ui.center(title);
        col.addView(title);

        TextView subText = Ui.text(this, sub, 17,
                Color.argb(225, 255, 255, 255), false);
        Ui.center(subText);
        col.addView(subText, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT), 0, Ui.dp(this, 12), 0, 0));

        Views.ConfettiView confetti = new Views.ConfettiView(this);
        root.addView(confetti, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        showOverlay(root, app, OVERLAY_CELEBRATE);
        if (overlayKind != OVERLAY_CELEBRATE) return; // not shown
        confetti.burst(after);
        // Hard timeout: a celebration must never linger, even if the
        // confetti animation never draws (window not laid out, OEM
        // quirk). Token-guarded so it can't kill a later overlay.
        final int token = ++celebrateToken;
        handler.postDelayed(() -> {
            if (token == celebrateToken
                    && overlayKind == OVERLAY_CELEBRATE
                    && overlayApp == app) {
                dismissOverlay();
                after.run();
            }
        }, 2_500);
    }
}
