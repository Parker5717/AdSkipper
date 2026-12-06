package com.adskipper.capture

/**
 * Нормализованная кросс-корреляция (NCC) для сопоставления шаблона баннера
 * с кадром. Вынесена отдельно, чтобы её можно было покрыть JVM-тестами.
 */
internal object BannerNcc {

    fun stats(pixels: IntArray): Pair<Long, Long> {
        var sum = 0L
        var sumSq = 0L
        for (value in pixels) {
            sum += value
            sumSq += value.toLong() * value
        }
        return sum to sumSq
    }

    /**
     * @return NCC в диапазоне [-1, 1]; 1 — полное совпадение.
     */
    fun score(
        frame: IntArray,
        frameWidth: Int,
        template: IntArray,
        templateWidth: Int,
        templateHeight: Int,
        offsetX: Int,
        offsetY: Int,
        templateSum: Long,
        templateSumSq: Long,
    ): Float {
        var sumI = 0L
        var sumI2 = 0L
        var sumIT = 0L
        var templateIndex = 0

        for (y in 0 until templateHeight) {
            var frameIndex = (offsetY + y) * frameWidth + offsetX
            for (x in 0 until templateWidth) {
                val i = frame[frameIndex + x].toLong()
                val t = template[templateIndex++].toLong()
                sumI += i
                sumI2 += i * i
                sumIT += i * t
            }
        }

        val n = templateWidth.toLong() * templateHeight
        val numerator = n * sumIT - sumI * templateSum
        val frameVariance = n * sumI2 - sumI * sumI
        val templateVariance = n * templateSumSq - templateSum * templateSum
        if (frameVariance <= 0L || templateVariance <= 0L) return 0f

        val denominator = kotlin.math.sqrt(
            frameVariance.toDouble() * templateVariance.toDouble(),
        )
        if (denominator <= 0.0) return 0f
        return (numerator / denominator).toFloat()
    }
}
