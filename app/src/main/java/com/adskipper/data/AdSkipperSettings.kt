package com.adskipper.data

/**
 * Настройки приложения, которые переживают перезапуск процесса.
 *
 * Значения по умолчанию соответствуют ТЗ: автозапуск включён,
 * шаг перемотки — 8% длины полосы прогресса.
 */
data class AdSkipperSettings(
    val autoStartEnabled: Boolean = true,
    val detectionEnabled: Boolean = true,
    val seekStep: Float = 0.08f,
    val keywords: Set<String> = DEFAULT_KEYWORDS,
    val excludedKeywords: Set<String> = emptySet(),
    val requiredConsecutiveFrames: Int = 2,
    val ignoreHashtags: Boolean = true,
    val bannerCaptureButtonEnabled: Boolean = true,
    val verticalCalibration: ProgressBarCalibration? = null,
    val stats: AdSkipperStats = AdSkipperStats(),
)

/**
 * Счётчики для экрана настроек. Хранятся в DataStore и переживают перезапуск.
 */
data class AdSkipperStats(
    val adsDetected: Int = 0,
    val seeksStarted: Int = 0,
    val seeksCompleted: Int = 0,
    val lastEndFraction: Float? = null,
    val lastProbes: Int = 0,
)

/**
 * Положение полосы прогресса в долях экрана.
 *
 * Значения хранятся в долях, а не в пикселях, чтобы калибровка не зависела
 * от разрешения и плотности экрана.
 */
data class ProgressBarCalibration(
    val yFraction: Float,
    val startXFraction: Float,
    val endXFraction: Float,
) {
    val isValid: Boolean
        get() = yFraction in 0f..1f &&
            startXFraction in 0f..1f &&
            endXFraction in 0f..1f &&
            endXFraction > startXFraction

    companion object {
        /** Стартовое положение линии, пока пользователь не откалибровал вручную. */
        val DEFAULT = ProgressBarCalibration(
            yFraction = 0.93f,
            startXFraction = 0.04f,
            endXFraction = 0.96f,
        )
    }
}

/**
 * Стартовый список рекламных брендов. Нормализацию (регистр, пробелы,
 * латиница/кириллица) и сопоставление добавим на этапе 5.
 */
val DEFAULT_KEYWORDS: Set<String> = setOf(
    "nordvpn",
    "nord vpn",
    "мусор дроп",
    "рубап",
    "rubapp",
)

/**
 * Слова, которые встречаются в обычном контенте (хештеги, подписи, надписи
 * в ролике). Если сделать их ключевыми, приложение будет «находить рекламу»
 * почти в каждом видео: именно так случилось со словом `games`.
 */
val GENERIC_KEYWORDS: Set<String> = setOf(
    "game",
    "games",
    "random",
    "randomgames",
    "video",
    "videos",
    "app",
    "apps",
    "tiktok",
    "тикток",
    "игра",
    "игры",
    "видео",
)

