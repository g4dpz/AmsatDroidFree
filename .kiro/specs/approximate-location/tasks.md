# Implementation Plan: Approximate location only

No task starts before David has answered L1 to L4. Starts after 2.5.0 is in Production; must be in Production before 27 January 2027. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` after each task and `:app:assembleRelease` before release.

- [ ] 1. Code
  - [ ] 1.1 Remove `ACCESS_FINE_LOCATION`; check the merged manifest
    - _Requirements: 1.1_
  - [ ] 1.2 `LocationProviders.choose` with tests; `LocationFetcher` asks for approximate location only and uses the chosen provider
    - _Requirements: 1.2, 1.3, 2.1, 4.1, 4.3_
  - [ ] 1.3 Location editor: one button (L1), new messages, strings removed
    - _Requirements: 2.2 to 2.4, 3.1_
- [ ] 2. Policy and Play Console
  - [ ] 2.1 Privacy policy (wiki) and Play data safety answers: approximate location only; published before the upload
    - _Requirements: 3.2, 3.3, 3.5_
  - [ ] 2.2 `docs/play-store-upload.md` permissions list
    - _Requirements: 3.4_
- [ ] 3. Quality and release
  - [ ] 3.1 Devices: Galaxy A6, SM-T225, emulator; location on and off; granted and denied; an update over 2.5.0 that had precise permission
    - _Requirements: 4.2, 4.3_
  - [ ] 3.2 Manual checklist
  - [ ] 3.3 Wiki Help, CHANGELOG, version bump; after the upload, check Play Console no longer asks for a location declaration
  - [ ] 3.4 Close issue #40 if L1 removes the GPS button
