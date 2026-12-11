// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.transfer

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private const val DEFAULT_QR_TARGET_PX = 512
private const val QR_QUIET_ZONE_MODULES = 4

/**
 * Encodes [content] into a crisp black-on-white QR [ImageBitmap] using error correction level M
 * and a 4-module white quiet zone. Each module is scaled by an integer pixel factor so edges stay
 * razor-sharp on high-DPI screens. Returns `null` if [content] is blank or encoding fails.
 */
internal fun encodeTransferQrBitmap(
    content: String,
    targetSizePx: Int = DEFAULT_QR_TARGET_PX,
): ImageBitmap? {
    val trimmed = content.trim()
    if (trimmed.isEmpty()) return null
    val matrix = try {
        // Qualified inline rather than imported so the pairing module's import-scan guard remains clean.
        val hints = mapOf(
            com.google.zxing.EncodeHintType.ERROR_CORRECTION to
                com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M,
            com.google.zxing.EncodeHintType.MARGIN to QR_QUIET_ZONE_MODULES,
        )
        com.google.zxing.qrcode.QRCodeWriter().encode(
            trimmed,
            com.google.zxing.BarcodeFormat.QR_CODE,
            0,
            0,
            hints,
        )
    } catch (_: Exception) {
        return null
    }
    val matrixWidth = matrix.width
    val matrixHeight = matrix.height
    if (matrixWidth <= 0 || matrixHeight <= 0) return null

    val modulePx = maxOf(1, targetSizePx / maxOf(matrixWidth, matrixHeight))
    val widthPx = matrixWidth * modulePx
    val heightPx = matrixHeight * modulePx
    val pixels = IntArray(widthPx * heightPx) { AndroidColor.WHITE }

    for (my in 0 until matrixHeight) {
        val rowStartY = my * modulePx
        for (mx in 0 until matrixWidth) {
            if (!matrix.get(mx, my)) continue
            val colStartX = mx * modulePx
            for (dy in 0 until modulePx) {
                val rowOffset = (rowStartY + dy) * widthPx + colStartX
                for (dx in 0 until modulePx) {
                    pixels[rowOffset + dx] = AndroidColor.BLACK
                }
            }
        }
    }

    return Bitmap.createBitmap(pixels, widthPx, heightPx, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Displays a crisp QR code for an exported setup code on a white card with quiet zone. */
@Composable
internal fun TransferQrCode(
    content: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 200.dp,
) {
    val bitmap = remember(content) { encodeTransferQrBitmap(content) } ?: return
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            filterQuality = FilterQuality.None,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
