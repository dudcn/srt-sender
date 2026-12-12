package kr.chmbc.srtcast

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 유튜브 바로 송출: 구글 계정으로 로그인 → 방송을 만들고 송출 주소를 받아 옴.
 * 방송은 '자동 시작 · 자동 끝' 이라 송출을 시작하면 바로 라이브, 멈추면 끝남.
 * 받는 주소(스트림)는 한 번 만들어 계속 다시 씀.
 */
object YouTube {
    const val SCOPE = "https://www.googleapis.com/auth/youtube"
    private const val API = "https://www.googleapis.com/youtube/v3/"

    data class Live(val rtmpBase: String, val key: String, val broadcastId: String) {
        val watch get() = "https://youtu.be/$broadcastId"
    }

    /** 방송 만들기 (뒤에서 부를 것). 실패하면 예외 (이유는 쉬운 말로) */
    fun prepare(ctx: Context, token: String, title: String, privacy: String, res: Int, fps: Int): Live {
        val sp = ctx.getSharedPreferences("yt", Context.MODE_PRIVATE)
        // 1) 받는 주소: 저장해 둔 것이 아직 있으면 다시 씀
        var stream: JSONObject? = sp.getString("streamId", null)?.let { id ->
            runCatching { call(token, "GET", "liveStreams?part=cdn&id=$id").getJSONArray("items").optJSONObject(0) }.getOrNull()
        }
        if (stream == null) {
            stream = call(token, "POST", "liveStreams?part=snippet,cdn,contentDetails", JSONObject()
                .put("snippet", JSONObject().put("title", "SRT 송출기"))
                .put("cdn", JSONObject().put("ingestionType", "rtmp").put("resolution", "variable").put("frameRate", "variable"))
                .put("contentDetails", JSONObject().put("isReusable", true)))
            sp.edit().putString("streamId", stream.getString("id")).apply()
        }
        val ing = stream.getJSONObject("cdn").getJSONObject("ingestionInfo")
        // 2) 방송: 지금 시작 · 자동 시작/끝 · 지연 낮게 (1440p 넘으면 보통)
        val now = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val b = call(token, "POST", "liveBroadcasts?part=snippet,status,contentDetails", JSONObject()
            .put("snippet", JSONObject().put("title", title.ifBlank { "현장 생중계" }.take(100)).put("scheduledStartTime", now))
            .put("status", JSONObject().put("privacyStatus", privacy).put("selfDeclaredMadeForKids", false))
            .put("contentDetails", JSONObject().put("enableAutoStart", true).put("enableAutoStop", true)
                .put("latencyPreference", if (res > 1080) "normal" else "low")))
        val bid = b.getString("id")
        // 3) 방송과 받는 주소를 이음
        call(token, "POST", "liveBroadcasts/bind?part=id&id=$bid&streamId=${stream.getString("id")}")
        return Live(ing.getString("ingestionAddress"), ing.getString("streamName"), bid)
    }

    private fun call(token: String, method: String, path: String, body: JSONObject? = null): JSONObject {
        val c = URL(API + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (method == "POST") {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write((body ?: JSONObject()).toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        c.disconnect()
        if (code >= 400) throw IllegalStateException(korean(code, text))
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    private fun korean(code: Int, text: String): String {
        val reason = runCatching { JSONObject(text).getJSONObject("error").getJSONArray("errors").getJSONObject(0).getString("reason") }.getOrDefault("")
        return when {
            reason == "liveStreamingNotEnabled" || reason == "insufficientLivePermissions" -> "이 채널은 아직 라이브가 안 켜져 있어요 (유튜브 스튜디오에서 켜고 하루 기다림)"
            reason == "userRequestsExceedRateLimit" || reason == "quotaExceeded" -> "유튜브 사용량 한도 · 잠시 뒤에"
            code == 401 -> "로그인이 풀렸어요 · 다시 시작해 주세요"
            code == 403 -> "권한이 없어요 ($reason)"
            else -> "유튜브 오류 $code $reason"
        }
    }
}
