package com.adskipper.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerNccTest {

    private val frame = IntArray(100) { index ->
        val x = index % 10
        val y = index / 10
        (x * 17 + y * 31 + (x * y) % 13) % 256
    }

    private val templateWidth = 4
    private val templateHeight = 4

    private fun templateAt(offsetX: Int, offsetY: Int): IntArray =
        IntArray(templateWidth * templateHeight) { index ->
            val x = offsetX + index % templateWidth
            val y = offsetY + index / templateWidth
            frame[y * 10 + x]
        }

    private fun score(
        template: IntArray,
        offsetX: Int = 3,
        offsetY: Int = 2,
    ): Float {
        val (sum, sumSq) = BannerNcc.stats(template)
        return BannerNcc.score(
            frame = frame,
            frameWidth = 10,
            template = template,
            templateWidth = templateWidth,
            templateHeight = templateHeight,
            offsetX = offsetX,
            offsetY = offsetY,
            templateSum = sum,
            templateSumSq = sumSq,
        )
    }

    @Test
    fun `identical patch gives one`() {
        assertEquals(1f, score(templateAt(3, 2)), 0.001f)
    }

    @Test
    fun `inverted template gives minus one`() {
        val inverted = templateAt(3, 2).map { 255 - it }.toIntArray()
        assertEquals(-1f, score(inverted), 0.001f)
    }

    @Test
    fun `constant template cannot correlate`() {
        assertEquals(0f, score(IntArray(16) { 42 }), 0.001f)
    }

    @Test
    fun `shifted patch correlates weaker`() {
        val shifted = score(templateAt(3, 2), offsetX = 4, offsetY = 2)
        assertTrue("shifted=$shifted", shifted < 0.95f)
    }

    @Test
    fun `unrelated pattern scores low`() {
        val checker = IntArray(16) { if (it % 2 == 0) 255 else 0 }
        assertTrue(score(checker) < 0.5f)
    }
}
