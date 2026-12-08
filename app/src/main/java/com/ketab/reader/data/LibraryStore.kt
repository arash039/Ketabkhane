package com.ketab.reader.data

import android.content.ContentResolver
import android.content.Context
import android.provider.DocumentsContract
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.ketab.reader.format.CoverFactory
import com.ketab.reader.format.EpubExtractor
import com.ketab.reader.format.EpubParser
import com.ketab.reader.format.PdfEngine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

class UnsupportedBookException : Exception("Unsupported book format")

class InvalidBookException : Exception("Invalid book file")

/** Result of adding one file: an existing copy is related to its data instead of duplicated. */
data class ImportOutcome(val book: Book, val duplicate: Boolean)

/** What a duplicate scan found and fixed. */
data class ScanSummary(val duplicates: Int, val hashes: Int)

/** What an imported backup contained. */
data class ImportSummary(val books: Int, val bookmarks: Int, val highlights: Int)

/**
 * Owns the on-device library: imported files, covers, metadata and reading positions.
 */
class LibraryStore(private val context: Context) {

    private val root = File(context.filesDir, "library")
    private val booksDir = File(root, "books")
    private val coversDir = File(root, "covers")
    private val indexFile = File(root, "index.json")
    private val foldersFile = File(root, "folders.json")

    /** Progress, bookmarks, highlights and hash links live in the internal database. */
    private val db = ReadingDatabase(context)

    init {
        booksDir.mkdirs()
        coversDir.mkdirs()
    }

    @Synchronized
    fun books(): List<Book> = read()

    @Synchronized
    fun find(id: String): Book? = read().firstOrNull { it.id == id }

    @Synchronized
    fun findBySource(sourceKey: String): Book? =
        read().firstOrNull { it.sourceUri == sourceKey }

    /** Names of the in-app shelves, in creation order. */
    @Synchronized
    fun folders(): List<String> = readFolders()

    /** Returns the stored name (existing match keeps its spelling) or null if blank. */
    @Synchronized
    fun addFolder(name: String): String? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        val existing = readFolders()
        existing.firstOrNull { it.equals(clean, ignoreCase = true) }?.let { return it }
        writeFolders(existing + clean)
        return clean
    }

    @Synchronized
    fun renameFolder(from: String, to: String): Boolean {
        val clean = to.trim()
        if (clean.isEmpty() || clean == from) return false
        val list = readFolders()
        val index = list.indexOf(from)
        if (index < 0) return false
        if (list.any { it != from && it.equals(clean, ignoreCase = true) }) return false
        val updated = list.toMutableList()
        updated[index] = clean
        writeFolders(updated)
        val books = read()
        if (books.any { it.folder == from }) {
            write(books.map { if (it.folder == from) it.copy(folder = clean) else it })
        }
        return true
    }

    @Synchronized
    fun removeFolder(name: String) {
        writeFolders(readFolders().filterNot { it == name })
        val books = read()
        if (books.any { it.folder == name }) {
            write(books.map { if (it.folder == name) it.copy(folder = null) else it })
        }
    }

    @Synchronized
    fun setFolder(bookId: String, folder: String?) {
        val books = read()
        val index = books.indexOfFirst { it.id == bookId }
        if (index < 0) return
        val clean = folder?.trim()?.takeIf { it.isNotEmpty() }
        if (books[index].folder == clean) return
        val updated = books.toMutableList()
        updated[index] = updated[index].copy(folder = clean)
        write(updated)
    }

    fun file(book: Book): File = File(booksDir, book.fileName)

    /** True when the book is read from its own folder instead of a private copy. */
    fun isInPlace(book: Book): Boolean = !book.documentUri.isNullOrBlank()

    /** Opens a PDF where it lies, through the permission the user granted. */
    fun pdfEngine(book: Book): PdfEngine {
        val document = book.documentUri
        if (document.isNullOrBlank()) return PdfEngine(file(book))
        val descriptor = context.contentResolver.openFileDescriptor(Uri.parse(document), "r")
            ?: throw IOException("Document is not readable")
        return try {
            PdfEngine(descriptor)
        } catch (t: Throwable) {
            descriptor.close()
            throw t
        }
    }

    /**
     * The zip the EPUB reader unpacks. A book kept in place is streamed into the
     * cache only for that unpacking; [isInPlace] tells the caller to delete it.
     */
    fun epubFile(book: Book): File {
        val document = book.documentUri
        if (document.isNullOrBlank()) return file(book)
        return copyToCache(Uri.parse(document), "epub-${book.id}.zip")
    }

    /**
     * Adds a book. The file stays in its own folder: only its location, metadata
     * and hash are stored. A file with the same SHA-256 as a book already in the
     * shelf is not added twice; the existing book adopts any data archived under
     * that hash.
     */
    @Synchronized
    fun importBook(uri: Uri, sourceKey: String? = null): ImportOutcome {
        if (sourceKey != null) {
            read().firstOrNull { it.sourceUri == sourceKey }?.let {
                return ImportOutcome(it, true)
            }
        }
        // The very same document (from a folder scan, the picker or an import)
        // is already on the shelf: relate to it instead of adding a second card.
        read().firstOrNull { it.documentUri == uri.toString() }?.let {
            return ImportOutcome(it, true)
        }
        val resolver = context.contentResolver
        val displayName = queryName(resolver, uri).orEmpty().ifBlank { "book" }
        val fallbackTitle = displayName.substringBeforeLast('.').trim()
            .ifBlank { context.getString(com.ketab.reader.R.string.book_untitled) }
        val extension = displayName.substringAfterLast('.', "").lowercase()
        val mime = resolver.getType(uri).orEmpty()

        val format = when {
            extension == "epub" || mime.contains("epub") -> Book.Format.EPUB
            extension == "pdf" || mime.contains("pdf") -> Book.Format.PDF
            else -> throw UnsupportedBookException()
        }

        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val hash = hashOf(uri)
        if (hash != null) {
            val duplicate = ensureHashes(read()).firstOrNull { it.hash == hash }
            if (duplicate != null) {
                db.linkBook(hash, duplicate.id, duplicate.title)
                return ImportOutcome(withProgress(duplicate), true)
            }
        }
        return ImportOutcome(
            createInPlaceBook(id, uri, displayName, format, fallbackTitle, sourceKey, hash),
            duplicate = false
        )
    }

    private fun createInPlaceBook(
        id: String,
        uri: Uri,
        displayName: String,
        format: Book.Format,
        fallbackTitle: String,
        sourceKey: String?,
        hash: String?
    ): Book {
        var title = fallbackTitle
        var author = ""
        var language = ""
        var cover: Bitmap? = null

        var pageCount = 0
        when (format) {
            Book.Format.EPUB -> {
                val temp = try {
                    copyToCache(uri, "import-$id.epub")
                } catch (_: Throwable) {
                    null
                }
                if (temp != null) {
                    try {
                        val document = EpubParser.parse(temp)
                        if (document.title.isNotBlank()) title = document.title
                        author = document.author
                        language = document.language
                        cover = document.coverBytes?.let { decodeScaled(it, 800) }
                    } catch (_: Throwable) {
                        // Keep the book: reading may still work without metadata.
                    } finally {
                        temp.delete()
                    }
                }
            }

            Book.Format.PDF -> {
                try {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                        PdfEngine(descriptor).use { engine ->
                            pageCount = engine.pageCount
                            if (engine.pageCount > 0) {
                                cover = engine.render(0, null, 560, 900).bitmap
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        val bitmap = cover ?: CoverFactory.placeholder(context, title, id)
        val coverName = saveCover(bitmap, id)
        if (cover != null) cover.recycle()

        val now = System.currentTimeMillis()
        val book = Book(
            id = id,
            title = title.trim().ifBlank { fallbackTitle },
            author = author.trim(),
            fileName = displayName,
            format = format,
            coverFile = coverName,
            language = language,
            addedAt = now,
            lastOpenedAt = now,
            chapterIndex = 0,
            pageIndex = 0,
            pageCount = pageCount,
            progress = 0f,
            sourceUri = sourceKey,
            hash = hash,
            documentUri = uri.toString()
        )
        val list = read() + book
        write(list)
        if (!hash.isNullOrBlank()) db.linkBook(hash, book.id, book.title)
        return book
    }

    /** Streams a document into the cache, for parsers that need a real file. */
    private fun copyToCache(uri: Uri, name: String): File {
        val temp = File(context.cacheDir, name)
        context.contentResolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
        } ?: throw IOException("Document is not readable")
        return temp
    }

    @Synchronized
    fun touch(bookId: String) {
        val list = read()
        val index = list.indexOfFirst { it.id == bookId }
        if (index < 0) return
        val updated = list.toMutableList()
        updated[index] = updated[index].copy(lastOpenedAt = System.currentTimeMillis())
        write(updated)
    }

    @Synchronized
    fun updateEpubPosition(bookId: String, chapter: Int, page: Int, progress: Float) {
        saveProgress(bookId, chapter, page, 0, progress)
        touch(bookId)
    }

    @Synchronized
    fun updatePdfPosition(bookId: String, page: Int, pageCount: Int, progress: Float) {
        saveProgress(bookId, 0, page, pageCount, progress)
        touch(bookId)
    }

    private fun saveProgress(bookId: String, chapter: Int, page: Int, pageCount: Int, progress: Float) {
        try {
            db.saveProgress(bookId, chapter, page, pageCount, progress.coerceIn(0f, 1f))
        } catch (_: Throwable) {
        }
    }

    /** Keeps the furthest position when a position comes from another reader. */
    @Synchronized
    fun importProgress(bookId: String, chapter: Int, page: Int, pageCount: Int, percent: Float) {
        try {
            db.mergeProgress(bookId, chapter, page, pageCount, percent.coerceIn(0f, 1f))
        } catch (_: Throwable) {
        }
    }

    /** Sets when a book was last read, for data carried over from another app. */
    @Synchronized
    fun setLastOpened(bookId: String, at: Long) {
        if (at <= 0L) return
        val list = read()
        val index = list.indexOfFirst { it.id == bookId }
        if (index < 0) return
        val updated = list.toMutableList()
        updated[index] = updated[index].copy(lastOpenedAt = at)
        write(updated)
    }

    @Synchronized
    fun progress(bookId: String): ReadingProgress? = try {
        db.progress(bookId)
    } catch (_: Throwable) {
        null
    }

    /* ----------------------------------------------------------- bookmarks */

    @Synchronized
    fun bookmarks(bookId: String): List<Bookmark> = try {
        db.bookmarks(bookId)
    } catch (_: Throwable) {
        emptyList()
    }

    @Synchronized
    fun addBookmark(
        bookId: String,
        chapter: Int,
        page: Int,
        locator: String,
        title: String,
        note: String,
        createdAt: Long = System.currentTimeMillis()
    ): Bookmark = db.addBookmark(bookId, chapter, page, locator, title, note, createdAt)

    @Synchronized
    fun updateBookmarkNote(id: Long, note: String) = db.updateBookmarkNote(id, note)

    @Synchronized
    fun deleteBookmark(id: Long) = db.deleteBookmark(id)

    /* ---------------------------------------------------------- highlights */

    @Synchronized
    fun highlights(bookId: String, locator: String): List<Highlight> = try {
        db.highlights(bookId, locator)
    } catch (_: Throwable) {
        emptyList()
    }

    /** Every highlight of a book, across chapters. */
    @Synchronized
    fun highlights(bookId: String): List<Highlight> = try {
        db.allHighlights(bookId)
    } catch (_: Throwable) {
        emptyList()
    }

    @Synchronized
    fun highlight(id: Long): Highlight? = try {
        db.highlight(id)
    } catch (_: Throwable) {
        null
    }

    @Synchronized
    fun addHighlight(
        bookId: String,
        chapter: Int,
        locator: String,
        start: Int,
        end: Int,
        text: String,
        page: Int = 0,
        title: String = ""
    ): Highlight? = try {
        db.addHighlight(bookId, chapter, locator, start, end, text, page, title)
    } catch (_: Throwable) {
        null
    }

    @Synchronized
    fun deleteHighlight(id: Long) = db.deleteHighlight(id)

    /* --------------------------------------------------------- hash / scan */

    /**
     * Checks the whole library for duplicate files and for reading data whose
     * book was removed earlier. Duplicates are merged into the oldest copy.
     */
    @Synchronized
    fun scanLibrary(): ScanSummary {
        val original = read()
        var hashed = 0
        val updated = original.map { book ->
            if (book.hash.isNullOrBlank()) {
                val hash = hashOf(book)
                if (hash != null) {
                    hashed++
                    book.copy(hash = hash)
                } else {
                    book
                }
            } else {
                book
            }
        }

        val removed = ArrayList<Book>()
        updated.filter { !it.hash.isNullOrBlank() }
            .groupBy { it.hash!! }
            .values
            .forEach { group ->
                if (group.size < 2) return@forEach
                val canonical = group.minWithOrNull(
                    compareBy<Book> { it.addedAt }.thenBy { it.id }
                ) ?: return@forEach
                for (duplicate in group) {
                    if (duplicate.id == canonical.id) continue
                    db.mergeBookData(duplicate.id, canonical.id)
                    removed.add(duplicate)
                }
            }

        if (removed.isNotEmpty()) {
            for (book in removed) {
                if (!isInPlace(book)) File(booksDir, book.fileName).delete()
                book.coverFile?.let { File(coversDir, it).delete() }
                EpubExtractor.dir(context, book.id).deleteRecursively()
            }
        }

        val kept = updated.filterNot { candidate -> removed.any { it.id == candidate.id } }
        write(kept)
        for (book in kept) {
            val hash = book.hash
            if (!hash.isNullOrBlank()) db.linkBook(hash, book.id, book.title)
        }
        return ScanSummary(removed.size, hashed)
    }

    /** Fills in hashes for books imported before hashes existed. */
    private fun ensureHashes(books: List<Book>): List<Book> {
        var changed = false
        val updated = books.map { book ->
            if (book.hash.isNullOrBlank()) {
                val hash = hashOf(book)
                if (hash != null) {
                    changed = true
                    book.copy(hash = hash)
                } else {
                    book
                }
            } else {
                book
            }
        }
        if (changed) write(updated)
        return updated
    }

    private fun hashOf(uri: Uri): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hashOf(book: Book): String? {
        val document = book.documentUri
        return if (document.isNullOrBlank()) hashOf(file(book)) else hashOf(Uri.parse(document))
    }

    private fun hashOf(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    } catch (_: Throwable) {
        null
    }

    /* ------------------------------------------------------ export import */

    /** Reading data of every book, in a portable JSON document. */
    @Synchronized
    fun exportReadingData(): JSONObject {
        val root = JSONObject()
        root.put("app", "ketab")
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())
        val books = JSONArray()
        for (book in ensureHashes(read())) {
            val entry = JSONObject()
            entry.put("id", book.id)
            entry.put("hash", book.hash.orEmpty())
            entry.put("title", book.title)
            db.progress(book.id)?.let { progress ->
                entry.put("progress", JSONObject().apply {
                    put("chapter", progress.chapter)
                    put("page", progress.page)
                    put("pageCount", progress.pageCount)
                    put("percent", progress.percent.toDouble())
                    put("updatedAt", progress.updatedAt)
                })
            }
            val marks = JSONArray()
            for (mark in db.bookmarks(book.id)) {
                marks.put(JSONObject().apply {
                    put("chapter", mark.chapter)
                    put("page", mark.page)
                    put("locator", mark.locator)
                    put("title", mark.title)
                    put("note", mark.note)
                    put("createdAt", mark.createdAt)
                })
            }
            entry.put("bookmarks", marks)
            val highlights = JSONArray()
            for (highlight in db.allHighlights(book.id)) {
                highlights.put(JSONObject().apply {
                    put("chapter", highlight.chapter)
                    put("locator", highlight.locator)
                    put("start", highlight.start)
                    put("end", highlight.end)
                    put("text", highlight.text)
                    put("page", highlight.page)
                    put("title", highlight.title)
                    put("createdAt", highlight.createdAt)
                })
            }
            entry.put("highlights", highlights)
            books.put(entry)
        }
        root.put("books", books)
        return root
    }

    /**
     * Merges a backup into the database. Entries are matched to local books by
     * file hash (or id); data for a book that is not in the shelf yet is kept
     * under its hash until that book is imported.
     */
    @Synchronized
    fun importReadingData(root: JSONObject): ImportSummary {
        val entries = root.optJSONArray("books") ?: return ImportSummary(0, 0, 0)
        val books = ensureHashes(read())
        val byId = books.associateBy { it.id }
        val byHash = books.filter { !it.hash.isNullOrBlank() }
            .associateBy { it.hash!! }
        var matched = 0
        var addedBookmarks = 0
        var addedHighlights = 0

        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val hash = entry.optString("hash", "").trim()
            val id = entry.optString("id", "").trim()
            val local = (if (hash.isNotEmpty()) byHash[hash] else null)
                ?: byId[id]
            val target = local?.id
                ?: if (hash.isNotEmpty()) ReadingDatabase.archiveId(hash) else continue
            if (local != null) {
                matched++
                if (hash.isNotEmpty()) db.linkBook(hash, local.id, local.title)
            }

            entry.optJSONObject("progress")?.let { progress ->
                db.mergeProgress(
                    target,
                    progress.optInt("chapter", 0),
                    progress.optInt("page", 0),
                    progress.optInt("pageCount", 0),
                    progress.optDouble("percent", 0.0).toFloat()
                )
            }

            val markKeys = db.bookmarks(target).map { markKey(it) }.toMutableSet()
            val marks = entry.optJSONArray("bookmarks") ?: JSONArray()
            for (j in 0 until marks.length()) {
                val mark = marks.optJSONObject(j) ?: continue
                val chapter = mark.optInt("chapter", 0)
                val page = mark.optInt("page", 0)
                val locator = mark.optString("locator", "")
                val title = mark.optString("title", "")
                val note = mark.optString("note", "")
                val key = "$chapter|$page|$locator|$note"
                if (!markKeys.add(key)) continue
                db.addBookmark(target, chapter, page, locator, title, note)
                addedBookmarks++
            }

            val highlightKeys = db.allHighlights(target)
                .map { highlightKey(it) }.toMutableSet()
            val highlights = entry.optJSONArray("highlights") ?: JSONArray()
            for (j in 0 until highlights.length()) {
                val highlight = highlights.optJSONObject(j) ?: continue
                val chapter = highlight.optInt("chapter", 0)
                val locator = highlight.optString("locator", "")
                val start = highlight.optInt("start", 0)
                val end = highlight.optInt("end", 0)
                val key = "$chapter|$locator|$start|$end"
                if (!highlightKeys.add(key)) continue
                db.addHighlight(
                    target,
                    chapter,
                    locator,
                    start,
                    end,
                    highlight.optString("text", ""),
                    highlight.optInt("page", 0),
                    highlight.optString("title", "")
                )
                addedHighlights++
            }
        }
        return ImportSummary(matched, addedBookmarks, addedHighlights)
    }

    private fun markKey(mark: Bookmark): String =
        "${mark.chapter}|${mark.page}|${mark.locator}|${mark.note}"

    private fun highlightKey(highlight: Highlight): String =
        "${highlight.chapter}|${highlight.locator}|${highlight.start}|${highlight.end}"

    /**
     * Deletes the file the book is read from. A book kept in its own folder is
     * deleted through the document provider; a private copy is deleted directly.
     */
    @Synchronized
    fun deleteFromDevice(book: Book): Boolean {
        val document = book.documentUri
        if (document.isNullOrBlank()) {
            val copy = file(book)
            return !copy.exists() || copy.delete()
        }
        return try {
            DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(document))
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Renames the book's file where it lives. A book kept in place gets a new
     * document location back from the provider, which is stored so it keeps
     * opening. Returns the updated book, or null when the name is unusable or
     * the provider refused.
     */
    @Synchronized
    fun renameFile(book: Book, newName: String): Book? {
        val clean = newName.trim()
        if (clean.isEmpty() || clean == book.fileName) return null
        if (clean.any { it == '/' || it == '\\' }) return null

        // A title that came from the file name follows it; a real book title stays.
        val oldBase = book.fileName.substringBeforeLast('.').trim()
        val newBase = clean.substringBeforeLast('.').trim().ifBlank { clean }
        val renamed = book.copy(
            fileName = clean,
            title = if (book.title == oldBase) newBase else book.title
        )

        val document = book.documentUri
        if (document.isNullOrBlank()) {
            val target = File(booksDir, clean)
            if (target.exists()) return null
            val source = file(book)
            if (source.exists() && !source.renameTo(target)) return null
            write(read().map { if (it.id == book.id) renamed else it })
            return renamed
        }

        val moved = try {
            DocumentsContract.renameDocument(
                context.contentResolver,
                Uri.parse(document),
                clean
            )
        } catch (_: Throwable) {
            null
        } ?: return null
        val updated = renamed.copy(documentUri = moved.toString())
        write(read().map { if (it.id == book.id) updated else it })
        return updated
    }

    @Synchronized
    fun delete(book: Book) {
        write(read().filterNot { it.id == book.id })
        if (!isInPlace(book)) File(booksDir, book.fileName).delete()
        book.coverFile?.let { File(coversDir, it).delete() }
        EpubExtractor.dir(context, book.id).deleteRecursively()
        // Data of a hashed book is kept so the same file can adopt it when it is
        // added again; unhashed books have nothing to relate it with.
        if (book.hash.isNullOrBlank()) {
            try {
                db.deleteForBook(book.id)
            } catch (_: Throwable) {
            }
        }
    }

    private fun read(): List<Book> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val array = JSONArray(indexFile.readText())
            (0 until array.length()).mapNotNull { i ->
                try {
                    Book.fromJson(array.getJSONObject(i))
                } catch (_: Throwable) {
                    null
                }
            }.filter { it.documentUri?.isNotBlank() == true || File(booksDir, it.fileName).exists() }
                .map { withProgress(it) }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Applies the reading position stored in the database onto the book metadata. */
    private fun withProgress(book: Book): Book {
        val stored = try {
            db.progress(book.id)
        } catch (_: Throwable) {
            null
        } ?: return book
        return if (book.format == Book.Format.EPUB) {
            book.copy(
                chapterIndex = stored.chapter,
                epubPage = stored.page,
                progress = stored.percent
            )
        } else {
            book.copy(
                pageIndex = stored.page,
                pageCount = if (stored.pageCount > 0) stored.pageCount else book.pageCount,
                progress = stored.percent
            )
        }
    }

    private fun readFolders(): List<String> = try {
        if (!foldersFile.exists()) {
            emptyList()
        } else {
            val array = JSONArray(foldersFile.readText())
            (0 until array.length()).mapNotNull { i ->
                array.optString(i, "").takeIf { it.isNotBlank() }
            }
        }
    } catch (_: Throwable) {
        emptyList()
    }

    private fun writeFolders(list: List<String>) {
        try {
            foldersFile.writeText(JSONArray(list).toString())
        } catch (_: Throwable) {
        }
    }

    private fun write(list: List<Book>) {
        try {
            val array = JSONArray()
            list.forEach { array.put(it.toJson()) }
            val temp = File(root, "index.json.tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(indexFile)) {
                indexFile.writeText(array.toString())
                temp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveCover(bitmap: Bitmap, id: String): String {
        val output = File(coversDir, "$id.jpg")
        FileOutputStream(output).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return output.name
    }

    private fun decodeScaled(bytes: ByteArray, targetWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: Throwable) {
            null
        }
    }

    private fun looksValid(file: File, format: Book.Format): Boolean {
        if (file.length() < 64) return false
        val header = ByteArray(4)
        val read = file.inputStream().use { it.read(header) }
        if (read < 4) return false
        return when (format) {
            Book.Format.PDF -> String(header, Charsets.ISO_8859_1) == "%PDF"
            Book.Format.EPUB ->
                header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
        }
    }

    private fun queryName(resolver: ContentResolver, uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Throwable) {
        null
    }
}
