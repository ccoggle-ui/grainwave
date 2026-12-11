package app.grainwave.livetv.tv.sources

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Thrown when a QR payload cannot be encoded (blank payload or ZXing failure). */
class QrEncodeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Quiet zone width, in modules, on every side of the code in [qrMatrix]. */
const val QR_QUIET_ZONE_MODULES: Int = 4

/**
 * Encodes [payloadJson] (todo 20's `Waiting` QR payload JSON) as a square
 * module matrix, `true` = dark module, rows top-to-bottom.
 *
 * Pure JVM (ZXing only) so it is unit-testable without Android. Error
 * correction level M, matching the read-only pattern in
 * `androidTvApp/.../auth/QrCodePanel.kt`. Requesting a 0x0 output makes
 * ZXing return the minimal matrix: one cell per module, with the
 * [QR_QUIET_ZONE_MODULES]-module quiet zone included on every side.
 *
 * @throws QrEncodeException on a blank payload or a ZXing [WriterException].
 */
fun qrMatrix(payloadJson: String): Array<BooleanArray> {
    if (payloadJson.isBlank()) {
        throw QrEncodeException("QR payload must not be blank")
    }
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to QR_QUIET_ZONE_MODULES,
    )
    val bitMatrix = try {
        QRCodeWriter().encode(payloadJson, BarcodeFormat.QR_CODE, 0, 0, hints)
    } catch (e: WriterException) {
        throw QrEncodeException("Failed to encode QR payload", e)
    }
    return Array(bitMatrix.height) { y ->
        BooleanArray(bitMatrix.width) { x -> bitMatrix.get(x, y) }
    }
}

/**
 * Renders [payloadJson] as a black-on-white [Bitmap] of [sizePx]x[sizePx],
 * built from [qrMatrix] and scaled (nearest-module) to fill the bitmap.
 *
 * @throws QrEncodeException on a blank payload, a non-positive [sizePx],
 * or a ZXing [WriterException] (via [qrMatrix]).
 */
fun qrBitmap(payloadJson: String, sizePx: Int): Bitmap {
    if (sizePx <= 0) {
        throw QrEncodeException("QR bitmap size must be positive, was $sizePx")
    }
    val matrix = qrMatrix(payloadJson)
    val moduleCount = matrix.size
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) {
        val moduleY = y * moduleCount / sizePx
        val rowOffset = y * sizePx
        for (x in 0 until sizePx) {
            val moduleX = x * moduleCount / sizePx
            pixels[rowOffset + x] = if (matrix[moduleY][moduleX]) Color.BLACK else Color.WHITE
        }
    }
    return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
}
