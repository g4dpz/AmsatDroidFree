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

    @Test
    fun outOfOrderEndsSubMillisecondBoundaryAndBackwardClockAreHandled() {
        // Longer pass starts first, shorter pass ends first (typical in My satellites mode).
        val longPass = pass(1, startMin = 0, minutes = 30)
        val shortPass = pass(2, startMin = 5, minutes = 10)
        val subMsPass = shortPass.copy(catnum = 3, end = shortPass.end.plusNanos(500_000))
        val all = listOf(longPass, shortPass, subMsPass)
        val ticker = mutableLongStateOf(t0.toEpochMilli())
        var shown: ShownPasses? = null
        compose.setContent { shown = rememberShownPasses(all, 0, null, ticker) }
        compose.waitForIdle()
        assertEquals(all, shown!!.active)

        // At shortPass.end: shortPass ends, while subMsPass (0.5 ms later) and longPass remain active.
        ticker.longValue = shortPass.end.toEpochMilli()
        compose.waitForIdle()
        assertEquals(listOf(longPass, subMsPass), shown!!.active)

        // 1 ms later: subMsPass has now ended too; only longPass remains.
        ticker.longValue = shortPass.end.toEpochMilli() + 1L
        compose.waitForIdle()
        assertEquals(listOf(longPass), shown!!.active)

        // Backward clock jump restores passes whose end is again in the future.
        ticker.longValue = t0.toEpochMilli()
        compose.waitForIdle()
        assertEquals(all, shown!!.active)
    }

    @Test
    fun duplicateEndsAndSwappedTickerStateAreHandled() {
        val dupA = pass(1, startMin = 0, minutes = 10)
        val dupB = pass(2, startMin = 2, minutes = 8) // identical end timestamp as dupA
        val later = pass(3, startMin = 20, minutes = 10)
        val all = listOf(dupA, dupB, later)
        val tickerA = mutableLongStateOf(t0.toEpochMilli())
        val tickerB = mutableLongStateOf(dupA.end.toEpochMilli())
        val useSecondTicker = mutableStateOf(false)
        var shown: ShownPasses? = null
        compose.setContent {
            shown = rememberShownPasses(all, 0, null, if (useSecondTicker.value) tickerB else tickerA)
        }
        compose.waitForIdle()
        assertEquals(all, shown!!.active)

        // Swapping to a different State<Long> instance whose time is at dupA/dupB's shared end drops both at once.
        useSecondTicker.value = true
        compose.waitForIdle()
        assertEquals(listOf(later), shown!!.active)
    }
}
