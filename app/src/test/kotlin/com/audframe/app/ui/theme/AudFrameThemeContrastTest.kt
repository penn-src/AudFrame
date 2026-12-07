package com.audframe.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class AudFrameThemeContrastTest {
    @Test fun `light semantic foregrounds have accessible contrast on glass`() {
        assertContrastAtLeast(Color(0xFF121822), LightExtendedColors.glassSurface, 4.5f)
        assertContrastAtLeast(LightExtendedColors.vadSpeechGreen, LightExtendedColors.glassSurface, 4.5f)
        assertContrastAtLeast(LightExtendedColors.recordingPulseRed, LightExtendedColors.glassSurface, 4.5f)
    }

    @Test fun `dark semantic foregrounds have accessible contrast on glass`() {
        assertContrastAtLeast(Color(0xFFE1E4ED), DarkExtendedColors.glassSurface, 4.5f)
        assertContrastAtLeast(DarkExtendedColors.vadSpeechGreen, DarkExtendedColors.glassSurface, 4.5f)
        assertContrastAtLeast(DarkExtendedColors.recordingPulseRed, DarkExtendedColors.glassSurface, 4.5f)
    }

    @Test fun `OLED background token is pure black in both themes`() {
        assertEquals(Color.Black, LightExtendedColors.oledBackground)
        assertEquals(Color.Black, DarkExtendedColors.oledBackground)
    }

    private fun assertContrastAtLeast(foreground: Color, translucentBackground: Color, required: Float) {
        val base = if (translucentBackground.luminance() > 0.5f) Color.White else Color(0xFF10141D)
        val background = translucentBackground.copy(alpha = 1f) * base
        val foregroundLum = foreground.luminance()
        val backgroundLum = background.luminance()
        val contrast = (max(foregroundLum, backgroundLum) + 0.05f) / (min(foregroundLum, backgroundLum) + 0.05f)
        assertTrue("Contrast $contrast is below $required", contrast >= required)
    }

    private operator fun Color.times(base: Color): Color = Color(
        red = red * alpha + base.red * (1f - alpha),
        green = green * alpha + base.green * (1f - alpha),
        blue = blue * alpha + base.blue * (1f - alpha),
        alpha = 1f,
    )
}
