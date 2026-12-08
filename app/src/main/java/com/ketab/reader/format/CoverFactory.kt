package com.ketab.reader.format

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import com.ketab.reader.util.Fonts
import kotlin.math.abs

object CoverFactory {

    fun placeholder(context: Context, title: String, seed: String): Bitmap {
        val width = 480
        val height = 720
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val hue = (abs(seed.hashCode()) % 360).toFloat()
        val top = Color.HSVToColor(floatArrayOf(hue, 0.34f, 0.52f))
        val bottom = Color.HSVToColor(floatArrayOf((hue + 42f) % 360f, 0.46f, 0.30f))
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(), top, bottom, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), background)

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRect(26f, 26f, width - 26f, height - 26f, border)

        val letter = title.trim().firstOrNull()?.toString() ?: "ک"
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xEEF7F3EA.toInt()
            textSize = 210f
            textAlign = Paint.Align.CENTER
            typeface = Fonts.bold(context)
        }
        val metrics = text.fontMetrics
        canvas.drawText(
            letter,
            width / 2f,
            height / 2f - (metrics.ascent + metrics.descent) / 2f,
            text
        )
        return bitmap
    }
}
