Title: Gatekeeper — intention gate for Instagram/YouTube (com.ronnie.gatekeeper)

Gatekeeper is a free, open-source Android app that prevents doomscrolling. Every time Instagram or YouTube opens, it asks "What are you here for?" Message/Story or Post/create sessions block Reels/Shorts completely; scrolling sessions are time-boxed (5–20 min, daily cap 20 min or zero); when any session ends the app locks for 45 minutes. Includes no-scrolling streaks and a weekly report.

- Source: https://github.com/luckynyt95/Gatekeeper (GPL-3.0)
- Latest release: v1.8 (versionCode 33), tagged
- Pure Java, no Gradle/AndroidX, zero dependencies, no internet permission, keep-alive permissions only
- Build: bash build.sh (aapt2 -> javac -> d8 -> zipalign -> apksigner). Note: PNG assets are stored base64-encoded in assets-base64/ and restored by build.sh (a limitation of the tool used to push them); the restored files are the real app icons/logo and can be hash-checked.
- Fastlane metadata is in the repo under fastlane/metadata/android/en-US/
- I am the author and request inclusion. Happy to adjust the build recipe as reviewers advise.
