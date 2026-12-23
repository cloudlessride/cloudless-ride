---
title: Cloudless Ride privacy policy
---

# Cloudless Ride privacy policy

Last updated: 23 December 2026, for version 0.30.

Cloudless Ride is an open-source bike computer for Android. It has no internet access, no accounts, no ads and no analytics. It sends nothing anywhere.

## What it reads

During a ride, the app reads your heart rate and speed/cadence sensors over Bluetooth, and the phone's GPS and barometer.

Only if you turn it on in Rider settings, it reads your resting heart rate from Health Connect (the last 30 days, written by Fit, Google Health or another app) to keep your heart rate zone current and to note a high reading before a ride. It keeps nothing of it: it reads when needed, on the phone only.

## What it saves, and where

- **Rides:** each ride is saved as a CSV file in Downloads/CloudlessRide on your phone. Ride files include your GPS positions. Files in Downloads can be seen in the Files app, from a computer over USB, and by other apps you have allowed to access all files.
- **Health Connect:** the app writes cadence readings to Health Connect on your phone.
- **Year of birth:** if you add it in Rider settings, for the zone suggestion, it stays on your phone and in your backups.
- **How a ride felt:** if you note it after a ride, it is saved on your phone, in your backups and in exported tables.
- **Insight feedback:** your answers to the heart rate insight go in a log on your phone that is never sent anywhere, and leaves the phone only if you export it from About.

## When data leaves the phone

Only when you choose: "Share this ride" on a ride in Progress, "Export" in Progress, or a backup or log export. Where it goes then is up to you.

## Deleting your data

Delete ride files from Downloads/CloudlessRide with the Files app. Uninstalling the app removes its settings, goals and logs. Cadence written to Health Connect can be deleted in Health Connect's settings.

## Source code and contact

The source code is public under GPL-3.0: [github.com/cloudlessride/cloudless-ride](https://github.com/cloudlessride/cloudless-ride). Questions or problems: [open an issue](https://github.com/cloudlessride/cloudless-ride/issues).
