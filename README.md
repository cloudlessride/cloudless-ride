2026-12-17
this project is a Personal bike riding app starting with pixel 7, fitbit air, and magene s3+ cadence sensor.
the project will be based on the initial work I already did with AI coders - "RideCadence" now at version V0.13.1.

Zeev

---

## Cloudless Ride

<p align="center"><img src="docs/icon.png" width="160" alt="Cloudless Ride icon: a rider climbing a slope"></p>

**Your rides stay on your phone. Open source, offline.**

A personal, open-source (GPL-3.0) Android bike-ride app, built for fun-first riding with steady improvement. It uses only open Bluetooth standards, so it works with any standard heart rate and speed/cadence sensor, not one vendor's. It works offline and keeps your data on your phone.

Currently tested on a Pixel 7 (Android 17) with a Fitbit Air (heart rate) and a Magene S3+ (cadence). It started as "RideCadence" (versions up to 0.14, see old-versions/) and was called "Open Bike Ride" from 0.15 to 0.26.

**What it does**

- Live ride screen: heart rate, cadence, speed, climb with elevation, time, distance, with zone colours, trend arrows and sensor status.
- Goals per ride (distance, moving time, out and back, time in heart rate zone, time at a cadence, climbing), saved sets.
- Units: km or miles, metres or feet (set separately; data is stored metric).
- Rider settings: your own heart rate and cadence zones, with a suggestion from age and resting heart rate. Optionally (off until you turn it on) it reads your resting heart rate from Health Connect, written by Fit or Google Health, to keep the zone current and to note a high morning reading before a ride.
- Bike profiles with wheel size, and up to three sensors: heart rate, cadence and speed (two S3+ work together).
- Route reference from a GPX file: how close you are to the planned route, off-route warning.
- Visual ride summary and a Progress screen: totals for the week, month, year and all time, records, km per week, month or year, and an optional long-ride goal with a gentle build-up (your pace: +5%, +10% or +15% a week, with an easy week every 4th).
- Ride insights (test): after each ride, one neutral line comparing your heart rate with your usual for that pace and climbing on that bike, worked out on the phone from your earlier rides. You can mark each one Accurate, Off or Unsure (kept in a local log you can export). It can be turned off in About.
- How did it feel: an optional effort and tags (windy, hot, tired, strong) on each ride summary, kept on the phone and in backups.
- Writes cadence to Health Connect (Google Health reads it); every ride saved as a CSV in Downloads/CloudlessRide.

**Download**

Each Release has the APK attached. Every change also builds an APK, downloadable from the Actions tab.

**Moving to a new phone:** in Progress, tap Export > Backup (ZIP). It holds all rides and, if you choose, your bikes and settings and your paired sensors. On the new phone, install the app and import the ZIP; it asks before replacing settings or sensors. The app keeps your data out of Android's automatic backup on purpose (health and location data), so this export is the way to move it. "Rides table (CSV)" gives one row per ride for a spreadsheet or another app, without locations.

**Importing rides:** in Progress, tap "Import rides from files (CSV, TCX or backup ZIP)" and pick several files at once: this app's CSV files, or TCX files such as a GPS workout exported from Google Health. Only cycling activities are imported; possible duplicates are asked about.

**Coming from Open Bike Ride (0.26 or earlier)?** Cloudless Ride is a new app on your phone (new app ID), so it can't update the old one. To bring everything over:

1. In Open Bike Ride: Progress > Export > Backup (ZIP). Include your bikes and settings, and your paired sensors if you want to skip pairing again.
2. Install Cloudless Ride (it sits next to the old app) and open it once, allowing its permissions.
3. In Cloudless Ride: Progress > Import, pick the backup ZIP, and say yes to restoring settings (and sensors).
4. Check your rides, bikes, goals and settings. Allow Health Connect for Cloudless Ride when asked; cadence the old app already wrote stays in Health Connect.
5. Once everything is there, uninstall Open Bike Ride. Its ride files stay in Downloads/OpenBikeRide until you delete them.

**Coming from RideCadence?** Cloudless Ride installs as a new app next to it. In Progress, tap "Import rides from files" and pick the CSV files in Downloads/RideCadence to bring your rides over. Goals and goal sets need setting again; sensors pair again on the first Start. Then you can uninstall RideCadence.

## Build and use

### 1. Install on your phone (once)

1. Install Android Studio on your computer (free, developer.android.com/studio).
2. Get the code: in Android Studio, File > New > Project from Version Control, URL `https://github.com/cloudlessride/cloudless-ride` (or download the repository as a ZIP from GitHub and open the folder). Let it finish syncing; the first time it downloads what it needs.
   Or skip building: install the APK from the latest Release.
3. On the Pixel: Settings > About phone > tap "Build number" 7 times. Then Settings > System > Developer options > turn on "USB debugging".
4. Connect the phone with a USB cable, accept the prompt on the phone.
5. For the small, optimized version: View > Tool Windows > Build Variants, set "app" to **release**.
6. In Android Studio pick your Pixel at the top and press the green Run button.

If Android Studio offers to upgrade Gradle or plugin versions, accept.

### 2. Prepare the sensors

- Magene S3+: mount it on the crank arm and make sure it is in cadence mode. Spin the crank to wake it.
- Fitbit Air: in the Google Health app, Connections > your Air > Share heart rate. The Air has to be in sharing mode for the app to see it.
- The first time you open Cloudless Ride it asks for Bluetooth, location, notifications and Health Connect. Allow all.

### 3. Let Google Health read the cadence

Google Health app > Connections > Partner apps > Manage Health Connect. Make sure Google Health is allowed to read exercise / cadence data.

### 4. A ride

1. Start a bike workout in Google Health as usual (it records the workout and heart rate).
2. Open Cloudless Ride, tap Start. Wait for "Heart rate: connected" and "Cadence: connected".
3. Ride. The screen stays on.
4. At the end tap Stop in Cloudless Ride, then end the workout in Google Health.
5. Each ride is saved as a CSV file in Downloads/CloudlessRide (open it with the Files app). To send a ride anywhere you choose, open it in Progress and tap "Share this ride".

### Notes

- If the Fitbit Air never connects, its live sharing may not work with this app while Google Health is also using it. A Bluetooth chest strap is the fallback, the app reads it with no changes.
- Health Connect permission: if the prompt doesn't appear, allow it in Settings > Security & privacy > Privacy controls > Health Connect > App permissions > Cloudless Ride (exercise). Resting heart rate is asked for only when you turn it on in Rider settings.
- Pairing: on the first Start the app pairs with the first heart rate sensor and cadence sensor it finds, then only ever connects to those. The Sensors screen (hidden during a ride) shows each sensor's battery and when it last connected, and finds and pairs new ones. Pair at home, not at a group ride.
- Speed sensor (optional): a second S3+ in speed mode on the wheel hub. Pair it on the Sensors screen: its first data tells the app whether it is in cadence or speed mode. With it, speed and distance come from the wheel, with GPS taking over if the wheel sensor goes quiet. Without it, GPS gives speed.
- Bikes: tap the bike button next to Start to choose the bike, or "Edit bikes" for name, type and wheel size. The wheel size is for the wheel with the speed sensor (front or rear hub, chosen per bike): pick its tyre or type the circumference in mm. Each ride records its bike, and Progress can show one bike's rides. After a ride with a speed sensor and good GPS (3 km or more), the summary checks the wheel size and offers a correction.
- Stop needs two taps within 3 seconds, so a bump can't end the ride.
- The screen stays on only while recording.
- Speed needs precise location. If you chose "approximate", turn on precise location for the app.
- Climbing angle needs a few seconds of riding before it shows, and smooths out short bumps.

## Release signing (maintainers)

Release APKs are signed with one permanent key, so each version installs over the previous one (and the same key serves as the Google Play upload key). The key is never in this repository:

- GitHub Actions reads it from the protected environment `release` (Settings > Environments): secrets `RELEASE_KEYSTORE_BASE64` (the .jks file, base64-encoded), `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. The environment allows only `v*` tags and needs the owner's approval, and only the release job uses it, so ordinary and pull-request builds never see the key.
- On your own computer, put a `keystore.properties` file in the project folder (it is git-ignored):

```
storeFile=/path/to/your-release-key.jks
storePassword=...
keyAlias=...
keyPassword=...
```

The key from before the rename keeps working: its file name and alias don't need to match the app's name.

Keep the .jks file and its passwords backed up somewhere safe. Without the key, a new version can't install over the old one.

## Graphics

One drawing, `art/cloudless-ride.svg`, is the source of every picture: the launcher icon (colour and themed), the splash screen animation, the About screen's animation and picture, and `docs/icon.png`. After changing it, run `python3 tools/make_graphics.py` (needs Python 3, and rsvg-convert for the PNG); `--preview splash.gif` also draws the splash animation as the app plays it.

## Privacy

The app has no internet access and sends nothing anywhere. Full policy: [cloudlessride.github.io/cloudless-ride/privacy](https://cloudlessride.github.io/cloudless-ride/privacy) (source: [docs/privacy.md](docs/privacy.md)). Keep it in step with the Privacy screen in the app. Every file the app reads or writes, and where: [docs/storage.md](docs/storage.md).

## Changes

See [CHANGELOG.md](CHANGELOG.md).

## License

GNU General Public License v3.0, see [LICENSE](LICENSE).
