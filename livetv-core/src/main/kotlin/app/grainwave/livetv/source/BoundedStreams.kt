// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.InputStream
import java.io.PushbackInputStream

/**
 * Byte-counting wrapper: [bytesRead] totals every byte pulled through this
 * stream (single-byte reads, bulk reads and skips alike) so a caller can
 * enforce a size bound after the fact without buffering the input.
 */
class CountingInputStream(
    private val delegate: InputStream,
) : InputStream() {
    var bytesRead: Long = 0
        private set

    override fun read(): Int {
        val result = delegate.read()
        if (result >= 0) bytesRead++
        return result
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val result = delegate.read(buffer, offset, length)
        if (result > 0) bytesRead += result
        return result
    }

    override fun skip(count: Long): Long {
        val result = delegate.skip(count)
        if (result > 0) bytesRead += result
        return result
    }

    override fun available(): Int = delegate.available()

    override fun close() = delegate.close()
}

/** An EPG stream plus whether its first bytes are the gzip magic (`1f 8b`). */
class SniffedInputStream(
    val stream: InputStream,
    val gunzipped: Boolean,
)

/**
 * Peeks at the first two bytes (via [PushbackInputStream], nothing consumed)
 * and reports whether the stream is gzipped, for callers such as
 * [XmltvParser] that take a separate `gunzip` flag. Empty and 1-byte streams
 * report `gunzipped = false`.
 */
fun InputStream.sniffGzip(): SniffedInputStream {
    val pushback = PushbackInputStream(this, 2)
    val first = pushback.read()
    val second = if (first >= 0) pushback.read() else -1
    val peeked = mutableListOf<Byte>()
    if (first >= 0) peeked.add(first.toByte())
    if (second >= 0) peeked.add(second.toByte())
    if (peeked.isNotEmpty()) pushback.unread(peeked.toByteArray())
    val gunzipped = peeked.size == 2 && peeked[0] == 0x1f.toByte() && peeked[1] == 0x8b.toByte()
    return SniffedInputStream(pushback, gunzipped)
}
