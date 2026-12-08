package com.ketab.reader.reader

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import com.ketab.reader.util.Fa
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The thin black line along the bottom of the reading screen, as in FBReader:
 * where the reader is, the time of day and the battery left.
 */
class ReaderRibbon(
    private val activity: Activity,
    private val page: TextView,
    private val battery: TextView,
    private val clock: TextView
) {

    private val handler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.US)

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 30_000L)
        }
    }

    fun start() {
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    fun stop() {
        handler.removeCallbacks(tick)
    }

    /** The page line, already formatted (e.g. «صفحهٔ ۱۷ از ۲۶۴»). */
    fun setPosition(text: String) {
        page.text = text
    }

    private fun refresh() {
        clock.text = Fa.digits(timeFormat.format(Date()))
        battery.text = batteryText()
    }

    private fun batteryText(): String {
        val status = try {
            // The battery broadcast is sticky, so no receiver has to be kept.
            activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }
        val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level < 0 || scale <= 0) return ""
        return Fa.percent(level.toFloat() / scale)
    }
}
