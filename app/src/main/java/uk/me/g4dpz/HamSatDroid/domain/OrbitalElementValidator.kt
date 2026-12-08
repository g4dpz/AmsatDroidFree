// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import uk.me.g4dpz.satellite.OrbitalElements
import uk.me.g4dpz.satellite.SatelliteFactory
import uk.me.g4dpz.satellite.TLE

/** Diagnostic record of an orbital element entry that failed parsing or validation. */
data class RejectedRecord(
    val index: Int,
    val catnum: Int? = null,
    val name: String? = null,
    val reason: String,
)

/** Result of validating an [OrbitalElements] record for inclusion in the active catalogue. */
sealed interface ValidationOutcome {
    data object Valid : ValidationOutcome
    data class Rejected(val reason: String) : ValidationOutcome
}

/**
 * Validates parsed [OrbitalElements] against physical, temporal, deorbit, and propagator-initialisation rules before
 * they enter a provider cache or aggregated catalogue.
 */
object OrbitalElementValidator {

    /** Epochs further ahead than this many days from `nowMillis` are rejected as clearly implausible. */
    const val MAX_FUTURE_EPOCH_DAYS = 30L
    private const val MILLIS_PER_DAY = 86_400_000L

    /**
     * Validates [elements] at [nowMillis]:
     *  - structural & range checks via [OrbitalElements.validate];
     *  - clearly implausible future epoch guard (> [MAX_FUTURE_EPOCH_DAYS] days ahead of [nowMillis]);
     *  - obvious atmospheric re-entry check via [OrbitalDecay.isObviouslyDeorbited];
     *  - successful SGP4/SDP4 propagator initialisation via [TLE.fromElements] and [SatelliteFactory.createSatellite].
     */
    fun validate(elements: OrbitalElements, nowMillis: Long): ValidationOutcome {
        try {
            elements.validate()
        } catch (e: IllegalArgumentException) {
            return ValidationOutcome.Rejected(e.message ?: "Invalid orbital elements")
        }

        val epochMillis = elements.epochMillis()
        if (epochMillis > nowMillis + MAX_FUTURE_EPOCH_DAYS * MILLIS_PER_DAY) {
            return ValidationOutcome.Rejected("Implausible future epoch (${elements.epochYear} day ${elements.epochDay})")
        }

        if (OrbitalDecay.isObviouslyDeorbited(elements, nowMillis)) {
            return ValidationOutcome.Rejected("Satellite appears to have deorbited")
        }

        try {
            val tle = TLE.fromElements(elements)
            SatelliteFactory.createSatellite(tle)
        } catch (e: RuntimeException) {
            return ValidationOutcome.Rejected("Propagator initialisation failed: ${e.message ?: e.javaClass.simpleName}")
        }

        return ValidationOutcome.Valid
    }
}
