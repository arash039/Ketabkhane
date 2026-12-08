package com.ketab.reader.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.ketab.reader.R
import com.ketab.reader.data.Book
import java.io.File
import java.util.concurrent.Executors

class CoverLoader(context: Context) {

    private val coversDir = File(context.filesDir, "library/covers")
    private val cache = object : LruCache<String, Bitmap>(10 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun load(book: Book, target: ImageView, targetWidth: Int = 540) {
        target.tag = book.id
        val cached = cache.get(book.id)
        if (cached != null) {
            target.setImageBitmap(cached)
            return
        }
        target.setImageResource(R.drawable.bg_cover_placeholder)

        val file = book.coverFile?.let { File(coversDir, it) }
        if (file == null || !file.exists()) return

        executor.execute {
            val bitmap = decode(file, targetWidth)
            if (bitmap != null) {
                cache.put(book.id, bitmap)
                main.post {
                    if (target.tag == book.id) target.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun decode(file: File, targetWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2

        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return try {
            BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
