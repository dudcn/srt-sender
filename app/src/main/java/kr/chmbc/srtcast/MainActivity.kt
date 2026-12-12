package kr.chmbc.srtcast

import android.Manifest
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity(), Engine.Ui {

    private lateinit var engine: Engine
    private lateinit var store: PresetStore
    private lateinit var sheet: SettingsSheet
    private lateinit var go: GoButton
    private lateinit var surfaceView: SurfaceView
    private lateinit var stDot: View
    private lateinit var stText: TextView
    private lateinit var timer: TextView
    private lateinit var srcInfo: TextView
    private lateinit var warn: TextView
    private lateinit var meter: MeterView
    private lateinit var presetName: TextView
    private lateinit var vBr: TextView; private lateinit var vRtt: TextView
    private lateinit var vLoss: TextView; private lateinit var vRe: TextView
    private lateinit var lLoss: TextView
    private lateinit var spark: SparkView
    private lateinit var sparkNote: TextView
    private lateinit var recTxt: TextView; private lateinit var tempTxt: TextView; private lateinit var battTxt: TextView
    private lateinit var toastView: TextView
    private lateinit var outsTxt: TextView
    private lateinit var camBtn: TextView
    private lateinit var lensRow: LinearLayout
    private var camBar: CamBar? = null
    private var monBar: MonBar? = null
    private lateinit var mon: MonState
    private lateinit var monView: MonView
    private lateinit var monBtn: TextView
    private lateinit var leftBox: FrameLayout
    private val h = Handler(Looper.getMainLooper())
    private var ready = false
    private var blink = false
    private var resume = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        F.load(this)
        Guard.install(applicationContext)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 오래 켜 둬도 성능이 떨어지지 않게 (되는 기기만)
        if (getSystemService(PowerManager::class.java).isSustainedPerformanceModeSupported) window.setSustainedPerformanceMode(true)
        resume = intent?.getBooleanExtra("resume", false) == true
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        store = PresetStore(this)
        engine = (Engine.shared ?: Engine(applicationContext, this).also { Engine.shared = it }).also { it.ui = this }
        setContentView(build())
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    sheet.isOpen -> sheet.close()
                    camBar?.visibility == View.VISIBLE -> closeCamBar()
                    monBar?.visibility == View.VISIBLE -> closeMonBar()
                    engine.isLive -> say("송출 중 · 단추를 길게 눌러 끝내기")
                    else -> finish()
                }
            }
        })
        if (Build.VERSION.SDK_INT >= 29) getSystemService(PowerManager::class.java).addThermalStatusListener { s ->
            if (s >= PowerManager.THERMAL_STATUS_SEVERE) say("휴대폰 과열 · 화질을 낮추세요")
        }
        askPermissions()
    }

    // ---------- 화면 (시안 A: 왼쪽 화면 + 오른쪽 계기판) ----------
    private fun build(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(C.BG) }
        val row = LinearLayout(this)
        root.addView(row, FrameLayout.LayoutParams(MP, MP))

        // 왼쪽: 미리 보기
        val left = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this)
        left.addView(surfaceView, FrameLayout.LayoutParams(MP, MP))
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, hh: Int) { if (ready) engine.attachPreview(holder.surface, w, hh) }
            override fun surfaceDestroyed(holder: SurfaceHolder) { engine.detachPreview() }
        })
        mon = MonState(this)
        monView = MonView(this, mon, surfaceView) { store.preset.width.toFloat() / store.preset.height.coerceAtLeast(1) }
        left.addView(monView, FrameLayout.LayoutParams(MP, MP))
        applyMonView()
        val topL = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = round(0x99000000.toInt(), fdp(8)); setPadding(dp(9), dp(5), dp(10), dp(5))
        }
        stDot = View(this).apply { background = round(C.SUB, fdp(4)) }
        stText = text("대기", 12.5f, C.TXT, F.semi)
        pill.addView(stDot, lp(dp(8), dp(8)).apply { rightMargin = dp(6) }); pill.addView(stText)
        timer = text("00:00:00", 12.5f, C.TXT, F.semi).apply {
            background = round(0x99000000.toInt(), fdp(8)); setPadding(dp(9), dp(5), dp(9), dp(5)); fontFeatureSettings = "tnum"
        }
        topL.addView(pill); topL.addView(timer, lp(WC, WC).apply { leftMargin = dp(6) })
        left.addView(topL, FrameLayout.LayoutParams(WC, WC, Gravity.TOP or Gravity.START).apply { setMargins(dp(14), dp(12), 0, 0) })
        srcInfo = text("", 12f, C.TXT, F.semi).apply { background = round(0x99000000.toInt(), fdp(8)); setPadding(dp(9), dp(5), dp(9), dp(5)) }
        left.addView(srcInfo, FrameLayout.LayoutParams(WC, WC, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(12), dp(14), 0) })
        warn = text("", 15f, C.TXT, F.semi).apply {
            gravity = Gravity.CENTER; background = round(0xCC141A2C.toInt(), fdp(12)); setPadding(dp(18), dp(12), dp(18), dp(12)); visibility = View.GONE
        }
        left.addView(warn, FrameLayout.LayoutParams(WC, WC, Gravity.CENTER))
        meter = MeterView(this)
        val mBox = FrameLayout(this).apply { background = round(0x99000000.toInt(), fdp(8)); setPadding(dp(6), dp(6), dp(6), dp(6)); addView(meter, FrameLayout.LayoutParams(dp(15), dp(70))) }
        left.addView(mBox, FrameLayout.LayoutParams(WC, WC, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(14), 0, 0, dp(14)) })
        toastView = text("", 13f, C.TXT, F.semi).apply {
            background = round(0xEE1D2540.toInt(), fdp(10)); setPadding(dp(14), dp(9), dp(14), dp(9)); alpha = 0f
        }
        left.addView(toastView, FrameLayout.LayoutParams(WC, WC, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(52) })
        // 카메라 세부 설정 (휴대폰 카메라일 때만)
        camBtn = text("카메라 설정", 12.5f, C.TXT, F.semi).apply {
            background = round(0x99000000.toInt(), fdp(8)); setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener { openCamBar() }
        }
        left.addView(camBtn, FrameLayout.LayoutParams(WC, WC, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(14), dp(14)) })
        lensRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = round(0x99000000.toInt(), fdp(18)); setPadding(dp(3), dp(3), dp(3), dp(3)); visibility = View.GONE }
        left.addView(lensRow, FrameLayout.LayoutParams(WC, WC, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })
        monBtn = text("Monitor", 12.5f, C.TXT, F.semi).apply {
            background = round(0x99000000.toInt(), fdp(8)); setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener { openMonBar() }
        }
        left.addView(monBtn, FrameLayout.LayoutParams(WC, WC, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(46), dp(14), 0) })
        leftBox = left
        // 카메라 구멍 · 둥근 모서리에 글자가 잘리지 않게 안전 영역만큼 띄움
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val cut = ins.getInsets(WindowInsetsCompat.Type.displayCutout())
            val top = ins.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top
            val bot = ins.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars()).bottom
            left.setPadding(cut.left, maxOf(top, cut.top), 0, maxOf(bot, cut.bottom))
            ins
        }
        row.addView(left, lp(0, MP, 1f))

        // 오른쪽: 계기판
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.PANEL); setPadding(dp(14), dp(14), dp(14), dp(14)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        presetName = text("", 14f, C.TXT, F.bold).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }
        head.addView(presetName, lp(0, WC, 1f))
        head.addView(text("설정", 12.5f, C.TXT, F.semi).apply {
            gravity = Gravity.CENTER; background = round(0xFF232B45.toInt(), fdp(9)); setPadding(dp(11), dp(7), dp(11), dp(7))
            setOnClickListener { sheet.open() }
        })
        right.addView(head)

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun card(label: String, unit: String): Pair<View, Pair<TextView, TextView>> {
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(C.PANEL2, fdp(10)); setPadding(dp(9), dp(7), dp(9), dp(8)) }
            val l = text(label, 11f, C.SUB)
            val v = text("—", 19f, C.TXT, F.bold).apply { fontFeatureSettings = "tnum" }
            val r = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
            r.addView(v); r.addView(text(" $unit", 11f, C.SUB))
            c.addView(l); c.addView(r, lp(WC, WC).apply { topMargin = dp(3) })
            return c to (v to l)
        }
        val (c1, a) = card("보내는 양", "Mbps"); vBr = a.first
        val (c2, b) = card("왕복 시간", "ms"); vRtt = b.first
        val (c3, cc) = card("손실", "개"); vLoss = cc.first; lLoss = cc.second
        val (c4, d) = card("다시 연결", "회"); vRe = d.first
        listOf(c1 to c2, c3 to c4).forEachIndexed { i, (x, y) ->
            val r = LinearLayout(this)
            r.addView(x, lp(0, WC, 1f).apply { rightMargin = dp(3) }); r.addView(y, lp(0, WC, 1f).apply { leftMargin = dp(3) })
            grid.addView(r, lp(MP, WC).apply { topMargin = if (i == 0) 0 else dp(6) })
        }
        right.addView(grid, lp(MP, WC).apply { topMargin = dp(10) })

        val sp = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(C.PANEL2, fdp(10)); setPadding(dp(9), dp(7), dp(9), dp(7)) }
        sparkNote = text("비트레이트 60초", 11f, C.SUB)
        spark = SparkView(this)
        sp.addView(sparkNote); sp.addView(spark, lp(MP, 0, 1f).apply { topMargin = dp(4) })
        right.addView(sp, lp(MP, 0, 1f).apply { topMargin = dp(8) })
        outsTxt = text("", 11.5f, C.SUB, F.semi).apply { visibility = View.GONE }
        right.addView(outsTxt, lp(MP, WC).apply { topMargin = dp(6) })

        val info = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        recTxt = text("● 녹화", 11.5f, C.SUB, F.semi)
        tempTxt = text("", 11.5f, C.SUB); battTxt = text("", 11.5f, C.SUB)
        info.addView(recTxt, lp(0, WC, 1f)); info.addView(tempTxt); info.addView(battTxt, lp(WC, WC).apply { leftMargin = dp(10) })
        right.addView(info, lp(MP, WC).apply { topMargin = dp(8) })

        go = GoButton(this, onStart = { startLive() }, onStop = { engine.stop() }, onTapLive = { say("길게 눌러 끝내기") })
        right.addView(go, lp(MP, dp(54)).apply { topMargin = dp(10) })
        row.addView(right, lp(dp(250), MP))

        sheet = SettingsSheet(this, store, { engine.isLive }, { engine.changeBitrateLive(it) }, ::pickLogo, ::scanQr, { checkUpdate(true) }) { afterSettings() }
        root.addView(sheet, FrameLayout.LayoutParams(MP, MP))
        return root
    }

    /** 확대 · 디스퀴즈(세로를 줄여 가로 비율 맞춤) · 좌우/상하 반전 */
    private fun applyMonView() {
        val z = mon.zoom.toFloat()
        surfaceView.scaleX = z * (if (mon.mirror == 1) -1f else 1f)
        surfaceView.scaleY = z / mon.desqF * (if (mon.flip == 1) -1f else 1f)
        monView.invalidate()
    }

    private fun openMonBar() {
        if (monBar == null) {
            monBar = MonBar(this, mon, { applyMonView() }) { closeMonBar() }
            leftBox.addView(monBar, FrameLayout.LayoutParams(MP, WC, Gravity.BOTTOM).apply { setMargins(dp(52), 0, dp(10), dp(10)) })
        }
        closeCamBar()
        monBar?.refresh(); monBar?.visibility = View.VISIBLE; camBtn.visibility = View.GONE; monBtn.visibility = View.GONE
    }
    private fun closeMonBar() { monBar?.visibility = View.GONE; monBtn.visibility = View.VISIBLE; updateSrc() }

    private fun openCamBar() {
        closeMonBar()
        if (camBar == null) {
            camBar = CamBar(this, engine.camCtl, ::say) { closeCamBar() }
            leftBox.addView(camBar, FrameLayout.LayoutParams(MP, WC, Gravity.BOTTOM).apply { setMargins(dp(52), 0, dp(10), dp(10)) })
        }
        engine.camCtl.readCaps(); camBar?.refresh()
        camBar?.visibility = View.VISIBLE; camBtn.visibility = View.GONE
    }
    /** 소니 PDT-FP1 같은 HDMI 입력 휴대폰: 외부 카메라가 생기면 알려 줌 */
    private var hdmiCb: android.hardware.camera2.CameraManager.AvailabilityCallback? = null
    private fun watchHdmi() {
        if (hdmiCb != null) return
        val cm = getSystemService(android.hardware.camera2.CameraManager::class.java)
        val seen = cm.cameraIdList.toMutableSet()
        hdmiCb = object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(id: String) {
                if (!seen.add(id)) return
                val ext = runCatching { cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) }.getOrNull() ==
                    android.hardware.camera2.CameraCharacteristics.LENS_FACING_EXTERNAL
                if (ext) say("HDMI 카메라 연결됨 · 카메라 설정 > 더 보기 > 카메라")
            }
        }
        cm.registerAvailabilityCallback(hdmiCb!!, h)
    }

    private fun closeCamBar() { camBar?.visibility = View.GONE; updateSrc() }

    // ---------- 로고 고르기 · QR 읽기 ----------
    private val logoPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@registerForActivityResult
        val f = java.io.File(filesDir, "logo_${System.currentTimeMillis()}.png")
        runCatching { contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } } }
            .onSuccess { store.preset.logo = f.absolutePath; store.save(); sheet.refresh(); engine.overlay.apply(store.preset) }
            .onFailure { say("그림을 못 읽었어요") }
    }
    private fun pickLogo() = logoPicker.launch("image/*")

    private val qrScanner = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        val txt = r.contents ?: return@registerForActivityResult
        val added = Share.import(txt, store)
        if (added > 0) { store.save(); sheet.refresh(); say("보낼 곳 ${added}개 받음") } else say("이 앱의 QR 이 아니에요")
    }
    private fun scanQr() = qrScanner.launch(com.journeyapps.barcodescanner.ScanOptions().apply {
        setPrompt("설정 QR 을 비춰 주세요"); setBeepEnabled(false); setOrientationLocked(false)
    })

    // ---------- 유튜브: 구글 로그인 → 방송 만들기 → 송출 ----------
    private val ytAuth = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val tok = runCatching { com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(r.data).accessToken }.getOrNull()
        if (tok == null) say("구글 로그인을 안 했어요") else ytGo(tok)
    }

    private fun startYouTube() {
        say("구글 로그인…")
        val req = com.google.android.gms.auth.api.identity.AuthorizationRequest.builder()
            .setRequestedScopes(listOf(com.google.android.gms.common.api.Scope(YouTube.SCOPE))).build()
        com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this).authorize(req)
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) ytAuth.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
                else r.accessToken?.let { ytGo(it) } ?: say("구글 로그인을 못 했어요")
            }
            .addOnFailureListener { e ->
                val m = e.message ?: ""
                say(if (m.startsWith("10:") || "DEVELOPER" in m) "구글 클라우드에 이 앱 등록이 필요해요 (설명서 참고)" else "구글 로그인 안 됨 · $m")
            }
    }

    private fun ytGo(token: String) {
        val p = store.preset
        say("유튜브 방송 만드는 중…")
        kotlin.concurrent.thread {
            val r = runCatching { YouTube.prepare(this, token, p.ytTitle, p.ytPrivacy, p.res, p.fps) }
            runOnUiThread {
                r.onSuccess { live ->
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("youtube", live.watch))
                    say("방송 주소 복사함 · ${live.watch}")
                    launch(p.copy(ytKey = live.rtmpBase + "/" + live.key))
                }.onFailure { say(it.message ?: "유튜브 오류") }
            }
        }
    }

    // ---------- 새 버전 ----------
    private fun checkUpdate(manual: Boolean = false) {
        if (manual) say("확인 중…")
        kotlin.concurrent.thread {
            val n = Updater.check()
            if (n == null) { if (manual) runOnUiThread { say("최신 버전이에요 · v${BuildConfig.VERSION_NAME}") }; return@thread }
            runOnUiThread {
                if (engine.isLive || isFinishing) return@runOnUiThread
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("새 버전이 있어요")
                    .setMessage("지금 받을까요? (%.0f MB)".format(n.size / 1_048_576f))
                    .setPositiveButton("업데이트") { _, _ ->
                        say("받는 중…")
                        kotlin.concurrent.thread { val err = Updater.install(applicationContext); if (err != null) runOnUiThread { say(err) } }
                    }
                    .setNegativeButton("나중에", null).show()
            }
        }
    }

    // ---------- 권한 ----------
    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        val miss = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (miss.isEmpty()) onReady() else requestPermissions(miss.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) onReady()
        else say("카메라·마이크를 허용해 주세요")
    }

    private fun onReady() {
        ready = true
        engine.apply(store.preset)
        val holder = surfaceView.holder
        if (holder.surface?.isValid == true) engine.attachPreview(holder.surface, surfaceView.width, surfaceView.height)
        refreshStatic()
        if (engine.isLive) onState(engine.state, null)
        h.post(tick); h.post(fast)
        watchHdmi()
        if (resume) { resume = false; say("오류로 꺼졌다 다시 켰어요 · 송출 이어 감"); h.postDelayed({ startLive() }, 1500) }
        else { Guard.dndOff(this); Guard.askBatteryExempt(this); if (!engine.isLive) checkUpdate() }
    }

    private fun afterSettings() {
        if (!engine.isLive) engine.apply(store.preset)
        refreshStatic()
    }

    private fun startLive() {
        if (!ready) { askPermissions(); return }
        val p = store.preset
        if (p.proto == "YOUTUBE" && p.ytAuto) { startYouTube(); return }
        launch(p)
    }

    private fun launch(p: Preset) {
        val extras = p.alsoList.mapNotNull { n -> store.list.firstOrNull { it.name == n && it !== p } }
        engine.rememberExtras(extras)
        engine.start(p, extras)
    }

    // ---------- 상태 그리기 ----------
    private fun refreshStatic() {
        val p = store.preset
        presetName.text = "${p.name} · ${p.protoLabel}"
        updateSrc()
    }

    private fun updateSrc() {
        val p = store.preset
        val enc = "${if (p.codec == "H264") "H.264" else "H.265"} ${p.resLabel}${p.fps}"
        srcInfo.text = if (p.source == "USB") "${engine.uvcInfo.takeIf { engine.uvcOk } ?: "USB"} · $enc" else "카메라 · $enc"
        val barOpen = camBar?.visibility == View.VISIBLE
        if (p.source != "CAM" && barOpen) camBar?.visibility = View.GONE
        camBtn.visibility = if (p.source == "CAM" && camBar?.visibility != View.VISIBLE && monBar?.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        updateLens()
        val showWarn = p.source == "USB" && !engine.uvcOk
        warn.visibility = if (showWarn) View.VISIBLE else View.GONE
        warn.text = engine.uvcInfo
    }

    /** 렌즈 단추 줄 (휴대폰 카메라일 때만) */
    private var lensKey = ""
    private fun updateLens() {
        val show = store.preset.source == "CAM" && camBar?.visibility != View.VISIBLE && monBar?.visibility != View.VISIBLE
        if (show) engine.camCtl.readCaps()
        val c = engine.camCtl
        val list = if (show) c.lenses() else emptyList()
        lensRow.visibility = if (show) View.VISIBLE else View.GONE
        val key = "$show $list ${"%.1f".format(c.zoom)}"
        if (!show || key == lensKey) return
        lensKey = key; lensRow.removeAllViews()
        fun chip(label: String, on: Boolean, tap: () -> Unit) = text(label, 12f, if (on) 0xFF15100A.toInt() else C.TXT, F.bold).apply {
            gravity = Gravity.CENTER; minWidth = dp(34); setPadding(dp(8), dp(7), dp(8), dp(7))
            background = round(if (on) 0xFFFFCC3D.toInt() else 0, fdp(15))
            setOnClickListener { tap(); lensKey = ""; updateLens() }
        }
        list.forEach { z ->
            val name = if (z < 1f) "%.1f".format(z) else "${z.toInt()}×"
            lensRow.addView(chip(name, kotlin.math.abs(c.zoom - z) < 0.05f) { c.lens(z) })
        }
        lensRow.addView(chip("전환", false) { c.flip() })
    }

    private val tick = object : Runnable {
        override fun run() {
            updateLens()
            val live = engine.state == Engine.State.LIVE
            val mbps = engine.bitrate / 1_000_000f
            vBr.text = if (engine.isLive) "%.1f".format(mbps) else "—"
            val rtt = engine.rttMs()
            vRtt.text = if (engine.isLive && rtt >= 0) "%.0f".format(rtt) else "—"
            val lost = engine.packetsLost()
            if (lost >= 0) { lLoss.text = "손실 (SRT)"; vLoss.text = if (engine.isLive) "$lost" else "—" }
            else { lLoss.text = "버린 프레임"; vLoss.text = if (engine.isLive) "${engine.droppedFrames()}" else "—" }
            vRe.text = if (engine.isLive) "${engine.reconnects}" else "—"
            if (live) {
                spark.max = engine.preset.bitrateK / 1000f
                spark.push(mbps)
                sparkNote.text = "목표 %.1f Mbps · 대기 %dKB".format(engine.target / 1_000_000f, engine.queueBytes / 1024) +
                    if (engine.preset.proto == "SRT") " · 지연 ${engine.usedLatency}ms" else ""
            }
            timer.text = if (engine.liveSince > 0 && engine.isLive) clock((System.currentTimeMillis() - engine.liveSince) / 1000) else "00:00:00"
            blink = !blink
            when (engine.state) {
                Engine.State.LIVE -> stDot.alpha = if (blink) 1f else 0.3f
                Engine.State.IDLE -> stDot.alpha = 1f
                else -> stDot.alpha = if (blink) 1f else 0.2f
            }
            outs()
            if (camBar?.visibility == View.VISIBLE) camBar?.refreshChips()
            recTxt.setTextColor(if (engine.isRecording) C.LIVE else C.SUB)
            recTxt.text = if (engine.isRecording) "● 녹화 중" else "● 녹화"
            battery()
            h.postDelayed(this, 500)
        }
    }

    private val fast = object : Runnable {
        override fun run() {
            val m = engine.meter
            if (store.preset.audio == "NONE") meter.set(-60f, -60f, false) else meter.set(m.peakL, m.peakR, m.clipped)
            h.postDelayed(this, 50)
        }
    }

    /** 같이 보내는 곳 · SRT 기다리기 접속 수 */
    private fun outs() {
        val sb = android.text.SpannableStringBuilder()
        if (engine.isLive && engine.preset.proto == "SRTL") sb.append("PC ${engine.listenPeers}대 · ${engine.localIp()}:${engine.preset.port}")
        if (engine.isLive && engine.preset.proto == "SRTLA") engine.linkInfos.forEach { li ->
            if (sb.isNotEmpty()) sb.append("\n")
            val s = sb.length
            sb.append("● ")
            sb.setSpan(android.text.style.ForegroundColorSpan(if (li.up) C.OK else C.IDLE_BTN), s, s + 1, 0)
            sb.append(li.label).append("  ")
            if (li.up) sb.append(when (li.sigBars) { -1 -> "유선  "; -2 -> ""; else -> "▁▃▅▇".mapIndexed { i, c -> if (i < li.sigBars) c else '·' }.joinToString("") + (if (li.sigDbm != Int.MIN_VALUE && li.sigDbm != 0) " ${li.sigDbm}dBm" else "") + "  " })
            sb.append(if (li.up) "%.1f Mbps".format(li.kbps / 1000f) + (if (li.rttMs > 0) " · ${li.rttMs}ms" else "") else "끊김")
        }
        engine.outs.drop(1).forEach { o ->
            if (sb.isNotEmpty()) sb.append("   ")
            val s = sb.length
            sb.append("● ")
            sb.setSpan(android.text.style.ForegroundColorSpan(if (o.connected) C.OK else C.WARN), s, s + 1, 0)
            sb.append(o.label)
        }
        outsTxt.text = sb
        outsTxt.visibility = if (sb.isEmpty() || !engine.isLive) View.GONE else View.VISIBLE
    }

    private fun battery() {
        val i: Intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / maxOf(1, i.getIntExtra(BatteryManager.EXTRA_SCALE, 100))
        val charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val p = store.preset
        if (engine.state == Engine.State.LIVE && !engine.saving && p.saveAt > 0 && lv <= p.saveAt && !charging) {
            engine.saveOn(); dim(true); say("배터리 $lv% · 절약 모드")
        } else if (engine.saving && charging) {
            engine.saveOff(); dim(false); say("충전 중 · 원래 화질로")
        }
        if (!engine.isLive && dimmed) dim(false)
        tempTxt.text = "%.1f°".format(t); tempTxt.setTextColor(if (t >= 43) C.LIVE else if (t >= 40) C.WARN else C.SUB)
        battTxt.text = if (engine.saving) "$lv% 절약" else "$lv%"; battTxt.setTextColor(if (engine.saving) C.WARN else if (lv <= 15) C.LIVE else C.SUB)
    }

    private var dimmed = false
    private fun dim(on: Boolean) {
        dimmed = on
        window.attributes = window.attributes.apply { screenBrightness = if (on) 0.03f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    private fun clock(s: Long) = "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)

    // ---------- 엔진 알림 ----------
    override fun onState(state: Engine.State, msg: String?) {
        Guard.live = state != Engine.State.IDLE
        if (state == Engine.State.IDLE) { LiveService.stop(this); Guard.dndOff(applicationContext); runCatching { stopLockTask() } }
        else if (state == Engine.State.LIVE && store.preset.pin) runCatching { startLockTask() }
        else if (state == Engine.State.CONNECTING) {
            LiveService.start(this, store.preset.name)
            if (store.preset.dnd && !Guard.dndOn(this)) say("방해 금지 권한을 켜 주세요")
        }
        when (state) {
            Engine.State.IDLE -> { stText.text = "대기"; stDot.background = round(C.SUB, fdp(4)); go.setLook("송출 시작", C.IDLE_BTN, false); spark.data.clear(); spark.invalidate() }
            Engine.State.CONNECTING -> { stText.text = "연결 중"; stDot.background = round(C.WARN, fdp(4)); go.setLook("연결 중", 0xFF7A5A1C.toInt(), true) }
            Engine.State.LIVE -> { stText.text = "송출 중"; stDot.background = round(C.LIVE, fdp(4)); go.setLook("길게 눌러 끝내기", C.LIVE, true) }
            Engine.State.RECONNECTING -> { stText.text = "다시 연결 중"; stDot.background = round(C.WARN, fdp(4)); go.setLook("다시 연결 중", 0xFF7A5A1C.toInt(), true) }
        }
        msg?.let { say(it) }
    }

    override fun onUvc(connected: Boolean, info: String) { updateSrc() }

    override fun onToast(msg: String) = say(msg)

    private fun say(msg: String) {
        toastView.text = msg
        toastView.animate().alpha(1f).setDuration(150).start()
        h.removeCallbacks(hideToast); h.postDelayed(hideToast, 2600)
    }
    private val hideToast = Runnable { toastView.animate().alpha(0f).setDuration(300).start() }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        hdmiCb?.let { runCatching { getSystemService(android.hardware.camera2.CameraManager::class.java).unregisterAvailabilityCallback(it) } }
        if (engine.isLive) { engine.ui = Engine.NoUi; engine.detachPreview() }   // 화면만 닫고 송출은 계속
        else { engine.release(); Engine.shared = null }
        runCatching { monView.release() }
        super.onDestroy()
    }

    @Suppress("unused") private fun t(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
