# Manual test checklist: Approximate location only

At the default font size. Update once L1 to L4 are decided.

- [ ] Settings and the setup guide show one location button, **Use my location**; no GPS button or note
- [ ] Pressing it asks for approximate location only (no "Precise" switch in the Android dialog)
- [ ] With permission granted and location on, it sets the home location and says it is approximate, with the accuracy
- [ ] With location off, it says so and offers the location settings
- [ ] With permission denied, it says so and the locator can still be typed
- [ ] With no network (aeroplane mode, Wi-Fi off), outdoors: on Android 12+ a fix may still come from GNSS through the fused provider (that passes); when no fix is returned, the message points to typing the locator
- [ ] An earlier version's precise permission: after the update the button still works
- [ ] The locator and coordinates saved match the position found
- [ ] Galaxy A6 (Android 10), SM-T225 (Android 14, no GPS) and an emulator
- [ ] Light, dark and red night
- [ ] The merged manifest has no `ACCESS_FINE_LOCATION`
- [ ] After the upload, Play Console shows no location declaration to complete
