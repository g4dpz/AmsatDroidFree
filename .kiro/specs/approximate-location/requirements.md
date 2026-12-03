# Requirements: Approximate location only

## Introduction

Google Play's Minimum Scope Location policy (email to David, 3 December 2026) takes effect on 27 January 2027. From then, Play enforces against apps that hold `ACCESS_FINE_LOCATION` without an approved declaration in Play Console. An exception is granted only when the app's core function needs precise location.

AmsatDroid asks for location only when the user presses **Use GPS** or **Use network location** in the location editor (first-run setup and Settings), to fill in the home location once. Nothing runs in the background. **Use GPS** needs `ACCESS_FINE_LOCATION`; **Use network location** needs only `ACCESS_COARSE_LOCATION`.

Precise location is not needed. Android's approximate location is good to about 2 to 3 km; a 6-character locator (IO82xk) is already about 5 by 2.5 km; and a home position 2 km out moves AOS and LOS by about a second. A declaration would be unlikely to pass, so the app drops precise location instead.

## Decisions made

- D1. **Drop `ACCESS_FINE_LOCATION`** (David, 3 Dec 2026, accepting the recommendation: "write a spec and we can release it after 2.5.0 goes into production"). The app keeps `ACCESS_COARSE_LOCATION` only and submits no declaration.
- D2. **Release after 2.5.0 is in Production**, and before 27 January 2027.
- D3. **Typing a locator or coordinates stays** the first way to set the location, and the one that works everywhere, offline included.

## Open points (David to decide)

- L1. **Buttons.** One button, **Use my location**, in place of **Use GPS** and **Use network location**. Alternative: keep two buttons, both approximate, and say which source each uses.
- L2. **Where the position comes from.** On Android 12 and later the fused provider gives an approximate position from whatever the phone has (GNSS, Wi-Fi, mobile network), so it can work outdoors with no signal; on Android 10 and 11 only the network provider is available with approximate permission, which needs Wi-Fi or a mobile network. Recommendation: the fused provider where it exists, else the network provider.
- L3. **Offline and portable use.** With no network on Android 10 or 11, the button may find nothing; the message then points to typing the locator. Is that acceptable for portable (/P) operation?
- L4. **Issue #40** ("Use GPS" should say "Use GNSS"). If L1 removes the GPS button, the issue is closed by this change.

## Requirement 1: Permission

1. The manifest SHALL declare `ACCESS_COARSE_LOCATION` and SHALL NOT declare `ACCESS_FINE_LOCATION`, in every build (the merged manifest, including libraries, is checked).
2. The app SHALL ask for approximate location only, and only when the user presses the location button (L1).
3. A user who had granted precise location to an earlier version SHALL see the button work as before; the position used is whatever Android returns for the approximate permission.

## Requirement 2: Finding the position

1. The button SHALL request one position, from the provider chosen in L2, and stop: nothing SHALL keep running after the answer, a cancel or the timeout, as today.
2. The message after a fix SHALL say the location is approximate and give the accuracy Android reports ("about 2 km").
3. WHEN no position can be found, or the location service is off, THEN the message SHALL say so and point to typing the locator, and offer the location settings as today.
4. The home location SHALL be saved exactly as a typed one is: latitude, longitude and the 6-character locator.

## Requirement 3: Text, policy and Play Console

1. Help (wiki), the setup guide text and Settings SHALL describe one approximate location button (L1), and no longer mention GPS.
2. The privacy policy (wiki) SHALL say that, when the button is pressed, the app asks the device for its approximate location, once, and never asks for precise location. A home location the user types (or one saved by an earlier version) is used as entered, however precise.
3. The Play data safety answers SHALL list approximate location only, with the same purpose (app functionality, not shared, not collected off the device).
4. `docs/play-store-upload.md` SHALL list the permissions as they are after this change.
5. The privacy policy and data safety changes SHALL be published before the build reaches a Play track.

## Requirement 4: Quality

1. Unit tests SHALL cover the permission the fetcher asks for, and the provider chosen on Android 10, 11 and 12 or later (L2).
2. The location button SHALL be checked on the Galaxy A6 (Android 10), the SM-T225 tablet (Android 14, no GPS) and an emulator, with location on and off and with the permission granted and denied. A precise permission granted by an earlier version SHALL be checked separately, by updating over 2.5.0.
3. WHEN the device has no usable location provider THEN the button SHALL ask for nothing and the message of 2.3 SHALL be shown.
4. Layouts SHALL be checked at the default font size, in light, dark and red night.
