package com.adskipper.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * On-device Tesseract с русским и английским traineddata.
 *
 * TessBaseAPI не потокобезопасен, поэтому распознавание сериализовано Mutex.
 * Кадр перед OCR переводится в grayscale и увеличивается в 1.5 раза.
 */
class TesseractOcrEngine(private val context: Context) : OcrEngine {

    private val mutex = Mutex()
    private var tess: TessBaseAPI? = null
    private var initFailed = false

    override suspend fun recognize(bitmap: Bitmap): OcrFrame = withContext(Dispatchers.Default) {
        mutex.withLock {
            val startedAt = System.nanoTime()
            val api = ensureInitialized()
                ?: return@withLock OcrFrame("", 0, 0)

            val prepared = prepare(bitmap)
            try {
                api.setImage(prepared)
                val text = api.getUTF8Text() ?: ""
                val confidence = api.meanConfidence()
                OcrFrame(
                    text = text,
                    confidence = confidence,
                    elapsedMs = (System.nanoTime() - startedAt) / 1_000_000,
                )
            } catch (exception: Exception) {
                Log.e(TAG, "OCR failed", exception)
                OcrFrame("", 0, (System.nanoTime() - startedAt) / 1_000_000)
            } finally {
                try {
                    api.clear()
                } catch (exception: Exception) {
                    Log.w(TAG, "Tesseract clear failed", exception)
                }
                prepared.recycle()
            }
        }
    }

    private fun ensureInitialized(): TessBaseAPI? {
        tess?.let { return it }
        if (initFailed) return null

        return try {
            val root = TessDataInstaller.ensureInstalled(context)
            val api = TessBaseAPI()
            val initialized = api.init(root.absolutePath, "rus+eng")
            if (!initialized) {
                Log.e(TAG, "Tesseract init failed: path=${root.absolutePath}")
                api.recycle()
                initFailed = true
                null
            } else {
                api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                Log.i(TAG, "Tesseract initialized: rus+eng path=${root.absolutePath}")
                tess = api
                api
            }
        } catch (exception: Exception) {
            Log.e(TAG, "Tesseract init exception", exception)
            initFailed = true
            null
        }
    }

    private fun prepare(source: Bitmap): Bitmap {
        val cropTop = (source.height * OCR_CROP_TOP).toInt()
            .coerceIn(0, source.height - 1)
        val cropBottom = (source.height * OCR_CROP_BOTTOM).toInt()
            .coerceIn(cropTop + 1, source.height)

        val width = (source.width * OCR_SCALE).toInt().coerceAtLeast(1)
        val height = ((cropBottom - cropTop) * OCR_SCALE).toInt().coerceAtLeast(1)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(
                ColorMatrix().apply { setSaturation(0f) },
            )
        }
        canvas.drawBitmap(
            source,
            Rect(0, cropTop, source.width, cropBottom),
            Rect(0, 0, width, height),
            paint,
        )
        return output
    }

    override fun close() {
        tess?.recycle()
        tess = null
    }

    private companion object {
        const val TAG = "AdSkipper"
        const val OCR_SCALE = 1.5f
        const val OCR_CROP_TOP = 0.04f
        const val OCR_CROP_BOTTOM = 0.93f
    }
}
