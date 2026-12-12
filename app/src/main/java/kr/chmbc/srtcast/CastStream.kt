package kr.chmbc.srtcast

import android.content.Context
import android.media.MediaCodec
import com.pedro.common.AudioCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.sources.audio.AudioSource
import com.pedro.encoder.input.sources.video.VideoSource
import com.pedro.library.base.StreamBase
import com.pedro.library.util.streamclient.RtmpStreamClient
import com.pedro.library.util.streamclient.RtspStreamClient
import com.pedro.library.util.streamclient.SrtStreamClient
import com.pedro.library.util.streamclient.StreamBaseClient
import com.pedro.library.util.streamclient.StreamClientListener
import com.pedro.library.util.streamclient.UdpStreamClient
import com.pedro.library.util.streamclient.WhipStreamClient
import com.pedro.rtmp.rtmp.RtmpClient
import com.pedro.rtsp.rtsp.RtspClient
import com.pedro.srt.srt.SrtClient
import com.pedro.udp.UdpClient
import com.pedro.whip.WhipClient
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 한 번 인코딩해서 여러 곳으로 동시에 보내는 송출기.
 * 보낼 곳(Out)마다 연결·다시 연결·상태가 따로 돎. 하나가 끊겨도 다른 곳은 계속.
 */
class CastStream(context: Context, video: VideoSource, audio: AudioSource) : StreamBase(context, video, audio) {

    private val keyframe = object : StreamClientListener { override fun onRequestKeyframe() { requestKeyframe() } }

    /** 보낼 곳 한 개 */
    inner class Out(val kind: String, val url: String, val checker: ConnectChecker, val label: String) {
        private var srt: SrtClient? = null
        private var rtmp: RtmpClient? = null
        private var rtsp: RtspClient? = null
        private var udp: UdpClient? = null
        private var whip: WhipClient? = null
        val client: StreamBaseClient

        init {
            client = when (kind) {
                "SRT" -> SrtClient(checker).also { srt = it }.let { SrtStreamClient(it, keyframe) }
                "RTMP" -> RtmpClient(checker).also { rtmp = it }.let { RtmpStreamClient(it, keyframe) }
                "RTSP" -> RtspClient(checker).also { rtsp = it }.let { RtspStreamClient(it, keyframe) }
                "UDP" -> UdpClient(checker).also { udp = it }.let { UdpStreamClient(it, keyframe) }
                "WHIP" -> WhipClient(checker).also { whip = it }.let { WhipStreamClient(it, keyframe) }
                else -> throw IllegalArgumentException(kind)
            }
        }

        val isStreaming get() = srt?.isStreaming ?: rtmp?.isStreaming ?: rtsp?.isStreaming ?: udp?.isStreaming ?: whip?.isStreaming ?: false
        @Volatile var connected = false
        @Volatile var bitrate = 0L

        fun connect() {
            rtmp?.let { val r = getVideoResolution(); it.setVideoResolution(r.width, r.height); it.setFps(getVideoFps()) }
            srt?.connect(url); rtmp?.connect(url); rtsp?.connect(url); udp?.connect(url); whip?.connect(url)
        }
        fun disconnect() { connected = false; srt?.disconnect(); rtmp?.disconnect(); rtsp?.disconnect(); udp?.disconnect(); whip?.disconnect() }
        fun retry(delay: Long, reason: String): Boolean = client.reTry(delay, reason, null)

        /** SRT 만: 왕복(ms) · 잃은 패킷. 아니면 -1 */
        fun rttMs(): Float = srt?.let { it.rtt / 1000f } ?: -1f
        fun lost(): Int = srt?.packetsLost ?: -1

        internal fun videoCodec(c: VideoCodec) { srt?.setVideoCodec(c); rtmp?.setVideoCodec(c); rtsp?.setVideoCodec(c); udp?.setVideoCodec(c); whip?.setVideoCodec(c) }
        internal fun audioCodec(c: AudioCodec) { srt?.setAudioCodec(c); rtmp?.setAudioCodec(c); rtsp?.setAudioCodec(c); udp?.setAudioCodec(c); whip?.setAudioCodec(c) }
        internal fun audioInfo(sr: Int, st: Boolean) { srt?.setAudioInfo(sr, st); rtmp?.setAudioInfo(sr, st); rtsp?.setAudioInfo(sr, st); udp?.setAudioInfo(sr, st); whip?.setAudioInfo(sr, st) }
        internal fun videoInfo(s: ByteBuffer, p: ByteBuffer?, v: ByteBuffer?) {
            srt?.setVideoInfo(s.duplicate(), p?.duplicate(), v?.duplicate()); rtmp?.setVideoInfo(s.duplicate(), p?.duplicate(), v?.duplicate())
            rtsp?.setVideoInfo(s.duplicate(), p?.duplicate(), v?.duplicate()); udp?.setVideoInfo(s.duplicate(), p?.duplicate(), v?.duplicate())
            whip?.setVideoInfo(s.duplicate(), p?.duplicate(), v?.duplicate())
        }
        internal fun video(b: ByteBuffer, i: MediaCodec.BufferInfo) {
            srt?.sendVideo(b.duplicate(), i); rtmp?.sendVideo(b.duplicate(), i); rtsp?.sendVideo(b.duplicate(), i); udp?.sendVideo(b.duplicate(), i); whip?.sendVideo(b.duplicate(), i)
        }
        internal fun audio(b: ByteBuffer, i: MediaCodec.BufferInfo) {
            srt?.sendAudio(b.duplicate(), i); rtmp?.sendAudio(b.duplicate(), i); rtsp?.sendAudio(b.duplicate(), i); udp?.sendAudio(b.duplicate(), i); whip?.sendAudio(b.duplicate(), i)
        }
    }

    val outs = CopyOnWriteArrayList<Out>()
    private var vCodec = VideoCodec.H264
    private var aCodec = AudioCodec.AAC
    private var sampleRate = 48000
    private var stereo = true

    /** 보낼 곳 다시 정하기 (송출 전에만) */
    fun setOuts(list: List<Out>) {
        outs.clear(); outs.addAll(list)
        outs.forEach { it.videoCodec(vCodec); it.audioCodec(aCodec) }
    }

    fun newOut(kind: String, url: String, checker: ConnectChecker, label: String) = Out(kind, url, checker, label)

    /** 웹RTC(WHIP)는 소리를 Opus 로만 받아서, WHIP 가 있으면 소리 방식을 바꿈 */
    fun useOpus(on: Boolean) { setAudioCodec(if (on) AudioCodec.OPUS else AudioCodec.AAC) }

    override fun getStreamClient(): StreamBaseClient = outs.firstOrNull()?.client ?: throw IllegalStateException("no outs")
    override fun setVideoCodecImp(codec: VideoCodec) { vCodec = codec; outs.forEach { it.videoCodec(codec) } }
    override fun setAudioCodecImp(codec: AudioCodec) { aCodec = codec; outs.forEach { it.audioCodec(codec) } }
    override fun onAudioInfoImp(sampleRate: Int, isStereo: Boolean) { this.sampleRate = sampleRate; stereo = isStereo; outs.forEach { it.audioInfo(sampleRate, isStereo) } }
    override fun startStreamImp(endPoint: String) { outs.forEach { it.connect() } }
    override fun stopStreamImp() { outs.forEach { it.disconnect() } }
    override fun onVideoInfoImp(sps: ByteBuffer, pps: ByteBuffer?, vps: ByteBuffer?) { outs.forEach { it.videoInfo(sps, pps, vps) } }
    override fun getVideoDataImp(videoBuffer: ByteBuffer, info: MediaCodec.BufferInfo) { outs.forEach { it.video(videoBuffer, info) } }
    override fun getAudioDataImp(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo) { outs.forEach { it.audio(audioBuffer, info) } }
}
