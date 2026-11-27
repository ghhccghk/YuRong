package top.ghhccghk.yadea.mirror.source.carlife

/** Reads only the coding geometry needed to bound decoder input and identify a codec. */
internal object CarLifeVideoDimensions {
    fun avc(sps: ByteArray): CarLifeCanvas? = parse(sps, 1) {
        val profile = bits(8)
        skip(16)
        unsignedGolomb()
        var chromaFormat = 1
        if (profile in AVC_EXTENDED_PROFILES) {
            chromaFormat = unsignedGolomb()
            carLifeRequire(chromaFormat in 0..3, "无效的 AVC 色度格式")
            if (chromaFormat == 3 && bits(1) == 1) chromaFormat = 0
            unsignedGolomb()
            unsignedGolomb()
            skip(1)
            if (bits(1) == 1) {
                val matrices = if (chromaFormat == 3) 12 else 8
                repeat(matrices) { matrix ->
                    if (bits(1) == 1) skipScalingList(if (matrix < 6) 16 else 64)
                }
            }
        }
        unsignedGolomb()
        when (unsignedGolomb()) {
            0 -> unsignedGolomb()
            1 -> {
                skip(1)
                signedGolomb()
                signedGolomb()
                val count = unsignedGolomb()
                carLifeRequire(count <= 255, "无效的 AVC 画面顺序字段")
                repeat(count) { signedGolomb() }
            }
            2 -> Unit
            else -> throw CarLifeProtocolException("无效的 AVC 画面顺序字段")
        }
        unsignedGolomb()
        skip(1)
        val width = (unsignedGolomb().toLong() + 1) * 16
        val heightUnits = unsignedGolomb().toLong() + 1
        val frameFactor = 2 - bits(1)
        val height = heightUnits * 16 * frameFactor
        if (frameFactor == 2) skip(1)
        skip(1)
        if (bits(1) == 0) {
            checkedCanvas(width, height, width, height)
        } else {
            val cropX = if (chromaFormat == 1 || chromaFormat == 2) 2 else 1
            val cropY = (if (chromaFormat == 1) 2 else 1) * frameFactor
            val horizontal = unsignedGolomb().toLong() + unsignedGolomb()
            val vertical = unsignedGolomb().toLong() + unsignedGolomb()
            checkedCanvas(width, height, width - horizontal * cropX, height - vertical * cropY)
        }
    }

    fun hevc(sps: ByteArray): CarLifeCanvas? = parse(sps, 2) {
        skip(4)
        val subLayers = bits(3)
        carLifeRequire(subLayers <= 6, "无效的 HEVC 子层数")
        skip(1)
        skip(96)
        val subLayerFlags = IntArray(subLayers) { bits(2) }
        if (subLayers > 0) skip((8 - subLayers) * 2)
        for (flags in subLayerFlags) {
            if (flags and 2 != 0) skip(88)
            if (flags and 1 != 0) skip(8)
        }
        unsignedGolomb()
        val format = unsignedGolomb()
        carLifeRequire(format in 0..3, "无效的 HEVC 色度格式")
        if (format == 3) skip(1)
        val width = unsignedGolomb().toLong()
        val height = unsignedGolomb().toLong()
        if (bits(1) == 0) {
            checkedCanvas(width, height, width, height)
        } else {
            val cropX = if (format == 1 || format == 2) 2 else 1
            val cropY = if (format == 1) 2 else 1
            val horizontal = unsignedGolomb().toLong() + unsignedGolomb()
            val vertical = unsignedGolomb().toLong() + unsignedGolomb()
            checkedCanvas(width, height, width - horizontal * cropX, height - vertical * cropY)
        }
    }

    private fun checkedCanvas(codedWidth: Long, codedHeight: Long, width: Long, height: Long): CarLifeCanvas? {
        if (codedWidth !in 2L..8192L || codedHeight !in 2L..8192L ||
            codedWidth * codedHeight > 2624L * 2624
        ) return null
        return CarLifeCanvas.fromPeer(width, height)
    }

    private inline fun parse(
        bytes: ByteArray,
        header: Int,
        read: CarLifeRbsp.() -> CarLifeCanvas?,
    ): CarLifeCanvas? = try {
        CarLifeRbsp(bytes, header).read()
    } catch (_: CarLifeProtocolException) {
        null
    }

    private fun CarLifeRbsp.skipScalingList(count: Int) {
        var lastScale = 8
        var nextScale = 8
        repeat(count) {
            if (nextScale != 0) nextScale = (lastScale + signedGolomb()) and 255
            if (nextScale != 0) lastScale = nextScale
        }
    }

    private val AVC_EXTENDED_PROFILES = setOf(44, 83, 86, 100, 110, 118, 122, 128, 134, 135, 138, 139, 144, 244)
}

internal class CarLifeRbsp(private val bytes: ByteArray, header: Int) {
    private var index = header
    private var remaining = 0
    private var current = 0
    private var zeroBytes = 0

    fun bits(count: Int): Int {
        var value = 0
        repeat(count) { value = (value shl 1) or readBit() }
        return value
    }

    fun skip(count: Int) {
        repeat(count) { readBit() }
    }

    fun unsignedGolomb(): Int {
        var zeros = 0
        while (readBit() == 0) {
            zeros++
            carLifeRequire(zeros < 30, "CarLife 视频参数溢出")
        }
        return (1 shl zeros) - 1 + bits(zeros)
    }

    fun signedGolomb(): Int {
        val value = unsignedGolomb()
        return if (value and 1 == 1) (value + 1) / 2 else -value / 2
    }

    private fun readBit(): Int {
        if (remaining == 0) {
            carLifeRequire(index < bytes.size, "CarLife 视频参数不完整")
            current = bytes[index++].toInt() and 0xff
            if (zeroBytes >= 2 && current == 3) {
                carLifeRequire(index < bytes.size, "CarLife 视频参数不完整")
                current = bytes[index++].toInt() and 0xff
                zeroBytes = 0
            }
            zeroBytes = if (current == 0) zeroBytes + 1 else 0
            remaining = 8
        }
        return (current ushr --remaining) and 1
    }
}
