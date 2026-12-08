// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import uk.me.g4dpz.HamSatDroid.data.KepsSource
import uk.me.g4dpz.HamSatDroid.data.KepsStatus
import uk.me.g4dpz.HamSatDroid.data.ProviderRefreshSummary
import uk.me.g4dpz.HamSatDroid.domain.AlwaysUpSatellite
import uk.me.g4dpz.HamSatDroid.domain.PassHeader
import uk.me.g4dpz.HamSatDroid.domain.PassSummary
import uk.me.g4dpz.HamSatDroid.domain.PassesMode
import java.time.Instant

/** A satellite in the selection list. */
data class SatelliteItem(
    val catnum: Int,
    val name: String,
    /** The epoch of the satellite's elements, in milliseconds since 1970 UTC (see `ElementAge`). */
    val epochMillis: Long = 0L,
    /** Identifier of the provider that supplied this satellite's orbital elements, or null for legacy/bundled. */
    val providerId: String? = null,
)

/** Where the current elements came from, for the About dialog. */
data class KepsInfo(
    /** A keps source key, `"AGGREGATED"`, or `"BUNDLED"`. */
    val source: String,
    val fetchedAtMillis: Long?,
    val isBundled: Boolean,
    val satelliteCount: Int,
    val lastFailure: KepsStatus.Failure?,
    val enabledProviders: List<String> = emptyList(),
    val commonCount: Int = 0,
)

/** Everything the screens need to draw, as one immutable value. */
data class AppUiState(
    /** True until the stored elements have been loaded the first time. */
    val loading: Boolean = true,
    val satellites: List<SatelliteItem> = emptyList(),
    val selectedCatnum: Int? = null,
    /** Whether the passes screen shows one picked satellite or all chosen satellites merged together. */
    val mode: PassesMode = PassesMode.ONE,
    val keps: KepsInfo? = null,
    /** How far ahead to look for passes: 0 = next pass only, otherwise 6, 12 or 24 hours. */
    val hoursAhead: Int = 0,
    /** The start time chosen by the user, or null for "now". */
    val startTime: Instant? = null,
    val passes: List<PassSummary> = emptyList(),
    /** Stationary satellites above the horizon in [PassesMode.MINE]. */
    val alwaysUp: List<AlwaysUpSatellite> = emptyList(),
    /** Chosen satellites left out of the last merged calculation (missing, bad elements, never rises). */
    val leftOutCount: Int = 0,
    /** Names of chosen satellites with stale elements in the last merged calculation. */
    val staleSatellites: List<String> = emptyList(),
    val header: PassHeader? = null,
    val selectedPassId: String? = null,
    /** Selected Always up satellite in [PassesMode.MINE], kept separate from [selectedCatnum] (M6). */
    val selectedAlwaysUpCatnum: Int? = null,
    val calculating: Boolean = false,
    /** Progress counters for multi-satellite calculation in [PassesMode.MINE] (0 when not applicable). */
    val calcDone: Int = 0,
    val calcTotal: Int = 0,
    /** Goes up by one each time a user calculation finishes (not a recalculation keeping a selected pass); the passes list scrolls to the top on it. */
    val calculationsDone: Int = 0,
    val downloadingKeps: Boolean = false,
) {
    val selectedSatellite: SatelliteItem? get() = satellites.firstOrNull { it.catnum == selectedCatnum }
    val selectedPass: PassSummary? get() = passes.firstOrNull { it.id == selectedPassId }

    /**
     * The single rule for which satellite the sky view, Aim, Doppler and map show:
     * in [PassesMode.ONE] the selected pass's satellite or the picker's satellite;
     * in [PassesMode.MINE] the tapped pass's or Always up satellite (never falling back to an unrelated ONE-mode pick).
     */
    val activeCatnum: Int? get() = when (mode) {
        PassesMode.ONE -> selectedPass?.catnum ?: selectedCatnum
        PassesMode.MINE -> selectedPass?.catnum ?: selectedAlwaysUpCatnum
    }

    /** Display name for [activeCatnum], for SkyScreen and MapScreen top bars. */
    val activeSatelliteName: String? get() = when (mode) {
        PassesMode.ONE -> selectedPass?.satName ?: selectedSatellite?.name
        PassesMode.MINE -> selectedPass?.satName
            ?: alwaysUp.firstOrNull { it.catnum == selectedAlwaysUpCatnum }?.name
            ?: satellites.firstOrNull { it.catnum == selectedAlwaysUpCatnum }?.name
    }
}

/** One-off things the UI should tell the user about (shown once, not kept in the state). */
sealed interface UiEvent {
    data class KepsUpdated(val satelliteCount: Int) : UiEvent

    /** Multi-provider refresh completed (full or partial success). */
    data class AggregatedKepsUpdated(
        val totalCount: Int,
        val providerResults: List<ProviderRefreshSummary>,
        val commonCount: Int,
        val anyProviderFailed: Boolean,
    ) : UiEvent

    /**
     * The same source was fetched less than two hours ago, so nothing was downloaded and its stored copy (fetched at
     * [lastSuccessMillis], null if it has none) is shown instead.
     */
    data class KepsTooSoon(val source: KepsSource, val lastSuccessMillis: Long?, val nextAllowedAtMillis: Long) : UiEvent

    data class KepsFailed(val reason: String) : UiEvent
}
