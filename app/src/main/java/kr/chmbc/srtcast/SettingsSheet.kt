package kr.chmbc.srtcast

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.media.MediaCodecList
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/** 설정 화면 (왼쪽 목록 + 오른쪽 내용, 탭 줄은 옆에 그대로). 닫을 때 onClose(바뀐 것 적용). */
@SuppressLint("ViewConstructor")
class SettingsSheet(c: Context, private val store: PresetStore, private val isLive: () -> Boolean,
                    private val onLiveBitrate: (Int) -> Unit, private val pickLogo: () -> Unit,
                    private val scanQr: () -> Unit, private val checkUpdate: () -> Unit, private val onTab: (Int) -> Unit, private val onClose: () -> Unit) : FrameLayout(c) {

    private val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(c.dp(16), c.dp(2), c.dp(16), c.dp(24)) }
    private val scroll = ScrollView(c).apply { isVerticalScrollBarEnabled = false; addView(body) }
    private val rail = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    private val heading = c.text("", 15f, C.TXT, F.bold).apply { gravity = Gravity.CENTER; setPadding(0, c.dp(14), 0, c.dp(8)) }
    private val p get() = store.preset
    private var group = 0
    private val groups = listOf("보낼 곳", "영상", "소리", "녹화", "안정", "글자", "기타")

    init {
        setBackgroundColor(Color.BLACK)
        visibility = GONE
        isClickable = true
        val left = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF17181A.toInt()) }
        left.addView(c.text("설정", 22f, C.TXT, F.bold).apply { setPadding(c.dp(18), c.dp(14), 0, c.dp(10)) })
        left.addView(ScrollView(c).apply { isVerticalScrollBarEnabled = false; addView(rail) }, lp(MP, 0, 1f))
        val right = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(heading, lp(MP, WC)); addView(scroll, lp(MP, 0, 1f)) }
        addView(LinearLayout(c).apply { addView(left, lp(0, MP, 1f)); addView(right, lp(0, MP, 2f)) }, LayoutParams(MP, MP))
    }

    /** g: 보여 줄 묶음 (-1 이면 마지막에 본 것) */
    fun open(g: Int = -1) {
        if (g >= 0) group = g
        build(); scroll.scrollTo(0, 0)
        if (visibility != VISIBLE) { visibility = VISIBLE; alpha = 0f; animate().alpha(1f).setDuration(150).start() }
    }
    fun close() {
        if (visibility != VISIBLE) return
        store.save()
        visibility = GONE; onClose()
    }
    val isOpen get() = visibility == VISIBLE
    fun refresh() { if (isOpen) build() }

    private fun buildRail() {
        rail.removeAllViews()
        groups.forEachIndexed { i, n ->
            val on = i == group
            rail.addView(context.text(n, 14f, C.TXT, if (on) F.bold else F.semi).apply {
                setPadding(context.dp(18), context.dp(12), context.dp(10), context.dp(12))
                if (on) setBackgroundColor(C.ACC)
                setOnClickListener { if (group != i) { group = i; build(); scroll.scrollTo(0, 0); onTab(i) } }
            }, lp(MP, WC))
            rail.addView(View(context).apply { setBackgroundColor(0xFF2C2D30.toInt()) }, lp(MP, 1))
        }
    }

    // ---------- 화면 만들기 ----------
    private fun build() {
        buildRail(); body.removeAllViews(); heading.text = groups[group]
        val live = isLive()
        if (live) note("송출 중 — 비트레이트만 바로 바뀌어요")
        when (group) { 0 -> gDest(); 1 -> gVideo(); 2 -> gAudio(); 3 -> gRecord(); 4 -> gSafe(); 5 -> gText(); else -> gMore() }
        if (live) disableAllExceptBitrate()
    }

    private fun gDest() {
        presetChips()
        field("이름", p.name) { p.name = it }
        val pick: (String) -> Boolean = {
            if (it == "NDI") { toast("NDI 는 NDI SDK 를 받아야 넣을 수 있어요"); false } else { p.proto = it; build(); true }
        }
        seg("방법", listOf("SRT", "SRTLA", "SRTL"), listOf("SRT Caller", "SRT 묶음", "SRT Listener"), p.proto, pick)
        seg("", listOf("YOUTUBE", "RTMP", "RTSP", "UDP"), listOf("유튜브", "RTMP", "RTSP", "UDP"), p.proto, pick)
        seg("", listOf("WHIP", "NDI"), listOf("WebRTC", "NDI"), p.proto, pick)
        when (p.proto) {
            "SRT" -> {
                field("받는 PC 주소", p.host, hint = "예: 192.168.0.10") { p.host = it }
                field("포트", p.port.toString(), num = true) { p.port = it.toIntOrNull() ?: 0 }
                field("스트림 ID", p.streamId, hint = "live · 여러 대면 #!::r=cam1,m=publish") { p.streamId = it }
                seg("지연", listOf("0", "120", "250", "500", "1000", "2000"), listOf("자동", "120", "250", "500", "1000", "2000"), p.latency.toString()) { p.latency = it.toInt(); true }
                probeRow()
                note("Caller = 휴대폰이 PC 로 접속 · PC(OBS 등)는 Listener 로 열어 두기")
                field("암호", p.passphrase, secret = true, hint = "10자 이상 · 비우면 끔") { p.passphrase = it }
                pcAddr()
            }
            "SRTLA" -> {
                note("SRT 묶음 = SRTLA · 여러 회선으로 나눠 보내는 Caller")
                field("받는 서버 주소", p.host, hint = "회사 공인 PC 주소") { p.host = it }
                field("포트", p.port.toString(), num = true) { p.port = it.toIntOrNull() ?: 0 }
                field("스트림 ID", p.streamId, hint = "live") { p.streamId = it }
                seg("지연", listOf("1000", "2000", "3000", "4000"), listOf("1000", "2000", "3000", "4000"), (if (p.latency == 0) 2000 else p.latency).toString()) { p.latency = it.toInt(); true }
                field("암호", p.passphrase, secret = true, hint = "10자 이상 · 비우면 끔") { p.passphrase = it }
                head("쓸 회선")
                fun lk(c: Char, name: String) = switch(name, c in p.links) { on -> p.links = if (on) (p.links + c).toSet().joinToString("") else p.links.replace(c.toString(), "") }
                lk('C', "모바일 (LTE·5G)"); lk('W', "Wi-Fi (다른 폰 핫스팟 등)"); lk('E', "USB 연결 · 유선 랜")
                note("2개 이상 켜면 나눠 보내요 · 받는 곳은 SRTLA 수신기 (설명서 · 도구\\srtla_수신기.py)")
            }
            "YOUTUBE" -> {
                switch("구글 계정으로 바로 (방송 자동으로 만듦)", p.ytAuto) { p.ytAuto = it; post { build() } }
                if (p.ytAuto) {
                    field("방송 제목", p.ytTitle, hint = "예: 현장 생중계") { p.ytTitle = it }
                    seg("공개", listOf("public", "unlisted", "private"), listOf("공개", "일부 공개", "비공개"), p.ytPrivacy) { p.ytPrivacy = it; true }
                    note("송출 시작 → 구글 로그인 → 바로 라이브 · 멈추면 방송 끝")
                } else field("스트림 키", p.ytKey, secret = true, hint = "유튜브 스튜디오에서 복사") { p.ytKey = it }
            }
            "RTMP" -> field("주소", p.url, hint = "rtmp://서버/app/키") { p.url = it }
            "RTSP" -> field("주소", p.url, hint = "rtsp://서버:8554/live") { p.url = it }
            "UDP" -> field("주소", p.url, hint = "udp://192.168.0.10:5000") { p.url = it }
            "SRTL" -> {
                field("휴대폰 포트", p.port.toString(), num = true) { p.port = it.toIntOrNull() ?: 0 }
                seg("지연", listOf("120", "250", "500", "1000", "2000"), listOf("120", "250", "500", "1000", "2000"), (if (p.latency == 0) 500 else p.latency).toString()) { p.latency = it.toInt(); true }
                field("암호", p.passphrase, secret = true, hint = "10자 이상 · 비우면 끔") { p.passphrase = it }
                pcAddr()
            }
            "WHIP" -> {
                field("WHIP 주소", p.url, hint = "https://서버/whip/방이름") { p.url = it }
                note("WebRTC · 소리는 Opus · 다른 곳과 동시 송출 안 됨")
            }
        }
        alsoChips()
    }

    private fun gVideo() {
        seg("화면", listOf("USB", "CAM"), listOf("USB 캡처", "휴대폰 카메라"), p.source) { p.source = it; true }
        seg("해상도", listOf("720", "1080", "1440", "2160"), listOf("720p", "1080p", "1440p", "4K"), p.res.toString()) { p.res = it.toInt(); build(); true }
        seg("프레임", listOf("24", "25", "30", "50", "60"), listOf("24", "25", "30", "50", "60"), p.fps.toString()) { p.fps = it.toInt(); build(); true }
        seg("코덱", listOf("H265", "H264"), listOf("H.265", "H.264"), p.codec) { p.codec = it; build(); true }
        note(capability())
        bitrate()
        speedRow()
        switch("망 나빠지면 자동 낮춤", p.adaptive) { p.adaptive = it }
        seg("키프레임", listOf("1", "2", "3", "4"), listOf("1초", "2초", "3초", "4초"), p.gop.toInt().toString()) { p.gop = it.toFloat(); true }
        switch("10비트 (H.265, 되는 기기만)", p.tenBit) { p.tenBit = it }
    }

    private fun gAudio() {
        seg("입력", listOf("USB", "MIC", "NONE"), listOf("캡처 장치", "휴대폰 마이크", "끔"), p.audio) { p.audio = it; true }
        seg("품질", listOf("128", "192", "256", "320"), listOf("128", "192", "256", "320k"), p.audioK.toString()) { p.audioK = it.toInt(); true }
        seg("샘플", listOf("44100", "48000"), listOf("44.1k", "48k"), p.sampleRate.toString()) { p.sampleRate = it.toInt(); true }
        seg("키우기", listOf("-6", "0", "6", "12"), listOf("-6", "0", "+6", "+12dB"), p.gainDb.toString()) { p.gainDb = it.toInt(); true }
    }

    private fun gRecord() {
        switch("휴대폰에도 녹화", p.record) { p.record = it }
        note("송출을 시작하면 함께 녹화하고, 갤러리에 저장해요")
        row(chip("갤러리 열기", false) {
            runCatching {
                context.startActivity(android.content.Intent.makeMainSelectorActivity(android.content.Intent.ACTION_MAIN, android.content.Intent.CATEGORY_APP_GALLERY)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { toast("갤러리 앱을 직접 열어 주세요") }
        }, 14)
    }

    private fun gSafe() {
        switch("끊기면 자동 다시 연결", p.reconnect) { p.reconnect = it }
        switch("송출 중 방해 금지 (전화·알림 막기)", p.dnd) { p.dnd = it }
        switch("송출 중 화면 고정 (실수로 끄기 막기)", p.pin) { p.pin = it }
    }

    private fun gText() {
        switch("시계 (오른쪽 위)", p.clock) { p.clock = it }
        field("자막 (왼쪽 아래)", p.caption, hint = "예: 현장에서") { p.caption = it }
        val lg = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, context.dp(6), 0, context.dp(6)) }
        lg.addView(context.text(if (p.logo.isBlank()) "로고 없음" else "로고 있음 (왼쪽 위)", 13f), lp(0, WC, 1f))
        lg.addView(chip("고르기", false) { pickLogo() })
        if (p.logo.isNotBlank()) lg.addView(chip("빼기", false) { p.logo = ""; build() })
        body.addView(lg, lp(MP, WC))
    }

    private fun gMore() {
        head("QR 로 설정 나누기")
        val qr = LinearLayout(context).apply { setPadding(0, context.dp(4), 0, context.dp(4)) }
        qr.addView(chip("이 보낼 곳 QR", false) { showQr(listOf(p)) })
        qr.addView(chip("전부 QR", false) { showQr(store.list) })
        qr.addView(chip("QR 읽기", false) { scanQr() })
        body.addView(qr, lp(MP, WC))
        note("QR 에는 주소·키·암호가 들어 있어요")

        head("배터리 절약")
        seg("켜는 때", listOf("0", "20", "15", "10"), listOf("끔", "20%", "15%", "10%"), p.saveAt.toString()) { p.saveAt = it.toInt(); true }
        note("비트레이트 40%로 · 화면 어둡게")
        switch("해상도도 720p30 으로 (2초 끊김)", p.saveRes) { p.saveRes = it }
        head("앱 업데이트")
        val up = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, context.dp(4), 0, context.dp(4)) }
        up.addView(context.text("지금 v${BuildConfig.VERSION_NAME}", 13f), lp(0, WC, 1f))
        up.addView(chip("업데이트 확인", true) { if (isLive()) toast("송출 중에는 안 돼요") else checkUpdate() })
        body.addView(up, lp(MP, WC))
        body.addView(context.text("SRT 송출기 v${BuildConfig.VERSION_NAME}", 11.5f, C.SUB).apply { setPadding(0, context.dp(22), 0, 0) })
    }

    private var bitrateBox: View? = null
    private fun disableAllExceptBitrate() {
        fun walk(v: View) {
            if (v === bitrateBox) return
            if (v is LinearLayout || v is HorizontalScrollView) { (v as android.view.ViewGroup).let { g -> for (i in 0 until g.childCount) walk(g.getChildAt(i)) }; return }
            if (v.hasOnClickListeners() || v is EditText) { v.isEnabled = false; v.alpha = 0.4f }
        }
        for (i in 0 until body.childCount) walk(body.getChildAt(i))
    }

    // ---------- 비트레이트: 막대 + −/＋ + 직접 넣기 + 추천 ----------
    private fun recommend(): Int {
        val base = when (p.res) { 2160 -> 45000; 1440 -> 24000; 1080 -> 12000; else -> 6000 }
        val f = if (p.fps >= 50) 1.5 else 1.0
        val c = if (p.codec == "H264") 1.6 else 1.0
        val yt = if (p.proto == "YOUTUBE") 0.8 else 1.0
        return ((base * f * c * yt) / 500).toInt() * 500
    }

    private fun bitrate() {
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, context.dp(8), 0, context.dp(4)) }
        bitrateBox = box
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val value = context.text("", 22f, C.TXT, F.bold)
        val unit = context.text(" Mbps", 13f, C.SUB)
        val rec = recommend()
        val recBtn = context.text("추천 ${fmt(rec)}", 12f, C.ACC, F.semi).apply {
            background = round(0x263296FA, context.fdp(7)); setPadding(context.dp(9), context.dp(5), context.dp(9), context.dp(5))
        }
        top.addView(context.text("비트레이트  ", 13f, C.SUB)); top.addView(value); top.addView(unit); top.addView(View(context), lp(0, 1, 1f)); top.addView(recBtn)
        box.addView(top)
        val bar = SeekBar(context).apply { max = 299; progressTintList = android.content.res.ColorStateList.valueOf(C.ACC); thumbTintList = progressTintList }
        val ctl = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        fun btn(t: String, d: Int) = context.text(t, 18f, C.TXT, F.bold).apply {
            gravity = Gravity.CENTER; background = round(C.PANEL2, context.fdp(9))
            setOnClickListener { set(p.bitrateK + d, value, bar) }
        }
        ctl.addView(btn("−", -500), lp(context.dp(40), context.dp(34)))
        ctl.addView(bar, lp(0, WC, 1f))
        ctl.addView(btn("＋", 500), lp(context.dp(40), context.dp(34)))
        box.addView(ctl, lp(MP, WC).apply { topMargin = context.dp(6) })
        val edit = EditText(context).apply {
            hint = "직접 (kbps)"; setHintTextColor(C.SUB); setTextColor(C.TXT); textSize = 13f; typeface = F.reg
            inputType = InputType.TYPE_CLASS_NUMBER; background = round(C.PANEL2, context.fdp(8)); setPadding(context.dp(10), context.dp(7), context.dp(10), context.dp(7))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { v, _, _ -> v.text.toString().toIntOrNull()?.let { set(it, value, bar) }; false }
        }
        box.addView(edit, lp(context.dp(140), WC).apply { topMargin = context.dp(6) })
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, pr: Int, user: Boolean) { if (user) set((pr + 1) * 500, value, null) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { if (isLive()) onLiveBitrate(p.bitrateK) }
        })
        recBtn.setOnClickListener { set(rec, value, bar) }
        set(p.bitrateK, value, bar, quiet = true)
        body.addView(box)
    }

    private fun set(kbps: Int, value: TextView, bar: SeekBar?, quiet: Boolean = false) {
        p.bitrateK = kbps.coerceIn(500, 150_000)
        value.text = fmt(p.bitrateK).removeSuffix(" Mbps")
        bar?.progress = p.bitrateK / 500 - 1
        if (!quiet && bar != null && isLive()) onLiveBitrate(p.bitrateK)
    }

    private fun fmt(k: Int) = if (k % 1000 == 0) "${k / 1000} Mbps" else "%.1f Mbps".format(k / 1000f)

    /** 이 휴대폰 인코더 최대 비트레이트 (kbps) */
    private fun encMaxK(mime: String): Int = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && mime in it.supportedTypes }
        .maxOfOrNull { runCatching { it.getCapabilitiesForType(mime).videoCapabilities.bitrateRange.upper / 1000 }.getOrDefault(0) } ?: 0

    /** 이 휴대폰 인코더가 지금 설정을 감당하는지 */
    private fun capability(): String {
        val mime = if (p.codec == "H264") "video/avc" else "video/hevc"
        var size = false; var br = 0
        for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
            if (!info.isEncoder || mime !in info.supportedTypes) continue
            val vc = info.getCapabilitiesForType(mime).videoCapabilities ?: continue
            if (runCatching { vc.areSizeAndRateSupported(p.width, p.height, p.fps.toDouble()) }.getOrDefault(false)) size = true
            br = maxOf(br, vc.bitrateRange.upper)
        }
        val name = "${p.resLabel} ${p.fps}p ${if (p.codec == "H264") "H.264" else "H.265"}"
        return if (size) "✓ 이 휴대폰: $name 가능 · 최대 ${br / 1_000_000} Mbps" else "✕ 이 휴대폰은 $name 를 못 할 수 있어요"
    }

    // ---------- 업로드 재기 → 추천 ----------
    private fun speedRow() {
        val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, context.dp(4), 0, context.dp(4)) }
        val res = context.text("현장 업로드를 재서 화질을 골라 드려요", 12f, C.SUB)
        val btn = context.text("업로드 재기", 12f, C.ACC, F.semi).apply {
            background = round(0x263296FA, context.fdp(7)); setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(6))
        }
        val use = context.text("적용", 12f, C.TXT, F.semi).apply {
            background = round(0xFF3296FA.toInt(), context.fdp(7)); setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(6)); visibility = GONE
        }
        btn.setOnClickListener {
            res.text = "재는 중… (약 5초)"; res.setTextColor(C.SUB); use.visibility = GONE
            kotlin.concurrent.thread {
                val m = SpeedTest.measure()
                post {
                    if (m.upMbps <= 0f) { res.text = m.text; res.setTextColor(C.LIVE); return@post }
                    // 이 휴대폰 인코더 한도 안으로
                    val cap = encMaxK(if (m.codec == "H264") "video/avc" else "video/hevc")
                    val k = if (cap > 0) minOf(m.kbps, cap / 250 * 250) else m.kbps
                    val rl = if (m.res == 2160) "4K" else "${m.res}p"
                    res.text = "업로드 %.1f Mbps\n추천 %s%d %s · %.1f Mbps".format(m.upMbps, rl, m.fps, if (m.codec == "H264") "H.264" else "H.265", k / 1000f)
                    res.setTextColor(C.TXT)
                    use.visibility = VISIBLE
                    use.setOnClickListener { p.res = m.res; p.fps = m.fps; p.codec = m.codec; p.bitrateK = k; p.gop = 1f; build(); toast("추천대로 바꿨어요") }
                }
            }
        }
        r.addView(res, lp(0, WC, 1f)); r.addView(use, lp(WC, WC).apply { rightMargin = context.dp(6) }); r.addView(btn)
        body.addView(r, lp(MP, WC))
    }

    // ---------- PC 에 넣을 주소 (OBS·FFmpeg 는 µs, vMix 는 ms) ----------
    private fun pcAddr() {
        val lat = if (p.latency > 0) p.latency else 500
        val pw = if (p.passphrase.length in 10..79) "&passphrase=${p.passphrase}" else ""
        val obs = if (p.proto == "SRTL") "srt://${localIp()}:${p.port}?mode=caller&latency=${lat * 1000}$pw"
                  else "srt://0.0.0.0:${p.port}?mode=listener&latency=${lat * 1000}$pw"
        val vmix = if (p.proto == "SRTL") "vMix: Caller · ${localIp()} · 포트 ${p.port} · 지연 ${lat}ms"
                   else "vMix: Listener · 포트 ${p.port} · 지연 ${lat}ms"
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; background = round(0xFF1C1D20.toInt(), context.fdp(9))
            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
        }
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(context.text("PC 에 넣을 주소", 12f, C.SUB, F.semi), lp(0, WC, 1f))
        top.addView(context.text("복사", 12f, C.ACC, F.semi).apply {
            setPadding(context.dp(8), context.dp(2), 0, context.dp(2))
            setOnClickListener {
                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("srt", obs)); toast("복사했어요")
            }
        })
        box.addView(top)
        box.addView(context.text("OBS·FFmpeg  $obs", 12f, C.TXT).apply { setTextIsSelectable(true) }, lp(MP, WC).apply { topMargin = context.dp(4) })
        box.addView(context.text(vmix, 12f, C.TXT), lp(MP, WC).apply { topMargin = context.dp(3) })
        body.addView(box, lp(MP, WC).apply { topMargin = context.dp(6) })
    }

    // ---------- 같이 보내기 (다른 보낼 곳을 동시에) ----------
    private fun alsoChips() {
        val others = store.list.filter { it !== p }
        if (others.isEmpty()) return
        body.addView(context.text("같이 보내기", 13f), lp(MP, WC).apply { topMargin = context.dp(10) })
        val sc = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val line = LinearLayout(context)
        others.forEach { o ->
            val on = o.name in p.alsoList
            line.addView(chip((if (on) "✓ " else "") + o.name, on) {
                val set = p.alsoList.toMutableList()
                if (on) set.remove(o.name) else set.add(o.name)
                p.also = set.joinToString("\n"); build()
            })
        }
        sc.addView(line)
        body.addView(sc, lp(MP, WC).apply { topMargin = context.dp(4) })
        note("화질은 이 보낼 곳 설정을 따라요")
    }

    private fun localIp(): String = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }?.hostAddress
    }.getOrNull() ?: "휴대폰IP"

    // ---------- QR 보이기 ----------
    private fun showQr(list: List<Preset>) {
        val size = context.dp(300)
        val img = android.widget.ImageView(context).apply { setImageBitmap(Share.qr(Share.export(list), size)); background = round(Color.WHITE, context.fdp(12)); setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10)) }
        val box = FrameLayout(context).apply {
            setBackgroundColor(0xDD000000.toInt()); isClickable = true
            addView(img, LayoutParams(size + context.dp(20), size + context.dp(20), Gravity.CENTER))
            addView(context.text("다른 휴대폰에서 설정 > QR 읽기 · 눌러서 닫기", 13f, C.TXT, F.semi), LayoutParams(WC, WC, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = context.dp(16) })
        }
        box.setOnClickListener { removeView(box) }
        addView(box, LayoutParams(MP, MP))
    }

    // ---------- 망 재기 ----------
    private fun probeRow() {
        val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, context.dp(4), 0, context.dp(4)) }
        val res = context.text("자동: 송출 전에 핑을 재서 정해요", 12f, C.SUB)
        val btn = context.text("지금 재기", 12f, C.ACC, F.semi).apply {
            background = round(0x263296FA, context.fdp(7)); setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(6))
        }
        btn.setOnClickListener {
            if (p.host.isBlank()) { toast("받는 PC 주소를 넣어 주세요"); return@setOnClickListener }
            res.text = "재는 중…"; res.setTextColor(C.SUB)
            val host = p.host.trim(); val port = p.port
            kotlin.concurrent.thread {
                val m = NetProbe.measure(host, port)
                post { res.text = m.text; res.setTextColor(if (m.rttMs < 0) C.LIVE else C.TXT) }
            }
        }
        r.addView(res, lp(0, WC, 1f)); r.addView(btn)
        body.addView(r, lp(MP, WC))
    }

    // ---------- 보낼 곳 목록 ----------
    private fun presetChips() {
        val sc = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val line = LinearLayout(context)
        store.list.forEachIndexed { i, pr ->
            line.addView(chip(pr.name.ifBlank { "이름 없음" }, i == store.current) { store.current = i; build() })
        }
        line.addView(chip("＋ 새로", false) {
            store.list += store.preset.copy(name = "보낼 곳 ${store.list.size + 1}"); store.current = store.list.size - 1; build()
        })
        if (store.list.size > 1) line.addView(chip("지우기", false) {
            store.list.removeAt(store.current); store.current = 0; build()
        })
        sc.addView(line)
        body.addView(sc, lp(MP, WC).apply { topMargin = context.dp(4); bottomMargin = context.dp(4) })
    }

    private fun chip(t: String, on: Boolean, click: () -> Unit) = context.text(t, 12.5f, if (on) C.TXT else C.SUB, F.semi).apply {
        background = round(if (on) 0xFF3296FA.toInt() else C.PANEL2, context.fdp(8))
        setPadding(context.dp(11), context.dp(7), context.dp(11), context.dp(7))
        layoutParams = lp(WC, WC).apply { rightMargin = context.dp(6) }
        setOnClickListener { click() }
    }

    // ---------- 줄 모양 ----------
    private fun row(v: View, top: Int = 6) = body.addView(v, lp(WC, WC).apply { topMargin = context.dp(top) })
    private fun head(t: String) = body.addView(context.text(t, 12f, C.ACC, F.bold), lp(MP, WC).apply { topMargin = context.dp(20); bottomMargin = context.dp(2) })
    private fun note(t: String) = body.addView(context.text(t, 12f, C.SUB), lp(MP, WC).apply { topMargin = context.dp(6) })
    private fun toast(t: String) = Toast.makeText(context, t, Toast.LENGTH_SHORT).show()

    private fun seg(label: String, keys: List<String>, names: List<String>, cur: String, pick: (String) -> Boolean) {
        val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, context.dp(7), 0, context.dp(7)) }
        r.addView(context.text(label, 13f), lp(context.dp(70), WC))
        if (label.isEmpty()) r.setPadding(0, 0, 0, context.dp(7))
        val s = LinearLayout(context).apply { background = round(0xFF1C1D20.toInt(), context.fdp(9)); setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(2)) }
        val items = mutableListOf<TextView>()
        keys.forEachIndexed { i, k ->
            val t = context.text(names[i], 12f, C.SUB, F.semi).apply {
                gravity = Gravity.CENTER; setPadding(context.dp(4), context.dp(6), context.dp(4), context.dp(6))
                isSingleLine = true
            }
            fun look(on: Boolean) { t.setTextColor(if (on) C.TXT else C.SUB); t.background = if (on) round(0xFF3296FA.toInt(), context.fdp(7)) else null }
            look(k == cur)
            t.setOnClickListener { if (pick(k)) items.forEachIndexed { j, o -> o.setTextColor(if (j == i) C.TXT else C.SUB); o.background = if (j == i) round(0xFF3296FA.toInt(), context.fdp(7)) else null } }
            items += t
            s.addView(t, lp(0, WC, 1f))
        }
        r.addView(s, lp(0, WC, 1f))
        body.addView(r, lp(MP, WC))
    }

    private fun switch(label: String, on: Boolean, set: (Boolean) -> Unit) {
        val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, context.dp(9), 0, context.dp(9)) }
        r.addView(context.text(label, 13f), lp(0, WC, 1f))
        val tg = View(context)
        var state = on
        fun look() { tg.background = round(if (state) C.ACC else C.IDLE_BTN, context.fdp(11)) }
        val knob = View(context).apply { background = round(Color.WHITE, context.fdp(8)) }
        val box = FrameLayout(context).apply { addView(tg, LayoutParams(MP, MP)); addView(knob, LayoutParams(context.dp(16), context.dp(16), Gravity.CENTER_VERTICAL)) }
        fun move() { knob.translationX = context.fdp(if (state) 19 else 3); look() }
        move()
        r.setOnClickListener { state = !state; set(state); move() }
        r.addView(box, lp(context.dp(38), context.dp(22)))
        body.addView(r, lp(MP, WC))
    }

    private fun field(label: String, value: String, num: Boolean = false, secret: Boolean = false, hint: String = "", set: (String) -> Unit) {
        val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, context.dp(5), 0, context.dp(5)) }
        r.addView(context.text(label, 13f), lp(context.dp(120), WC))
        val e = EditText(context).apply {
            setText(value); this.hint = hint; setHintTextColor(0xFF59617A.toInt()); setTextColor(C.TXT); textSize = 13f; typeface = F.reg
            isSingleLine = true
            inputType = when { num -> InputType.TYPE_CLASS_NUMBER; secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
            background = round(C.PANEL2, context.fdp(8)); setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { set(s.toString()) }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        r.addView(e, lp(0, WC, 1f))
        body.addView(r, lp(MP, WC))
    }
}
