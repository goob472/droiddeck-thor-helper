package com.goob.ddhelper

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads and checksums, shared by the mod, NeoForge, Java and cover-art downloads. */
object Net {
    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        hex(md.digest())
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** Opens [url], following up to 5 redirects, https only. The caller disconnects. */
    fun open(url: String, connectMs: Int = 15000, readMs: Int = 60000): HttpURLConnection {
        var c = URL(url).openConnection() as HttpURLConnection
        var hops = 0
        while (true) {
            c.connectTimeout = connectMs; c.readTimeout = readMs; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "ThorFixer")
            if (c.responseCode !in 300..399 || hops++ >= 5) return c
            val next = c.getHeaderField("Location") ?: return c
            c.disconnect()
            require(next.startsWith("https://")) { "refused a non-https redirect" }
            c = URL(next).openConnection() as HttpURLConnection
        }
    }

    /** The whole body of a 200 response, or null. */
    fun get(url: String): ByteArray? {
        val c = open(url)
        return try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null } finally { c.disconnect() }
    }
}
