package com.ketab.reader.data

import org.json.JSONObject

data class Book(
    val id: String,
    val title: String,
    val author: String,
    val fileName: String,
    val format: Format,
    val coverFile: String?,
    val language: String,
    val addedAt: Long,
    val lastOpenedAt: Long,
    val chapterIndex: Int,
    val pageIndex: Int,
    val pageCount: Int,
    val progress: Float,
    /** Stable identity of the original document, when it came from a file provider. */
    val sourceUri: String? = null,
    /** In-app shelf this book was filed under, independent of the file on disk. */
    val folder: String? = null,
    /** Page inside the current EPUB chapter, since EPUBs are shown paginated. */
    val epubPage: Int = 0,
    /** SHA-256 of the imported file, used to relate re-added copies to their reading data. */
    val hash: String? = null,
    /** Document the book is read from directly, when it is not kept in app storage. */
    val documentUri: String? = null
) {
    enum class Format { PDF, EPUB }

    val savedAt: Long get() = lastOpenedAt

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("author", author)
        put("fileName", fileName)
        put("format", format.name)
        put("coverFile", coverFile ?: "")
        put("language", language)
        put("addedAt", addedAt)
        put("lastOpenedAt", lastOpenedAt)
        put("chapterIndex", chapterIndex)
        put("pageIndex", pageIndex)
        put("pageCount", pageCount)
        put("progress", progress.toDouble())
        put("sourceUri", sourceUri ?: "")
        put("folder", folder ?: "")
        put("epubPage", epubPage)
        put("hash", hash ?: "")
        put("documentUri", documentUri ?: "")
    }

    companion object {
        fun fromJson(obj: JSONObject): Book {
            val cover = obj.optString("coverFile", "")
            val source = obj.optString("sourceUri", "")
            val folder = obj.optString("folder", "")
            val hash = obj.optString("hash", "")
            val document = obj.optString("documentUri", "")
            return Book(
                id = obj.getString("id"),
                title = obj.optString("title", ""),
                author = obj.optString("author", ""),
                fileName = obj.getString("fileName"),
                format = if (obj.optString("format", "EPUB") == "PDF") Format.PDF else Format.EPUB,
                coverFile = cover.ifBlank { null },
                language = obj.optString("language", ""),
                addedAt = obj.optLong("addedAt", 0L),
                lastOpenedAt = obj.optLong("lastOpenedAt", 0L),
                chapterIndex = obj.optInt("chapterIndex", 0),
                pageIndex = obj.optInt("pageIndex", 0),
                pageCount = obj.optInt("pageCount", 0),
                progress = obj.optDouble("progress", 0.0).toFloat(),
                sourceUri = source.ifBlank { null },
                folder = folder.ifBlank { null },
                epubPage = obj.optInt("epubPage", 0),
                hash = hash.ifBlank { null },
                documentUri = document.ifBlank { null }
            )
        }
    }
}
