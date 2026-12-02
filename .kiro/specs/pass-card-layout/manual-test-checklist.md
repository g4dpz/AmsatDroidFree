# Manual test checklist: Pass card layout

At the default font size (large font sizes are not supported).

- [ ] Passes are grouped under day headings with the weekday ("Tuesday, 24 November 2026")
- [ ] Each card shows "22:04 to 22:24" in bold, then duration and maximum elevation, then the AOS and LOS azimuths
- [ ] A pass further away than the alert lead time is grey with no pill
- [ ] At the alert lead time before AOS (try 5 and 15 minutes in Settings) the card turns orange, counting down to AOS second by second
- [ ] At AOS the card turns green and the pill counts down to LOS ("LOS in"); at LOS the card goes from the list (passes, All satellites and the Contact planner)
- [ ] All satellites and the Contact planner's contact windows use the same colours and pills; a satellite usable now in the planner says "Always up"
- [ ] The changes happen on their own, without pressing Calculate pass, also when no card was orange or green before
- [ ] A pass with an alert shows the bell; long-press still sets and clears alerts; tap still opens the pass
- [ ] A selected pass below the minimum elevation still shows its note
- [ ] On the tablet, the selected pass has a border and keeps its state colour
- [ ] Calculating another satellite shows its list from the top
- [ ] Scrolling down, then calculating again for the same satellite, shows the new list from the top
- [ ] Light theme: the text on the orange and green pills and cards is easy to read
- [ ] Dark theme: the text on the orange and green pills and cards is easy to read
- [ ] Red night: everything is red; the orange pill is an outline, the green pill is filled and the green card is brighter; all text is readable
- [ ] TalkBack reads the pill ("AOS in 3:17", "LOS in 12:34", "Ended")
- [ ] No clipping on the A6 (360 dp) in portrait and landscape, or in the tablet's two-pane list
- [ ] The sky screen's pass information is unchanged
