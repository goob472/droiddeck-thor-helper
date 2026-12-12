package com.goob.ddhelper

import java.util.Base64

/**
 * Files for AYN's Run Script, which sends one line at a time to its root service: no quotes, at most
 * about 120 characters. Each file goes over as base64 pieces echoed into a folder, then is put together.
 */
object RunScript {
    /** [gzip]: compressed before sending, for big files (Android's gzip unpacks it). */
    class Part(val path: String, val text: String, val gzip: Boolean = false)

    private const val PIECE = 76

    /** Pieces of the first part are p000…, the second q000…, and so on; then [commands] run in order. */
    fun bundle(parts: List<Part>, vararg commands: String): List<String> {
        val dir = "${RamFix.TMP}/tfx/" + Net.sha256(parts.joinToString("\u0000") { it.path + "\u0000" + it.text }.toByteArray()).take(8)
        val out = arrayListOf("mkdir -p $dir")
        parts.forEachIndexed { f, part ->
            val bytes = if (part.gzip) gzip(part.text) else part.text.toByteArray()
            Base64.getEncoder().encodeToString(bytes).chunked(PIECE).forEachIndexed { i, p ->
                out += "echo $p > $dir/${'p' + f}%03d".format(i)
            }
        }
        parts.forEachIndexed { f, part ->
            out += "cat $dir/${'p' + f}* | base64 -d" + (if (part.gzip) " | gzip -d" else "") + " > ${part.path}"
        }
        out += commands
        return out
    }

    fun gzip(text: String): ByteArray = java.io.ByteArrayOutputStream().also { b ->
        java.util.zip.GZIPOutputStream(b).use { it.write(text.toByteArray()) }
    }.toByteArray()
}
