package kr.chmbc.srtcast

import io.github.thibaultbee.srtdroid.core.Srt
import io.github.thibaultbee.srtdroid.core.enums.SockOpt
import io.github.thibaultbee.srtdroid.core.enums.Transtype
import io.github.thibaultbee.srtdroid.core.models.SrtSocket
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * SRT 기다리기(Listener): 휴대폰이 문을 열어 두면 PC(OBS·vMix 등)가 접속해 옴.
 * 송출 부품이 휴대폰 안(127.0.0.1)으로 MPEG-TS 를 보내면, 접속한 PC 모두에게 SRT 로 나눠 줌.
 */
class SrtListen(private val port: Int, private val latency: Int, private val passphrase: String,
                private val onPeers: (Int) -> Unit) {

    private val inbox = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply { receiveBufferSize = 4 shl 20 }
    /** 송출 부품이 보낼 휴대폰 안 주소 */
    val localUrl = "udp://127.0.0.1:${inbox.localPort}"
    private var server: SrtSocket? = null
    private val peers = CopyOnWriteArrayList<SrtSocket>()
    @Volatile private var running = false

    val count get() = peers.size

    fun start() {
        running = true
        Srt.startUp()
        val s = SrtSocket()
        s.setSockFlag(SockOpt.TRANSTYPE, Transtype.LIVE)
        s.setSockFlag(SockOpt.LATENCY, latency)
        if (passphrase.length in 10..79) { s.setSockFlag(SockOpt.PASSPHRASE, passphrase); s.setSockFlag(SockOpt.PBKEYLEN, 32) }
        s.bind("0.0.0.0", port)
        s.listen(4)
        server = s
        thread(name = "srt-accept") {
            while (running) {
                val peer = runCatching { s.accept().first }.getOrNull() ?: break
                peers += peer; onPeers(peers.size)
            }
        }
        thread(name = "srt-relay") {
            val buf = ByteArray(65536)
            val pk = DatagramPacket(buf, buf.size)
            while (running) {
                runCatching { inbox.receive(pk) }.onFailure { if (!running) return@thread }
                var off = 0
                // SRT 한 덩어리는 TS 7개(1316바이트)까지
                while (off < pk.length) {
                    val n = minOf(1316, pk.length - off)
                    for (p in peers) {
                        if (runCatching { p.send(buf, off, n) }.isFailure) {
                            peers -= p; runCatching { p.close() }; onPeers(peers.size)
                        }
                    }
                    off += n
                }
            }
        }
    }

    /** 첫 PC 기준 왕복(ms) · 잃은 패킷 */
    fun rttMs(): Float = peers.firstOrNull()?.let { runCatching { it.bstats(false).msRTT.toFloat() }.getOrNull() } ?: -1f
    fun lost(): Int = peers.firstOrNull()?.let { runCatching { it.bstats(false).pktSndLossTotal }.getOrNull() } ?: -1

    fun stop() {
        running = false
        peers.forEach { runCatching { it.close() } }; peers.clear()
        runCatching { server?.close() }; server = null
        runCatching { inbox.close() }
    }
}
