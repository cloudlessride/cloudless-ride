---
title: Cloudless Ride files and storage
---

# Files and storage

Every file Cloudless Ride reads or writes, by place. Correct for version 0.31.

## 1. Your shared folder: `Download/CloudlessRide/`

Full path: `/storage/emulated/0/Download/CloudlessRide/`. This is the default ride folder; it can't be changed in the app.

| File | What it is |
|---|---|
| `ride_YYYYMMDD_HHMM.csv` | A ride the app recorded, one row per second (time, HR, cadence, speed, distance, altitude, grade, GPS, bike) |
| `ride_YYYYMMDD_HHMM_tcx.csv` | A ride the app wrote from an imported TCX |
| `ride_YYYYMMDD_HHMM_debug.txt` | Only when Debug is on in About: the sensor log, which includes sensor addresses |

Files in Downloads can be seen in the Files app, from a computer over USB, and by other apps you have allowed to access all files.

## 2. Your shared folder: `Download/`

Written only when you tap an export.

| File | Made by |
|---|---|
| `cloudless-ride-backup-DATE.zip` | Backup: rides, settings and goals results, plus sensors only if you tick them |
| `cloudless-ride-rides-DATE.csv` | Export rides table |
| `cloudless-ride-insights-log-DATE.csv` | About, Export feedback log |

## 3. The app's private storage: `/data/data/io.github.cloudlessride/`

Only the app can read this, and uninstalling deletes it.

| Path | What it is |
|---|---|
| `databases/rides.db` | Ride index: summaries and insight numbers worked out from the ride files, which can be rebuilt from them |
| `files/insights_log.csv` | Your insight feedback |
| `files/route.gpx` | A copy of the route you loaded |
| `files/history.csv.old` | The old ride list, kept once after the 0.30 move |
| `shared_prefs/` | Settings, one file per group: `app`, `rider` (zones, birth year, resting HR switch), `bikes`, `sensors`, `display`, `goals`, `plan`, `feel` (How did it feel) |

## 4. Outside any file

- **Health Connect:** the app writes cadence there, and reads resting heart rate only if you turn it on.
- **Google's automatic backup is off** (`allowBackup="false"`), so nothing from private storage goes to Google's cloud.

## Files the app reads but never changes

Picked TCX and CSV files, backup ZIPs during import, and the picked GPX route. You choose each file in Android's file picker, and the app gets permission to read only that file, only for that moment. It reads the file once and writes its own copy or ride file; the original stays exactly as it was.

See also the [privacy policy](privacy.md).
