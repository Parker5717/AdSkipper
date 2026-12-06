package com.adskipper.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import com.adskipper.R
import com.adskipper.capture.BannerMatcher
import com.adskipper.capture.ProgressBarThumbDetector
import com.adskipper.capture.ScreenCaptureLoop
import com.adskipper.capture.ScreenshotUtils
import com.adskipper.capture.ThumbRateTracker
import com.adskipper.data.AdSkipperSettings
import com.adskipper.data.ProgressBarCalibration
import com.adskipper.data.SettingsRepository
import com.adskipper.gesture.GestureSeeker
import com.adskipper.notifications.BannerButtonNotifier
import com.adskipper.ocr.AdDetection
import com.adskipper.ocr.AdDetector
import com.adskipper.ocr.KeywordMatcher
import com.adskipper.ocr.OcrFrame
import com.adskipper.ocr.TesseractOcrEngine
import com.adskipper.seek.SeekController
import com.adskipper.seek.SeekResult
import com.adskipper.ui.banner.BannerCaptureOverlay
import com.adskipper.ui.calibration.CalibrationOverlay
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * AccessibilityService AdSkipper.
 *
 * Этап 2: определение "TikTok на переднем плане" по стеку окон с debounce.
 * Этап 3: overlay калибровки полосы прогресса и тестовая перемотка на 50%.
 */
class AdSkipperAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var settingsRepository: SettingsRepository
    private var currentSettings = AdSkipperSettings()
    private var autoStartEnabled = true

    private var foregroundJob: Job? = null
    private var videoSignalJob: Job? = null
    private var pendingEventPackage: String? = null

    private var currentTikTokPackage: String? = null
    private var currentOverlayPackage: String? = null
    private var bannerCaptureActive = false
    private var bannerCaptureStartedAt = 0L
    private var bannerNotificationShown = false
    private var lastLoggedAppPackage: String? = null
    private var lastVideoSignalAt = 0L

    private var calibrationOverlay: CalibrationOverlay? = null
    private var pendingCalibration = false
    private var screenshotInProgress = false
    private var screenshotRetryCount = 0
    private var seekTestInProgress = false

    private val captureLoop by lazy {
        ScreenCaptureLoop(this) { bitmap, timestamp -> onFrameCaptured(bitmap, timestamp) }
    }

    private val ocrScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ocrBusy = AtomicBoolean(false)
    private var ocrEngine: TesseractOcrEngine? = null
    private val adDetector = AdDetector()
    private val visualAdDetector = AdDetector(initialConsecutiveFrames = 1)

    private var ocrProcessed = 0
    private var ocrDropped = 0
    private var ocrTotalMs = 0L
    private var lastOcrStatsAt = 0L

    private var seekControllerRunning = false
    private var lastSeekAt = 0L
    private var seekAttempts = 0
    private var lastBannerSkipAt = 0L

    private val gestureSeeker by lazy { GestureSeeker(this) }
    private val bannerMatcher by lazy { BannerMatcher(applicationContext) }
    private val bannerCapture by lazy { BannerCaptureOverlay(this, bannerMatcher) }
    private val thumbRateTracker = ThumbRateTracker()
    private val windowManager: WindowManager? by lazy {
        getSystemService(WindowManager::class.java)
    }

    private val calibrationTimeout = Runnable {
        if (pendingCalibration) {
            pendingCalibration = false
            Log.w(TAG, "calibration timeout: TikTok did not come to foreground")
            Toast.makeText(
                this,
                R.string.calibration_tiktok_open_failed,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val imePackages: Set<String> by lazy {
        getSystemService(InputMethodManager::class.java)
            ?.enabledInputMethodList
            ?.map { it.packageName }
            ?.toSet()
            .orEmpty()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInstance = this
        settingsRepository = SettingsRepository(applicationContext)
        Log.i(TAG, "service connected")

        serviceScope.launch {
            runCatching { settingsRepository.pruneGenericKeywords() }
        }

        serviceScope.launch {
            var firstEmission = true
            settingsRepository.settingsFlow.collect { settings ->
                val previous = currentSettings
                currentSettings = settings
                autoStartEnabled = settings.autoStartEnabled
                adDetector.setRequiredConsecutiveFrames(settings.requiredConsecutiveFrames)
                syncBannerButtonNotification(settings.bannerCaptureButtonEnabled)

                if (firstEmission) {
                    firstEmission = false
                    Log.i(
                        TAG,
                        "settings loaded: autostart=$autoStartEnabled " +
                            "detection=${settings.detectionEnabled} " +
                            "keywords=${settings.keywords.size} " +
                            "excluded=${settings.excludedKeywords.size} " +
                            "frames=${settings.requiredConsecutiveFrames} " +
                            "ignoreHashtags=${settings.ignoreHashtags} " +
                            "calibration=${settings.verticalCalibration}",
                    )
                    scheduleForegroundEvaluation(null)
                } else {
                    if (previous.autoStartEnabled != settings.autoStartEnabled) {
                        Log.i(TAG, "autostart changed: $autoStartEnabled")
                        if (autoStartEnabled) {
                            maybeStartCaptureLoop()
                        } else {
                            captureLoop.stop()
                        }
                    }
                    if (previous.detectionEnabled != settings.detectionEnabled) {
                        Log.i(TAG, "detection changed: ${settings.detectionEnabled}")
                        if (settings.detectionEnabled) {
                            maybeStartCaptureLoop()
                        } else {
                            captureLoop.stop()
                            adDetector.reset()
                            visualAdDetector.reset()
                        }
                    }
                    if (previous.bannerCaptureButtonEnabled != settings.bannerCaptureButtonEnabled) {
                        Log.i(TAG, "banner button: ${settings.bannerCaptureButtonEnabled}")
                        if (settings.bannerCaptureButtonEnabled &&
                            currentTikTokPackage != null &&
                            !seekControllerRunning &&
                            calibrationOverlay == null
                        ) {
                            bannerCapture.showButton()
                        } else {
                            bannerCapture.hide()
                        }
                    }
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString()

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                scheduleForegroundEvaluation(packageName)
            }

            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (packageName != null && packageName in TIKTOK_PACKAGES) {
                    if (!seekControllerRunning) {
                        // Пользователь листнул видео — счётчик попыток начинается заново.
                        seekAttempts = 0
                        lastBannerSkipAt = 0L
                        visualAdDetector.reset()
                    }
                    scheduleVideoSignal("scroll ${shortClassName(event.className)}")
                }
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val isSubtreeChange =
                    (event.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) != 0
                if (isSubtreeChange && packageName != null && packageName in TIKTOK_PACKAGES) {
                    scheduleVideoSignal("content ${shortClassName(event.className)}")
                }
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "service interrupted")
    }

    override fun onDestroy() {
        Log.i(TAG, "service destroyed")
        bannerCapture.hide()
        captureLoop.stop()
        ocrScope.cancel()
        ocrEngine?.close()
        ocrEngine = null
        hideCalibrationOverlay()
        mainHandler.removeCallbacksAndMessages(null)
        pendingCalibration = false
        seekTestInProgress = false
        seekControllerRunning = false
        seekAttempts = 0
        lastBannerSkipAt = 0L
        adDetector.reset()
        visualAdDetector.reset()
        if (serviceInstance === this) {
            serviceInstance = null
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    /**
     * Снимок экрана для инструмента разметки баннера.
     */
    fun captureForBanner(callback: (Bitmap?) -> Unit) {
        captureLoop.stop()
        captureForBannerAttempt(0, callback)
    }

    private fun captureForBannerAttempt(attempt: Int, callback: (Bitmap?) -> Unit) {
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    callback(ScreenshotUtils.toSoftwareBitmap(screenshot))
                }

                override fun onFailure(errorCode: Int) {
                    Log.w(TAG, "banner capture failed: code=$errorCode")
                    if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT &&
                        attempt < 2
                    ) {
                        mainHandler.postDelayed(
                            { captureForBannerAttempt(attempt + 1, callback) },
                            400,
                        )
                    } else {
                        callback(null)
                    }
                }
            },
        )
    }

    /**
     * Пользователь выключил кнопку разметки прямо из уведомления.
     */
    fun onBannerButtonDisabled() {
        mainHandler.post {
            bannerCapture.hide()
            bannerNotificationShown = false
            BannerButtonNotifier.hide(this)
        }
    }

    /** Уведомление живёт ровно столько, сколько включена кнопка ◎. */
    private fun syncBannerButtonNotification(enabled: Boolean) {
        if (enabled == bannerNotificationShown) return
        bannerNotificationShown = enabled
        if (enabled) {
            BannerButtonNotifier.show(this)
        } else {
            BannerButtonNotifier.hide(this)
        }
    }

    fun resumeAfterBannerCapture() {
        bannerCaptureActive = false
        bannerCaptureStartedAt = 0L
        Log.i(TAG, "banner capture: detection resumed")
        mainHandler.postDelayed({ maybeStartCaptureLoop() }, 300)
    }

    /**
     * Пользователь нажал разметку баннера: детекция и перемотка должны молчать,
     * пока он выбирает область и пока идёт серия кадров. Иначе автопропуск
     * сработает прямо во время разметки и уведёт видео.
     */
    fun beginBannerCapture() {
        bannerCaptureActive = true
        bannerCaptureStartedAt = SystemClock.elapsedRealtime()
        captureLoop.stop()
        visualAdDetector.reset()
        bannerMatcher.resetLayoutStreak()
        Log.i(TAG, "banner capture: detection paused")
    }

    /**
     * Серия кадров для разметки анимированной вставки.
     *
     * Если видео стоит на паузе, приложение само снимает её: на паузе все кадры
     * одинаковые, и накрыть анимацию нечем. Признак паузы — два подряд снимка
     * совпадают. Если паузу распознать не удалось, но серия всё равно вышла
     * из одинаковых кадров, приложение снимает паузу и повторяет съёмку.
     */
    fun captureBannerBurst(count: Int, callback: (List<Bitmap>) -> Unit) {
        captureLoop.stop()
        captureBurstProbe(count, retried = false, callback)
    }

    private fun captureBurstProbe(
        count: Int,
        retried: Boolean,
        callback: (List<Bitmap>) -> Unit,
    ) {
        captureFrameOnce { first ->
            if (first == null) {
                callback(emptyList())
                return@captureFrameOnce
            }
            mainHandler.postDelayed({
                captureFrameOnce { second ->
                    val paused = second != null && isNearlyIdentical(first, second)
                    second?.recycle()
                    first.recycle()

                    if (paused) {
                        Log.i(TAG, "burst: video is paused, resuming before capture")
                        resumeVideoThen {
                            collectBurst(count) { frames ->
                                finishBurst(frames, count, retried, callback)
                            }
                        }
                    } else {
                        collectBurst(count) { frames ->
                            finishBurst(frames, count, retried, callback)
                        }
                    }
                }
            }, BURST_PROBE_MS)
        }
    }

    /** Серия вышла одинаковой — значит пауза всё-таки была: снимаем и повторяем. */
    private fun finishBurst(
        frames: List<Bitmap>,
        count: Int,
        retried: Boolean,
        callback: (List<Bitmap>) -> Unit,
    ) {
        if (!retried && frames.size >= 2 && isNearlyIdentical(frames.first(), frames.last())) {
            Log.i(TAG, "burst: frames did not change, resuming video and shooting again")
            frames.forEach { it.recycle() }
            resumeVideoThen { captureBurstProbe(count, retried = true, callback) }
            return
        }
        callback(frames)
    }

    private fun resumeVideoThen(action: () -> Unit) {
        val bounds = windowManager?.currentWindowMetrics?.bounds
        if (bounds == null) {
            action()
            return
        }
        gestureSeeker.tap(bounds.width() * 0.5f, bounds.height() * 0.35f) {
            mainHandler.postDelayed(action, BURST_RESUME_DELAY_MS)
        }
    }

    private fun collectBurst(count: Int, callback: (List<Bitmap>) -> Unit) {
        val frames = mutableListOf<Bitmap>()

        fun step() {
            if (frames.size >= count) {
                callback(frames)
                return
            }
            captureFrameOnce { bitmap ->
                if (bitmap != null) frames += bitmap
                mainHandler.postDelayed({ step() }, BURST_INTERVAL_MS)
            }
        }
        step()
    }

    private fun captureFrameOnce(attempt: Int = 0, callback: (Bitmap?) -> Unit) {
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    callback(ScreenshotUtils.toSoftwareBitmap(screenshot))
                }

                override fun onFailure(errorCode: Int) {
                    if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT &&
                        attempt < 3
                    ) {
                        mainHandler.postDelayed({ captureFrameOnce(attempt + 1, callback) }, 380)
                    } else {
                        Log.w(TAG, "burst frame failed: code=$errorCode")
                        callback(null)
                    }
                }
            },
        )
    }

    /** Совпадают ли два снимка: грубая выборка по сетке пикселей. */
    private fun isNearlyIdentical(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        val stride = 24
        var different = 0
        var total = 0
        var y = 0
        while (y < a.height) {
            var x = 0
            while (x < a.width) {
                val pa = a.getPixel(x, y)
                val pb = b.getPixel(x, y)
                val delta = kotlin.math.abs(((pa shr 16) and 0xFF) - ((pb shr 16) and 0xFF)) +
                    kotlin.math.abs(((pa shr 8) and 0xFF) - ((pb shr 8) and 0xFF)) +
                    kotlin.math.abs((pa and 0xFF) - (pb and 0xFF))
                if (delta > 24) different++
                total++
                x += stride
            }
            y += stride
        }
        return total > 0 && different.toFloat() / total < STATIC_FRAME_RATIO
    }

    /**
     * Пользователь сохранил новый шаблон баннера: сбрасываем лимиты,
     * чтобы следующий кадр с этим баннером сразу перемотался.
     */
    fun onBannerTemplateSaved() {
        seekAttempts = 0
        lastBannerSkipAt = 0L
        visualAdDetector.reset()
        Log.i(TAG, "banner template saved: seek limits reset")
    }

    /**
     * Вызывается из MainActivity: пользователь нажал "Калибровать", Activity
     * сейчас же откроет TikTok. Overlay покажется, когда TikTok станет foreground.
     */
    fun expectTikTokForCalibration() {
        if (calibrationOverlay != null) return
        pendingCalibration = true
        mainHandler.removeCallbacks(calibrationTimeout)
        mainHandler.postDelayed(calibrationTimeout, CALIBRATION_LAUNCH_TIMEOUT_MS)
        Log.i(TAG, "waiting for TikTok to show calibration overlay")
    }

    private fun beginSeekTest(calibration: ProgressBarCalibration) {
        seekTestInProgress = true
        captureLoop.stop()

        if (!calibration.isValid) {
            Toast.makeText(this, R.string.seek_not_calibrated, Toast.LENGTH_LONG).show()
            finishSeekTest()
            return
        }
        if (currentTikTokPackage == null) {
            Toast.makeText(this, R.string.seek_tiktok_not_foreground, Toast.LENGTH_LONG).show()
            finishSeekTest()
            return
        }

        val bounds = windowManager?.currentWindowMetrics?.bounds
        if (bounds == null) {
            Toast.makeText(this, R.string.seek_failed, Toast.LENGTH_LONG).show()
            finishSeekTest()
            return
        }

        screenshotRetryCount = 0
        val tapX = bounds.width() * 0.5f
        val tapY = bounds.height() * 0.35f

        Log.i(TAG, "seek test: pausing TikTok")
        gestureSeeker.tap(tapX, tapY) { tapOk ->
            if (!tapOk) {
                Toast.makeText(this, R.string.seek_failed, Toast.LENGTH_LONG).show()
                finishSeekTest()
            } else {
                mainHandler.postDelayed(
                    { captureFrameForSeek(calibration, bounds) },
                    PAUSE_SETTLE_MS,
                )
            }
        }
    }

    private fun captureFrameForSeek(calibration: ProgressBarCalibration, bounds: Rect) {
        if (screenshotInProgress) return
        screenshotInProgress = true
        Log.i(TAG, "seek test: taking screenshot")

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    screenshotInProgress = false
                    screenshotRetryCount = 0
                    handleScreenshot(screenshot, calibration, bounds)
                }

                override fun onFailure(errorCode: Int) {
                    screenshotInProgress = false
                    Log.w(TAG, "takeScreenshot failed: code=$errorCode")

                    if (errorCode ==
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT &&
                        screenshotRetryCount < MAX_SCREENSHOT_RETRIES
                    ) {
                        screenshotRetryCount++
                        mainHandler.postDelayed(
                            { captureFrameForSeek(calibration, bounds) },
                            SCREENSHOT_RETRY_MS,
                        )
                    } else {
                        Toast.makeText(
                            this@AdSkipperAccessibilityService,
                            R.string.seek_screenshot_failed,
                            Toast.LENGTH_LONG,
                        ).show()
                        finishSeekTest()
                    }
                }
            },
        )
    }

    private fun handleScreenshot(
        screenshot: AccessibilityService.ScreenshotResult,
        calibration: ProgressBarCalibration,
        bounds: Rect,
    ) {
        val bitmap = ScreenshotUtils.toSoftwareBitmap(screenshot)
        if (bitmap == null) {
            Toast.makeText(this, R.string.seek_screenshot_failed, Toast.LENGTH_LONG).show()
            finishSeekTest()
            return
        }

        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width / 2).coerceAtLeast(1),
            (bitmap.height / 2).coerceAtLeast(1),
            true,
        )
        bitmap.recycle()

        val fraction = ProgressBarThumbDetector.detectFraction(scaled, calibration)
        scaled.recycle()

        if (fraction == null) {
            resumeAfterFailedSeek(bounds)
            Toast.makeText(this, R.string.seek_thumb_not_found, Toast.LENGTH_LONG).show()
            finishSeekTest()
            return
        }

        val thumbX = (calibration.startXFraction +
            (calibration.endXFraction - calibration.startXFraction) * fraction) *
            bounds.width()

        if (thumbX < bounds.width() * EDGE_SAFE_FRACTION) {
            Log.w(TAG, "seek test: thumb too close to edge, x=$thumbX")
            resumeAfterFailedSeek(bounds)
            Toast.makeText(this, R.string.seek_thumb_at_edge, Toast.LENGTH_LONG).show()
            finishSeekTest()
            return
        }

        if (currentTikTokPackage == null) {
            Toast.makeText(this, R.string.seek_tiktok_not_foreground, Toast.LENGTH_LONG).show()
            finishSeekTest()
            return
        }

        Log.i(TAG, "seek test: thumb fraction=$fraction thumbX=$thumbX")
        gestureSeeker.drag(
            fromFraction = fraction,
            toFraction = 0.5f,
            calibration = calibration,
            screenWidth = bounds.width(),
            screenHeight = bounds.height(),
        ) { success ->
            Toast.makeText(
                this,
                if (success) R.string.seek_test_completed else R.string.seek_test_cancelled,
                Toast.LENGTH_LONG,
            ).show()
            finishSeekTest()
        }
    }

    private fun finishSeekTest() {
        seekTestInProgress = false
        mainHandler.postDelayed(
            { maybeStartCaptureLoop() },
            CAPTURE_RESUME_DELAY_MS,
        )
    }

    private fun resumeAfterFailedSeek(bounds: Rect) {
        gestureSeeker.tap(bounds.width() * 0.5f, bounds.height() * 0.35f) { }
    }

    private fun maybeStartCaptureLoop() {
        if (seekTestInProgress) return
        if (seekControllerRunning) return
        if (isBannerCaptureActive()) return
        if (!autoStartEnabled) return
        if (!currentSettings.detectionEnabled) return
        if (currentTikTokPackage == null) return
        if (currentOverlayPackage != null) return
        if (calibrationOverlay != null) return
        if (captureLoop.isBlockedBySecureWindow()) return
        captureLoop.start()
    }

    /** Флаг разметки, который сам снимается, если инструмент почему-то завис. */
    private fun isBannerCaptureActive(): Boolean {
        if (!bannerCaptureActive) return false
        if (SystemClock.elapsedRealtime() - bannerCaptureStartedAt < BANNER_CAPTURE_TIMEOUT_MS) {
            return true
        }
        Log.w(TAG, "banner capture: stuck for too long, resuming detection")
        bannerCaptureActive = false
        bannerCaptureStartedAt = 0L
        return false
    }

    private fun onFrameCaptured(bitmap: Bitmap, timestamp: Long) {
        if (!currentSettings.detectionEnabled) {
            bitmap.recycle()
            return
        }

        val settings = currentSettings
        val calibration = settings.verticalCalibration

        val frameThumb = calibration?.let {
            ProgressBarThumbDetector.detectFraction(bitmap, it, log = false)
        }
        thumbRateTracker.add(timestamp, frameThumb)

        // Визуальный детектор не ждёт OCR: он работает на каждом кадре.
        val banner = try {
            bannerMatcher.match(bitmap)
        } catch (exception: Exception) {
            Log.e(TAG, "banner match failed", exception)
            null
        }

        if (banner != null) {
            val visualDetection = visualAdDetector.onFrame(null, banner)
            if (visualDetection.justDetected) {
                val thumbFraction = frameThumb
                Log.i(
                    TAG,
                    "VISUAL DETECTED: banner=${banner.name} score=${banner.score}",
                )
                mainHandler.post {
                    serviceScope.launch { settingsRepository.recordAdDetected() }
                    maybeStartSeek(visualDetection, thumbFraction)
                }
            }
        } else {
            visualAdDetector.reset()
        }

        if (!ocrBusy.compareAndSet(false, true)) {
            ocrDropped++
            bitmap.recycle()
            return
        }

        val keywords = settings.keywords
        val engine = ocrEngine ?: TesseractOcrEngine(applicationContext).also {
            ocrEngine = it
        }

        ocrScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                val thumbFraction = calibration?.let {
                    ProgressBarThumbDetector.detectFraction(bitmap, it)
                }

                val frame = engine.recognize(bitmap)
                val match = KeywordMatcher.findMatch(
                    text = frame.text,
                    keywords = keywords,
                    excludedKeywords = settings.excludedKeywords,
                    ignoreHashtags = settings.ignoreHashtags,
                )
                val detection = adDetector.onFrame(match)

                ocrProcessed++
                ocrTotalMs += SystemClock.elapsedRealtime() - startedAt
                logOcrFrame(timestamp, thumbFraction, frame, detection)

                if (detection.justDetected) {
                    Log.i(
                        TAG,
                        "AD DETECTED: keyword=${detection.match?.keyword} " +
                            "text=\"${frame.text.replace('\n', ' ').take(200)}\"",
                    )
                    mainHandler.post {
                        serviceScope.launch { settingsRepository.recordAdDetected() }
                        maybeStartSeek(detection, thumbFraction)
                    }
                }
            } catch (exception: Exception) {
                Log.e(TAG, "OCR frame failed", exception)
            } finally {
                bitmap.recycle()
                ocrBusy.set(false)
            }
        }
    }

    private fun logOcrFrame(
        timestamp: Long,
        thumbFraction: Float?,
        frame: OcrFrame,
        detection: AdDetection,
    ) {
        val text = frame.text.replace('\n', ' ').trim().take(200)
        Log.i(
            TAG,
            "OCR: ts=$timestamp conf=${frame.confidence} ms=${frame.elapsedMs} " +
                "thumb=${thumbFraction ?: "-"} match=${detection.match?.keyword ?: "-"} " +
                "banner=${detection.banner?.name ?: "-"}:${detection.banner?.score ?: "-"} " +
                "consecutive=${detection.consecutive} text=\"$text\"",
        )
        logOcrStats()
    }

    private fun logOcrStats() {
        val now = SystemClock.elapsedRealtime()
        if (lastOcrStatsAt == 0L) {
            lastOcrStatsAt = now
            return
        }
        if (now - lastOcrStatsAt < OCR_STATS_WINDOW_MS) return

        val averageMs = if (ocrProcessed > 0) ocrTotalMs / ocrProcessed else 0
        Log.i(TAG, "OCR stats: processed=$ocrProcessed dropped=$ocrDropped avgMs=$averageMs")
        lastOcrStatsAt = now
    }

    private fun maybeStartSeek(detection: AdDetection, thumbFraction: Float?) {
        if (!autoStartEnabled) return
        if (!currentSettings.detectionEnabled) return
        if (seekControllerRunning) return
        if (seekTestInProgress) return
        if (calibrationOverlay != null) return
        if (isBannerCaptureActive()) {
            Log.i(TAG, "SEEK skipped: banner capture active")
            return
        }
        if (detection.banner != null && detection.match == null &&
            SystemClock.elapsedRealtime() - lastBannerSkipAt < BANNER_REPEAT_SUPPRESS_MS
        ) {
            Log.i(TAG, "SEEK skipped: banner repeat suppressed")
            return
        }

        if (SystemClock.elapsedRealtime() - lastSeekAt < SEEK_COOLDOWN_MS) {
            Log.i(TAG, "SEEK skipped: cooldown")
            return
        }
        if (seekAttempts >= MAX_SEEKS_PER_VIDEO) {
            Log.i(TAG, "SEEK skipped: max attempts per video")
            return
        }

        val settings = currentSettings
        val calibration = settings.verticalCalibration
        if (calibration == null) {
            Log.w(TAG, "SEEK skipped: no calibration")
            return
        }
        val bounds = windowManager?.currentWindowMetrics?.bounds ?: return
        val engine = ocrEngine ?: TesseractOcrEngine(applicationContext).also {
            ocrEngine = it
        }
        val thumbRate = thumbRateTracker.ratePerSecond()
        thumbRateTracker.clear()

        seekAttempts++
        seekControllerRunning = true
        bannerCapture.hide()
        captureLoop.stop()
        serviceScope.launch { settingsRepository.recordSeekStarted() }

        Log.i(
            TAG,
            "SEEK start: keyword=${detection.match?.keyword} " +
                "banner=${detection.banner?.name ?: "-"} " +
                "attempt=$seekAttempts thumb=$thumbFraction " +
                "thumbRate=$thumbRate",
        )

        serviceScope.launch {
            val controller = SeekController(
                service = this@AdSkipperAccessibilityService,
                gestureSeeker = gestureSeeker,
                ocrEngine = engine,
                bannerMatcher = bannerMatcher,
            )
            val bannerOnly = detection.banner != null && detection.match == null
            Log.i(TAG, "SEEK mode: ${if (bannerOnly) "fast-banner" else "keyword"}")

            val result = try {
                if (bannerOnly) {
                    controller.skipBanner(
                        calibration = calibration,
                        keywords = settings.keywords,
                        excludedKeywords = settings.excludedKeywords,
                        ignoreHashtags = settings.ignoreHashtags,
                        stepFraction = settings.seekStep,
                        initialThumb = thumbFraction,
                        thumbRatePerSecond = thumbRate,
                        screenWidth = bounds.width(),
                        screenHeight = bounds.height(),
                    )
                } else {
                    controller.run(
                        calibration = calibration,
                        keywords = settings.keywords,
                        excludedKeywords = settings.excludedKeywords,
                        ignoreHashtags = settings.ignoreHashtags,
                        stepFraction = settings.seekStep,
                        screenWidth = bounds.width(),
                        screenHeight = bounds.height(),
                    )
                }
            } catch (exception: Exception) {
                Log.e(TAG, "SEEK crashed", exception)
                SeekResult(
                    success = false,
                    endFraction = null,
                    probes = 0,
                    keyword = detection.match?.keyword,
                    text = "",
                    reason = "exception: ${exception.message}",
                )
            }

            lastSeekAt = SystemClock.elapsedRealtime()
            seekControllerRunning = false
            if (result.success && detection.banner != null && detection.match == null) {
                lastBannerSkipAt = SystemClock.elapsedRealtime()
                Log.i(TAG, "banner skipped; repeat suppressed for ${BANNER_REPEAT_SUPPRESS_MS}ms")
            }
            settingsRepository.recordSeekResult(
                success = result.success,
                endFraction = result.endFraction,
                probes = result.probes,
            )

            Log.i(
                TAG,
                "SEEK result: success=${result.success} end=${result.endFraction} " +
                    "probes=${result.probes} " +
                    "keyword=${result.keyword ?: detection.match?.keyword} " +
                    "reason=${result.reason}",
            )
            if (result.success && result.endFraction != null) {
                val end = result.endFraction
                Log.i(
                    TAG,
                    "SEEK ad end: ${end * 100f}% " +
                        "keyword=${result.keyword ?: detection.match?.keyword} " +
                        "text=\"${result.text.replace('\n', ' ').take(160)}\"",
                )
            }

            if (currentTikTokPackage != null && currentSettings.bannerCaptureButtonEnabled) {
                bannerCapture.showButton()
            }
            mainHandler.postDelayed(
                { maybeStartCaptureLoop() },
                CAPTURE_RESUME_DELAY_MS,
            )
        }
    }

    private fun scheduleForegroundEvaluation(packageName: String?) {
        pendingEventPackage = packageName
        foregroundJob?.cancel()
        foregroundJob = serviceScope.launch {
            delay(FOREGROUND_DEBOUNCE_MS)
            evaluateForeground(pendingEventPackage)
        }
    }

    private fun evaluateForeground(fallbackPackage: String?) {
        val windowList = windows
        val activeWindow = windowList?.firstOrNull { it.isActive }
        val activeType = activeWindow?.type
        val activePackage = activeWindow?.root?.packageName?.toString()

        val topAppWindow = windowList?.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION
        }
        val topAppPackage = topAppWindow?.root?.packageName?.toString()

        val isOverlay = activeType == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
            activeType == AccessibilityWindowInfo.TYPE_SYSTEM ||
            activeType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY

        if (isOverlay) {
            val appPackage = topAppPackage
                ?: fallbackPackage?.takeUnless { isKnownSystemPackage(it) }
            val overlayPackage = activePackage
                ?: fallbackPackage?.takeIf { isKnownSystemPackage(it) }
            updateForeground(appPackage, overlayPackage, activeType)
            return
        }

        if (activeType == AccessibilityWindowInfo.TYPE_APPLICATION) {
            val appPackage = activePackage ?: fallbackPackage
            updateForeground(appPackage, null, activeType)
            return
        }

        val appPackage = topAppPackage
            ?: fallbackPackage?.takeUnless { isKnownSystemPackage(it) }
        val overlayPackage = fallbackPackage?.takeIf { isKnownSystemPackage(it) }
        updateForeground(appPackage, overlayPackage, activeType)
    }

    private fun updateForeground(
        appPackage: String?,
        overlayPackage: String?,
        topWindowType: Int?,
    ) {
        if (appPackage == null) {
            if (overlayPackage != null) {
                captureLoop.stop()
            }
            Log.d(TAG, "foreground unknown (overlay=${overlayPackage ?: "-"}, windowType=$topWindowType)")
            return
        }

        if (appPackage in TIKTOK_PACKAGES) {
            if (currentTikTokPackage != appPackage) {
                currentTikTokPackage = appPackage
                currentOverlayPackage = null
                lastVideoSignalAt = 0L
                adDetector.reset()
                visualAdDetector.reset()
                if (!seekControllerRunning) {
                    seekAttempts = 0
                    lastBannerSkipAt = 0L
                }
                if (currentSettings.bannerCaptureButtonEnabled) {
                    bannerCapture.showButton()
                } else {
                    bannerCapture.hide()
                }
                val suffix =
                    if (autoStartEnabled) "" else " (autostart disabled, detector not started)"
                Log.i(TAG, "TikTok foreground: $appPackage$suffix")

                if (pendingCalibration) {
                    pendingCalibration = false
                    mainHandler.removeCallbacks(calibrationTimeout)
                    mainHandler.postDelayed({
                        if (currentTikTokPackage != null) {
                            showCalibrationOverlay()
                        }
                    }, CALIBRATION_SHOW_DELAY_MS)
                }
            }

            if (overlayPackage != null && overlayPackage != currentOverlayPackage) {
                currentOverlayPackage = overlayPackage
                Log.i(TAG, "overlay over TikTok: $overlayPackage (windowType=$topWindowType)")
            } else if (overlayPackage == null && currentOverlayPackage != null) {
                Log.i(TAG, "overlay closed: $currentOverlayPackage")
                currentOverlayPackage = null
            }

            if (overlayPackage == null) {
                maybeStartCaptureLoop()
            } else {
                captureLoop.stop()
            }
        } else {
            currentOverlayPackage = null
            captureLoop.stop()
            // Не скрываем overlay, если "чужим" пакетом оказался сам AdSkipper
            // (root окна accessibility overlay иногда отдаёт наш пакет).
            if (calibrationOverlay != null && appPackage != packageName) {
                hideCalibrationOverlay()
            }
            if (currentTikTokPackage != null) {
                Log.i(TAG, "TikTok background: $currentTikTokPackage -> $appPackage")
                currentTikTokPackage = null
                lastVideoSignalAt = 0L
                adDetector.reset()
                visualAdDetector.reset()
                seekAttempts = 0
                lastBannerSkipAt = 0L
                bannerCapture.hide()
            } else if (lastLoggedAppPackage != appPackage) {
                Log.d(TAG, "foreground app: $appPackage")
            }
            lastLoggedAppPackage = appPackage
        }
    }

    private fun showCalibrationOverlay() {
        if (calibrationOverlay != null) return
        captureLoop.stop()

        val wm = windowManager
        if (wm == null) {
            Log.w(TAG, "windowManager is null; cannot show calibration")
            return
        }

        val initial = currentSettings.verticalCalibration ?: ProgressBarCalibration.DEFAULT
        val overlay = CalibrationOverlay(
            context = this,
            windowManager = wm,
            initial = initial,
            onSave = { calibration ->
                saveCalibration(calibration)
                hideCalibrationOverlay()
                Toast.makeText(this, R.string.calibration_saved, Toast.LENGTH_SHORT).show()
            },
            onTest = { calibration ->
                saveCalibration(calibration)
                seekTestInProgress = true
                hideCalibrationOverlay()
                mainHandler.postDelayed(
                    { beginSeekTest(calibration) },
                    SEEK_AFTER_OVERLAY_MS,
                )
            },
            onClose = { hideCalibrationOverlay() },
        )

        if (overlay.show()) {
            calibrationOverlay = overlay
            Log.i(
                TAG,
                "calibration overlay shown: y=${initial.yFraction} " +
                    "x=${initial.startXFraction}-${initial.endXFraction}",
            )
        } else {
            Toast.makeText(this, R.string.calibration_overlay_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun hideCalibrationOverlay() {
        calibrationOverlay?.hide()
        calibrationOverlay = null
        mainHandler.postDelayed(
            { maybeStartCaptureLoop() },
            CAPTURE_RESTART_DELAY_MS,
        )
    }

    private fun saveCalibration(calibration: ProgressBarCalibration) {
        if (!calibration.isValid) {
            Log.w(TAG, "refusing to save invalid calibration: $calibration")
            return
        }
        Log.i(
            TAG,
            "saving calibration: y=${calibration.yFraction} " +
                "x=${calibration.startXFraction}-${calibration.endXFraction}",
        )
        serviceScope.launch {
            settingsRepository.setVerticalCalibration(calibration)
        }
    }

    private fun scheduleVideoSignal(reason: String) {
        if (currentTikTokPackage == null || currentOverlayPackage != null) return

        videoSignalJob?.cancel()
        videoSignalJob = serviceScope.launch {
            delay(VIDEO_SIGNAL_DEBOUNCE_MS)

            if (currentTikTokPackage == null || currentOverlayPackage != null) return@launch

            val now = SystemClock.elapsedRealtime()
            if (now - lastVideoSignalAt < VIDEO_SIGNAL_COOLDOWN_MS) return@launch

            lastVideoSignalAt = now
            Log.i(TAG, "TikTok video changed ($reason)")
        }
    }

    private fun isKnownSystemPackage(packageName: String): Boolean {
        return packageName == "android" ||
            packageName == "com.android.systemui" ||
            packageName.startsWith("com.android.permissioncontroller") ||
            packageName.startsWith("com.google.android.permissioncontroller") ||
            packageName in imePackages
    }

    private fun shortClassName(className: CharSequence?): String {
        return className?.toString()?.substringAfterLast('.') ?: "?"
    }

    companion object {
        private const val TAG = "AdSkipper"
        private const val FOREGROUND_DEBOUNCE_MS = 300L
        private const val VIDEO_SIGNAL_DEBOUNCE_MS = 500L
        private const val VIDEO_SIGNAL_COOLDOWN_MS = 1_500L
        private const val CALIBRATION_LAUNCH_TIMEOUT_MS = 10_000L
        private const val CALIBRATION_SHOW_DELAY_MS = 500L
        private const val SEEK_AFTER_OVERLAY_MS = 500L
        private const val PAUSE_SETTLE_MS = 350L
        private const val SCREENSHOT_RETRY_MS = 450L
        private const val MAX_SCREENSHOT_RETRIES = 1
        private const val EDGE_SAFE_FRACTION = 0.08f
        private const val CAPTURE_RESUME_DELAY_MS = 1_000L
        private const val CAPTURE_RESTART_DELAY_MS = 400L
        private const val OCR_STATS_WINDOW_MS = 5_000L
        private const val SEEK_COOLDOWN_MS = 3_000L
        private const val BANNER_REPEAT_SUPPRESS_MS = 5_000L
        private const val MAX_SEEKS_PER_VIDEO = 3
        private const val BURST_PROBE_MS = 350L
        private const val BURST_INTERVAL_MS = 340L
        private const val BURST_RESUME_DELAY_MS = 400L
        private const val BANNER_CAPTURE_TIMEOUT_MS = 60_000L
        private const val STATIC_FRAME_RATIO = 0.04f

        val TIKTOK_PACKAGES: Set<String> = setOf(
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
        )

        @Volatile
        private var serviceInstance: AdSkipperAccessibilityService? = null

        val instance: AdSkipperAccessibilityService?
            get() = serviceInstance
    }
}
