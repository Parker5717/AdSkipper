package com.adskipper.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File

data class UserBannerTemplate(
    val name: String,
    val bitmap: Bitmap,
    val x: Int,
    val y: Int,
)

/**
 * Пользовательские шаблоны баннеров, сохранённые через оверлей выделения.
 * Лежат в files/banners: <name>.png + index.txt со строками "name,x,y".
 */
class BannerTemplateStore(private val context: Context) {

    private val directory = File(context.filesDir, "banners")
    private val indexFile = File(directory, "index.txt")

    fun load(): List<UserBannerTemplate> {
        if (!indexFile.exists()) return emptyList()
        val result = mutableListOf<UserBannerTemplate>()
        indexFile.forEachLine { line ->
            val parts = line.split(',')
            if (parts.size != 3) return@forEachLine
            val name = parts[0]
            val x = parts[1].toIntOrNull() ?: return@forEachLine
            val y = parts[2].toIntOrNull() ?: return@forEachLine
            val file = File(directory, "$name.png")
            if (!file.exists()) return@forEachLine
            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return@forEachLine
            result += UserBannerTemplate(name, bitmap, x, y)
        }
        return result
    }

    fun save(name: String, bitmap: Bitmap, x: Int, y: Int) {
        directory.mkdirs()
        val file = File(directory, "$name.png")
        file.outputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        val lines = if (indexFile.exists()) {
            indexFile.readLines().filterNot { it.startsWith("$name,") }
        } else {
            emptyList()
        }
        indexFile.writeText((lines + "$name,$x,$y").joinToString("\n"))
        Log.i(TAG, "banner template saved: $name at ($x,$y) ${bitmap.width}x${bitmap.height}")
    }

    private companion object {
        const val TAG = "AdSkipper"
    }
}
