// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class PassTimingTest {

    private val start = Instant.parse("2026-11-15T12:00:00Z")
    private val end = Instant.parse("2026-11-15T12:10:00Z")

    @Test
    fun `more than alert lead time before AOS is LATER`() {
        val now = start.minusSeconds(5 * 60L + 1)
        assertEquals(PassTiming.LATER, PassTiming.at(start, end, now, leadMinutes = 5))
        assertEquals(start, PassTiming.countdownTarget(start, end, PassTiming.LATER))
    }

    @Test
    fun `exactly at and within alert lead time before AOS is SOON`() {
        assertEquals(PassTiming.SOON, PassTiming.at(start, end, start.minusSeconds(5 * 60L), leadMinutes = 5))
        assertEquals(PassTiming.SOON, PassTiming.at(start, end, start.minusSeconds(1), leadMinutes = 5))
        assertEquals(start, PassTiming.countdownTarget(start, end, PassTiming.SOON))
    }

    @Test
    fun `changing the lead time moves the boundary between LATER and SOON`() {
        val tenMinBefore = start.minusSeconds(10 * 60L)
        assertEquals(PassTiming.LATER, PassTiming.at(start, end, tenMinBefore, leadMinutes = 5))
        assertEquals(PassTiming.SOON, PassTiming.at(start, end, tenMinBefore, leadMinutes = 10))
        assertEquals(PassTiming.SOON, PassTiming.at(start, end, tenMinBefore, leadMinutes = 15))
    }

    @Test
    fun `from AOS up to just before LOS is VISIBLE and counts down to LOS`() {
        assertEquals(PassTiming.VISIBLE, PassTiming.at(start, end, start, leadMinutes = 5))
        assertEquals(PassTiming.VISIBLE, PassTiming.at(start, end, start.plusSeconds(300), leadMinutes = 5))
        assertEquals(PassTiming.VISIBLE, PassTiming.at(start, end, end.minusSeconds(1), leadMinutes = 5))
        assertEquals(end, PassTiming.countdownTarget(start, end, PassTiming.VISIBLE))
    }

    @Test
    fun `at and after LOS is ENDED with no countdown target`() {
        assertEquals(PassTiming.ENDED, PassTiming.at(start, end, end, leadMinutes = 5))
        assertEquals(PassTiming.ENDED, PassTiming.at(start, end, end.plusSeconds(60), leadMinutes = 5))
        assertNull(PassTiming.countdownTarget(start, end, PassTiming.ENDED))
    }

    @Test
    fun `only a pass further ahead than the alert lead time has no pill`() {
        assertEquals(false, PassTiming.LATER.hasPill)
        assertEquals(true, PassTiming.SOON.hasPill)
        assertEquals(true, PassTiming.VISIBLE.hasPill)
        assertEquals(true, PassTiming.ENDED.hasPill)
    }
}
