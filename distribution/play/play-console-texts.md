# Play Console texts (paste-ready)

## Store listing
Title (30 chars max): Gatekeeper: Stop Doomscrolling -> use "Gatekeeper – Doomscroll Guard" if length rejected.
Short description (80 max): Asks why before Instagram/YouTube opens. Blocks Reels & Shorts.
Full description: reuse F-Droid full_description.txt, add trust line first:
"Free, offline, no internet permission. Gatekeeper cannot see your messages and nothing leaves your phone. The code is public — anyone can check."

## Accessibility declaration (core functionality)
Gatekeeper's core function requires the AccessibilityService API. It detects when Instagram or YouTube comes to the foreground and shows an intention prompt; during non-scrolling sessions it inspects screen structure (view IDs/class names only, never text) inside those two apps to detect the Reels/Shorts viewer and block it. No content is read, stored, or transmitted; the app has no internet permission. Without Accessibility, the gate and Reels/Shorts blocking cannot work. Prominent in-app disclosure is shown in the setup wizard before the user is sent to Accessibility settings, with a privacy page repeating it.

## Data safety answers
- Does your app collect or share any of the required user data types? No.
- Data collected: none. Data shared: none. No internet permission; keep-alive permissions only (foreground service notification, battery exemption). No SDKs, no network.
- Security practices: data is not transferred off device (fully offline); users can delete all data by uninstalling (allowBackup=false).

## Reviewer notes
Enable Accessibility for Gatekeeper during setup (guide in app), then open Instagram: gate appears. Choose Message/Story and open Reels: blocked. Choose Just scrolling 5 min. No login required. Not affiliated with Instagram/Meta/YouTube/Google.
