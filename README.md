# Gatekeeper 1.6 — What are you here for?

A doomscrolling guard + tracker for Instagram and YouTube.
Every time you open either app, one question:
**"What are you here for?"** Pick a reason, pick a time.
Reels and Shorts only open when you honestly picked scrolling.

![Gatekeeper logo](logo/gatekeeper-logo-1024.png)

## The rules (all of them)

- Every opening asks: **Message / Create** (YouTube:
  **Watch specific / Learn**) or **Just scrolling** — and every
  choice picks a time.
- Message/Create (specific/learn): **5 / 10 / 15 / 20 / 30 /
  45 minutes** (30 preselected). Scrolling: **5 / 10 / 15 /
  20 minutes**.
- Pick anything other than scrolling and **Reels/Shorts are
  completely blocked** for that session. Profiles and channel
  pages stay fully browsable — only the Reels/Shorts viewer
  itself is blocked.
- **When any session's time ends, the whole app is blocked for
  45 minutes.** No entry during the block, no exceptions, no
  emergency pass. It ends by itself; the next opening asks
  again. Instagram and YouTube block independently.
- **Daily scrolling limit, your choice per app: 0, 20 or
  30 minutes** (default 20). Reaching it blocks Reels/Shorts
  till midnight; 0 means scrolling is off. Once changed,
  locked for 24 hours.
- Leaving pauses the session clock; remaining time is
  remembered. The block only starts when picked time actually
  runs out. Daily counters reset at local midnight and survive
  restarts.
- There is **no in-app disable/pause switch**, by design.
- Instagram and YouTube follow **identical rules** — only the
  labels differ.
- **No-scrolling streak:** consecutive days with zero
  scrolling, per app. Scroll even a minute and it resets to 0.
- **Tracker + weekly report card:** time by intention, weekly
  comparison, and a shareable card of your week, made on the
  phone from your real tracked numbers.
- **Setup wizard** on first launch and a plain-words
  **Privacy** page in the app. If the accessibility service is
  off, the dashboard warns you with brand-specific fix steps.

## Privacy

Fully offline, **zero permissions** — not even INTERNET, and
no display-over-apps permission. Gatekeeper checks screen
structure inside Instagram/YouTube only to spot Reels/Shorts;
it never reads messages or content, stores nothing about
them, and sends nothing anywhere. Check the source yourself —
that's the point of this repo.

## Safety

The gate fills the screen up to the system bars; navigation
keys stay visible and work natively, like in any app. The
overlay vanishes the moment anything else comes to the front,
and a watchdog dismisses it if the foreground is ever
unconfirmed. You can never get stuck. Android 8 (API 26) and up.

## Install

Download `Gatekeeper.apk` from the latest release, tap it,
allow "Install unknown apps" if asked. Open Gatekeeper and
follow the setup guide: enable it in Accessibility settings
(greyed-out toggle: Settings → Apps → Gatekeeper → ⋮ →
"Allow restricted settings"). Leave any **Shortcut** toggle
OFF — it only adds a floating button you don't need.
If the gate stops appearing, your phone is probably killing
it in the background — allow background activity / don't
optimize its battery and re-check the Accessibility toggle.

Updates install over earlier versions (same signing key),
keeping your settings and streaks.

## Source & rebuild

Pure Java, no AndroidX, no Gradle. Source in `app/`.
Rebuild with `./build.sh`; tests with `bash tests/run.sh`.
PNG assets are stored base64-encoded under `assets-base64/`
(the repo was uploaded through a text-only channel);
`build.sh` restores them automatically before compiling.
Requires JDK 17 and Android platform 34 / build-tools 34.0.0
(`JAVA_HOME`, `ANDROID_HOME`). Release builds are signed with
the maintainer's own keystore, kept outside this repo
(`GATEKEEPER_KEYSTORE=/path/to/key`); updates must reuse that
same key. A local build without one generates a throwaway
debug key, which cannot update a release install.
Never commit a keystore.

## Licence

GPL-3.0 — see [LICENSE](LICENSE).

Not affiliated with Instagram, Meta, YouTube, or Google.
