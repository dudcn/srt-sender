package kr.chmbc.srtcast

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** 보낼 곳 한 개 (이름 · 방법 · 주소 · 화질). 휴대폰 안에 여러 개 저장. */
data class Preset(
    var name: String = "PC OBS",
    var proto: String = "SRT",          // SRT(보내기) · SRTL(기다리기) · RTMP · RTSP · UDP · YOUTUBE · WHIP(웹RTC)
    var host: String = "",
    var port: Int = 9000,
    var streamId: String = "live",
    var passphrase: String = "",       // SRT 암호 10~79자 (비우면 끔)
    var latency: Int = 0,              // SRT 지연(ms), 0 = 자동 (송출 전에 망을 재서 정함)
    var url: String = "",              // RTMP·RTSP·UDP 전체 주소
    var ytKey: String = "",            // 유튜브 스트림 키
    var source: String = "USB",        // USB 캡처 장치 · CAM 휴대폰 카메라
    var res: Int = 1080,               // 720 · 1080 · 1440 · 2160
    var fps: Int = 60,
    var bitrateK: Int = 20000,         // 영상 kbps
    var adaptive: Boolean = true,      // 망 나빠지면 자동 낮춤
    var codec: String = "H265",
    var gop: Float = 1f,               // 키프레임 간격(초)
    var tenBit: Boolean = false,
    var audio: String = "USB",         // USB 캡처 장치 소리 · MIC 휴대폰 마이크 · NONE
    var audioK: Int = 192,
    var sampleRate: Int = 48000,
    var gainDb: Int = 0,
    var record: Boolean = true,        // 송출하면서 휴대폰에도 녹화
    var reconnect: Boolean = true,
    var dnd: Boolean = true,           // 송출 중 방해 금지
    var pin: Boolean = false,          // 송출 중 화면 고정 (앱 목록·홈 막기)
    var saveAt: Int = 15,              // 배터리 이만큼(%) 남으면 절약 모드 (0 = 끔)
    var saveRes: Boolean = false,      // 절약 때 해상도도 720p30 으로 (잠깐 끊김)
    var also: String = "",             // 같이 보낼 다른 보낼 곳 이름들 (줄바꿈으로 구분)
    var clock: Boolean = false,        // 화면에 시계
    var caption: String = "",          // 화면 아래 자막
    var logo: String = "",             // 로고 그림 파일 (휴대폰 안)
    var ytAuto: Boolean = true,        // 유튜브: 구글 로그인으로 방송을 자동으로 만듦 (끄면 스트림 키 직접)
    var ytTitle: String = "",
    var ytPrivacy: String = "unlisted", // public · unlisted(일부 공개) · private
    var links: String = "CWE",         // SRT 묶음: 쓸 회선 C 모바일 · W Wi-Fi · E USB·랜
) {
    val width get() = res * 16 / 9
    val height get() = res
    val resLabel get() = when (res) { 2160 -> "4K"; 1440 -> "1440p"; else -> "${res}p" }
    val protoLabel get() = when (proto) { "YOUTUBE" -> "유튜브"; "SRT" -> "SRT Caller"; "SRTL" -> "SRT Listener"; "SRTLA" -> "SRT 묶음"; "WHIP" -> "WebRTC"; else -> proto }
    val alsoList get() = also.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    /** 송출 부품에 넘길 방식 */
    val kind get() = when (proto) { "YOUTUBE" -> "RTMP"; "SRTL" -> "UDP"; "SRTLA" -> "SRT"; else -> proto }

    fun endpoint(lat: Int = if (latency > 0) latency else 500): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return when (proto) {
            "SRT" -> buildString {
                append("srt://").append(host.trim()).append(':').append(port)
                append("?streamid=").append(enc(streamId.ifBlank { "live" }))
                append("&latency=").append(lat)
                if (passphrase.length in 10..79) append("&passphrase=").append(enc(passphrase)).append("&pbkeylen=32")
            }
            "YOUTUBE" -> ytKey.trim().let { if ("://" in it) it else "rtmp://a.rtmp.youtube.com/live2/$it" }
            else -> url.trim()
        }
    }

    /** 보내기 전에 빠진 것 찾기. 없으면 null. */
    fun problem(): String? = when (proto) {
        "SRT", "SRTLA" -> when {
            host.isBlank() -> "받는 PC 주소를 넣어 주세요"
            proto == "SRTLA" && links.none { it in "CWE" } -> "회선을 하나 이상 켜 주세요"
            port !in 1..65535 -> "포트 번호가 이상해요"
            passphrase.isNotEmpty() && passphrase.length !in 10..79 -> "암호는 10~79자여야 해요"
            else -> null
        }
        "YOUTUBE" -> if (!ytAuto && ytKey.isBlank()) "유튜브 스트림 키를 넣어 주세요" else null
        "RTMP" -> if (!url.trim().startsWith("rtmp", true)) "rtmp:// 로 시작하는 주소를 넣어 주세요" else null
        "RTSP" -> if (!url.trim().startsWith("rtsp", true)) "rtsp:// 로 시작하는 주소를 넣어 주세요" else null
        "UDP" -> if (!url.trim().startsWith("udp", true)) "udp:// 로 시작하는 주소를 넣어 주세요" else null
        "SRTL" -> if (port !in 1024..65535) "포트는 1024~65535" else if (passphrase.isNotEmpty() && passphrase.length !in 10..79) "암호는 10~79자여야 해요" else null
        "WHIP" -> if (!url.trim().startsWith("http", true)) "http(s):// 로 시작하는 WHIP 주소를 넣어 주세요" else null
        else -> "보내는 방법을 골라 주세요"
    }

    fun toJson() = JSONObject().apply {
        put("name", name); put("proto", proto); put("host", host); put("port", port); put("streamId", streamId)
        put("passphrase", passphrase); put("latency", latency); put("url", url); put("ytKey", ytKey); put("source", source)
        put("res", res); put("fps", fps); put("bitrateK", bitrateK); put("adaptive", adaptive); put("codec", codec)
        put("gop", gop.toDouble()); put("tenBit", tenBit); put("audio", audio); put("audioK", audioK)
        put("sampleRate", sampleRate); put("gainDb", gainDb); put("record", record); put("reconnect", reconnect); put("dnd", dnd); put("pin", pin); put("saveAt", saveAt); put("saveRes", saveRes)
        put("also", also); put("clock", clock); put("caption", caption); put("logo", logo)
        put("ytAuto", ytAuto); put("ytTitle", ytTitle); put("ytPrivacy", ytPrivacy); put("links", links)
    }

    companion object {
        fun fromJson(o: JSONObject) = Preset().apply {
            name = o.optString("name", name); proto = o.optString("proto", proto); host = o.optString("host")
            port = o.optInt("port", port); streamId = o.optString("streamId", streamId); passphrase = o.optString("passphrase")
            latency = o.optInt("latency", latency); url = o.optString("url"); ytKey = o.optString("ytKey")
            source = o.optString("source", source); res = o.optInt("res", res); fps = o.optInt("fps", fps)
            bitrateK = o.optInt("bitrateK", bitrateK); adaptive = o.optBoolean("adaptive", adaptive)
            codec = o.optString("codec", codec); gop = o.optDouble("gop", 1.0).toFloat(); tenBit = o.optBoolean("tenBit")
            audio = o.optString("audio", audio); audioK = o.optInt("audioK", audioK); sampleRate = o.optInt("sampleRate", sampleRate)
            gainDb = o.optInt("gainDb"); record = o.optBoolean("record", record); reconnect = o.optBoolean("reconnect", reconnect); dnd = o.optBoolean("dnd", dnd); pin = o.optBoolean("pin", pin); saveAt = o.optInt("saveAt", saveAt); saveRes = o.optBoolean("saveRes", saveRes)
            also = o.optString("also"); clock = o.optBoolean("clock"); caption = o.optString("caption"); logo = o.optString("logo")
            ytAuto = o.optBoolean("ytAuto", ytAuto); ytTitle = o.optString("ytTitle"); ytPrivacy = o.optString("ytPrivacy", ytPrivacy); links = o.optString("links", links)
        }
    }
}

/** 보낼 곳 목록 저장 (휴대폰 안, 앱 전용). */
class PresetStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("presets", Context.MODE_PRIVATE)
    val list = mutableListOf<Preset>()
    var current = 0

    init {
        runCatching {
            val a = JSONArray(sp.getString("list", "[]"))
            for (i in 0 until a.length()) list += Preset.fromJson(a.getJSONObject(i))
        }
        if (list.isEmpty()) list += Preset()
        current = sp.getInt("current", 0).coerceIn(0, list.size - 1)
    }

    val preset get() = list[current]

    fun save() {
        val a = JSONArray(); list.forEach { a.put(it.toJson()) }
        sp.edit().putString("list", a.toString()).putInt("current", current).apply()
    }
}
