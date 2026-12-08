package com.ketab.reader.reader

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import com.ketab.reader.R
import com.ketab.reader.data.Book
import com.ketab.reader.data.LibraryStore
import com.ketab.reader.data.ReaderStyle
import com.ketab.reader.data.SettingsStore
import com.ketab.reader.databinding.ActivityPdfReaderBinding
import com.ketab.reader.format.PdfEngine
import com.ketab.reader.ui.ReaderStyleSheet
import com.ketab.reader.util.AppLocale
import com.ketab.reader.util.Fa
import com.ketab.reader.util.Immersive
import java.util.concurrent.Executors

/**
 * PDF reader: renders pages with a crop that trims margins, background tints
 * and a night mode that inverts the page, plus pinch zoom and tap-to-turn.
 */
class PdfReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"
        const val EXTRA_PAGE = "page"
    }

    private lateinit var binding: ActivityPdfReaderBinding
    private lateinit var store: LibraryStore
    private lateinit var settings: SettingsStore
    private lateinit var book: Book
    private lateinit var ribbon: ReaderRibbon

    private var style = ReaderStyle()
    private var engine: PdfEngine? = null
    private var pageIndex = 0
    private var crop: RectF? = null
    private var renderToken = 0
    private var chromeExpanded = false
    private var ready = false
    private var pendingPage = -1

    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private val cropLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                crop = settings.crop(book.id)
                renderPage(resetZoom = true)
                Toast.makeText(this, R.string.crop_applied, Toast.LENGTH_SHORT).show()
            }
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPdfReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Immersive.enable(this)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        store = LibraryStore(this)
        settings = SettingsStore(this)
        ribbon = ReaderRibbon(this, binding.ribbonPage, binding.ribbonBattery, binding.ribbonClock)

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        val found = bookId?.let { store.find(it) }
        if (found == null) {
            finish()
            return
        }
        book = found
        style = settings.style(book)
        val requestedPage = intent.getIntExtra(EXTRA_PAGE, -1)
        pageIndex = if (requestedPage >= 0) requestedPage else book.pageIndex

        applyInsets()
        bindChrome()
        paintChrome()
        loadDocument()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.topBar.updateLayoutParams<FrameLayout.LayoutParams> {
                topMargin = safe.top + dp(8)
            }
            // The ribbon stays glued to the bottom edge. A hidden navigation bar
            // still reports an inset on some devices, and following it left a
            // band of page colour underneath. The page ends at the ribbon and
            // the floating toolbar sits above it.
            binding.pageView.updateLayoutParams<FrameLayout.LayoutParams> {
                bottomMargin = dp(16)
            }
            binding.bottomBar.updateLayoutParams<FrameLayout.LayoutParams> {
                bottomMargin = safe.bottom + dp(16 + 8)
            }
            insets
        }
    }

    private fun bindChrome() {
        binding.back.setOnClickListener { finish() }
        binding.bookmarks.setOnClickListener { showBookmarks() }
        binding.settings.setOnClickListener { showSettings() }
        binding.cropButton.setOnClickListener { launchCrop() }
        binding.prevPage.setOnClickListener { turn(-1) }
        binding.nextPage.setOnClickListener { turn(1) }
        binding.collapseButton.setOnClickListener { setChrome(false) }
    }

    /**
     * The toolbar starts as a single round button. Tapping the page opens the
     * chrome and the system bars; tapping again returns to full screen.
     */
    private fun setChrome(expanded: Boolean, animate: Boolean = true) {
        chromeExpanded = expanded
        setSystemBarsVisible(expanded)
        for (bar in listOf(binding.topBar, binding.bottomBar)) {
            if (expanded) {
                bar.visibility = View.VISIBLE
                bar.animate().cancel()
                if (animate) {
                    bar.alpha = 0f
                    bar.animate().alpha(1f).setDuration(160).start()
                } else {
                    bar.alpha = 1f
                }
            } else {
                bar.animate().cancel()
                if (animate) {
                    bar.animate().alpha(0f).setDuration(140).withEndAction {
                        bar.visibility = View.GONE
                    }.start()
                } else {
                    bar.alpha = 0f
                    bar.visibility = View.GONE
                }
            }
        }
    }

    private fun setSystemBarsVisible(visible: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onResume() {
        super.onResume()
        ribbon.start()
        if (!chromeExpanded) setSystemBarsVisible(false)
    }

    private fun loadDocument() {
        binding.loading.visibility = View.VISIBLE
        io.execute {
            try {
                val opened = store.pdfEngine(book)
                ui.post { onEngineReady(opened) }
            } catch (_: Throwable) {
                ui.post {
                    Toast.makeText(this, R.string.pdf_protected, Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    private fun onEngineReady(opened: PdfEngine) {
        if (isFinishing || isDestroyed) {
            opened.close()
            return
        }
        engine = opened
        if (opened.pageCount <= 0) {
            Toast.makeText(this, R.string.open_failed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        ready = true
        pageIndex = book.pageIndex.coerceIn(0, opened.pageCount - 1)
        crop = settings.crop(book.id)

        binding.title.text = book.title
        binding.pageSeek.max = (opened.pageCount - 1).coerceAtLeast(0)
        binding.pageSeek.progress = pageIndex
        binding.pageSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) {
                    pendingPage = value
                    binding.pageLabel.text = getString(
                        R.string.page_of,
                        Fa.digits(value + 1),
                        Fa.digits(opened.pageCount)
                    )
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                val target = pendingPage
                pendingPage = -1
                if (target >= 0 && target != pageIndex) jumpTo(target)
            }
        })

        binding.pageView.onTapZone = { zone ->
            when (zone) {
                PdfPageView.Zone.CENTER -> setChrome(!chromeExpanded)
                PdfPageView.Zone.LEFT -> turn(if (style.rtl) 1 else -1)
                PdfPageView.Zone.RIGHT -> turn(if (style.rtl) -1 else 1)
            }
        }
        binding.pageView.onSwipe = { delta -> turn(delta) }
        binding.pageView.onZoomSettled = { zoom ->
            val renderedWidth = binding.pageView.pageBitmap?.width ?: 0
            if (zoom > 1.02f && binding.pageView.width * zoom > renderedWidth * 1.15f) {
                renderPage(resetZoom = false)
            }
        }
        binding.pageView.onPageRequested = { renderPage(resetZoom = false) }

        paintChrome()
        updateLabels()
        renderPage(resetZoom = true)
    }

    private fun renderPage(resetZoom: Boolean) {
        val engine = engine ?: return
        if (resetZoom) binding.pageView.resetZoom()

        val viewWidth = binding.pageView.width
        if (viewWidth <= 0) {
            binding.pageView.post { renderPage(resetZoom = false) }
            return
        }

        val zoom = binding.pageView.zoomFactor.coerceIn(1f, 2.2f)
        val targetWidth = (viewWidth * zoom * 1.05f).toInt().coerceIn(600, 2000)
        val token = ++renderToken
        val index = pageIndex
        val cropSnapshot = crop?.let { RectF(it) }

        if (binding.pageView.pageBitmap == null) {
            binding.loading.visibility = View.VISIBLE
        }

        io.execute {
            try {
                val rendered = engine.render(index, cropSnapshot, targetWidth)
                ui.post {
                    if (token != renderToken || isFinishing || isDestroyed) {
                        rendered.bitmap.recycle()
                        return@post
                    }
                    binding.pageView.setPage(rendered.bitmap, rendered.aspect)
                    binding.loading.visibility = View.GONE
                    updateLabels()
                }
            } catch (_: Throwable) {
                ui.post { binding.loading.visibility = View.GONE }
            }
        }
    }

    private fun turn(delta: Int) {
        val engine = engine ?: return
        val target = (pageIndex + delta).coerceIn(0, engine.pageCount - 1)
        if (target == pageIndex) return
        saveProgress()
        pageIndex = target
        binding.pageSeek.progress = pageIndex
        updateLabels()
        renderPage(resetZoom = true)
    }

    private fun jumpTo(target: Int) {
        val engine = engine ?: return
        val page = target.coerceIn(0, engine.pageCount - 1)
        if (page == pageIndex) return
        saveProgress()
        pageIndex = page
        binding.pageSeek.progress = pageIndex
        updateLabels()
        renderPage(resetZoom = true)
    }

    private fun updateLabels() {
        val engine = engine ?: return
        val position = getString(
            R.string.page_of,
            Fa.digits(pageIndex + 1),
            Fa.digits(engine.pageCount)
        )
        binding.pageLabel.text = position
        ribbon.setPosition(position)
        val progress = (pageIndex + 1f) / engine.pageCount.coerceAtLeast(1)
        binding.subtitle.text = Fa.percent(progress)
        binding.prevPage.isEnabled = pageIndex > 0
        binding.nextPage.isEnabled = pageIndex < engine.pageCount - 1
        binding.prevPage.alpha = if (pageIndex > 0) 1f else 0.35f
        binding.nextPage.alpha = if (pageIndex < engine.pageCount - 1) 1f else 0.35f
    }

    private fun showBookmarks() {
        val target = BookmarkTarget(chapter = 0, page = pageIndex, locator = "", title = "")
        ReaderDialogs.showBookmarks(this, store, book, target) { bookmark ->
            jumpTo(bookmark.page)
        }
    }

    private fun showSettings() {
        ReaderStyleSheet(
            activity = this,
            initial = style,
            showTextOptions = false,
            showCrop = true,
            onStyleChanged = { updated ->
                style = updated
                settings.saveStyle(book.id, updated)
                paintChrome()
                updateLabels()
            },
            onCrop = { launchCrop() }
        ).show()
    }

    private fun launchCrop() {
        val intent = Intent(this, CropActivity::class.java)
            .putExtra(CropActivity.EXTRA_BOOK_ID, book.id)
            .putExtra(CropActivity.EXTRA_PAGE, pageIndex)
        cropLauncher.launch(intent)
    }

    private fun paintChrome() {
        binding.root.setBackgroundColor(style.bg)
        binding.pageView.pageBackground = style.bg
        binding.pageView.pageForeground = style.fg
        // Dark page colours (dusk, night) invert the rendered page, so the text
        // turns light instead of staying black on a dark sheet.
        binding.pageView.night = isDark

        val barColor = barColor()
        val strokeColor = strokeColor()
        binding.topBar.background = barBackground(barColor, strokeColor)
        binding.bottomBar.background = barBackground(barColor, strokeColor)
        binding.title.setTextColor(style.fg)
        binding.subtitle.setTextColor(blend(0.65f))
        binding.pageLabel.setTextColor(blend(0.75f))
        listOf(
            binding.back, binding.bookmarks, binding.cropButton, binding.settings,
            binding.collapseButton, binding.prevPage, binding.nextPage
        ).forEach { it.setColorFilter(style.fg) }

        binding.pageSeek.progressTintList = android.content.res.ColorStateList.valueOf(style.fg)
        binding.pageSeek.thumbTintList = android.content.res.ColorStateList.valueOf(style.fg)

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }

    private fun saveProgress() {
        val engine = engine ?: return
        val progress = (pageIndex + 1f) / engine.pageCount.coerceAtLeast(1)
        store.updatePdfPosition(book.id, pageIndex, engine.pageCount, progress)
    }

    override fun onPause() {
        super.onPause()
        ribbon.stop()
        if (ready) saveProgress()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
        engine?.close()
        engine = null
    }

    private val isDark: Boolean get() = style.night || style.theme.isDark

    private fun barColor(): Int =
        if (isDark) 0xFF141417.toInt() else 0xFFFFFDF8.toInt()

    private fun strokeColor(): Int = if (isDark) 0x33FFFFFF else 0x14000000

    private fun barBackground(color: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(color)
            setStroke(dp(1), stroke)
        }

    private fun blend(alpha: Float): Int = ColorUtils.blendARGB(style.bg, style.fg, alpha)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
