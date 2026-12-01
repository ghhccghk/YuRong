package top.ghhccghk.yadea.mirror.source.carlife

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.asImageBitmap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.ghhccghk.yadea.mirror.FrameCropConfig
import top.ghhccghk.yadea.mirror.FramePreviewDispatcher
import top.ghhccghk.yadea.mirror.FrameRatePolicy
import top.ghhccghk.yadea.mirror.FrameSourceDimensions
import top.ghhccghk.yadea.mirror.NavigationMirrorFrameSource
import top.ghhccghk.yadea.mirror.NavigationMirrorPreview
import top.ghhccghk.yadea.mirror.NavigationMirrorTouchAction
import top.ghhccghk.yadea.mirror.PlatformBitmap

internal class CarLifeFrameSource(
    context: Context,
    private val system: Boolean,
    private val onDisplayReconnect: (() -> Unit)? = null,
) : NavigationMirrorFrameSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audio = CarLifeAudioPlayer(context)
    override val navigationAudioControl get() = audio
    private val transport = CarLifeTransport(system, SOURCE_WIDTH, SOURCE_HEIGHT, SOURCE_FPS, audio)
    private val frameSignal = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private val queued = ArrayDeque<CarLifeVideoPacket>()
    private var queuedBytes = 0L
    private var surfaceId = nextSurfaceId.incrementAndGet()
    private var needsSync = true
    private var transportJob: Job? = null
    private var closed = false
    private var pressed = false
    private var lastX = 0
    private var lastY = 0
    private val cropPreview = FramePreviewDispatcher()

    @Volatile private var failure: ((String) -> Unit)? = null
    @Volatile private var onReset: (() -> Unit)? = null
    @Volatile private var projectionEnabled = false
    @Volatile private var targetFrameInterval = FrameRatePolicy.intervalMillis(FrameRatePolicy.SAFE_DEFAULT_FPS)
    @Volatile private var targetDimensions: FrameSourceDimensions? = null
    @Volatile private var crop = FrameCropConfig.FULL

    private val preview = MutableStateFlow<NavigationMirrorPreview?>(null)
    override val navigationPreview = preview.asStateFlow()
    private val status = MutableStateFlow(
        if (system) "请打开系统 CarLife+ 的无线连接页面并保持等待" else "正在等待系统 CarWith 启动",
    )
    override val navigationStatus = status.asStateFlow()
    override val isRunning: Boolean get() = synchronized(lock) { !closed && transportJob?.isActive == true }

    override suspend fun start(onFrame: (PlatformBitmap) -> Unit) {
        synchronized(lock) {
            check(!closed) { "车联帧源已关闭" }
            if (transportJob != null) return
            scope.launch { decodeFrames(onFrame) }
            transportJob = scope.launch {
                try {
                    transport.run(::acceptPacket, ::resetSurface, ::publishStatus, onDisplayReconnect = onDisplayReconnect)
                    fail("车联会话已结束，请重新打开车联来源")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    fail(error.message ?: "车联连接失败")
                }
            }
        }
    }

    override fun setProjectionEnabled(enabled: Boolean) {
        projectionEnabled = enabled
        frameSignal.trySend(Unit)
    }

    override fun updateTargetFps(fps: Int) {
        targetFrameInterval = FrameRatePolicy.intervalMillis(fps)
    }

    override fun updateTargetSize(width: Int, height: Int) {
        if (width < 2 || height < 2) return
        targetDimensions = FrameSourceDimensions(width, height)
        transport.updateDisplay(width, height)
    }

    override fun updateCropConfig(config: FrameCropConfig) {
        if (config.isValid) crop = config
    }

    override fun onFailure(handler: (String) -> Unit) {
        failure = handler
    }

    override fun onNavigationReset(handler: () -> Unit) {
        onReset = handler
    }

    override fun onSourceDimensions(handler: ((FrameSourceDimensions) -> Unit)?) {
        cropPreview.onSourceDimensions(handler)
    }

    override fun onPreviewFrame(handler: ((PlatformBitmap) -> Unit)?) {
        cropPreview.onPreviewFrame(handler)
    }

    override fun sendTouch(surfaceId: Long, action: NavigationMirrorTouchAction, x: Int, y: Int) {
        synchronized(lock) {
            if (closed || this.surfaceId != surfaceId) {
                logTouchDrop(action) { "closed=$closed requestedSurface=$surfaceId" }
                return
            }
            if (action == NavigationMirrorTouchAction.Cancel) {
                if (pressed) releaseTouch("uiCancel") else logTouchDrop(action) { "noActivePress" }
                return
            }
            val frame = preview.value
            val touchReady = transport.touchReady
            if (frame == null || !frame.acceptsTouch || !touchReady) {
                logTouchDrop(action) { "previewTouch=${frame?.acceptsTouch} transportTouch=$touchReady" }
                return
            }
            if (action != NavigationMirrorTouchAction.Down && !pressed) {
                logTouchDrop(action) { "noActivePress" }
                return
            }
            if (action == NavigationMirrorTouchAction.Down) releaseTouch("newDown")
            val sourceX = x.coerceIn(0, frame.dimensions.width - 1)
            val sourceY = y.coerceIn(0, frame.dimensions.height - 1)
            val code = when (action) {
                NavigationMirrorTouchAction.Down -> TOUCH_DOWN
                NavigationMirrorTouchAction.Move -> TOUCH_MOVE
                NavigationMirrorTouchAction.Up, NavigationMirrorTouchAction.Cancel -> TOUCH_UP
            }
            val queued = transport.touch(code, sourceX, sourceY)
            logTouchQueue(code, sourceX, sourceY, queued)
            if (queued) {
                lastX = sourceX
                lastY = sourceY
                pressed = action != NavigationMirrorTouchAction.Up
            } else if (action == NavigationMirrorTouchAction.Up) {
                releaseTouch("upNotQueued")
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            if (closed) return
            releaseTouch("sourceStopped")
            closed = true
            clearSurface("sourceStopped")
        }
        transport.close()
        audio.close()
        scope.cancel()
        frameSignal.close()
    }

    private fun fail(detail: String) {
        if (synchronized(lock) { !closed }) failure?.invoke(detail)
        stop()
    }

    private fun publishStatus(detail: String) {
        synchronized(lock) {
            if (!closed) status.value = detail
        }
        frameSignal.trySend(Unit)
    }

    private fun acceptPacket(packet: CarLifeVideoPacket) {
        synchronized(lock) {
            if (closed) return
            if (queued.size >= MAX_QUEUED_PACKETS || queuedBytes + packet.bytes.size > MAX_QUEUED_BYTES) {
                clearSurface("videoQueueOverflow")
                transport.requestKeyFrame()
            }
            if (packet.bytes.size > MAX_QUEUED_BYTES || (needsSync && !packet.sync)) return
            needsSync = false
            queued.addLast(packet)
            queuedBytes += packet.bytes.size
        }
        frameSignal.trySend(Unit)
    }

    private fun resetSurface() = resetSurface("transportReset")

    private fun resetSurface(reason: String) {
        synchronized(lock) { if (!closed) clearSurface(reason) }
        frameSignal.trySend(Unit)
    }

    private fun clearSurface(reason: String) {
        releaseTouch(reason)
        queued.clear()
        queuedBytes = 0L
        preview.value = null
        needsSync = true
        surfaceId = nextSurfaceId.incrementAndGet()
        onReset?.invoke()
    }

    private fun releaseTouch(reason: String) {
        if (pressed) {
            val queued = transport.touch(TOUCH_CANCEL, lastX, lastY)
            logTouchQueue(TOUCH_CANCEL, lastX, lastY, queued, reason)
        }
        pressed = false
    }

    private inline fun logTouchDrop(action: NavigationMirrorTouchAction, reason: () -> String) {
        if (action != NavigationMirrorTouchAction.Move) {
            Log.i(CAR_LIFE_TOUCH_LOG, "源端 $action surface=$surfaceId 已丢弃 reason=${reason()}")
        }
    }

    private fun logTouchQueue(code: Int, x: Int, y: Int, queued: Boolean, reason: String? = null) {
        if (code != TOUCH_MOVE) {
            val detail = if (reason == null) "" else " reason=$reason"
            Log.i(CAR_LIFE_TOUCH_LOG, "源端 ${touchName(code)} surface=$surfaceId xy=$x,$y queued=$queued$detail")
        }
    }

    private suspend fun decodeFrames(onFrame: (PlatformBitmap) -> Unit) {
        val decoder = CarLifeDecoder()
        var epoch = -1L
        var latest: Bitmap? = null
        var canvas: FrameSourceDimensions? = null
        var nextPhoneAt = 0L
        var nextVehicleAt = 0L
        var retryDecoder = true
        var awaitingProjection = false
        fun readyToPublish(): Boolean {
            val now = SystemClock.elapsedRealtime()
            return now >= nextPhoneAt || (projectionEnabled && now >= nextVehicleAt)
        }

        fun publishVehicle(frame: Bitmap, now: Long) {
            val out = projectionBitmap(frame)
            synchronized(lock) {
                if (!closed && epoch == surfaceId && projectionEnabled) onFrame(PlatformBitmap(out)) else out.recycle()
            }
            nextVehicleAt = now + targetFrameInterval
        }

        fun publish(frame: Bitmap) {
            val now = SystemClock.elapsedRealtime()
            val dimensions = canvas ?: FrameSourceDimensions(frame.width, frame.height)
            if (!synchronized(lock) { !closed && epoch == surfaceId }) {
                frame.recycle()
                return
            }
            if (now >= nextPhoneAt) {
                val scaled = scalePreview(frame)
                val kept = synchronized(lock) {
                    if (closed || epoch != surfaceId) false else {
                        preview.value = NavigationMirrorPreview(scaled.asImageBitmap(), dimensions, transport.touchReady, epoch)
                        true
                    }
                }
                if (kept) {
                    latest = scaled
                    cropPreview.publishDimensions(dimensions.width, dimensions.height)
                    if (cropPreview.shouldPublishFrame()) {
                        scaled.copy(Bitmap.Config.ARGB_8888, false)?.let { cropPreview.publishFrame(PlatformBitmap(it)) }
                    }
                } else if (scaled !== frame) {
                    scaled.recycle()
                }
                nextPhoneAt = now + PHONE_FRAME_INTERVAL
            }
            if (projectionEnabled && now >= nextVehicleAt) publishVehicle(frame, now)
            if (frame !== latest) frame.recycle()
        }

        try {
            while (true) {
                val (nextEpoch, packet) = synchronized(lock) {
                    if (closed) return
                    surfaceId to queued.removeFirstOrNull()?.also { queuedBytes -= it.bytes.size }
                }
                if (nextEpoch != epoch) {
                    decoder.reset()
                    epoch = nextEpoch
                    latest = null
                    canvas = null
                    nextPhoneAt = 0L
                    nextVehicleAt = 0L
                    awaitingProjection = projectionEnabled
                }
                if (projectionEnabled != awaitingProjection) {
                    awaitingProjection = projectionEnabled
                    nextVehicleAt = 0L
                    if (projectionEnabled) latest?.let { publishVehicle(it, SystemClock.elapsedRealtime()) }
                }
                synchronized(lock) {
                    preview.value?.takeIf { it.surfaceId == epoch && it.acceptsTouch != transport.touchReady }?.let {
                        if (!transport.touchReady) releaseTouch("transportNotReady")
                        preview.value = it.copy(acceptsTouch = transport.touchReady)
                    }
                }
                try {
                    if (packet == null) {
                        decoder.drainPending(::readyToPublish, ::publish)
                        if (withTimeoutOrNull(IDLE_POLL_INTERVAL) { frameSignal.receiveCatching() }?.isClosed == true) return
                    } else {
                        if (packet.width > 0 && packet.height > 0) {
                            canvas = FrameSourceDimensions(packet.width, packet.height)
                        }
                        decoder.decode(packet, ::readyToPublish, ::publish)
                        if (latest != null) retryDecoder = true
                    }
                } catch (error: IllegalStateException) {
                    if (!retryDecoder) throw error
                    retryDecoder = false
                    publishStatus("正在恢复车联视频解码")
                    resetSurface("decoderReset")
                    transport.requestKeyFrame()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            fail("车联视频解码失败：${error.message ?: "未知错误"}")
        } finally {
            decoder.close()
        }
    }

    private fun scalePreview(frame: Bitmap): Bitmap {
        val maxDimension = maxOf(frame.width, frame.height)
        if (maxDimension <= MAX_PHONE_EDGE) return frame
        val ratio = MAX_PHONE_EDGE.toFloat() / maxDimension
        return Bitmap.createScaledBitmap(frame, (frame.width * ratio).toInt().coerceAtLeast(1),
            (frame.height * ratio).toInt().coerceAtLeast(1), true)
    }

    private fun projectionBitmap(frame: Bitmap): Bitmap {
        val target = targetDimensions
        val viewport = if (target != null) {
            crop.withAspectRatio(target.aspectRatio, frame.width, frame.height)
        } else crop
        val rect = viewport.toPixelRect(frame.width, frame.height)
        val cropped = Bitmap.createBitmap(frame, rect.x, rect.y, rect.width, rect.height)
        val out = if (target == null) cropped else Bitmap.createScaledBitmap(cropped, target.width, target.height, true)
        if (cropped !== frame && cropped !== out) cropped.recycle()
        return if (out === frame) checkNotNull(frame.copy(Bitmap.Config.ARGB_8888, false)) else out
    }

    private companion object {
        val nextSurfaceId = AtomicLong()
        const val SOURCE_WIDTH = 960
        const val SOURCE_HEIGHT = 540
        const val SOURCE_FPS = 20
        const val MAX_PHONE_EDGE = 960
        const val PHONE_FRAME_INTERVAL = 65L
        const val IDLE_POLL_INTERVAL = 30L
        const val MAX_QUEUED_PACKETS = 30
        const val MAX_QUEUED_BYTES = 8L * 1024 * 1024
        const val TOUCH_DOWN = 0
        const val TOUCH_UP = 1
        const val TOUCH_MOVE = 2
        const val TOUCH_CANCEL = 3
    }
}
