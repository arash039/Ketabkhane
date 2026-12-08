package com.ketab.reader.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile

/**
 * A folder chosen in settings whose PDF/EPUB files are imported automatically
 * whenever the library is opened.
 */
object FolderWatcher {

    private const val PREFS = "app_settings"
    private const val KEY = "watch_tree"
    private const val KEY_SEEN = "watch_seen"

    /** How many handled files are remembered; older entries are simply dropped. */
    private const val MAX_SEEN = 3000

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun treeUri(context: Context): Uri? =
        prefs(context).getString(KEY, null)
            ?.takeIf { it.isNotBlank() }
            ?.let(Uri::parse)

    fun setTree(context: Context, uri: Uri?) {
        if (uri == null) {
            prefs(context).edit().remove(KEY).apply()
            return
        }
        // Read for the scan and for opening, write so a file of this folder can be
        // renamed or deleted from the library later.
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Throwable) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Throwable) {
                // Some providers do not offer persistable grants; the scan still works now.
            }
        }
        prefs(context).edit().putString(KEY, uri.toString()).apply()
    }

    /**
     * Identity of a document that is stable between the file picker and a tree
     * scan of the same folder, so a book is never imported twice.
     */
    fun keyFor(context: Context, uri: Uri): String = try {
        if (uri.scheme == "content") {
            DocumentsContract.getDocumentId(uri)
        } else {
            uri.toString()
        }
    } catch (_: Throwable) {
        uri.toString()
    }

    fun folderName(context: Context): String? {
        val uri = treeUri(context) ?: return null
        return try {
            DocumentFile.fromTreeUri(context, uri)?.name
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Files a scan has already dealt with, as "document id = size:modified".
     * Remembering them is what makes a scan incremental: only new files are
     * imported, so no book is ever added to the shelf twice.
     */
    private fun readSeen(context: Context): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        val raw = prefs(context).getString(KEY_SEEN, null).orEmpty()
        for (line in raw.lineSequence()) {
            if (line.isEmpty()) continue
            val at = line.indexOf('=')
            if (at <= 0) continue
            map[line.substring(0, at)] = line.substring(at + 1)
        }
        return map
    }

    private fun writeSeen(context: Context, map: LinkedHashMap<String, String>) {
        val lines = map.entries
            .drop((map.size - MAX_SEEN).coerceAtLeast(0))
            .map { "${it.key}=${it.value}" }
        prefs(context).edit().putString(KEY_SEEN, lines.joinToString("\n")).apply()
    }

    /** Forgets what was imported before, so the next scan looks at every file. */
    fun clearSeen(context: Context) {
        prefs(context).edit().remove(KEY_SEEN).apply()
    }

    private fun stampOf(file: DocumentFile): String? = try {
        val size = file.length()
        val modified = file.lastModified()
        if (size <= 0L && modified <= 0L) null else "$size:$modified"
    } catch (_: Throwable) {
        null
    }

    /** Imports the PDF/EPUB files that are new since the last scan. */
    fun scan(context: Context, store: LibraryStore): Int {
        val uri = treeUri(context) ?: return 0
        val root = try {
            DocumentFile.fromTreeUri(context, uri)
        } catch (_: Throwable) {
            null
        } ?: return 0

        // Everything the shelf already holds, looked up once for the whole scan.
        val knownKeys = HashSet<String>()
        val knownDocuments = HashSet<String>()
        for (book in store.books()) {
            book.sourceUri?.let { knownKeys.add(it) }
            book.documentUri?.let { knownDocuments.add(it) }
        }
        val seen = readSeen(context)

        var imported = 0
        var visited = 0
        var changed = false
        val pending = ArrayDeque<DocumentFile>()
        pending.add(root)
        while (pending.isNotEmpty() && visited < 800) {
            val dir = pending.removeLast()
            val children = try {
                dir.listFiles()
            } catch (_: Throwable) {
                emptyArray()
            }
            for (child in children) {
                visited++
                if (child.isDirectory) {
                    pending.add(child)
                    continue
                }
                val name = child.name?.lowercase().orEmpty()
                if (!name.endsWith(".pdf") && !name.endsWith(".epub")) continue
                val document = child.uri.toString()
                val key = keyFor(context, child.uri)
                val stamp = stampOf(child)
                // Unchanged since it was imported: nothing to do.
                if (stamp != null && seen[key] == stamp) continue
                if (knownKeys.contains(key) || knownDocuments.contains(document)) {
                    if (stamp != null) {
                        seen[key] = stamp
                        changed = true
                    }
                    continue
                }
                try {
                    val outcome = store.importBook(child.uri, key)
                    if (!outcome.duplicate) imported++
                    knownKeys.add(key)
                    knownDocuments.add(document)
                    if (stamp != null) {
                        seen[key] = stamp
                        changed = true
                    }
                } catch (_: Throwable) {
                    // Skip unreadable or unsupported files and keep scanning.
                }
            }
        }
        if (changed) writeSeen(context, seen)
        return imported
    }
}
