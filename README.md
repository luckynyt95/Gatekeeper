<p align="center"><img src="gatekeeper-logo-1024.png" width="160" alt="Gatekeeper logo"></p>

# Gatekeeper

Android app that gates Instagram and YouTube behind an intention-and-time prompt, blocks Reels/Shorts outside scrolling sessions, and enforces session and daily scrolling limits.

## Features

- Intention prompt on every opening. Instagram: Message/Story or Post / create (5–30 min), or Just scrolling (5–20 min). YouTube: Watch specific or Learn (5–45 min), or Just scrolling (5–20 min).
- Reels/Shorts blocked during non-scrolling sessions; profiles and channel pages remain browsable.
- Whole app blocked for 45 minutes when any session ends. Instagram and YouTube are timed independently.
- Daily scrolling limit per app: 0, 20 (default), or 30 minutes. Changes take effect immediately and cannot be changed again for 24 hours.
- Session clock pauses while the app is in the background; remaining time is retained.
- Usage tracking by intention, weekly totals, no-scrolling streak, and a shareable weekly report card.
- No in-app disable switch. Android 8.0 (API 26) and later.

## How it works

Gatekeeper is a single AccessibilityService plus a dashboard activity, written in pure Java with no AndroidX and no Gradle.

- **Foreground detection.** Window-state events identify the foreground package. Because YouTube emits secondary player/PiP window events shortly after entry, dismissal decisions are arbitrated against `AccessibilityService.getWindows()`: an overlay is only dismissed when the window list confirms the guarded app is no longer the foreground application. A 1-second ticker performs the same check in reverse, recovering entry events that were dropped or coalesced.
- **Reels/Shorts detection.** Inside Instagram and YouTube only, the service inspects the accessibility node tree's structure — view IDs (`flagReportViewIds`), class names, and selected-tab state. Viewer/player markers flag short-form playback; visible profile/channel surfaces suppress weaker grid and tab markers, so browsing profiles does not false-positive. Node text is never read (`getText()` is never called), and snapshots are discarded immediately after the check.
- **Overlay.** The gate is a `TYPE_ACCESSIBILITY_OVERLAY` window sized to the exact system-bar insets, so it fills the usable screen while the status and navigation bars remain system-owned, visible, and functional. No `SYSTEM_ALERT_WINDOW` permission is required. A watchdog dismisses the overlay if the foreground app cannot be confirmed.
- **Timers and state.** Session deadlines, block end times, daily counters, and streaks are persisted in `SharedPreferences` as wall-clock timestamps, so they survive process death and restarts. Daily counters reset at local midnight.

## Privacy

- Zero permissions declared, including no `INTERNET`. The app is fully offline.
- Screen structure is inspected only inside Instagram and YouTube, only to detect the Reels/Shorts viewer.
- Message and content text is never read, stored, or transmitted. All data stays on the device.

## Install

1. Download the APK (for example `Gatekeeper_v1.8.apk`) from the [latest release](https://github.com/luckynyt95/Gatekeeper/releases/latest) and install it (allow "Install unknown apps" if prompted), or build from source (see Build below).
2. Open Gatekeeper and follow the setup guide to enable its Accessibility service. If the toggle is greyed out: Settings → Apps → Gatekeeper → ⋮ → "Allow restricted settings".
3. Leave any "Shortcut" / accessibility-button toggle off; Gatekeeper does not use it.
4. Complete the battery step in the setup guide (the essential keep-alive setting for your phone brand), so the service is not killed in the background.

Updates install over earlier versions and retain settings and streaks.

## Build

Requirements: JDK 17, Android platform 34, build-tools 34.0.0. Set `JAVA_HOME` and `ANDROID_HOME`, then:

```sh
bash build.sh        # produces Gatekeeper.apk
bash tests/run.sh # JVM unit tests
```

The build is a manual `aapt2 → javac → d8 → zipalign → apksigner` pipeline. PNG assets are stored base64-encoded under `assets-base64/`; `build.sh` restores them before compiling.

Signing: set `GATEKEEPER_KEYSTORE` to your keystore path. Without it, a throwaway debug key is generated locally, which cannot update a release install. Release updates must be signed with the same key as the installed build. Never commit a keystore.

## Licence

GPL-3.0 — see [LICENSE](LICENSE).

Not affiliated with Instagram, Meta, YouTube, or Google.
