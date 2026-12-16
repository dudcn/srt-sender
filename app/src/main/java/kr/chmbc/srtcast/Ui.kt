package kr.chmbc.srtcast

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

object C {
    const val BG = 0xFF000000.toInt()
    const val PANEL = 0xFF17181A.toInt()
    const val PANEL2 = 0xFF1C1D20.toInt()
    const val LINE = 0xFF2C2D30.toInt()
    const val TXT = 0xFFF2F3F5.toInt()
    const val SUB = 0xFF9A9CA3.toInt()
    const val LIVE = 0xFFFF3B30.toInt()
    const val OK = 0xFF34C759.toInt()
    const val WARN = 0xFFFFB020.toInt()
    const val ACC = 0xFF3296FA.toInt()
    const val IDLE_BTN = 0xFF3A3C42.toInt()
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
