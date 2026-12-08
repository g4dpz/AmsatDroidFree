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
    /** True when the record was rejected because its epoch exceeds the maximum accepted age (not malformed). */
    val isExpired: Boolean = false,
)

/** Result of validating an [OrbitalElements] record for inclusion in the active catalogue. */
sealed interface ValidationOutcome {
    data object Valid : ValidationOutcome
    data class Rejected(
        val reason: String,
        val isDeorbited: Boolean = false,
        val isExpired: Boolean = false,
    ) : ValidationOutcome
}

/**
 * Validates parsed [OrbitalElements] against physical, temporal, deorbit, and propagator-initialisation rules before
 * they enter a provider cache or aggregated catalogue.
 */
object OrbitalElementValidator {

    /** Epochs further ahead than this many days from `nowMillis` are rejected as clearly implausible. */
    const val MAX_FUTURE_EPOCH_DAYS = 30L
    /** Maximum accepted epoch age for LEO orbits ([OrbitalElements.meanMotion] >= [LEO_MIN_MEAN_MOTION]). */
    const val MAX_LEO_AGE_DAYS = 30L
    /** Maximum accepted epoch age for MEO/HEO/GEO orbits ([OrbitalElements.meanMotion] < [LEO_MIN_MEAN_MOTION]). */
    const val MAX_DEEP_SPACE_AGE_DAYS = 90L
    /** Standard LEO mean-motion boundary (rev/day; period <= 128 minutes, altitude <= ~2,000 km). */
    const val LEO_MIN_MEAN_MOTION = 11.25
    private const val MILLIS_PER_DAY = 86_400_000L
    private const val PROPAGATION_PROBE_OFFSET_MILLIS = 60_000L

    /** Maximum accepted epoch age in days for [elements] (30 days for LEO, 90 days for MEO/HEO/GEO). */
    fun maxAgeDays(elements: OrbitalElements): Long =
        if (elements.meanMotion >= LEO_MIN_MEAN_MOTION) MAX_LEO_AGE_DAYS else MAX_DEEP_SPACE_AGE_DAYS

    /** True when [elements]'s epoch is older than [maxAgeDays] relative to [nowMillis]. */
    fun isExpired(elements: OrbitalElements, nowMillis: Long): Boolean =
        nowMillis - elements.epochMillis() > maxAgeDays(elements) * MILLIS_PER_DAY

    /**
     * Validates [elements] at [nowMillis]:
     *  - structural & range checks via [OrbitalElements.validate];
     *  - clearly implausible future epoch guard (> [MAX_FUTURE_EPOCH_DAYS] days ahead of [nowMillis]);
     *  - maximum epoch age guard (> [MAX_LEO_AGE_DAYS] days for LEO, > [MAX_DEEP_SPACE_AGE_DAYS] days for MEO/HEO/GEO);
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

        val maxDays = maxAgeDays(elements)
        val ageMillis = nowMillis - epochMillis
        if (ageMillis > maxDays * MILLIS_PER_DAY) {
            val ageDays = ageMillis / MILLIS_PER_DAY
            return ValidationOutcome.Rejected(
                reason = "Orbital elements expired (${ageDays}d old; max ${maxDays}d)",
                isExpired = true,
            )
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
