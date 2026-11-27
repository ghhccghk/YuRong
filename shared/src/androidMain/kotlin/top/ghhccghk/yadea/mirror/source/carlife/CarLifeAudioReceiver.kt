package top.ghhccghk.yadea.mirror.source.carlife

import android.util.Log
import java.nio.ByteBuffer

/** One MEDIA or TTS socket. Kept across video-only reconfiguration. */
internal class CarLifeAudioReceiver(
    private val lane: CarLifeAudioLane,
    private val player: CarLifeAudioPlayer?,
) {
    private var reader = CarLifeFrameReader(media = true)
    private var format = CarLifePcmFormat()
    private var started = false
    private var stopped = false
    private var reportedInvalidFrame = false

    fun read(buffer: ByteBuffer, ready: Boolean, decrypt: (ByteArray) -> ByteArray) {
        if (player == null) return
        reader.accept(buffer) { kind, payload ->
            try {
                when {
                    kind == lane.init -> {
                        format = CarLifePcmFormat.fromInit(decrypt(payload))
                        player.configure(lane, format)
                        started = true
                        stopped = false
                    }
                    kind == lane.stop -> {
                        player.finish(lane)
                        stopped = true
                        started = false
                    }
                    kind == CAR_LIFE_MEDIA_RESUME && lane == CarLifeAudioLane.Media -> stopped = false
                    kind == CAR_LIFE_MEDIA_PAUSE && lane == CarLifeAudioLane.Media -> Unit
                    kind == lane.data && ready && !stopped && payload.isNotEmpty() -> {
                        // CarWith 4.1 leaves MEDIA_DATA as raw PCM and encrypts TTS/INIT.
                        val pcm = if (lane == CarLifeAudioLane.Media) payload else decrypt(payload)
                        if (pcm.isNotEmpty()) {
                            if (!started) {
                                player.configure(lane, format)
                                started = true
                            }
                            player.pcm(lane, pcm)
                        }
                    }
                }
            } catch (error: CarLifeProtocolException) {
                // The outer frame was consumed, so a rejected payload need not interrupt video.
                if (!reportedInvalidFrame) {
                    reportedInvalidFrame = true
                    Log.w("CarLifeAudio", "${lane.name} 音频消息无法读取", error)
                }
            }
        }
    }

    fun reset() {
        reader = CarLifeFrameReader(media = true)
        format = CarLifePcmFormat()
        started = false
        stopped = false
        reportedInvalidFrame = false
        player?.reset(lane)
    }
}
