package kr.chmbc.srtcast

import java.net.HttpURLConnection
import java.net.URL
import kotlin.random.Random

/**
 * 현장 업로드 속도 재기 → 안전한 화질 추천.
 * 아무 뜻 없는 바이트만 올려서 잼 (개인 정보 없음). 몇 번 재서 낮은 쪽을 씀 (이동통신망은 출렁이니까).
 */
object SpeedTest {
    private const val URL_UP = "https://speed.cloudflare.com/__up"

    data class Rec(val upMbps: Float, val res: Int, val fps: Int, val codec: String, val kbps: Int) {
        val text get() = if (upMbps <= 0f) "못 쟀어요 · 인터넷을 확인하세요"
            else "업로드 %.1f Mbps → %s %dp %s %.1f Mbps".format(upMbps, if (res == 2160) "4K" else "${res}p", fps, if (codec == "H264") "H.264" else "H.265", kbps / 1000f)
    }

    /** 2MB 를 3번 올려 재고, 가장 느린 값과 중간값 사이를 씀 */
    fun measure(): Rec {
        val data = Random.nextBytes(2 * 1024 * 1024)
        val speeds = (1..3).mapNotNull { runCatching { once(data) }.getOrNull() }.sorted()
        if (speeds.isEmpty()) return Rec(0f, 720, 30, "H265", 1500)
        val up = if (speeds.size >= 2) (speeds[0] + speeds[1]) / 2 else speeds[0]
        return recommend(up)
    }

    private fun once(data: ByteArray): Float {
        val c = URL(URL_UP).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 15000
        c.setFixedLengthStreamingMode(data.size)
        c.setRequestProperty("Content-Type", "application/octet-stream")
        val t0 = System.nanoTime()
        c.outputStream.use { it.write(data) }
        c.inputStream.use { it.readBytes() }
        val sec = (System.nanoTime() - t0) / 1e9
        c.disconnect()
        return (data.size * 8 / sec / 1e6).toFloat()
    }

    /**
     * 총 비트레이트는 업로드의 55% (SRT 재전송 예비 25% + 망 출렁임).
     * 10 Mbps 아래에선 H.265 (같은 화질에 35~45% 적게).
     */
    fun recommend(up: Float): Rec {
        val total = up * 0.55f
        val videoK = ((total * 1000 - 192) / 250).toInt().coerceAtLeast(4) * 250
        return when {
            up < 6f -> Rec(up, 720, 30, "H265", videoK.coerceAtMost(2500))
            up < 12f -> Rec(up, 1080, 30, "H265", videoK.coerceAtMost(5500))
            up < 25f -> Rec(up, 1080, 60, "H265", videoK.coerceAtMost(10000))
            up < 60f -> Rec(up, 1080, 60, "H264", videoK.coerceAtMost(20000))
            else -> Rec(up, 2160, 30, "H265", videoK.coerceAtMost(35000))
        }
    }
}
