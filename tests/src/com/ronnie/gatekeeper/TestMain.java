package com.ronnie.gatekeeper;

import android.content.Context;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;

/**
 * JVM tests of the real Prefs state machine with a fake clock.
 * A fresh Prefs over the same backing map = process restart / phone
 * restart (only persisted state survives).
 *
 * Rules: gate asks every opening and every choice is timed.
 * When ANY picked time runs out, the WHOLE app is blocked for
 * 45 minutes (v4.3); no entry during the block, then gate again.
 * The daily scrolling cap, once chosen, locks for 24 hours.
 * Instagram every choice: 5/10/15/20 min; daily scrolling 0/10/20.
 * YouTube specific/learn: 5/10/15/20/30/45 min (30 preselected). Scrolling: 5/10/15/20 min; daily cap
 * (default 20, choice 0/20/30)
 * blocks Reels/Shorts till midnight. Leaving pauses any session
 * clock. Apps independent. No in-app disable/pause switch.
 */
public class TestMain {
    static int passed = 0, failed = 0;
    static final long MIN = 60_000L, SEC = 1000L, HOUR = 60 * MIN;
    static final int IG = Prefs.APP_INSTAGRAM, YT = Prefs.APP_YOUTUBE;

    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS  " + name); }
        else { failed++; System.out.println("FAIL  " + name); }
    }
    static void eq(String name, long got, long want) {
        check(name + " [got=" + got + " want=" + want + "]", got == want);
    }
    static long at(int y, int mo, int d, int h, int mi) {
        Calendar c = Calendar.getInstance();
        c.set(y, mo - 1, d, h, mi, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
    static ShortFormDetector.Node node(String id, String cls, String desc,
                                       ShortFormDetector.Node... kids) {
        ShortFormDetector.Node n = new ShortFormDetector.Node(id, cls, desc);
        for (ShortFormDetector.Node k : kids) n.add(k);
        return n;
    }
    static ShortFormDetector.Node pad(ShortFormDetector.Node root) {
        for (int i = 0; i < 25; i++) {
            root.add(node("com.example:id/filler_" + i,
                    "android.widget.TextView", ""));
        }
        return root;
    }

    public static void main(String[] args) {
        long t0 = at(2026, 12, 14, 10, 0);

        // ---- 1. Chips are exactly 5/10/15/20
        {
            eq("four chips", Prefs.SESSION_OPTIONS_MIN.length, 4);
            eq("chip 5", Prefs.SESSION_OPTIONS_MIN[0], 5);
            eq("chip 10", Prefs.SESSION_OPTIONS_MIN[1], 10);
            eq("chip 15", Prefs.SESSION_OPTIONS_MIN[2], 15);
            eq("chip 20", Prefs.SESSION_OPTIONS_MIN[3], 20);
            eq("four IG real-reason chips",
                    Prefs.IG_REAL_SESSION_OPTIONS_MIN.length, 4);
            eq("IG real chip max 20",
                    Prefs.IG_REAL_SESSION_OPTIONS_MIN[3], 20);
            eq("IG daily cap options 0/10/20",
                    Prefs.IG_SCROLL_CAP_OPTIONS_MIN.length
                            + Prefs.IG_SCROLL_CAP_OPTIONS_MIN[1]
                            + Prefs.IG_SCROLL_CAP_OPTIONS_MIN[2], 33);
            eq("six YT real-reason chips", Prefs.REAL_SESSION_OPTIONS_MIN.length, 6);
            eq("YT real chip 45", Prefs.REAL_SESSION_OPTIONS_MIN[5], 45);
            check("IG message card label Message/Story",
                    Prefs.INTENT_LABEL[IG][Prefs.INTENT_FIRST]
                            .equals("Message/Story"));
            eq("v4.3 whole-app block is 45 min", Prefs.APP_BLOCK_MIN, 45);
        }

        // ---- 2. Any real-reason expiry -> whole-app 45m block
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            eq("fresh FREE", p.reconcileState(IG, t0), Prefs.STATE_FREE);
            check("zero time refused for message",
                    !p.startSession(IG, Prefs.INTENT_FIRST, 0, t0));
            check("message 10 starts",
                    p.startSession(IG, Prefs.INTENT_FIRST, 10, t0));
            eq("message planned 10", p.sessionPlannedMin(IG), 10);
            eq("message still in session at 9m",
                    p.reconcileState(IG, t0 + 9 * MIN), Prefs.STATE_SESSION);
            eq("message remaining 1m",
                    p.sessionRemainingMs(IG, t0 + 9 * MIN), MIN);
            eq("message time up -> BLOCKED",
                    p.reconcileState(IG, t0 + 10 * MIN), Prefs.STATE_BLOCKED);
            eq("whole-app block 45m",
                    p.appBlockRemainingMs(IG, t0 + 10 * MIN), 45 * MIN);
            check("no message entry during block",
                    !p.startSession(IG, Prefs.INTENT_FIRST, 10,
                            t0 + 20 * MIN));
            check("no create entry during block",
                    !p.startSession(IG, Prefs.INTENT_SECOND, 10,
                            t0 + 20 * MIN));
            check("no scrolling entry during block",
                    !p.startSession(IG, Prefs.INTENT_SCROLL, 5,
                            t0 + 20 * MIN));
            eq("maxSession zero during block",
                    p.maxSessionMs(IG, Prefs.INTENT_FIRST, t0 + 20 * MIN), 0);
            check("still blocked at old 30m mark",
                    p.appBlockActive(IG, t0 + 40 * MIN));
            eq("block ends by itself -> FREE",
                    p.reconcileState(IG, t0 + 55 * MIN), Prefs.STATE_FREE);
            eq("no scrolling counted", p.scrollUsedTodayMs(IG, t0), 0);
            check("create 20 starts after block",
                    p.startSession(IG, Prefs.INTENT_SECOND, 20,
                            t0 + 55 * MIN));
            eq("create time up -> BLOCKED",
                    p.reconcileState(IG, t0 + 75 * MIN), Prefs.STATE_BLOCKED);
            eq("block ends again -> FREE",
                    p.reconcileState(IG, t0 + 145 * MIN), Prefs.STATE_FREE);
            eq("maxSession IG real reason 20m",
                    p.maxSessionMs(IG, Prefs.INTENT_FIRST, t0 + 145 * MIN),
                    20 * MIN);
            eq("maxSession YT real reason 45m",
                    p.maxSessionMs(YT, Prefs.INTENT_FIRST, t0 + 145 * MIN),
                    45 * MIN);
            check("IG real session clamps to 20",
                    p.startSession(IG, Prefs.INTENT_FIRST, 120,
                            t0 + 145 * MIN)
                            && p.sessionPlannedMin(IG) == 20);
        }

        // ---- 3. Scrolling cycle: pick -> time up -> 45 block -> again
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            check("scroll 10 starts",
                    p.startSession(IG, Prefs.INTENT_SCROLL, 10, t0));
            eq("planned 10", p.sessionPlannedMin(IG), 10);
            eq("time up -> BLOCKED", p.reconcileState(IG, t0 + 10 * MIN),
                    Prefs.STATE_BLOCKED);
            eq("block 45m", p.appBlockRemainingMs(IG, t0 + 10 * MIN),
                    45 * MIN);
            check("still blocked at old 15m mark",
                    p.appBlockActive(IG, t0 + 25 * MIN));
            check("scrolling refused during block",
                    !p.startSession(IG, Prefs.INTENT_SCROLL, 5, t0 + 12 * MIN));
            check("messaging refused during whole-app block",
                    !p.startSession(IG, Prefs.INTENT_FIRST, 10, t0 + 12 * MIN));
            eq("block served -> FREE",
                    p.reconcileState(IG, t0 + 55 * MIN), Prefs.STATE_FREE);
            check("scrolling back after block",
                    p.startSession(IG, Prefs.INTENT_SCROLL, 5, t0 + 55 * MIN));
            eq("second session time up -> BLOCKED",
                    p.reconcileState(IG, t0 + 60 * MIN), Prefs.STATE_BLOCKED);
            eq("second block 45m",
                    p.appBlockRemainingMs(IG, t0 + 60 * MIN), 45 * MIN);
            eq("scrolling counted 15m", p.scrollUsedTodayMs(IG, t0), 15 * MIN);
        }

        // ---- 4. Scrolling clamped to 20 and to remaining daily budget
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            check("scroll start ok",
                    p.startSession(IG, Prefs.INTENT_SCROLL, 45, t0));
            eq("clamped 20m", p.sessionPlannedMin(IG), 20);
            eq("maxSession scroll 20m",
                    p.maxSessionMs(YT, Prefs.INTENT_SCROLL, t0), 20 * MIN);
        }

        // ---- 5. 20 min/day IG cap: whole block, then Reels day-block
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            check("IG cap 30 refused", !p.setScrollCapMin(IG, 30, t0));
            check("IG cap 10 accepted", p.setScrollCapMin(IG, 10, t0));
            eq("IG cap is 10", p.scrollCapMin(IG), 10);
            // Restore 20 for the cap-reached flow below via a
            // fresh store (24h lock correctly blocks re-choice).
            disk = new HashMap<>();
            p = new Prefs(new Context(disk));
            long t = t0;
            p.startSession(IG, Prefs.INTENT_SCROLL, 20, t);
            eq("first scroll expiry -> BLOCKED",
                    p.reconcileState(IG, t + 20 * MIN), Prefs.STATE_BLOCKED);
            t += 65 * MIN;
            check("scroll refused at cap after block",
                    !p.startSession(IG, Prefs.INTENT_SCROLL, 10, t));
            eq("cap session already blocked then served",
                    p.reconcileState(IG, t), Prefs.STATE_FREE);
            check("cap reached", p.scrollCapReached(IG, t));
            check("cap block served by t",
                    !p.appBlockActive(IG, t));
            eq("cap block ends -> FREE (gate returns)",
                    p.reconcileState(IG, t), Prefs.STATE_FREE);
            check("scrolling refused rest of day",
                    !p.startSession(IG, Prefs.INTENT_SCROLL, 5, t + 3 * HOUR));
            check("messaging choosable after block at cap",
                    p.startSession(IG, Prefs.INTENT_FIRST, 10, t + 3 * HOUR));
            eq("messaging at cap expiry -> BLOCKED",
                    p.reconcileState(IG, t + 3 * HOUR + 10 * MIN),
                    Prefs.STATE_BLOCKED);
            eq("messaging block ends -> FREE",
                    p.reconcileState(IG, t + 3 * HOUR + 55 * MIN),
                    Prefs.STATE_FREE);
            check("creating choosable after block at cap",
                    p.startSession(IG, Prefs.INTENT_SECOND, 15, t + 4 * HOUR));
            // Next day: fresh scrolling budget (session may be paused
            // from yesterday; starting scrolling replaces it in test).
            long tomorrow = at(2026, 12, 15, 9, 0);
            check("scrolling back tomorrow",
                    !p.scrollCapReached(IG, tomorrow)
                            && p.startSession(IG, Prefs.INTENT_SCROLL, 5,
                                    tomorrow));
        }

        // ---- 6. Leaving pauses scrolling; remaining remembered
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            p.startSession(IG, Prefs.INTENT_SCROLL, 10, t0);
            eq("leave after 4m: SESSION",
                    p.pauseSession(IG, t0 + 4 * MIN), Prefs.STATE_SESSION);
            eq("remaining 6m remembered",
                    p.sessionRemainingMs(IG, t0 + 4 * MIN), 6 * MIN);
            check("no block for leaving early",
                    !p.appBlockActive(IG, t0 + 4 * MIN));
            eq("away 3h: still SESSION, remaining intact",
                    p.sessionRemainingMs(IG, t0 + 3 * HOUR), 6 * MIN);
            long back = t0 + 3 * HOUR;
            p.resumeSession(IG, back);
            eq("final 6m -> BLOCKED",
                    p.reconcileState(IG, back + 6 * MIN), Prefs.STATE_BLOCKED);
            check("block imposed", p.appBlockActive(IG, back + 6 * MIN));
            eq("scrolling counted 10m", p.scrollUsedTodayMs(IG, t0), 10 * MIN);
        }

        // ---- 7. No real-reason daily cap: 6h messaging + blocks
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            long t = at(2026, 12, 14, 6, 0);
            for (int i = 0; i < 12; i++) {
                check("message 20m round " + i + " starts",
                        p.startSession(IG, Prefs.INTENT_FIRST, 20, t));
                eq("round " + i + " time up -> BLOCKED",
                        p.reconcileState(IG, t + 20 * MIN),
                        Prefs.STATE_BLOCKED);
                check("round " + i + " block imposed",
                        p.appBlockActive(IG, t + 20 * MIN));
                eq("round " + i + " block ends -> FREE",
                        p.reconcileState(IG, t + 65 * MIN), Prefs.STATE_FREE);
                t += 65 * MIN;
            }
            eq("4h messaging tracked", p.trackedMs(
                    Prefs.dayKeyForMs(t0), IG, Prefs.INTENT_FIRST), 4 * HOUR);
            eq("messaging never counts toward scrolling cap",
                    p.scrollUsedTodayMs(IG, t0), 0);
            check("scrolling still available after 4h messaging",
                    p.startSession(IG, Prefs.INTENT_SCROLL, 20, t));
        }

        // ---- 8. YouTube mirror: same block, independent
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            check("YT scroll 15 starts",
                    p.startSession(YT, Prefs.INTENT_SCROLL, 15, t0));
            eq("YT time up -> BLOCKED",
                    p.reconcileState(YT, t0 + 15 * MIN), Prefs.STATE_BLOCKED);
            check("YouTube whole-app blocked",
                    p.appBlockActive(YT, t0 + 15 * MIN));
            check("IG unaffected by YT block",
                    p.startSession(IG, Prefs.INTENT_SCROLL, 5, t0 + 15 * MIN));
            p.pauseSession(IG, t0 + 16 * MIN);
            check("YT specific refused during whole-app block",
                    !p.startSession(YT, Prefs.INTENT_FIRST, 30, t0 + 16 * MIN));
            eq("YT block ends -> FREE",
                    p.reconcileState(YT, t0 + 60 * MIN), Prefs.STATE_FREE);
            check("YT specific 30 starts after block",
                    p.startSession(YT, Prefs.INTENT_FIRST, 30, t0 + 60 * MIN));
            eq("YT specific time up -> BLOCKED",
                    p.reconcileState(YT, t0 + 90 * MIN), Prefs.STATE_BLOCKED);
            eq("YT second block ends -> FREE",
                    p.reconcileState(YT, t0 + 135 * MIN), Prefs.STATE_FREE);
            check("YT learn starts after block",
                    p.startSession(YT, Prefs.INTENT_SECOND, 15,
                            t0 + 135 * MIN));
        }

        // ---- 9. Persistence across restart (block + counter + session)
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            p.startSession(IG, Prefs.INTENT_SCROLL, 10, t0);
            p.reconcileState(IG, t0 + 10 * MIN); // block starts
            Prefs p2 = new Prefs(new Context(disk)); // restart
            eq("block state survives restart",
                    p2.reconcileState(IG, t0 + 12 * MIN), Prefs.STATE_BLOCKED);
            check("block survives restart",
                    p2.appBlockActive(IG, t0 + 12 * MIN));
            eq("counter survives restart",
                    p2.scrollUsedTodayMs(IG, t0), 10 * MIN);
            check("no entry after restart during block",
                    !p2.startSession(IG, Prefs.INTENT_FIRST, 5, t0 + 12 * MIN));
            // Paused scrolling session survives restart.
            Map<String, Object> disk2 = new HashMap<>();
            Prefs q = new Prefs(new Context(disk2));
            q.startSession(YT, Prefs.INTENT_SCROLL, 15, t0);
            q.pauseSession(YT, t0 + 5 * MIN);
            Prefs q2 = new Prefs(new Context(disk2));
            eq("paused remaining survives restart",
                    q2.sessionRemainingMs(YT, t0 + HOUR), 10 * MIN);
            check("paused session imposed no block",
                    !q2.appBlockActive(YT, t0 + HOUR));
        }

        // ---- 10. Block elapsed while off; cap across midnight accrual
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            p.startSession(IG, Prefs.INTENT_SCROLL, 5, t0);
            // Phone off past session end + block: nothing to enforce.
            eq("late discovery -> FREE",
                    p.reconcileState(IG, t0 + 2 * HOUR), Prefs.STATE_FREE);
            check("no stale block", !p.appBlockActive(IG, t0 + 2 * HOUR));
            check("scrolling available", p.startSession(
                    IG, Prefs.INTENT_SCROLL, 5, t0 + 2 * HOUR));
            // Session crossing midnight accrues to both days.
            Map<String, Object> disk2 = new HashMap<>();
            Prefs q = new Prefs(new Context(disk2));
            long late = at(2026, 12, 14, 23, 55);
            q.startSession(IG, Prefs.INTENT_SCROLL, 10, late);
            eq("midnight expiry -> BLOCKED",
                    q.reconcileState(IG, late + 10 * MIN),
                    Prefs.STATE_BLOCKED);
            eq("5m counted day 1", q.scrollUsedMs("2026-12-14", IG), 5 * MIN);
            eq("5m counted day 2", q.scrollUsedMs("2026-12-15", IG), 5 * MIN);
        }

        // ---- 11. Last choice (per family) + stats; no disable switch
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            eq("IG real-reason default pick 20",
                    p.lastMinutes(IG, Prefs.INTENT_FIRST), 20);
            eq("IG create default pick 20",
                    p.lastMinutes(IG, Prefs.INTENT_SECOND), 20);
            eq("YT real-reason default pick 30",
                    p.lastMinutes(YT, Prefs.INTENT_FIRST), 30);
            eq("YT learn default pick 30",
                    p.lastMinutes(YT, Prefs.INTENT_SECOND), 30);
            p.recordLastChoice(IG, Prefs.INTENT_SCROLL, 15);
            eq("last intention", p.lastIntention(IG), Prefs.INTENT_SCROLL);
            eq("last scrolling minutes", p.lastMinutes(IG), 15);
            p.recordLastChoice(IG, Prefs.INTENT_SCROLL, 45);
            eq("scrolling minutes clamped to chip world",
                    p.lastMinutes(IG), 20);
            p.recordLastChoice(IG, Prefs.INTENT_FIRST, 45);
            eq("IG last real minutes capped at 20",
                    p.lastMinutes(IG, Prefs.INTENT_FIRST), 20);
            eq("real pick does not disturb scrolling pick",
                    p.lastMinutes(IG), 20);
            p.recordLastChoice(YT, Prefs.INTENT_SECOND, 30);
            eq("YT last real minutes 30",
                    p.lastMinutes(YT, Prefs.INTENT_SECOND), 30);
            p.recordOpen(IG, Prefs.INTENT_SCROLL);
            p.recordResisted(IG);
            // recordOpen/recordResisted stamp the real today.
            eq("opens counted", p.opens(Prefs.todayKey(), IG), 1);
            eq("resisted counted", p.resisted(Prefs.todayKey(), IG), 1);
        }

        // ---- symmetric: any intention expiry blocks, both apps
        for (int app : new int[]{IG, YT}) {
            String tag = app == IG ? "IG" : "YT";
            for (int intention : new int[]{Prefs.INTENT_FIRST,
                    Prefs.INTENT_SECOND, Prefs.INTENT_SCROLL}) {
                Map<String, Object> disk = new HashMap<>();
                Prefs p = new Prefs(new Context(disk));
                check(tag + " intention " + intention + " starts",
                        p.startSession(app, intention, 5, t0));
                eq(tag + " intention " + intention + " expiry -> BLOCKED",
                        p.reconcileState(app, t0 + 5 * MIN),
                        Prefs.STATE_BLOCKED);
                eq(tag + " intention " + intention + " block 45m",
                        p.appBlockRemainingMs(app, t0 + 5 * MIN), 45 * MIN);
                check(tag + " intention " + intention
                                + " no entry during block",
                        !p.startSession(app, Prefs.INTENT_FIRST, 5,
                                t0 + 10 * MIN));
                eq(tag + " intention " + intention + " block ends",
                        p.reconcileState(app, t0 + 50 * MIN),
                        Prefs.STATE_FREE);
            }

            // Leaving pauses a real-reason clock; remaining kept.
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            check(tag + " real 20 starts",
                    p.startSession(app, Prefs.INTENT_FIRST, 20, t0));
            eq(tag + " real leave after 7m: SESSION (paused)",
                    p.pauseSession(app, t0 + 7 * MIN), Prefs.STATE_SESSION);
            check(tag + " leaving early imposes no block",
                    !p.appBlockActive(app, t0 + 7 * MIN));
            eq(tag + " real remaining 13m remembered",
                    p.sessionRemainingMs(app, t0 + 3 * HOUR), 13 * MIN);
            Prefs p2 = new Prefs(new Context(disk)); // restart
            eq(tag + " real remaining survives restart",
                    p2.sessionRemainingMs(app, t0 + 4 * HOUR), 13 * MIN);
            long back = t0 + 4 * HOUR;
            p2.resumeSession(app, back);
            eq(tag + " real final 13m -> BLOCKED",
                    p2.reconcileState(app, back + 13 * MIN),
                    Prefs.STATE_BLOCKED);
            check(tag + " real expiry imposes whole-app block",
                    p2.appBlockActive(app, back + 13 * MIN));
            eq(tag + " real time tracked 20m", p2.trackedMs(
                    Prefs.dayKeyForMs(t0), app, Prefs.INTENT_FIRST),
                    20 * MIN);
            eq(tag + " real time not scrolling cap", p2.scrollUsedMs(
                    Prefs.dayKeyForMs(t0), app), 0);
            check(tag + " real refused during block",
                    !p2.startSession(app, Prefs.INTENT_SECOND, 45,
                            back + 13 * MIN));
            eq(tag + " real block ends -> FREE",
                    p2.reconcileState(app, back + 58 * MIN),
                    Prefs.STATE_FREE);
            check(tag + " real choose again 45 after block",
                    p2.startSession(app, Prefs.INTENT_SECOND, 45,
                            back + 58 * MIN));
            eq(tag + " real second expiry -> BLOCKED",
                    p2.reconcileState(app, back + 103 * MIN),
                    Prefs.STATE_BLOCKED);
        }

        // ---- migrations: old paused gate, untimed session, old rest
        {
            Map<String, Object> disk = new HashMap<>();
            disk.put("v33_migrated", true);
            disk.put("gate_on", false);
            disk.put("state_ig_session_active", true);
            disk.put("state_ig_session_intention", Prefs.INTENT_FIRST);
            disk.put("state_ig_session_planned_min", 0);
            disk.put("state_ig_session_remaining_ms", 0L);
            disk.put("state_ig_session_running_since", t0);
            Prefs p = new Prefs(new Context(disk));
            check("migration drops old gate_on key",
                    !disk.containsKey("gate_on"));
            eq("migration gives live real session a clock",
                    p.sessionRemainingMs(IG, t0), 20 * MIN);
            eq("migrated real session expiry -> BLOCKED",
                    p.reconcileState(IG, t0 + 20 * MIN),
                    Prefs.STATE_BLOCKED);
            eq("migration preselects IG real-reason 20",
                    p.lastMinutes(IG, Prefs.INTENT_FIRST), 20);

            // v3.7 Reels-only rest becomes whole-app block on update.
            Map<String, Object> disk2 = new HashMap<>();
            long until = System.currentTimeMillis() + 12 * MIN;
            disk2.put("v33_migrated", true);
            disk2.put("v36_migrated", true);
            disk2.put("v37_migrated", true);
            disk2.put("state_yt_scroll_rest_until", until);
            Prefs q = new Prefs(new Context(disk2));
            check("migration converts old rest to whole-app block",
                    q.appBlockActive(YT, System.currentTimeMillis()));
            check("migration removes old rest key",
                    !disk2.containsKey("state_yt_scroll_rest_until"));
            eq("migrated block state",
                    q.reconcileState(YT, System.currentTimeMillis()),
                    Prefs.STATE_BLOCKED);
        }

        // ---- 16. Overlay safety: exact-inset bounds (1.4),
        // watchdog, escape corners. The window fills the
        // whole screen exactly up to the real system bar
        // edges — no minimum strips beyond the reported
        // insets, so there is no exposed strip of the guarded
        // app to tap through, and the nav bar area stays
        // system-owned (nav keys visible, work natively).
        {
            // Portrait 3-button: status 80, nav 132.
            int[] b = OverlaySafety.computeBounds(1080, 2400,
                    0, 80, 0, 132);
            eq("3-button: x at edge", b[0], 0);
            eq("3-button: y below status bar", b[1], 80);
            eq("3-button: full width", b[2], 1080);
            eq("3-button: reaches nav bar edge exactly",
                    b[1] + b[3], 2400 - 132);
            // Gesture nav: small inset used as-is, NOT raised
            // to a minimum (that was the usable gap).
            b = OverlaySafety.computeBounds(1080, 2400,
                    0, 80, 0, 30);
            eq("gesture: tiny inset exact, no minimum added",
                    b[1] + b[3], 2400 - 30);
            // Hidden bars: zero insets = truly full screen.
            b = OverlaySafety.computeBounds(1080, 2400,
                    0, 0, 0, 0);
            eq("hidden bars: full screen x/y", b[0] + b[1], 0);
            eq("hidden bars: full width", b[2], 1080);
            eq("hidden bars: full height", b[3], 2400);
            // Landscape side nav bars, right and left.
            b = OverlaySafety.computeBounds(2400, 1080,
                    0, 66, 132, 0);
            eq("landscape right nav: reaches bar edge",
                    b[0] + b[2], 2400 - 132);
            eq("landscape right nav: x at edge", b[0], 0);
            b = OverlaySafety.computeBounds(2400, 1080,
                    132, 66, 0, 0);
            eq("landscape left nav: x past bar", b[0], 132);
            eq("landscape left nav: reaches right edge",
                    b[0] + b[2], 2400);
            // Cutout + bars combined, all exact.
            b = OverlaySafety.computeBounds(1080, 2400,
                    40, 90, 40, 132);
            eq("cutout: x exact", b[0], 40);
            eq("cutout: width exact", b[2], 1080 - 80);
            eq("cutout: bottom exact", b[1] + b[3], 2400 - 132);
            // Negative insets never pull window off-screen.
            b = OverlaySafety.computeBounds(1080, 2400,
                    -50, -50, -50, -50);
            eq("negative insets: full screen", b[2] + b[3],
                    1080 + 2400);
            // Absurd insets clamp to a positive window inside
            // the screen, never negative size / off-screen.
            b = OverlaySafety.computeBounds(1080, 2400,
                    900, 2000, 900, 2000);
            check("absurd insets: positive size",
                    b[2] >= 1 && b[3] >= 1);
            check("absurd insets: inside screen",
                    b[0] >= 0 && b[1] >= 0
                            && b[0] + b[2] <= 1080
                            && b[1] + b[3] <= 2400);

            // Invariant sweep: for any sane insets the window
            // edges land EXACTLY on the inset edges — no
            // exposed strip, no overlap into the bars.
            int[] insetVals = {0, 10, 30, 66, 80, 132, 200};
            boolean sweepOk = true;
            for (int it : insetVals) for (int ib : insetVals)
                for (int il : insetVals) for (int ir : insetVals) {
                    int[] sb = OverlaySafety.computeBounds(
                            1080, 2400, il, it, ir, ib);
                    if (sb[0] != il || sb[1] != it
                            || sb[0] + sb[2] != 1080 - ir
                            || sb[1] + sb[3] != 2400 - ib) {
                        sweepOk = false;
                    }
                }
            check("inset sweep: edges exact, no exposed strip",
                    sweepOk);

            // 1.6 coverage accuracy: maximum-metrics bounds
            // that already exclude the bars must not have the
            // insets subtracted twice (sliver of the guarded
            // app inside the allowed area).
            int[] sz = OverlaySafety.resolveScreenSize(
                    720, 1420, 720, 1604);
            eq("resolve: real height wins over bar-less bounds",
                    sz[1], 1604);
            eq("resolve: width unchanged", sz[0], 720);
            sz = OverlaySafety.resolveScreenSize(720, 1604, 720, 1604);
            eq("resolve: equal sizes kept", sz[0] + sz[1], 720 + 1604);
            sz = OverlaySafety.resolveScreenSize(1604, 720, 720, 1604);
            eq("resolve: stale-rotation real size ignored",
                    sz[0] + sz[1], 1604 + 720);
            sz = OverlaySafety.resolveScreenSize(0, 0, 720, 1604);
            eq("resolve: no bounds falls back to real",
                    sz[0] + sz[1], 720 + 1604);
            sz = OverlaySafety.resolveScreenSize(720, 1604, 0, 0);
            eq("resolve: no real size keeps bounds",
                    sz[0] + sz[1], 720 + 1604);
            // End-to-end on Ronnie's screenshot geometry:
            // 720x1604, status 82, nav 89 (scaled px). Window
            // must span exactly between the bar edges.
            b = OverlaySafety.computeBounds(720, 1604, 0, 82, 0, 89);
            eq("screenshot: top at status edge", b[1], 82);
            eq("screenshot: bottom at nav edge", b[1] + b[3], 1604 - 89);
            eq("screenshot: full width", b[2], 720);

            // Watchdog decisions.
            long shown = t0;
            eq("watchdog: no overlay -> keep",
                    OverlaySafety.watchdogDecision(false, false, t0,
                            shown, shown, shown), OverlaySafety.KEEP);
            eq("watchdog: wrong foreground -> dismiss now",
                    OverlaySafety.watchdogDecision(true, false, t0 + SEC,
                            shown, shown, shown),
                    OverlaySafety.DISMISS_WRONG_FOREGROUND);
            eq("watchdog: fresh overlay -> keep",
                    OverlaySafety.watchdogDecision(true, true, t0 + 30 * SEC,
                            shown, shown, shown), OverlaySafety.KEEP);
            eq("watchdog: 59s idle -> keep",
                    OverlaySafety.watchdogDecision(true, true, t0 + 59 * SEC,
                            shown, shown, shown), OverlaySafety.KEEP);
            eq("watchdog: 60s no proof -> stale dismiss",
                    OverlaySafety.watchdogDecision(true, true, t0 + 60 * SEC,
                            shown, shown, shown),
                    OverlaySafety.DISMISS_STALE);
            eq("watchdog: interaction resets stale clock",
                    OverlaySafety.watchdogDecision(true, true, t0 + 90 * SEC,
                            shown, shown, t0 + 50 * SEC), OverlaySafety.KEEP);
            eq("watchdog: confirm event resets stale clock",
                    OverlaySafety.watchdogDecision(true, true, t0 + 90 * SEC,
                            shown, t0 + 50 * SEC, shown), OverlaySafety.KEEP);
            eq("watchdog: stale again 60s after last proof",
                    OverlaySafety.watchdogDecision(true, true, t0 + 110 * SEC,
                            shown, t0 + 50 * SEC, shown),
                    OverlaySafety.DISMISS_STALE);
            eq("watchdog cadence 250ms",
                    OverlaySafety.WATCHDOG_INTERVAL_MS, 250);
            eq("escape long-press 2s",
                    OverlaySafety.ESCAPE_LONG_PRESS_MS, 2_000);

            // Escape corners: all four, not the middle/edges.
            int W = 1080, H = 2000, C = 220;
            check("escape corner TL", OverlaySafety.isEscapeCorner(10, 10, W, H, C));
            check("escape corner TR", OverlaySafety.isEscapeCorner(W - 10, 10, W, H, C));
            check("escape corner BL", OverlaySafety.isEscapeCorner(10, H - 10, W, H, C));
            check("escape corner BR",
                    OverlaySafety.isEscapeCorner(W - 10, H - 10, W, H, C));
            check("center is not escape",
                    !OverlaySafety.isEscapeCorner(W / 2, H / 2, W, H, C));
            check("top edge middle is not escape",
                    !OverlaySafety.isEscapeCorner(W / 2, 10, W, H, C));
            check("left edge middle is not escape",
                    !OverlaySafety.isEscapeCorner(10, H / 2, W, H, C));
            check("zero size never escape",
                    !OverlaySafety.isEscapeCorner(0, 0, 0, 0, C));

            // System BACK mirrors each popup's exit button.
            eq("back: Reels popup -> go back in app",
                    OverlaySafety.backActionForOverlay(
                            OverlaySafety.OVERLAY_REELS),
                    OverlaySafety.BACK_GO_BACK_IN_APP);
            eq("back: Search cover -> go back in app",
                    OverlaySafety.backActionForOverlay(
                            OverlaySafety.OVERLAY_SEARCH),
                    OverlaySafety.BACK_GO_BACK_IN_APP);
            eq("back: gate -> go home (no gate bypass)",
                    OverlaySafety.backActionForOverlay(
                            OverlaySafety.OVERLAY_GATE),
                    OverlaySafety.BACK_GO_HOME);
            eq("back: app block -> go home (no block bypass)",
                    OverlaySafety.backActionForOverlay(
                            OverlaySafety.OVERLAY_APP_BLOCK),
                    OverlaySafety.BACK_GO_HOME);
            eq("back: celebrate -> go home",
                    OverlaySafety.backActionForOverlay(
                            OverlaySafety.OVERLAY_CELEBRATE),
                    OverlaySafety.BACK_GO_HOME);
            eq("back: none/unknown -> go home, never trap",
                    OverlaySafety.backActionForOverlay(
                            OverlaySafety.OVERLAY_NONE),
                    OverlaySafety.BACK_GO_HOME);
            eq("back: unknown kind -> go home, never trap",
                    OverlaySafety.backActionForOverlay(999),
                    OverlaySafety.BACK_GO_HOME);
        }

        // ---- v3.2: Reels/Shorts structure detection (fake trees)
        {
            // Instagram feed: Reels nav tab + tray must NOT flag.
            ShortFormDetector.Node feed = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/feed_timeline", "", "",
                            node("com.instagram.android:id/clips_tray", "", "",
                                    node("com.instagram.android:id/clips_thumbnail", "", ""),
                                    node("com.instagram.android:id/clips_title", "", ""),
                                    node("com.instagram.android:id/clips_author", "", ""))),
                    node("com.instagram.android:id/tab_bar", "", "",
                            node("", "", "Reels"))));
            eq("IG feed with Reels tray/tab not flagged",
                    ShortFormDetector.scan(IG, feed), 0);

            // Instagram post: no short-form markers.
            ShortFormDetector.Node post = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/media_image", "", ""),
                    node("com.instagram.android:id/caption_text", "", ""),
                    node("com.instagram.android:id/like_button", "", "")));
            eq("IG post not flagged", ShortFormDetector.scan(IG, post), 0);

            // Reels viewer: strong ID flags immediately.
            ShortFormDetector.Node reels = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/clips_viewer_view_pager", "", "")));
            eq("IG Reels viewer flagged",
                    ShortFormDetector.scan(IG, reels), 1);

            // Reels viewer variant: 4+ distinct medium clips_* IDs.
            ShortFormDetector.Node reels2 = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/clips_container", "", ""),
                    node("com.instagram.android:id/clips_overlay", "", ""),
                    node("com.instagram.android:id/clips_controls", "", ""),
                    node("com.instagram.android:id/clips_progress", "", "")));
            eq("IG Reels medium markers flagged",
                    ShortFormDetector.scan(IG, reels2), 1);

            // YouTube home: Shorts shelf + nav tab must NOT flag.
            ShortFormDetector.Node ytHome = pad(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/shorts_shelf", "", "",
                            node("com.google.android.youtube:id/shorts_thumbnail", "", ""),
                            node("com.google.android.youtube:id/shorts_title", "", "")),
                    node("com.google.android.youtube:id/bottom_bar", "", "",
                            node("", "", "Shorts"))));
            eq("YT home Shorts shelf/tab not flagged",
                    ShortFormDetector.scan(YT, ytHome), 0);

            // YouTube watch page with Shorts shelf: not flagged.
            ShortFormDetector.Node ytWatch = pad(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/watch_player", "", ""),
                    node("com.google.android.youtube:id/shorts_shelf", "", "",
                            node("com.google.android.youtube:id/shorts_thumbnail", "", ""))));
            eq("YT watch page not flagged",
                    ShortFormDetector.scan(YT, ytWatch), 0);

            // Shorts player: strong ID flags.
            ShortFormDetector.Node shorts = pad(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/shorts_player", "", "")));
            eq("YT Shorts player flagged",
                    ShortFormDetector.scan(YT, shorts), 1);

            // Tiny/loading tree: inconclusive, keep prior belief.
            eq("tiny tree inconclusive",
                    ShortFormDetector.scan(IG, node("", "FrameLayout", "")), -1);
            eq("null tree inconclusive", ShortFormDetector.scan(YT, null), -1);
        }

        // ---- v3.5: visibility, tab-selected, stories, real IDs
        {
            java.util.function.Function<ShortFormDetector.Node, ShortFormDetector.Node> pad2 = TestMain::pad;
            // Invisible kept-alive Reels fragment in feed/DMs: NO flag.
            ShortFormDetector.Node hidden = pad2.apply(node("", "FrameLayout", "",
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/clips_viewer_view_pager",
                            "", "", false, false)));
            eq("IG invisible Reels fragment not flagged",
                    ShortFormDetector.scan(IG, hidden), 0);

            // Stories viewer (reel_viewer_*) must NEVER flag.
            ShortFormDetector.Node story = pad2.apply(node("", "FrameLayout", "",
                    node("com.instagram.android:id/reel_viewer_container", "", ""),
                    node("com.instagram.android:id/reel_viewer_progress", "", ""),
                    node("com.instagram.android:id/reel_viewer_media", "", ""),
                    node("com.instagram.android:id/reel_viewer_caption", "", "")));
            eq("IG Stories not flagged", ShortFormDetector.scan(IG, story), 0);

            // Reels tab selected = in Reels; unselected = not.
            ShortFormDetector.Node tabSel = pad2.apply(node("", "FrameLayout", "",
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/clips_tab", "", "Reels",
                            true, true)));
            eq("IG Reels tab selected flagged",
                    ShortFormDetector.scan(IG, tabSel), 1);
            ShortFormDetector.Node tabUnsel = pad2.apply(node("", "FrameLayout", "",
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/clips_tab", "", "Reels",
                            true, false)));
            eq("IG Reels tab unselected not flagged",
                    ShortFormDetector.scan(IG, tabUnsel), 0);

            // Real viewer container IDs from blocker research.
            for (String id : new String[]{"clips_video_container",
                    "clips_swipe_refresh_container", "clip_viewer_view_pager",
                    "reels_viewer_root", "clips_viewer_media_container"}) {
                ShortFormDetector.Node t = pad2.apply(node("", "FrameLayout", "",
                        node("com.instagram.android:id/" + id, "", "")));
                eq("IG viewer id " + id + " flagged",
                        ShortFormDetector.scan(IG, t), 1);
            }

            // Medium: 3 distinct visible clips_* outside trays flags.
            ShortFormDetector.Node med3 = pad2.apply(node("", "FrameLayout", "",
                    node("com.instagram.android:id/clips_container", "", ""),
                    node("com.instagram.android:id/clips_overlay", "", ""),
                    node("com.instagram.android:id/clips_controls", "", "")));
            eq("IG 3 medium markers flagged",
                    ShortFormDetector.scan(IG, med3), 1);

            // Messages/DM screen: no markers, not flagged.
            ShortFormDetector.Node dm = pad2.apply(node("", "FrameLayout", "",
                    node("com.instagram.android:id/direct_inbox", "", ""),
                    node("com.instagram.android:id/message_text", "", ""),
                    node("com.instagram.android:id/clips_tab", "", "Reels")));
            eq("IG DMs not flagged", ShortFormDetector.scan(IG, dm), 0);

            // YouTube: real Shorts container ID flags.
            ShortFormDetector.Node ytShorts = pad2.apply(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/reel_player_page_container", "", "")));
            eq("YT reel_player_page_container flagged",
                    ShortFormDetector.scan(YT, ytShorts), 1);
            ShortFormDetector.Node ytCell = pad2.apply(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/shorts_video_cell", "", "")));
            eq("YT shorts_video_cell flagged",
                    ShortFormDetector.scan(YT, ytCell), 1);

            // YouTube Shorts tab selected flags; unselected does not.
            ShortFormDetector.Node ytTabSel = pad2.apply(node("", "FrameLayout", "",
                    new ShortFormDetector.Node(
                            "com.google.android.youtube:id/shorts_pivot_tab",
                            "", "Shorts", true, true)));
            eq("YT Shorts tab selected flagged",
                    ShortFormDetector.scan(YT, ytTabSel), 1);
            ShortFormDetector.Node ytTabUnsel = pad2.apply(node("", "FrameLayout", "",
                    new ShortFormDetector.Node(
                            "com.google.android.youtube:id/shorts_pivot_tab",
                            "", "Shorts", true, false)));
            eq("YT Shorts tab unselected not flagged",
                    ShortFormDetector.scan(YT, ytTabUnsel), 0);

            // Invisible Shorts player kept alive on watch page: no flag.
            ShortFormDetector.Node ytHidden = pad2.apply(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/watch_player", "", ""),
                    new ShortFormDetector.Node(
                            "com.google.android.youtube:id/reel_player_page_container",
                            "", "", false, false)));
            eq("YT invisible Shorts fragment not flagged",
                    ShortFormDetector.scan(YT, ytHidden), 0);
        }



        // ---- v3.4 tracker: symmetric IG + YT coverage
        // 2026-12-14 is a Monday; week = Dec 14..20, last = Dec 7..13.
        for (int app : new int[]{IG, YT}) {
            String tag = app == IG ? "IG" : "YT";
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            if (app == YT) p.setScrollCapMin(app, 30, t0);

            // Real-reason time tracked; timed, leaving pauses.
            long mon = at(2026, 12, 14, 10, 0);
            int firstMin = Prefs.realSessionMaxMin(app);
            int leaveAfter = app == IG ? 19 : 40;
            int checkpoint = app == IG ? 15 : 25;
            check(tag + " track: first intention starts",
                    p.startSession(app, Prefs.INTENT_FIRST, firstMin, mon));
            p.reconcileState(app, mon + checkpoint * MIN);
            eq(tag + " track: checkpoint first intention",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_FIRST),
                    checkpoint * MIN);
            p.pauseSession(app, mon + leaveAfter * MIN);
            eq(tag + " track: tracked after leaving",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_FIRST),
                    leaveAfter * MIN);
            eq(tag + " track: no scrolling from real reason",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_SCROLL), 0);

            // Second intention tracked separately.
            p.startSession(app, Prefs.INTENT_SECOND, 15, mon + HOUR);
            p.pauseSession(app, mon + HOUR + 15 * MIN);
            eq(tag + " track: 15m second intention",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_SECOND),
                    15 * MIN);

            // Scrolling tracked + blocks counted; cap day counted.
            long t = mon + 2 * HOUR;
            p.startSession(app, Prefs.INTENT_SCROLL, 20, t);
            p.reconcileState(app, t + 20 * MIN); // whole-app block 1
            eq(tag + " track: 20m scrolling",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_SCROLL),
                    20 * MIN);
            // Second-intention expiry and scrolling expiry both block.
            eq(tag + " track: 2 blocks counted",
                    p.blocks("2026-12-14", app), 2);
            t += 65 * MIN;
            if (app == YT) {
                p.startSession(app, Prefs.INTENT_SCROLL, 10, t);
                p.reconcileState(app, t + 10 * MIN); // cap reached
            }
            int scrollTotal = app == IG ? 20 : 30;
            eq(tag + " track: scrolling total",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_SCROLL),
                    scrollTotal * MIN);
            check(tag + " track: cap day counted",
                    p.capReachedDay("2026-12-14", app));
            eq(tag + " track: day total",
                    p.dayTotalMs("2026-12-14", app),
                    (leaveAfter + 15 + scrollTotal) * MIN);
            eq(tag + " track: other app untouched",
                    p.dayTotalMs("2026-12-14", 1 - app), 0);

            // Persistence across restart.
            Prefs p2 = new Prefs(new Context(disk));
            eq(tag + " track: survives restart",
                    p2.dayTotalMs("2026-12-14", app),
                    (leaveAfter + 15 + scrollTotal) * MIN);
        }

        // ---- v3.4 weekly comparison math (both apps)
        {
            eq("weekStart Monday", Prefs.weekStartMs(at(2026, 12, 14, 10, 0)),
                    at(2026, 12, 14, 0, 0));
            eq("weekStart Sunday -> previous Monday",
                    Prefs.weekStartMs(at(2026, 12, 20, 23, 0)),
                    at(2026, 12, 14, 0, 0));
            eq("weekStart Wednesday",
                    Prefs.weekStartMs(at(2026, 12, 16, 9, 0)),
                    at(2026, 12, 14, 0, 0));
            String[] keys = Prefs.weekDayKeys(at(2026, 12, 14, 0, 0));
            check("week keys Mon..Sun", keys[0].equals("2026-12-14")
                    && keys[6].equals("2026-12-20"));
            eq("pct +50", Prefs.weekChangePct(150, 100), 50);
            eq("pct -50", Prefs.weekChangePct(50, 100), -50);
            eq("pct same", Prefs.weekChangePct(100, 100), 0);
            eq("pct both empty", Prefs.weekChangePct(0, 0), 0);
            eq("pct empty last week = new sentinel",
                    Prefs.weekChangePct(100, 0), Integer.MAX_VALUE);
            eq("pct dropped to zero", Prefs.weekChangePct(0, 100), -100);
            check("format 3h20m", Prefs.formatMs(200 * MIN).equals("3h 20m"));
            check("format 40m", Prefs.formatMs(40 * MIN).equals("40m"));
            check("format 0m", Prefs.formatMs(0).equals("0m"));
            check("format 2h", Prefs.formatMs(120 * MIN).equals("2h"));

            for (int app : new int[]{IG, YT}) {
                String tag = app == IG ? "IG" : "YT";
                Map<String, Object> disk = new HashMap<>();
                Prefs p = new Prefs(new Context(disk));
                if (app == YT) p.setScrollCapMin(app, 30, t0);
                int firstMin = Prefs.realSessionMaxMin(app);
                int leaveAfter = app == IG ? 19 : 40;
                long lastTue = at(2026, 12, 8, 10, 0);
                p.startSession(app, Prefs.INTENT_FIRST, firstMin, lastTue);
                p.reconcileState(app, lastTue + firstMin * MIN);
                p.startSession(app, Prefs.INTENT_FIRST, 15,
                        lastTue + 90 * MIN);
                p.pauseSession(app, lastTue + 105 * MIN);
                // This week Mon + Wed scrolling.
                long mon = at(2026, 12, 14, 10, 0);
                p.startSession(app, Prefs.INTENT_FIRST, firstMin, mon);
                p.pauseSession(app, mon + leaveAfter * MIN);
                long wed = at(2026, 12, 16, 10, 0);
                p.startSession(app, Prefs.INTENT_SCROLL, 20, wed);
                p.reconcileState(app, wed + 20 * MIN);
                if (app == YT) {
                    p.startSession(app, Prefs.INTENT_SCROLL, 10,
                            wed + 65 * MIN);
                    p.reconcileState(app, wed + 75 * MIN);
                }
                int scrollTotal = app == IG ? 20 : 30;
                long thisWeek = Prefs.weekStartMs(mon);
                long lastWeek = Prefs.weekStartMs(thisWeek - 1);
                eq(tag + " week: this week total",
                        p.weekTotalMs(app, thisWeek),
                        (leaveAfter + scrollTotal) * MIN);
                eq(tag + " week: last week total",
                        p.weekTotalMs(app, lastWeek),
                        (firstMin + 15) * MIN);
                eq(tag + " week: change vs last week",
                        Prefs.weekChangePct(p.weekTotalMs(app, thisWeek),
                                p.weekTotalMs(app, lastWeek)),
                        app == IG ? 11 : 17);
                eq(tag + " week: first-intention split",
                        p.weekIntentionMs(app, Prefs.INTENT_FIRST, thisWeek),
                        leaveAfter * MIN);
                eq(tag + " week: scrolling split",
                        p.weekIntentionMs(app, Prefs.INTENT_SCROLL, thisWeek),
                        scrollTotal * MIN);
                long[] bars = p.weekDayTotalsMs(app, thisWeek);
                eq(tag + " week: Mon bar", bars[0], leaveAfter * MIN);
                eq(tag + " week: Tue bar 0", bars[1], 0);
                eq(tag + " week: Wed bar", bars[2], scrollTotal * MIN);
                eq(tag + " week: Sun bar 0", bars[6], 0);
                eq(tag + " week: blocks counted",
                        p.weekBlocks(app, thisWeek), app == IG ? 1 : 2);
            }
        }

        // ---- v3.4 midnight split + stale forgiveness + pruning
        for (int app : new int[]{IG, YT}) {
            String tag = app == IG ? "IG" : "YT";
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            long late = at(2026, 12, 14, 23, 50);
            p.startSession(app, Prefs.INTENT_SECOND, 20, late);
            p.pauseSession(app, late + 20 * MIN); // 00:10 next day
            eq(tag + " midnight: 10m day 1",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_SECOND),
                    10 * MIN);
            eq(tag + " midnight: 10m day 2",
                    p.trackedMs("2026-12-15", app, Prefs.INTENT_SECOND),
                    10 * MIN);
            // Stale real-reason session: gap forgiven, clock paused
            // with remaining intact, nothing tracked for the gap.
            long t = at(2026, 12, 15, 10, 0);
            p.startSession(app, Prefs.INTENT_FIRST, 10, t);
            p.pauseStaleSession(app, t + 3 * HOUR, 3_000);
            check(tag + " stale: session paused, not ended",
                    p.hasSession(app) && !p.sessionRunning(app));
            eq(tag + " stale: remaining intact",
                    p.sessionRemainingMs(app, t + 3 * HOUR), 10 * MIN);
            eq(tag + " stale: no invented time",
                    p.trackedMs("2026-12-15", app, Prefs.INTENT_FIRST), 0);
        }
        {
            // Pruning keeps 8+ weeks, drops older.
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            long old = System.currentTimeMillis() - 70L * 24 * HOUR;
            long recent = System.currentTimeMillis() - 50L * 24 * HOUR;
            p.startSession(IG, Prefs.INTENT_FIRST, 30, old);
            p.pauseSession(IG, old + 30 * MIN);
            p.startSession(YT, Prefs.INTENT_FIRST, 30, recent);
            p.pauseSession(YT, recent + 30 * MIN);
            String oldDay = Prefs.dayKeyForMs(old);
            String recentDay = Prefs.dayKeyForMs(recent);
            check("prune: old day present before",
                    p.trackedMs(oldDay, IG, Prefs.INTENT_FIRST) > 0);
            p.pruneOldStats();
            eq("prune: >60d dropped",
                    p.trackedMs(oldDay, IG, Prefs.INTENT_FIRST), 0);
            check("prune: 50d kept (8-week history)",
                    p.trackedMs(recentDay, YT, Prefs.INTENT_FIRST) > 0);
        }


        // ---- v3.9 consistency audit: identical scenario, both apps
        // Same script run against Instagram and YouTube; the full
        // outcome signature must match exactly. Only labels differ
        // (Reels/Shorts, Message/Story + Post/create vs Specific/Learn).
        {
            String[] signatures = new String[2];
            for (int app : new int[]{IG, YT}) {
                String tag = app == IG ? "IG" : "YT";
                StringBuilder sig = new StringBuilder();
                Map<String, Object> disk = new HashMap<>();
                Prefs p = new Prefs(new Context(disk));
                if (app == YT) p.setScrollCapMin(app, 30, t0);
                long t = t0;
                sig.append(p.reconcileState(app, t)).append(';');
                sig.append(Math.min(20,
                        p.lastMinutes(app, Prefs.INTENT_FIRST))).append(',')
                   .append(Math.min(20,
                        p.lastMinutes(app, Prefs.INTENT_SECOND))).append(',')
                   .append(p.lastMinutes(app)).append(';');
                sig.append(p.maxSessionMs(app, Prefs.INTENT_SCROLL, t) / MIN)
                   .append(',')
                   .append(Math.min(20,
                           p.maxSessionMs(app, Prefs.INTENT_FIRST, t) / MIN))
                   .append(';');
                eq(tag + " audit: real-reason max",
                        p.maxSessionMs(app, Prefs.INTENT_FIRST, t) / MIN,
                        Prefs.realSessionMaxMin(app));
                // Every intention: timed, expiry -> 45m whole block,
                // no entry, block ends by itself. Reels/Shorts
                // allowed ONLY while scrolling: Message/Story + Post/create and
                // Specific/Learn must never allow them.
                for (int intention = 0; intention < 3; intention++) {
                    sig.append(p.startSession(app, intention, 5, t))
                       .append(',')
                       .append(p.shortFormAllowed(app, t)).append(',')
                       .append(p.reconcileState(app, t + 5 * MIN)).append(',')
                       .append(p.appBlockRemainingMs(app, t + 5 * MIN) / MIN)
                       .append(',')
                       .append(p.shortFormAllowed(app, t + 5 * MIN))
                       .append(',');
                    for (int entry = 0; entry < 3; entry++) {
                        sig.append(p.startSession(app, entry, 5, t + 10 * MIN))
                           .append(',');
                    }
                    sig.append(p.reconcileState(app, t + 50 * MIN)).append(';');
                    t += 50 * MIN;
                }
                check(tag + " audit: real-reason sessions never allow "
                        + Prefs.SHORT_FORM_NAME[app],
                        !p.shortFormAllowed(app, t));
                // Leaving pauses; remaining remembered across restart.
                p.startSession(app, Prefs.INTENT_FIRST, 20, t);
                sig.append(p.pauseSession(app, t + 7 * MIN)).append(',')
                   .append(p.sessionRemainingMs(app, t + 3 * HOUR) / MIN)
                   .append(';');
                Prefs p2 = new Prefs(new Context(disk));
                sig.append(p2.sessionRemainingMs(app, t + 4 * HOUR) / MIN)
                   .append(',')
                   .append(p2.appBlockActive(app, t + 4 * HOUR)).append(';');
                p = p2;
                long back = t + 4 * HOUR;
                p.resumeSession(app, back);
                sig.append(p.reconcileState(app, back + 13 * MIN)).append(',')
                   .append(p.reconcileState(app, back + 58 * MIN)).append(';');
                t = back + 58 * MIN;
                int capScroll = app == IG ? 15 : 20;
                p.startSession(app, Prefs.INTENT_SCROLL, capScroll, t);
                sig.append(p.shortFormAllowed(app, t)).append(',')
                   .append(p.reconcileState(app,
                           t + capScroll * MIN)).append(';');
                t += (capScroll + 45) * MIN;
                if (app == YT) {
                    p.startSession(app, Prefs.INTENT_SCROLL, 5, t);
                    sig.append(p.reconcileState(app, t + 5 * MIN))
                       .append(',')
                       .append(p.scrollCapReached(app, t + 5 * MIN))
                       .append(',')
                       .append(p.reconcileState(app, t + 50 * MIN))
                       .append(';');
                    t += 50 * MIN;
                } else {
                    sig.append(2).append(',')
                       .append(p.scrollCapReached(app, t)).append(',')
                       .append(p.reconcileState(app, t)).append(';');
                }
                // At cap: scrolling non-choosable, real reasons fine,
                // Reels/Shorts never allowed in a real-reason session.
                sig.append(p.maxSessionMs(app, Prefs.INTENT_SCROLL, t)).append(',')
                   .append(p.startSession(app, Prefs.INTENT_SCROLL, 5, t))
                   .append(',')
                   .append(p.startSession(app, Prefs.INTENT_FIRST, 20, t))
                   .append(',')
                   .append(p.shortFormAllowed(app, t)).append(',')
                   .append(p.reconcileState(app, t + 20 * MIN)).append(',')
                   .append(p.reconcileState(app, t + 65 * MIN)).append(';');
                // Tracker + weekly + independence of the other app.
                String day = Prefs.dayKeyForMs(t0);
                sig.append(p.trackedMs(day, app, Prefs.INTENT_FIRST) / MIN)
                   .append(',')
                   .append(p.trackedMs(day, app, Prefs.INTENT_SECOND) / MIN)
                   .append(',')
                   .append(Math.min(20,
                           p.trackedMs(day, app,
                                   Prefs.INTENT_SCROLL) / MIN))
                   .append(',')
                   .append(Math.min(70, p.dayTotalMs(day, app) / MIN))
                   .append(',')
                   .append(Math.min(6, p.blocks(day, app))).append(',')
                   .append(Math.min(70,
                           p.weekTotalMs(app,
                                   Prefs.weekStartMs(t0)) / MIN))
                   .append(',')
                   .append(p.dayTotalMs(day, 1 - app)).append(',')
                   .append(p.reconcileState(1 - app, t));
                signatures[app] = sig.toString();
            }
            check("audit: IG and YT outcome signatures identical",
                    signatures[IG].equals(signatures[YT]));
            if (!signatures[IG].equals(signatures[YT])) {
                System.out.println("IG sig: " + signatures[IG]);
                System.out.println("YT sig: " + signatures[YT]);
            }
        }

        // ---- v3.9 detector symmetry, incl. YT Specific/Learn case
        {
            String[][] strongId = {
                    {"com.instagram.android:id/clips_viewer_view_pager"},
                    {"com.google.android.youtube:id/reel_player_page_container"}};
            String[][] tabId = {
                    {"com.instagram.android:id/clips_tab"},
                    {"com.google.android.youtube:id/shorts_pivot_tab"}};
            String[] tabDesc = {"Reels", "Shorts"};
            // Truly medium IDs: generic fragments only, no strong
            // viewer fragment inside them, on either side.
            String[][] mediumIds = {
                    {"clips_alpha", "clips_beta", "clips_gamma"},
                    {"shorts_alpha", "shorts_beta", "shorts_gamma"}};
            String[] pkg = {"com.instagram.android:id/",
                    "com.google.android.youtube:id/"};
            String[] descMarker = {"reels player", "shorts player"};
            String[] crossDesc = {"shorts player", "reels player"};
            for (int app : new int[]{IG, YT}) {
                String tag = app == IG ? "IG" : "YT";
                String name = Prefs.SHORT_FORM_NAME[app];
                eq(tag + " audit: " + name + " viewer flagged",
                        ShortFormDetector.scan(app, pad(node("", "FrameLayout", "",
                                node(strongId[app][0], "", "")))), 1);
                eq(tag + " audit: " + name + " tab selected flagged",
                        ShortFormDetector.scan(app, pad(node("", "FrameLayout", "",
                                new ShortFormDetector.Node(tabId[app][0], "",
                                        tabDesc[app], true, true)))), 1);
                eq(tag + " audit: " + name + " tab unselected not flagged",
                        ShortFormDetector.scan(app, pad(node("", "FrameLayout", "",
                                new ShortFormDetector.Node(tabId[app][0], "",
                                        tabDesc[app], true, false)))), 0);
                eq(tag + " audit: invisible " + name + " fragment ignored",
                        ShortFormDetector.scan(app, pad(node("", "FrameLayout", "",
                                new ShortFormDetector.Node(strongId[app][0],
                                        "", "", false, false)))), 0);
                ShortFormDetector.Node med = node("", "FrameLayout", "");
                for (String id : mediumIds[app]) {
                    med.add(node(pkg[app] + id, "", ""));
                }
                eq(tag + " audit: 3 medium markers flagged",
                        ShortFormDetector.scan(app, pad(med)), 1);
                eq(tag + " audit: desc marker alone NOT flagged",
                        ShortFormDetector.scan(app, pad(node("", "FrameLayout", "",
                                node("", "", descMarker[app])))), 0);
                eq(tag + " audit: other app's desc marker ignored",
                        ShortFormDetector.scan(app, pad(node("", "FrameLayout", "",
                                node("", "", crossDesc[app])))), 0);
                eq(tag + " audit: tiny tree inconclusive",
                        ShortFormDetector.scan(app,
                                node("", "FrameLayout", "")), -1);
            }
            // YouTube emphasis: Specific/Learn sessions must not
            // allow Shorts, at the same strength as IG Message/Story + Post/create.
            for (int app : new int[]{IG, YT}) {
                String tag = app == IG ? "IG" : "YT";
                for (int intention : new int[]{Prefs.INTENT_FIRST,
                        Prefs.INTENT_SECOND}) {
                    Map<String, Object> disk = new HashMap<>();
                    Prefs p = new Prefs(new Context(disk));
                    p.startSession(app, intention, 30, t0);
                    check(tag + " audit: intention " + intention
                                    + " blocks " + Prefs.SHORT_FORM_NAME[app],
                            !p.shortFormAllowed(app, t0));
                }
                Map<String, Object> disk = new HashMap<>();
                Prefs p = new Prefs(new Context(disk));
                p.startSession(app, Prefs.INTENT_SCROLL, 10, t0);
                check(tag + " audit: scrolling allows "
                                + Prefs.SHORT_FORM_NAME[app],
                        p.shortFormAllowed(app, t0));
            }
        }


        // ---- v4.0 YouTube foreground fallback (ForegroundPicker) ----
        {
            String yt = Prefs.APP_PACKAGES[YT];
            String ig = Prefs.APP_PACKAGES[IG];
            java.util.List<ForegroundPicker.Win> wins =
                    new java.util.ArrayList<>();
            // YouTube active + system bar + our overlay + keyboard:
            // pick must be YouTube.
            wins.add(new ForegroundPicker.Win("com.android.systemui",
                    ForegroundPicker.TYPE_SYSTEM, false, false, 10));
            wins.add(new ForegroundPicker.Win("com.ronnie.gatekeeper",
                    ForegroundPicker.TYPE_ACCESSIBILITY_OVERLAY,
                    false, false, 9));
            wins.add(new ForegroundPicker.Win("com.google.android.inputmethod.latin",
                    ForegroundPicker.TYPE_INPUT_METHOD, false, true, 8));
            wins.add(new ForegroundPicker.Win(yt,
                    ForegroundPicker.TYPE_APPLICATION, true, true, 1));
            check("YT fallback: active YT window picked",
                    yt.equals(ForegroundPicker.pick(wins,
                            "com.ronnie.gatekeeper")));
            check("YT fallback: entry when known fg is launcher",
                    ForegroundPicker.isYouTubeEntry(yt,
                            "com.oppo.launcher"));
            check("YT fallback: entry when known fg is mini sentinel",
                    ForegroundPicker.isYouTubeEntry(yt, "mini:" + yt));
            check("YT fallback: entry when known fg is Instagram",
                    ForegroundPicker.isYouTubeEntry(yt, ig));
            check("YT fallback: no-op when YT already known",
                    !ForegroundPicker.isYouTubeEntry(yt, yt));
            check("YT fallback: Instagram pick never triggers",
                    !ForegroundPicker.isYouTubeEntry(ig, yt));
            // Inactive YT (mini-player/background) under active launcher:
            // launcher wins, no false entry.
            java.util.List<ForegroundPicker.Win> mini =
                    new java.util.ArrayList<>();
            mini.add(new ForegroundPicker.Win(yt,
                    ForegroundPicker.TYPE_APPLICATION, false, false, 5));
            mini.add(new ForegroundPicker.Win("com.oppo.launcher",
                    ForegroundPicker.TYPE_APPLICATION, true, true, 1));
            check("YT fallback: mini-player under launcher not entry",
                    !ForegroundPicker.isYouTubeEntry(
                            ForegroundPicker.pick(mini,
                                    "com.ronnie.gatekeeper"), null));
            // Focused beats layer; active beats focused.
            java.util.List<ForegroundPicker.Win> focus =
                    new java.util.ArrayList<>();
            focus.add(new ForegroundPicker.Win(ig,
                    ForegroundPicker.TYPE_APPLICATION, false, false, 7));
            focus.add(new ForegroundPicker.Win(yt,
                    ForegroundPicker.TYPE_APPLICATION, false, true, 1));
            check("YT fallback: focused YT picked over layered IG",
                    yt.equals(ForegroundPicker.pick(focus,
                            "com.ronnie.gatekeeper")));
            check("YT fallback: empty windows pick null",
                    ForegroundPicker.pick(new java.util.ArrayList<>(),
                            "com.ronnie.gatekeeper") == null);
            check("YT fallback: null windows pick null",
                    ForegroundPicker.pick(null,
                            "com.ronnie.gatekeeper") == null);
        }


            // Transient-leave arbiter (gate popped then vanished).
            check("transient: YT still foreground -> ignore leave",
                    ForegroundPicker.isTransientLeave(Prefs.APP_PACKAGES[YT], Prefs.APP_PACKAGES[YT], true, 1_000));
            check("transient: launcher picked -> genuine leave",
                    !ForegroundPicker.isTransientLeave(
                            "com.oppo.launcher", Prefs.APP_PACKAGES[YT], true, 1_000));
            check("transient: no overlay -> not transient",
                    !ForegroundPicker.isTransientLeave(Prefs.APP_PACKAGES[YT], Prefs.APP_PACKAGES[YT], false, 1_000));
            check("transient: unknown pick -> genuine leave",
                    !ForegroundPicker.isTransientLeave(null, Prefs.APP_PACKAGES[YT], true, 1_000));

        // ---- v4.1 profile/channel surfaces never flag
        {
            // Own/other profile: header + tabs (Reels tab selected)
            // + clips grid thumbnails. Must NOT flag.
            ShortFormDetector.Node profile = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/profile_header", "", "",
                            node("com.instagram.android:id/profile_avatar", "", ""),
                            node("com.instagram.android:id/profile_username", "", ""),
                            node("com.instagram.android:id/follow_button", "", "")),
                    node("com.instagram.android:id/profile_tab_layout", "", "",
                            new ShortFormDetector.Node(
                                    "com.instagram.android:id/profile_reels_tab",
                                    "", "Reels", true, true)),
                    node("com.instagram.android:id/profile_media_grid", "", "",
                            node("com.instagram.android:id/clips_thumbnail", "", ""),
                            node("com.instagram.android:id/clips_grid_item", "", ""),
                            node("com.instagram.android:id/clips_overlay_icon", "", ""),
                            node("com.instagram.android:id/clips_view_count", "", "")),
                    node("com.instagram.android:id/tab_bar", "", "",
                            node("com.instagram.android:id/clips_tab", "", "Reels"))));
            eq("v4.1 IG profile with Reels grid not flagged",
                    ShortFormDetector.scan(IG, profile), 0);

            // Profile reels-tab thumbnails with desc markers: no flag.
            ShortFormDetector.Node profileReels = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/user_profile_container", "", "",
                            node("com.instagram.android:id/clips_grid_thumbnail",
                                    "", "reel by someone"),
                            node("com.instagram.android:id/clips_caption", "", ""),
                            node("com.instagram.android:id/clips_like", "", ""),
                            node("com.instagram.android:id/clips_comment", "", ""))));
            eq("v4.1 IG profile reels thumbnails not flagged",
                    ShortFormDetector.scan(IG, profileReels), 0);

            // Opening a Reel FROM the profile: viewer flags.
            ShortFormDetector.Node profileViewer = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/profile_header", "", ""),
                    node("com.instagram.android:id/clips_viewer_view_pager", "", "")));
            eq("v4.1 IG viewer opened from profile flagged",
                    ShortFormDetector.scan(IG, profileViewer), 1);

            // YouTube channel page: header + tabs (Shorts selected)
            // + shorts grid. Must NOT flag.
            ShortFormDetector.Node channel = pad(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/channel_header", "", "",
                            node("com.google.android.youtube:id/channel_avatar", "", ""),
                            node("com.google.android.youtube:id/subscribe_button", "", "")),
                    node("com.google.android.youtube:id/channel_tab_layout", "", "",
                            new ShortFormDetector.Node(
                                    "com.google.android.youtube:id/channel_shorts_tab",
                                    "", "Shorts", true, true)),
                    node("com.google.android.youtube:id/channel_grid", "", "",
                            node("com.google.android.youtube:id/shorts_thumbnail", "", ""),
                            node("com.google.android.youtube:id/shorts_grid_item", "", ""),
                            node("com.google.android.youtube:id/shorts_view_count", "", ""))));
            eq("v4.1 YT channel with Shorts grid not flagged",
                    ShortFormDetector.scan(YT, channel), 0);

            // Opening a Short FROM the channel: player flags.
            ShortFormDetector.Node channelPlayer = pad(node("", "FrameLayout", "",
                    node("com.google.android.youtube:id/channel_header", "", ""),
                    node("com.google.android.youtube:id/reel_player_page_container", "", "")));
            eq("v4.1 YT player opened from channel flagged",
                    ShortFormDetector.scan(YT, channelPlayer), 1);

            // Ambiguous clips_* chrome alone (profile/post lookalikes)
            // is medium evidence only: 2 distinct must not flag.
            ShortFormDetector.Node chrome = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/clips_profile", "", ""),
                    node("com.instagram.android:id/clips_caption", "", "")));
            eq("v4.1 IG ambiguous clips chrome not flagged",
                    ShortFormDetector.scan(IG, chrome), 0);

            // ---- Long-press preview/peek window.
            // Search/Explore grid itself: reel thumbnails only.
            ShortFormDetector.Node searchGrid = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/search_results", "", "",
                            node("com.instagram.android:id/clips_preview_thumbnail", "", ""),
                            node("com.instagram.android:id/clips_thumbnail", "", ""),
                            node("com.instagram.android:id/media_thumbnail", "", ""))));
            eq("IG search grid thumbnails not flagged",
                    ShortFormDetector.scan(IG, searchGrid), 0);
            // Long-press Reel in Search: small preview window
            // with the Reel playing inside = watching Reels.
            ShortFormDetector.Node reelPreview = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/search_results", "", "",
                            node("com.instagram.android:id/clips_thumbnail", "", "")),
                    node("com.instagram.android:id/preview_container", "", "",
                            node("com.instagram.android:id/clips_video_container", "", ""),
                            node("com.instagram.android:id/clips_action_bar", "", ""))));
            eq("IG long-press Reel preview flagged",
                    ShortFormDetector.scan(IG, reelPreview), 1);
            // Preview container variant: peek + clips media only.
            ShortFormDetector.Node peekReel = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/peek_container", "", "",
                            node("com.instagram.android:id/clips_media", "", ""))));
            eq("IG peek Reel preview flagged",
                    ShortFormDetector.scan(IG, peekReel), 1);
            // Specific preview-player ID alone flags.
            ShortFormDetector.Node clipsPreview = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/clips_preview_container", "", "")));
            eq("IG clips_preview_container flagged",
                    ShortFormDetector.scan(IG, clipsPreview), 1);
            // Long-press PHOTO/POST preview: no clips markers,
            // must stay allowed.
            ShortFormDetector.Node postPreview = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/preview_container", "", "",
                            node("com.instagram.android:id/media_image", "", ""),
                            node("com.instagram.android:id/like_button", "", ""),
                            node("com.instagram.android:id/comment_button", "", ""),
                            node("com.instagram.android:id/share_button", "", ""))));
            eq("IG long-press post preview NOT flagged",
                    ShortFormDetector.scan(IG, postPreview), 0);
            // Long-press video POST preview (non-Reel video):
            // media/video markers only, no clips/reels = allowed.
            ShortFormDetector.Node videoPostPreview = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/peek_container", "", "",
                            node("com.instagram.android:id/media_video_container", "", ""),
                            node("com.instagram.android:id/video_controls", "", ""))));
            eq("IG long-press video post preview NOT flagged",
                    ShortFormDetector.scan(IG, videoPostPreview), 0);
            // Story preview inside preview container: never flags.
            ShortFormDetector.Node storyPreview = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/preview_container", "", "",
                            node("com.instagram.android:id/reel_viewer_media", "", ""),
                            node("com.instagram.android:id/reel_viewer_progress", "", ""))));
            eq("IG story preview NOT flagged",
                    ShortFormDetector.scan(IG, storyPreview), 0);
            // Reel preview opened from a profile grid: watching,
            // so it flags even though profile browsing does not.
            ShortFormDetector.Node profilePreview = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/profile_header", "", ""),
                    node("com.instagram.android:id/preview_container", "", "",
                            node("com.instagram.android:id/clips_media", "", ""))));
            eq("IG profile Reel preview flagged",
                    ShortFormDetector.scan(IG, profilePreview), 1);
            // Reel preview opened from DMs: flags; DM list with
            // reel thumbnails does not.
            ShortFormDetector.Node dmPreview = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/direct_inbox", "", ""),
                    node("com.instagram.android:id/preview_container", "", "",
                            node("com.instagram.android:id/clips_media", "", ""))));
            eq("IG DM Reel preview flagged",
                    ShortFormDetector.scan(IG, dmPreview), 1);
            ShortFormDetector.Node dmList = pad(node("", "FrameLayout", "",
                    node("com.instagram.android:id/direct_inbox", "", "",
                            node("com.instagram.android:id/clips_thumbnail", "", ""),
                            node("com.instagram.android:id/clips_preview_thumbnail", "", ""))));
            eq("IG DM list thumbnails NOT flagged",
                    ShortFormDetector.scan(IG, dmList), 0);

            // Long-press preview as it actually appears: small
            // playing window (audio attribution + mute control +
            // video surface) with the Like / Share / View
            // profile / Repost action menu. No clips_* IDs at
            // all — structure alone must flag it.
            ShortFormDetector.Node previewState = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/media_container",
                            "", "",
                            node("com.instagram.android:id/audio_attribution",
                                    "", "original audio"),
                            node("com.instagram.android:id/video_surface",
                                    "android.view.SurfaceView", ""),
                            node("com.instagram.android:id/mute_button",
                                    "", "mute")),
                    node("com.instagram.android:id/context_menu",
                            "", "",
                            node("", "", "view profile"),
                            node("", "", "repost"))));
            // Same signals in a full-screen window are feed
            // playback and must NOT flag; in the separate small
            // preview window they are the preview state.
            eq("IG preview signals full-screen NOT flagged",
                    ShortFormDetector.scan(IG, previewState), 0);
            eq("IG preview state in small window flagged",
                    ShortFormDetector.scan(IG, previewState, true), 1);
            // Same menu over a PHOTO preview: no playing media,
            // stays allowed even during the watch.
            ShortFormDetector.Node photoMenu = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/media_container",
                            "", "",
                            node("com.instagram.android:id/media_image",
                                    "android.widget.ImageView", "")),
                    node("com.instagram.android:id/context_menu",
                            "", "",
                            node("", "", "view profile"),
                            node("", "", "repost"))));
            eq("IG photo preview small window NOT flagged",
                    ShortFormDetector.scan(IG, photoMenu, true), 0);
            // Feed playback: video surface + audio, but no
            // preview/menu structure and no long-press watch.
            // Feed stays allowed.
            ShortFormDetector.Node feedVideo = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/feed_container",
                            "", "",
                            node("com.instagram.android:id/video_surface",
                                    "android.view.SurfaceView", ""),
                            node("com.instagram.android:id/mute_button",
                                    "", "mute"),
                            node("com.instagram.android:id/audio_attribution",
                                    "", "original audio"))));
            eq("IG feed video playback NOT flagged",
                    ShortFormDetector.scan(IG, feedVideo), 0);
            // Story preview with playing media + menu: stories
            // stay allowed.
            ShortFormDetector.Node storyPlaying = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/story_viewer",
                            "", "",
                            node("com.instagram.android:id/video_surface",
                                    "android.view.SurfaceView", ""),
                            node("com.instagram.android:id/mute_button",
                                    "", "mute")),
                    node("com.instagram.android:id/context_menu",
                            "", "",
                            node("", "", "view profile"))));
            eq("IG story preview small window NOT flagged",
                    ShortFormDetector.scan(IG, storyPlaying, true), 0);
            // Preview card alone during the watch (menu in a
            // separate window): audio + video surface flags.
            ShortFormDetector.Node previewCard = node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/audio_attribution",
                            "", "original audio"),
                    node("com.instagram.android:id/video_surface",
                            "android.view.SurfaceView", ""));
            eq("IG preview card small window flagged",
                    ShortFormDetector.scan(IG, previewCard, true), 1);
            eq("IG preview card full-screen not flagged",
                    ShortFormDetector.scan(IG, previewCard), -1);
            // Screenshot state, unknown container IDs: menu
            // actions as descriptions + original-audio header,
            // story tray behind it. In the small preview window
            // it flags; the story tray does not suppress it.
            ShortFormDetector.Node shotState = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/story_tray",
                            "", ""),
                    node("com.instagram.android:id/media_header",
                            "", "original audio"),
                    node("com.instagram.android:id/media_container",
                            "", "",
                            node("", "", "original audio"),
                            node("com.instagram.android:id/video_surface",
                                    "android.view.SurfaceView", ""),
                            node("", "android.widget.ImageView",
                                    "mute")),
                    node("", "LinearLayout", "",
                            node("", "", "like"),
                            node("", "", "share"),
                            node("", "", "view profile"),
                            node("", "", "repost"))));
            eq("IG screenshot preview small window flagged",
                    ShortFormDetector.scan(IG, shotState, true), 1);
            // Same menu over a photo (no audio): allowed.
            ShortFormDetector.Node shotPhoto = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/media_container",
                            "", "",
                            node("", "android.widget.ImageView",
                                    "")),
                    node("", "LinearLayout", "",
                            node("", "", "like"),
                            node("", "", "share"),
                            node("", "", "view profile"),
                            node("", "", "repost"))));
            eq("IG screenshot photo menu small window NOT flagged",
                    ShortFormDetector.scan(IG, shotPhoto, true), 0);
            // Feed post with like/share + audio and no preview
            // surface: feed stays allowed.
            ShortFormDetector.Node feedPost = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/feed_container",
                            "", "original audio"),
                    node("", "", "like"),
                    node("", "", "share")));
            eq("IG feed post like/share+audio NOT flagged",
                    ShortFormDetector.scan(IG, feedPost), 0);

            // ---- State-based preview: feed never flags.
            // Scrolling the feed: several posts pooled in one
            // full-screen tree — like/share/view profile/repost,
            // mute, original audio, video surfaces, a context
            // menu, a nested preview item, clips_* chrome and a
            // "reel by" header. None of it is the preview surface
            // or the viewer, so it must never flag, including
            // right after a long-press (there is no watch state).
            ShortFormDetector.Node feedScroll = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/feed_container",
                            "", "",
                            node("com.instagram.android:id/feed_timeline",
                                    "", "",
                                    node("com.instagram.android:id/clips_action_bar",
                                            "", ""),
                                    node("com.instagram.android:id/clips_caption",
                                            "", ""),
                                    node("com.instagram.android:id/clips_profile",
                                            "", ""),
                                    node("", "", "reel by someone"),
                                    node("com.instagram.android:id/video_surface",
                                            "android.view.SurfaceView", ""),
                                    node("com.instagram.android:id/mute_button",
                                            "", "mute"),
                                    node("com.instagram.android:id/audio_attribution",
                                            "", "original audio"),
                                    node("com.instagram.android:id/context_menu",
                                            "", "",
                                            node("", "", "like"),
                                            node("", "", "share"),
                                            node("", "", "view profile"),
                                            node("", "", "repost")),
                                    node("com.instagram.android:id/preview_container",
                                            "", "",
                                            node("com.instagram.android:id/clips_media",
                                                    "", ""),
                                            node("com.instagram.android:id/video_surface",
                                                    "android.view.SurfaceView", ""),
                                            node("com.instagram.android:id/mute_button",
                                                    "", "mute"))))));
            eq("IG feed scrolling pooled signals NOT flagged",
                    ShortFormDetector.scan(IG, feedScroll), 0);
            eq("IG feed scrolling repeat scan NOT flagged",
                    ShortFormDetector.scan(IG, feedScroll), 0);
            // Screenshot preview state pooled into a full-screen
            // tree (no separate small window) does not flag.
            eq("IG screenshot signals full-screen NOT flagged",
                    ShortFormDetector.scan(IG, shotState), 0);
            // Preview consistency: the same small-window state
            // flags on every scan, no timing involved.
            eq("IG preview small window flags again",
                    ShortFormDetector.scan(IG, shotState, true), 1);
            // Share sheet / menu-only small window: no playing
            // media, never flags.
            ShortFormDetector.Node shareSheet = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/context_menu",
                            "", "",
                            node("", "", "like"),
                            node("", "", "share"),
                            node("", "", "view profile"),
                            node("", "", "repost"))));
            eq("IG menu-only small window NOT flagged",
                    ShortFormDetector.scan(IG, shareSheet, true), 0);
            // Story viewing is never blocked: story viewer with
            // playing media, menu and clips chrome, both window
            // sizes.
            ShortFormDetector.Node storyViewing = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/reel_viewer_container",
                            "", "",
                            node("com.instagram.android:id/reel_viewer_media",
                                    "", ""),
                            node("com.instagram.android:id/video_surface",
                                    "android.view.SurfaceView", ""),
                            node("com.instagram.android:id/mute_button",
                                    "", "mute"),
                            node("com.instagram.android:id/clips_action_bar",
                                    "", "")),
                    node("com.instagram.android:id/context_menu",
                            "", "",
                            node("", "", "like"),
                            node("", "", "share"))));
            eq("IG story viewing NOT flagged",
                    ShortFormDetector.scan(IG, storyViewing), 0);
            eq("IG story viewing small window NOT flagged",
                    ShortFormDetector.scan(IG, storyViewing, true), 0);
            // Actual Reels viewer opened: still flags.
            ShortFormDetector.Node viewerOpened = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/clips_viewer_view_pager",
                            "", "",
                            node("com.instagram.android:id/video_surface",
                                    "android.view.SurfaceView", ""))));
            eq("IG Reels viewer opened flagged",
                    ShortFormDetector.scan(IG, viewerOpened), 1);

            // ---- Preview card + search surface.
            // Screenshot state: inset card (92% wide, 55% tall,
            // offset from top) playing, original audio + mute,
            // Like/Comment/Repost/Share/Report menu, inside a
            // FULL-SCREEN window over a profile grid. Flags.
            ShortFormDetector.Node cardSurf = node(
                    "com.instagram.android:id/video_surface",
                    "android.view.SurfaceView", "");
            cardSurf.wFrac = 0.92f; cardSurf.hFrac = 0.55f;
            cardSurf.topFrac = 0.08f;
            ShortFormDetector.Node previewCardFs = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/profile_grid",
                            "", ""),
                    cardSurf,
                    node("", "android.widget.ImageView", "mute"),
                    node("", "", "original audio"),
                    node("", "LinearLayout", "",
                            node("", "", "like"),
                            node("", "", "comment"),
                            node("", "", "repost"),
                            node("", "", "share"),
                            node("", "", "report"))));
            eq("IG preview card full-screen flagged",
                    ShortFormDetector.scan(IG, previewCardFs), 1);
            eq("IG preview card flags every scan",
                    ShortFormDetector.scan(IG, previewCardFs), 1);
            // Same menu over a PHOTO card: no playing surface.
            ShortFormDetector.Node photoCardFs = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/media_image",
                            "android.widget.ImageView", ""),
                    node("", "LinearLayout", "",
                            node("", "", "like"),
                            node("", "", "comment"),
                            node("", "", "repost"),
                            node("", "", "share"),
                            node("", "", "report"))));
            eq("IG photo preview card NOT flagged",
                    ShortFormDetector.scan(IG, photoCardFs), 0);
            // Feed video is full-bleed width: same menu icons
            // and audio never flag.
            ShortFormDetector.Node feedSurf = node(
                    "com.instagram.android:id/video_surface",
                    "android.view.SurfaceView", "");
            feedSurf.wFrac = 1.0f; feedSurf.hFrac = 0.55f;
            feedSurf.topFrac = 0.20f;
            ShortFormDetector.Node feedFullBleed = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/feed_container",
                            "", "", feedSurf),
                    node("", "", "mute"),
                    node("", "", "like"),
                    node("", "", "comment"),
                    node("", "", "repost"),
                    node("", "", "share")));
            eq("IG feed full-bleed video NOT flagged",
                    ShortFormDetector.scan(IG, feedFullBleed), 0);
            // Search tab: search bar + explore grid full of
            // clips_* thumbnails + stale selected Reels tab.
            // Search must be allowed, never a blocked popup.
            ShortFormDetector.Node searchTab = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/search_bar",
                            "", ""),
                    node("com.instagram.android:id/explore_grid",
                            "", "",
                            node("com.instagram.android:id/clips_thumbnail",
                                    "", ""),
                            node("com.instagram.android:id/clips_view_count",
                                    "", ""),
                            node("com.instagram.android:id/clips_action_bar",
                                    "", ""),
                            node("com.instagram.android:id/clips_caption",
                                    "", ""),
                            node("com.instagram.android:id/clips_profile",
                                    "", "")),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/clips_tab",
                            "", "reels", true, true)));
            eq("IG search tab NOT flagged",
                    ShortFormDetector.scan(IG, searchTab), 0);
            // Preview card over search still flags.
            ShortFormDetector.Node cardSurf2 = node(
                    "com.instagram.android:id/video_surface",
                    "android.view.SurfaceView", "");
            cardSurf2.wFrac = 0.92f; cardSurf2.hFrac = 0.55f;
            cardSurf2.topFrac = 0.08f;
            ShortFormDetector.Node previewOverSearch = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/search_bar",
                            "", ""),
                    cardSurf2,
                    node("", "", "like"),
                    node("", "", "comment"),
                    node("", "", "repost"),
                    node("", "", "share"),
                    node("", "", "report")));
            eq("IG preview card over search flagged",
                    ShortFormDetector.scan(IG, previewOverSearch), 1);

            // ---- Preview variants + Search never blocks.
            // Attached variant: full-width card, header, audio +
            // mute, Like/Comment/Share/Repost action bar, no
            // side menu, no bottom nav. Flags every scan.
            ShortFormDetector.Node barSurf = node(
                    "com.instagram.android:id/media_container",
                    "android.view.TextureView", "");
            barSurf.wFrac = 0.96f; barSurf.hFrac = 0.72f;
            barSurf.topFrac = 0.09f;
            ShortFormDetector.Node barPreview = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/search_results",
                            "", ""),
                    barSurf,
                    node("", "", "original audio"),
                    node("", "android.widget.ImageView", "mute"),
                    node("", "LinearLayout", "",
                            node("", "", "like"),
                            node("", "", "comment"),
                            node("", "", "share"),
                            node("", "", "repost"))));
            eq("IG action-bar preview card flagged",
                    ShortFormDetector.scan(IG, barPreview), 1);
            eq("IG action-bar preview flags again",
                    ShortFormDetector.scan(IG, barPreview), 1);
            // Same card as a PHOTO: no playing surface, allowed.
            ShortFormDetector.Node barPhoto = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/media_image",
                            "android.widget.ImageView", ""),
                    node("", "LinearLayout", "",
                            node("", "", "like"),
                            node("", "", "comment"),
                            node("", "", "share"),
                            node("", "", "repost"))));
            eq("IG action-bar photo card NOT flagged",
                    ShortFormDetector.scan(IG, barPhoto), 0);
            // Feed post with the same icons/audio/geometry but
            // bottom nav present: feed stays allowed.
            ShortFormDetector.Node feedSurf2 = node(
                    "com.instagram.android:id/video_surface",
                    "android.view.SurfaceView", "");
            feedSurf2.wFrac = 1.0f; feedSurf2.hFrac = 0.60f;
            feedSurf2.topFrac = 0.10f;
            ShortFormDetector.Node feedWithNav = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/feed_container",
                            "", "", feedSurf2),
                    node("", "", "original audio"),
                    node("", "", "mute"),
                    node("", "", "like"),
                    node("", "", "comment"),
                    node("", "", "share"),
                    node("", "", "repost"),
                    node("com.instagram.android:id/bottom_bar",
                            "", "",
                            node("", "", "home"),
                            node("", "", "search"),
                            node("", "", "reels"),
                            node("", "", "profile"))));
            eq("IG feed post with bottom nav NOT flagged",
                    ShortFormDetector.scan(IG, feedWithNav), 0);
            // Search surface with stale viewer fragment + selected
            // Reels tab + clips grid: Search never blocks.
            ShortFormDetector.Node searchStale = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/search_bar",
                            "android.widget.EditText", "search"),
                    node("com.instagram.android:id/explore_grid",
                            "", "",
                            node("com.instagram.android:id/clips_viewer_view_pager",
                                    "", ""),
                            node("com.instagram.android:id/clips_action_bar",
                                    "", ""),
                            node("com.instagram.android:id/clips_caption",
                                    "", "")),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/clips_tab",
                            "", "reels", true, true),
                    node("com.instagram.android:id/bottom_bar",
                            "", "",
                            node("", "", "home"),
                            node("", "", "search"),
                            node("", "", "reels"),
                            node("", "", "profile"))));
            eq("IG search with stale viewer NOT flagged",
                    ShortFormDetector.scan(IG, searchStale), 0);
            // Bottom-nav Search icon alone (visible on the Reels
            // viewer too) must not suppress the viewer.
            ShortFormDetector.Node viewerWithNav = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/clips_viewer_view_pager",
                            "", ""),
                    node("com.instagram.android:id/bottom_bar",
                            "", "",
                            node("", "", "home"),
                            node("", "", "search"),
                            node("", "", "reels"),
                            node("", "", "profile"))));
            eq("IG viewer with nav search icon flagged",
                    ShortFormDetector.scan(IG, viewerWithNav), 1);
            // Diagnostic-shaped Search grid: image_preview cells
            // described "reel by" are thumbnails, not a preview.
            ShortFormDetector.Node diagSearch = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/action_bar_search_edit_text",
                            "android.widget.Button", "search"),
                    node("com.instagram.android:id/recycler_view", "", "",
                            node("com.instagram.android:id/layout_container",
                                    "", "",
                                    node("com.instagram.android:id/image_preview",
                                            "android.widget.ImageView",
                                            "reel by")),
                            node("com.instagram.android:id/grid_card_layout_container",
                                    "", "",
                                    node("com.instagram.android:id/image_button",
                                            "android.widget.ImageView", ""))),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true),
                    node("", "", "home"), node("", "", "reels"),
                    node("", "", "profile")));
            eq("IG diagnostic search grid NOT flagged",
                    ShortFormDetector.scan(IG, diagSearch), 0);
            eq("IG diagnostic search grid stable",
                    ShortFormDetector.scan(IG, diagSearch), 0);
            // ---- effective visibility + Compose preview.
            // Diagnostic-proven: stale viewer components report
            // visible under a hidden ancestor while Search/feed
            // is the real surface. They must never flag.
            ShortFormDetector.Node staleViewer = new ShortFormDetector.Node(
                    "", "FrameLayout", "", false, false);
            staleViewer.add(node(
                    "com.instagram.android:id/clips_viewer_view_pager",
                    "", ""));
            staleViewer.add(node(
                    "com.instagram.android:id/clips_video_container",
                    "", "reel by"));
            ShortFormDetector.Node searchStaleHidden = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/action_bar_search_edit_text",
                            "android.widget.Button", "search"),
                    staleViewer,
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true),
                    node("com.instagram.android:id/feed_tab",
                            "", "home"),
                    node("com.instagram.android:id/clips_tab",
                            "", "reels"),
                    node("com.instagram.android:id/profile_tab",
                            "", "profile")));
            eq("IG search stale hidden viewer NOT flagged",
                    ShortFormDetector.scan(IG, searchStaleHidden), 0);
            // Same stale fragment over the feed: allowed.
            ShortFormDetector.Node staleViewer2 = new ShortFormDetector.Node(
                    "", "FrameLayout", "", false, false);
            staleViewer2.add(node(
                    "com.instagram.android:id/clips_video_container",
                    "", "reel by"));
            ShortFormDetector.Node feedStaleHidden = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/feed_container",
                            "", ""),
                    staleViewer2,
                    node("com.instagram.android:id/feed_tab",
                            "", "home"),
                    node("com.instagram.android:id/search_tab",
                            "", "search and explore"),
                    node("com.instagram.android:id/profile_tab",
                            "", "profile")));
            eq("IG feed stale hidden viewer NOT flagged",
                    ShortFormDetector.scan(IG, feedStaleHidden), 0);
            // Compose preview: generic View surface, no IDs,
            // menu descriptions with "button" suffix, audio.
            ShortFormDetector.Node composeSurf = node("",
                    "android.view.View", "");
            composeSurf.wFrac = 0.94f; composeSurf.hFrac = 0.58f;
            composeSurf.topFrac = 0.07f;
            ShortFormDetector.Node composePreview = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/action_bar_search_edit_text",
                            "android.widget.Button", "search"),
                    composeSurf,
                    node("", "android.view.View", "original audio"),
                    node("", "android.view.View", "mute"),
                    node("", "android.view.View", "like button"),
                    node("", "android.view.View", "comment button"),
                    node("", "android.view.View", "repost button"),
                    node("", "android.view.View", "share button"),
                    node("", "android.view.View", "report button")));
            eq("IG compose preview over search flagged",
                    ShortFormDetector.scan(IG, composePreview), 1);
            eq("IG compose preview flags every scan",
                    ShortFormDetector.scan(IG, composePreview), 1);
            // Compose PHOTO preview: image surface, same menu,
            // no audio. Allowed.
            ShortFormDetector.Node composePhotoSurf = node("",
                    "android.widget.ImageView", "");
            composePhotoSurf.wFrac = 0.94f;
            composePhotoSurf.hFrac = 0.58f;
            composePhotoSurf.topFrac = 0.07f;
            ShortFormDetector.Node composePhoto = pad(node("",
                    "FrameLayout", "",
                    composePhotoSurf,
                    node("", "android.view.View", "like button"),
                    node("", "android.view.View", "comment button"),
                    node("", "android.view.View", "repost button"),
                    node("", "android.view.View", "share button"),
                    node("", "android.view.View", "report button")));
            eq("IG compose photo preview NOT flagged",
                    ShortFormDetector.scan(IG, composePhoto), 0);
            // Feed post, generic surface + icons + audio, but
            // bottom-nav tab IDs present: allowed.
            ShortFormDetector.Node feedGenericSurf = node("",
                    "android.view.View", "");
            feedGenericSurf.wFrac = 1.0f;
            feedGenericSurf.hFrac = 0.60f;
            feedGenericSurf.topFrac = 0.10f;
            ShortFormDetector.Node feedGeneric = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/feed_container",
                            "", "", feedGenericSurf),
                    node("", "", "original audio"),
                    node("", "", "like"), node("", "", "comment"),
                    node("", "", "share"), node("", "", "repost"),
                    node("com.instagram.android:id/feed_tab",
                            "", "home"),
                    node("com.instagram.android:id/search_tab",
                            "", "search and explore"),
                    node("com.instagram.android:id/clips_tab",
                            "", "reels"),
                    node("com.instagram.android:id/profile_tab",
                            "", "profile")));
            eq("IG feed generic surface with nav NOT flagged",
                    ShortFormDetector.scan(IG, feedGeneric), 0);
            // Search cover: Explore grid is covered below
            // the search bar; typing/results stay usable.
            ShortFormDetector.Node coverBar = node(
                    "com.instagram.android:id/action_bar_search_edit_text",
                    "android.widget.EditText", "search");
            coverBar.wFrac = 0.9f; coverBar.hFrac = 0.05f;
            coverBar.topFrac = 0.04f;
            ShortFormDetector.Node coverNav =
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true);
            coverNav.topFrac = 0.93f; coverNav.hFrac = 0.05f;
            ShortFormDetector.Node coverGrid = pad(node("",
                    "FrameLayout", "", coverBar,
                    node("com.instagram.android:id/explore_grid",
                            "", "",
                            node("com.instagram.android:id/image_preview",
                                    "android.widget.ImageView",
                                    "reel by someone")),
                    coverNav));
            ShortFormDetector.Result coverResult =
                    ShortFormDetector.scanResult(IG, coverGrid, false);
            check("explore grid covered",
                    coverResult.verdict == 0 && coverResult.searchGrid);
            check("cover below search bar",
                    Math.abs(coverResult.searchBarBottomFrac - 0.09f) < 0.001f);
            check("cover above bottom nav",
                    Math.abs(coverResult.navTopFrac - 0.93f) < 0.001f);
            check("search surface exposed",
                    coverResult.searchSurface && !coverResult.searchResults
                            && !coverResult.searchFocused);
            int[] full = OverlaySafety.fullScreenBounds(720, 1604);
            check("popup whole display incl nav area",
                    full[0] == 0 && full[1] == 0 && full[2] == 720
                            && full[3] == 1604);
            int[] searchFull = OverlaySafety.searchCoverBounds(
                    720, 1604, 0.09f, false);
            check("search popup full before continue",
                    searchFull[1] == 0 && searchFull[3] == 1604);
            int[] searchOpen = OverlaySafety.searchCoverBounds(
                    720, 1604, 0.09f, true);
            check("continue reveals bar, grid to bottom edge",
                    searchOpen[1] == 144
                            && searchOpen[1] + searchOpen[3] == 1604);
            eq("overlay type with permission",
                    OverlaySafety.overlayWindowType(true), 2038);
            eq("overlay type fallback",
                    OverlaySafety.overlayWindowType(false), 2032);
            eq("urgent scan immediate",
                    OverlaySafety.scanDelayMs(0, 50, 1_000), 0);
            eq("urgent scan bounded interval",
                    OverlaySafety.scanDelayMs(0, 50, 20), 30);
            eq("content scan fast",
                    OverlaySafety.scanDelayMs(30, 80, 1_000), 30);
            // : Continue drops popup; searching stays open,
            // returning to unfocused grid re-covers.
            check("grid covered before continue",
                    OverlaySafety.shouldCoverSearch(
                            true, false, false, false, 0));
            check("continue grace no re-cover",
                    !OverlaySafety.shouldCoverSearch(
                            true, true, false, false, 100));
            check("focused search stays open",
                    !OverlaySafety.shouldCoverSearch(
                            true, true, true, false, 60_000));
            check("results stay open",
                    !OverlaySafety.shouldCoverSearch(
                            true, true, false, true, 60_000));
            check("back on grid re-covers",
                    OverlaySafety.shouldCoverSearch(true, true,
                            false, false,
                            OverlaySafety.SEARCH_CONTINUE_GRACE_MS));
            check("no grid no cover",
                    !OverlaySafety.shouldCoverSearch(
                            false, false, false, false, 0));
            check("entrance fade present but snappy",
                    OverlaySafety.OVERLAY_FADE_MS >= 150
                            && OverlaySafety.OVERLAY_FADE_MS <= 300);
            // Nav fix: main window ends at bar edges, bar
            // strips get non-touchable scrims, keys show through.
            int[] main = OverlaySafety.computeBounds(
                    720, 1604, 0, 82, 0, 89);
            check("main window between bars",
                    main[1] == 82 && main[1] + main[3] == 1604 - 89);
            java.util.List<int[]> strips =
                    OverlaySafety.barScrimStrips(720, 1604, 0, 82, 0, 89);
            check("two bar scrims", strips.size() == 2);
            check("status scrim strip",
                    strips.get(0)[1] == 0 && strips.get(0)[3] == 82);
            check("nav scrim reaches bottom edge",
                    strips.get(1)[1] + strips.get(1)[3] == 1604
                            && strips.get(1)[3] == 89);
            check("scrim translucent, keys visible",
                    OverlaySafety.BAR_SCRIM_ALPHA > 100
                            && OverlaySafety.BAR_SCRIM_ALPHA < 220);
            check("no bars no scrims",
                    OverlaySafety.barScrimStrips(720, 1604, 0, 0, 0, 0)
                            .isEmpty());
            java.util.List<int[]> land =
                    OverlaySafety.barScrimStrips(1604, 720, 0, 60, 89, 0);
            check("landscape side nav scrim",
                    land.size() == 2
                            && land.get(1)[0] + land.get(1)[2] == 1604);
            // Exact fill: bar-only insets. Mandatory
            // gesture areas (taller/wider than the bars) must
            // not shrink the popup inside the bar edges.
            int[] barIn = OverlaySafety.barOnlyInsets(
                    new int[]{0, 82, 0, 0}, new int[]{0, 0, 0, 89});
            check("bar insets status+nav exact",
                    barIn[0] == 0 && barIn[1] == 82
                            && barIn[2] == 0 && barIn[3] == 89);
            barIn = OverlaySafety.barOnlyInsets(
                    new int[]{0, 60, 0, 0}, new int[]{0, 0, 89, 0});
            check("landscape bar insets exact",
                    barIn[1] == 60 && barIn[2] == 89
                            && barIn[0] == 0 && barIn[3] == 0);
            check("null/negative insets safe",
                    OverlaySafety.barOnlyInsets(null,
                            new int[]{-5, 0, 0, 40})[3] == 40
                            && OverlaySafety.barOnlyInsets(null, null)[1]
                                    == 0);
            // Tiling invariant: main popup + bar scrims cover
            // the WHOLE display with no gap and no overlap, for
            // portrait/landscape/gesture/3-button geometries.
            int[][] geoms = {
                    {720, 1604, 0, 82, 0, 89},
                    {1080, 2400, 0, 80, 0, 30},
                    {1080, 2400, 0, 80, 0, 132},
                    {1604, 720, 0, 60, 89, 0},
                    {1604, 720, 89, 60, 0, 0},
                    {1080, 2400, 0, 0, 0, 0}};
            boolean tiles = true;
            for (int[] g : geoms) {
                int[] m = OverlaySafety.computeBounds(
                        g[0], g[1], g[2], g[3], g[4], g[5]);
                long area = (long) m[2] * m[3];
                for (int[] strip : OverlaySafety.barScrimStrips(
                        g[0], g[1], g[2], g[3], g[4], g[5])) {
                    area += (long) strip[2] * strip[3];
                    // No strip may overlap the main popup.
                    boolean overlap = strip[0] < m[0] + m[2]
                            && strip[0] + strip[2] > m[0]
                            && strip[1] < m[1] + m[3]
                            && strip[1] + strip[3] > m[1];
                    if (overlap) tiles = false;
                }
                if (area != (long) g[0] * g[1]) tiles = false;
                // Popup edges land exactly on the bar edges.
                if (m[0] != g[2] || m[1] != g[3]
                        || m[0] + m[2] != g[0] - g[4]
                        || m[1] + m[3] != g[1] - g[5]) tiles = false;
            }
            check("popup+scrims tile display, no gaps",
                    tiles);
            coverBar.focused = true;
            check("typing uncovers search",
                    !ShortFormDetector.scanResult(IG, coverGrid, false)
                            .searchGrid);
            coverBar.focused = false;
            ShortFormDetector.Node results = pad(node("",
                    "FrameLayout", "", coverBar,
                    node("com.instagram.android:id/search_results",
                            "", ""), coverNav));
            check("search results usable",
                    !ShortFormDetector.scanResult(IG, results, false)
                            .searchGrid);

            // Profile opened from search. Search tab stays
            // selected and stale search/explore markers may remain,
            // rectangular Reels thumbnails fill the grid below the
            // profile — none of that may pop the cover/block.
            ShortFormDetector.Node thumb1 = node(
                    "com.instagram.android:id/image_preview",
                    "android.widget.ImageView", "reel by");
            thumb1.wFrac = 0.33f; thumb1.hFrac = 0.25f;
            thumb1.topFrac = 0.45f;
            ShortFormDetector.Node thumb2 = node(
                    "com.instagram.android:id/clips_thumbnail",
                    "android.widget.ImageView", "reel by");
            thumb2.wFrac = 0.33f; thumb2.hFrac = 0.25f;
            thumb2.topFrac = 0.45f;
            ShortFormDetector.Node profileFromSearch = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/action_bar_search_edit_text",
                            "android.widget.Button", "search"),
                    node("com.instagram.android:id/explore_grid",
                            "", "", thumb1),
                    node("com.instagram.android:id/profile_header",
                            "", "",
                            node("com.instagram.android:id/profile_avatar",
                                    "", ""),
                            node("com.instagram.android:id/profile_username",
                                    "", ""),
                            node("", "", "follow"),
                            node("", "", "followers")),
                    node("com.instagram.android:id/profile_media_grid",
                            "", "", thumb2,
                            node("com.instagram.android:id/clips_view_count",
                                    "", ""),
                            node("com.instagram.android:id/clips_action_bar",
                                    "", "")),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true),
                    node("com.instagram.android:id/feed_tab",
                            "", "home"),
                    node("com.instagram.android:id/clips_tab",
                            "", "reels"),
                    node("com.instagram.android:id/profile_tab",
                            "", "profile")));
            ShortFormDetector.Result profRes =
                    ShortFormDetector.scanResult(IG,
                            profileFromSearch, false);
            check("profile from search no popup",
                    profRes.verdict == 0 && !profRes.searchGrid
                            && !profRes.searchSurface
                            && profRes.allowedSurface);
            // Thumbnails + selected Search tab alone, profile
            // known only by follow/followers controls: no cover.
            ShortFormDetector.Node profileThumbsOnly = pad(node("",
                    "FrameLayout", "",
                    node("", "", "follow"),
                    node("", "", "followers"),
                    node("com.instagram.android:id/media_grid",
                            "", "",
                            node("com.instagram.android:id/image_preview",
                                    "android.widget.ImageView",
                                    "reel by"),
                            node("com.instagram.android:id/clips_thumbnail",
                                    "", "")),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true)));
            check("profile thumbnails never trigger",
                    !ShortFormDetector.scanResult(IG,
                            profileThumbsOnly, false).searchGrid
                            && ShortFormDetector.scan(IG,
                                    profileThumbsOnly) == 0);
            // Post / DM / create / feed with stale selected
            // Search tab: never covered.
            for (String allowedId : new String[]{
                    "post_detail", "direct_thread",
                    "creation_container", "feed_container"}) {
                ShortFormDetector.Node allowed = pad(node("",
                        "FrameLayout", "",
                        node("com.instagram.android:id/search_bar",
                                "", ""),
                        node("com.instagram.android:id/explore_grid",
                                "", ""),
                        node("com.instagram.android:id/" + allowedId,
                                "", ""),
                        new ShortFormDetector.Node(
                                "com.instagram.android:id/search_tab",
                                "", "search and explore",
                                true, true)));
                check("" + allowedId + " never covered",
                        !ShortFormDetector.scanResult(IG, allowed,
                                false).searchGrid);
            }
            // Explore tab itself still covered.
            check("explore tab still covered",
                    ShortFormDetector.scanResult(IG, coverGrid,
                            false).searchGrid);
            // Reel opened from the searched profile: viewer flags.
            ShortFormDetector.Node reelFromProfile = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/profile_header",
                            "", ""),
                    node("com.instagram.android:id/clips_viewer_view_pager",
                            "", ""),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true)));
            eq("reel opened from profile flagged",
                    ShortFormDetector.scan(IG, reelFromProfile), 1);
            // Viewer marker nested inside a profile grid thumbnail
            // is a stale/entry fragment, never the viewer.
            ShortFormDetector.Node staleInGrid = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/profile_header",
                            "", ""),
                    node("com.instagram.android:id/profile_media_grid",
                            "", "",
                            node("com.instagram.android:id/clips_viewer_view_pager",
                                    "", ""))));
            eq("stale viewer in profile grid ignored",
                    ShortFormDetector.scan(IG, staleInGrid), 0);
            // Regression matrix: popup strictly Search tab +
            // opened Reels; every other surface stays clear.
            ShortFormDetector.Node storyFromSearch = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/reel_viewer_container",
                            "", ""),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true)));
            check("story never covered/blocked",
                    ShortFormDetector.scan(IG, storyFromSearch) == 0
                            && !ShortFormDetector.scanResult(IG,
                                    storyFromSearch, false)
                                    .searchGrid);
            ShortFormDetector.Node dmSearch = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/direct_inbox",
                            "", ""),
                    node("com.instagram.android:id/search_bar",
                            "", ""),
                    node("com.instagram.android:id/image_preview",
                            "android.widget.ImageView", "reel by")));
            check("DM search never covered",
                    !ShortFormDetector.scanResult(IG, dmSearch,
                            false).searchGrid);
            // Submitted search results ("For you"): account row
            // with Following button + large Reel/post thumbnails
            // below. Content grid covered below the IDs; the
            // Following button must not exempt it.
            ShortFormDetector.Node resThumb = node(
                    "com.instagram.android:id/image_preview",
                    "android.widget.ImageView", "reel by");
            resThumb.wFrac = 0.42f; resThumb.hFrac = 0.24f;
            resThumb.topFrac = 0.25f;
            ShortFormDetector.Node resThumb2 = node(
                    "com.instagram.android:id/clips_thumbnail",
                    "android.widget.ImageView", "reel by");
            resThumb2.wFrac = 0.42f; resThumb2.hFrac = 0.24f;
            resThumb2.topFrac = 0.25f;
            ShortFormDetector.Node forYou = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/action_bar_search_edit_text",
                            "android.widget.EditText", "search"),
                    node("com.instagram.android:id/search_results",
                            "", "",
                            node("", "", "following"),
                            resThumb, resThumb2),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true)));
            ShortFormDetector.Result forYouRes =
                    ShortFormDetector.scanResult(IG, forYou, false);
            check("results For-you content covered",
                    forYouRes.verdict == 0 && forYouRes.searchGrid
                            && forYouRes.searchResultsContent);
            check("results cover below account row",
                    forYouRes.coverTopFrac > 0.16f
                            && forYouRes.coverTopFrac < 0.30f);
            // Accounts-only results: IDs list, no content grid.
            ShortFormDetector.Node accountsOnly = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/action_bar_search_edit_text",
                            "android.widget.EditText", "search"),
                    node("com.instagram.android:id/search_results",
                            "", "",
                            node("", "", "following"),
                            node("", "", "follow")),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true)));
            check("accounts-only results usable",
                    !ShortFormDetector.scanResult(IG,
                            accountsOnly, false).searchGrid);
            // Explore with only search bar + selected tab (no
            // explore/grid IDs in this Instagram build): covered.
            ShortFormDetector.Node exploreBarTab = pad(node("",
                    "FrameLayout", "",
                    node("com.instagram.android:id/action_bar_search_edit_text",
                            "android.widget.EditText",
                            "search with meta ai"),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true),
                    node("com.instagram.android:id/feed_tab",
                            "", "home"),
                    node("com.instagram.android:id/clips_tab",
                            "", "reels"),
                    node("com.instagram.android:id/profile_tab",
                            "", "profile")));
            check("explore bar+tab covered",
                    ShortFormDetector.scanResult(IG,
                            exploreBarTab, false).searchGrid);
            // Profile page (followers stats) with thumbnails and
            // stale selected Search tab: never covered.
            ShortFormDetector.Node profilePage = pad(node("",
                    "FrameLayout", "",
                    node("", "", "following"),
                    node("", "", "followers"),
                    node("com.instagram.android:id/search_results",
                            "", "", resThumb),
                    new ShortFormDetector.Node(
                            "com.instagram.android:id/search_tab",
                            "", "search and explore", true, true)));
            check("profile page never covered",
                    !ShortFormDetector.scanResult(IG,
                            profilePage, false).searchGrid);
            // Gesture navigation: popup stays out of bottom
            // home-gesture and side back-gesture areas; scrims
            // tile the rest with no gap.
            int[] popIn = OverlaySafety.popupInsets(
                    new int[]{0, 82, 0, 30},
                    new int[]{48, 0, 48, 90});
            check("gesture insets win per side",
                    popIn[0] == 48 && popIn[1] == 82
                            && popIn[2] == 48 && popIn[3] == 90);
            int[] gMain = OverlaySafety.computeBounds(
                    1080, 2400, popIn[0], popIn[1],
                    popIn[2], popIn[3]);
            long gArea = (long) gMain[2] * gMain[3];
            for (int[] strip : OverlaySafety.scrimStripsAround(
                    1080, 2400, gMain)) {
                gArea += (long) strip[2] * strip[3];
            }
            check("gesture popup+scrims tile display",
                    gArea == 1080L * 2400L
                            && gMain[0] == 48
                            && gMain[1] + gMain[3] == 2400 - 90);
            check("no gesture insets = bar insets",
                    OverlaySafety.popupInsets(
                            new int[]{0, 82, 0, 89}, null)[3] == 89);
            // Pre-emptive tab taps: source node ID classifies
            // in the same frame, before any structure scan.
            eq("tap reels tab blocks",
                    OverlaySafety.tabActionForTap(IG,
                            "com.instagram.android:id/clips_tab",
                            "reels"),
                    OverlaySafety.TAB_SHORT_FORM);
            eq("tap search tab covers",
                    OverlaySafety.tabActionForTap(IG,
                            "com.instagram.android:id/search_tab",
                            "search and explore"),
                    OverlaySafety.TAB_SEARCH);
            eq("tap feed tab allowed",
                    OverlaySafety.tabActionForTap(IG,
                            "com.instagram.android:id/feed_tab",
                            "home"),
                    OverlaySafety.TAB_ALLOWED);
            eq("tap profile tab allowed",
                    OverlaySafety.tabActionForTap(IG,
                            "com.instagram.android:id/profile_tab",
                            "profile"),
                    OverlaySafety.TAB_ALLOWED);
            eq("profile reels tab not bottom nav",
                    OverlaySafety.tabActionForTap(IG,
                            "com.instagram.android:id/profile_clips_tab",
                            "reels"),
                    OverlaySafety.TAB_NONE);
            eq("tap reel opens viewer",
                    OverlaySafety.tabActionForTap(IG, "",
                            "reel by someone"),
                    OverlaySafety.TAB_SHORT_FORM);
            eq("tap photo nothing",
                    OverlaySafety.tabActionForTap(IG,
                            "com.instagram.android:id/image_preview",
                            "photo"),
                    OverlaySafety.TAB_NONE);
            eq("tap shorts tab blocks",
                    OverlaySafety.tabActionForTap(YT,
                            "com.google.android.youtube:id/shorts_tab",
                            "shorts"),
                    OverlaySafety.TAB_SHORT_FORM);
            // Partial cover top converts against full display.
            eq("partial cover top exact",
                    OverlaySafety.partialCoverTopPx(2400, 80, 0.25f),
                    600);
            eq("partial cover full when frac 0",
                    OverlaySafety.partialCoverTopPx(2400, 80, 0f),
                    80);
            check("scrim hides content, keys show",
                    OverlaySafety.BAR_SCRIM_ALPHA >= 200
                            && OverlaySafety.BAR_SCRIM_ALPHA < 240);
            check("fade-out smooth but immediate",
                    OverlaySafety.OVERLAY_FADE_OUT_MS >= 100
                            && OverlaySafety.OVERLAY_FADE_OUT_MS <= 220);
        }

        // ---- v4.1 arbiter: fail toward gone
        {
            String yt = Prefs.APP_PACKAGES[YT];
            // Mini-player window never proves foreground.
            java.util.List<ForegroundPicker.Win> miniOnly =
                    new java.util.ArrayList<>();
            miniOnly.add(new ForegroundPicker.Win(yt,
                    ForegroundPicker.TYPE_APPLICATION, true, true, 9, true));
            check("mini-player window proves nothing",
                    ForegroundPicker.pick(miniOnly,
                            "com.ronnie.gatekeeper") == null);
            // Mini-player over launcher: launcher picked (genuine leave).
            java.util.List<ForegroundPicker.Win> miniHome =
                    new java.util.ArrayList<>();
            miniHome.add(new ForegroundPicker.Win(yt,
                    ForegroundPicker.TYPE_APPLICATION, false, false, 9, true));
            miniHome.add(new ForegroundPicker.Win("com.oppo.launcher",
                    ForegroundPicker.TYPE_APPLICATION, true, true, 1));
            check("mini-player over launcher picks launcher",
                    "com.oppo.launcher".equals(ForegroundPicker.pick(
                            miniHome, "com.ronnie.gatekeeper")));
            // Inactive+unfocused kept-alive YT window: no proof.
            java.util.List<ForegroundPicker.Win> stale =
                    new java.util.ArrayList<>();
            stale.add(new ForegroundPicker.Win(yt,
                    ForegroundPicker.TYPE_APPLICATION, false, false, 9));
            check("v4.1 stale inactive YT window proves nothing",
                    ForegroundPicker.pick(stale,
                            "com.ronnie.gatekeeper") == null);
            // Transient window: churn right after overlay shows is
            // ignored; a later leave is genuine even if a stale
            // snapshot still names YouTube.
            check("v4.1 transient inside window ignored",
                    ForegroundPicker.isTransientLeave(yt, yt, true, 4_999));
            check("v4.1 leave after transient window is genuine",
                    !ForegroundPicker.isTransientLeave(yt, yt, true, 5_001));
            check("v4.1 leave long after overlay is genuine",
                    !ForegroundPicker.isTransientLeave(yt, yt, true, 120_000));
        }

        // ---- v4.1 daily scrolling cap setting 0/20/30 per app
        for (int app : new int[]{IG, YT}) {
            String tag = app == IG ? "IG" : "YT";
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            long t = t0;
            eq(tag + " cap: default 20", p.scrollCapMin(app), 20);
            eq(tag + " cap: other app default 20",
                    p.scrollCapMin(1 - app), 20);
            // Invalid values ignored.
            check(tag + " cap: invalid 15 refused",
                    !p.setScrollCapMin(app, 15, t));
            eq(tag + " cap: invalid 15 ignored", p.scrollCapMin(app), 20);
            // Cap 0: scrolling off, real reasons fine.
            // (First-ever choice: free.)
            check(tag + " cap: first choice applies",
                    p.setScrollCapMin(app, 0, t));
            eq(tag + " cap: set 0", p.scrollCapMin(app), 0);
            check(tag + " cap0: cap reached (off)",
                    p.scrollCapReached(app, t));
            eq(tag + " cap0: scrolling max 0",
                    p.maxSessionMs(app, Prefs.INTENT_SCROLL, t), 0);
            check(tag + " cap0: scrolling session refused",
                    !p.startSession(app, Prefs.INTENT_SCROLL, 5, t));
            check(tag + " cap0: message/create still allowed",
                    p.startSession(app, Prefs.INTENT_FIRST, 30, t));
            check(tag + " cap0: short-form never allowed",
                    !p.shortFormAllowed(app, t));
            p.pauseSession(app, t + 5 * MIN);
            // Per-app independence.
            eq(tag + " cap: other app still 20",
                    p.scrollCapMin(1 - app), 20);
            // Persistence across restart.
            Prefs p2 = new Prefs(new Context(disk));
            eq(tag + " cap: persists across restart",
                    p2.scrollCapMin(app), 0);
            p = p2;
            // Cap 20 enforced (chosen after the 24h lock).
            check(tag + " cap: change after 24h applies",
                    p.setScrollCapMin(app, 20, t + 24 * HOUR));
            check(tag + " cap20: scrolling allowed again",
                    p.startSession(app, Prefs.INTENT_SCROLL, 20, t));
            check(tag + " cap20: short-form allowed in session",
                    p.shortFormAllowed(app, t));
            p.reconcileState(app, t + 20 * MIN); // expiry -> 45 block
            check(tag + " cap20: cap reached at 20",
                    p.scrollCapReached(app, t + 20 * MIN));
            eq(tag + " cap20: remaining 0",
                    p.scrollRemainingMs(app, t + 20 * MIN), 0);
            // Raising mid-day makes scrolling available again
            // (after the whole-app block is served).
            if (app == YT) {
                p.setScrollCapMin(app, 30, t + 48 * HOUR);
                check(tag + " cap raised: no longer reached",
                        !p.scrollCapReached(app, t + 20 * MIN));
                eq(tag + " cap raised: 10 left",
                        p.scrollRemainingMs(app, t + 20 * MIN), 10 * MIN);
                p.setScrollCapMin(app, 20, t + 72 * HOUR);
            } else {
                check(tag + " IG cap 30 refused",
                        !p.setScrollCapMin(app, 30, t + 48 * HOUR));
                p.setScrollCapMin(app, 10, t + 48 * HOUR);
            }
            check(tag + " cap lowered below used: reached",
                    p.scrollCapReached(app, t + 20 * MIN));
            check(tag + " cap lowered: tomorrow resets",
                    !p.scrollCapReached(app, t + 24 * HOUR));
        }


        // ---- v4.2 wizard shown-once + service status + guidance
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            check("v4.2 wizard not done on first launch", !p.wizardDone());
            p.setWizardDone();
            check("v4.2 wizard done after setup", p.wizardDone());
            Prefs p2 = new Prefs(new Context(disk));
            check("v4.2 wizard stays done across restart", p2.wizardDone());

            String pkg = "com.ronnie.gatekeeper";
            String cls = "com.ronnie.gatekeeper.GateService";
            check("v4.2 service parse: long form",
                    Prefs.serviceEnabledInList(pkg + "/" + cls, pkg, cls));
            check("v4.2 service parse: short form in list",
                    Prefs.serviceEnabledInList(
                            "com.other/.Svc:" + pkg + "/.GateService",
                            pkg, cls));
            check("v4.2 service parse: absent",
                    !Prefs.serviceEnabledInList("com.other/.Svc", pkg, cls));
            check("v4.2 service parse: null",
                    !Prefs.serviceEnabledInList(null, pkg, cls));
            check("v4.2 service parse: empty",
                    !Prefs.serviceEnabledInList("", pkg, cls));
            check("v4.2 service parse: similar name no match",
                    !Prefs.serviceEnabledInList(
                            pkg + "/.GateServiceFake", pkg, cls));

            check("1.8 guidance Oppo",
                    Prefs.autostartGuidance("OPPO").contains("App management"));
            check("1.8 guidance Realme own label",
                    Prefs.autostartGuidance("realme").contains("your Realme")
                            && !Prefs.autostartGuidance("realme")
                                    .contains("Oppo"));
            check("1.8 guidance OnePlus own label",
                    Prefs.autostartGuidance("OnePlus").contains("your OnePlus"));
            check("1.8 guidance Xiaomi HyperOS",
                    Prefs.autostartGuidance("Xiaomi").contains("HyperOS")
                            && Prefs.autostartGuidance("Xiaomi")
                                    .contains("Manage apps"));
            check("1.8 guidance Redmi label",
                    Prefs.autostartGuidance("Redmi Xiaomi")
                            .contains("your Redmi"));
            check("1.8 guidance Poco label",
                    Prefs.autostartGuidance("POCO Xiaomi")
                            .contains("your Poco"));
            check("1.8 guidance Vivo",
                    Prefs.autostartGuidance("vivo")
                            .contains("Background power consumption management"));
            check("1.8 guidance iQOO label",
                    Prefs.autostartGuidance("iQOO vivo")
                            .contains("your iQOO"));
            check("1.8 guidance Samsung never-sleeping",
                    Prefs.autostartGuidance("samsung")
                            .contains("Never auto sleeping"));
            check("1.8 guidance Tecno",
                    Prefs.autostartGuidance("TECNO")
                            .contains("Phone Master"));
            check("1.8 guidance Infinix label",
                    Prefs.autostartGuidance("Infinix")
                            .contains("your Infinix"));
            check("1.8 guidance Honor",
                    Prefs.autostartGuidance("HONOR")
                            .contains("Run in background"));
            check("1.8 guidance generic real path",
                    Prefs.autostartGuidance("Google")
                            .contains("Unrestricted"));
            check("Guidance Xiaomi lock in Recents, no optional extras",
                    !Prefs.autostartGuidance("OPPO")
                            .contains("Sleep standby")
                            && !Prefs.autostartGuidance("OPPO")
                                    .contains("Recents")
                            && Prefs.autostartGuidance("Xiaomi")
                                    .contains("Recents")
                            && !Prefs.autostartGuidance("vivo")
                                    .contains("Recents")
                            && !Prefs.autostartGuidance("samsung")
                                    .contains("Remove permissions")
                            && !Prefs.autostartGuidance("TECNO")
                                    .contains("Stop app when idle"));
            check("v4.2 guidance null safe",
                    Prefs.autostartGuidance(null).length() > 0);

            check("v4.2 serviceWasOn default false", !p.serviceWasOn());
            p.markServiceSeenOn();
            check("v4.2 serviceWasOn remembered",
                    new Prefs(new Context(disk)).serviceWasOn());
        }

        // ---- 1.2 no-scrolling streak + weekly scrolling total
        {
            Map<String, Object> disk = new HashMap<>();
            // Tracking starts Fri 11 Dec 2026; Fri..Tue zero
            // scrolling, "now" = Tue 15 -> 5-day streak
            // (today counts while still zero).
            disk.put("stats_2026-12-11_ig_i0", 1);
            Prefs p = new Prefs(new Context(disk));
            long tue = at(2026, 12, 15, 10, 0);
            eq("streak 5 zero days incl today",
                    p.noScrollStreak(IG, tue), 5);
            // Scroll the next day: back to 0 immediately.
            disk.put("stats_2026-12-16_ig_scroll_ms", 5 * MIN);
            eq("streak breaks on scroll day",
                    p.noScrollStreak(IG, at(2026, 12, 16, 10, 0)), 0);
            // Even a few seconds today breaks it.
            disk.put("stats_2026-12-16_ig_scroll_ms", 30 * SEC);
            eq("streak today partial scroll = 0",
                    p.noScrollStreak(IG, at(2026, 12, 16, 10, 0)), 0);
            // Zero again Thu: streak restarts at 1 (Wed broke).
            disk.put("stats_2026-12-16_ig_scroll_ms", 5 * MIN);
            eq("streak restarts after break",
                    p.noScrollStreak(IG, at(2026, 12, 17, 10, 0)), 1);
            // No tracked data at all: no fake streak.
            eq("streak no data = 0",
                    p.noScrollStreak(YT, tue), 0);
            // Per-app independence: YT scrolled today, IG not.
            disk.put("stats_2026-12-11_yt_i0", 1);
            disk.put("stats_2026-12-15_yt_scroll_ms", 5 * MIN);
            eq("streak YT broken today",
                    p.noScrollStreak(YT, tue), 0);
            eq("streak IG unaffected by YT",
                    p.noScrollStreak(IG, tue), 5);
            // Days before tracking began never count.
            Map<String, Object> disk2 = new HashMap<>();
            disk2.put("stats_2026-12-15_ig_i0", 1); // starts Tue
            Prefs p2 = new Prefs(new Context(disk2));
            eq("streak skips pre-tracking days",
                    p2.noScrollStreak(IG, at(2026, 12, 16, 10, 0)), 2);
            check("streak label 5 days",
                    Prefs.noScrollStreakLabel(5).endsWith(
                            "No-scrolling streak: 5 days"));
            check("streak label 1 day",
                    Prefs.noScrollStreakLabel(1).endsWith(
                            "No-scrolling streak: 1 day"));
            // Weekly scrolling total, per app (week Mon 14..).
            long wed = at(2026, 12, 16, 10, 0);
            disk.put("stats_2026-12-15_ig_scroll_ms", 10 * MIN);
            disk.put("stats_2026-12-15_yt_scroll_ms", 5 * MIN);
            eq("scrolling this week IG ms",
                    p.scrollMsThisWeek(IG, wed), 15 * MIN);
            eq("scrolling this week YT ms",
                    p.scrollMsThisWeek(YT, wed), 5 * MIN);
            // Report data carries streak + combined total.
            Prefs.ReportData rd = p.reportData(wed);
            eq("report streak IG broken Wed",
                    rd.noScrollStreak[IG], 0);
            eq("report combined scrolling ms",
                    rd.combinedScrollMs, 20 * MIN);
            check("scroll minutes label 0",
                    Prefs.scrollMinutesLabel(0).equals("0 min"));
            check("scroll minutes label 37",
                    Prefs.scrollMinutesLabel(37 * MIN).equals("37 min"));
            check("scroll minutes label sub-minute rounds to 1",
                    Prefs.scrollMinutesLabel(20 * SEC).equals("1 min"));
        }

        // ---- 1.1 gate scrolling-status visibility
        {
            check("status hidden on Message",
                    Prefs.gateScrollStatusAlpha(
                            Prefs.INTENT_FIRST, false) == 0f);
            check("status hidden on Create/Learn",
                    Prefs.gateScrollStatusAlpha(
                            Prefs.INTENT_SECOND, false) == 0f);
            check("status hidden on non-scroll even if cap hit",
                    Prefs.gateScrollStatusAlpha(
                            Prefs.INTENT_FIRST, true) == 0f);
            float faint = Prefs.gateScrollStatusAlpha(
                    Prefs.INTENT_SCROLL, false);
            check("status faint on scrolling card",
                    faint > 0f && faint <= 0.4f);
            check("status clear when scrolling unavailable",
                    Prefs.gateScrollStatusAlpha(
                            Prefs.INTENT_SCROLL, true) >= 0.8f);
        }

        // ---- v4.2 weekly report aggregation (tracked data only)
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            Prefs.ReportData empty = p.reportData(t0);
            check("v4.2 report empty week flagged", empty.empty);
            eq("v4.2 report empty counts zero",
                    empty.intentionCounts[IG][0], 0);
            // Week of Mon 14 Dec: seed IG + YT.
            disk.put("stats_2026-12-14_ig_i0", 3);
            disk.put("stats_2026-12-15_ig_i0", 2);
            disk.put("stats_2026-12-15_ig_i1", 1);
            disk.put("stats_2026-12-16_ig_i2", 4);
            disk.put("stats_2026-12-16_ig_scroll_ms", 25 * MIN);
            disk.put("stats_2026-12-16_ig_blocks", 2);
            disk.put("stats_2026-12-21_ig_i0", 9); // next week: excluded
            disk.put("stats_2026-12-14_yt_i1", 5);
            disk.put("stats_2026-12-14_yt_scroll_ms", 10 * MIN);
            Prefs.ReportData r = p.reportData(at(2026, 12, 16, 10, 0));
            check("v4.2 report not empty", !r.empty);
            eq("v4.2 report IG message sessions",
                    r.intentionCounts[IG][0], 5);
            eq("v4.2 report IG create sessions",
                    r.intentionCounts[IG][1], 1);
            eq("v4.2 report IG scrolling sessions",
                    r.intentionCounts[IG][2], 4);
            eq("v4.2 report IG scroll ms", r.scrollMs[IG], 25 * MIN);
            eq("v4.2 report IG cap", r.capMin[IG], 20);
            eq("v4.2 report IG blocks", r.blocks[IG], 2);
            eq("v4.2 report YT learn sessions",
                    r.intentionCounts[YT][1], 5);
            eq("v4.2 report YT scroll ms", r.scrollMs[YT], 10 * MIN);
            eq("v4.2 report week start Monday",
                    r.weekStartMs, at(2026, 12, 14, 0, 0));
        }

        // ---- block stays absolute (no emergency pass), 45m
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            check("v4.2 block: session starts",
                    p.startSession(IG, Prefs.INTENT_FIRST, 5, t0));
            eq("v4.2 block: expiry blocks",
                    p.reconcileState(IG, t0 + 5 * MIN), Prefs.STATE_BLOCKED);
            eq("block: full 45m remains",
                    p.appBlockRemainingMs(IG, t0 + 5 * MIN), 45 * MIN);
            check("block: no entry at minute 44",
                    !p.startSession(IG, Prefs.INTENT_FIRST, 5,
                            t0 + 49 * MIN));
            eq("block: still blocked at minute 44",
                    p.reconcileState(IG, t0 + 49 * MIN),
                    Prefs.STATE_BLOCKED);
            eq("block: free only after full 45m",
                    p.reconcileState(IG, t0 + 50 * MIN), Prefs.STATE_FREE);
        }

        // ---- v4.3 cap-change cooldown: 24h lock, per app
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            // First-ever choice is free, then the lock runs.
            check("v4.3 cap: not locked before first choice",
                    !p.scrollCapChangeLocked(IG, t0));
            check("v4.3 cap: first choice free",
                    p.setScrollCapMin(IG, 10, t0));
            eq("v4.3 cap: first choice applied", p.scrollCapMin(IG), 10);
            check("v4.3 cap: locked right after choosing",
                    p.scrollCapChangeLocked(IG, t0));
            check("v4.3 cap: change refused during lock",
                    !p.setScrollCapMin(IG, 0, t0 + HOUR));
            eq("v4.3 cap: value unchanged during lock",
                    p.scrollCapMin(IG), 10);
            check("v4.3 cap: still locked at 23h59m",
                    p.scrollCapChangeLocked(IG, t0 + 24 * HOUR - MIN));
            check("v4.3 cap: refused at 23h59m",
                    !p.setScrollCapMin(IG, 20, t0 + 24 * HOUR - MIN));
            // Per-app independence: YouTube unaffected by IG's lock.
            check("v4.3 cap: other app not locked",
                    !p.scrollCapChangeLocked(YT, t0 + HOUR));
            check("v4.3 cap: other app first choice free",
                    p.setScrollCapMin(YT, 0, t0 + HOUR));
            eq("v4.3 cap: other app applied", p.scrollCapMin(YT), 0);
            check("v4.3 cap: IG still locked after YT choice",
                    p.scrollCapChangeLocked(IG, t0 + 2 * HOUR));
            // Same value is a no-op: neither applies nor extends.
            check("v4.3 cap: same value no-op during lock",
                    !p.setScrollCapMin(IG, 10, t0 + 12 * HOUR));
            // Lock expires exactly at 24h from the choice (the
            // same-value tap at +12h did not extend it).
            check("v4.3 cap: unlocked at exactly 24h",
                    !p.scrollCapChangeLocked(IG, t0 + 24 * HOUR));
            check("v4.3 cap: change applies after 24h",
                    p.setScrollCapMin(IG, 20, t0 + 24 * HOUR));
            eq("v4.3 cap: new value applied", p.scrollCapMin(IG), 20);
            // New choice starts a fresh 24h lock.
            check("v4.3 cap: re-locked after new choice",
                    p.scrollCapChangeLocked(IG, t0 + 25 * HOUR));
            check("v4.3 cap: change refused in fresh lock",
                    !p.setScrollCapMin(IG, 0, t0 + 47 * HOUR));
            // Same value after expiry: no-op, does not start a lock.
            check("v4.3 cap: same value no-op after expiry",
                    !p.setScrollCapMin(IG, 20, t0 + 48 * HOUR));
            check("v4.3 cap: same-value tap started no lock",
                    !p.scrollCapChangeLocked(IG, t0 + 48 * HOUR));
            check("v4.3 cap: real change still free after no-op",
                    p.setScrollCapMin(IG, 0, t0 + 48 * HOUR));
            // Lock + value survive restart.
            Prefs p2 = new Prefs(new Context(disk));
            eq("v4.3 cap: value survives restart",
                    p2.scrollCapMin(IG), 0);
            check("v4.3 cap: lock survives restart",
                    p2.scrollCapChangeLocked(IG, t0 + 49 * HOUR));
            check("v4.3 cap: change refused after restart in lock",
                    !p2.setScrollCapMin(IG, 10, t0 + 49 * HOUR));
            check("v4.3 cap: YT lock independent after restart",
                    !p2.scrollCapChangeLocked(YT, t0 + 49 * HOUR));
            // Invalid value never applies, locked or not.
            check("v4.3 cap: invalid refused while unlocked",
                    !p2.setScrollCapMin(YT, 15, t0 + 49 * HOUR));
            eq("v4.3 cap: invalid left value alone",
                    p2.scrollCapMin(YT), 0);
        }


        // ---- Timer audit: exact, no drift/slow/stop in-app ----
        // Both apps x all intentions, 15 min, ticker every 500ms
        // with deterministic jitter/gaps; remaining must equal
        // 900000-elapsed at every tick, expiry exactly at 15:00.
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            for (int intent = 0; intent < 3; intent++) {
                Map<String, Object> disk = new HashMap<>();
                Prefs p = new Prefs(new Context(disk));
                if (intent == Prefs.INTENT_SCROLL) {
                    p.setScrollCapMin(app, 30, t0);
                }
                String tag = "timer app" + app + " intent" + intent;
                check(tag + " starts 15m",
                        p.startSession(app, intent, 15, t0));
                long now = t0;
                boolean exact = true;
                int tick = 0;
                while (now < t0 + 15 * MIN) {
                    long step = 500 + ((tick * 137L) % 700);
                    if (tick % 97 == 50) step += 4_321; // handler gap
                    now = Math.min(now + step, t0 + 15 * MIN);
                    int state = p.reconcileState(app, now);
                    long want = t0 + 15 * MIN - now;
                    if (now < t0 + 15 * MIN) {
                        if (state != Prefs.STATE_SESSION
                                || p.sessionRemainingMs(app, now) != want) {
                            exact = false;
                        }
                    } else if (state != Prefs.STATE_BLOCKED) {
                        exact = false;
                    }
                    tick++;
                }
                check(tag + " exact every tick, expiry at 15:00", exact);
                eq(tag + " tracked exactly 15m",
                        p.trackedMs("2026-12-14", app, intent), 15 * MIN);
                eq(tag + " block ends 45m after expiry",
                        p.appBlockRemainingMs(app, t0 + 15 * MIN), 45 * MIN);
            }
        }
        // Pause/resume cycles: only in-app time counts, double
        // pause/resume never double-counts or refunds.
        for (int app = 0; app < Prefs.APP_COUNT; app++) {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            p.startSession(app, Prefs.INTENT_FIRST, 15, t0);
            long inApp = 0, now = t0;
            long[] stretches = {61_000, 179_000, 5_000, 300_000, 354_999};
            for (long stretch : stretches) {
                now += stretch; inApp += stretch;
                p.reconcileState(app, now);
                p.pauseSession(app, now);
                p.pauseSession(app, now + 10 * MIN); // double pause
                eq("timer app" + app + " paused exact",
                        p.sessionRemainingMs(app, now + 3 * HOUR),
                        15 * MIN - inApp);
                now += 47 * MIN; // away / locked
                p.resumeSession(app, now);
                p.resumeSession(app, now); // double resume
                eq("timer app" + app + " resumed exact",
                        p.sessionRemainingMs(app, now), 15 * MIN - inApp);
            }
            eq("timer app" + app + " 1ms left before expiry",
                    p.sessionRemainingMs(app, now), 1);
            eq("timer app" + app + " expiry exact after cycles",
                    p.reconcileState(app, now + 1), Prefs.STATE_BLOCKED);
            eq("timer app" + app + " tracked exact after cycles",
                    p.trackedMs("2026-12-14", app, Prefs.INTENT_FIRST),
                    15 * MIN);
        }
        // Checkpoint survives process kill: no refunded time.
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            p.startSession(IG, Prefs.INTENT_SECOND, 15, t0);
            p.reconcileState(IG, t0 + 10 * MIN); // checkpoint commit
            Prefs p2 = new Prefs(new Context(disk)); // killed+revived
            p2.pauseStaleSession(IG, t0 + 40 * MIN, 3_000);
            eq("timer kill: remaining as of checkpoint, no refund",
                    p2.sessionRemainingMs(IG, t0 + 40 * MIN), 5 * MIN);
            p2.resumeSession(IG, t0 + 40 * MIN);
            eq("timer kill: expiry 5m after resume",
                    p2.reconcileState(IG, t0 + 45 * MIN),
                    Prefs.STATE_BLOCKED);
        }
        // Wall-clock jumps cannot stretch/shrink a session/block.
        {
            Map<String, Object> disk = new HashMap<>();
            Prefs p = new Prefs(new Context(disk));
            p.startSession(YT, Prefs.INTENT_FIRST, 15, t0);
            p.correctClockJump(YT, -HOUR); // clock set back 1h
            eq("timer clock-back: remaining unchanged",
                    p.sessionRemainingMs(YT, t0 - HOUR + 5 * MIN),
                    10 * MIN);
            p.correctClockJump(YT, 2 * HOUR); // then forward 2h
            eq("timer clock-forward: remaining unchanged",
                    p.sessionRemainingMs(YT, t0 + HOUR + 5 * MIN),
                    10 * MIN);
            eq("timer clock jumps: expiry still exact",
                    p.reconcileState(YT, t0 + HOUR + 15 * MIN),
                    Prefs.STATE_BLOCKED);
            p.correctClockJump(YT, -30 * MIN);
            eq("timer clock-back: block not stretched",
                    p.appBlockRemainingMs(YT, t0 + HOUR + 15 * MIN
                            - 30 * MIN), 45 * MIN);
        }
        // Foreground fallback entry detection.
        {
            check("fallback: instagram entry detected",
                    ForegroundPicker.isGuardedEntry(
                            "com.instagram.android", "com.miui.home"));
            check("fallback: known instagram not entry",
                    !ForegroundPicker.isGuardedEntry(
                            "com.instagram.android",
                            "com.instagram.android"));
        }

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
