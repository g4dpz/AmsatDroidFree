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

import java.util.Date

/**
 * Predicts passes of a satellite over a ground station.
 *
 * @throws IllegalArgumentException bad argument passed in
 * @throws SatNotFoundException the satellite can not be created or will never be seen
 * @throws InvalidTleException the TLE is invalid
 */
class PassPredictor private constructor(
    private val tle: TLE,
    private val qth: GroundStationPosition,
    existingSat: Satellite?,
) {

    @Throws(IllegalArgumentException::class, InvalidTleException::class, SatNotFoundException::class)
    constructor(theTLE: TLE?, theQTH: GroundStationPosition?) : this(
        requireNotNull(theTLE) { "TLE has not been set" },
        requireNotNull(theQTH) { "QTH has not been set" },
        existingSat = null,
    )

    private var newTLE = existingSat == null
    private var sat: Satellite? = existingSat
    private var windBackTime = false
    private val meanMotion: Double = tle.meanmo
    var iterationCount: Int = 0
        private set

    init {
        if (existingSat != null) {
            if (!existingSat.willBeSeen(qth)) {
                throw SatNotFoundException("Satellite will never appear above the horizon")
            }
        } else {
            validateData()
        }
    }

    /**
     * Gets the downlink frequency corrected for doppler.
     *
     * @param freq the original frequency in Hz
     * @return the doppler corrected frequency in Hz
     */
    @Throws(InvalidTleException::class, SatNotFoundException::class)
    fun getDownlinkFreq(freq: Long, date: Date): Long {
        validateData()
        val rangeRate = getObservation(date.time, SatPos()).rangeRate
        return (freq.toDouble() * (SPEED_OF_LIGHT - rangeRate * 1000.0) / SPEED_OF_LIGHT).toLong()
    }

    @Throws(InvalidTleException::class, SatNotFoundException::class)
    fun getUplinkFreq(freq: Long, date: Date): Long {
        validateData()
        val rangeRate = getObservation(date.time, SatPos()).rangeRate
        return (freq.toDouble() * (SPEED_OF_LIGHT + rangeRate * 1000.0) / SPEED_OF_LIGHT).toLong()
    }

    @Throws(InvalidTleException::class, SatNotFoundException::class)
    private fun getSatPos(time: Date): SatPos {
        iterationCount++
        return sat!!.getPosition(qth, time)
    }

    /** Observation-only lookup (azimuth, elevation, range, rangeRate) writing into [out] without heap churn. */
    private fun getObservation(timeMillis: Long, out: SatPos): SatPos {
        iterationCount++
        val s = sat!!
        return if (s is AbstractSatellite) {
            s.getObservation(qth, timeMillis, out)
        } else {
            out.copy(s.getPosition(qth, Date(timeMillis)))
            out
        }
    }

    @JvmOverloads
    @Throws(InvalidTleException::class, SatNotFoundException::class)
    fun nextSatPass(date: Date, windBack: Boolean = false): SatPassTime {
        var maxElevation = 0.0
        var tcaMillis = 0L

        validateData()

        var polePassed = DEADSPOT_NONE
        var timeMillis = date.time

        // wind back time 1/4 of an orbit
        if (windBack) {
            timeMillis += (-24.0 * 60.0 / meanMotion / 4.0).toInt() * 60_000L
        }

        var curPos = SatPos()
        var prevPos = SatPos()
        getObservation(timeMillis, curPos)

        // The search is bounded: a satellite that never crosses the horizon from this station (geostationary and
        // similar) would otherwise keep these loops stepping forward for ever. willBeSeen() cannot catch that case,
        // because such a satellite may well be "seen" (it is simply always up, or always down).
        val giveUpAtMillis = timeMillis + MAX_SEARCH_MILLIS

        // test for the elevation being above the horizon
        if (curPos.elevation > 0.0) {
            // move time forward in 60 second intervals until the sat goes below the horizon
            do {
                timeMillis += 60_000L
                getObservation(timeMillis, curPos)
                checkSearchBound(timeMillis, giveUpAtMillis)
            } while (curPos.elevation > 0.0)

            // move time forward 3/4 orbit
            timeMillis += threeQuarterOrbitMinutes() * 60_000L
        }

        // now find the next time it comes above the horizon
        do {
            timeMillis += 60_000L
            getObservation(timeMillis, curPos)
            checkSearchBound(timeMillis, giveUpAtMillis)
            val elevation = curPos.elevation
            if (elevation > maxElevation) {
                maxElevation = elevation
                tcaMillis = timeMillis
            }
        } while (curPos.elevation < 0.0)

        // refine it to 5 seconds
        timeMillis -= 60_000L
        do {
            timeMillis += 5_000L
            getObservation(timeMillis, curPos)
            val elevation = curPos.elevation
            if (elevation > maxElevation) {
                maxElevation = elevation
                tcaMillis = timeMillis
            }
        } while (curPos.elevation < 0.0)

        val startMillis = curPos.timeMillis
        val aosAzimuth = ((curPos.azimuth / TWOPI) * 360.0).toInt()

        // Keep AOS in prevPos and swap scratch objects each step so nothing is allocated inside the loop.
        var swap = prevPos
        prevPos = curPos
        curPos = swap

        // now find when it goes below
        do {
            timeMillis += 30_000L
            getObservation(timeMillis, curPos)
            checkSearchBound(timeMillis, giveUpAtMillis)

            val currPolePassed = getPolePassed(prevPos, curPos)
            if (currPolePassed != DEADSPOT_NONE) {
                polePassed = currPolePassed
            }

            val elevation = curPos.elevation
            if (elevation > maxElevation) {
                maxElevation = elevation
                tcaMillis = timeMillis
            }
            swap = prevPos
            prevPos = curPos
            curPos = swap
        } while (prevPos.elevation > 0.0)

        // Deep-space SDP4 keeps periodic/integrator state across calls, so reset before stepping backwards; LEO SGP4
        // is stateless across timestamps and needs no re-initialisation.
        if (tle.isDeepspace) {
            newTLE = true
            validateData()
        }

        // refine it to 5 seconds
        timeMillis -= 30_000L
        do {
            timeMillis += 5_000L
            getObservation(timeMillis, curPos)
            val elevation = curPos.elevation
            if (elevation > maxElevation) {
                maxElevation = elevation
                tcaMillis = timeMillis
            }
        } while (curPos.elevation > 0.0)

        val endMillis = curPos.timeMillis
        val losAzimuth = ((curPos.azimuth / TWOPI) * 360.0).toInt()

        return SatPassTime(
            Date(startMillis), Date(endMillis), Date(tcaMillis), polePassed, aosAzimuth, losAzimuth,
            (maxElevation / TWOPI) * 360.0
        )
    }

    /** Stops a horizon search that has gone on for [MAX_SEARCH_MILLIS] of satellite time without a crossing. */
    @Throws(SatNotFoundException::class)
    private fun checkSearchBound(timeMillis: Long, giveUpAtMillis: Long) {
        if (timeMillis > giveUpAtMillis) {
            throw SatNotFoundException(
                "No horizon crossing within $MAX_SEARCH_DAYS days: the satellite does not rise or set here"
            )
        }
    }

    /**
     * Gets a list of passes.
     *
     * @param start the time to start looking from
     * @param hoursAhead how many hours ahead to look for the first AOS
     * @param windBack whether to wind back 1/4 of an orbit first, to catch a pass already in progress
     */
    @Throws(InvalidTleException::class, SatNotFoundException::class)
    fun getPasses(start: Date, hoursAhead: Int, windBack: Boolean): List<SatPassTime> {
        iterationCount = 0
        windBackTime = windBack

        val passes = ArrayList<SatPassTime>()
        var trackStartDate = start
        val trackEndMillis = start.time + (hoursAhead * 60L * 60L * 1000L)

        var lastAOSMillis: Long
        var count = 0
        do {
            if (count > 0) {
                windBackTime = false
            }
            val pass = nextSatPass(trackStartDate, windBackTime)
            lastAOSMillis = pass.startTime.time
            passes.add(pass)
            trackStartDate = Date(pass.endTime.time + (threeQuarterOrbitMinutes() * 60L * 1000L))
            count++
        } while (lastAOSMillis < trackEndMillis)

        return passes
    }

    @Throws(InvalidTleException::class, SatNotFoundException::class)
    private fun validateData() {
        if (newTLE) {
            val created = SatelliteFactory.createSatellite(tle)
            sat = created
            if (!created.willBeSeen(qth)) {
                throw SatNotFoundException("Satellite will never appear above the horizon")
            }
            newTLE = false
        }
    }

    /** @return time in minutes for 3/4 of an orbit */
    private fun threeQuarterOrbitMinutes(): Int = (24.0 * 60.0 / tle.meanmo * 0.75).toInt()

    private fun getPolePassed(prevPos: SatPos, satPos: SatPos): String {
        var polePassed = DEADSPOT_NONE
        val az1 = prevPos.azimuth / TWOPI * 360.0
        val az2 = satPos.azimuth / TWOPI * 360.0

        if (az1 > az2) {
            // we may be moving from 350 or greater through north
            if (az1 > 350 && az2 < 10) {
                polePassed = NORTH
            } else if (az1 > 180 && az2 < 180) {
                // we may be moving from 190 or greater through south
                polePassed = SOUTH
            }
        } else {
            // we may be moving from 10 or less through north
            if (az1 < 10 && az2 > 350) {
                polePassed = NORTH
            } else if (az1 < 180 && az2 > 180) {
                // we may be moving from 170 or more through south
                polePassed = SOUTH
            }
        }
        return polePassed
    }

    /**
     * Calculates positions of the satellite for a given point in time, time range and step increment.
     *
     * @return list of SatPos
     */
    @Throws(InvalidTleException::class, SatNotFoundException::class)
    fun getPositions(referenceDate: Date, incrementSeconds: Int, minutesBefore: Int, minutesAfter: Int): List<SatPos> {
        var trackMillis = referenceDate.time - (minutesBefore * 60L * 1000L)
        val endMillis = referenceDate.time + (minutesAfter * 60L * 1000L)
        val stepMillis = incrementSeconds * 1000L
        val expected = if (stepMillis > 0 && endMillis > trackMillis) ((endMillis - trackMillis + stepMillis - 1) / stepMillis).toInt() else 0

        val positions = ArrayList<SatPos>(expected)
        while (trackMillis < endMillis) {
            positions.add(getSatPos(Date(trackMillis)))
            trackMillis += stepMillis
        }
        return positions
    }

    companion object {
        /**
         * How far ahead [nextSatPass] searches for a horizon crossing before giving up with [SatNotFoundException].
         * Every satellite that crosses the horizon at all does so well inside this (a day or so at most, even for
         * highly elliptical orbits); the bound only matters for satellites that stay put in the sky.
         */
        const val MAX_SEARCH_DAYS = 10L
        const val MAX_SEARCH_MILLIS: Long = MAX_SEARCH_DAYS * 24 * 60 * 60 * 1000

        private const val SOUTH = "south"
        private const val NORTH = "north"
        private const val SPEED_OF_LIGHT = 2.99792458E8
        private const val TWOPI = Math.PI * 2.0
        private const val DEADSPOT_NONE = "none"

        /** Creates a [PassPredictor] reusing an already-initialised [Satellite] for the same [tle]. */
        @Throws(IllegalArgumentException::class, InvalidTleException::class, SatNotFoundException::class)
        internal fun fromSatellite(tle: TLE, qth: GroundStationPosition, sat: Satellite): PassPredictor =
            PassPredictor(tle, qth, sat)
    }
}
