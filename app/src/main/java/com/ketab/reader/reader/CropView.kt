package com.ketab.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Shows a page image and lets the reader drag a rectangle's corners to trim
 * margins. The selection is stored in page fractions (0..1).
 */
class CropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var bitmap: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    val selection = RectF(0f, 0f, 1f, 1f)

    private val imageRect = RectF()
    private var activeHandle = -1
    private var lastX = 0f
    private var lastY = 0f

    private val density = resources.displayMetrics.density

    private val dimPaint = Paint().apply { color = 0xC2000000.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x77000000
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x38FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateImageRect()
    }

    private fun updateImageRect() {
        val page = bitmap ?: return
        val availableWidth = width - paddingLeft - paddingRight
        val availableHeight = height - paddingTop - paddingBottom
        if (availableWidth <= 0 || availableHeight <= 0) return

        val aspect = page.width.toFloat() / page.height
        var fitWidth = availableWidth.toFloat()
        var fitHeight = fitWidth / aspect
        if (fitHeight > availableHeight) {
            fitHeight = availableHeight.toFloat()
            fitWidth = fitHeight * aspect
        }
        val left = paddingLeft + (availableWidth - fitWidth) / 2f
        val top = paddingTop + (availableHeight - fitHeight) / 2f
        imageRect.set(left, top, left + fitWidth, top + fitHeight)
    }

    /** Full-page selection. */
    fun resetSelection() {
        selection.set(0f, 0f, 1f, 1f)
        invalidate()
    }

    private fun selectionInView(): RectF = RectF(
        imageRect.left + selection.left * imageRect.width(),
        imageRect.top + selection.top * imageRect.height(),
        imageRect.left + selection.right * imageRect.width(),
        imageRect.top + selection.bottom * imageRect.height()
    )

    private fun handles(): FloatArray {
        val box = selectionInView()
        return floatArrayOf(
            box.left, box.top,
            box.right, box.top,
            box.right, box.bottom,
            box.left, box.bottom
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val page = bitmap ?: return
        updateImageRect()
        canvas.drawBitmap(page, null, imageRect, null)

        val box = selectionInView()
        canvas.drawRect(imageRect.left, imageRect.top, imageRect.right, box.top, dimPaint)
        canvas.drawRect(imageRect.left, box.bottom, imageRect.right, imageRect.bottom, dimPaint)
        canvas.drawRect(imageRect.left, box.top, box.left, box.bottom, dimPaint)
        canvas.drawRect(box.right, box.top, imageRect.right, box.bottom, dimPaint)

        canvas.drawRect(box, borderPaint)
        canvas.drawLine(box.left + box.width() / 3f, box.top, box.left + box.width() / 3f, box.bottom, gridPaint)
        canvas.drawLine(box.left + box.width() * 2f / 3f, box.top, box.left + box.width() * 2f / 3f, box.bottom, gridPaint)
        canvas.drawLine(box.left, box.top + box.height() / 3f, box.right, box.top + box.height() / 3f, gridPaint)
        canvas.drawLine(box.left, box.top + box.height() * 2f / 3f, box.right, box.top + box.height() * 2f / 3f, gridPaint)

        val coords = handles()
        val radius = dp(9f)
        for (i in 0 until 4) {
            val x = coords[i * 2]
            val y = coords[i * 2 + 1]
            canvas.drawCircle(x, y, radius, handlePaint)
            canvas.drawCircle(x, y, radius, handleStroke)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null || imageRect.isEmpty) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val coords = handles()
                var closest = -1
                var closestDistance = dp(48f)
                for (i in 0 until 4) {
                    val distance = hypot(coords[i * 2] - event.x, coords[i * 2 + 1] - event.y)
                    if (distance < closestDistance) {
                        closestDistance = distance
                        closest = i
                    }
                }
                if (closest >= 0) {
                    activeHandle = closest
                } else if (selectionInView().contains(event.x, event.y)) {
                    activeHandle = 4
                    lastX = event.x
                    lastY = event.y
                } else {
                    return false
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activeHandle < 0) return false
                if (activeHandle == 4) {
                    val dx = (event.x - lastX) / imageRect.width()
                    val dy = (event.y - lastY) / imageRect.height()
                    moveSelection(dx, dy)
                    lastX = event.x
                    lastY = event.y
                } else {
                    dragHandle(activeHandle, event.x, event.y)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeHandle = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dragHandle(handle: Int, x: Float, y: Float) {
        val fx = ((x - imageRect.left) / imageRect.width()).coerceIn(0f, 1f)
        val fy = ((y - imageRect.top) / imageRect.height()).coerceIn(0f, 1f)
        val minSize = 0.08f
        when (handle) {
            0 -> {
                selection.left = min(fx, selection.right - minSize)
                selection.top = min(fy, selection.bottom - minSize)
            }
            1 -> {
                selection.right = fx.coerceAtLeast(selection.left + minSize)
                selection.top = min(fy, selection.bottom - minSize)
            }
            2 -> {
                selection.right = fx.coerceAtLeast(selection.left + minSize)
                selection.bottom = fy.coerceAtLeast(selection.top + minSize)
            }
            3 -> {
                selection.left = min(fx, selection.right - minSize)
                selection.bottom = fy.coerceAtLeast(selection.top + minSize)
            }
        }
    }

    private fun moveSelection(dx: Float, dy: Float) {
        val width = selection.width()
        val height = selection.height()
        var left = (selection.left + dx).coerceIn(0f, 1f - width)
        var top = (selection.top + dy).coerceIn(0f, 1f - height)
        if (left < 0f) left = 0f
        if (top < 0f) top = 0f
        selection.set(left, top, left + width, top + height)
    }

    private fun dp(value: Float): Float = value * density
}
