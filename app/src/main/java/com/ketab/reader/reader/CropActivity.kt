package com.ketab.reader.reader

import android.content.Context
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import com.ketab.reader.R
import com.ketab.reader.data.LibraryStore
import com.ketab.reader.data.SettingsStore
import com.ketab.reader.databinding.ActivityCropBinding
import com.ketab.reader.format.PdfEngine
import com.ketab.reader.util.AppLocale
import com.ketab.reader.util.Immersive
import java.util.concurrent.Executors

/**
 * Lets the reader trim page margins by dragging a rectangle, FBReader style.
 * The result is stored as page fractions and applies to every page of the book.
 */
class CropActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"
        const val EXTRA_PAGE = "page"
    }

    private lateinit var binding: ActivityCropBinding
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var engine: PdfEngine? = null
    private var bookId: String? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCropBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Immersive.enable(this)

        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            binding.hint.updateLayoutParams<FrameLayout.LayoutParams> { topMargin = safe.top }
            binding.actionBar.updateLayoutParams<FrameLayout.LayoutParams> {
                bottomMargin = safe.bottom
            }
            binding.cropView.setPadding(
                0,
                safe.top + (72 * density).toInt(),
                0,
                safe.bottom + (96 * density).toInt()
            )
            insets
        }

        val store = LibraryStore(this)
        val settings = SettingsStore(this)
        val id = intent.getStringExtra(EXTRA_BOOK_ID)
        val book = id?.let { store.find(it) }
        if (book == null) {
            finish()
            return
        }
        bookId = book.id

        settings.crop(book.id)?.let { existing ->
            binding.cropView.selection.set(existing)
        }

        binding.cancel.setOnClickListener { finish() }
        binding.reset.setOnClickListener { binding.cropView.resetSelection() }
        binding.apply.setOnClickListener {
            val selection = RectF(binding.cropView.selection)
            settings.saveCrop(book.id, selection)
            setResult(RESULT_OK)
            finish()
        }

        val page = intent.getIntExtra(EXTRA_PAGE, 0)
        val targetWidth = (resources.displayMetrics.widthPixels * 1.4f)
            .toInt().coerceIn(800, 1800)

        io.execute {
            try {
                val opened = store.pdfEngine(book)
                engine = opened
                val rendered = opened.render(page, null, targetWidth)
                ui.post {
                    binding.cropView.bitmap = rendered.bitmap
                    binding.progress.visibility = View.GONE
                }
            } catch (_: Throwable) {
                ui.post {
                    binding.progress.visibility = View.GONE
                    binding.hint.text = getString(R.string.open_failed)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
        engine?.close()
        engine = null
    }
}
