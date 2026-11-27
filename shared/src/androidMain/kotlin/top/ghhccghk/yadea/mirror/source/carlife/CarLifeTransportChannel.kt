package top.ghhccghk.yadea.mirror.source.carlife

import java.io.EOFException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel

internal enum class CarLifeChannel(val port: Int) {
    Command(7240),
    Video(8240),
    Media(9240),
    Tts(9241),
    Voice(9242),
    Control(9340),
    Data(9440),
}

internal class CarLifeSocket(
    val lane: CarLifeChannel,
    selector: Selector,
    val connectByMs: Long,
) : AutoCloseable {
    private class Write(val bytes: ByteBuffer, val complete: (() -> Unit)?)

    private val socket = SocketChannel.open()
    private val key: SelectionKey
    private val writes = ArrayDeque<Write>()
    var connected = false
        private set
    val hasWrites get() = writes.isNotEmpty()
    private var writeByMs = Long.MAX_VALUE

    init {
        try {
            socket.configureBlocking(false)
            socket.socket().tcpNoDelay = true
            connected = socket.connect(InetSocketAddress("127.0.0.1", lane.port))
            val interest = if (connected) SelectionKey.OP_READ else SelectionKey.OP_CONNECT
            key = socket.register(selector, interest, this)
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        }
    }

    fun finishConnect() {
        if (socket.finishConnect()) {
            connected = true
            key.interestOps(SelectionKey.OP_READ)
        }
    }

    fun read(buffer: ByteBuffer) {
        buffer.clear()
        if (socket.read(buffer) < 0) throw EOFException()
        buffer.flip()
    }

    fun send(bytes: ByteArray, now: Long, complete: (() -> Unit)? = null) {
        carLifeRequire(writes.size < MAX_PENDING_WRITES, "CarLife 写入队列已满")
        if (!hasWrites) writeByMs = now + WRITE_TIMEOUT_MS
        writes.addLast(Write(ByteBuffer.wrap(bytes), complete))
        flush()
    }

    fun flush() {
        while (writes.isNotEmpty()) {
            val write = writes.first()
            socket.write(write.bytes)
            if (write.bytes.hasRemaining()) break
            writes.removeFirst()
            write.complete?.invoke()
        }
        key.interestOps(SelectionKey.OP_READ or if (hasWrites) SelectionKey.OP_WRITE else 0)
    }

    fun checkWriteDeadline(now: Long) {
        if (hasWrites && now >= writeByMs) throw SocketTimeoutException()
    }

    override fun close() {
        key.cancel()
        runCatching { socket.close() }
    }

    private companion object {
        const val MAX_PENDING_WRITES = 32
        const val WRITE_TIMEOUT_MS = 2_000L
    }
}

internal class CarLifeFrameReader(private val media: Boolean) {
    private val header = ByteBuffer.allocate(if (media) CarLifeWire.MEDIA_HEADER else CarLifeWire.COMMAND_HEADER)
    private var body: ByteBuffer? = null
    private var kind = 0

    fun accept(input: ByteBuffer, emit: (Int, ByteArray) -> Unit) {
        while (input.hasRemaining()) {
            val payload = body
            if (payload != null) {
                transfer(input, payload)
                if (!payload.hasRemaining()) {
                    body = null
                    emit(kind, payload.array())
                }
                continue
            }
            transfer(input, header)
            if (header.hasRemaining()) return
            header.flip()
            val length = if (media) {
                val size = header.int
                header.int // Source time is Unix seconds. Output PTS uses the monotonic clock.
                carLifeRequire(size in 0..MAX_VIDEO_BODY, "CarLife 视频包长度无效")
                size
            } else {
                val size = header.short.toInt() and 0xffff
                header.short // Reserved
                size
            }
            kind = header.int
            header.clear()
            if (length == 0) {
                emit(kind, CarLifeWire.empty)
            } else {
                body = ByteBuffer.allocate(length)
            }
        }
    }

    private fun transfer(input: ByteBuffer, target: ByteBuffer) {
        val limit = input.limit()
        input.limit(input.position() + minOf(input.remaining(), target.remaining()))
        target.put(input)
        input.limit(limit)
    }

    private companion object {
        const val MAX_VIDEO_BODY = 4 * 1024 * 1024
    }
}
