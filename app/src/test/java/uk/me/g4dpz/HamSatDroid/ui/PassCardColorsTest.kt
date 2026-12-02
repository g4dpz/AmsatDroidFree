// SPDX-License-Identifier: GPL-3.0-or-later
package uk.me.g4dpz.HamSatDroid.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pass card colours against the spec's contrast floors (Requirement 2.6) and red night cues (Requirement 2.5). */
class PassCardColorsTest {

    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05
        val lb = b.luminance() + 0.05
        return (maxOf(la, lb) / minOf(la, lb)).toDouble()
    }

    private fun assertFloor(name: String, text: Color, background: Color, floor: Double) {
        val r = ratio(text, background.compositeOver(Color.Black))
        assertTrue("$name: %.2f:1, below %.1f:1".format(r, floor), r >= floor)
    }

    private fun check(name: String, colors: PassCardColors, floor: Double) {
        for ((state, style) in listOf("visible" to colors.visible, "soon" to colors.soon, "neutral" to colors.neutral)) {
            assertFloor("$name $state card text", style.content, style.container, floor)
            assertFloor("$name $state pill text", style.pillContent, style.pillContainer, floor)
        }
    }

    @Test
    fun lightAndDarkReachFourAndAHalf() {
        check("light", PassCardColors.light(lightColorScheme()), 4.5)
        check("dark", PassCardColors.dark(darkColorScheme()), 4.5)
    }

    @Test
    fun redNightReachesThree() {
        check("red night", PassCardColors.RedNight, 3.0)
    }

    @Test
    fun inRedNightTheOrangePillIsAnOutlineAndTheGreenOneIsFilled() {
        val c = PassCardColors.RedNight
        assertNotNull("soon pill outline", c.soon.pillBorder)
        assertTrue("soon pill shows the card through it", c.soon.pillContainer == c.soon.container)
        assertNull("visible pill has no outline", c.visible.pillBorder)
        assertTrue("visible pill is filled, brighter than its card", c.visible.pillContainer.red > c.visible.container.red * 2)
        assertNotNull("visible card border", c.visible.border)
        assertNotNull("soon card border", c.soon.border)
        assertNotNull("neutral card has a faint edge", c.neutral.border)
    }

    @Test
    fun aGreyPillIsOutlinedSoItStillReadsAsABadge() {
        assertNotNull(PassCardColors.light(lightColorScheme()).neutral.pillBorder)
        assertNotNull(PassCardColors.dark(darkColorScheme()).neutral.pillBorder)
    }
}
