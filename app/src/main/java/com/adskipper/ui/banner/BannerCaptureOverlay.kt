package com.adskipper.ui.banner

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.adskipper.capture.BannerMatcher
import com.adskipper.capture.BannerTemplateStore
import com.adskipper.service.AdSkipperAccessibilityService
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Инструмент разметки баннера:
 * 1) маленькая кнопка поверх TikTok;
 * 2) тап — снимок экрана;
 * 3) на снимке обводим вставку;
 * 4) «Сохранить» — приложение снимает паузу и делает серию кадров,
 *    чтобы накрыть анимированный баннер целиком.
 */
class BannerCaptureOverlay(
    private val service: AdSkipperAccessibilityService,
    private val matcher: BannerMatcher,
) {

    private val windowManager: WindowManager? =
        service.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var buttonView: View? = null
    private var selectionRoot: View? = null

    fun showButton() {
        if (buttonView != null || selectionRoot != null) return
        val manager = windowManager ?: return
        val size = dp(56)
        val view = TextView(service).apply {
            text = "◎"
            setTextColor(Color.WHITE)
            textSize = 24f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC1E1E1E.toInt())
                setStroke(dp(2), 0xFF66BB6A.toInt())
            }
            setOnClickListener { startCapture() }
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = service.resources.displayMetrics.widthPixels - size - dp(12)
            y = (service.resources.displayMetrics.heightPixels * 0.35f).toInt()
        }
        try {
            manager.addView(view, params)
            buttonView = view
        } catch (exception: Exception) {
            Log.e(TAG, "banner button add failed", exception)
        }
    }

    fun hide() {
        buttonView?.let { runCatching { windowManager?.removeView(it) } }
        buttonView = null
        selectionRoot?.let { runCatching { windowManager?.removeView(it) } }
        selectionRoot = null
    }

    private fun startCapture() {
        hide()
        // Пока идёт разметка, автопропуск молчит: иначе он перемотает видео
        // прямо под руками и область уедет.
        service.beginBannerCapture()
        handler.postDelayed({
            service.captureForBanner { bitmap ->
                if (bitmap == null) {
                    service.resumeAfterBannerCapture()
                    showButton()
                } else {
                    showSelection(bitmap)
                }
            }
        }, 250)
    }

    private fun showSelection(bitmap: Bitmap) {
        val manager = windowManager ?: return
        val container = FrameLayout(service)
        val selectionView = BannerSelectionView(service, bitmap)
        container.addView(
            selectionView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val bar = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0xCC000000.toInt())
        }
        val save = Button(service).apply {
            text = "Сохранить"
            isEnabled = false
        }
        val cancel = Button(service).apply { text = "Отмена" }
        bar.addView(
            save,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            },
        )
        bar.addView(cancel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(
            bar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ),
        )

        selectionView.onSelectionChanged = { rect ->
            save.isEnabled = rect != null && rect.width() > dp(40) && rect.height() > dp(40)
        }
        save.setOnClickListener { saveSelection(selectionView, bitmap, container) }
        cancel.setOnClickListener {
            closeSelection(container)
            bitmap.recycle()
            service.resumeAfterBannerCapture()
            showButton()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        )
        try {
            manager.addView(container, params)
            selectionRoot = container
        } catch (exception: Exception) {
            Log.e(TAG, "banner selection add failed", exception)
            bitmap.recycle()
            service.resumeAfterBannerCapture()
        }
    }

    private fun saveSelection(
        view: BannerSelectionView,
        bitmap: Bitmap,
        container: FrameLayout,
    ) {
        val rect = view.selectionInBitmap() ?: return
        val left = rect.left.toInt().coerceIn(0, bitmap.width - 1)
        val top = rect.top.toInt().coerceIn(0, bitmap.height - 1)
        val right = rect.right.toInt().coerceIn(left + 1, bitmap.width)
        val bottom = rect.bottom.toInt().coerceIn(top + 1, bitmap.height)
        val scale = 540f / bitmap.width

        closeSelection(container)

        // Вставка анимированная: одного кадра мало. Снимаем серию — паузу
        // приложение снимает само (см. captureBannerBurst).
        service.captureBannerBurst(BURST_FRAMES) { frames ->
            val saved = if (frames.isEmpty()) {
                val single = prepare(bitmap, left, top, right, bottom, scale)
                if (single != null) {
                    BannerTemplateStore(service).save(
                        name = "user_${System.currentTimeMillis()}",
                        bitmap = single.first,
                        x = (left * scale).roundToInt(),
                        y = (top * scale).roundToInt(),
                    )
                    single.first.recycle()
                    1
                } else {
                    0
                }
            } else {
                saveBurst(frames, left, top, right, bottom, scale)
            }
            Log.i(TAG, "banner burst: frames=${frames.size} saved=$saved")

            frames.forEach { if (!it.isRecycled) it.recycle() }
            if (!bitmap.isRecycled) bitmap.recycle()

            matcher.reloadUserTemplates()
            service.onBannerTemplateSaved()
            service.resumeAfterBannerCapture()
            showButton()
        }
    }

    /**
     * Сохраняет до [MAX_TEMPLATES_PER_BURST] разных кадров одной вставки.
     * Кадры, где сцена уже сменилась, и почти одинаковые дубли отбрасываются.
     */
    private fun saveBurst(
        frames: List<Bitmap>,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        scale: Float,
    ): Int {
        val stamp = System.currentTimeMillis()
        val store = BannerTemplateStore(service)
        var kept = 0
        var firstGray: IntArray? = null
        var lastGray: IntArray? = null

        for (frame in frames) {
            if (kept >= MAX_TEMPLATES_PER_BURST) break
            val prepared = prepare(frame, left, top, right, bottom, scale) ?: continue
            val gray = prepared.second

            val reference = firstGray
            if (reference == null) {
                firstGray = gray
            } else {
                if (similarity(reference, gray) < MIN_SIMILARITY) {
                    prepared.first.recycle()
                    continue
                }
                val previous = lastGray
                if (previous != null && similarity(previous, gray) > DUPLICATE_SIMILARITY) {
                    prepared.first.recycle()
                    continue
                }
            }

            store.save(
                name = "user_${stamp}_$kept",
                bitmap = prepared.first,
                x = (left * scale).roundToInt(),
                y = (top * scale).roundToInt(),
            )
            prepared.first.recycle()
            lastGray = gray
            kept++
        }
        return kept
    }

    private fun prepare(
        frame: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        scale: Float,
    ): Pair<Bitmap, IntArray>? {
        val width = (right - left).coerceAtMost(frame.width - left)
        val height = (bottom - top).coerceAtMost(frame.height - top)
        if (width < 8 || height < 8) return null

        val crop = Bitmap.createBitmap(frame, left, top, width, height)
        val scaledWidth = (width * scale).roundToInt().coerceAtLeast(8)
        val scaledHeight = (height * scale).roundToInt().coerceAtLeast(8)
        val scaled = Bitmap.createScaledBitmap(crop, scaledWidth, scaledHeight, true)
        crop.recycle()

        val pixels = IntArray(scaledWidth * scaledHeight)
        scaled.getPixels(pixels, 0, scaledWidth, 0, 0, scaledWidth, scaledHeight)
        val gray = IntArray(pixels.size)
        for (index in pixels.indices) {
            val color = pixels[index]
            val red = (color shr 16) and 0xFF
            val green = (color shr 8) and 0xFF
            val blue = color and 0xFF
            gray[index] = (red * 77 + green * 150 + blue * 29) shr 8
        }
        return scaled to gray
    }

    private fun similarity(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var sumA = 0L
        var sumB = 0L
        var sumAA = 0L
        var sumBB = 0L
        var sumAB = 0L
        for (index in a.indices) {
            val x = a[index].toLong()
            val y = b[index].toLong()
            sumA += x
            sumB += y
            sumAA += x * x
            sumBB += y * y
            sumAB += x * y
        }
        val n = a.size.toLong()
        val covariance = sumAB * n - sumA * sumB
        val varianceA = sumAA * n - sumA * sumA
        val varianceB = sumBB * n - sumB * sumB
        val denominator = kotlin.math.sqrt(varianceA.toDouble() * varianceB.toDouble())
        if (denominator < 1e-6) return 0f
        return (covariance / denominator).toFloat()
    }

    private fun closeSelection(container: View) {
        runCatching { windowManager?.removeView(container) }
        if (selectionRoot === container) selectionRoot = null
    }

    private fun dp(value: Int): Int =
        (value * service.resources.displayMetrics.density).roundToInt()

    private companion object {
        const val TAG = "AdSkipper"
        const val BURST_FRAMES = 8
        const val MAX_TEMPLATES_PER_BURST = 5
        const val MIN_SIMILARITY = 0.5f
        const val DUPLICATE_SIMILARITY = 0.98f
    }
}

/**
 * Полноэкранный выбор прямоугольника на снимке.
 */
private class BannerSelectionView(
    context: Context,
    private val bitmap: Bitmap,
) : View(context) {

    var onSelectionChanged: ((RectF?) -> Unit)? = null

    private var startX = 0f
    private var startY = 0f
    private var selection: RectF? = null
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint().apply { color = 0x99000000.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = 0xFF66BB6A.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 42f
        textAlign = Paint.Align.CENTER
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        scale = min(width / bitmap.width.toFloat(), height / bitmap.height.toFloat())
        offsetX = (width - bitmap.width * scale) / 2f
        offsetY = (height - bitmap.height * scale) / 2f
    }

    override fun onDraw(canvas: Canvas) {
        val destination = RectF(
            offsetX,
            offsetY,
            offsetX + bitmap.width * scale,
            offsetY + bitmap.height * scale,
        )
        canvas.drawBitmap(bitmap, null, destination, bitmapPaint)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)

        selection?.let { rect ->
            if (rect.width() > 2f && rect.height() > 2f) {
                val source = toBitmapRect(rect)
                val sourceRect = Rect(
                    source.left.roundToInt(),
                    source.top.roundToInt(),
                    source.right.roundToInt(),
                    source.bottom.roundToInt(),
                )
                canvas.drawBitmap(bitmap, sourceRect, rect, bitmapPaint)
                canvas.drawRect(rect, borderPaint)
            }
        }
        canvas.drawText("Обведите вставку", width / 2f, 90f, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.coerceIn(offsetX, offsetX + bitmap.width * scale)
        val y = event.y.coerceIn(offsetY, offsetY + bitmap.height * scale)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                startX = x
                startY = y
                selection = RectF(x, y, x, y)
                onSelectionChanged?.invoke(null)
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                selection = RectF(
                    min(startX, x),
                    min(startY, y),
                    max(startX, x),
                    max(startY, y),
                )
                onSelectionChanged?.invoke(selection)
                invalidate()
            }

            MotionEvent.ACTION_UP -> {
                val rect = RectF(
                    min(startX, x),
                    min(startY, y),
                    max(startX, x),
                    max(startY, y),
                )
                selection = rect
                onSelectionChanged?.invoke(rect)
                invalidate()
            }
        }
        return true
    }

    fun selectionInBitmap(): RectF? {
        val rect = selection ?: return null
        if (rect.width() < 4f || rect.height() < 4f) return null
        return toBitmapRect(rect)
    }

    private fun toBitmapRect(rect: RectF): RectF {
        if (scale <= 0f) return RectF()
        return RectF(
            (rect.left - offsetX) / scale,
            (rect.top - offsetY) / scale,
            (rect.right - offsetX) / scale,
            (rect.bottom - offsetY) / scale,
        )
    }
}
