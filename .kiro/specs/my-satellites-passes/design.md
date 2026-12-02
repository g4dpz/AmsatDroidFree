# Design: Passes for all my satellites

To be settled once David has answered M1 to M7; what follows assumes the 15 November answers where an open point is not yet decided, and says so.

## Where things are today

- `AppViewModel` holds one satellite: `AppUiState.selectedCatnum`, `passes` (each `PassSummary` already has `catnum` and `satName`), `selectedPassId`, and a private `rawPasses` saved by `PassStore` as `StoredPasses(catnum, satName, computedAtMillis, hoursAhead, passes)`, schema 1.
- `calculate()` runs `PassCalculator.calculate` (or `nextPassReaching` with a minimum elevation) for the selected satellite, on `workDispatcher`, with a generation counter so a newer call wins, and counts finished calculations in `calculationsDone`.
- `showPass(pass)` (from the overview) selects the pass's satellite with `selectSatellite`, then recalculates it.
- `AppUiState.selectedPass` is derived from `selectedPassId`. The sky view, Aim and Doppler (`SkyContent`) already take their satellite from the selected pass, falling back to `selectedCatnum`; the map (`MapScreen`) and its title use `selectedCatnum` only.
- `OverviewCalculator` calculates many satellites in parallel (`Dispatchers.Default.limitedParallelism`, one predictor and ground station each) and returns `OverviewItem.Result(catnum, name, now, losNow, passes)`.
- `settings.mySatellites` holds the chosen list. `SatelliteChoice.offered` is the picker's rule (it adds the selected satellite even when not chosen, so it is not used here); `SatelliteChoice.forSearch(all, chosen)` gives exactly the chosen satellites in the current elements and how many are missing, as the Contact planner uses it. `PassesControls` draws the Satellite picker.
- `PassCard` (`ui/PassesScreen.kt`) draws a card with the timing pill and bell, coloured by `PassCardColors`; it shows no satellite name.
- The widget (`widget/WidgetUpdater.kt`) calculates the next pass of `settings.selectedCatnum`.

## The change

- **Setting:** `SettingsRepository.passesMode` (`ONE` or `MINE`, default `ONE`), key `passesMode` (Requirement 1.1).
- **State:** `AppUiState.mode`. In `MINE` mode `passes` holds passes of several satellites; `selectedPassId` already names the satellite (`catnum@epochSecond`).
- **Calculation:** `MergedPassCalculator` in `domain`, using `OverviewCalculator`'s parallel pattern over `SatelliteChoice.forSearch(tles, chosen)` (the left-out line of Requirement 2.5 counts its missing satellites plus those the calculation rejects: bad elements, never rises). For a range it returns every pass that starts in the window (and one in progress), merged and sorted by AOS; for Next pass only it follows M2 (the 15 November answer: the next pass of each satellite, each through `nextPassReaching` when a minimum is set). It reports how many were left out and which have stale elements. Unit-tested against single-satellite `PassCalculator` results for the same satellites.
- **Selecting a pass:** no new state. The satellite to show is derived from the selected pass (`selectedPass?.catnum ?: selectedCatnum`), as `SkyContent` already does; the map and its title are changed to the same rule. Whether a tap also sets `selectedCatnum` is M6.
- **Card:** `PassCard` takes an optional satellite name, shown as M3 decides (the 15 November answer: at the start of the header). Only shown in `MINE` mode unless M3 says otherwise.
- **Controls:** in `MINE` mode `PassesControls` replaces the Satellite picker with the chosen-list line and Change (Requirement 1.2); the range and minimum elevation pickers stay.
- **Store:** `PassStore` schema 2: `mode`, and per pass `catnum` and `satName`; schema 1 files are read as `ONE` mode for their one satellite (Requirement 4.2).
- **Widget:** if M5 is the earliest pass across the list, `WidgetUpdater` uses `MergedPassCalculator` with Next pass only in `MINE` mode.

## What does not change

One satellite mode, the chooser, All satellites, the Contact planner, alerts (`PassAlert` already stores its satellite), the pass-card colours.

## Risks

- **Two sources of "the satellite".** `selectedCatnum` (the picker) and the selected pass's satellite can differ in `MINE` mode. Every screen that shows "the satellite" must use the one rule above; this is the part to review most carefully.
- **Long lists.** Twenty LEO satellites over 24 hours is well over a hundred passes; the minimum elevation picker is the main defence.
- **Time.** 99 satellites take up to 2 s on the tablet; progress is shown and the calculation can be replaced.
