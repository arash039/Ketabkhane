package com.ketab.reader.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Reading position of a book, kept in the internal database. */
data class ReadingProgress(
    val chapter: Int,
    val page: Int,
    val pageCount: Int,
    val percent: Float,
    val updatedAt: Long
)

/** A saved page: [locator] is the EPUB chapter path (empty for PDFs). */
data class Bookmark(
    val id: Long,
    val bookId: String,
    val chapter: Int,
    val page: Int,
    val locator: String,
    val title: String,
    val note: String,
    val createdAt: Long
)

/** A highlighted span of chapter text, anchored by character offsets. */
data class Highlight(
    val id: Long,
    val bookId: String,
    val chapter: Int,
    val locator: String,
    val start: Int,
    val end: Int,
    val text: String,
    val createdAt: Long,
    /** Chapter-local page the passage was highlighted on. */
    val page: Int = 0,
    /** Title of the chapter, for lists outside the reader. */
    val title: String = ""
)

/**
 * Internal store for everything tied to reading a book: where the reader left
 * off, the page bookmarks, the highlighted passages and the links between a
 * file hash and the book that currently owns its reading data.
 */
class ReadingDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION) {

    companion object {
        private const val NAME = "reading.db"
        private const val VERSION = 2

        /** Reading data imported before its book exists is archived under this id. */
        fun archiveId(hash: String): String = "hash:$hash"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE progress (" +
                "book_id TEXT PRIMARY KEY," +
                "chapter INTEGER NOT NULL DEFAULT 0," +
                "page INTEGER NOT NULL DEFAULT 0," +
                "page_count INTEGER NOT NULL DEFAULT 0," +
                "percent REAL NOT NULL DEFAULT 0," +
                "updated_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE bookmarks (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "book_id TEXT NOT NULL," +
                "chapter INTEGER NOT NULL DEFAULT 0," +
                "page INTEGER NOT NULL DEFAULT 0," +
                "locator TEXT NOT NULL DEFAULT ''," +
                "title TEXT NOT NULL DEFAULT ''," +
                "note TEXT NOT NULL DEFAULT ''," +
                "created_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX idx_bookmarks_book ON bookmarks(book_id)")
        db.execSQL(
            "CREATE TABLE highlights (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "book_id TEXT NOT NULL," +
                "chapter INTEGER NOT NULL DEFAULT 0," +
                "locator TEXT NOT NULL DEFAULT ''," +
                "start_offset INTEGER NOT NULL DEFAULT 0," +
                "end_offset INTEGER NOT NULL DEFAULT 0," +
                "text TEXT NOT NULL DEFAULT ''," +
                "page INTEGER NOT NULL DEFAULT 0," +
                "title TEXT NOT NULL DEFAULT ''," +
                "created_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX idx_highlights_book ON highlights(book_id, locator)")
        createLinks(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE highlights ADD COLUMN page INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE highlights ADD COLUMN title TEXT NOT NULL DEFAULT ''")
            createLinks(db)
        }
    }

    private fun createLinks(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS book_links (" +
                "hash TEXT PRIMARY KEY," +
                "book_id TEXT NOT NULL," +
                "title TEXT NOT NULL DEFAULT ''," +
                "updated_at INTEGER NOT NULL DEFAULT 0)"
        )
    }

    /* ------------------------------------------------------------ progress */

    fun progress(bookId: String): ReadingProgress? = progressFrom(readableDatabase, bookId)

    private fun progressFrom(db: SQLiteDatabase, bookId: String): ReadingProgress? =
        db.query(
            "progress", null, "book_id=?", arrayOf(bookId), null, null, null
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            ReadingProgress(
                chapter = cursor.getInt(cursor.getColumnIndexOrThrow("chapter")),
                page = cursor.getInt(cursor.getColumnIndexOrThrow("page")),
                pageCount = cursor.getInt(cursor.getColumnIndexOrThrow("page_count")),
                percent = cursor.getDouble(cursor.getColumnIndexOrThrow("percent")).toFloat(),
                updatedAt = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
            )
        }

    fun saveProgress(bookId: String, chapter: Int, page: Int, pageCount: Int, percent: Float) {
        saveProgressInto(writableDatabase, bookId, chapter, page, pageCount, percent)
    }

    private fun saveProgressInto(
        db: SQLiteDatabase,
        bookId: String,
        chapter: Int,
        page: Int,
        pageCount: Int,
        percent: Float
    ) {
        val values = ContentValues().apply {
            put("book_id", bookId)
            put("chapter", chapter)
            put("page", page)
            put("page_count", pageCount)
            put("percent", percent.toDouble())
            put("updated_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict(
            "progress", null, values, SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    /** Keeps the furthest position when two copies of a book are joined. */
    fun mergeProgress(bookId: String, chapter: Int, page: Int, pageCount: Int, percent: Float) {
        val existing = progress(bookId)
        if (existing == null || percent > existing.percent) {
            saveProgress(bookId, chapter, page, pageCount, percent.coerceIn(0f, 1f))
        }
    }

    /* ----------------------------------------------------------- bookmarks */

    fun bookmarks(bookId: String): List<Bookmark> {
        val list = ArrayList<Bookmark>()
        readableDatabase.query(
            "bookmarks", null, "book_id=?", arrayOf(bookId), null, null, "created_at DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    Bookmark(
                        id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
                        bookId = bookId,
                        chapter = cursor.getInt(cursor.getColumnIndexOrThrow("chapter")),
                        page = cursor.getInt(cursor.getColumnIndexOrThrow("page")),
                        locator = cursor.getString(cursor.getColumnIndexOrThrow("locator")),
                        title = cursor.getString(cursor.getColumnIndexOrThrow("title")),
                        note = cursor.getString(cursor.getColumnIndexOrThrow("note")),
                        createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at"))
                    )
                )
            }
        }
        return list
    }

    fun addBookmark(
        bookId: String,
        chapter: Int,
        page: Int,
        locator: String,
        title: String,
        note: String,
        createdAt: Long = System.currentTimeMillis()
    ): Bookmark {
        val now = createdAt
        val values = ContentValues().apply {
            put("book_id", bookId)
            put("chapter", chapter)
            put("page", page)
            put("locator", locator)
            put("title", title)
            put("note", note)
            put("created_at", now)
        }
        val id = writableDatabase.insert("bookmarks", null, values)
        return Bookmark(id, bookId, chapter, page, locator, title, note, now)
    }

    fun updateBookmarkNote(id: Long, note: String) {
        val values = ContentValues().apply { put("note", note) }
        writableDatabase.update("bookmarks", values, "id=?", arrayOf(id.toString()))
    }

    fun deleteBookmark(id: Long) {
        writableDatabase.delete("bookmarks", "id=?", arrayOf(id.toString()))
    }

    /* ---------------------------------------------------------- highlights */

    fun highlights(bookId: String, locator: String): List<Highlight> {
        val list = ArrayList<Highlight>()
        readableDatabase.query(
            "highlights",
            null,
            "book_id=? AND locator=?",
            arrayOf(bookId, locator),
            null,
            null,
            "start_offset ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) list.add(readHighlight(cursor, bookId, locator))
        }
        return list
    }

    /** Every highlight of a book, across chapters, for the book data dialog. */
    fun allHighlights(bookId: String): List<Highlight> {
        val list = ArrayList<Highlight>()
        readableDatabase.query(
            "highlights",
            null,
            "book_id=?",
            arrayOf(bookId),
            null,
            null,
            "chapter ASC, start_offset ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) list.add(readHighlight(cursor, bookId, null))
        }
        return list
    }

    private fun readHighlight(
        cursor: android.database.Cursor,
        bookId: String,
        locator: String?
    ): Highlight = Highlight(
        id = cursor.getLong(cursor.getColumnIndexOrThrow("id")),
        bookId = bookId,
        chapter = cursor.getInt(cursor.getColumnIndexOrThrow("chapter")),
        locator = locator ?: cursor.getString(cursor.getColumnIndexOrThrow("locator")),
        start = cursor.getInt(cursor.getColumnIndexOrThrow("start_offset")),
        end = cursor.getInt(cursor.getColumnIndexOrThrow("end_offset")),
        text = cursor.getString(cursor.getColumnIndexOrThrow("text")),
        createdAt = cursor.getLong(cursor.getColumnIndexOrThrow("created_at")),
        page = cursor.getInt(cursor.getColumnIndexOrThrow("page")),
        title = cursor.getString(cursor.getColumnIndexOrThrow("title"))
    )

    fun highlight(id: Long): Highlight? =
        readableDatabase.query(
            "highlights", null, "id=?", arrayOf(id.toString()), null, null, null
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            readHighlight(cursor, cursor.getString(cursor.getColumnIndexOrThrow("book_id")), null)
        }

    fun addHighlight(
        bookId: String,
        chapter: Int,
        locator: String,
        start: Int,
        end: Int,
        text: String,
        page: Int = 0,
        title: String = ""
    ): Highlight {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("book_id", bookId)
            put("chapter", chapter)
            put("locator", locator)
            put("start_offset", start)
            put("end_offset", end)
            put("text", text)
            put("page", page)
            put("title", title)
            put("created_at", now)
        }
        val id = writableDatabase.insert("highlights", null, values)
        return Highlight(id, bookId, chapter, locator, start, end, text, now, page, title)
    }

    fun deleteHighlight(id: Long) {
        writableDatabase.delete("highlights", "id=?", arrayOf(id.toString()))
    }

    /* -------------------------------------------------------- hash links */

    /**
     * Points a file hash at the book that owns it now, moving any reading data
     * that was archived under that hash (a book that was removed and added
     * again, or imported before the book itself).
     */
    fun linkBook(hash: String, bookId: String, title: String) {
        val clean = hash.trim()
        if (clean.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val previous = ArrayList<String>()
            db.query(
                "book_links", arrayOf("book_id"), "hash=?",
                arrayOf(clean), null, null, null
            ).use { cursor ->
                if (cursor.moveToFirst()) previous.add(cursor.getString(0))
            }
            moveDataLocked(db, archiveId(clean), bookId)
            previous.forEach { old -> if (old != bookId) moveDataLocked(db, old, bookId) }
            val values = ContentValues().apply {
                put("hash", clean)
                put("book_id", bookId)
                put("title", title)
                put("updated_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict("book_links", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Moves bookmarks, highlights and the furthest progress from one book to another. */
    fun mergeBookData(fromId: String, toId: String) {
        if (fromId == toId) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            moveDataLocked(db, fromId, toId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun moveDataLocked(db: SQLiteDatabase, fromId: String, toId: String) {
        if (fromId == toId) return
        val key = arrayOf(fromId)
        db.update("bookmarks", ContentValues().apply { put("book_id", toId) }, "book_id=?", key)
        db.update("highlights", ContentValues().apply { put("book_id", toId) }, "book_id=?", key)
        val fromProgress = progressFrom(db, fromId) ?: return
        val toProgress = progressFrom(db, toId)
        if (toProgress == null || fromProgress.percent > toProgress.percent) {
            saveProgressInto(
                db, toId, fromProgress.chapter, fromProgress.page,
                fromProgress.pageCount, fromProgress.percent
            )
        }
        db.delete("progress", "book_id=?", key)
    }

    /** Removes every reading record of a book that has no file hash to adopt it later. */
    fun deleteForBook(bookId: String) {
        val db = writableDatabase
        val key = arrayOf(bookId)
        db.delete("progress", "book_id=?", key)
        db.delete("bookmarks", "book_id=?", key)
        db.delete("highlights", "book_id=?", key)
    }
}
