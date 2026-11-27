package top.ghhccghk.yadea.mirror.source.carlife

import java.io.ByteArrayOutputStream

internal data class CarLifeVideoPacket(
    val bytes: ByteArray,
    val ptsUs: Long,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val sync: Boolean,
)

internal class CarLifeVideo {
    enum class Codec(val mime: String, val parameterKinds: IntRange) {
        Avc("video/avc", 7..8),
        Hevc("video/hevc", 32..34);

        fun kind(header: Int) = if (this == Avc) header and 31 else (header ushr 1) and 63
        fun isSlice(kind: Int) = if (this == Avc) kind == 1 || kind == 5 else kind in 0..31
        fun isSync(kind: Int) = if (this == Avc) kind == 5 else kind in 19..21
    }

    class Picture(val bytes: ByteArray, val codec: Codec, val revision: Int, val sync: Boolean)

    private var pending = ByteArray(8_192)
    private var end = 0
    private var scan = 0
    private var nalStart = -1
    private var prefixStart = -1
    private var codec = Codec.Avc
    private val parameters = arrayOfNulls<ByteArray>(3)
    private var hevcVps: ByteArray? = null
    private var hevcSps: ByteArray? = null
    private var avcSps: ByteArray? = null
    private var revision = 0
    private val nals = ArrayList<ByteArray>()
    private var auBytes = 0
    private var hasSlice = false
    private var keyPicture = false
    private var joined = false

    fun push(payload: ByteArray, emit: (Picture) -> Unit) {
        carLifeRequire(payload.size <= BUFFER_LIMIT - end - auBytes, "CarLife 视频帧过大")
        val needed = end + payload.size
        if (needed > pending.size) pending = pending.copyOf(maxOf(needed, pending.size * 2).coerceAtMost(BUFFER_LIMIT))
        payload.copyInto(pending, end)
        end = needed

        // Keep the last NAL open across packets. The next start code or slice
        // header proves which picture it belongs to.
        while (scan + 2 < end) {
            if (pending[scan] != 0.toByte() || pending[scan + 1] != 0.toByte()) {
                scan++
                continue
            }
            val length = when {
                pending[scan + 2] == 1.toByte() -> 3
                pending[scan + 2] != 0.toByte() -> 0
                scan + 3 == end -> break
                pending[scan + 3] == 1.toByte() -> 4
                else -> 0
            }
            if (length == 0) {
                scan++
                continue
            }
            if (nalStart >= 0 && nalStart < scan) {
                var nalEnd = scan
                while (nalEnd > nalStart && pending[nalEnd - 1] == 0.toByte()) nalEnd--
                if (nalEnd > nalStart) acceptNal(pending.copyOfRange(nalStart, nalEnd), emit)
            }
            prefixStart = scan
            nalStart = scan + length
            scan = nalStart
        }
        if (nalStart >= 0 && boundary(pending, nalStart, end)) flush(emit)

        val discard = if (prefixStart >= 0) prefixStart else scan
        if (discard > 0) {
            pending.copyInto(pending, 0, discard, end)
            end -= discard
            scan -= discard
            if (prefixStart >= 0) {
                prefixStart = 0
                nalStart -= discard
            }
        }
    }

    private fun boundary(data: ByteArray, start: Int, limit: Int): Boolean {
        if (start >= limit || !hasSlice) return false
        val header = data[start].toInt() and 0xff
        val kind = codec.kind(header)
        return when (codec) {
            Codec.Avc -> kind == 9 || kind in 6..8 ||
                (codec.isSlice(kind) && start + 1 < limit && data[start + 1].toInt() and 0x80 != 0)
            Codec.Hevc -> kind == 35 || kind in 32..34 || kind == 39 ||
                (codec.isSlice(kind) && start + 2 < limit && data[start + 2].toInt() and 0x80 != 0)
        }
    }

    private fun acceptNal(nal: ByteArray, emit: (Picture) -> Unit) {
        val first = nal[0].toInt() and 0xff
        if (first and 0x80 != 0) return
        if (detectCodec(nal, first, emit)) return
        if (codec == Codec.Hevc && !hevcHeader(nal)) return
        if (boundary(nal, 0, nal.size)) flush(emit)
        val kind = codec.kind(first)
        if (kind in codec.parameterKinds) {
            setParameter(kind - codec.parameterKinds.first, nal)
            return
        }
        if (codec.isSlice(kind)) {
            hasSlice = true
            keyPicture = keyPicture || codec.isSync(kind)
        }
        if (codec == Codec.Avc && kind !in 1..9) return
        auBytes += nal.size + START_CODE.size
        carLifeRequire(auBytes <= BUFFER_LIMIT && nals.size < MAX_NALS, "CarLife 视频帧过大")
        nals.add(nal)
    }

    /** Slice headers overlap across codecs, so switch only on a verified configuration sequence. */
    private fun detectCodec(nal: ByteArray, header: Int, emit: (Picture) -> Unit): Boolean {
        if (codec == Codec.Avc) {
            val kind = Codec.Hevc.kind(header)
            val candidate = hevcHeader(nal) && header and 1 == 0 && nal[1].toInt() and 0xf8 == 0 &&
                nal.size in 3..MAX_PARAMETER
            if (candidate && kind == 32 && nal.size >= 6) {
                hevcVps = nal
                hevcSps = null
                return true
            }
            if (candidate && kind == 33 && hevcVps != null && CarLifeVideoDimensions.hevc(nal) != null) {
                hevcSps = nal
                return true
            }
            val vps = hevcVps
            val sps = hevcSps
            hevcVps = null
            hevcSps = null
            if (candidate && kind == 34 && vps != null && sps != null && hasParameterIds(nal, 2)) {
                switchTo(Codec.Hevc, emit)
                parameters[0] = vps
                parameters[1] = sps
                parameters[2] = nal
                return true
            }
        } else {
            if (header and 0x9f == 7 && nal.size <= MAX_PARAMETER && CarLifeVideoDimensions.avc(nal) != null) {
                avcSps = nal
                return true
            }
            val sps = avcSps
            avcSps = null
            if (header and 0x9f == 8 && sps != null && nal.size <= MAX_PARAMETER && hasParameterIds(nal, 1)) {
                switchTo(Codec.Avc, emit)
                parameters[0] = sps
                parameters[1] = nal
                return true
            }
        }
        return false
    }

    private fun switchTo(next: Codec, emit: (Picture) -> Unit) {
        flush(emit)
        parameters.fill(null)
        codec = next
        revision++
        joined = false
    }

    private fun setParameter(index: Int, nal: ByteArray) {
        carLifeRequire(nal.size in 2..MAX_PARAMETER, "CarLife 视频参数大小无效")
        if (parameters[index]?.contentEquals(nal) == true) return

        val valid = when (codec) {
            Codec.Avc -> if (index == 0) CarLifeVideoDimensions.avc(nal) != null else hasParameterIds(nal, 1)
            Codec.Hevc -> when (index) {
                0 -> nal.size >= 6
                1 -> CarLifeVideoDimensions.hevc(nal) != null
                else -> hasParameterIds(nal, 2)
            }
        }
        if (!valid) throw CarLifeProtocolException("CarLife 视频编码参数或尺寸无效")
        parameters[index] = nal
        for (dependent in index + 1 until codec.parameterKinds.count()) parameters[dependent] = null
        revision++
        joined = false
    }

    private fun flush(emit: (Picture) -> Unit) {
        val sync = keyPicture && (0 until codec.parameterKinds.count()).all { parameters[it] != null }
        if (sync) joined = true
        if (hasSlice && joined) {
            val parameterBytes = if (sync) parameters.filterNotNull().sumOf { it.size + START_CODE.size } else 0
            carLifeRequire(auBytes + parameterBytes <= BUFFER_LIMIT, "CarLife 视频帧过大")
            val output = ByteArrayOutputStream(auBytes + parameterBytes)
            if (sync) parameters.filterNotNull().forEach {
                output.write(START_CODE)
                output.write(it)
            }
            for (nal in nals) {
                output.write(START_CODE)
                output.write(nal)
            }
            emit(Picture(output.toByteArray(), codec, revision, sync))
        }
        nals.clear()
        auBytes = 0
        hasSlice = false
        keyPicture = false
    }

    private fun hevcHeader(nal: ByteArray): Boolean = nal.size >= 2 && nal[1].toInt() and 7 != 0

    private fun hasParameterIds(nal: ByteArray, headerBytes: Int): Boolean = try {
        val bits = CarLifeRbsp(nal, headerBytes)
        bits.unsignedGolomb()
        bits.unsignedGolomb()
        true
    } catch (_: CarLifeProtocolException) {
        false
    }

    private companion object {
        val START_CODE = byteArrayOf(0, 0, 0, 1)
        const val MAX_PARAMETER = 65_535
        const val MAX_NALS = 2_048
        const val BUFFER_LIMIT = 4 * 1024 * 1024
    }
}
