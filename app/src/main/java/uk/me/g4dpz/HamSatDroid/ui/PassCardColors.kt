// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import uk.me.g4dpz.HamSatDroid.domain.PassTiming
import uk.me.g4dpz.HamSatDroid.night.NightPalette

/**
 * Colours for one timing state of a pass or contact-window card and its status pill.
 * [border] is an optional subtle border used in red-night mode where brightness and outline replace hue.
 */
data class PassCardStyle(
    val container: Color,
    val content: Color,
    val pillContainer: Color,
    val pillContent: Color,
    val border: Color? = null,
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
                pillContainer = scheme.outlineVariant,
                pillContent = scheme.onSurface,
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
                pillContainer = scheme.outlineVariant,
                pillContent = scheme.onSurface,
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
                pillContainer = NightPalette.red(0x58),
                pillContent = NightPalette.red(0xFF),
                border = NightPalette.red(0x70),
            ),
            neutral = PassCardStyle(
                container = NightPalette.red(0x14),
                content = NightPalette.red(0xD0),
                pillContainer = NightPalette.red(0x2A),
                pillContent = NightPalette.red(0xC0),
            ),
        )
    }
}

@Composable
fun passCardColors(): PassCardColors {
    if (LocalRedNight.current) return PassCardColors.RedNight
    val scheme = MaterialTheme.colorScheme
    return if (scheme.background.luminance() < 0.5f) PassCardColors.dark(scheme) else PassCardColors.light(scheme)
}
