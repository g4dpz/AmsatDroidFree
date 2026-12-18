package uk.me.g4dpz.satellite

import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToLong

/**
 * Mean orbital elements for one satellite, independent of how they were delivered (TLE text, AMSAT/Celestrak/OMM JSON).
 *
 * This is the input to [TLE.fromElements]. Unlike a classic five-digit TLE line pair it supports NORAD catalogue
 * numbers up to nine decimal digits ([MAX_CATNUM]).
 *
 * The epoch is held as a four-digit UTC year plus a fractional day of the year (day 1.0 = 00:00 UTC on 1 January),
 * preserving sub-millisecond precision and converting losslessly to and from both TLE and ISO-8601 GP epochs.
 *
 * Angles are in degrees, [meanMotion] in revolutions per day, [meanMotionDot] and [meanMotionDdot] as given in the
 * TLE/GP fields (`nDot / 2` in rev/day^2 and `nDdot / 6` in rev/day^3), [bstar] as the decoded drag term
 * (1/earth radii).
 */
data class OrbitalElements(
    val name: String,
    val catnum: Int,
    /** Four-digit epoch year, 1957 to 2056 (the range a two-digit TLE year can express). */
    val epochYear: Int,
    /** Day of the year starting at 1.0 for 00:00 UTC on 1 January, including the fraction of the day. */
    val epochDay: Double,
    val meanMotion: Double,
    val eccentricity: Double,
    val inclination: Double,
    val raan: Double,
    val argPerigee: Double,
    val meanAnomaly: Double,
    val bstar: Double = 0.0,
    val meanMotionDot: Double = 0.0,
    val meanMotionDdot: Double = 0.0,
    val elementSetNo: Int = 0,
    val revAtEpoch: Int = 0,
    /** International designator (OMM `OBJECT_ID`, e.g. `1974-089B`), or empty if absent. */
    val objectId: String = "",
    /** CCSDS/NORAD ephemeris type; `0` denotes SGP4/SDP4 mean elements. */
    val ephemerisType: Int = 0,
    /** Classification flag (`U`, `C`, `S`), defaulting to unclassified (`U`). */
    val classificationType: String = "U",
) {
    /** UTC epoch timestamp in milliseconds since 1970-01-01T00:00:00Z. */
    fun epochMillis(): Long {
        val startOfYear = if (epochYear in MIN_EPOCH_YEAR..MAX_EPOCH_YEAR) {
            YEAR_START_MILLIS[epochYear - MIN_EPOCH_YEAR]
        } else {
            LocalDate.of(epochYear, 1, 1)
                .atStartOfDay()
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        }
        return startOfYear + ((epochDay - 1.0) * MILLIS_PER_DAY).roundToLong()
    }

    /**
     * @throws IllegalArgumentException if any value is outside what the prediction code can use
     */
    fun validate() {
        require(catnum in 1..MAX_CATNUM) { "Catalogue number out of supported range (1..$MAX_CATNUM): $catnum" }
        require(epochYear in MIN_EPOCH_YEAR..MAX_EPOCH_YEAR) { "Epoch year out of range: $epochYear" }
        val maxDayExclusive = (if (isLeapYear(epochYear)) 366 else 365) + 1.0
        require(epochDay.isFinite() && epochDay >= 1.0 && epochDay < maxDayExclusive) {
            "Epoch day out of range for $epochYear: $epochDay"
        }
        require(meanMotion.isFinite() && meanMotion > 0.0) { "Mean motion must be positive: $meanMotion" }
        require(eccentricity.isFinite() && eccentricity >= 0.0 && eccentricity < 1.0) {
            "Eccentricity out of range: $eccentricity"
        }
        require(inclination.isFinite() && inclination in 0.0..180.0) { "Inclination out of range: $inclination" }
        require(raan.isFinite() && raan in 0.0..360.0) { "RAAN out of range: $raan" }
        require(argPerigee.isFinite() && argPerigee in 0.0..360.0) { "Argument of perigee out of range: $argPerigee" }
        require(meanAnomaly.isFinite() && meanAnomaly in 0.0..360.0) { "Mean anomaly out of range: $meanAnomaly" }
        require(bstar.isFinite()) { "bstar is not a finite number" }
        require(meanMotionDot.isFinite()) { "mean motion dot is not a finite number" }
        require(meanMotionDdot.isFinite()) { "mean motion ddot is not a finite number" }
        require(ephemerisType == 0) { "Unsupported ephemeris type (expected 0 / SGP4): $ephemerisType" }
    }

    companion object {
        /** Maximum supported NORAD catalogue number (nine decimal digits). */
        const val MAX_CATNUM = 999_999_999
        private const val MIN_EPOCH_YEAR = 1957
        private const val MAX_EPOCH_YEAR = 2056
        private const val MILLIS_PER_DAY = 86_400_000.0
        private val YEAR_START_MILLIS = LongArray(MAX_EPOCH_YEAR - MIN_EPOCH_YEAR + 1) { i ->
            LocalDate.of(MIN_EPOCH_YEAR + i, 1, 1)
                .atStartOfDay()
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        }

        private fun isLeapYear(year: Int): Boolean =
            (year and 3) == 0 && (year % 100 != 0 || year % 400 == 0)

        /** Converts a parsed [TLE] back to elements, keeping every value the prediction code uses. */
        @JvmStatic
        fun from(tle: TLE): OrbitalElements = OrbitalElements(
            name = tle.name,
            catnum = tle.catnum,
            epochYear = if (tle.year < 57) 2000 + tle.year else 1900 + tle.year,
            epochDay = tle.refepoch,
            meanMotion = tle.meanmo,
            eccentricity = tle.eccn,
            inclination = tle.incl,
            raan = tle.raan,
            argPerigee = tle.argper,
            meanAnomaly = tle.meanan,
            bstar = tle.bstar,
            meanMotionDot = tle.drag,
            meanMotionDdot = tle.nddot6,
            elementSetNo = tle.setnum,
            revAtEpoch = tle.orbitnum,
        )
    }
}
