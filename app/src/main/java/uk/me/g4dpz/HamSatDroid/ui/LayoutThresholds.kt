// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

/**
 * The window widths at which the layout changes. They are the only place these numbers appear, so they can be
 * adjusted after trying the app on the real device.
 *
 * The Galaxy Tab A11 reports 800 x 1340 pixels at 213 dpi, which is 601 dp wide in portrait and 1007 dp wide in
 * landscape, so portrait is just over the first threshold and landscape is well over the second. Other density
 * settings move it (at 240 dpi portrait would be 533 dp).
 */
object LayoutThresholds {
    /** From this width the list and the selected pass are shown side by side. */
    const val TWO_PANE_MIN_WIDTH_DP = 600

    /** From this width the list, the sky chart and the map are all shown. */
    const val DASHBOARD_MIN_WIDTH_DP = 960
}

/** How much of the app is shown at once. */
enum class WindowLayout {
    /** One screen at a time, with navigation. */
    SINGLE_PANE,

    /** The pass list beside the sky view of the selected pass. */
    TWO_PANE,

    /** The pass list beside the sky view and the map. */
    DASHBOARD;

    companion object {
        fun forWidth(widthDp: Int): WindowLayout = when {
            widthDp >= LayoutThresholds.DASHBOARD_MIN_WIDTH_DP -> DASHBOARD
            widthDp >= LayoutThresholds.TWO_PANE_MIN_WIDTH_DP -> TWO_PANE
            else -> SINGLE_PANE
        }
    }
}

/** How the sky chart and the map share the area to the right of the pass list in the dashboard. */
enum class ChartArrangement { SIDE_BY_SIDE, STACKED }

object DashboardLayout {
    /** The smallest size, in dp, at which the sky chart is still useful. */
    const val MIN_SKY_DP = 300f

    /** The narrowest the 2:1 world map may be, in dp, before it is too small to read. */
    const val MIN_MAP_WIDTH_DP = 420f

    const val GAP_DP = 16f

    /**
     * Whether the sky chart and the map fit next to each other in an area of this size, or must be stacked (map above,
     * sky below, scrolling if needed). Side by side needs room for a square sky chart and a map that is not too small.
     */
    fun choose(areaWidthDp: Float, areaHeightDp: Float): ChartArrangement =
        if (areaWidthDp >= MIN_SKY_DP + GAP_DP + MIN_MAP_WIDTH_DP && areaHeightDp >= MIN_SKY_DP) {
            ChartArrangement.SIDE_BY_SIDE
        } else {
            ChartArrangement.STACKED
        }
}

/**
 * How the controls of the passes pane (the satellite and range pickers, start time, Calculate and the heading) are
 * arranged, from the size of the pane they sit in. Phones are narrow and, in landscape, short; tablets have room.
 */
object PassesPaneLayout {
    /**
     * Below this pane width, in dp, the three pickers (satellite, range and minimum elevation) are stacked, each the
     * full width. Side by side each gets a third, and under about 220 dp each the label "Calculate passes for the next"
     * wraps and is clipped and a satellite name such as "OSCAR 7 (AO-7)" is cut off. A phone in portrait has a pane
     * about 380 dp wide; 700 dp keeps each of three at 220 dp or more.
     */
    const val STACK_PICKERS_BELOW_WIDTH_DP = 700f

    /**
     * Below this pane height, in dp, the controls scroll away with the pass list instead of staying pinned above it.
     * Pinned, they take most of a phone's 411 dp landscape height and leave the list a single line.
     */
    const val SCROLL_WHOLE_PANE_BELOW_HEIGHT_DP = 520f

    fun stackPickers(paneWidthDp: Float): Boolean = paneWidthDp < STACK_PICKERS_BELOW_WIDTH_DP

    /**
     * The least height, in dp, the pass list may be left below pinned controls: about one and a half cards. Less than
     * this (a phone a little over [SCROLL_WHOLE_PANE_BELOW_HEIGHT_DP] tall, with the stale-elements warning or a larger
     * display size) left a strip too thin to see or scroll the passes, so the whole pane scrolls instead.
     */
    const val MIN_LIST_HEIGHT_DP = 200f

    /**
     * Below this pane width, in dp, the One satellite / My satellites switch leaves out the tick and lets a label wrap.
     * A phone's pane is about 330 dp and fits both with the tick; the tablet's two-pane list is about 220 dp and did not.
     */
    const val NARROW_MODE_SWITCH_BELOW_DP = 300f

    /** The gap, in dp, between pinned controls and the list below them; it is not room for the list. */
    const val PINNED_GAP_DP = 12f


    /**
     * Whether the controls scroll away with the list: on a short pane, or when the controls, [controlsHeightDp] as last
     * measured (0 before the first measure), would leave the list less than [MIN_LIST_HEIGHT_DP].
     */
    fun scrollWholePane(paneHeightDp: Float, controlsHeightDp: Float = 0f): Boolean =
        paneHeightDp < SCROLL_WHOLE_PANE_BELOW_HEIGHT_DP ||
            paneHeightDp - controlsHeightDp - PINNED_GAP_DP < MIN_LIST_HEIGHT_DP
}
