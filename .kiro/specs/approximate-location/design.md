# Design: Approximate location only

## Where things are today

- `AndroidManifest.xml` declares `ACCESS_COARSE_LOCATION` and `ACCESS_FINE_LOCATION`.
- `location/LocationFetcher.kt`: `missingPermissions(provider)` asks for `ACCESS_FINE_LOCATION` for `GPS_PROVIDER` and `ACCESS_COARSE_LOCATION` for the network provider; `request(provider, cancel, onResult)` gets one fix with `getCurrentLocation` (Android 11+) or `requestSingleUpdate` with a 30 s timeout (Android 10). `hasGps` reports whether the device has a GPS receiver.
- `ui/components/LocationEditor.kt` (used by `SetupScreen` and `SettingsScreen`) shows **Use GPS** (only where `hasGps`) and **Use network location**, and the note `settings_no_gps` on devices without GPS. Strings: `settings_use_gps`, `settings_use_network`, `settings_no_gps`, `location_provider_disabled`, `location_set_with_accuracy`.
- The privacy policy (wiki, Privacy-Policy) names the "Use GPS" and "Use network location" buttons. `docs/play-store-upload.md` lists both location permissions.

## The change (assuming L1: one button, L2: fused where it exists)

- **Manifest:** remove `ACCESS_FINE_LOCATION`. Check the merged manifest (`app/build/intermediates/merged_manifests/`) for a library adding it back; if one does, remove it with `tools:node="remove"`.
- **Provider:** a pure `LocationProviders.choose(sdkInt, available): String?` in `location/`: `FUSED_PROVIDER` on API 31+ when it is present, else `NETWORK_PROVIDER` when it is present, else null. With null the fetcher returns a new `Outcome.NoProvider` without asking for anything, and the editor shows the message of Requirement 2.3 (type the locator). Unit-tested, including the no-provider case.
- **Fetcher:** `missingPermissions()` asks for `ACCESS_COARSE_LOCATION` only; `request()` takes no provider and uses the chosen one. `hasGps` goes.
- **Editor:** one `OutlinedButton`, **Use my location** (new string `settings_use_my_location`); the GPS button, `settings_use_gps`, `settings_use_network` and `settings_no_gps` go. The result message becomes "Location set to … (approximate, about N m)". A message for no fix suggests typing the locator.
- **Docs:** wiki Help and Privacy-Policy, `docs/play-store-upload.md`, `docs/PRIVACY_POLICY_DRAFT.md` (untracked, left alone), README if it mentions GPS.
- **Play Console:** App content > Data safety: approximate location only. App content > Location Permissions: nothing to declare once no build on any track holds `ACCESS_FINE_LOCATION`.

## What does not change

Typing a locator or coordinates; the stored home location; predictions; alerts; the compass and Aim (sensors, not location).

## Risks

- **Older builds on tracks.** Play may still count `ACCESS_FINE_LOCATION` while an older bundle is active on a track (internal, closed, production). Once the new build is on every track, check that Play Console no longer asks for the declaration.
- **Offline on Android 10 and 11.** Only the network provider is available with approximate permission there (L3).
- **Accuracy text.** Android may report an accuracy of a few metres even for an approximate fix on some devices; the message says "approximate" either way.
