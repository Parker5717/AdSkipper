package com.adskipper.seek

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.Display
import com.adskipper.capture.BannerMatch
import com.adskipper.capture.BannerMatcher
import com.adskipper.capture.ProgressBarThumbDetector
import com.adskipper.capture.ScreenshotUtils
import com.adskipper.data.ProgressBarCalibration
import com.adskipper.gesture.GestureSeeker
import com.adskipper.ocr.KeywordMatch
import com.adskipper.ocr.KeywordMatcher
import com.adskipper.ocr.OcrEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

data class SeekResult(
    val success: Boolean,
    val endFraction: Float?,
    val probes: Int,
    val keyword: String?,
    val text: String,
    val reason: String,
)

/**
 * Шаговая перемотка + бинарный поиск конца рекламы.
 *
 * Один probe:
 * 1) пауза (если видео играет);
 * 2) скриншот, поиск текущего ползунка;
 * 3) drag ползунка к целевой доле;
 * 4) видео возобновляется, ждём;
 * 5) свежий кадр: OCR + позиция ползунка.
 */
class SeekController(
    private val service: AccessibilityService,
    private val gestureSeeker: GestureSeeker,
    private val ocrEngine: OcrEngine,
    private val bannerMatcher: BannerMatcher,
) {

    private var screenWidth = 0
    private var screenHeight = 0
    private var playing = true
    private var lastScreenshotAt = 0L

    suspend fun run(
        calibration: ProgressBarCalibration,
        keywords: Set<String>,
        excludedKeywords: Set<String>,
        ignoreHashtags: Boolean,
        stepFraction: Float,
        screenWidth: Int,
        screenHeight: Int,
    ): SeekResult {
        this.screenWidth = screenWidth
        this.screenHeight = screenHeight
        playing = true

        var probes = 0
        var lastText = ""
        var lastKeyword: String? = null

        val initial = ensurePausedFresh(calibration)?.fraction
            ?: return fail("initial thumb not found", probes, lastKeyword, lastText)
        if (initial < EDGE_SAFE_FRACTION) {
            return fail("thumb at edge: $initial", probes, lastKeyword, lastText)
        }

        var current = initial
        var lastAd = current
        var firstGone: Float? = null

        Log.i(TAG, "SEEK start: from=$initial step=$stepFraction")

        var steps = 0
        while (steps < MAX_STEPS && current < 0.99f) {
            val target = (current + stepFraction).coerceIn(0f, 1f)
            val from = seekTo(current, target, calibration)
                ?: return fail("seek failed", probes, lastKeyword, lastText)

            val probe = analyze(calibration, keywords, excludedKeywords, ignoreHashtags)
                ?: return fail("probe failed", probes, lastKeyword, lastText)
            probes++
            lastText = probe.text

            val adPresent = probe.match != null || probe.banner != null
            val actual = probe.thumb ?: target
            Log.i(
                TAG,
                "SEEK step ${steps + 1}: from=$from target=$target actual=$actual " +
                    "ad=$adPresent keyword=${probe.match?.keyword ?: "-"} " +
                    "banner=${probe.banner?.name ?: "-"}",
            )

            if (adPresent) {
                lastAd = actual
                current = actual
                lastKeyword = probe.match?.keyword
                if (target >= 0.99f) {
                    return SeekResult(
                        success = false,
                        endFraction = null,
                        probes = probes,
                        keyword = lastKeyword,
                        text = lastText,
                        reason = "ad did not disappear before end",
                    )
                }
            } else {
                firstGone = actual
                break
            }
            steps++
        }

        val gone = firstGone
            ?: return fail("no boundary found", probes, lastKeyword, lastText)
        var low = lastAd
        var high = gone
        if (high <= low) {
            return fail("invalid bounds low=$low high=$high", probes, lastKeyword, lastText)
        }

        var binary = 0
        var lastProbeWasAd = false
        var cursor = high
        while (high - low > PRECISION && binary < MAX_BINARY_ITERATIONS) {
            val mid = (low + high) / 2f
            val from = seekTo(cursor, mid, calibration)
                ?: return fail("seek failed", probes, lastKeyword, lastText)

            val probe = analyze(calibration, keywords, excludedKeywords, ignoreHashtags)
                ?: return fail("probe failed", probes, lastKeyword, lastText)
            probes++
            lastText = probe.text

            val adPresent = probe.match != null || probe.banner != null
            val actual = probe.thumb ?: mid
            cursor = actual
            Log.i(
                TAG,
                "SEEK binary ${binary + 1}: from=$from mid=$mid actual=$actual " +
                    "ad=$adPresent low=$low high=$high banner=${probe.banner?.name ?: "-"}",
            )

            if (adPresent) {
                low = maxOf(low, actual)
                lastKeyword = probe.match?.keyword
                lastProbeWasAd = true
            } else {
                high = minOf(high, actual)
                lastProbeWasAd = false
            }
            binary++

            if (low >= high) {
                return fail("bounds crossed low=$low high=$high", probes, lastKeyword, lastText)
            }
        }

        if (lastProbeWasAd) {
            seekTo(cursor, high, calibration)
        }
        return SeekResult(
            success = true,
            endFraction = high,
            probes = probes,
            keyword = lastKeyword,
            text = lastText,
            reason = "ok",
        )
    }

    /**
     * Быстрый пропуск визуального баннера: шагаем вперёд, пока layout-детектор
     * не перестанет находить карточку. Без бинарного поиска: вставка живёт
     * 4-5 секунд, точность 1% не нужна, важна скорость.
     */
    suspend fun skipBanner(
        calibration: ProgressBarCalibration,
        keywords: Set<String>,
        excludedKeywords: Set<String>,
        ignoreHashtags: Boolean,
        stepFraction: Float,
        initialThumb: Float?,
        thumbRatePerSecond: Float?,
        screenWidth: Int,
        screenHeight: Int,
    ): SeekResult {
        this.screenWidth = screenWidth
        this.screenHeight = screenHeight
        playing = true

        var probes = 0
        var lastText = ""
        var lastKeyword: String? = null

        // Свежий замер прямо перед первым жестом: между кадром детекции и
        // перемоткой проходит OCR, за это время видео успевает уехать вперёд.
        val fresh = captureFreshThumb(calibration)?.fraction
        if (initialThumb != null && fresh != null) {
            Log.i(
                TAG,
                "SKIP thumb refresh: detected=$initialThumb now=$fresh " +
                    "drift=${fresh - initialThumb}",
            )
        }
        val initial = fresh ?: initialThumb
        if (initial == null) {
            return fail("initial thumb not found", probes, lastKeyword, lastText)
        }
        if (fresh != null && initialThumb != null && abs(fresh - initialThumb) > MAX_THUMB_DRIFT) {
            return fail(
                "thumb unstable: detected=$initialThumb now=$fresh",
                probes,
                lastKeyword,
                lastText,
            )
        }
        if (initial < EDGE_SAFE_FRACTION) {
            return fail("thumb at edge: $initial", probes, lastKeyword, lastText)
        }

        var current: Float = initial
        var steps = 0
        val rate = thumbRatePerSecond
        val jump = if (rate != null && rate > MIN_RATE) {
            (BANNER_SECONDS * rate).coerceIn(MIN_JUMP, MAX_JUMP)
        } else {
            maxOf(stepFraction, FALLBACK_STEP_FRACTION)
        }
        val followUpJump = if (rate != null && rate > MIN_RATE) {
            (FOLLOW_UP_SECONDS * rate).coerceIn(MIN_JUMP, MAX_JUMP)
        } else {
            jump
        }
        Log.i(TAG, "SKIP start: from=$initial rate=$rate jump=$jump")

        while (steps < MAX_FAST_STEPS && current < 0.99f) {
            val step = if (steps == 0) jump else followUpJump
            val target = (current + step).coerceIn(0f, 1f)
            if (!seekToFast(current, target, calibration)) {
                return fail("skip seek failed", probes, lastKeyword, lastText)
            }

            val probe = analyze(
                calibration = calibration,
                keywords = keywords,
                excludedKeywords = excludedKeywords,
                ignoreHashtags = ignoreHashtags,
                visualOnly = true,
            ) ?: return fail("probe failed", probes, lastKeyword, lastText)
            probes++
            lastText = probe.text

            val adPresent = probe.banner != null || probe.match != null
            val actual = probe.thumb ?: target
            Log.i(
                TAG,
                "SKIP step ${steps + 1}: from=$current target=$target actual=$actual " +
                    "ad=$adPresent banner=${probe.banner?.name ?: "-"}",
            )
            if (actual < current - BACKWARD_WARN) {
                Log.w(TAG, "SKIP went backwards: from=$current actual=$actual")
            }

            if (!adPresent) {
                val (end, refineProbes) = refineBannerEnd(
                    low = current,
                    high = actual,
                    from = actual,
                    calibration = calibration,
                    keywords = keywords,
                    excludedKeywords = excludedKeywords,
                    ignoreHashtags = ignoreHashtags,
                )
                return SeekResult(
                    success = true,
                    endFraction = end,
                    probes = probes + refineProbes,
                    keyword = lastKeyword,
                    text = lastText,
                    reason = "ok",
                )
            }
            current = actual
            steps++
        }

        return fail("banner did not disappear", probes, lastKeyword, lastText)
    }

    /**
     * Уточняет конец баннера бинарным поиском между «ещё виден» и «уже исчез».
     * Нужен, потому что фиксированный шаг 6 секунд на длинном ролике
     * перелетает конец вставки.
     */
    private suspend fun refineBannerEnd(
        low: Float,
        high: Float,
        from: Float,
        calibration: ProgressBarCalibration,
        keywords: Set<String>,
        excludedKeywords: Set<String>,
        ignoreHashtags: Boolean,
    ): Pair<Float, Int> {
        var lowBound = low
        var highBound = high
        var current = from
        var probes = 0
        var lastProbeAd = false

        while (highBound - lowBound > PRECISION && probes < MAX_REFINE_PROBES) {
            val mid = (lowBound + highBound) / 2f
            if (!seekToFast(current, mid, calibration, forwardOnly = false)) break
            val probe = analyze(
                calibration = calibration,
                keywords = keywords,
                excludedKeywords = excludedKeywords,
                ignoreHashtags = ignoreHashtags,
                visualOnly = true,
            ) ?: break
            probes++
            val adPresent = probe.banner != null || probe.match != null
            val actual = probe.thumb ?: mid
            Log.i(
                TAG,
                "REFINE $probes: mid=$mid actual=$actual ad=$adPresent " +
                    "low=$lowBound high=$highBound",
            )
            if (adPresent) {
                lowBound = maxOf(lowBound, actual)
            } else {
                highBound = minOf(highBound, actual)
            }
            current = actual
            lastProbeAd = adPresent
            if (lowBound >= highBound) break
        }

        if (lastProbeAd) {
            seekToFast(current, highBound, calibration, forwardOnly = false)
        }
        return highBound to probes
    }

    private suspend fun seekTo(
        assumed: Float,
        target: Float,
        calibration: ProgressBarCalibration,
    ): Float? {
        val hit = ensurePausedFresh(calibration) ?: return null
        if (hit.fraction < EDGE_SAFE_FRACTION) {
            Log.w(TAG, "SEEK refused: thumb at edge from=${hit.fraction}")
            return null
        }

        val ok = dragFromHit(hit, assumed, target, calibration, DRAG_MS, forwardOnly = false)
        if (!ok) return null

        playing = true
        delay(SEEK_SETTLE_MS)
        return hit.fraction
    }

    /**
     * Быстрый drag без паузы: свежий замер ползунка непосредственно перед
     * жестом. Касание полосы само по себе перематывает видео в точку касания,
     * поэтому нажимать можно только на актуальную позицию ползунка — иначе
     * видео сначала откатывается назад.
     */
    private suspend fun seekToFast(
        assumed: Float,
        target: Float,
        calibration: ProgressBarCalibration,
        forwardOnly: Boolean = true,
    ): Boolean {
        if (assumed < EDGE_SAFE_FRACTION) {
            Log.w(TAG, "SKIP refused: thumb at edge from=$assumed")
            return false
        }

        val hit = captureFreshThumb(calibration)
        if (hit == null) {
            Log.w(TAG, "SKIP refused: thumb not found before gesture")
            return false
        }
        if (hit.fraction < EDGE_SAFE_FRACTION) {
            Log.w(TAG, "SKIP refused: thumb at edge now=${hit.fraction}")
            return false
        }
        // Пока видео играет, ползунок не может уехать назад. Резкий провал
        // означает, что детектор зацепился за блик в кадре, а не за полосу.
        if (hit.fraction < assumed - MAX_BACKWARD_READ) {
            Log.w(TAG, "SKIP refused: thumb read dropped $assumed -> ${hit.fraction}")
            return false
        }

        val ok = dragFromHit(hit, assumed, target, calibration, FAST_DRAG_MS, forwardOnly)
        if (!ok) return false

        delay(FAST_SETTLE_MS)
        return true
    }

    private suspend fun dragFromHit(
        hit: FreshThumb,
        assumed: Float,
        target: Float,
        calibration: ProgressBarCalibration,
        durationMs: Long,
        forwardOnly: Boolean,
    ): Boolean {
        val delta = target - assumed
        if (forwardOnly && delta < MIN_SEEK_DELTA) {
            Log.i(TAG, "SEEK no forward room: fresh=${hit.fraction} target=$target")
            return true
        }

        val realTarget = (hit.fraction + delta).coerceIn(0f, MAX_FRACTION)
        if (abs(realTarget - hit.fraction) < MIN_SEEK_DELTA) {
            Log.i(TAG, "SEEK no drag: fresh=${hit.fraction} target=$realTarget")
            return true
        }

        Log.i(
            TAG,
            "SEEK drag: fresh=${hit.fraction} assumed=$assumed target=$realTarget " +
                "y=${hit.yFraction}",
        )
        return drag(hit.fraction, realTarget, hit.yFraction, calibration, durationMs)
    }

    private suspend fun ensurePausedFresh(calibration: ProgressBarCalibration): FreshThumb? {
        if (playing) {
            val tapped = tapCenter()
            if (!tapped) return null
            delay(PAUSE_SETTLE_MS)
            playing = false
        }
        return captureFreshThumb(calibration)
    }

    private suspend fun analyze(
        calibration: ProgressBarCalibration,
        keywords: Set<String>,
        excludedKeywords: Set<String>,
        ignoreHashtags: Boolean,
        visualOnly: Boolean = false,
    ): FrameAnalysis? {
        val full = captureSoftwareBitmap() ?: return null
        val scaled = scaleHalf(full)

        val thumb = ProgressBarThumbDetector.detectFraction(scaled, calibration)
        // Внутри перемотки подтверждение по двум кадрам не нужно: здесь важен
        // ответ «баннер ещё на экране или уже нет» прямо сейчас.
        val banner = bannerMatcher.match(scaled, requireStreak = false)
        val frame = if (visualOnly) null else ocrEngine.recognize(scaled)
        val match = frame?.let {
            KeywordMatcher.findMatch(
                text = it.text,
                keywords = keywords,
                excludedKeywords = excludedKeywords,
                ignoreHashtags = ignoreHashtags,
            )
        }
        scaled.recycle()

        val text = frame?.text?.replace('\n', ' ')?.trim()?.take(160).orEmpty()
        Log.i(
            TAG,
            "SEEK probe: thumb=$thumb ad=${match != null || banner != null} " +
                "conf=${frame?.confidence ?: 0} ms=${frame?.elapsedMs ?: 0} " +
                "banner=${banner?.name ?: "-"}:${banner?.score ?: "-"} text=\"$text\"",
        )
        return FrameAnalysis(thumb, match, banner, text)
    }

    private suspend fun captureFreshThumb(calibration: ProgressBarCalibration): FreshThumb? {
        val full = captureSoftwareBitmap() ?: return null
        val scaled = scaleHalf(full)
        val hit = ProgressBarThumbDetector.detect(scaled, calibration, log = false)
        val height = scaled.height
        scaled.recycle()
        return hit?.let { FreshThumb(it.fraction, it.row.toFloat() / height) }
    }

    private fun scaleHalf(full: Bitmap): Bitmap {
        val width = (full.width / 2).coerceAtLeast(1)
        val height = (full.height / 2).coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(full, width, height, true)
        full.recycle()
        return scaled
    }

    private suspend fun captureSoftwareBitmap(): Bitmap? {
        for (attempt in 0 until SCREENSHOT_ATTEMPTS) {
            // AOSP держит лимит 333 мс между скриншотами: без этой паузы
            // половина запросов отваливается с ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT.
            val sinceLast = SystemClock.elapsedRealtime() - lastScreenshotAt
            val wait = MIN_SCREENSHOT_INTERVAL_MS - sinceLast
            if (wait > 0) delay(wait)
            lastScreenshotAt = SystemClock.elapsedRealtime()

            val result = takeScreenshotResult()
            if (result != null) {
                val bitmap = ScreenshotUtils.toSoftwareBitmap(result)
                if (bitmap != null) return bitmap
            }
            delay(SCREENSHOT_RETRY_MS)
        }
        Log.e(TAG, "SEEK: failed to capture screenshot after $SCREENSHOT_ATTEMPTS attempts")
        return null
    }

    private suspend fun takeScreenshotResult(): AccessibilityService.ScreenshotResult? =
        suspendCancellableCoroutine<AccessibilityService.ScreenshotResult?> { continuation ->
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                service.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        if (continuation.isActive) continuation.resume(screenshot)
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w(TAG, "SEEK screenshot failed: code=$errorCode")
                        if (continuation.isActive) continuation.resume(null)
                    }
                },
            )
        }

    private suspend fun tapCenter(): Boolean =
        suspendCancellableCoroutine { continuation ->
            gestureSeeker.tap(screenWidth * 0.5f, screenHeight * 0.35f) { success ->
                if (continuation.isActive) continuation.resume(success)
            }
        }

    private suspend fun drag(
        from: Float,
        to: Float,
        yFraction: Float,
        calibration: ProgressBarCalibration,
        durationMs: Long = DRAG_MS,
    ): Boolean =
        suspendCancellableCoroutine { continuation ->
            gestureSeeker.drag(
                fromFraction = from,
                toFraction = to,
                calibration = calibration,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                durationMs = durationMs,
                yFraction = yFraction,
            ) { success ->
                if (continuation.isActive) continuation.resume(success)
            }
        }

    private fun fail(
        reason: String,
        probes: Int,
        keyword: String?,
        text: String,
    ): SeekResult {
        Log.w(TAG, "SEEK failed: $reason")
        return SeekResult(false, null, probes, keyword, text, reason)
    }

    private data class FreshThumb(val fraction: Float, val yFraction: Float)

    private data class FrameAnalysis(
        val thumb: Float?,
        val match: KeywordMatch?,
        val banner: BannerMatch?,
        val text: String,
    )

    private companion object {
        const val TAG = "AdSkipper"
        const val MAX_STEPS = 15
        const val MAX_FAST_STEPS = 5
        const val MAX_REFINE_PROBES = 6
        const val MAX_BINARY_ITERATIONS = 8
        const val DRAG_MS = 700L
        const val FAST_DRAG_MS = 400L
        const val FAST_SETTLE_MS = 800L
        const val BANNER_SECONDS = 6f
        const val FOLLOW_UP_SECONDS = 2f
        const val MIN_RATE = 0.0005f
        const val MIN_JUMP = 0.01f
        const val MAX_JUMP = 0.35f
        const val FALLBACK_STEP_FRACTION = 0.08f
        const val PRECISION = 0.01f
        const val EDGE_SAFE_FRACTION = 0.08f
        const val MIN_SEEK_DELTA = 0.005f
        const val MAX_FRACTION = 0.99f
        const val BACKWARD_WARN = 0.02f
        const val MAX_THUMB_DRIFT = 0.25f
        const val MAX_BACKWARD_READ = 0.25f
        const val MIN_SCREENSHOT_INTERVAL_MS = 350L
        const val PAUSE_SETTLE_MS = 300L
        const val SEEK_SETTLE_MS = 500L
        const val SCREENSHOT_RETRY_MS = 400L
        const val SCREENSHOT_ATTEMPTS = 3
    }
}
