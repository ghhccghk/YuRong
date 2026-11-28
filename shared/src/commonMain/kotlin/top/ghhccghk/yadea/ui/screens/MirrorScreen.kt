package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.launch
import top.ghhccghk.yadea.mirror.FrameSourceCapability
import top.ghhccghk.yadea.mirror.FrameSourceType
import top.ghhccghk.yadea.mirror.MirrorConnectStage
import top.ghhccghk.yadea.mirror.MirrorPreviewPanel
import top.ghhccghk.yadea.mirror.MirrorQualityPreset
import top.ghhccghk.yadea.mirror.MirrorState
import top.ghhccghk.yadea.mirror.NavigationMirrorSource
import top.ghhccghk.yadea.mirror.fmt
import top.ghhccghk.yadea.ui.components.NavigationMirrorAudioPanel

@Composable
fun MirrorScreen(
    viewModel: AppViewModel,
    // 轻量提示状态由主界面创建后传入，用于回报一次性操作的结果。
    snackbarHostState: AppSnackbarHostState? = null,
) {
    // 提示由本页面自己的作用域发起，页面离开组合时挂起的提示会随之取消。
    val feedbackScope = rememberCoroutineScope()
    val mirrorState by viewModel.mirrorState.collectAsState()
    val mirrorStatus by viewModel.mirrorStatus.collectAsState()
    val frameCount by viewModel.frameCount.collectAsState()
    val bytesSent by viewModel.bytesSent.collectAsState()
    val mirrorMetrics by viewModel.mirrorMetrics.collectAsState()
    val mirrorQuality by viewModel.mirrorQuality.collectAsState()
    val selectedSource by viewModel.selectedSource.collectAsState()
    val sourceCapabilities = viewModel.sourceCapabilities
    val navigationSource by viewModel.navigationMirrorSource.collectAsState()
    val navigationCapabilities by viewModel.navigationMirrorCapabilities.collectAsState()
    val sourceUri by viewModel.sourceUri.collectAsState()
    val sourceDimensions by viewModel.sourceDimensions.collectAsState()
    val sourcePreviewJpeg by viewModel.sourcePreviewJpeg.collectAsState()
    val navConfig by viewModel.navConfig.collectAsState()
    val cropConfig by viewModel.cropConfig.collectAsState()
    val p2pGroupOwnerIp by viewModel.p2pGroupOwnerIp.collectAsState()
    val wifiIp by viewModel.wifiIp.collectAsState()
    val autoConnectState by viewModel.mirrorConnectState.collectAsState()
    val autoConnecting = autoConnectState.stage in setOf(
        MirrorConnectStage.SendingBle,
        MirrorConnectStage.WaitingWifi,
        MirrorConnectStage.DiscoveringP2p,
        MirrorConnectStage.ConnectingP2p,
        MirrorConnectStage.ConnectingTcp,
    )

    var targetHost by remember { mutableStateOf("") }
    var targetHostEdited by remember { mutableStateOf(false) }
    var tcpPort by remember { mutableStateOf("8888") }
    var udpPort by remember { mutableStateOf("8889") }

    LaunchedEffect(p2pGroupOwnerIp, wifiIp) {
        if (!targetHostEdited) {
            if (p2pGroupOwnerIp.isNotEmpty()) {
                targetHost = p2pGroupOwnerIp
            } else if (wifiIp.isNotEmpty() && targetHost.isEmpty()) {
                targetHost = wifiIp.replace(Regex("\\.\\d+$"), ".1")
            }
        }
    }

    val isMirroring = mirrorState == MirrorState.Running
    val sourceLocked = autoConnecting || isMirroring || mirrorState == MirrorState.Negotiating
    val sourceType = FrameSourceType.entries.getOrNull(selectedSource)
    val isNavigation = sourceType == FrameSourceType.Navigation
    val isConnectedNavigation = isNavigation && navigationSource != NavigationMirrorSource.Address
    val cameraCapability = sourceCapabilities.capability(FrameSourceType.Camera)
    val screenCapability = sourceCapabilities.capability(FrameSourceType.Screen)
    val videoCapability = sourceCapabilities.capability(FrameSourceType.Video)
    val selectedNavigationCapability = navigationCapabilities.capability(navigationSource.frameSourceType)
    val hasSupportedSource = listOfNotNull(cameraCapability, screenCapability, videoCapability).any { it.supported } ||
        navigationCapabilities.any { it.supported }
    val selectedSourceSupported = if (isNavigation) {
        selectedNavigationCapability?.supported == true
    } else {
        sourceCapabilities.capability(sourceType)?.supported == true
    }
    val requiresUri = sourceType == FrameSourceType.Video ||
        (isNavigation && navigationSource == NavigationMirrorSource.Address)
    val canStartProjection = !sourceLocked && selectedSourceSupported && (!requiresUri || sourceUri.isNotBlank())
    val dimensions = AppDesign.dimensions

    // 协商阶段的加载弹窗允许手动关闭，避免长时间等待时界面被完全锁死。
    var loadingDialogDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(mirrorState) {
        if (mirrorState == MirrorState.Negotiating) loadingDialogDismissed = false
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = dimensions.pageHorizontalPadding,
            vertical = dimensions.pageVerticalPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(dimensions.sectionSpacing),
    ) {
        item {
            AppPageHeader(
                title = "投屏控制",
                subtitle = mirrorStatus,
            )
        }

        if (!hasSupportedSource) {
            item {
                AppTip(
                    kind = AppTipKind.Warning,
                    title = "当前平台没有可用的投屏源",
                    message = "摄像头、屏幕、视频和导航源均不可用，投屏入口已禁用。",
                )
            }
        }

        if (mirrorState == MirrorState.Failed) {
            item {
                AppTip(
                    kind = AppTipKind.Error,
                    title = "投屏失败",
                    message = mirrorStatus,
                )
            }
        }

        item {
            AppSection(title = "一键投屏") {
                AppListRow(
                    title = "链路状态",
                    value = autoConnectState.stage.label,
                    summary = autoConnectState.message.ifBlank {
                        "通过 BLE 打开车端 Wi-Fi/P2P，再自动连接仪表"
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                ) {
                    AppButton(
                        onClick = { viewModel.startAutoMirror() },
                        enabled = canStartProjection,
                        modifier = Modifier.weight(1f),
                    ) {
                        AppText(if (autoConnecting) "建链中…" else "一键投屏")
                    }
                    if (autoConnecting) {
                        AppOutlinedButton(
                            onClick = { viewModel.cancelAutoMirror() },
                            modifier = Modifier.weight(1f),
                        ) {
                            AppText("取消")
                        }
                    }
                }
            }
        }

        item {
            AppSection(title = "仪表连接") {
                AppTextField(
                    value = targetHost,
                    onValueChange = {
                        targetHostEdited = true
                        targetHost = it
                    },
                    label = "仪表 IP 地址",
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.compactSpacing,
                    ),
                    singleLine = true,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.compactSpacing,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                ) {
                    AppTextField(
                        value = tcpPort,
                        onValueChange = { tcpPort = it },
                        label = "TCP 控制端口",
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                    AppTextField(
                        value = udpPort,
                        onValueChange = { udpPort = it },
                        label = "UDP 图片端口",
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                    )
                }
                if (p2pGroupOwnerIp.isNotEmpty()) {
                    AppListRow(title = "P2P GroupOwner", value = p2pGroupOwnerIp)
                }
                if (wifiIp.isNotEmpty()) {
                    AppListRow(title = "WiFi 本机", value = wifiIp)
                }
            }
        }

        item {
            AppSection(title = "投屏状态") {
                AppListRow(
                    title = "当前状态",
                    value = when (mirrorState) {
                        MirrorState.Running -> "投屏中"
                        MirrorState.Negotiating -> "连接中..."
                        MirrorState.Failed -> "失败"
                        MirrorState.Stopped -> "已停止"
                        MirrorState.Idle -> "空闲"
                    },
                    trailing = {
                        if (mirrorState == MirrorState.Negotiating) {
                            AppLoadingIndicator()
                        }
                    },
                )
                AppListRow(title = "运行详情", summary = mirrorStatus)
                if (isMirroring) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = dimensions.itemHorizontalPadding,
                            vertical = dimensions.itemVerticalPadding,
                        ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StatItem("帧数", "$frameCount")
                        StatItem("已发送", formatBytes(bytesSent))
                        StatItem("发送帧率", if (mirrorMetrics.sentFrames > 0) "${fmt(mirrorMetrics.sendFps.toFloat(), 1)} fps" else "-- fps")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = dimensions.itemHorizontalPadding,
                            vertical = dimensions.compactSpacing,
                        ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StatItem(
                            "JPEG 画质",
                            if (mirrorMetrics.jpegQuality > 0) {
                                mirrorMetrics.jpegQuality.toString()
                            } else {
                                "--"
                            },
                        )
                        StatItem(
                            "超限降质",
                            if (mirrorMetrics.jpegRetried) "是" else "否",
                        )
                    }
                }
            }
        }

        item {
            AppText(
                text = "投屏源",
                style = AppDesign.typography.sectionTitle,
                color = AppDesign.colors.primary,
                modifier = Modifier.padding(horizontal = dimensions.itemHorizontalPadding),
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
            ) {
                SourceButton(
                    text = "摄像头",
                    selected = sourceType == FrameSourceType.Camera,
                    modifier = Modifier.weight(1f),
                    enabled = !sourceLocked && cameraCapability?.supported == true,
                    reason = cameraCapability?.reason,
                ) { viewModel.selectSource(FrameSourceType.Camera.ordinal) }
                SourceButton(
                    text = "屏幕",
                    selected = sourceType == FrameSourceType.Screen,
                    modifier = Modifier.weight(1f),
                    enabled = !sourceLocked && screenCapability?.supported == true,
                    reason = screenCapability?.reason,
                ) { viewModel.selectSource(FrameSourceType.Screen.ordinal) }
                SourceButton(
                    text = "视频",
                    selected = sourceType == FrameSourceType.Video,
                    modifier = Modifier.weight(1f),
                    enabled = !sourceLocked && videoCapability?.supported == true,
                    reason = videoCapability?.reason,
                ) { viewModel.chooseVideoSource() }
                SourceButton(
                    text = "导航",
                    selected = isNavigation,
                    modifier = Modifier.weight(1f),
                    enabled = !sourceLocked,
                ) { viewModel.selectSource(FrameSourceType.Navigation.ordinal) }
            }
        }

        if (isNavigation) {
            item {
                NavigationSourceSelector(
                    source = navigationSource,
                    capabilities = navigationCapabilities,
                    sourceUri = sourceUri,
                    enabled = !sourceLocked,
                    onSourceSelected = viewModel::selectNavigationMirrorSource,
                    onAddressChanged = viewModel::updateSourceUri,
                )
            }
        }

        if (isConnectedNavigation) {
            item(key = navigationSource) {
                NavigationPreviewSection(
                    viewModel = viewModel,
                    source = navigationSource,
                    supported = selectedSourceSupported,
                    sourceLocked = sourceLocked,
                )
            }
        }

        item {
            AppSection(title = "投屏画质") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                ) {
                    AppSegmentedControl(
                        options = MirrorQualityPreset.entries.map { it.label },
                        selectedIndex = MirrorQualityPreset.entries.indexOf(mirrorQuality.preset),
                        onSelected = {
                            viewModel.selectMirrorQuality(MirrorQualityPreset.entries[it])
                        },
                    )
                    AppText(
                        "分辨率始终使用仪表协商尺寸；档位只调整 JPEG 画质。",
                        style = AppDesign.typography.summary,
                    )
                }
                if (mirrorQuality.preset == MirrorQualityPreset.Custom) {
                    AppSliderPreference(
                        title = "自定义画质",
                        summary = "画面复杂时会自动降一次画质，保证能发送",
                        value = mirrorQuality.customQuality.toFloat(),
                        valueRange = 40f..95f,
                        steps = 54,
                        valueText = "画质 ${mirrorQuality.customQuality}",
                        onValueChange = {
                            viewModel.previewMirrorQualityCustom(it.toInt())
                        },
                        onValueChangeFinished = {
                            viewModel.commitMirrorQualityCustom(mirrorQuality.customQuality)
                        },
                    )
                }
            }
        }

        if (sourceType == FrameSourceType.Video) {
            item {
                AppSection(title = "视频源") {
                    AppTextField(
                        value = sourceUri,
                        onValueChange = viewModel::updateSourceUri,
                        label = "视频文件或网络地址",
                        enabled = !sourceLocked,
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = dimensions.itemHorizontalPadding,
                            vertical = dimensions.compactSpacing,
                        ),
                    )
                    if (viewModel.canPickVideoSource) {
                        AppButton(
                            onClick = viewModel::chooseVideoSource,
                            enabled = !sourceLocked,
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = dimensions.itemHorizontalPadding,
                                vertical = dimensions.itemVerticalPadding,
                            ),
                        ) {
                            AppText("选择视频文件")
                        }
                    }
                }
            }
        }

        item {
            AppText(
                text = "投屏区域",
                style = AppDesign.typography.sectionTitle,
                color = AppDesign.colors.primary,
                modifier = Modifier.padding(horizontal = dimensions.itemHorizontalPadding),
            )
        }

        item {
            MirrorPreviewPanel(
                cropConfig = cropConfig,
                previewJpeg = sourcePreviewJpeg,
                sourceWidth = sourceDimensions.width,
                sourceHeight = sourceDimensions.height,
                projectionWidth = navConfig.width,
                projectionHeight = navConfig.height,
                onCropChange = { viewModel.updateCrop(it) },
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = dimensions.compactSpacing),
                horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
            ) {
                if (isMirroring) {
                    AppButton(
                        onClick = {
                            viewModel.stopMirror()
                            // 停止投屏后页面已回到待命状态，用轻量提示确认这次操作。
                            snackbarHostState?.let { state ->
                                feedbackScope.launch { state.showSnackbar("已停止投屏") }
                            }
                        },
                        modifier = Modifier.weight(1f).height(56.dp),
                        containerColor = AppDesign.colors.error,
                    ) {
                        AppText("⏹ 停止投屏", style = AppDesign.typography.button)
                    }
                } else {
                    AppButton(
                        onClick = {
                            viewModel.startMirror(
                                targetHost,
                                tcpPort.toIntOrNull() ?: 8888,
                                udpPort.toIntOrNull() ?: 8889,
                            )
                        },
                        modifier = Modifier.weight(1f).height(56.dp),
                        enabled = canStartProjection && targetHost.isNotBlank(),
                    ) {
                        AppText("▶ 开始投屏", style = AppDesign.typography.button)
                    }
                }
            }
        }
    }

    AppLoadingDialog(
        show = mirrorState == MirrorState.Negotiating && !loadingDialogDismissed,
        title = "正在连接仪表",
        message = mirrorStatus,
        onDismissRequest = { loadingDialogDismissed = true },
    )
}

@Composable
private fun NavigationSourceSelector(
    source: NavigationMirrorSource,
    capabilities: List<FrameSourceCapability>,
    sourceUri: String,
    enabled: Boolean,
    onSourceSelected: (NavigationMirrorSource) -> Unit,
    onAddressChanged: (String) -> Unit,
) {
    val dimensions = AppDesign.dimensions
    val sources = NavigationMirrorSource.entries
    AppSection(title = "导航源") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(
                horizontal = dimensions.itemHorizontalPadding,
                vertical = dimensions.itemVerticalPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                sources.forEach { option ->
                    val selected = source == option
                    AppFilterChip(
                        label = option.label,
                        selected = selected,
                        enabled = enabled && capabilities.capability(option.frameSourceType)?.supported == true,
                        onClick = { if (!selected) onSourceSelected(option) },
                        modifier = Modifier.weight(1f).semantics {
                            this.selected = selected
                            role = Role.RadioButton
                        },
                    )
                }
            }
            sources.forEach { option ->
                val capability = capabilities.capability(option.frameSourceType)
                if (capability?.supported != true || (source == option && capability.reason != null)) {
                    AppText(
                        text = "${option.label}：${capability?.reason ?: "当前平台不支持此来源"}",
                        style = AppDesign.typography.summary,
                        color = AppDesign.colors.onSurfaceVariant,
                    )
                }
            }
            if (source == NavigationMirrorSource.Address &&
                capabilities.capability(source.frameSourceType)?.supported == true
            ) {
                AppTextField(
                    value = sourceUri,
                    onValueChange = onAddressChanged,
                    label = "导航图片流或视频地址",
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun NavigationPreviewSection(
    viewModel: AppViewModel,
    source: NavigationMirrorSource,
    supported: Boolean,
    sourceLocked: Boolean,
) {
    val active by viewModel.navigationMirrorActive.collectAsState()
    val status by viewModel.navigationMirrorStatus.collectAsState()
    val dimensions = AppDesign.dimensions
    AppSection(title = "手机导航预览") {
        AppListRow(
            title = source.label,
            summary = status.ifBlank {
                when {
                    active -> "等待导航画面"
                    source == NavigationMirrorSource.CarLifePlus -> "请打开系统 CarLife+ 的无线连接页并保持等待。"
                    else -> "开始预览后，按系统提示连接 CarWith。"
                }
            }.takeIf { supported || status.isNotBlank() },
        )
        if (supported || active) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(
                    horizontal = dimensions.itemHorizontalPadding,
                    vertical = dimensions.itemVerticalPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
            ) {
                AppButton(
                    onClick = if (active) viewModel::stopNavigationPreview else viewModel::startNavigationPreview,
                    enabled = !sourceLocked,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppText(if (active) "停止手机预览" else "开始手机预览")
                }
                AppOutlinedButton(
                    onClick = viewModel::openNavigationMirrorSource,
                    enabled = supported,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppText("打开系统 ${source.label}")
                }
            }
            NavigationPreviewSurface(viewModel)
            val audio by viewModel.navigationMirrorAudio.collectAsState()
            audio?.let { control ->
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    control.refreshPairedBluetoothAudio()
                }
                val state by control.state.collectAsState()
                NavigationMirrorAudioPanel(
                    state = state,
                    onSelectOutput = control::selectOutput,
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                )
            }
        }
    }
}

@Composable
private fun NavigationPreviewSurface(viewModel: AppViewModel) {
    val preview by viewModel.navigationMirrorPreview.collectAsState()
    preview?.let {
        CarLifeTouchPanel(
            preview = it,
            onTouch = viewModel::sendNavigationMirrorTouch,
            modifier = Modifier.padding(horizontal = AppDesign.dimensions.itemHorizontalPadding),
        )
    }
}

private val NavigationMirrorSource.label: String
    get() = when (this) {
        NavigationMirrorSource.Address -> "地址"
        NavigationMirrorSource.CarWith -> "CarWith"
        NavigationMirrorSource.CarLifePlus -> "CarLife+"
    }

@Composable
fun StatItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        AppText(value, style = AppDesign.typography.sectionTitle)
        AppText(label, style = AppDesign.typography.summary)
    }
}

@Composable
fun SourceButton(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    reason: String? = null,
    onClick: () -> Unit,
) {
    AppCard(
        onClick = if (enabled) onClick else null,
        modifier = modifier.semantics {
            role = Role.RadioButton
            this.selected = selected
            if (!enabled) disabled()
        },
        containerColor = if (selected) AppDesign.colors.primaryContainer else AppDesign.colors.surfaceVariant,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(
                horizontal = AppDesign.dimensions.itemHorizontalPadding,
                vertical = AppDesign.dimensions.compactSpacing,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppText(
                text = text,
                style = AppDesign.typography.body,
                color = if (enabled) AppDesign.colors.onSurface else AppDesign.colors.onSurfaceVariant,
            )
            if (reason != null) {
                AppText(reason, style = AppDesign.typography.summary)
            }
        }
    }
}

private fun List<FrameSourceCapability>.capability(type: FrameSourceType?): FrameSourceCapability? =
    firstOrNull { it.type == type }

internal fun formatBytes(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> {
            val mb = bytes * 10 / (1024 * 1024)
            "${mb / 10}.${mb % 10} MB"
        }
    }
}
