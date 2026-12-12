package kr.chmbc.srtcast

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import com.pedro.encoder.input.gl.render.filters.`object`.ImageFilterRender
import com.pedro.library.view.GlStreamInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 화면 위에 겹치기: 시계(오른쪽 위) · 자막(왼쪽 아래) · 로고(왼쪽 위). 방송에 그대로 나감. */
class Overlay(private val gl: () -> GlStreamInterface) {
    private val clock = ImageFilterRender()
    private val caption = ImageFilterRender()
    private val logo = ImageFilterRender()
    private val h = Handler(Looper.getMainLooper())
    private var p: Preset? = null
    private var added = false
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.KOREA)

    fun apply(preset: Preset) {
        p = preset
        val g = gl()
        runCatching { g.clearFilters() }
        added = false
        val sw = preset.width.toFloat(); val sh = preset.height.toFloat()
        if (preset.caption.isNotBlank()) {
            val b = textBitmap(preset.caption, sh * 0.055f, 0xCC000000.toInt())
            caption.setImage(b); fit(caption, b, sw, sh); caption.setPosition(3f, 100f - b.height * 100f / sh - 5f)
            g.addFilter(caption); added = true
        }
        if (preset.logo.isNotBlank()) runCatching {
            val b = BitmapFactory.decodeFile(preset.logo) ?: return@runCatching
            val targetH = sh * 0.12f; val scale = targetH / b.height
            val s = Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), targetH.toInt().coerceAtLeast(1), true)
            logo.setImage(s); fit(logo, s, sw, sh); logo.setPosition(3f, 4f)
            g.addFilter(logo); added = true
        }
        h.removeCallbacks(tick)
        if (preset.clock) { g.addFilter(clock); added = true; tick.run() }
    }

    private val tick = object : Runnable {
        override fun run() {
            val pr = p ?: return
            if (!pr.clock) return
            val sw = pr.width.toFloat(); val sh = pr.height.toFloat()
            val b = textBitmap(fmt.format(Date()), sh * 0.04f, 0x99000000.toInt())
            clock.setImage(b); fit(clock, b, sw, sh); clock.setPosition(100f - b.width * 100f / sw - 2.5f, 4f)
            h.postDelayed(this, 1000 - System.currentTimeMillis() % 1000)
        }
    }

    private fun fit(f: ImageFilterRender, b: Bitmap, sw: Float, sh: Float) = f.setScale(b.width * 100f / sw, b.height * 100f / sh)

    private fun textBitmap(text: String, size: Float, bg: Int): Bitmap {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = 0xFFFFFFFF.toInt(); typeface = F.semi }
        val padX = size * 0.6f; val padY = size * 0.35f
        val w = (p.measureText(text) + padX * 2).toInt().coerceAtLeast(1)
        val fm = p.fontMetrics
        val hgt = (fm.descent - fm.ascent + padY * 2).toInt().coerceAtLeast(1)
        val b = Bitmap.createBitmap(w, hgt, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawRoundRect(RectF(0f, 0f, w.toFloat(), hgt.toFloat()), size * 0.25f, size * 0.25f, Paint().apply { color = bg })
        c.drawText(text, padX, padY - fm.ascent, p)
        return b
    }

    fun stop() { h.removeCallbacks(tick) }
}
