# Gatekeeper — What are you here for?

A tracker + doomscrolling guard. It tracks where your Instagram
and YouTube time goes — and guards Reels/Shorts. Every time you
open either app, one question: **"What are you here for?"**

![Gatekeeper logo](logo/gatekeeper-logo-1024.png)

Current version: **1.9**.

## The rules (all of them)

- Every opening asks: Message/Story / Post / create (YouTube: specific / learn)
  or **Just scrolling** — and every choice picks a time.
  Reels/Shorts open only when scrolling was picked.
- Instagram: every choice picks **5 / 10 / 15 / 20 minutes**.
  YouTube Specific/Learn: **5 / 10 / 15 / 20 / 30 / 45 minutes**
  (30 preselected). Scrolling: **5 / 10 / 15 / 20 minutes**.
- **When any picked time ends, the whole app is blocked for
  45 minutes.** No entry during the block; it ends by itself and
  the next opening asks again. Instagram and YouTube block
  independently.
- **Daily scrolling limit: Instagram 0, 10 or 20 minutes;
  YouTube 0, 20 or 30 minutes** (default 20, set in Gatekeeper). Once chosen,
  it can be changed again only after 24 hours (per app; the
  remaining time is not shown). Reaching it
  blocks Reels/Shorts till midnight; 0 means scrolling is off.
  After a whole-app block ends, the gate returns with scrolling
  done for today; Message/Story + Post/create remain choosable. Profiles and
  channel pages are always browsable in Message/Story + Post/create
  (Specific/Learn) sessions — only the Reels/Shorts viewer
  itself is blocked there.
- Leaving pauses any session clock; remaining time is remembered.
  The block only starts when picked time actually runs out.
  Daily counters reset at local midnight and survive restarts.
- There is **no in-app disable/pause switch**, by design.
- In non-scrolling Instagram sessions, the Search/Explore
  tab is covered: searching for people and profiles stays
  usable, grid Reels cannot be opened or previewed. The cover
  appears only on that tab — profiles (including profiles
  opened from search), posts, feed, stories, messages and
  create are never covered. Choosing Just scrolling removes the cover for
  that session; when scrolling time ends, the usual
  45-minute whole-app block still applies.
- **Tracker:** foreground time in both apps is counted by
  intention (Message/Story + Post/create/Scrolling; Specific/Learn/Scrolling).
  The dashboard shows today per app and a **Your week** comparison
  for Instagram and YouTube equally: this week's total with
  ↑/↓ % vs last week, Mon–Sun bars, and the intention split.
  History is kept on-device for over 8 weeks.
- **Scrolling week:** per app, your no-scrolling streak
  (consecutive days with zero scrolling; scrolling breaks
  it) and your total scrolling this week (plus both
  apps combined), shown on the dashboard.
- **Weekly report card:** a shareable image of your week
  (sessions by intention, no-scrolling streak, weekly
  scrolling total, blocks),
  made on the phone from your real tracked numbers.
- **Setup wizard** on first launch (reopenable as "Setup guide")
  and a plain-words **Privacy** page in the app. If the
  accessibility service is off, the dashboard shows a red
  warning with brand-specific keep-alive steps. The 45-minute
  block has no exceptions and no emergency pass.

## Privacy

Fully offline, **no internet permission**. Permissions: unrestricted battery so phones are less likely to silently kill the gate on screen lock, notifications (never forced, no permanent notification), and display over other apps for full-screen gate/block popups.
Gatekeeper checks screen structure inside Instagram/YouTube only
to spot Reels/Shorts; it never reads messages or content, stores
nothing about them, and sends nothing anywhere.

## Safety

Gate and block overlays cover the whole display, including
behind the status and navigation bars. System nav keys stay
visible over the cover and back/home/recents work natively.
Display-over-other-apps is requested in setup, with the
accessibility overlay as fallback. It vanishes the moment
anything else comes to the front, a watchdog dismisses it if
foreground is ever unconfirmed. Android 8 (API 26) and up.

## Install / update

Installs over earlier versions as an update (same signing key).
Fresh install: tap the APK, allow "Install unknown apps", open
Gatekeeper, enable it in Accessibility settings (greyed-out
toggle: Settings → Apps → Gatekeeper → ⋮ → "Allow restricted
settings"). Leave any "Shortcut" / accessibility-button toggle
OFF — Gatekeeper never requests it; it only adds a floating
button. If the gate stops appearing, your phone is probably
killing it in the background — allow background activity / don't
optimize its battery and re-check the Accessibility toggle.

## Source & rebuild

Pure Java, no AndroidX, no Gradle. Source in `app/`
(`MainActivity`, `GateService`, `Prefs`, `OverlaySafety`,
`ShortFormDetector`, `ForegroundPicker`, `ReportCard`,
`ReportProvider`, `Ui`, `Views`). Rebuild with `./build.sh`;
tests with `bash tests/run.sh`. Signed with the local debug
keystore (`debug.keystore`) — updates must reuse it.
