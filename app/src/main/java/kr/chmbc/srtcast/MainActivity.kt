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
    private lateinit var go: RecButton
    private lateinit var surfaceView: SurfaceView
    private lateinit var timer: TextView
    private lateinit var warn: TextView
    private lateinit var meter: HMeter
    private lateinit var toastView: TextView
    private lateinit var outsTxt: TextView
    private lateinit var liveHead: TextView; private lateinit var liveTime: TextView
    private lateinit var liveTo: TextView; private lateinit var liveBr: TextView; private lateinit var liveNet: TextView
    private lateinit var recLeft: TextView; private lateinit var recNote: TextView; private lateinit var battTxt: TextView; private lateinit var freeTxt: TextView
    private lateinit var freeBar: android.widget.ProgressBar
    private lateinit var badgeRes: TextView; private lateinit var badgeCodec: TextView
    private lateinit var pLens: ParamChip; private lateinit var pFps: ParamChip; private lateinit var pSh: ParamChip
    private lateinit var pFo: ParamChip; private lateinit var pIso: ParamChip; private lateinit var pWb: ParamChip
    private lateinit var focusIc: IconView; private lateinit var evIc: IconView; private lateinit var lensIc: IconView
    private lateinit var frameIc: IconView; private lateinit var zebraIc: IconView
    private val navItems = ArrayList<Pair<IconView, TextView>>()
    private val navBoxes = ArrayList<View>()
    private var monBar: MonBar? = null
    /** 휴대폰 카메라일 때만 쓰는 것들 (캡처 장치 모드에서는 숨김) */
    private val camOnly = ArrayList<View>()
    /** 오른쪽에 열린 판: null · "ISO" "SH" "WB" "FO" "EV" "FPS" · "LENS" · "MON" */
    private var panel: String? = null
    private lateinit var rulerBox: LinearLayout
    private lateinit var ruler: VRuler
    private lateinit var autoBtn: TextView
    private lateinit var lensBox: android.widget.ScrollView
    private lateinit var lensList: LinearLayout
    private lateinit var mon: MonState
    private lateinit var monView: MonView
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
                    panel != null -> showPanel(null)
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

    // ---------- 화면 (1번: 위 수치 · 오른쪽 도구와 송출 단추 · 탭 줄 · 아래 카드 4개) ----------
    private fun build(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val row = LinearLayout(this)
        root.addView(row, FrameLayout.LayoutParams(MP, MP))

        // 영상 자리
        val stage = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this)
        stage.addView(surfaceView, FrameLayout.LayoutParams(MP, MP))
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, hh: Int) { if (ready) engine.attachPreview(holder.surface, w, hh) }
            override fun surfaceDestroyed(holder: SurfaceHolder) { engine.detachPreview() }
        })
        mon = MonState(this)
        monView = MonView(this, mon, surfaceView) { store.preset.width.toFloat() / store.preset.height.coerceAtLeast(1) }
        stage.addView(monView, FrameLayout.LayoutParams(MP, MP))
        applyMonView()
        stage.setOnClickListener { showPanel(null) }

        stage.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0))
        }, FrameLayout.LayoutParams(MP, dp(64), Gravity.TOP))
        // 위 줄: 수치 · 시간 · 화질 (시간은 늘 가운데)
        camOnly.clear()
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val topL = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val topR = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
        fun space(to: LinearLayout) = View(this).also { to.addView(it, lp(0, 1, 1f)) }
        pLens = ParamChip(this, "렌즈") { camTap("LENS") }
        pFps = ParamChip(this, "FPS") { togglePanel("FPS") }
        pSh = ParamChip(this, "셔터") { camTap("SH") }
        pFo = ParamChip(this, "초점") { camTap("FO") }
        pIso = ParamChip(this, "ISO") { camTap("ISO") }
        pWb = ParamChip(this, "색온도") { camTap("WB") }
        timer = text("00:00:00", 22f, Color.WHITE, F.bold).apply { fontFeatureSettings = "tnum"; setShadowLayer(fdp(2), 0f, 0f, 0x99000000.toInt()) }
        listOf(pLens, pFps, pSh, pFo).forEach { chip ->
            topL.addView(chip); val sp = space(topL)
            if (chip !== pFps) { camOnly.add(chip); camOnly.add(sp) }
        }
        listOf(pIso, pWb).forEach { chip -> camOnly.add(space(topR)); topR.addView(chip); camOnly.add(chip) }
        space(topR)
        top.addView(topL, lp(0, WC, 1f)); top.addView(timer); top.addView(topR, lp(0, WC, 1f))
        val badge = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(0x66000000, fdp(7)); setPadding(dp(1), dp(4), dp(1), dp(4)) }
        badgeRes = text("", 12f, Color.WHITE, F.bold).apply { gravity = Gravity.CENTER }
        badgeCodec = text("", 8.5f, 0xFFC9CCD3.toInt(), F.semi).apply { gravity = Gravity.CENTER }
        badge.addView(badgeRes, lp(MP, WC)); badge.addView(badgeCodec, lp(MP, WC).apply { topMargin = dp(1) })
        badge.setOnClickListener { openSheet(1) }
        topR.addView(badge, lp(dp(40), WC))
        stage.addView(top, FrameLayout.LayoutParams(MP, WC, Gravity.TOP).apply { setMargins(dp(6), dp(8), dp(10), 0) })

        warn = text("", 15f, C.TXT, F.semi).apply {
            gravity = Gravity.CENTER; background = round(0xCC17181A.toInt(), fdp(12)); setPadding(dp(18), dp(12), dp(18), dp(12)); visibility = View.GONE
        }
        stage.addView(warn, FrameLayout.LayoutParams(WC, WC, Gravity.CENTER))

        // 아래 카드 4개
        val cards = LinearLayout(this)
        fun add(v: View, weight: Float) = cards.addView(v, lp(0, MP, weight).apply { leftMargin = dp(3); rightMargin = dp(3) })

        val c1 = card()
        c1.addView(cardTitle("밝기"))
        val histView = HistView(this)
        c1.addView(histView, lp(MP, 0, 1f).apply { topMargin = dp(5) })
        monView.onHist = { histView.set(it) }
        c1.setOnClickListener { togglePanel("MON") }
        add(c1, 0.9f)

        val c2 = card()
        val l1 = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        recLeft = text("", 14f, Color.WHITE, F.bold).apply { fontFeatureSettings = "tnum" }
        recNote = text("", 9.5f, C.SUB, F.semi)
        c2.addView(recNote)
        l1.addView(recLeft)
        c2.addView(l1, lp(MP, WC).apply { topMargin = dp(4) })
        freeBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progressTintList = android.content.res.ColorStateList.valueOf(C.ACC); progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x44FFFFFF)
        }
        c2.addView(freeBar, lp(MP, dp(3)).apply { topMargin = dp(4) })
        val l3 = LinearLayout(this)
        battTxt = text("", 10f, C.TXT, F.semi); freeTxt = text("", 10f, C.TXT, F.semi)
        l3.addView(battTxt, lp(0, WC, 1f)); l3.addView(freeTxt)
        c2.addView(l3, lp(MP, WC).apply { topMargin = dp(3) })
        c2.setOnClickListener { openSheet(3) }
        add(c2, 1.1f)

        val c3 = card()
        val s1 = LinearLayout(this)
        liveHead = text("● 대기", 9.5f, C.SUB, F.bold); liveTime = text("00:00:00", 9.5f, C.SUB, F.semi).apply { fontFeatureSettings = "tnum" }
        s1.addView(liveHead, lp(0, WC, 1f)); s1.addView(liveTime)
        val s2 = LinearLayout(this)
        liveTo = text("", 12f, C.TXT, F.bold).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }
        liveBr = text("", 10.5f, C.TXT, F.semi).apply { fontFeatureSettings = "tnum" }
        s2.addView(liveTo, lp(0, WC, 1f)); s2.addView(liveBr, lp(WC, WC).apply { leftMargin = dp(6) })
        liveNet = text("", 10f, C.SUB, F.semi).apply { isSingleLine = true; fontFeatureSettings = "tnum" }
        c3.addView(s1); c3.addView(s2, lp(MP, WC).apply { topMargin = dp(5) }); c3.addView(liveNet, lp(MP, WC).apply { topMargin = dp(5) })
        c3.setOnClickListener { openSheet(0) }
        add(c3, 1.35f)

        val c4 = card()
        c4.addView(cardTitle("소리"))
        meter = HMeter(this)
        c4.addView(meter, lp(MP, 0, 1f).apply { topMargin = dp(5) })
        c4.setOnClickListener { openSheet(2) }
        add(c4, 1.15f)
        stage.addView(cards, FrameLayout.LayoutParams(MP, dp(66), Gravity.BOTTOM).apply { setMargins(dp(5), 0, dp(5), dp(8)) })

        outsTxt = text("", 11f, C.TXT, F.semi).apply { visibility = View.GONE; background = round(0x99000000.toInt(), fdp(8)); setPadding(dp(9), dp(5), dp(9), dp(5)) }
        stage.addView(outsTxt, FrameLayout.LayoutParams(WC, WC, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), 0, 0, dp(78)) })

        // 오른쪽에 뜨는 판: 눈금자 · 렌즈 (모니터 도구는 처음 열 때 만듦)
        rulerBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; isClickable = true }
        autoBtn = text("자동", 12f, Color.WHITE, F.bold).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(9), 0, dp(9))
            setOnClickListener { rulerAuto() }
        }
        ruler = VRuler(this)
        ruler.onPick = { v -> rulerPick(v) }
        rulerBox.addView(autoBtn, lp(MP, WC)); rulerBox.addView(ruler, lp(MP, 0, 1f))
        stage.addView(rulerBox, sidePanelLp(78))
        lensList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(5), dp(5), dp(5), dp(1)) }
        lensBox = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; background = round(0xD9000000.toInt(), fdp(10)); visibility = View.GONE; addView(lensList) }
        stage.addView(lensBox, sidePanelLp(96))

        toastView = text("", 13f, C.TXT, F.semi).apply {
            background = round(0xEE26272B.toInt(), fdp(10)); setPadding(dp(14), dp(9), dp(14), dp(9)); alpha = 0f
        }
        stage.addView(toastView, FrameLayout.LayoutParams(WC, WC, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(58) })
        leftBox = stage
        row.addView(stage, lp(0, MP, 1f))

        // 도구 줄 + 송출 단추
        val tools = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
        fun tool(v: View) {
            val cell = FrameLayout(this)
            cell.addView(v, FrameLayout.LayoutParams(dp(44), dp(28), Gravity.CENTER))
            tools.addView(cell, lp(MP, 0, 1f))
            if (v !== frameIc && v !== zebraIc) camOnly.add(cell)
        }
        frameIc = IconView(this, "frame").apply { contentDescription = "모니터 도구"; setOnClickListener { togglePanel("MON") } }
        focusIc = IconView(this, "focus").apply { contentDescription = "자동 초점"; setOnClickListener { focusAuto() } }
        evIc = IconView(this, "ev").apply { contentDescription = "밝기"; setOnClickListener { camTap("EV") } }
        lensIc = IconView(this, "lens").apply { contentDescription = "렌즈"; setOnClickListener { camTap("LENS") } }
        zebraIc = IconView(this, "zebra").apply {
            contentDescription = "제브라"
            setOnClickListener { mon.zebra = (mon.zebra + 1) % 5; mon.save(); monBar?.refresh(); say("제브라 " + listOf("끔", "70%", "90%", "100%", "70 + 100")[mon.zebra]) }
        }
        val flipIc = IconView(this, "flip").apply { contentDescription = "앞뒤 카메라"; setOnClickListener { if (camOk()) { engine.camCtl.flip(); h.postDelayed({ refreshParams() }, 900) } } }
        go = RecButton(this, onStart = { startLive() }, onStop = { engine.stop() }, onTapLive = { say("길게 눌러 끝내기") })
        tool(frameIc); tool(focusIc); tool(evIc)
        tools.addView(go, lp(dp(62), dp(62)).apply { topMargin = dp(4); bottomMargin = dp(4) })
        tool(lensIc); tool(zebraIc); tool(flipIc)
        row.addView(tools, lp(dp(76), MP))

        // 탭 줄
        val nav = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setBackgroundColor(Color.BLACK) }
        navItems.clear(); navBoxes.clear()
        listOf(Triple("cam", "카메라", -2), Triple("send", "보낼 곳", 0), Triple("media", "녹화", 3), Triple("gear", "설정", 1)).forEach { (kind, name, g) ->
            val cell = FrameLayout(this)
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(6)) }
            val ic = IconView(this, kind)
            val t = text(name, 10f, Color.WHITE, F.bold).apply { gravity = Gravity.CENTER }
            box.addView(ic, lp(dp(24), dp(24))); box.addView(t, lp(WC, WC).apply { topMargin = dp(3) })
            box.setOnClickListener { if (g == -2) sheet.close() else openSheet(g) }
            cell.addView(box, FrameLayout.LayoutParams(dp(58), WC, Gravity.CENTER))
            nav.addView(cell, lp(MP, 0, 1f))
            navItems.add(ic to t); navBoxes.add(box)
        }
        row.addView(nav, lp(dp(66), MP))
        navLook(0)

        sheet = SettingsSheet(this, store, { engine.isLive }, { engine.changeBitrateLive(it) }, ::pickLogo, ::scanQr, { checkUpdate(true) },
            { navLook(tabOf(it)) }) { navLook(0); afterSettings() }
        root.addView(sheet, FrameLayout.LayoutParams(MP, MP).apply { rightMargin = dp(66) })

        // 카메라 구멍 · 둥근 모서리에 글자가 잘리지 않게 안전 영역만큼 띄움
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val cut = ins.getInsets(WindowInsetsCompat.Type.displayCutout())
            root.setPadding(cut.left, cut.top, cut.right, cut.bottom)
            ins
        }
        return root
    }

    private fun sidePanelLp(w: Int) = FrameLayout.LayoutParams(dp(w), MP, Gravity.END).apply { setMargins(0, dp(52), dp(5), dp(78)) }

    private fun openSheet(g: Int) {
        showPanel(null)
        sheet.open(g); navLook(tabOf(g))
    }
    private fun tabOf(g: Int) = when (g) { 0 -> 1; 3 -> 2; else -> 3 }
    private fun navLook(sel: Int) = navItems.forEachIndexed { i, (ic, t) ->
        ic.on = i == sel; t.setTextColor(if (i == sel) C.ACC else C.SUB)
        navBoxes[i].background = if (i == sel) round(0xFF17181A.toInt(), fdp(10)) else null
    }

    /** 확대 · 디스퀴즈(세로를 줄여 가로 비율 맞춤) · 좌우/상하 반전 */
    private fun applyMonView() {
        val z = mon.zoom.toFloat()
        surfaceView.scaleX = z * (if (mon.mirror == 1) -1f else 1f)
        surfaceView.scaleY = z / mon.desqF * (if (mon.flip == 1) -1f else 1f)
        monView.invalidate()
    }

    // ---------- 오른쪽 판 ----------
    private val camOn get() = store.preset.source == "CAM"
    private fun camOk(): Boolean { if (!camOn) say("휴대폰 카메라일 때만 돼요 · 설정 > 영상"); return camOn }

    private fun keyOf(p: String) = when (p) { "ISO" -> CamCtl.K.ISO; "SH" -> CamCtl.K.SH; "WB" -> CamCtl.K.WB; "FO" -> CamCtl.K.FO; "EV" -> CamCtl.K.EV; else -> null }

    private fun camTap(p: String) {
        if (!camOk()) return
        engine.camCtl.readCaps()
        val k = keyOf(p)
        if (k != null && !engine.camCtl.can(k)) { say("이 카메라는 ${k.label} 직접 조절이 안 돼요"); return }
        togglePanel(p)
    }

    private fun togglePanel(p: String) = showPanel(if (panel == p) null else p)

    private fun showPanel(p: String?) {
        panel = p
        rulerBox.visibility = if (p != null && (p == "FPS" || keyOf(p) != null)) View.VISIBLE else View.GONE
        lensBox.visibility = if (p == "LENS") View.VISIBLE else View.GONE
        if (p == "MON" && monBar == null) {
            monBar = MonBar(this, mon, { applyMonView() }) { showPanel(null) }
            // 16개가 한눈에 보이게 아래 카드 자리까지 씀
            leftBox.addView(monBar, FrameLayout.LayoutParams(dp(178), MP, Gravity.END).apply { setMargins(0, dp(50), dp(4), dp(4)) })
        }
        monBar?.visibility = if (p == "MON") View.VISIBLE else View.GONE
        if (p == "MON") monBar?.refresh()
        if (p == "LENS") fillLens()
        if (rulerBox.visibility == View.VISIBLE) fillRuler()
        refreshParams()
    }

    private fun fillRuler() {
        val c = engine.camCtl
        val k = keyOf(panel ?: return)
        if (k == null) {
            ruler.label = { "${it.toInt()}" }
            ruler.show(listOf(24f, 25f, 30f, 50f, 60f), store.preset.fps.toFloat())
            autoBtn.visibility = View.GONE
        } else {
            ruler.label = { c.fmt(k, it) }
            ruler.show(c.steps(k), c.current(k))
            autoLook()
        }
    }

    private fun autoLook() {
        val k = keyOf(panel ?: return) ?: return
        autoBtn.visibility = View.VISIBLE
        val auto = engine.camCtl.isAuto(k)
        autoBtn.text = if (auto) "자동 ✓" else "자동"
        autoBtn.setBackgroundColor(if (auto) C.ACC else 0xCC3A3C42.toInt())
    }

    private fun rulerAuto() {
        val k = keyOf(panel ?: return) ?: return
        if (engine.camCtl.locked) { say("고정됨 · 렌즈 판에서 풀고 바꾸세요"); return }
        engine.camCtl.setAuto(k); fillRuler(); refreshParams()
    }

    private fun rulerPick(v: Float) {
        val k = keyOf(panel ?: return)
        if (k == null) {
            if (engine.isLive) { say("송출 중에는 FPS 를 못 바꿔요"); return }
            store.preset.fps = v.toInt(); store.save(); engine.apply(store.preset)
        } else {
            if (engine.camCtl.locked) { say("고정됨 · 렌즈 판에서 풀고 바꾸세요"); return }
            engine.camCtl.set(k, v); autoLook()
        }
        refreshParams()
    }

    private fun focusAuto() {
        if (!camOk()) return
        if (engine.camCtl.locked) { say("고정됨 · 렌즈 판에서 풀고 바꾸세요"); return }
        engine.camCtl.setAuto(CamCtl.K.FO); say("자동 초점")
        if (panel == "FO") fillRuler()
        refreshParams()
    }

    /** 렌즈 판: 배율 · 카메라 바꾸기 · 손떨림 · 선명 · 고정 */
    private fun fillLens() {
        val c = engine.camCtl
        lensList.removeAllViews()
        fun item(label: String, on: Boolean, tap: () -> Unit) =
            lensList.addView(sideItem(label, on) { tap(); fillLens(); refreshParams() }, lp(MP, WC).apply { bottomMargin = dp(4) })
        fun free(act: () -> Unit) { if (c.locked) say("고정됨 · 풀고 바꾸세요") else act() }
        c.lenses().forEach { z ->
            item(if (z < 1f) "%.1f×".format(z) else "${z.toInt()}×", kotlin.math.abs(c.zoom - z) < 0.05f) { free { c.lens(z) } }
        }
        item("카메라\n${c.currentName()}", false) {
            free {
                val list = c.cameras()
                if (list.isNotEmpty()) {
                    val next = list[(list.indexOfFirst { it.name == c.currentName() } + 1) % list.size]
                    c.open(next.id); say("${next.name} 카메라")
                    h.postDelayed({ if (panel == "LENS") fillLens() }, 900)
                }
            }
        }
        item("손떨림 보정", c.stab) { free { c.stab = !c.stab; c.push() } }
        item("선명하게", c.sharp) { free { c.sharp = !c.sharp; c.push(); if (c.sharp) say("휴대폰 덧칠(노이즈 제거·윤곽) 끔") } }
        item("고정", c.locked) { c.locked = !c.locked; say(if (c.locked) "고정 · 실수로 안 바뀌어요" else "고정 풂") }
    }

    /** 위 줄 수치와 도구 단추 모양 (자동값이 계속 바뀌니 0.5초마다 부름) */
    private fun refreshParams() {
        val p = store.preset
        val c = engine.camCtl
        val cam = camOn
        if (cam) c.readCaps()
        camOnly.forEach { it.visibility = if (cam) View.VISIBLE else View.GONE }
        fun show(chip: ParamChip, k: CamCtl.K, key: String) {
            val can = cam && c.can(k)
            chip.show(if (can) c.shown(k) else "—", can && c.isAuto(k), panel == key, can)
        }
        pLens.show(if (!cam) "USB" else "%.1f×".format(c.zoom).replace(".0×", "×"), false, panel == "LENS", cam)
        pFps.show("${p.fps}", false, panel == "FPS")
        show(pSh, CamCtl.K.SH, "SH"); show(pFo, CamCtl.K.FO, "FO"); show(pIso, CamCtl.K.ISO, "ISO"); show(pWb, CamCtl.K.WB, "WB")
        frameIc.on = panel == "MON"; lensIc.on = panel == "LENS"; evIc.on = panel == "EV" || (cam && c.ev != 0)
        focusIc.on = cam && c.diopter == null
        zebraIc.on = mon.zebra > 0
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
                if (ext) say("HDMI 카메라 연결됨 · 렌즈 > 카메라")
            }
        }
        cm.registerAvailabilityCallback(hdmiCb!!, h)
    }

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
        liveTo.text = "${p.name} · ${p.protoLabel}"
        badgeRes.text = p.resLabel.removeSuffix("p")
        badgeCodec.text = if (p.codec == "H264") "H.264" else "H.265"
        updateSrc()
    }

    private fun updateSrc() {
        val p = store.preset
        if (p.source != "CAM" && panel != null && panel != "MON" && panel != "FPS") showPanel(null)
        val showWarn = p.source == "USB" && !engine.uvcOk
        warn.visibility = if (showWarn) View.VISIBLE else View.GONE
        warn.text = engine.uvcInfo
        refreshParams()
    }

    private var ticks = 0
    private val tick = object : Runnable {
        override fun run() {
            refreshParams()
            val live = engine.state == Engine.State.LIVE
            val mbps = engine.bitrate / 1_000_000f
            val time = if (engine.liveSince > 0 && engine.isLive) clock((System.currentTimeMillis() - engine.liveSince) / 1000) else "00:00:00"
            timer.text = time; liveTime.text = time
            timer.setTextColor(if (live) C.LIVE else Color.WHITE)
            liveBr.text = "%.2f Mb/s".format(if (engine.isLive) mbps else 0f)
            liveNet.text = if (!engine.isLive) "" else {
                val rtt = engine.rttMs()
                val lost = engine.packetsLost()
                (if (rtt >= 0) "왕복 %.0fms · ".format(rtt) else "") +
                    (if (lost >= 0) "손실 $lost" else "버림 ${engine.droppedFrames()}") + " · 재연결 ${engine.reconnects}"
            }
            blink = !blink
            liveHead.alpha = if (engine.state == Engine.State.IDLE || blink) 1f else 0.4f
            outs()
            if (ticks++ % 4 == 0) storage()
            recNote.text = if (engine.isRecording) "● 녹화 중" else if (store.preset.record) "녹화 켬 · 남은 시간" else "녹화 끔 · 남은 시간"
            recNote.setTextColor(if (engine.isRecording) C.LIVE else C.SUB)
            battery()
            h.postDelayed(this, 500)
        }
    }

    /** 남은 저장 공간으로 녹화할 수 있는 시간 */
    private fun storage() {
        val st = runCatching { android.os.StatFs(android.os.Environment.getExternalStorageDirectory().path) }.getOrNull() ?: return
        val free = st.availableBytes
        val perSec = (store.preset.bitrateK + store.preset.audioK) * 125L
        recLeft.text = clock(free / perSec.coerceAtLeast(1))
        freeTxt.text = "%.0fGB".format(free / 1e9)
        freeBar.progress = (free * 100 / st.totalBytes.coerceAtLeast(1)).toInt()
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
        battTxt.text = (if (engine.saving) "절약 $lv%" else "배터리 $lv%") + " · %.0f°".format(t)
        battTxt.setTextColor(if (t >= 43 || lv <= 15) C.LIVE else if (t >= 40 || engine.saving) C.WARN else C.TXT)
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
        fun look(head: String, color: Int, btn: Int, live: Boolean) { liveHead.text = "● $head"; liveHead.setTextColor(color); go.setLook(btn, live) }
        when (state) {
            Engine.State.IDLE -> look("대기", C.SUB, 0xFFE0352B.toInt(), false)
            Engine.State.CONNECTING -> look("연결 중", C.WARN, C.WARN, true)
            Engine.State.LIVE -> look("송출 중", C.LIVE, C.LIVE, true)
            Engine.State.RECONNECTING -> look("다시 연결 중", C.WARN, C.WARN, true)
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
