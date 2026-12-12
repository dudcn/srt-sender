package kr.chmbc.srtcast

import com.pedro.encoder.input.audio.CustomAudioEffect
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/** 소리 크기 재기 + 키우기(dB). 16비트 PCM 이 지나갈 때 한 번씩 부름. */
class AudioMeter : CustomAudioEffect() {
    @Volatile var gainDb = 0
    @Volatile var stereo = true
    /** 왼쪽·오른쪽 최고 크기 (dBFS, -60 ~ 0) */
    @Volatile var peakL = -60f; private set
    @Volatile var peakR = -60f; private set
    @Volatile var clipped = false; private set

    override fun process(pcmBuffer: ByteArray): ByteArray {
        val g = 10f.pow(gainDb / 20f)
        var mL = 0; var mR = 0; var clip = false
        var i = 0; var ch = 0
        while (i + 1 < pcmBuffer.size) {
            var v = ((pcmBuffer[i + 1].toInt() shl 8) or (pcmBuffer[i].toInt() and 0xff)).toShort().toInt()
            if (gainDb != 0) {
                v = (v * g).toInt()
                if (v > 32767) { v = 32767; clip = true } else if (v < -32768) { v = -32768; clip = true }
                pcmBuffer[i] = (v and 0xff).toByte(); pcmBuffer[i + 1] = ((v shr 8) and 0xff).toByte()
            }
            val a = abs(v)
            if (a >= 32700) clip = true
            if (!stereo || ch == 0) { if (a > mL) mL = a } else { if (a > mR) mR = a }
            if (stereo) ch = ch xor 1
            i += 2
        }
        if (!stereo) mR = mL
        peakL = toDb(mL); peakR = toDb(mR); clipped = clip
        return pcmBuffer
    }

    private fun toDb(v: Int) = if (v <= 0) -60f else (20 * log10(v / 32768f)).coerceIn(-60f, 0f)
}
