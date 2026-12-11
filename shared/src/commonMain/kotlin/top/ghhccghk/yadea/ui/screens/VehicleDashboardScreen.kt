package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import top.ghhccghk.yadea.vehicle.TtpInfo
import top.ghhccghk.yadea.vehicle.VehicleCloudTheme
import top.ghhccghk.yadea.vehicle.VehicleCloudStatus
import top.ghhccghk.yadea.vehicle.VehicleControlCommand
import top.ghhccghk.yadea.vehicle.VehicleControlController
import top.ghhccghk.yadea.vehicle.VehicleInfoFormatter
import top.ghhccghk.yadea.vehicle.VehicleStatusOrigin
import top.ghhccghk.yadea.vehicle.VehicleLockStateResolver
import top.ghhccghk.yadea.vehicle.VehicleProfile
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Location
import top.yukonga.miuix.kmp.icon.extended.Lock
import top.yukonga.miuix.kmp.icon.extended.Unlock

private val VehicleActionIconSize = 48.dp
private val VehicleActionRowMaxWidth = 420.dp

private val VehiclePowerIcon = ImageVector.Builder(
    name = "VehiclePower",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
    moveTo(12f, 3f)
    lineTo(12f, 12f)
    moveTo(7f, 6f)
    curveTo(5.1f, 7.5f, 4f, 9.5f, 4f, 12f)
    curveTo(4f, 16.4f, 7.6f, 20f, 12f, 20f)
    curveTo(16.4f, 20f, 20f, 16.4f, 20f, 12f)
    curveTo(20f, 9.5f, 18.9f, 7.5f, 17f, 6f)
}.build()

private val VehicleSeatIcon = ImageVector.Builder(
    name = "VehicleSeat",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
    moveTo(8f, 4f)
    lineTo(11f, 4f)
    lineTo(12.5f, 12f)
    lineTo(18f, 13.5f)
    lineTo(18f, 18f)
    lineTo(6f, 18f)
    lineTo(6f, 15f)
    lineTo(11f, 15f)
    lineTo(8f, 4f)
    moveTo(6f, 20f)
    lineTo(6f, 21f)
    moveTo(18f, 20f)
    lineTo(18f, 21f)
}.build()

@Composable
internal fun VehicleDashboardScreen(
    status: TtpInfo?,
    statusOrigin: VehicleStatusOrigin? = null,
    connected: Boolean,
    profile: VehicleProfile?,
    cloudTheme: VehicleCloudTheme?,
    vehicleBackgroundContent: (@Composable (String, Modifier) -> Unit)?,
    vehicleImageContent: (@Composable (String, Modifier) -> Unit)?,
    onOpenDetails: () -> Unit,
    controlController: VehicleControlController,
    cloudAvailable: Boolean,
    cloudUnavailableReason: String,
    powerOn: Boolean?,
    keyOn: Boolean?,
    cloudStatus: VehicleCloudStatus?,
    onRefreshCloudStatus: (() -> Unit)?,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val controlState by controlController.state.collectAsState()
    val locked = VehicleLockStateResolver.resolve(status, connected, cloudStatus)
    val model = VehicleInfoFormatter.format(status, connected).copy(
        lockLabel = when (locked) {
            true -> "已锁车"
            false -> "未锁车"
            null -> "—"
        },
    )
    val rangeLabel = cloudStatus?.remainingMileage
        ?.takeIf { it.isNotBlank() && (!connected || model.rangeLabel == "—") }
        ?.let { if (it.toFloatOrNull() != null) "$it km" else it }
        ?: model.rangeLabel
    val currentOdoLabel = cloudStatus?.currentOdoValue
        ?.takeIf { !connected || model.odoLabel == "—" }
        ?.let { "${formatOneDecimal(it)} km" }
        ?: model.odoLabel
    val batteryLabel = VehicleInfoFormatter.preferredBatteryLabel(
        bluetoothLabel = model.batteryLabel,
        cloudSoc = cloudStatus?.soc,
        connected = connected,
    )
    val dimensions = AppDesign.dimensions
    val ready = controlState.busyCommand == null
    var pendingDanger by remember { mutableStateOf<VehicleControlCommand?>(null) }
    var showMechanicalKeyNotice by remember { mutableStateOf(false) }
    val powerCommand = if (powerOn == true) VehicleControlCommand.POWER_OFF else VehicleControlCommand.POWER_ON
    val lockCommand = when (locked) {
        true -> VehicleControlCommand.UNLOCK
        false -> VehicleControlCommand.LOCK
        null -> null
    }

    fun enabled(command: VehicleControlCommand) = ready && controlController.canSend(command)
    fun send(command: VehicleControlCommand) = controlController.send(command)
    fun requestPowerOrLock(command: VehicleControlCommand) {
        if (keyOn == true) {
            showMechanicalKeyNotice = true
        } else if (enabled(command)) {
            send(command)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(dimensions.sectionSpacing),
    ) {
        item {
            AppPageHeader(
                title = "车辆",
                subtitle = profile?.bikeNickName?.ifBlank { profile.modelName }
                    ?.takeIf { it.isNotBlank() }
                    ?: if (connected) "车辆状态与常用操作" else "连接车辆查看实时状态并执行控制",
            )
        }
        item {
            VehicleHeroCard(
                model = model,
                profile = profile,
                cloudTheme = cloudTheme,
                vehicleBackgroundContent = vehicleBackgroundContent,
                vehicleImageContent = vehicleImageContent,
                rangeLabel = rangeLabel,
                batteryLabel = batteryLabel,
            )
        }
        item {
            if (statusOrigin == VehicleStatusOrigin.CACHED_TTP) {
                AppTip(
                    kind = AppTipKind.Info,
                    title = "使用本地缓存",
                    message = "车联网服务已到期，以下为本机保存的最近一次蓝牙车辆状态。",
                )
            } else if (!connected && cloudStatus != null) {
                AppTip(
                    kind = AppTipKind.Info,
                    title = "显示云端最近状态",
                    message = "车辆蓝牙未连接，主页状态来自车联网最近一次上报。",
                )
            }
        }
        item {
            AppSection(title = "车控操作") {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = VehicleActionRowMaxWidth)
                            .fillMaxWidth()
                            .padding(vertical = dimensions.itemVerticalPadding),
                        horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                    ) {
                        VehicleDashboardAction(
                            icon = VehiclePowerIcon,
                            label = if (keyOn == true) "开关机" else powerCommand.label,
                        enabled = ready && (keyOn == true || controlController.canSend(powerCommand)),
                            onClick = { requestPowerOrLock(powerCommand) },
                            modifier = Modifier.weight(1f),
                        )
                        VehicleDashboardAction(
                            icon = if (locked == true) MiuixIcons.Unlock else MiuixIcons.Lock,
                            label = lockCommand?.label ?: "车锁",
                            enabled = lockCommand != null && (enabled(lockCommand) ||
                                (ready && lockCommand == VehicleControlCommand.LOCK && keyOn == true)),
                            onClick = {
                                when (lockCommand) {
                                    VehicleControlCommand.LOCK -> requestPowerOrLock(lockCommand)
                                    VehicleControlCommand.UNLOCK -> if (enabled(lockCommand)) send(lockCommand)
                                    else -> Unit
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        VehicleDashboardAction(
                            icon = MiuixIcons.Location,
                            label = VehicleControlCommand.FIND.label,
                            enabled = enabled(VehicleControlCommand.FIND),
                            onClick = { send(VehicleControlCommand.FIND) },
                            modifier = Modifier.weight(1f),
                        )
                        VehicleDashboardAction(
                            icon = VehicleSeatIcon,
                            label = VehicleControlCommand.CUSHION.label,
                            enabled = enabled(VehicleControlCommand.CUSHION),
                            onClick = { send(VehicleControlCommand.CUSHION) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                controlState.busyCommand?.let { command ->
                    AppListRow("正在发送", value = "${command.label} · ${controlState.busyChannel?.label.orEmpty()}")
                }
            }
        }
        item {
            AppSection(title = "车辆状态") {
                if (status == null) {
                    AppEmptyState(
                        if (connected) "已连接车辆，正在等待首个状态报文。" else "车辆状态未知，请先连接车辆。",
                    )
                }
                AppListRow("车速", value = model.speedLabel, showDivider = true)
                AppListRow("剩余续航", value = rangeLabel, showDivider = true)
                AppListRow(
                    title = "电池电量",
                    value = batteryLabel,
                    summary = if (!connected && cloudStatus?.soc != null) "云端最近上报" else null,
                    showDivider = true,
                )
                AppListRow("锁车状态", value = model.lockLabel, showDivider = true)
                AppListRow(
                    title = "车辆电源",
                    value = when (powerOn) {
                        true -> "已开机"
                        false -> "已关机"
                        null -> "未知"
                    },
                    showDivider = true,
                )
                AppListRow(
                    title = "机械钥匙",
                    value = when (keyOn) {
                        true -> "已开机"
                        false -> "未开机"
                        null -> "未知"
                    },
                    showDivider = true,
                )
                AppListRow("骑行状态", value = model.rideLabel, showDivider = true)
                AppListRow("速度档位", value = model.gearLabel)
                if (currentOdoLabel != "—") {
                    AppListRow("当前里程", value = currentOdoLabel, showDivider = true)
                }
                AppOutlinedButton(onClick = onOpenDetails, modifier = Modifier.fillMaxWidth()) {
                    AppText("车辆扩展信息")
                }
            }
        }
        if (!connected && !cloudAvailable) {
            item {
                AppTip(
                    kind = AppTipKind.Warning,
                    title = "没有可用控制通道",
                    message = cloudUnavailableReason.ifBlank { "请连接车辆蓝牙，或等待车辆车联网在线。" },
                )
            }
        }
        item {
            AppSection(title = "控制通道") {
                AppListRow(
                    title = "蓝牙",
                    value = if (connected) "已连接" else "未连接",
                    summary = if (connected) "可通过本地蓝牙控制车辆。" else null,
                    showDivider = true,
                )
                AppListRow(
                    title = "车联网",
                    value = if (cloudAvailable) "可用" else "不可用",
                    summary = if (cloudAvailable) {
                        "车辆在线时可使用车联网控制。"
                    } else {
                        cloudUnavailableReason.ifBlank { "车辆在线后可使用车联网控制。" }
                    },
                )
            }
        }
        item {
            AppSection(title = "其他操作") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = dimensions.itemHorizontalPadding, vertical = dimensions.compactSpacing),
                    horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                ) {
                    AppOutlinedButton(
                        onClick = { send(VehicleControlCommand.DETECT) },
                        enabled = enabled(VehicleControlCommand.DETECT),
                        modifier = Modifier.weight(1f),
                    ) { AppText("车辆检测") }
                    AppOutlinedButton(
                        onClick = { if (enabled(VehicleControlCommand.ODO_RESET)) pendingDanger = VehicleControlCommand.ODO_RESET },
                        enabled = enabled(VehicleControlCommand.ODO_RESET),
                        modifier = Modifier.weight(1f),
                    ) { AppText("ODO 清零") }
                }
                onRefreshCloudStatus?.let { refresh ->
                    if (!cloudAvailable) {
                        AppOutlinedButton(onClick = refresh, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                            AppText("刷新车联网状态")
                        }
                    }
                }
            }
        }
        controlState.message?.let { message ->
            item {
                AppTip(
                    kind = if (message.contains("失败")) AppTipKind.Error else AppTipKind.Info,
                    title = "控制结果",
                    message = message,
                )
            }
        }
    }

    VehicleMechanicalKeyNotice(
        show = showMechanicalKeyNotice,
        onDismiss = { showMechanicalKeyNotice = false },
    )

    AppAlertDialog(
        show = pendingDanger != null,
        title = "确认清零 ODO",
        message = "该操作会清零车辆总里程，且无法撤销。",
        onDismissRequest = { pendingDanger = null },
        confirmText = "确认清零",
        onConfirm = {
            val command = pendingDanger
            pendingDanger = null
            command?.let(::send)
        },
    )
}

@Composable
private fun VehicleDashboardAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val color = if (enabled) AppDesign.colors.onSurface else AppDesign.colors.onSurfaceVariant
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppIconButton(
            icon = icon,
            contentDescription = label,
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.size(VehicleActionIconSize),
            tint = if (enabled) AppDesign.colors.primary else color.copy(alpha = 0.55f),
        )
        AppText(
            text = label,
            modifier = Modifier.clearAndSetSemantics {},
            color = color,
            style = AppDesign.typography.summary,
        )
    }
}

private fun formatOneDecimal(value: Float): String {
    val scaled = kotlin.math.round(value * 10f).toLong()
    return "${scaled / 10}.${kotlin.math.abs(scaled % 10)}"
}
