package com.adskipper.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdDetectorTest {

    private val match = KeywordMatch(
        keyword = "nordvpn",
        normalizedKeyword = "nordvpn",
        normalizedText = "nordvpn",
    )

    @Test
    fun `single frame is not enough`() {
        val detector = AdDetector()
        val result = detector.onFrame(match)

        assertTrue(result.matched)
        assertEquals(1, result.consecutive)
        assertFalse(result.justDetected)
    }

    @Test
    fun `two consecutive frames detect ad`() {
        val detector = AdDetector()
        detector.onFrame(match)
        val second = detector.onFrame(match)

        assertTrue(second.matched)
        assertEquals(2, second.consecutive)
        assertTrue(second.justDetected)
    }

    @Test
    fun `gap resets the counter`() {
        val detector = AdDetector()
        detector.onFrame(match)
        detector.onFrame(null)

        val afterGap = detector.onFrame(match)

        assertEquals(1, afterGap.consecutive)
        assertFalse(afterGap.justDetected)
    }

    @Test
    fun `detection is reported only once while active`() {
        val detector = AdDetector()
        detector.onFrame(match)
        detector.onFrame(match)
        val third = detector.onFrame(match)

        assertTrue(third.matched)
        assertEquals(3, third.consecutive)
        assertFalse(third.justDetected)
    }

    @Test
    fun `reset clears active state`() {
        val detector = AdDetector()
        detector.onFrame(match)
        detector.onFrame(match)
        detector.reset()

        val afterReset = detector.onFrame(match)

        assertFalse(afterReset.justDetected)
        assertEquals(1, afterReset.consecutive)
    }
}
