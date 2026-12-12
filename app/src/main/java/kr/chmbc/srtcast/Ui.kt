package kr.chmbc.srtcast

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

object C {
    const val BG = 0xFF0B1020.toInt()
    const val PANEL = 0xFF141A2C.toInt()
    const val PANEL2 = 0xFF1B2238.toInt()
    const val LINE = 0xFF252D45.toInt()
    const val TXT = 0xFFE8ECF5.toInt()
    const val SUB = 0xFF8A93AB.toInt()
    const val LIVE = 0xFFFF3B30.toInt()
    const val OK = 0xFF34C759.toInt()
    const val WARN = 0xFFFFB020.toInt()
    const val ACC = 0xFFFF8A3D.toInt()
    const val IDLE_BTN = 0xFF2A3250.toInt()
}

object F {
    var reg: Typeface = Typeface.DEFAULT
    var semi: Typeface = Typeface.DEFAULT_BOLD
    var bold: Typeface = Typeface.DEFAULT_BOLD
    fun load(c: Context) {
        reg = ResourcesCompat.getFont(c, R.font.pretendard_regular) ?: reg
        semi = ResourcesCompat.getFont(c, R.font.pretendard_semibold) ?: semi
        bold = ResourcesCompat.getFont(c, R.font.pretendard_bold) ?: bold
    }
}

fun Context.dp(v: Number) = (v.toFloat() * resources.displayMetrics.density).toInt()
fun Context.fdp(v: Number) = v.toFloat() * resources.displayMetrics.density

fun round(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

fun Context.text(s: String = "", size: Float = 13f, color: Int = C.TXT, tf: Typeface = F.reg) = TextView(this).apply {
    text = s; textSize = size; setTextColor(color); typeface = tf; includeFontPadding = false
}

fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
const val MP = -1
const val WC = -2

/** 지난 60초 그래프 */
class SparkView(c: Context) : View(c) {
    val data = ArrayDeque<Float>()
    var max = 1f
    var color = C.ACC
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = c.fdp(1.8f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint().apply { color = 0x14FFFFFF; strokeWidth = 1f }
    private val p = Path()
    fun push(v: Float) { data.addLast(v); while (data.size > 120) data.removeFirst(); invalidate() }
    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        for (i in 1..3) cv.drawLine(0f, h * i / 4, w, h * i / 4, grid)
        if (data.size < 2) return
        val m = maxOf(data.max() * 1.3f, 0.5f)
        val step = w / 119f
        p.reset()
        data.forEachIndexed { i, v ->
            val x = w - (data.size - 1 - i) * step; val y = h - v / m * h
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        line.color = color; cv.drawPath(p, line)
        p.lineTo(w, h); p.lineTo(w - (data.size - 1) * step, h); p.close()
        fill.color = (color and 0x00FFFFFF) or 0x22000000; cv.drawPath(p, fill)
    }
}

/** 왼쪽·오른쪽 소리 막대 (dBFS) */
class MeterView(c: Context) : View(c) {
    var l = -60f; var r = -60f; var clip = false
    private var hl = -60f; private var hr = -60f
    private val pt = Paint(Paint.ANTI_ALIAS_FLAG)
    fun set(a: Float, b: Float, c: Boolean) {
        l = a; r = b; clip = c
        hl = maxOf(a, hl - 0.6f); hr = maxOf(b, hr - 0.6f)
        invalidate()
    }
    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val bw = (w - context.fdp(3)) / 2
        listOf(l to hl, r to hr).forEachIndexed { i, (v, hold) ->
            val x = i * (bw + context.fdp(3))
            pt.color = 0x33FFFFFF; cv.drawRoundRect(x, 0f, x + bw, h, 3f, 3f, pt)
            val top = h * (1 - (v + 60) / 60)
            // -18 아래 초록 · -6 까지 노랑 · 그 위 빨강
            fun yOf(db: Float) = h * (1 - (db + 60) / 60)
            pt.color = C.OK; cv.drawRect(x, maxOf(top, yOf(-18f)), x + bw, h, pt)
            if (v > -18) { pt.color = C.WARN; cv.drawRect(x, maxOf(top, yOf(-6f)), x + bw, yOf(-18f), pt) }
            if (v > -6) { pt.color = C.LIVE; cv.drawRect(x, top, x + bw, yOf(-6f), pt) }
            pt.color = Color.WHITE; val hy = yOf(hold); cv.drawRect(x, hy, x + bw, hy + context.fdp(1.5f), pt)
        }
        if (clip) { pt.color = C.LIVE; cv.drawRect(0f, 0f, w, context.fdp(3), pt) }
    }
}

/** 송출 단추: 누르면 시작, 송출 중엔 1초 길게 눌러야 끝 (실수 방지) */
@SuppressLint("ViewConstructor")
class GoButton(c: Context, val onStart: () -> Unit, val onStop: () -> Unit, val onTapLive: () -> Unit) : FrameLayout(c) {
    private val fill = View(c)
    val label = c.text("송출 시작", 16f, Color.WHITE, F.bold).apply { gravity = Gravity.CENTER }
    private var live = false
    private var holding = false
    private val stopRun = Runnable { holding = false; fill.animate().cancel(); fill.scaleX = 0f; onStop() }

    init {
        background = round(C.IDLE_BTN, c.fdp(14)); clipToOutline = true
        fill.setBackgroundColor(0x40FFFFFF); fill.pivotX = 0f; fill.scaleX = 0f
        addView(fill, LayoutParams(MP, MP)); addView(label, LayoutParams(MP, MP))
    }

    fun setLook(text: String, color: Int, live: Boolean) {
        this.live = live; label.text = text; background = round(color, context.fdp(14))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                if (!live) { onStart(); return true }
                holding = true
                fill.animate().scaleX(1f).setDuration(1000).start()
                postDelayed(stopRun, 1000)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (holding) {
                    holding = false; removeCallbacks(stopRun)
                    fill.animate().cancel(); fill.animate().scaleX(0f).setDuration(150).start()
                    if (e.action == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 300) onTapLive()
                }
            }
        }
        return true
    }
}
