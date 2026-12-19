package top.ghhccghk.yadea.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import top.ghhccghk.yadea.ota.OtaController
import top.ghhccghk.yadea.ota.OtaComponent
import top.ghhccghk.yadea.ota.OtaMethod
import top.ghhccghk.yadea.ota.OtaStage
import top.ghhccghk.yadea.ota.OtaState
import top.ghhccghk.yadea.ota.hasDownloadUrl
import top.ghhccghk.yadea.ota.matchCloudFirmware

/** OTA 升级页。通道未注入时只展示当前版本与空态。 */
@Composable
fun OtaScreen(
    controller: OtaController,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val dimensions = AppDesign.dimensions
    var showRiskConfirm by remember { mutableStateOf(false) }
    var showManualUpload by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller) {
        showRiskConfirm = false
        controller.loadRecords()
        controller.refreshCloudState()
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(dimensions.sectionSpacing),
    ) {
        item {
            OtaHero(state)
        }
        item {
            OtaFirmwareCard(state)
        }
        if (controller.hasPrecheck || controller.hasArchive) {
            item {
                OtaPrecheckCard(controller, state) {
                    showManualUpload = true
                }
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
            ) {
                AppButton(
                    onClick = {
                        controller.refreshCloudState()
                        controller.checkForUpdate()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = state.canCheck,
                ) {
                    AppText("检查更新", style = AppDesign.typography.button)
                }
                if (state.canInstall) {
                    AppButton(
                        onClick = { showRiskConfirm = true },
                        modifier = Modifier.weight(1f),
                    ) {
                        AppText(
                            when {
                                state.stage == OtaStage.Failed -> "重试升级"
                                state.selectedMethod == OtaMethod.Iot -> "提交云端升级"
                                else -> "开始升级"
                            },
                            style = AppDesign.typography.button,
                        )
                    }
                }
            }
        }
        item {
            AppSection(title = "升级方式") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                ) {
                    AppSegmentedControl(
                        options = OtaMethod.entries.map { it.shortLabel },
                        selectedIndex = OtaMethod.entries.indexOf(state.selectedMethod),
                        onSelected = { controller.selectMethod(OtaMethod.entries[it]) },
                        enabled = { !state.otaActionRunning },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AppText(
                        text = state.selectedMethod.description,
                        style = AppDesign.typography.summary,
                        color = AppDesign.colors.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            if (state.selectedMethod == OtaMethod.Iot) {
                AppTip(
                    kind = AppTipKind.Info,
                    title = "云端任务确认",
                    message = "车联网升级由云平台向车辆下发。提交后可在车辆或原 App 查看进度，请勿同时发起其他升级。",
                )
            } else {
                AppTip(
                    kind = AppTipKind.Warning,
                    title = "${state.selectedMethod.label}存在高风险",
                    message = "该通道按反编译协议直译，未经过完整真车回归。升级中断、固件不匹配或手机休眠都可能让车辆停在 bootloader。强烈建议优先使用云端 OTA 或原厂软件升级。",
                )
            }
        }
        item {
            AppSection(title = "升级详情") {
                if (state.packageInfo != null || state.firmwareVersions.any { !it.installedOnly }) {
                    AppListRow(
                        title = "可用版本",
                        value = state.packageInfo?.version
                            ?: state.firmwareVersions
                                .filter { !it.installedOnly }
                                .mapNotNull { it.latestVersion.takeIf(String::isNotBlank) }
                                .maxOrNull()
                            ?: "—",
                        showDivider = true,
                    )
                }
                AppListRow(
                    "安装包大小",
                    value = state.packageInfo?.sizeBytes?.let(::formatOtaSize) ?: "—",
                    showDivider = true,
                )
                AppListRow("升级状态", value = state.stage.label(), summary = state.message)
            }
        }
        item {
            AppSection(title = "云端升级状态") {
                val cloud = state.cloudUpgradeStatus
                if (state.cloudStatusLoading) {
                    AppEmptyState("正在查询云端升级任务…")
                } else if (cloud == null) {
                    AppEmptyState(state.cloudStatusError ?: "当前没有进行中的云端升级任务")
                } else {
                    AppListRow(
                        title = "任务状态",
                        value = cloud.stateLabel,
                        summary = cloud.message.takeIf { it.isNotBlank() },
                        showDivider = true,
                    )
                    if (cloud.taskName.isNotBlank()) {
                        AppListRow(
                            title = "任务",
                            value = cloud.taskName,
                            showDivider = true,
                        )
                    }
                    if (cloud.firmwareName.isNotBlank() || cloud.firmwareVersion.isNotBlank()) {
                        AppListRow(
                            title = cloud.firmwareName.ifBlank { "升级固件" },
                            value = cloud.firmwareVersion.ifBlank { "—" },
                            showDivider = cloud.alertCode != null ||
                                cloud.partProgressLabel != null,
                        )
                    }
                    cloud.partProgressLabel?.let {
                        AppListRow(
                            title = "升级部件",
                            value = it,
                            showDivider = cloud.alertCode != null,
                        )
                    }
                    cloud.alertCode?.let {
                        AppListRow(title = "云端告警码", value = it.toString())
                    }
                }
                AppOutlinedButton(
                    onClick = controller::refreshCloudState,
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    enabled = !state.cloudStatusLoading,
                ) {
                    AppText("刷新云端状态", style = AppDesign.typography.button)
                }
            }
        }
        item {
            AppSection(title = "${state.selectedMethod.label}任务") {
                if (state.selectedPackages.isEmpty()) {
                    AppEmptyState("当前通道没有云端升级任务")
                } else {
                    state.selectedPackages.forEachIndexed { index, pkg ->
                        AppListRow(
                            title = pkg.typeName.ifBlank { "车辆固件" },
                            summary = listOfNotNull(
                                pkg.channelLabel.takeIf { it.isNotBlank() },
                                pkg.releaseNotes.takeIf { it.isNotBlank() },
                                pkg.status.takeIf { it.isNotBlank() },
                                "缺少下载地址".takeUnless { pkg.hasDownloadUrl },
                            ).joinToString(" · "),
                            value = buildString {
                                append(pkg.version)
                                if (pkg.forceUpgrade) append(" · 强制")
                                if (pkg == state.packageInfo) append(" · 已选")
                            },
                            onClick = { controller.selectPackage(pkg) },
                            showDivider = index != state.selectedPackages.lastIndex,
                        )
                    }
                    AppText(
                        text = when (state.selectedMethod) {
                            OtaMethod.Ble ->
                                "BLE 通道按 smali 直译固件下载、分包和 ACK 流程。"
                            OtaMethod.Iot ->
                                "车联网通道只提交云端确认，实际安装由云平台和车辆完成。"
                            OtaMethod.Wifi, OtaMethod.WifiDvr ->
                                "Wi-Fi 通道会先连接仪表 8888 完成鉴权，再在本机 8080 提供固件文件。传输期间请保持本页在前台、屏幕常亮并避免切换网络。"
                        },
                        style = AppDesign.typography.summary,
                        color = AppDesign.colors.onSurfaceVariant,
                        modifier = Modifier.padding(
                            horizontal = dimensions.itemHorizontalPadding,
                            vertical = dimensions.itemVerticalPadding,
                        ),
                    )
                }
            }
        }
        item {
            AppSection(title = "升级记录") {
                when {
                    state.recordsLoading && state.records.isEmpty() ->
                        AppEmptyState("正在读取升级记录…")
                    !state.recordsError.isNullOrBlank() && state.records.isEmpty() ->
                        AppEmptyState(state.recordsError.orEmpty())
                    state.records.isEmpty() ->
                        AppEmptyState("当前车辆还没有 OTA 升级记录")
                    else -> {
                        state.records.forEachIndexed { index, record ->
                            AppListRow(
                                title = record.typeName.ifBlank { "车辆固件" },
                                summary = listOfNotNull(
                                    record.startTime.takeIf { it.isNotBlank() },
                                    record.versionDesc.takeIf { it.isNotBlank() },
                                ).joinToString(" · "),
                                value = record.firmwareVersion.ifBlank { "—" },
                                showDivider = index != state.records.lastIndex,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = dimensions.itemHorizontalPadding,
                        vertical = dimensions.itemVerticalPadding,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                ) {
                    AppOutlinedButton(
                        onClick = { controller.loadRecords(reset = true) },
                        modifier = Modifier.weight(1f),
                        enabled = !state.recordsLoading,
                    ) {
                        AppText("刷新记录", style = AppDesign.typography.button)
                    }
                    if (state.recordsHasNext) {
                        AppOutlinedButton(
                            onClick = { controller.loadRecords(reset = false) },
                            modifier = Modifier.weight(1f),
                            enabled = !state.recordsLoading,
                        ) {
                            AppText("加载更多", style = AppDesign.typography.button)
                        }
                    }
                }
            }
        }
        if (state.stage == OtaStage.Unavailable) {
            item {
                AppSection(title = "升级通道") {
                    AppEmptyState("OTA 服务未接入。接入 OtaGateway 后可检查并安装固件。")
                }
            }
        } else {
            if (state.busy || state.stage == OtaStage.Completed) {
                item {
                    AppSection(title = "进度") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = dimensions.itemHorizontalPadding,
                                vertical = dimensions.itemVerticalPadding,
                            ),
                            verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                        ) {
                            AppLinearProgressIndicator(
                                progress = if (state.stage == OtaStage.Completed) 1f
                                else state.progress,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            AppText(
                                text = "${(state.progress * 100).toInt()}%",
                                style = AppDesign.typography.value,
                            )
                        }
                    }
                }
            }
            if (!state.packageInfo?.releaseNotes.isNullOrBlank()) {
                item {
                    AppSection(title = "更新说明") {
                        AppEmptyState(state.packageInfo?.releaseNotes.orEmpty())
                    }
                }
            }
            if (state.canCancel) {
                item {
                    AppOutlinedButton(
                        onClick = controller::cancel,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        AppText("取消升级", style = AppDesign.typography.button)
                    }
                }
            }
        }
    }

    AppAlertDialog(
        show = showRiskConfirm,
        title = when (state.selectedMethod) {
            OtaMethod.Iot -> "确认提交云端升级"
            else -> "确认${state.selectedMethod.label}"
        },
        message = when (state.selectedMethod) {
            OtaMethod.Iot ->
                "提交后云平台会向车辆下发升级任务。请确认车辆电量充足、网络稳定，并在升级完成前不要骑行或断电。"
            OtaMethod.Ble ->
                "此操作会直接向车辆写入固件。若电量不足、连接中断或文件不匹配，车辆可能无法正常启动。请确认车辆电量充足并保持前台连接；更推荐使用云端或原厂软件升级。"
            OtaMethod.Wifi, OtaMethod.WifiDvr ->
                "此操作会通过 P2P/TCP 直接向仪表提供固件并由车辆写入。传输中断、手机休眠、P2P 掉线或固件不匹配都可能使车辆无法启动。请保持本页在前台、屏幕常亮并连接车辆；更推荐使用云端或原厂软件升级。"
        },
        onDismissRequest = { showRiskConfirm = false },
        confirmText = "仍要升级",
        onConfirm = {
            showRiskConfirm = false
            controller.install()
        },
    )
    if (showManualUpload) {
        OtaManualUploadSheet(controller, state) { showManualUpload = false }
    }
}

@Composable
private fun OtaManualUploadSheet(
    controller: OtaController,
    state: OtaState,
    onDismiss: () -> Unit,
) {
    val snapshot = state.precheckSnapshot
    val readings = snapshot?.readings.orEmpty()
        .filter { it.canUploadVersion(snapshot?.usesStaticInfo == true) }
        .distinctBy { it.component }
    var selectedIndex by remember(snapshot) { mutableStateOf(0) }
    var drafts by remember(snapshot) { mutableStateOf(emptyMap<OtaComponent, String>()) }
    val reading = readings.getOrNull(selectedIndex)
    val cloudFirmware = state.cloudFirmwareForPrefill.filter {
        it.firmwareCode.isNotBlank() || it.supplierCode.isNotBlank()
    }.distinct()

    AppBottomSheet(show = true, title = "手动上报", onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(AppDesign.dimensions.compactSpacing),
        ) {
            if (reading == null) {
                AppText("请先运行蓝牙预检，读取可上报部件的标识。", style = AppDesign.typography.summary)
            } else {
                val component = reading.component
                val cloud = reading.matchCloudFirmware(cloudFirmware)
                val cloudVersion = cloud?.currentVersion?.takeIf(String::isNotBlank)
                val version = drafts[component] ?: state.versionOverrides[component]
                    ?: reading.version?.takeIf(String::isNotBlank) ?: cloudVersion.orEmpty()
                val codeLabel = if (component == OtaComponent.Bluetooth) "供应商编号" else "固件编号"
                AppText("提交后，填写的版本号将上报至云端。", style = AppDesign.typography.summary)
                AppSegmentedControl(
                    options = readings.map { it.component.label },
                    selectedIndex = selectedIndex,
                    onSelected = {
                        selectedIndex = it
                        controller.clearManualUploadStatus()
                    },
                    enabled = { !state.otaActionRunning },
                    modifier = Modifier.fillMaxWidth(),
                )
                AppText("$codeLabel ${reading.firmwareCode.orEmpty()}", style = AppDesign.typography.summary)
                AppText("BLE 实测版本 ${reading.version ?: "未读取"}", style = AppDesign.typography.summary)
                cloudVersion?.let { AppText("云端记录版本 $it", style = AppDesign.typography.summary) }
                AppTextField(
                    value = version,
                    onValueChange = {
                        drafts = drafts + (component to it)
                        controller.editComponentVersion(component, it)
                        controller.clearManualUploadStatus()
                    },
                    enabled = !state.otaActionRunning,
                    label = "上报版本号",
                    modifier = Modifier.fillMaxWidth(),
                )
                AppButton(
                    onClick = { controller.uploadManualVersion(component, version) },
                    enabled = state.canCheck && version.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppText(if (state.manualUploadRunning) "正在上报…" else "上报到云端", style = AppDesign.typography.button)
                }
            }
            state.manualUploadStatus?.let { AppText(it, style = AppDesign.typography.summary) }
            if (cloudFirmware.isNotEmpty()) {
                AppText("云端固件标识", style = AppDesign.typography.itemTitle)
                cloudFirmware.forEach { firmware ->
                    val identifiers = listOfNotNull(
                        firmware.firmwareCode.takeIf(String::isNotBlank)?.let { "固件编号 $it" },
                        firmware.supplierCode.takeIf(String::isNotBlank)?.let { "供应商编号 $it" },
                        firmware.firmwareModuleCode.ifBlank { firmware.moduleCode }.takeIf(String::isNotBlank)
                            ?.let { "模块编号 $it" },
                        firmware.firmwareAddress.takeIf(String::isNotBlank)?.let { "地址 $it" },
                    )
                    val label = listOf(firmware.label, firmware.currentVersion).filter(String::isNotBlank).joinToString(" · ")
                    AppText(label, style = AppDesign.typography.itemTitle)
                    AppText(identifiers.joinToString(" · "), style = AppDesign.typography.summary)
                }
            }
        }
    }
}

@Composable
private fun OtaPrecheckCard(controller: OtaController, state: OtaState, onManualRequest: () -> Unit) {
    val dimensions = AppDesign.dimensions
    val readings = state.precheckSnapshot?.readings.orEmpty().associateBy { it.component }
    AppSection(title = "固件预检与保存") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(
                horizontal = dimensions.itemHorizontalPadding,
                vertical = dimensions.itemVerticalPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
        ) {
            if (controller.hasPrecheck) {
                AppOutlinedButton(
                    onClick = controller::runPrecheck,
                    enabled = state.precheckReady && !state.otaActionRunning,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppText("蓝牙预检", style = AppDesign.typography.button)
                }
                listOfNotNull(
                    state.precheckReadStatus ?: "请连接当前车辆并等待实时状态".takeUnless { state.precheckReady },
                    state.precheckUploadStatus,
                    state.precheckTaskStatus,
                ).forEach { message -> AppText(message, style = AppDesign.typography.summary) }
                OtaComponent.entries.filter { component ->
                    component == OtaComponent.Controller || component == OtaComponent.Battery ||
                        component == OtaComponent.Instrument || component in readings || component in state.versionOverrides
                }.forEach { component ->
                    val measured = readings[component]?.version
                    val manual = state.versionOverrides[component]
                    AppTextField(
                        value = manual ?: measured.orEmpty(),
                        onValueChange = { controller.editComponentVersion(component, it) },
                        enabled = !state.manualUploadRunning,
                        label = "${component.label}版本",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (manual != null || measured == null) {
                        AppText(
                            if (manual != null) "手动值，仅本次运行 · BLE 实测 ${measured ?: "未读取"}"
                            else "BLE 未读取",
                            style = AppDesign.typography.summary,
                        )
                    }
                }
                AppOutlinedButton(
                    onClick = onManualRequest,
                    enabled = state.canCheck,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppText("手动上报", style = AppDesign.typography.button)
                }
            }
            if (controller.hasArchive) {
                AppOutlinedButton(
                    onClick = controller::saveCurrentFirmware,
                    enabled = !state.otaActionRunning &&
                        (state.precheckSnapshot != null || state.packageInfo?.hasDownloadUrl == true),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AppText(if (state.archiveRunning) "正在保存…" else "保存当前固件", style = AppDesign.typography.button)
                }
                state.snapshotArchiveStatus?.let { AppText("预检快照 · $it", style = AppDesign.typography.summary) }
                state.firmwareArchiveStatus?.let { AppText("固件文件 · $it", style = AppDesign.typography.summary) }
            }
        }
    }
}

/**
 * OTA 页头：参考官方 App 的深色渐变头图，当前版本状态在首屏直接可见。
 *
 * 浅色模式使用主色容器作为渐变起点，深色模式降低主色透明度，避免纯色顶栏与
 * 下方版本列表割裂；两套 UI 风格共用同一套语义 token。
 */
@Composable
private fun OtaHero(state: OtaState) {
    val colors = AppDesign.colors
    val dimensions = AppDesign.dimensions
    val dark = colors.background.luminance() < 0.5f
    val topColor = if (dark) colors.primary.copy(alpha = 0.52f) else colors.primaryContainer
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppDesign.shapes.section)
            .background(Brush.verticalGradient(listOf(topColor, colors.background)))
            .padding(
                horizontal = dimensions.itemHorizontalPadding,
                vertical = dimensions.itemVerticalPadding + dimensions.controlSpacing,
            ),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(dimensions.compactSpacing)) {
            AppText(
                text = "当前固件版本",
                style = AppDesign.typography.pageTitle,
                color = colors.onBackground,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(dimensions.compactSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    text = "●",
                    style = AppDesign.typography.caption,
                    color = otaStatusColor(state),
                )
                AppText(
                    text = otaStatusSummary(state),
                    style = AppDesign.typography.body,
                    color = colors.onBackground.copy(alpha = 0.76f),
                )
            }
            if (state.currentVersion.isNotBlank() && state.currentVersion != "—") {
                AppText(
                    text = "车辆当前版本 ${state.currentVersion}",
                    style = AppDesign.typography.caption,
                    color = colors.onBackground.copy(alpha = 0.58f),
                )
            }
        }
    }
}

/** 固件模块列表：参考官方 App 的卡片行，模块名与当前版本左右对齐。 */
@Composable
private fun OtaFirmwareCard(state: OtaState) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        if (state.firmwareVersions.isEmpty()) {
            AppListRow(
                title = "车辆当前版本",
                value = state.currentVersion.ifBlank { "—" },
            )
        } else {
            state.firmwareVersions.forEachIndexed { index, module ->
                val updateAvailable = !module.installedOnly &&
                    module.latestVersion.isNotBlank() &&
                    module.latestVersion != module.currentVersion
                AppListRow(
                    title = module.label,
                    value = module.currentVersion.ifBlank { "—" },
                    summary = if (updateAvailable) "可升级至 ${module.latestVersion}" else null,
                    showDivider = index != state.firmwareVersions.lastIndex,
                )
            }
        }
    }
}

private fun otaStatusSummary(state: OtaState): String = when {
    state.stage == OtaStage.UpToDate -> "当前固件已是最新版本"
    state.stage == OtaStage.Available -> state.packageInfo?.version
        ?.takeIf { it.isNotBlank() }
        ?.let { "发现新版本 $it" }
        ?: "发现可用更新"
    !state.message.isNullOrBlank() -> state.message.orEmpty()
    else -> state.stage.label()
}

@Composable
private fun otaStatusColor(state: OtaState): Color = when (state.stage) {
    OtaStage.UpToDate,
    OtaStage.Completed,
    -> AppDesign.colors.onSuccessContainer

    OtaStage.Failed -> AppDesign.colors.error
    OtaStage.Unavailable -> AppDesign.colors.outline
    else -> AppDesign.colors.primary
}

private fun OtaStage.label(): String = when (this) {
    OtaStage.Unavailable -> "不可用"
    OtaStage.Idle -> "待检查"
    OtaStage.Checking -> "检查中"
    OtaStage.Available -> "发现新版本"
    OtaStage.UpToDate -> "已是最新"
    OtaStage.Downloading -> "下载中"
    OtaStage.Verifying -> "校验中"
    OtaStage.Installing -> "写入中"
    OtaStage.Submitted -> "已提交云端"
    OtaStage.Completed -> "升级完成"
    OtaStage.Failed -> "升级失败"
    OtaStage.Cancelled -> "已取消"
}

private fun formatOtaSize(bytes: Long): String = when {
    bytes <= 0L -> "—"
    bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
