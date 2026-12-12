package kr.chmbc.srtcast

import java.net.InetSocketAddress
import java.net.Socket

/**
 * 현장 망 재기: 받는 PC 까지 왕복 시간(RTT)과 손실을 재서 SRT 지연(latency)을 정함.
 * SRT 권장: 지연 = RTT × 배수 (손실이 많을수록 크게), 최소 120ms.
 */
object NetProbe {
    data class Result(val rttMs: Float, val lossPct: Float, val latency: Int, val how: String) {
        val text get() = if (rttMs < 0) "측정 실패 · 기본 500ms" else
            "왕복 %.0fms · 손실 %.0f%% → 지연 %dms".format(rttMs, lossPct, latency)
    }

    fun latencyFor(rtt: Float, loss: Float): Int {
        val mult = when {
            loss < 1 -> 4f
            loss < 3 -> 6f
            loss < 7 -> 8f
            loss < 15 -> 12f
            else -> 20f
        }
        val v = (rtt * mult).coerceIn(120f, 8000f)
        return ((v / 10).toInt() + 1) * 10
    }

    /** 휴대폰의 ping 으로 10번 (막혀 있으면 TCP 연결 시간으로 대신) */
    fun measure(host: String, port: Int): Result {
        runCatching {
            val p = ProcessBuilder("/system/bin/ping", "-c", "10", "-i", "0.2", "-W", "1", host).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor()
            val loss = Regex("""([\d.]+)% packet loss""").find(out)?.groupValues?.get(1)?.toFloat()
            val avg = Regex("""= [\d.]+/([\d.]+)/""").find(out)?.groupValues?.get(1)?.toFloat()
            if (loss != null && avg != null) return Result(avg, loss, latencyFor(avg, loss), "ping")
        }
        // ping 이 막힌 망: TCP 로 5번 (닫힌 포트도 거절 응답 시간으로 왕복을 잼)
        val times = mutableListOf<Float>(); var fail = 0
        repeat(5) {
            val t0 = System.nanoTime()
            try { Socket().use { it.connect(InetSocketAddress(host, port), 1500) }; times += (System.nanoTime() - t0) / 1e6f }
            catch (e: java.net.ConnectException) { times += (System.nanoTime() - t0) / 1e6f }
            catch (_: Exception) { fail++ }
        }
        if (times.isEmpty()) return Result(-1f, 100f, 500, "none")
        val rtt = times.sorted()[times.size / 2]
        val loss = fail * 100f / 5
        return Result(rtt, loss, latencyFor(rtt, loss), "tcp")
    }
}
