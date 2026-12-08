package com.ketab.reader.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.ketab.reader.R
import com.ketab.reader.data.ReaderFont
import com.ketab.reader.data.ReaderStyle
import com.ketab.reader.data.ReadingThemes
import com.ketab.reader.databinding.SheetReaderSettingsBinding
import com.ketab.reader.util.Fa
import java.util.Locale
import kotlin.math.roundToInt

class ReaderStyleSheet(
    private val activity: AppCompatActivity,
    initial: ReaderStyle,
    private val showTextOptions: Boolean,
    private val showCrop: Boolean,
    private val onStyleChanged: (ReaderStyle) -> Unit,
    private val onCrop: (() -> Unit)? = null
) {

    private var style: ReaderStyle = initial
    private var binding: SheetReaderSettingsBinding? = null
    private val density = activity.resources.displayMetrics.density

    fun show() {
        val dialog = BottomSheetDialog(activity)
        val b = SheetReaderSettingsBinding.inflate(activity.layoutInflater)
        dialog.setContentView(b.root)
        b.root.layoutDirection = View.LAYOUT_DIRECTION_LOCALE
        (b.root.parent as? View)?.layoutDirection = View.LAYOUT_DIRECTION_LOCALE
        binding = b

        b.nightSwitch.isChecked = style.night
        b.nightSwitch.setOnCheckedChangeListener { _, checked ->
            style = style.copy(night = checked)
            apply()
        }

        val chips = mapOf<Chip, ReaderFont>(
            b.chipVazir to ReaderFont.VAZIRMATN,
            b.chipSerif to ReaderFont.SERIF,
            b.chipSans to ReaderFont.SANS
        )
        when (style.font) {
            ReaderFont.VAZIRMATN -> b.chipVazir.isChecked = true
            ReaderFont.SERIF -> b.chipSerif.isChecked = true
            ReaderFont.SANS -> b.chipSans.isChecked = true
        }
        b.fontGroup.setOnCheckedStateChangeListener { group, ids ->
            val chip = ids.firstOrNull()?.let { id -> group.findViewById<Chip>(id) }
            val font = chips.entries.firstOrNull { it.key == chip }?.value
            if (font != null && font != style.font) {
                style = style.copy(font = font)
                apply()
            }
        }

        b.sizeValue.text = Fa.digits(style.fontSize)
        b.sizeSlider.value = style.fontSize.toFloat().coerceIn(14f, 32f)
        b.sizeSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            style = style.copy(fontSize = value.roundToInt().coerceIn(14, 32))
            b.sizeValue.text = Fa.digits(style.fontSize)
            apply()
        }

        b.lineValue.text = lineLabel(style.lineHeight)
        b.lineSlider.value = (style.lineHeight * 100f).roundToInt()
            .toFloat().coerceIn(130f, 240f)
        b.lineSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            style = style.copy(lineHeight = value / 100f)
            b.lineValue.text = lineLabel(style.lineHeight)
            apply()
        }

        if (!showTextOptions) {
            b.fontLabel.visibility = View.GONE
            b.fontGroup.visibility = View.GONE
            b.sizeBlock.visibility = View.GONE
            b.lineBlock.visibility = View.GONE
        }

        b.cropRow.visibility = if (showCrop) View.VISIBLE else View.GONE
        b.cropButton.setOnClickListener {
            dialog.dismiss()
            onCrop?.invoke()
        }

        buildSwatches(b)
        updatePreview(b)

        dialog.show()
        (b.root.parent as? View)?.layoutDirection = View.LAYOUT_DIRECTION_LOCALE
    }

    private fun apply() {
        onStyleChanged(style)
        binding?.let { updatePreview(it) }
    }

    private fun buildSwatches(b: SheetReaderSettingsBinding) {
        b.themeRow.removeAllViews()
        val size = dp(46)
        ReadingThemes.ALL.forEach { theme ->
            val selected = theme.id == style.theme.id
            val holder = FrameLayout(activity).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).also { it.marginEnd = dp(10) }
                isClickable = true
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(
                        dp(2),
                        if (selected) ContextCompat.getColor(activity, R.color.copper) else Color.TRANSPARENT
                    )
                }
            }
            val circle = View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(theme.bg)
                    setStroke(dp(1), 0x22000000)
                }
            }
            holder.addView(circle, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
            if (selected) {
                val check = ImageView(activity).apply {
                    setImageResource(R.drawable.ic_check)
                    setColorFilter(theme.fg)
                }
                holder.addView(check, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
            }
            holder.contentDescription = activity.getString(theme.labelRes)
            holder.setOnClickListener {
                style = style.copy(theme = theme)
                buildSwatches(b)
                apply()
            }
            b.themeRow.addView(holder)
        }
    }

    private fun updatePreview(b: SheetReaderSettingsBinding) {
        b.preview.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(style.bg)
            setStroke(dp(1), 0x22000000)
        }
        b.preview.setTextColor(style.fg)
        b.preview.textSize = style.fontSize.toFloat()
        b.preview.setLineSpacing(0f, style.lineHeight)
        b.preview.typeface = when (style.font) {
            ReaderFont.VAZIRMATN -> ResourcesCompat.getFont(activity, R.font.vazirmatn_regular)
            ReaderFont.SERIF -> Typeface.SERIF
            ReaderFont.SANS -> Typeface.SANS_SERIF
        }
    }

    private fun lineLabel(value: Float): String {
        val text = String.format(Locale.US, "%.1f", value)
        return if (Fa.usePersian) Fa.digits(text).replace('.', '٫') else text
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()
}
