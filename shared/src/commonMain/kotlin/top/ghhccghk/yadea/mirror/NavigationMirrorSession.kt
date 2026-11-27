package top.ghhccghk.yadea.mirror

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

internal class NavigationMirrorSession(
    private val scope: CoroutineScope,
    private val factory: FrameSourceFactory?,
    private val onFrame: (NavigationMirrorFrameSource, PlatformBitmap) -> Unit,
    private val onPreview: (NavigationMirrorFrameSource, NavigationMirrorPreview?) -> Unit,
    private val onReset: (NavigationMirrorFrameSource) -> Unit,
    private val onFailure: (NavigationMirrorFrameSource, String) -> Unit,
) {
    private val selected = MutableStateFlow(NavigationMirrorSource.Address)
    val selection = selected.asStateFlow()
    private val capabilities = MutableStateFlow(readCapabilities())
    val available = capabilities.asStateFlow()
    private val preview = MutableStateFlow<NavigationMirrorPreview?>(null)
    val frames = preview.asStateFlow()
    private val status = MutableStateFlow("")
    val message = status.asStateFlow()
    private val active = MutableStateFlow(false)
    val running = active.asStateFlow()
    private val audioControl = MutableStateFlow<NavigationMirrorAudioControl?>(null)
    val audio = audioControl.asStateFlow()

    @Volatile var source: NavigationMirrorFrameSource? = null
        private set
    private var workers: List<Job> = emptyList()

    init {
        if (factory != null) scope.launch {
            factory.navigationAvailabilityChanges.collect { refreshAvailability() }
        }
    }

    fun refreshAvailability() {
        capabilities.value = readCapabilities()
    }

    fun select(value: NavigationMirrorSource) {
        if (selected.value == value) return
        stop()
        selected.value = value
        refreshAvailability()
    }

    fun unavailableReason(): String? {
        val type = selected.value.frameSourceType
        val capability = readCapabilities().first { it.type == type }
        return if (capability.supported) null else capability.reason ?: "当前设备无法使用此导航来源"
    }

    fun start(crop: FrameCropConfig, openSystemPage: Boolean): NavigationMirrorFrameSource? {
        if (selected.value == NavigationMirrorSource.Address) return null
        val current = source
        if (current != null) return current
        refreshAvailability()
        unavailableReason()?.let {
            status.value = it
            return null
        }

        val created = try {
            factory?.createSource(FrameSourceRequest.ConnectedNavigation(selected.value, crop))
                as? NavigationMirrorFrameSource ?: error("当前设备未提供车联帧源")
        } catch (error: Exception) {
            status.value = error.message ?: "无法准备车联来源"
            return null
        }

        source = created
        audioControl.value = created.navigationAudioControl
        active.value = true
        status.value = created.navigationStatus.value
        created.onFailure { detail -> scope.launch { failed(created, detail) } }
        created.onNavigationReset { if (source === created) onReset(created) }
        workers = listOf(
            scope.launch {
                created.navigationPreview.collect { frame ->
                    if (source === created) {
                        preview.value = frame
                        onPreview(created, frame)
                    }
                }
            },
            scope.launch {
                created.navigationStatus.collect { detail ->
                    if (source === created) status.value = detail
                }
            },
            scope.launch {
                try {
                    created.start { frame -> onFrame(created, frame) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failed(created, error.message ?: "车联来源启动失败")
                }
            },
        )
        if (openSystemPage) openSystemPage()
        return source
    }

    fun openSystemPage() {
        factory?.openNavigationSource(selected.value)?.let { status.value = it }
    }

    fun sendTouch(surfaceId: Long, action: NavigationMirrorTouchAction, x: Int, y: Int) {
        source?.sendTouch(surfaceId, action, x, y)
    }

    fun stop(message: String = "") {
        val current = source
        source = null
        workers.forEach(Job::cancel)
        workers = emptyList()
        active.value = false
        audioControl.value = null
        preview.value = null
        status.value = message
        current?.release()
    }

    private fun failed(failedSource: NavigationMirrorFrameSource, detail: String) {
        if (source !== failedSource) return
        stop(detail)
        onFailure(failedSource, detail)
    }

    private fun readCapabilities(): List<FrameSourceCapability> {
        val supported = factory?.capabilities.orEmpty()
        return NavigationMirrorSource.entries.map { source ->
            val type = source.frameSourceType
            supported.firstOrNull { it.type == type }
                ?: FrameSourceCapability(type, supported = false, reason = "当前平台不支持此导航来源")
        }
    }
}
