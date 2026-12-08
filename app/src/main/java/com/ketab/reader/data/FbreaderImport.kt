package com.ketab.reader.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** A saved place of an FBReader book, reduced to a page and its description. */
data class FbreaderBookmark(val page: Int, val text: String, val createdAt: Long)

/** One book of FBReader's library, with everything Ketabkhan can take over. */
data class FbreaderBook(
    val title: String,
    val path: String,
    val page: Int,
    val pageCount: Int,
    val percent: Float,
    val lastOpenedAt: Long,
    val bookmarks: List<FbreaderBookmark>,
    val shelves: List<String>
)

/** What one FBReader import did. */
data class FbreaderSummary(
    val total: Int = 0,
    val added: Int = 0,
    val existing: Int = 0,
    val missing: Int = 0,
    val bookmarks: Int = 0,
    val shelves: Int = 0
)

/**
 * Takes over the library of FBReader: its books, the page each one was left on,
 * the page bookmarks and the shelves they were filed under. FBReader counts a
 * PDF page as a paragraph, so its positions translate to a page number exactly.
 */
object FbreaderImport {

    private val PAGE_MARK = Regex("""^<Page \d+>$""")
    private val YEAR = Regex("""^\d{4}$""")

    private val STORAGE = listOf(
        "storage/emulated/0/",
        "storage/self/primary/",
        "mnt/sdcard/",
        "sdcard/"
    )

    private const val QUERY =
        "select b.book_id, b.title, u.uri, p.numerator, p.denominator, s.paragraph, " +
            "(select max(h.timestamp) from BookHistory h " +
            "where h.book_id = b.book_id and h.event = 1) " +
            "from Books b " +
            "join BookUri bu on bu.book_id = b.book_id " +
            "join Uri u on u.uri_id = bu.uri_id " +
            "left join BookReadingProgress p on p.book_id = b.book_id " +
            "left join BookState s on s.book_id = b.book_id " +
            "where b.`exists` = 1"

    /** Reads the books of a books.db chosen by the user. */
    fun read(context: Context, dbUri: Uri): List<FbreaderBook> {
        val copy = File(context.cacheDir, "fbreader-books.db")
        copy.delete()
        context.contentResolver.openInputStream(dbUri)?.use { input ->
            copy.outputStream().use { output -> input.copyTo(output) }
        } ?: return emptyList()

        val db = try {
            SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
        } catch (t: Throwable) {
            copy.delete()
            throw t
        }
        try {
            val books = ArrayList<FbreaderBook>()
            db.rawQuery(QUERY, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val path = filePath(cursor.getString(2)) ?: continue
                    val numerator = if (cursor.isNull(3)) 0 else cursor.getInt(3)
                    val denominator = if (cursor.isNull(4)) 0 else cursor.getInt(4)
                    val paragraph = if (cursor.isNull(5)) -1 else cursor.getInt(5)
                    val pageCount = maxOf(0, denominator)
                    val page = when {
                        pageCount > 0 -> (if (paragraph >= 0) paragraph else numerator - 1)
                            .coerceIn(0, pageCount - 1)
                        else -> maxOf(0, paragraph)
                    }
                    books.add(
                        FbreaderBook(
                            title = cursor.getString(1).orEmpty(),
                            path = path,
                            page = page,
                            pageCount = pageCount,
                            percent =
                                if (denominator > 0) {
                                    (numerator.toFloat() / denominator).coerceIn(0f, 1f)
                                } else {
                                    0f
                                },
                            lastOpenedAt = if (cursor.isNull(6)) 0L else cursor.getLong(6),
                            bookmarks = bookmarks(db, id, pageCount),
                            shelves = shelves(db, id)
                        )
                    )
                }
            }
            return books
        } finally {
            db.close()
            copy.delete()
        }
    }

    private fun bookmarks(db: SQLiteDatabase, bookId: Long, pageCount: Int): List<FbreaderBookmark> {
        val list = ArrayList<FbreaderBookmark>()
        try {
            db.rawQuery(
                "select paragraph, bookmark_text, creation_time from Bookmarks " +
                    "where book_id = ? order by paragraph",
                arrayOf(bookId.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val page = if (pageCount > 0) {
                        cursor.getInt(0).coerceIn(0, pageCount - 1)
                    } else {
                        maxOf(0, cursor.getInt(0))
                    }
                    val raw = cursor.getString(1).orEmpty()
                    val text = if (PAGE_MARK.matches(raw.trim())) "" else raw
                    list.add(
                        FbreaderBookmark(
                            page = page,
                            text = text,
                            createdAt = cursor.getLong(2)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            // An older schema without bookmarks simply brings no bookmarks.
        }
        return list
    }

    /** The user's own shelves; FBReader prefixes them with custom_. */
    private fun shelves(db: SQLiteDatabase, bookId: Long): List<String> = try {
        val list = ArrayList<String>()
        db.rawQuery(
            "select l.name from BookLabel bl join Labels l on l.label_id = bl.label_id " +
                "where bl.book_id = ?",
            arrayOf(bookId.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val raw = cursor.getString(0).orEmpty().trim()
                if (!raw.startsWith("custom_")) continue
                val name = raw.removePrefix("custom_").trim()
                if (name.isNotEmpty()) list.add(name)
            }
        }
        list
    } catch (_: Throwable) {
        emptyList()
    }

    /**
     * Copies every book of [books] that can be found under [treeUri] into the
     * library and applies its position, bookmarks and shelf.
     */
    fun importLibrary(
        context: Context,
        store: LibraryStore,
        treeUri: Uri,
        books: List<FbreaderBook>,
        onProgress: (done: Int, total: Int, title: String) -> Unit,
        cancelled: () -> Boolean
    ): FbreaderSummary {
        val tree = try {
            DocumentFile.fromTreeUri(context, treeUri)
        } catch (_: Throwable) {
            null
        } ?: return FbreaderSummary(total = books.size, missing = books.size)

        val prefix = try {
            DocumentsContract.getTreeDocumentId(treeUri).substringAfter(':', "").trim('/')
        } catch (_: Throwable) {
            ""
        }
        val index = indexOf(tree)

        var added = 0
        var existing = 0
        var missing = 0
        var bookmarkCount = 0
        var shelfCount = 0

        for ((i, entry) in books.withIndex()) {
            if (cancelled()) break
            onProgress(i, books.size, entry.title)
            val document = resolve(index, entry, prefix)
            if (document == null) {
                missing++
                continue
            }
            try {
                val outcome = store.importBook(
                    document.uri,
                    FolderWatcher.keyFor(context, document.uri)
                )
                if (outcome.duplicate) existing++ else added++
                val bookId = outcome.book.id

                if (entry.pageCount > 0 || entry.percent > 0f) {
                    store.importProgress(bookId, 0, entry.page, entry.pageCount, entry.percent)
                }

                val known = store.bookmarks(bookId).map { it.page }.toMutableSet()
                for (mark in entry.bookmarks) {
                    if (!known.add(mark.page)) continue
                    store.addBookmark(
                        bookId = bookId,
                        chapter = 0,
                        page = mark.page,
                        locator = "",
                        title = "",
                        note = mark.text,
                        createdAt = mark.createdAt
                    )
                    bookmarkCount++
                }

                val shelf = chooseShelf(entry.shelves)
                if (shelf != null && store.find(bookId)?.folder == null) {
                    val name = store.addFolder(shelf)
                    if (name != null) {
                        store.setFolder(bookId, name)
                        shelfCount++
                    }
                }

                store.setLastOpened(bookId, entry.lastOpenedAt)
            } catch (_: Throwable) {
                missing++
            }
        }

        return FbreaderSummary(
            total = books.size,
            added = added,
            existing = existing,
            missing = missing,
            bookmarks = bookmarkCount,
            shelves = shelfCount
        )
    }

    /** Ketabkhan files a book under one shelf, so a year is the last choice. */
    private fun chooseShelf(shelves: List<String>): String? =
        shelves.firstOrNull { !YEAR.matches(it) } ?: shelves.firstOrNull()

    private fun filePath(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (!raw.startsWith("file://")) return null
        return try {
            Uri.parse(raw).path
        } catch (_: Throwable) {
            null
        }
    }

    private class Index(
        val byPath: MutableMap<String, DocumentFile> = HashMap(),
        val byName: MutableMap<String, MutableList<DocumentFile>> = HashMap()
    )

    private fun indexOf(root: DocumentFile): Index {
        val index = Index()
        val pending = ArrayDeque<Pair<DocumentFile, String>>()
        pending.add(root to "")
        var visited = 0
        while (pending.isNotEmpty() && visited < 6000) {
            val (dir, base) = pending.removeLast()
            val children = try {
                dir.listFiles()
            } catch (_: Throwable) {
                emptyArray()
            }
            for (child in children) {
                val name = child.name ?: continue
                visited++
                val relative = if (base.isEmpty()) name else "$base/$name"
                if (child.isDirectory) {
                    pending.add(child to relative)
                    continue
                }
                if (!name.endsWith(".pdf", true) && !name.endsWith(".epub", true)) continue
                index.byPath[key(relative)] = child
                index.byName.getOrPut(key(name)) { ArrayList() }.add(child)
            }
        }
        return index
    }

    private fun resolve(index: Index, book: FbreaderBook, prefix: String): DocumentFile? {
        val absolute = book.path.trim('/')
        val tail = STORAGE.firstOrNull { absolute.startsWith(it) }
            ?.let { absolute.removePrefix(it) }
            ?: absolute
        if (prefix.isNotEmpty() && tail.startsWith("$prefix/")) {
            index.byPath[key(tail.removePrefix("$prefix/"))]?.let { return it }
        }
        index.byPath[key(tail)]?.let { return it }

        // A different folder layout still matches when the file name is unique.
        val name = tail.substringAfterLast('/')
        val matches = index.byName[key(name)].orEmpty()
        return if (matches.size == 1) matches.first() else null
    }

    private fun key(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFC).lowercase(Locale.ROOT)
}
