package com.billmongan.herdrdroid.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user: "make the red stop button more red ... Maybe like a pink color"): Stop's container
 * is a pink red whose hue is far from the orange question cards, and its label stays readable.
 */
class StopButtonPink2215Test {
    @After fun resetPalette() {
        Palette.dark = false; Palette.variant = DarkPalette.STANDARD; Palette.lightVariant = LightPalette.STANDARD
    }

    private fun hue(c: Color): Float {
        val r = c.red; val g = c.green; val b = c.blue
        val max = maxOf(r, g, b); val d = max - minOf(r, g, b)
        if (d == 0f) return 0f
        val h = when (max) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        return if (h < 0f) h + 360f else h
    }

    private fun saturation(c: Color): Float {
        val max = maxOf(c.red, c.green, c.blue)
        return if (max == 0f) 0f else (max - minOf(c.red, c.green, c.blue)) / max
    }

    private fun hueGap(a: Color, b: Color): Float {
        val d = Math.abs(hue(a) - hue(b))
        return minOf(d, 360f - d)
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun both(check: (String) -> Unit) {
        Palette.dark = false; check("light")
        Palette.dark = true; check("dark")
    }

    @Test fun stopHueIsPink() = both { where ->
        val h = hue(Palette.StopSoft)
        assertTrue("$where: hue $h not in 320..355", h in 320f..355f)
    }

    @Test fun stopHueIsFarFromOrange() = both { where ->
        listOf("OrangeSoft" to Palette.OrangeSoft, "OrangeTile" to Palette.OrangeTile, "OrangeEdge" to Palette.OrangeEdge).forEach { (n, c) ->
            val gap = hueGap(Palette.StopSoft, c)
            assertTrue("$where: Stop vs $n hue gap $gap < 40", gap >= 40f)
        }
    }

    @Test fun stopIsSaturatedInLight() {
        Palette.dark = false
        val s = saturation(Palette.StopSoft)
        assertTrue("saturation $s < 0.2", s >= 0.2f)
    }

    @Test fun stopLabelIsReadable() = both { where ->
        val r = contrast(Palette.StopInk, Palette.StopSoft)
        assertTrue("$where: contrast $r < 4.5", r >= 4.5)
    }
}
