package com.ronnie.gatekeeper;

/**
 * Pure, Android-free safety logic for the gate/block overlay.
 *
 * Hard requirement: NO trapped situation, ever — system
 * navigation buttons must always work, and the overlay must never
 * sit on the home screen. Every decision here fails in the DISMISS
 * direction: when in doubt, the overlay goes away. The block/session
 * state is untouched by dismissal; re-opening the guarded app simply
 * re-shows the gate/block.
 *
 * Kept free of Android APIs so the JVM test suite can exercise the
 * exact production logic (bounds math, watchdog, escape corners).
 */
final class OverlaySafety {
    private OverlaySafety() {}

    /** Watchdog cadence while the service is alive. */
    static final long WATCHDOG_INTERVAL_MS = 250;

    /**
     * If the overlay has been up this long with no interaction and no
     * confirming foreground event, foreground is unconfirmed: dismiss.
     * (While a user legitimately stares at the block countdown, no
     * accessibility events fire at all, so a shorter staleness window
     * would make the block screen impossible. 60s + native nav
     * buttons + BACK + the corner escape hatch means a trapped
     * overlay cannot persist: worst case it self-dismisses in a
     * minute, and every exit works instantly before that.)
     */
    static final long AUTO_DISMISS_MS = 60_000;

    /** Hold a corner this long to escape the overlay. */
    static final long ESCAPE_LONG_PRESS_MS = 2_000;

    /** Corner escape zone size, dp (any of the four corners). */
    static final int ESCAPE_CORNER_DP = 80;

    static final int KEEP = 0;
    static final int DISMISS_WRONG_FOREGROUND = 1;
    static final int DISMISS_STALE = 2;

    // Overlay kinds (single source; GateService mirrors these).
    static final int OVERLAY_NONE = 0;
    static final int OVERLAY_GATE = 1;
    static final int OVERLAY_CELEBRATE = 2;
    static final int OVERLAY_REELS = 3;
    static final int OVERLAY_APP_BLOCK = 4;
    static final int OVERLAY_SEARCH = 5;

    // What the system BACK key does while a popup is up.
    static final int BACK_GO_BACK_IN_APP = 0;
    static final int BACK_GO_HOME = 1;

    /**
     * System BACK mirrors each popup's own exit button, on every
     * popup: Reels/Search popups have "Go back", so BACK goes back
     * inside the app; the gate and whole-app block have no in-app
     * exit (backing into the app would bypass the gate / 45-minute
     * block), so BACK does what their "Go home" does. Home and
     * Recents are never intercepted — they stay native. Unknown
     * kinds fail safe toward home, never toward a trap.
     */
    static int backActionForOverlay(int overlayKind) {
        if (overlayKind == OVERLAY_REELS
                || overlayKind == OVERLAY_SEARCH) {
            return BACK_GO_BACK_IN_APP;
        }
        return BACK_GO_HOME;
    }

    // Pre-emptive tab-tap actions: the click event's source node
    // names the bottom-nav tab BEFORE the surface transition
    // finishes, so the popup can match in the same frame instead
    // of seconds later after structure scans of a moving target.
    static final int TAB_NONE = 0;
    static final int TAB_SHORT_FORM = 1;
    static final int TAB_SEARCH = 2;
    static final int TAB_ALLOWED = 3;

    /**
     * Classify a tapped/selected node by view ID (structural
     * only). Instagram bottom-nav IDs are exact; a profile's own
     * Reels tab has a different ID and never matches clips_tab.
     * A tapped Reel ("reel by ..." / reels-player description)
     * is opening the viewer. YouTube: Shorts tab/pivot only.
     */
    static int tabActionForTap(int app, String viewId, String desc) {
        String id = viewId == null ? "" : viewId.toLowerCase(
                java.util.Locale.US);
        int slash = id.lastIndexOf('/');
        if (slash >= 0) id = id.substring(slash + 1);
        String d = desc == null ? "" : desc.toLowerCase(
                java.util.Locale.US).trim();
        if (app == 0) { // Instagram
            if (id.equals("clips_tab") || id.equals("reels_tab")
                    || d.startsWith("reel by")
                    || d.contains("reels player")) {
                return TAB_SHORT_FORM;
            }
            if (id.equals("search_tab")) return TAB_SEARCH;
            if (id.equals("feed_tab") || id.equals("profile_tab")
                    || id.equals("direct_tab")) {
                return TAB_ALLOWED;
            }
            return TAB_NONE;
        }
        // YouTube
        if ((id.contains("shorts")
                && (id.contains("tab") || id.contains("pivot")
                        || id.contains("bottom")))
                || d.contains("shorts player")) {
            return TAB_SHORT_FORM;
        }
        return TAB_NONE;
    }

    /**
     * Partial-cover top in pixels. The detector reports the
     * content top as a fraction of the FULL display height;
     * the popup rect starts at the status-bar edge, so convert
     * against the display, not the popup height (converting
     * against the popup height misplaced the cover edge).
     */
    static int partialCoverTopPx(int screenH, int popupTopPx,
                                 float topFrac) {
        if (topFrac <= 0f) return popupTopPx;
        int top = Math.round(screenH * Math.min(0.6f, topFrac));
        return Math.max(popupTopPx, top);
    }

    /**
     * Watchdog decision, evaluated every WATCHDOG_INTERVAL_MS.
     *
     * @param overlayUp          an overlay is currently attached
     * @param foregroundMatches  last-known foreground package is the
     *                           overlay's guarded app
     * @param nowMs              current time
     * @param shownAtMs          when this overlay was shown
     * @param lastConfirmAtMs    last event confirming the guarded app
     *                           is really in front (window-state,
     *                           click, or scroll from that app)
     * @param lastInteractionMs  last touch on the overlay itself
     */
    static int watchdogDecision(boolean overlayUp,
                                boolean foregroundMatches,
                                long nowMs,
                                long shownAtMs,
                                long lastConfirmAtMs,
                                long lastInteractionMs) {
        if (!overlayUp) return KEEP;
        // Known to be over the wrong app / launcher / recents: gone now.
        if (!foregroundMatches) return DISMISS_WRONG_FOREGROUND;
        long lastProof = Math.max(shownAtMs,
                Math.max(lastConfirmAtMs, lastInteractionMs));
        if (nowMs - lastProof >= AUTO_DISMISS_MS) return DISMISS_STALE;
        return KEEP;
    }

    /** True if (x, y) is inside any corner escape zone. */
    static boolean isEscapeCorner(float x, float y,
                                  int width, int height, int cornerPx) {
        if (width <= 0 || height <= 0 || cornerPx <= 0) return false;
        boolean left = x <= cornerPx;
        boolean right = x >= width - cornerPx;
        boolean top = y <= cornerPx;
        boolean bottom = y >= height - cornerPx;
        return (left || right) && (top || bottom);
    }

    /**
     * Overlay window bounds (1.4): the whole screen EXACTLY up
     * to the real system bar edges, like a normal app window
     * (Instagram). Insets are used as reported — no minimum
     * strips are added beyond them. The earlier usable gap
     * came from minimum 48/24dp strips larger than the real
     * nav area, which exposed the guarded app beneath; with
     * exact insets there is no exposed strip at all: the gate
     * reaches the nav bar edge, and the nav bar area itself
     * stays system-owned, so nav keys are visible and work
     * natively. Zero insets (bars hidden) = truly full screen;
     * swiping reveals the bars over it natively.
     *
     * Only nonsense is corrected: negative insets become 0,
     * and insets are clamped so a positive-size window always
     * remains inside the screen.
     *
     * @return {x, y, width, height}
     */
    static int[] computeBounds(int screenW, int screenH,
                               int insetLeft, int insetTop,
                               int insetRight, int insetBottom) {
        int w = Math.max(1, screenW);
        int h = Math.max(1, screenH);
        int left = clamp(insetLeft, 0, w - 1);
        int top = clamp(insetTop, 0, h - 1);
        int right = clamp(insetRight, 0, w - 1 - left);
        int bottom = clamp(insetBottom, 0, h - 1 - top);
        return new int[]{left, top, w - left - right, h - top - bottom};
    }

    /**
     * True screen size for bounds math (1.6 coverage accuracy).
     * getMaximumWindowMetrics() bounds can already exclude the
     * system bars on some OEM builds; subtracting the bar insets
     * from such bounds a second time leaves a sliver of the
     * guarded app showing inside the allowed area (a past
     * screenshot). Cross-check against the real display size
     * and use the larger matching-orientation dimensions, so
     * insets are subtracted exactly once, from the real screen.
     * A real size in the opposite orientation (stale rotation)
     * is ignored.
     *
     * @return {screenW, screenH}
     */
    static int[] resolveScreenSize(int boundsW, int boundsH,
                                   int realW, int realH) {
        if (boundsW <= 0 || boundsH <= 0) {
            return new int[]{Math.max(0, realW), Math.max(0, realH)};
        }
        boolean boundsLandscape = boundsW > boundsH;
        boolean realLandscape = realW > realH;
        if (realW <= 0 || realH <= 0
                || boundsLandscape != realLandscape) {
            return new int[]{boundsW, boundsH};
        }
        return new int[]{Math.max(boundsW, realW),
                Math.max(boundsH, realH)};
    }

    /**
     * Insets that define the area BETWEEN the system bars:
     * status bar + navigation bar only, max per side.
     * Mandatory/system-gesture insets must NOT be unioned in:
     * the home/back gesture areas are taller/wider than the
     * bars themselves, so unioning them shrank the popup
     * inside the bar edges and left uncovered gaps of the
     * guarded app showing between popup and bars.
     * The nav bar strip itself (covered by the non-touchable
     * scrim) is where swipe-up starts, so gestures still pass.
     * @param status {l,t,r,b} status-bar insets
     * @param nav    {l,t,r,b} navigation-bar insets
     * @return {l,t,r,b} bar-only insets
     */
    /**
     * Main popup insets: system bars AND gesture areas. The
     * touchable popup must never sit in the bottom home-gesture
     * strip or the left/right back-gesture edges, or gesture
     * navigation fights the popup (swipes land on it instead of
     * the system). Those strips get non-touchable scrims
     * instead: content hidden, gestures pass straight through.
     * @return {l,t,r,b} max of bar and gesture insets per side
     */
    static int[] popupInsets(int[] bar, int[] gesture) {
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            int a = bar != null && i < bar.length ? bar[i] : 0;
            int b = gesture != null && i < gesture.length
                    ? gesture[i] : 0;
            out[i] = Math.max(0, Math.max(a, b));
        }
        return out;
    }

    /**
     * Non-touchable scrim strips covering everything on screen
     * OUTSIDE the main popup rect (bar + gesture strips), so
     * popup + scrims tile the display with no uncovered gap
     * while every gesture area stays system-owned.
     * @return list of {x,y,width,height}
     */
    static java.util.List<int[]> scrimStripsAround(
            int screenW, int screenH, int[] main) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        int w = Math.max(1, screenW), h = Math.max(1, screenH);
        int x = clamp(main[0], 0, w - 1);
        int y = clamp(main[1], 0, h - 1);
        int mw = clamp(main[2], 1, w - x);
        int mh = clamp(main[3], 1, h - y);
        if (y > 0) out.add(new int[]{0, 0, w, y});
        if (y + mh < h) {
            out.add(new int[]{0, y + mh, w, h - y - mh});
        }
        if (x > 0) out.add(new int[]{0, y, x, mh});
        if (x + mw < w) {
            out.add(new int[]{x + mw, y, w - x - mw, mh});
        }
        return out;
    }

    static int[] barOnlyInsets(int[] status, int[] nav) {
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            int a = status != null && i < status.length
                    ? status[i] : 0;
            int b = nav != null && i < nav.length ? nav[i] : 0;
            out[i] = Math.max(0, Math.max(a, b));
        }
        return out;
    }

    /** Whole real display, including behind system bars. */
    static int[] fullScreenBounds(int screenW, int screenH) {
        return new int[]{0, 0, Math.max(1, screenW),
                Math.max(1, screenH)};
    }

    /** Scrim alpha over system-bar strips. Overlay windows draw
     *  ABOVE the status/nav bars, so a fully opaque scrim would
     *  hide the keys themselves; 214/255 hides the guarded app's
     *  content behind the bars (a faint ghost at most) while the
     *  white status/nav keys still show through and every tap /
     *  swipe passes to the system (scrims are non-touchable). */
    static final int BAR_SCRIM_ALPHA = 214;

    /**
     * System-bar strips NOT covered by the main overlay window.
     * Overlay windows (2032/2038) draw above the status/nav bars,
     * so an opaque full-display cover hides the nav keys and eats
     * the swipe-up gesture. The main window therefore ends exactly
     * at the bar edges (computeBounds) and each bar strip gets a
     * separate NON-TOUCHABLE translucent scrim: keys show through,
     * taps and the bottom swipe pass to the system.
     * @return list of {x,y,width,height} strips (top,bottom,left,right)
     */
    static java.util.List<int[]> barScrimStrips(int screenW, int screenH,
            int insetLeft, int insetTop, int insetRight, int insetBottom) {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        int w = Math.max(1, screenW), h = Math.max(1, screenH);
        int l = clamp(insetLeft, 0, w - 1), t = clamp(insetTop, 0, h - 1);
        int r = clamp(insetRight, 0, w - 1 - l);
        int b = clamp(insetBottom, 0, h - 1 - t);
        if (t > 0) out.add(new int[]{0, 0, w, t});
        if (b > 0) out.add(new int[]{0, h - b, w, b});
        if (l > 0) out.add(new int[]{0, t, l, h - t - b});
        if (r > 0) out.add(new int[]{w - r, t, r, h - t - b});
        return out;
    }

    /**
     * Search popup bounds: full screen until Continue to search;
     * then only below the search bar, but always to the bottom
     * edge so no Explore grid can peek under navigation keys.
     */
    static int[] searchCoverBounds(int screenW, int screenH,
                                   float searchBarBottomFrac,
                                   boolean continueSearch) {
        int w = Math.max(1, screenW), h = Math.max(1, screenH);
        if (!continueSearch) return fullScreenBounds(w, h);
        float frac = searchBarBottomFrac > 0
                ? searchBarBottomFrac : 0.14f;
        frac = Math.max(0.06f, Math.min(0.30f, frac));
        int top = Math.round(h * frac);
        top = Math.max(1, Math.min(top, h - 1));
        return new int[]{0, top, w, h - top};
    }

    static final int WINDOW_ACCESSIBILITY_OVERLAY = 2032;
    static final int WINDOW_APPLICATION_OVERLAY = 2038;

    /** Display-over-apps when granted; accessibility fallback. */
    static int overlayWindowType(boolean canDrawOverlays) {
        return canDrawOverlays ? WINDOW_APPLICATION_OVERLAY
                : WINDOW_ACCESSIBILITY_OVERLAY;
    }

    /** Short overlay fade; content is never staggered in. */
    static final long OVERLAY_FADE_MS = 160;

    /** Fade-out when leaving Search/Reels for an allowed
     *  surface. The window stops taking touches immediately;
     *  only the visual fade runs, so there is no lag or trap. */
    static final long OVERLAY_FADE_OUT_MS = 120;

    /**
     * Grace after "Continue to search": the popup is already gone
     * and Instagram's search field is being focused. A scan in
     * this window may still see the unfocused Explore grid; it
     * must not re-cover before focus/keyboard land.
     */
    static final long SEARCH_CONTINUE_GRACE_MS = 2_500;

    /**
     * Cover the Explore grid only while it is really the surface:
     * not while the user is searching (field focused or results
     * up) and not during the Continue grace window. Returning to
     * the unfocused grid after searching re-covers it, so grid
     * Reels still cannot be opened or previewed.
     */
    static boolean shouldCoverSearch(boolean gridActive,
                                     boolean continueActive,
                                     boolean searchFocused,
                                     boolean searchResults,
                                     long msSinceContinue) {
        if (!gridActive) return false;
        if (searchFocused || searchResults) return false;
        if (continueActive
                && msSinceContinue < SEARCH_CONTINUE_GRACE_MS) {
            return false;
        }
        return true;
    }

    /** Immediate event scan, bounded only by a short interval. */
    static long scanDelayMs(long debounceMs, long minIntervalMs,
                            long sinceLastMs) {
        return Math.max(debounceMs,
                minIntervalMs - Math.max(0, sinceLastMs));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(v, Math.max(lo, hi)));
    }
}
