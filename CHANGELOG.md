# Changelog

Newest first. Versions up to 0.14 were called RideCadence.

## Version 0.31: direction, zone colours, recovery rides

- Ride summary: a close button (X) stays at the top right while you scroll, and Back closes the summary. Once closed it stays closed, even when Android rebuilds the screen; the ride is always in Progress.
- Distance tile, while riding: your direction as a compass letter (N, NE...) and a north arrow in the top right corner. With a route the arrow turns with the map; long-press for north up. Without a route the tile shows your own track so far, faintly behind the number, turned the same way. The direction comes from the GPS course, which works above about 5 km/h; slower or stopped, the last direction stays, dimmed. TalkBack reads it ("heading north-east").
- How did it feel: a "Recovery" tag, for a ride kept short and easy on purpose. Progress marks those rides with a small "Recovery" label; the rides table export includes it.
- Charts: the heart rate line is blue below your zone, white in it and amber above, like the zone bars. Cadence gets the same kind of chart (10-second averages while pedaling).
- Progress ride cards: average speed, heart rate and cadence as small tiles, like the ride summary, instead of one line of text.
- Ride summary: heart rate, speed, cadence, elevation and your track each sit in their own card, so the charts no longer run into each other. Chart words (range, zone, average) have a small dark backing, so the line can't hide them.
- Elevation: no more jump at the start of a ride. Until GPS has set the sea level (about the first 20 good fixes), the barometer's own height is used, shifted onto the same level; that settling stretch is dashed and marked "settling". The climb total was never affected.
- Insights read heights the same way, so that jump can no longer count as climb. Their numbers are worked out again once (engine version 3).

## Version 0.30: faster, and ride insights (test), part 2

- Ride index: what the app knows about each ride (its summary for Progress and its insight numbers) now lives in one table in the app's private storage (SQLite, built into Android; no library). Each ride file is read once, and again only if it changes; a file that can't be read is remembered rather than read again on every visit. Your ride files in Downloads stay the source of truth: the table can always be rebuilt from them. history.csv moves in once (kept as history.csv.old for this version).
- Progress opens at once with what's known, then checks for new or changed ride files in the background and redraws only if it found any. The ride list shows the newest 15, then 30 more at a time.
- A ride opens with its summary straight away; the insight card is added when ready.
- The ride index is brought up to date in the background after the app starts, so the first ride you open doesn't wait.
- Insight feedback (test): Accurate, Off or Unsure under the insight card, with an optional reason for Off and Unsure (wind, heat, tired, fresh, traffic, sensor glitch). Saved in a log on the phone; About can export it to Downloads or clear it. The log holds no locations, route names or sensor addresses.
- Rides without a bike (often imported ones) can count for every named bike's insights: About > Test features, on by default. Named bikes never mix with each other.
- Insights look for heart rate lags up to 90 seconds (wrist sensors can trail by a minute or more); the numbers are worked out again once.
- Sensor details (tap the sensor pills): how old each sensor's last reading is during a ride, and the last GPS fix.
- Display info: a note on how quickly each sensor responds.
- How did it feel: on every ride summary, an optional effort (Easy, Steady, Hard, Very hard; tap again to clear) and any of Windy, Hot, Tired, Strong. Saved as soon as you tap; no prompts. Included in backups with the settings (merged with what's already on the phone) and in the rides table export (effort, feel_tags). Shown in the insight details; the insights don't use it yet.
- Backups now carry each ride's goals result (met of total), which isn't in the ride files; importing a backup restores it for rides without one. Older backups import as before.

## Version 0.29: ride insights (test), part 1

- Ride summary: an "INSIGHT (TEST)" card with one calm line about the ride, worked out on this phone from your earlier rides with simple statistics. Its info button shows how it was worked out.
- Per bike, once 8 good rides exist (15 min moving, 3 km, heart rate on 70% of it): a baseline of your usual heart rate for a given speed and climb rate, from your last 30 rides (newer ones count more). A difference is shown only when the baseline is reliable, the ride is like ones it has seen, and the difference is at least 5 bpm and clear. Otherwise: heart rate drift, climbing cadence below your zone, time in zone, or how far learning has got.
- Opening a past ride judges it only against rides before it: what the app would have said at the time.
- About > Test features: a switch (on in this test build, not in backups), "View baseline status" (per bike: rides used, recorded and imported rides with their climb rates, the baseline and its error) and "Rebuild baseline cache".
- Nothing is sent anywhere and nothing is added to ride files or backups; a small cache of per-ride numbers is kept in the app's private storage. Climb is worked out the same way for every ride, from smoothed elevation in 2 m steps, so noisy GPS altitude in imported rides counts less.
- No libraries in the app. Automated checks (JUnit, used only on GitHub) test the maths before every build.

## Version 0.28: resting heart rate from Health Connect

- Rider settings: "Use resting heart rate from Health Connect", off until you turn it on. It then reads the last 30 days (written by Fit, Google Health or another app), on this phone only, and keeps nothing. Shows your resting heart rate now (middle value of the last 7 days) and usual (middle value of 30 days).
- Zone suggestion: when the zone from your resting heart rate now differs from yours by 3 bpm or more, Rider settings suggests the new one. Nothing changes unless you tap "Use". The Suggest form fills in your age and resting heart rate for you.
- Year of birth (optional) in Rider settings, for that suggestion; kept on the phone and in backups.
- Before a ride: a gentle note on the start screen when this morning's resting heart rate is 5 or more above your usual. It can be turned off; never shown during a ride.
- Guardrails: "usual" and the note need readings on at least 7 days of the last 30, and the note needs a reading from today. If the permission is turned off in Android's settings, the switch shows off.

## Version 0.27: Cloudless Ride

- New name: **Cloudless Ride** ("Cloudless" under the icon). Your rides stay on your phone, with no cloud, no account and no uploads, and the name now says so. The project moved to github.com/cloudlessride/cloudless-ride (old links redirect).
- New app ID `io.github.cloudlessride`, ready for F-Droid and Google Play. It installs as a new app next to Open Bike Ride: move your data with a backup (Progress > Export > Backup in the old app, then Import in the new one). Steps in the README.
- Rides are saved in Downloads/CloudlessRide; exports and backups are named cloudless-ride-…. Backups from Open Bike Ride still import, with their rides, settings and sensors.
- Splash and About animations: a small cloud behind the rider drifts off and fades as the road levels out. The ride ends cloudless. The icon is unchanged.
- The APK is now cloudless-ride-vX.apk. The drawing is art/cloudless-ride.svg.

## Version 0.26: choose your records, splash screen, one drawing

- Progress: choose which records to show (Choose records). Longest ride, longest time, fastest average speed (rides of 10 km or more) and most climb are on to start; highest average cadence (rides of 30 minutes or more, with at least 10 minutes of cadence), most time in heart rate zone, biggest week, biggest month and longest streak (weeks in a row with a ride) can be added. A ride record opens its ride; a week, month or streak opens its numbers.
- Splash screen: the rider pedals up the climb as it levels out, 0.6 s, each time the app opens fresh (not when returning to it from the background). The bike and rider fill the splash circle.
- About: the same rider, smaller, plays once when the screen opens and settles into the icon; tap it to see it again (a still picture when Android's animations are turned off).
- Menu: Close app, shown only when no ride is recording.
- One drawing for every graphic: art/open-bike-ride.svg, with tools/make_graphics.py making the launcher icon, the splash animation and the README picture from it. The icon now matches the drawing exactly (the road a little thinner). The traced icon and its script are gone.

## Version 0.25: km or miles, metres or feet

- Display screen: two unit settings, set separately. Distance and speed: km and km/h, or miles and mph. Heights: metres or feet (climb, elevation, GPS accuracy). Both start metric.
- Everything shown follows them: ride screen tiles and labels (MPH, MI, CLIMBED FT…), goals (set and shown in your units), the long-ride goal (choices of 10 to 125 miles), the ride summary and its charts and map scale, Progress, routes and the off-route banner.
- Only the screen changes: ride files, history, backups, exports and Health Connect stay metric, so switching never changes your data. Wheel size stays in mm (a measured roll-out length); tyre names stay as the tyre industry writes them.
- Fixes before release: restored backups apply their units at once; the CLIMB (hidden) and north-up labels survive returning to the ride screen; the long-ride goal stays ticked in miles; the route line in the summary follows the units; the summary redraws after a unit change; a chart bar opens only if tapped on the same bar.
- Records in Progress open the ride that set them.
- Goals steppers work with TalkBack and say what they change. The privacy text names "Share this ride" and "Export". Progress no longer opens exported tables in Downloads while looking for rides.

## Version 0.24.1: chart numbers on tap

- Progress chart: tap a bar for that period's exact numbers (total, rides, longest ride, time, climb, heart rate below/in/above zone, average cadence). A key under the chart: "● longest single ride · tap a bar for its numbers".

## Version 0.24: calmer screens, Progress as cards

- Progress is cards like the ride screen: the long-ride goal in one card with a bar (0 to goal, your recent longest, this week's target), totals as four cards (week, month, year, all time), records in one card, each ride as a card with a heart rate zone bar. No monospace tables, so larger phone font sizes no longer break it.
- Progress chart: grey bars, white dots; under each bar the heart rate zone strip and average cadence (the separate table is gone).
- Colour has one job each: blue only means "below your zone". Controls are white labels on bordered pills (▾ opens a choice, › opens a screen) or card rows.
- Same header on every screen: back arrow, title, and ⓘ for background explanations (zones and formulas, wheel size, sensor modes, the build-up plan, gestures). Short cues and warnings stay on the screen.
- Ride screen: no sensor text line while riding; tap the sensor pills for details. "--" is grey. The progress line has a small icon for what it measures (goal, route, long ride). A one-time tip on the first ride about double tap and the pills.
- Menu: rounded card rows with an icon, label and ›.
- About: links as card rows, Debug log as a real switch.
- Screen readers: tiles, pills, progress line, cards and charts are described (TalkBack).

## Version 0.23: backup and export

- "Export all rides" in Progress:
  - Backup (ZIP), to move to a new phone: all ride files, plus bikes and settings (on by default) and paired sensors (off by default: their Bluetooth addresses identify your sensors). A note says the backup holds locations and heart rate.
  - Rides table (CSV), for a spreadsheet or another app: one row per ride (date, bike, distance, times, average speed, climb, heart rate, cadence, time in zones, goals). No locations, no sensor addresses.
  - Saved to Downloads, then Share or Done.
- Import reads the backup ZIP: rides come in like any import (duplicates asked about), then two questions: restore bikes and settings (replaces this phone's), restore paired sensors. Other ZIP files are reported as not a backup.
- Backups are read safely: only this app's own format, ride files only from the backup's rides folder, size limits per file.

## Version 0.22: choose your tiles, tidier main screen

- Display screen (Menu > Display): show 4, 6 or 8 tiles and choose them and their order (▲ ▼), with a small preview. The first 4/6/8 in the list are shown. Reset returns to today's six.
- Six new tiles: average speed, moving time, total climb (m), elevation, average heart rate, clock. A tile whose sensor isn't connected shows --. Ready for future sensors (a power meter tile would join the list).
- Main screen before a ride: Start, Goals, Bike and one Menu button (Progress, Route, Rider settings, Sensors, Bikes, Display, About) instead of three rows of buttons.
- Debug moved to About ("Debug log"), with a note that the log contains sensor Bluetooth addresses.
- Share any ride: "Share this ride (CSV)" on a ride opened from Progress (replaces "Share last ride").

## Version 0.21: Rider settings

- New Rider settings screen (button "Rider", off-ride): your own heart rate and cadence zones, kept apart from app settings. They were fixed in the code. Steppers, or tap the number to type it; low always stays below high.
- "Suggest from my age and resting heart rate": maximum estimated with 208 - 0.7 x age (Tanaka), zone at 60 to 70% of the range between resting and maximum (Karvonen). Shown with a reminder to check it with the talk test. Age and resting rate are not stored.
- The zones colour the HR and CAD tiles and their zone bars, the summary's zone bars and Progress, and set the default for the cadence goal.
- Past rides keep the zones they were ridden with. "Recount past rides with these zones" counts them again from the ride files, after a warning that the earlier figures are replaced. Ride files are not changed.
- Your setup is unchanged: HR 115 to 130, cadence 80 to 95 until you change them.

## Version 0.20.1: duplicate question fix

- Import: the "Possible duplicate" question showed no choices and couldn't be closed. The choices are now buttons below the ride details (Skip this one, Import anyway, Skip all remaining duplicates, Import all remaining, Cancel import), and Back cancels the import with nothing written. The bike question can also be closed with Back.

## Version 0.20: import TCX rides

- "Import rides from files" in Progress takes several files at once, now TCX as well as this app's CSV. TCX is what Google Health exports for a GPS workout (also Garmin, Strava and others).
- Each TCX ride becomes a normal ride file (one row per second): time, position, distance, altitude, heart rate and cadence when the file has them; speed, climb and grade worked out. It then shows in Progress, totals, records and the ride summary.
- Only cycling activities (Sport "Biking") are imported; running, walking, "Other" and the rest are skipped and counted.
- A ride that overlaps an existing ride (or another file in the same import) by more than half its time asks: Skip, Import anyway, Skip all remaining duplicates, Import all remaining.
- You choose once per import which bike the TCX rides were on, or "No bike recorded". CSV files keep their own.
- Imported rides are not written to Health Connect.
- Afterwards a summary: how many imported (TCX/CSV), added to Progress, and skipped with reasons.
- Limits: TCX from Google Health usually has no cadence; climb is only as good as the file's altitude. ZIP files are not read yet.

## Version 0.19: Progress without a fixed goal, rounded tiles

- Ride screen tiles are rounded cards with a small gap between them.
- Long-ride goal is now a setting in Progress: Off (just record rides) or 20 to 200 km. It was fixed at 65 km. Off hides the build-up, the chart's goal line, the "plan" on the ride screen and "Next long ride" in the summary.
- Build-up pace to choose: gentle +5%, steady +10% (default) or faster +15% a week. Every 4th week is an easy week (long ride at about 75% of your recent longest). The target builds on what you actually rode, so a missed week just means it waits. Shown as a rough guide, not medical or coaching advice.
- Totals for this week, month, year and all time: km, rides, time, climb.
- Records: longest ride, most climb, longest time.
- Chart and table by weeks (last 8), months (last 12) or years.
- Goals: "Load goals" offers the plan's long ride only when a long-ride goal is set.
- Nothing changes for an existing setup: the goal stays 65 km at +10% until changed.

## Version 0.18: app icon, clearer wheel size

- New app icon: a rider climbing a slope, light blue and white on black, traced from the design picture (docs/icon-design.jpg, script in tools/trace_icon.py). Vector (sharp at every size, about 4 KB), with a one-colour layer so Pixel themed icons tint it.
- Bikes: the wheel size is now labelled as the wheel with the speed sensor, with a front/rear choice per bike (default front). Only that wheel is measured; without a speed sensor the size isn't used. The Sensors screen and the wheel check name the wheel.

## Version 0.17: bikes and two sensors

- Bikes: name, type and wheel size (tyre list, or circumference in mm). Choose the bike with the button next to Start. "MTB 29er" (29 x 2.25, 2305 mm) is set up for you.
- Each ride records its bike: a `bike` column in the CSV, and the summary title. Progress gets a bike filter once there is more than one bike. Rides keep the name they were ridden with, so renaming a bike starts a new name in Progress.
- Two S3+ at once: one for cadence, one for speed. The mode is read from the sensor's data, and corrected if you switch a sensor's mode or swap them. A combined speed/cadence sensor fills both roles.
- Sensors screen (replaces "Pair new sensors"): heart rate, cadence and speed sensors with battery, last connected and Forget; find and pair new sensors.
- Speed from the wheel sensor when present; GPS takes over if it goes quiet while you are moving. A SPD pill shows when a speed sensor is paired.
- Wheel size check: after a ride with a speed sensor and at least 3 km of good GPS, the summary compares the two and offers the corrected size if they differ by more than 2%.
- A speed sensor is never picked up automatically during a ride, only on the Sensors screen. On the first Start, only a sensor that measures cadence is paired automatically.

## Version 0.16: GPS light, clearer track

- GPS pill next to HR and CAD: green within 10 m, amber 10 to 25 m, red worse than 25 m or no fix for 5 s, grey off. It shows the accuracy, e.g. "GPS ±6 m" (Android's estimate: your true position is within that distance about two times in three).
- GPS warms up as soon as the ride screen is open, so you can wait for green before tapping Start. It stops when you leave the screen; the ride takes over at Start.
- Ride summary track: taller, with an N marker, a finish square next to the start ring, and a scale bar.
- The goal or version text at the top right is only shown when it fits beside the pills.

## Version 0.15: Open Bike Ride

- Renamed to **Open Bike Ride**. New package name `io.github.zeevdor.openbikeride`, ready for Google Play.
- It installs as a new app next to RideCadence. Rides are saved in Downloads/OpenBikeRide.
- Progress: "Import rides from files" copies ride CSVs (for example from Downloads/RideCadence) into the app, so they appear in Progress and open as summaries.
- New About screen: version, GPL-3.0 notice, links to the source code, license and privacy text.
- Releases: publishing a GitHub Release builds the APK, signs it with the permanent release key and attaches it. Release APKs install over each other without uninstalling. The key lives in a protected `release` environment: only the release job can use it, only for `v*` tags, after the owner approves.
- Import also picks up renamed ride files; it checks each file's first line before copying, streams the copy, and reports how many rides were added to Progress.
- Privacy screen: scrolls, has a Back button and keeps clear of the status bar.
- Links in About don't crash on a phone without a browser.
- Debug is now off by default (no Bluetooth log on screen, no debug file per ride).

## Version 0.14: moved to GitHub

- The project now lives in this repository as normal files; the earlier zip is kept in `old-versions/`.
- Every change is built automatically by GitHub Actions; each version tag gets a Release with the APK.
- This changelog replaces the version notes that were in the README. No app changes.

## Version 0.13.1

- Goals screen: the summary line under the title updates as you change values.
- Typing a value opens the keypad straight away.

## Version 0.13: easier goal setting

- Tap any goal value to type it in directly (times as minutes or h:mm, e.g. 1:30).
- Hold - or + to keep changing: repeats after a moment, then moves 5 steps at a time.
- Time at cadence has its own rate: set "at or above" anywhere from 40 to 130 rpm (5 rpm steps or typed). The ride screen and summary use that rate, e.g. "70+ 18/30 min".

## Version 0.12.1

- The summary keeps the last seconds of every ride (short tests show their charts too).
- Progress: the whole ride entry opens its summary.

## Version 0.12: visual ride summary

- After Stop the summary is pictures, not text: goals as green/amber chips; four tiles (km, moving time, average speed, climb);
  heart rate zone bar plus a heart rate line over the ride with your zone shaded; a speed line with your average dashed;
  cadence zone bar; elevation profile; your track; compared with the last ride; next long ride.
- The app keeps a light 10-second picture of each ride for this (averages over each 10 s).
- Progress: tap any ride (its date or numbers) to open the same summary, drawn from that ride's file.
  For older rides the goals show as "Goals met X of Y".

## Version 0.11.3

- Enlarged KM or MOVING cell: the goal bar sits above the "double-tap to go back" hint.

## Version 0.11.2

- Out and back by distance fills the goal bar in the KM cell too.

## Version 0.11.1

- Out and back by riding time: 5 min steps, up to 5 hours.
- Out and back by time fills the goal bar in the MOVING cell.
- Goal labels show the moment you tap Start.
- Clear all goals keeps normal button spacing.

## Version 0.11: goals

- Goals button (next to Start): all goals in one list, each with an on/off switch and a value with large - and + buttons:
  distance, moving time, out and back (turn around at a distance or a riding time), time in heart rate zone, time at cadence 80+, climbing.
- The goals you set stay for the next rides until you change them.
- Sets: "Save as set" stores the current goals under a name; "Load set" brings back any saved set, or the built-in "Plan: next long ride". Saved sets can be deleted from the same list.
- On the bike, each goal shows in its cell: "of 30 km" under KM, "of 1:30" under TIME (which then counts moving time and is labelled MOVING), "zone 32/45 min" under heart rate, "80+ 18/30 min" under cadence, "up 120/200" under climb. KM and TIME get a thin goal bar along the bottom.
- The bottom progress line follows the first goal that is on (order of the list).
- Vibrations: short at halfway, a longer pattern when a goal is reached, a long one plus "Turn around" at the out-and-back point. A banner shows the message for 10 seconds.
- Summary starts with each goal met or not; the Progress screen shows "Goals met 2 of 2" per ride.

## Version 0.10.2

- No crash if a GPS fix arrives exactly as a ride stops.
- Removing a route resets the KM label and the north-up view.

## Version 0.10.1: route review fixes

- Status text never overlaps the km number (smaller number with a route, text shrinks to fit).
- Off route: you can rejoin anywhere on the route, also after turning back far or a long shortcut.
- GPX waypoint names no longer replace the route's name.
- Joining near the end of a route doesn't count as "done" straight away (300 m must be ridden along it).
- North-up overview shows "KM (N↑)" in the label.
- Battery read retries reset after a sensor reconnects.

## Version 0.10: route reference

Load a planned route (GPX) and see, while riding, whether you're on it and how far off you are. The route is only a live reference: the CSV keeps recording your actual ride, with full GPS, as before.

- Load: off-ride, tap Route > Load a route, pick a .gpx file (Komoot, Ride with GPS, gpx.studio, Strava routes...). Route > Remove route to ride without one.
- The KM cell shows the map behind the numbers: planned route in dark grey, your actual track in light grey, you as a dot pointing your way. Direction of travel is up. Long-press the cell for a north-up view of the whole route.
- Bottom right of the cell: "12.4 km left", "to route 1.2 km NE" (not on it yet), "off 120 m NW", "paused · 3.4 km" or "done". The text shrinks if needed so it never overlaps the km number.
- Double-tap the cell: a large map, with heart rate, cadence, speed and the next climb (from the route's elevations) along the bottom.
- Off route (over 60 m for 10 s after being on it): amber banner and one vibration. After 5 minutes or 1 km off, it goes quiet. Rejoin anywhere and it picks up.
- Start before the route, join in the middle, leave early, continue after the end, ride it backwards, take a shortcut: all handled, no false warnings. Stops and weak GPS never change the state.
- The bottom progress line follows the route when you're on it.
- Summary: "Route X: 24.1 of 30.0 km ridden along it (80%)".

## Version 0.9.2: elevation

- CLIMB shows the elevation above sea level at the bottom centre, e.g. "42 m".
- How: GPS sets the level during the first ~20 good fixes (it shows "-- m" until then), the barometer carries every change smoothly, and GPS gently corrects weather drift during the ride.
- The CSV has a new last column, elevation_m.

## Version 0.9.1: review fixes

- On a short dropout the zone dot and slope wedge stay, dimmed, with the number.
- A new ride never shows the previous ride's held numbers.
- Double-tap (not single tap) enlarges a cell, so bumps and sweat wipes don't. A thin frame and "double-tap to go back" show while enlarged; the zone bar, wedge and arrow grow with it.
- Trend arrow moved to the top right corner, filled and larger, so it never clips.
- Distance fits its own cell instead of shrinking to the clock's size.
- Steep climbs no longer push the wedge out of the cell.
- Next long ride and weeks to goal now always agree; restart target capped at 65 km.
- Battery read retries up to 3 times if Bluetooth is busy.
- Progress: back button, aligned weekly table, ringed longest-ride dot, last 15 rides with "Show all".
- Install over the previous version (don't uninstall first), so older ride files stay readable for Progress.

## Version 0.9: summary, progress, plan, full ride screen

- Ride screen: six equal cells with shape icons and 1 dp grid lines. Heart rate and cadence have a zone bar with a dot for "now". Speed and cadence show a small arrow when the last 10 s are above or below the last minute. CLIMB has a slope wedge that tilts with the gradient.
- Tap any cell to show it alone, large. Tap again to go back. Long-press CLIMB to hide or show its number.
- Sensor pills at the top: green = sending data, amber = connecting, red = problem. The S3+ battery shows next to CAD. (The Fitbit Air doesn't offer its battery over Bluetooth; Google Health shows it.)
- A hairline at the bottom fills as you approach today's long ride target.
- After Stop: a ride summary (distance, times, speed, climb, heart rate zone, cadence range, battery, next long ride).
- Progress screen: next long ride, weeks to the 65 km goal, km per week chart, weekly cadence and heart rate zone, all rides. Older ride files are added automatically.
- App version shows at the top right when not riding, and in the debug file.

## Version 0.8

- A paired sensor that hits a Bluetooth discovery hiccup is reconnected, never abandoned.
- The end-of-ride message warns if the ride file could not be saved.

## Version 0.7: robustness

- A backward clock change (network time correction) can no longer crash the app on Stop.
- Health Connect problems never crash the app, the CSV is always kept.
- A sensor whose data request is refused is retried, also after reconnecting later in the ride.
- Reconnect attempts wait 2 s, so repeated instant Bluetooth failures can't spin.
- A full or failing storage stops the CSV but not the ride or the Health Connect write.
- No false "connected, no data" right after connecting.
- Debug off now means nothing is logged or saved.

## Version 0.6

- Fixed recording: the once-per-second step was scheduled on the wrong clock and ran only every ~22 minutes.
- The debug diary keeps the whole ride.

## Version 0.5: finding out why sensors don't send data

- "Connected" now means the sensor confirmed it will send data. Otherwise the status says "subscribing", "connected, no data" or "subscribe failed".
- Debug (on by default for now): a diary of the Bluetooth steps shows under the numbers. It is also saved as ride_..._debug.txt next to each ride in Downloads/RideCadence, and visible in Android Studio's Logcat (filter: RideCadence).
- The diary shows which mode the S3+ is in ("cadence mode" or "SPEED mode").

## Version 0.4: combined review

- Each ride starts from zero (distance, climb, sensors), even without closing the app.
- Slow cadence on steep climbs (under 20 rpm) now counts. Cadence drops to 0 after 4 s without a pedal turn.
- Sensor searching keeps working with the screen off.
- Only your paired sensors are used during a ride.
- Riding mode: only Stop is shown. Status text appears only if a sensor is missing.
- Short dropouts show the last value dimmed for 5 s instead of "--".
- Colours: cadence and heart rate turn blue below your target range and amber above it. Edit Zones.kt (cadence 80 to 95 by default, heart rate 115 to 130).
- Tap the CLIMB cell to hide or show the number. It is always recorded.
- Ride files contain GPS positions. They are only readable by you, apps with "All files access", or a computer over USB. Rides that start at home reveal home.

## Version 0.3: first review fixes

- Cadence/speed spike after long stops (sensor timer wraps every 64 s) fixed.
- Bluetooth scanning drops to low power after 20 s.
- Quick restart no longer stops the new ride; screen stays on only while riding.
- Grade history kept through stops; Bluetooth hiccups retried instead of ignored.
- Health Connect records split at pauses; two-tap Stop; equal-width digits; precise-location check.

## Version 0.2: Android 17, power, accuracy, size

Built for Android 17 (target API 37), runs on Android 14 and newer. Uses no outside libraries at all, only what Android provides, so the release app is very small.

Power:
- Pure black screen: the Pixel 7's OLED pixels are off where the screen is black.
- Screen held at 60 Hz instead of 90 Hz, numbers redrawn once per second.
- Known sensors are reconnected by the Bluetooth chip itself, no scanning. Links run in low power mode.
- Barometer readings are batched so the processor can sleep between them.
- No wake lock. The ride is written to storage in chunks, not kept in memory.
- The screen is still the biggest drain. Lowering brightness saves the most. The app keeps recording with the screen off.

Accuracy:
- Timing uses the phone's steady clock, so changing the time or time zone never affects distance or ride time.
- GPS speed comes from the GPS chip's own speed measurement, and readings the chip marks as unreliable are skipped.
- Cadence uses the sensor's own crank timestamps (1/1024 s).

## Version 0.1

- First version: Fitbit Air heart rate and Magene S3+ cadence over standard Bluetooth, GPS speed, barometer climb, CSV recording and cadence to Health Connect.
