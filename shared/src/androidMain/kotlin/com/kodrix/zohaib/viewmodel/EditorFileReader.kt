package com.kodrix.zohaib.viewmodel

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The biggest file the editor opens. The whole text is kept in memory, more than once
 * while it is edited, so a much bigger file runs the app out of memory.
 */
internal const val MAX_EDITOR_FILE_BYTES = 2 * 1024 * 1024

/**
 * Reads [file] as text, or returns null if it holds more than [maxBytes].
 * Counts while reading as well, because some files (such as those in /proc) report size 0.
 */
internal fun readTextUpTo(file: File, maxBytes: Int): String? {
    if (file.length() > maxBytes) return null
    file.inputStream().use { input ->
        val out = ByteArrayOutputStream(file.length().toInt())
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}
