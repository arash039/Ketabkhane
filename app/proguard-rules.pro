# Keep the JavaScript bridge used by the EPUB reader.
-keepclassmembers class com.ketab.reader.reader.EpubReaderActivity$Bridge {
    public *;
}
