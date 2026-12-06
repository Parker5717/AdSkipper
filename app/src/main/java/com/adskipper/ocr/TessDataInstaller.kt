package com.adskipper.ocr

import android.content.Context
import android.util.Log
import java.io.File

object TessDataInstaller {

    private const val TAG = "AdSkipper"
    private val DATA_FILES = listOf("eng.traineddata", "rus.traineddata")

    /**
     * Копирует traineddata из assets в filesDir/tesseract/tessdata.
     * Tesseract4Android требует путь, содержащий подкаталог tessdata.
     */
    fun ensureInstalled(context: Context): File {
        val root = File(context.filesDir, "tesseract")
        val tessdata = File(root, "tessdata")
        if (!tessdata.exists() && !tessdata.mkdirs()) {
            Log.e(TAG, "cannot create ${tessdata.absolutePath}")
        }

        for (name in DATA_FILES) {
            val target = File(tessdata, name)
            if (target.length() > 0L) continue

            val assetPath = "tesseract/tessdata/$name"
            context.assets.open(assetPath).use { input ->
                target.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            Log.i(TAG, "installed $name (${target.length()} bytes)")
        }

        return root
    }
}
