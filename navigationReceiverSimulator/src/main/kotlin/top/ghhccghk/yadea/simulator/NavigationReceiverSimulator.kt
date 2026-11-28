package top.ghhccghk.yadea.simulator

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import top.ghhccghk.yadea.protocol.YadeaProtocol

internal data class ReceiverConfig(
    val bindAddress: InetAddress,
    val tcpPort: Int,
    val udpPort: Int,
    val width: Int,
    val height: Int,
    val maxFps: Int,
)

internal data class ReceiverStats(
    val tcpConnected: Boolean,
    val imagesReceived: Long,
    val bytesReceived: Long,
    val imagesDropped: Long,
    val datagramsReceived: Long,
)

internal class NavigationReceiverSimulator(
    private val config: ReceiverConfig,
    private val onLog: (String) -> Unit,
    private val onImage: (ByteArray) -> Unit,
) : Closeable {
    private val running = AtomicBoolean()
    private val imageCount = AtomicLong()
    private val byteCount = AtomicLong()
    private val droppedImageCount = AtomicLong()
    private val datagramCount = AtomicLong()
    @Volatile private var connected = false
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var datagramSocket: DatagramSocket? = null
    @Volatile private var clientSocket: Socket? = null

    fun start() {
        check(running.compareAndSet(false, true)) { "接收器已启动" }
        try {
            serverSocket = ServerSocket(config.tcpPort, 1, config.bindAddress)
            datagramSocket = DatagramSocket(config.udpPort, config.bindAddress)
        } catch (error: Exception) {
            close()
            throw error
        }
        startWorker("nav-simulator-tcp", ::acceptClients)
        startWorker("nav-simulator-udp", ::receiveImages)
        onLog("开始监听 TCP ${config.tcpPort}、UDP ${config.udpPort}")
    }

    fun snapshot() = ReceiverStats(connected, imageCount.get(), byteCount.get(), droppedImageCount.get(), datagramCount.get())

    override fun close() {
        if (!running.getAndSet(false)) return
        connected = false
        runCatching { clientSocket?.close() }
        runCatching { serverSocket?.close() }
        runCatching { datagramSocket?.close() }
        clientSocket = null
        serverSocket = null
        datagramSocket = null
        onLog("接收器已停止")
    }

    private fun acceptClients() {
        while (running.get()) {
            try {
                val client = checkNotNull(serverSocket).accept()
                client.tcpNoDelay = true
                clientSocket = client
                connected = true
                onLog("TCP 客户端连接 ${client.inetAddress.hostAddress}")
                client.use(::handleClient)
            } catch (error: SocketException) {
                if (running.get()) onLog("TCP 监听异常: ${error.message}")
            } catch (error: Exception) {
                if (running.get()) onLog("TCP 会话异常: ${error.message}")
            } finally {
                connected = false
                clientSocket = null
            }
        }
    }

    private fun handleClient(client: Socket) {
        val input = client.getInputStream()
        val output = client.getOutputStream()
        while (running.get() && !client.isClosed) {
            val frame = readProtocolFrame(input) ?: return
            val parsed = YadeaProtocol.parseFrame(frame)
            if (parsed == null) {
                onLog("忽略无法解析的 TCP 帧")
                continue
            }
            when (parsed.first) {
                YadeaProtocol.CMD_HEARTBEAT -> onLog("收到 HEARTBEAT")
                YadeaProtocol.CMD_NAV_START -> {
                    onLog("收到 NAV_START，返回 ${config.width}x${config.height} @ ${config.maxFps} fps")
                    output.write(YadeaProtocol.buildFullFrame(YadeaProtocol.CMD_NAV_START_RESPONSE, configPayload()))
                    output.flush()
                }
                YadeaProtocol.CMD_NAV_END -> {
                    onLog("收到 NAV_END，返回结束响应")
                    output.write(YadeaProtocol.buildFullFrame(YadeaProtocol.CMD_NAV_END_RESPONSE, byteArrayOf(1)))
                    output.flush()
                }
                else -> onLog("收到 TCP 命令 0x${parsed.first.toString(16).padStart(2, '0')}")
            }
        }
    }

    private fun configPayload() = byteArrayOf(
        (config.width shr 8).toByte(), config.width.toByte(),
        (config.height shr 8).toByte(), config.height.toByte(),
        0, 0, 0, config.maxFps.toByte(),
    )

    private fun receiveImages() {
        val buffer = ByteArray(65_507)
        val socket = checkNotNull(datagramSocket)
        var assembly: ImageAssembly? = null
        while (running.get()) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                datagramCount.incrementAndGet()
                val frame = packet.data.copyOf(packet.length)
                if (!hasValidChecksum(frame)) continue
                val parsed = YadeaProtocol.parseFrame(frame)
                if (parsed?.first != YadeaProtocol.CMD_IMAGE_CHUNK) continue
                val chunk = parseChunk(parsed.second)
                if (chunk == null) {
                    droppedImageCount.incrementAndGet()
                    continue
                }
                val now = System.nanoTime()
                val previous = assembly
                if (previous != null && now - previous.lastPacketAtNanos > ASSEMBLY_TIMEOUT_NANOS) {
                    droppedImageCount.incrementAndGet()
                    assembly = null
                }
                if (assembly?.sequence != chunk.sequence) {
                    if (assembly != null) droppedImageCount.incrementAndGet()
                    assembly = ImageAssembly(chunk.sequence, chunk.totalSize, chunk.crc)
                }
                val current = checkNotNull(assembly)
                if (current.totalSize != chunk.totalSize || current.crc != chunk.crc || !current.add(chunk)) {
                    droppedImageCount.incrementAndGet()
                    assembly = null
                    continue
                }
                if (current.isComplete()) {
                    val image = current.bytes
                    if (YadeaProtocol.crc16Ibm(image) == current.crc && isDecodableImage(image)) {
                        imageCount.incrementAndGet()
                        byteCount.addAndGet(image.size.toLong())
                        onLog("收到完整图片 seq=${current.sequence} ${image.size}B")
                        onImage(image)
                    } else {
                        droppedImageCount.incrementAndGet()
                        onLog("图片 seq=${current.sequence} CRC 或图像格式校验失败")
                    }
                    assembly = null
                }
            } catch (error: SocketException) {
                if (running.get()) onLog("UDP 接收异常: ${error.message}")
            } catch (error: Exception) {
                if (running.get()) onLog("UDP 数据处理异常: ${error.message}")
            }
        }
    }

    private fun parseChunk(payload: ByteArray): ImageChunk? {
        if (payload.size < IMAGE_HEADER_SIZE) return null
        val crc = payload.u16le(0)
        val chunkLength = payload.u16be(2)
        val sequence = payload.u32be(4)
        val totalSize = payload.u32be(8)
        val offset = payload.u32be(12)
        if (totalSize !in 1..YadeaProtocol.IMAGE_HARD_LIMIT.toLong()) return null
        if (chunkLength !in 1..YadeaProtocol.CHUNK_SIZE || payload.size != IMAGE_HEADER_SIZE + chunkLength) return null
        if (offset < 0 || offset + chunkLength > totalSize || offset % YadeaProtocol.CHUNK_SIZE != 0L) return null
        val expectedLength = minOf(YadeaProtocol.CHUNK_SIZE.toLong(), totalSize - offset).toInt()
        if (chunkLength != expectedLength) return null
        return ImageChunk(crc, sequence, totalSize.toInt(), offset.toInt(), payload.copyOfRange(IMAGE_HEADER_SIZE, payload.size))
    }

    private fun readProtocolFrame(input: InputStream): ByteArray? {
        while (running.get()) {
            val first = input.read()
            if (first < 0) return null
            if (first != 0x59) continue
            val second = input.read()
            if (second < 0) return null
            if (second != 0x44) continue
            val header = input.readNBytes(5)
            if (header.size != 5) return null
            val innerLength = header.readUInt32BE(1)
            if (header[0].u() != 0x3C || innerLength !in 8..MAX_INNER_LENGTH) continue
            val body = input.readNBytes(innerLength)
            if (body.size != innerLength) return null
            val frame = byteArrayOf(0x59, 0x44) + header + body
            if (!hasValidChecksum(frame)) {
                onLog("忽略校验和错误的 TCP 帧")
                continue
            }
            return frame
        }
        return null
    }

    private fun hasValidChecksum(frame: ByteArray): Boolean {
        if (frame.size < 12 || frame[0].u() != 0x59 || frame[1].u() != 0x44 || frame[2].u() != 0x3C) return false
        if (frame[frame.size - 2].u() != 0x4B || frame.last().u() != 0x4A) return false
        var sum = 0
        for (index in 2 until frame.size - 3) sum = (sum + frame[index].u()) and 0xFF
        return sum == frame[frame.size - 3].u()
    }

    private fun isDecodableImage(bytes: ByteArray) =
        runCatching { ImageIO.read(ByteArrayInputStream(bytes)) != null }.getOrDefault(false)

    private fun startWorker(name: String, block: () -> Unit) {
        Thread(block, name).apply { isDaemon = true; start() }
    }

    private data class ImageChunk(val crc: Int, val sequence: Long, val totalSize: Int, val offset: Int, val bytes: ByteArray)

    private class ImageAssembly(val sequence: Long, val totalSize: Int, val crc: Int) {
        val bytes = ByteArray(totalSize)
        private val received = BooleanArray((totalSize + YadeaProtocol.CHUNK_SIZE - 1) / YadeaProtocol.CHUNK_SIZE)
        var lastPacketAtNanos: Long = System.nanoTime()
            private set

        fun add(chunk: ImageChunk): Boolean {
            val index = chunk.offset / YadeaProtocol.CHUNK_SIZE
            if (index !in received.indices) return false
            lastPacketAtNanos = System.nanoTime()
            if (received[index]) return bytes.regionMatches(chunk.offset, chunk.bytes)
            chunk.bytes.copyInto(bytes, chunk.offset)
            received[index] = true
            return true
        }

        fun isComplete() = received.all { it }
    }

    private companion object {
        const val IMAGE_HEADER_SIZE = 20
        const val MAX_INNER_LENGTH = 1_048_576
        const val ASSEMBLY_TIMEOUT_NANOS = 2_000_000_000L
    }
}

private fun ByteArray.u16be(index: Int) = (this[index].u() shl 8) or this[index + 1].u()
private fun ByteArray.u16le(index: Int) = this[index].u() or (this[index + 1].u() shl 8)
private fun ByteArray.u32be(index: Int): Long =
    (this[index].u().toLong() shl 24) or
        (this[index + 1].u().toLong() shl 16) or
        (this[index + 2].u().toLong() shl 8) or
        this[index + 3].u().toLong()
private fun ByteArray.readUInt32BE(index: Int) = u32be(index).toInt()
private fun Byte.u() = toInt() and 0xFF
private fun ByteArray.regionMatches(offset: Int, other: ByteArray) =
    other.indices.all { this[offset + it] == other[it] }
