// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import uk.me.g4dpz.satellite.AbstractSatellite
import uk.me.g4dpz.satellite.GroundStationPosition
import uk.me.g4dpz.satellite.OrbitalElements
import uk.me.g4dpz.satellite.SatelliteFactory
import uk.me.g4dpz.satellite.TLE
import java.util.Date

/** Diagnostic record of an orbital element entry that failed parsing or validation. */
data class RejectedRecord(
    val index: Int,
    val catnum: Int? = null,
    val name: String? = null,
    val reason: String,
    /** True when the record was rejected specifically because it has obviously deorbited (not malformed). */
    val isDeorbited: Boolean = false,
)

/** Result of validating an [OrbitalElements] record for inclusion in the active catalogue. */
sealed interface ValidationOutcome {
    data object Valid : ValidationOutcome
    data class Rejected(val reason: String, val isDeorbited: Boolean = false) : ValidationOutcome
}

/**
 * Validates parsed [OrbitalElements] against physical, temporal, deorbit, and propagator-initialisation rules before
 * they enter a provider cache or aggregated catalogue.
 */
object OrbitalElementValidator {

    /** Epochs further ahead than this many days from `nowMillis` are rejected as clearly implausible. */
    const val MAX_FUTURE_EPOCH_DAYS = 30L
    private const val MILLIS_PER_DAY = 86_400_000L
    private const val PROPAGATION_PROBE_OFFSET_MILLIS = 60_000L

    /**
     * Validates [elements] at [nowMillis]:
     *  - structural & range checks via [OrbitalElements.validate];
     *  - clearly implausible future epoch guard (> [MAX_FUTURE_EPOCH_DAYS] days ahead of [nowMillis]);
     *  - obvious atmospheric re-entry check via [OrbitalDecay.isObviouslyDeorbited];
     *  - successful SGP4/SDP4 propagator initialisation and finite probe propagation via [SatelliteFactory.createSatellite].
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
            return ValidationOutcome.Rejected("Satellite appears to have deorbited", isDeorbited = true)
        }

        try {
            val tle = TLE.fromValidatedElements(elements)
            val sat = SatelliteFactory.createSatellite(tle)
            val probeTimeMillis = epochMillis + PROPAGATION_PROBE_OFFSET_MILLIS
            val probeGs = GroundStationPosition(0.0, 0.0, 0.0)
            val pos = if (sat is AbstractSatellite) {
                sat.getObservation(probeGs, probeTimeMillis)
            } else {
                sat.getPosition(probeGs, Date(probeTimeMillis))
            }
            if (!pos.azimuth.isFinite() || !pos.elevation.isFinite() || !pos.range.isFinite() || !pos.rangeRate.isFinite()) {
                return ValidationOutcome.Rejected("Propagator produced non-finite position or velocity")
            }
        } catch (e: RuntimeException) {
            return ValidationOutcome.Rejected("Propagator initialisation failed: ${e.message ?: e.javaClass.simpleName}")
        }

        return ValidationOutcome.Valid
    }
}
