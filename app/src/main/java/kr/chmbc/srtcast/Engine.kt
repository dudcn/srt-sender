package kr.chmbc.srtcast

import android.content.ContentValues
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Surface
import com.pedro.common.ConnectChecker
import com.pedro.common.StreamingStatsReport
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.sources.video.VideoSource
import com.pedro.library.base.recording.RecordController
import com.pedro.library.util.QueueAwareBitrateAdapter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 송출 엔진: 화면 받기 → 한 번 인코딩 → 여러 곳에 동시에 보내기 · 녹화 · 자동 다시 연결 · 상태 숫자.
 * 첫 번째 보낼 곳이 '주(主)' — 화면의 상태·숫자는 주 기준, 나머지는 아래 줄에 따로 표시.
 */
class Engine(private val ctx: Context, @Volatile var ui: Ui) : UvcSource.Listener {

    /** 앱 화면이 닫혀도 엔진은 살아서 송출을 이어 감 (밀어서 꺼도 송출 계속) */
    companion object { var shared: Engine? = null }
    object NoUi : Ui {
        override fun onState(state: State, msg: String?) {}
        override fun onUvc(connected: Boolean, info: String) {}
        override fun onToast(msg: String) {}
    }

    interface Ui {
        fun onState(state: State, msg: String?)
        fun onUvc(connected: Boolean, info: String)
        fun onToast(msg: String)
    }

    enum class State { IDLE, CONNECTING, LIVE, RECONNECTING }

    val meter = AudioMeter()
    private val uvc = UvcSource(this)
    private val cam by lazy { Camera2Source(ctx) }
    /** 휴대폰 카메라 직접 조절 (ISO·셔터·색온도·초점…) */
    val camCtl by lazy { CamCtl(ctx, cam) }
    private val mic = MicrophoneSource().also { it.setAudioEffect(meter) }
    val stream = CastStream(ctx, uvc, mic)
    private val main = Handler(Looper.getMainLooper())
    val overlay = Overlay { stream.getGlInterface() }

    var preset = Preset(); private set
    var state = State.IDLE; private set
    var liveSince = 0L; private set
    var reconnects = 0; private set
    var lastDropMs = 0L; private set
    @Volatile var bitrate = 0L; private set
    @Volatile var target = 0; private set
    @Volatile var queueBytes = 0L; private set
    var uvcOk = false; private set
    var uvcInfo = "캡처 장치를 꽂아 주세요"; private set
    var codecNote = ""; private set
    private var adapter: QueueAwareBitrateAdapter? = null
    private var userStop = false
    private var dropAt = 0L
    private var surface: Surface? = null
    private var sw = 0; private var sh = 0
    private var wifiLock: WifiManager.WifiLock? = null
    private var listen: SrtListen? = null
    private var srtla: SrtlaSender? = null
    val linkInfos get() = srtla?.infos ?: emptyList()
    /** 보낼 곳들 (0 = 주) */
    val outs get() = stream.outs.toList()
    val listenPeers get() = listen?.count ?: 0

    val isLive get() = state != State.IDLE
    val isRecording get() = stream.isRecording
    val videoSource: VideoSource get() = stream.videoSource

    // ---------- 미리 보기 ----------
    fun attachPreview(s: Surface, w: Int, h: Int) {
        surface = s; sw = w; sh = h
        if (!stream.isOnPreview) runCatching { stream.startPreview(s, w, h) }
        else runCatching { stream.getGlInterface().setPreviewResolution(w, h) }
        if (preset.source == "CAM") camCtl.reapply()
    }

    fun detachPreview() {
        surface = null
        if (stream.isOnPreview) runCatching { stream.stopPreview() }
    }

    // ---------- 설정 적용 (송출 중이 아닐 때) ----------
    fun apply(p: Preset, whip: Boolean = p.proto == "WHIP"): Boolean {
        preset = p
        if (stream.isStreaming || stream.isRecording) { overlay.apply(p); return false }
        val hadPreview = stream.isOnPreview
        if (hadPreview) runCatching { stream.stopPreview() }

        val wantSrc: VideoSource = if (p.source == "USB") uvc else cam
        if (stream.videoSource !== wantSrc) runCatching { stream.changeVideoSource(wantSrc) }

        val am = ctx.getSystemService(AudioManager::class.java)
        val usbIn = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        mic.setPreferredDevice(if (p.audio == "USB") usbIn else null)
        if (p.audio == "NONE") mic.mute() else mic.unMute()
        meter.gainDb = p.gainDb
        stream.useOpus(whip)

        val br = p.bitrateK * 1000
        val gop = p.gop.toInt().coerceAtLeast(1)
        val sepRec = p.record && p.adaptive && p.res <= 1080
        var codec = if (p.codec == "H264") VideoCodec.H264 else VideoCodec.H265
        var profile = if (p.tenBit && codec == VideoCodec.H265) MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 else -1
        codecNote = ""
        fun tryPrepare(): Boolean {
            stream.setVideoCodec(codec)
            return runCatching {
                stream.prepareVideo(p.width, p.height, br, p.fps, gop, 0, profile, -1,
                    if (sepRec) p.width else 0, if (sepRec) p.height else 0, br)
            }.getOrDefault(false)
        }
        var ok = tryPrepare()
        if (!ok && profile != -1) { profile = -1; ok = tryPrepare(); if (ok) codecNote = "10비트 안 돼서 8비트로" }
        if (!ok && codec == VideoCodec.H265) { codec = VideoCodec.H264; ok = tryPrepare(); if (ok) codecNote = "H.265 안 돼서 H.264 로" }
        if (!ok) {
            ui.onToast("이 휴대폰은 ${p.resLabel} ${p.fps}p 를 못 해요 · 낮춰 주세요")
            if (hadPreview) surface?.let { s -> runCatching { stream.startPreview(s, sw, sh) } }
            return false
        }
        if (codecNote.isNotEmpty()) ui.onToast(codecNote)
        val sr = if (whip) 48000 else p.sampleRate
        val aOk = runCatching { stream.prepareAudio(sr, true, p.audioK * 1000) }.getOrDefault(false)
        if (!aOk) { ui.onToast("소리 설정 기본값으로"); runCatching { stream.prepareAudio(48000, true, 128_000) } }
        meter.stereo = true
        stream.getGlInterface().setForceRender(true, p.fps)
        target = br
        if (hadPreview) surface?.let { s -> runCatching { stream.startPreview(s, sw, sh) } }
        overlay.apply(p)
        if (p.source == "CAM") { camCtl.fps = p.fps; camCtl.reapply() }
        return true
    }

    // ---------- 송출 ----------
    /** p = 주 보낼 곳, extras = 같이 보낼 곳 (화질은 주를 따름) */
    fun start(p: Preset, extras: List<Preset> = emptyList()) {
        if (isLive) return
        p.problem()?.let { ui.onToast(it); return }
        extras.firstNotNullOfOrNull { e -> e.problem()?.let { "${e.name}: $it" } }?.let { ui.onToast(it); return }
        if (extras.any { it.proto == "SRTLA" }) { ui.onToast("SRT 묶음은 주 보낼 곳으로만 쓸 수 있어요"); return }
        val all = listOf(p) + extras
        val whip = all.any { it.proto == "WHIP" }
        if (whip && all.size > 1) { ui.onToast("WebRTC 는 혼자만 보낼 수 있어요"); return }
        if (!apply(p, whip)) return
        userStop = false
        reconnects = 0; lastDropMs = 0; dropAt = 0; liveSince = 0
        val br = p.bitrateK * 1000
        adapter = if (p.adaptive) QueueAwareBitrateAdapter(br, maxOf(br / 10, 500_000)) { b ->
            stream.setVideoBitrateOnFly(b); target = b
        } else null
        lockWifi(true)
        baseRtt = -1f; ceilK = 0; holdUntil = 0; lostMark = -1; warnAt = 0
        main.removeCallbacks(guard); main.postDelayed(guard, 3000)
        if (p.record && !whip) startRecord()
        setState(State.CONNECTING, if (p.proto == "SRT" && p.latency == 0) "망 재는 중…" else "연결 중…")
        thread(name = "prepare-outs") {
            if (p.proto == "SRTLA" && !startSrtla(p)) { main.post { stop() }; return@thread }
            // SRT 자동 지연: 보내기 전에 망을 잼
            val lat = all.map { e ->
                if (e.proto == "SRT" && e.latency == 0) NetProbe.measure(e.host.trim(), e.port).also { if (e === p) probe = it }.latency
                else if (e.latency > 0) e.latency else if (e.proto == "SRTLA") 2000 else 500
            }
            main.post {
                if (userStop || state != State.CONNECTING) return@post
                probe?.let { ui.onToast(it.text) }
                usedLatency = lat[0]
                val list = all.mapIndexed { i, e -> makeOut(i, e, lat[i]) }
                stream.setOuts(list)
                stream.outs.forEach { it.client.setReTries(if (p.reconnect) 100_000 else 0) }
                runCatching { stream.startStream("") }.onFailure { ui.onToast("시작 실패: ${it.message}"); stop() }
            }
        }
    }

    /** SRT 묶음: 회선을 열고 수신기와 붙을 때까지 기다림 (8초) */
    private fun startSrtla(p: Preset): Boolean {
        srtla?.stop()
        val s = SrtlaSender(ctx, p.host.trim(), p.port, p.links)
        runCatching { s.start() }.onFailure { main.post { ui.onToast("회선 묶음 시작 실패: ${it.message}") }; return false }
        srtla = s
        var waited = 0
        while (waited < 8000 && s.active == 0 && !userStop) { Thread.sleep(200); waited += 200 }
        if (userStop) return false
        if (s.active == 0) { main.post { ui.onToast("수신기에 연결이 안 돼요 · 주소·포트·방화벽·수신기 켜짐 확인") }; return false }
        return true
    }

    private fun makeOut(i: Int, e: Preset, lat: Int): CastStream.Out {
        if (e.proto == "SRTLA") {
            val lp = srtla?.localPort ?: 0
            val url = buildString {
                append("srt://127.0.0.1:").append(lp).append("?streamid=").append(java.net.URLEncoder.encode(e.streamId.ifBlank { "live" }, "UTF-8"))
                append("&latency=").append(lat)
                if (e.passphrase.length in 10..79) append("&passphrase=").append(java.net.URLEncoder.encode(e.passphrase, "UTF-8")).append("&pbkeylen=32")
            }
            return stream.newOut("SRT", url, OutChecker(i), e.name)
        }
        if (e.proto == "SRTL") {
            listen?.stop()
            val l = SrtListen(e.port, lat, e.passphrase) { n -> main.post { onPeers(i, n) } }
            runCatching { l.start() }.onFailure { ui.onToast("SRT Listener 시작 실패: ${it.message}") }
            listen = l
            return stream.newOut("UDP", l.localUrl, OutChecker(i, quiet = true), e.name)
        }
        return stream.newOut(e.kind, e.endpoint(lat), OutChecker(i), e.name)
    }

    /** SRT Listener: 접속한 PC 수 */
    private fun onPeers(i: Int, n: Int) {
        val o = stream.outs.getOrNull(i) ?: return
        o.connected = n > 0
        if (i == 0) {
            if (n > 0) { if (liveSince == 0L) liveSince = System.currentTimeMillis(); setState(State.LIVE, "PC ${n}대 접속") }
            else if (isLive) setState(State.CONNECTING, "PC 접속 기다리는 중 · ${localIp()}:${preset.port}")
        }
    }

    fun localIp(): String = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }?.hostAddress
    }.getOrNull() ?: "?"

    var probe: NetProbe.Result? = null; private set
    var usedLatency = 0; private set

    fun stop() {
        userStop = true
        main.removeCallbacks(guard)
        runCatching { stream.stopStream() }
        listen?.stop(); listen = null
        srtla?.stop(); srtla = null
        if (stream.isRecording) stopRecord()
        adapter = null; bitrate = 0; queueBytes = 0; saveKbps = null
        lockWifi(false)
        setState(State.IDLE, null)
        main.post { apply(preset) }
    }

    fun changeBitrateLive(kbps: Int, keep: Boolean = true) {
        if (keep) preset.bitrateK = kbps
        ceilK = 0
        val br = kbps * 1000
        stream.setVideoBitrateOnFly(br); target = br
        if (adapter != null) adapter = QueueAwareBitrateAdapter(br, maxOf(br / 10, 500_000)) { b ->
            stream.setVideoBitrateOnFly(b); target = b
        }
    }

    fun requestKeyframe() = runCatching { stream.requestKeyframe() }

    // ---------- 망 지킴이: 왕복 시간 기준선으로 미리 낮추고 천천히 올림 (AIMD) ----------
    private var baseRtt = -1f; private var ceilK = 0; private var holdUntil = 0L; private var lastUp = 0L
    private var lostMark = -1; private var lostAt = 0L; private var warnAt = 0L
    private val guard = object : Runnable { override fun run() { runCatching { netCheck() }; main.postDelayed(this, 1000) } }

    private fun netCheck() {
        if (state != State.LIVE) return
        val now = System.currentTimeMillis()
        // 손실이 10초에 50개 넘게 늘면 알림
        val lost = packetsLost()
        if (lost >= 0 && (lostMark < 0 || now - lostAt > 10_000)) {
            if (lostMark >= 0 && lost - lostMark > 50 && now - warnAt > 30_000) { warnAt = now; ui.onToast("손실 늘어남 · 지연을 200ms 늘리면 안정적") }
            lostMark = lost; lostAt = now
        }
        val rtt = rttMs()
        if (adapter == null || rtt <= 0f) return
        if (baseRtt < 0f || rtt < baseRtt) baseRtt = rtt
        val full = saveKbps ?: preset.bitrateK
        if (ceilK == 0) ceilK = full
        val busy = rtt > maxOf(baseRtt * 2f, baseRtt + 60f)
        if (busy && now > holdUntil) {
            // 막히기 시작: 30% 확 내리고 4초 기다림
            ceilK = maxOf(full / 10, 500, (ceilK * 0.7f).toInt()); holdUntil = now + 4000; setCeil(ceilK)
        } else if (!busy && now > holdUntil && ceilK < full && now - lastUp > 6000 && queueBytes < 64 * 1024) {
            // 괜찮아지면 6초마다 0.5 Mbps 씩
            ceilK = minOf(full, ceilK + 500); lastUp = now; setCeil(ceilK)
        }
    }

    private fun setCeil(k: Int) {
        val br = k * 1000
        adapter = QueueAwareBitrateAdapter(br, maxOf(br / 10, 500_000)) { b -> stream.setVideoBitrateOnFly(b); target = b }
        if (target > br) { stream.setVideoBitrateOnFly(br); target = br }
    }

    // ---------- 배터리 절약 ----------
    var saveKbps: Int? = null; private set
    val saving get() = saveKbps != null
    private var lastExtras: List<Preset> = emptyList()

    fun saveOn() {
        if (saving || !isLive) return
        val p = preset
        if (p.saveRes && p.res > 720) {
            val low = p.copy(res = 720, fps = minOf(p.fps, 30), bitrateK = maxOf(1500, p.bitrateK * 4 / 10))
            val ex = lastExtras
            stop()
            main.postDelayed({ start(low, ex); preset = p; saveKbps = low.bitrateK }, 600)
        } else {
            saveKbps = maxOf(1500, p.bitrateK * 4 / 10)
            changeBitrateLive(saveKbps!!, keep = false)
        }
    }

    fun saveOff() {
        if (!saving) return
        saveKbps = null
        if (isLive) changeBitrateLive(preset.bitrateK, keep = false)
    }

    private fun setState(s: State, msg: String?) { state = s; ui.onState(s, msg) }

    private fun lockWifi(on: Boolean) {
        runCatching {
            if (on) {
                val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "srtcast").apply { setReferenceCounted(false); acquire() }
            } else { wifiLock?.release(); wifiLock = null }
        }
    }

    // ---------- 녹화 ----------
    private fun startRecord() {
        val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return
        val f = File(dir, "SRT_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.KOREA).format(Date()) + ".mp4")
        runCatching {
            stream.startRecord(f.absolutePath, listener = { st ->
                if (st == RecordController.Status.STOPPED) moveToGallery(f)
            })
        }.onFailure { ui.onToast("녹화 시작 실패") }
    }

    private fun stopRecord() { runCatching { stream.stopRecord() } }

    private fun moveToGallery(f: File) = thread(name = "rec-move") {
        Thread.sleep(400)
        if (!f.exists() || f.length() == 0L) return@thread
        val ok = runCatching {
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, f.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SRT송출기")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val r = ctx.contentResolver
            val uri = r.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: error("no uri")
            r.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 20) } }
            cv.clear(); cv.put(MediaStore.Video.Media.IS_PENDING, 0); r.update(uri, cv, null, null)
            f.delete()
        }.isSuccess
        main.post { ui.onToast(if (ok) "녹화 저장 · 갤러리 SRT송출기" else "녹화 저장 실패 · 앱 폴더에 남김") }
    }

    // ---------- 숫자 (주 보낼 곳 기준) ----------
    fun rttMs(): Float {
        if (preset.proto == "SRTL") return listen?.rttMs() ?: -1f
        return stream.outs.firstOrNull()?.rttMs() ?: -1f
    }
    fun packetsLost(): Int {
        if (preset.proto == "SRTL") return listen?.lost() ?: -1
        return stream.outs.firstOrNull()?.lost() ?: -1
    }
    fun droppedFrames(): Long = runCatching { stream.outs.firstOrNull()?.client?.getDroppedVideoFrames() ?: 0 }.getOrDefault(0)

    // ---------- 보낼 곳마다 연결 알림 ----------
    private inner class OutChecker(val i: Int, val quiet: Boolean = false) : ConnectChecker {
        private val out get() = stream.outs.getOrNull(i)
        private val isMain get() = i == 0
        override fun onConnectionStarted(url: String) {}

        override fun onConnectionSuccess() {
            if (quiet) return   // SRT 기다리기는 PC 접속으로 판단
            out?.connected = true
            if (!isMain) { ui.onToast("${out?.label} 연결됨"); return }
            if (state == State.RECONNECTING && dropAt > 0) {
                lastDropMs = System.currentTimeMillis() - dropAt; reconnects++
                if (adapter != null) changeBitrateLive(saveKbps ?: preset.bitrateK, keep = false)
            }
            if (liveSince == 0L) liveSince = System.currentTimeMillis()
            dropAt = 0
            setState(State.LIVE, if (reconnects > 0) "다시 연결됨 · %.1f초 끊김".format(lastDropMs / 1000f) else "연결됨 · ${preset.name}")
        }

        override fun onConnectionFailed(reason: String) {
            if (userStop) return
            out?.connected = false
            val o = out ?: return
            if (quiet) { o.retry(1000, reason); return }   // 휴대폰 안 연결: 조용히 다시
            if (preset.reconnect && o.retry(2000, reason)) {
                if (isMain) {
                    if (dropAt == 0L) dropAt = System.currentTimeMillis()
                    setState(State.RECONNECTING, "끊김 · 다시 연결 중 (${korean(reason)})")
                } else ui.onToast("${o.label} 끊김 · 다시 연결 중")
            } else if (isMain) { ui.onToast("연결 실패: ${korean(reason)}"); stop() }
            else ui.onToast("${o.label} 연결 실패: ${korean(reason)}")
        }

        override fun onDisconnect() {}
        override fun onAuthError() { ui.onToast("${out?.label}: 인증 거절"); if (isMain) stop() }
        override fun onAuthSuccess() {}
        override fun onNewBitrate(bitrate: Long) { out?.bitrate = bitrate; if (isMain) this@Engine.bitrate = bitrate }
        override fun onStreamingStats(report: StreamingStatsReport) {
            if (!isMain) return
            queueBytes = report.queueBytesOut
            adapter?.onStreamingStats(report)
        }
    }

    override fun onUvcState(connected: Boolean, info: String) {
        uvcOk = connected; uvcInfo = info
        ui.onUvc(connected, info)
        if (connected && stream.isStreaming) requestKeyframe()
    }

    private fun korean(r: String): String {
        val s = r.lowercase()
        return when {
            "shutdown" in s -> "받는 쪽이 끊음"
            "timeout" in s || "timed out" in s -> "응답 없음"
            "refused" in s -> "받는 쪽 거절"
            "unreachable" in s || "no route" in s -> "망 없음"
            "malformed" in s -> "주소 오류"
            "unknownhost" in s || "unable to resolve" in s -> "주소 없음"
            else -> r
        }
    }

    fun rememberExtras(e: List<Preset>) { lastExtras = e }

    fun release() {
        runCatching { if (isLive) stop() }
        overlay.stop()
        runCatching { stream.release() }
        lockWifi(false)
    }
}
