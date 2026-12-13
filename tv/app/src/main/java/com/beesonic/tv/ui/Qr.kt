package com.beesonic.tv.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** The modules of a QR code for [text], dark ones true, with a quiet border of [margin] modules. */
fun qrModules(text: String, margin: Int = 2): Array<BooleanArray> {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to margin))
    return Array(matrix.height) { y -> BooleanArray(matrix.width) { x -> matrix[x, y] } }
}

/** [text] as a QR code: black on white, as phone cameras read best, one pixel per module and scaled up sharp. */
@Composable
fun QrCode(text: String, modifier: Modifier) {
    val image = remember(text) {
        val modules = qrModules(text)
        val size = modules.size
        val pixels = IntArray(size * size) { if (modules[it / size][it % size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(image, "QR code for $text", modifier, filterQuality = FilterQuality.None)
}
