# Cloudless Ride

Offline Android bike app, Kotlin, GPL-3.0, package `io.github.cloudlessride`.
Files and storage: docs/storage.md. History: CHANGELOG.md. Future work: open issues.

## Working with Zeev
- Plan first. Change nothing (code, branches, PRs, issues) until he approves the plan.
- An issue is an idea, not approval to start it.
- One open PR at a time.
- Only Zeev merges, publishes releases and approves deployments.
- Never handle the signing key: don't ask for, read, create or commit the .jks,
  `keystore.properties`, its passwords or the `RELEASE_*` secrets.
- Don't change the release job in `build.yml` unless the plan says so.
- Short, honest answers. No flattery, no emojis, commas instead of dashes.
  Say what was not tested.

## App rules
- No libraries in the app, only what Android provides. JUnit is for tests only.
- Everything stays on the phone: no INTERNET permission, accounts or analytics.
- Other apps' files are read-only. Write or delete only the app's own files.
- Ride CSVs are the source of truth. `rides.db` must be rebuildable from them.
- Stored data is metric, units change only the display.
- New data sources are opt-in, off by default.
- Show an insight only when it is reliable, otherwise say less.

## Build
- JDK 17, compileSdk and targetSdk 37, minSdk 34.
- Same check as CI:
  `./gradlew --no-daemon testDebugUnitTest assembleDebug assembleRelease`
- Without the key, release builds are debug-signed. That is expected.
- If it can't be built locally, say so and rely on the PR's Build check.
- Put calculations in code that runs without a phone, with a JUnit test.

## Pull requests
- Branch from current `main`: `v0.32-topic`, or `v0.32-review` for review fixes.
- Title: version and what changed. Body: short bullets, with what was and
  wasn't tested.
- After a merge, follow-ups get a new branch and PR. Don't reuse the merged one.
- A new version raises `versionName`, adds 1 to `versionCode`, and adds a section
  at the top of CHANGELOG.md. Fixes before its release keep the same numbers.
- Update in the same PR when affected:
  - files read or written: docs/storage.md
  - data read, saved or shared: docs/privacy.md and PrivacyPolicyActivity.kt
  - features or setup: README.md
  - insight calculations: `MODEL_VERSION` in RideInsights.kt
  - graphics: edit art/cloudless-ride.svg, run tools/make_graphics.py
- Versions are X.Y, tagged `vX.Y`, for example `v0.32`. Zeev creates the tags.
  - Y goes up by 1 for each version.
  - X stays 0 until Zeev says the app is ready for public release.
  - Z (`v0.32.1`) only for a special case, and only if Zeev agrees.
