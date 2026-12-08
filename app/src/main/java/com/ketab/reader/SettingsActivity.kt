package com.ketab.reader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.snackbar.Snackbar
import com.ketab.reader.data.FolderWatcher
import com.ketab.reader.data.LibraryDisplay
import com.ketab.reader.data.LibraryStore
import com.ketab.reader.databinding.ActivitySettingsBinding
import com.ketab.reader.util.AppLocale
import com.ketab.reader.util.Fa
import com.ketab.reader.util.Immersive
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * App settings: UI language, the folder whose books are imported automatically,
 * and backup of the reading data (progress, bookmarks and highlights).
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var scanning = false
    private var transferring = false

    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            FolderWatcher.setTree(this, uri)
            updateFolderLabel()
            scanNow()
        }

    private val exportPicker =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) exportTo(uri)
        }

    private val importPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importFrom(uri)
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        Immersive.enable(this)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            view.setPadding(0, safe.top, 0, safe.bottom)
            insets
        }

        binding.back.setOnClickListener { finish() }

        val farsi = AppLocale.current(this) == AppLocale.FARSI
        binding.chipFarsi.isChecked = farsi
        binding.chipEnglish.isChecked = !farsi
        binding.languageGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val tag = if (id == R.id.chipEnglish) AppLocale.ENGLISH else AppLocale.FARSI
            if (tag != AppLocale.current(this)) {
                AppLocale.set(this, tag)
                restartApp()
            }
        }

        // Set before wiring the listeners, so opening the screen saves nothing.
        binding.showTitles.isChecked = LibraryDisplay.showTitles(this)
        binding.showFolders.isChecked = LibraryDisplay.showFolders(this)
        binding.showTitles.setOnCheckedChangeListener { _, checked ->
            LibraryDisplay.setShowTitles(this, checked)
        }
        binding.showFolders.setOnCheckedChangeListener { _, checked ->
            LibraryDisplay.setShowFolders(this, checked)
        }

        updateFolderLabel()

        binding.chooseFolder.setOnClickListener {
            try {
                folderPicker.launch(null)
            } catch (_: Throwable) {
                Snackbar.make(binding.root, R.string.folder_error, Snackbar.LENGTH_LONG).show()
            }
        }
        binding.scanFolder.setOnClickListener { scanNow() }
        binding.clearFolder.setOnClickListener {
            FolderWatcher.setTree(this, null)
            updateFolderLabel()
        }

        binding.exportData.setOnClickListener {
            if (transferring) return@setOnClickListener
            try {
                exportPicker.launch("ketab-reading-backup.json")
            } catch (_: Throwable) {
                Toast.makeText(this, R.string.data_export_failed, Toast.LENGTH_LONG).show()
            }
        }
        binding.importData.setOnClickListener {
            if (transferring) return@setOnClickListener
            try {
                importPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
            } catch (_: Throwable) {
                Toast.makeText(this, R.string.data_import_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    private fun updateFolderLabel() {
        val name = FolderWatcher.folderName(this)
        binding.folderName.text = name ?: getString(R.string.folder_none)
        binding.clearFolder.isEnabled = name != null
        binding.scanFolder.isEnabled = name != null
    }

    private fun scanNow() {
        if (scanning) return
        if (FolderWatcher.treeUri(this) == null) {
            Snackbar.make(binding.root, R.string.folder_none, Snackbar.LENGTH_SHORT).show()
            return
        }
        scanning = true
        binding.folderProgress.visibility = View.VISIBLE
        // The manual check is a full sync: it looks at every file again, not
        // only at the ones added since the last automatic scan.
        FolderWatcher.clearSeen(this)
        val store = LibraryStore(this)
        io.execute {
            val added = try {
                FolderWatcher.scan(this, store)
            } catch (_: Throwable) {
                -1
            }
            ui.post {
                if (isFinishing) return@post
                scanning = false
                binding.folderProgress.visibility = View.GONE
                val message = when {
                    added < 0 -> getString(R.string.folder_error)
                    added > 0 -> getString(R.string.folder_imported, Fa.digits(added))
                    else -> getString(R.string.folder_nothing_new)
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setTransferring(value: Boolean) {
        transferring = value
        binding.dataProgress.visibility = if (value) View.VISIBLE else View.GONE
        binding.exportData.isEnabled = !value
        binding.importData.isEnabled = !value
    }

    private fun exportTo(uri: Uri) {
        setTransferring(true)
        val store = LibraryStore(this)
        io.execute {
            val ok = try {
                val json = store.exportReadingData().toString(2)
                contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) } != null
            } catch (_: Throwable) {
                false
            }
            ui.post {
                if (isFinishing) return@post
                setTransferring(false)
                Toast.makeText(
                    this,
                    if (ok) R.string.data_exported else R.string.data_export_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun importFrom(uri: Uri) {
        setTransferring(true)
        val store = LibraryStore(this)
        io.execute {
            var summary: com.ketab.reader.data.ImportSummary? = null
            try {
                val text = contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                summary = store.importReadingData(JSONObject(text))
            } catch (_: Throwable) {
                summary = null
            }
            ui.post {
                if (isFinishing) return@post
                setTransferring(false)
                val result = summary
                val message = when {
                    result == null -> getString(R.string.data_import_failed)
                    result.books <= 0 -> getString(R.string.data_import_no_match)
                    else -> getString(
                        R.string.data_imported,
                        Fa.digits(result.books),
                        Fa.digits(result.bookmarks),
                        Fa.digits(result.highlights)
                    )
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restartApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        startActivity(intent)
        finishAffinity()
        overridePendingTransition(0, 0)
    }
}
