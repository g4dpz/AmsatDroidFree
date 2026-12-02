// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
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
import uk.me.g4dpz.HamSatDroid.ui.PassCardStyle
import java.time.Duration
import java.time.Instant

/**
 * Live countdown pill for a pass or contact window. Reads [tickerState] in its own narrow scope so only this pill
 * recomposes every second:
 * - Visible: green pill with `LOS in …`
 * - Soon (within [leadMinutes]): orange pill with `AOS in …`
 * - Later (beyond [leadMinutes]): neutral pill with `AOS in …`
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
    val style = colors.forTiming(timing)
    val label = when (timing) {
        PassTiming.VISIBLE -> stringResource(R.string.overview_los_in, Countdown.format(Duration.between(now, end)))
        PassTiming.SOON, PassTiming.LATER ->
            stringResource(R.string.overview_aos_in, Countdown.format(Duration.between(now, start)))
        PassTiming.ENDED -> stringResource(R.string.pass_ended)
    }
    StatusPill(label, style.pillContainer, style.pillContent, modifier)
}

/** Green pill for stationary (geostationary) satellites that remain above the horizon. */
@Composable
fun AlwaysUpPill(colors: PassCardColors, modifier: Modifier = Modifier) {
    StatusPill(
        text = stringResource(R.string.overview_always_up),
        containerColor = colors.visible.pillContainer,
        contentColor = colors.visible.pillContent,
        modifier = modifier,
    )
}

@Composable
private fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/** Card colours matching [style]. */
@Composable
fun passCardColorsFor(style: PassCardStyle): CardColors =
    CardDefaults.cardColors(containerColor = style.container, contentColor = style.content)

/** Selection border (2 dp primary) takes precedence; otherwise uses [style]'s red-night border if any. */
fun passCardBorder(style: PassCardStyle, selected: Boolean, selectedColor: Color): BorderStroke? = when {
    selected -> BorderStroke(2.dp, selectedColor)
    style.border != null -> BorderStroke(1.dp, style.border)
    else -> null
}
