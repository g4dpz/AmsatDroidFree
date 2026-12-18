// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.time.Instant

/**
 * Filters [items] to those whose [endOf] timestamp is strictly after [tickerState]'s current millisecond without
 * allocating an [Instant] or filtered list on every tick. Rounds sub-millisecond instants up so `endCeilMillis <= now`
 * matches `!Instant.ofEpochMilli(now).isBefore(end)` / `end.isAfter(Instant.ofEpochMilli(now))`.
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

/**
 * A clock that ticks every [periodMillis] milliseconds, but only while the screen is visible (the lifecycle is at least
 * started). It stops completely when the app goes to the background, and starts again with a fresh value when it
 * returns, so nothing keeps running unseen.
 */
@Composable
fun rememberTicker(periodMillis: Long): State<Long> {
    val lifecycleOwner = LocalLifecycleOwner.current
    val ticks = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycleOwner, periodMillis) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                ticks.longValue = System.currentTimeMillis()
                delay(periodMillis)
            }
        }
    }
    return ticks
}

/**
 * Keeps the screen on while this is in the composition and [enabled] is true. The flag is cleared when the screen is
 * left or the app goes to the background, so the normal screen timeout returns.
 */
@Composable
fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}
