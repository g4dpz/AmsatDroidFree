// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import java.time.Instant

/**
 * Filters [items] to those whose [endOf] timestamp is strictly after [tickerState]'s current millisecond, without
 * allocating an [Instant] or a filtered list on every tick: the end times are sorted once per list, and the list is
 * rebuilt only when an item actually ends.
 *
 * THE INVARIANT: an item leaves the list at the same instant as the rule it replaces, `!Instant.ofEpochMilli(now)
 * .isBefore(end)` (`PassSummary.isOver`) and `end.isAfter(Instant.ofEpochMilli(now))` (the Contact planner's windows).
 * The ticker is in whole milliseconds and an end can have a sub-millisecond part, so the end is rounded UP to the next
 * millisecond (`endCeilMillis`) and compared with `<=`. Change either side and a pass would vanish a millisecond early
 * or linger a millisecond late; `ShownPassesComposeTest` pins duplicate ends, out-of-order ends and a clock that goes
 * backwards.
 *
 * Its gain over a plain filter (one [Instant] and one list per second for a few dozen items) has not been measured on a
 * device; if it is ever judged not worth the second rule to keep in step, replacing it with the plain filter in the two
 * call sites loses nothing but that.
 */
@Composable
fun <T> rememberActiveByEnd(
    items: List<T>,
    tickerState: State<Long>,
    endOf: (T) -> Instant,
): List<T> {
    val sortedEndMillis = remember(items) {
        LongArray(items.size) { i -> endCeilMillis(endOf(items[i])) }.also { it.sort() }
    }
    val endedCount by remember(sortedEndMillis, tickerState) {
        derivedStateOf {
            val nowMillis = tickerState.value
            var count = 0
            while (count < sortedEndMillis.size && sortedEndMillis[count] <= nowMillis) count++
            count
        }
    }
    return remember(items, endedCount) {
        when {
            endedCount == 0 -> items
            endedCount >= items.size -> emptyList()
            else -> {
                val cutoff = sortedEndMillis[endedCount - 1]
                items.filter { endCeilMillis(endOf(it)) > cutoff }
            }
        }
    }
}

private fun endCeilMillis(end: Instant): Long =
    if (end.nano % 1_000_000 == 0) end.toEpochMilli() else end.toEpochMilli() + 1L

