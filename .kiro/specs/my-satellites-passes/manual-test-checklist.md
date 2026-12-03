# Manual test checklist: Passes for all my satellites

At the default font size. Update once M1 to M7 are decided.

- [ ] One satellite mode works exactly as in 2.4.0
- [ ] Choosing the merged list replaces the Satellite picker with the chosen satellites and Change; the choice survives a restart
- [ ] With an empty chosen list, the merged list says so and offers the chooser
- [ ] Calculate pass lists the passes of every chosen satellite in time order, each card naming its satellite
- [ ] Next pass only, 6, 12 and 24 hours give what M2 says
- [ ] The minimum elevation picker hides low passes in the merged list; in Next pass only, a satellite with no pass reaching the minimum is not counted as "left out"
- [ ] A satellite not in the current elements is left out, and a line says how many were left out
- [ ] Old elements are flagged in one line
- [ ] Cards turn orange and green, and leave the list when finished, as for one satellite
- [ ] Tapping a pass opens its satellite in the sky view, Aim, map and Doppler; Back returns to the same place in the list
- [ ] In My satellites mode on a phone, the standalone Sky view button is hidden, and Map view in the menu is disabled while no pass (or Always up satellite) is selected
- [ ] Opening a pass from All satellites while in My satellites mode stays in My satellites mode and keeps that pass selected
- [ ] Long-press sets and clears an alert; the notification names the right satellite
- [ ] On the tablet, the sky view beside the list shows the selected pass's satellite, and the card has the border
- [ ] Rotating keeps the mode, the results and the selected pass
- [ ] Restarting the app shows the saved merged list with a merged restored heading, without finished passes; a list saved by 2.4.0 still loads in One satellite mode
- [ ] Changing the chosen list clears the merged results; a new minimum re-filters the list (Next pass only recalculates), and a new range keeps the list until Calculate pass, as for one satellite
- [ ] Changing the mode clears the results; after a restart nothing from the other mode is shown
- [ ] Changing the chosen list during a calculation: the old results do not come back, and after a restart without Calculate pass no old merged list is shown
- [ ] The widget behaves as M5 says
- [ ] No clipping on the A6 (360 dp) in portrait and landscape, or in the tablet's two-pane list; light, dark and red night
- [ ] TalkBack reads the mode control and the satellite name on each card
