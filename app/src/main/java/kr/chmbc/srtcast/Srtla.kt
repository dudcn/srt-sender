package kr.chmbc.srtcast

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * SRTLA 보내는 쪽: 휴대폰의 여러 회선(모바일·Wi-Fi·USB/랜)으로 SRT 를 나눠 보냄.
 * 인코더는 127.0.0.1:localPort 로 평소 SRT 를 보내고, 여기서 회선마다 나눠서 수신기로 전달한다.
 * 공개된 SRTLA 규격(Belabox)을 따름.
 */
class SrtlaSender(private val ctx: Context, private val host: String, private val port: Int, private val want: String) {

    class Info(val label: String, val up: Boolean, val kbps: Int, val rttMs: Int, val sigDbm: Int = Int.MIN_VALUE, val sigBars: Int = -1)

    private inner class Link(val kind: Char) {
        val label = when (kind) { 'C' -> "모바일"; 'W' -> "Wi-Fi"; else -> "USB·랜" }
        @Volatile var net: Network? = null
        @Volatile var sock: DatagramSocket? = null
        @Volatile var addr: InetSocketAddress? = null
        @Volatile var lastRcvd = 0L       // 초 (0 = 연결 안 됨)
        @Volatile var lastSent = 0L
        @Volatile var registered = false
        @Volatile var window = DEF
        @Volatile var inflight = 0
        val log = IntArray(LOG) { -1 }
        var logAt = 0
        var bytes = 0L; var bytesMark = 0L; var kbps = 0
        @Volatile var rtt = -1
        var kaSentNs = 0L
        var cb: ConnectivityManager.NetworkCallback? = null
        @Volatile var sig = Int.MIN_VALUE
        fun reset() { lastRcvd = 0; lastSent = 0; window = 1000; inflight = 0; registered = false; java.util.Arrays.fill(log, -1) }
        val ok get() = sock != null && addr != null
    }

    private val cm = ctx.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val links = want.toCharArray().distinct().filter { it in "CWE" }.map { Link(it) }
    private val id = ByteArray(ID_LEN).also { SecureRandom().nextBytes(it) }
    private val lock = Any()
    private var local: DatagramSocket? = null
    @Volatile private var client: java.net.SocketAddress? = null
    @Volatile private var running = false
    private var pending: Link? = null
    private var pendingTimeout = 0L
    val localPort get() = local?.localPort ?: 0

    /** 지금 수신기와 붙어 있는 회선 수 */
    val active get() = links.count { it.registered }
    val infos get() = links.map { Info(it.label, it.registered, it.kbps, it.rtt, it.sig, bars(it)) }

    /** 수신 감도 0~4칸 (유선은 -1) */
    private fun bars(l: Link): Int {
        if (l.kind == 'E') return -1
        var d = l.sig
        if (d == Int.MIN_VALUE && l.kind == 'W') d = runCatching {
            @Suppress("DEPRECATION") (ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo.rssi)
        }.getOrDefault(Int.MIN_VALUE)
        if (d == Int.MIN_VALUE || d == 0) return -2
        return if (l.kind == 'W') when { d >= -55 -> 4; d >= -65 -> 3; d >= -75 -> 2; d >= -85 -> 1; else -> 0 }
        else when { d >= -85 -> 4; d >= -95 -> 3; d >= -105 -> 2; d >= -115 -> 1; else -> 0 }
    }

    private fun now() = SystemClock.elapsedRealtime() / 1000

    fun start() {
        val s = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        s.receiveBufferSize = 4 shl 20; s.sendBufferSize = 4 shl 20
        local = s; running = true
        thread(name = "srtla-local", isDaemon = true) { localLoop(s) }
        thread(name = "srtla-keep", isDaemon = true) {
            while (running) { Thread.sleep(1000); runCatching { housekeeping() }; rates() }
        }
        links.forEach { openLink(it) }
    }

    fun stop() {
        running = false
        links.forEach { l -> l.cb?.let { runCatching { cm.unregisterNetworkCallback(it) } }; l.cb = null; runCatching { l.sock?.close() }; l.sock = null }
        runCatching { local?.close() }
    }

    // ---------- 회선 열기 ----------
    private fun openLink(l: Link) {
        val t = when (l.kind) { 'C' -> NetworkCapabilities.TRANSPORT_CELLULAR; 'W' -> NetworkCapabilities.TRANSPORT_WIFI; else -> NetworkCapabilities.TRANSPORT_ETHERNET }
        val req = NetworkRequest.Builder().addTransportType(t).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                thread(name = "srtla-open", isDaemon = true) {
                    runCatching {
                        val a = n.getAllByName(host).filterIsInstance<Inet4Address>().firstOrNull() ?: error("주소 못 찾음")
                        val s = DatagramSocket(); n.bindSocket(s); s.sendBufferSize = 4 shl 20; s.soTimeout = 0
                        l.reset(); l.net = n; l.addr = InetSocketAddress(a, port); l.sock = s
                        thread(name = "srtla-rx-${l.kind}", isDaemon = true) { linkLoop(l, s) }
                    }
                }
            }
            override fun onCapabilitiesChanged(n: Network, nc: NetworkCapabilities) {
                if (l.net == n || l.net == null) l.sig = nc.signalStrength
            }
            override fun onLost(n: Network) {
                if (l.net == n) { runCatching { l.sock?.close() }; l.sock = null; l.net = null; l.reset() }
            }
        }
        l.cb = cb
        runCatching { cm.requestNetwork(req, cb) }
    }

    // ---------- 인코더 → 수신기 ----------
    private fun localLoop(s: DatagramSocket) {
        val buf = ByteArray(2048); val pk = DatagramPacket(buf, buf.size)
        while (running) {
            try { pk.length = buf.size; s.receive(pk) } catch (_: Exception) { if (!running) return else continue }
            client = pk.socketAddress
            val n = pk.length
            val sn = if (n >= 4 && (buf[0].toInt() and 0x80) == 0) be32(buf, 0) and 0x7fffffff else -1
            val l = pick() ?: continue
            try {
                l.sock?.send(DatagramPacket(buf, n, l.addr))
                l.bytes += n; l.lastSent = now()
                if (sn >= 0) synchronized(lock) { l.log[l.logAt] = sn; l.logAt = (l.logAt + 1) % LOG; l.inflight++ }
            } catch (_: Exception) { l.lastRcvd = 1 }   // 다음 점검에서 끊긴 걸로
        }
    }

    /** 점수 = 창 / (보낸 뒤 확인 못 받은 수 + 1) 가 가장 큰 회선 */
    private fun pick(): Link? {
        val t = now(); var best: Link? = null; var max = -1
        for (l in links) {
            if (!l.ok || !l.registered || l.lastRcvd + 4 < t) continue
            val sc = l.window / (l.inflight + 1)
            if (sc > max) { max = sc; best = l }
        }
        return best
    }

    // ---------- 수신기 → 인코더 ----------
    private fun linkLoop(l: Link, s: DatagramSocket) {
        val buf = ByteArray(2048); val pk = DatagramPacket(buf, buf.size)
        while (running && l.sock === s) {
            try { pk.length = buf.size; s.receive(pk) } catch (_: Exception) { return }
            val n = pk.length; if (n < 2) continue
            val t = ((buf[0].toInt() and 255) shl 8) or (buf[1].toInt() and 255)
            val tm = now()
            if (t != REG_NGP && t != REG2) l.lastRcvd = tm
            when (t) {
                KEEPALIVE -> if (l.kaSentNs != 0L) { l.rtt = ((System.nanoTime() - l.kaSentNs) / 1_000_000).toInt().coerceAtLeast(1); l.kaSentNs = 0 }
                SRTLA_ACK -> onAck(buf, n)
                REG3 -> { l.registered = true; l.lastRcvd = tm }
                REG2 -> synchronized(lock) {
                    if (pending === l && n >= 2 + ID_LEN && same(buf, 2, id, ID_LEN / 2)) {
                        System.arraycopy(buf, 2, id, 0, ID_LEN)
                        pending = null; pendingTimeout = tm + 4
                        links.forEach { o -> send(o, reg(REG2)) }
                    }
                }
                REG_NGP -> synchronized(lock) {
                    if (active == 0 && pending == null && tm > pendingTimeout) { pending = l; pendingTimeout = tm + 4; send(l, reg(REG1)) }
                }
                SRT_ACK -> { if (n >= 20) onSrtAck(be32(buf, 16)); toClient(buf, n) }
                SRT_NAK -> { onNak(buf, n); toClient(buf, n) }
                else -> toClient(buf, n)
            }
        }
    }

    private fun toClient(b: ByteArray, n: Int) {
        val c = client ?: return
        runCatching { local?.send(DatagramPacket(b, n, c)) }
    }

    private fun onAck(b: ByteArray, n: Int) = synchronized(lock) {
        var i = 4
        while (i + 4 <= n && i < 44) {
            val sn = be32(b, i); i += 4
            var found = false
            for (l in links) {
                if (found) break
                for (k in 0 until LOG) if (l.log[k] == sn) {
                    if (l.inflight > 0) l.inflight--
                    l.log[k] = -1
                    if (l.inflight * 1000 > l.window) l.window += 29
                    found = true; break
                }
            }
            for (l in links) if (l.lastRcvd != 0L) l.window = minOf(l.window + 1, MAXW)
        }
    }

    private fun onSrtAck(last: Int) = synchronized(lock) {
        for (l in links) {
            var c = 0
            for (k in 0 until LOG) { if (l.log[k] in 0 until last) l.log[k] = -1; if (l.log[k] >= 0) c++ }
            l.inflight = c
        }
    }

    private fun onNak(b: ByteArray, n: Int) = synchronized(lock) {
        var i = 16
        while (i + 4 <= n) {
            val w = be32(b, i); i += 4
            var from = w and 0x7fffffff; var to = from
            if (w < 0 && i + 4 <= n) { to = be32(b, i) and 0x7fffffff; i += 4 }
            var sn = from
            while (sn <= to && sn - from < 512) { nak(sn); sn++ }
        }
    }

    private fun nak(sn: Int) {
        for (l in links) for (k in 0 until LOG) if (l.log[k] == sn) { l.log[k] = -1; l.window = maxOf(l.window - DECR, 1000); return }
    }

    // ---------- 1초마다 ----------
    private fun housekeeping() {
        val t = now()
        synchronized(lock) {
            if (pending != null && t > pendingTimeout) pending = null
            for (l in links) {
                if (!l.ok) continue
                if (l.lastRcvd + 4 < t) {
                    if (l.lastRcvd > 0) l.reset()
                    if (pending == null) send(l, reg(REG2))
                    else if (pending === l) send(l, reg(REG1))
                } else {
                    l.kaSentNs = System.nanoTime(); send(l, byteArrayOf(0x90.toByte(), 0))   // 살아 있나 + 왕복 시간 재기
                    // 우리 수신기에 회선 이름·감도를 알림 (다른 수신기는 모르는 종류라 무시)
                    val d = if (l.sig == Int.MIN_VALUE) 0 else l.sig
                    send(l, byteArrayOf(0x9F.toByte(), 0x10) + "${l.kind}|$d|${bars(l)}|${l.rtt}".toByteArray())
                }
            }
        }
    }

    private fun rates() {
        for (l in links) { l.kbps = ((l.bytes - l.bytesMark) * 8 / 1000).toInt(); l.bytesMark = l.bytes }
    }

    private fun reg(type: Int) = ByteArray(2 + ID_LEN).also { it[0] = (type shr 8).toByte(); it[1] = type.toByte(); System.arraycopy(id, 0, it, 2, ID_LEN) }
    private fun send(l: Link, b: ByteArray) { runCatching { l.sock?.send(DatagramPacket(b, b.size, l.addr)) } }
    private fun same(a: ByteArray, ao: Int, b: ByteArray, n: Int): Boolean { for (i in 0 until n) if (a[ao + i] != b[i]) return false; return true }
    private fun be32(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 24) or ((b[o + 1].toInt() and 255) shl 16) or ((b[o + 2].toInt() and 255) shl 8) or (b[o + 3].toInt() and 255)

    companion object {
        const val ID_LEN = 256
        const val KEEPALIVE = 0x9000; const val SRTLA_ACK = 0x9100
        const val REG1 = 0x9200; const val REG2 = 0x9201; const val REG3 = 0x9202; const val REG_NGP = 0x9211
        const val SRT_ACK = 0x8002; const val SRT_NAK = 0x8003
        const val DEF = 20_000; const val MAXW = 60_000; const val DECR = 100; const val LOG = 256
    }
}
