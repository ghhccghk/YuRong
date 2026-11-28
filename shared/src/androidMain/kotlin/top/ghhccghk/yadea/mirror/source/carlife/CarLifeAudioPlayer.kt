package top.ghhccghk.yadea.mirror.source.carlife

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.ghhccghk.yadea.mirror.NavigationMirrorAudioControl
import top.ghhccghk.yadea.mirror.NavigationMirrorAudioOutput
import top.ghhccghk.yadea.mirror.NavigationMirrorAudioState

internal class CarLifeAudioPlayer(context: Context) : NavigationMirrorAudioControl, AutoCloseable {
    private val manager = checkNotNull(context.applicationContext.getSystemService(AudioManager::class.java))
    private val callbackHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val pairedBluetooth: CarLifePairedBluetoothAudio
    private val closed = AtomicBoolean()
    private val devicesChanged = AtomicBoolean(true)
    private val selected = AtomicReference<NavigationMirrorAudioOutput?>()
    private val published = MutableStateFlow(NavigationMirrorAudioState())
    override val state = published.asStateFlow()

    private val devicesCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refreshDevices()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refreshDevices()
    }
    private val routingListener = AudioRouting.OnRoutingChangedListener { signal.trySend(Unit) }
    private val streams = CarLifeAudioLane.entries.map { Stream(it) }

    init {
        manager.registerAudioDeviceCallback(devicesCallback, callbackHandler)
        pairedBluetooth = CarLifePairedBluetoothAudio(context.applicationContext, scope)
        scope.launch { pairedBluetooth.state.collect { signal.trySend(Unit) } }
        scope.launch { play() }
    }

    override fun refreshPairedBluetoothAudio() = pairedBluetooth.refresh()

    override fun selectOutput(id: Int?) {
        if (closed.get()) return
        val output = id?.let { idToFind -> state.value.availableOutputs.firstOrNull { it.id == idToFind } ?: return }
        selected.set(output)
        signal.trySend(Unit)
    }

    fun configure(lane: CarLifeAudioLane, format: CarLifePcmFormat) {
        if (closed.get()) return
        streams[lane.ordinal].configure(format)
        Log.i(TAG, "${lane.name} PCM16 ${format.sampleRate} Hz ${format.channels} ch")
        signal.trySend(Unit)
    }

    fun pcm(lane: CarLifeAudioLane, bytes: ByteArray) {
        if (!closed.get() && streams[lane.ordinal].offer(bytes)) signal.trySend(Unit)
    }

    fun finish(lane: CarLifeAudioLane) {
        if (closed.get()) return
        streams[lane.ordinal].finish()
        signal.trySend(Unit)
    }

    fun reset(lane: CarLifeAudioLane) {
        streams[lane.ordinal].configure(null)
        signal.trySend(Unit)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { manager.unregisterAudioDeviceCallback(devicesCallback) }
        pairedBluetooth.close()
        streams.forEach { it.configure(null) }
        signal.close()
        scope.cancel()
    }

    private fun refreshDevices() {
        devicesChanged.set(true)
        signal.trySend(Unit)
    }

    private suspend fun play() {
        var devices = emptyList<AudioDeviceInfo>()
        var mediaAddresses: Set<String>? = null
        var pairedSnapshot = pairedBluetooth.state.value
        var pairedForDisplay = pairedSnapshot.forMediaRoutes(mediaAddresses)
        try {
            while (scope.isActive && !closed.get()) {
                val routesChanged = devicesChanged.getAndSet(false)
                if (routesChanged) {
                    val available = runCatching {
                        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                            .filter { it.isSelectableMediaOutput() }
                            .sortedWith(compareBy<AudioDeviceInfo> { it.outputPriority() }.thenBy { it.label() })
                    }.onFailure { Log.w(TAG, "读取 Android 媒体音频输出失败", it) }.getOrNull()
                    devices = available.orEmpty()
                    mediaAddresses = available?.let { bluetoothMediaAddresses(it) }
                }
                val latestPaired = pairedBluetooth.state.value
                if (routesChanged || latestPaired != pairedSnapshot) {
                    pairedSnapshot = latestPaired
                    pairedForDisplay = latestPaired.forMediaRoutes(mediaAddresses)
                }
                val preference = selected.get()
                val target = devices.firstOrNull { it.id == preference?.id }
                val now = SystemClock.elapsedRealtime()
                streams.forEach { it.pump(preference?.id, target, now) }
                val routed = streams.mapNotNull { it.audibleOutput }.distinct()
                published.value = NavigationMirrorAudioState(
                    availableOutputs = devices.map { NavigationMirrorAudioOutput(it.id, it.label()) },
                    selectedOutput = preference,
                    activeOutputNames = routed,
                    waitingForSelectedOutput = preference != null && streams.any { it.waitingForRoute },
                    playbackError = streams.any { it.failed },
                    pairedBluetoothAudio = pairedForDisplay,
                )
                val retryDelay = when {
                    streams.any { it.hasPendingPcm } -> WRITE_RETRY_MS
                    streams.any { it.hasTrack } -> ACTIVE_POLL_MS
                    else -> null
                }
                if (retryDelay == null) {
                    if (signal.receiveCatching().isClosed) break
                } else {
                    withTimeoutOrNull(retryDelay) { signal.receiveCatching() }
                }
            }
        } finally {
            streams.forEach { it.releaseTrack() }
        }
    }

    private fun bluetoothMediaAddresses(devices: List<AudioDeviceInfo>): Set<String>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return buildSet {
            for (device in devices) {
                if (!device.isBluetoothMediaOutput()) continue
                val address = device.address
                if (address.isNullOrBlank() || address == "02:00:00:00:00:00") return null
                add(address.uppercase())
            }
        }
    }

    private fun createTrack(lane: CarLifeAudioLane, format: CarLifePcmFormat): AudioTrack {
        val mask = if (format.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minimum = AudioTrack.getMinBufferSize(format.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Unsupported PCM format" }
        val bufferSize = maxOf(minimum, format.sampleRate * format.frameBytes * TRACK_BUFFER_MS / 1_000)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(if (lane == CarLifeAudioLane.Tts) {
                        AudioAttributes.CONTENT_TYPE_SPEECH
                    } else AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(mask)
                    .setSampleRate(format.sampleRate)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSize)
            .build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack not initialized" }
            track.addOnRoutingChangedListener(routingListener, callbackHandler)
            return track
        } catch (error: RuntimeException) {
            track.release()
            throw error
        }
    }

    private data class QueuedPcm(val bytes: ByteArray, val size: Int)

    private inner class Stream(private val lane: CarLifeAudioLane) {
        // Ingress from the socket selector. AudioTrack access stays on the playback coroutine.
        private val lock = Any()
        private val queue = ArrayDeque<QueuedPcm>()
        private var inputFormat: CarLifePcmFormat? = null
        private var epoch = 0L
        private var queuedBytes = 0
        private var ending = false

        private var track: AudioTrack? = null
        private var playEpoch = -1L
        private var current: QueuedPcm? = null
        private var offset = 0
        private var selectedId: Int? = null
        private var preferredId: Int? = null
        private var routeSet = false
        private var muted = false
        private var lastWriteAt = 0L
        private var retryAt = 0L
        private var drainBy = 0L
        private var writtenFrames = 0L
        var audibleOutput: String? = null
            private set
        var waitingForRoute = false
            private set
        var failed = false
            private set
        val hasPendingPcm get() = current != null || synchronized(lock) { queue.isNotEmpty() }
        val hasTrack get() = track != null

        fun configure(format: CarLifePcmFormat?) = synchronized(lock) {
            inputFormat = format
            epoch++
            ending = false
            queue.clear()
            queuedBytes = 0
        }

        fun offer(bytes: ByteArray): Boolean = synchronized(lock) {
            val format = inputFormat ?: return false
            if (ending) return false
            val size = bytes.size - bytes.size % format.frameBytes
            val capacity = format.sampleRate * format.frameBytes * QUEUE_MS / 1000
            if (size == 0 || size > capacity) return false
            while (queuedBytes + size > capacity || queue.size >= MAX_PACKETS) {
                queuedBytes -= queue.removeFirst().size
            }
            queue.addLast(QueuedPcm(bytes, size))
            queuedBytes += size
            true
        }

        fun finish() = synchronized(lock) { ending = true }

        fun pump(selection: Int?, device: AudioDeviceInfo?, now: Long) {
            val (generation, format) = synchronized(lock) { epoch to inputFormat }
            if (playEpoch != generation) {
                releaseTrack()
                current = null
                playEpoch = generation
                retryAt = 0
                failed = false
            }
            if (format == null || now < retryAt) return
            try {
                repeat(MAX_WRITES_PER_TICK) {
                    if (current == null) {
                        current = synchronized(lock) {
                            if (epoch != generation) null
                            else queue.removeFirstOrNull()?.also { queuedBytes -= it.size }
                        }
                        offset = 0
                    }
                    val chunk = current
                    if (chunk == null) {
                        handleIdle(selection, device, now)
                        return
                    }
                    val output = track ?: createTrack(lane, format).also {
                        track = it
                        applyRoute(it, selection, device)
                        it.play()
                        Log.i(TAG, "${lane.name} PCM 播放已启动")
                    }
                    applyRoute(output, selection, device)
                    if (closed.get() || synchronized(lock) { epoch != generation }) return
                    val count = output.write(chunk.bytes, offset, chunk.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                    check(count >= 0) { "AudioTrack.write=$count" }
                    if (count == 0) return
                    failed = false
                    lastWriteAt = now
                    writtenFrames += count / format.frameBytes
                    offset += count
                    if (offset == chunk.size) current = null
                }
                // A full batch might have left more queued PCM even if the current packet ended.
                signal.trySend(Unit)
            } catch (error: RuntimeException) {
                Log.w(TAG, "${lane.name} PCM 播放失败", error)
                releaseTrack()
                current = null
                failed = true
                retryAt = now + PLAYBACK_ERROR_RETRY_MS
            }
        }

        private fun handleIdle(selection: Int?, device: AudioDeviceInfo?, now: Long) {
            val output = track ?: return
            applyRoute(output, selection, device)
            if (synchronized(lock) { ending }) {
                if (drainBy == 0L) drainBy = now + MAX_DRAIN_MS
                val played = Integer.toUnsignedLong(output.playbackHeadPosition)
                if (played >= writtenFrames || now >= drainBy) releaseTrack()
            } else if (now - lastWriteAt >= IDLE_RELEASE_MS) {
                releaseTrack()
            }
        }

        private fun applyRoute(output: AudioTrack, selection: Int?, target: AudioDeviceInfo?) {
            if (!routeSet || selection != selectedId || target?.id != preferredId) {
                // setPreferredDevice is advisory. Suppress explicit routes until Android confirms the output.
                if (selection != null) setMuted(output, true)
                val accepted = output.setPreferredDevice(target)
                selectedId = selection
                preferredId = target?.id
                routeSet = true
                Log.i(TAG, "${lane.name} 音频路由偏好${if (accepted) "已提交" else "未接受"}")
            }
            val actual = output.routedDevice
            waitingForRoute = selection != null && actual?.id != selection
            setMuted(output, waitingForRoute)
            val nextOutput = actual?.takeUnless { waitingForRoute }?.label()
            if (nextOutput != null && nextOutput != audibleOutput) {
                Log.i(TAG, "${lane.name} 已确认音频输出：$nextOutput")
            }
            audibleOutput = nextOutput
        }

        private fun setMuted(output: AudioTrack, value: Boolean) {
            if (muted == value) return
            check(output.setVolume(if (value) 0f else 1f) == AudioTrack.SUCCESS)
            muted = value
        }

        fun releaseTrack() {
            val output = track
            track = null
            routeSet = false
            muted = false
            audibleOutput = null
            waitingForRoute = false
            writtenFrames = 0
            drainBy = 0
            if (output != null) {
                runCatching { output.removeOnRoutingChangedListener(routingListener) }
                runCatching { output.pause() }
                runCatching { output.flush() }
                runCatching { output.release() }
            }
        }
    }

    private fun AudioDeviceInfo.isSelectableMediaOutput(): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC,
        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
        AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_AUX_LINE -> true
        else -> false
    }

    private fun AudioDeviceInfo.outputPriority(): Int = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 0
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> 1
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 2
        else -> 3
    }

    private fun AudioDeviceInfo.isBluetoothMediaOutput(): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
        else -> false
    }

    private fun AudioDeviceInfo.label(): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "手机扬声器"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "手机听筒"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> productName.toString().trim().ifEmpty { "有线耳机（带麦克风）" }
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> productName.toString().trim().ifEmpty { "有线耳机" }
        else -> productName.toString().trim().ifEmpty {
            if (isBluetoothMediaOutput()) "蓝牙媒体设备" else "Android 媒体设备"
        }
    }

    private companion object {
        const val TAG = "CarLifeAudio"
        const val TRACK_BUFFER_MS = 60
        const val QUEUE_MS = 250
        const val MAX_PACKETS = 64
        const val MAX_WRITES_PER_TICK = 8
        const val WRITE_RETRY_MS = 10L
        const val ACTIVE_POLL_MS = 80L
        const val MAX_DRAIN_MS = 600L
        const val IDLE_RELEASE_MS = 1_000L
        const val PLAYBACK_ERROR_RETRY_MS = 1_000L
    }
}
