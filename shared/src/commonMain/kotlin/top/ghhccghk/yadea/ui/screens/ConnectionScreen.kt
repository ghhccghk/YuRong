package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import top.ghhccghk.yadea.ble.BleConnectionState
import top.ghhccghk.yadea.ble.BleDevice
import top.ghhccghk.yadea.vehicle.BindingStage
import top.ghhccghk.yadea.vehicle.VehicleProfile
import top.ghhccghk.yadea.wifi.P2pStatus
import top.ghhccghk.yadea.wifi.WifiConnectionState
import top.ghhccghk.yadea.wifi.isYadeaIcmName

private enum class ConnectionMode {
    AccessPoint,
    PeerToPeer,
}

@Composable
fun ConnectionScreen(
    viewModel: AppViewModel,
    profiles: List<VehicleProfile> = emptyList(),
    // 顶栏滚动行为由主界面创建后传入，下拉刷新时与 Miuix 顶栏的展开/收起协同。
    scrollBehavior: AppScrollBehavior? = null,
    // 轻量提示状态由主界面创建后传入，用于回报一次性操作的结果。
    snackbarHostState: AppSnackbarHostState? = null,
    filterYadeaIcmScanResults: Boolean = true,
    onFilterYadeaIcmScanResultsChange: (Boolean) -> Unit = {},
) {
    // 提示由本页面自己的作用域发起，页面离开组合时挂起的提示会随之取消。
    val feedbackScope = rememberCoroutineScope()
    var wifiSsid by remember { mutableStateOf("") }
    var wifiPassword by remember { mutableStateOf("") }
    var selectedMode by remember { mutableStateOf(ConnectionMode.AccessPoint) }
    // 三个设备列表各自维护搜索关键字：AP 扫描结果、P2P 设备与 BLE 设备互不影响。
    var wifiQuery by remember { mutableStateOf("") }
    var p2pQuery by remember { mutableStateOf("") }
    var bleQuery by remember { mutableStateOf("") }

    val wifiState by viewModel.wifiState.collectAsState()
    val wifiSupported = viewModel.wifiScanAndConnectSupported
    val wifiIp by viewModel.wifiIp.collectAsState()
    val scanResults by viewModel.scanResults.collectAsState()
    val isScanningWifi by viewModel.isScanningWifi.collectAsState()

    val bleState by viewModel.bleState.collectAsState()
    val bleDevices by viewModel.bleDevices.collectAsState()
    val isScanningBle by viewModel.isScanningBle.collectAsState()
    val bleConnectedName by viewModel.bleConnectedName.collectAsState()
    val bleFailureMessage by viewModel.bleFailureMessage.collectAsState()
    val bindingState by viewModel.bindingState.collectAsState()

    val p2pDevices by viewModel.p2pDevices.collectAsState()
    val p2pConnected by viewModel.p2pConnected.collectAsState()
    val p2pScanStatus by viewModel.p2pScanStatus.collectAsState()
    val isScanningP2p by viewModel.isScanningP2p.collectAsState()
    val debugLog by viewModel.debugLog.collectAsState()

    val dimensions = AppDesign.dimensions
    // 下拉刷新：按当前连接模式重新扫描对应设备列表；BLE 仍保留显式扫描按钮，避免与“停止扫描”状态互相干扰。
    val isRefreshing = when (selectedMode) {
        ConnectionMode.AccessPoint -> isScanningWifi
        ConnectionMode.PeerToPeer -> isScanningP2p
    }
    AppPullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = {
            // 扫描进行中时忽略重复触发，避免叠加多次扫描。
            when (selectedMode) {
                ConnectionMode.AccessPoint -> if (!isScanningWifi) viewModel.scanWifi()
                ConnectionMode.PeerToPeer -> if (!isScanningP2p) viewModel.scanP2p()
            }
        },
        modifier = Modifier.fillMaxSize(),
        scrollBehavior = scrollBehavior,
    ) {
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
                    title = "设备连接",
                    subtitle = when (selectedMode) {
                        ConnectionMode.AccessPoint -> "通过 AP 热点或 BLE 连接仪表"
                        ConnectionMode.PeerToPeer -> "发现并连接附近的 P2P 仪表"
                    },
                )
            }

            item {
                AppSection(title = "手动扫描") {
                    AppSwitchPreference(
                        checked = filterYadeaIcmScanResults,
                        onCheckedChange = onFilterYadeaIcmScanResultsChange,
                        title = "仅显示 YD…ICM 设备",
                        summary = "同时筛选 AP 热点和 P2P 设备，自动连接仍按当前车辆匹配。",
                    )
                }
            }

            item {
                // 两种连接方式互斥且都会切换下方内容，用分段选择控件表达比并排的 FilterChip 更准确；
                // 该组件不注册 nestedScroll，切换时不会影响整页的上下拖动。
                AppSegmentedControl(
                    options = listOf("AP 热点", "P2P 设备"),
                    selectedIndex = if (selectedMode == ConnectionMode.AccessPoint) 0 else 1,
                    onSelected = { index ->
                        selectedMode = if (index == 0) ConnectionMode.AccessPoint else ConnectionMode.PeerToPeer
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (selectedMode == ConnectionMode.AccessPoint) {
                if (!wifiSupported) {
                    item {
                        AppTip(
                            kind = AppTipKind.Warning,
                            title = "AP 连接不可用",
                            message = "当前平台没有提供 Wi-Fi 扫描与系统网络连接能力。",
                        )
                    }
                }
                if (wifiState == WifiConnectionState.Failed) {
                    item {
                        AppTip(
                            kind = AppTipKind.Error,
                            title = "WiFi 连接失败",
                            message = "请确认 SSID 与密码是否正确，或改用 P2P 直连模式。",
                        )
                    }
                }
                item {
                    AppSection(title = "WiFi 连接") {
                        AppListRow(
                            title = "连接状态",
                            value = when (wifiState) {
                                WifiConnectionState.Connected -> "已连接 $wifiIp"
                                WifiConnectionState.Connecting -> "连接中..."
                                WifiConnectionState.Failed -> "连接失败"
                                WifiConnectionState.Disconnecting -> "断开中..."
                                else -> "未连接"
                            },
                        )
                        AppTextField(
                            value = wifiSsid,
                            onValueChange = { wifiSsid = it },
                            label = "SSID",
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = dimensions.itemHorizontalPadding,
                                vertical = dimensions.compactSpacing,
                            ),
                        )
                        AppTextField(
                            value = wifiPassword,
                            onValueChange = { wifiPassword = it },
                            label = "密码",
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = dimensions.itemHorizontalPadding,
                                vertical = dimensions.compactSpacing,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = dimensions.itemHorizontalPadding,
                                vertical = dimensions.itemVerticalPadding,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(dimensions.controlSpacing),
                        ) {
                            AppButton(
                                onClick = { viewModel.connectWifi(wifiSsid, wifiPassword) },
                                modifier = Modifier.weight(1f),
                            ) { AppText("连接") }
                            AppOutlinedButton(
                                onClick = { viewModel.scanWifi() },
                                modifier = Modifier.weight(1f),
                            ) {
                                AppText(if (isScanningWifi) "扫描中..." else "扫描网络")
                            }
                            AppOutlinedButton(
                                onClick = {
                                    viewModel.disconnectWifi()
                                    // 断开是一次性操作，用轻量提示确认，不需要长期占用页面空间。
                                    snackbarHostState?.let { state ->
                                        feedbackScope.launch { state.showSnackbar("已断开 Wi-Fi 连接") }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { AppText("断开") }
                        }

                        if (scanResults.isNotEmpty()) {
                            AppText(
                                text = "附近网络",
                                style = AppDesign.typography.sectionTitle,
                                modifier = Modifier.padding(start = dimensions.itemHorizontalPadding, end = dimensions.itemHorizontalPadding, top = dimensions.compactSpacing),
                            )
                            // 搜索框只过滤界面列表，不会改动扫描结果本身，也不参与任何 WiFi 连接逻辑。
                            AppSearchBar(
                                query = wifiQuery,
                                onQueryChange = { wifiQuery = it },
                                label = "搜索网络名称",
                                modifier = Modifier.padding(
                                    horizontal = dimensions.itemHorizontalPadding,
                                    vertical = dimensions.compactSpacing,
                                ),
                            )
                            // 先按关键字过滤再取前 5 条，避免关键字命中的网络被截断在列表之外。
                            val visibleNetworks = scanResults
                                .filter { !filterYadeaIcmScanResults || isYadeaIcmName(it.ssid) }
                                .filter { matchesSearchQuery(wifiQuery, it.ssid) }
                                .take(5)
                            if (visibleNetworks.isEmpty()) {
                                AppEmptyState("没有匹配“$wifiQuery”的网络")
                            } else {
                                visibleNetworks.forEachIndexed { index, network ->
                                    AppListRow(
                                        title = network.ssid,
                                        value = "${network.rssi} dBm",
                                        showDivider = index < visibleNetworks.lastIndex,
                                        onClick = { wifiSsid = network.ssid },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (selectedMode == ConnectionMode.PeerToPeer) {
                if (p2pDevices.any { it.status == P2pStatus.Failed }) {
                    item {
                        AppTip(
                            kind = AppTipKind.Warning,
                            title = "部分 P2P 设备连接失败",
                            message = "可在设备列表中重新点击该设备重试。",
                        )
                    }
                }
                item {
                    AppSection(title = "P2P 设备发现") {
                        AppListRow(
                            title = "连接状态",
                            value = if (p2pConnected) "已连接" else "未连接",
                        )
                        AppListRow(
                            title = "扫描状态",
                            value = p2pScanStatus,
                        )
                        AppButton(
                            onClick = { viewModel.scanP2p() },
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = dimensions.itemHorizontalPadding,
                                vertical = dimensions.itemVerticalPadding,
                            ),
                        ) {
                            AppText("扫描 P2P 设备 (15秒)")
                        }
                        // 名称与地址都参与匹配，过滤只作用于界面列表，不影响 P2P 发现与连接流程。
                        val visibleP2pDevices = p2pDevices.filter {
                            (!filterYadeaIcmScanResults || isYadeaIcmName(it.name)) &&
                                matchesSearchQuery(p2pQuery, it.name, it.address)
                        }
                        AppText(
                            text = if (p2pQuery.isBlank()) {
                                "发现 ${p2pDevices.size} 个设备"
                            } else {
                                "匹配 ${visibleP2pDevices.size} / ${p2pDevices.size} 个设备"
                            },
                            style = AppDesign.typography.sectionTitle,
                            modifier = Modifier.padding(start = dimensions.itemHorizontalPadding, end = dimensions.itemHorizontalPadding, top = dimensions.compactSpacing),
                        )
                        if (p2pDevices.isEmpty()) {
                            AppEmptyState("暂无设备。请确保对方设备已开启 WiFi Direct 并处于可发现状态")
                        } else {
                            AppSearchBar(
                                query = p2pQuery,
                                onQueryChange = { p2pQuery = it },
                                label = "搜索设备名称或地址",
                                modifier = Modifier.padding(
                                    horizontal = dimensions.itemHorizontalPadding,
                                    vertical = dimensions.compactSpacing,
                                ),
                            )
                            if (visibleP2pDevices.isEmpty()) {
                                AppEmptyState("没有匹配“$p2pQuery”的设备")
                            } else {
                                visibleP2pDevices.forEachIndexed { index, device ->
                                    AppListRow(
                                        title = device.name,
                                        summary = device.address,
                                        value = when (device.status) {
                                            P2pStatus.Connected -> "已连接"
                                            P2pStatus.Invited -> "邀请中"
                                            P2pStatus.Failed -> "失败"
                                            P2pStatus.Available -> "可用"
                                        },
                                        showDivider = index < visibleP2pDevices.lastIndex,
                                        onClick = { viewModel.connectP2p(device) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (bleState == BleConnectionState.Failed) {
                item {
                    AppTip(
                        kind = AppTipKind.Error,
                        title = "BLE 连接失败",
                        message = bleFailureMessage
                            ?: "请确认仪表已上电并处于扫描范围内，然后重新扫描。",
                    )
                }
            }

            item {
                AppSection(title = "BLE 车辆") {
                    AppListRow(
                        title = "连接状态",
                        value = when (bleState) {
                            BleConnectionState.Connected -> "已连接 $bleConnectedName"
                            BleConnectionState.Connecting -> "连接中…"
                            BleConnectionState.DiscoveringServices -> "发现服务中…"
                            BleConnectionState.Ready -> "初始化中…"
                            else -> "未连接"
                        },
                    )
                    AppListRow(
                        title = "绑定扫描",
                        value = bindingStageLabel(
                            bindingState.stage,
                            bindingState.candidates.count { device ->
                                profiles.none { it.matches(device) }
                            },
                        ),
                        summary = bindingState.message,
                    )
                    AppOutlinedButton(
                        onClick = { viewModel.startBindingScan() },
                        enabled = bindingState.stage != BindingStage.SCANNING,
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = dimensions.itemHorizontalPadding,
                            vertical = dimensions.compactSpacing,
                        ),
                    ) {
                        AppText(
                            if (bindingState.stage == BindingStage.SCANNING) {
                                "正在扫描可绑定车辆…"
                            } else {
                                "扫描可绑定车辆 (15秒)"
                            },
                        )
                    }
                    val bindableCandidates = bindingState.candidates.filterNot { device ->
                        profiles.any { it.matches(device) }
                    }
                    if (bindableCandidates.isNotEmpty()) {
                        bindableCandidates.forEach { device ->
                            val profile = boundProfileFor(device, profiles)
                            AppListRow(
                                title = profile?.let {
                                    it.bikeNickName.ifBlank { it.modelName }
                                }.orEmpty().ifBlank { device.name ?: "可绑定车辆" },
                                summary = bleVehicleSummary(device, profile),
                                value = if (profile != null) "连接" else "未入库",
                                onClick = profile?.let {
                                    {
                                        viewModel.connectBle(
                                            device.address,
                                            device.name ?: it.bluetoothName,
                                        )
                                    }
                                },
                            )
                        }
                        if (bindableCandidates.any { boundProfileFor(it, profiles) == null }) {
                            AppEmptyState(
                                "未匹配车库的车辆需先通过 VIN/密码添加，不能直接绑定",
                            )
                        }
                    } else if (bindingState.candidates.isNotEmpty()) {
                        AppEmptyState("扫描结果均已在车库中，请在下方连接已有车辆")
                    }
                    AppListRow(
                        title = "已有车辆扫描状态",
                        value = if (isScanningBle) "正在扫描…" else "未扫描",
                        summary = if (isScanningBle) {
                            "正在扫描车库中的已绑定车辆，最多 10 秒"
                        } else {
                            "点击下方按钮扫描车库车辆"
                        },
                    )
                    AppButton(
                        onClick = { viewModel.scanBle() },
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = dimensions.itemHorizontalPadding,
                            vertical = dimensions.itemVerticalPadding,
                        ),
                        containerColor = if (isScanningBle) AppDesign.colors.error else AppDesign.colors.primary,
                    ) {
                        AppText(
                            if (isScanningBle) {
                                "正在扫描…（点击停止）"
                            } else {
                                "扫描已有车辆"
                            },
                        )
                    }
                    val boundBleDevices = bleDevices.filter { device ->
                        profiles.any { it.matches(device) }
                    }
                    val directProfiles = profiles.filter { profile ->
                        profile.mac.isNotBlank() &&
                            boundBleDevices.none { profile.matches(it) }
                    }
                    if (boundBleDevices.isEmpty() && directProfiles.isEmpty()) {
                        AppEmptyState(
                            when {
                                isScanningBle -> "正在扫描车库中的已绑定车辆…"
                                profiles.isEmpty() -> "车库暂无车辆，请先绑定车辆"
                                else -> "未发现已绑定车辆，请靠近车辆后重试"
                            },
                        )
                    } else {
                        AppSearchBar(
                            query = bleQuery,
                            onQueryChange = { bleQuery = it },
                            label = "搜索已有车辆",
                            modifier = Modifier.padding(
                                horizontal = dimensions.itemHorizontalPadding,
                                vertical = dimensions.compactSpacing,
                            ),
                        )
                        val visibleBleDevices = boundBleDevices.filter { device ->
                            val profile = boundProfileFor(device, profiles)
                            matchesSearchQuery(
                                bleQuery,
                                profile?.modelName,
                                profile?.bikeNickName,
                                profile?.vin,
                                device.name,
                                device.address,
                            )
                        }
                        val visibleDirectProfiles = directProfiles.filter { profile ->
                            matchesSearchQuery(
                                bleQuery,
                                profile.modelName,
                                profile.bikeNickName,
                                profile.vin,
                                profile.bluetoothName,
                                profile.mac,
                            )
                        }
                        if (visibleBleDevices.isEmpty() && visibleDirectProfiles.isEmpty()) {
                            AppEmptyState("没有匹配“$bleQuery”的已有车辆")
                        } else {
                            visibleBleDevices.forEachIndexed { index, device ->
                                val profile = boundProfileFor(device, profiles)
                                AppListRow(
                                    title = profile?.let {
                                        it.bikeNickName.ifBlank { it.modelName }
                                    }.orEmpty().ifBlank { device.name ?: "已有车辆" },
                                    summary = bleVehicleSummary(device, profile),
                                    value = "连接",
                                    showDivider = index < visibleBleDevices.lastIndex,
                                    onClick = {
                                        viewModel.connectBle(
                                            device.address,
                                            device.name ?: profile?.bluetoothName.orEmpty(),
                                        )
                                    },
                                )
                            }
                            visibleDirectProfiles.forEachIndexed { index, profile ->
                                AppListRow(
                                    title = profile.bikeNickName.ifBlank { profile.modelName }
                                        .ifBlank { "已有车辆" },
                                    summary = directVehicleSummary(profile),
                                    value = "直接连接",
                                    showDivider = index < visibleDirectProfiles.lastIndex,
                                    onClick = {
                                        viewModel.connectBle(
                                            profile.mac.trim(),
                                            profile.bluetoothName.ifBlank { profile.modelName },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }

            item {
                AppSection(title = "调试日志") {
                    if (debugLog.isEmpty()) {
                        AppEmptyState("暂无调试日志")
                    } else {
                        debugLog.reversed().forEach { line ->
                            AppText(
                                text = line,
                                style = AppDesign.typography.debug,
                                color = AppDesign.colors.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(
                                    horizontal = dimensions.itemHorizontalPadding,
                                    vertical = dimensions.compactSpacing,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun boundProfileFor(
    device: BleDevice,
    profiles: List<VehicleProfile>,
): VehicleProfile? = profiles.firstOrNull { it.matches(device) }

private fun bindingStageLabel(stage: BindingStage, count: Int): String = when (stage) {
    BindingStage.IDLE -> "未开始"
    BindingStage.SCANNING -> "扫描中…"
    BindingStage.FOUND -> if (count > 0) "发现 $count 辆" else "无新车辆"
    BindingStage.CONNECTING -> "连接中…"
    BindingStage.PAIRING -> "配对中…"
    BindingStage.BOUND -> "已绑定"
    BindingStage.FAILED -> "扫描失败"
    BindingStage.CANCELLED -> "已取消"
}

private fun VehicleProfile.matches(device: BleDevice): Boolean {
    val profileMac = mac.bledIdentifier()
    val deviceMac = device.address.bledIdentifier()
    if (profileMac.isNotBlank() && profileMac == deviceMac) return true
    val deviceName = device.name.orEmpty().trim()
    if (deviceName.isBlank()) return false
    if (bluetoothName.isNotBlank() && bluetoothName.equals(deviceName, ignoreCase = true)) {
        return true
    }
    return bluetoothSn.isNotBlank() &&
        deviceName.contains(bluetoothSn, ignoreCase = true)
}

private fun String.bledIdentifier(): String =
    filter(Char::isLetterOrDigit).uppercase()

private fun bleSignalLabel(rssi: Int): String {
    val quality = when {
        rssi >= -55 -> "强"
        rssi >= -70 -> "中"
        else -> "弱"
    }
    return "信号$quality · $rssi dBm"
}

private fun bleVehicleSummary(device: BleDevice, profile: VehicleProfile?): String {
    val vinSuffix = profile?.vin.orEmpty().takeLast(4)
    return buildList {
        if (vinSuffix.isNotBlank()) add("车架号后四位: $vinSuffix")
        else add("未匹配车库车辆")
        add(bleSignalLabel(device.rssi))
        add(device.address)
    }.joinToString(" · ")
}

private fun directVehicleSummary(profile: VehicleProfile): String {
    val vinSuffix = profile.vin.takeLast(4)
    return buildList {
        if (vinSuffix.isNotBlank()) add("车架号后四位: $vinSuffix")
        add("未发现广播，可直接连接")
        add(profile.mac)
    }.joinToString(" · ")
}
