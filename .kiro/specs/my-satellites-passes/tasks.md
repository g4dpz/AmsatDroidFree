# Implementation Plan: Passes for all my satellites

No task starts before David has answered M1 to M7 and this spec is updated. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` after each task, and `:app:assembleRelease` before release (R8 is on). One PR per task group; merge on green CI, Copilot's review dealt with, and David's "merge N".

- [ ] 1. Calculation
  - [ ] 1.1 `MergedPassCalculator` (parallel, merged by AOS, Next pass only per M2, minimum elevation, left-out count, stale list), with tests against `PassCalculator`
    - _Requirements: 2.1, 2.3 to 2.7, 6.1, 6.2_
- [ ] 2. State and storage
  - [ ] 2.1 `passesMode` setting, `AppUiState.mode`, calculation in both modes, on a change of mode, and on a change of the chosen list in `MINE` mode only (in `ONE` mode editing the chooser leaves the single-satellite results alone, as in 2.4.0): the calculation in progress cancelled (its generation no longer current, so it cannot fill the list or save), the results cleared and the saved file deleted
    - _Requirements: 1.1, 2.8, 2.9, 4.3_
  - [ ] 2.2 `PassStore` schema 2, reading schema 1
    - _Requirements: 4_
  - [ ] 2.3 The selected pass's satellite for the sky view, Aim, map and Doppler (M6)
    - _Requirements: 3_
- [ ] 3. Screens
  - [ ] 3.1 The mode control (M1) and the chosen-list line with Change; the empty-list message
    - _Requirements: 1_
  - [ ] 3.2 Satellite name on the card (M3); Always up (M4); the left-out and stale lines
    - _Requirements: 2.2, 2.5 to 2.7_
- [ ] 4. Widget (if M5 says so)
  - _Requirements: 5_
- [ ] 5. Quality and release
  - [ ] 5.1 Layouts on the A6 and the tablet, portrait and landscape, light, dark and red night; TalkBack
    - _Requirements: 6.3, 6.4_
  - [ ] 5.2 Manual checklist
  - [ ] 5.3 Wiki Help, README, CHANGELOG, version bump
