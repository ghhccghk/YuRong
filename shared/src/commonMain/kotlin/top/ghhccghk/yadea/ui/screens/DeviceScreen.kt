package top.ghhccghk.yadea.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import top.ghhccghk.yadea.auth.AuthController
import top.ghhccghk.yadea.auth.AuthUser
import top.ghhccghk.yadea.carsetting.CarSettingsController
import top.ghhccghk.yadea.carsetting.CustomSoundController
import top.ghhccghk.yadea.instrumentskin.InstrumentCatalogGateway
import top.ghhccghk.yadea.ota.OtaController
import top.ghhccghk.yadea.vehicle.TtpInfo
import top.ghhccghk.yadea.vehicle.VehicleInfoFormatter
import top.ghhccghk.yadea.vehicle.VehicleProfile
import top.ghhccghk.yadea.vehicle.VehicleCloudTheme
import top.ghhccghk.yadea.vehicle.VehicleCloudStatus
import top.ghhccghk.yadea.vehicle.VehicleBindingController
import top.ghhccghk.yadea.vehicle.VehicleControlController
import top.ghhccghk.yadea.vehicle.VehiclePowerStateResolver
import top.ghhccghk.yadea.vehicle.VehicleFaultController
import top.ghhccghk.yadea.vehicle.LostModeController
import top.ghhccghk.yadea.vehicle.EmergencyContactController
import top.ghhccghk.yadea.vehicle.VehiclePasswordController
import top.ghhccghk.yadea.vehicle.VehicleStatusObservation
import top.ghhccghk.yadea.vehicle.VehicleHomeStatusPolicy

/** 车辆页的子功能。 */
internal enum class VehicleSection(val label: String) {
    Info("车控"),
    Details("车辆详情"),
    Control("控制"),
    Diagnostics("诊断"),
    Garage("车库"),
    Settings("设置"),
    Instrument("仪表"),
    Ota("OTA"),
    Account("账号"),
}

/**
 * 车辆页宿主：车辆信息、设置、OTA 与账号。
 *
 * 每个子页各自管理滚动，车辆详情由首页入口打开。
 */
@Composable
internal fun VehicleHubScreen(
    section: VehicleSection,
    onSectionChange: (VehicleSection) -> Unit,
    status: TtpInfo?,
    observation: VehicleStatusObservation? = null,
    connected: Boolean,
    profile: VehicleProfile?,
    cloudTheme: VehicleCloudTheme? = null,
    profiles: List<VehicleProfile>,
    onSelectVehicle: (String) -> Unit,
    vehicleBackgroundContent: (@Composable (String, Modifier) -> Unit)? = null,
    vehicleImageContent: (@Composable (String, Modifier) -> Unit)? = null,
    onOpenIotRenewal: ((String) -> Unit)? = null,
    onRefreshVehicles: (() -> Unit)? = null,
    vehiclesRefreshing: Boolean = false,
    vehiclesErrorMessage: String? = null,
    vehicleCloudStatus: VehicleCloudStatus? = null,
    vehicleFaultController: VehicleFaultController,
    lostModeController: LostModeController,
    accountMobile: String,
    onRefreshVehicleCloudStatus: ((String) -> Unit)? = null,
    vehicleBindingController: VehicleBindingController? = null,
    emergencyContactController: EmergencyContactController?,
    vehiclePasswordController: VehiclePasswordController?,
    currentUser: AuthUser? = null,
    authController: AuthController,
    carSettingsController: CarSettingsController,
    customSoundController: CustomSoundController? = null,
    instrumentCatalogGateway: InstrumentCatalogGateway? = null,
    otaController: OtaController,
    vehicleControlController: VehicleControlController,
    instrumentThemeController: InstrumentThemeController,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(status) {
        otaController.updateCurrentVersion(VehicleInfoFormatter.softwareVersion(status))
    }
    Column(modifier = modifier.fillMaxSize().padding(contentPadding)) {
        Box(modifier = Modifier.weight(1f)) {
            val pagePadding = appPagePadding(PaddingValues())
            val iotServiceExpired = profile?.iotService?.isExpired == true
            val cloudControlAvailable = profile?.vin?.isNotBlank() == true &&
                vehicleCloudStatus?.onlineState == true &&
                !iotServiceExpired
            val cloudControlUnavailableReason = when {
                profile?.vin.isNullOrBlank() -> "尚未获取到云端车辆资料"
                iotServiceExpired -> "车联网服务已到期"
                vehicleCloudStatus?.onlineState == true -> ""
                else -> "车辆车联网当前离线或状态未知"
            }
            val homeStatus = VehicleHomeStatusPolicy.resolve(
                observation = observation,
                selectedVin = profile?.vin.orEmpty(),
                connected = connected,
                iotServiceExpired = iotServiceExpired,
            )
            val homeCloudStatus = vehicleCloudStatus.takeIf { homeStatus.mayUseCloudFallback }
            val powerToggleState = VehiclePowerStateResolver.resolve(
                status = if (section == VehicleSection.Info) homeStatus.info else status,
                cloudPowerState = homeCloudStatus?.powerState,
                cloudLockStatus = homeCloudStatus?.lockStatus,
                preferCloud = !connected && homeStatus.origin != top.ghhccghk.yadea.vehicle.VehicleStatusOrigin.CACHED_TTP,
            )
            when (section) {
                VehicleSection.Info -> VehicleDashboardScreen(
                    status = homeStatus.info,
                    statusOrigin = homeStatus.origin,
                    connected = connected,
                    profile = profile,
                    cloudTheme = cloudTheme,
                    vehicleBackgroundContent = vehicleBackgroundContent,
                    vehicleImageContent = vehicleImageContent,
                    onOpenDetails = { onSectionChange(VehicleSection.Details) },
                    controlController = vehicleControlController,
                    cloudAvailable = cloudControlAvailable,
                    cloudUnavailableReason = cloudControlUnavailableReason,
                    powerOn = powerToggleState.powerOn,
                    keyOn = powerToggleState.keyOn,
                    cloudStatus = homeCloudStatus,
                    onRefreshCloudStatus = {
                        profile?.vin?.takeIf { it.isNotBlank() }
                            ?.let { onRefreshVehicleCloudStatus?.invoke(it) }
                    },
                    contentPadding = pagePadding,
                )
                VehicleSection.Details -> VehicleInfoScreen(
                    status = status,
                    connected = connected,
                    contentPadding = pagePadding,
                    profile = profile,
                    cloudTheme = cloudTheme,
                    vehicleBackgroundContent = vehicleBackgroundContent,
                    vehicleImageContent = vehicleImageContent,
                    onOpenIotRenewal = onOpenIotRenewal,
                    onRefresh = onRefreshVehicles,
                    refreshing = vehiclesRefreshing,
                    profileErrorMessage = vehiclesErrorMessage,
                    cloudStatus = vehicleCloudStatus,
                    extendedOnly = true,
                )
                VehicleSection.Control -> VehicleControlScreen(
                    controller = vehicleControlController,
                    connected = connected,
                    cloudAvailable = cloudControlAvailable,
                    cloudUnavailableReason = cloudControlUnavailableReason,
                    powerOn = powerToggleState.powerOn,
                    keyOn = powerToggleState.keyOn,
                    onRefreshCloudStatus = {
                        profile?.vin?.takeIf { it.isNotBlank() }
                            ?.let { onRefreshVehicleCloudStatus?.invoke(it) }
                    },
                    contentPadding = pagePadding,
                )
                VehicleSection.Diagnostics -> VehicleDiagnosticsScreen(
                    status = status,
                    cloudStatus = vehicleCloudStatus,
                    connected = connected,
                    profile = profile,
                    faultController = vehicleFaultController,
                    lostModeController = lostModeController,
                    accountMobile = accountMobile,
                    contentPadding = pagePadding,
                    onRefreshCloudStatus = {
                        profile?.vin?.takeIf { it.isNotBlank() }
                            ?.let { onRefreshVehicleCloudStatus?.invoke(it) }
                    },
                )
                VehicleSection.Garage -> GarageScreen(
                    profiles = profiles,
                    selectedVin = profile?.vin.orEmpty(),
                    contentPadding = pagePadding,
                    onSelectVehicle = onSelectVehicle,
                    onRefresh = onRefreshVehicles,
                    refreshing = vehiclesRefreshing,
                    errorMessage = vehiclesErrorMessage,
                    bindingController = vehicleBindingController,
                    currentUser = currentUser,
                )
                VehicleSection.Settings -> CarSettingsScreen(
                    controller = carSettingsController,
                    contentPadding = pagePadding,
                    vehicleConnected = connected,
                    vehiclePowerOn = powerToggleState.powerOn,
                    emergencyContactController = emergencyContactController,
                    passwordController = vehiclePasswordController,
                    onOpenLostMode = { onSectionChange(VehicleSection.Diagnostics) },
                    customSoundController = customSoundController,
                    instrumentCatalogGateway = instrumentCatalogGateway,
                    instrumentCatalogProfile = profile,
                    instrumentCatalogSession = currentUser?.token.orEmpty(),
                )
                VehicleSection.Instrument -> InstrumentThemeScreen(
                    controller = instrumentThemeController,
                    contentPadding = pagePadding,
                )
                VehicleSection.Ota -> OtaScreen(
                    controller = otaController,
                    contentPadding = pagePadding,
                )
                VehicleSection.Account -> LoginScreen(
                    controller = authController,
                    contentPadding = pagePadding,
                )
            }
        }
    }
}
