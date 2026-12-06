package com.adskipper.ocr

import android.graphics.Bitmap

interface OcrEngine {
    suspend fun recognize(bitmap: Bitmap): OcrFrame
    fun close()
}

data class OcrFrame(
    val text: String,
    val confidence: Int,
    val elapsedMs: Long,
)
