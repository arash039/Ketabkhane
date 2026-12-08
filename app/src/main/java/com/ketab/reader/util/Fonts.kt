package com.ketab.reader.util

import android.content.Context
import android.graphics.Typeface

object Fonts {

    private var boldTypeface: Typeface? = null
    private var regularTypeface: Typeface? = null

    fun bold(context: Context): Typeface {
        boldTypeface?.let { return it }
        val typeface = try {
            Typeface.createFromAsset(context.assets, "fonts/Vazirmatn-Bold.ttf")
        } catch (_: Throwable) {
            Typeface.DEFAULT_BOLD
        }
        boldTypeface = typeface
        return typeface
    }

    fun regular(context: Context): Typeface {
        regularTypeface?.let { return it }
        val typeface = try {
            Typeface.createFromAsset(context.assets, "fonts/Vazirmatn-Regular.ttf")
        } catch (_: Throwable) {
            Typeface.DEFAULT
        }
        regularTypeface = typeface
        return typeface
    }
}
