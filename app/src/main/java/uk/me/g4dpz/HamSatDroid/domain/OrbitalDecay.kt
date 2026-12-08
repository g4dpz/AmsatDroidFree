// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import uk.me.g4dpz.satellite.OrbitalElements
import uk.me.g4dpz.satellite.Satellite
import kotlin.math.cbrt

/**
 * Conservative check for satellites that have obviously re-entered Earth's atmosphere.
 *
 * Extrapolates mean motion linearly from the element epoch to `nowMillis`:
 * `n(t) = n_0 + 2 * max(meanMotionDot, 0) * ageDays` (TLE `meanMotionDot` is `nDot / 2` in rev/day^2).
 * Because atmospheric drag accelerates exponentially as altitude drops, linear extrapolation is a strict lower bound
 * on actual orbital decay; when even the linearly extrapolated perigee falls below [MIN_PERIGEE_KM] (the Kármán line),
 * the satellite has definitely decayed.
 *
 * High-altitude or low-drag satellites with old epochs (for example MEO satellites or un-updated LEO entries still
 * well above the atmosphere) are kept and handled by [ElementAge]'s stale-elements warning instead.
 */
object OrbitalDecay {

    /** Earth's standard gravitational parameter (GM) in km^3 / s^2 (WGS-72 / SGP4). */
    private const val EARTH_MU_KM3_S2 = 398_600.4418
    private const val SECONDS_PER_DAY = 86_400.0
    private const val MILLIS_PER_DAY = 86_400_000.0

    /** Kármán line: below this perigee altitude an Earth satellite cannot remain in orbit. */
    const val MIN_PERIGEE_KM = 100.0

    /**
     * Estimated perigee altitude in km at [nowMillis] under conservative linear mean-motion decay.
     *
     * Negative [OrbitalElements.meanMotionDot] (perturbations or reboosts) and future epochs (`nowMillis < epoch`)
     * are clamped to zero so they never extrapolate backwards.
     */
    fun estimatedPerigeeKm(elements: OrbitalElements, nowMillis: Long): Double {
        val epochMillis = elements.epochMillis()
        val ageDays = ((nowMillis - epochMillis) / MILLIS_PER_DAY).coerceAtLeast(0.0)
        val dragPerDay = 2.0 * elements.meanMotionDot.coerceAtLeast(0.0)
        val estimatedMeanMotion = elements.meanMotion + dragPerDay * ageDays
        if (!estimatedMeanMotion.isFinite() || estimatedMeanMotion <= 0.0) return Double.NEGATIVE_INFINITY
        val nRadPerSec = estimatedMeanMotion * Satellite.TWO_PI / SECONDS_PER_DAY
        val semiMajorAxisKm = cbrt(EARTH_MU_KM3_S2 / (nRadPerSec * nRadPerSec))
        return semiMajorAxisKm * (1.0 - elements.eccentricity) - Satellite.EARTH_RADIUS_KM
    }

    /** True when even conservative linear decay puts the satellite's perigee below [MIN_PERIGEE_KM]. */
    fun isObviouslyDeorbited(elements: OrbitalElements, nowMillis: Long): Boolean {
        val perigee = estimatedPerigeeKm(elements, nowMillis)
        return !perigee.isFinite() || perigee < MIN_PERIGEE_KM
    }
}
