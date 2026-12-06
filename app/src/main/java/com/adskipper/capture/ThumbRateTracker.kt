package com.adskipper.capture

import java.util.ArrayDeque

/**
 * Оценивает скорость движения ползунка (доля прогресса в секунду) по последним
 * кадрам. Нужна, чтобы перемотать ровно длительность баннера, а не фиксированные 15%.
 */
class ThumbRateTracker {

    private val samples = ArrayDeque<Sample>()

    @Synchronized
    fun add(timestampMs: Long, thumb: Float?) {
        if (thumb == null) {
            samples.clear()
            return
        }
        samples.addLast(Sample(timestampMs, thumb))
        while (samples.size > MAX_SAMPLES) {
            samples.removeFirst()
        }
    }

    @Synchronized
    fun ratePerSecond(): Float? {
        if (samples.size < 3) return null
        val first = samples.first()
        val last = samples.last()
        val seconds = (last.timestampMs - first.timestampMs) / 1000f
        if (seconds < MIN_WINDOW_SECONDS) return null
        val delta = last.thumb - first.thumb
        if (delta <= MIN_DELTA) return null
        return delta / seconds
    }

    @Synchronized
    fun clear() {
        samples.clear()
    }

    private data class Sample(
        val timestampMs: Long,
        val thumb: Float,
    )

    private companion object {
        const val MAX_SAMPLES = 12
        const val MIN_WINDOW_SECONDS = 1.5f
        const val MIN_DELTA = 0.0005f
    }
}
