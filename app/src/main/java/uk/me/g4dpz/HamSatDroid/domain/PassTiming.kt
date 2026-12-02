// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.domain

import java.time.Instant

/**
 * Where a pass or mutual contact window sits relative to the current time and the user's alert lead time:
 * - [VISIBLE]: the satellite is above the horizon right now (`start <= now < end`) — green, counting down to LOS.
 * - [SOON]: starting within the alert lead time (`0 < start - now <= leadMinutes`) — orange, counting down to AOS.
  * - [LATER]: starting further ahead than the alert lead time (`start - now > leadMinutes`) — neutral, with no pill.
 * - [ENDED]: already finished (`now >= end`) — neutral, labelled Ended.
 */
enum class PassTiming {
    VISIBLE,
    SOON,
    LATER,
        ENDED;

    /** Whether a card in this state shows a pill: every state but [LATER], which is information only (David, 2 Dec 2026). */
    val hasPill: Boolean get() = this != LATER

    companion object {
        fun at(start: Instant, end: Instant, now: Instant, leadMinutes: Int): PassTiming {
            if (!now.isBefore(end)) return ENDED
            if (!now.isBefore(start)) return VISIBLE
            val leadCutoff = now.plusSeconds(leadMinutes.coerceAtLeast(0) * 60L)
            return if (!start.isAfter(leadCutoff)) SOON else LATER
        }

        /** The instant to count down to: LOS when [VISIBLE], AOS when [SOON] or [LATER], null when [ENDED]. */
        fun countdownTarget(start: Instant, end: Instant, timing: PassTiming): Instant? = when (timing) {
            VISIBLE -> end
            SOON, LATER -> start
            ENDED -> null
        }
    }
}
