// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import uk.me.g4dpz.HamSatDroid.R
import uk.me.g4dpz.HamSatDroid.domain.Countdown
import uk.me.g4dpz.HamSatDroid.domain.PassTiming
import uk.me.g4dpz.HamSatDroid.ui.PassCardColors

import java.time.Duration
import java.time.Instant

/** How often the countdown pills tick, on every screen that shows them. */
const val COUNTDOWN_TICK_MILLIS = 1_000L

/**
 * Live countdown pill for a pass or contact window. Reads [tickerState] in its own narrow scope so only this pill
 * recomposes every second:
 * - Visible: green pill with `LOS in …`
 * - Soon (within [leadMinutes]): orange pill with `AOS in …`
  * - Later (beyond [leadMinutes]): no pill; the grey card is information only
 * - Ended: neutral pill with `Ended`
 */
@Composable
fun PassCountdownPill(
    start: Instant,
    end: Instant,
    leadMinutes: Int,
    tickerState: State<Long>,
    colors: PassCardColors,
    modifier: Modifier = Modifier,
) {
    val now = Instant.ofEpochMilli(tickerState.value)
        val timing = PassTiming.at(start, end, now, leadMinutes)
    if (!timing.hasPill) return

    val style = colors.forTiming(timing)
        val target = PassTiming.countdownTarget(start, end, timing)
    val label = when {
        target == null -> stringResource(R.string.pass_ended)
        timing == PassTiming.VISIBLE -> stringResource(R.string.overview_los_in, Countdown.format(Duration.between(now, target)))
        else -> stringResource(R.string.overview_aos_in, Countdown.format(Duration.between(now, target)))
    }
    StatusPill(label, style.pillContainer, style.pillContent, style.pillBorder, modifier)
}

/** Green pill for stationary (geostationary) satellites that remain above the horizon. */
@Composable
fun AlwaysUpPill(colors: PassCardColors, modifier: Modifier = Modifier) {
    StatusPill(
        text = stringResource(R.string.overview_always_up),
                containerColor = colors.visible.pillContainer,
        contentColor = colors.visible.pillContent,
        borderColor = colors.visible.pillBorder,
        modifier = modifier,
    )
}

@Composable
private fun StatusPill(
    text: String,
    containerColor: Color,
        contentColor: Color,
    borderColor: Color?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = containerColor,
        contentColor = contentColor,
        border = borderColor?.let { BorderStroke(1.5.dp, it) },
    ) {
        // One line always: a long countdown ("AOS in 47:12:03") must not break the badge on a narrow pane
        Text(
            text = text,
            maxLines = 1,
            softWrap = false,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}


