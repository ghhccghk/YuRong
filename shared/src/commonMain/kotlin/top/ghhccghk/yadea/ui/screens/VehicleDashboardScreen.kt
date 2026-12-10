package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import top.ghhccghk.yadea.vehicle.TtpInfo
import top.ghhccghk.yadea.vehicle.VehicleCloudTheme
import top.ghhccghk.yadea.vehicle.VehicleCloudStatus
import top.ghhccghk.yadea.vehicle.VehicleControlCommand
import top.ghhccghk.yadea.vehicle.VehicleControlController
import top.ghhccghk.yadea.vehicle.VehicleInfoFormatter
import top.ghhccghk.yadea.vehicle.VehicleProfile

@Composable
internal fun VehicleDashboardScreen(
    status: TtpInfo?,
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
    val model = VehicleInfoFormatter.format(status, connected)
    val rangeLabel = cloudStatus?.remainingMileage
        ?.takeIf { !connected && it.isNotBlank() }
        ?.let { if (it.toFloatOrNull() != null) "$it km" else it }
        ?: model.rangeLabel
    val batteryLabel = VehicleInfoFormatter.preferredBatteryLabel(
        bluetoothLabel = model.batteryLabel,
        cloudSoc = cloudStatus?.soc,
        connected = connected,
    )
    val dimensions = AppDesign.dimensions
    val ready = controlState.busyCommand == null
    var pendingDanger by remember { mutableStateOf<VehicleControlCommand?>(null) }

    fun enabled(command: VehicleControlCommand) = ready && controlController.canSend(command)
    fun send(command: VehicleControlCommand) = controlController.send(command)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(dimensions.sectionSpacing),
    ) {
        item {
            AppPageHeader(
                title = "车辆控制",
                subtitle = if (connected) "车辆状态与常用操作" else "连接车辆后查看实时状态并执行控制",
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
                if (!connected && cloudStatus != null) {
                    cloudStatus.currentOdoValue?.let { odo ->
                        AppListRow("当前里程", value = "${formatOneDecimal(odo)} km", showDivider = true)
                    }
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
            AppSection(title = "常用操作") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = dimensions.itemHorizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                ) {
                    AppButton(onClick = { send(VehicleControlCommand.UNLOCK) }, enabled = enabled(VehicleControlCommand.UNLOCK), modifier = Modifier.weight(1f)) { AppText("开锁") }
                    AppButton(onClick = { send(VehicleControlCommand.LOCK) }, enabled = enabled(VehicleControlCommand.LOCK), modifier = Modifier.weight(1f)) { AppText("锁车") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = dimensions.itemHorizontalPadding, vertical = dimensions.compactSpacing),
                    horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                ) {
                    AppOutlinedButton(onClick = { send(VehicleControlCommand.FIND) }, enabled = enabled(VehicleControlCommand.FIND), modifier = Modifier.weight(1f)) { AppText("寻车") }
                    AppOutlinedButton(onClick = { send(VehicleControlCommand.DETECT) }, enabled = enabled(VehicleControlCommand.DETECT), modifier = Modifier.weight(1f)) { AppText("车辆检测") }
                }
                controlState.busyCommand?.let { command ->
                    AppListRow("正在发送", value = "${command.label} · ${controlState.busyChannel?.label.orEmpty()}")
                }
            }
        }
        item {
            AppSection(title = "车辆电源与其他操作") {
                AppSwitchPreference(
                    checked = powerOn == true,
                    onCheckedChange = { checked ->
                        send(if (checked) VehicleControlCommand.POWER_ON else VehicleControlCommand.POWER_OFF)
                    },
                    title = "车辆电源",
                    summary = when {
                        keyOn == true -> "机械钥匙已开机，当前禁止远程开关机"
                        powerOn == true -> "车辆已开机，关闭将发送关机指令"
                        powerOn == false -> "车辆已关机，打开将发送开机指令"
                        else -> "电源状态未知，打开将发送开机指令"
                    },
                    enabled = keyOn != true && ready && enabled(
                        if (powerOn == true) VehicleControlCommand.POWER_OFF else VehicleControlCommand.POWER_ON,
                    ),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = dimensions.itemHorizontalPadding, vertical = dimensions.compactSpacing),
                    horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                ) {
                    AppOutlinedButton(onClick = { send(VehicleControlCommand.CUSHION) }, enabled = enabled(VehicleControlCommand.CUSHION), modifier = Modifier.weight(1f)) { AppText("坐垫") }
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

private fun formatOneDecimal(value: Float): String {
    val scaled = kotlin.math.round(value * 10f).toLong()
    return "${scaled / 10}.${kotlin.math.abs(scaled % 10)}"
}
