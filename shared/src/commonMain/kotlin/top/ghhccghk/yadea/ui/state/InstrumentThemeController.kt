package top.ghhccghk.yadea.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import top.ghhccghk.yadea.instrumentskin.InstrumentImagePicker
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinDraft
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinExporter
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinGenerator
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinPack
import top.ghhccghk.yadea.instrumentskin.InstrumentSkinPreset
import top.ghhccghk.yadea.instrumentskin.InstrumentTransferSession
import top.ghhccghk.yadea.instrumentskin.loadInstrumentSkinReferencePack
import top.ghhccghk.yadea.instrumentskin.prepareInstrumentWallpaper
import top.ghhccghk.yadea.network.TcpTransport
import top.ghhccghk.yadea.network.createTcpTransport
import top.ghhccghk.yadea.toEpochMillis

enum class InstrumentThemeOperation {
    Wallpaper,
    GenerateSkin,
    ExportSkin,
    Skin,
}

data class InstrumentThemeState(
    val targetHost: String = "192.168.7.1",
    val wallpaperSource: String? = null,
    val portraitSource: String? = null,
    val backgroundSource: String? = null,
    val preset: InstrumentSkinPreset = InstrumentSkinPreset.PortraitOnly,
    val frameSources: Map<String, String> = emptyMap(),
    val generatedSkin: InstrumentSkinDraft? = null,
    val selectingImage: String? = null,
    val operation: InstrumentThemeOperation? = null,
    val progress: Float? = null,
    val status: String = "待命",
    val error: String? = null,
) {
    val busy: Boolean get() = operation != null
    val canEdit: Boolean get() = !busy && selectingImage == null
    val needsPresetImages: Boolean get() =
        InstrumentSkinPack.IMAGE_NAMES.any { it !in frameSources }
    val skinSourcesReady: Boolean get() = when {
        preset == InstrumentSkinPreset.FrameOnly -> frameSources.isNotEmpty()
        !needsPresetImages -> true
        else -> (!preset.usesPortrait || !portraitSource.isNullOrBlank()) &&
            (!preset.usesBackground || !backgroundSource.isNullOrBlank())
    }
}

/**
 * 仪表壁纸/皮肤的公共状态与控制入口。
 *
 * 协议、图片选择和位图管线都由平台适配；页面只依赖本类的语义状态。
 */
class InstrumentThemeController(
    private val scope: CoroutineScope,
    private val imagePicker: InstrumentImagePicker?,
    private val tcpFactory: () -> TcpTransport = ::createTcpTransport,
    private val skinGenerator: InstrumentSkinGenerator = InstrumentSkinGenerator(),
    private val interactionGuard: () -> String? = { null },
) {
    private val _state = MutableStateFlow(InstrumentThemeState())
    val state: StateFlow<InstrumentThemeState> = _state.asStateFlow()

    val canPickImages: Boolean get() = imagePicker?.canPick == true
    private val skinExporter = imagePicker as? InstrumentSkinExporter
    val canExportSkin: Boolean get() = skinExporter != null

    @Volatile
    private var activeTcp: TcpTransport? = null
    @Volatile
    private var activeJob: Job? = null
    private var targetWasEdited = false
    @Volatile
    private var closed = false
    private var imageRequestId = 0L

    fun updateTargetHost(value: String) {
        if (closed || !_state.value.canEdit) return
        targetWasEdited = true
        update { copy(targetHost = value, error = null) }
    }

    fun suggestTargetHost(value: String) {
        val host = value.trim()
        if (closed || host.isBlank() || targetWasEdited) return
        if (_state.value.operation in listOf(InstrumentThemeOperation.Wallpaper, InstrumentThemeOperation.Skin)) return
        update { copy(targetHost = host) }
    }

    fun selectPreset(preset: InstrumentSkinPreset) {
        if (closed || !_state.value.canEdit || _state.value.preset == preset) return
        update { copy(preset = preset, generatedSkin = null, status = "预设已更改，请重新生成皮肤", error = null) }
    }

    fun chooseWallpaper() = chooseImage("壁纸") { source ->
        copy(wallpaperSource = source)
    }

    fun choosePortrait() = chooseImage("小圈图片") { source ->
        copy(
            portraitSource = source,
            generatedSkin = if (preset.usesPortrait && needsPresetImages) null else generatedSkin,
        )
    }

    fun chooseBackground() = chooseImage("背景图片") { source ->
        copy(
            backgroundSource = source,
            generatedSkin = if (preset.usesBackground && needsPresetImages) null else generatedSkin,
        )
    }

    fun chooseSkinFrame(frameName: String) {
        if (frameName !in InstrumentSkinPack.IMAGE_NAMES) return
        chooseImage("帧 $frameName") { source ->
            copy(frameSources = frameSources + (frameName to source), generatedSkin = null)
        }
    }

    fun resetSkinFrame(frameName: String) {
        if (closed || !_state.value.canEdit || frameName !in _state.value.frameSources) return
        update {
            copy(
                frameSources = frameSources - frameName,
                generatedSkin = null,
                status = "已移除 $frameName 的自定义图，请重新生成皮肤",
                error = null,
            )
        }
    }

    fun startWallpaper() {
        if (closed || !_state.value.canEdit) return
        val source = _state.value.wallpaperSource
        if (source.isNullOrBlank()) {
            update { copy(error = "请先选择壁纸图片") }
            return
        }
        launchTask(InstrumentThemeOperation.Wallpaper, "开始设置仪表壁纸") {
            val tcp = openTarget()
            coroutineScope {
                val session = createSession(tcp, this)
                session.uploadWallpaper { display ->
                    update {
                        copy(status = "正在按 ${display.width}×${display.height} 转换壁纸")
                    }
                    prepareInstrumentWallpaper(
                        source = source,
                        width = display.width,
                        height = display.height,
                        format = display.format,
                    ) ?: error("壁纸图片读取或转换失败")
                }
            }
        }
    }

    fun generateSkin() {
        if (closed || !_state.value.canEdit) return
        val current = _state.value
        val preset = current.preset
        if (!current.skinSourcesReady) {
            update {
                copy(error = when {
                    preset == InstrumentSkinPreset.FrameOnly -> "请至少导入一张帧图片"
                    preset.usesPortrait && portraitSource.isNullOrBlank() -> "当前预设需要选择小圈图片"
                    else -> "当前预设需要选择背景图片"
                })
            }
            return
        }
        val portrait = current.portraitSource
        val background = current.backgroundSource

        launchTask(InstrumentThemeOperation.GenerateSkin, "正在离线生成仪表皮肤", requiresTarget = false) {
            val draft = withContext(Dispatchers.Default) {
                val reference = loadInstrumentSkinReferencePack()
                    ?: error("皮肤参考包不可用")
                update { copy(status = "正在准备参考皮肤", progress = 0f) }
                val pack = skinGenerator.generate(
                    referencePack = reference,
                    preset = preset,
                    portraitSource = portrait,
                    backgroundSource = background,
                    frameSources = current.frameSources,
                    onStatus = { message ->
                        update { copy(status = message) }
                    },
                    cancelled = { activeJob?.isActive != true },
                    onProgress = { value -> update { copy(progress = value) } },
                )
                ensureActive()
                InstrumentSkinDraft.fromPack(preset, pack)
            }
            update {
                copy(
                    generatedSkin = draft,
                    status = "皮肤已生成并校验（${draft.byteCount} 字节），可预览或上传",
                    progress = 1f,
                )
            }
        }
    }

    fun uploadGeneratedSkin() {
        if (closed || !_state.value.canEdit) return
        val draft = _state.value.generatedSkin
        if (draft == null) {
            update { copy(error = "请先生成并预览皮肤") }
            return
        }
        launchTask(InstrumentThemeOperation.Skin, "正在上传已生成的皮肤") {
            val tcp = openTarget()
            coroutineScope {
                createSession(tcp, this).uploadSkin(draft.copyPackBytes())
            }
        }
    }

    fun exportGeneratedSkin() {
        val exporter = skinExporter ?: return
        val draft = _state.value.generatedSkin ?: return
        launchTask(InstrumentThemeOperation.ExportSkin, "正在选择保存位置", requiresTarget = false) {
            val saved = exporter.saveSkinPack(draft.copyPackBytes())
            update { copy(status = if (saved) "皮肤包已导出" else "已取消导出") }
        }
    }

    fun cancelCurrent() {
        if (!_state.value.busy) return
        update { copy(status = "正在停止仪表任务…") }
        activeJob?.cancel()
        runCatching { activeTcp?.close() }
    }

    fun close() {
        closed = true
        imageRequestId++
        activeJob?.cancel()
        runCatching { activeTcp?.close() }
        _state.update { it.copy(operation = null, selectingImage = null, generatedSkin = null, progress = null) }
    }

    private fun chooseImage(label: String, updateSource: InstrumentThemeState.(String) -> InstrumentThemeState) {
        if (closed || !_state.value.canEdit) return
        val picker = imagePicker
        if (picker == null || !picker.canPick) {
            update { copy(error = "当前平台未提供图片选择器") }
            return
        }
        val requestId = ++imageRequestId
        update { copy(selectingImage = label, error = null) }
        try {
            picker.pick { result ->
                scope.launch {
                    if (closed || imageRequestId != requestId) return@launch
                    imageRequestId++
                    if (result.isNullOrBlank()) {
                        update { copy(selectingImage = null, status = "已取消选择$label") }
                    } else {
                        update { updateSource(result).copy(selectingImage = null, status = "已选择$label", error = null) }
                    }
                }
            }
        } catch (error: Exception) {
            imageRequestId++
            update { copy(selectingImage = null, error = error.message ?: "无法打开图片选择器") }
        }
    }

    private fun launchTask(
        operation: InstrumentThemeOperation,
        initialStatus: String,
        requiresTarget: Boolean = true,
        block: suspend () -> Unit,
    ) {
        if (closed || !_state.value.canEdit || !scope.isActive) return
        if (requiresTarget) {
            interactionGuard()?.let { reason ->
                update { copy(error = reason, status = "仪表任务未开始") }
                return
            }
            if (_state.value.targetHost.isBlank()) {
                update { copy(error = "仪表 IP 不能为空", status = "仪表任务未开始") }
                return
            }
        }
        update {
            copy(
                operation = operation,
                progress = null,
                status = initialStatus,
                error = null,
            )
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                update { copy(status = "仪表任务已停止", progress = null) }
                throw cancelled
            } catch (error: Throwable) {
                update {
                    if (!isActive) copy(status = "仪表任务已停止", error = null, progress = null) else copy(
                        status = "仪表任务失败",
                        error = error.message?.takeIf { it.isNotBlank() } ?: "未知错误",
                        progress = null,
                    )
                }
            }
        }
        activeJob = job
        // 任务在首次调度前就被取消时，协程体的 finally 不会执行。
        job.invokeOnCompletion { cause ->
            if (activeJob === job) {
                runCatching { activeTcp?.close() }
                activeTcp = null
                activeJob = null
                update {
                    copy(
                        operation = null,
                        progress = null,
                        status = if (cause is CancellationException) "仪表任务已停止" else status,
                        error = if (cause is CancellationException) null else error,
                    )
                }
            }
        }
        job.start()
    }

    private suspend fun openTarget(): TcpTransport {
        currentCoroutineContext().ensureActive()
        val host = _state.value.targetHost.trim()
        require(host.isNotBlank()) { "仪表 IP 不能为空" }
        val tcp = tcpFactory()
        activeTcp = tcp
        update { copy(status = "正在连接仪表 $host:8880") }
        try {
            tcp.connect(host, INSTRUMENT_PORT, timeoutMs = CONNECT_TIMEOUT_MS)
        } catch (error: Throwable) {
            tcp.close()
            if (activeTcp === tcp) activeTcp = null
            throw error
        }
        return tcp
    }

    private fun createSession(
        tcp: TcpTransport,
        sessionScope: CoroutineScope,
    ): InstrumentTransferSession = InstrumentTransferSession(
        tcp = tcp,
        scope = sessionScope,
        timestampMillis = { getCurrentTime().toEpochMillis() },
        currentTime = ::getCurrentTime,
        onStatus = { message -> update { copy(status = message) } },
        onProgress = { progress ->
            progress?.let {
                update {
                    copy(progress = it.coerceIn(0f, 1f))
                }
            }
        },
        cancelled = { activeJob?.isActive != true },
    )

    private fun update(transform: InstrumentThemeState.() -> InstrumentThemeState) {
        _state.update { if (closed) it else it.transform() }
    }

    private companion object {
        const val INSTRUMENT_PORT = 8880
        const val CONNECT_TIMEOUT_MS = 15_000L
    }
}
