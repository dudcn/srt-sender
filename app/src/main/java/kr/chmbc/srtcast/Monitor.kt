package kr.chmbc.srtcast

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 촬영 모니터 설정. 미리 보기에만 보이고 방송에는 안 나가요. */
class MonState(c: Context) {
    private val sp = c.getSharedPreferences("mon", Context.MODE_PRIVATE)
    var grid = sp.getInt("grid", 0)       // 0 끔 · 1 3분할 · 2 촘촘
    var center = sp.getInt("center", 0)
    var safe = sp.getInt("safe", 0)       // 0 끔 · 1 90% · 2 80% · 3 둘 다
    var frame = sp.getInt("frame", 0)     // FRAMES 번호
    var zebra = sp.getInt("zebra", 0)     // 0 끔 · 1 70 · 2 90 · 3 100
    var fcolor = sp.getInt("fcolor", 0)
    var peak = sp.getInt("peak", 0)       // 0 끔 · 1 약 · 2 중 · 3 강
    var wave = sp.getInt("wave", 0)       // 0 끔 · 1 밝기 · 2 RGB
    var hist = sp.getInt("hist", 0)
    var vec = sp.getInt("vec", 0)
    var level = sp.getInt("level", 0)
    var desq = sp.getInt("desq", 0)       // 디스퀴즈 0 끔 · 1 1.33 · 2 1.5 · 3 1.8 · 4 2.0
    var mirror = sp.getInt("mirror", 0)
    var flip = sp.getInt("flip", 0)
    var pcol = sp.getInt("pcol", 0)       // 초점 강조 색 0 빨강 · 1 초록 · 2 흰색
    var zoom = 1                          // 1·2·3 (저장 안 함)
    var onChange: () -> Unit = {}

    val analyzing get() = zebra > 0 || fcolor > 0 || peak > 0 || wave > 0 || hist > 0 || vec > 0
    val anyOn get() = analyzing || grid > 0 || center > 0 || safe > 0 || frame > 0 || level > 0 || zoom > 1 || desq > 0
    val desqF get() = floatArrayOf(1f, 1.33f, 1.5f, 1.8f, 2f)[desq.coerceIn(0, 4)]

    fun save() {
        sp.edit().putInt("grid", grid).putInt("center", center).putInt("safe", safe).putInt("frame", frame).putInt("zebra", zebra)
            .putInt("fcolor", fcolor).putInt("peak", peak).putInt("wave", wave).putInt("hist", hist).putInt("vec", vec).putInt("level", level).putInt("desq", desq).putInt("mirror", mirror).putInt("flip", flip).putInt("pcol", pcol).apply()
        onChange()
    }
    fun allOff() { desq = 0; mirror = 0; flip = 0; pcol = 0; grid = 0; center = 0; safe = 0; frame = 0; zebra = 0; fcolor = 0; peak = 0; wave = 0; hist = 0; vec = 0; level = 0; zoom = 1; save() }

    companion object {
        val FRAMES = listOf("끔" to 0f, "16:9" to 16f / 9, "2.39:1" to 2.39f, "4:3" to 4f / 3, "1:1" to 1f, "9:16" to 9f / 16)
    }
}

/** 미리 보기 위에 겹쳐 그림: 격자 · 안전선 · 비율 틀 · 제브라 · 거짓 색 · 초점 강조 · 웨이브폼 · 히스토그램 · 벡터스코프 · 수평계 */
@SuppressLint("ViewConstructor")
class MonView(c: Context, private val st: MonState, private val sv: SurfaceView, private val aspect: () -> Float) : View(c), SensorEventListener {
    private val AW = 384; private val AH = 216
    private val WC_ = 192; private val WR = 64
    private val cap = Bitmap.createBitmap(AW, AH, Bitmap.Config.ARGB_8888)
    private val capPx = IntArray(AW * AH)
    private val ly = IntArray(AW * AH)
    private val maskBmp = Bitmap.createBitmap(AW, AH, Bitmap.Config.ARGB_8888)
    private val maskPx = IntArray(AW * AH)
    private val waveBmp = Bitmap.createBitmap(WC_, WR, Bitmap.Config.ARGB_8888)
    private val wavePx = IntArray(WC_ * WR)
    private val waveCnt = IntArray(WC_ * WR)
    private val hist = IntArray(64)
    private val vecBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    private val vecPx = IntArray(64 * 64)
    private val vecCnt = IntArray(64 * 64)
    private val th = HandlerThread("mon").apply { start() }
    private val wk = Handler(th.looper)
    private val ui = Handler(Looper.getMainLooper())
    private var busy = false
    private var t0 = 0L
    private var running = false
    private var tilt = 0f; private var flat = true
    /** 아래 히스토그램 카드에 값 보내기 */
    var onHist: ((IntArray) -> Unit)? = null
    private var haveMask = false

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = c.fdp(1f); color = 0x99FFFFFF.toInt() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sharp = Paint().apply { isFilterBitmap = false }
    private val soft = Paint().apply { isFilterBitmap = true }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = c.fdp(9.5f); color = 0xCCFFFFFF.toInt(); typeface = F.semi }
    private val box = RectF(); private val cr = Rect()

    init { isClickable = false; isFocusable = false; st.onChange = { refresh() } }

    // ---------- 켜고 끄기 ----------
    fun refresh() {
        if (!st.analyzing) haveMask = false
        wantSensor(st.level > 0)
        kick(); invalidate()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); running = true; wantSensor(st.level > 0); kick() }
    override fun onDetachedFromWindow() { running = false; wantSensor(false); ui.removeCallbacksAndMessages(null); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(v: Int) { super.onWindowVisibilityChanged(v); running = v == VISIBLE; if (running) kick() }

    private val loop = Runnable { kick() }
    private fun kick() {
        ui.removeCallbacks(loop)
        if (!running || (!st.analyzing && onHist == null)) return
        if (!busy && sv.holder.surface.isValid && sv.width > 0 && width > 0) {
            busy = true; t0 = SystemClock.elapsedRealtime()
            val r = base(); val sr = Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
            sr.intersect(0, 0, sv.width, sv.height)
            if (sr.isEmpty) { busy = false } else try {
                PixelCopy.request(sv, sr, cap, { res ->
                    if (res == PixelCopy.SUCCESS) analyze()
                    busy = false
                    // 끝나자마자 다음 장면을 바로 (너무 몰아치지 않게 최소 40ms 간격)
                    ui.postDelayed(loop, maxOf(0L, (if (st.analyzing) 40 else 250) - (SystemClock.elapsedRealtime() - t0)))
                }, wk)
            } catch (_: Throwable) { busy = false }
        }
        ui.postDelayed(loop, 400)   // 혹시 멈췄을 때를 위한 안전장치
    }

    // ---------- 계산 ----------
    private fun analyze() {
        cap.getPixels(capPx, 0, AW, 0, 0, AW, AH)
        val n = AW * AH
        val z = when (st.zebra) { 1 -> 70; 2 -> 90; 3 -> 100; 4 -> 70; else -> 0 }
        val zy = if (z >= 100) 250 else z * 255 / 100
        val fc = st.fcolor > 0
        val needMask = z > 0 || fc || st.peak > 0
        val wv = st.wave; val wantHist = st.hist > 0 || onHist != null; val vc = st.vec > 0
        if (wantHist) java.util.Arrays.fill(hist, 0)
        if (wv > 0) java.util.Arrays.fill(waveCnt, 0)
        if (vc) java.util.Arrays.fill(vecCnt, 0)
        for (i in 0 until n) {
            val p = capPx[i]
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            val y = (r * 54 + g * 183 + b * 19) shr 8
            ly[i] = y
            val x = i % AW
            if (wantHist) hist[y shr 2]++
            if (wv == 1) waveCnt[(x shr 1) * WR + (63 - (y shr 2))]++
            else if (wv == 2) {
                val col = x / 6
                waveCnt[col * WR + (63 - (r shr 2))]++
                waveCnt[(64 + col) * WR + (63 - (g shr 2))]++
                waveCnt[(128 + col) * WR + (63 - (b shr 2))]++
            }
            if (vc) {
                val cb = (-0.1687f * r - 0.3313f * g + 0.5f * b + 128f).toInt().coerceIn(0, 255)
                val crv = (0.5f * r - 0.4187f * g - 0.0813f * b + 128f).toInt().coerceIn(0, 255)
                vecCnt[(63 - (crv shr 2)) * 64 + (cb shr 2)]++
            }
        }
        if (needMask) {
            val pk = when (st.peak) { 1 -> 70; 2 -> 45; 3 -> 28; else -> 0 }
            for (i in 0 until n) {
                val y = ly[i]; var o = 0
                if (fc) o = falseColor(y)
                if (z > 0 && y >= zy) { val x = i % AW; val yy = i / AW
                    if (st.zebra == 4 && y >= 250) { if (((x - yy + 4096) shr 2) and 1 == 0) o = 0xEEFF5050.toInt() }
                    else if (((x + yy) shr 2) and 1 == 0) o = 0xEEFFFFFF.toInt() }
                maskPx[i] = o
            }
            val pcolor = when (st.pcol) { 1 -> 0xFF34C759.toInt(); 2 -> 0xFFFFFFFF.toInt(); else -> 0xFFFF3B30.toInt() }
            if (pk > 0) for (yy in 1 until AH - 1) for (x in 1 until AW - 1) {
                val i = yy * AW + x
                val gx = ly[i + 1] - ly[i - 1]; val gy = ly[i + AW] - ly[i - AW]
                if (abs(gx) + abs(gy) > pk) maskPx[i] = pcolor
            }
            maskBmp.setPixels(maskPx, 0, AW, 0, 0, AW, AH)
        }
        haveMask = needMask
        if (wv > 0) {
            val k = if (wv == 1) 30 else 12
            for (col in 0 until WC_) for (row in 0 until WR) {
                val cn = waveCnt[col * WR + row]
                wavePx[row * WC_ + col] = if (cn == 0) 0 else {
                    val a = min(255, 50 + cn * k)
                    val rgb = if (wv == 1) 0x7CFFB0 else when (col / 64) { 0 -> 0xFF5050; 1 -> 0x50FF70; else -> 0x5088FF }
                    (a shl 24) or rgb
                }
            }
            waveBmp.setPixels(wavePx, 0, WC_, 0, 0, WC_, WR)
        }
        if (vc) {
            for (i in 0 until 64 * 64) {
                val cn = vecCnt[i]
                vecPx[i] = if (cn == 0) 0 else (min(255, 70 + (32 - Integer.numberOfLeadingZeros(cn)) * 30) shl 24) or 0xFFFFFF
            }
            vecBmp.setPixels(vecPx, 0, 64, 0, 0, 64, 64)
        }
        onHist?.let { f -> val copy = hist.copyOf(); ui.post { f(copy) } }
        postInvalidate()
    }

    /** 거짓 색: 밝기 → 색 (표는 아래 범례와 같음) */
    private fun falseColor(y: Int): Int {
        val ire = y * 100 / 255
        return when {
            ire <= 2 -> 0xFF7A32B8.toInt()
            ire <= 10 -> 0xFF2255D8.toInt()
            ire in 40..46 -> 0xFF2FB36A.toInt()
            ire in 52..60 -> 0xFFE88AA8.toInt()
            ire in 93..97 -> 0xFFF2D13A.toInt()
            ire >= 98 -> 0xFFE03030.toInt()
            else -> { val g = y; 0xFF000000.toInt() or (g shl 16) or (g shl 8) or g }
        }
    }

    // ---------- 수평계 ----------
    private var sm: SensorManager? = null
    private fun wantSensor(on: Boolean) {
        val m = sm ?: context.getSystemService(SensorManager::class.java).also { sm = it }
        m.unregisterListener(this)
        if (on) m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    @Suppress("DEPRECATION")
    override fun onSensorChanged(e: SensorEvent) {
        val ax = e.values[0]; val ay = e.values[1]
        val rot = (context.getSystemService(android.view.WindowManager::class.java).defaultDisplay.rotation)
        val sx: Float; val sy: Float
        when (rot) { Surface.ROTATION_90 -> { sx = -ay; sy = ax }; Surface.ROTATION_270 -> { sx = ay; sy = -ax }
            Surface.ROTATION_180 -> { sx = -ax; sy = -ay }; else -> { sx = ax; sy = ay } }
        flat = abs(sy) < 3f
        val a = Math.toDegrees(atan2(sx.toDouble(), sy.toDouble())).toFloat()
        tilt += (a - tilt) * 0.25f
        invalidate()
    }

    // ---------- 그리기 ----------
    /** 화면에 그려지는 영상 자리 (디스퀴즈로 세로가 줄어든 것 포함) */
    private fun content(): RectF {
        val b = base(); val k = 1f / st.desqF
        val cy = b.centerY(); val hh = b.height() * k / 2
        return RectF(b.left, cy - hh, b.right, cy + hh)
    }
    /** 미리 보기 면에서의 영상 자리 (영상 분석용) */
    private fun base(): RectF {
        val w = width.toFloat(); val h = height.toFloat(); val a = aspect()
        return if (w / h > a) { val cw = h * a; RectF((w - cw) / 2, 0f, (w + cw) / 2, h) } else { val ch = w / a; RectF(0f, (h - ch) / 2, w, (h + ch) / 2) }
    }
    private fun fitIn(r: RectF, a: Float): RectF {
        val w = r.width(); val h = r.height()
        return if (w / h > a) { val cw = h * a; RectF(r.centerX() - cw / 2, r.top, r.centerX() + cw / 2, r.bottom) } else { val ch = w / a; RectF(r.left, r.centerY() - ch / 2, r.right, r.centerY() + ch / 2) }
    }

    override fun onDraw(cv: Canvas) {
        if (width == 0 || !st.anyOn) return
        val r = content()
        val d = context.fdp(1f)
        // 비율 틀: 바깥을 어둡게
        if (st.frame > 0) {
            val f = fitIn(r, MonState.FRAMES[st.frame].second)
            fill.color = 0xAA000000.toInt(); fill.style = Paint.Style.FILL
            cv.drawRect(r.left, r.top, r.right, f.top, fill); cv.drawRect(r.left, f.bottom, r.right, r.bottom, fill)
            cv.drawRect(r.left, f.top, f.left, f.bottom, fill); cv.drawRect(f.right, f.top, r.right, f.bottom, fill)
            line.color = 0xCCFFD060.toInt(); cv.drawRect(f, line); line.color = 0x99FFFFFF.toInt()
        }
        if (haveMask && st.analyzing) cv.drawBitmap(maskBmp, null, r, sharp)
        // 격자
        if (st.grid > 0) {
            val n = if (st.grid == 1) 3 else 8
            val m = if (st.grid == 1) 3f else 4.5f
            line.alpha = 110
            for (i in 1 until n) { val x = r.left + r.width() * i / n; cv.drawLine(x, r.top, x, r.bottom, line) }
            var j = 1f
            while (j < m - 0.01f) { val y = r.top + r.height() * j / m; cv.drawLine(r.left, y, r.right, y, line); j += 1f }
            if (st.grid == 2) { val y = r.centerY(); cv.drawLine(r.left, y, r.right, y, line) }
            line.alpha = 255
        }
        if (st.center > 0) {
            val cx = r.centerX(); val cy = r.centerY(); val s = d * 12
            line.color = 0xDDFFFFFF.toInt(); cv.drawLine(cx - s, cy, cx + s, cy, line); cv.drawLine(cx, cy - s, cx, cy + s, line); line.color = 0x99FFFFFF.toInt()
        }
        if (st.safe > 0) {
            line.color = 0x99FFD060.toInt()
            fun sq(p: Float) { box.set(r.centerX() - r.width() * p / 2, r.centerY() - r.height() * p / 2, r.centerX() + r.width() * p / 2, r.centerY() + r.height() * p / 2); cv.drawRect(box, line) }
            if (st.safe == 1 || st.safe == 3) sq(0.9f)
            if (st.safe == 2 || st.safe == 3) sq(0.8f)
            line.color = 0x99FFFFFF.toInt()
        }
        if (st.level > 0 && !flat) {
            val cx = r.centerX(); val cy = r.centerY(); val ok = abs(tilt) < 1f
            line.strokeWidth = d * 2; line.color = if (ok) 0xFF34C759.toInt() else 0xFFFFD060.toInt()
            cv.save(); cv.rotate(tilt, cx, cy)
            val half = r.width() * (if (ok) 0.16f else 0.12f)
            cv.drawLine(cx - half, cy, cx - d * 22, cy, line); cv.drawLine(cx + d * 22, cy, cx + half, cy, line)
            cv.restore()
            line.color = 0xAAFFFFFF.toInt(); line.strokeWidth = d
            cv.drawLine(cx - d * 14, cy, cx + d * 14, cy, line)
            txt.color = line.color; txt.textAlign = Paint.Align.CENTER
            cv.drawText("%+.0f°".format(-tilt), cx, cy - d * 10, txt)
            line.color = 0x99FFFFFF.toInt(); line.strokeWidth = d
        }
        if (st.fcolor > 0) legend(cv, r)
        scopes(cv, d)
    }

    private fun legend(cv: Canvas, r: RectF) {
        val d = context.fdp(1f)
        val names = listOf("Black" to 0xFF7A32B8.toInt(), "Dark" to 0xFF2255D8.toInt(), "Mid" to 0xFF2FB36A.toInt(), "Skin" to 0xFFE88AA8.toInt(), "Bright" to 0xFFF2D13A.toInt(), "Clip" to 0xFFE03030.toInt())
        val w = d * 40; val total = w * names.size
        var x = r.centerX() - total / 2; val y = r.top + d * 58
        fill.color = 0xAA000000.toInt(); cv.drawRoundRect(x - d * 6, y - d * 5, x + total + d * 6, y + d * 28, d * 8, d * 8, fill)
        txt.textAlign = Paint.Align.CENTER; txt.color = 0xFFFFFFFF.toInt()
        for ((n, col) in names) {
            fill.color = col; cv.drawRect(x + d * 2, y, x + w - d * 2, y + d * 9, fill)
            cv.drawText(n, x + w / 2, y + d * 22, txt); x += w
        }
    }

    private fun scopes(cv: Canvas, d: Float) {
        var x = d * 14; val y = d * 58
        fun panel(w: Float, h: Float, draw: (RectF) -> Unit) {
            box.set(x, y, x + w, y + h)
            fill.style = Paint.Style.FILL; fill.color = 0xB0000000.toInt(); cv.drawRoundRect(box, d * 8, d * 8, fill)
            val inner = RectF(box.left + d * 6, box.top + d * 6, box.right - d * 6, box.bottom - d * 6)
            draw(inner); x += w + d * 6
        }
        if (st.wave > 0) panel(d * 210, d * 104) { b ->
            line.alpha = 70
            for (i in 0..4) { val yy = b.bottom - b.height() * i / 4; cv.drawLine(b.left, yy, b.right, yy, line) }
            line.alpha = 255
            cv.drawBitmap(waveBmp, null, b, soft)
            txt.textAlign = Paint.Align.LEFT; txt.alpha = 150; txt.textSize = d * 8.5f
            cv.drawText("100", b.left + d * 2, b.top + d * 9, txt); cv.drawText("0", b.left + d * 2, b.bottom - d * 2, txt)
            txt.alpha = 255; txt.textSize = d * 9.5f
        }
        if (st.hist > 0) panel(d * 136, d * 104) { b ->
            var mx = 1; for (v in hist) if (v > mx) mx = v
            val bw = b.width() / 64
            for (i in 0 until 64) {
                val hh = b.height() * Math.sqrt((hist[i].toDouble() / mx)).toFloat()
                fill.color = if (i == 0 || i == 63) 0xFFFF5050.toInt() else 0xCCFFFFFF.toInt()
                cv.drawRect(b.left + i * bw, b.bottom - hh, b.left + (i + 1) * bw - d * 0.4f, b.bottom, fill)
            }
        }
        if (st.vec > 0) panel(d * 104, d * 104) { b ->
            val cx = b.centerX(); val cy = b.centerY(); val rad = min(b.width(), b.height()) / 2
            line.alpha = 90; cv.drawCircle(cx, cy, rad, line); cv.drawCircle(cx, cy, rad * 0.5f, line)
            cv.drawLine(cx - rad, cy, cx + rad, cy, line); cv.drawLine(cx, cy - rad, cx, cy + rad, line)
            line.alpha = 255
            // 피부색 선 (왼쪽 위 123°)
            line.color = 0xCCFFB070.toInt(); val a = Math.toRadians(123.0)
            cv.drawLine(cx, cy, cx + (cos(a) * rad).toFloat(), cy - (sin(a) * rad).toFloat(), line); line.color = 0x99FFFFFF.toInt()
            cv.drawBitmap(vecBmp, null, RectF(cx - rad, cy - rad, cx + rad, cy + rad), soft)
            // 색 표적 (75%)
            for ((rgb, nm) in listOf(Triple(191, 0, 0) to "R", Triple(191, 191, 0) to "Y", Triple(0, 191, 0) to "G", Triple(0, 191, 191) to "C", Triple(0, 0, 191) to "B", Triple(191, 0, 191) to "M")) {
                val (r0, g0, b0) = rgb
                val cb = -0.1687f * r0 - 0.3313f * g0 + 0.5f * b0; val crv = 0.5f * r0 - 0.4187f * g0 - 0.0813f * b0
                val px = cx + cb / 128f * rad; val py = cy - crv / 128f * rad
                txt.textAlign = Paint.Align.CENTER; txt.alpha = 200; txt.textSize = d * 8f
                cv.drawText(nm, px, py + d * 3, txt)
            }
            txt.alpha = 255; txt.textSize = d * 9.5f
        }
    }

    fun release() { th.quitSafely() }
}

/** 오른쪽에 뜨는 모니터 도구 판 (두 줄) */
@SuppressLint("ViewConstructor")
class MonBar(c: Context, private val st: MonState, private val onZoom: (Int) -> Unit, private val onClose: () -> Unit) : LinearLayout(c) {
    private val row = android.widget.GridLayout(c).apply { columnCount = 2 }
    private val items = ArrayList<Pair<TextView, () -> Boolean>>()
    private val values = ArrayList<() -> String?>()

    init {
        orientation = VERTICAL
        background = round(0xF517181A.toInt(), c.fdp(12))
        setPadding(c.dp(5), c.dp(5), c.dp(3), c.dp(1))
        isClickable = true
        add("Grid", { st.grid = (st.grid + 1) % 3; st.save() }) { if (st.grid == 0) null else listOf("", "Thirds", "Dense")[st.grid] }
        add("Center", { st.center = 1 - st.center; st.save() }) { if (st.center == 0) null else "켬" }
        add("Safe Area", { st.safe = (st.safe + 1) % 4; st.save() }) { if (st.safe == 0) null else listOf("", "90%", "80%", "Both")[st.safe] }
        add("Frame Guide", { st.frame = (st.frame + 1) % MonState.FRAMES.size; st.save() }) { if (st.frame == 0) null else MonState.FRAMES[st.frame].first }
        add("Zebra", { st.zebra = (st.zebra + 1) % 5; st.save() }) { if (st.zebra == 0) null else listOf("", "70%", "90%", "100%", "70 + 100")[st.zebra] }
        add("False Color", { st.fcolor = 1 - st.fcolor; st.save() }) { if (st.fcolor == 0) null else "켬" }
        add("Focus Peaking", { st.peak = (st.peak + 1) % 4; st.save() }) { if (st.peak == 0) null else listOf("", "Low", "Mid", "High")[st.peak] }
        add("Peaking Color", { st.pcol = (st.pcol + 1) % 3; st.save() }) { listOf(null, "Green", "White")[st.pcol] }
        add("Waveform", { st.wave = (st.wave + 1) % 3; st.save() }) { if (st.wave == 0) null else listOf("", "Luma", "RGB")[st.wave] }
        add("Histogram", { st.hist = 1 - st.hist; st.save() }) { if (st.hist == 0) null else "켬" }
        add("Vectorscope", { st.vec = 1 - st.vec; st.save() }) { if (st.vec == 0) null else "켬" }
        add("Level", { st.level = 1 - st.level; st.save() }) { if (st.level == 0) null else "켬" }
        add("Desqueeze", { st.desq = (st.desq + 1) % 5; st.save(); onZoom(st.zoom) }) { if (st.desq == 0) null else listOf("", "1.33×", "1.5×", "1.8×", "2×")[st.desq] }
        add("Mirror", { st.mirror = 1 - st.mirror; st.save(); onZoom(st.zoom) }) { if (st.mirror == 0) null else "켬" }
        add("Flip", { st.flip = 1 - st.flip; st.save(); onZoom(st.zoom) }) { if (st.flip == 0) null else "켬" }
        add("Magnify", { st.zoom = if (st.zoom >= 3) 1 else st.zoom + 1; onZoom(st.zoom); st.onChange() }) { if (st.zoom == 1) null else "${st.zoom}×" }
        val sc = android.widget.ScrollView(c).apply { isVerticalScrollBarEnabled = false; addView(row) }
        addView(sc, LayoutParams(MP, 0, 1f))
        val foot = LinearLayout(c)
        foot.addView(c.text("All Off", 11.5f, C.SUB, F.semi).apply {
            gravity = Gravity.CENTER; setPadding(0, c.dp(7), 0, c.dp(7)); setOnClickListener { st.allOff(); onZoom(1); refresh() }
        }, lp(0, WC, 1f))
        foot.addView(c.text("Close", 11.5f, C.TXT, F.semi).apply { gravity = Gravity.CENTER; setPadding(0, c.dp(7), 0, c.dp(7)); setOnClickListener { onClose() } }, lp(0, WC, 1f))
        addView(foot, LayoutParams(MP, WC))
        refresh()
    }

    private fun add(name: String, act: () -> Unit, value: () -> String?) {
        val t = context.text(name, 12.5f, C.TXT, F.semi).apply {
            gravity = Gravity.CENTER; textSize = 10.5f; maxLines = 2; setPadding(context.dp(2), 0, context.dp(2), 0)
            setOnClickListener { act(); refresh() }
            tag = name
        }
        row.addView(t, android.widget.GridLayout.LayoutParams().apply { width = context.dp(83); height = context.dp(33); setGravity(Gravity.TOP); rightMargin = context.dp(3); bottomMargin = context.dp(3) })
        items.add(t to { value() != null })
        values.add(value)
    }
    fun refresh() {
        items.forEachIndexed { i, (t, _) ->
            val v = values[i]()
            val name = t.tag as String
            t.text = if (v == null || v == "켬") name else "$name\n$v"
            t.background = round(if (v != null) C.ACC else 0x22FFFFFF, context.fdp(10))
            t.setTextColor(if (v != null) Color.WHITE else C.TXT)
        }
    }
}
