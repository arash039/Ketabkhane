# Ketabkhane (کتاب‌خوان) — Project Structure

An offline, Persian-first Android reader for **PDF** and **EPUB** files. Books can be
read **in place** (no copy into app storage), organized on in-app shelves, and carry
reading progress, bookmarks and highlights. The UI is Persian by default with an
English translation, full RTL layout, Vazirmatn typography and Persian numerals.

| | |
|---|---|
| Application ID | `com.ketab.reader` |
| Version | `1.0` (`versionCode 1`) |
| Min / target / compile SDK | 26 / 35 / 35 |
| Language | Kotlin 2.0.21, JDK 17 |
| Build | Gradle 8.9, Android Gradle Plugin 8.7.3 |
| UI | Views + ViewBinding, Material 3 components, no Compose |
| Backend | None — everything is on device |

---

## 1. Build and run

```bash
# one-time: point Gradle at the local SDK (file is git-ignored)
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease        # app/build/outputs/apk/release/app-release-unsigned.apk
./gradlew :app:installDebug
```

`local.properties` and all `build/` output are git-ignored. There is no test source
set and no CI configuration; verification so far has been manual on an emulator and
a tablet.

### Dependencies (`app/build.gradle.kts`)

`core-ktx`, `appcompat`, `activity-ktx`, `constraintlayout`, `recyclerview`,
`documentfile` (SAF helpers), `material`. Everything else is platform API:
`PdfRenderer`, `WebView`, `SQLiteOpenHelper`, `org.json`, `ZipFile`.

---

## 2. Top-level layout

```
Ketabkhane/
├── build.gradle.kts            root build file: plugin versions only
├── settings.gradle.kts         repositories + `include(":app")`
├── gradle.properties           AndroidX, non-transitive R, Kotlin style
├── gradle/wrapper/             Gradle 8.9 wrapper (jar + properties)
├── gradlew, gradlew.bat
├── PROJECT_STRUCTURE.md        this file
└── app/
    ├── build.gradle.kts        Android config + dependencies
    ├── proguard-rules.pro      keeps the EPUB JS bridge
    └── src/main/
        ├── AndroidManifest.xml five activities, no permissions declared
        ├── assets/fonts/       Vazirmatn Regular/Medium/Bold (TTF)
        ├── java/com/ketab/reader/
        │   ├── MainActivity.kt          library screen
        │   ├── SettingsActivity.kt      settings screen
        │   ├── data/                    model + persistence
        │   ├── format/                  PDF/EPUB parsing and rendering
        │   ├── reader/                  the two reading screens
        │   ├── ui/                      adapters, cover cache, style sheet
        │   └── util/                    locale, digits, fonts, immersive
        └── res/                layouts, drawables, values(+values-en)
```

No internet permission, no analytics, no network code.

---

## 3. Package map

### 3.1 `com.ketab.reader` — screens

| File | Responsibility |
|---|---|
| `MainActivity.kt` | The library: header with book count, filter chips (`all` / `recent` / shelves), grid of covers, add-books button, folder manager, night palette, long-press action sheet (rename file, move to shelf, book data, delete, delete + device), incremental watched-folder scan on resume, FBReader import wizard. |
| `SettingsActivity.kt` | UI language, watched folder pick + «بررسی اکنون», shelf display switches (titles / folders), export and import of reading data as JSON. |

Both re-apply the chosen language by overriding `attachBaseContext` with
`AppLocale.wrap(base)`.

### 3.2 `com.ketab.reader.data` — model and persistence

| File | Responsibility |
|---|---|
| `Book.kt` | Immutable `Book` model plus `Format { PDF, EPUB }`, JSON (de)serialization used by `index.json`. |
| `LibraryStore.kt` | The single owner of the library: import, dedupe, covers, shelves, positions, bookmarks, highlights, backup/restore, rename and delete. See §5. |
| `ReadingDatabase.kt` | `SQLiteOpenHelper` (`reading.db`, v2) with `progress`, `bookmarks`, `highlights` and `book_links` tables and their DAO methods. |
| `SettingsStore.kt` | Per-book appearance (theme, night, font, size, line height, RTL) and the PDF crop rectangle in `reader_settings` prefs. |
| `ReaderStyle.kt` | `ReaderFont`, `ReadingTheme` / `ReadingThemes` palette and resolved `ReaderStyle` (night mode overrides colours). |
| `FolderWatcher.kt` | Persisted SAF tree URI for the watched folder and an incremental scan that remembers handled files in `watch_seen`. |
| `LibraryDisplay.kt` | The two shelf-card switches: `show_titles` (default on), `show_folders` (default off). |
| `FbreaderImport.kt` | One-shot migration of FBReader's `books.db` (books, page positions, bookmarks, shelves) into this library. |

### 3.3 `com.ketab.reader.format` — file formats

| File | Responsibility |
|---|---|
| `EpubParser.kt` | Reads `META-INF/container.xml` → OPF: title, author, language, spine order, chapter titles (nav/TOC), cover image. |
| `EpubExtractor.kt` | Unpacks an EPUB once into `filesDir/epub/<bookId>` (with zip-slip guard), rewriting HTML to inject the reading stylesheet and UTF-8 meta. Marker file `.extracted-v4` versions the extraction. |
| `PdfEngine.kt` | Wraps `PdfRenderer`: opens a file or an SAF `ParcelFileDescriptor`, renders a page to a bitmap with optional crop rectangle and target width. |
| `CoverFactory.kt` | Generates the gradient placeholder cover (first letter of the title) when a book has no cover. |
| `FootnoteText.kt` | Extracts the text of a footnote target element from a chapter so it can be shown in a popup instead of navigating. |
| `TextEncoding.kt` | Detects BOM / `<meta charset>` so non-UTF-8 chapter files still decode. |

### 3.4 `com.ketab.reader.reader` — reading screens

| File | Responsibility |
|---|---|
| `PdfReaderActivity.kt` | PDF reader: background IO executor for rendering, page turn / seek, zoom, night inversion, style sheet, crop entry point, ribbon, bookmark + highlight dialogs, save position on pause. |
| `EpubReaderActivity.kt` | EPUB reader: `WebView` per chapter with a JS `Bridge` for pagination (`scrollTo` page slices), tap zones, TOC, footnotes, text selection → highlight, night mode and typography injected as CSS, page counts cached in `page_counts` prefs. |
| `PdfPageView.kt` | Custom `View`: draws the page bitmap, pinch zoom + pan, tap zones (`LEFT` / `CENTER` / `RIGHT`), colour-matrix filter for sepia/night. |
| `CropActivity.kt` / `CropView.kt` | Full-screen crop editor storing the selection as page fractions; every page is rendered through it. |
| `ReaderDialogs.kt` | Shared bookmark list/editor, bookmark notes, highlight list and highlight text dialogs. |
| `ReaderRibbon.kt` | The 16 dp black strip at the bottom of both readers: page `n از m`, battery percentage (sticky battery broadcast) and clock, refreshed every 30 s. |

### 3.5 `com.ketab.reader.ui` — reusable UI

| File | Responsibility |
|---|---|
| `BookAdapter.kt` | RecyclerView grid adapter for `item_book.xml`; applies night palette and the title/folder visibility flags. |
| `CoverLoader.kt` | LRU bitmap cache + 2-thread executor that decodes covers at the requested width and tags views to avoid stale images. |
| `ReaderStyleSheet.kt` | Bottom sheet shared by both readers: theme swatches, night toggle, font, size, line height, RTL, crop. |

### 3.6 `com.ketab.reader.util`

| File | Responsibility |
|---|---|
| `AppLocale.kt` | Persists `fa`/`en` in `app_settings`, wraps contexts with the chosen locale (strings, layout direction), flips `Fa.usePersian`. |
| `Fa.kt` | Persian digit conversion and percent formatting; falls back to Latin digits in English. |
| `Fonts.kt` | Cached `Typeface` instances from `assets/fonts`. |
| `Immersive.kt` | Edge-to-edge with hidden system bars that reappear on an edge swipe. |

---

## 4. Data model

```kotlin
Book(
  id, title, author, fileName, format, coverFile, language,
  addedAt, lastOpenedAt, chapterIndex, pageIndex, pageCount, progress,
  sourceUri,    // stable identity of the original document (SAF tree + path)
  folder,       // in-app shelf name, independent from the file system
  epubPage,     // page within the current EPUB chapter
  hash,         // SHA-256 of the imported file, links copies to reading data
  documentUri   // set only for in-place books; null means a private copy
)
```

Two ways a book exists:

* **Copy** — the file lives in `files/library/books/`, `documentUri == null`.
* **In place** — `documentUri` points at the user's own file through a persisted SAF
  grant; nothing is copied. `LibraryStore.isInPlace(book)` answers which one it is.

`progress` is a `0..1` fraction; `pageCount` is PDF pages or counted EPUB pages.

---

## 5. Persistence map

Everything lives under the app's private storage plus SharedPreferences.

```
filesDir/
├── library/
│   ├── index.json          list of Book objects (written to a temp file, then renamed)
│   ├── folders.json        shelf names, in creation order
│   ├── books/              private copies of imported files
│   └── covers/             extracted/generated cover JPEGs
├── epub/<bookId>/          extracted EPUB (marker: .extracted-v4)
└── databases/reading.db    progress, bookmarks, highlights, hash links
```

| SharedPreferences | Keys |
|---|---|
| `app_settings` | `language`, `watch_tree`, `watch_seen` (document id → `size:modified`, capped at 3000), `show_titles`, `show_folders`, `recent_count`, `library_filter`, `library_night` |
| `reader_settings` | per book, prefixed with the book id: `.theme`, `.night`, `.font`, `.size`, `.lineHeight`, `.rtl`, `.crop` |
| `page_counts` | EPUB page counts per chapter, so the ribbon can show totals without re-laying out |

SQLite (`reading.db`, schema version 2, migrated in `onUpgrade`):

| Table | Contents |
|---|---|
| `progress` | `book_id` (PK), chapter, page, page_count, percent, updated_at |
| `bookmarks` | id, book_id, chapter, page, locator (EPUB chapter path), title, note, created_at |
| `highlights` | id, book_id, chapter, locator, start/end character offsets, text, page, title, created_at |
| `book_links` | `hash` → `book_id`, so re-added copies inherit their old reading data |

`index.json` is the source of truth for the shelf; `read()` drops entries whose file
disappeared (unless in place) and merges `progress` from the database.

---

## 6. Key flows

### 6.1 Importing a book

`MainActivity.importBooks(uris)` → `LibraryStore.importBook(uri, sourceKey)`:

1. Resolve the display name and detect PDF vs EPUB (extension + magic bytes).
2. Dedupe by `documentUri`, then by `sourceUri`, then by SHA-256 (`book_links`) and
   finally by file name — an existing copy is *related* to its reading data instead
   of duplicated (`ImportOutcome.duplicate`).
3. Parse metadata (EPUB OPF, or the PDF's first page name), extract or generate a
   cover, insert the `Book`, copy `progress`/`bookmarks`/`highlights` from the
   linked hash when this is the same content.
4. Reject unreadable files with `UnsupportedBookException` / `InvalidBookException`.

Files chosen through `ACTION_OPEN_DOCUMENT` may also be opened in place when the
intent arrives with a persistable grant; the library keeps `documentUri` and reads
straight from it (`LibraryStore.pdfEngine` / `epubFile`).

### 6.2 Watched folder (incremental)

`FolderWatcher.setTree()` takes a read **and** write persistable grant (read-only is
the fallback). On every library resume `maybeScanFolder()` → `scan()`:

* walks the tree one level of directories deep for `.pdf` / `.epub`;
* each file is stamped `size:modified`; a stamp already in `watch_seen` is skipped, so
  relaunches never duplicate cards;
* new files are imported, and pruned stamps keep the map bounded (`MAX_SEEN`).

`SettingsActivity`'s «بررسی اکنون» calls `FolderWatcher.clearSeen()` first, which
forces a full re-sync.

### 6.3 Reading

* **PDF** — `PdfEngine` on a single-thread executor renders the current page (crop and
  width applied) into `PdfPageView`, which handles pinch zoom, pan and tap zones.
  Night mode uses a `ColorMatrix` inversion; themes tint the background.
* **EPUB** — the chapter is loaded in a `WebView` from the extracted folder with the
  reading stylesheet injected (font stack, size, line height, direction, colours).
  A JS `Bridge` reports pagination; `scrollTo` moves by one screen. Chapter list comes
  from the OPF spine/TOC, footnotes are resolved by `FootnoteText`, selection becomes
  a highlight through the bridge.

Both readers save the position in `onPause` (`LibraryStore.updatePdfPosition` /
`updateEpubPosition`) and show `ReaderRibbon` at the very bottom of the window,
outside the inset-padded content area.

### 6.4 Rename and delete

* `renameFile(book, newName)` renames through `DocumentsContract.renameDocument` for
  in-place books (returning the new document URI) or a plain file rename for copies.
  The title follows the file name only when it *was* the file name
  (`book.title == oldBase`), so metadata titles are never clobbered.
* `deleteFromDevice(book)` deletes the document through the provider (or the private
  file) and only then removes the book; failure keeps the card.
* `delete(book)` removes the card, the private copy, the cover and the extracted EPUB,
  and leaves the user's own file untouched.

### 6.5 Backup / restore

`exportReadingData()` writes a JSON document (books, progress, bookmarks, highlights);
`importReadingData()` merges it back, keyed by book hash and mark identity, creating
archived entries under `hash:<sha>` for data whose book is not present yet.

### 6.6 FBReader migration

`FbreaderImport` opens FBReader's `books.db` plus the folder tree the user grants,
maps each book by path, imports missing files, translates page positions (FBReader's
PDF positions are paragraph indexes equal to pages) and copies bookmarks and shelves.
A summary of added/existing/missing items is shown as a snackbar.

---

## 7. UI layer

### Screens

| Activity | Layout |
|---|---|
| `MainActivity` | `activity_library.xml` — header, filter chips, `RecyclerView` grid, add button |
| `SettingsActivity` | `activity_settings.xml` — language, watched folder, display switches, transfer |
| `PdfReaderActivity` | `activity_pdf_reader.xml` — `PdfPageView`, seek bar, toolbars, ribbon strip |
| `EpubReaderActivity` | `activity_epub_reader.xml` — `WebView`, toolbars, ribbon strip |
| `CropActivity` | `activity_crop.xml` — `CropView` + confirm/cancel |

Dialogs and sheets: `dialog_book_data`, `dialog_bookmarks`, `dialog_folders`,
`dialog_footnote`, `item_bookmark`, `item_book`, `sheet_reader_settings`.

### Design tokens

* `values/colors.xml` — ink navy `#2E4A62`, copper `#B1803C`, cream `#F7F3EA`, plus a
  dedicated `library_night_*` palette.
* `values/themes.xml` — `Theme.Ketab` (Material 3 light, Vazirmatn everywhere),
  `Theme.Ketab.Dialog`, `Theme.Ketab.Dialog.Night`, `Theme.Ketab.Reader`,
  `Theme.Ketab.Crop`, and the title/label text appearances.
* Fonts are Vazirmatn Regular/Medium/Bold in both `assets/fonts` (drawn on canvases,
  injected into EPUB CSS) and `res/font` (XML/themes).

### RTL and numerals

The manifest sets `supportsRtl="true"`; `AppLocale` also forces the layout direction.
All user-visible numbers go through `Fa.digits()` / `Fa.percent()` so Persian digits
(`۰۱۲۳`) appear in Persian and Latin digits in English. Never format a number with
`String.format` directly in a view.

---

## 8. Localization

`values/strings.xml` is Persian, `values-en/strings.xml` is English; both currently
hold 161 keys and must stay in sync. Adding a string means adding it to both files.
`values/` is the default and therefore Persian, matching the product's audience.

---

## 9. Extending the app

**Add a settings toggle** — store the flag in a small `object` like `LibraryDisplay`
(same `app_settings` prefs), read it where the UI is built, add a `MaterialSwitch` to
`activity_settings.xml` and its label to both string files.

**Add a screen** — new `Activity` + layout with ViewBinding, `attachBaseContext` with
`AppLocale.wrap`, `Immersive.enable` if it is full-bleed, register it in
`AndroidManifest.xml` (the readers and crop use
`configChanges="orientation|screenSize|…"`).

**Add a book format** — extend `Book.Format`, teach `LibraryStore.importBook` and
`looksValid` about it, add a reader activity, and branch in `MainActivity.openBook`.

**Change the database** — bump `ReadingDatabase.VERSION` and add an idempotent step in
`onUpgrade`; never edit `onCreate` alone, existing installs only run `onUpgrade`.

**Shelf card fields** — `BookAdapter` and `item_book.xml`; visibility comes from
`LibraryDisplay`, passed in via `setDisplay(...)` on every refresh.

**Reading appearance** — `ReaderStyle` / `ReadingThemes` feed both readers, the style
sheet and the EPUB CSS, so a new theme is one entry in `ReadingThemes.ALL`.

---

## 10. Known limitations

* No unit or instrumentation tests; verification is manual.
* The library index is a JSON file rewritten under a lock — fine for hundreds of
  books, would need a real database for a much larger shelf.
* EPUB extraction is cached per book id; replacing the EPUB file requires deleting
  `filesDir/epub/<id>` (the `.extracted-v4` marker controls invalidation).
* In-place rename/delete depends on the provider granting write access; the code
  falls back gracefully but some providers refuse.
* Release builds are unsigned and `isMinifyEnabled = false`.
* No DRM handling: protected PDFs are reported as unreadable.
