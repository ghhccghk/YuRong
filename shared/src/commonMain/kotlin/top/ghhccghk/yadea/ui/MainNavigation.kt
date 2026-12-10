package top.ghhccghk.yadea.ui

enum class MainScreenStartDestination {
    Connection,
    Vehicle,
    Settings,
}

internal enum class MainTab(val label: String) {
    Vehicle("车辆"),
    Connection("连接"),
    More("更多"),
}

internal enum class ConnectionSection(val label: String) {
    Device("设备连接"),
    Mirror("投屏"),
}

internal enum class MainRoute(
    val tab: MainTab,
    val title: String,
    val vehicleSection: VehicleSection? = null,
    val connectionSection: ConnectionSection? = null,
) {
    VehicleHome(MainTab.Vehicle, "车辆", VehicleSection.Info),
    VehicleDetails(MainTab.Vehicle, "车辆扩展信息", VehicleSection.Details),
    VehicleDiagnostics(MainTab.More, "诊断", VehicleSection.Diagnostics),
    VehicleGarage(MainTab.More, "车库", VehicleSection.Garage),
    VehicleSettings(MainTab.More, "车辆设置", VehicleSection.Settings),
    VehicleInstrument(MainTab.More, "仪表", VehicleSection.Instrument),
    VehicleOta(MainTab.More, "OTA", VehicleSection.Ota),
    VehicleAccount(MainTab.More, "账号", VehicleSection.Account),
    ConnectionDevices(MainTab.Connection, "连接", connectionSection = ConnectionSection.Device),
    ConnectionMirror(MainTab.Connection, "投屏", connectionSection = ConnectionSection.Mirror),
    MoreMenu(MainTab.More, "更多"),
    AppSettings(MainTab.More, "应用设置"),
    About(MainTab.More, "关于"),
}

internal fun VehicleSection.toMainRoute(): MainRoute = when (this) {
    VehicleSection.Info -> MainRoute.VehicleHome
    VehicleSection.Details -> MainRoute.VehicleDetails
    VehicleSection.Diagnostics -> MainRoute.VehicleDiagnostics
    VehicleSection.Garage -> MainRoute.VehicleGarage
    VehicleSection.Settings -> MainRoute.VehicleSettings
    VehicleSection.Instrument -> MainRoute.VehicleInstrument
    VehicleSection.Ota -> MainRoute.VehicleOta
    VehicleSection.Account -> MainRoute.VehicleAccount
    VehicleSection.Control -> MainRoute.VehicleHome
}

internal fun ConnectionSection.toMainRoute(): MainRoute = when (this) {
    ConnectionSection.Device -> MainRoute.ConnectionDevices
    ConnectionSection.Mirror -> MainRoute.ConnectionMirror
}

internal fun initialMainStack(destination: MainScreenStartDestination): List<MainRoute> = when (destination) {
    MainScreenStartDestination.Vehicle -> selectMainTab(MainTab.Vehicle)
    MainScreenStartDestination.Connection -> selectMainTab(MainTab.Connection)
    MainScreenStartDestination.Settings -> listOf(MainRoute.MoreMenu, MainRoute.AppSettings)
}

internal fun selectMainTab(tab: MainTab): List<MainRoute> = listOf(
    when (tab) {
        MainTab.Vehicle -> MainRoute.VehicleHome
        MainTab.Connection -> MainRoute.ConnectionDevices
        MainTab.More -> MainRoute.MoreMenu
    },
)

internal fun navigateToMainRoute(stack: List<MainRoute>, route: MainRoute): List<MainRoute> {
    val existingIndex = stack.indexOf(route)
    return if (existingIndex >= 0) stack.take(existingIndex + 1) else stack + route
}

internal fun popMainRoute(stack: List<MainRoute>): List<MainRoute> =
    if (stack.size > 1) stack.dropLast(1) else stack
