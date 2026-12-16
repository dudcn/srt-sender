package kr.chmbc.srtcast

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** 화면 부품: 선 아이콘 · 위 수치 칸 · 세로 눈금자 · 송출 단추 · 히스토그램 · 소리 막대 */

class IconView(c: Context, private val kind: String) : View(c) {
    var on = false
        set(v) { field = v; invalidate() }
    private val pt = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    override fun onDraw(cv: Canvas) {
        val u = minOf(width, height) / 28f
        cv.save(); cv.translate((width - 28 * u) / 2, (height - 28 * u) / 2); cv.scale(u, u)
        pt.color = if (on) C.ACC else Color.WHITE; pt.style = Paint.Style.STROKE; pt.strokeWidth = 1.8f
        fun line(vararg v: Float) {
            val p = Path(); p.moveTo(v[0], v[1])
            var i = 2
            while (i < v.size) { p.lineTo(v[i], v[i + 1]); i += 2 }
            cv.drawPath(p, pt)
        }
        fun rr(l: Float, t: Float, r: Float, b: Float, k: Float) = cv.drawRoundRect(l, t, r, b, k, k, pt)
        fun corners() {
            line(4f, 9f, 4f, 5f, 8f, 4f); line(20f, 4f, 23f, 5f, 24f, 9f)
            line(24f, 19f, 23f, 23f, 20f, 24f); line(8f, 24f, 5f, 23f, 4f, 19f)
        }
        when (kind) {
            "frame" -> { corners(); rr(9f, 10f, 19f, 18f, 1f) }
            "focus" -> { corners(); cv.drawCircle(14f, 14f, 4f, pt) }
            "ev" -> { rr(4f, 4f, 24f, 24f, 5f); line(6f, 22f, 22f, 6f); line(7f, 10f, 13f, 10f); line(10f, 7f, 10f, 13f); line(15f, 20f, 21f, 20f) }
            "lens" -> { cv.drawCircle(14f, 14f, 11f, pt); pt.style = Paint.Style.FILL; cv.drawCircle(14f, 14f, 5f, pt) }
            "flip" -> {
                cv.drawArc(5f, 5f, 23f, 23f, 195f, 130f, false, pt); cv.drawArc(5f, 5f, 23f, 23f, 15f, 130f, false, pt)
                line(22f, 4f, 22f, 10f, 16f, 10f); line(6f, 24f, 6f, 18f, 12f, 18f)
            }
            "zebra" -> {
                rr(4f, 6f, 24f, 22f, 3f)
                line(7f, 22f, 15f, 6f); line(13f, 22f, 21f, 6f); line(19f, 22f, 24f, 12f); line(4f, 16f, 9f, 6f)
            }
            "cam" -> { rr(2f, 7f, 19f, 21f, 3f); line(19f, 12f, 26f, 8f, 26f, 20f, 19f, 16f) }
            "send" -> {
                cv.drawCircle(14f, 11f, 2f, pt)
                cv.drawArc(7f, 4f, 21f, 18f, 135f, 90f, false, pt); cv.drawArc(7f, 4f, 21f, 18f, -45f, 90f, false, pt)
                cv.drawArc(2f, -1f, 26f, 23f, 135f, 90f, false, pt); cv.drawArc(2f, -1f, 26f, 23f, -45f, 90f, false, pt)
                line(14f, 14f, 9f, 26f, 19f, 26f, 14f, 14f)
            }
            "media" -> { rr(3f, 5f, 25f, 23f, 3f); line(11f, 10f, 19f, 14f, 11f, 18f, 11f, 10f) }
            "gear" -> {
                cv.drawCircle(14f, 14f, 8f, pt); cv.drawCircle(14f, 14f, 3f, pt)
                for (i in 0 until 8) { cv.save(); cv.rotate(45f * i, 14f, 14f); line(14f, 3f, 14f, 6f); cv.restore() }
            }
        }
        cv.restore()
    }
}

/** 위 줄의 한 칸: 이름(+자동 A) 과 값 */
@SuppressLint("ViewConstructor")
class ParamChip(c: Context, private val name: String, tap: () -> Unit) : LinearLayout(c) {
    private val head = c.text(name, 10f, 0xFFC9CCD3.toInt(), F.semi)
    private val value = c.text("—", 16f, Color.WHITE, F.bold).apply { fontFeatureSettings = "tnum"; isSingleLine = true }
    private var last = ""

    init {
        orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; minimumWidth = c.dp(46); setPadding(c.dp(7), c.dp(4), c.dp(7), c.dp(5))
        head.setShadowLayer(c.fdp(2), 0f, 0f, 0x99000000.toInt()); value.setShadowLayer(c.fdp(2), 0f, 0f, 0x99000000.toInt())
        addView(head, lp(WC, WC)); addView(value, lp(WC, WC).apply { topMargin = c.dp(2) })
        setOnClickListener { tap() }
    }

    fun show(v: String, auto: Boolean, selected: Boolean, enabled: Boolean = true) {
        val key = "$v $auto $selected $enabled"
        if (key == last) return
        last = key
        value.text = v
        head.text = if (!auto) name else android.text.SpannableStringBuilder("$name  A").also {
            it.setSpan(android.text.style.ForegroundColorSpan(if (selected) Color.WHITE else C.ACC), it.length - 1, it.length, 0)
        }
        head.setTextColor(if (selected) Color.WHITE else 0xFFC9CCD3.toInt())
        background = if (selected) round(C.ACC, context.fdp(8)) else null
        alpha = if (enabled) 1f else 0.45f
    }
}

/** 위아래로 끄는 눈금자 (큰 값이 위). 가운데 파란 바늘이 지금 값, 눌러서 고르기도 됨. */
class VRuler(c: Context) : View(c) {
    private var values: List<Float> = emptyList()
    var label: (Float) -> String = { "" }
    var onPick: (Float) -> Unit = {}
    private var pos = 0f
    private val gap = c.fdp(30)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = c.fdp(1.5f) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = F.bold; textAlign = Paint.Align.RIGHT }
    private val back = Paint()

    fun show(vs: List<Float>, now: Float) {
        values = vs
        pos = if (vs.isEmpty()) 0f else vs.indices.minBy { abs(vs[it] - now) }.toFloat()
        invalidate()
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val cy = height / 2f
        back.color = 0xA0000000.toInt(); cv.drawRect(0f, 0f, w, height.toFloat(), back)
        back.color = 0xC0000000.toInt(); cv.drawRect(0f, cy - gap / 2, w, cy + gap / 2, back)
        values.forEachIndexed { i, v ->
            val y = cy - (i - pos) * gap
            if (y < -gap || y > height + gap) return@forEachIndexed
            val here = i == pos.roundToInt()
            txt.textSize = context.fdp(if (here) 17 else 12); txt.color = if (here) Color.WHITE else 0xFFB8C0D4.toInt()
            cv.drawText(label(v), w - context.fdp(24), y + txt.textSize * 0.36f, txt)
            tick.color = if (here) C.ACC else C.SUB
            tick.strokeWidth = context.fdp(if (here) 3 else 1.5f)
            cv.drawLine(w - context.fdp(if (here) 20 else 16), y, w - context.fdp(2), y, tick)
        }
    }

    private var y0 = 0f; private var p0 = 0f; private var last = -1; private var moved = false
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (values.isEmpty()) return true
        fun pick(i: Int) { if (i != last) { last = i; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onPick(values[i]) } }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { y0 = e.y; p0 = pos; last = pos.roundToInt(); moved = false; parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.y - y0) > context.fdp(6)) moved = true
                if (moved) { pos = (p0 + (e.y - y0) / gap).coerceIn(0f, values.lastIndex.toFloat()); pick(pos.roundToInt()); invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) { pos = (pos + (height / 2f - e.y) / gap).roundToInt().coerceIn(0, values.lastIndex).toFloat(); last = -1; pick(pos.toInt()) }
                pos = pos.roundToInt().toFloat(); invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { pos = pos.roundToInt().toFloat(); invalidate() }
        }
        return true
    }
}

/** 둥근 송출 단추: 누르면 시작, 송출 중엔 1초 길게 눌러야 끝 (실수 방지) */
@SuppressLint("ViewConstructor")
class RecButton(c: Context, private val onStart: () -> Unit, private val onStop: () -> Unit, private val onTapLive: () -> Unit) : View(c) {
    private var color = 0xFFE0352B.toInt()
    private var live = false
    private var holding = false
    private var downAt = 0L
    private val pt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val stopRun = Runnable { holding = false; onStop(); invalidate() }

    fun setLook(color: Int, live: Boolean) {
        this.color = color; this.live = live
        contentDescription = if (live) "길게 눌러 송출 끝내기" else "송출 시작"
        invalidate()
    }

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = minOf(cx, cy)
        pt.style = Paint.Style.FILL; pt.color = Color.BLACK; cv.drawCircle(cx, cy, r, pt)
        pt.style = Paint.Style.STROKE; pt.strokeWidth = context.fdp(3); pt.color = Color.WHITE
        cv.drawCircle(cx, cy, r - context.fdp(2), pt)
        pt.style = Paint.Style.FILL; pt.color = color
        if (live) { val s = r * 0.38f; cv.drawRoundRect(cx - s, cy - s, cx + s, cy + s, context.fdp(6), context.fdp(6), pt) }
        else cv.drawCircle(cx, cy, r * 0.5f, pt)
        if (holding) {
            val k = ((android.os.SystemClock.uptimeMillis() - downAt) / 1000f).coerceAtMost(1f)
            pt.style = Paint.Style.STROKE; pt.strokeWidth = context.fdp(4); pt.color = C.LIVE
            val i = context.fdp(2); box.set(cx - r + i, cy - r + i, cx + r - i, cy + r - i)
            cv.drawArc(box, -90f, 360f * k, false, pt)
            postInvalidateOnAnimation()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                if (!live) { onStart(); return true }
                holding = true; downAt = android.os.SystemClock.uptimeMillis(); invalidate()
                postDelayed(stopRun, 1000)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (holding) {
                holding = false; removeCallbacks(stopRun); invalidate()
                if (e.action == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 300) onTapLive()
            }
        }
        return true
    }
}

/** 밝기 히스토그램 (64칸) */
class HistView(c: Context) : View(c) {
    private var data = IntArray(64)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = c.fdp(1f) }
    private val p = Path()
    fun set(v: IntArray) { data = v; invalidate() }
    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        var mx = 1; for (v in data) if (v > mx) mx = v
        p.reset()
        data.forEachIndexed { i, v ->
            val x = w * i / 63f; val y = h - h * kotlin.math.sqrt(v.toDouble() / mx).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        cv.drawPath(p, line)
        p.lineTo(w, h); p.lineTo(0f, h); p.close()
        cv.drawPath(p, fill)
    }
}

/** 왼쪽·오른쪽 소리 막대 가로 (dBFS, -48 ~ 0) */
class HMeter(c: Context) : View(c) {
    private var l = -60f; private var r = -60f; private var clip = false
    private var hl = -60f; private var hr = -60f
    private val pt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = c.fdp(8.5f); color = C.SUB; typeface = F.semi; textAlign = Paint.Align.CENTER }
    fun set(a: Float, b: Float, c: Boolean) {
        l = a; r = b; clip = c
        hl = maxOf(a, hl - 0.6f); hr = maxOf(b, hr - 0.6f)
        invalidate()
    }
    override fun onDraw(cv: Canvas) {
        val x0 = context.fdp(10); val x1 = width - context.fdp(4)
        fun xOf(db: Float) = x0 + (x1 - x0) * ((db + 48) / 48).coerceIn(0f, 1f)
        val bh = context.fdp(6); val gapY = context.fdp(5)
        listOf(l to hl, r to hr).forEachIndexed { i, (v, hold) ->
            val y = i * (bh + gapY)
            listOf(Triple(-48f, -18f, C.OK), Triple(-18f, -6f, C.WARN), Triple(-6f, 0f, C.LIVE)).forEach { (a, b, col) ->
                pt.color = (col and 0x00FFFFFF) or 0x40000000; cv.drawRect(xOf(a), y, xOf(b), y + bh, pt)
                if (v > a) { pt.color = col; cv.drawRect(xOf(a), y, xOf(minOf(v, b)), y + bh, pt) }
            }
            if (hold > -48f) { pt.color = Color.WHITE; val hx = xOf(hold); cv.drawRect(hx - context.fdp(1.5f), y, hx, y + bh, pt) }
            txt.textSize = context.fdp(9); cv.drawText("${i + 1}", context.fdp(3), y + bh, txt)
        }
        txt.textSize = context.fdp(8.5f)
        val ty = 2 * bh + gapY + context.fdp(10)
        for (db in intArrayOf(-36, -24, -12)) cv.drawText("$db", xOf(db.toFloat()), ty, txt)
        cv.drawText("0", x1 - context.fdp(3), ty, txt)
        if (clip) { pt.color = C.LIVE; cv.drawRect(x1, 0f, width.toFloat(), 2 * bh + gapY, pt) }
    }
}

/** 아래 카드 바탕 */
fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; background = round(0xE6141518.toInt(), fdp(10))
    setPadding(dp(10), dp(7), dp(10), dp(7))
}

/** 카드 맨 윗줄의 작은 제목 */
fun Context.cardTitle(s: String): TextView = text(s, 9.5f, C.SUB, F.semi)

/** 오른쪽 세로 판의 단추 한 개 */
fun Context.sideItem(label: String, on: Boolean, tap: () -> Unit): TextView = text(label, 11.5f, Color.WHITE, F.semi).apply {
    gravity = Gravity.CENTER; setPadding(dp(4), dp(9), dp(4), dp(9))
    background = round(if (on) C.ACC else 0x1FFFFFFF, fdp(8))
    setOnClickListener { tap() }
}
