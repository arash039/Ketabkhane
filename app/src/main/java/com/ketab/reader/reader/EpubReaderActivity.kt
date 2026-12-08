package com.ketab.reader.reader

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import com.ketab.reader.R
import com.ketab.reader.data.Book
import com.ketab.reader.data.Highlight
import com.ketab.reader.data.LibraryStore
import com.ketab.reader.data.ReaderStyle
import com.ketab.reader.data.SettingsStore
import com.ketab.reader.databinding.ActivityEpubReaderBinding
import com.ketab.reader.databinding.DialogFootnoteBinding
import com.ketab.reader.format.EpubExtractor
import com.ketab.reader.format.EpubParser
import com.ketab.reader.format.FootnoteText
import com.ketab.reader.ui.ReaderStyleSheet
import com.ketab.reader.util.AppLocale
import com.ketab.reader.util.Fa
import com.ketab.reader.util.Immersive
import java.io.File
import java.util.concurrent.Executors

/**
 * Renders EPUB chapters as fixed pages: the chapter is laid out in CSS columns
 * the size of the screen, so the text always fits and the rest flows onto the
 * following pages, which are reached by tapping the left or right side.
 */
class EpubReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "book_id"
        const val EXTRA_CHAPTER = "chapter"
        const val EXTRA_PAGE = "page"

        /** Tells the page script to keep the current reading position. */
        private const val KEEP_POSITION = -2

        /** Tells the page script to open the last page of the chapter. */
        private const val LAST_PAGE = -1

        private const val PAGE_PREFS = "page_counts"

        /** The page slider works in fractions, so it stays smooth for any book. */
        private const val SEEK_STEPS = 1000
    }

    private lateinit var binding: ActivityEpubReaderBinding
    private lateinit var store: LibraryStore
    private lateinit var settings: SettingsStore
    private lateinit var book: Book
    private lateinit var ribbon: ReaderRibbon

    private var style = ReaderStyle()
    private var chapters: List<EpubParser.Chapter> = emptyList()
    private var extractedDir: File? = null
    private var chapterIndex = 0
    private var pageIndex = 0
    private var pageCount = 1
    private var pendingPage: Int? = null
    private var pendingSeekFraction = -1f
    private var startChapter = -1
    private var startPage = -1
    private var ready = false
    private var chromeExpanded = false

    /** Pages measured for every chapter, so the whole book has one page count. */
    private var chapterPages: IntArray = IntArray(0)
    private var chapterStarts: IntArray = IntArray(0)
    private var bookPageCount = 0
    private var countsReady = false
    private var countsSignature = ""
    private var measureView: WebView? = null
    private var measureUrl = ""
    private var measureIndex = 0
    private var measureGeneration = 0
    private var measureChapterToken = 0
    private var measureTimer: Runnable? = null
    private var measuringChapters = false
    private var seeking = false
    private var paginationDebounce: Runnable? = null
    private var progressSave: Runnable? = null

    private var chapterHighlights: List<Highlight> = emptyList()
    private var chapterToken = 0
    private var pageKnown = false
    private var selectionText = ""
    private var selectionStart = -1
    private var selectionEnd = -1
    private var hideSelectionTask: Runnable? = null

    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEpubReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // The page is revealed only after its columns are laid out, so the
        // browser's first unstyled render is never visible as a jump or shrink.
        binding.webView.alpha = 0f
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
        chapterIndex = book.chapterIndex
        startChapter = intent.getIntExtra(EXTRA_CHAPTER, -1)
        startPage = intent.getIntExtra(EXTRA_PAGE, -1)

        applyInsets()
        bindChrome()
        paintChrome()
        updateChrome()
        loadBook()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.topBar.updateLayoutParams<FrameLayout.LayoutParams> {
                topMargin = safe.top + dp(8)
            }
            binding.bottomBar.updateLayoutParams<FrameLayout.LayoutParams> {
                bottomMargin = safe.bottom + dp(16 + 8)
            }
            // The page is one screenful, so it only needs to clear the system bars;
            // the text margins themselves are set by the page script. The extra
            // bottom room keeps the last line out from under the status ribbon,
            // which stays glued to the bottom edge whatever the insets say.
            binding.webView.setPadding(0, safe.top + dp(6), 0, dp(6 + 16))
            binding.selectionBar.updateLayoutParams<FrameLayout.LayoutParams> {
                bottomMargin = safe.bottom + dp(16 + 8)
            }
            insets
        }
    }

    private fun bindChrome() {
        binding.back.setOnClickListener { finish() }
        binding.toc.setOnClickListener { showToc() }
        binding.bookmarks.setOnClickListener { showBookmarks() }
        binding.settings.setOnClickListener { showSettings() }
        binding.prevChapter.setOnClickListener { turnPage(-1) }
        binding.nextChapter.setOnClickListener { turnPage(1) }
        binding.collapseButton.setOnClickListener { setChrome(false) }
        binding.highlightButton.setOnClickListener { addHighlight() }
        binding.pageSeek.max = SEEK_STEPS
        binding.pageSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                val fraction = value.toFloat() / SEEK_STEPS
                pendingSeekFraction = fraction
                val target = fractionTarget(fraction)
                binding.progressLabel.text = if (target[2] >= 0) {
                    getString(R.string.page_of, Fa.digits(target[2] + 1), Fa.digits(bookPageCount)) +
                        " • " + Fa.percent((target[2] + 1f) / bookPageCount)
                } else {
                    Fa.percent(fraction)
                }
                // Pages inside this chapter follow the thumb while it is dragged;
                // another chapter is only opened when the finger is lifted.
                if (target[0] == chapterIndex && target[1] != pageIndex && target[1] < pageCount) {
                    pageIndex = target[1]
                    binding.webView.evaluateJavascript(
                        "if(window.__ketabPager){window.__ketabPager.show(${target[1]})}", null
                    )
                }
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar) {
                seeking = false
                val fraction = pendingSeekFraction
                pendingSeekFraction = -1f
                if (fraction >= 0f) jumpToFraction(fraction) else updateChrome()
            }
        })
    }

    /**
     * The toolbar starts hidden. Tapping the middle of the page opens the chrome
     * and the system bars; tapping again returns to full screen. Taps near the
     * sides turn the page instead.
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

    private fun loadBook() {
        binding.loading.visibility = View.VISIBLE
        val snapshot = style
        val inPlace = store.isInPlace(book)
        io.execute {
            val zip = try {
                store.epubFile(book)
            } catch (_: Throwable) {
                null
            }
            if (zip == null) {
                ui.post {
                    Toast.makeText(this, R.string.open_failed, Toast.LENGTH_LONG).show()
                    finish()
                }
                return@execute
            }
            try {
                val document = EpubParser.parse(zip)
                val extracted = EpubExtractor.ensure(this, book, zip)
                EpubExtractor.writeStyles(this, extracted, snapshot)
                ui.post { onReady(document, extracted) }
            } catch (_: Throwable) {
                ui.post {
                    Toast.makeText(this, R.string.open_failed, Toast.LENGTH_LONG).show()
                    finish()
                }
            } finally {
                // Only the cache copy of a book kept in place is removed here.
                if (inPlace) zip.delete()
            }
        }
    }

    private fun onReady(document: EpubParser.Document, dir: File) {
        if (isFinishing || isDestroyed) return
        extractedDir = dir
        chapters = document.chapters
        if (chapters.isEmpty()) {
            Toast.makeText(this, R.string.open_failed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        binding.title.text = document.title.ifBlank { book.title }
        setupWebView()
        binding.loading.visibility = View.GONE
        chapterPages = IntArray(chapters.size)
        chapterStarts = IntArray(chapters.size)
        bookPageCount = 0
        countsReady = false
        ready = true
        // A -1 extra means "no explicit target"; only then use the saved spot.
        chapterIndex = when {
            startChapter in chapters.indices -> startChapter
            book.chapterIndex in chapters.indices -> book.chapterIndex
            else -> 0
        }
        val page = if (startPage >= 0) startPage else book.epubPage
        openChapter(chapterIndex, page, savePrevious = false)
        binding.webView.post {
            if (isFinishing || isDestroyed) return@post
            if (!loadCachedPageCounts()) startPagination()
        }
    }

    private fun setupWebView() {
        val web = binding.webView
        web.setBackgroundColor(style.bg)
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            allowFileAccessFromFileURLs = true
            allowContentAccess = false
            domStorageEnabled = true
            // Pages are laid out to the screen width, so pinch zoom would only
            // break the column pagination.
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            useWideViewPort = false
            loadWithOverviewMode = false
            defaultTextEncodingName = "utf-8"
            mediaPlaybackRequiresUserGesture = true
        }
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val width = right - left
            val height = bottom - top
            val oldWidth = oldRight - oldLeft
            val oldHeight = oldBottom - oldTop
            if (ready && width > 0 && height > 0 && oldWidth > 0 && oldHeight > 0 &&
                (width != oldWidth || height != oldHeight)
            ) {
                // A new viewport means every chapter's page count changed.
                ui.postDelayed({ if (!isFinishing && !isDestroyed) invalidatePagination() }, 350)
            }
        }
        web.addJavascriptInterface(Bridge(), "ReaderApp")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                onChapterLoaded(url)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url
                if (uri.scheme == "file") {
                    val fragment = uri.fragment
                    val path = uri.path
                    if (!fragment.isNullOrBlank() && path != null) {
                        val text = FootnoteText.extract(File(path), fragment)
                        if (!text.isNullOrBlank()) {
                            showFootnote(text)
                            return true
                        }
                    }
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Throwable) {
                    true
                }
            }
        }
    }

    /**
     * Loads a chapter; [page] is the page to open, or [LAST_PAGE] to open the
     * chapter on its final page (used when stepping back across chapters).
     */
    private fun openChapter(index: Int, page: Int, savePrevious: Boolean = true) {
        if (index !in chapters.indices) return
        hideSelection()
        if (savePrevious) saveProgress()

        chapterIndex = index
        chapterToken++
        pageKnown = false
        pageIndex = page.coerceAtLeast(0)
        pageCount = 1
        pendingPage = page

        val dir = extractedDir ?: return
        val file = File(dir, chapters[index].path)
        if (!file.exists()) {
            Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
            revealPage()
            return
        }
        binding.webView.animate().cancel()
        binding.webView.alpha = 0f
        binding.webView.loadUrl(Uri.fromFile(file).toString())
        updateChrome()
    }

    private fun onChapterLoaded(url: String) {
        val dir = extractedDir ?: return
        val path = Uri.parse(url).path ?: return
        val relative = path.removePrefix(dir.absolutePath).trimStart('/')
        val index = chapters.indexOfFirst { it.path == relative }
        if (index >= 0) {
            chapterIndex = index
        }
        chapterHighlights = store.highlights(book.id, chapters[chapterIndex].path)
        // Lay out directly at the target page. Laying out at page 0 first and
        // only then jumping to the saved page was the visible chapter shake.
        val target = pendingPage ?: KEEP_POSITION
        val token = chapterToken
        applyStyleToPage(target)
        applyHighlights(pendingPage) { if (token == chapterToken) revealPage() }
        // Safety net: never leave the page invisible if the script callback is lost.
        // The token keeps a previous chapter's timeout from revealing a new load.
        binding.webView.postDelayed({
            if (token == chapterToken && !isFinishing && !isDestroyed &&
                binding.webView.alpha < 1f
            ) {
                binding.webView.alpha = 1f
            }
        }, 1600)
        pendingPage = null
        updateChrome()
    }

    /** The page is hidden while it is laid out; show it once that is done. */
    private fun revealPage() {
        val web = binding.webView
        web.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            web.animate().cancel()
            web.animate().alpha(1f).setDuration(110).start()
        }, 40)
    }

    /** Re-marks the saved highlights of this chapter, then lays out the page. */
    private fun applyHighlights(target: Int?, onDone: (() -> Unit)? = null) {
        val list = chapterHighlights.joinToString(",") { highlight ->
            "{id:${highlight.id},s:${highlight.start},e:${highlight.end}}"
        }
        val destination = target ?: KEEP_POSITION
        val js = """
            (function(){
              var list = [$list];
              var pager = window.__ketabPager;
              if (!pager) return;
              for (var i = 0; i < list.length; i++) {
                pager.mark(list[i].id, list[i].s, list[i].e);
              }
              pager.relayout($destination);
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(js) { onDone?.invoke() }
    }

    /** Applies the theme and re-flows the chapter into screen-sized pages. */
    private fun applyStyleToPage(target: Int?) {
        binding.webView.evaluateJavascript(styleScript(target), null)
    }

    /** The page setup script, also used by the hidden chapter measuring view. */
    private fun styleScript(target: Int?): String {
        val background = hex(style.bg)
        val foreground = hex(style.fg)
        val link = hex(if (isDark) 0xFF9CC4E4.toInt() else 0xFF8C6239.toInt())
        val family = style.font.cssStack.replace("\"", "'")
        val direction = if (style.rtl) "rtl" else "ltr"
        val destination = target ?: KEEP_POSITION

        val js = """
            (function(){
              var root = document.documentElement;
              // Lets stale page reports from the previous chapter be ignored.
              window.__ketabChapterToken = $chapterToken;
              var family = "$family";
              root.style.setProperty('--bg', '$background');
              root.style.setProperty('--fg', '$foreground');
              root.style.setProperty('--link', '$link');
              root.style.setProperty('--size', '${style.fontSize}px');
              root.style.setProperty('--lh', '${style.lineHeight}');
              root.style.setProperty('--family', family);
              root.style.background = '$background';
              var body = document.body;
              if (!body) return;
              body.style.background = '$background';
              body.style.color = '$foreground';
              body.style.fontSize = '${style.fontSize}px';
              body.style.lineHeight = '${style.lineHeight}';
              body.style.fontFamily = family;
              body.style.direction = '$direction';
              body.classList.toggle('night', $isDark);

              if (!window.__ketabPager) {
                var wrap = document.getElementById('__ketab_pages');
                if (!wrap) {
                  wrap = document.createElement('div');
                  wrap.id = '__ketab_pages';
                  while (body.firstChild) wrap.appendChild(body.firstChild);
                  body.appendChild(wrap);
                }
                if (!document.getElementById('__ketab_end')) {
                  // Zero-height marker that sits in the last column, so the page
                  // count can be measured even when the columns overflow to the
                  // left, where scrollWidth does not reach.
                  var end = document.createElement('div');
                  end.id = '__ketab_end';
                  end.style.cssText =
                    'display:block;width:auto;height:0;margin:0;padding:0;border:0;visibility:hidden';
                  wrap.appendChild(end);
                }
                window.__ketabPager = (function(w){
                  var pageWidth = 0;
                  var pages = 1;
                  var index = 0;
                  var timer = 0;

                  function isRtl() {
                    return window.getComputedStyle(w).direction === 'rtl';
                  }
                  function layout() {
                    var vw = document.documentElement.clientWidth || window.innerWidth;
                    var vh = window.innerHeight;
                    if (vw < 80 || vh < 80) return;
                    var margin = Math.round(Math.min(36, Math.max(14, vw * 0.055)));
                    var vpad = Math.round(Math.min(26, Math.max(10, vh * 0.025)));
                    var colW = vw - margin * 2;
                    var colH = vh - vpad * 2;
                    pageWidth = Math.round(vw);
                    // Lets oversized images shrink to one page instead of being
                    // fragmented across columns.
                    document.documentElement.style.setProperty('--page-h', colH + 'px');

                    // Pass 1: one narrow column with no height limit, to learn
                    // how tall the chapter really is.
                    w.style.transform = 'none';
                    w.style.boxSizing = 'border-box';
                    w.style.margin = vpad + 'px ' + margin + 'px 0 ' + margin + 'px';
                    w.style.padding = '0';
                    w.style.width = colW + 'px';
                    w.style.columnGap = '0';
                    w.style.columnCount = '1';
                    w.style.columnWidth = 'auto';
                    w.style.columnFill = 'balance';
                    w.style.height = 'auto';
                    var contentHeight = w.scrollHeight;

                    // Pass 2: fragment the chapter into screen-high columns.
                    w.style.columnCount = 'auto';
                    w.style.columnWidth = colW + 'px';
                    w.style.columnGap = (margin * 2) + 'px';
                    w.style.columnFill = 'auto';
                    w.style.height = colH + 'px';

                    var byHeight = Math.max(1, Math.ceil(contentHeight / colH));
                    var byMarker = 1;
                    var marker = document.getElementById('__ketab_end');
                    if (marker) {
                      var box = w.getBoundingClientRect();
                      var spot = marker.getBoundingClientRect();
                      byMarker = 1 + Math.round(Math.abs(spot.left - box.left) / vw);
                    }
                    pages = Math.max(byHeight, byMarker);
                  }
                  function paint() {
                    var x = (isRtl() ? 1 : -1) * index * pageWidth;
                    w.style.transform = 'translate3d(' + x + 'px,0,0)';
                    try { if (window.ReaderApp) window.ReaderApp.onPage(index, pages, window.__ketabChapterToken || 0); } catch (e) {}
                  }
                  function place(value) {
                    if (value < 0) value = pages - 1;
                    index = Math.max(0, Math.min(pages - 1, value));
                    paint();
                  }
                  function reflow() {
                    var keepIndex = index;
                    var before = pages;
                    var beforeWidth = pageWidth;
                    layout();
                    // Nothing moved: repaint the same page instead of nudging it.
                    if (pages === before && pageWidth === beforeWidth) {
                      paint();
                      return;
                    }
                    var keep = before > 1 ? keepIndex / (before - 1) : 0;
                    place(Math.round(keep * (pages - 1)));
                  }

                  // Character offset of a DOM point in the chapter text, used to
                  // anchor highlights independently of how the text is laid out.
                  function offsetAt(node, offset) {
                    try {
                      var range = document.createRange();
                      range.selectNodeContents(w);
                      range.setEnd(node, offset);
                      return range.toString().length;
                    } catch (e) {
                      return -1;
                    }
                  }

                  function wrapNode(node, from, to, id) {
                    var host = node.parentNode;
                    if (!host) return;
                    var mark = document.createElement('mark');
                    mark.className = 'k-hl';
                    mark.setAttribute('data-k', id);
                    var middle = node.splitText(from);
                    middle.splitText(to - from);
                    host.insertBefore(mark, middle);
                    mark.appendChild(middle);
                  }

                  function markRange(start, end, id) {
                    if (!(end > start) || start < 0) return;
                    var nodes = [];
                    var walker = document.createTreeWalker(w, NodeFilter.SHOW_TEXT, null);
                    var pos = 0;
                    var node;
                    while ((node = walker.nextNode())) {
                      var len = node.nodeValue.length;
                      var parent = node.parentNode;
                      var insideMark = parent && parent.nodeName &&
                        parent.nodeName.toUpperCase() === 'MARK';
                      if (pos + len > start && pos < end && !insideMark) {
                        nodes.push({
                          node: node,
                          from: Math.max(start, pos) - pos,
                          to: Math.min(end, pos + len) - pos
                        });
                      }
                      pos += len;
                      if (pos >= end) break;
                    }
                    for (var i = nodes.length - 1; i >= 0; i--) {
                      wrapNode(nodes[i].node, nodes[i].from, nodes[i].to, id);
                    }
                  }

                  function unmark(id) {
                    var marked = w.querySelectorAll('mark.k-hl[data-k="' + id + '"]');
                    for (var i = 0; i < marked.length; i++) {
                      var mark = marked[i];
                      var host = mark.parentNode;
                      if (!host) continue;
                      while (mark.firstChild) host.insertBefore(mark.firstChild, mark);
                      host.removeChild(mark);
                      if (host.normalize) host.normalize();
                    }
                  }

                  return {
                    show: function(value){
                      // A leftover text selection makes WebView scroll/focus and
                      // shows up as a small shake while turning pages.
                      var selection = window.getSelection();
                      if (selection) selection.removeAllRanges();
                      place(value);
                    },
                    relayout: function(target) {
                      var keep = pages > 1 ? index / (pages - 1) : 0;
                      layout();
                      place(target === -2 ? Math.round(keep * (pages - 1)) : target);
                    },
                    reflow: reflow,
                    turn: function(delta){ place(index + delta); },
                    page: function(){ return index; },
                    count: function(){ return pages; },
                    mark: function(id, start, end){ markRange(start, end, id); },
                    unmark: function(id){ unmark(id); },
                    clear: function(){
                      var selection = window.getSelection();
                      if (selection) selection.removeAllRanges();
                    },
                    offsetAt: offsetAt
                  };
                })(wrap);

                if (!window.__ketabSelect) {
                  window.__ketabSelect = true;
                  var selTimer = 0;
                  var reportSelection = function() {
                    var pager = window.__ketabPager;
                    var sel = window.getSelection();
                    if (!pager || !sel || sel.rangeCount === 0 || sel.isCollapsed) return;
                    var text = (sel.toString() || '').replace(/\s+/g, ' ').trim();
                    if (text.length < 2) return;
                    var range = sel.getRangeAt(0);
                    var a = pager.offsetAt(range.startContainer, range.startOffset);
                    var b = pager.offsetAt(range.endContainer, range.endOffset);
                    var start = Math.min(a, b);
                    var end = Math.max(a, b);
                    if (start < 0 || end <= start) return;
                    try { ReaderApp.onSelection(text, start, end); } catch (e) {}
                  };
                  document.addEventListener('selectionchange', function(){
                    var sel = window.getSelection();
                    var text = sel && !sel.isCollapsed
                      ? (sel.toString() || '').trim() : '';
                    clearTimeout(selTimer);
                    if (text.length < 2) {
                      try { ReaderApp.onSelection('', 0, 0); } catch (e) {}
                      return;
                    }
                    selTimer = setTimeout(reportSelection, 250);
                  });

                  // Tapping a highlight opens it; page turns ignore that tap.
                  document.addEventListener('click', function(ev){
                    var target = ev.target;
                    var marked = target && target.closest ? target.closest('mark.k-hl') : null;
                    if (!marked) return;
                    ev.preventDefault();
                    ev.stopPropagation();
                    var id = parseInt(marked.getAttribute('data-k'), 10);
                    if (id) {
                      try { ReaderApp.onHighlightTap(id); } catch (e) {}
                    }
                  }, true);
                }

                var bump = function() {
                  clearTimeout(timer);
                  timer = setTimeout(function(){
                    if (window.__ketabPager) window.__ketabPager.reflow();
                  }, 220);
                };
                var images = wrap.querySelectorAll('img');
                for (var i = 0; i < images.length; i++) {
                  if (!images[i].complete) images[i].addEventListener('load', bump);
                  images[i].addEventListener('error', bump);
                }
                window.addEventListener('resize', bump);
                window.addEventListener('orientationchange', bump);

                var startX = 0, startY = 0, started = 0, tracking = false;
                document.addEventListener('touchstart', function(ev){
                  if (ev.touches.length !== 1) { tracking = false; return; }
                  tracking = true;
                  startX = ev.touches[0].clientX;
                  startY = ev.touches[0].clientY;
                  started = Date.now();
                }, {passive: true});
                document.addEventListener('touchend', function(ev){
                  if (!tracking) return;
                  tracking = false;
                  var t = ev.changedTouches && ev.changedTouches[0];
                  if (!t) return;
                  if (Date.now() - started > 420) return;
                  if (Math.abs(t.clientX - startX) > 12) return;
                  if (Math.abs(t.clientY - startY) > 12) return;
                  // A selected passage or a highlighted span owns the tap.
                  var activeSelection = window.getSelection();
                  if (activeSelection && !activeSelection.isCollapsed) return;
                  if (ev.target && ev.target.closest && ev.target.closest('mark.k-hl')) return;
                  // Links keep their own behaviour (footnotes, remote URLs).
                  var node = ev.target;
                  while (node && node.nodeName) {
                    var name = node.nodeName.toLowerCase();
                    if (name === 'a') return;
                    node = node.parentNode;
                  }
                  try {
                    if (window.ReaderApp) {
                      window.ReaderApp.onTap(Math.round(t.clientX), Math.round(window.innerWidth));
                    }
                  } catch (e) {}
                }, {passive: true});
              }

              if (window.__ketabPager) window.__ketabPager.relayout($destination);

              if (!window.__ketabNotes) {
                window.__ketabNotes = true;
                document.addEventListener('click', function(ev){
                  var n = ev.target && ev.target.closest ? ev.target.closest('a') : null;
                  if (!n) return;
                  var h = n.getAttribute('href') || '';
                  if (h.length > 1 && h.charAt(0) === '#') {
                    var target = document.getElementById(h.substring(1));
                    if (target) {
                      ev.preventDefault();
                      ReaderApp.showFootnote((target.innerText || target.textContent || '').trim());
                    }
                  }
                }, true);
              }
            })();
        """.trimIndent()
        return js
    }

    /* --------------------------------------------------- book-wide pages */

    private fun pageCountsPrefs() = getSharedPreferences(PAGE_PREFS, Context.MODE_PRIVATE)

    private fun paginationKey(value: ReaderStyle): String =
        "${value.font.id}|${value.fontSize}|${value.lineHeight}|${value.rtl}"

    private fun paginationSignature(): String =
        paginationKey(style) + "|" + binding.webView.width + "x" + binding.webView.height

    private fun loadCachedPageCounts(): Boolean {
        if (chapters.isEmpty() || binding.webView.width <= 0) return false
        val signature = paginationSignature()
        val raw = pageCountsPrefs().getString("book.${book.id}", null) ?: return false
        val parts = raw.split(':', limit = 2)
        if (parts.size != 2 || parts[0] != signature.hashCode().toString()) return false
        val values = parts[1].split(',')
            .mapNotNull { it.trim().toIntOrNull()?.coerceAtLeast(0) }
        if (values.size != chapters.size || values.none { it > 0 }) return false
        countsSignature = signature
        chapterPages = values.toIntArray()
        recomputePageTotals()
        updateChrome()
        return countsReady
    }

    /**
     * Counts are saved while the book is being measured, so closing the reader
     * mid-way keeps the work and the next open resumes where it stopped.
     */
    private fun saveCachedPageCounts() {
        if (chapters.isEmpty() || countsSignature.isEmpty()) return
        if (chapterPages.size != chapters.size || chapterPages.none { it > 0 }) return
        val value = countsSignature.hashCode().toString() + ":" +
            chapterPages.joinToString(",")
        pageCountsPrefs().edit().putString("book.${book.id}", value).apply()
    }

    private fun recomputePageTotals() {
        if (chapterPages.isEmpty()) {
            chapterStarts = IntArray(0)
            bookPageCount = 0
            countsReady = false
            return
        }
        if (chapterStarts.size != chapterPages.size) {
            chapterStarts = IntArray(chapterPages.size)
        }
        var sum = 0
        for (i in chapterPages.indices) {
            chapterStarts[i] = sum
            sum += chapterPages[i].coerceAtLeast(1)
        }
        bookPageCount = sum
        countsReady = chapterPages.all { it > 0 }
    }

    private fun chapterForGlobal(global: Int): Int {
        if (chapterStarts.isEmpty()) return 0
        var found = 0
        for (i in chapterStarts.indices) {
            if (chapterStarts[i] <= global) found = i else break
        }
        return found
    }

    /**
     * Where the reader is in the book, 0..1, as the slider shows it. Until the
     * whole book is counted the chapter the reader is in stands in for the exact
     * page, which keeps the thumb still while the rest of the book is measured.
     */
    private fun bookFraction(): Float {
        if (chapters.isEmpty()) return 0f
        if (countsReady && bookPageCount > 1) {
            val global = (chapterStarts.getOrElse(chapterIndex) { 0 } + pageIndex.coerceAtLeast(0))
                .coerceIn(0, bookPageCount - 1)
            return global.toFloat() / (bookPageCount - 1)
        }
        val pages = pageCount.coerceAtLeast(1)
        val page = pageIndex.coerceIn(0, pages - 1)
        val within = if (pages > 1) page.toFloat() / (pages - 1) else 0f
        return ((chapterIndex + within) / chapters.size.coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    /** The one progress value used by the label, the saved spot and the library. */
    private fun readingPercent(): Float {
        if (chapters.isEmpty()) return 0f
        if (countsReady && bookPageCount > 0) {
            val global = chapterStarts.getOrElse(chapterIndex) { 0 } + pageIndex.coerceAtLeast(0)
            return ((global + 1f) / bookPageCount).coerceIn(0f, 1f)
        }
        val pages = pageCount.coerceAtLeast(1)
        val page = pageIndex.coerceIn(0, pages - 1)
        return ((chapterIndex + (page + 1f) / pages) / chapters.size.coerceAtLeast(1))
            .coerceIn(0f, 1f)
    }

    /** Chapter, page and (when the book is counted) global page for a fraction. */
    private fun fractionTarget(fraction: Float): IntArray {
        val f = fraction.coerceIn(0f, 1f)
        if (countsReady && bookPageCount > 1) {
            val global = Math.round(f * (bookPageCount - 1)).coerceIn(0, bookPageCount - 1)
            val chapter = chapterForGlobal(global)
            return intArrayOf(chapter, (global - chapterStarts[chapter]).coerceAtLeast(0), global)
        }
        val total = chapters.size.coerceAtLeast(1)
        val chapter = Math.floor((f * total).toDouble()).toInt().coerceIn(0, total - 1)
        val within = f * total - chapter
        val page = if (chapter == chapterIndex) {
            Math.round(within * (pageCount.coerceAtLeast(1) - 1).toFloat()).coerceAtLeast(0)
        } else {
            0
        }
        return intArrayOf(chapter, page, -1)
    }

    private fun jumpToFraction(fraction: Float) {
        if (chapters.isEmpty()) return
        hideSelection()
        val target = fractionTarget(fraction)
        if (target[0] != chapterIndex) {
            openChapter(target[0], target[1])
            return
        }
        val page = target[1].coerceIn(0, pageCount.coerceAtLeast(1) - 1)
        pageIndex = page
        binding.webView.evaluateJavascript(
            "if(window.__ketabPager){window.__ketabPager.show($page)}", null
        )
        updateChrome()
        saveProgress()
    }

    /**
     * Measures every chapter in a hidden WebView using the same layout, so the
     * reader can show the real page number within the whole book. Counts are
     * cached for the current font and viewport; the visible page stays usable
     * while the rest of the book is being measured.
     */
    private fun startPagination() {
        if (chapters.isEmpty() || countsReady || measuringChapters) return
        if (binding.webView.width <= 0 || binding.webView.height <= 0) {
            binding.webView.post { if (!isFinishing) startPagination() }
            return
        }
        stopMeasuring()
        countsSignature = paginationSignature()
        if (chapterPages.size != chapters.size) chapterPages = IntArray(chapters.size)
        if (chapterStarts.size != chapters.size) chapterStarts = IntArray(chapters.size)
        recomputePageTotals()
        if (chapters.size == 1) {
            // The visible page already reports the only chapter's page count.
            updateChrome()
            return
        }
        // Resume after the last known chapter instead of counting from scratch.
        measureIndex = chapterPages.indexOfFirst { it <= 0 }
        if (measureIndex < 0) {
            updateChrome()
            return
        }

        val generation = ++measureGeneration
        val view = WebView(this)
        view.alpha = 0f
        view.isFocusable = false
        view.isClickable = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        view.setBackgroundColor(style.bg)
        view.overScrollMode = View.OVER_SCROLL_NEVER
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            allowFileAccessFromFileURLs = true
            allowContentAccess = false
            domStorageEnabled = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            useWideViewPort = false
            loadWithOverviewMode = false
            defaultTextEncodingName = "utf-8"
            mediaPlaybackRequiresUserGesture = true
        }
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(web: WebView, url: String) {
                // A chapter that already timed out can finish loading later; it
                // must not be mistaken for the chapter now being measured.
                if (generation != measureGeneration || url != measureUrl) return
                measureLoaded(generation, web)
            }
        }
        binding.root.addView(
            view,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        measureView = view
        measuringChapters = true
        measureNextChapter(generation)
        updateChrome()
    }

    private fun measureNextChapter(generation: Int) {
        if (generation != measureGeneration) return
        while (measureIndex < chapters.size && chapterPages.getOrElse(measureIndex) { 0 } > 0) {
            measureIndex++
        }
        if (measureIndex >= chapters.size) {
            finishPagination(generation)
            return
        }
        val view = measureView ?: return
        val dir = extractedDir ?: return
        val file = File(dir, chapters[measureIndex].path)
        if (!file.exists()) {
            chapterPages[measureIndex] = 1
            measureIndex++
            measureNextChapter(generation)
            return
        }
        measureChapterToken++
        val token = measureChapterToken
        measureTimer?.let { ui.removeCallbacks(it) }
        val timeout = Runnable {
            if (generation != measureGeneration || token != measureChapterToken) return@Runnable
            finishMeasureChapter(generation, token, 1)
        }
        measureTimer = timeout
        ui.postDelayed(timeout, 3500)
        val url = Uri.fromFile(file).toString()
        measureUrl = url
        view.loadUrl(url)
    }

    private fun measureLoaded(generation: Int, view: WebView) {
        if (generation != measureGeneration) return
        val token = measureChapterToken
        view.evaluateJavascript(styleScript(KEEP_POSITION), null)
        ui.postDelayed({
            if (generation != measureGeneration || token != measureChapterToken) {
                return@postDelayed
            }
            view.evaluateJavascript("window.__ketabPager ? window.__ketabPager.count() : 0") { raw ->
                if (generation != measureGeneration || token != measureChapterToken) {
                    return@evaluateJavascript
                }
                val count = raw?.trim('"')?.toIntOrNull() ?: 0
                if (count > 0) {
                    finishMeasureChapter(generation, token, count)
                } else {
                    ui.postDelayed({
                        if (generation != measureGeneration || token != measureChapterToken) {
                            return@postDelayed
                        }
                        view.evaluateJavascript(
                            "window.__ketabPager ? window.__ketabPager.count() : 0"
                        ) { retry ->
                            if (generation != measureGeneration || token != measureChapterToken) {
                                return@evaluateJavascript
                            }
                            val value = retry?.trim('"')?.toIntOrNull() ?: 0
                            finishMeasureChapter(generation, token, value.coerceAtLeast(1))
                        }
                    }, 300)
                }
            }
        }, 300)
    }

    private fun finishMeasureChapter(generation: Int, token: Int, count: Int) {
        if (generation != measureGeneration || token != measureChapterToken) return
        measureTimer?.let { ui.removeCallbacks(it) }
        measureTimer = null
        if (measureIndex in chapterPages.indices) {
            chapterPages[measureIndex] = count.coerceAtLeast(1)
        }
        measureIndex++
        recomputePageTotals()
        // Keep the work so far; a long book survives leaving the reader.
        if (measureIndex % 8 == 0) saveCachedPageCounts()
        updateChrome()
        measureNextChapter(generation)
    }

    private fun finishPagination(generation: Int) {
        if (generation != measureGeneration) return
        recomputePageTotals()
        saveCachedPageCounts()
        stopMeasuring()
        updateChrome()
    }

    private fun stopMeasuring() {
        measureGeneration++
        measureTimer?.let { ui.removeCallbacks(it) }
        measureTimer = null
        measureChapterToken++
        measureUrl = ""
        measuringChapters = false
        measureView?.let { view ->
            binding.root.removeView(view)
            view.destroy()
        }
        measureView = null
    }

    private fun invalidatePagination() {
        paginationDebounce?.let { ui.removeCallbacks(it) }
        paginationDebounce = null
        stopMeasuring()
        chapterPages = IntArray(chapters.size)
        chapterStarts = IntArray(chapters.size)
        bookPageCount = 0
        countsReady = false
        val task = Runnable {
            paginationDebounce = null
            if (!isFinishing && !isDestroyed) startPagination()
        }
        paginationDebounce = task
        ui.postDelayed(task, 650)
        updateChrome()
    }

    private fun handleTap(x: Int, width: Int) {
        if (width <= 0) return
        val edge = width * 0.3f
        when {
            // Persian books read right to left, so the next page is on the left.
            x < edge -> turnPage(if (style.rtl) 1 else -1)
            x > width - edge -> turnPage(if (style.rtl) -1 else 1)
            else -> setChrome(!chromeExpanded)
        }
    }

    private fun turnPage(delta: Int) {
        hideSelection()
        val target = pageIndex + delta
        if (target in 0 until pageCount) {
            pageIndex = target
            binding.webView.evaluateJavascript(
                "if(window.__ketabPager){window.__ketabPager.show($target)}", null
            )
            updateChrome()
            return
        }
        if (delta > 0) {
            if (chapterIndex < chapters.lastIndex) openChapter(chapterIndex + 1, 0)
        } else {
            if (chapterIndex > 0) openChapter(chapterIndex - 1, LAST_PAGE)
        }
    }

    private fun showBookmarks() {
        val target = BookmarkTarget(
            chapter = chapterIndex,
            page = pageIndex,
            locator = chapters.getOrNull(chapterIndex)?.path.orEmpty(),
            title = chapters.getOrNull(chapterIndex)?.title.orEmpty()
        )
        ReaderDialogs.showBookmarks(this, store, book, target) { bookmark ->
            openChapter(bookmark.chapter, bookmark.page)
        }
    }

    /**
     * Called from the page script while text is selected. The selection is
     * dropped when the reader taps the bar, so the offsets are kept and only
     * the bar itself is hidden, briefly after the selection goes away.
     */
    private fun onSelection(text: String?, start: Int, end: Int) {
        val value = text?.trim().orEmpty()
        if (value.isEmpty() || start < 0 || end <= start) {
            scheduleHideSelection()
            return
        }
        hideSelectionTask?.let { ui.removeCallbacks(it) }
        hideSelectionTask = null
        selectionText = value
        selectionStart = start
        selectionEnd = end
        binding.selectionText.text = value
        if (chromeExpanded) setChrome(false)
        if (binding.selectionBar.visibility != View.VISIBLE) {
            binding.selectionBar.visibility = View.VISIBLE
            binding.selectionBar.alpha = 0f
            binding.selectionBar.animate().alpha(1f).setDuration(140).start()
        }
    }

    private fun scheduleHideSelection() {
        hideSelectionTask?.let { ui.removeCallbacks(it) }
        val task = Runnable {
            binding.selectionBar.visibility = View.GONE
            hideSelectionTask = null
        }
        hideSelectionTask = task
        ui.postDelayed(task, 450)
    }

    private fun hideSelection() {
        hideSelectionTask?.let { ui.removeCallbacks(it) }
        hideSelectionTask = null
        selectionText = ""
        selectionStart = -1
        selectionEnd = -1
        binding.selectionBar.visibility = View.GONE
    }

    /** Saves the passage the page script reported as selected. */
    private fun addHighlight() {
        val value = selectionText
        val start = selectionStart
        val end = selectionEnd
        if (value.isEmpty() || start < 0 || end <= start) return
        val chapter = chapters.getOrNull(chapterIndex)
        val locator = chapter?.path.orEmpty()
        val added = store.addHighlight(
            bookId = book.id,
            chapter = chapterIndex,
            locator = locator,
            start = start,
            end = end,
            text = value,
            page = pageIndex,
            title = chapter?.title.orEmpty()
        )
        chapterHighlights = store.highlights(book.id, locator)
        if (added != null) {
            binding.webView.evaluateJavascript(
                "if(window.__ketabPager){" +
                    "window.__ketabPager.mark(${added.id},$start,$end);" +
                    "window.__ketabPager.clear();}",
                null
            )
            Toast.makeText(this, R.string.highlight_saved, Toast.LENGTH_SHORT).show()
        }
        hideSelection()
    }

    private fun onHighlightTap(id: Long) {
        val locator = chapters.getOrNull(chapterIndex)?.path.orEmpty()
        val highlight = chapterHighlights.firstOrNull { it.id == id }
            ?: store.highlight(id)
            ?: return
        ReaderDialogs.showHighlight(this, highlight) {
            store.deleteHighlight(highlight.id)
            chapterHighlights = store.highlights(book.id, locator)
            binding.webView.evaluateJavascript(
                "if(window.__ketabPager){window.__ketabPager.unmark(${highlight.id});}",
                null
            )
        }
    }

    private fun showToc() {
        if (chapters.isEmpty()) {
            Toast.makeText(this, R.string.no_toc, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = chapters.mapIndexed { index, chapter ->
            chapter.title.ifBlank {
                getString(R.string.chapter_label, Fa.digits(index + 1))
            }
        }.toTypedArray()

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.toc)
            .setItems(labels) { _, which -> openChapter(which, 0) }
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.show()
    }

    private fun showSettings() {
        ReaderStyleSheet(
            activity = this,
            initial = style,
            showTextOptions = true,
            showCrop = false,
            onStyleChanged = { updated ->
                val oldKey = paginationKey(style)
                style = updated
                settings.saveStyle(book.id, updated)
                paintChrome()
                applyStyleToPage(null)
                if (paginationKey(updated) != oldKey) invalidatePagination()
                updateChrome()
            }
        ).show()
    }

    private fun showFootnote(text: String) {
        if (isFinishing || isDestroyed) return
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val sheet = DialogFootnoteBinding.inflate(layoutInflater)
        sheet.root.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor(barColor())
            setStroke(dp(1), strokeColor())
        }
        sheet.text.text = text
        sheet.text.setTextColor(style.fg)
        sheet.close.setTextColor(style.fg)
        sheet.close.setOnClickListener { dialog.dismiss() }
        sheet.root.layoutDirection = resources.configuration.layoutDirection
        dialog.setContentView(sheet.root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.35f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setGravity(Gravity.BOTTOM)
        }
        dialog.show()
        dialog.window?.setLayout(
            resources.displayMetrics.widthPixels - dp(24),
            WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    private fun paintChrome() {
        binding.root.setBackgroundColor(style.bg)
        binding.webView.setBackgroundColor(style.bg)

        val barColor = barColor()
        val strokeColor = strokeColor()
        binding.topBar.background = barBackground(barColor, strokeColor)
        binding.bottomBar.background = barBackground(barColor, strokeColor)
        binding.title.setTextColor(style.fg)
        binding.subtitle.setTextColor(blend(0.65f))
        binding.progressLabel.setTextColor(blend(0.75f))
        listOf(
            binding.back, binding.bookmarks, binding.toc, binding.settings,
            binding.collapseButton, binding.prevChapter, binding.nextChapter
        ).forEach { it.setColorFilter(style.fg) }

        binding.selectionBar.background = barBackground(barColor, strokeColor)
        binding.selectionText.setTextColor(blend(0.82f))
        binding.highlightButton.setTextColor(style.fg)
        binding.pageSeek.progressTintList =
            android.content.res.ColorStateList.valueOf(style.fg)
        binding.pageSeek.thumbTintList =
            android.content.res.ColorStateList.valueOf(style.fg)

        binding.loading.indeterminateTintList =
            android.content.res.ColorStateList.valueOf(style.fg)

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isDark
        controller.isAppearanceLightNavigationBars = !isDark
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }

    private fun updateChrome() {
        if (chapters.isNotEmpty()) {
            val title = chapters[chapterIndex].title.ifBlank {
                getString(R.string.chapter_label, Fa.digits(chapterIndex + 1))
            }
            // The chapter title only: the numbers below are book pages, so a
            // chapter index here read like a second, wrong page number.
            binding.subtitle.text = title
            val pages = pageCount.coerceAtLeast(1)
            val page = pageIndex.coerceIn(0, pages - 1)
            if (!seeking) {
                if (binding.pageSeek.max != SEEK_STEPS) binding.pageSeek.max = SEEK_STEPS
                val thumb = Math.round(bookFraction() * SEEK_STEPS)
                if (binding.pageSeek.progress != thumb) binding.pageSeek.progress = thumb
                // Usable from the start, even while the book is being counted.
                binding.pageSeek.isEnabled = chapters.size > 1 || pages > 1
            }
            binding.progressLabel.text = if (countsReady && bookPageCount > 0) {
                val global = (chapterStarts.getOrElse(chapterIndex) { 0 } + page)
                    .coerceIn(0, bookPageCount - 1)
                getString(R.string.page_of, Fa.digits(global + 1), Fa.digits(bookPageCount)) +
                    " • " + Fa.percent(readingPercent())
            } else {
                Fa.percent(readingPercent())
            }

            ribbon.setPosition(
                if (countsReady && bookPageCount > 0) {
                    val global = (chapterStarts.getOrElse(chapterIndex) { 0 } + page)
                        .coerceIn(0, bookPageCount - 1)
                    getString(R.string.page_of, Fa.digits(global + 1), Fa.digits(bookPageCount))
                } else {
                    getString(R.string.page_of, Fa.digits(page + 1), Fa.digits(pages))
                }
            )

            val canPrev = chapterIndex > 0 || page > 0
            val canNext = chapterIndex < chapters.lastIndex || page < pages - 1
            binding.prevChapter.isEnabled = canPrev
            binding.nextChapter.isEnabled = canNext
            binding.prevChapter.alpha = if (canPrev) 1f else 0.35f
            binding.nextChapter.alpha = if (canNext) 1f else 0.35f
        }
    }

    /** Writes the spot shortly after a page settles, so a hard kill keeps it too. */
    private fun saveProgressSoon() {
        if (!ready) return
        progressSave?.let { ui.removeCallbacks(it) }
        val task = Runnable {
            progressSave = null
            saveProgress()
        }
        progressSave = task
        ui.postDelayed(task, 350)
    }

    private fun saveProgress() {
        // Never overwrite a saved spot with the placeholder state of a chapter
        // that is still loading.
        if (!ready || chapters.isEmpty() || !pageKnown) return
        val pages = pageCount.coerceAtLeast(1)
        val page = pageIndex.coerceIn(0, pages - 1)
        store.updateEpubPosition(book.id, chapterIndex, page, readingPercent())
    }

    override fun onPause() {
        super.onPause()
        ribbon.stop()
        progressSave?.let { ui.removeCallbacks(it) }
        progressSave = null
        saveProgress()
        saveCachedPageCounts()
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
        paginationDebounce?.let { ui.removeCallbacks(it) }
        paginationDebounce = null
        progressSave?.let { ui.removeCallbacks(it) }
        progressSave = null
        stopMeasuring()
        binding.webView.destroy()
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

    private fun hex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class Bridge {
        @JavascriptInterface
        fun onPage(page: Int, pages: Int, token: Int) {
            ui.post {
                if (token != chapterToken) return@post
                pageKnown = true
                pageIndex = page.coerceAtLeast(0)
                pageCount = pages.coerceAtLeast(1)
                if (pageIndex > pageCount - 1) pageIndex = pageCount - 1
                if (ready) {
                    if (chapterIndex in chapterPages.indices &&
                        chapterPages[chapterIndex] != pageCount
                    ) {
                        chapterPages[chapterIndex] = pageCount
                        recomputePageTotals()
                        saveCachedPageCounts()
                    }
                    updateChrome()
                    saveProgressSoon()
                }
            }
        }

        @JavascriptInterface
        fun onTap(x: Int, width: Int) {
            ui.post { handleTap(x, width) }
        }

        @JavascriptInterface
        fun onSelection(text: String?, start: Int, end: Int) {
            ui.post { this@EpubReaderActivity.onSelection(text, start, end) }
        }

        @JavascriptInterface
        fun onHighlightTap(id: Int) {
            ui.post { this@EpubReaderActivity.onHighlightTap(id.toLong()) }
        }

        @JavascriptInterface
        fun showFootnote(text: String?) {
            val note = text?.trim().orEmpty()
            if (note.isEmpty()) return
            ui.post { this@EpubReaderActivity.showFootnote(note) }
        }
    }
}
