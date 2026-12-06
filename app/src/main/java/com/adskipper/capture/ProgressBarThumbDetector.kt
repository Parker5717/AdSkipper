package com.adskipper.capture

import android.graphics.Bitmap
import android.util.Log
import com.adskipper.data.ProgressBarCalibration
import kotlin.math.roundToInt

/**
 * Ищет заполненную часть полосы прогресса.
 *
 * В отличие от «последнего яркого пикселя» (который цеплял белый текст),
 * здесь для каждой строки ищется непрерывный яркий run, начинающийся
 * у левой границы полосы. Строка с самым длинным run — это полоса,
 * а его правый край — текущий ползунок.
 */
object ProgressBarThumbDetector {

    private const val TAG = "AdSkipper"
    private const val SCAN_RADIUS = 20
    private const val MAX_GAP = 3
    private const val MIN_BRIGHT_PIXELS = 3
    private const val BRIGHT_THRESHOLD = 180

    /** Позиция ползунка: доля и строка, на которой полоса реально найдена. */
    data class ThumbHit(val fraction: Float, val row: Int)

    fun detectFraction(
        bitmap: Bitmap,
        calibration: ProgressBarCalibration,
        log: Boolean = true,
    ): Float? = detect(bitmap, calibration, log)?.fraction

    fun detect(
        bitmap: Bitmap,
        calibration: ProgressBarCalibration,
        log: Boolean = true,
    ): ThumbHit? {
        if (bitmap.width <= 0 || bitmap.height <= 0 || !calibration.isValid) {
            return null
        }

        val width = bitmap.width
        val height = bitmap.height
        val barY = (calibration.yFraction * height).roundToInt().coerceIn(0, height - 1)
        val xStart = (calibration.startXFraction * width).roundToInt().coerceIn(0, width - 1)
        val xEnd = (calibration.endXFraction * width).roundToInt()
            .coerceIn(xStart + 1, width - 1)

        val rowPixels = IntArray(width)
        var bestEndX = -1
        var bestRun = -1
        var bestRow = -1

        val top = (barY - SCAN_RADIUS).coerceAtLeast(0)
        val bottom = (barY + SCAN_RADIUS).coerceAtMost(height - 1)

        for (y in top..bottom) {
            bitmap.getPixels(rowPixels, 0, width, 0, y, width, 1)

            var started = false
            var brightCount = 0
            var gap = 0
            var runEnd = -1

            for (x in xStart..xEnd) {
                val color = rowPixels[x]
                val red = (color shr 16) and 0xFF
                val green = (color shr 8) and 0xFF
                val blue = color and 0xFF

                val bright = red >= BRIGHT_THRESHOLD &&
                    green >= BRIGHT_THRESHOLD &&
                    blue >= BRIGHT_THRESHOLD

                if (bright) {
                    started = true
                    brightCount++
                    runEnd = x
                    gap = 0
                } else if (started) {
                    gap++
                    if (gap > MAX_GAP) break
                }
            }

            if (runEnd >= xStart && brightCount >= MIN_BRIGHT_PIXELS) {
                val run = runEnd - xStart
                if (run > bestRun) {
                    bestRun = run
                    bestEndX = runEnd
                    bestRow = y
                }
            }
        }

        if (bestEndX < 0) {
            if (log) Log.w(TAG, "thumb not found: barY=$barY xRange=$xStart..$xEnd")
            return null
        }

        val fraction = (bestEndX - xStart).toFloat() / (xEnd - xStart).toFloat()
        if (log) {
            Log.i(
                TAG,
                "thumb detected: row=$bestRow x=$bestEndX run=$bestRun fraction=$fraction",
            )
        }
        return ThumbHit(fraction.coerceIn(0f, 1f), bestRow)
    }
}
