# AmsatDroid

[![CI](https://github.com/g4dpz/AmsatDroidFree/actions/workflows/ci.yml/badge.svg)](https://github.com/g4dpz/AmsatDroidFree/actions/workflows/ci.yml)
[![License: GPL v3+](https://img.shields.io/badge/license-GPL--3.0--or--later-blue)](LICENSE)
![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
[![Latest release](https://img.shields.io/github/v/release/g4dpz/AmsatDroidFree?include_prereleases)](https://github.com/g4dpz/AmsatDroidFree/releases)

Amateur radio satellite pass calculator and companion for Android.

AmsatDroid (package `uk.me.g4dpz.amsatdroid`) predicts amateur satellite
passes for your location, shows a live sky view and ground track, and helps you
work a pass: Doppler-corrected frequencies, pass alerts, a compass-oriented sky
chart, an aiming aid, an all-satellite overview, and a home-screen widget.

## Get the app

**[Get AmsatDroid on Google Play](https://play.google.com/store/apps/details?id=uk.me.g4dpz.amsatdroid)**,
free, for Android 10 or later.

To try new versions before they reach everyone, join the
[AmsatDroid group](https://groups.google.com/g/amsatdroid) with the Google
account you use in the Play Store, then open the
[test link](https://play.google.com/apps/testing/uk.me.g4dpz.amsatdroid) in
Chrome, signed in with the same account, and tap **Become a tester**. If it
says **Item not found**, a different Google account is signed in to the browser
or the Play Store.

The [wiki](https://github.com/g4dpz/AmsatDroidFree/wiki) has the user guide,
a guided [test script](https://github.com/g4dpz/AmsatDroidFree/wiki/Test-Script)
for testers, and the privacy policy. You can also [build it from source](#building).

## About

The app has been rebuilt as a modern Kotlin / Jetpack Compose application. The
orbit-prediction core is the long-standing `uk.me.g4dpz.satellite` SGP4/SDP4
library, kept under a golden regression test so predictions do not drift.

<p align="center">
  <img src="docs/screenshots/main-screen.png" alt="AmsatDroid main screen on a Galaxy Tab A7 Lite: the pass list and satellite chooser beside the sky chart, satellite position, and Doppler-corrected transponder frequencies for AO-73." width="360">
</p>

*Main screen on a Galaxy Tab A7 Lite (two-pane layout): pass prediction and the
satellite chooser beside the sky chart, live satellite position, and the
Doppler-corrected transponder frequencies drawn from the OscarWatch database.*

<p align="center">
  <img src="docs/screenshots/night-landscape.png" alt="AmsatDroid in red night mode, landscape dashboard: the pass list beside a red-and-black ground-track map with the three-orbit track, home marker and satellite footprint." width="640">
</p>

*Red night mode in the landscape dashboard: every screen, dialog and chart uses
only red and black shades to preserve night vision, with the ground-track map
and footprint rendered in red.*

<p align="center">
  <img src="docs/screenshots/day-screen.png" alt="AmsatDroid in the day (light) theme, landscape: the pass list beside the full-colour world map with the ground track, home marker and satellite footprint." width="640">
</p>

*The same landscape dashboard in the day (light) theme: the full-colour world
map with the satellite ground track, home marker and coverage footprint.*

<p align="center">
  <img src="docs/screenshots/overview.png" alt="AmsatDroid All satellites overview: the satellites up now with live azimuth, elevation and LOS countdowns, and the upcoming passes, with window and minimum-elevation filters." width="360">
</p>

*The All satellites overview: everything above the horizon now (with live
azimuth, elevation and time-to-LOS) and the upcoming passes, calculated in
parallel across your chosen satellites, with window and minimum-elevation
filters.*

<p align="center">
  <img src="docs/screenshots/settings.png" alt="AmsatDroid settings: locator-first home location with the Use my location button, automatic keps update interval, the two orbital element sources, aggregation strategy and the Orbital data diagnostics button, then the number of chosen satellites with a Choose satellites button." width="360">
</p>

*Settings: locator-first home location with the Use my location button,
the automatic update interval, the two orbital element sources, the
aggregation strategy, the Orbital data diagnostics button, and the Choose
satellites button. The coordinates shown are the
centre of the IO82xl locator square.*

<p align="center">
  <img src="docs/screenshots/aim-compass.png" alt="AmsatDroid sky screen with the compass-rotated chart and Aim mode: plain instructions like 'Turn right 139 degrees, raise 5 degrees', the pointing and satellite bearings, compass accuracy and a magnet warning. Coordinates redacted." width="360">
</p>

*Compass and Aim mode on the sky screen: the chart rotates to the device
heading, and Aim gives plain instructions ("turn right, raise") from the live
pointing and satellite bearings, with the compass accuracy and a magnet
warning. (The exact coordinates are redacted.)*

## Features

- **Setup guide** on first start: set your home location, then choose a first
  satellite. It can be skipped, and reopened from the menu at any time. Type
  your locator or coordinates, or press **Use my location**: the app asks only
  for your approximate location, never precise.
- **Choose satellites**: pick the satellites you use; the satellite picker, the
  overview and the contact planner's "My satellites" search then use only
  those. Until a list is chosen the list is just the ISS. The picker always
  keeps the satellite currently selected.
- **Pass prediction** for your location, with a selectable time window, start
  time and minimum elevation. Each card turns orange with a countdown from your
  alert lead time before AOS, and green with a countdown to LOS while the
  satellite is up; a pass leaves the list when it ends.
- **My satellites**: the passes of all your chosen satellites in one list, in
  time order, each card naming its satellite, with geostationary satellites
  that are above your horizon, such as QO-100 from Europe, shown as Always up. One satellite at a time stays the default.
- **Sky view** of the selected pass, with the live satellite position.
- **Ground-track map** with footprint, updated each second, optionally centred on your home longitude.
- **Doppler-corrected frequencies** from the OscarWatch transponder database
  (see [Satellite frequencies](#satellite-frequencies--the-oscarwatch-transponder-database)): pick a transponder
  mode and see the downlink to tune and the uplink to transmit, corrected in
  real time, including inverting (REV) transponders and FM CTCSS tones.
- **Pass alerts** with a system countdown notification, optional spoken
  announcements, and (on Android 16+) Live Update promotion where available.
- **Compass-oriented sky chart** and an **aiming aid** that tells you which way
  to turn and tilt the device, using the rotation-vector / geomagnetic sensors
  (works without a gyroscope).
- **All-satellite overview**: what is up now and what is coming across your
  chosen satellites.
- **Contact planner**: find when a satellite is above the horizon at both your
  station and another one (saved by name and locator, up to 10), with the best
  moment, the total path and the look angles at both ends through each window.
  It is informational and has no alerts or Doppler figures.
- **Orbital elements from two sources**, OscarWatch and AMSAT, combined so each
  satellite uses the newest elements, updated every 6, 12 or 24 hours or by
  hand. Elements are flagged as old after 7 days and not used after 30 days
  (90 for higher orbits). An **Orbital data diagnostics** screen compares the
  sources and can share a report.
- **Home-screen widget** showing the next pass for the selected satellite, or
  across your satellites in My satellites mode.
- **Adaptive layouts** (phone, two-pane tablet, landscape dashboard), a
  **red night mode**, per-app **language** support, and **keep-screen-on**
  while tracking.

## Requirements

| | |
|---|---|
| Minimum Android | 10 (API 29) |
| Target / compile SDK | Android 16 (API 36) |
| Language | Kotlin, Jetpack Compose (Material 3) |
| Build | Gradle (wrapper 8.13), AGP 8.13, JDK 17 |

Primary development/test device: **Samsung Galaxy Tab A7 Lite, SM-T225**
(1340 × 800, no gyroscope). The app also runs on any Android 10+ phone or tablet (checked on a Galaxy A6 running Android 10).

## Building

Requires JDK 17 and the Android SDK (set `sdk.dir` in `local.properties`, or
`ANDROID_HOME`).

```bash
# Build the debug APK
./gradlew :app:assembleDebug

# Run the JVM unit tests (includes the golden orbit regression test)
./gradlew :app:testDebugUnitTest

# Android lint
./gradlew :app:lintDebug

# Install on a connected device/emulator
./gradlew :app:installDebug
```

The same gate — assemble, unit tests and lint — runs in CI on every push and
pull request (`.github/workflows/ci.yml`).

## Satellite frequencies — the OscarWatch transponder database

> **AmsatDroid uses the OscarWatch transponder database maintained by
> Peter Goodhall (MM9SQL).** The app would not have live, maintained transponder
> frequencies without it — our thanks to Peter and the OscarWatch project.

Transponder characteristics — downlink and uplink frequencies, modulation modes
(USB/LSB/CW/FM…), Doppler direction (normal or REV for inverting transponders)
and FM uplink CTCSS tones — all come from the OscarWatch transponder database
(`satellite_database.json`), rather than from anything the user types in.

How the app uses it:

- **Bundled fallback.** A copy ships inside the app so frequencies are available
  offline and on first run.
- **Live sync from Peter's API.** The app fetches the published database from
  **<https://tle.oscarwatch.org/satellite_database.json>** on the same
  background schedule as the orbital elements, with the same safeguards
  (https only, no redirects, a response size cap, timeouts, a User-Agent that
  names the app, and a shared minimum interval between fetches). A valid sync
  replaces the local copy wholesale; any failure keeps the copy already in use.
- **Read-only.** Matched to satellites by NORAD id. There is no in-app frequency
  editor — the database is the single source of truth, kept current from Peter's
  server. This mirrors OscarWatch's own `user → bundled → remote` model.

The same database powers Peter's cross-platform
[OscarWatch-Tracker](https://github.com/magicbug/OscarWatch-Tracker) desktop app,
so the two stay in step.

Orbital elements (keps) are a separate data source: OscarWatch
(<https://tle.oscarwatch.org/>) and AMSAT's JSON GP bulletin, combined on the
device.

## Project layout

```
app/src/main/java/uk/me/g4dpz/HamSatDroid/   app code (UI, data, domain, aim, alerts, keps, location, night, utils, widget)
app/src/main/java/uk/me/g4dpz/satellite/      SGP4/SDP4 orbit-prediction library
app/src/test/                                 JVM unit tests and recorded test data
app/src/main/res/raw/                         bundled keps and transponder database
.kiro/specs/                                  feature requirements, design and task plans
docs/requirements/                            orbital element aggregation specification
```

## Credits

- Orbit prediction: the `uk.me.g4dpz.satellite` SGP4/SDP4 library.
- Transponder frequencies: the **OscarWatch** database by Peter Goodhall
  (MM9SQL) — <https://github.com/magicbug/OscarWatch-Tracker>,
  synced from <https://tle.oscarwatch.org/>.
- Orbital elements: [OscarWatch](https://tle.oscarwatch.org/) and
  [AMSAT](https://www.amsat.org/); earlier versions also used
  [Celestrak](https://celestrak.org/).

## Disclaimer

This software is provided "as is" with no explicit or implied warranties in
respect of any properties, including, but not limited to, correctness and
fitness for purpose.

## Licence

AmsatDroid is licensed under the **GNU General Public License v3.0 or
later** (`GPL-3.0-or-later`). See [LICENSE](LICENSE) for the full text; source
files carry an `SPDX-License-Identifier: GPL-3.0-or-later` header.

The orbit-prediction core (`uk.me.g4dpz.satellite`, the **predict4java** library,
Copyright © 2004–2010 David A. B. Johnson, G4DPZ) is **GPL-2.0-or-later**; the
"or later" clause is what allows the combined work to be distributed under
GPL-3.0. Those files keep their original predict4java licence header.

The bundled OscarWatch transponder database is a separate work under its own
MIT licence (see [Satellite frequencies](#satellite-frequencies--the-oscarwatch-transponder-database) and
[Credits](#credits)); its copyright notice is retained.
