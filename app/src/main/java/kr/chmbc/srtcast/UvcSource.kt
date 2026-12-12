package kr.chmbc.srtcast

import android.graphics.SurfaceTexture
import android.hardware.usb.UsbDevice
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.herohan.uvcapp.CameraHelper
import com.herohan.uvcapp.ICameraHelper
import com.pedro.encoder.input.sources.OrientationConfig
import com.pedro.encoder.input.sources.OrientationForced
import com.pedro.encoder.input.sources.video.VideoSource
import com.serenegiant.usb.Size
import com.serenegiant.usb.UVCCamera

/**
 * USB-C 캡처 장치(HDMI → USB) 화면 받기.
 * 원래 부품(CameraUvcSource)은 해상도를 고르지 않아 640×480 으로 열릴 수 있어서,
 * 장치가 내보내는 크기 가운데 설정과 가장 가까운 것(MJPEG 우선, 프레임 높은 것)을 직접 고름.
 * 장치가 빠지면 송출은 마지막 화면으로 이어 가고, 다시 꽂으면 자동으로 다시 엶.
 */
class UvcSource(private val listener: Listener) : VideoSource() {

    interface Listener {
        fun onUvcState(connected: Boolean, info: String)
    }

    private var helper: ICameraHelper? = null
    private var surface: Surface? = null
    private var running = false
    private val main = Handler(Looper.getMainLooper())
    var chosen: Size? = null; private set

    override fun create(width: Int, height: Int, fps: Int, rotation: Int): Boolean = true

    override fun start(surfaceTexture: SurfaceTexture) {
        this.surfaceTexture = surfaceTexture
        if (running) return
        surface = Surface(surfaceTexture)
        helper = CameraHelper().also { it.setStateCallback(callback) }
        running = true
        // 이미 꽂혀 있으면 바로 고름
        helper?.deviceList?.firstOrNull()?.let { helper?.selectDevice(it) }
    }

    override fun stop() {
        surface?.let { s -> runCatching { helper?.removeSurface(s) } }
        surface?.release(); surface = null
        runCatching { helper?.release() }
        helper = null
        running = false
        report(false, "캡처 장치를 꽂아 주세요")
    }

    override fun release() {}
    override fun isRunning() = running
    override fun getOrientationConfig() = OrientationConfig(forced = OrientationForced.LANDSCAPE)

    private fun report(ok: Boolean, info: String) = main.post { listener.onUvcState(ok, info) }

    /** 원하는 크기·프레임에 가장 가까운 것. 같은 크기면 MJPEG(USB 2.0 에서도 60p 가능) · 높은 프레임 우선. */
    private fun pick(list: List<Size>): Size? {
        if (list.isEmpty()) return null
        val wantW = width.takeIf { it > 0 } ?: 1920
        val wantH = height.takeIf { it > 0 } ?: 1080
        val wantF = fps.takeIf { it > 0 } ?: 60
        fun maxFps(s: Size) = (s.fpsList?.maxOrNull() ?: s.fps)
        fun score(s: Size): Long {
            val over = s.width > wantW || s.height > wantH
            val areaGap = kotlin.math.abs(s.width.toLong() * s.height - wantW.toLong() * wantH)
            val fpsGap = kotlin.math.abs(minOf(maxFps(s), wantF) - wantF)
            val mjpeg = if (s.type == UVCCamera.UVC_VS_FRAME_MJPEG) 0 else 1
            // 원하는 것보다 큰 것은 뒤로, 그다음 넓이 차이, 프레임 차이, MJPEG
            return (if (over) 1L shl 50 else 0L) + areaGap * 1000 + fpsGap * 10L + mjpeg
        }
        val best = list.minByOrNull { score(it) } ?: return null
        return best.clone().also { s ->
            val fl = s.fpsList.orEmpty()
            s.fps = fl.filter { it <= wantF }.maxOrNull() ?: fl.minOrNull() ?: s.fps
        }
    }

    private val callback = object : ICameraHelper.StateCallback {
        override fun onAttach(device: UsbDevice) {
            report(false, "캡처 장치 찾음 · 허용해 주세요")
            helper?.selectDevice(device)
        }

        override fun onDeviceOpen(device: UsbDevice, isFirstOpen: Boolean) {
            helper?.openCamera()
        }

        override fun onCameraOpen(device: UsbDevice) {
            val h = helper ?: return
            runCatching {
                val best = pick(h.supportedSizeList.orEmpty())
                if (best != null) {
                    h.previewSize = best
                    chosen = best
                    surfaceTexture?.setDefaultBufferSize(best.width, best.height)
                }
                h.startPreview()
                surface?.let { h.addSurface(it, false) }
                val s = h.previewSize
                val fmt = if (s?.type == UVCCamera.UVC_VS_FRAME_MJPEG) "MJPEG" else "YUV"
                report(true, if (s != null) "USB ${s.width}×${s.height} ${s.fps}p $fmt" else "USB 연결됨")
            }.onFailure { report(false, "캡처 장치 열기 실패") }
        }

        override fun onCameraClose(device: UsbDevice) { report(false, "HDMI 신호 없음") }
        override fun onDeviceClose(device: UsbDevice) {}
        override fun onDetach(device: UsbDevice) { report(false, "캡처 장치 빠짐 · 마지막 화면 송출 중") }
        override fun onCancel(device: UsbDevice) { report(false, "캡처 장치 허용 안 됨") }
    }
}
