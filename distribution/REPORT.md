# Gatekeeper distribution — solving gap #7 (prep only, nothing submitted)

Decision: Gatekeeper on **F-Droid AND GitHub** (GitHub live). F-Droid prioritized: free, no account age gate, auto-updates, privacy audience. Play + iOS prepared, gated on father's accounts.

## Trust first (non-technical users shouldn't get scared)
Plain-language safety line, use everywhere:
> **Free, offline, no internet permission. Gatekeeper cannot see your messages and nothing leaves your phone. The code is public — anyone can check.**

Play Protect wording for README/release (paste-ready):
> **Why does my phone warn me during install?** Android shows this warning for every app installed outside the Play Store — it does not mean the app is harmful. Gatekeeper asks only for keep-alive permissions and has no internet access, so it cannot send your data anywhere. Tap "More details" → "Install anyway". If you prefer, install from F-Droid instead, where updates are automatic.

Simple install explanation:
> 1. Download the file below. 2. Tap it and allow install. 3. Open Gatekeeper and follow the 2-minute guide. That's all — next time Instagram or YouTube opens, Gatekeeper asks one question.

Store screenshots plan (capture on Ronnie's phone, real app, no mockups):
1. Gate screen Instagram — "What are you here for?" with Message/Story, Post/create, Just scrolling.
2. Reels blocked screen in Message/Story session.
3. 45-minute lock countdown.
4. Dashboard: streak + weekly totals.
5. Setup guide battery step. Optional 6: weekly report card.
Sizes: F-Droid 320–3840px sides, ratio 1:2–2:1; Play phone screenshots min 320px, 16:9 or 9:16, at least 2 (use all 5). Feature graphic for Play: 1024×500, logo + question line.

## 1. F-Droid — submission-ready
Prepared in `distribution/fdroid/` and copied into staging repo `fastlane/` (push to GitHub still needed — see Ronnie step):
- `fastlane/metadata/android/en-US/title.txt` (Gatekeeper)
- `short_description.txt` (60 chars, under 80 limit)
- `full_description.txt` (professional, trust line included)
- `changelogs/33.txt` (versionCode 33 = v1.8)
- `images/icon.png` (real 1024 logo); `images/phoneScreenshots/` empty — needs Ronnie's 5 screenshots above.

Repo compliance check:
- ✅ Public source, GPL-3.0 LICENSE in root.
- ✅ Zero dependencies: pure Java, no AndroidX/Gradle, no proprietary libs, no Firebase/GMS. Scanner-clean by construction.
- ✅ Builds from source with FOSS tools (aapt2/javac/d8). Caveat: build is manual `bash build.sh`, not Gradle — fdroiddata recipe must use `build:` shell commands instead of `gradle: yes`. Draft recipe in `distribution/fdroid/com.ronnie.gatekeeper.yml`. PNG assets base64-restored by build.sh — reviewers may ask; explain in inclusion request (connector limitation, hashes verifiable).
- ✅ Tagged release v1.8 exists on GitHub. F-Droid pins builds to tag/commit; future releases must keep tagging + versionCode always increasing across GitHub/F-Droid/Play.
- ⚠️ **Signing-key warning:** F-Droid signs with its own key. F-Droid build cannot update over GitHub APK and vice versa — users switching must uninstall first (settings/streaks lost). Say this plainly in README once live. Reproducible-build route (F-Droid distributes our signed APK) is possible later if builds become byte-reproducible; not required for inclusion.
- AntiFeatures: none (no ads, tracking, network, non-free deps).

Exact current process: inclusion request issue at gitlab.com/fdroid/rfp, or MR to gitlab.com/fdroid/fdroiddata with metadata YAML. Review typically weeks.

**The one step needing Ronnie:** create GitLab account (free) and open the inclusion issue, pasting `distribution/fdroid/inclusion-request.md` verbatim. Also push `fastlane/` folder to GitHub repo first (or ask Juno via browser) and add 5 screenshots. No account created for him.

## 2. Play Store — readiness
Done now:
- **targetSdk 36 AAB variant built and verified:** `distribution/play/Gatekeeper-1.8-target36-unsigned.aab` (290 KB, bundletool manifest dump confirms targetSdk 36, versionCode 33). Manual pipeline works: aapt2 `--proto-format` + d8 + bundletool `build-bundle`. Released 1.8 APK untouched. Play requires target API 36 for new apps since 31 Aug 2026 — met.
- Accessibility declaration text, data-safety answers, store listing: `distribution/play/play-console-texts.md`.
- Prominent disclosure check: setup wizard screen 2 ("Why Accessibility?") explains structure-only checks, no text reading, no internet, before sending user to Settings; privacy page repeats it. Meets prominent-disclosure shape; add explicit consent tap ("I understand — open settings") in Play build if reviewer asks. `isAccessibilityTool` must NOT be claimed (not a disability tool).
- Data safety: no data collected, none shared, no internet permission (keep-alive permissions only), no SDKs. Privacy policy URL still needed (host README privacy section / GitHub page).

Remaining, needs father's Play Console account:
- $25 one-time, father's identity verification, payments/tax profile in his name.
- Upload key + Play App Signing enrolment (Google holds release key; our keystore becomes upload key — Play installs then differ in signature from GitHub/F-Droid builds, same switch warning).
- Closed test: 12 testers × 14 days before production (new personal account).
- Accessibility declaration form + demo video of gate flow; content rating, target audience (not children), app access instructions for reviewer.

## 3. iOS — one-page plan (known)
Father's Apple Developer account ($99/yr, his identity/payments) → apply Family Controls entitlement (weeks, not guaranteed) → cloud Mac for builds (~$30–50/mo while building) → app design: Screen Time shield on official Instagram/YouTube + gate question + filtered web Instagram/YouTube inside Gatekeeper (Reels/Shorts hidden in non-scrolling sessions) + timer/45-min lock/cap/streak native. Limits: web versions (no voice/calls, story posting limited), notifications paused while shielded, website changes can break hiding scripts. Competitors SocialLite (paid) and minulo (free hiding) prove Apple approves this design; Gatekeeper edge = intention + chosen scrolling + lock + streak, free.

## Bottom line
F-Droid can start this week with only Ronnie's GitLab issue + screenshots + fastlane push. That alone fixes auto-updates and most install fear. Play and iOS wait on father's accounts, with all texts and the AAB already prepared.
