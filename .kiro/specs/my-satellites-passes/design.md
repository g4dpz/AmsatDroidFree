# Design: Passes for all my satellites

To be settled once David has answered M1 to M7; what follows assumes the 15 November answers where an open point is not yet decided, and says so.

## Where things are today

- `AppViewModel` holds one satellite: `AppUiState.selectedCatnum`, `passes` (each `PassSummary` already has `catnum` and `satName`), `selectedPassId`, and a private `rawPasses: List<SatPassTime>` (which does not carry `catnum`/`satName` per pass) saved by `PassStore` as `StoredPasses(catnum, satName, computedAtMillis, hoursAhead, passes)`, schema 1.
- `calculate()` runs `PassCalculator.calculate` (or `nextPassReaching` with a minimum elevation) for the selected satellite, on `workDispatcher`, with a generation counter so a newer call wins, and counts user calculations in `calculationsDone`. Note that `PassCalculator.calculate` keeps the library's extra trailing pass starting at or after `start + hours`, whereas `OverviewCalculator.calculateOne` clips passes to `startTime < start + hours`.
- `AppViewModel`'s `overviewMinElevation` observer checks `current.selectedCatnum != null` before recalculating Next pass only; `PassesControls` checks `state.selectedCatnum != null` to enable Calculate pass and shows a standalone `Sky view` button on single-pane phones; `HomeScreen` enables `Map view` on `state.selectedSatellite != null`.
- `showPass(pass)` (from the overview) selects the pass's satellite with `selectSatellite`, then recalculates it with `keepSelected = pass`.
- `AppUiState.selectedPass` is derived from `selectedPassId`. The sky view, Aim and Doppler (`SkyContent`) already take their satellite from the selected pass, falling back to `selectedCatnum`; the map (`MapScreen`, `MapContent`) and its title use `selectedCatnum` only, and both `SkyContent` and `MapContent` key their remembered `home` station on `state.selectedCatnum`.
- `OverviewCalculator` calculates many satellites in parallel (`Dispatchers.Default.limitedParallelism`, one predictor and ground station each) and returns `OverviewItem.Result(catnum, name, now, losNow, passes)`.
- `settings.mySatellites` holds the chosen list. `SatelliteChoice.offered` is the picker's rule (it adds the selected satellite even when not chosen, so it is not used here); `SatelliteChoice.forSearch(all, chosen)` gives exactly the chosen satellites in the current elements and how many are missing, as the Contact planner uses it. `PassesControls` draws the Satellite picker.
- `PassCard` (`ui/PassesScreen.kt`) draws a card with the timing pill and bell, coloured by `PassCardColors`; it shows no satellite name.
- `PassHeader.Restored(satName, computedAt)` formats a single satellite name.
- The widget (`widget/WidgetUpdater.kt`) calculates the next pass of `settings.selectedCatnum`.

## The change

- **Setting:** `SettingsRepository.passesMode` (`ONE` or `MINE`, default `ONE`), key `passesMode` (Requirement 1.1).
- **State:** `AppUiState.mode`. In `MINE` mode `passes` holds passes of several satellites; `selectedPassId` already names the satellite (`catnum@epochSecond`). `rawPasses` becomes a per-pass list (`StoredPass(catnum, satName, pass)`) so `PassStore` can persist mixed-satellite results cleanly.
- **Calculation:** `MergedPassCalculator` in `domain`, using `OverviewCalculator`'s parallel pattern over `SatelliteChoice.forSearch(tles, chosen)`. The left-out line of Requirement 2.5 counts `forSearch`'s missing satellites plus those rejected by the calculation (bad elements, never rises), **not** satellites that merely returned `NoPassReaches` for a minimum elevation. For a timed range (6, 12 or 24 hours) it returns every pass that starts before `start + hours` (plus one already in progress at `start`), matching `OverviewCalculator`, merged and sorted by AOS; for Next pass only it follows M2 (the 15 November answer: the next pass of each satellite, each through `nextPassReaching` when a minimum is set). It reports how many were left out and which have stale elements. Unit-tested against single-satellite `PassCalculator` results filtered to the same `start < windowEnd` cutoff.
- **Triggering & `showPass`:** In `MINE` mode, `Calculate pass` and the `overviewMinElevation` Next-pass-only recalculation check that `SatelliteChoice.forSearch(tles, chosen).tles` is non-empty (not `selectedCatnum != null`). `showPass(pass)` stays in the active mode: in `ONE` mode as today; in `MINE` mode it keeps `mode == MINE` and runs the merged calculation from now with `keepSelected = pass`, so screen state and `passes.json` stay consistent (Requirement 3.5).
- **Selecting a pass, Sky view & Map view:** No new state. Every screen derives the active satellite with one rule: `selectedPass?.catnum ?: selectedCatnum` in `ONE` mode, and `selectedPass?.catnum` (or tapped Always-up satellite's `catnum` if M4 includes them) in `MINE` mode. `MapContent`, `MapScreen`'s title, and the `home` remember keys are updated to the same rule. On single-pane phones in `MINE` mode, the standalone `Sky view` button beside `Calculate pass` is hidden, and `Map view` in the menu is enabled only when a pass (or Always-up satellite) is selected (Requirement 3.1). Whether a tap also sets `selectedCatnum` is M6.
- **Card:** `PassCard` takes an optional satellite name, shown as M3 decides (the 15 November answer: at the start of the header). Only shown in `MINE` mode unless M3 says otherwise.
- **Controls:** in `MINE` mode `PassesControls` replaces the Satellite picker with the chosen-list line and Change (Requirement 1.2); the range and minimum elevation pickers stay.
- **Store:** `PassStore` schema 2: `mode`, and per pass `catnum` and `satName`; schema 1 files are read as `ONE` mode for their one satellite (Requirement 4.2). `initialLoad()` ignores a stored file whose `mode` does not match `settings.passesMode` (Requirement 4.3). `PassHeader.Restored` gains a merged-mode variant (or nullable `satName`) so restored merged lists do not name a single satellite; if M4 includes Always up satellites, their fixed positions are recomputed from current elements on restore.
- **Widget:** if M5 is the earliest pass across the list, `WidgetUpdater` uses `MergedPassCalculator` with Next pass only in `MINE` mode, and `AppViewModel` invokes `onDataChanged()` when `passesMode` or `mySatellites` changes.

## What does not change

One satellite mode, the chooser, All satellites, the Contact planner, alerts (`PassAlert` already stores its satellite), the pass-card colours.

## Risks

- **Two sources of "the satellite".** `selectedCatnum` (the picker) and the selected pass's satellite can differ in `MINE` mode. Every screen that shows "the satellite" must use the one rule above; this is the part to review most carefully.
- **Long lists.** Twenty LEO satellites over 24 hours is well over a hundred passes; the minimum elevation picker is the main defence.
- **Time.** 99 satellites take up to 2 s on the tablet; progress is shown and the calculation can be replaced.
