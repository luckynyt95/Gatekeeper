# Gatekeeper — Play Store launch checklist

Audited 18 Dec 2026. Nothing submitted, no account created, nothing paid.
Package: `com.ronnie.gatekeeper` (permanent once published — cannot change).
Current release: v1.9, versionCode 51, minSdk 26 (Android 8+), no internet permission; battery-exemption, notification and display-over-other-apps permissions, no permanent notification.

## Ready ✅

- **AAB (unsigned):** `Gatekeeper-1.8-target36-unsigned.aab` (284 KB) in this
  folder. targetSdk 36 (Play requires API 36 for new apps since 31 Aug 2026),
  versionCode 33. Verified by bundletool manifest dump when built.
- **Store listing texts:** `play-console-texts.md` in this folder.
  - Title (30/30 chars): `Gatekeeper: Stop Doomscrolling`
  - Short description (≤80): "Asks why before Instagram/YouTube opens. Blocks Reels & Shorts."
  - Full description: F-Droid `full_description.txt` (936 chars, limit 4000),
    trust line first. Current canon (45-min lock, Message/Story, cap 20/zero).
- **Accessibility declaration text:** paste-ready in `play-console-texts.md`.
  `isAccessibilityTool` is NOT claimed (correct — not a disability tool).
  In-app prominent disclosure exists: setup wizard "Why Accessibility?" screen
  before sending user to Settings; privacy page repeats it.
- **Data safety answers:** no data collected, none shared, no internet permission (battery-exemption + notification permissions),
  no SDKs, no network, `allowBackup=false`, delete by uninstalling.
- **Reviewer notes:** paste-ready in `play-console-texts.md` (enable
  Accessibility, open Instagram, gate appears, Message/Story blocks Reels,
  no login, not affiliated with Meta/Google).
- **Screenshots:** 5 phone screenshots, 1080×1920, in
  `distribution/screenshots/final/1.png`–`5.png` (Play needs ≥2, 16:9/9:16).
- **Icon:** 512×512 `distribution/screenshots/final/icon.png` (exact phone logo).
- **Privacy policy:** standalone `privacy-policy.html` in this folder, ready
  to host (replace contact-email placeholder first; hosting URL still needed).
- **Feature graphic:** `feature-graphic-1024x500.png` (1024×500, exact logo,
  "Gatekeeper — What are you here for?"), view-checked.
- **Upload key + signed AAB:** `gatekeeper-upload.keystore` (RSA 4096,
  alias `gatekeeper-upload`) + `Gatekeeper-1.8-target36-signed.aab`,
  jarsigner-verified. Password only in `upload-key-password.txt` (chmod 600).
  BACK UP keystore + password in two places; never commit either to GitHub.
- **Accessibility demo script:** `accessibility-demo-script.md` (60–90s shot
  list). Recording itself still to do on phone.

## Missing ❌

1. **Developer account** — holder must be genuinely 18+, own identity, $25
   one-time, identity verification, payments/tax profile in holder's name.
   (Ronnie is 17 until 20 Jun 2027; father's agreement unconfirmed. Never fake age/identity.)
2. ~~Upload key + signed AAB~~ ✅ done (see Ready). Still: enrol in Play App
   Signing at upload; back up keystore + password twice, account holder
   keeps a copy. Play signature differs from GitHub/F-Droid — switchers must
   uninstall first (streaks/settings lost). Say so in README once live.
3. ~~Feature graphic~~ ✅ done (see Ready).
4. **Privacy policy public URL** — host `privacy-policy.html` (e.g. GitHub
   Pages) after replacing the contact-email placeholder. Required in Console.
5. **Accessibility demo video recording** — script ready
   (`accessibility-demo-script.md`); record on phone before submitting.
6. **Explicit consent tap (maybe)** — disclosure screen exists; if reviewer
   asks, add "I understand — open settings" affirmative button in Play build.
7. **Closed-test testers** — new personal account: ≥12 testers opted in
   continuously 14 days before production access application (+ Google
   review, up to ~7 days). Recruit 15–18 (hostel/IIT friends) with Gmail
   addresses before creating the track; opt-out restarts that tester's 14 days.
8. **Console form answers to prepare at submission:** category (Productivity),
   content rating questionnaire (no objectionable content → Everyone),
   target audience (18+ / not children — do not target under-13),
   contact email + website (GitHub repo), app access (no login; reviewer
   notes above), ads declaration (no ads), government/finance/health: no.

## Order of steps

1. **Decide account holder** (genuinely 18+, own ID/payment). ← FIRST STEP
2. Recruit 15–18 testers, collect Gmail addresses (parallel, slow gate).
3. Host privacy policy URL (replace email placeholder) + record demo video per script. Feature graphic ✅.
4. Create Play Console account ($25, identity verification — can take days).
5. Upload keystore + signed AAB ✅ — back up key + password twice before upload.
6. Create app in Console: name, package `com.ronnie.gatekeeper`, free, Productivity.
7. Fill store listing (texts/screenshots/icon/feature graphic above).
8. Fill declarations: Accessibility (paste text + demo video), Data safety
   (answers above), content rating, target audience, ads, app access.
9. Upload signed AAB to **closed testing** track, add tester emails, roll out.
10. 14 days with 12+ testers opted in; collect feedback, fix issues, note
    changes (production-access form asks engagement + what changed).
11. Apply for production access; Google review.
12. Production rollout (staged %). Update README: Play link +
    signature-switch warning. Keep versionCode increasing across
    GitHub/F-Droid/Play forever.

## Timeline reality

Account verification (days) + 14-day closed test + production review
(up to ~7 days) = **minimum ~3 weeks** from account creation to public launch.

## Stale docs warning

`~/workspace/proactivity/gatekeeper-play-launch-pack.md` (14 Dec) describes
v2.3 / 1-hour block / "No-Mercy" naming — superseded. Use this checklist +
`play-console-texts.md` + `distribution/REPORT.md` (17 Dec) as canon.
