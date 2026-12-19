package com.kinetik.app.spicy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleStrokeFontTest {

    @Test
    fun emptyOrWhitespaceTextReturnsNoStrokes() {
        assertTrue(SingleStrokeFont.textToStrokes("").isEmpty())
        assertTrue(SingleStrokeFont.textToStrokes("   \n  ").isEmpty())
    }

    @Test
    fun turkishLowercaseConvertsAndProducesNormalizedStrokes() {
        val strokes = SingleStrokeFont.textToStrokes("çağiöşü")
        assertTrue("Expected strokes for Turkish text", strokes.size >= 10)
        for (st in strokes) {
            assertTrue(st.size >= 2)
            for (p in st) {
                assertTrue("x out of bounds: ${p.x}", p.x in 0.05f..0.95f)
                assertTrue("y out of bounds: ${p.y}", p.y in 0.05f..0.95f)
            }
        }
    }

    @Test
    fun heartShorthandAndDigitsGenerateStrokes() {
        val heart = SingleStrokeFont.textToStrokes("<3")
        assertEquals(1, heart.size)
        assertTrue(heart[0].size >= 8)

        val digits = SingleStrokeFont.textToStrokes("2026!")
        assertTrue(digits.size >= 6)
    }

    @Test
    fun longTextWrapsIntoMultipleLinesWithinBounds() {
        val single = SingleStrokeFont.textToStrokes("ABCD")
        val wrapped = SingleStrokeFont.textToStrokes("ISTANBUL BISIKLET", maxCharsPerLine = 8)
        assertTrue(wrapped.size > single.size)
        val singleYs = single.flatten().map { it.y }
        val singleSpan = (singleYs.maxOrNull() ?: 0f) - (singleYs.minOrNull() ?: 0f)
        val ys = wrapped.flatten().map { it.y }
        val ySpan = (ys.maxOrNull() ?: 0f) - (ys.minOrNull() ?: 0f)
        assertTrue("Multi-line text should span taller height than single line ($ySpan vs $singleSpan)", ySpan > singleSpan)
    }
}
