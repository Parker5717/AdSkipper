package com.adskipper.gesture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.Log
import com.adskipper.data.ProgressBarCalibration
import kotlin.math.roundToInt

/**
 * Жесты TikTok:
 * - tap — пауза/возобновление;
 * - drag — перетаскивание ползунка полосы прогресса с текущей позиции на целевую.
 *
 * Удержание не используется: TikTok перематывается именно перетаскиванием
 * ползунка, а не нажатием на полосу.
 */
class GestureSeeker(private val service: AccessibilityService) {

    fun tap(x: Float, y: Float, onFinished: (Boolean) -> Unit) {
        val path = Path().apply {
            moveTo(x, y)
            // Path не должен быть пустым; 0.5 px не выходит за touch slop.
            lineTo(x + 0.5f, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_MS)
        dispatch(stroke, "tap", onFinished)
    }

    fun drag(
        fromFraction: Float,
        toFraction: Float,
        calibration: ProgressBarCalibration,
        screenWidth: Int,
        screenHeight: Int,
        durationMs: Long = DRAG_MS,
        yFraction: Float? = null,
        onFinished: (Boolean) -> Unit,
    ) {
        if (!calibration.isValid || screenWidth <= 0 || screenHeight <= 0) {
            Log.w(
                TAG,
                "drag rejected: calibration=$calibration screen=${screenWidth}x$screenHeight",
            )
            onFinished(false)
            return
        }

        val y = (yFraction ?: calibration.yFraction) * screenHeight.toFloat()
        val barStart = calibration.startXFraction * screenWidth.toFloat()
        val barEnd = calibration.endXFraction * screenWidth.toFloat()
        val barLength = barEnd - barStart
        val fromX = barStart + barLength * fromFraction.coerceIn(0f, 1f)
        val toX = barStart + barLength * toFraction.coerceIn(0f, 1f)

        Log.i(
            TAG,
            "drag: fromFraction=$fromFraction fromX=${fromX.roundToInt()} " +
                "toX=${toX.roundToInt()} y=${y.roundToInt()} " +
                "screen=${screenWidth}x$screenHeight",
        )

        val path = Path().apply {
            moveTo(fromX, y)
            lineTo(toX, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        dispatch(stroke, "drag", onFinished)
    }

    private fun dispatch(
        stroke: GestureDescription.StrokeDescription,
        label: String,
        onFinished: (Boolean) -> Unit,
    ) {
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()

        val dispatched = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    Log.i(TAG, "$label completed")
                    onFinished(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Log.w(TAG, "$label cancelled")
                    onFinished(false)
                }
            },
            null,
        )

        if (!dispatched) {
            Log.w(TAG, "$label dispatch returned false")
            onFinished(false)
        }
    }

    private companion object {
        const val TAG = "AdSkipper"
        const val TAP_MS = 60L
        const val DRAG_MS = 700L
    }
}
