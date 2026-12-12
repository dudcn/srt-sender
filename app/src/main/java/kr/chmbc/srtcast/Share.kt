package kr.chmbc.srtcast

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** 보낼 곳 설정을 QR 로 주고받기 (다른 직원 휴대폰에 그대로 옮김) */
object Share {
    private const val HEAD = "SRTCAST1:"

    fun export(list: List<Preset>): String {
        val a = JSONArray(); list.forEach { a.put(it.toJson().apply { remove("logo") }) }
        val bo = ByteArrayOutputStream()
        GZIPOutputStream(bo).use { it.write(a.toString().toByteArray()) }
        return HEAD + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
    }

    /** 받은 글 → 목록에 더함. 같은 이름이면 바꿔 씀. 더한 개수 */
    fun import(text: String, store: PresetStore): Int = runCatching {
        if (!text.startsWith(HEAD)) return 0
        val raw = GZIPInputStream(Base64.decode(text.removePrefix(HEAD), Base64.NO_WRAP or Base64.URL_SAFE).inputStream()).readBytes()
        val a = JSONArray(String(raw))
        var n = 0
        for (i in 0 until a.length()) {
            val p = Preset.fromJson(a.getJSONObject(i))
            val at = store.list.indexOfFirst { it.name == p.name }
            if (at >= 0) store.list[at] = p else store.list += p
            n++
        }
        n
    }.getOrDefault(0)

    fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
