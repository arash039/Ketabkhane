package com.ketab.reader.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.ketab.reader.R
import com.ketab.reader.data.Book
import com.ketab.reader.databinding.ItemBookBinding
import com.ketab.reader.util.Fa
import kotlin.math.roundToInt

class BookAdapter(
    private val covers: CoverLoader,
    private val listener: Listener
) : RecyclerView.Adapter<BookAdapter.BookViewHolder>() {

    interface Listener {
        fun onBookClicked(book: Book)
        fun onBookLongPressed(book: Book)
    }

    private val items = ArrayList<Book>()
    private var night = false
    private var showTitles = true
    private var showFolders = false

    fun submit(books: List<Book>) {
        items.clear()
        items.addAll(books)
        notifyDataSetChanged()
    }

    /** Night palette for the shelf cards. */
    fun setNight(value: Boolean) {
        if (night == value) return
        night = value
        notifyDataSetChanged()
    }

    /** Which captions the cards carry, as chosen in settings. */
    fun setDisplay(titles: Boolean, folders: Boolean) {
        if (showTitles == titles && showFolders == folders) return
        showTitles = titles
        showFolders = folders
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookViewHolder {
        val binding = ItemBookBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return BookViewHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: BookViewHolder, position: Int) {
        val book = items[position]
        val context = holder.itemView.context

        holder.binding.title.text = book.title.ifBlank {
            context.getString(R.string.book_untitled)
        }
        holder.binding.title.visibility = if (showTitles) View.VISIBLE else View.GONE
        holder.binding.folder.text = book.folder.orEmpty()
        holder.binding.folder.visibility =
            if (showFolders && !book.folder.isNullOrBlank()) View.VISIBLE else View.GONE
        holder.binding.progress.text = progressLabel(context, book)
        holder.binding.readProgress.visibility =
            if (book.progress > 0.005f) View.VISIBLE else View.GONE
        holder.binding.readProgress.progress = (book.progress.coerceIn(0f, 1f) * 100f).toInt()

        holder.binding.card.setCardBackgroundColor(
            context.getColor(if (night) R.color.library_night_surface else R.color.cream_surface)
        )
        holder.binding.title.setTextColor(
            context.getColor(if (night) R.color.library_night_text else R.color.ink_text)
        )
        holder.binding.progress.setTextColor(
            context.getColor(if (night) R.color.library_night_accent else R.color.copper)
        )
        holder.binding.folder.setTextColor(
            context.getColor(if (night) R.color.library_night_soft else R.color.ink_soft)
        )

        holder.itemView.contentDescription = book.title
        covers.load(book, holder.binding.cover)

        holder.binding.card.setOnClickListener { listener.onBookClicked(book) }
        holder.binding.card.setOnLongClickListener {
            listener.onBookLongPressed(book)
            true
        }
        holder.binding.cover.setOnClickListener { listener.onBookClicked(book) }
        holder.binding.cover.setOnLongClickListener {
            listener.onBookLongPressed(book)
            true
        }
    }

    /** The shelf shows how much of the book is read, as a percentage for both formats. */
    private fun progressLabel(context: Context, book: Book): String {
        val percent = (book.progress.coerceIn(0f, 1f) * 100f).roundToInt()
        return context.getString(R.string.percent_value, Fa.digits(percent))
    }

    class BookViewHolder(val binding: ItemBookBinding) : RecyclerView.ViewHolder(binding.root)
}
