package com.ketab.reader.reader

import android.app.Activity
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import com.ketab.reader.R
import com.ketab.reader.data.Book
import com.ketab.reader.data.Bookmark
import com.ketab.reader.data.Highlight
import com.ketab.reader.data.LibraryStore
import com.ketab.reader.databinding.DialogBookDataBinding
import com.ketab.reader.databinding.DialogBookmarksBinding
import com.ketab.reader.databinding.ItemBookmarkBinding
import com.ketab.reader.util.Fa
import java.text.DateFormat
import java.util.Date

/** The page a new bookmark would save while the list dialog is open. */
data class BookmarkTarget(
    val chapter: Int,
    val page: Int,
    val locator: String,
    val title: String
)

/** Bookmark list/editor and highlight dialogs shared by both readers. */
object ReaderDialogs {

    fun showBookmarks(
        activity: AppCompatActivity,
        store: LibraryStore,
        book: Book,
        target: BookmarkTarget,
        onJump: (Bookmark) -> Unit
    ) {
        val binding = DialogBookmarksBinding.inflate(activity.layoutInflater)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.bookmarks)
            .setView(binding.root)
            .setPositiveButton(R.string.bookmark_add, null)
            .setNegativeButton(R.string.close, null)
            .create()

        fun render() {
            val items = store.bookmarks(book.id)
            binding.list.removeAllViews()
            binding.empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            for (bookmark in items) {
                val row = ItemBookmarkBinding.inflate(
                    activity.layoutInflater, binding.list, false
                )
                row.title.text = rowTitle(activity, bookmark)
                val note = bookmark.note.trim()
                row.note.text = if (note.isEmpty()) dateLabel(bookmark.createdAt) else note
                row.root.setOnClickListener {
                    dialog.dismiss()
                    onJump(bookmark)
                }
                row.menu.setOnClickListener { anchor ->
                    val popup = PopupMenu(activity, anchor)
                    popup.menu.add(0, MENU_EDIT, 0, R.string.bookmark_edit)
                    popup.menu.add(0, MENU_DELETE, 1, R.string.bookmark_delete)
                    popup.setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            MENU_EDIT -> {
                                askNote(activity, R.string.bookmark_edit, bookmark.note) { text ->
                                    store.updateBookmarkNote(bookmark.id, text)
                                    render()
                                }
                                true
                            }

                            MENU_DELETE -> {
                                confirm(
                                    activity,
                                    R.string.bookmark_delete_title,
                                    R.string.bookmark_delete_message
                                ) {
                                    store.deleteBookmark(bookmark.id)
                                    render()
                                }
                                true
                            }

                            else -> false
                        }
                    }
                    popup.show()
                }
                binding.list.addView(row.root)
            }
        }

        render()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            askNote(activity, R.string.bookmark_add_title, "") { note ->
                val existing = store.bookmarks(book.id).firstOrNull {
                    it.chapter == target.chapter && it.page == target.page
                }
                if (existing != null) {
                    Toast.makeText(activity, R.string.bookmark_exists, Toast.LENGTH_SHORT).show()
                } else {
                    store.addBookmark(
                        bookId = book.id,
                        chapter = target.chapter,
                        page = target.page,
                        locator = target.locator,
                        title = target.title,
                        note = note
                    )
                    Toast.makeText(activity, R.string.bookmark_saved, Toast.LENGTH_SHORT).show()
                }
                render()
            }
        }
    }

    /**
     * Every bookmark and highlight of a book, shown with its page number and
     * description. Tapping a row opens the book at that page.
     */
    fun showBookData(
        activity: AppCompatActivity,
        store: LibraryStore,
        book: Book,
        onOpen: (chapter: Int, page: Int) -> Unit
    ) {
        val binding = DialogBookDataBinding.inflate(activity.layoutInflater)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(book.title)
            .setView(binding.root)
            .setNegativeButton(R.string.close, null)
            .create()

        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        fun section(label: String) {
            val header = TextView(activity).apply {
                text = label
                setPadding(dp(12), dp(14), dp(12), dp(6))
                setTextColor(activity.getColor(R.color.copper))
                textSize = 13f
                setTypeface(ResourcesCompat.getFont(activity, R.font.vazirmatn_medium))
            }
            binding.list.addView(header)
        }

        fun row(title: String, note: String, chapter: Int, page: Int) {
            val item = ItemBookmarkBinding.inflate(
                activity.layoutInflater, binding.list, false
            )
            item.title.text = title
            item.note.text = note
            item.menu.visibility = View.GONE
            item.root.setOnClickListener {
                dialog.dismiss()
                onOpen(chapter, page)
            }
            binding.list.addView(item.root)
        }

        val marks = store.bookmarks(book.id)
        val highlights = store.highlights(book.id)
        binding.empty.visibility =
            if (marks.isEmpty() && highlights.isEmpty()) View.VISIBLE else View.GONE

        if (marks.isNotEmpty()) {
            section(activity.getString(R.string.bookmarks))
            for (mark in marks) {
                val page = activity.getString(R.string.bookmark_page, Fa.digits(mark.page + 1))
                val title = if (mark.title.isBlank()) page else "$page • ${mark.title}"
                val note = mark.note.ifBlank { dateLabel(mark.createdAt) }
                row(title, note, mark.chapter, mark.page)
            }
        }

        if (highlights.isNotEmpty()) {
            section(activity.getString(R.string.highlights))
            for (highlight in highlights) {
                val page = activity.getString(
                    R.string.bookmark_page, Fa.digits(highlight.page + 1)
                )
                val chapter = highlight.title.ifBlank {
                    activity.getString(
                        R.string.chapter_label, Fa.digits(highlight.chapter + 1)
                    )
                }
                val quote = highlight.text.trim().let {
                    if (it.length > 220) it.take(220) + "…" else it
                }
                row("$page • $chapter", quote, highlight.chapter, highlight.page)
            }
        }

        dialog.show()
    }

    /** Shows the highlighted passage and offers to remove it. */
    fun showHighlight(
        activity: AppCompatActivity,
        highlight: Highlight,
        onDelete: () -> Unit
    ) {
        val text = highlight.text.trim()
        val quote = if (text.length > 700) text.take(700) + "…" else text
        AlertDialog.Builder(activity)
            .setTitle(R.string.highlight_title)
            .setMessage(quote)
            .setPositiveButton(R.string.highlight_delete) { _, _ ->
                confirm(
                    activity,
                    R.string.highlight_title,
                    R.string.highlight_delete_message,
                    onDelete
                )
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private const val MENU_EDIT = 1
    private const val MENU_DELETE = 2

    private fun rowTitle(activity: Activity, bookmark: Bookmark): String {
        val page = activity.getString(R.string.bookmark_page, Fa.digits(bookmark.page + 1))
        val title = bookmark.title.trim()
        return if (title.isEmpty()) page else "$page • $title"
    }

    private fun dateLabel(millis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(millis))

    private fun askNote(
        activity: AppCompatActivity,
        titleRes: Int,
        initial: String,
        onSave: (String) -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val input = EditText(activity).apply {
            hint = activity.getString(R.string.bookmark_note_hint)
            setText(initial)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            maxLines = 4
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(4), dp(22), 0)
        }
        container.addView(
            input,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        AlertDialog.Builder(activity)
            .setTitle(titleRes)
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                onSave(input.text.toString().trim())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirm(
        activity: AppCompatActivity,
        titleRes: Int,
        messageRes: Int,
        onConfirm: () -> Unit
    ) {
        AlertDialog.Builder(activity)
            .setTitle(titleRes)
            .setMessage(messageRes)
            .setPositiveButton(R.string.delete) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
