package com.ketab.reader

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.snackbar.Snackbar
import com.ketab.reader.data.Book
import com.ketab.reader.data.FbreaderImport
import com.ketab.reader.data.FolderWatcher
import com.ketab.reader.data.LibraryDisplay
import com.ketab.reader.data.LibraryStore
import com.ketab.reader.data.UnsupportedBookException
import com.ketab.reader.databinding.ActivityLibraryBinding
import com.ketab.reader.databinding.DialogFoldersBinding
import com.ketab.reader.databinding.ItemBookmarkBinding
import com.ketab.reader.reader.EpubReaderActivity
import com.ketab.reader.reader.PdfReaderActivity
import com.ketab.reader.reader.ReaderDialogs
import com.ketab.reader.ui.BookAdapter
import com.ketab.reader.ui.CoverLoader
import com.ketab.reader.util.AppLocale
import com.ketab.reader.util.Fa
import com.ketab.reader.util.Immersive
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), BookAdapter.Listener {

    private companion object {
        const val FILTER_ALL = "all"
        const val FILTER_RECENT = "recent"
        const val FOLDER_PREFIX = "folder:"
        const val PREFS = "app_settings"
        const val KEY_RECENT_COUNT = "recent_count"
        const val KEY_FILTER = "library_filter"
        const val KEY_NIGHT = "library_night"
        const val DEFAULT_RECENT_COUNT = 10
        val RECENT_OPTIONS = intArrayOf(5, 10, 15, 20, 30)
    }

    private lateinit var binding: ActivityLibraryBinding
    private lateinit var store: LibraryStore
    private lateinit var adapter: BookAdapter
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var importing = false
    private var scanningFolder = false

    private var filter = FILTER_ALL
    private var folders: List<String> = emptyList()
    private var recentCount = DEFAULT_RECENT_COUNT
    private var libraryNight = false

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private val picker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) importBooks(uris)
        }

    private var fbreaderDatabaseUri: Uri? = null

    private val fbreaderDatabase =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                fbreaderDatabaseUri = uri
                fbreaderFolder.launch(null)
            }
        }

    private val fbreaderFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            val database = fbreaderDatabaseUri
            if (tree != null && database != null) startFbreaderImport(database, tree)
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLibraryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Immersive.enable(this)

        store = LibraryStore(this)
        adapter = BookAdapter(CoverLoader(this), this)
        recentCount = prefs.getInt(KEY_RECENT_COUNT, DEFAULT_RECENT_COUNT)
        filter = prefs.getString(KEY_FILTER, FILTER_ALL) ?: FILTER_ALL
        libraryNight = prefs.getBoolean(KEY_NIGHT, false)

        val widthDp = resources.configuration.screenWidthDp
        val columns = when {
            widthDp >= 840 -> 5
            widthDp >= 600 -> 4
            widthDp >= 400 -> 3
            else -> 2
        }
        binding.grid.layoutManager = GridLayoutManager(this, columns)
        binding.grid.adapter = adapter

        applyLibraryTheme()
        binding.emptyAction.setOnClickListener { pickFiles() }
        binding.foldersButton.setOnClickListener { showFolders() }
        binding.settingsButton.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.moreButton.setOnClickListener { anchor -> showLibraryMenu(anchor) }

        // The app runs full screen; only a display cutout needs to be respected.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            view.setPadding(0, safe.top, 0, safe.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        // Dialogs and the keyboard reveal the system bars; keep the library full screen.
        Immersive.enable(this)
        refresh()
        maybeScanFolder()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    private fun refresh() {
        val all = store.books()
        folders = store.folders()
        if (filter.startsWith(FOLDER_PREFIX) &&
            filter.removePrefix(FOLDER_PREFIX) !in folders
        ) {
            filter = FILTER_ALL
            persistFilter()
        }

        val byOpened = all.sortedWith(
            compareByDescending<Book> { it.lastOpenedAt }.thenByDescending { it.addedAt }
        )
        val shown = when {
            filter == FILTER_RECENT -> all.sortedByDescending { it.addedAt }.take(recentCount)
            filter.startsWith(FOLDER_PREFIX) ->
                byOpened.filter { it.folder == filter.removePrefix(FOLDER_PREFIX) }
            else -> byOpened
        }

        adapter.setDisplay(
            LibraryDisplay.showTitles(this),
            LibraryDisplay.showFolders(this)
        )
        adapter.submit(shown)
        binding.headerSubtitle.text = when {
            filter == FILTER_RECENT -> getString(
                R.string.library_subtitle_recent,
                Fa.digits(shown.size)
            )
            filter.startsWith(FOLDER_PREFIX) -> getString(
                R.string.library_subtitle_folder,
                filter.removePrefix(FOLDER_PREFIX),
                Fa.digits(shown.size)
            )
            else -> getString(R.string.library_subtitle, Fa.digits(shown.size))
        }

        val libraryEmpty = all.isEmpty()
        binding.emptyState.visibility = if (libraryEmpty) View.VISIBLE else View.GONE
        binding.grid.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        binding.filterEmpty.visibility =
            if (shown.isEmpty() && !libraryEmpty) View.VISIBLE else View.GONE
    }

    private fun setFilter(value: String) {
        filter = value
        persistFilter()
        refresh()
    }

    private fun persistFilter() {
        prefs.edit().putString(KEY_FILTER, filter).apply()
    }

    /** One button that lists every shelf, the current one marked, plus All/Recent. */
    private fun showFolders() {
        val sheet = DialogFoldersBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(themedContext())
            .setTitle(R.string.folders_title)
            .setView(sheet.root)
            .setNegativeButton(R.string.close, null)
            .create()

        // These rows use fixed colours, which must follow the dialog's palette.
        fun paintRow(row: ItemBookmarkBinding) {
            val title = if (libraryNight) R.color.library_night_text else R.color.ink_text
            val note = if (libraryNight) R.color.library_night_soft else R.color.ink_soft
            row.title.setTextColor(getColor(title))
            row.note.setTextColor(getColor(note))
            row.menu.setColorFilter(getColor(if (libraryNight) R.color.library_night_icon else R.color.ink_soft))
        }

        fun addRow(
            label: String,
            note: String,
            selected: Boolean,
            onTap: () -> Unit,
            onLong: (() -> Unit)? = null,
            menu: Boolean = false
        ) {
            val row = ItemBookmarkBinding.inflate(layoutInflater, sheet.list, false)
            row.title.text = label
            row.note.text = note
            row.menu.visibility = if (menu) View.VISIBLE else View.GONE
            paintRow(row)
            if (selected) {
                row.title.setTextColor(
                    getColor(if (libraryNight) R.color.library_night_accent else R.color.copper)
                )
            }
            row.menu.setOnClickListener {
                dialog.dismiss()
                onLong?.invoke()
            }
            row.root.setOnClickListener {
                dialog.dismiss()
                onTap()
            }
            if (onLong != null) {
                row.root.setOnLongClickListener {
                    dialog.dismiss()
                    onLong()
                    true
                }
            }
            sheet.list.addView(row.root)
        }

        val all = store.books()
        addRow(
            label = getString(R.string.folder_all),
            note = getString(R.string.folder_book_count, Fa.digits(all.size)),
            selected = filter == FILTER_ALL,
            onTap = { setFilter(FILTER_ALL) }
        )
        addRow(
            label = getString(R.string.folder_recent),
            note = getString(
                R.string.folder_book_count, Fa.digits(minOf(recentCount, all.size))
            ),
            selected = filter == FILTER_RECENT,
            onTap = { setFilter(FILTER_RECENT) }
        )

        store.folders().forEach { name ->
            addRow(
                label = name,
                note = getString(
                    R.string.folder_book_count,
                    Fa.digits(all.count { it.folder == name })
                ),
                selected = filter == FOLDER_PREFIX + name,
                onTap = { setFilter(FOLDER_PREFIX + name) },
                onLong = { showFolderOptions(name) },
                menu = true
            )
        }

        val newRow = ItemBookmarkBinding.inflate(layoutInflater, sheet.list, false)
        newRow.title.text = getString(R.string.folder_new)
        newRow.note.text = ""
        newRow.menu.visibility = View.GONE
        paintRow(newRow)
        newRow.root.setOnClickListener {
            dialog.dismiss()
            promptNewFolder()
        }
        sheet.list.addView(newRow.root)
        dialog.show()
    }

    /** Menus and dialogs follow the shelf palette instead of flashing a white panel. */
    private fun themedContext(): Context =
        if (libraryNight) ContextThemeWrapper(this, R.style.Theme_Ketab_Dialog_Night) else this

    private fun showLibraryMenu(anchor: View) {
        val popup = PopupMenu(themedContext(), anchor)
        popup.menu.add(0, 1, 0, getString(R.string.add_book))
        val night = popup.menu.add(0, 2, 1, getString(R.string.library_night))
        night.isCheckable = true
        night.isChecked = libraryNight
        popup.menu.add(0, 3, 2, getString(R.string.folder_new))
        popup.menu.add(
            0, 4, 3,
            getString(R.string.recent_count_menu, Fa.digits(recentCount))
        )
        popup.menu.add(0, 5, 4, getString(R.string.scan_duplicates))
        popup.menu.add(0, 6, 5, getString(R.string.fbreader_import))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> pickFiles()
                2 -> setLibraryNight(!libraryNight)
                3 -> promptNewFolder()
                4 -> chooseRecentCount()
                5 -> scanLibrary()
                6 -> showFbreaderHelp()
            }
            true
        }
        popup.show()
    }

    /** Explains the two picks, then hands over to the FBReader importer. */
    private fun showFbreaderHelp() {
        AlertDialog.Builder(themedContext())
            .setTitle(R.string.fbreader_import)
            .setMessage(R.string.fbreader_import_help)
            .setPositiveButton(R.string.fbreader_pick_database) { _, _ ->
                try {
                    fbreaderDatabase.launch(arrayOf("*/*"))
                } catch (_: Throwable) {
                    fbreaderDatabase.launch(arrayOf("application/octet-stream"))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Copies FBReader's books into the library and carries over the page each
     * one was left on, its page bookmarks and its shelves.
     */
    private fun startFbreaderImport(databaseUri: Uri, treeUri: Uri) {
        if (importing) return
        importing = true

        // Books are read from this folder every time and may be deleted there,
        // so both grants must persist.
        try {
            contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Throwable) {
            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Throwable) {
                // Without a persistable grant the books still open until the app restarts.
            }
        }

        val count = TextView(this).apply {
            setTextColor(getColor(if (libraryNight) R.color.library_night_text else R.color.ink_text))
            text = getString(R.string.fbreader_import_starting)
        }
        val current = TextView(this).apply {
            setTextColor(getColor(if (libraryNight) R.color.library_night_soft else R.color.ink_soft))
            setPadding(0, dp(6), 0, dp(6))
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(4))
            addView(count)
            addView(current)
            addView(bar)
        }

        val cancelled = AtomicBoolean(false)
        val dialog = AlertDialog.Builder(themedContext())
            .setTitle(R.string.fbreader_import)
            .setView(panel)
            .setNegativeButton(R.string.cancel, null)
            .setCancelable(false)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            cancelled.set(true)
        }

        io.execute {
            val summary = try {
                val books = FbreaderImport.read(this, databaseUri)
                if (books.isEmpty()) {
                    null
                } else {
                    FbreaderImport.importLibrary(
                        context = this,
                        store = store,
                        treeUri = treeUri,
                        books = books,
                        onProgress = { done, total, name ->
                            ui.post {
                                if (isFinishing) return@post
                                bar.progress = if (total > 0) done * 100 / total else 0
                                count.text = getString(
                                    R.string.fbreader_import_progress,
                                    Fa.digits(done),
                                    Fa.digits(total)
                                )
                                current.text = name
                            }
                        },
                        cancelled = { cancelled.get() }
                    )
                }
            } catch (_: Throwable) {
                null
            }
            ui.post {
                importing = false
                if (isFinishing) return@post
                dialog.dismiss()
                if (summary == null) {
                    Snackbar.make(
                        binding.root,
                        R.string.fbreader_import_failed,
                        Snackbar.LENGTH_LONG
                    ).show()
                } else {
                    refresh()
                    Snackbar.make(
                        binding.root,
                        getString(
                            R.string.fbreader_import_done,
                            Fa.digits(summary.added),
                            Fa.digits(summary.existing),
                            Fa.digits(summary.missing),
                            Fa.digits(summary.bookmarks),
                            Fa.digits(summary.shelves)
                        ),
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /** The library palette, so the shelf can be read at night without a white page. */
    private fun applyLibraryTheme() {
        val dark = libraryNight
        val background = getColor(if (dark) R.color.library_night_bg else R.color.cream)
        val text = getColor(if (dark) R.color.library_night_text else R.color.ink_text)
        val soft = getColor(if (dark) R.color.library_night_soft else R.color.ink_soft)
        val icon = getColor(if (dark) R.color.library_night_icon else R.color.ink)
        val accent = getColor(if (dark) R.color.library_night_accent else R.color.copper)

        binding.root.setBackgroundColor(background)
        binding.headerTitle.setTextColor(text)
        binding.headerSubtitle.setTextColor(soft)
        listOf(binding.foldersButton, binding.settingsButton, binding.moreButton)
            .forEach { it.setColorFilter(icon) }
        binding.filterEmpty.setTextColor(soft)
        binding.emptyIcon.setColorFilter(icon)
        binding.emptyTitle.setTextColor(text)
        binding.emptyDesc.setTextColor(soft)
        binding.emptyAction.setTextColor(icon)
        binding.emptyAction.strokeColor = ColorStateList.valueOf(icon)
        binding.importProgress.setIndicatorColor(accent)
        binding.importProgress.trackColor =
            getColor(if (dark) R.color.library_night_surface else R.color.copper_light)
        adapter.setNight(dark)

        window.statusBarColor = background
        window.navigationBarColor = background
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }

    private fun setLibraryNight(value: Boolean) {
        libraryNight = value
        prefs.edit().putBoolean(KEY_NIGHT, value).apply()
        applyLibraryTheme()
    }

    private fun promptNewFolder(select: Boolean = true, after: ((String) -> Unit)? = null) {
        val input = EditText(themedContext()).apply {
            hint = getString(R.string.folder_name_hint)
            setSingleLine(true)
        }
        val dialog = AlertDialog.Builder(themedContext())
            .setTitle(R.string.folder_new)
            .setView(wrap(input))
            .setPositiveButton(R.string.create, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                input.error = getString(R.string.folder_name_hint)
                return@setOnClickListener
            }
            val created = store.addFolder(name)
            if (created == null) {
                input.error = getString(R.string.folder_name_hint)
                return@setOnClickListener
            }
            dialog.dismiss()
            if (select) setFilter(FOLDER_PREFIX + created) else refresh()
            after?.invoke(created)
        }
    }

    private fun showFolderOptions(name: String) {
        AlertDialog.Builder(themedContext())
            .setTitle(name)
            .setItems(
                arrayOf(
                    getString(R.string.folder_rename),
                    getString(R.string.folder_delete)
                )
            ) { _, which ->
                if (which == 0) renameFolder(name) else deleteFolder(name)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun renameFolder(name: String) {
        val input = EditText(themedContext()).apply {
            setText(name)
            setSelection(name.length)
            setSingleLine(true)
        }
        val dialog = AlertDialog.Builder(themedContext())
            .setTitle(R.string.folder_rename_title)
            .setView(wrap(input))
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.show()
        input.requestFocus()
        input.setSelection(input.text.length)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val renamed = store.renameFolder(name, input.text.toString())
            when {
                renamed -> {
                    if (filter == FOLDER_PREFIX + name) {
                        setFilter(FOLDER_PREFIX + input.text.toString().trim())
                    } else {
                        refresh()
                    }
                    dialog.dismiss()
                }
                else -> input.error = getString(R.string.folder_name_invalid)
            }
        }
    }

    private fun deleteFolder(name: String) {
        AlertDialog.Builder(themedContext())
            .setTitle(R.string.folder_delete_title)
            .setMessage(getString(R.string.folder_delete_message, name))
            .setPositiveButton(R.string.delete) { _, _ ->
                store.removeFolder(name)
                if (filter == FOLDER_PREFIX + name) setFilter(FILTER_ALL) else refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseRecentCount() {
        val labels = RECENT_OPTIONS.map {
            getString(R.string.recent_count_option, Fa.digits(it))
        }
        val checked = RECENT_OPTIONS.indexOf(recentCount).coerceAtLeast(0)
        AlertDialog.Builder(themedContext())
            .setTitle(R.string.recent_count_title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                recentCount = RECENT_OPTIONS[which]
                prefs.edit().putInt(KEY_RECENT_COUNT, recentCount).apply()
                dialog.dismiss()
                if (filter == FILTER_RECENT) refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Imports anything new in the folder chosen in settings. */
    private fun maybeScanFolder() {
        if (scanningFolder) return
        if (FolderWatcher.treeUri(this) == null) return
        scanningFolder = true
        io.execute {
            val added = try {
                FolderWatcher.scan(this, store)
            } catch (_: Throwable) {
                0
            }
            ui.post {
                scanningFolder = false
                if (added > 0 && !isFinishing) refresh()
            }
        }
    }

    /** Finds duplicate files and relates stored reading data by book hash. */
    private fun scanLibrary() {
        if (scanningFolder || importing) return
        scanningFolder = true
        binding.importProgress.visibility = View.VISIBLE
        io.execute {
            val summary = try {
                store.scanLibrary()
            } catch (_: Throwable) {
                null
            }
            ui.post {
                scanningFolder = false
                if (isFinishing) return@post
                binding.importProgress.visibility = View.GONE
                refresh()
                val message = when {
                    summary == null -> getString(R.string.scan_failed)
                    summary.duplicates > 0 ->
                        getString(R.string.scan_merged, Fa.digits(summary.duplicates))
                    else -> getString(R.string.scan_none)
                }
                Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun pickFiles() {
        if (importing) return
        try {
            picker.launch(
                arrayOf("application/pdf", "application/epub+zip", "application/octet-stream")
            )
        } catch (_: Throwable) {
            picker.launch(arrayOf("*/*"))
        }
    }

    private fun importBooks(uris: List<Uri>) {
        if (importing) return
        importing = true
        binding.importProgress.visibility = View.VISIBLE

        io.execute {
            var added = 0
            var duplicates = 0
            var failed = 0
            var unsupported = false
            for (uri in uris) {
                try {
                    val outcome = store.importBook(uri, FolderWatcher.keyFor(this, uri))
                    if (outcome.duplicate) duplicates++ else added++
                } catch (_: UnsupportedBookException) {
                    unsupported = true
                } catch (_: Throwable) {
                    failed++
                }
            }
            val failures = failed + if (unsupported) 1 else 0

            ui.post {
                importing = false
                binding.importProgress.visibility = View.GONE
                refresh()
                val message = when {
                    added > 0 && failures == 0 && duplicates == 0 ->
                        getString(R.string.import_added)
                    added > 0 -> getString(
                        R.string.import_partial,
                        Fa.digits(added),
                        Fa.digits(failures)
                    )
                    duplicates > 0 && failures == 0 ->
                        getString(R.string.import_duplicates, Fa.digits(duplicates))
                    unsupported && failures <= 1 -> getString(R.string.import_unsupported)
                    else -> getString(R.string.import_failed)
                }
                Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    override fun onBookClicked(book: Book) {
        store.touch(book.id)
        openBook(book)
    }

    private fun openBook(book: Book, chapter: Int = -1, page: Int = -1) {
        val target = if (book.format == Book.Format.PDF) {
            PdfReaderActivity::class.java
        } else {
            EpubReaderActivity::class.java
        }
        val intent = Intent(this, target)
            .putExtra(PdfReaderActivity.EXTRA_BOOK_ID, book.id)
            .putExtra(EpubReaderActivity.EXTRA_CHAPTER, chapter)
            .putExtra(EpubReaderActivity.EXTRA_PAGE, page)
        startActivity(intent)
    }

    override fun onBookLongPressed(book: Book) {
        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions.add(getString(R.string.menu_rename) to { renameBook(book) })
        actions.add(getString(R.string.menu_move) to { chooseFolderFor(book) })
        actions.add(getString(R.string.menu_book_data) to { showBookData(book) })
        actions.add(getString(R.string.menu_delete) to { confirmDelete(book) })
        // A book that lives in its own folder is the only one whose file we own.
        if (store.isInPlace(book)) {
            actions.add(getString(R.string.menu_delete_device) to { confirmDeleteFromDevice(book) })
        }
        AlertDialog.Builder(themedContext())
            .setTitle(book.title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Renames the file on the device, keeping the book pointing at its new name. */
    private fun renameBook(book: Book) {
        val input = EditText(this).apply {
            setText(book.fileName)
            setSelection(text.length)
            hint = getString(R.string.rename_hint)
            setSingleLine()
        }
        val dialog = AlertDialog.Builder(themedContext())
            .setTitle(R.string.rename_title)
            .setView(wrap(input))
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setOnClickListener {
                val name = input.text.toString().trim()
                when {
                    name.isEmpty() || name.contains('/') || name.contains('\\') ->
                        input.error = getString(R.string.rename_invalid)
                    name == book.fileName -> dialog.dismiss()
                    else -> {
                        save.isEnabled = false
                        io.execute {
                            val updated = store.renameFile(book, name)
                            ui.post {
                                if (isFinishing) return@post
                                if (updated == null) {
                                    save.isEnabled = true
                                    input.error = getString(R.string.rename_failed)
                                } else {
                                    dialog.dismiss()
                                    refresh()
                                    Snackbar.make(
                                        binding.root,
                                        R.string.rename_done,
                                        Snackbar.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    /** Removes the book and deletes the file it is read from. */
    private fun confirmDeleteFromDevice(book: Book) {
        AlertDialog.Builder(themedContext())
            .setTitle(R.string.delete_device_title)
            .setMessage(getString(R.string.delete_device_message, book.title))
            .setPositiveButton(R.string.delete) { _, _ ->
                io.execute {
                    val removed = store.deleteFromDevice(book)
                    if (removed) store.delete(book)
                    ui.post {
                        if (isFinishing) return@post
                        refresh()
                        if (!removed) {
                            Snackbar.make(
                                binding.root,
                                R.string.delete_device_failed,
                                Snackbar.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Bookmarks and highlights of one book, each with its page and description. */
    private fun showBookData(book: Book) {
        ReaderDialogs.showBookData(this, store, book) { chapter, page ->
            store.touch(book.id)
            openBook(book, chapter, page)
        }
    }

    private fun chooseFolderFor(book: Book) {
        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions.add(getString(R.string.folder_none_option) to { assign(book, null) })
        folders.forEach { name ->
            actions.add(name to { assign(book, name) })
        }
        actions.add(
            getString(R.string.folder_new) to {
                promptNewFolder(select = false) { created -> assign(book, created) }
            }
        )
        val checked = if (book.folder == null) 0 else folders.indexOf(book.folder) + 1
        AlertDialog.Builder(themedContext())
            .setTitle(R.string.menu_move_title)
            .setSingleChoiceItems(
                actions.map { it.first }.toTypedArray(),
                checked.coerceAtLeast(0)
            ) { dialog, which ->
                dialog.dismiss()
                actions[which].second.invoke()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun assign(book: Book, folder: String?) {
        store.setFolder(book.id, folder)
        refresh()
    }

    private fun confirmDelete(book: Book) {
        AlertDialog.Builder(themedContext())
            .setTitle(R.string.delete_title)
            .setMessage(
                getString(
                    if (store.isInPlace(book)) {
                        R.string.delete_message_in_place
                    } else {
                        R.string.delete_message
                    },
                    book.title
                )
            )
            .setPositiveButton(R.string.delete) { _, _ ->
                io.execute {
                    store.delete(book)
                    ui.post { refresh() }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun wrap(input: EditText): View = FrameLayout(this).apply {
        setPadding(dp(22), dp(6), dp(22), 0)
        addView(input)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()
}
