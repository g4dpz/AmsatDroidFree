// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import uk.me.g4dpz.HamSatDroid.domain.PassTiming
import uk.me.g4dpz.HamSatDroid.night.NightPalette

/**
 * Colours for one timing state of a pass or contact-window card and its status pill.
 * [border] is an optional subtle card border used in red-night mode where brightness and outline replace hue.
 * [pillBorder] outlines the pill: in red night the orange (soon) pill is an outline and the green one is filled, so the
 * two differ in shape as well as brightness (Requirement 2.5); a grey pill is outlined so it still reads as a badge.
 */
data class PassCardStyle(
    val container: Color,
    val content: Color,
    val pillContainer: Color,
    val pillContent: Color,
    val border: Color? = null,
    val pillBorder: Color? = null,
)

/**
 * Card and pill colours for the three visual states:
 * - [visible]: pass/window currently in progress (green in light/dark, brightest red in red-night)
 * - [soon]: upcoming within the user's alert lead time (orange in light/dark, mid red in red-night)
 * - [neutral]: further ahead than the alert lead time, or already ended
 */
data class PassCardColors(
    val visible: PassCardStyle,
    val soon: PassCardStyle,
    val neutral: PassCardStyle,
) {
    fun forTiming(timing: PassTiming): PassCardStyle = when (timing) {
        PassTiming.VISIBLE -> visible
        PassTiming.SOON -> soon
        PassTiming.LATER, PassTiming.ENDED -> neutral
    }

    companion object {
        fun light(scheme: ColorScheme) = PassCardColors(
            visible = PassCardStyle(
                container = Color(0xFFE8F5E9),
                content = Color(0xFF142917),
                pillContainer = Color(0xFF2E7D32),
                pillContent = Color.White,
            ),
            soon = PassCardStyle(
                container = Color(0xFFFFF3E0),
                content = Color(0xFF2B1A08),
                pillContainer = Color(0xFFC64300),
                pillContent = Color.White,
            ),
            neutral = PassCardStyle(
                container = scheme.surfaceContainerHighest,
                content = scheme.onSurface,
                pillContainer = scheme.surfaceContainerHighest,
                pillContent = scheme.onSurface,
                pillBorder = scheme.outline,
            ),
        )

        fun dark(scheme: ColorScheme) = PassCardColors(
            visible = PassCardStyle(
                container = Color(0xFF152E1C),
                content = Color(0xFFE3F5E6),
                pillContainer = Color(0xFF2E7D32),
                pillContent = Color.White,
            ),
            soon = PassCardStyle(
                container = Color(0xFF332010),
                content = Color(0xFFFDEBD4),
                pillContainer = Color(0xFFC64300),
                pillContent = Color.White,
            ),
            neutral = PassCardStyle(
                container = scheme.surfaceContainerHighest,
                content = scheme.onSurface,
                pillContainer = scheme.surfaceContainerHighest,
                pillContent = scheme.onSurface,
                pillBorder = scheme.outline,
            ),
        )

        /** Pure shades of red only (green and blue are zero); states are separated by brightness, borders and labels. */
        val RedNight = PassCardColors(
            visible = PassCardStyle(
                container = NightPalette.red(0x34),
                content = NightPalette.red(0xFF),
                pillContainer = NightPalette.red(0xD0),
                pillContent = NightPalette.red(0),
                border = NightPalette.red(0xD0),
            ),
            soon = PassCardStyle(
                container = NightPalette.red(0x24),
                content = NightPalette.red(0xE8),
                // an outline, not a fill: the card shows through, so the text is the card's
                pillContainer = NightPalette.red(0x24),
                pillContent = NightPalette.red(0xE8),
                border = NightPalette.red(0x70),
                pillBorder = NightPalette.red(0xB0),
            ),
            neutral = PassCardStyle(
                container = NightPalette.red(0x14),
                content = NightPalette.red(0xD0),
                pillContainer = NightPalette.red(0x2A),
                pillContent = NightPalette.red(0xC0),
                // a faint edge, so a grey card does not float on the black page
                border = NightPalette.red(0x30),
            ),
        )
    }
}

/** The colour set for the theme in use: from the theme mode itself (see [LocalDarkTheme]), not guessed from colours. */
@Composable
fun passCardColors(): PassCardColors {
    if (LocalRedNight.current) return PassCardColors.RedNight
    val scheme = MaterialTheme.colorScheme
    return if (LocalDarkTheme.current) PassCardColors.dark(scheme) else PassCardColors.light(scheme)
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
