// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.audiofx

import androidx.media3.common.C

/** Largest float sample accepted, +18 dBFS; anything above comes from a broken stream. */
private const val MAX_FLOAT_SAMPLE = 8f

private const val SCALE_16 = 32_768f
private const val SCALE_24 = 8_388_608f
private const val SCALE_32 = 2_147_483_648f

/** Bytes per sample of the PCM encodings the effects handle, or 0 for any other encoding. */
internal fun bytesPerSample(encoding: Int): Int =
    when (encoding) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

/**
 * Reads [count] samples from [bytes] into [samples], full scale being 1.
 *
 * Works on plain arrays because array access is far cheaper than `ByteBuffer.getShort` on the old
 * 32-bit TVs. Native byte order is little-endian on every Android ABI. Broken float samples (NaN,
 * infinity) are tamed here so that they cannot stay in a filter for the rest of the stream.
 */
internal fun decodePcm(encoding: Int, bytes: ByteArray, samples: FloatArray, count: Int) {
    var b = 0
    when (encoding) {
        C.ENCODING_PCM_16BIT ->
            for (i in 0 until count) {
                val value = (bytes[b].toInt() and 0xFF) or (bytes[b + 1].toInt() shl 8)
                samples[i] = value * (1f / SCALE_16)
                b += 2
            }
        C.ENCODING_PCM_24BIT ->
            for (i in 0 until count) {
                val value = (bytes[b].toInt() and 0xFF) or
                    ((bytes[b + 1].toInt() and 0xFF) shl 8) or
                    (bytes[b + 2].toInt() shl 16)
                samples[i] = value * (1f / SCALE_24)
                b += 3
            }
        C.ENCODING_PCM_32BIT ->
            for (i in 0 until count) {
                samples[i] = readInt(bytes, b) * (1f / SCALE_32)
                b += 4
            }
        C.ENCODING_PCM_FLOAT ->
            for (i in 0 until count) {
                val value = Float.fromBits(readInt(bytes, b))
                samples[i] = if (value.isNaN()) 0f else value.coerceIn(-MAX_FLOAT_SAMPLE, MAX_FLOAT_SAMPLE)
                b += 4
            }
    }
}

/** Writes [count] samples back to [bytes]; integer encodings round to nearest and saturate. */
internal fun encodePcm(encoding: Int, samples: FloatArray, bytes: ByteArray, count: Int) {
    var b = 0
    when (encoding) {
        C.ENCODING_PCM_16BIT ->
            for (i in 0 until count) {
                val value = roundToInt(samples[i] * SCALE_16).coerceIn(-0x8000, 0x7FFF)
                bytes[b] = value.toByte()
                bytes[b + 1] = (value shr 8).toByte()
                b += 2
            }
        C.ENCODING_PCM_24BIT ->
            for (i in 0 until count) {
                val value = roundToInt(samples[i] * SCALE_24).coerceIn(-0x80_0000, 0x7F_FFFF)
                bytes[b] = value.toByte()
                bytes[b + 1] = (value shr 8).toByte()
                bytes[b + 2] = (value shr 16).toByte()
                b += 3
            }
        C.ENCODING_PCM_32BIT ->
            for (i in 0 until count) {
                writeInt(bytes, b, (samples[i] * SCALE_32).toInt()) // Float.toInt saturates.
                b += 4
            }
        C.ENCODING_PCM_FLOAT ->
            for (i in 0 until count) {
                writeInt(bytes, b, samples[i].toRawBits())
                b += 4
            }
    }
}

private fun roundToInt(value: Float): Int = (if (value >= 0f) value + 0.5f else value - 0.5f).toInt()

private fun readInt(bytes: ByteArray, at: Int): Int =
    (bytes[at].toInt() and 0xFF) or
        ((bytes[at + 1].toInt() and 0xFF) shl 8) or
        ((bytes[at + 2].toInt() and 0xFF) shl 16) or
        (bytes[at + 3].toInt() shl 24)

private fun writeInt(bytes: ByteArray, at: Int, value: Int) {
    bytes[at] = value.toByte()
    bytes[at + 1] = (value shr 8).toByte()
    bytes[at + 2] = (value shr 16).toByte()
    bytes[at + 3] = (value shr 24).toByte()
}
