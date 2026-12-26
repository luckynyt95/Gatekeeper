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
import android.provider.Settings;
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
 * Rules (deliberately simple):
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

    private static final int OVERLAY_NONE =
            OverlaySafety.OVERLAY_NONE;
    private static final int OVERLAY_GATE =
            OverlaySafety.OVERLAY_GATE;
    private static final int OVERLAY_CELEBRATE =
            OverlaySafety.OVERLAY_CELEBRATE;
    private static final int OVERLAY_REELS =
            OverlaySafety.OVERLAY_REELS;
    private static final int OVERLAY_APP_BLOCK =
            OverlaySafety.OVERLAY_APP_BLOCK;
    private static final int OVERLAY_SEARCH =
            OverlaySafety.OVERLAY_SEARCH;

    /** Flip to true for on-device diagnosis; never user-facing. */
    private static final boolean DEBUG_LOG = false;

    private WindowManager wm;
    private Prefs prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Unlock recovery: some phones freeze/kill this service
    // on screen lock and never send a fresh app-open event after
    // unlock. On screen-on / user-present, re-check the real
    // foreground app for BOTH guarded apps and resume state.
    private boolean unlockReceiverRegistered;
    private final BroadcastReceiver unlockReceiver =
            new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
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
    // Non-touchable translucent scrims over status/nav bar strips
    // (keys below overlay windows stay visible, gestures pass).
    private final java.util.List<View> barScrims = new ArrayList<>();
    private int lastScreenW, lastScreenH;
    private int lastInsetL, lastInsetT, lastInsetR, lastInsetB;
    private int[] lastMainBounds; // popup rect; scrims tile rest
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
    // Last explicit Reels/Shorts tab (or Reel) tap per app.
    // Auto-exit (BACK out of a restored viewer) must never
    // swallow a deliberate tap: that tap gets the block at once.
    private final long[] explicitShortFormTapAtMs =
            new long[Prefs.APP_COUNT];
    // Throttled structure scans (see scheduleShortFormScan).
    private int pendingScanApp = -1;
    private long pendingScanAtMs = Long.MAX_VALUE;
    private final long[] lastScanAtMs = new long[Prefs.APP_COUNT];
    // Instagram Search/Explore cover state, from the latest
    // structure scan: cover the grid below the search bar in
    // non-scrolling sessions; typing and results stay usable.
    private boolean searchGridActive;
    private boolean searchSurfaceActive;
    private boolean searchContinueActive;
    private boolean searchFocusedActive;
    private boolean searchResultsActive;
    private boolean searchResultsContentActive;
    private long lastAccountsTapAtMs;
    private float searchCoverTopFracState;
    private long searchContinueAtMs;
    private TextView searchContinueButton;
    private View fadingRoot; // fade-out in progress, non-touchable
    private TextView searchBodyText;

    private void resetSearchState() {
        searchGridActive = false;
        searchSurfaceActive = false;
        searchContinueActive = false;
        searchFocusedActive = false;
        searchResultsActive = false;
        searchResultsContentActive = false;
        lastAccountsTapAtMs = 0;
        searchCoverTopFracState = 0f;
        searchContinueAtMs = 0;
    }

    private boolean shouldCoverSearchNow() {
        // Account-only results stay open; a submitted-results
        // post/Reel grid is covered below the account row, and
        // the Continue grace never delays that cover.
        return OverlaySafety.shouldCoverSearch(searchGridActive,
                searchContinueActive
                        && !searchResultsContentActive,
                searchFocusedActive,
                searchResultsActive
                        && !searchResultsContentActive,
                System.currentTimeMillis() - searchContinueAtMs);
    }
    private float searchBarBottomFrac = -1;
    private float searchNavTopFrac = -1;
    private float overlayTopFrac;    // 0 = full height
    private float overlayBottomFrac = 1f;

    private final Runnable scanRunnable = () -> {
        int app = pendingScanApp;
        pendingScanApp = -1;
        pendingScanAtMs = Long.MAX_VALUE;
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
                // detection is blind (a past detection bug).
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
                        | AccessibilityEvent.TYPE_VIEW_SELECTED
                        | AccessibilityEvent.TYPE_VIEW_FOCUSED
                        | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED;
                info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
                info.notificationTimeout = 0;
                setServiceInfo(info);
            }
        } catch (Exception ignored) {}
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
     * System BACK while any popup is up does exactly what that
     * popup's exit button does (OverlaySafety.backActionForOverlay):
     * Reels/Search popups go back inside the app, same as their
     * "Go back" button; gate/block popups go home, same as their
     * "Go home" button — backing into the app there would bypass
     * the gate / 45-minute block. Only BACK is intercepted; Home
     * and Recents are never touched and stay native, and the
     * overlay never covers the system navigation bar. Acts on
     * key-down (first press only) so button and gesture navigation
     * both respond instantly on every OEM. No overlay = keys
     * untouched. If key filtering ever fails on a device, BACK
     * falls through to the guarded app, which exits/navigates and
     * the resulting foreground change dismisses the overlay —
     * never a trap.
     */
    @Override
    public boolean onKeyEvent(KeyEvent event) {
        if (overlayRoot != null
                && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getRepeatCount() == 0) {
                if (OverlaySafety.backActionForOverlay(overlayKind)
                        == OverlaySafety.BACK_GO_BACK_IN_APP) {
                    goBackFromReels();
                } else {
                    goHome();
                }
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
                // Entering Search / leaving Reels lands here:
                // no debounce, the popup must match at once.
                if (app == Prefs.APP_INSTAGRAM
                        && !shortFormAllowed(app,
                                lastConfirmAtMs)) {
                    scheduleShortFormScanUrgent(app);
                } else {
                    scheduleShortFormScan(app);
                }
            }
            return;
        }
        if (type == AccessibilityEvent.TYPE_VIEW_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_SCROLLED
                || type == AccessibilityEvent.TYPE_VIEW_SELECTED
                || type == AccessibilityEvent.TYPE_VIEW_FOCUSED
                || type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            // Tab selection (Reels/Shorts tab tapped) is a strong
            // navigation signal: foreground proof + urgent scan.
            onInteractionEvent(pkg, cls, event);
            if (type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED) {
                // A long-press may open the small preview window,
                // which animates in after the event. It is ONLY a
                // scan trigger: the same state-based detector runs
                // with the same evidence bar as every other scan,
                // so a hold can never cause a block by itself and
                // scrolling the feed afterwards cannot inherit a
                // lowered threshold.
                final int app = Prefs.appForPackage(pkg);
                if (app == Prefs.APP_INSTAGRAM
                        && !shortFormAllowed(app,
                                System.currentTimeMillis())) {
                    for (long delay : new long[]{80, 250, 600, 1_200}) {
                        handler.postDelayed(() -> {
                            lastScanAtMs[app] = 0;
                            scheduleShortFormScanUrgent(app);
                        }, delay);
                    }
                }
            }
            return;
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;

        // Mini-player window over the home screen: never "app in
        // front", and it means the app was left. Record a sentinel
        // foreground so re-opening the app is a genuine transition
        // (gate shows) instead of a "duplicate" event swallowed by
        // stale state.
        if (cls.contains("PictureInPicture")) {
            int miniApp = Prefs.appForPackage(pkg);
            // The mini-player class can also fire while the main
            // window is still foreground (window churn as the gate
            // appears). If getWindows() proves the app is still in
            // front, this is not leaving.
            if (miniApp >= 0 && pkg.equals(foregroundPkg)
                    && pkg.equals(pickForegroundFromWindows())) {
                lastConfirmAtMs = System.currentTimeMillis();
                return;
            }
            if (miniApp >= 0 && pkg.equals(foregroundPkg)) {
                onLeaveApp(miniApp);
                foregroundPkg = "mini:" + pkg;
                lastForegroundAtMs = System.currentTimeMillis();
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
                if (!overlaySuppressed) {
                    ensureOverlay(entering);
                    scheduleShortFormScanUrgent(entering);
                }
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
    private void onInteractionEvent(String pkg, String cls,
            AccessibilityEvent event) {
        int app = Prefs.appForPackage(pkg);
        if (app >= 0) {
            lastConfirmAtMs = System.currentTimeMillis();
            updateShortForm(app, cls, false);
            // Pre-emptive tab handling: the click/selection
            // event's source node names the bottom-nav tab
            // before the transition finishes. Matching the
            // popup here is same-frame; waiting for structure
            // scans of a moving surface took seconds on device
            // (Reels watchable, Search cover late).
            int evType = event == null ? -1 : event.getEventType();
            if ((evType == AccessibilityEvent.TYPE_VIEW_CLICKED
                    || evType
                            == AccessibilityEvent.TYPE_VIEW_SELECTED)
                    && !overlaySuppressed
                    && pkg.equals(foregroundPkg)) {
                int tab = tabActionFromEvent(app, event);
                if (tab == OverlaySafety.TAB_SHORT_FORM) {
                    explicitShortFormTapAtMs[app] =
                            lastConfirmAtMs;
                    if (prefs.hasSession(app)
                            && !shortFormAllowed(app,
                                    lastConfirmAtMs)) {
                        shortForm[app] = true;
                        suppressReelsUntilMs[app] = 0;
                        ensureOverlay(app);
                    }
                } else if (tab == OverlaySafety.TAB_SEARCH
                        && app == Prefs.APP_INSTAGRAM) {
                    if (prefs.hasSession(app)
                            && !shortFormAllowed(app,
                                    lastConfirmAtMs)) {
                        searchGridActive = true;
                        searchSurfaceActive = true;
                        searchFocusedActive = false;
                        searchResultsActive = false;
                        searchResultsContentActive = false;
                        searchCoverTopFracState = 0f;
                        searchContinueActive = false;
                        searchContinueAtMs = 0;
                        shortForm[app] = false;
                        ensureOverlay(app);
                    }
                } else if (tab == OverlaySafety.TAB_ALLOWED
                        && overlayApp == app
                        && (overlayKind == OVERLAY_REELS
                                || overlayKind == OVERLAY_SEARCH)) {
                    shortForm[app] = false;
                    if (app == Prefs.APP_INSTAGRAM) {
                        resetSearchState();
                    }
                    dismissOverlaySmooth();
                }
            }
            // Every tap/scroll/tab-select inside IG/YT while
            // Reels/Shorts are not allowed gets a fast re-check:
            // entering the viewer must be caught immediately.
            if (shortFormAllowed(app, lastConfirmAtMs)) {
                scheduleShortFormScan(app);
            } else {
                scheduleShortFormScanUrgent(app);
            }
            // A stale short-form belief alone never pops the
            // blocker on a tap (tapping Search after Reels did
            // exactly that): the urgent scan above is the arbiter
            // and shows the popup only on a fresh verdict.
            if (overlaySuppressed || !pkg.equals(foregroundPkg)) {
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
            "searchfragment", "explorefragment", "discoverfragment",
            "exploreactivity", "discoveractivity",
            "settingsactivity", "browseractivity",
            // Profile/channel surfaces (v4.1): browsing a profile
            // or channel is never Reels/Shorts, whatever markers
            // its grid carries.
            "profilefragment", "userprofile", "channelfragment",
            "channelactivity", "browsechannel",
            // Preview/peek surfaces are decided by the state scan,
            // never by a class-name hint.
            "preview", "peek",
    };

    /** Structural tab classification from an event's source. */
    private int tabActionFromEvent(int app,
                                   AccessibilityEvent event) {
        AccessibilityNodeInfo src = null;
        try {
            src = event.getSource();
            if (src == null) return OverlaySafety.TAB_NONE;
            String id = src.getViewIdResourceName();
            CharSequence descCs = src.getContentDescription();
            String desc = descCs == null ? ""
                    : descCs.toString();
            // Only structural descriptions are even compared;
            // nothing is stored.
            return OverlaySafety.tabActionForTap(app, id, desc);
        } catch (Exception ignored) {
            return OverlaySafety.TAB_NONE;
        } finally {
            if (src != null) {
                try { src.recycle(); } catch (Exception ignored) {}
            }
        }
    }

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
        // Interaction events carry view class names (a clips_* view
        // tapped/scrolled in the feed is not the viewer): they
        // never set or clear short-form presence. Only window
        // surfaces do, and the structure scan is the arbiter.
        if (!windowState) return;
        String c = cls.toLowerCase(Locale.US);
        if (windowState) {
            // Known non-short surfaces win first: a profile/channel
            // class must clear, never set, short-form presence.
            for (String hint : NON_SHORT_CLASS_HINTS) {
                if (c.contains(hint)) {
                    shortForm[app] = false;
                    // Nav-back out of Reels lands on a named
                    // surface (Search/profile/feed/DM): the popup
                    // comes down NOW, not after the next scan.
                    // Generic main/home classes are excluded —
                    // they churn under the viewer itself.
                    if (overlayKind == OVERLAY_REELS
                            && overlayApp == app
                            && (c.contains("search")
                                    || c.contains("explore")
                                    || c.contains("discover")
                                    || c.contains("profile")
                                    || c.contains("directinbox"))) {
                        dismissOverlaySmooth();
                        lastScanAtMs[app] = 0;
                        scheduleShortFormScanUrgent(app);
                    }
                    return;
                }
            }
        }
        if (isShortFormClass(app, cls)) {
            // A class-name hint alone never sets short-form
            // belief: stale fragment classes fire during tab
            // transitions (Search included) and popped the
            // blocker before any scan. The structure scan is
            // the arbiter; the hint only makes it run now.
            scheduleShortFormScanUrgent(app);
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
     * bursts (video playing), so coalesce triggers — but never
     * postpone a pending scan. Rescheduling on every event let a
     * continuous burst starve detection indefinitely; the first
     * deadline always stands.
     */
    private void scheduleShortFormScan(int app) {
        scheduleShortFormScan(app, 30, 80);
    }

    /** Fast re-check after taps / gate START / tab selection. */
    private void scheduleShortFormScanUrgent(int app) {
        scheduleShortFormScan(app, 0, 50);
    }

    private void scheduleShortFormScan(int app, long debounceMs,
                                       long minIntervalMs) {
        if (overlayKind == OVERLAY_GATE
                || overlayKind == OVERLAY_CELEBRATE
                || overlayKind == OVERLAY_APP_BLOCK) {
            return; // covered already; scanning only adds lag
            // OVERLAY_SEARCH / OVERLAY_REELS still scan: leaving
            // Search or the viewer for an allowed surface must
            // drop the popup immediately, with no lag.
        }
        long now = System.currentTimeMillis();
        long sinceLast = now - lastScanAtMs[app];
        // While a Search/Reels popup is up, leaving must be seen
        // fast — but scanning on EVERY content-change burst with
        // no floor saturated the main thread and made the popup
        // animation/buttons lag. 90ms floor: tab taps dismiss
        // pre-emptively in the same frame anyway, and 90ms is
        // imperceptible for swipe/back landings.
        long delay = (overlayKind == OVERLAY_REELS
                || overlayKind == OVERLAY_SEARCH)
                ? OverlaySafety.scanDelayMs(0, 90, sinceLast)
                : OverlaySafety.scanDelayMs(debounceMs,
                        minIntervalMs, sinceLast);
        long at = now + delay;
        if (pendingScanApp == app && pendingScanAtMs <= at) {
            return; // earlier scan already queued; do not starve it
        }
        pendingScanApp = app;
        pendingScanAtMs = at;
        handler.removeCallbacks(scanRunnable);
        handler.postDelayed(scanRunnable, delay);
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
        // Scan EVERY application window of the guarded app, not
        // just the active/focused one: the Reel preview is a
        // separate small window over Search/Explore/feed and may
        // be neither active nor focused while its action menu is up,
        // and getRootInActiveWindow() can keep returning the grid
        // behind it — which is how Reel previews slipped past.
        // Other apps' windows are never inspected.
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
                                    && w.getType()
                                            == AccessibilityWindowInfo
                                                    .TYPE_APPLICATION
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
            boolean smallInconclusive = false;
            // Window geometry is part of the state: the preview
            // surface is a separate window materially smaller
            // than the screen; the feed/search/viewer window is
            // full-screen. The detector applies preview rules
            // only to small windows, so feed playback signals in
            // the full-screen window can never combine into a
            // false preview verdict.
            android.util.DisplayMetrics dm =
                    getResources().getDisplayMetrics();
            long screenArea = (long) dm.widthPixels * dm.heightPixels;
            java.util.Map<AccessibilityNodeInfo, Boolean> small =
                    new java.util.IdentityHashMap<>();
            for (AccessibilityNodeInfo root : roots) {
                android.graphics.Rect r = new android.graphics.Rect();
                try { root.getBoundsInScreen(r); }
                catch (Exception ignored) {}
                long area = (long) r.width() * r.height();
                boolean isSmall = screenArea > 0 && area > 0
                        && (area < screenArea * 0.85
                                || r.height() < dm.heightPixels * 0.9);
                small.put(root, isSmall);
            }
            // Smallest window first: the preview window is
            // checked before the full grid behind it, and a
            // positive verdict stops the scan entirely.
            java.util.Collections.sort(roots, (a, b) -> {
                android.graphics.Rect ra =
                        new android.graphics.Rect();
                android.graphics.Rect rb =
                        new android.graphics.Rect();
                try { a.getBoundsInScreen(ra); }
                catch (Exception ignored) {}
                try { b.getBoundsInScreen(rb); }
                catch (Exception ignored) {}
                long areaA = (long) ra.width() * ra.height();
                long areaB = (long) rb.width() * rb.height();
                return Long.compare(areaA, areaB);
            });
            boolean gridSeen = false;
            boolean surfaceSeen = false;
            boolean allowedSeen = false;
            boolean focusedSeen = false;
            boolean resultsSeen = false;
            boolean resultsContentSeen = false;
            float coverTopSeen = 0f;
            float barBottom = -1, navTop = -1;
            for (AccessibilityNodeInfo root : roots) {
                boolean isSmall = Boolean.TRUE.equals(small.get(root));
                ShortFormDetector.Node tree = snapshotTree(app, root);
                ShortFormDetector.Result r =
                        ShortFormDetector.scanResult(app, tree, isSmall);
                if (r.searchSurface) surfaceSeen = true;
                if (r.allowedSurface && !isSmall) allowedSeen = true;
                if (r.searchFocused) focusedSeen = true;
                if (r.searchResults) resultsSeen = true;
                if (r.searchResultsContent) {
                    resultsContentSeen = true;
                }
                if (r.searchGrid) {
                    if (r.coverTopFrac > 0
                            && (coverTopSeen == 0
                                    || r.coverTopFrac
                                            < coverTopSeen)) {
                        coverTopSeen = r.coverTopFrac;
                    }
                    gridSeen = true;
                    if (r.searchBarBottomFrac > barBottom) {
                        barBottom = r.searchBarBottomFrac;
                    }
                    if (r.navTopFrac > 0 && (navTop < 0
                            || r.navTopFrac < navTop)) {
                        navTop = r.navTopFrac;
                    }
                }
                int v = r.verdict;
                if (v == 1) { verdict = 1; break; }
                if (v == 0) verdict = 0;
                else if (isSmall) smallInconclusive = true;
            }
            // An allowed surface in any full-screen window
            // (profile/post/feed/DM/create) vetoes a stale
            // Search window/fragment: popup only on the actual
            // Search/Explore tab interface.
            if (allowedSeen && !resultsContentSeen) {
                gridSeen = false;
                surfaceSeen = false;
            }
            if (app == Prefs.APP_INSTAGRAM && verdict == 0) {
                boolean changed = gridSeen != searchGridActive
                        || surfaceSeen != searchSurfaceActive
                        || focusedSeen != searchFocusedActive
                        || resultsSeen != searchResultsActive
                        || resultsContentSeen
                                != searchResultsContentActive
                        || Math.abs(coverTopSeen
                                - searchCoverTopFracState) > 0.01f
                        || Math.abs(barBottom - searchBarBottomFrac) > 0.01f
                        || Math.abs(navTop - searchNavTopFrac) > 0.01f;
                searchGridActive = gridSeen;
                searchSurfaceActive = surfaceSeen;
                searchFocusedActive = focusedSeen;
                searchResultsActive = resultsSeen;
                searchResultsContentActive = resultsContentSeen;
                searchCoverTopFracState = coverTopSeen;
                if (!surfaceSeen || allowedSeen) {
                    searchContinueActive = false;
                    searchContinueAtMs = 0;
                }
                if (gridSeen) {
                    searchBarBottomFrac = barBottom;
                    searchNavTopFrac = navTop;
                }
                if (resultsContentSeen
                        && !shortFormAllowed(app,
                                System.currentTimeMillis())) {
                    // Submitted results: Accounts tab NOW, in
                    // this same scan, before any cover is shown
                    // — only IDs should ever be seen. The
                    // partial cover below the account row is
                    // only the fallback if the tap cannot land.
                    if (maybeTapAccountsTab(app)) {
                        searchResultsContentActive = false;
                        searchGridActive = false;
                        searchCoverTopFracState = 0f;
                        if (overlayKind == OVERLAY_SEARCH
                                && overlayApp == app) {
                            dismissOverlaySmooth();
                        }
                    }
                } else if (!resultsContentSeen) {
                    lastAccountsTapAtMs = 0;
                }
                if (changed) ensureOverlay(app);
            } else if (verdict == 1) {
                resetSearchState();
            }
            // A small window that could not be judged yet (still
            // animating in) must not be cleared by the clean
            // full-screen window behind it: keep prior belief and
            // let the periodic scan re-check the settled state.
            if (verdict == 0 && smallInconclusive) verdict = -1;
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
                suppressReelsUntilMs[app] = nowMs + 900;
                performGlobalAction(GLOBAL_ACTION_BACK);
                handler.postDelayed(() -> {
                    lastScanAtMs[app] = 0;
                    scheduleShortFormScanUrgent(app);
                }, 350);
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

    // Structural control descriptions only; every other
    // description is dropped before it can be stored anywhere.
    private static final String[] DESC_EXACT = {
            "like", "comment", "share", "repost", "report",
            "view profile", "mute", "unmute", "home", "search",
            "explore", "reels", "profile", "create", "messages",
            "search and explore", "more options", "follow",
            "accounts",
            "following", "followers", "edit profile",
            "share profile",
    };
    private static final String[] DESC_CONTAINS = {
            "original audio", "reels player", "shorts player",
            "view story", "search instagram", "search with",
    };

    private static String sanitizeDesc(String raw) {
        if (raw == null) return "";
        String d = raw.toLowerCase(Locale.US).trim();
        for (String e : DESC_EXACT) {
            if (d.equals(e) || d.equals(e + " button")) return e;
        }
        for (String c : DESC_CONTAINS) if (d.contains(c)) return c;
        if (d.startsWith("reel by")) return "reel by";
        if (d.startsWith("story")) return "story";
        return "";
    }

    /**
     * Breadth-first snapshot with caps; recycles every child node.
     * Breadth-first matters: viewer/preview containers sit near
     * the top of the tree, while a depth-first walk can spend the
     * whole node budget inside one feed branch and never reach
     * them.
     */
    private ShortFormDetector.Node snapshotTree(int app,
            AccessibilityNodeInfo root) {
        ShortFormDetector.Node rootNode = snapshotNode(root, 0);
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        stack.add(new Object[]{root, rootNode, 0});
        int visited = 0;
        // No early exit on a strong marker: Search/story/nav
        // evidence elsewhere in the tree decides whether that
        // marker is a stale fragment or the real viewer.
        // Stopping at the first clips_* node is how Search
        // popped the blocker. The node budget bounds the cost.
        while (!stack.isEmpty()
                && visited < ShortFormDetector.MAX_NODES) {
            Object[] frame = stack.poll();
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
                ShortFormDetector.Node childNode =
                        snapshotNode(child, depth + 1);
                node.add(childNode);
                stack.add(new Object[]{child, childNode, depth + 1});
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
                    (AccessibilityNodeInfo) stack.poll()[0];
            if (info != root) {
                try { info.recycle(); } catch (Exception ignored) {}
            }
        }
        return rootNode;
    }

    private ShortFormDetector.Node snapshotNode(AccessibilityNodeInfo info,
                                                int depth) {
        String id = "", cls = "", desc = "";
        try {
            String r = info.getViewIdResourceName();
            if (r != null) id = r;
        } catch (Exception ignored) {}
        try {
            CharSequence c = info.getClassName();
            if (c != null) cls = c.toString();
        } catch (Exception ignored) {}
        // Content descriptions are the priciest per-node call;
        // only controls that can carry a structural signal are
        // asked. Layout containers never carry one.
        String clsLow = cls.toLowerCase(Locale.US);
        String idLow = id.toLowerCase(Locale.US);
        // Every accessor below is a binder IPC; at hundreds of
        // nodes per scan on the main thread they were the lag
        // (popup late, bubbles stuttering, buttons slow). Ask
        // only what can carry a structural signal: layout
        // containers never carry a description worth reading,
        // selected only matters on tabs, focused only on the
        // search input, bounds only on plausible surfaces.
        boolean containerCls = clsLow.contains("viewgroup")
                || clsLow.contains("layout")
                || clsLow.contains("recyclerview")
                || clsLow.contains("scrollview")
                || clsLow.contains("listview")
                || clsLow.contains("viewpager");
        boolean clickable = false;
        if (!containerCls) {
            try { clickable = info.isClickable(); }
            catch (Exception ignored) {}
        }
        boolean descWorth = clickable
                || clsLow.contains("text")
                || clsLow.contains("image")
                || clsLow.contains("button")
                || clsLow.contains("edit")
                || idLow.contains("menu") || idLow.contains("audio")
                || idLow.contains("mute") || idLow.contains("story")
                || idLow.contains("reel") || idLow.contains("clips")
                || idLow.contains("shorts")
                || idLow.contains("preview")
                || idLow.contains("context")
                || idLow.contains("search") || idLow.contains("explore")
                || idLow.contains("discover") || idLow.contains("tab")
                || idLow.contains("nav") || idLow.contains("bottom")
                || idLow.contains("action") || idLow.contains("like")
                || idLow.contains("comment") || idLow.contains("share")
                || idLow.contains("repost") || idLow.contains("report")
                || idLow.contains("profile") || idLow.contains("home");
        try {
            CharSequence d = descWorth
                    ? info.getContentDescription() : null;
            if (d != null) {
                String dl = d.toString().toLowerCase(Locale.US);
                // Keep ONLY structural control mentions
                // (short-form, audio/mute, preview-menu and story
                // controls); every other description — names,
                // captions, content — is dropped on the spot.
                String clean = sanitizeDesc(dl);
                if (!clean.isEmpty()
                        || dl.contains("reels player")
                        || dl.contains("shorts player")
                        || dl.startsWith("reel by")) {
                    desc = clean.isEmpty() ? dl : clean;
                }
            }
        } catch (Exception ignored) {}
        boolean visible = true;
        boolean selected = false;
        try { visible = info.isVisibleToUser(); } catch (Exception ignored) {}
        if (idLow.contains("tab") || idLow.contains("pivot")) {
            try { selected = info.isSelected(); }
            catch (Exception ignored) {}
        }
        ShortFormDetector.Node node =
                new ShortFormDetector.Node(id, cls, desc, visible, selected);
        if (idLow.contains("search") || clsLow.contains("edittext")) {
            try { node.focused = info.isFocused(); }
            catch (Exception ignored) {}
        }
        // Bounds fractions only for plausible playing surfaces:
        // the preview card is inset, feed video is full-bleed.
        String clsLow2 = clsLow;
        if (depth <= 3
                || clsLow2.contains("surfaceview")
                || clsLow2.contains("textureview")
                || clsLow2.contains("videoview")
                || idLow.contains("video")
                || idLow.contains("media")
                || idLow.contains("clips")
                || idLow.contains("preview")
                || idLow.contains("card")
                || idLow.contains("player")
                || idLow.contains("search")
                || idLow.contains("explore")
                || idLow.contains("tab")
                || idLow.contains("bottom")
                || idLow.contains("nav")) {
            try {
                android.graphics.Rect r = new android.graphics.Rect();
                info.getBoundsInScreen(r);
                android.util.DisplayMetrics dm =
                        getResources().getDisplayMetrics();
                if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                    node.wFrac = (float) r.width() / dm.widthPixels;
                    node.hFrac = (float) r.height() / dm.heightPixels;
                    node.topFrac = (float) r.top / dm.heightPixels;
                }
            } catch (Exception ignored) {}
        }
        return node;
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
        // A deliberate Reels/Shorts tap after entering/choosing
        // is active entry, never a restore: block, don't BACK.
        if (explicitShortFormTapAtMs[app] > anchor) return false;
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
                showAppBlock(app);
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
            } else if (app == Prefs.APP_INSTAGRAM
                    && shouldCoverSearchNow()
                    && !shortFormAllowed(app, now)) {
                // Non-scrolling session on Search/Explore: full
                // popup over the grid. Continue to search drops
                // it instantly; returning to the grid re-covers.
                if (!(overlayRoot != null && overlayApp == app
                        && overlayKind == OVERLAY_SEARCH)) {
                    showSearchCover(app);
                } else if (Math.abs(overlayTopFrac
                        - searchCoverTopFracState) > 0.01f) {
                    showSearchCover(app);
                } else {
                    refreshOverlayParamsIfChanged();
                }
            } else if (overlayRoot != null && overlayApp == app
                    && overlayKind != OVERLAY_CELEBRATE) {
                // Leaving Search/Reels for an allowed surface:
                // touches stop now, visual fades out smoothly.
                if (overlayKind == OVERLAY_SEARCH
                        || overlayKind == OVERLAY_REELS) {
                    dismissOverlaySmooth();
                } else {
                    dismissOverlay();
                }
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
        appForeground[app] = true;
        enteredAtMs[app] = System.currentTimeMillis();
        autoExitAttempts[app] = 0;
        ensureOverlay(app);
        scheduleShortFormScanUrgent(app);
    }

    private void onLeaveApp(int app) {
        appForeground[app] = false;
        shortForm[app] = false;
        if (app == Prefs.APP_INSTAGRAM) resetSearchState();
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
        // Guarded-app entry fallback: once a second while a
        // guarded app is in front / an overlay is up / a session
        // is running; every two seconds otherwise. Outside
        // Instagram/YouTube nothing is scanned — this only reads
        // which package is in front so entry/leave is never
        // missed if an event is dropped.
        boolean guardedActive = overlayRoot != null
                || appForeground[0] || appForeground[1]
                || prefs.sessionRunning(0) || prefs.sessionRunning(1);
        if (tickCount % (guardedActive ? 2 : 4) == 0) {
            guardedForegroundFallback(now);
        }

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
        if (overlayRoot != null) {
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
            } else if (tickCount % 2 == 0) {
                // 500ms: bars showing/hiding (immersive video),
                // rotation and nav-mode switches re-tile the
                // popup+scrims promptly, both apps.
                refreshOverlayParamsIfChanged();
            }
        }
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            if (appForeground[app]) {
                lastForegroundTickMs[app] = now;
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
        long scanEveryMs = 1_200;
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            if (appForeground[app] && !shortFormAllowed(app, now)) {
                scanEveryMs = 250;
                break;
            }
        }
        if ((overlayRoot == null
                || overlayKind == OVERLAY_SEARCH
                || overlayKind == OVERLAY_REELS)
                && !overlaySuppressed) {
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
            if (!appForeground[app]) continue;

            if (state == STATE_SESSION) {
                // In the app the clock runs — even under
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
                } else {
                    showAppBlock(app);
                }
            } else if (state == STATE_FREE && isForeground(app)
                    && !overlaySuppressed
                    && !(overlayApp == app
                            && (overlayKind == OVERLAY_GATE
                                    || overlayKind == OVERLAY_CELEBRATE))) {
                showGate(app);
            }

            // Live scrolling-card status on the gate.
            if (overlayKind == OVERLAY_GATE && overlayApp == app
                    && tickCount % 4 == 0) {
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
                    dismissOverlaySmooth();
                }
            }

            if (overlayKind == OVERLAY_SEARCH && overlayApp == app
                    && state == STATE_SESSION
                    && (!shouldCoverSearchNow()
                            || shortFormAllowed(app, now))) {
                dismissOverlaySmooth();
            }
            // Back on the unfocused Explore grid after searching
            // (Continue grace over): cover it again.
            if (app == Prefs.APP_INSTAGRAM
                    && state == STATE_SESSION
                    && overlayRoot == null
                    && shouldCoverSearchNow()
                    && !shortFormAllowed(app, now)
                    && isForeground(app) && !overlaySuppressed) {
                showSearchCover(app);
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
     * Foreground application package per getWindows(), or null.
     * Arbiter when event-driven foreground state disagrees with
     * reality (secondary/system window events, dropped entry or
     * leaving events).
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
                boolean mini = false;
                try { mini = w.isInPictureInPictureMode(); }
                catch (Exception ignored) {}
                snapshot.add(new ForegroundPicker.Win(pkg, w.getType(),
                        w.isActive(), w.isFocused(), w.getLayer(), mini));
                try { w.recycle(); } catch (Exception ignored) {}
            }
            return ForegroundPicker.pick(snapshot, getPackageName());
        } catch (Exception ignored) {
            return null; // must never crash the gate
        }
    }

    private void guardedForegroundFallback(long now) {
        String picked = pickForegroundFromWindows();
        if (picked == null) return;
        if (DEBUG_LOG) {
            Log.d("Gatekeeper", "windows pick=" + picked
                    + " known=" + foregroundPkg
                    + " suppressed=" + overlaySuppressed);
        }
        // Genuine-leave proof: overlay up but windows prove a
        // DIFFERENT app is foreground. Dismiss — never linger.
        if (overlayRoot != null && overlayApp >= 0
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
                || overlayKind == OVERLAY_SEARCH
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
            } else if (overlayRoot != null && overlayApp != app) {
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

    private void goHome() {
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
        // Window ends exactly at the system bar edges, so plain
        // padding keeps content clear of both bars.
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
     * sources removed after device testing:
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
                // Bar insets ONLY. Unioning mandatorySystemGestures
                // (home/back gesture areas, larger than the bars)
                // shrank the popup inside the bar edges, leaving
                // uncovered gaps next to the bars.
                // VISIBLE bar insets, for BOTH apps (this is
                // the single shared popup path: gate, Reels/
                // Shorts block, Search cover, app block).
                // Ignoring-visibility insets left uncovered
                // strips when an app hid the bars (YouTube
                // Shorts immersive): popup stopped at where
                // the nav bar would be and content showed
                // through the scrim. Visible insets mean:
                // bars shown -> popup fills exactly between
                // them, keys visible over the scrims; bars
                // hidden -> popup fills to the physical edge,
                // no content strip anywhere. Button, gesture,
                // landscape side-nav and cutout geometries all
                // come from these same reported insets.
                android.graphics.Insets statusInsets = metrics
                        .getWindowInsets().getInsets(
                                WindowInsets.Type.statusBars());
                android.graphics.Insets navInsets = metrics
                        .getWindowInsets().getInsets(
                                WindowInsets.Type.navigationBars());
                int[] barInsets = OverlaySafety.barOnlyInsets(
                        new int[]{statusInsets.left, statusInsets.top,
                                statusInsets.right, statusInsets.bottom},
                        new int[]{navInsets.left, navInsets.top,
                                navInsets.right, navInsets.bottom});
                // Bar insets ONLY define the popup rect.
                // Unioning mandatorySystemGestures shrank the
                // popup well inside the bar edges (the gesture
                // areas are taller/wider than the bars), leaving
                // a strip of Instagram visible between popup and
                // nav keys. System edge gestures are monitored
                // by SystemUI above app/overlay windows, so
                // home/back swipes still work over the popup;
                // the bar strips themselves get non-touchable
                // scrims (see showBarScrims).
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
                insetL = barInsets[0];
                insetT = barInsets[1];
                insetR = barInsets[2];
                insetB = barInsets[3];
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
        // Main window ends EXACTLY at the real system bar edges.
        // Overlay windows draw ABOVE the status/nav bars, so a
        // full-display opaque cover hides the nav keys and eats
        // the swipe-up gesture. Bar strips get
        // separate non-touchable translucent scrims instead:
        // keys show through, taps/swipes pass to the system,
        // and no grid strip peeks out.
        int[] b = OverlaySafety.computeBounds(screenW, screenH,
                insetL, insetT, insetR, insetB);
        // Scrims tile around the FULL popup rect (bar/gesture
        // strips only): a partial results cover deliberately
        // leaves the account row above it clear, unscrimmed.
        lastMainBounds = b.clone();
        if (overlayTopFrac > 0f) {
            // Partial cover (submitted search results): starts
            // below the query/tabs/account row so IDs stay
            // visible and tappable, content below is covered
            // to the nav-bar edge.
            int topPx = OverlaySafety.partialCoverTopPx(
                    screenH, b[1], overlayTopFrac);
            b[3] = Math.max(1, b[1] + b[3] - topPx);
            b[1] = topPx;
        }
        lastScreenW = screenW; lastScreenH = screenH;
        lastInsetL = insetL; lastInsetT = insetT;
        lastInsetR = insetR; lastInsetB = insetB;
        boolean canDraw = false;
        try { canDraw = Settings.canDrawOverlays(this); }
        catch (Exception ignored) {}
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                b[2], b[3],
                OverlaySafety.overlayWindowType(canDraw),
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        // No fullscreen/hide-navigation flags, ever: system bars
        // stay native. No FLAG_FORCE_NOT_FULLSCREEN either: it can
        // make WindowManager inset the frame below the status bar
        // a second time on top of the exact y/height above,
        // leaving a gap. setFitInsetsTypes(0) stops WM
        // shrinking the window a second time; bounds above are
        // already exact.
        p.systemUiVisibility = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            p.setFitInsetsTypes(0);
            p.setFitInsetsSides(0);
        }
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode = WindowManager
                    .LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.x = b[0];
        p.y = b[1];
        lastParamsSig = screenW + "x" + screenH + ":"
                + b[0] + "," + b[1] + "," + b[2] + "," + b[3]
                + ":" + overlayTopFrac + "-" + overlayBottomFrac
                + ":" + p.type;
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
        if (overlayKind == OVERLAY_SEARCH) {
            overlayTopFrac = searchCoverTopFracState;
            overlayBottomFrac = 1f;
        }
        String before = lastParamsSig;
        WindowManager.LayoutParams p = overlayParams();
        if (!lastParamsSig.equals(before)) {
            try {
                wm.updateViewLayout(overlayRoot, p);
                showBarScrims();
            } catch (Exception ignored) { dismissOverlay(); }
        }
    }

    private int systemDimen(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private void showOverlay(OverlayRoot root, int app, int kind) {
        showOverlay(root, app, kind, 0f, 1f);
    }

    private void showOverlay(OverlayRoot root, int app, int kind,
                             float topFrac, float bottomFrac) {
        // Last-moment re-confirmation: never show over another app,
        // the launcher, recents, or the home screen. If the app is
        // not provably in front, any existing overlay comes down too
        // — fail-safe is always no overlay.
        if (overlaySuppressed || !isForeground(app)) {
            dismissOverlay();
            return;
        }
        dismissOverlay();
        overlayTopFrac = topFrac;
        overlayBottomFrac = bottomFrac;
        overlayRoot = root;
        overlayApp = app;
        overlayKind = kind;
        overlayShownAtMs = System.currentTimeMillis();
        lastInteractionAtMs = overlayShownAtMs;
        try {
            wm.addView(root, overlayParams());
        } catch (Exception first) {
            boolean added = false;
            try {
                WindowManager.LayoutParams fallback = overlayParams();
                fallback.type = WindowManager.LayoutParams
                        .TYPE_ACCESSIBILITY_OVERLAY;
                wm.addView(root, fallback);
                added = true;
            } catch (Exception ignored) {}
            if (!added) {
            // Never leave phantom overlay state behind: a failed
            // addView must not block future gates or fake a trap.
            overlayRoot = null;
            overlayApp = -1;
            overlayKind = OVERLAY_NONE;
            overlayTopFrac = 0f;
            overlayBottomFrac = 1f;
            blockBody = null;
            gateScrollSub = null;
            gateRefresh = null;
                return;
            }
        }
        showBarScrims();
        // Rich but smooth entrance: short fade + content
        // rise/scale. No hardware layer on the root (the
        // background has its own; stacking layers forced a
        // full-screen offscreen pass every frame).
        root.setSystemUiVisibility(0);
        showSystemBars(root);
        root.setAlpha(0f);
        root.animate().alpha(1f)
                .setDuration(OverlaySafety.OVERLAY_FADE_MS)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        if (root.contentScroll != null) {
            View content = root.contentScroll;
            content.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            content.setTranslationY(Ui.dp(this, 44));
            content.setScaleX(0.965f);
            content.setScaleY(0.965f);
            content.animate().translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(260)
                    .setInterpolator(new android.view.animation
                            .OvershootInterpolator(1.05f))
                    .withEndAction(() -> content.setLayerType(
                            View.LAYER_TYPE_NONE, null))
                    .start();
        }
    }

    /**
     * Translucent scrims over the status/nav bar strips. They are
     * NOT touchable and NOT focusable, so nav key taps and the
     * bottom swipe-up gesture reach the system untouched, while
     * the keys themselves show through the scrim.
     */
    private void showBarScrims() {
        dismissBarScrims();
        if (wm == null || lastScreenW <= 0) return;
        boolean canDraw = false;
        try { canDraw = Settings.canDrawOverlays(this); }
        catch (Exception ignored) {}
        java.util.List<int[]> strips = lastMainBounds != null
                ? OverlaySafety.scrimStripsAround(
                        lastScreenW, lastScreenH, lastMainBounds)
                : OverlaySafety.barScrimStrips(
                        lastScreenW, lastScreenH,
                        lastInsetL, lastInsetT,
                        lastInsetR, lastInsetB);
        for (int[] strip : strips) {
            View scrim = new View(this);
            scrim.setBackgroundColor(Color.argb(
                    OverlaySafety.BAR_SCRIM_ALPHA, 10, 8, 22));
            WindowManager.LayoutParams p =
                    new WindowManager.LayoutParams(
                            strip[2], strip[3],
                            OverlaySafety.overlayWindowType(canDraw),
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams
                                            .FLAG_LAYOUT_NO_LIMITS
                                    | WindowManager.LayoutParams
                                            .FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams
                                            .FLAG_NOT_FOCUSABLE,
                            PixelFormat.TRANSLUCENT);
            p.systemUiVisibility = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                p.setFitInsetsTypes(0);
                p.setFitInsetsSides(0);
            }
            if (Build.VERSION.SDK_INT >= 28) {
                p.layoutInDisplayCutoutMode = WindowManager
                        .LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            p.gravity = Gravity.TOP | Gravity.LEFT;
            p.x = strip[0];
            p.y = strip[1];
            try {
                wm.addView(scrim, p);
                barScrims.add(scrim);
            } catch (Exception ignored) {}
        }
    }

    private void dismissBarScrims() {
        if (wm != null) {
            for (View scrim : barScrims) {
                try { wm.removeViewImmediate(scrim); }
                catch (Exception ignored) {
                    try { wm.removeView(scrim); }
                    catch (Exception ignored2) {}
                }
            }
        }
        barScrims.clear();
    }

    /** Ask the system to keep status/nav bars visible over us. */
    private void showSystemBars(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                android.view.WindowInsetsController c =
                        root.getWindowInsetsController();
                if (c != null) {
                    c.show(WindowInsets.Type.statusBars()
                            | WindowInsets.Type.navigationBars());
                }
            } catch (Exception ignored) {}
        }
    }

    /**
     * Smooth fade-out for leaving Search/Reels to an allowed
     * surface. State clears and touches stop immediately (the
     * window becomes non-touchable before animating), so the
     * surface underneath is usable with zero lag; only the
     * 160ms visual fade remains. Safety dismissals elsewhere
     * stay instant via dismissOverlay().
     */
    private void dismissOverlaySmooth() {
        final View root = overlayRoot;
        if (root == null || wm == null) { dismissOverlay(); return; }
        dismissBarScrims();
        overlayRoot = null;
        overlayApp = -1;
        overlayKind = OVERLAY_NONE;
        overlayTopFrac = 0f;
        overlayBottomFrac = 1f;
        blockBody = null;
        gateScrollSub = null;
        gateRefresh = null;
        searchContinueButton = null;
        searchBodyText = null;
        removeFadingRoot();
        fadingRoot = root;
        try {
            WindowManager.LayoutParams p =
                    (WindowManager.LayoutParams)
                            root.getLayoutParams();
            if (p != null) {
                p.flags |= WindowManager.LayoutParams
                        .FLAG_NOT_TOUCHABLE;
                wm.updateViewLayout(root, p);
            }
        } catch (Exception ignored) {}
        root.animate().cancel();
        root.animate().alpha(0f)
                .setDuration(OverlaySafety.OVERLAY_FADE_OUT_MS)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (fadingRoot == root) fadingRoot = null;
                    try { wm.removeViewImmediate(root); }
                    catch (Exception ignored) {
                        try { wm.removeView(root); }
                        catch (Exception ignored2) {}
                    }
                })
                .start();
    }

    private void removeFadingRoot() {
        if (fadingRoot != null && wm != null) {
            fadingRoot.animate().cancel();
            try { wm.removeViewImmediate(fadingRoot); }
            catch (Exception ignored) {
                try { wm.removeView(fadingRoot); }
                catch (Exception ignored2) {}
            }
        }
        fadingRoot = null;
    }

    private void dismissOverlay() {
        removeFadingRoot();
        dismissBarScrims();
        if (overlayRoot != null && wm != null) {
            overlayRoot.animate().cancel();
            try { wm.removeViewImmediate(overlayRoot); }
            catch (Exception ignored) {
                try { wm.removeView(overlayRoot); }
                catch (Exception ignored2) {}
            }
        }
        overlayRoot = null;
        overlayApp = -1;
        overlayKind = OVERLAY_NONE;
        overlayTopFrac = 0f;
        overlayBottomFrac = 1f;
        blockBody = null;
        gateScrollSub = null;
        gateRefresh = null;
        searchContinueButton = null;
        searchBodyText = null;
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

    /**
     * Fire on finger-DOWN, not release: Continue to search and
     * Go back must feel instant. The springy press animation
     * still plays; the action runs in the same frame as touch.
     */
    private void instantTap(final View v, final Runnable action) {
        v.setClickable(true);
        final boolean[] fired = {false};
        v.setOnTouchListener((view, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    fired[0] = false;
                    view.animate().scaleX(0.96f).scaleY(0.96f)
                            .setDuration(70).start();
                    fired[0] = true;
                    action.run();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(180)
                            .setInterpolator(
                                    new android.view.animation
                                            .OvershootInterpolator(1.6f))
                            .start();
                    return true;
                default:
                    return true;
            }
        });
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
        // 5/10/15/20; Instagram choices 5/10/15/20,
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
    private void showAppBlock(final int app) {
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
                "Go home", theme);
        Ui.springy(homeBtn, v -> goHome());
        col.addView(homeBtn, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 28), 0, 0));

        showOverlay(root, app, OVERLAY_APP_BLOCK);
        if (overlayKind == OVERLAY_APP_BLOCK
                && overlayApp == app) {
            blockBody = body;
        }
    }

    private float searchCoverTopFrac() {
        // 0 = full cover (Explore). Submitted results cover
        // only below the account row (IDs stay visible).
        return searchCoverTopFracState;
    }

    private float searchCoverBottomFrac() {
        return 1f; // physical bottom edge, behind nav keys
    }

    /**
     * Search/Explore popup for non-scrolling Instagram sessions.
     * Full screen. Continue to search removes it instantly and
     * focuses Instagram's search bar; returning to the Explore
     * grid re-covers it. Reels popup has no such button.
     */
    private void showSearchCover(final int app) {
        searchContinueActive = false;
        searchContinueAtMs = 0;
        final Ui.Theme theme = Ui.themeFor(app);
        OverlayRoot root = newOverlayRoot(app);
        LinearLayout col = overlayContent(root);

        col.addView(Ui.logoView(this, 48));
        TextView title = Ui.text(this,
                searchResultsContentActive
                        ? "Content is covered"
                        : "Explore is covered",
                30, Ui.TEXT, true);
        Ui.center(title);
        col.addView(title, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 14), 0, 0));

        TextView body = Ui.text(this,
                searchResultsContentActive
                        ? "Accounts above stay visible.\n"
                                + "Posts and Reels here stay covered."
                        : "The Explore grid stays covered.\n"
                                + "Continue to search for people and profiles.",
                17, Color.argb(235, 255, 255, 255), false);
        Ui.center(body);
        body.setLineSpacing(0, 1.35f);
        col.addView(body, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 14), 0, 0));

        TextView continueBtn = bigButton("Continue to search", theme);
        instantTap(continueBtn, () -> continueToSearch(app));
        col.addView(continueBtn, Ui.margins(Ui.lp(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT),
                0, Ui.dp(this, 24), 0, 0));

        TextView backBtn = Ui.text(this, "Go back", 17,
                Color.argb(235, 255, 255, 255), true);
        Ui.center(backBtn);
        backBtn.setPadding(0, Ui.dp(this, 16), 0, Ui.dp(this, 6));
        instantTap(backBtn, () -> goBackFromReels());
        col.addView(backBtn);

        TextView homeBtn = Ui.text(this, "Go home", 16,
                Color.argb(220, 255, 255, 255), true);
        Ui.center(homeBtn);
        homeBtn.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
        Ui.springy(homeBtn, v -> goHome());
        col.addView(homeBtn);

        showOverlay(root, app, OVERLAY_SEARCH,
                searchCoverTopFracState, 1f);
        if (overlayKind == OVERLAY_SEARCH && overlayApp == app) {
            searchContinueButton = continueBtn;
            searchBodyText = body;
        }
    }

    private void continueToSearch(final int app) {
        searchContinueActive = true;
        searchContinueAtMs = System.currentTimeMillis();
        // Popup gone instantly (removeViewImmediate), then
        // Instagram's own search bar is tapped/focused so the
        // keyboard and results open right away.
        dismissOverlay();
        focusInstagramSearch();
        handler.postDelayed(() -> {
            if (searchContinueActive && overlayRoot == null
                    && isForeground(app)
                    && !searchFocusedActive) {
                focusInstagramSearch();
            }
        }, 120);
        handler.postDelayed(() -> {
            if (searchContinueActive && overlayRoot == null
                    && isForeground(app)
                    && !searchFocusedActive
                    && !searchResultsActive) {
                focusInstagramSearch();
            }
            lastScanAtMs[app] = 0;
            scheduleShortFormScanUrgent(app);
        }, 350);
        // After the grace window, if he is back on the unfocused
        // Explore grid, the cover returns (grid Reels stay shut).
        handler.postDelayed(() -> {
            lastScanAtMs[app] = 0;
            scheduleShortFormScanUrgent(app);
            ensureOverlay(app);
        }, OverlaySafety.SEARCH_CONTINUE_GRACE_MS + 150);
    }

    /**
     * Switch submitted search results to the Accounts tab so
     * only IDs show, never the For-you post/Reel grid. Matches
     * the tab's own label only; no user content is read/stored.
     * Throttled; the partial content cover remains the fallback
     * if the tab cannot be found or tapped.
     */
    private boolean maybeTapAccountsTab(final int app) {
        long now = System.currentTimeMillis();
        if (now - lastAccountsTapAtMs < 700) return false;
        lastAccountsTapAtMs = now;
        if (!isForeground(app)
                || shortFormAllowed(app, now)) return false;
        boolean tapped = tapAccountsTab();
        // The tab strip may still be laying out on the first
        // results frame: retry fast, then confirm by scan.
        for (long delay : new long[]{120, 350}) {
            handler.postDelayed(() -> {
                if (!isForeground(app)
                        || shortFormAllowed(app,
                                System.currentTimeMillis())) return;
                if (searchResultsContentActive) {
                    tapAccountsTab();
                }
                lastScanAtMs[app] = 0;
                scheduleShortFormScanUrgent(app);
            }, delay);
        }
        return tapped;
    }

    /** Instagram application-window roots; caller recycles. */
    private List<AccessibilityNodeInfo> instagramRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    AccessibilityNodeInfo root = null;
                    try { root = w.getRoot(); }
                    catch (Exception ignored) {}
                    boolean keep = false;
                    if (root != null) {
                        try {
                            CharSequence pkg = root.getPackageName();
                            keep = pkg != null && Prefs.APP_PACKAGES[
                                    Prefs.APP_INSTAGRAM]
                                            .equals(pkg.toString())
                                    && w.getType()
                                            == AccessibilityWindowInfo
                                                    .TYPE_APPLICATION;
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
        return roots;
    }

    /** Click node or its nearest clickable ancestor. */
    private boolean clickNodeOrAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo target = node;
        boolean ownTarget = false;
        try {
            for (int i = 0; i < 4 && target != null
                    && !target.isClickable(); i++) {
                AccessibilityNodeInfo parent = target.getParent();
                if (ownTarget) {
                    try { target.recycle(); }
                    catch (Exception ignored) {}
                }
                target = parent;
                ownTarget = true;
            }
            if (target == null) return false;
            return target.performAction(
                    AccessibilityNodeInfo.ACTION_CLICK);
        } catch (Exception ignored) {
            return false;
        } finally {
            if (ownTarget && target != null) {
                try { target.recycle(); }
                catch (Exception ignored) {}
            }
        }
    }

    private boolean tapAccountsTab() {
        // Targeted lookup first: findAccessibilityNodeInfosByText
        // is served from the accessibility cache and lands in
        // milliseconds, vs a full-tree BFS reading text/desc on
        // every node (the old "Accounts very slow" path).
        List<AccessibilityNodeInfo> roots = instagramRoots();
        boolean tapped = false;
        for (AccessibilityNodeInfo root : roots) {
            if (!tapped) {
                List<AccessibilityNodeInfo> hits = null;
                try {
                    hits = root.findAccessibilityNodeInfosByText(
                            "Accounts");
                } catch (Exception ignored) {}
                if (hits != null) {
                    for (AccessibilityNodeInfo hit : hits) {
                        try {
                            CharSequence textCs = hit.getText();
                            CharSequence descCs =
                                    hit.getContentDescription();
                            boolean accounts =
                                    (textCs != null && textCs
                                            .toString().trim()
                                            .equalsIgnoreCase(
                                                    "Accounts"))
                                    || (descCs != null && descCs
                                            .toString().trim()
                                            .equalsIgnoreCase(
                                                    "Accounts"));
                            if (accounts && !tapped
                                    && hit.isVisibleToUser()) {
                                tapped = clickNodeOrAncestor(hit);
                            }
                        } catch (Exception ignored) {
                        } finally {
                            try { hit.recycle(); }
                            catch (Exception ignored) {}
                        }
                    }
                }
            }
            try { root.recycle(); } catch (Exception ignored) {}
        }
        if (tapped) return true;
        // Fallback: bounded BFS, label checks only on text-ish
        // nodes, stops the moment the tab is tapped.
        roots = instagramRoots();
        for (AccessibilityNodeInfo root : roots) {
            ArrayDeque<AccessibilityNodeInfo> queue =
                    new ArrayDeque<>();
            queue.add(root);
            int visited = 0;
            while (!queue.isEmpty() && !tapped && visited < 350) {
                AccessibilityNodeInfo node = queue.removeFirst();
                visited++;
                try {
                    CharSequence clsCs = node.getClassName();
                    String cls = clsCs == null ? ""
                            : clsCs.toString().toLowerCase(Locale.US);
                    if (cls.contains("text") || cls.contains("button")
                            || cls.contains("tab")) {
                        CharSequence descCs =
                                node.getContentDescription();
                        boolean accounts = descCs != null && descCs
                                .toString().trim()
                                .equalsIgnoreCase("Accounts");
                        if (!accounts) {
                            CharSequence textCs = node.getText();
                            accounts = textCs != null && textCs
                                    .toString().trim()
                                    .equalsIgnoreCase("Accounts");
                        }
                        if (accounts && node.isVisibleToUser()) {
                            tapped = clickNodeOrAncestor(node);
                        }
                    }
                    if (!tapped) {
                        for (int i = 0;
                                i < node.getChildCount(); i++) {
                            AccessibilityNodeInfo child =
                                    node.getChild(i);
                            if (child != null) queue.add(child);
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (node != root) {
                        try { node.recycle(); }
                        catch (Exception ignored) {}
                    }
                }
            }
            while (!queue.isEmpty()) {
                try { queue.removeFirst().recycle(); }
                catch (Exception ignored) {}
            }
            try { root.recycle(); } catch (Exception ignored) {}
            if (tapped) break;
        }
        return tapped;
    }

    /** Tap/focus Instagram's own search field; reads no text. */
    private boolean focusInstagramSearch() {
        // Exact-ID targeted lookup first (milliseconds), bounded
        // BFS only as fallback.
        String[] ids = {
                "com.instagram.android:id/action_bar_search_edit_text",
                "com.instagram.android:id/search_edit_text",
                "com.instagram.android:id/action_bar_search",
                "com.instagram.android:id/search_bar",
                "com.instagram.android:id/search_input",
        };
        List<AccessibilityNodeInfo> roots = instagramRoots();
        boolean done = false;
        for (AccessibilityNodeInfo root : roots) {
            for (String id : ids) {
                if (done) break;
                List<AccessibilityNodeInfo> hits = null;
                try {
                    hits = root
                            .findAccessibilityNodeInfosByViewId(id);
                } catch (Exception ignored) {}
                if (hits == null) continue;
                for (AccessibilityNodeInfo hit : hits) {
                    try {
                        if (!done && hit.isVisibleToUser()) {
                            done = hit.performAction(
                                    AccessibilityNodeInfo
                                            .ACTION_CLICK);
                            hit.performAction(
                                    AccessibilityNodeInfo
                                            .ACTION_FOCUS);
                        }
                    } catch (Exception ignored) {
                    } finally {
                        try { hit.recycle(); }
                        catch (Exception ignored) {}
                    }
                }
            }
            try { root.recycle(); } catch (Exception ignored) {}
            if (done) return true;
        }
        roots = instagramRoots();
        for (AccessibilityNodeInfo root : roots) {
            ArrayDeque<AccessibilityNodeInfo> queue =
                    new ArrayDeque<>();
            queue.add(root);
            int visited = 0;
            while (!queue.isEmpty() && !done && visited < 350) {
                AccessibilityNodeInfo node = queue.removeFirst();
                visited++;
                try {
                    String id = node.getViewIdResourceName();
                    id = id == null ? "" : id.toLowerCase(Locale.US);
                    boolean searchInput = node.isVisibleToUser()
                            && (id.contains("action_bar_search")
                                    || id.contains("search_edit")
                                    || id.contains("search_input")
                                    || id.contains("search_bar"));
                    if (searchInput) {
                        done = node.performAction(
                                AccessibilityNodeInfo.ACTION_CLICK);
                        node.performAction(
                                AccessibilityNodeInfo.ACTION_FOCUS);
                    }
                    if (!done) {
                        for (int i = 0;
                                i < node.getChildCount(); i++) {
                            AccessibilityNodeInfo child =
                                    node.getChild(i);
                            if (child != null) queue.add(child);
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (node != root) {
                        try { node.recycle(); }
                        catch (Exception ignored) {}
                    }
                }
            }
            while (!queue.isEmpty()) {
                try { queue.removeFirst().recycle(); }
                catch (Exception ignored) {}
            }
            try { root.recycle(); } catch (Exception ignored) {}
            if (done) break;
        }
        return done;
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
        instantTap(backBtn, () -> goBackFromReels());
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
        if (overlayKind == OVERLAY_SEARCH) resetSearchState();
        if (app >= 0) suppressReelsUntilMs[app] =
                System.currentTimeMillis() + 900;
        dismissOverlay();
        if (app >= 0) {
            // Landing surface decides at once: Search re-covers,
            // still-in-Reels re-blocks after suppression. No
            // 2.6s blind window.
            for (long delay : new long[]{120, 450, 1_000}) {
                handler.postDelayed(() -> {
                    lastScanAtMs[app] = 0;
                    scheduleShortFormScanUrgent(app);
                }, delay);
            }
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
