package com.goob.ddhelper

/** Same-length edits inside binary files. */
object Patch {
    fun matches(bytes: ByteArray, at: Int, what: ByteArray) =
        at >= 0 && at + what.size <= bytes.size && what.indices.all { bytes[at + it] == what[it] }

    /** Every place [what] starts, without overlaps. */
    fun find(bytes: ByteArray, what: ByteArray): List<Int> {
        require(what.isNotEmpty())
        val out = ArrayList<Int>()
        var i = 0
        while (i <= bytes.size - what.size) if (matches(bytes, i, what)) { out += i; i += what.size } else i++
        return out
    }

    /** A copy of [bytes] with [what] written at each offset. The size never changes. */
    fun put(bytes: ByteArray, at: List<Int>, what: ByteArray): ByteArray =
        bytes.copyOf().also { b -> at.forEach { what.copyInto(b, it) } }
}
