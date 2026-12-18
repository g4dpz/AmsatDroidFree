// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import uk.me.g4dpz.HamSatDroid.testsupport.TestHamSatDroidApp
import uk.me.g4dpz.HamSatDroid.ui.components.rememberActiveByEnd
import java.time.Instant

/**
 * The Contact planner calls `rememberActiveByEnd(state.windows, tickerState) { it.end }` and used to filter with
 * `it.end.isAfter(Instant.ofEpochMilli(now))`. This runs the same call shape with a window-like item and checks the
 * result against that filter at every millisecond around each end, including ends with a sub-millisecond part.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestHamSatDroidApp::class)
class ActiveByEndComposeTest {
    @get:Rule
    val compose = createComposeRule()

    private data class Window(val id: Int, val end: Instant)

    @Test
    fun plannerWindowsLeaveAtTheSameMillisecondAsThePlainFilter() {
        val t0 = Instant.parse("2026-12-03T14:00:00Z")
        val windows = listOf(
            Window(1, t0.plusSeconds(600)),
            Window(2, t0.plusSeconds(300).plusNanos(500_000)), // sub-millisecond part
            Window(3, t0.plusSeconds(300)),
            Window(4, t0.plusSeconds(900)),
        )
        val ticker = mutableLongStateOf(t0.toEpochMilli())
        var shown: List<Window> = emptyList()
        compose.setContent { shown = rememberActiveByEnd(windows, ticker) { it.end } }
        compose.waitForIdle()
        val ends = windows.map { it.end.toEpochMilli() }.distinct()
        for (end in ends) {
            for (now in (end - 2)..(end + 2)) {
                ticker.longValue = now
                compose.waitForIdle()
                val expected = windows.filter { it.end.isAfter(Instant.ofEpochMilli(now)) }
                assertEquals("at $now", expected, shown)
            }
        }
    }
}
