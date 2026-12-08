package com.ketab.reader.format

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders PDF pages into bitmaps, optionally limited to a crop rectangle
 * (fractions of the page) so margins can be trimmed like FBReader's crop.
 */
class PdfEngine(descriptor: ParcelFileDescriptor) : Closeable {

    /** Reads a document the storage framework opened, so nothing is copied. */
    constructor(file: File) : this(
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    )

    private val descriptor = descriptor
    private val renderer = PdfRenderer(descriptor)

    val pageCount: Int get() = renderer.pageCount

    data class Rendered(
        val bitmap: Bitmap,
        /** Cropped page aspect ratio: width / height. */
        val aspect: Float
    )

    @Synchronized
    fun render(pageIndex: Int, crop: RectF?, targetWidth: Int, maxPx: Int = 2000): Rendered {
        val index = pageIndex.coerceIn(0, pageCount - 1)
        val page = renderer.openPage(index)
        try {
            val pageWidth = page.width.toFloat()
            val pageHeight = page.height.toFloat()
            val c = crop ?: RectF(0f, 0f, 1f, 1f)

            val cropWidth = max(1f, pageWidth * (c.right - c.left))
            val cropHeight = max(1f, pageHeight * (c.bottom - c.top))

            var scale = targetWidth.toFloat() / cropWidth
            scale = min(scale, maxPx / max(cropWidth, cropHeight))
            if (scale.isNaN() || scale <= 0f) scale = 1f

            val bitmapWidth = max(1, (cropWidth * scale).roundToInt())
            val bitmapHeight = max(1, (cropHeight * scale).roundToInt())

            val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)

            val matrix = Matrix()
            matrix.setScale(scale, scale)
            matrix.postTranslate(-c.left * pageWidth * scale, -c.top * pageHeight * scale)
            page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

            return Rendered(bitmap, bitmapWidth.toFloat() / bitmapHeight.toFloat())
        } finally {
            page.close()
        }
    }

    @Synchronized
    override fun close() {
        try {
            renderer.close()
        } catch (_: Throwable) {
        }
        try {
            descriptor.close()
        } catch (_: Throwable) {
        }
    }
}
