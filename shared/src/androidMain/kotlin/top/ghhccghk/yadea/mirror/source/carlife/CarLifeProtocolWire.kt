package top.ghhccghk.yadea.mirror.source.carlife

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

// Wire layouts and service numbers observed in HyperCar 59768a7f, carlife.rs.
internal object CarLifeWire {
    const val VERSION = 0x18001
    const val VERSION_STATUS = 0x10002
    const val HU_INFO = 0x18003
    const val MD_INFO = 0x10004
    const val VIDEO_INIT = 0x18007
    const val VIDEO_INIT_DONE = 0x10008
    const val VIDEO_START = 0x18009
    const val VIDEO_RESET = 0x1800b
    const val SCREEN_ON = 0x10018
    const val FOREGROUND = 0x1001b
    const val REQUEST_FOREGROUND = 0x18025
    const val MODULE_STATUS = 0x10026
    const val STATISTICS = 0x18027
    const val MODULE_CONTROL = 0x18028
    const val FEATURE_ACK_30 = 0x10022
    const val AUTH_REQUEST = 0x18048
    const val AUTH_RESPONSE = 0x10049
    const val AUTH_PROOF_ACCEPTED = 0x1804a
    const val ADMISSION = 0x1004b
    const val ADMISSION_ACK = 0x1804c
    const val FEATURE_REQUEST = 0x10051
    const val FEATURE_RESPONSE = 0x18052
    const val EXIT = 0x10059
    const val RSA_REQUEST = 0x1006a
    const val RSA_PUBLIC_KEY = 0x1806b
    const val AES_SEED = 0x1006c
    const val AES_ACK = 0x1806d
    const val ENCRYPT_READY = 0x1006e
    const val VIDEO_DATA = 0x20001
    const val VIDEO_HEARTBEAT = 0x20002

    const val TOUCH_CANCEL = 0x68001
    const val TOUCH_DOWN = 0x68002
    const val TOUCH_UP = 0x68003
    const val TOUCH_MOVE = 0x68004

    const val COMMAND_HEADER = 8
    const val MEDIA_HEADER = 12
    val empty = ByteArray(0)

    fun command(kind: Int, body: ByteArray): ByteArray {
        check(body.size <= 0xffff)
        return ByteBuffer.allocate(COMMAND_HEADER + body.size)
            .putShort(body.size.toShort()).putShort(0).putInt(kind).put(body).array()
    }

    fun heartbeat(): ByteArray = ByteBuffer.allocate(MEDIA_HEADER)
        .putInt(0).putInt((System.currentTimeMillis() / 1000).toInt())
        .putInt(VIDEO_HEARTBEAT).array()
}

internal class CarLifeProtocolException(message: String) : IOException(message)

internal fun carLifeRequire(condition: Boolean, message: String) {
    if (!condition) throw CarLifeProtocolException(message)
}

internal fun carLifeProto(body: CarLifeProtoWriter.() -> Unit): ByteArray =
    CarLifeProtoWriter().apply(body).toByteArray()

internal class CarLifeProtoWriter {
    private val output = ByteArrayOutputStream()

    private fun varint(number: Int) {
        var remaining = number
        while (remaining ushr 7 != 0) {
            output.write(remaining and 0x7f or 0x80)
            remaining = remaining ushr 7
        }
        output.write(remaining)
    }

    fun int(field: Int, number: Int) {
        varint(field shl 3)
        varint(number)
    }

    fun string(field: Int, value: String) = bytes(field, value.encodeToByteArray())

    fun bytes(field: Int, value: ByteArray) {
        varint(field shl 3 or 2)
        varint(value.size)
        output.write(value)
    }

    fun toByteArray(): ByteArray = output.toByteArray()
}

internal class CarLifeProto(private val body: ByteArray) {
    data class Field(val number: Int, val int: Long? = null, val bytes: ByteArray? = null)

    private var position = 0

    fun next(): Field? {
        if (position == body.size) return null
        val tag = readVarint()
        val number = (tag ushr 3).toInt()
        carLifeRequire(number in 1..0x1fffffff && tag ushr 32 == 0L, "无效的 CarLife 字段")
        return when ((tag and 7).toInt()) {
            0 -> Field(number, int = readVarint())
            1 -> Field(number).also { advance(8) }
            2 -> {
                val length = readVarint()
                carLifeRequire(length in 0L..(body.size - position).toLong(), "CarLife 字段长度无效")
                val start = position
                advance(length.toInt())
                Field(number, bytes = body.copyOfRange(start, position))
            }
            5 -> Field(number).also { advance(4) }
            else -> throw CarLifeProtocolException("不支持的 CarLife 字段类型")
        }
    }

    private fun advance(length: Int) {
        carLifeRequire(length <= body.size - position, "CarLife 字段不完整")
        position += length
    }

    private fun readVarint(): Long {
        var result = 0L
        for (shift in 0..63 step 7) {
            carLifeRequire(position < body.size, "CarLife 数值不完整")
            val byte = body[position++].toInt() and 0xff
            carLifeRequire(shift < 63 || byte <= 1, "CarLife 数值溢出")
            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte < 0x80) return result
        }
        throw CarLifeProtocolException("CarLife 数值溢出")
    }

    companion object {
        fun fields(body: ByteArray, limit: Int = 96): List<Field> {
            val reader = CarLifeProto(body)
            val fields = ArrayList<Field>()
            while (true) {
                fields.add(reader.next() ?: return fields)
                carLifeRequire(fields.size <= limit, "CarLife 字段数量过多")
            }
        }
    }
}

internal data class CarLifeCanvas(val width: Int, val height: Int) {
    companion object {
        private const val MAX_SOURCE_EDGE = 8192
        private const val MAX_SOURCE_PIXELS = 2560L * 2560
        private const val MAX_REQUEST_EDGE = 2560

        fun requested(width: Int, height: Int): CarLifeCanvas {
            require(width >= 2 && height >= 2) { "CarLife 画布尺寸无效" }
            val denominator = maxOf(width, height, MAX_REQUEST_EDGE)
            fun scale(value: Int) = ((value * MAX_REQUEST_EDGE.toLong() / denominator).toInt() and -2)
                .coerceAtLeast(2)
            return CarLifeCanvas(scale(width), scale(height))
        }

        fun fromPeer(width: Long?, height: Long?): CarLifeCanvas? {
            if (width == null || height == null ||
                width !in 2L..MAX_SOURCE_EDGE.toLong() || height !in 2L..MAX_SOURCE_EDGE.toLong() ||
                width * height > MAX_SOURCE_PIXELS
            ) return null
            return CarLifeCanvas(width.toInt(), height.toInt())
        }
    }
}
