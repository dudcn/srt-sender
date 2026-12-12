package kr.chmbc.srtcast

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Base64
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 자동 업데이트: 관리자가 영크 자료 탭에 'SRT송출기_<번호>.apk' 를 올리면
 * 앱을 켤 때 알아보고, 누르면 받아서 설치 창을 띄움. 송출 중에는 묻지 않음.
 */
object Updater {
    data class Info(val code: Int, val size: Int)

    /** 새 버전이 있으면 정보, 없거나 못 물으면 null (뒤에서 부를 것) */
    fun check(): Info? = runCatching {
        val r = post(JSONObject().put("action", "srtVersion"), 20000)
        val code = r.optInt("code")
        if (r.optBoolean("ok") && code > BuildConfig.VERSION_CODE) Info(code, r.optInt("size")) else null
    }.getOrNull()

    /** 받아서 설치 (뒤에서 부를 것). 실패하면 이유 */
    fun install(ctx: Context): String? = runCatching {
        val r = post(JSONObject().put("action", "srtFile"), 240000)
        if (!r.optBoolean("ok")) return r.optString("msg", "받지 못했어요")
        val apk = Base64.decode(r.getString("data"), Base64.DEFAULT)
        if (apk.isEmpty() || apk.size != r.getInt("size")) return "파일을 다 받지 못했어요"
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("app.apk", 0, apk.size.toLong()).use { o -> o.write(apk); s.fsync(o) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags).intentSender)
        }
        null
    }.getOrElse { it.message ?: "받지 못했어요" }

    /** Apps Script 는 한 번 다른 주소로 넘겨서 답을 줌 (넘어간 곳은 GET) */
    private fun post(req: JSONObject, timeout: Int): JSONObject {
        if (BuildConfig.API_URL.isEmpty()) error("업데이트 주소가 없어요")
        var url = URL(BuildConfig.API_URL)
        var body: ByteArray? = req.toString().toByteArray()
        repeat(5) {
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = timeout; c.instanceFollowRedirects = false
            body?.let { b ->
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "text/plain;charset=utf-8")
                c.outputStream.use { it.write(b) }
            }
            val code = c.responseCode
            if (code in 300..399) { url = URL(url, c.getHeaderField("Location")); body = null; c.disconnect(); return@repeat }
            val text = (if (code < 400) c.inputStream else c.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
            c.disconnect()
            return JSONObject(text)
        }
        error("서버가 답하지 않아요")
    }
}

/** 설치 결과: 확인이 필요하면 확인 창을 열고, 실패하면 알려 줌 */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(ctx, "설치를 취소했어요", Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(ctx, "설치 못 함 · " + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""), Toast.LENGTH_LONG).show()
        }
    }
}
