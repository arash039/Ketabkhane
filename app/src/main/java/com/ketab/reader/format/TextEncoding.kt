package com.ketab.reader.format

internal object TextEncoding {

    fun charset(bytes: ByteArray): java.nio.charset.Charset = try {
        java.nio.charset.Charset.forName(detect(bytes))
    } catch (_: Throwable) {
        Charsets.UTF_8
    }

    fun detect(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) return "UTF-8"

        val head = String(bytes, 0, minOf(bytes.size, 240), Charsets.ISO_8859_1)
        val match = Regex("encoding=[\"']([A-Za-z0-9._-]+)[\"']").find(head)
        return match?.groupValues?.getOrNull(1) ?: "UTF-8"
    }
}
