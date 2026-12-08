// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.annotation.StringRes
import uk.me.g4dpz.HamSatDroid.R
import uk.me.g4dpz.HamSatDroid.data.KepsSource
import uk.me.g4dpz.HamSatDroid.data.KepsUpdateInterval
import uk.me.g4dpz.HamSatDroid.data.ProviderIds
import uk.me.g4dpz.HamSatDroid.data.ProviderStatus
import uk.me.g4dpz.HamSatDroid.domain.AggregationStrategy
import uk.me.g4dpz.HamSatDroid.domain.SelectionReason

/** The text shown for each keps source. */
@get:StringRes
val KepsSource.labelRes: Int
    get() = when (this) {
        KepsSource.AMATEUR_AMSAT -> R.string.DownloadAmateurAmsatElem
        KepsSource.AMATEUR_CELESTRAK -> R.string.DownloadAmateurCelestrakElem
        KepsSource.AMATEUR_OSCARWATCH -> R.string.DownloadAmateurOscarwatchElem
        KepsSource.WEATHER_CELESTRAK -> R.string.DownloadWeatherCelestrakElem
        KepsSource.CUBESAT_CELESTRAK -> R.string.DownloadCubesatCelestrakElem
        KepsSource.RESOURCES_CELESTRAK -> R.string.DownloadResourcesCelestrakElem
        KepsSource.NEW_CELESTRAK -> R.string.DownloadNewCelestrakElem
    }

@get:StringRes
val KepsUpdateInterval.labelRes: Int
    get() = when (this) {
        KepsUpdateInterval.EVERY_6_HOURS -> R.string.settings_update_interval_6h
        KepsUpdateInterval.EVERY_12_HOURS -> R.string.settings_update_interval_12h
        KepsUpdateInterval.EVERY_24_HOURS -> R.string.settings_update_interval_24h
        KepsUpdateInterval.MANUAL -> R.string.settings_update_interval_manual
    }

@get:StringRes
val AggregationStrategy.labelRes: Int
    get() = when (this) {
        AggregationStrategy.NEWEST_EPOCH -> R.string.settings_strategy_newest_epoch
        AggregationStrategy.PROVIDER_PRIORITY -> R.string.settings_strategy_provider_priority
    }

/** Human-readable provider label for UI summaries and Diagnostics. */
@StringRes
fun providerLabelRes(providerId: String): Int? = when (providerId) {
    ProviderIds.OSCARWATCH -> R.string.provider_oscarwatch
    ProviderIds.AMSAT_GP -> R.string.provider_amsat_gp
    else -> null
}

/** Short provider label for compact inline captions such as the Passes provenance line. */
@StringRes
fun providerShortLabelRes(providerId: String): Int? = when (providerId) {
    ProviderIds.OSCARWATCH -> R.string.provider_oscarwatch_short
    ProviderIds.AMSAT_GP -> R.string.provider_amsat_gp_short
    else -> null
}

@get:StringRes
val ProviderStatus.labelRes: Int
    get() = when (this) {
        ProviderStatus.NEVER -> R.string.diag_status_never
        ProviderStatus.OK -> R.string.diag_status_ok
        ProviderStatus.NOT_MODIFIED -> R.string.diag_status_not_modified
        ProviderStatus.FAILED -> R.string.diag_status_failed
    }

@get:StringRes
val SelectionReason.labelRes: Int
    get() = when (this) {
        SelectionReason.ONLY_PROVIDER -> R.string.diag_reason_only_provider
        SelectionReason.NEWEST_EPOCH -> R.string.diag_reason_newest_epoch
        SelectionReason.PRIORITY_TIE_BREAK -> R.string.diag_reason_priority_tie
        SelectionReason.PREFERRED_PROVIDER -> R.string.diag_reason_preferred
        SelectionReason.STALE_FALLBACK -> R.string.diag_reason_stale_fallback
        SelectionReason.EPOCH_REGRESSION_RETAINED -> R.string.diag_reason_regression_retained
        SelectionReason.WITHDRAWAL_GRACE -> R.string.diag_reason_withdrawal_grace
    }
