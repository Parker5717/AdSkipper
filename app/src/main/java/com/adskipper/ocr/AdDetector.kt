package com.adskipper.ocr

import com.adskipper.capture.BannerMatch

data class AdDetection(
    val matched: Boolean,
    val consecutive: Int,
    val justDetected: Boolean,
    val match: KeywordMatch?,
    val banner: BannerMatch? = null,
)

/**
 * Реклама считается найденной, если ключевое слово или шаблон баннера
 * совпали в requiredConsecutiveFrames подряд идущих OCR-кадрах.
 */
class AdDetector(
    initialConsecutiveFrames: Int = 2,
) {

    @Volatile
    private var requiredConsecutiveFrames: Int =
        initialConsecutiveFrames.coerceIn(MIN_CONSECUTIVE_FRAMES, MAX_CONSECUTIVE_FRAMES)

    private var consecutive = 0
    private var active = false

    /**
     * Чувствительность меняется из настроек на лету. При изменении счётчик
     * сбрасывается, чтобы старое число кадров не сработало по новому порогу.
     */
    @Synchronized
    fun setRequiredConsecutiveFrames(value: Int) {
        val coerced = value.coerceIn(MIN_CONSECUTIVE_FRAMES, MAX_CONSECUTIVE_FRAMES)
        if (coerced == requiredConsecutiveFrames) return
        requiredConsecutiveFrames = coerced
        reset()
    }

    @Synchronized
    fun onFrame(match: KeywordMatch?, banner: BannerMatch? = null): AdDetection {
        if (match == null && banner == null) {
            consecutive = 0
            active = false
            return AdDetection(
                matched = false,
                consecutive = 0,
                justDetected = false,
                match = null,
                banner = null,
            )
        }

        consecutive++
        val justDetected = !active && consecutive >= requiredConsecutiveFrames
        if (consecutive >= requiredConsecutiveFrames) {
            active = true
        }

        return AdDetection(
            matched = true,
            consecutive = consecutive,
            justDetected = justDetected,
            match = match,
            banner = banner,
        )
    }

    @Synchronized
    fun reset() {
        consecutive = 0
        active = false
    }

    private companion object {
        const val MIN_CONSECUTIVE_FRAMES = 1
        const val MAX_CONSECUTIVE_FRAMES = 5
    }
}
