# Requirements: Passes for all my satellites

## Introduction

Peter Goodhall (MM9SQL) asked on 9 November 2026 for "an option to select more than one satellite", and again on 15 November. On 20 November David narrowed it to **Choose satellites** (released in 2.3.0): the user picks the satellites they use, and the Satellite picker, the All satellites overview and the Contact planner offer only those. That spec kept the app at one satellite at a time.

On 2 December 2026 David decided the rest is needed too ("yes we do need this"): a passes list that shows the passes of **all the chosen satellites together**, in time order, each card saying which satellite it is.

This spec replaces the draft on branch `spec/multi-satellite-passes` (15 November 2026). Much of that draft has since been built by Choose satellites; what is left is the merged list on the passes screen.

### Already in the app (2.4.0)

- The chosen list (`mySatellites`, comma-separated catalogue numbers; the ISS until the user chooses), the chooser screen with search, and the "not in the current elements" group.
- All satellites and the Contact planner limited to the chosen list ("Showing your N satellites", Change).
- The passes screen's minimum elevation picker; with a minimum set, Next pass only looks 24 hours ahead.
- Pass cards coloured by timing (grey with no pill, orange from the alert lead time with "AOS in", green with "LOS in"); finished passes leave the list.
- Parallel calculation of many satellites (`OverviewCalculator`, 99 satellites in about 0.6 to 2 s on the A6 and tablet).

### What is not

- The passes screen, its saved list (`PassStore`, schema 1) and the selected pass all belong to one satellite. `showPass` and the sky view take the satellite from `selectedCatnum`.
- Pass cards do not show a satellite name.
- The widget shows the next pass of the selected satellite only.

## Decisions made

- D1. **The merged list is wanted** (David, 2 Dec 2026).
- D2. **One satellite stays as it is.** The single-satellite passes screen works exactly as today and is the default.
- D3. **The list is the chosen list.** The merged list uses the satellites chosen in Choose satellites; there is no second list and no second editor.
- D4. **On the device, no new network use or permission.** Passes are calculated with the existing prediction code; the privacy policy needs no change.
- D5. **Default font size only.** Large font sizes are not supported (David, 20 Nov 2026), so layouts are checked at the default size.

## Open points (David to decide)

The 15 November draft had answers to some of these; they were given before Choose satellites changed the design, so each is asked again.

- M1. **How to switch.** The 15 November answer was a two-choice control above the Satellite picker, "One satellite" / "My satellites", remembered. *(Recommended: two-choice segmented control above the picker.)* Alternatives: an entry at the top of the Satellite picker ("All my satellites"), or the merged list only on its own screen from the menu.
- M2. **Next pass only.** The 15 November answer was the next pass of each satellite. *(Recommended: next pass of each satellite.)* Alternative: only the single next pass across the whole list.
- M3. **The satellite name on the card.** Where it goes (for example before the times, "RS-44 · 22:04 to 22:24") and whether it is also shown in One satellite mode. *(Recommended: card header in My satellites mode only, keeping One satellite mode unchanged.)*
- M4. **Geostationary satellites** (QO-100) that are up. The 15 November answer was a short "Always up" section above the passes, as on All satellites. *(Recommended: Always up section above the passes, tappable to open Sky view / Aim / Doppler.)* Alternative: leave them out of the merged list.
- M5. **Widget.** The 15 November answer was the earliest next pass across the list, as a last optional task. *(Recommended: earliest upcoming pass across the chosen list, optional last task.)* Alternative: the widget stays on the selected satellite.
- M6. **What a tap does.** A tap opens that pass in the sky view (and Aim, map, Doppler) for its satellite. Should it also make that satellite the selected one in the Satellite picker, so switching back to One satellite shows it? *(Recommended: no — keep the One satellite picker on whatever the operator last picked there.)*
- M7. **All satellites overview.** With the merged list built, the passes screen and All satellites show much the same thing. Keep both as they are, or change the overview's role? *(Recommended: keep both — Overview is a live auto-updating radar with current Az/El, whereas Passes is a planner with custom start times, Next pass only, saved lists, and two-pane/dashboard charts.)*

## Requirement 1: Choosing the merged list

**User story:** As an operator, I want to switch between one satellite and all my satellites.

1. The passes screen SHALL offer a way to show the merged list (M1). The choice SHALL be remembered across restarts.
2. With the merged list chosen, the Satellite picker SHALL be replaced by a line naming the chosen satellites ("AO-7, RS-44, SO-50 and 2 more") with a Change link to the chooser.
3. WHEN the chosen list is empty or none of the chosen satellites are in the current elements THEN the merged list SHALL say so, with a link to the chooser, SHALL disable Calculate pass, and SHALL calculate nothing.
4. With One satellite chosen, the passes screen SHALL behave exactly as in 2.4.0.

## Requirement 2: The merged pass list

**User story:** As an operator, I want to see what is coming across all my satellites, so that I can plan my time.

1. WHEN the user presses Calculate pass with the merged list chosen THEN the app SHALL calculate every chosen satellite that is in the current elements, for the chosen start time and range, and SHALL show the passes in one list sorted by AOS. For a timed range (6, 12 or 24 hours), only passes that start before the end of the range (plus any pass already in progress at the start time) SHALL be included, matching All satellites.
2. Each card SHALL show its satellite's name (M3), and otherwise SHALL be the card of the pass-card layout spec: states, colours, pills, bell, and finished passes leaving the list.
3. Next pass only SHALL follow M2. The minimum elevation picker SHALL apply to the merged list as it does to one satellite.
4. The calculation SHALL run off the main thread and in parallel, SHALL show progress, and a newer calculation SHALL replace an older one.
5. Satellites that cannot be calculated (bad elements, never rises, not in the current elements) SHALL be left out, and one line SHALL say how many were left out. A satellite whose passes simply fall below the chosen minimum elevation SHALL NOT be counted as left out.
6. Geostationary satellites SHALL follow M4.
7. Elements older than the stale limit (`ElementAge`) SHALL be flagged in one line naming up to three satellites and a count of any more.
8. The range and minimum elevation pickers SHALL behave in the merged list as they do for one satellite today: a new minimum re-filters a ranged list and recalculates Next pass only (when the chosen list has satellites in the current elements); a new range keeps the list until Calculate pass. WHEN the chosen list changes with the merged list chosen THEN any calculation in progress SHALL be cancelled so it cannot fill the list again, and the old merged results SHALL be cleared and the saved results deleted, until Calculate pass is pressed. One satellite mode SHALL keep its 2.4.0 behaviour.
9. A new calculation SHALL show its list from the top (pass-card layout Requirement 3.2).

## Requirement 3: Working a pass from the merged list

**User story:** As an operator, I want a pass of any of my satellites to behave like any other pass.

1. WHEN the user taps a pass THEN the sky view, Aim, the map and the Doppler frequencies SHALL show that pass and its satellite (M6). In My satellites mode on a single-pane phone, the standalone Sky view button beside Calculate pass SHALL be hidden (stationary satellites are opened from their Always up card if M4 includes them); Map view in the menu SHALL open the selected pass's satellite and SHALL be disabled while no pass (or Always up satellite) is selected, so it never opens an unrelated satellite from One satellite mode.
2. WHEN the user long-presses a pass THEN its alert SHALL be set or cleared as today, with the right satellite name in the notification and the spoken text.
3. On a wide screen, the selected pass SHALL be marked with the border, and the sky view beside the list SHALL show its satellite.
4. Rotating the device or resizing the window SHALL keep the choice, the results and the selected pass.
5. Opening a pass from the All satellites overview SHALL keep working in both modes: in One satellite mode as today; in My satellites mode it SHALL stay in My satellites mode, recalculate the merged list from now keeping that pass selected (adding it if outside the range), and open it, so the screen and saved results always agree with the active mode.

## Requirement 4: Remembering results

1. The saved results (`passes.json`) SHALL be able to hold passes of several satellites, each with its catalogue number and name, and SHALL record whether they are a merged list. Restored merged results SHALL show a merged-list heading ("Last calculated for your satellites at …") rather than a single satellite's name. If M4 shows Always up satellites, their fixed positions SHALL be recomputed from the current elements on restore.
2. A file written by 2.4.0 or earlier (schema 1, one satellite) SHALL still load in One satellite mode.
3. WHEN the mode is changed THEN any calculation in progress SHALL be cancelled, and the results on screen SHALL be cleared and the saved results deleted, so saved results always belong to the remembered mode. On start-up, a saved file whose mode does not match the remembered mode SHALL be ignored. Restored results SHALL have finished passes left out, as today.
4. A damaged or unknown file SHALL be ignored, as today.

## Requirement 5: Widget (M5)

1. IF M5 is the earliest pass across the list THEN, with the merged list chosen, the widget SHALL show the earliest upcoming pass of the chosen satellites, with the satellite's name, and SHALL refresh when the chosen list or mode changes.
2. With One satellite chosen the widget SHALL be unchanged.

## Requirement 6: Performance and quality

1. Calculating the merged list for 24 hours SHALL take no longer than the All satellites overview takes for the same satellites, on the Galaxy A6 and the SM-T225.
2. Each satellite SHALL use its own predictor and ground station, as `OverviewCalculator` does.
3. Layouts SHALL work on the Galaxy A6 (360 dp) and the tablet, in portrait and landscape, and in light, dark and red night, at the default font size (D5).
4. New controls SHALL have spoken labels, and the choice of mode SHALL announce which is selected.
5. A chosen list with catalogue numbers that are not in the elements SHALL never crash the app.
