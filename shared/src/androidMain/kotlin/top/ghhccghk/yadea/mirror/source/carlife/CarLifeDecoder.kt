package top.ghhccghk.yadea.mirror.source.carlife

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer

/**
 * Call all methods on the same decoder worker. Each bitmap belongs to the recipient of `onFrame`.
 * The bitmap covers the codec's visible crop, so its dimensions can differ from the packet's source canvas.
 * The caller should permit publication while it waits for the first frame of a session.
 */
internal class CarLifeDecoder {
    private var codec: MediaCodec? = null
    private var stream: StreamFormat? = null
    private var parameters: List<ByteArray> = emptyList()
    private val outputInfo = MediaCodec.BufferInfo()
    private var pendingOutput = NO_BUFFER
    private var awaitingFirstOutput = true
    private var closed = false
    private var pixels = IntArray(0)

    fun decode(
        packet: CarLifeVideoPacket,
        shouldPublish: () -> Boolean,
        onFrame: (Bitmap) -> Unit,
    ) {
        check(!closed) { "车联视频解码器已经关闭" }
        val frame = try {
            decodePacket(packet, shouldPublish)
        } catch (error: Exception) {
            reset()
            throw error
        }
        frame?.let(onFrame)
    }

    /** Poll without waiting on idle worker ticks to publish delayed or cadence-deferred output. */
    fun drainPending(shouldPublish: () -> Boolean, onFrame: (Bitmap) -> Unit) {
        val decoder = codec ?: return
        val frame = try {
            collectOutput(decoder)
            takeFrame(decoder, shouldPublish)
        } catch (error: Exception) {
            reset()
            throw error
        }
        frame?.let(onFrame)
    }

    fun reset() {
        val oldCodec = codec
        codec = null
        stream = null
        parameters = emptyList()
        pendingOutput = NO_BUFFER
        awaitingFirstOutput = true
        pixels = IntArray(0)
        // Releasing the codec also returns any retained output buffer.
        runCatching { oldCodec?.release() }
    }

    fun close() {
        closed = true
        reset()
    }

    private fun decodePacket(packet: CarLifeVideoPacket, shouldPublish: () -> Boolean): Bitmap? {
        val format = StreamFormat(packet.mimeType, packet.width, packet.height)
        if (stream != format) reset()
        if (codec == null && !packet.sync) return null

        val sync = if (packet.sync) splitSyncPacket(packet.bytes, format.mimeType) else null
        if (sync != null && (codec == null || !sameParameters(sync.parameters))) {
            reset()
            codec = startCodec(format, sync.parameters)
            stream = format
            parameters = sync.parameters
        }
        val decoder = checkNotNull(codec)
        collectOutput(decoder)
        var inputIndex = decoder.dequeueInputBuffer(0)
        if (inputIndex < 0) {
            // Return an output buffer if the decoder needs it before it can accept more input.
            discardPendingOutput(decoder)
            inputIndex = decoder.dequeueInputBuffer(INPUT_WAIT_US)
        }
        if (inputIndex < 0) {
            collectOutput(decoder)
            discardPendingOutput(decoder)
            inputIndex = decoder.dequeueInputBuffer(INPUT_WAIT_US)
        }
        if (inputIndex < 0) {
            // Dropping an access unit can break reference dependencies. Resume at the next sync.
            error("车联视频解码器输入积压")
        }
        val input = checkNotNull(decoder.getInputBuffer(inputIndex)) { "车联视频解码器缺少输入缓冲区" }
        input.clear()
        val size = sync?.pictureSize ?: packet.bytes.size
        check(size in 1..input.remaining()) { "车联视频帧超出解码器输入容量（$size 字节）" }
        if (sync == null) {
            input.put(packet.bytes)
        } else {
            // MediaCodec queues the parameter sets from MediaFormat when the decoder starts.
            for (nal in sync.pictureNals) input.put(packet.bytes, nal.first, nal.last - nal.first + 1)
        }
        val flags = if (packet.sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        decoder.queueInputBuffer(inputIndex, 0, size, packet.ptsUs, flags)
        collectOutput(decoder, if (awaitingFirstOutput) FIRST_OUTPUT_WAIT_US else 0)
        return takeFrame(decoder, shouldPublish)
    }

    private fun sameParameters(incoming: List<ByteArray>): Boolean =
        incoming.size == parameters.size && incoming.indices.all { incoming[it].contentEquals(parameters[it]) }

    private fun collectOutput(decoder: MediaCodec, initialWaitUs: Long = 0) {
        var waitUs = initialWaitUs
        while (true) {
            val index = decoder.dequeueOutputBuffer(outputInfo, waitUs)
            when {
                index >= 0 -> {
                    waitUs = 0
                    if (outputInfo.size == 0 || outputInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        decoder.releaseOutputBuffer(index, false)
                    } else {
                        discardPendingOutput(decoder)
                        pendingOutput = index
                        awaitingFirstOutput = false
                    }
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ||
                    index == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> return
            }
        }
    }

    private fun takeFrame(decoder: MediaCodec, shouldPublish: () -> Boolean): Bitmap? {
        val index = pendingOutput
        if (index < 0 || !shouldPublish()) return null
        pendingOutput = NO_BUFFER
        var bitmap: Bitmap? = null
        try {
            try {
                val outputFormat = decoder.getOutputFormat(index)
                val image = checkNotNull(decoder.getOutputImage(index)) { "设备解码器未提供车联视频图像" }
                image.use { bitmap = toBitmap(it, outputFormat) }
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        } catch (error: Throwable) {
            bitmap?.recycle()
            throw error
        }
        return bitmap
    }

    private fun discardPendingOutput(decoder: MediaCodec) {
        val index = pendingOutput
        pendingOutput = NO_BUFFER
        if (index >= 0) decoder.releaseOutputBuffer(index, false)
    }

    private fun startCodec(format: StreamFormat, parameterSets: List<ByteArray>): MediaCodec {
        require(format.width > 0 && format.height > 0) { "车联视频画面尺寸无效" }
        val flexibleYuv = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            !info.isEncoder && format.mimeType in info.supportedTypes
        }
        var lastFailure: Exception? = null
        for (info in candidates) {
            var candidate: MediaCodec? = null
            try {
                val capabilities = info.getCapabilitiesForType(format.mimeType)
                if (flexibleYuv !in capabilities.colorFormats) continue
                val mediaFormat = MediaFormat.createVideoFormat(format.mimeType, format.width, format.height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, flexibleYuv)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_ACCESS_UNIT_BYTES)
                    if (format.mimeType == MediaFormat.MIMETYPE_VIDEO_AVC) {
                        setByteBuffer("csd-0", ByteBuffer.wrap(parameterSets[0]))
                        setByteBuffer("csd-1", ByteBuffer.wrap(parameterSets[1]))
                    } else {
                        setByteBuffer("csd-0", ByteBuffer.wrap(parameterSets[0] + parameterSets[1] + parameterSets[2]))
                    }
                    if (Build.VERSION.SDK_INT >= 30 &&
                        capabilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                    ) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
                val decoder = MediaCodec.createByCodecName(info.name)
                candidate = decoder
                decoder.configure(mediaFormat, null, null, 0)
                decoder.start()
                return decoder
            } catch (error: Exception) {
                lastFailure = error
                runCatching { candidate?.release() }
            }
        }
        throw IllegalStateException(
            "设备无法解码车联视频（${format.mimeType}，${format.width}×${format.height}）",
            lastFailure,
        )
    }

    private fun toBitmap(image: Image, format: MediaFormat): Bitmap {
        val planes = image.planes
        check(image.format == ImageFormat.YUV_420_888 && planes.size == 3) {
            "车联视频解码器未输出 8 位 YUV 420 图像"
        }
        val crop = image.cropRect
        val width = crop.width()
        val height = crop.height()
        check(width > 0 && height > 0 && Rect(0, 0, image.width, image.height).contains(crop)) {
            "车联视频解码器输出的图像裁切范围无效"
        }
        val yPlane = YuvPlane(planes[0], crop.right - 1, crop.bottom - 1)
        val uPlane = YuvPlane(planes[1], (crop.right - 1) / 2, (crop.bottom - 1) / 2)
        val vPlane = YuvPlane(planes[2], (crop.right - 1) / 2, (crop.bottom - 1) / 2)
        val color = YuvMatrix.from(format)
        val pixelCount = Math.multiplyExact(width, height)
        if (pixels.size < pixelCount) pixels = IntArray(pixelCount)

        var output = 0
        for (y in crop.top until crop.bottom) {
            val yRow = yPlane.rowOffset(y)
            val uRow = uPlane.rowOffset(y / 2)
            val vRow = vPlane.rowOffset(y / 2)
            for (x in crop.left until crop.right) {
                val luma = (yPlane.sample(yRow, x) - color.yOffset).coerceAtLeast(0) * color.yScale
                val u = uPlane.sample(uRow, x / 2) - 128
                val v = vPlane.sample(vRow, x / 2) - 128
                val r = ((luma + color.redV * v + 128) shr 8).coerceIn(0, 255)
                val g = ((luma - color.greenU * u - color.greenV * v + 128) shr 8).coerceIn(0, 255)
                val b = ((luma + color.blueU * u + 128) shr 8).coerceIn(0, 255)
                pixels[output++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        // createBitmap copies the pixel array. Only the scratch array is reused.
        return Bitmap.createBitmap(pixels, 0, width, width, height, Bitmap.Config.ARGB_8888)
    }

    private class YuvPlane(plane: Image.Plane, lastX: Int, lastY: Int) {
        private val buffer = plane.buffer
        private val base = buffer.position()
        private val rowStride = plane.rowStride
        private val pixelStride = plane.pixelStride

        init {
            val lastIndex = base + lastY.toLong() * rowStride + lastX.toLong() * pixelStride
            check(rowStride > 0 && pixelStride > 0 && lastIndex < buffer.limit()) {
                "车联视频解码器输出的 YUV 平面布局无效"
            }
        }

        fun rowOffset(y: Int): Int = base + y * rowStride

        fun sample(row: Int, x: Int): Int = buffer.get(row + x * pixelStride).toInt() and 0xFF
    }

    private data class YuvMatrix(
        val yOffset: Int,
        val yScale: Int,
        val redV: Int,
        val greenU: Int,
        val greenV: Int,
        val blueU: Int,
    ) {
        companion object {
            fun from(format: MediaFormat): YuvMatrix {
                val fullRange = format.containsKey(MediaFormat.KEY_COLOR_RANGE) &&
                    format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
                val standard = if (format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                    format.getInteger(MediaFormat.KEY_COLOR_STANDARD)
                } else {
                    0
                }
                return when (standard) {
                    MediaFormat.COLOR_STANDARD_BT709 -> if (fullRange) {
                        YuvMatrix(0, 256, 403, 48, 120, 475)
                    } else {
                        YuvMatrix(16, 298, 459, 55, 136, 541)
                    }
                    MediaFormat.COLOR_STANDARD_BT2020 -> if (fullRange) {
                        YuvMatrix(0, 256, 377, 42, 146, 482)
                    } else {
                        YuvMatrix(16, 298, 430, 48, 167, 548)
                    }
                    // Use the existing Android video source's BT.601 default.
                    else -> if (fullRange) {
                        YuvMatrix(0, 256, 359, 88, 183, 454)
                    } else {
                        YuvMatrix(16, 298, 409, 100, 208, 516)
                    }
                }
            }
        }
    }

    private data class StreamFormat(val mimeType: String, val width: Int, val height: Int)

    private data class SyncPacket(val parameters: List<ByteArray>, val pictureNals: List<IntRange>) {
        val pictureSize: Int = pictureNals.sumOf { it.last - it.first + 1 }
    }

    private fun splitSyncPacket(bytes: ByteArray, mimeType: String): SyncPacket {
        val avc = when (mimeType) {
            MediaFormat.MIMETYPE_VIDEO_AVC -> true
            MediaFormat.MIMETYPE_VIDEO_HEVC -> false
            else -> error("不支持的车联视频格式（$mimeType）")
        }
        val parameterTypes = if (avc) intArrayOf(7, 8) else intArrayOf(32, 33, 34)
        val parameterSets = arrayOfNulls<ByteArray>(parameterTypes.size)
        val picture = ArrayList<IntRange>()
        var hasSyncPicture = false
        var start = findStartCode(bytes, 0)
        while (start >= 0) {
            val header = start + if (bytes[start + 2].toInt() == 1) 3 else 4
            val nextStart = findStartCode(bytes, header)
            val end = if (nextStart < 0) bytes.size else nextStart
            if (header < end) {
                val kind = if (avc) bytes[header].toInt() and 31 else (bytes[header].toInt() shr 1) and 63
                val parameterIndex = parameterTypes.indexOf(kind)
                if (parameterIndex >= 0) {
                    var parameterEnd = end
                    while (parameterEnd > header + 1 && bytes[parameterEnd - 1].toInt() == 0) parameterEnd--
                    parameterSets[parameterIndex] = ANNEX_B_PREFIX + bytes.copyOfRange(header, parameterEnd)
                } else {
                    val isSyncPicture = if (avc) kind == 5 else kind in 16..21
                    hasSyncPicture = hasSyncPicture || isSyncPicture
                    picture += start until end
                }
            }
            start = nextStart
        }
        check(hasSyncPicture && parameterSets.all { it != null }) { "车联视频同步帧缺少编码参数或图像数据" }
        return SyncPacket(parameterSets.filterNotNull(), picture)
    }

    private fun findStartCode(bytes: ByteArray, from: Int): Int {
        for (index in from until bytes.size - 2) {
            if (bytes[index].toInt() != 0 || bytes[index + 1].toInt() != 0) continue
            if (bytes[index + 2].toInt() == 1 ||
                (bytes[index + 2].toInt() == 0 && index + 3 < bytes.size && bytes[index + 3].toInt() == 1)
            ) return index
        }
        return -1
    }

    private companion object {
        val ANNEX_B_PREFIX = byteArrayOf(0, 0, 0, 1)
        const val NO_BUFFER = -1
        const val INPUT_WAIT_US = 10_000L
        const val FIRST_OUTPUT_WAIT_US = 8_000L
        const val MAX_ACCESS_UNIT_BYTES = 4 * 1024 * 1024
    }
}
