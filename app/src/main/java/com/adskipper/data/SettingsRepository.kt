package com.adskipper.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "adskipper_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

private val WHITESPACE_REGEX = Regex("\\s+")

/**
 * Единственный источник настроек для UI и AccessibilityService.
 *
 * DataStore-делегат объявлен на уровне файла, поэтому все экземпляры
 * репозитория в процессе используют одно и то же хранилище.
 */
class SettingsRepository(private val context: Context) {

    val settingsFlow: Flow<AdSkipperSettings> = context.settingsDataStore.data
        .catch { throwable ->
            if (throwable is IOException) {
                // Файл настроек недоступен — работаем на значениях по умолчанию.
                emit(emptyPreferences())
            } else {
                throw throwable
            }
        }
        .map { preferences -> preferences.toSettings() }

    suspend fun setAutoStart(enabled: Boolean) {
        edit { it[AUTO_START_ENABLED] = enabled }
    }

    suspend fun setDetectionEnabled(enabled: Boolean) {
        edit { it[DETECTION_ENABLED] = enabled }
    }

    suspend fun setSeekStep(step: Float) {
        edit { it[SEEK_STEP] = step.coerceIn(MIN_SEEK_STEP, MAX_SEEK_STEP) }
    }

    suspend fun setKeywords(keywords: Set<String>) {
        edit { it[KEYWORDS] = sanitizeKeywords(keywords) }
    }

    suspend fun addKeyword(keyword: String) {
        val value = normalizeKeyword(keyword)
        if (value.length < MIN_KEYWORD_LENGTH) return
        if (value in GENERIC_KEYWORDS) return
        edit { preferences ->
            val current = preferences[KEYWORDS] ?: DEFAULT_KEYWORDS
            preferences[KEYWORDS] = current + value
        }
    }

    /**
     * Убирает из сохранённого списка слова, которые уже не годятся в ключевые
     * (например, `games` — оно ловило любое видео с этим словом).
     */
    suspend fun pruneGenericKeywords() {
        val current = settingsFlow.first().keywords
        val cleaned = sanitizeKeywords(current)
        if (cleaned != current) {
            edit { it[KEYWORDS] = cleaned }
        }
    }

    suspend fun removeKeyword(keyword: String) {
        edit { preferences ->
            val current = preferences[KEYWORDS] ?: DEFAULT_KEYWORDS
            preferences[KEYWORDS] = current - keyword
        }
    }

    suspend fun resetKeywords() {
        edit { it.remove(KEYWORDS) }
    }

    suspend fun setExcludedKeywords(keywords: Set<String>) {
        edit { it[EXCLUDED_KEYWORDS] = sanitizeKeywords(keywords) }
    }

    suspend fun addExcludedKeyword(keyword: String) {
        val value = normalizeKeyword(keyword)
        if (value.length < MIN_KEYWORD_LENGTH) return
        edit { preferences ->
            val current = preferences[EXCLUDED_KEYWORDS].orEmpty()
            preferences[EXCLUDED_KEYWORDS] = current + value
        }
    }

    suspend fun removeExcludedKeyword(keyword: String) {
        edit { preferences ->
            val current = preferences[EXCLUDED_KEYWORDS].orEmpty()
            preferences[EXCLUDED_KEYWORDS] = current - keyword
        }
    }

    suspend fun resetExcludedKeywords() {
        edit { it.remove(EXCLUDED_KEYWORDS) }
    }

    suspend fun setRequiredConsecutiveFrames(frames: Int) {
        edit { it[REQUIRED_CONSECUTIVE_FRAMES] = frames.coerceIn(MIN_FRAMES, MAX_FRAMES) }
    }

    suspend fun setIgnoreHashtags(enabled: Boolean) {
        edit { it[IGNORE_HASHTAGS] = enabled }
    }

    suspend fun setBannerCaptureButtonEnabled(enabled: Boolean) {
        edit { it[BANNER_CAPTURE_BUTTON_ENABLED] = enabled }
    }

    /**
     * Калибровка для вертикальной ориентации TikTok.
     * Значения — доли ширины/высоты экрана.
     */
    suspend fun setVerticalCalibration(calibration: ProgressBarCalibration) {
        require(calibration.isValid) { "Invalid calibration: $calibration" }
        edit { preferences ->
            preferences[VERTICAL_PROGRESS_Y] = calibration.yFraction
            preferences[VERTICAL_PROGRESS_X_START] = calibration.startXFraction
            preferences[VERTICAL_PROGRESS_X_END] = calibration.endXFraction
        }
    }

    suspend fun recordAdDetected() {
        edit { preferences ->
            preferences[STAT_ADS_DETECTED] = (preferences[STAT_ADS_DETECTED] ?: 0) + 1
        }
    }

    suspend fun recordSeekStarted() {
        edit { preferences ->
            preferences[STAT_SEEKS_STARTED] = (preferences[STAT_SEEKS_STARTED] ?: 0) + 1
        }
    }

    suspend fun recordSeekResult(
        success: Boolean,
        endFraction: Float?,
        probes: Int,
    ) {
        edit { preferences ->
            preferences[STAT_LAST_PROBES] = probes
            preferences[STAT_TOTAL_PROBES] =
                (preferences[STAT_TOTAL_PROBES] ?: 0) + probes
            if (success && endFraction != null) {
                preferences[STAT_SEEKS_COMPLETED] =
                    (preferences[STAT_SEEKS_COMPLETED] ?: 0) + 1
                preferences[STAT_LAST_END] = endFraction
            }
        }
    }

    suspend fun resetStats() {
        edit { preferences ->
            preferences.remove(STAT_ADS_DETECTED)
            preferences.remove(STAT_SEEKS_STARTED)
            preferences.remove(STAT_SEEKS_COMPLETED)
            preferences.remove(STAT_LAST_END)
            preferences.remove(STAT_TOTAL_PROBES)
            preferences.remove(STAT_LAST_PROBES)
        }
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        context.settingsDataStore.edit(block)
    }

    private fun Preferences.toSettings(): AdSkipperSettings {
        val defaults = AdSkipperSettings()

        val y = this[VERTICAL_PROGRESS_Y]
        val xStart = this[VERTICAL_PROGRESS_X_START]
        val xEnd = this[VERTICAL_PROGRESS_X_END]
        val calibration = if (y != null && xStart != null && xEnd != null) {
            ProgressBarCalibration(y, xStart, xEnd).takeIf { it.isValid }
        } else {
            null
        }

        return AdSkipperSettings(
            autoStartEnabled = this[AUTO_START_ENABLED] ?: defaults.autoStartEnabled,
            detectionEnabled = this[DETECTION_ENABLED] ?: defaults.detectionEnabled,
            seekStep = (this[SEEK_STEP] ?: defaults.seekStep)
                .coerceIn(MIN_SEEK_STEP, MAX_SEEK_STEP),
            keywords = this[KEYWORDS]?.let(::sanitizeKeywords) ?: defaults.keywords,
            excludedKeywords = this[EXCLUDED_KEYWORDS]?.let(::sanitizeKeywords).orEmpty(),
            requiredConsecutiveFrames = (
                this[REQUIRED_CONSECUTIVE_FRAMES] ?: defaults.requiredConsecutiveFrames
                ).coerceIn(MIN_FRAMES, MAX_FRAMES),
            ignoreHashtags = this[IGNORE_HASHTAGS] ?: defaults.ignoreHashtags,
            bannerCaptureButtonEnabled = this[BANNER_CAPTURE_BUTTON_ENABLED]
                ?: defaults.bannerCaptureButtonEnabled,
            verticalCalibration = calibration,
            stats = AdSkipperStats(
                adsDetected = this[STAT_ADS_DETECTED] ?: 0,
                seeksStarted = this[STAT_SEEKS_STARTED] ?: 0,
                seeksCompleted = this[STAT_SEEKS_COMPLETED] ?: 0,
                lastEndFraction = this[STAT_LAST_END],
                lastProbes = this[STAT_LAST_PROBES] ?: 0,
            ),
        )
    }

    private companion object {
        const val MIN_SEEK_STEP = 0.02f
        const val MAX_SEEK_STEP = 0.20f
        const val MIN_KEYWORD_LENGTH = 3
        const val MIN_FRAMES = 1
        const val MAX_FRAMES = 5

        val AUTO_START_ENABLED = booleanPreferencesKey("auto_start_enabled")
        val DETECTION_ENABLED = booleanPreferencesKey("detection_enabled")
        val SEEK_STEP = floatPreferencesKey("seek_step")
        val KEYWORDS = stringSetPreferencesKey("keywords")
        val EXCLUDED_KEYWORDS = stringSetPreferencesKey("excluded_keywords")
        val REQUIRED_CONSECUTIVE_FRAMES = intPreferencesKey("required_consecutive_frames")
        val IGNORE_HASHTAGS = booleanPreferencesKey("ignore_hashtags")
        val BANNER_CAPTURE_BUTTON_ENABLED = booleanPreferencesKey("banner_capture_button_enabled")

        val VERTICAL_PROGRESS_Y = floatPreferencesKey("vertical_progress_y")
        val VERTICAL_PROGRESS_X_START = floatPreferencesKey("vertical_progress_x_start")
        val VERTICAL_PROGRESS_X_END = floatPreferencesKey("vertical_progress_x_end")

        val STAT_ADS_DETECTED = intPreferencesKey("stat_ads_detected")
        val STAT_SEEKS_STARTED = intPreferencesKey("stat_seeks_started")
        val STAT_SEEKS_COMPLETED = intPreferencesKey("stat_seeks_completed")
        val STAT_LAST_END = floatPreferencesKey("stat_last_end")
        val STAT_TOTAL_PROBES = intPreferencesKey("stat_total_probes")
        val STAT_LAST_PROBES = intPreferencesKey("stat_last_probes")
    }
}

private fun normalizeKeyword(input: String): String =
    input.trim()
        .lowercase(Locale.ROOT)
        .replace(WHITESPACE_REGEX, " ")
        .take(64)

private fun sanitizeKeywords(values: Set<String>): Set<String> =
    values.mapNotNull { value ->
        normalizeKeyword(value).takeIf { it.length >= 3 && it !in GENERIC_KEYWORDS }
    }.toSet()
