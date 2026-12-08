package com.ketab.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/**
 * Draws one PDF page with pinch zoom, pan, tap zones and a colour filter that
 * provides sepia/background tints in day mode and inverted colours at night.
 */
class PdfPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Zone { LEFT, CENTER, RIGHT }

    var pageBitmap: Bitmap? = null
        private set

    private var pageAspect = 0.7f
    private var zoom = 1f
    private var baseZoom = 1f
    private var panX = 0f
    private var panY = 0f

    var pageBackground: Int = Color.WHITE
        set(value) {
            field = value
            filter = buildFilter()
            invalidate()
        }

    var pageForeground: Int = Color.BLACK
        set(value) {
            field = value
            filter = buildFilter()
            invalidate()
        }

    var night: Boolean = false
        set(value) {
            field = value
            filter = buildFilter()
            invalidate()
        }

    var onTapZone: ((Zone) -> Unit)? = null
    var onSwipe: ((Int) -> Unit)? = null
    var onZoomSettled: ((Float) -> Unit)? = null
    var onPageRequested: (() -> Unit)? = null

    val zoomFactor: Float get() = zoom

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var filter: ColorFilter? = buildFilter()

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                baseZoom = zoom
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom = (baseZoom * detector.scaleFactor).coerceIn(1f, 5f)
                clampPan()
                invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                if (zoom < 1.03f) {
                    zoom = 1f
                    panX = 0f
                    panY = 0f
                }
                invalidate()
                onZoomSettled?.invoke(zoom)
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (zoom > 1.001f) {
                    panX -= distanceX
                    panY -= distanceY
                    clampPan()
                    invalidate()
                    return true
                }
                return false
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (zoom <= 1.001f && abs(velocityX) > 900f) {
                    onSwipe?.invoke(if (velocityX < 0f) 1 else -1)
                    return true
                }
                return false
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val third = width / 3f
                val zone = when {
                    e.x < third -> Zone.LEFT
                    e.x > width - third -> Zone.RIGHT
                    else -> Zone.CENTER
                }
                onTapZone?.invoke(zone)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoom = if (zoom > 1.2f) 1f else 2.6f
                if (zoom == 1f) {
                    panX = 0f
                    panY = 0f
                }
                invalidate()
                onZoomSettled?.invoke(zoom)
                return true
            }
        }
    )

    init {
        isClickable = true
    }

    fun setPage(bitmap: Bitmap, aspect: Float) {
        val previous = pageBitmap
        pageBitmap = bitmap
        pageAspect = if (aspect > 0f) aspect else bitmap.width.toFloat() / bitmap.height
        if (previous != null && previous !== bitmap && !previous.isRecycled) previous.recycle()
        invalidate()
    }

    fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clampPan()
        onPageRequested?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(pageBackground)
        val bitmap = pageBitmap ?: return
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        if (viewWidth <= 0f || viewHeight <= 0f) return

        val fit = fitRect(viewWidth, viewHeight)
        val drawWidth = fit.width() * zoom
        val drawHeight = fit.height() * zoom
        val left = viewWidth / 2f - drawWidth / 2f + panX
        val top = viewHeight / 2f - drawHeight / 2f + panY

        paint.colorFilter = filter
        canvas.drawBitmap(bitmap, null, RectF(left, top, left + drawWidth, top + drawHeight), paint)
    }

    private fun fitRect(viewWidth: Float, viewHeight: Float): RectF {
        var widthFit = viewWidth
        var heightFit = viewWidth / pageAspect
        if (heightFit > viewHeight) {
            heightFit = viewHeight
            widthFit = viewHeight * pageAspect
        }
        val left = (viewWidth - widthFit) / 2f
        val top = (viewHeight - heightFit) / 2f
        return RectF(left, top, left + widthFit, top + heightFit)
    }

    private fun clampPan() {
        if (width <= 0 || height <= 0) return
        val fit = fitRect(width.toFloat(), height.toFloat())
        val maxX = max(0f, (fit.width() * zoom - width) / 2f)
        val maxY = max(0f, (fit.height() * zoom - height) / 2f)
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
    }

    private fun buildFilter(): ColorFilter {
        val tint = if (night) pageForeground else pageBackground
        val tr = Color.red(tint) / 255f
        val tg = Color.green(tint) / 255f
        val tb = Color.blue(tint) / 255f
        val sign = if (night) -1f else 1f

        val matrix = floatArrayOf(
            sign * tr, 0f, 0f, 0f, if (night) 255f * tr else 0f,
            0f, sign * tg, 0f, 0f, if (night) 255f * tg else 0f,
            0f, 0f, sign * tb, 0f, if (night) 255f * tb else 0f,
            0f, 0f, 0f, 1f, 0f
        )
        return ColorMatrixColorFilter(ColorMatrix(matrix))
    }
}
