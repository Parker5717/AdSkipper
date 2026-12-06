package com.adskipper.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.util.Log

object ScreenshotUtils {

    private const val TAG = "AdSkipper"

    fun toSoftwareBitmap(result: AccessibilityService.ScreenshotResult): Bitmap? {
        val hardwareBuffer = result.hardwareBuffer
        return try {
            val hardware = Bitmap.wrapHardwareBuffer(hardwareBuffer, result.colorSpace)
            val software = hardware?.copy(Bitmap.Config.ARGB_8888, false)
            hardware?.recycle()
            software
        } catch (exception: Exception) {
            Log.e(TAG, "failed to convert screenshot", exception)
            null
        } finally {
            hardwareBuffer.close()
        }
    }
}
