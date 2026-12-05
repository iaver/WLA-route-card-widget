package app.routecardwidget.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecoderTest {
    private val token =
        "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiI1YjZkM2I0YzJhMWU0ZjY3ODlhYmNkZWYwMTIzNDU2NyIsImlhdCI6MTc2NDk1MDAwMCwiZXhwIjoyMDgwMzEwMDAwfQ.Zk3v0xQ0b2tlbi1zaWduYXR1cmUtZm9yLXRlc3RzLW9ubHk"

    /** Renders [text] the way Home Assistant does (error correction Q), optionally with a
     *  blank "logo" square in the middle, padded into a larger grey camera-like frame. */
    private fun frame(text: String, logo: Boolean = false, size: Int = 600): Triple<ByteArray, Int, Int> {
        val matrix = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, 400, 400,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.Q, EncodeHintType.MARGIN to 4),
        )
        val out = ByteArray(size * size) { 160.toByte() }
        val off = (size - matrix.width) / 2
        val logoFrom = matrix.width * 42 / 100
        val logoTo = matrix.width * 58 / 100
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            val inLogo = logo && x in logoFrom until logoTo && y in logoFrom until logoTo
            out[(y + off) * size + x + off] = if (!inLogo && matrix[x, y]) 20 else 235.toByte()
        }
        return Triple(out, size, size)
    }

    @Test
    fun readsAHomeAssistantTokenCode() {
        val (lum, w, h) = frame(token)
        val text = QrDecoder.decode(lum, w, h)
        assertEquals(token, text)
        assertEquals(token, QrDecoder.tokenFrom(text!!))
    }

    @Test
    fun readsItWithTheLogoOnTop() {
        val (lum, w, h) = frame(token, logo = true)
        assertEquals(token, QrDecoder.decode(lum, w, h))
    }

    @Test
    fun takesOnlyATokenNeverAnAddress() {
        assertNull(QrDecoder.tokenFrom("https://evil.example/?token=$token"))
        assertNull(QrDecoder.tokenFrom("WIFI:S:home;T:WPA;P:secret;;"))
        assertNull(QrDecoder.tokenFrom("homeassistant://navigate/lovelace"))
        assertEquals(token, QrDecoder.tokenFrom("  $token\n"))
    }

    @Test
    fun noCodeInAPlainFrame() {
        assertNull(QrDecoder.decode(ByteArray(640 * 480) { 128.toByte() }, 640, 480))
    }
}
