package top.ghhccghk.yadea.mirror.source.carlife

internal data class CarLifePcmFormat(val sampleRate: Int = 44_100, val channels: Int = 2) {
    val frameBytes get() = channels * 2

    companion object {
        // HyperCar carlife.rs parse_audio_init: music uses fields 1/2, audio-start also uses 3/4.
        fun fromInit(bytes: ByteArray): CarLifePcmFormat {
            val fields = CarLifeProto.fields(bytes, limit = 32)
            fun value(tag: Int) = fields.firstOrNull { it.number == tag && it.int != null }?.int
            fun rate(tag: Int) = value(tag)?.takeIf { it in 8_000L..96_000L }?.toInt()
            val sampleRate = rate(1) ?: rate(3) ?: 44_100
            val channels = when (value(2) ?: value(4)) {
                1L, 4L, 16L -> 1
                else -> 2
            }
            return CarLifePcmFormat(sampleRate, channels)
        }
    }
}

// HyperCar carlife.rs splits the 12-byte outer header before delivering PCM.
internal enum class CarLifeAudioLane(val init: Int, val data: Int, val stop: Int) {
    Media(0x30001, 0x30006, 0x30002),
    Tts(0x40001, 0x40003, 0x40002),
}

internal const val CAR_LIFE_MEDIA_PAUSE = 0x30003
internal const val CAR_LIFE_MEDIA_RESUME = 0x30004
