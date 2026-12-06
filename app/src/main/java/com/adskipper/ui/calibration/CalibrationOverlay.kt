package com.adskipper.ui.calibration

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.adskipper.R
import com.adskipper.data.ProgressBarCalibration
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Полноэкранный overlay поверх TikTok:
 * - горизонтальная линия задаёт Y полосы прогресса;
 * - два кружка по краям задают X-границы полосы;
 * - кнопки сохраняют калибровку и запускают тестовую перемотку на 50%.
 */
class CalibrationOverlay(
    context: Context,
    private val windowManager: WindowManager,
    initial: ProgressBarCalibration,
    private val onSave: (ProgressBarCalibration) -> Unit,
    private val onTest: (ProgressBarCalibration) -> Unit,
    private val onClose: () -> Unit,
) {

    private val themedContext = ContextThemeWrapper(context, R.style.Theme_AdSkipper)
    private val canvasView = CalibrationCanvas(themedContext, initial)
    private val valuesText = TextView(themedContext).apply {
        setTextColor(Color.YELLOW)
        textSize = 13f
        setPadding(0, dp(4), 0, dp(8))
    }
    private val root = FrameLayout(themedContext)

    private var isShowing = false

    private val statusBarInset: Int = run {
        val inset = windowManager.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        if (inset > 0) inset else dp(24)
    }

    init {
        root.addView(
            canvasView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        root.addView(
            buildPanel(),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            ),
        )

        canvasView.onValuesChanged = { calibration -> updateValuesText(calibration) }
        updateValuesText(canvasView.calibration())
    }

    fun show(): Boolean {
        if (isShowing) return true

        val bounds = windowManager.currentWindowMetrics.bounds
        val params = WindowManager.LayoutParams(
            bounds.width(),
            bounds.height(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "AdSkipper calibration"
        }

        return try {
            windowManager.addView(root, params)
            isShowing = true
            true
        } catch (exception: Exception) {
            Log.e(TAG, "failed to show calibration overlay", exception)
            false
        }
    }

    fun hide() {
        if (!isShowing) return
        isShowing = false
        try {
            windowManager.removeView(root)
        } catch (exception: IllegalArgumentException) {
            Log.w(TAG, "failed to hide calibration overlay", exception)
        }
    }

    private fun buildPanel(): View {
        val panel = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(235, 16, 16, 16))
            setPadding(dp(16), statusBarInset + dp(12), dp(16), dp(12))
        }

        val title = TextView(themedContext).apply {
            text = themedContext.getString(R.string.calibration_overlay_title)
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        }

        val hint = TextView(themedContext).apply {
            text = themedContext.getString(R.string.calibration_overlay_hint)
            setTextColor(Color.LTGRAY)
            textSize = 13f
        }

        val buttons = LinearLayout(themedContext).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        buttons.addView(
            makeButton(R.string.action_save, 0xFF2E7D32.toInt()) {
                onSave(canvasView.calibration())
            },
            weightedParams(0),
        )
        buttons.addView(
            makeButton(R.string.action_test_seek, 0xFF1565C0.toInt()) {
                onTest(canvasView.calibration())
            },
            weightedParams(dp(8)),
        )
        buttons.addView(
            makeButton(R.string.action_close, 0xFF424242.toInt()) {
                onClose()
            },
            weightedParams(dp(8)),
        )

        panel.addView(title)
        panel.addView(hint)
        panel.addView(valuesText)
        panel.addView(buttons)
        return panel
    }

    private fun makeButton(textRes: Int, backgroundColor: Int, onClick: () -> Unit): Button {
        return Button(themedContext).apply {
            text = themedContext.getString(textRes)
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(backgroundColor)
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(6), dp(10), dp(6), dp(10))
            setOnClickListener { onClick() }
        }
    }

    private fun weightedParams(marginStart: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply {
            this.marginStart = marginStart
        }
    }

    private fun updateValuesText(calibration: ProgressBarCalibration) {
        valuesText.text = themedContext.getString(
            R.string.calibration_value,
            (calibration.yFraction * 100f).roundToInt(),
            (calibration.startXFraction * 100f).roundToInt(),
            (calibration.endXFraction * 100f).roundToInt(),
        )
    }

    private fun dp(value: Int): Int {
        return (value * themedContext.resources.displayMetrics.density).roundToInt()
    }

    private class CalibrationCanvas(
        context: Context,
        initial: ProgressBarCalibration,
    ) : View(context) {

        var onValuesChanged: ((ProgressBarCalibration) -> Unit)? = null

        private var yFraction = initial.yFraction.coerceIn(0.05f, 0.99f)
        private var startXFraction = initial.startXFraction.coerceIn(0f, 0.9f)
        private var endXFraction = initial.endXFraction.coerceIn(
            startXFraction + MIN_BAR_GAP,
            1f,
        )
        private var dragMode = DragMode.NONE

        private val density = resources.displayMetrics.density
        private val touchSlop = 42f * density

        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xAA000000.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 8f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF00E676.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeCap = Paint.Cap.ROUND
        }
        private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF00E676.toInt()
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = 2f * density
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 12f * density
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(3f * density, 0f, 0f, Color.BLACK)
        }

        init {
            isClickable = true
            setWillNotDraw(false)
        }

        fun calibration(): ProgressBarCalibration {
            return ProgressBarCalibration(yFraction, startXFraction, endXFraction)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return

            canvas.drawColor(0x22000000)

            val y = yFraction * height
            val xStart = startXFraction * width
            val xEnd = endXFraction * width

            canvas.drawLine(xStart, y, xEnd, y, shadowPaint)
            canvas.drawLine(xStart, y, xEnd, y, linePaint)

            canvas.drawLine(xStart, y - 18f * density, xStart, y + 18f * density, shadowPaint)
            canvas.drawLine(xEnd, y - 18f * density, xEnd, y + 18f * density, shadowPaint)

            canvas.drawCircle(xStart, y, 11f * density, handleFill)
            canvas.drawCircle(xStart, y, 11f * density, handleStroke)
            canvas.drawCircle(xEnd, y, 11f * density, handleFill)
            canvas.drawCircle(xEnd, y, 11f * density, handleStroke)

            val mid = (xStart + xEnd) / 2f
            canvas.drawLine(mid, y - 9f * density, mid, y + 9f * density, tickPaint)

            canvas.drawText(
                "Y ${(yFraction * 100f).roundToInt()}%",
                8f * density,
                y - 16f * density,
                labelPaint,
            )
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (width <= 0 || height <= 0) return false

            val y = yFraction * height
            val xStart = startXFraction * width
            val xEnd = endXFraction * width

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = when {
                        hypot(event.x - xStart, event.y - y) <= touchSlop -> DragMode.START
                        hypot(event.x - xEnd, event.y - y) <= touchSlop -> DragMode.END
                        abs(event.y - y) <= touchSlop -> DragMode.LINE
                        else -> DragMode.NONE
                    }
                    if (dragMode == DragMode.NONE) return false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    when (dragMode) {
                        DragMode.LINE -> {
                            yFraction = (event.y / height.toFloat()).coerceIn(0.05f, 0.99f)
                        }

                        DragMode.START -> {
                            startXFraction = (event.x / width.toFloat()).coerceIn(
                                0f,
                                endXFraction - MIN_BAR_GAP,
                            )
                        }

                        DragMode.END -> {
                            endXFraction = (event.x / width.toFloat()).coerceIn(
                                startXFraction + MIN_BAR_GAP,
                                1f,
                            )
                        }

                        DragMode.NONE -> return false
                    }
                    onValuesChanged?.invoke(calibration())
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (dragMode != DragMode.NONE) {
                        dragMode = DragMode.NONE
                        performClick()
                        return true
                    }
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        private enum class DragMode {
            NONE,
            LINE,
            START,
            END,
        }

        private companion object {
            const val MIN_BAR_GAP = 0.1f
        }
    }

    private companion object {
        const val TAG = "AdSkipper"
    }
}
