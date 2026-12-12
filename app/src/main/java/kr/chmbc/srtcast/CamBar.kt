package kr.chmbc.srtcast

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** 좌우로 끄는 눈금자. 가운데 노란 바늘이 지금 값. */
class Ruler(c: Context) : View(c) {
    var values: List<Float> = emptyList()
    var label: (Float) -> String = { "" }
    var isMajor: (Float) -> Boolean = { false }
    var mark = -1                              // 추천 값 (초록 점)
    var onPick: (Float) -> Unit = {}
    private var pos = 0f
    private val gap = c.fdp(11)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = c.fdp(1.5f); strokeCap = Paint.Cap.ROUND }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = c.fdp(11); typeface = F.semi; textAlign = Paint.Align.CENTER }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFCC3D.toInt(); strokeWidth = c.fdp(3); strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.OK }

    fun show(vs: List<Float>, now: Float) {
        values = vs
        pos = if (vs.isEmpty()) 0f else vs.indices.minBy { kotlin.math.abs(vs[it] - now) }.toFloat()
        invalidate()
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2
        values.forEachIndexed { i, v ->
            val x = cx + (i - pos) * gap
            if (x < -gap || x > w + gap) return@forEachIndexed
            val fade = (1f - kotlin.math.abs(x - cx) / (w / 2)).coerceIn(0.15f, 1f)
            val big = isMajor(v)
            tick.color = if (big) 0xFFAAB3C8.toInt() else 0xFF56607A.toInt(); tick.alpha = (255 * fade).toInt()
            cv.drawLine(x, h - context.fdp(6), x, h - context.fdp(if (big) 22 else 12), tick)
            if (big) { txt.color = C.SUB; txt.alpha = (255 * fade).toInt(); cv.drawText(label(v), x, h - context.fdp(28), txt) }
            if (i == mark) cv.drawCircle(x, h - context.fdp(2), context.fdp(2.5f), dot)
        }
        cv.drawLine(cx, context.fdp(4), cx, h - context.fdp(4), needle)
    }

    private var x0 = 0f; private var p0 = 0f; private var last = -1
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (values.isEmpty()) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; p0 = pos; last = pos.roundToInt(); parent.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> {
                pos = (p0 - (e.x - x0) / gap).coerceIn(0f, values.lastIndex.toFloat())
                val i = pos.roundToInt()
                if (i != last) { last = i; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); onPick(values[i]) }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pos = pos.roundToInt().toFloat(); invalidate() }
        }
        return true
    }
}

/**
 * 카메라 세부 설정 (시안 1: 아래 눈금자).
 * 위 줄에서 고르고 아래 눈금자를 끌기. 초록 숫자 = 자동.
 */
@SuppressLint("ViewConstructor")
class CamBar(c: Context, private val ctl: CamCtl, private val say: (String) -> Unit, private val onClose: () -> Unit) : LinearLayout(c) {

    private var act: CamCtl.K? = CamCtl.K.ISO          // null = '더 보기'
    private val chips = LinkedHashMap<CamCtl.K, Pair<TextView, TextView>>()
    private val chipViews = HashMap<Any, View>()
    private val ruler = Ruler(c)
    private val autoBtn = c.text("자동", 12.5f, C.TXT, F.semi)
    private val rulerRow = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
    private val moreRow = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
    private lateinit var moreChip: TextView
    private val toggles = LinkedHashMap<String, TextView>()

    init {
        orientation = VERTICAL
        background = round(0xE60A0E1A.toInt(), c.fdp(14))
        setPadding(c.dp(10), c.dp(8), c.dp(10), c.dp(6))
        isClickable = true

        val top = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        CamCtl.K.values().forEach { k ->
            val box = LinearLayout(c).apply {
                orientation = VERTICAL; gravity = Gravity.CENTER; setPadding(0, c.dp(5), 0, c.dp(5))
            }
            val name = c.text(k.label, 10.5f, C.SUB).apply { gravity = Gravity.CENTER }
            val v = c.text("", 14.5f, C.TXT, F.bold).apply { gravity = Gravity.CENTER; isSingleLine = true; fontFeatureSettings = "tnum" }
            box.addView(name); box.addView(v, lp(WC, WC).apply { topMargin = c.dp(1) })
            box.setOnClickListener { pick(k) }
            box.setOnLongClickListener { if (!ctl.locked) { ctl.setAuto(k); refresh(); say("${k.label} 자동") }; true }
            chips[k] = name to v; chipViews[k] = box
            top.addView(box, lp(0, WC, 1f).apply { rightMargin = c.dp(4) })
        }
        moreChip = c.text("더 보기", 12.5f, C.TXT, F.semi).apply {
            gravity = Gravity.CENTER; setPadding(c.dp(10), c.dp(10), c.dp(10), c.dp(10))
            setOnClickListener { pick(null) }
        }
        chipViews["more"] = moreChip
        top.addView(moreChip, lp(WC, MP).apply { rightMargin = c.dp(4) })
        top.addView(c.text("닫기", 12.5f, C.SUB, F.semi).apply {
            gravity = Gravity.CENTER; setPadding(c.dp(10), c.dp(10), c.dp(6), c.dp(10)); setOnClickListener { onClose() }
        }, lp(WC, MP))
        addView(top, lp(MP, WC))

        autoBtn.apply {
            gravity = Gravity.CENTER; setPadding(c.dp(12), c.dp(8), c.dp(12), c.dp(8))
            setOnClickListener { act?.let { if (ctl.locked) say("고정됨 · 풀고 바꾸세요") else { ctl.setAuto(it); refresh() } } }
        }
        rulerRow.addView(ruler, lp(0, c.dp(50), 1f))
        rulerRow.addView(autoBtn, lp(WC, WC).apply { leftMargin = c.dp(8) })
        addView(rulerRow, lp(MP, WC).apply { topMargin = c.dp(2) })

        fun tog(name: String, act: () -> Unit) {
            val t = c.text(name, 12.5f, C.TXT, F.semi).apply {
                gravity = Gravity.CENTER; setPadding(c.dp(14), c.dp(10), c.dp(14), c.dp(10)); setOnClickListener { act(); refresh() }
            }
            toggles[name] = t
            moreRow.addView(t, lp(WC, WC).apply { rightMargin = c.dp(6) })
        }
        tog("손떨림 보정") { if (!ctl.locked) { ctl.stab = !ctl.stab; ctl.push() } }
        tog("선명하게") {
            if (!ctl.locked) { ctl.sharp = !ctl.sharp; ctl.push(); if (ctl.sharp) say("휴대폰 덧칠(노이즈 제거·윤곽) 끔") }
        }
        tog("카메라") {
            if (ctl.locked) return@tog
            val list = ctl.cameras(); if (list.isEmpty()) return@tog
            val i = list.indexOfFirst { it.name == ctl.currentName() }
            val next = list[(i + 1) % list.size]
            ctl.open(next.id); say("${next.name} 카메라")
        }
        tog("고정") { ctl.locked = !ctl.locked; say(if (ctl.locked) "고정 · 실수로 안 바뀌어요" else "고정 풂") }
        moreRow.visibility = GONE
        addView(moreRow, lp(MP, c.dp(52)).apply { topMargin = c.dp(2) })

        ruler.onPick = { v -> act?.let { k -> if (ctl.locked) say("고정됨 · 풀고 바꾸세요") else { ctl.set(k, v); refreshChips() } } }
        refresh()
    }

    private fun pick(k: CamCtl.K?) {
        if (k != null && !ctl.can(k)) { say("이 카메라는 ${k.label} 직접 조절이 안 돼요"); return }
        act = k; refresh()
    }

    /** 숫자만 다시 (자동값이 계속 바뀌니 0.5초마다 부름) */
    fun refreshChips() {
        chips.forEach { (k, p) ->
            val auto = ctl.isAuto(k)
            p.second.text = ctl.shown(k)
            p.second.setTextColor(if (!ctl.can(k)) C.SUB else if (auto) C.OK else C.TXT)
            chipViews[k]?.background = round(if (act == k) 0xFF2F6BFF.toInt() else 0x0DFFFFFF, context.fdp(11))
            p.first.setTextColor(if (act == k) 0xFFDBE5FF.toInt() else C.SUB)
        }
        moreChip.background = round(if (act == null) 0xFF2F6BFF.toInt() else 0x0DFFFFFF, context.fdp(11))
        act?.let { k -> autoBtn.background = round(if (ctl.isAuto(k)) C.OK else 0x14FFFFFF, context.fdp(10))
            autoBtn.setTextColor(if (ctl.isAuto(k)) 0xFF06210F.toInt() else C.TXT) }
    }

    fun refresh() {
        val k = act
        rulerRow.visibility = if (k == null) GONE else VISIBLE
        moreRow.visibility = if (k == null) VISIBLE else GONE
        if (k != null) {
            val vs = ctl.steps(k)
            ruler.label = { ctl.fmt(k, it) }
            ruler.isMajor = { ctl.major(k, it) }
            // 셔터 추천: 1/(fps×2) (영화식 180°)
            ruler.mark = if (k == CamCtl.K.SH) vs.indexOfFirst { it.toInt() >= ctl.fps * 2 } else -1
            ruler.show(vs, ctl.current(k))
        }
        fun on(name: String, b: Boolean) = toggles[name]?.apply {
            background = round(if (b) C.OK else 0x14FFFFFF, context.fdp(10)); setTextColor(if (b) 0xFF06210F.toInt() else C.TXT)
        }
        on("손떨림 보정", ctl.stab); on("선명하게", ctl.sharp); on("고정", ctl.locked)
        toggles["카메라"]?.apply { text = "카메라 · ${ctl.currentName()}"; background = round(0x14FFFFFF, context.fdp(10)) }
        refreshChips()
    }
}
