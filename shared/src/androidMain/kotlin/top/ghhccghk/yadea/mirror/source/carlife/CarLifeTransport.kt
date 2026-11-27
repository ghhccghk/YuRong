package top.ghhccghk.yadea.mirror.source.carlife

import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.Selector
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class CarLifeTransport(
    system: Boolean,
    width: Int,
    height: Int,
    fps: Int,
    private val audio: CarLifeAudioPlayer? = null,
) {
    private val system = system
    @Volatile private var display = CarLifeCanvas.requested(width, height)
    private val fps = fps.also { require(it in 1..120) { "CarLife 帧率无效" } }
    private val source = if (system) "CarLife+" else "CarWith"
    private val started = AtomicBoolean()
    private val stopped = CompletableDeferred<Unit>()

    @Volatile private var currentRound: Round? = null
    @Volatile private var touchInput: CarLifeTouchInput? = null

    val touchReady: Boolean get() = !stopped.isCompleted && touchInput != null

    fun touch(action: Int, x: Int, y: Int): Boolean {
        if (stopped.isCompleted || touchInput?.offer(action, x, y) != true) return false
        currentRound?.wake()
        return true
    }

    fun requestKeyFrame() {
        if (stopped.isCompleted) return
        currentRound?.requestKeyFrame()
    }

    fun updateDisplay(width: Int, height: Int) {
        val next = CarLifeCanvas.requested(width, height)
        if (display == next) return
        display = next
        currentRound?.wake()
    }

    fun close() {
        stopped.complete(Unit)
        currentRound?.wake()
    }

    suspend fun run(
        onVideo: (CarLifeVideoPacket) -> Unit,
        onReset: () -> Unit,
        onStatus: (String) -> Unit,
        onDisplayReconnect: (() -> Unit)? = null,
    ) = withContext(Dispatchers.IO) {
        check(started.compareAndSet(false, true)) { "CarLife 传输已经启动" }
        if (stopped.isCompleted) return@withContext
        try {
            // The phone exposes one set of listener sockets for both sources.
            loopbackOwner.withLock {
                val selection = CarLifeProtocolSelection(system)
                var lastStatus: String? = null
                fun status(message: String) {
                    if (isActive && !stopped.isCompleted && message != lastStatus) {
                        lastStatus = message
                        onStatus(message)
                    }
                }
                while (!stopped.isCompleted) {
                    ensureActive()
                    if (lastStatus == null) status(waitingStatus())
                    val version = selection.version
                    val round = Round(this, version, onVideo, onReset, ::status)
                    currentRound = round
                    var retryMessage: String? = null
                    var displayChanged = false
                    try {
                        round.run()
                        displayChanged = round.reopenForDisplay
                    } catch (failure: RoundFailure) {
                        if (failure.refused) selection.commandRefused()
                        if (round.commandStarted) selection.roundEnded(round.evidence(), failure.reason)
                        val next = selection.version
                        retryMessage = when {
                            failure.refused -> waitingStatus()
                            next != version -> "$source ${version.label}：${failure.message}，将尝试 ${next.label}"
                            else -> "$source ${version.label}：${failure.message}，正在重连"
                        }
                    } finally {
                        try {
                            round.close()
                        } finally {
                            currentRound = null
                        }
                    }
                    retryMessage?.let { message ->
                        if (round.commandStarted && message != lastStatus) Log.i("CarLifeSession", message)
                        status(message)
                    }
                    if (displayChanged && !stopped.isCompleted) {
                        status("$source 正在按仪表尺寸 ${display.width}×${display.height} 重新连接")
                        withTimeoutOrNull(SECONDARY_RETRY) { stopped.await() }
                        if (!stopped.isCompleted && !system) onDisplayReconnect?.invoke()
                        continue
                    }
                    if (!stopped.isCompleted) withTimeoutOrNull(selection.delayMs()) { stopped.await() }
                }
            }
        } finally {
            stopped.complete(Unit)
        }
    }

    private fun waitingStatus() = if (system) {
        "请打开系统 CarLife+ 的无线连接页面并保持等待"
    } else {
        "正在等待系统 CarWith 启动"
    }

    private class RoundFailure(
        val reason: CarLifeRoundEnd,
        override val message: String,
        val refused: Boolean = false,
    ) : IOException(message)

    private data class Command(val kind: Int, val payload: ByteArray)

    /** The selector owns all socket and callback ordering for one connection attempt. */
    private inner class Round(
        private val scope: CoroutineScope,
        private val version: CarLifeVersion,
        private val onVideo: (CarLifeVideoPacket) -> Unit,
        private val onReset: () -> Unit,
        private val status: (String) -> Unit,
    ) : AutoCloseable {
        private val channels = mutableMapOf<CarLifeChannel, CarLifeSocket>()
        private val nextDial = LongArray(CarLifeChannel.entries.size)
        private val attempted = BooleanArray(CarLifeChannel.entries.size)
        private val selector = Selector.open()
        private val selectorLifecycle = Any()
        private val readBuffer = ByteBuffer.allocate(32 * 1024)
        private val commandReader = CarLifeFrameReader(media = false)
        private val commandQueue = ArrayDeque<Command>()
        private var commandBytes = 0
        private val pendingKeyFrame = AtomicBoolean()
        private var keyFrameAt = 0L
        private var rsaJob: Job? = null
        private val rsaResult = AtomicReference<Result<KeyPair>?>(null)
        private var videoReader = CarLifeFrameReader(media = true)
        private val audioReaders = CarLifeAudioLane.entries.map {
            CarLifeAudioReceiver(it, audio)
        }
        private var mediaStarted = false
        private var video = CarLifeVideo()
        private var videoCanvas: CarLifeCanvas? = null
        private var revision: Int? = null
        private var pictureSinceStart = false
        private var anyPicture = false
        private var mediaLostAt: Long? = null
        private var videoEpoch = 0
        private var heartbeatAt = 0L
        private var lastPtsUs = 0L
        private var handshakeAt = 0L
        private var videoStartAt: Long? = null
        var commandStarted = false
            private set
        var reopenForDisplay = false
            private set

        private val handshake = CarLifeHandshake(version, { display }, fps, receiverAddress) { kind, body ->
            val command = checkNotNull(channels[CarLifeChannel.Command])
            val epoch = videoEpoch
            command.send(CarLifeWire.command(kind, body), now()) {
                if (kind == CarLifeWire.VIDEO_START && videoEpoch == epoch) {
                    mediaStarted = true
                    videoStartAt = now()
                    keyFrameAt = now() + KEY_FRAME_INTERVAL
                    pendingKeyFrame.set(true)
                    status("$source ${version.label} 已完成握手，正在等待首帧")
                }
            }
        }

        fun wake() {
            synchronized(selectorLifecycle) {
                if (selector.isOpen) selector.wakeup()
            }
        }

        fun requestKeyFrame() {
            pendingKeyFrame.set(true)
            wake()
        }

        fun run() {
            while (!stopped.isCompleted) {
                scope.ensureActive()
                val now = now()
                expireConnections(now)
                dialChannels(now)
                val command = channels[CarLifeChannel.Command]
                if (!commandStarted && command?.connected == true && initialLanesReady()) {
                    doOnLane(command) {
                        commandStarted = true
                        handshakeAt = now
                        resetConsumer()
                        status("$source ${version.label} 正在握手")
                        handshake.sendVersion()
                    }
                }
                if (commandStarted && command != null) {
                    checkStartupDeadline(now)
                    if (applyDisplayChange(command)) return
                    doOnLane(command) {
                        processCommands()
                        handshake.onClock()
                        if (videoStartAt != null && now >= keyFrameAt && pendingKeyFrame.getAndSet(false)) {
                            handshake.requestKeyFrame()
                            keyFrameAt = now + KEY_FRAME_INTERVAL
                        }
                    }
                }
                channels[CarLifeChannel.Video]?.takeIf { it.connected }?.let { socket ->
                    if (initialLanesReady() && now >= heartbeatAt) doOnLane(socket) {
                        socket.send(CarLifeWire.heartbeat(), now)
                        heartbeatAt = now + HEARTBEAT_INTERVAL
                    }
                }
                channels[CarLifeChannel.Control]?.takeIf { it.connected }?.let { socket ->
                    doOnLane(socket) { flushTouch(socket, now) }
                }
                selector.select(SELECT_INTERVAL)
                if (isCurrent()) handleSelectedChannels()
            }
        }

        fun evidence() = CarLifeRoundEvidence(
            handshakeSeen = handshake.authenticatedExchangeSeen,
            versionMatched = handshake.versionMatched,
            versionRejected = handshake.versionRejected,
            pictureReceived = anyPicture,
        )

        private fun dialChannels(now: Long) {
            val commandLane = CarLifeChannel.Command
            if (channels[commandLane] == null) dial(commandLane, now)
            if (channels[commandLane]?.connected != true) return
            for (lane in CarLifeChannel.entries.drop(1)) {
                val socket = channels[lane]
                if (socket == null && now >= nextDial[lane.ordinal]) dial(lane, now)
                if (!system && channels[lane]?.connected != true) break
            }
        }

        private fun dial(lane: CarLifeChannel, now: Long) {
            try {
                val timeout = if (system && lane != CarLifeChannel.Command) SECONDARY_RETRY else DIAL_TIMEOUT
                val socket = CarLifeSocket(lane, selector, now + timeout)
                channels[lane] = socket
                if (socket.connected) doOnLane(socket) { connected(lane) }
            } catch (failure: RoundFailure) {
                throw failure
            } catch (failure: IOException) {
                channelFailure(lane, false, failure)
            }
        }

        private fun expireConnections(now: Long) {
            for (socket in channels.values.toList()) {
                if (!socket.connected && now >= socket.connectByMs) {
                    channelFailure(socket.lane, false, SocketTimeoutException())
                } else if (socket.connected) {
                    doOnLane(socket) { socket.checkWriteDeadline(now) }
                }
            }
        }

        private fun initialLanesReady(): Boolean = if (system) {
            CarLifeChannel.entries.drop(1).all { attempted[it.ordinal] }
        } else {
            CarLifeChannel.entries.all { channels[it]?.connected == true }
        }

        private fun connected(lane: CarLifeChannel) {
            attempted[lane.ordinal] = true
            if (lane == CarLifeChannel.Video && system && !version.encrypted && videoCanvas != null) {
                mediaLostAt = null
                videoEpoch++
                videoStartAt = null
                videoCanvas = null
                handshakeAt = now()
                val command = checkNotNull(channels[CarLifeChannel.Command])
                doOnLane(command) { handshake.reconfigureVideo() }
            }
            if (lane == CarLifeChannel.Control) refreshTouch()
        }

        private fun applyDisplayChange(command: CarLifeSocket): Boolean {
            val target = display
            val actual = videoCanvas ?: return false
            if (videoStartAt == null || handshake.requestedCanvas == target || actual == target) return false
            if (version.encrypted) {
                // A new encrypted CMD round can request different dimensions without reusing the old encoder.
                reopenForDisplay = true
                return true
            }

            doOnLane(command) {
                retireTouch()
                videoEpoch++
                videoStartAt = null
                videoCanvas = null
                pictureSinceStart = false
                revision = null
                video = CarLifeVideo()
                handshakeAt = now()
                resetConsumer()
                status("$source ${version.label} 正在请求仪表尺寸 ${target.width}×${target.height}")
                handshake.reconfigureVideo()
            }
            return false
        }

        private fun handleSelectedChannels() {
            val selected = selector.selectedKeys().toList()
            selector.selectedKeys().clear()
            // Authentication and encoder changes take effect before same-tick video or CTRL.
            for (key in selected.sortedBy { (it.attachment() as CarLifeSocket).lane.ordinal }) {
                if (!isCurrent()) return
                val socket = key.attachment() as CarLifeSocket
                if (!key.isValid || channels[socket.lane] !== socket) continue
                doOnLane(socket) {
                    if (key.isConnectable) {
                        socket.finishConnect()
                        if (socket.connected) connected(socket.lane)
                    }
                    if (key.isWritable) socket.flush()
                    if (key.isReadable && (socket.lane != CarLifeChannel.Command || commandStarted)) read(socket)
                }
            }
        }

        private fun read(socket: CarLifeSocket) {
            socket.read(readBuffer)
            when (socket.lane) {
                CarLifeChannel.Command -> if (commandStarted) {
                    commandReader.accept(readBuffer) { kind, payload ->
                        handshake.observe(kind)
                        commandBytes += CarLifeWire.COMMAND_HEADER + payload.size
                        carLifeRequire(commandBytes <= COMMAND_QUEUE_LIMIT, "CarLife 命令队列已满")
                        commandQueue.addLast(Command(kind, payload))
                    }
                    processCommands()
                }
                CarLifeChannel.Video -> videoReader.accept(readBuffer, ::readVideo)
                CarLifeChannel.Media, CarLifeChannel.Tts -> {
                    val lane = if (socket.lane == CarLifeChannel.Media) CarLifeAudioLane.Media else CarLifeAudioLane.Tts
                    val ready = if (version.encrypted) handshake.encryptedAudioReady else mediaStarted
                    audioReaders[lane.ordinal].read(readBuffer, ready, handshake::decrypt)
                }
                // Voice and data channels remain open for compatibility with the phone.
                else -> Unit
            }
        }

        private fun processCommands() {
            while (commandQueue.isNotEmpty() && isCurrent()) {
                val command = commandQueue.first()
                val rsa = if (version.encrypted && command.kind == CarLifeWire.RSA_REQUEST) {
                    if (rsaJob == null) startRsa()
                    val result = rsaResult.getAndSet(null) ?: return
                    rsaJob = null
                    result.getOrElse { throw CarLifeProtocolException("无法生成 CarLife RSA 密钥") }
                } else {
                    null
                }
                commandQueue.removeFirst()
                commandBytes -= CarLifeWire.COMMAND_HEADER + command.payload.size
                val actualCanvas = handshake.receive(command.kind, command.payload, rsa) ?: continue
                videoCanvas = actualCanvas
                val requested = handshake.requestedCanvas
                Log.i("CarLifeDisplay", "$source ${version.label} 请求 ${requested?.width}×${requested?.height}，手机确认 ${actualCanvas.width}×${actualCanvas.height}")
            }
        }

        private fun startRsa() {
            handshake.validateRsaRequest()
            rsaJob = scope.launch(Dispatchers.Default) {
                val result = runCatching {
                    KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
                }
                if (isActive && !stopped.isCompleted) rsaResult.set(result)
                wake()
            }
        }

        private fun readVideo(kind: Int, payload: ByteArray) {
            val sourceCanvas = videoCanvas ?: return
            if (kind != CarLifeWire.VIDEO_DATA || videoStartAt == null || payload.isEmpty()) return
            val clear = handshake.decrypt(payload)
            if (clear.isEmpty()) return
            video.push(clear) { picture ->
                if (!isCurrent()) return@push
                val previous = revision
                if (previous != null && previous != picture.revision) {
                    retireTouch()
                    resetConsumer()
                }
                revision = picture.revision
                if (!pictureSinceStart) {
                    pictureSinceStart = true
                    anyPicture = true
                    status("$source ${version.label} 已收到视频")
                    refreshTouch()
                } else if (previous != picture.revision) {
                    refreshTouch()
                }
                val pts = maxOf(SystemClock.elapsedRealtimeNanos() / 1_000, lastPtsUs + 1)
                lastPtsUs = pts
                if (isCurrent()) onVideo(CarLifeVideoPacket(
                    picture.bytes, pts, picture.codec.mime, sourceCanvas.width, sourceCanvas.height, picture.sync,
                ))
            }
        }

        private fun refreshTouch() {
            if (!isCurrent()) return
            val actualCanvas = videoCanvas ?: return
            if (touchInput == null && pictureSinceStart && channels[CarLifeChannel.Control]?.connected == true) {
                touchInput = CarLifeTouchInput(actualCanvas, "$source ${version.label}")
                val requested = handshake.requestedCanvas
                val dimensions = "${actualCanvas.width}×${actualCanvas.height}"
                val detail = if (requested == actualCanvas || requested == null) dimensions
                else "$dimensions（请求 ${requested.width}×${requested.height}）"
                status("$source ${version.label} 画面和触控已就绪 · $detail")
            }
        }

        private fun flushTouch(socket: CarLifeSocket, now: Long) {
            val input = touchInput ?: return
            repeat(8) {
                if (socket.hasWrites || !input.flushNext(socket, handshake, now)) return
            }
        }

        private fun retireTouch() {
            val input = touchInput ?: return
            touchInput = null
            input.retire()
            channels[CarLifeChannel.Control]?.takeIf { it.connected }?.let { control ->
                // The cancel follows any partial write on this socket and precedes new-canvas input.
                doOnLane(control) { input.cancelSent(control, handshake, now()) }
            }
        }

        private fun checkStartupDeadline(now: Long) {
            val start = videoStartAt
            val lost = mediaLostAt
            if (lost != null) {
                if (now - lost >= FIRST_FRAME_TIMEOUT) {
                    throw RoundFailure(CarLifeRoundEnd.SecondaryChannel, "视频通道恢复超时")
                }
                return
            }
            if (start != null) {
                if (!pictureSinceStart && now - start >= FIRST_FRAME_TIMEOUT) {
                    throw RoundFailure(CarLifeRoundEnd.FirstPicture, "等待可解码视频首帧超时")
                }
            } else {
                val timeout = if (handshake.authenticatedExchangeSeen) AUTH_TIMEOUT else HANDSHAKE_TIMEOUT
                if (now - handshakeAt >= timeout) {
                    throw RoundFailure(CarLifeRoundEnd.Command, "命令握手超时")
                }
            }
        }

        private inline fun doOnLane(socket: CarLifeSocket, block: () -> Unit) {
            try {
                block()
            } catch (failure: RoundFailure) {
                throw failure
            } catch (failure: IOException) {
                channelFailure(socket.lane, socket.connected, failure)
            }
        }

        private fun channelFailure(lane: CarLifeChannel, wasConnected: Boolean, failure: IOException) {
            channels.remove(lane)?.close()
            when (lane) {
                CarLifeChannel.Media -> audioReaders[CarLifeAudioLane.Media.ordinal].reset()
                CarLifeChannel.Tts -> audioReaders[CarLifeAudioLane.Tts.ordinal].reset()
                else -> Unit
            }
            attempted[lane.ordinal] = true
            val isCommand = lane == CarLifeChannel.Command
            if (isCommand || !system || (wasConnected && version.encrypted && handshake.authenticatedExchangeSeen)) {
                val reason = if (isCommand) CarLifeRoundEnd.Command else CarLifeRoundEnd.SecondaryChannel
                val detail = if (failure is CarLifeProtocolException) failure.message.orEmpty()
                    else "${lane.name} 通道${if (wasConnected) "已断开" else "连接失败"}"
                throw RoundFailure(reason, detail, isCommand && !wasConnected && failure is ConnectException)
            }

            nextDial[lane.ordinal] = now() + SECONDARY_RETRY
            if (!wasConnected) return
            when (lane) {
                CarLifeChannel.Control -> {
                    retireTouch()
                    if (pictureSinceStart) status("$source ${version.label} 正在恢复触控通道")
                }
                CarLifeChannel.Video -> {
                    if (videoCanvas != null && !version.encrypted) {
                        mediaLostAt = now()
                    } else {
                        videoStartAt = null
                    }
                    pictureSinceStart = false
                    revision = null
                    video = CarLifeVideo()
                    videoReader = CarLifeFrameReader(media = true)
                    retireTouch()
                    if (commandStarted) resetConsumer()
                    if (commandStarted) status("$source ${version.label} 正在恢复视频通道")
                }
                else -> Unit
            }
        }

        override fun close() {
            try {
                audioReaders.forEach(CarLifeAudioReceiver::reset)
                runCatching { retireTouch() }
                channels.values.forEach { it.close() }
                channels.clear()
                rsaJob?.cancel()
                rsaResult.set(null)
                handshake.destroy()
                synchronized(selectorLifecycle) { selector.close() }
            } finally {
                if (commandStarted) resetConsumer()
            }
        }

        private fun isCurrent() = scope.isActive && !stopped.isCompleted && currentRound === this

        private fun resetConsumer() {
            if (isCurrent()) onReset()
        }

        private fun now() = SystemClock.elapsedRealtime()
    }

    private companion object {
        val loopbackOwner = Mutex()
        val receiverAddress = UUID.randomUUID().let { id ->
            val suffix = id.leastSignificantBits and 0xffffffffffL
            "02:%02X:%02X:%02X:%02X:%02X".format(
                Locale.ROOT, (suffix ushr 32) and 255, (suffix ushr 24) and 255,
                (suffix ushr 16) and 255, (suffix ushr 8) and 255, suffix and 255,
            )
        }
        const val SELECT_INTERVAL = 50L
        const val SECONDARY_RETRY = 250L
        const val DIAL_TIMEOUT = 3_000L
        const val HEARTBEAT_INTERVAL = 1_000L
        const val KEY_FRAME_INTERVAL = 1_000L
        const val FIRST_FRAME_TIMEOUT = 8_000L
        const val HANDSHAKE_TIMEOUT = 8_000L
        const val AUTH_TIMEOUT = 30_000L
        const val COMMAND_QUEUE_LIMIT = 256 * 1024
    }
}
