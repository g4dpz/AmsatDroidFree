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

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The location of the Satellite Ground Station.
 *
 * @author g4dpz
 */
class GroundStationPosition @JvmOverloads constructor(
    /** Latitude of the ground station in degrees, North: positive. */
    val latitude: Double = 0.0,
    /** Longitude of the ground station in degrees, East: positive. */
    val longitude: Double = 0.0,
    /** Height of the ground station above mean sea level, in metres. */
    val heightAMSL: Double = 0.0,
    val name: String = ""
) {
    var theta: Double = 0.0

    internal val latRad: Double = Satellite.DEG2RAD * latitude
    internal val lonRad: Double = Satellite.DEG2RAD * longitude
    internal val sinLat: Double = sin(latRad)
    internal val cosLat: Double = cos(latRad)
    internal val obsAchcp: Double
    internal val obsZ: Double

    init {
        val c = 1.0 / sqrt(1.0 + FLATTENING_FACTOR * (FLATTENING_FACTOR - 2) * (sinLat * sinLat))
        val sq = (1.0 - FLATTENING_FACTOR) * (1.0 - FLATTENING_FACTOR) * c
        val altKm = heightAMSL / 1000.0
        obsAchcp = (Satellite.EARTH_RADIUS_KM * c + altKm) * cosLat
        obsZ = (Satellite.EARTH_RADIUS_KM * sq + altKm) * sinLat
    }

    private val horizonElevations = IntArray(HORIZON_SECTORS)

    /** @return a copy of the 36 horizon elevations, one per 10 degree sector */
    fun getHorizonElevations(): IntArray = horizonElevations.copyOf()

    /** Direct read for the orbit engine without copying the array on every observation. */
    internal fun horizonElevationAt(sector: Int): Int = horizonElevations[sector]

    @Throws(IllegalArgumentException::class)
    fun setHorizonElevations(theHorizonElevations: IntArray) {
        require(theHorizonElevations.size == HORIZON_SECTORS) {
            "Expected 36 Horizon Elevations, got: ${theHorizonElevations.size}"
        }
        theHorizonElevations.copyInto(horizonElevations)
    }

    private companion object {
        const val HORIZON_SECTORS = 36
        const val FLATTENING_FACTOR = 3.35281066474748E-3
    }
}
