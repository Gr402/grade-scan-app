package com.gradescan.local.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draggable shared recognition ROI over the fill-start camera preview.
 * Persisted coordinates are normalized to the rotated upright analysis frame, not screen pixels.
 */
class RoiOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val roi = RectF(0.07f, 0.10f, 0.93f, 0.42f)
    private val imageRect = RectF()
    private val startRoi = RectF()
    private var imageWidth = 960
    private var imageHeight = 1280
    private var activeCorner = -1
    private var draggingWhole = false
    private var downX = 0f
    private var downY = 0f
    private val handleRadius = 10f * density
    var onRoiChanged: ((RectF) -> Unit)? = null

    init { isClickable = true }

    fun setImageSize(width: Int, height: Int) {
        if (width > 0 && height > 0 && (width != imageWidth || height != imageHeight)) {
            imageWidth = width
            imageHeight = height
            updateImageRect()
            if (clampRoiToVisible()) onRoiChanged?.invoke(RectF(roi))
            invalidate()
        }
    }

    fun setNormalizedRoi(left: Float, top: Float, right: Float, bottom: Float) {
        if (right - left >= MIN_WIDTH && bottom - top >= MIN_HEIGHT) {
            roi.set(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))
            clampRoiToVisible()
            invalidate()
        }
    }

    fun normalizedRoi(): FloatArray = floatArrayOf(roi.left, roi.top, roi.right, roi.bottom)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateImageRect()
        if (clampRoiToVisible()) onRoiChanged?.invoke(RectF(roi))
    }

    /** Keeps a persisted/dragged ROI inside the part of the upright frame that is actually visible. */
    private fun clampRoiToVisible(): Boolean {
        if (width == 0 || height == 0 || imageRect.width() <= 0f || imageRect.height() <= 0f) return false
        val b = safeRoiBounds()
        val old = floatArrayOf(roi.left, roi.top, roi.right, roi.bottom)
        val safe = RoiGeometry.clampToBounds(
            roi.left, roi.top, roi.right, roi.bottom,
            b[0], b[1], b[2], b[3],
            MIN_WIDTH, MIN_HEIGHT,
        )
        roi.set(safe[0], safe[1], safe[2], safe[3])
        return old[0] != roi.left || old[1] != roi.top || old[2] != roi.right || old[3] != roi.bottom
    }

    /**
     * Safe normalized drag range: keep all four handles fully inside the visible fill-start crop,
     * away from rounded clipping/card edges. Without this a persisted full-width ROI gets half-cut
     * handles after switching from FIT_CENTER to FILL_START.
     */
    private fun safeRoiBounds(): FloatArray {
        if (width == 0 || height == 0 || imageRect.width() <= 0f || imageRect.height() <= 0f) return floatArrayOf(0f, 0f, 1f, 1f)
        val visibleMaxX = min(1f, width / imageRect.width())
        val visibleMaxY = min(1f, height / imageRect.height())
        val insetX = min((visibleMaxX - MIN_WIDTH) / 2f, (handleRadius + 3f * density) / imageRect.width()).coerceAtLeast(0f)
        val insetY = min((visibleMaxY - MIN_HEIGHT) / 2f, (handleRadius + 3f * density) / imageRect.height()).coerceAtLeast(0f)
        return floatArrayOf(insetX, insetY, visibleMaxX - insetX, visibleMaxY - insetY)
    }

    private fun updateImageRect() {
        if (width == 0 || height == 0) return
        // PreviewView.ScaleType.FILL_START: fill the container, align to top-left (crop the far
        // edge when aspect ratios differ). The overlay and both OCR crops share this mapping.
        val scale = max(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
        val shownWidth = imageWidth * scale
        val shownHeight = imageHeight * scale
        imageRect.set(0f, 0f, shownWidth, shownHeight)
    }

    private fun roiToView(): RectF = RectF(
        imageRect.left + roi.left * imageRect.width(),
        imageRect.top + roi.top * imageRect.height(),
        imageRect.left + roi.right * imageRect.width(),
        imageRect.top + roi.bottom * imageRect.height(),
    )

    private fun viewToNormalized(x: Float, y: Float): PointF {
        val b = safeRoiBounds()
        return PointF(
            RoiGeometry.clampRangeStart((x - imageRect.left) / imageRect.width(), b[0], b[2]),
            RoiGeometry.clampRangeStart((y - imageRect.top) / imageRect.height(), b[1], b[3]),
        )
    }

    private fun corners(rect: RectF): Array<PointF> = arrayOf(
        PointF(rect.left, rect.top), PointF(rect.right, rect.top),
        PointF(rect.right, rect.bottom), PointF(rect.left, rect.bottom),
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        updateImageRect()
        if (imageRect.isEmpty) return
        val selected = roiToView()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.save()
        canvas.clipOutRect(selected)
        canvas.drawColor(Color.argb(96, 3, 10, 20))
        canvas.restore()
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(16, 125, 211, 252)
        canvas.drawRoundRect(selected, 14f * density, 14f * density, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * density
        paint.color = Color.parseColor("#7DD3FC")
        canvas.drawRoundRect(selected, 14f * density, 14f * density, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#0E7490")
        for (point in corners(selected)) canvas.drawCircle(point.x, point.y, handleRadius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * density
        paint.color = Color.WHITE
        for (point in corners(selected)) canvas.drawCircle(point.x, point.y, handleRadius, paint)
        val label = "ROI"
        paint.textSize = 11f * density
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        val textWidth = paint.measureText(label)
        val labelY = max(22f * density, selected.top - 11f * density)
        val labelLeft = selected.left.coerceAtMost(width - textWidth - 20f * density)
        val pill = RectF(labelLeft, labelY - 15f * density, labelLeft + textWidth + 16f * density, labelY + 7f * density)
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#D90B1726")
        canvas.drawRoundRect(pill, 10f * density, 10f * density, paint)
        paint.color = Color.WHITE
        canvas.drawText(label, labelLeft + 8f * density, labelY, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width == 0 || height == 0) return false
        updateImageRect()
        val selected = roiToView()
        val safe = safeRoiBounds()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; startRoi.set(roi)
                activeCorner = -1; draggingWhole = false
                val points = corners(selected)
                val hitRadius = max(handleRadius * 2.2f, 28f * density)
                activeCorner = points.indexOfFirst { hypot(it.x - event.x, it.y - event.y) <= hitRadius }
                if (activeCorner == -1 && selected.contains(event.x, event.y)) draggingWhole = true
                return activeCorner != -1 || draggingWhole
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeCorner == -1 && !draggingWhole) return false
                val down = viewToNormalized(downX, downY)
                val now = viewToNormalized(event.x, event.y)
                val dx = now.x - down.x
                val dy = now.y - down.y
                if (draggingWhole) {
                    val moved = RoiGeometry.translateWithinBounds(
                        startRoi.left, startRoi.top, startRoi.width(), startRoi.height(),
                        dx, dy, safe[0], safe[1], safe[2], safe[3],
                    )
                    roi.set(moved[0], moved[1], moved[2], moved[3])
                } else {
                    val minW = min(MIN_WIDTH, (safe[2] - safe[0]).coerceAtLeast(0f))
                    val minH = min(MIN_HEIGHT, (safe[3] - safe[1]).coerceAtLeast(0f))
                    when (activeCorner) {
                        0 -> {
                            roi.left = RoiGeometry.clampRangeStart(startRoi.left + dx, safe[0], roi.right - minW)
                            roi.top = RoiGeometry.clampRangeStart(startRoi.top + dy, safe[1], roi.bottom - minH)
                        }
                        1 -> {
                            roi.right = RoiGeometry.clampRangeStart(startRoi.right + dx, roi.left + minW, safe[2])
                            roi.top = RoiGeometry.clampRangeStart(startRoi.top + dy, safe[1], roi.bottom - minH)
                        }
                        2 -> {
                            roi.right = RoiGeometry.clampRangeStart(startRoi.right + dx, roi.left + minW, safe[2])
                            roi.bottom = RoiGeometry.clampRangeStart(startRoi.bottom + dy, roi.top + minH, safe[3])
                        }
                        3 -> {
                            roi.left = RoiGeometry.clampRangeStart(startRoi.left + dx, safe[0], roi.right - minW)
                            roi.bottom = RoiGeometry.clampRangeStart(startRoi.bottom + dy, roi.top + minH, safe[3])
                        }
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val changed = activeCorner != -1 || draggingWhole
                if (changed && event.actionMasked == MotionEvent.ACTION_UP) onRoiChanged?.invoke(RectF(roi))
                activeCorner = -1; draggingWhole = false
                return changed
            }
        }
        return super.onTouchEvent(event)
    }

    companion object {
        private const val MIN_WIDTH = 0.20f
        private const val MIN_HEIGHT = 0.08f
    }
}
