/**
    predict4java: An SDP4 / SGP4 library for satellite orbit predictions

    Copyright (C)  2004-2010  David A. B. Johnson, G4DPZ.

    This class is a Java port of one of the core elements of
    the Predict program, Copyright John A. Magliacane,
    KD2BD 1991-2003: http://www.qsl.net/kd2bd/predict.html

    Dr. T.S. Kelso is the author of the SGP4/SDP4 orbital models,
    originally written in Fortran and Pascal, and released into the
    public domain through his website (http://www.celestrak.com/). 
    Neoklis Kyriazis, 5B4AZ, later re-wrote Dr. Kelso's code in C,
    and released it under the GNU GPL in 2002.
    PREDICT's core is based on 5B4AZ's code translation efforts.

    Author: David A. B. Johnson, G4DPZ <dave@g4dpz.me.uk>

    Comments, questions and bugreports should be submitted via
    http://sourceforge.net/projects/websat/
    More details can be found at the project home page:

    http://websat.sourceforge.net

    This program is free software; you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation; either version 2 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program; if not, visit http://www.fsf.org/
 */
package uk.me.g4dpz.satellite

import java.text.NumberFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/**
 * A satellite position. Angles are held internally in radians.
 */
class SatPos() {

    var azimuth: Double = 0.0
    var elevation: Double = 0.0
    var latitude: Double = 0.0
    var longitude: Double = 0.0
    internal var timeMillis: Long = 0L
    var time: Date
        get() = Date(timeMillis)
        set(value) {
            timeMillis = value.time
        }
    var range: Double = 0.0
    var rangeRate: Double = 0.0
    var phase: Double = 0.0
    var altitude: Double = 0.0
    var theta: Double = 0.0
    internal var eclipseDepth: Double = 0.0
    internal var isEclipsed: Boolean = false
    var isAboveHorizon: Boolean = false

    constructor(azimuth: Double, elevation: Double, theTime: Date) : this() {
        this.azimuth = azimuth
        this.elevation = elevation
        this.timeMillis = theTime.time
    }

    /** @return a pretty printed version of the Satellite Position */
    override fun toString(): String =
        "Azimuth:    " + azimuth / (Math.PI * 2.0) * 360 + DEG_CR + "Elevation:  " + elevation / (Math.PI * 2.0) * 360 +
            DEG_CR + "Latitude:   " + latitude / (Math.PI * 2.0) * 360 + DEG_CR + "Longitude:  " +
            longitude / (Math.PI * 2.0) * 360 + DEG_CR +
            "Date:       " + time + NL + "Range:        " + range + " km.\n" + "Range rate:   " + rangeRate + " m/S.\n" +
            "Phase:        " + phase + " /(256)\n" + "Altitude:     " + altitude + " km\n" + "Theta:        " + theta +
            " rad/sec\n" + "Eclipsed:     " + isEclipsed + NL + "Eclipse depth:" + eclipseDepth + " radians\n"

    fun toShortString(): String {
        val numberFormat = NumberFormat.getNumberInstance()
        numberFormat.maximumFractionDigits = 0
        var returnString = "Elevation: " + numberFormat.format(elevation / (Math.PI * 2.0) * 360) + DEG_CR +
            "Azimuth: " + numberFormat.format(azimuth / (Math.PI * 2.0) * 360) + DEG_CR
        numberFormat.maximumFractionDigits = 2
        returnString += "Latitude: " + numberFormat.format(latitude / (Math.PI * 2.0) * 360) + DEG_CR +
            "Longitude: " + numberFormat.format(longitude / (Math.PI * 2.0) * 360) + DEG_CR
        numberFormat.maximumFractionDigits = 0
        returnString += "Range: " + numberFormat.format(range) + " Km"
        return returnString
    }

    fun copy(other: SatPos) {
        isAboveHorizon = other.isAboveHorizon
        altitude = other.altitude
        azimuth = other.azimuth
        elevation = other.elevation
        latitude = other.latitude
        longitude = other.longitude
        phase = other.phase
        range = other.range
        rangeRate = other.rangeRate
        theta = other.theta
        timeMillis = other.timeMillis
        eclipseDepth = other.eclipseDepth
        isEclipsed = other.isEclipsed
    }

    /**
     * The footprint range circle as 360 pairs of latitude and longitude, in degrees.
     *
     * The map draws from [rangeCircleFlat], which makes no per-point arrays; this boxed form is built from the same
     * calculation and kept for `MapProjection.footprint` and the tests. It is NOT an independent check on the
     * trigonometry. `RangeCircleGoldenTest` pins that against coordinates written by the code on master before the flat
     * rewrite; `MapProjectionTest` compares the flat drawing path with this form, which checks the projection and the
     * indexing.
     */
    val rangeCircle: Array<DoubleArray>
        get() {
            val flat = calculateRangeCircleFlat(this)
            return Array(360) { i -> doubleArrayOf(flat[2 * i], flat[2 * i + 1]) }
        }

    /**
     * The footprint range circle as a flat 720-element array of `[lat0, lon0, lat1, lon1, ...]` in degrees.
     * Avoids allocating 360 per-point arrays on the 1-second live map refresh path.
     */
    fun rangeCircleFlat(): DoubleArray = calculateRangeCircleFlat(this)

    private companion object {
        const val NL = "\n"
        const val DEG_CR = "\u00B0\n"

        /** WGS 84 Earth radius km */
        const val EARTH_RADIUS = 6.378137E3
        const val R0 = 6378.16
        private val COS_AZI = DoubleArray(180) { azi -> cos(azi * (Math.PI * 2.0 / 360.0)) }

        /** Calculates the footprint range circle into a flat `[lat0, lon0, ...]` array (720 doubles). */
        fun calculateRangeCircleFlat(pos: SatPos): DoubleArray {
            val dia = (12756.33 * acos(EARTH_RADIUS / (EARTH_RADIUS + pos.altitude))).toInt()
            val latitude = pos.latitude
            val longitude = pos.longitude
            val beta = (0.5 * dia) / R0
            val sinLat = sin(latitude)
            val cosLat = cos(latitude)
            val sinBeta = sin(beta)
            val cosBeta = cos(beta)
            val sinLatCosBeta = sinLat * cosBeta
            val sinBetaCosLat = sinBeta * cosLat
            val twoPi = Math.PI * 2.0
            val radToDeg = 360.0 / twoPi
            val result = DoubleArray(720)

            fun wrapLonDeg(lonRad: Double): Double {
                var r = lonRad
                while (r < 0.0) r += twoPi
                while (r > twoPi) r -= twoPi
                return r * radToDeg
            }

            // North (0) and South (180) points: the only azimuths that can cross a pole.
            for (azi in intArrayOf(0, 180)) {
                val cosAzi = if (azi == 0) 1.0 else -1.0
                val rangelat = asin(sinLatCosBeta + cosAzi * sinBetaCosLat)
                val num = cosBeta - (sinLat * sin(rangelat))
                val den = cosLat * cos(rangelat)
                val rangelong = when {
                    azi == 0 && beta > ((Math.PI / 2.0) - latitude) -> longitude + Math.PI
                    azi == 180 && beta > ((Math.PI / 2.0) + latitude) -> longitude + Math.PI
                    abs(num / den) > 1.0 -> longitude
                    else -> longitude - acos(num / den)
                }
                val idx = azi * 2
                result[idx] = rangelat * radToDeg
                result[idx + 1] = wrapLonDeg(rangelong)
            }

            // Azimuths 1..179 are symmetric with 359..181 around the sub-satellite meridian.
            for (azi in 1 until 180) {
                val rangelat = asin(sinLatCosBeta + COS_AZI[azi] * sinBetaCosLat)
                val ratio = (cosBeta - sinLat * sin(rangelat)) / (cosLat * cos(rangelat))
                val latDeg = rangelat * radToDeg
                val idx = azi * 2
                val mirrorIdx = (360 - azi) * 2
                result[idx] = latDeg
                result[mirrorIdx] = latDeg
                if (abs(ratio) > 1.0) {
                    val lonDeg = wrapLonDeg(longitude)
                    result[idx + 1] = lonDeg
                    result[mirrorIdx + 1] = lonDeg
                } else {
                    val deltaLon = acos(ratio)
                    result[idx + 1] = wrapLonDeg(longitude - deltaLon)
                    result[mirrorIdx + 1] = wrapLonDeg(longitude + deltaLon)
                }
            }
            return result
        }
    }
}
