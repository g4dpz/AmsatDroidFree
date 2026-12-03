// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PoleCrossing
import uk.me.g4dpz.HamSatDroid.testsupport.TestHamSatDroidApp
import java.time.Instant

/**
 * The passes list's derived state, run in Compose. These are the cases a plain unit test cannot reach: on 3 Dec 2026
 * a calculation in portrait showed nothing until the screen was rotated, because the visible list kept reading the
 * first list it saw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestHamSatDroidApp::class)
class ShownPassesComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private val t0 = Instant.parse("2026-12-03T14:00:00Z")
    private fun pass(catnum: Int, startMin: Long, minutes: Long = 10, maxEl: Double = 30.0) = PassSummary(
        catnum, "SAT$catnum", t0.plusSeconds(startMin * 60), t0.plusSeconds((startMin + minutes) * 60),
        t0.plusSeconds((startMin + minutes / 2) * 60), PoleCrossing.NONE, 100, 200, maxEl,
    )

    @Test
    fun aNewListIsShownAtOnce() {
        val passes = mutableStateOf(emptyList<PassSummary>())
        val ticker = mutableLongStateOf(t0.toEpochMilli())
        var shown: ShownPasses? = null
        compose.setContent { shown = rememberShownPasses(passes.value, 0, null, ticker) }
        compose.waitForIdle()
        assertEquals(emptyList<PassSummary>(), shown!!.visible)

        val calculated = listOf(pass(1, 20), pass(2, 60))
        passes.value = calculated // a calculation finishes
        compose.waitForIdle()
        assertEquals(calculated, shown!!.visible)

        passes.value = emptyList() // the mode is switched and the list cleared
        compose.waitForIdle()
        assertEquals(emptyList<PassSummary>(), shown!!.visible)
    }

    @Test
    fun aNewMinimumAndAFinishedPassAreShownAtOnce() {
        val low = pass(1, 20, maxEl = 5.0)
        val high = pass(2, 60, maxEl = 40.0)
        val minimum = mutableIntStateOf(0)
        val ticker = mutableLongStateOf(t0.toEpochMilli())
        var shown: ShownPasses? = null
        compose.setContent { shown = rememberShownPasses(listOf(low, high), minimum.intValue, null, ticker) }
        compose.waitForIdle()
        assertEquals(listOf(low, high), shown!!.visible)

        minimum.intValue = 20
        compose.waitForIdle()
        assertEquals(listOf(high), shown!!.visible)

        minimum.intValue = 0
        ticker.longValue = low.end.toEpochMilli() // the low pass ends while the list is open
        compose.waitForIdle()
        assertEquals(listOf(high), shown!!.active)
        assertEquals(listOf(high), shown!!.visible)
    }
}
