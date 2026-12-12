package kr.chmbc.srtcast

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import java.io.File

/** 송출 중 앱이 정리되지 않게: 알림 줄 '송출 중' + 화면 꺼져도 CPU 유지 */
class LiveService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("live", "송출 중", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "live")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("송출 중")
            .setContentText(intent?.getStringExtra("text") ?: "")
            .setOngoing(true).setContentIntent(open).build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(1, n,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
        if (wake == null) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "srtcast:live").apply { setReferenceCounted(false); acquire() }
        return START_NOT_STICKY
    }

    override fun onDestroy() { wake?.release(); wake = null; super.onDestroy() }

    companion object {
        fun start(c: Context, text: String) = runCatching {
            c.startForegroundService(Intent(c, LiveService::class.java).putExtra("text", text))
        }
        fun stop(c: Context) = runCatching { c.stopService(Intent(c, LiveService::class.java)) }
    }
}

/** 튕김 대비: 송출 중 오류로 꺼지면 기록을 남기고 1초 뒤 다시 켜서 송출을 이어 감 */
object Guard {
    @Volatile var live = false

    // ---------- 송출 중 방해 금지 (전화·문자 알림 막기, 끝나면 원래대로) ----------
    fun dndOn(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) {
            runCatching { c.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return false
        }
        val sp = c.getSharedPreferences("guard", Context.MODE_PRIVATE)
        if (!sp.contains("dndPrev")) sp.edit().putInt("dndPrev", nm.currentInterruptionFilter).commit()
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
        return true
    }

    fun dndOff(c: Context) {
        val sp = c.getSharedPreferences("guard", Context.MODE_PRIVATE)
        if (!sp.contains("dndPrev")) return
        val nm = c.getSystemService(NotificationManager::class.java)
        runCatching { if (nm.isNotificationPolicyAccessGranted) nm.setInterruptionFilter(sp.getInt("dndPrev", NotificationManager.INTERRUPTION_FILTER_ALL)) }
        sp.edit().remove("dndPrev").commit()
    }

    fun install(app: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                File(app.filesDir, "crash.log").appendText("${java.util.Date()}  ${t.name}\n${e.stackTraceToString()}\n\n")
                if (live) {
                    val i = Intent(app, MainActivity::class.java).putExtra("resume", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    val pi = PendingIntent.getActivity(app, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
                    app.getSystemService(AlarmManager::class.java).set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 1000, pi)
                }
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** 배터리 절약에서 빼 달라고 한 번 묻기 */
    @SuppressLint("BatteryLife")
    fun askBatteryExempt(c: Context) {
        val pm = c.getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(c.packageName)) return
        val sp = c.getSharedPreferences("guard", Context.MODE_PRIVATE)
        if (sp.getBoolean("asked", false)) return
        sp.edit().putBoolean("asked", true).apply()
        runCatching {
            c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName)))
        }
    }
}
