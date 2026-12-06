package com.adskipper.capture

import android.graphics.Bitmap
import android.util.Log
import com.adskipper.data.ProgressBarCalibration
import kotlin.math.abs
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
    private const val SCAN_RADIUS = 24
    private const val MAX_GAP = 3
    private const val MIN_RUN_PX = 3
    private const val MIN_FILL_RATIO = 0.6f
    private const val START_TOLERANCE = 4
    private const val BRIGHT_THRESHOLD = 180
    private const val ROW_TOLERANCE = 6
    private const val RUN_TOLERANCE = 24
    private const val MIN_AGREEING_ROWS = 2

    /** Позиция ползунка: доля и строка, на которой полоса реально найдена. */
    data class ThumbHit(val fraction: Float, val row: Int)

    /**
     * Кандидат: строка, правый край яркого run и его длина.
     */
    private data class Candidate(val row: Int, val endX: Int, val run: Int)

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
        val candidates = mutableListOf<Candidate>()

        val top = (barY - SCAN_RADIUS).coerceAtLeast(0)
        val bottom = (barY + SCAN_RADIUS).coerceAtMost(height - 1)

        for (y in top..bottom) {
            bitmap.getPixels(rowPixels, 0, width, 0, y, width, 1)

            var firstBright = -1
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
                    if (firstBright < 0) firstBright = x
                    started = true
                    brightCount++
                    runEnd = x
                    gap = 0
                } else if (started) {
                    gap++
                    if (gap > MAX_GAP) break
                }
            }

            if (firstBright < 0 || runEnd < 0) continue

            // Заполненная часть полосы всегда начинается у левого края шкалы.
            // Яркое пятно правее (текст в строке поиска, блик в видео) — не полоса:
            // раньше из него получалась «доля» вида 0.75 и перемотка уезжала
            // в случайное место.
            if (firstBright - xStart > START_TOLERANCE) continue

            val run = runEnd - xStart
            if (run < MIN_RUN_PX) continue
            if (brightCount < run * MIN_FILL_RATIO) continue

            candidates += Candidate(y, runEnd, run)
        }

        val best = candidates.maxByOrNull { it.run }
        if (best == null) {
            if (log) Log.w(TAG, "thumb not found: barY=$barY xRange=$xStart..$xEnd")
            return null
        }

        // Настоящая полоса — тонкая линия в несколько строк, поэтому её правый
        // край подтверждается соседними строками. Одиночная яркая строка —
        // это блик в видео, а не ползунок: по такой «находке» перематывать нельзя.
        val agreeing = candidates.count {
            abs(it.endX - best.endX) <= ROW_TOLERANCE && it.run >= best.run - RUN_TOLERANCE
        }
        if (agreeing < MIN_AGREEING_ROWS) {
            if (log) {
                Log.w(
                    TAG,
                    "thumb rejected: row=${best.row} x=${best.endX} run=${best.run} " +
                        "rows=$agreeing",
                )
            }
            return null
        }

        val fraction = (best.endX - xStart).toFloat() / (xEnd - xStart).toFloat()
        if (log) {
            Log.i(
                TAG,
                "thumb detected: row=${best.row} x=${best.endX} run=${best.run} " +
                    "rows=$agreeing fraction=$fraction",
            )
        }
        return ThumbHit(fraction.coerceIn(0f, 1f), best.row)
    }
}
