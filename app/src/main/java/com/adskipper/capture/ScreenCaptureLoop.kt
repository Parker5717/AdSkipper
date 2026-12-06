package com.adskipper.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import java.util.Locale

/**
 * Этап 4: последовательный цикл takeScreenshot.
 *
 * - один запрос в полёте, следующий планируется после обработки кадра;
 * - downscale 50%;
 * - при ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT интервал увеличивается;
 * - при ERROR_TAKE_SCREENSHOT_SECURE_WINDOW цикл останавливается;
 * - раз в 5 секунд пишет frames/fps/interval/size.
 *
 * AOSP: AccessibilityService.ACCESSIBILITY_TAKE_SCREENSHOT_REQUEST_INTERVAL_TIMES_MS = 333.
 * Сервер отклоняет запрос, если с предыдущего прошло <= 333 мс, поэтому старт с 350 мс.
 */
class ScreenCaptureLoop(
    private val service: AccessibilityService,
    private val onFrame: (Bitmap, Long) -> Unit = { bitmap, _ -> bitmap.recycle() },
) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var running = false
    private var inFlight = false
    private var blockedBySecureWindow = false

    private var frameCount = 0L
    private var startedAt = 0L
    private var lastFrameAt = 0L
    private var windowStart = 0L
    private var windowFrames = 0
    private var lastFrameWidth = 0
    private var lastFrameHeight = 0

    private var intervalMs = INITIAL_INTERVAL_MS
    private var consecutiveFailures = 0
    private var intervalErrors = 0
    private var stableIntervalLogged = false

    fun start() {
        if (running) return
        if (blockedBySecureWindow) {
            Log.w(TAG, "capture start ignored: secure window detected earlier")
            return
        }

        running = true
        frameCount = 0
        startedAt = 0
        lastFrameAt = 0
        windowStart = 0
        windowFrames = 0
        consecutiveFailures = 0
        intervalErrors = 0
        stableIntervalLogged = false
        intervalMs = INITIAL_INTERVAL_MS

        Log.i(TAG, "capture loop started: interval=${intervalMs}ms limit=333ms(AOSP)")
        scheduleNext(0)
    }

    fun stop() {
        if (!running) return
        running = false
        inFlight = false
        mainHandler.removeCallbacksAndMessages(null)
        val seconds = if (startedAt == 0L) 0 else (SystemClock.elapsedRealtime() - startedAt) / 1000
        Log.i(TAG, "capture loop stopped: frames=$frameCount seconds=$seconds")
    }

    fun isBlockedBySecureWindow(): Boolean = blockedBySecureWindow

    private fun scheduleNext(delayMs: Long) {
        if (!running) return
        mainHandler.postDelayed({ captureOnce() }, delayMs)
    }

    private fun captureOnce() {
        if (!running || inFlight) return
        inFlight = true

        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    inFlight = false
                    if (!running) return
                    handleSuccess(screenshot)
                }

                override fun onFailure(errorCode: Int) {
                    inFlight = false
                    if (!running) return
                    handleFailure(errorCode)
                }
            },
        )
    }

    private fun handleSuccess(screenshot: AccessibilityService.ScreenshotResult) {
        val now = SystemClock.elapsedRealtime()
        if (startedAt == 0L) startedAt = now
        if (lastFrameAt == 0L) {
            Log.i(TAG, "first frame captured")
        }
        lastFrameAt = now
        frameCount++
        windowFrames++
        if (windowStart == 0L) windowStart = now
        consecutiveFailures = 0

        if (intervalErrors > 0 && !stableIntervalLogged) {
            stableIntervalLogged = true
            Log.i(
                TAG,
                "capture stable: interval=${intervalMs}ms after $intervalErrors interval errors",
            )
        }

        val bitmap = ScreenshotUtils.toSoftwareBitmap(screenshot)
        if (bitmap != null) {
            val width = (bitmap.width / 2).coerceAtLeast(1)
            val height = (bitmap.height / 2).coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
            bitmap.recycle()

            lastFrameWidth = scaled.width
            lastFrameHeight = scaled.height

            try {
                onFrame(scaled, now)
            } catch (exception: Exception) {
                Log.e(TAG, "onFrame failed", exception)
                scaled.recycle()
            }
        }

        logStats(now)
        scheduleNext(intervalMs)
    }

    private fun handleFailure(errorCode: Int) {
        consecutiveFailures++
        Log.w(
            TAG,
            "capture failed: code=$errorCode interval=${intervalMs}ms failures=$consecutiveFailures",
        )

        when (errorCode) {
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> {
                intervalErrors++
                intervalMs = (intervalMs + INTERVAL_BACKOFF_MS).coerceAtMost(MAX_INTERVAL_MS)
                Log.i(TAG, "screenshot interval too short; backoff to ${intervalMs}ms")
                scheduleNext(intervalMs)
            }

            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> {
                blockedBySecureWindow = true
                Log.e(TAG, "screen is secure (FLAG_SECURE); capture stopped")
                stop()
            }

            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW,
            -> {
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    Log.e(TAG, "capture unavailable repeatedly; stopping")
                    stop()
                } else {
                    scheduleNext(FAILURE_RETRY_MS)
                }
            }

            else -> {
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    Log.e(TAG, "too many capture failures; stopping")
                    stop()
                } else {
                    scheduleNext(FAILURE_RETRY_MS)
                }
            }
        }
    }

    private fun logStats(now: Long) {
        if (windowStart == 0L) return
        val elapsed = now - windowStart
        if (elapsed < LOG_WINDOW_MS) return

        val fps = windowFrames * 1000f / elapsed
        Log.i(
            TAG,
            "capture stats: frames=$frameCount " +
                "fps=${String.format(Locale.US, "%.2f", fps)} " +
                "interval=${intervalMs}ms size=${lastFrameWidth}x${lastFrameHeight}",
        )
        windowFrames = 0
        windowStart = now
    }

    private companion object {
        const val TAG = "AdSkipper"

        const val INITIAL_INTERVAL_MS = 350L
        const val INTERVAL_BACKOFF_MS = 100L
        const val MAX_INTERVAL_MS = 2_000L
        const val FAILURE_RETRY_MS = 1_000L
        const val MAX_CONSECUTIVE_FAILURES = 5
        const val LOG_WINDOW_MS = 5_000L
    }
}
