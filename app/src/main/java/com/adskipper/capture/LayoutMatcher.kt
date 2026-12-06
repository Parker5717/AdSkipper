package com.adskipper.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.util.Locale

/**
 * Общий детектор рекламных карточек одного формата (Multicast, Upgrader,
 * Dotagrade и т.п.): золотая рамка, три панели, круглый логотип, кнопка.
 *
 * Брендовый арт и текст не важны: маска содержит только те рёбра, которые
 * совпадают у нескольких карточек. Новый бренд с той же вёрсткой ловится
 * без отдельного шаблона.
 */
class LayoutMatcher(context: Context) {

    private val mask: BooleanArray = loadMask(context)
    private val frameMask: BooleanArray = BooleanArray(mask.size) { index ->
        val x = index % MASK_WIDTH
        val y = index / MASK_WIDTH
        mask[index] && isFrameBand(x, y)
    }
    private val interiorMask: BooleanArray = BooleanArray(mask.size) { index ->
        mask[index] && !isFrameBand(index % MASK_WIDTH, index / MASK_WIDTH)
    }

    private val frameCount: Int = frameMask.count { it }
    private val interiorCount: Int = interiorMask.count { it }

    val maskPoints: Int
        get() = frameCount + interiorCount

    @Synchronized
    fun score(bitmap: Bitmap): Float {
        if (frameCount == 0) return 0f
        if (bitmap.width != FRAME_WIDTH || bitmap.height != FRAME_HEIGHT) return 0f

        val region = Bitmap.createBitmap(bitmap, CROP_X, CROP_Y, CROP_WIDTH, CROP_HEIGHT)
        val scaled = Bitmap.createScaledBitmap(region, MASK_WIDTH, MASK_HEIGHT, true)
        region.recycle()

        val pixels = IntArray(MASK_WIDTH * MASK_HEIGHT)
        scaled.getPixels(pixels, 0, MASK_WIDTH, 0, 0, MASK_WIDTH, MASK_HEIGHT)
        scaled.recycle()

        val gray = IntArray(pixels.size)
        for (index in pixels.indices) {
            val color = pixels[index]
            val red = (color shr 16) and 0xFF
            val green = (color shr 8) and 0xFF
            val blue = color and 0xFF
            gray[index] = (red * 77 + green * 150 + blue * 29) shr 8
        }

        val edges = BooleanArray(pixels.size)
        for (y in 1 until MASK_HEIGHT - 1) {
            for (x in 1 until MASK_WIDTH - 1) {
                val index = y * MASK_WIDTH + x
                val gradientX = gray[index + 1] - gray[index - 1]
                val gradientY = gray[index + MASK_WIDTH] - gray[index - MASK_WIDTH]
                if (gradientX * gradientX + gradientY * gradientY > EDGE_THRESHOLD_SQ) {
                    edges[index] = true
                }
            }
        }

        var frameCovered = 0
        var interiorCovered = 0
        for (y in 0 until MASK_HEIGHT) {
            for (x in 0 until MASK_WIDTH) {
                val index = y * MASK_WIDTH + x
                if (!mask[index]) continue
                val covered = hasEdgeNear(edges, x, y)
                when {
                    frameMask[index] -> if (covered) frameCovered++
                    interiorMask[index] -> if (covered) interiorCovered++
                }
            }
        }

        val frameScore = frameCovered.toFloat() / frameCount.coerceAtLeast(1)
        val interiorScore = interiorCovered.toFloat() / interiorCount.coerceAtLeast(1)
        if (frameScore >= 0.4f) {
            Log.i(
                TAG,
                "layout frame=${format(frameScore)} interior=${format(interiorScore)}",
            )
        }
        // Одной рамки мало: у игрового UI тоже есть золотые прямоугольники.
        // Требуем ещё и внутреннюю структуру карточки (панели, логотип, кнопку).
        return if (frameScore >= FRAME_THRESHOLD && interiorScore >= INTERIOR_THRESHOLD) {
            frameScore
        } else {
            0f
        }
    }

    private fun isFrameBand(x: Int, y: Int): Boolean =
        x < FRAME_BAND_X || x >= MASK_WIDTH - FRAME_BAND_X ||
            y < FRAME_BAND_Y || y >= MASK_HEIGHT - FRAME_BAND_Y

    private fun hasEdgeNear(edges: BooleanArray, x: Int, y: Int): Boolean {
        for (dy in -SEARCH_RADIUS..SEARCH_RADIUS) {
            val yy = y + dy
            if (yy < 0 || yy >= MASK_HEIGHT) continue
            for (dx in -SEARCH_RADIUS..SEARCH_RADIUS) {
                val xx = x + dx
                if (xx < 0 || xx >= MASK_WIDTH) continue
                if (edges[yy * MASK_WIDTH + xx]) return true
            }
        }
        return false
    }

    private fun loadMask(context: Context): BooleanArray {
        return try {
            val bitmap = context.assets.open(MASK_ASSET).use {
                BitmapFactory.decodeStream(it)
            } ?: return BooleanArray(0)
            val width = bitmap.width
            val height = bitmap.height
            if (width != MASK_WIDTH || height != MASK_HEIGHT) {
                Log.e(TAG, "layout mask size ${width}x$height, expected ${MASK_WIDTH}x$MASK_HEIGHT")
                bitmap.recycle()
                return BooleanArray(0)
            }
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            bitmap.recycle()
            val result = BooleanArray(pixels.size)
            for (index in pixels.indices) {
                val color = pixels[index]
                val red = (color shr 16) and 0xFF
                val green = (color shr 8) and 0xFF
                val blue = color and 0xFF
                result[index] = (red * 77 + green * 150 + blue * 29) shr 8 > 128
            }
            Log.i(TAG, "layout mask loaded: ${width}x$height points=${result.count { it }}")
            result
        } catch (exception: Exception) {
            Log.e(TAG, "layout mask failed: $MASK_ASSET", exception)
            BooleanArray(0)
        }
    }

    private fun format(value: Float): String =
        String.format(Locale.US, "%.3f", value)

    private companion object {
        const val TAG = "AdSkipper"
        const val MASK_ASSET = "banners/layout_edges.png"

        const val FRAME_WIDTH = 540
        const val FRAME_HEIGHT = 1170

        const val CROP_X = 55
        const val CROP_Y = 430
        const val CROP_WIDTH = 425
        const val CROP_HEIGHT = 192

        const val MASK_WIDTH = 400
        const val MASK_HEIGHT = 190

        const val SEARCH_RADIUS = 2
        const val EDGE_THRESHOLD_SQ = 45 * 45
        const val FRAME_BAND_X = 20
        const val FRAME_BAND_Y = 16
        const val FRAME_THRESHOLD = 0.78f
        const val INTERIOR_THRESHOLD = 0.50f
    }
}
