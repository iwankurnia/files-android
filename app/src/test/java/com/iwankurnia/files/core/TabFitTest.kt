package com.iwankurnia.files.core

import com.iwankurnia.files.core.ui.TabFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** The bottom bar's tabs always fit between the round buttons (MainNavBar). */
class TabFitTest {
    private val labels = listOf(40f, 50f, 42f) // Home, Browse, Clean at normal size
    private val chrome = TabFit.chrome(3)
    private fun linear(base: List<Float>) = { s: Float -> base.map { it * s } }
    /** Like Android 14's non-linear font scaling (fitted to the emulator at 2.0): small text keeps more of its size. */
    private fun nonLinear(base: List<Float>) = { s: Float -> base.map { it * s.pow(0.83f) } }
    private fun width(pad: Float, widths: List<Float>) = chrome + widths.sum() + 2 * widths.size * pad

    @Test fun `plenty of room keeps the full padding and text`() {
        val (pad, scale) = TabFit.fit(260f, chrome, linear(labels))
        assertEquals(14f, pad, 0.001f); assertEquals(1f, scale, 0.001f)
    }

    @Test fun `a little short trims the padding, not the text`() {
        val room = width(10f, labels)
        val (pad, scale) = TabFit.fit(room, chrome, linear(labels))
        assertEquals(10f, pad, 0.01f); assertEquals(1f, scale, 0.001f)
    }

    @Test fun `large text shrinks only after the padding is down to 8 dp`() {
        // Measured on the emulator at font scale 1.3, density 440: about 217 dp between the buttons
        val big = listOf(51f, 64.7f, 47.3f)
        val (pad, scale) = TabFit.fit(216.7f, chrome, linear(big))
        assertEquals(8f, pad, 0.001f)
        assertTrue(scale < 1f)
        assertTrue(width(pad, linear(big)(scale)) <= 216.7f + 0.01f)
    }

    @Test fun `the largest text size still fits, even when scaling is not linear`() {
        // Font scale 2.0 at density 520: about 156 dp between the buttons
        val huge = listOf(78.5f, 99.5f, 72.8f)
        val measure = nonLinear(huge)
        val (pad, scale) = TabFit.fit(156f, chrome, measure)
        assertEquals(8f, pad, 0.001f)
        assertTrue(width(pad, measure(scale)) <= 156f + 0.01f)
        assertTrue(width(pad, measure((scale + 0.02f).coerceAtMost(1f))) > 156f) // and it is the largest that fits
    }

    @Test fun `text never shrinks below 25 percent`() {
        val (_, scale) = TabFit.fit(40f, chrome, linear(labels.map { it * 3 }))
        assertEquals(0.25f, scale, 0.001f)
    }
}
