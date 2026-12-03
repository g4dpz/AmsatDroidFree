# Implementation Plan: Passes for all my satellites

No task starts before David has answered M1 to M7 and this spec is updated. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` after each task, and `:app:assembleRelease` before release (R8 is on). One PR per task group; merge on green CI, Copilot's review dealt with, and David's "merge N".

- [ ] 1. Calculation
  - [ ] 1.1 `MergedPassCalculator` (parallel, timed range clipped to `start < windowEnd` matching `OverviewCalculator`, merged by AOS, Next pass only per M2, minimum elevation, left-out count excluding `NoPassReaches`, stale list), with tests against `PassCalculator` (same window cutoff)
    - _Requirements: 2.1, 2.3 to 2.7, 6.1, 6.2_
- [ ] 2. State and storage
  - [ ] 2.1 `passesMode` setting, `AppUiState.mode`, calculation in both modes (gating Calculate pass and Next-pass-only `minElevation` recalculation on the chosen list in `MINE` mode), `showPass(pass)` staying in `MINE` mode when active, and on a change of mode or (in `MINE` mode only) a change of the chosen list: cancelling any calculation in progress (its generation no longer current, so it cannot fill the list or save), clearing results and deleting the saved file
    - _Requirements: 1.1, 1.3, 2.8, 2.9, 3.5, 4.3_
  - [ ] 2.2 `PassStore` schema 2 (per-pass `StoredPass(catnum, satName, pass)`, reading schema 1 as `ONE` mode, ignoring mode-mismatched files on start-up), merged `PassHeader.Restored`, and recomputing Always up positions on restore if M4 includes them
    - _Requirements: 4_
  - [ ] 2.3 The selected pass's satellite for the sky view, Aim, map (including title and `home` remember keys) and Doppler (M6); hiding the standalone Sky view button and gating Map view when nothing is selected in `MINE` mode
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
