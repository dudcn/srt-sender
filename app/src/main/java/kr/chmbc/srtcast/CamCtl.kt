package kr.chmbc.srtcast

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.Handler
import android.os.Looper
import com.pedro.encoder.input.sources.video.Camera2Source
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 휴대폰 카메라 직접 조절 (FiLMiC 처럼): ISO · 셔터 · 색온도 · 초점 · 밝기 · 줌 · 손떨림 · 선명 · 고정.
 * null = 자동. 값은 카메라 요청(CaptureRequest)에 바로 넣음.
 */
class CamCtl(private val ctx: Context, private val cam: Camera2Source) {

    enum class K(val label: String) { ISO("ISO"), SH("셔터"), WB("색온도"), FO("초점"), EV("밝기"), ZO("줌") }

    // 직접 정한 값 (null = 자동)
    var iso: Int? = null
    var shutterDen: Int? = null          // 1/x 초
    var kelvin: Int? = null
    var diopter: Float? = null           // 0 = 무한대
    var ev = 0                           // 밝기 보정 단계
    var zoom = 1f
    var stab = true
    var sharp = false                    // 휴대폰 노이즈·윤곽 처리 끄기
    var locked = false
    var fps = 30

    // 자동일 때 카메라가 고른 값 (화면 표시·직접 전환 때 이어받기)
    @Volatile var autoIso = 0; @Volatile var autoExpNs = 0L
    @Volatile private var lastTransform: ColorSpaceTransform? = null

    // 이 카메라가 되는 범위
    var manualSensor = false; private set
    var isoRange = 100..1600; private set
    var expRange = 100_000L..33_000_000L; private set
    var minFocus = 0f; private set       // 0 이면 초점 고정 렌즈
    var evRange = 0..0; private set
    var evStep = 1f / 3; private set
    var zoomMax = 1f; private set
    var zoomMin = 1f; private set       // 1 보다 작으면 광각 렌즈까지
    var hasOis = false; private set

    private val h = Handler(Looper.getMainLooper())

    fun can(k: K) = when (k) {
        K.ISO, K.SH -> manualSensor
        K.FO -> minFocus > 0f
        K.EV -> evRange.last > evRange.first
        K.ZO -> zoomMax > 1.01f
        K.WB -> true
    }

    fun isAuto(k: K) = when (k) {
        K.ISO -> iso == null; K.SH -> shutterDen == null; K.WB -> kelvin == null
        K.FO -> diopter == null; K.EV -> ev == 0; K.ZO -> kotlin.math.abs(zoom - 1f) < 0.001f
    }

    fun setAuto(k: K) {
        when (k) { K.ISO -> iso = null; K.SH -> shutterDen = null; K.WB -> kelvin = null
            K.FO -> diopter = null; K.EV -> ev = 0; K.ZO -> zoom = 1f }
        push()
    }

    // ---------- 눈금자에 쓸 값 ----------
    fun steps(k: K): List<Float> = when (k) {
        K.ISO -> ISO_ALL.filter { it in isoRange }.map { it.toFloat() }.ifEmpty { listOf(isoRange.first.toFloat()) }
        K.SH -> SH_ALL.filter { it >= fps && 1e9 / it in expRange.first.toDouble()..expRange.last.toDouble() }.map { it.toFloat() }
        K.WB -> (2000..10000 step 100).map { it.toFloat() }
        K.FO -> (0..40).map { it * minFocus / 40f }
        K.EV -> evRange.map { it.toFloat() }
        K.ZO -> ((zoomMin * 10).roundToInt()..(zoomMax * 10).toInt()).map { it / 10f }
    }

    fun major(k: K, v: Float): Boolean = when (k) {
        K.ISO -> v.toInt() in setOf(50, 100, 200, 400, 800, 1600, 3200, 6400, 12800)
        K.SH -> v.toInt() in setOf(25, 30, 50, 60, 100, 120, 250, 500, 1000, 2000, 4000, 8000)
        K.WB -> v.toInt() % 1000 == 0
        K.FO -> ((v / minFocus) * 40).roundToInt() % 8 == 0
        K.EV -> ((v * evStep) * 10).roundToInt() % 10 == 0
        K.ZO -> (v * 10).roundToInt() % 10 == 0
    }

    fun fmt(k: K, v: Float): String = when (k) {
        K.ISO -> "${v.toInt()}"
        K.SH -> "1/${v.toInt()}"
        K.WB -> "${v.toInt()}K"
        K.FO -> if (v <= 0.001f) "∞" else (1 / v).let { if (it >= 10) "%.0fm".format(it) else if (it >= 1) "%.1fm".format(it) else "${(it * 100).roundToInt()}cm" }
        K.EV -> (v * evStep).let { if (it == 0f) "0" else "%+.1f".format(it) }
        K.ZO -> "%.1f×".format(v)
    }

    /** 지금 값 (자동이면 카메라가 고른 값) */
    fun current(k: K): Float = when (k) {
        K.ISO -> (iso ?: autoIso).toFloat()
        K.SH -> shutterDen?.toFloat() ?: if (autoExpNs > 0) (1e9 / autoExpNs).toFloat() else fps.toFloat()
        K.WB -> (kelvin ?: 5600).toFloat()
        K.FO -> diopter ?: 0f
        K.EV -> ev.toFloat()
        K.ZO -> zoom
    }

    fun shown(k: K): String = when {
        !can(k) -> "—"
        k == K.WB && kelvin == null -> "자동"
        k == K.FO && diopter == null -> "자동"
        k == K.ISO && iso == null && autoIso == 0 -> "자동"
        else -> fmt(k, current(k))
    }

    /** 눈금자로 고른 값 넣기 */
    fun set(k: K, v: Float) {
        if (locked || !can(k)) return
        when (k) {
            K.ISO -> { iso = v.toInt(); if (shutterDen == null) shutterDen = nearestShutter() }
            K.SH -> { shutterDen = v.toInt(); if (iso == null) iso = (if (autoIso > 0) autoIso else 400).coerceIn(isoRange) }
            K.WB -> kelvin = v.toInt()
            K.FO -> diopter = v
            K.EV -> ev = v.toInt()
            K.ZO -> zoom = v
        }
        push()
    }

    /** 셔터를 처음 직접 바꿀 때: 지금 자동값에 가까운 것, 없으면 180° (1/(fps×2)) */
    private fun nearestShutter(): Int {
        val list = steps(K.SH).map { it.toInt() }
        if (list.isEmpty()) return fps * 2
        val want = if (autoExpNs > 0) 1e9 / autoExpNs else fps * 2.0
        return list.minBy { kotlin.math.abs(ln(it / want)) }
    }

    // ---------- 카메라에 넣기 ----------
    /** 카메라가 열릴 때마다 다시 넣음 (열리는 데 시간이 걸려서 몇 번 시도) */
    fun reapply() {
        h.removeCallbacksAndMessages(null)
        var n = 0
        val r = object : Runnable {
            override fun run() {
                readCaps()
                if (!push() && ++n < 20) h.postDelayed(this, 300)
            }
        }
        h.postDelayed(r, 400)
    }

    fun readCaps() {
        val id = runCatching { cam.getCurrentCameraId() }.getOrNull() ?: return
        val ch = runCatching { ctx.getSystemService(CameraManager::class.java).getCameraCharacteristics(id) }.getOrNull() ?: return
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
        ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { isoRange = it.lower..it.upper }
        ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { expRange = it.lower..it.upper }
        minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let { evRange = it.lower..it.upper }
        ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.let { evStep = it.toFloat() }
        zoomMax = runCatching { cam.getZoomRange().upper }.getOrDefault(1f).coerceAtLeast(1f)
        zoomMin = runCatching { cam.getZoomRange().lower }.getOrDefault(1f).coerceIn(0.1f, 1f)
        hasOis = (ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf())
            .contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
    }

    /** 지금 값들을 카메라에 넣음. 카메라가 아직 안 열렸으면 false */
    fun push(): Boolean {
        cam.setCustomOnCaptureCompletedCallback { _, _, r ->
            r.get(CaptureResult.SENSOR_SENSITIVITY)?.let { if (iso == null) autoIso = it }
            r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { if (shutterDen == null) autoExpNs = it }
            if (kelvin == null) r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { lastTransform = it }
        }
        val ok = cam.setCustomRequest { b -> fill(b) }
        if (ok && can(K.ZO)) runCatching { cam.setZoom(zoom) }
        return ok
    }

    private fun fill(b: CaptureRequest.Builder) {
        // 노출: ISO·셔터 중 하나라도 직접이면 자동 노출을 끄고 둘 다 넣음
        val i = iso; val s = shutterDen
        if (manualSensor && (i != null || s != null)) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, (i ?: autoIso.takeIf { it > 0 } ?: 400).coerceIn(isoRange))
            val exp = s?.let { (1e9 / it).toLong() } ?: autoExpNs.takeIf { it > 0 } ?: (1e9 / (fps * 2)).toLong()
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp.coerceIn(expRange))
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, (1e9 / fps).toLong())
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev.coerceIn(evRange))
        }
        // 색온도
        val k = kelvin
        if (k != null) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, gains(k))
            b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, lastTransform ?: IDENTITY)
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_FAST)
        }
        // 초점
        val d = diopter
        if (d != null && minFocus > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, d)
        } else b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        // 손떨림
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            if (stab) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        if (hasOis) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (stab) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        // 선명: 휴대폰이 덧칠하는 노이즈 제거·윤곽 강조를 끔 (방송 화질용)
        b.set(CaptureRequest.NOISE_REDUCTION_MODE, if (sharp) CameraMetadata.NOISE_REDUCTION_MODE_OFF else CameraMetadata.NOISE_REDUCTION_MODE_FAST)
        b.set(CaptureRequest.EDGE_MODE, if (sharp) CameraMetadata.EDGE_MODE_OFF else CameraMetadata.EDGE_MODE_FAST)
    }

    // ---------- 카메라 바꾸기 (후면 · 전면 · HDMI 외부) ----------
    data class Cam(val id: String, val name: String)

    fun cameras(): List<Cam> {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val ids = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        var back = 0; var front = 0; var ext = 0
        return ids.mapNotNull { id ->
            val f = runCatching { cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) }.getOrNull() ?: return@mapNotNull null
            val name = when (f) {
                CameraCharacteristics.LENS_FACING_BACK -> "후면" + if (back++ > 0) " $back" else ""
                CameraCharacteristics.LENS_FACING_FRONT -> "전면" + if (front++ > 0) " $front" else ""
                else -> "HDMI" + if (ext++ > 0) " $ext" else ""
            }
            Cam(id, name)
        }
    }

    fun currentName(): String {
        val id = runCatching { cam.getCurrentCameraId() }.getOrNull()
        return cameras().firstOrNull { it.id == id }?.name ?: "카메라"
    }

    /** 화면의 렌즈 단추: 광각(1 미만) · 기본 · 2배 · 망원 3배 */
    fun lenses(): List<Float> = listOfNotNull(zoomMin.takeIf { it < 0.95f }, 1f, 2f.takeIf { zoomMax >= 2f }, 3f.takeIf { zoomMax >= 3f })

    fun lens(z: Float) { zoom = z.coerceIn(zoomMin, zoomMax); runCatching { cam.setZoom(zoom) }; push() }

    /** 후면 ↔ 전면 */
    fun flip() {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val now = runCatching { cm.getCameraCharacteristics(cam.getCurrentCameraId()).get(CameraCharacteristics.LENS_FACING) }.getOrNull()
        val want = if (now == CameraCharacteristics.LENS_FACING_FRONT) CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
        cameras().firstOrNull { c -> runCatching { cm.getCameraCharacteristics(c.id).get(CameraCharacteristics.LENS_FACING) }.getOrNull() == want }?.let { open(it.id) }
    }

    fun open(id: String) {
        zoom = 1f
        runCatching { cam.openCameraId(id) }
        reapply()
    }

    companion object {
        val ISO_ALL = listOf(25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
            1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800)
        val SH_ALL = listOf(24, 25, 30, 40, 48, 50, 60, 80, 100, 120, 125, 160, 200, 250, 320, 400, 500, 640, 800,
            1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000)
        private val IDENTITY = ColorSpaceTransform(intArrayOf(1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1))

        /** 색온도(K) → 빨강·초록·파랑 보정 (흑체 근사, 초록 기준) */
        fun gains(k: Int): RggbChannelVector {
            val t = k / 100.0
            val r = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
            val g = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
            val bl = if (t >= 66) 255.0 else if (t <= 19) 1.0 else 138.5177312231 * ln(t - 10) - 305.0447927307
            val rr = r.coerceIn(1.0, 255.0); val gg = g.coerceIn(1.0, 255.0); val bb = bl.coerceIn(1.0, 255.0)
            // 빛이 따뜻하면(낮은 K) 파랑을 올리고 빨강을 내림
            return RggbChannelVector((gg / rr).toFloat(), 1f, 1f, (gg / bb).toFloat())
        }
    }
}
