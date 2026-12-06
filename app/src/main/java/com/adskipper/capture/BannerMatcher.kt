package com.adskipper.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import java.util.Locale

data class BannerMatch(
    val name: String,
    val score: Float,
)

/**
 * Поиск рекламной вставки по шаблону.
 *
 * Шаблон — вырезанная из кадра карточка бренда в том же масштабе, что и кадры
 * приложения (540×1170). Позиция и размер известны, поэтому ищем не по всему
 * кадру, а в окне ±[SEARCH_PX] пикселей.
 *
 * Шаблоны лежат в assets/banners; позиция в кадре задаётся в [TEMPLATE_SPECS].
 */
class BannerMatcher(private val context: Context) {

    private val templates: List<Template> = loadTemplates(context)
    private val userTemplates = mutableListOf<Template>()
    private val layoutMatcher = LayoutMatcher(context)

    private val framePixels = IntArray(FRAME_WIDTH * FRAME_HEIGHT)
    private val grayPixels = IntArray(FRAME_WIDTH * FRAME_HEIGHT)

    init {
        reloadUserTemplates()
    }

    val templateCount: Int
        get() = templates.size + userTemplates.size

    @Synchronized
    fun reloadUserTemplates() {
        userTemplates.clear()
        for (user in BannerTemplateStore(context).load()) {
            val width = user.bitmap.width
            val height = user.bitmap.height
            val pixels = IntArray(width * height)
            user.bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            user.bitmap.recycle()
            val gray = IntArray(pixels.size)
            toGrayscale(pixels, gray)
            val (sum, sumSq) = BannerNcc.stats(gray)
            userTemplates += Template(
                name = user.name,
                x = user.x,
                y = user.y,
                width = width,
                height = height,
                pixels = gray,
                sum = sum,
                sumSq = sumSq,
            )
        }
        Log.i(TAG, "user banner templates: ${userTemplates.size}")
    }

    private var layoutStreak = 0
    private val hitTimes = ArrayDeque<Long>()
    private var lastHitName: String? = null

    /**
     * Подтверждение попадания: нужно два срабатывания одного и того же шаблона
     * в пределах окна. Для анимированной вставки кадры подряд непохожи, поэтому
     * окно шире одного шага съёмки (350-500 мс).
     */
    private fun confirmHit(name: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastHitName != name) {
            hitTimes.clear()
            lastHitName = name
        }
        hitTimes.addLast(now)
        while (hitTimes.isNotEmpty() && now - hitTimes.first() > HIT_WINDOW_MS) {
            hitTimes.removeFirst()
        }
        if (hitTimes.size >= HITS_REQUIRED) {
            hitTimes.clear()
            return true
        }
        return false
    }

    @Synchronized
    fun match(bitmap: Bitmap, requireStreak: Boolean = true): BannerMatch? {
        if (templates.isEmpty() && userTemplates.isEmpty()) return null
        if (bitmap.width != FRAME_WIDTH || bitmap.height != FRAME_HEIGHT) {
            Log.w(TAG, "banner skipped: frame=${bitmap.width}x${bitmap.height}")
            return null
        }

        bitmap.getPixels(framePixels, 0, FRAME_WIDTH, 0, 0, FRAME_WIDTH, FRAME_HEIGHT)
        toGrayscale(framePixels, grayPixels)

        // Layout-детектор иногда срабатывает на игровом HUD, поэтому в живом
        // цикле требуем подтверждения на двух кадрах подряд.
        val layoutScore = layoutMatcher.score(bitmap)
        val layoutHit = layoutScore >= LAYOUT_THRESHOLD
        val layoutConfirmed = if (layoutHit) {
            if (requireStreak) {
                layoutStreak++
                if (layoutStreak < LAYOUT_CONFIRM_FRAMES) {
                    Log.i(
                        TAG,
                        "banner candidate: layout score=${format(layoutScore)} " +
                            "streak=$layoutStreak/$LAYOUT_CONFIRM_FRAMES",
                    )
                    false
                } else {
                    true
                }
            } else {
                true
            }
        } else {
            if (requireStreak) layoutStreak = 0
            false
        }

        var bestName = ""
        var topScore = -1f
        var bestIsUser = false
        for (template in templates) {
            val score = bestScore(grayPixels, template)
            if (score > topScore) {
                topScore = score
                bestName = template.name
                bestIsUser = false
            }
        }
        for (template in userTemplates) {
            val score = bestScore(grayPixels, template)
            if (score > topScore) {
                topScore = score
                bestName = template.name
                bestIsUser = true
            }
        }

        // Пользовательские шаблоны сняты с анимированных вставок: кадры одного
        // и того же ролика похожи на 0.5-0.8, а не на 0.95. Поэтому для них
        // порог ниже, но срабатывание требует подтверждения вторым кадром.
        val threshold = if (bestIsUser) USER_SCORE_THRESHOLD else SCORE_THRESHOLD

        if (topScore >= CANDIDATE_THRESHOLD) {
            Log.i(
                TAG,
                "banner candidate: $bestName score=${format(topScore)} " +
                    "threshold=${format(threshold)} hits=${hitTimes.size}",
            )
        }
        if (topScore >= threshold && bestName.isNotEmpty()) {
            if (!requireStreak) {
                return BannerMatch(bestName, topScore)
            }
            if (confirmHit(bestName)) {
                Log.i(TAG, "banner matched: $bestName score=${format(topScore)}")
                return BannerMatch(bestName, topScore)
            }
            return null
        }

        if (layoutConfirmed && LAYOUT_TRIGGER_ENABLED) {
            Log.i(TAG, "banner matched: layout score=${format(layoutScore)}")
            return BannerMatch("layout", layoutScore)
        }
        if (layoutConfirmed) {
            Log.i(
                TAG,
                "banner ignored: layout score=${format(layoutScore)} (trigger disabled)",
            )
        }
        return null
    }

    @Synchronized
    fun resetLayoutStreak() {
        layoutStreak = 0
        hitTimes.clear()
    }

    private fun bestScore(gray: IntArray, template: Template): Float {
        var best = -1f
        for (dy in -SEARCH_PX..SEARCH_PX) {
            val oy = template.y + dy
            if (oy < 0 || oy + template.height > FRAME_HEIGHT) continue
            for (dx in -SEARCH_PX..SEARCH_PX) {
                val ox = template.x + dx
                if (ox < 0 || ox + template.width > FRAME_WIDTH) continue
                val score = BannerNcc.score(
                    frame = gray,
                    frameWidth = FRAME_WIDTH,
                    template = template.pixels,
                    templateWidth = template.width,
                    templateHeight = template.height,
                    offsetX = ox,
                    offsetY = oy,
                    templateSum = template.sum,
                    templateSumSq = template.sumSq,
                )
                if (score > best) best = score
            }
        }
        return best
    }

    private fun toGrayscale(pixels: IntArray, output: IntArray) {
        for (index in pixels.indices) {
            val color = pixels[index]
            val red = (color shr 16) and 0xFF
            val green = (color shr 8) and 0xFF
            val blue = color and 0xFF
            output[index] = (red * 77 + green * 150 + blue * 29) shr 8
        }
    }

    private fun loadTemplates(context: Context): List<Template> {
        val loaded = mutableListOf<Template>()
        for (spec in TEMPLATE_SPECS) {
            try {
                val bitmap = context.assets.open(spec.assetPath).use {
                    BitmapFactory.decodeStream(it)
                } ?: continue
                val width = bitmap.width
                val height = bitmap.height
                val pixels = IntArray(width * height)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                bitmap.recycle()

                val gray = IntArray(pixels.size)
                toGrayscale(pixels, gray)
                val (sum, sumSq) = BannerNcc.stats(gray)

                loaded += Template(
                    name = spec.name,
                    x = spec.x,
                    y = spec.y,
                    width = width,
                    height = height,
                    pixels = gray,
                    sum = sum,
                    sumSq = sumSq,
                )
                Log.i(TAG, "banner template loaded: ${spec.name} ${width}x$height at (${spec.x},${spec.y})")
            } catch (exception: Exception) {
                Log.e(TAG, "banner template failed: ${spec.assetPath}", exception)
            }
        }
        return loaded
    }

    private fun format(value: Float): String =
        String.format(Locale.US, "%.3f", value)

    private data class Template(
        val name: String,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val pixels: IntArray,
        val sum: Long,
        val sumSq: Long,
    )

    private data class TemplateSpec(
        val name: String,
        val assetPath: String,
        val x: Int,
        val y: Int,
    )

    private companion object {
        const val TAG = "AdSkipper"

        const val FRAME_WIDTH = 540
        const val FRAME_HEIGHT = 1170
        const val SEARCH_PX = 3
        const val SCORE_THRESHOLD = 0.85f
        const val USER_SCORE_THRESHOLD = 0.72f
        const val HITS_REQUIRED = 2
        const val HIT_WINDOW_MS = 1800L
        const val CANDIDATE_THRESHOLD = 0.60f
        const val LAYOUT_THRESHOLD = 0.60f
        const val LAYOUT_CONFIRM_FRAMES = 2

        /**
         * Общий layout-детектор задумывался как ловушка для новых брендов, но
         * на насыщенном видео (игровые нарезки, высококонтрастные кадры) он
         * набирает 0.93-1.00 просто за счёт плотности рёбер: любая сцена с
         * множеством контуров покрывает маску целиком. Пока триггер выключен —
         * баннеры ловятся шаблонами брендов, пользовательскими шаблонами и OCR.
         * Счёт всё равно считается и пишется в лог для будущей калибровки.
         */
        const val LAYOUT_TRIGGER_ENABLED = false

        val TEMPLATE_SPECS = listOf(
            TemplateSpec(
                name = "multicast",
                assetPath = "banners/multicast.png",
                x = 65,
                y = 430,
            ),
            TemplateSpec(
                name = "upgrader",
                assetPath = "banners/upgrader.png",
                x = 55,
                y = 432,
            ),
        )
    }
}
